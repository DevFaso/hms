package com.example.hms.repository;

import com.example.hms.enums.HospitalLifecycleState;
import com.example.hms.security.provider.FacilityAssignmentGuard;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA D418: the cooldown on the anonymous activation-code re-send lives on the
 * assignment row, not in one instance's memory. Each claim below runs in its
 * own transaction, as two instances of the API would, on a real PostgreSQL
 * built by Liquibase.
 */
@Testcontainers
@org.springframework.context.annotation.Import({com.example.hms.service.sms.SmsDeliveryReceiptService.class,
    AssignmentActivationResendClaimPostgresIT.TestClock.class})
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class AssignmentActivationResendClaimPostgresIT {

    @org.springframework.boot.test.context.TestConfiguration
    static class TestClock {
        @org.springframework.context.annotation.Bean
        java.time.Clock receiptClock() {
            return java.time.Clock.systemUTC();
        }
    }

    @Autowired private com.example.hms.service.sms.SmsDeliveryReceiptService receipts;

    @Container
    @SuppressWarnings("resource")
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
        .withDatabaseName("hms_resend_claim")
        .withUsername("hms_test_user")
        .withPassword("hms_test_pass");

    @DynamicPropertySource
    static void realDatabase(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.hikari.connection-init-sql", () -> "SET lock_timeout = '3s'");
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "none");
        registry.add("spring.liquibase.enabled", () -> "true");
        registry.add("spring.sql.init.mode", () -> "never");
    }

    @Autowired private UserRoleHospitalAssignmentRepository repository;
    @Autowired private PlatformTransactionManager transactionManager;
    @PersistenceContext private EntityManager entityManager;

    private final List<UUID> saved = new ArrayList<>();
    private final List<UUID> hospitals = new ArrayList<>();

    @AfterEach
    void removeRows() {
        tx(() -> entityManager.createNativeQuery(
                "DELETE FROM security.user_role_hospital_assignment WHERE id IN (:ids)")
            .setParameter("ids", saved).executeUpdate());
        if (!hospitals.isEmpty()) {
            tx(() -> entityManager.createNativeQuery("DELETE FROM hospital.hospitals WHERE id IN (:ids)")
                .setParameter("ids", hospitals).executeUpdate());
        }
    }

    @Test
    void secondClaimWithinTheCooldownIsRefusedAcrossTransactions() {
        LocalDateTime now = LocalDateTime.now();
        UUID id = insert(false, "111111", now.minusHours(1));

        int first = claim(id, "222222", now);
        int second = claim(id, "333333", now.plusMinutes(1));

        assertThat(first).isEqualTo(1);
        assertThat(second).isZero();
        assertThat(code(id)).isEqualTo("222222");
    }

    @Test
    void claimAfterTheCooldownIssuesANewCodeEvenWhenTheOldOneHadExpired() {
        LocalDateTime now = LocalDateTime.now();
        // Registered three days ago and never activated: the 48 h code lapsed.
        UUID id = insert(false, "111111", now.minusDays(3));

        assertThat(claim(id, "444444", now)).isEqualTo(1);
        assertThat(code(id)).isEqualTo("444444");
        assertThat(claim(id, "555555", now.plusMinutes(6))).isEqualTo(1);
        assertThat(code(id)).isEqualTo("555555");
    }

    @Test
    void activeOrRevokedRowsAreNeverClaimed() {
        LocalDateTime now = LocalDateTime.now();
        UUID active = insert(true, "111111", now.minusDays(1));
        UUID revoked = insert(false, null, now.minusDays(1));

        assertThat(claim(active, "666666", now)).isZero();
        assertThat(claim(revoked, "777777", now)).isZero();
        assertThat(code(revoked)).isNull();
    }

    /**
     * QA D789 re-test: the public re-send rotated and sent the code of an
     * invitation to an archived hospital. The claim itself refuses a row at a
     * closed hospital (archived, pending purge, purged), and still takes one at
     * an active or suspended hospital and a global row.
     */
    @Test
    void aRowAtAClosedHospitalIsNeverClaimed() {
        LocalDateTime now = LocalDateTime.now();
        for (HospitalLifecycleState state : FacilityAssignmentGuard.CLOSED_STATES) {
            UUID row = insert(false, "111111", now.minusDays(1), hospital(state));
            assertThat(claim(row, "888888", now)).as(state.name()).isZero();
            assertThat(code(row)).as(state.name()).isEqualTo("111111");
        }
        UUID atActive = insert(false, "111111", now.minusDays(1), hospital(HospitalLifecycleState.ACTIVE));
        UUID atSuspended = insert(false, "111111", now.minusDays(1), hospital(HospitalLifecycleState.SUSPENDED));
        assertThat(claim(atActive, "999999", now)).isEqualTo(1);
        assertThat(claim(atSuspended, "999999", now)).isEqualTo(1);
        assertThat(code(atActive)).isEqualTo("999999");
    }

    @Test
    void deskCooldownUsesAcceptanceWhilePublicCooldownStillUsesTheAttempt() {
        UUID user = UUID.randomUUID();
        LocalDateTime now = LocalDateTime.now();
        UUID id = insert(false, "111111", now);
        try {
            tx(() -> {
                entityManager.createNativeQuery("""
                    INSERT INTO security.users (id, username, first_name, last_name, password_hash, email, phone_number,
                        is_active, is_deleted, force_password_change, created_at, updated_at)
                    VALUES (:id, :name, 'Test', 'Desk', 'fixture', :email, '+22670000000', false, false, false, now(), now())
                    """).setParameter("id", user).setParameter("name", user.toString())
                    .setParameter("email", user + "@example.test").executeUpdate();
                entityManager.createNativeQuery("UPDATE security.user_role_hospital_assignment SET user_id=:user WHERE id=:id")
                    .setParameter("user", user).setParameter("id", id).executeUpdate();
            });
            assertThat(claim(id, "222222", now.plusSeconds(1))).isZero();
            tx(() -> assertThat(repository.claimDeskActivationResend(id, "333333", now, now.minusMinutes(5),
                FacilityAssignmentGuard.CLOSED_STATES)).isOne());
            tx(() -> {
                entityManager.createNativeQuery("UPDATE security.user_role_hospital_assignment SET activation_sms_accepted_at=:at WHERE id=:id")
                    .setParameter("at", now).setParameter("id", id).executeUpdate();
            });
            tx(() -> assertThat(repository.claimDeskActivationResend(id, "444444", now.plusMinutes(1),
                now.minusMinutes(4), FacilityAssignmentGuard.CLOSED_STATES)).isZero());
        } finally {
            tx(() -> {
                entityManager.createNativeQuery("DELETE FROM security.user_role_hospital_assignment WHERE id=:id")
                    .setParameter("id", id).executeUpdate();
                entityManager.createNativeQuery("DELETE FROM security.users WHERE id=:id")
                    .setParameter("id", user).executeUpdate();
            });
        }
    }

    @Test
    void acceptedReceiptCommitsDuringActivationDelivery() {
        UUID id = insert(false, "111111", LocalDateTime.now());
        String messageId = UUID.randomUUID().toString();
        tx(() -> {
            assertThat(repository.lockActivationDelivery(id)).contains(id);
            receipts.recordAccepted("orange", messageId, "ACTIVATION", null, id, null);
            Number count = (Number) entityManager.createNativeQuery(
                    "select count(*) from platform.sms_delivery_receipts where assignment_id=:id")
                .setParameter("id", id).getSingleResult();
            assertThat(count.intValue()).isOne();
        });
    }

    @Test
    void deskCanReissueABurnedCodeButPublicResendCannot() {
        var now = LocalDateTime.now();
        UUID id = insert(false, null, now);
        assertThat(claim(id, "222222", now)).isZero();
        tx(() -> assertThat(repository.claimDeskActivationResend(id, "333333", now, now.minusMinutes(5),
            FacilityAssignmentGuard.CLOSED_STATES)).isOne());
        assertThat(code(id)).isEqualTo("333333");
    }

    private int claim(UUID id, String code, LocalDateTime at) {
        int[] result = {0};
        tx(() -> result[0] = repository.claimActivationResend(id, code, at, at.minusMinutes(5),
            FacilityAssignmentGuard.CLOSED_STATES));
        return result[0];
    }

    private UUID hospital(HospitalLifecycleState state) {
        UUID id = UUID.randomUUID();
        String code = "D789-" + id.toString().substring(0, 8);
        tx(() -> entityManager.createNativeQuery(
                "INSERT INTO hospital.hospitals (id, name, code, active, lifecycle_state, created_at, updated_at) "
                    + "VALUES (:id, :name, :code, TRUE, :state, NOW(), NOW())")
            .setParameter("id", id)
            .setParameter("name", "IT " + code)
            .setParameter("code", code)
            .setParameter("state", state.name())
            .executeUpdate());
        hospitals.add(id);
        return id;
    }

    private String code(UUID id) {
        Object[] out = {null};
        tx(() -> out[0] = entityManager.createNativeQuery(
                "SELECT confirmation_code FROM security.user_role_hospital_assignment WHERE id = :id")
            .setParameter("id", id).getSingleResult());
        return (String) out[0];
    }

    private UUID insert(boolean active, String code, LocalDateTime sentAt) {
        return insert(active, code, sentAt, null);
    }

    private UUID insert(boolean active, String code, LocalDateTime sentAt, UUID hospitalId) {
        UUID id = UUID.randomUUID();
        Timestamp stamp = Timestamp.valueOf(sentAt);
        tx(() -> {
            entityManager.createNativeQuery("SET LOCAL session_replication_role = replica").executeUpdate();
            entityManager.createNativeQuery(
                    "INSERT INTO security.user_role_hospital_assignment (id, user_id, role_id, hospital_id, "
                        + "is_active, assigned_at, created_at, updated_at, confirmation_code, confirmation_sent_at) "
                        + "VALUES (:id, :user, :role, CAST(:hospital AS uuid), :active, :at, :at, :at, :code, :at)")
                .setParameter("id", id)
                .setParameter("hospital", hospitalId == null ? null : hospitalId.toString())
                .setParameter("user", UUID.randomUUID())
                .setParameter("role", UUID.randomUUID())
                .setParameter("active", active)
                .setParameter("at", stamp)
                .setParameter("code", code)
                .executeUpdate();
        });
        saved.add(id);
        return id;
    }

    private void tx(Runnable work) {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> work.run());
    }
}

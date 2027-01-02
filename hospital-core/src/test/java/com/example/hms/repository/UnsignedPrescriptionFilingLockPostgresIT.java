package com.example.hms.repository;

import com.example.hms.enums.PrescriptionStatus;
import com.example.hms.model.Prescription;
import com.example.hms.service.InBasketService;
import com.example.hms.service.UnsignedPrescriptionFollowUp;
import com.example.hms.utility.RoleValidator;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.lang.reflect.InvocationTargetException;
import java.time.Clock;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * Review of #1955: when a visit closes, each of its unsigned prescriptions is read under its row lock before its
 * "to sign" task is filed. The orders used to be loaded first and locked afterwards in one transaction: a
 * signature committing in between changed the row's version, the locking read failed on it, and every task of the
 * visit was rolled back. Only the ids are listed now, and each order has a transaction of its own. The version
 * check belongs to the database and the persistence context, so it is shown on PostgreSQL.
 */
@Testcontainers
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@org.springframework.context.annotation.Import(com.example.hms.security.EncryptionKeyHolder.class)
@org.junit.jupiter.api.Timeout(180)
@DisplayName("Unsigned prescriptions at close: a signature between the listing and the lock fails nothing")
class UnsignedPrescriptionFilingLockPostgresIT {

    @Container
    @SuppressWarnings("resource")
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
        .withDatabaseName("hms_unsigned_rx_lock")
        .withUsername("hms_test_user")
        .withPassword("hms_test_pass");

    @DynamicPropertySource
    static void realDatabase(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "none");
        registry.add("spring.liquibase.enabled", () -> "true");
        registry.add("spring.sql.init.mode", () -> "never");
    }

    @Autowired private PrescriptionRepository prescriptions;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactions;

    private final UUID encounterId = UUID.randomUUID();
    private final UUID hospitalId = UUID.randomUUID();

    /**
     * One unsigned order of the visit. Only the lock and the version matter here, so its patient, prescriber and
     * visit are bare ids (no row behind them).
     */
    private UUID anUnsignedOrder(int minutesAgo) {
        UUID id = UUID.randomUUID();
        jdbc.execute((java.sql.Connection connection) -> {
            try (java.sql.Statement replica = connection.createStatement()) {
                // One connection for the role and the write: session_replication_role is per session.
                replica.execute("SET session_replication_role = replica");
                try (java.sql.PreparedStatement insert = connection.prepareStatement(
                        "INSERT INTO clinical.prescriptions (id, patient_id, staff_id, encounter_id, hospital_id, "
                        + "assignment_id, medication_name, refills_used, controlled_substance, inpatient_order, "
                        + "take_home, allergies_reviewed, interactions_reviewed, contraindications_reviewed, "
                        + "requires_cosign, pediatric_dose_review_required, status, version, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, 'Paracetamol', 0, false, false, false, false, false, false, "
                        + "false, false, 'PENDING_SIGNATURE', 0, now() - make_interval(mins => ?), now())")) {
                    insert.setObject(1, id);
                    insert.setObject(2, UUID.randomUUID());
                    insert.setObject(3, UUID.randomUUID());
                    insert.setObject(4, encounterId);
                    insert.setObject(5, hospitalId);
                    insert.setObject(6, UUID.randomUUID());
                    insert.setInt(7, minutesAgo);
                    insert.executeUpdate();
                } finally {
                    replica.execute("SET session_replication_role = origin");
                }
            }
            return null;
        });
        return id;
    }

    @Test
    @DisplayName("the order signed meanwhile is read signed under its lock, and the next order is still reached")
    void aSignatureBetweenTheListingAndTheLockFailsNothing() {
        UUID signedMeanwhile = anUnsignedOrder(10);
        UUID stillWaiting = anUnsignedOrder(5);
        Map<UUID, PrescriptionStatus> readUnderLock = new ConcurrentHashMap<>();
        AtomicBoolean signed = new AtomicBoolean();
        // The real repository, with one thing added: right after the visit's orders are listed, a signature of
        // the first one commits on another connection.
        PrescriptionRepository watched = mock(PrescriptionRepository.class, call -> {
            Object answer;
            try {
                answer = call.getMethod().invoke(prescriptions, call.getArguments());
            } catch (InvocationTargetException failure) {
                throw failure.getCause();
            }
            if ("findByIdForUpdate".equals(call.getMethod().getName())) {
                ((Optional<?>) answer).map(Prescription.class::cast)
                    .ifPresent(rx -> readUnderLock.put(rx.getId(), rx.getStatus()));
            } else if (signed.compareAndSet(false, true)) {
                CompletableFuture.runAsync(() -> jdbc.update(
                    "UPDATE clinical.prescriptions SET status = 'SIGNED', version = version + 1 WHERE id = ?",
                    signedMeanwhile)).join();
            }
            return answer;
        });
        InBasketService inBasket = mock(InBasketService.class);
        UnsignedPrescriptionFollowUp followUp = new UnsignedPrescriptionFollowUp(watched, inBasket,
            mock(InBasketItemRepository.class), mock(RoleValidator.class), transactions, Clock.systemDefaultZone());

        assertThatCode(() -> followUp.fileForVisit(encounterId)).doesNotThrowAnyException();

        assertThat(signed).as("the signature was committed during the filing").isTrue();
        assertThat(readUnderLock)
            .as("what each order's locking read saw")
            .containsEntry(signedMeanwhile, PrescriptionStatus.SIGNED)
            .containsEntry(stillWaiting, PrescriptionStatus.PENDING_SIGNATURE);
        verify(inBasket, never()).createItem(argThat(item -> signedMeanwhile.equals(item.getReferenceId())));
        assertThat(jdbc.queryForObject("SELECT status FROM clinical.prescriptions WHERE id = ?", String.class,
            stillWaiting)).as("the filing writes no order").isEqualTo("PENDING_SIGNATURE");
    }
}

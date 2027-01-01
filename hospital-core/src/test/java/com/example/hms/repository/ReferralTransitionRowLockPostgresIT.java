package com.example.hms.repository;

import com.example.hms.enums.ConsultationStatus;
import com.example.hms.enums.ObgynReferralStatus;
import com.example.hms.model.Consultation;
import com.example.hms.model.referral.ObgynReferral;
import jakarta.persistence.EntityManager;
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

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Review of #1945: two doctors who acknowledged the same submitted obstetric referral at once were both answered
 * with success, and the later save replaced the first doctor's name and plan. Every transition of an obstetric
 * referral and of a consultation request now reads the row through {@code findByIdForUpdate} before it checks the
 * status. On a real PostgreSQL built by Liquibase: the second acknowledgement WAITS for the first, then reads the
 * row as the first left it, so its own status check refuses it and the first doctor's plan stays.
 *
 * <p>The rows are written directly (their patient, hospital and staff are not what is tested), with the foreign
 * keys of that one seeding transaction switched off.
 */
@Testcontainers
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class ReferralTransitionRowLockPostgresIT {

    @Container
    @SuppressWarnings("resource")
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
        .withDatabaseName("hms_referral_lock")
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

    @Autowired private ObgynReferralRepository referrals;
    @Autowired private ConsultationRepository consultations;
    @Autowired private EntityManager entityManager;
    @Autowired private PlatformTransactionManager transactionManager;

    @Test
    void twoDoctorsAcknowledgeTheSameObstetricReferral_oneIsServedAndTheOtherRefused() throws Exception {
        // Written through the entity (its free text is stored as the mapping stores it), on references to a
        // patient, a hospital and a midwife that are not what is tested.
        UUID id = new TransactionTemplate(transactionManager).execute(status -> {
            entityManager.createNativeQuery("SET LOCAL session_replication_role = 'replica'").executeUpdate();
            ObgynReferral referral = ObgynReferral.builder()
                .patient(entityManager.getReference(com.example.hms.model.Patient.class, UUID.randomUUID()))
                .hospital(entityManager.getReference(com.example.hms.model.Hospital.class, UUID.randomUUID()))
                .midwife(entityManager.getReference(com.example.hms.model.User.class, UUID.randomUUID()))
                .careContext(com.example.hms.enums.ObgynReferralCareContext.INTRAPARTUM)
                .referralReason("reason")
                .urgency(com.example.hms.enums.ObgynReferralUrgency.URGENT)
                .transferType(com.example.hms.enums.ObgynTransferType.CONSULTATION)
                .status(ObgynReferralStatus.SUBMITTED)
                .build();
            entityManager.persist(referral);
            entityManager.flush();
            return referral.getId();
        });

        CountDownLatch firstHoldsTheLock = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        CompletableFuture<Boolean> first = CompletableFuture.supplyAsync(() -> acknowledgeReferral(id, "first plan", () -> {
            firstHoldsTheLock.countDown();
            await(releaseFirst);
        }));
        if (!firstHoldsTheLock.await(30, TimeUnit.SECONDS)) {
            // The first request ended before it held the row: say why.
            first.get(5, TimeUnit.SECONDS);
            throw new AssertionError("the first acknowledgement never held the row");
        }

        CompletableFuture<Boolean> second = CompletableFuture.supplyAsync(() -> acknowledgeReferral(id, "second plan", () -> { }));

        // The second acknowledgement waits while the first holds the row.
        Thread.sleep(1500);
        assertThat(second).isNotDone();

        releaseFirst.countDown();
        assertThat(first.get(30, TimeUnit.SECONDS)).as("the first doctor is served").isTrue();
        assertThat(second.get(30, TimeUnit.SECONDS)).as("the second reads the referral as acknowledged and is refused").isFalse();

        ObgynReferral after = new TransactionTemplate(transactionManager).execute(status -> {
            ObgynReferral row = referrals.findById(id).orElseThrow();
            row.getPlanSummary();
            return row;
        });
        assertThat(after.getStatus()).isEqualTo(ObgynReferralStatus.ACKNOWLEDGED);
        assertThat(after.getPlanSummary()).isEqualTo("first plan");
    }

    @Test
    void twoRequestsOnTheSameConsultation_theSecondWaitsAndReadsWhatTheFirstCommitted() throws Exception {
        UUID id = UUID.randomUUID();
        seed("""
            INSERT INTO clinical.consultations (id, created_at, updated_at, requested_at, patient_id, hospital_id,
                requesting_provider_id, specialty_requested, reason_for_consult, consultation_type, status, urgency)
            VALUES (?1, now(), now(), now(), ?2, ?3, ?4, 'Cardiology', 'reason', 'INPATIENT_CONSULT', 'REQUESTED',
                'URGENT')
            """, id);

        CountDownLatch firstHoldsTheLock = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        CompletableFuture<Void> first = CompletableFuture.runAsync(() ->
            new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
                Consultation row = consultations.findByIdForUpdate(id).orElseThrow();
                firstHoldsTheLock.countDown();
                await(releaseFirst);
                row.setStatus(ConsultationStatus.ACKNOWLEDGED);
                consultations.save(row);
            }));
        assertThat(firstHoldsTheLock.await(30, TimeUnit.SECONDS)).isTrue();

        CompletableFuture<ConsultationStatus> second = CompletableFuture.supplyAsync(() ->
            new TransactionTemplate(transactionManager).execute(status ->
                consultations.findByIdForUpdate(id).orElseThrow().getStatus()));

        Thread.sleep(1500);
        assertThat(second).isNotDone();

        releaseFirst.countDown();
        first.get(30, TimeUnit.SECONDS);
        assertThat(second.get(30, TimeUnit.SECONDS)).isEqualTo(ConsultationStatus.ACKNOWLEDGED);
    }

    /** One acknowledgement as the service makes it: the locked read, then the status check, then the write. */
    private boolean acknowledgeReferral(UUID id, String plan, Runnable whileHoldingTheRow) {
        try {
            new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
                ObgynReferral row = referrals.findByIdForUpdate(id).orElseThrow();
                whileHoldingTheRow.run();
                row.acknowledge(plan, null);
                referrals.save(row);
            });
            return true;
        } catch (IllegalStateException refused) {
            // The referral's own refusal of a status it cannot be acknowledged from; anything else is a failure.
            if (!"referral.r7.wrongStatus".equals(refused.getMessage())) {
                throw refused;
            }
            return false;
        }
    }

    private void seed(String insert, UUID id) {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            entityManager.createNativeQuery("SET LOCAL session_replication_role = 'replica'").executeUpdate();
            entityManager.createNativeQuery(insert)
                .setParameter(1, id)
                .setParameter(2, UUID.randomUUID())
                .setParameter(3, UUID.randomUUID())
                .setParameter(4, UUID.randomUUID())
                .executeUpdate();
        });
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(30, TimeUnit.SECONDS)) {
                throw new IllegalStateException("not released");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}

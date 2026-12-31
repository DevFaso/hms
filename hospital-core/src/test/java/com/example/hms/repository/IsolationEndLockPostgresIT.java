package com.example.hms.repository;

import com.example.hms.model.IsolationPrecaution;
import com.example.hms.model.Patient;
import com.example.hms.service.IsolationAtStayEnd;
import org.junit.jupiter.api.BeforeEach;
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
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Review of #1944: a stay that closes ends the isolation precautions in force, and a clinician can lift one by
 * hand at the same moment. Read without a lock, each saw the row in force and the one that committed second wrote
 * its clinician, reason and time over the other's. Both now read the row under its row lock
 * ({@link IsolationPrecautionRepository#findByIdForUpdate} and
 * {@link IsolationPrecautionRepository#findActiveForPatientAtHospitalForUpdate}). That is a property of the
 * database, so it is shown on PostgreSQL, in both orders.
 */
@Testcontainers
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@org.springframework.context.annotation.Import(com.example.hms.security.EncryptionKeyHolder.class)
@org.junit.jupiter.api.Timeout(180)
@DisplayName("Isolation end lock: a closing stay and a lift by hand never write over each other")
class IsolationEndLockPostgresIT {

    private static final String BY_HAND = "Negative result";

    @Container
    @SuppressWarnings("resource")
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
        .withDatabaseName("hms_isolation_lock")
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

    @Autowired private IsolationPrecautionRepository precautions;
    @Autowired private AdmissionRepository admissions;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactions;
    @Autowired private jakarta.persistence.EntityManager entityManager;

    private UUID precautionId;
    private UUID patientId;
    private UUID hospitalId;

    /** One precaution in force. Only the lock and the end matter here, so the patient and hospital are bare ids. */
    @BeforeEach
    void aPrecautionInForce() {
        jdbc.execute("ALTER TABLE clinical.isolation_precautions DISABLE TRIGGER ALL");
        precautionId = UUID.randomUUID();
        patientId = UUID.randomUUID();
        hospitalId = UUID.randomUUID();
        jdbc.update("""
            INSERT INTO clinical.isolation_precautions
                (id, hospital_id, patient_id, precaution_type, reason, started_at, created_at, updated_at)
            VALUES (?, ?, ?, 'DROPLET', 'x', now() - interval '1 day', now(), now())
            """, precautionId, hospitalId, patientId);
    }

    @Test
    @DisplayName("lifted by hand first: the closing stay waits, finds nothing in force and keeps the clinician's lift")
    void aCloseThatComesSecondKeepsTheLiftByHand() throws Exception {
        TransactionTemplate tx = new TransactionTemplate(transactions);
        IsolationAtStayEnd atStayEnd = new IsolationAtStayEnd(precautions, admissions);
        LocalDateTime liftedAt = LocalDateTime.now().minusMinutes(5).truncatedTo(ChronoUnit.SECONDS);
        CountDownLatch firstHoldsTheLock = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Boolean> byHand = pool.submit(() -> tx.execute(status -> {
                IsolationPrecaution row = precautions.findByIdForUpdate(precautionId).orElseThrow();
                boolean inForce = row.isActive();
                row.setEndedAt(liftedAt);
                row.setDiscontinuationReason(BY_HAND);
                precautions.saveAndFlush(row);
                firstHoldsTheLock.countDown();
                // Until the closing stay is really blocked on the row, not merely about to ask for it.
                org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(30))
                    .until(() -> waitingForARowLock() > 0);
                return inForce;
            }));
            Future<Integer> byTheStay = pool.submit(() -> {
                awaitQuietly(firstHoldsTheLock);
                return tx.execute(status -> atStayEnd.endForPatientLeaving(patient(), hospitalId, null));
            });

            assertThat(byHand.get(60, TimeUnit.SECONDS)).isTrue();
            assertThat(byTheStay.get(60, TimeUnit.SECONDS)).as("precautions the closing stay ended").isZero();
        } finally {
            pool.shutdownNow();
        }

        // Read back the way it was written, so the two times are in the same zone.
        IsolationPrecaution after = precautions.findById(precautionId).orElseThrow();
        assertThat(after.getDiscontinuationReason()).as("the clinician's reason").isEqualTo(BY_HAND);
        assertThat(after.getEndedAt()).as("the clinician's time").isEqualTo(liftedAt);
    }

    @Test
    @DisplayName("ended by the stay first: the lift by hand waits, then reads the row already ended")
    void aLiftThatComesSecondReadsTheEndTheStayWrote() throws Exception {
        TransactionTemplate tx = new TransactionTemplate(transactions);
        IsolationAtStayEnd atStayEnd = new IsolationAtStayEnd(precautions, admissions);
        CountDownLatch firstHoldsTheLock = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Integer> byTheStay = pool.submit(() -> tx.execute(status -> {
                int ended = atStayEnd.endForPatientLeaving(patient(), hospitalId, null);
                precautions.flush();
                firstHoldsTheLock.countDown();
                org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(30))
                    .until(() -> waitingForARowLock() > 0);
                return ended;
            }));
            Future<Boolean> byHand = pool.submit(() -> {
                awaitQuietly(firstHoldsTheLock);
                // What IsolationServiceImpl#discontinuePrecaution does: read under the lock, refuse when ended.
                return tx.execute(status -> precautions.findByIdForUpdate(precautionId).orElseThrow().isActive());
            });

            assertThat(byTheStay.get(60, TimeUnit.SECONDS)).isOne();
            assertThat(byHand.get(60, TimeUnit.SECONDS)).as("still in force when the lift by hand read it").isFalse();
        } finally {
            pool.shutdownNow();
        }

        Map<String, Object> row = row();
        assertThat(row.get("ended_at")).as("ended by the stay").isNotNull();
        assertThat(row.get("discontinuation_reason")).as("the stay's reason").isNotNull();
    }

    /**
     * Review of #1944: a precaution ordered while the stay closes. Ordering takes the stay's row lock first
     * ({@code IsolationServiceImpl#startPrecaution}); the closing stay takes it too, so it waits for the order
     * to commit and then ends that precaution with the others. Without the shared lock the closure read the
     * rows in force before the new one was committed, and the new one outlived the stay.
     */
    @Test
    @DisplayName("ordered while the stay closes: the closure waits for the order and ends the new precaution too")
    void aPrecautionOrderedWhileTheStayClosesIsEndedWithIt() throws Exception {
        UUID stay = aStay("ACTIVE", "now() - interval '2 days'");
        TransactionTemplate tx = new TransactionTemplate(transactions);
        IsolationAtStayEnd atStayEnd = new IsolationAtStayEnd(precautions, admissions);
        CountDownLatch orderHoldsTheLock = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<String> order = pool.submit(() -> tx.execute(status -> {
                // What startPrecaution does: the stay's lock, its status judged, then the insert.
                String read = admissions.lockStatusById(stay).orElseThrow();
                jdbc.update("""
                    INSERT INTO clinical.isolation_precautions
                        (id, hospital_id, patient_id, admission_id, precaution_type, reason, started_at,
                         created_at, updated_at)
                    VALUES (?, ?, ?, ?, 'CONTACT', 'x', now() - interval '1 day', now(), now())
                    """, UUID.randomUUID(), hospitalId, patientId, stay);
                orderHoldsTheLock.countDown();
                org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(30))
                    .until(() -> waitingForARowLock() > 0);
                return read;
            }));
            Future<Integer> closure = pool.submit(() -> {
                awaitQuietly(orderHoldsTheLock);
                return tx.execute(status -> {
                    com.example.hms.model.Hospital hospital = new com.example.hms.model.Hospital();
                    hospital.setId(hospitalId);
                    com.example.hms.model.Admission closing = new com.example.hms.model.Admission();
                    closing.setId(stay);
                    closing.setPatient(patient());
                    closing.setHospital(hospital);
                    closing.setStatus(com.example.hms.enums.AdmissionStatus.DISCHARGED);
                    return atStayEnd.end(closing);
                });
            });

            assertThat(order.get(60, TimeUnit.SECONDS)).isEqualTo("ACTIVE");
            assertThat(closure.get(60, TimeUnit.SECONDS)).as("precautions the closing stay ended").isEqualTo(2);
        } finally {
            pool.shutdownNow();
        }

        Integer stillInForce = jdbc.queryForObject(
            "SELECT count(*) FROM clinical.isolation_precautions WHERE patient_id = ? AND ended_at IS NULL",
            Integer.class, patientId);
        assertThat(stillInForce).as("precautions that outlived the stay").isZero();
    }

    /**
     * Review of #1944: the patient has a cancelled stay dated later than the open one (a readmission backdated
     * before it), and a precaution is ordered with no stay named. Ordering locked the most recently dated stay
     * only, the cancelled one, so the closure of the open stay did not wait and the new precaution outlived
     * it. The order runs the service's own locking ({@code IsolationServiceImpl.lockStays}).
     */
    @Test
    @DisplayName("ordered with no stay named, a later-dated cancelled stay on file: the open stay is the one locked")
    void anOrderWithNoStayNamedLocksTheOpenStayBehindALaterDatedCancelledOne() throws Exception {
        UUID open = aStay("ACTIVE", "now() - interval '2 days'");
        aStay("CANCELLED", "now() - interval '1 hour'");
        TransactionTemplate tx = new TransactionTemplate(transactions);
        IsolationAtStayEnd atStayEnd = new IsolationAtStayEnd(precautions, admissions);
        CountDownLatch orderHoldsTheLock = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Boolean> order = pool.submit(() -> tx.execute(status -> {
                com.example.hms.service.impl.IsolationServiceImpl.lockStays(admissions, patientId, hospitalId, null);
                jdbc.update("""
                    INSERT INTO clinical.isolation_precautions
                        (id, hospital_id, patient_id, precaution_type, reason, started_at, created_at, updated_at)
                    VALUES (?, ?, ?, 'CONTACT', 'x', now() - interval '1 day', now(), now())
                    """, UUID.randomUUID(), hospitalId, patientId);
                orderHoldsTheLock.countDown();
                org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(30))
                    .until(() -> waitingForARowLock() > 0);
                return true;
            }));
            Future<Integer> closure = pool.submit(() -> {
                awaitQuietly(orderHoldsTheLock);
                return tx.execute(status -> {
                    com.example.hms.model.Hospital hospital = new com.example.hms.model.Hospital();
                    hospital.setId(hospitalId);
                    com.example.hms.model.Admission closing = new com.example.hms.model.Admission();
                    closing.setId(open);
                    closing.setPatient(patient());
                    closing.setHospital(hospital);
                    closing.setStatus(com.example.hms.enums.AdmissionStatus.DISCHARGED);
                    return atStayEnd.end(closing);
                });
            });

            assertThat(order.get(60, TimeUnit.SECONDS)).isTrue();
            assertThat(closure.get(60, TimeUnit.SECONDS)).as("precautions the closing stay ended").isEqualTo(2);
        } finally {
            pool.shutdownNow();
        }

        Integer stillInForce = jdbc.queryForObject(
            "SELECT count(*) FROM clinical.isolation_precautions WHERE patient_id = ? AND ended_at IS NULL",
            Integer.class, patientId);
        assertThat(stillInForce).as("precautions that outlived the stay").isZero();
    }

    /**
     * QA r127: the same stays (an open one backdated before a later-dated cancelled one), a precaution ordered
     * while a discharge request is approved. The approval locked the open stay, and only later, to end the
     * precautions, the most recently dated one (the cancelled stay); the order takes both in id order. With the
     * cancelled stay's id the lower, the order held it and waited for the open stay while the approval held the
     * open stay and waited for the cancelled one: PostgreSQL ended one of them as a deadlock. The approval now
     * takes the same rows in the same order before anything else ({@code lockStaysOfDischarge}), so the order
     * waits for it at its first row and both finish.
     */
    @Test
    @DisplayName("approved while a precaution is ordered, a later-dated cancelled stay on file: neither is a deadlock victim")
    void anApprovalAndAnOrderTakeTheSameStaysInTheSameOrder() throws Exception {
        // The cancelled stay sorts first, so the order asks for it before the open one. Java compares UUIDs as
        // signed numbers (the order both paths sort in): 8000… is the lowest, 7fff… the highest.
        UUID cancelled = UUID.fromString("80000000-0000-4000-8000-" + String.format("%012x", System.nanoTime() & 0xffffffffffL));
        UUID open = UUID.fromString("7fffffff-ffff-4fff-8fff-" + cancelled.toString().substring(24));
        assertThat(cancelled).as("the cancelled stay is locked first").isLessThan(open);
        aStay(open, "ACTIVE", "now() - interval '2 days'");
        aStay(cancelled, "CANCELLED", "now() - interval '1 hour'");
        TransactionTemplate tx = new TransactionTemplate(transactions);
        IsolationAtStayEnd atStayEnd = new IsolationAtStayEnd(precautions, admissions);
        CountDownLatch approvalHoldsItsLocks = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Integer> approval = pool.submit(() -> tx.execute(status -> {
                // What DischargeApprovalServiceImpl#approve does: its stays' locks, then the precautions ended.
                com.example.hms.service.DischargeApprovalServiceImpl.lockStaysOfDischarge(admissions, patientId, hospitalId);
                approvalHoldsItsLocks.countDown();
                org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(30))
                    .until(() -> waitingForARowLock() > 0);
                return atStayEnd.endForPatientLeaving(patient(), hospitalId, null);
            }));
            Future<Boolean> order = pool.submit(() -> {
                awaitQuietly(approvalHoldsItsLocks);
                return tx.execute(status -> {
                    com.example.hms.service.impl.IsolationServiceImpl.lockStays(admissions, patientId, hospitalId, null);
                    return true;
                });
            });

            assertThat(approval.get(60, TimeUnit.SECONDS)).as("precautions the approved discharge ended").isOne();
            assertThat(order.get(60, TimeUnit.SECONDS)).as("the order got its locks once the approval committed").isTrue();
        } finally {
            pool.shutdownNow();
        }
    }

    /**
     * Running-app check of #1948: a request approved while its stay is discharged directly was a database
     * deadlock in 10 rounds of 12. The closing stay holds its row lock and then closes the pending request
     * ({@code DischargeRequestsAtStayEnd}); the approval wrote the request first and asked for the stay's lock
     * afterwards. Every decision on a request now takes the stays' locks first
     * ({@code DischargeApprovalServiceImpl#lockStaysOfDischarge}, then the request is read again): the approval
     * waits for the discharge, finds the request closed and writes nothing. Shown on PostgreSQL, with the very
     * locking code of both sides and the rows each then writes.
     */
    @Test
    @DisplayName("approved while the stay is discharged directly: the approval waits, neither is a deadlock victim")
    void anApprovalAndADirectDischargeTakeTheStayBeforeTheRequest() throws Exception {
        UUID stay = aStay("ACTIVE", "now() - interval '2 days'");
        UUID request = aPendingRequest();
        TransactionTemplate tx = new TransactionTemplate(transactions);
        CountDownLatch dischargeHoldsTheStay = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Integer> discharge = pool.submit(() -> tx.execute(status -> {
                // What a direct discharge does: the stay's lock, then the request the stay leaves without an object.
                admissions.lockStatusById(stay);
                dischargeHoldsTheStay.countDown();
                org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(30))
                    .until(() -> waitingForARowLock() > 0);
                return entityManager.createNativeQuery("""
                    UPDATE clinical.discharge_approvals SET status = 'CANCELLED', resolved_at = now()
                     WHERE id = :id AND status = 'PENDING'
                    """).setParameter("id", request).executeUpdate();
            }));
            Future<Integer> approval = pool.submit(() -> {
                awaitQuietly(dischargeHoldsTheStay);
                return tx.execute(status -> {
                    // What DischargeApprovalServiceImpl#approve does: the stays' locks, the request read again
                    // (here: written only if still pending), and only then the request.
                    com.example.hms.service.DischargeApprovalServiceImpl.lockStaysOfDischarge(admissions, patientId, hospitalId);
                    return entityManager.createNativeQuery("""
                        UPDATE clinical.discharge_approvals SET status = 'APPROVED', approved_at = now()
                         WHERE id = :id AND status = 'PENDING'
                        """).setParameter("id", request).executeUpdate();
                });
            });

            assertThat(discharge.get(60, TimeUnit.SECONDS)).as("requests the closing stay closed").isOne();
            assertThat(approval.get(60, TimeUnit.SECONDS)).as("requests the late approval wrote").isZero();
        } finally {
            pool.shutdownNow();
        }
        assertThat(jdbc.queryForObject("SELECT status FROM clinical.discharge_approvals WHERE id = ?", String.class, request))
            .isEqualTo("CANCELLED");
    }

    /**
     * QA r128: a discharge requested while the stay is discharged directly. The request read the open stays
     * without their locks: the stay was still open to it, the closing stay found no pending request to close, and
     * the request saved afterwards stayed pending, on a closed stay, and blocked the patient's next one. The
     * request now runs {@code DischargeApprovalServiceImpl#lockAndReadStaysToEnd}: it waits for the discharge
     * and then reads no open stay, so nothing is saved.
     */
    @Test
    @DisplayName("requested while the stay is discharged directly: the request waits, then finds no stay to end")
    void aRequestMadeWhileTheStayClosesWaitsAndIsRefused() throws Exception {
        UUID stay = aStay("ACTIVE", "now() - interval '2 days'");
        TransactionTemplate tx = new TransactionTemplate(transactions);
        CountDownLatch dischargeHoldsTheStay = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Integer> discharge = pool.submit(() -> tx.execute(status -> {
                // What a closing stay does: its lock, its status, then the pending requests it leaves behind.
                admissions.lockStatusById(stay);
                entityManager.createNativeQuery("UPDATE public.admissions SET status = 'DISCHARGED' WHERE id = :id")
                    .setParameter("id", stay).executeUpdate();
                int closed = closePendingRequests();
                dischargeHoldsTheStay.countDown();
                org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(30))
                    .until(() -> waitingForARowLock() > 0);
                return closed;
            }));
            Future<Integer> request = pool.submit(() -> {
                awaitQuietly(dischargeHoldsTheStay);
                return tx.execute(status -> {
                    // What DischargeApprovalServiceImpl#requestDischarge does: the stays read under their locks,
                    // and a request saved only when one is open.
                    int open = com.example.hms.service.DischargeApprovalServiceImpl
                        .lockAndReadStaysToEnd(admissions, patientId, hospitalId).size();
                    if (open > 0) {
                        entityManager.createNativeQuery(pendingRequestInsert(UUID.randomUUID())).executeUpdate();
                    }
                    return open;
                });
            });

            assertThat(discharge.get(60, TimeUnit.SECONDS)).as("requests the closing stay found to close").isZero();
            assertThat(request.get(60, TimeUnit.SECONDS)).as("stays still open when the request read them").isZero();
        } finally {
            pool.shutdownNow();
        }
        assertThat(pendingRequests()).as("requests left pending on a closed stay").isZero();
    }

    /**
     * QA r128: the other order, and a stay closed by a death, which took no lock of its own before its pending
     * requests were read. The request holds the stay's lock until it commits; the closing stay
     * ({@code DischargeRequestsAtStayEnd#lockClosingStay}) waits for it, then reads the request and closes it.
     */
    @Test
    @DisplayName("a stay closed while a request is being saved: the closure waits, then closes that request")
    void aStayClosedWhileARequestIsSavedWaitsAndClosesIt() throws Exception {
        UUID stay = aStay("ACTIVE", "now() - interval '2 days'");
        jdbc.execute("ALTER TABLE clinical.discharge_approvals DISABLE TRIGGER ALL");
        TransactionTemplate tx = new TransactionTemplate(transactions);
        CountDownLatch requestHoldsTheStay = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Integer> request = pool.submit(() -> tx.execute(status -> {
                int open = com.example.hms.service.DischargeApprovalServiceImpl
                    .lockAndReadStaysToEnd(admissions, patientId, hospitalId).size();
                entityManager.createNativeQuery(pendingRequestInsert(UUID.randomUUID())).executeUpdate();
                requestHoldsTheStay.countDown();
                org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(30))
                    .until(() -> waitingForARowLock() > 0);
                return open;
            }));
            Future<Integer> death = pool.submit(() -> {
                awaitQuietly(requestHoldsTheStay);
                return tx.execute(status -> {
                    com.example.hms.model.Admission closing = new com.example.hms.model.Admission();
                    closing.setId(stay);
                    closing.setStatus(com.example.hms.enums.AdmissionStatus.DECEASED);
                    com.example.hms.service.DischargeRequestsAtStayEnd.lockClosingStay(admissions, closing);
                    return closePendingRequests();
                });
            });

            assertThat(request.get(60, TimeUnit.SECONDS)).as("stays open when the request read them").isOne();
            assertThat(death.get(60, TimeUnit.SECONDS)).as("requests the closing stay closed").isOne();
        } finally {
            pool.shutdownNow();
        }
        assertThat(pendingRequests()).as("requests left pending on a closed stay").isZero();
    }

    /** What {@code DischargeRequestsAtStayEnd} does to the patient's pending requests, as one statement. */
    private int closePendingRequests() {
        return entityManager.createNativeQuery("""
            UPDATE clinical.discharge_approvals SET status = 'CANCELLED', resolved_at = now()
             WHERE patient_id = :patient AND hospital_id = :hospital AND status = 'PENDING'
            """).setParameter("patient", patientId).setParameter("hospital", hospitalId).executeUpdate();
    }

    private int pendingRequests() {
        Integer pending = jdbc.queryForObject(
            "SELECT count(*) FROM clinical.discharge_approvals WHERE patient_id = ? AND status = 'PENDING'",
            Integer.class, patientId);
        return pending == null ? 0 : pending;
    }

    /** One pending discharge request of the patient. Only its row and status matter: the rest is filler. */
    private UUID aPendingRequest() {
        jdbc.execute("ALTER TABLE clinical.discharge_approvals DISABLE TRIGGER ALL");
        UUID request = UUID.randomUUID();
        jdbc.execute(pendingRequestInsert(request));
        return request;
    }

    /** The insert of one pending request, for a caller that runs it in its own transaction. */
    private String pendingRequestInsert(UUID request) {
        java.util.List<String> columns = new java.util.ArrayList<>(java.util.List.of("id", "status", "patient_id", "hospital_id"));
        java.util.List<String> values = new java.util.ArrayList<>(java.util.List.of(
            "'" + request + "'", "'PENDING'", "'" + patientId + "'", "'" + hospitalId + "'"));
        for (Map<String, Object> column : jdbc.queryForList("""
            SELECT column_name, data_type FROM information_schema.columns
             WHERE table_schema = 'clinical' AND table_name = 'discharge_approvals'
               AND is_nullable = 'NO' AND column_default IS NULL
               AND column_name NOT IN ('id', 'status', 'patient_id', 'hospital_id')
            """)) {
            String type = String.valueOf(column.get("data_type"));
            columns.add(String.valueOf(column.get("column_name")));
            if (type.equals("uuid")) {
                values.add("'" + UUID.randomUUID() + "'");
            } else if (type.startsWith("timestamp") || type.equals("date")) {
                values.add("now()");
            } else if (type.equals("boolean")) {
                values.add("false");
            } else if (type.startsWith("character") || type.equals("text")) {
                values.add("'x'");
            } else {
                values.add("0");
            }
        }
        return "INSERT INTO clinical.discharge_approvals (" + String.join(", ", columns) + ") VALUES ("
            + String.join(", ", values) + ")";
    }

    /**
     * Running-app check of #1949: a death recorded while the stay is discharged. The death had read the stay open,
     * waited for the discharge, and then closed it as deceased over the discharge's disposition and summary. It now
     * runs {@code MortalityServiceImpl#openStaysUnderTheirLocks}: it waits for the discharge, reads the stay again
     * and finds it closed, so the discharge stands as when the death is recorded the day after.
     */
    @Test
    @DisplayName("a death recorded while the stay is discharged: the death waits, reads the stay again and leaves the discharge as it is")
    void aDeathRecordedWhileTheStayIsDischargedLeavesTheDischarge() throws Exception {
        UUID stay = aStay("ACTIVE", "now() - interval '2 days'");
        TransactionTemplate tx = new TransactionTemplate(transactions);
        CountDownLatch deathReadTheStay = new CountDownLatch(1);
        CountDownLatch dischargeHoldsTheStay = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Integer> death = pool.submit(() -> tx.execute(status -> {
                // The death's transaction has begun, and sees the stay open, before the discharge commits.
                assertThat(jdbc.queryForObject("SELECT status FROM public.admissions WHERE id = ?", String.class,
                    stay)).isEqualTo("ACTIVE");
                deathReadTheStay.countDown();
                awaitQuietly(dischargeHoldsTheStay);
                // What MortalityServiceImpl#closeAdmissions does: only the stays this returns are closed as deceased.
                java.util.List<UUID> toClose = com.example.hms.service.impl.MortalityServiceImpl
                    .openStayIdsUnderTheirLocks(admissions, patientId, hospitalId);
                for (UUID open : toClose) {
                    entityManager.createNativeQuery("UPDATE public.admissions SET status = 'DECEASED' WHERE id = :id")
                        .setParameter("id", open).executeUpdate();
                }
                return toClose.size();
            }));
            Future<Integer> discharge = pool.submit(() -> {
                awaitQuietly(deathReadTheStay);
                return tx.execute(status -> {
                    admissions.lockStatusById(stay);
                    int closed = entityManager.createNativeQuery("""
                        UPDATE public.admissions SET status = 'DISCHARGED', discharge_disposition = 'HOME',
                               discharge_summary = 'r128' WHERE id = :id
                        """).setParameter("id", stay).executeUpdate();
                    dischargeHoldsTheStay.countDown();
                    org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(30))
                        .until(() -> waitingForARowLock() > 0);
                    return closed;
                });
            });

            assertThat(discharge.get(60, TimeUnit.SECONDS)).isOne();
            assertThat(death.get(60, TimeUnit.SECONDS)).as("stays the death still found open").isZero();
        } finally {
            pool.shutdownNow();
        }
        assertThat(jdbc.queryForMap(
            "SELECT status, discharge_disposition, discharge_summary FROM public.admissions WHERE id = ?", stay))
            .as("one outcome, the discharge's: never deceased with a discharge home")
            .containsEntry("status", "DISCHARGED").containsEntry("discharge_disposition", "HOME")
            .containsEntry("discharge_summary", "r128");
    }

    /** One stay of the patient. Only its lock, status and date matter, so its other required columns get filler. */
    private UUID aStay(String stayStatus, String admittedAt) {
        return aStay(UUID.randomUUID(), stayStatus, admittedAt);
    }

    private UUID aStay(UUID stay, String stayStatus, String admittedAt) {
        jdbc.execute("ALTER TABLE public.admissions DISABLE TRIGGER ALL");
        java.util.List<String> columns = new java.util.ArrayList<>(
            java.util.List.of("id", "status", "patient_id", "hospital_id", "admission_date_time"));
        java.util.List<String> values = new java.util.ArrayList<>(java.util.List.of(
            "'" + stay + "'", "'" + stayStatus + "'", "'" + patientId + "'", "'" + hospitalId + "'", admittedAt));
        for (Map<String, Object> column : jdbc.queryForList("""
            SELECT column_name, data_type FROM information_schema.columns
             WHERE table_schema = 'public' AND table_name = 'admissions'
               AND is_nullable = 'NO' AND column_default IS NULL
               AND column_name NOT IN ('id', 'status', 'patient_id', 'hospital_id', 'admission_date_time')
            """)) {
            String name = String.valueOf(column.get("column_name"));
            String type = String.valueOf(column.get("data_type"));
            columns.add(name);
            if (name.equals("admission_type")) {
                values.add("'EMERGENCY'");
            } else if (name.equals("acuity_level")) {
                values.add("'LEVEL_1_MINIMAL'");
            } else if (type.equals("uuid")) {
                values.add("'" + UUID.randomUUID() + "'");
            } else if (type.startsWith("timestamp") || type.equals("date")) {
                values.add("now()");
            } else if (type.equals("boolean")) {
                values.add("false");
            } else if (type.startsWith("character") || type.equals("text")) {
                values.add("'x'");
            } else {
                values.add("0");
            }
        }
        jdbc.execute("INSERT INTO public.admissions (" + String.join(", ", columns) + ") VALUES ("
            + String.join(", ", values) + ")");
        return stay;
    }

    private Patient patient() {
        Patient patient = new Patient();
        patient.setId(patientId);
        return patient;
    }

    private Map<String, Object> row() {
        return jdbc.queryForMap(
            "SELECT ended_at, discontinuation_reason FROM clinical.isolation_precautions WHERE id = ?", precautionId);
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            if (!latch.await(60, TimeUnit.SECONDS)) {
                throw new IllegalStateException("the other transaction never arrived");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(interrupted);
        }
    }

    /** Sessions waiting for a lock somebody else holds, as PostgreSQL itself reports them. */
    private int waitingForARowLock() {
        Integer waiting = jdbc.queryForObject("SELECT count(*) FROM pg_locks WHERE NOT granted", Integer.class);
        return waiting == null ? 0 : waiting;
    }
}

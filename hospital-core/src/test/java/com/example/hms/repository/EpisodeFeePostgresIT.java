package com.example.hms.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.hms.exception.BusinessException;
import com.example.hms.model.BillingInvoice;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.service.billing.ConsultationFeeDecision;
import com.example.hms.service.billing.EmergencyEpisodeConsultation;
import com.example.hms.service.billing.EpisodeFeeGuard;
import com.example.hms.service.billing.HospitalBillingPolicyService;
import com.example.hms.service.billing.TariffResolver;
import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Review of #1775 on PostgreSQL built by Liquibase (V742): the consultation fee of an episode is billed once, and never
 * lost: two admissions the same day are two episodes, and the invoice a stay relied on is not cancelled, whichever of
 * the two runs first.
 */
@Testcontainers
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({com.example.hms.security.EncryptionKeyHolder.class, ConsultationFeeDecision.class,
    EmergencyEpisodeConsultation.class, EpisodeFeeGuard.class})
@org.junit.jupiter.api.Timeout(180)
class EpisodeFeePostgresIT {

    @Container
    @SuppressWarnings("resource")
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
        .withDatabaseName("hms_episode_fee")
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

    @Autowired private ConsultationFeeDecision decision;
    @Autowired private EpisodeFeeGuard guard;
    @Autowired private EncounterRepository encounters;
    @Autowired private BillingInvoiceRepository invoices;
    @Autowired private InvoiceItemRepository items;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactions;

    @MockitoBean private AuditEventLogService audit;
    @MockitoBean private HospitalBillingPolicyService billingPolicy;
    @MockitoBean private TariffResolver tariffResolver;

    private final LocalDateTime today = LocalDateTime.now().toLocalDate().atStartOfDay();
    private UUID hospital;
    private UUID patient;
    private UUID staff;
    private UUID assignment;

    @BeforeEach
    void seed() {
        hospital = UUID.randomUUID();
        patient = UUID.randomUUID();
        staff = UUID.randomUUID();
        assignment = UUID.randomUUID();
        UUID user = UUID.randomUUID();
        seeded(() -> {
            jdbc.update("""
                INSERT INTO hospital.hospitals (id, code, name, active, created_at, updated_at)
                VALUES (?, ?, 'Hopital Test', true, now(), now())
                """, hospital, "FEE-" + tag(hospital));
            jdbc.update("""
                INSERT INTO clinical.patients (id, user_id, first_name, last_name, date_of_birth, phone_number_primary,
                    is_active, created_at, updated_at)
                VALUES (?, ?, 'Awa', 'Fixture', DATE '1990-06-15', ?, true, now(), now())
                """, patient, UUID.randomUUID(), "+226 70 " + tag(patient));
            jdbc.update("""
                INSERT INTO hospital.staff (id, user_id, hospital_id, assignment_id, active, employment_type, job_title,
                    created_at, updated_at)
                VALUES (?, ?, ?, ?, true, 'FULL_TIME', 'PHYSICIAN', now(), now())
                """, staff, user, hospital, assignment);
        });
    }

    private static String tag(UUID id) {
        return id.toString().substring(0, 8);
    }

    /** Rows whose foreign keys say nothing here are written with the constraint triggers off. */
    private void seeded(Runnable inserts) {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            jdbc.execute("SET LOCAL session_replication_role = replica");
            inserts.run();
        });
    }

    private UUID visit(UUID admission, LocalDateTime began, LocalDateTime closed) {
        UUID id = UUID.randomUUID();
        seeded(() -> jdbc.update("""
            INSERT INTO clinical.encounters (id, patient_id, staff_id, hospital_id, assignment_id, encounter_type,
                encounter_date, status, checkout_timestamp, admission_id, code, version, created_at, updated_at)
            VALUES (?, ?, ?, ?, ?, 'OUTPATIENT', ?, 'COMPLETED', ?, ?, ?, 0, ?, ?)
            """, id, patient, staff, hospital, assignment, began, closed, admission, "ENC-" + tag(id), began, began));
        return id;
    }

    private UUID admission(LocalDateTime admitted, LocalDateTime discharged) {
        UUID id = UUID.randomUUID();
        seeded(() -> jdbc.update("""
            INSERT INTO public.admissions (id, patient_id, hospital_id, admitting_provider_id, admission_type, status,
                acuity_level, admission_date_time, actual_discharge_date_time, chief_complaint, created_at, updated_at)
            VALUES (?, ?, ?, ?, 'EMERGENCY', 'DISCHARGED', 'LEVEL_3_MAJOR', ?, ?, 'Test', ?, ?)
            """, id, patient, hospital, staff, admitted, discharged, admitted, admitted));
        return id;
    }

    /** A draft with one consultation line. */
    private UUID bill(UUID visit) {
        UUID id = UUID.randomUUID();
        seeded(() -> {
            jdbc.update("""
                INSERT INTO billing.billing_invoices (id, patient_id, hospital_id, encounter_id, invoice_number,
                    invoice_date, due_date, total_amount, amount_paid, status, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, current_date, current_date, 5000, 0, 'DRAFT', now(), now())
                """, id, patient, hospital, visit, "FEE-" + tag(id));
            jdbc.update("""
                INSERT INTO billing.invoice_items (id, billing_invoice_id, item_description, quantity, unit_price,
                    total_price, item_category, coverage_category, assignment_id, created_at, updated_at)
                VALUES (?, ?, 'Consultation', 1, 5000, 5000, 'SERVICE', 'CONSULTATION', ?, now(), now())
                """, UUID.randomUUID(), id, assignment);
        });
        return id;
    }

    private boolean due(UUID stayVisit) {
        return Boolean.TRUE.equals(new TransactionTemplate(transactions).execute(status ->
            decision.defaultConsultationDue(encounters.findById(stayVisit).orElseThrow())));
    }

    /** What the invoice service does on a cancellation: the visit's lock, the question, the status. */
    private void cancel(UUID invoiceId) {
        new TransactionTemplate(transactions).executeWithoutResult(status -> cancelInTransaction(invoiceId));
    }

    private void cancelInTransaction(UUID invoiceId) {
        guard.lockVisitOf(invoiceId, hospital);
        BillingInvoice invoice = invoices.findLockedById(invoiceId).orElseThrow();
        guard.requireInvoiceNotReliedOn(invoice);
        jdbc.update("UPDATE billing.billing_invoices SET status = 'CANCELLED' WHERE id = ?", invoiceId);
    }

    @Test
    @DisplayName("08:00 visit billed, 09:00 stay: one fee; discharged 11:00, 15:00 stay: its own fee")
    void twoAdmissionsTheSameDayAreTwoEpisodes() {
        UUID desk = visit(null, today.plusHours(8), today.plusHours(8).plusMinutes(30));
        bill(desk);
        UUID first = visit(admission(today.plusHours(9), today.plusHours(11)), today.plusHours(9), today.plusHours(11));
        UUID second = visit(admission(today.plusHours(15), today.plusHours(18)), today.plusHours(15),
            today.plusHours(18));

        assertThat(due(first)).as("the first stay").isFalse();
        assertThat(due(second)).as("the second stay").isTrue();
        assertThat(jdbc.queryForObject("SELECT consultation_fee_visit_id FROM clinical.encounters WHERE id = ?",
            UUID.class, first)).isEqualTo(desk);
    }

    @Test
    @DisplayName("a visit linked to a stay closed in error, or cancelled, belongs to the stay that replaced it: one fee; "
        + "linked to a stay that stands, it does not")
    void aStayClosedInErrorIsNoEpisode() {
        UUID desk = visit(null, today.plusHours(8), today.plusHours(9));
        bill(desk);
        UUID first = admission(today.plusHours(9), today.plusHours(10));
        jdbc.update("UPDATE clinical.encounters SET led_to_admission_id = ? WHERE id = ?", first, desk);
        UUID second = visit(admission(today.plusHours(11), today.plusHours(20)), today.plusHours(11), today.plusHours(20));

        assertThat(due(second)).as("the first stay stands").isTrue();
        for (String notAnEpisode : java.util.List.of("CLOSED_IN_ERROR", "CANCELLED")) {
            jdbc.update("UPDATE public.admissions SET status = ? WHERE id = ?", notAnEpisode, first);
            assertThat(due(second)).as(notAnEpisode).isFalse();
        }
    }

    @Test
    @DisplayName("a 25-hour day: closed at 00:15, admitted at 23:45 the same day, 24 h 30 later: one fee")
    void aDayWithAClockChangeIsOneDay() {
        jdbc.update("UPDATE hospital.hospitals SET time_zone = 'Europe/Paris' WHERE id = ?", hospital);
        java.time.ZoneId paris = java.time.ZoneId.of("Europe/Paris");
        java.time.LocalDate change = java.time.LocalDate.of(2026, 10, 25);
        LocalDateTime closed = change.atTime(0, 15).atZone(paris).withZoneSameInstant(java.time.ZoneId.systemDefault())
            .toLocalDateTime();
        LocalDateTime admitted = change.atTime(23, 45).atZone(paris).withZoneSameInstant(java.time.ZoneId.systemDefault())
            .toLocalDateTime();
        bill(visit(null, closed.minusMinutes(10), closed));
        UUID stay = visit(admission(admitted, admitted.plusHours(9)), admitted, admitted.plusHours(9));

        assertThat(due(stay)).isFalse();
    }

    @Test
    @DisplayName("an invoice id of another hospital locks nothing: its visit stays free for that hospital's checkout")
    void anotherHospitalsInvoiceLocksNothing() throws Exception {
        UUID desk = visit(null, today.plusHours(8), today.plusHours(9));
        UUID invoice = bill(desk);
        CountDownLatch asked = new CountDownLatch(1);
        CountDownLatch mayCommit = new CountDownLatch(1);
        CompletableFuture<Void> stranger = CompletableFuture.runAsync(() ->
            new TransactionTemplate(transactions).executeWithoutResult(status -> {
                guard.lockVisitOf(invoice, UUID.randomUUID());
                asked.countDown();
                await(mayCommit);
            }));
        assertThat(asked.await(30, TimeUnit.SECONDS)).isTrue();
        try {
            assertThat(CompletableFuture.supplyAsync(() -> new TransactionTemplate(transactions).execute(status ->
                encounters.lockById(desk).isPresent())).get(10, TimeUnit.SECONDS)).isTrue();
        } finally {
            mayCommit.countDown();
        }
        stranger.get(30, TimeUnit.SECONDS);
    }

    @Test
    @DisplayName("the invoice a stay relied on is not cancelled until the stay bills a consultation")
    void theInvoiceReliedOnStays() {
        UUID desk = visit(null, today.plusHours(8), today.plusHours(9));
        UUID invoice = bill(desk);
        UUID stay = visit(admission(today.plusHours(10), today.plusHours(20)), today.plusHours(10), today.plusHours(20));
        assertThat(due(stay)).isFalse();

        assertThatThrownBy(() -> cancel(invoice)).isInstanceOf(BusinessException.class)
            .extracting("messageKey").as("the stay has no invoice yet")
            .isEqualTo("billing.invoice.episodeFeeReliedOnNoInvoice");

        // The stay's own invoice, cancelled to be corrected, does not release it: the care was given.
        jdbc.update("UPDATE billing.billing_invoices SET status = 'CANCELLED' WHERE id = ?", bill(stay));
        assertThatThrownBy(() -> cancel(invoice)).as("the stay bills nothing").isInstanceOf(BusinessException.class);

        bill(stay);
        cancel(invoice);
        assertThat(jdbc.queryForObject("SELECT status FROM billing.billing_invoices WHERE id = ?", String.class, invoice))
            .isEqualTo("CANCELLED");
    }

    @Test
    @DisplayName("race: a cancellation made while the stay is being billed waits for it, then is refused")
    void aCancellationDuringTheStaysCheckoutIsRefused() throws Exception {
        UUID invoice = bill(visit(null, today.plusHours(8), today.plusHours(9)));
        UUID stay = visit(admission(today.plusHours(10), today.plusHours(20)), today.plusHours(10), today.plusHours(20));
        CountDownLatch decided = new CountDownLatch(1);
        CountDownLatch mayCommit = new CountDownLatch(1);
        CompletableFuture<Boolean> checkout = CompletableFuture.supplyAsync(() ->
            new TransactionTemplate(transactions).execute(status -> {
                boolean fee = decision.defaultConsultationDue(encounters.findById(stay).orElseThrow());
                decided.countDown();
                await(mayCommit);
                return fee;
            }));
        assertThat(decided.await(30, TimeUnit.SECONDS)).isTrue();
        CompletableFuture<Void> cancellation = CompletableFuture.runAsync(() -> cancel(invoice));
        try {
            assertThatThrownBy(() -> cancellation.get(2, TimeUnit.SECONDS)).as("it waits")
                .isInstanceOf(TimeoutException.class);
        } finally {
            mayCommit.countDown();
        }

        assertThat(checkout.get(30, TimeUnit.SECONDS)).isFalse();
        assertThatThrownBy(() -> cancellation.get(30, TimeUnit.SECONDS)).hasCauseInstanceOf(BusinessException.class);
    }

    @Test
    @DisplayName("race: a stay billed while the invoice is being cancelled waits for it, then bills its own fee")
    void aCheckoutDuringTheCancellationBillsItsFee() throws Exception {
        UUID invoice = bill(visit(null, today.plusHours(8), today.plusHours(9)));
        UUID stay = visit(admission(today.plusHours(10), today.plusHours(20)), today.plusHours(10), today.plusHours(20));
        CountDownLatch cancelled = new CountDownLatch(1);
        CountDownLatch mayCommit = new CountDownLatch(1);
        CompletableFuture<Void> cancellation = CompletableFuture.runAsync(() ->
            new TransactionTemplate(transactions).executeWithoutResult(status -> {
                cancelInTransaction(invoice);
                cancelled.countDown();
                await(mayCommit);
            }));
        assertThat(cancelled.await(30, TimeUnit.SECONDS)).isTrue();
        CompletableFuture<Boolean> checkout = CompletableFuture.supplyAsync(() -> due(stay));
        try {
            assertThatThrownBy(() -> checkout.get(2, TimeUnit.SECONDS)).as("it waits")
                .isInstanceOf(TimeoutException.class);
        } finally {
            mayCommit.countDown();
        }

        cancellation.get(30, TimeUnit.SECONDS);
        assertThat(checkout.get(30, TimeUnit.SECONDS)).as("the stay bills its own").isTrue();
    }

    /** What the line service does on a removal: the locks, the question, the line; answers whether it was the last. */
    private boolean removeConsultation(UUID invoiceId) {
        guard.lockVisitOf(invoiceId, hospital);
        BillingInvoice invoice = invoices.findLockedAtHospital(invoiceId, hospital).orElseThrow();
        var line = invoice.getInvoiceItems().iterator().next();
        guard.requireLineNotReliedOn(line, invoice);
        boolean last = guard.isLastOfTheEpisode(line, invoice);
        jdbc.update("DELETE FROM billing.invoice_items WHERE id = ?", line.getId());
        return last;
    }

    /** Runs the first, holds its commit, checks that the second waits, then lets both end. */
    private <A, B> CompletableFuture<B> second(java.util.function.Supplier<A> first,
                                                java.util.function.Supplier<B> then) throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        CountDownLatch mayCommit = new CountDownLatch(1);
        CompletableFuture<A> one = CompletableFuture.supplyAsync(() ->
            new TransactionTemplate(transactions).execute(status -> {
                A answer = first.get();
                done.countDown();
                await(mayCommit);
                return answer;
            }));
        CompletableFuture<B> two;
        try {
            assertThat(done.await(30, TimeUnit.SECONDS)).isTrue();
            two = CompletableFuture.supplyAsync(() -> new TransactionTemplate(transactions).execute(s -> then.get()));
            CompletableFuture<B> waiting = two;
            assertThatThrownBy(() -> waiting.get(2, TimeUnit.SECONDS)).as("it waits")
                .isInstanceOf(TimeoutException.class);
        } finally {
            mayCommit.countDown();
        }
        one.get(30, TimeUnit.SECONDS);
        return two;
    }

    private Boolean cancelled(UUID invoiceId) {
        cancelInTransaction(invoiceId);
        return true;
    }

    @Test
    @DisplayName("race: the desk invoice cancelled while the stay's consultation is removed waits, then is refused")
    void aCancellationDuringTheRemovalOfTheReplacementIsRefused() throws Exception {
        UUID invoice = bill(visit(null, today.plusHours(8), today.plusHours(9)));
        UUID stay = visit(admission(today.plusHours(10), today.plusHours(20)), today.plusHours(10), today.plusHours(20));
        assertThat(due(stay)).isFalse();
        UUID replacement = bill(stay);

        CompletableFuture<Boolean> cancellation = second(() -> removeConsultation(replacement),
            () -> cancelled(invoice));

        assertThatThrownBy(() -> cancellation.get(30, TimeUnit.SECONDS)).hasCauseInstanceOf(BusinessException.class);
    }

    @Test
    @DisplayName("race: the stay's consultation removed while the desk invoice is cancelled waits, then is the last one")
    void aRemovalDuringTheCancellationIsTheLastConsultation() throws Exception {
        UUID invoice = bill(visit(null, today.plusHours(8), today.plusHours(9)));
        UUID stay = visit(admission(today.plusHours(10), today.plusHours(20)), today.plusHours(10), today.plusHours(20));
        assertThat(due(stay)).isFalse();
        UUID replacement = bill(stay);

        assertThat(second(() -> cancelled(invoice), () -> removeConsultation(replacement)).get(30, TimeUnit.SECONDS))
            .isTrue();
    }

    @Test
    @DisplayName("race: an invoice cancelled and moved after a line of it was read: once locked, it is read as it is now")
    void anInvoiceIsReadAsItIsOnceLocked() {
        UUID id = bill(visit(null, today.plusHours(8), today.plusHours(9)));
        UUID other = visit(null, today.plusHours(8), today.plusHours(9));
        UUID lineId = jdbc.queryForObject("SELECT id FROM billing.invoice_items WHERE billing_invoice_id = ?",
            UUID.class, id);

        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            UUID invoiceId = items.findInvoiceIdOf(lineId).orElseThrow();
            CompletableFuture.runAsync(() -> {
                jdbc.update("UPDATE billing.billing_invoices SET encounter_id = ?, status = 'CANCELLED' WHERE id = ?",
                    other, id);
                jdbc.update("UPDATE billing.invoice_items SET quantity = 2, total_price = 10000 WHERE id = ?", lineId);
            }).join();
            assertThat(invoices.findLockedAtHospital(invoiceId, UUID.randomUUID())).as("another hospital").isEmpty();
            guard.lockVisitOf(invoiceId, hospital);
            BillingInvoice invoice = invoices.findLockedAtHospital(invoiceId, hospital).orElseThrow();
            assertThat(items.findById(lineId).orElseThrow().getQuantity()).isEqualTo(2);
            assertThat(invoice.getStatus()).isEqualTo(com.example.hms.enums.InvoiceStatus.CANCELLED);
            assertThat(invoice.getEncounter().getId()).isEqualTo(other);
        });
    }

    @Test
    @DisplayName("race: an invoice moved to another visit while its cancellation waits: a conflict, nothing cancelled")
    void anInvoiceMovedDuringItsCancellationIsAConflict() throws Exception {
        UUID invoice = bill(visit(null, today.plusHours(8), today.plusHours(9)));
        UUID other = visit(null, today.plusHours(8), today.plusHours(9));

        CompletableFuture<Boolean> cancellation = second(() -> {
            guard.lockVisitOf(invoice, hospital);
            return jdbc.update("UPDATE billing.billing_invoices SET encounter_id = ? WHERE id = ?", other, invoice);
        }, () -> cancelled(invoice));

        assertThatThrownBy(() -> cancellation.get(30, TimeUnit.SECONDS))
            .hasCauseInstanceOf(org.springframework.dao.OptimisticLockingFailureException.class);
        assertThat(jdbc.queryForObject("SELECT status FROM billing.billing_invoices WHERE id = ?", String.class, invoice))
            .isEqualTo("DRAFT");
    }

    @Test
    @DisplayName("race: an invoice of no visit is given one while a write waits for it: a conflict, not a write on an unlocked episode")
    void anInvoiceGivenAVisitDuringAWriteIsAConflict() throws Exception {
        UUID invoice = bill(visit(null, today.plusHours(8), today.plusHours(9)));
        UUID visit = visit(null, today.plusHours(8), today.plusHours(9));
        jdbc.update("UPDATE billing.billing_invoices SET encounter_id = NULL WHERE id = ?", invoice);

        CompletableFuture<Boolean> write = second(() -> {
            invoices.findLockedForStaff(invoice, hospital).orElseThrow();
            return jdbc.update("UPDATE billing.billing_invoices SET encounter_id = ? WHERE id = ?", visit, invoice);
        }, () -> {
            Optional<UUID> before = guard.lockVisitOf(invoice, hospital);
            guard.requireSameVisit(before, invoices.findLockedForStaff(invoice, hospital).orElseThrow());
            return null;
        });

        assertThatThrownBy(() -> write.get(30, TimeUnit.SECONDS))
            .hasCauseInstanceOf(org.springframework.dao.OptimisticLockingFailureException.class);
    }

    @Test
    @DisplayName("an invoice asked for by another hospital, or by a patient it does not bill, is not found and not locked")
    void anotherOnesInvoiceIsNotLocked() throws Exception {
        UUID invoice = bill(visit(null, today.plusHours(8), today.plusHours(9)));
        CountDownLatch asked = new CountDownLatch(1);
        CountDownLatch mayCommit = new CountDownLatch(1);
        CompletableFuture<Void> stranger = CompletableFuture.runAsync(() ->
            new TransactionTemplate(transactions).executeWithoutResult(status -> {
                assertThat(invoices.findLockedAtHospital(invoice, UUID.randomUUID())).isEmpty();
                assertThat(invoices.findLockedForStaff(invoice, UUID.randomUUID())).isEmpty();
                assertThat(invoices.findLockedOfPatient(invoice, UUID.randomUUID())).isEmpty();
                asked.countDown();
                await(mayCommit);
            }));
        try {
            assertThat(asked.await(30, TimeUnit.SECONDS)).isTrue();
            assertThat(CompletableFuture.supplyAsync(() -> new TransactionTemplate(transactions).execute(status ->
                invoices.findLockedAtHospital(invoice, hospital).isPresent()
                    && invoices.findLockedForStaff(invoice, null).isPresent()
                    && invoices.findLockedOfPatient(invoice, patient).isPresent())).get(10, TimeUnit.SECONDS)).isTrue();
        } finally {
            mayCommit.countDown();
        }
        stranger.get(30, TimeUnit.SECONDS);
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(60, TimeUnit.SECONDS)) {
                throw new IllegalStateException("not released");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(interrupted);
        }
    }

    /**
     * Both visits are held until both moves wait on one of them, then let go: had each move taken its own visit first,
     * each would now hold what the other needs.
     */
    @Test
    @DisplayName("race: two invoices swap their visits at the same moment: neither waits on the other for ever")
    void swappedMovesDoNotDeadlock() throws Exception {
        UUID a = visit(null, today.plusHours(8), today.plusHours(9));
        UUID b = visit(null, today.plusHours(10), today.plusHours(11));
        UUID ofA = bill(a);
        UUID ofB = bill(b);
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CompletableFuture<Void> holder = CompletableFuture.runAsync(() ->
            new TransactionTemplate(transactions).executeWithoutResult(status -> {
                jdbc.queryForList("SELECT id FROM clinical.encounters WHERE id IN (?, ?) FOR UPDATE", a, b);
                held.countDown();
                await(release);
            }));
        java.util.concurrent.ExecutorService movers = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            assertThat(held.await(30, TimeUnit.SECONDS)).isTrue();
            CompletableFuture<Void> one = CompletableFuture.runAsync(() -> move(ofA, b), movers);
            CompletableFuture<Void> two = CompletableFuture.runAsync(() -> move(ofB, a), movers);
            long limit = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            while (waitingOnALock() < 2) {
                assertThat(System.nanoTime()).as("both moves wait").isLessThan(limit);
                Thread.sleep(50);
            }
            release.countDown();
            one.get(30, TimeUnit.SECONDS);
            two.get(30, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            movers.shutdown();
        }
        holder.get(30, TimeUnit.SECONDS);
        assertThat(jdbc.queryForObject("SELECT encounter_id FROM billing.billing_invoices WHERE id = ?", UUID.class, ofA))
            .isEqualTo(b);
        assertThat(jdbc.queryForObject("SELECT encounter_id FROM billing.billing_invoices WHERE id = ?", UUID.class, ofB))
            .isEqualTo(a);
    }

    private int waitingOnALock() {
        return jdbc.queryForObject("SELECT count(*) FROM pg_stat_activity WHERE datname = current_database() "
            + "AND wait_event_type = 'Lock'", Integer.class);
    }

    /** What the invoice service does on a move: both visits, the invoice, the visit it bills now. */
    private void move(UUID invoice, UUID to) {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            Optional<UUID> from = guard.lockVisitOf(invoice, hospital, to);
            guard.requireSameVisit(from, invoices.findLockedForStaff(invoice, hospital).orElseThrow());
            jdbc.update("UPDATE billing.billing_invoices SET encounter_id = ? WHERE id = ?", to, invoice);
        });
    }
}

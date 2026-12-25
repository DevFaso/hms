package com.example.hms.service.watch;

import com.example.hms.HmsApplication;
import com.example.hms.enums.WatchDataCheck;
import com.example.hms.payload.dto.watch.WatchDataCheckDTO;
import com.example.hms.payload.dto.watch.WatchDataCheckDTO.State;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Every data check against one record that keeps its rule and one that breaks it, on the schema the migrations build.
 * Each check finds the broken record, names it and its hospital by id, and leaves the sound one alone.
 */
@Testcontainers
@SpringBootTest(classes = HmsApplication.class)
@ActiveProfiles("test")
@DisplayName("Watch data checks on PostgreSQL")
class WatchDataChecksIT {

    @Container
    @SuppressWarnings("resource")
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
        .withDatabaseName("hms_watch_checks").withUsername("hms_test_user").withPassword("hms_test_pass");

    @DynamicPropertySource
    static void dev(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        registry.add("spring.liquibase.enabled", () -> "true");
        registry.add("spring.sql.init.mode", () -> "never");
        registry.add("app.watch.enabled", () -> "true");
        registry.add("app.watch.round", () -> "PT1H");
        registry.add("app.watch.data-checks.first", () -> "PT1H");
    }

    private static final UUID HOSPITAL = UUID.randomUUID();
    private static final UUID PATIENT = UUID.randomUUID();

    @Autowired
    private WatchDataCheckRunner runner;
    @Autowired
    private PlatformTransactionManager transactions;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void anIssuedInvoiceWhoseTotalIsNotItsLinesIsFound() {
        UUID wrong = UUID.randomUUID();
        withoutParents(jdbc -> {
            // 1 500 of lines, issued at 1 500.
            line(jdbc, invoice(jdbc, UUID.randomUUID(), "SENT", 1500, 0, 0), 1500);
            // 3 000 of lines less a standing discount of 500 and a reversed one, issued at 2 500.
            UUID discounted = invoice(jdbc, UUID.randomUUID(), "PAID", 2500, 2500, 0);
            line(jdbc, discounted, 1000);
            line(jdbc, discounted, 2000);
            adjustment(jdbc, discounted, 500, false);
            adjustment(jdbc, discounted, 300, true);
            // A draft is still being written, and an invoice with no line keeps the total typed for it.
            line(jdbc, invoice(jdbc, UUID.randomUUID(), "DRAFT", 9999, 0, 0), 1500);
            invoice(jdbc, UUID.randomUUID(), "SENT", 4000, 0, 0);
            // 1 500 of lines, issued at 2 000.
            line(jdbc, invoice(jdbc, wrong, "SENT", 2000, 0, 0), 1500);

            assertThat(found(WatchDataCheck.INVOICE_TOTAL_NOT_ITS_LINES)).containsExactly(wrong);
        });
    }

    @Test
    void anInvoiceRefundedAboveWhatWasReceivedIsFound() {
        UUID wrong = UUID.randomUUID();
        withoutParents(jdbc -> {
            invoice(jdbc, UUID.randomUUID(), "PAID", 2000, 2000, 2000);
            invoice(jdbc, wrong, "PAID", 2000, 2000, 3000);

            assertThat(found(WatchDataCheck.INVOICE_REFUNDED_ABOVE_RECEIVED)).containsExactly(wrong);
        });
    }

    @Test
    void aTransfusionAboveTheVolumeOfItsBagIsFound() {
        UUID wrong = UUID.randomUUID();
        withoutParents(jdbc -> {
            transfusion(jdbc, UUID.randomUUID(), 280, 280);
            transfusion(jdbc, UUID.randomUUID(), 280, null);
            transfusion(jdbc, wrong, 280, 999);

            assertThat(found(WatchDataCheck.TRANSFUSED_ABOVE_THE_BAG)).containsExactly(wrong);
        });
    }

    @Test
    void aControlAcceptedAgainstWhatIsStoredOnItIsFound() {
        UUID beyondThreeSd = UUID.randomUUID();
        UUID rejectedByAMultirule = UUID.randomUUID();
        withoutParents(jdbc -> {
            // Accepted inside its limits, or with a warning only: the operator's decision.
            qcRun(jdbc, UUID.randomUUID(), true, 5.0, "WITHIN_2SD", null);
            qcRun(jdbc, UUID.randomUUID(), true, 5.0, "OUTSIDE_2SD", "1_2S");
            // Accepted with no target: nothing is stored that could reject it, and the product allows it.
            qcRun(jdbc, UUID.randomUUID(), true, null, null, null);
            // Out by rule and recorded as rejected: as it should be.
            qcRun(jdbc, UUID.randomUUID(), false, 5.0, "OUTSIDE_3SD", "1_3S");
            qcRun(jdbc, UUID.randomUUID(), false, 5.0, "OUTSIDE_2SD", "2_2S");
            qcRun(jdbc, beyondThreeSd, true, 5.0, "OUTSIDE_3SD", null);
            qcRun(jdbc, rejectedByAMultirule, true, 5.0, "OUTSIDE_2SD", "R_4S");

            assertThat(found(WatchDataCheck.QC_ACCEPTED_AGAINST_ITS_OWN_RULE))
                .containsExactlyInAnyOrder(beyondThreeSd, rejectedByAMultirule);
        });
    }

    @Test
    void aDischargeBeforeTheAdmissionIsFound() {
        UUID wrong = UUID.randomUUID();
        withoutParents(jdbc -> {
            admission(jdbc, UUID.randomUUID(), UUID.randomUUID(), "DISCHARGED", "now() - interval '2 days'",
                "now() - interval '1 day'");
            admission(jdbc, UUID.randomUUID(), UUID.randomUUID(), "ACTIVE", "now() - interval '2 days'", null);
            admission(jdbc, wrong, UUID.randomUUID(), "DISCHARGED", "now() - interval '2 days'",
                "now() - interval '3 days'");

            assertThat(found(WatchDataCheck.DISCHARGED_BEFORE_ADMITTED)).containsExactly(wrong);
        });
    }

    @Test
    void theSecondOpenStayOfAPatientAtOneHospitalIsFound() {
        UUID second = UUID.randomUUID();
        UUID twice = UUID.randomUUID();
        UUID secondBackdated = UUID.randomUUID();
        UUID backdated = UUID.randomUUID();
        withoutParents(jdbc -> {
            // V771 refuses the pair; the check is for a database where that index could not be built.
            jdbc.execute("DROP INDEX IF EXISTS public.ux_admissions_one_open_per_patient_hospital");
            admission(jdbc, UUID.randomUUID(), UUID.randomUUID(), "ACTIVE", "now() - interval '2 days'", null);
            admission(jdbc, UUID.randomUUID(), twice, "ACTIVE", "now() - interval '40 days'", null);
            recordedAt(jdbc, twice, "now() - interval '40 days'");
            admission(jdbc, UUID.randomUUID(), twice, "DISCHARGED", "now() - interval '9 days'",
                "now() - interval '8 days'");
            admission(jdbc, second, twice, "PENDING", "now() - interval '1 day'", null);
            // An open stay recorded 30 days ago, then a second one recorded today with an admission time typed 40
            // days back: the one recorded today is the second of the pair, whatever admission time it carries.
            admission(jdbc, UUID.randomUUID(), backdated, "ACTIVE", "now() - interval '30 days'", null);
            recordedAt(jdbc, backdated, "now() - interval '30 days'");
            admission(jdbc, secondBackdated, backdated, "ACTIVE", "now() - interval '40 days'", null);

            assertThat(found(WatchDataCheck.TWO_OPEN_STAYS)).containsExactlyInAnyOrder(second, secondBackdated);
        });
    }

    @Test
    void aStockBelowZeroIsFound() {
        UUID wrong = UUID.randomUUID();
        withoutParents(jdbc -> {
            UUID pharmacy = UUID.randomUUID();
            jdbc.update("INSERT INTO clinical.pharmacies (id, hospital_id, name) VALUES (?, ?, 'test')", pharmacy, HOSPITAL);
            stock(jdbc, UUID.randomUUID(), pharmacy, 0);
            stock(jdbc, UUID.randomUUID(), pharmacy, 12);
            stock(jdbc, wrong, pharmacy, -3);

            assertThat(found(WatchDataCheck.STOCK_BELOW_ZERO)).containsExactly(wrong);
        });
    }

    @Test
    void aMessageStillWaitingLongAfterItWasDueIsFound() {
        UUID wrong = UUID.randomUUID();
        UUID retried = UUID.randomUUID();
        LocalDateTime now = LocalDateTime.now();
        withoutParents(jdbc -> {
            message(jdbc, UUID.randomUUID(), "PENDING", now.minusMinutes(5));
            message(jdbc, UUID.randomUUID(), "RETRYING", now.plusHours(1));
            message(jdbc, UUID.randomUUID(), "SENT", now.minusHours(2));
            message(jdbc, UUID.randomUUID(), "FAILED", now.minusHours(2));
            message(jdbc, wrong, "PENDING", now.minusMinutes(20));
            message(jdbc, retried, "RETRYING", now.minusHours(2));

            assertThat(found(WatchDataCheck.MESSAGE_NOT_SENT)).containsExactlyInAnyOrder(wrong, retried);
        });
    }

    @Test
    void aRoundSaysWhatEachCheckFoundByHospitalAndACleanCheckSaysClean() {
        UUID wrong = UUID.randomUUID();
        withoutParents(jdbc -> {
            transfusion(jdbc, wrong, 280, 999);

            runner.round();

            List<WatchDataCheckDTO> states = WatchDataCheckStates.of(runner);
            assertThat(states).extracting(WatchDataCheckDTO::check).containsExactly(WatchDataCheck.values());
            assertThat(states).filteredOn(state -> state.check() == WatchDataCheck.TRANSFUSED_ABOVE_THE_BAG)
                .singleElement().satisfies(state -> {
                    assertThat(state.state()).isEqualTo(State.FOUND);
                    assertThat(state.found()).isEqualTo(1);
                    assertThat(state.hospitals()).singleElement().satisfies(hospital -> {
                        assertThat(hospital.hospitalId()).isEqualTo(HOSPITAL);
                        assertThat(hospital.recordIds()).containsExactly(wrong);
                    });
                });
            assertThat(states).filteredOn(state -> state.check() != WatchDataCheck.TRANSFUSED_ABOVE_THE_BAG)
                .allSatisfy(state -> assertThat(state.state()).isEqualTo(State.CLEAN));
        });
        // Read again once the record is gone: the finding goes with it.
        runner.round();
        assertThat(WatchDataCheckStates.of(runner)).allSatisfy(state -> assertThat(state.state()).isEqualTo(State.CLEAN));
    }

    /** The ids a check finds, each with the test hospital. */
    private List<UUID> found(WatchDataCheck check) {
        WatchDataCheckResult result = runner.read(check);
        assertThat(result.failed()).as("the check could be read").isFalse();
        assertThat(result.rows()).allSatisfy(row -> assertThat(row.hospitalId()).isEqualTo(HOSPITAL));
        return result.rows().stream().map(WatchDataCheckRow::recordId).toList();
    }

    private static UUID invoice(JdbcTemplate jdbc, UUID id, String status, int total, int paid, int refunded) {
        jdbc.update("INSERT INTO billing.billing_invoices (id, patient_id, hospital_id, invoice_number, invoice_date, "
            + "due_date, total_amount, amount_paid, amount_refunded, status, created_at, updated_at) "
            + "VALUES (?, ?, ?, ?, current_date, current_date, ?, ?, ?, ?, now(), now())", id, PATIENT, HOSPITAL,
            id.toString(), total, paid, refunded, status);
        return id;
    }

    private static void line(JdbcTemplate jdbc, UUID invoice, int price) {
        jdbc.update("INSERT INTO billing.invoice_items (id, billing_invoice_id, assignment_id, item_description, "
            + "item_category, quantity, unit_price, total_price, created_at, updated_at) "
            + "VALUES (?, ?, ?, 'test', 'GENERAL', 1, ?, ?, now(), now())", UUID.randomUUID(), invoice, UUID.randomUUID(),
            price, price);
    }

    private static void adjustment(JdbcTemplate jdbc, UUID invoice, int amount, boolean reversed) {
        jdbc.update("INSERT INTO billing.invoice_adjustments (id, invoice_id, adjustment_type, amount, reason, reversed_at) "
            + "VALUES (?, ?, 'DISCOUNT', ?, 'test', " + (reversed ? "now()" : "NULL") + ")", UUID.randomUUID(), invoice,
            amount);
    }

    private static void transfusion(JdbcTemplate jdbc, UUID id, int bagMl, Integer givenMl) {
        UUID bag = UUID.randomUUID();
        jdbc.update("INSERT INTO clinical.blood_units (id, hospital_id, unit_number, product_type, abo_group, rh_factor, "
            + "volume_ml, expires_on, status) VALUES (?, ?, ?, 'RED_CELLS', 'O', 'POSITIVE', ?, current_date + 10, "
            + "'TRANSFUSED')", bag, HOSPITAL, bag.toString().substring(0, 20), bagMl);
        jdbc.update("INSERT INTO clinical.transfusion_administrations (id, request_id, blood_unit_id, patient_id, "
            + "hospital_id, status, started_at, volume_transfused_ml) VALUES (?, ?, ?, ?, ?, 'COMPLETED', "
            + "now() - interval '1 hour', ?)", id, UUID.randomUUID(), bag, PATIENT, HOSPITAL, givenMl);
    }

    private static void qcRun(JdbcTemplate jdbc, UUID id, boolean accepted, Double targetMean, String sdFlag,
                              String westgardRule) {
        jdbc.update("INSERT INTO lab.qc_events (id, hospital_id, qc_level, measured_value, expected_value, passed, "
            + "recorded_at, target_mean, target_sd, sd_flag, westgard_rule) VALUES (?, ?, 'LOW_CONTROL', 5.1, 5.0, ?, "
            + "now() - interval '1 hour', ?, ?, ?, ?)", id, HOSPITAL, accepted, targetMean, targetMean == null ? null : 0.2,
            sdFlag, westgardRule);
    }

    private static void admission(JdbcTemplate jdbc, UUID id, UUID patient, String status, String admittedAt,
                                  String dischargedAt) {
        jdbc.update("INSERT INTO public.admissions (id, patient_id, hospital_id, admitting_provider_id, admission_date_time, "
            + "actual_discharge_date_time, chief_complaint, acuity_level, admission_type, status, created_at, updated_at) "
            + "VALUES (?, ?, ?, ?, " + admittedAt + ", " + (dischargedAt == null ? "NULL" : dischargedAt)
            + ", 'test', 'LEVEL_3_MAJOR', 'EMERGENCY', ?, now(), now())", id, patient, HOSPITAL, UUID.randomUUID(), status);
    }

    /** Dates the stays a patient has so far as recorded then: a stay is otherwise recorded now. */
    private static void recordedAt(JdbcTemplate jdbc, UUID patient, String when) {
        jdbc.update("UPDATE public.admissions SET created_at = " + when + " WHERE patient_id = ?", patient);
    }

    private static void stock(JdbcTemplate jdbc, UUID id, UUID pharmacy, int onHand) {
        jdbc.update("INSERT INTO clinical.inventory_items (id, pharmacy_id, medication_catalog_id, quantity_on_hand) "
            + "VALUES (?, ?, ?, ?)", id, pharmacy, UUID.randomUUID(), onHand);
    }

    private static void message(JdbcTemplate jdbc, UUID id, String status, LocalDateTime dueAt) {
        jdbc.update("INSERT INTO clinical.patient_notification_deliveries (id, hospital_id, patient_id, event_type, "
            + "subject_id, channel, idempotency_key, status, next_attempt_at, created_at, updated_at) "
            + "VALUES (?, ?, ?, 'APPOINTMENT_REMINDER', ?, 'SMS', ?, ?, ?, now(), now())", id, HOSPITAL,
            PATIENT, UUID.randomUUID(), id.toString(), status, stored(dueAt));
    }

    /** Hibernate keeps times in UTC (hibernate.jdbc.time_zone); a plain insert has to do the same. */
    private static LocalDateTime stored(LocalDateTime at) {
        return at.atZone(ZoneId.systemDefault()).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();
    }

    /** Rows without the patients, hospitals and people they name, gone again at the end. */
    private void withoutParents(Consumer<JdbcTemplate> work) {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            status.setRollbackOnly();
            jdbcTemplate.execute("SET LOCAL session_replication_role = replica");
            work.accept(jdbcTemplate);
        });
    }
}

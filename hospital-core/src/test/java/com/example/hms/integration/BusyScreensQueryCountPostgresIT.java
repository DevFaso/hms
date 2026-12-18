package com.example.hms.integration;

import com.example.hms.enums.InvoiceStatus;
import com.example.hms.mapper.BillingInvoiceMapper;
import com.example.hms.model.BillingInvoice;
import com.example.hms.payload.dto.PatientResponseDTO;
import com.example.hms.payload.dto.dashboard.HospitalAdminSummaryDTO;
import com.example.hms.repository.BillingInvoiceRepository;
import com.example.hms.repository.PatientAllergyRepository;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.service.HospitalAdminDashboardService;
import com.example.hms.service.NurseDashboardService;
import com.example.hms.service.PatientVitalSignService;
import com.example.hms.service.ReceptionDeskReads;
import com.example.hms.service.ReceptionServiceImpl;
import com.example.hms.service.impl.HospitalAdminDashboardServiceImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The busy screens' guard, in every CI run: the statements each desk's list and dashboard reads
 * spend on a real PostgreSQL, held under a budget that does not grow with the day's rows, and the
 * rows they answer, compared with the per-row reads they replaced.
 *
 * <p>The register is {@value #PATIENTS} patients with the busy hospital's full day: 400 appointments
 * today, 300 visits, 400 open lab orders, 1 500 prescriptions to fill, two invoices a patient
 * ({@link BusyHospitalPostgresSupport}). A read that goes back to asking per row spends hundreds
 * of statements here and fails its budget. The measure at 50 000 patients, with the times and the
 * plans, is {@link BusyHospitalPerformanceIT}.
 */
@DisplayName("Busy screens: statements per read, and the same rows as the per-row reads")
class BusyScreensQueryCountPostgresIT extends BusyHospitalPostgresSupport {

    static final int PATIENTS = 1_000;

    /**
     * The guard: what each read spends now at {@value #PATIENTS} patients, with a little room (the
     * access checks of the request included). None asks per row: what is left grows only with the
     * association loads Hibernate batches 50 rows at a time. Before the busy-screens change: reception queue, flow
     * board, insurance and payment worklists 2 146 to 3 246 at 50 000 patients (400 visits), the
     * nurse's patient list two statements a patient (103 068), the overdue invoices one a row (23 920).
     */
    static final Map<String, Integer> BUDGETS = budgets();

    private static Map<String, Integer> budgets() {
        Map<String, Integer> budgets = new LinkedHashMap<>();
        budgets.put("reception summary", 30);
        budgets.put("reception queue", 115);
        budgets.put("reception flow board", 115);
        budgets.put("reception insurance issues", 115);
        budgets.put("reception payments pending", 120);
        budgets.put("payments pending", 120);
        budgets.put("nurse patient list", 120);
        budgets.put("overdue invoices", 80);
        budgets.put("hospital admin summary", 60);
        budgets.put("invoice search, first page", 30);
        return budgets;
    }

    @SuppressWarnings("resource")
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
        .withDatabaseName("hms_busy_screens")
        .withUsername("hms_test_user")
        .withPassword("hms_test_pass");

    static {
        POSTGRES.start();
    }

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
        registry.add("spring.jpa.properties.hibernate.session_factory.statement_inspector", Statements.class::getName);
    }

    @Autowired private ReceptionServiceImpl reception;
    @Autowired private ReceptionDeskReads deskReads;
    @Autowired private NurseDashboardService nurseDashboard;
    @Autowired private PatientVitalSignService vitals;
    @Autowired private PatientAllergyRepository allergies;
    @Autowired private HospitalAdminDashboardService adminDashboard;
    @Autowired private BillingInvoiceRepository invoices;
    @Autowired private BillingInvoiceMapper invoiceMapper;
    @Autowired private tools.jackson.databind.ObjectMapper json;

    private static boolean seeded;

    @BeforeEach
    void seed() {
        if (!seeded) {
            seedOnce(PATIENTS);
            new TransactionTemplate(transactions).executeWithoutResult(tx -> otherHospitalAndEdgeRows());
            jdbc.execute("ANALYZE");
            seeded = true;
        }
    }

    @AfterEach
    void leave() {
        HospitalContextHolder.clear();
        reception.setDeskReads(deskReads);
    }

    /**
     * What the per-row reads told apart and the batch reads must too: the other hospital's own day (its
     * appointments, invoices and coverage, never on this hospital's screens), a patient with coverage held
     * here and one with coverage held there, a self-pay declaration, a deactivated registration, a
     * sharing opt-out, and two vital-sign rows of one patient at the same instant.
     */
    private void otherHospitalAndEdgeRows() {
        UUID h = HOSPITAL;
        UUID o = OTHER_HOSPITAL;
        // Staff at the other hospital, so its rows have an assignment there.
        jdbc.update("""
            INSERT INTO security.user_role_hospital_assignment (id, user_id, role_id, hospital_id, is_active, assigned_at,
                start_date, assignment_code, description, created_at, updated_at)
            SELECT md5('sa-other')::uuid, md5('sud1')::uuid, r.id, ?, true, now(), current_date, 'BUSY-OTHER', 'other',
                   now(), now() FROM security.roles r WHERE r.code = 'ROLE_DOCTOR'""", o);
        // The other hospital's day: appointments today and owing invoices, for patients registered here too.
        jdbc.update("""
            INSERT INTO clinical.patient_hospital_registrations (id, patient_id, hospital_id, mrn, is_active, stay_status,
                registration_date, created_at, updated_at)
            SELECT md5('pr-other' || g)::uuid, md5('p' || g)::uuid, ?, 'BUSY1-X' || g, true, 'REGISTERED', current_date,
                   now(), now() FROM generate_series(1, 50) g""", o);
        jdbc.update("""
            INSERT INTO clinical.appointments (id, patient_id, hospital_id, staff_id, assignment_id, department_id,
                appointment_date, start_time, end_time, status, reason, created_at, updated_at)
            SELECT md5('ap-other' || g)::uuid, md5('p' || g)::uuid, ?, md5('std1')::uuid, md5('sa-other')::uuid,
                   md5('dep1')::uuid, current_date, time '09:00', time '09:20', 'SCHEDULED', 'Autre hôpital', now(), now()
              FROM generate_series(1, 50) g""", o);
        jdbc.update("""
            INSERT INTO billing.billing_invoices (id, patient_id, hospital_id, invoice_number, invoice_date, due_date,
                total_amount, amount_paid, status, created_at, updated_at)
            SELECT md5('inv-other' || g)::uuid, md5('p' || g)::uuid, ?, 'INV-OTHER-' || g, current_date - 60,
                   current_date - 30 - g, 9000, 0, 'SENT', now(), now() FROM generate_series(1, 50) g""", o);
        // Coverage held here for some of today's patients, held there for others (never read here).
        jdbc.update("""
            UPDATE clinical.patient_insurances SET assignment_id = CASE WHEN (substr(id::text, 1, 1) < '8')
                THEN md5('sar')::uuid ELSE md5('sa-other')::uuid END""");
        jdbc.update("""
            INSERT INTO clinical.patient_insurances (id, patient_id, provider_name, policy_number, is_primary,
                effective_date, expiration_date, assignment_id, created_at, updated_at)
            SELECT md5('ins-today' || a.patient_id)::uuid, a.patient_id, 'Mutuelle fictive', 'POL-T' || g, true,
                   current_date - 100, current_date + (CASE WHEN g % 3 = 0 THEN -5 ELSE 100 END),
                   CASE WHEN g % 4 = 0 THEN md5('sa-other')::uuid ELSE md5('sar')::uuid END, now(), now()
              FROM (SELECT DISTINCT patient_id FROM clinical.appointments WHERE appointment_date = current_date
                      AND hospital_id = ?) a, LATERAL (SELECT abs(hashtext(a.patient_id::text)) % 7 AS g) n
             WHERE n.g < 4""", h);
        // A self-pay declaration and a deactivated registration among today's patients.
        jdbc.update("""
            UPDATE clinical.patient_hospital_registrations SET self_pay_declared_at = now() - interval '1 day'
             WHERE hospital_id = ? AND patient_id IN (SELECT patient_id FROM clinical.appointments
                   WHERE appointment_date = current_date AND hospital_id = ? ORDER BY id LIMIT 7)""", h, h);
        jdbc.update("""
            UPDATE clinical.patient_hospital_registrations SET is_active = false
             WHERE hospital_id = ? AND patient_id IN (SELECT patient_id FROM clinical.appointments
                   WHERE appointment_date = current_date AND hospital_id = ? ORDER BY id DESC LIMIT 3)""", h, h);
        // Sharing opt-outs, one revoked.
        jdbc.update("""
            INSERT INTO clinical.patient_record_sharing_optouts (id, patient_id, opted_out_at, revoked_at, created_at,
                updated_at)
            SELECT md5('opt' || g)::uuid, md5('p' || g)::uuid, now() - interval '10 days',
                   CASE WHEN g = 5 THEN now() - interval '1 day' END, now(), now() FROM generate_series(1, 5) g""");
        // Two more rows of one patient at the very instant of its latest reading here (a three-way tie at the
        // top), and a later row at the other hospital, which the list must not read.
        jdbc.update("""
            INSERT INTO clinical.patient_vital_signs (id, patient_id, hospital_id, recorded_at, heart_rate_bpm,
                clinically_significant, created_at, updated_at)
            SELECT md5('vs-tie-' || n)::uuid, md5('p2')::uuid, ?, latest.at, 87 + n, false, now(), now()
              FROM generate_series(1, 2) n,
                   (SELECT coalesce(max(recorded_at), now()) AS at FROM clinical.patient_vital_signs
                     WHERE patient_id = md5('p2')::uuid AND hospital_id = ?) latest""", h, h);
        jdbc.update("""
            INSERT INTO clinical.patient_vital_signs (id, patient_id, hospital_id, recorded_at, heart_rate_bpm,
                clinically_significant, created_at, updated_at)
            VALUES (md5('vs-other')::uuid, md5('p3')::uuid, ?, now() + interval '2 hours', 120, false, now(), now())""",
            o);
    }

    /* ── the statements ──────────────────────────────────────────────── */

    @Test
    @DisplayName("each desk's busy read answers within its statement budget")
    void everyBusyReadStaysWithinItsBudget() throws Exception {
        List<String> over = new ArrayList<>();
        for (Screen screen : screens()) {
            if (screen.name().equals("patient list")) {
                continue; // the admin's whole register: not changed here (see the PR), not held to a budget
            }
            call(screen); // the first call warms the caches every request shares
            Call measured = call(screen);
            assertThat(measured.status()).as(screen.name()).isEqualTo(200);
            System.out.printf(Locale.ROOT, "BUSY|%s|statements=%d|ms=%.0f%n", screen.name(), measured.statements(),
                measured.millis());
            Integer budget = BUDGETS.get(screen.name());
            if (budget != null && measured.statements() > budget) {
                over.add(screen.name() + ": " + measured.statements() + " > " + budget + " " + measured.byTable());
            }
        }
        assertThat(over).as("reads that ask per row again").isEmpty();
    }

    /* ── the same rows ───────────────────────────────────────────────── */

    @Test
    @DisplayName("the desk's queue, board and worklists are the per-row reads' rows, in their order")
    void theDeskReadsTheSameRows() throws Exception {
        asDesk();
        LocalDate today = LocalDate.now();
        String queue = json.writeValueAsString(reception.getQueue(today, HOSPITAL, "ALL", null, null));
        String board = json.writeValueAsString(reception.getFlowBoard(today, HOSPITAL, null));
        String insurance = json.writeValueAsString(reception.getInsuranceIssues(today, HOSPITAL));
        String payments = json.writeValueAsString(reception.getPaymentsPending(today, HOSPITAL));
        String summary = json.writeValueAsString(reception.getDashboardSummary(today, HOSPITAL));

        reception.setDeskReads(null); // the per-row reads
        // Waiting times are read from the wall clock at each call: a minute may turn between the two reads, so they
        // are compared within that minute and every other field exactly.
        sameRowsWithinAMinute(queue, json.writeValueAsString(reception.getQueue(today, HOSPITAL, "ALL", null, null)));
        sameRowsWithinAMinute(board, json.writeValueAsString(reception.getFlowBoard(today, HOSPITAL, null)));
        assertThat(insurance).isEqualTo(json.writeValueAsString(reception.getInsuranceIssues(today, HOSPITAL)));
        assertThat(payments).isEqualTo(json.writeValueAsString(reception.getPaymentsPending(today, HOSPITAL)));
        assertThat(summary).isEqualTo(json.writeValueAsString(reception.getDashboardSummary(today, HOSPITAL)));

        // The seed's edges are on the rows: something told apart, not all rows alike.
        var rows = reception.getQueue(today, HOSPITAL, "ALL", null, null);
        assertThat(rows).hasSizeGreaterThanOrEqualTo(400);
        assertThat(rows).anyMatch(r -> r.isHasInsuranceIssue()).anyMatch(r -> !r.isHasInsuranceIssue());
        assertThat(rows).anyMatch(r -> r.isHasOutstandingBalance()).anyMatch(r -> !r.isHasOutstandingBalance());
        assertThat(rows).anyMatch(r -> r.isRegistrationInactive());
        assertThat(rows).as("the other hospital's appointments are not on this desk")
            .noneMatch(r -> "Autre hôpital".equals(r.getAppointmentReason()));
    }

    @Test
    @DisplayName("the nurse's list carries each patient's latest vital sign here and sharing opt-out, as read one by one")
    void theNurseListReadsTheSameVitalsAndOptOuts() {
        UUID nurse = Desk.NURSE.userId();
        HospitalContextHolder.setContext(HospitalContext.builder().principalUserId(nurse).activeHospitalId(HOSPITAL)
            .permittedHospitalIds(Set.of(HOSPITAL)).build());
        List<PatientResponseDTO> listed = new TransactionTemplate(transactions)
            .execute(tx -> nurseDashboard.getPatientsForNurse(nurse, HOSPITAL, null));
        assertThat(listed).as("every active registration here; three were deactivated").hasSize(PATIENTS - 3);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            for (PatientResponseDTO row : listed) {
                var expected = vitals.getLatestSnapshot(row.getId(), HOSPITAL)
                    .orElse(PatientResponseDTO.VitalSnapshot.builder().build());
                if (row.getId().equals(md5Uuid("p2"))) {
                    // Rows tied at the latest instant: either read may show any one of them, and both show one.
                    List<Integer> tied = jdbc.queryForList("""
                        SELECT heart_rate_bpm FROM clinical.patient_vital_signs
                         WHERE patient_id = ? AND hospital_id = ? AND recorded_at = (SELECT max(recorded_at)
                               FROM clinical.patient_vital_signs WHERE patient_id = ? AND hospital_id = ?)""",
                        Integer.class, row.getId(), HOSPITAL, row.getId(), HOSPITAL);
                    assertThat(tied).as("the seed ties p2's latest readings").hasSizeGreaterThanOrEqualTo(2);
                    assertThat(row.getLastVitals().getHeartRate()).as("the list's p2").isIn(tied);
                    assertThat(expected.getHeartRate()).as("the single read's p2").isIn(tied);
                } else {
                    assertThat(row.getLastVitals()).as("vitals of %s", row.getId()).usingRecursiveComparison()
                        .isEqualTo(expected);
                }
                assertThat(row.isAllergiesWithheld()).as("opt-out of %s", row.getId())
                    .isEqualTo(allergies.hasActiveSharingOptOut(row.getId()));
            }
        });
        assertThat(listed).filteredOn(PatientResponseDTO::isAllergiesWithheld).hasSize(4);
        assertThat(listed).filteredOn(r -> r.getId().equals(md5Uuid("p3"))).singleElement()
            .satisfies(r -> assertThat(r.getLastVitals().getHeartRate()).as("the other hospital's row is not read")
                .isNotEqualTo(120));
    }

    @Test
    @DisplayName("the admin's invoice aging, collection rate, write-offs and overdue count are the sums over every invoice")
    void theAdminSummaryIsTheSumOverEveryInvoice() {
        HospitalContextHolder.setContext(HospitalContext.builder().principalUserId(Desk.ADMIN.userId())
            .activeHospitalId(HOSPITAL).permittedHospitalIds(Set.of(HOSPITAL)).build());
        HospitalAdminSummaryDTO summary = new TransactionTemplate(transactions)
            .execute(tx -> adminDashboard.getSummary(HOSPITAL, LocalDate.now(), 10));
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            // The rule as the dashboard computed it before: every invoice of the hospital, loaded and summed here.
            List<BillingInvoice> all = invoices.findByHospital_Id(HOSPITAL, PageRequest.of(0, Integer.MAX_VALUE))
                .getContent();
            LocalDate today = LocalDate.now();
            List<BillingInvoice> open = all.stream()
                .filter(i -> i.getStatus() == InvoiceStatus.SENT || i.getStatus() == InvoiceStatus.PARTIALLY_PAID)
                .toList();
            var aging = summary.getInvoiceAging();
            bucket(aging.getCurrent(), open, i -> ChronoUnit.DAYS.between(i.getDueDate(), today) <= 0);
            bucket(aging.getDays1to30(), open, i -> between(i, today, 1, 30));
            bucket(aging.getDays31to60(), open, i -> between(i, today, 31, 60));
            bucket(aging.getDays61to90(), open, i -> between(i, today, 61, 90));
            bucket(aging.getOver90(), open, i -> ChronoUnit.DAYS.between(i.getDueDate(), today) > 90);
            assertThat(aging.getGrandTotal()).isEqualByComparingTo(open.stream()
                .map(HospitalAdminDashboardServiceImpl::stillOwed).reduce(BigDecimal.ZERO, BigDecimal::add));

            BigDecimal billed = all.stream().map(BillingInvoice::getTotalAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal collected = all.stream().map(BillingInvoice::getAmountPaid).reduce(BigDecimal.ZERO, BigDecimal::add);
            assertThat(summary.getPaymentCollectionRate()).isEqualTo(collected.multiply(BigDecimal.valueOf(100))
                .divide(billed, 1, RoundingMode.HALF_UP));

            List<BillingInvoice> cancelled = all.stream().filter(i -> i.getStatus() == InvoiceStatus.CANCELLED).toList();
            assertThat(summary.getWriteOffs().getCancelledCount()).isEqualTo(cancelled.size());
            assertThat(summary.getWriteOffs().getCancelledTotal()).isEqualByComparingTo(cancelled.stream()
                .map(i -> i.getTotalAmount().subtract(i.getAmountPaid())).reduce(BigDecimal.ZERO, BigDecimal::add));

            long overdue = invoices.findOverdue(today, List.of(InvoiceStatus.SENT, InvoiceStatus.PARTIALLY_PAID)).stream()
                .filter(i -> i.getHospital().getId().equals(HOSPITAL)).count();
            assertThat(summary.getBilling().getOverdueInvoices()).isEqualTo(overdue).isPositive();
        });
    }

    private static boolean between(BillingInvoice invoice, LocalDate today, long from, long to) {
        long days = ChronoUnit.DAYS.between(invoice.getDueDate(), today);
        return days >= from && days <= to;
    }

    private static void bucket(HospitalAdminSummaryDTO.InvoiceAgingBucket bucket, List<BillingInvoice> open,
                               Predicate<BillingInvoice> in) {
        List<BillingInvoice> matching = open.stream().filter(in).toList();
        assertThat(bucket.getCount()).as(bucket.getLabel()).isEqualTo(matching.size());
        assertThat(bucket.getTotal()).as(bucket.getLabel()).isEqualByComparingTo(matching.stream()
            .map(HospitalAdminDashboardServiceImpl::stillOwed).reduce(BigDecimal.ZERO, BigDecimal::add));
    }

    @Test
    @DisplayName("a list of invoices maps each invoice exactly as the single mapping does")
    void aListOfInvoicesMapsEachAsOne() throws Exception {
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            List<BillingInvoice> page = invoices.findByHospital_Id(HOSPITAL, PageRequest.of(0, 200)).getContent();
            var listed = page.stream().map(invoiceMapper.listMapping()).toList();
            var single = page.stream().map(invoiceMapper::toBillingInvoiceResponseDTO).toList();
            try {
                assertThat(json.writeValueAsString(listed)).isEqualTo(json.writeValueAsString(single));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
    }

    /** The same JSON, except that each {@code waitMinutes} may differ by the one minute that turned between reads. */
    private void sameRowsWithinAMinute(String batch, String perRow) throws Exception {
        tools.jackson.databind.JsonNode a = json.readTree(batch);
        tools.jackson.databind.JsonNode b = json.readTree(perRow);
        List<Long> waitsA = new ArrayList<>();
        List<Long> waitsB = new ArrayList<>();
        stripWaits(a, waitsA);
        stripWaits(b, waitsB);
        assertThat(a).isEqualTo(b);
        assertThat(waitsA).hasSameSizeAs(waitsB);
        for (int i = 0; i < waitsA.size(); i++) {
            assertThat(Math.abs(waitsA.get(i) - waitsB.get(i))).as("wait %d", i).isLessThanOrEqualTo(1L);
        }
    }

    private static void stripWaits(tools.jackson.databind.JsonNode node, List<Long> waits) {
        if (node instanceof tools.jackson.databind.node.ObjectNode object) {
            tools.jackson.databind.JsonNode wait = object.remove("waitMinutes");
            if (wait != null) {
                waits.add(wait.isNull() ? Long.MIN_VALUE : wait.asLong());
            }
        }
        node.forEach(child -> stripWaits(child, waits));
    }

    private void asDesk() {
        HospitalContextHolder.setContext(HospitalContext.builder().principalUserId(Desk.RECEPTION.userId())
            .activeHospitalId(HOSPITAL).permittedHospitalIds(Set.of(HOSPITAL)).build());
    }
}

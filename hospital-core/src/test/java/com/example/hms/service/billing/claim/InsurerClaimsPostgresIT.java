package com.example.hms.service.billing.claim;

import com.example.hms.enums.ClaimRefusalClass;
import com.example.hms.enums.ClaimRefusalResolution;
import com.example.hms.enums.ClaimWriteOffReason;
import com.example.hms.enums.InsurerClaimBatchStatus;
import com.example.hms.enums.InsurerPaymentMethod;
import com.example.hms.enums.InvoiceStatus;
import com.example.hms.enums.PayerShareStatus;
import com.example.hms.exception.ClientSafeAccessDeniedException;
import com.example.hms.exception.ConflictException;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.i18n.TestMessageSources;
import com.example.hms.model.BillingInvoice;
import com.example.hms.payload.dto.billing.InsurerClaimBatchDTO;
import com.example.hms.payload.dto.billing.InsurerClaimBatchRequestDTO;
import com.example.hms.payload.dto.billing.InsurerClaimBatchSharesRequestDTO;
import com.example.hms.payload.dto.billing.InsurerClaimBatchSubmitRequestDTO;
import com.example.hms.payload.dto.billing.InsurerClaimLineDTO;
import com.example.hms.payload.dto.billing.InsurerClaimRefusalRequestDTO;
import com.example.hms.payload.dto.billing.InsurerClaimSendDateRequestDTO;
import com.example.hms.payload.dto.billing.InsurerClaimWriteOffDTO;
import com.example.hms.payload.dto.billing.InsurerClaimWriteOffRequestDTO;
import com.example.hms.payload.dto.billing.InsurerPaymentAllocationRequestDTO;
import com.example.hms.payload.dto.billing.InsurerPaymentDTO;
import com.example.hms.payload.dto.billing.InsurerPaymentRequestDTO;
import com.example.hms.payload.dto.billing.InsurerReceivablesDTO;
import com.example.hms.repository.BillingInvoiceRepository;
import com.example.hms.repository.InvoicePayerShareRepository;
import com.example.hms.security.tenant.ActingScopeResolver;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.service.PdfClaimBordereauService;
import com.example.hms.service.billing.InvoiceCoverageService;
import com.example.hms.utility.InvoiceBalance;
import com.example.hms.utility.MessageUtil;
import com.example.hms.utility.RoleValidator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.MessageSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * Insurer claims plan PRs 2 to 4 on real PostgreSQL built by Liquibase (V455 to V458, QA D3983): the bordereau from
 * draft to sent, its exports, the payer's remittances with partial allocation, refusals by class, four-eyes
 * write-offs, the reports, and above all the money: on every line and share, after every step,
 * {@code claimed = paid + re-billed + written off + outstanding}, and no invoice total or patient payment moves.
 * The services are the real beans (their transactions and row locks are the real ones); only the caller's identity
 * and roles are stubbed. Foreign keys are off for the invoice and coverage rows, as in InvoiceCoveragePostgresIT.
 */
@Testcontainers
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({com.example.hms.security.EncryptionKeyHolder.class, InsurerClaimsPostgresIT.Beans.class,
    InsurerClaimAccess.class, InsurerClaimLineReader.class, InsurerClaimLedger.class, InsurerClaimDraftSync.class,
    InsurerClaimBatchService.class, InsurerClaimSettlementService.class, InsurerClaimReportService.class,
    PdfClaimBordereauService.class, InvoiceCoverageService.class})
@org.junit.jupiter.api.Timeout(300)
class InsurerClaimsPostgresIT {

    @TestConfiguration
    static class Beans {
        @Bean
        Clock clock() {
            // QA D4850: a bordereau is sent after its period ends, so the claims run on a fixed day after November.
            return Clock.fixed(TODAY.atTime(12, 0).toInstant(java.time.ZoneOffset.UTC), java.time.ZoneOffset.UTC);
        }

        @Bean
        MessageSource messageSource() {
            return TestMessageSources.bundles();
        }
    }

    @Container
    @SuppressWarnings("resource")
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
        .withDatabaseName("hms_insurer_claims")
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

    private static final LocalDate NOVEMBER = LocalDate.of(2026, 11, 10);
    private static final LocalDate OCTOBER = LocalDate.of(2026, 10, 20);
    private static final LocalDate FROM = LocalDate.of(2026, 11, 1);
    private static final LocalDate TO = LocalDate.of(2026, 11, 30);
    /** The hospital's day in these tests (the fixed clock): after the November period, so it can be sent. */
    static final LocalDate TODAY = LocalDate.of(2027, 1, 20);

    @MockitoBean private RoleValidator roles;
    @MockitoBean private ActingScopeResolver scope;
    @MockitoBean private AuditEventLogService audit;
    @MockitoBean private com.example.hms.service.billing.HospitalBillingPolicyService billingPolicy;

    @Autowired private InsurerClaimBatchService batches;
    @Autowired private InsurerClaimSettlementService settlement;
    @Autowired private InsurerClaimReportService reports;
    @Autowired private InvoiceCoverageService coverage;
    @Autowired private BillingInvoiceRepository invoices;
    @Autowired private InvoicePayerShareRepository shares;
    @Autowired private com.example.hms.repository.PatientInsuranceRepository policies;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactions;

    private TransactionTemplate tx;
    private UUID hospitalA;
    private UUID hospitalB;
    private UUID desk;
    private UUID accountant;
    private UUID admin;
    private UUID payerP;
    private UUID planP;
    private UUID payerQ;
    private UUID planQ;

    @AfterEach
    void resetLocale() {
        LocaleContextHolder.resetLocaleContext();
    }

    @BeforeEach
    void setUp() {
        MessageUtil.setMessageSource(TestMessageSources.bundles());
        LocaleContextHolder.setLocale(Locale.FRENCH);
        for (String table : List.of("billing.billing_invoices", "billing.invoice_items", "billing.invoice_payer_shares",
                "billing.payers", "billing.payer_plans", "billing.payer_plan_terms", "clinical.patient_insurances",
                "clinical.patients", "security.user_role_hospital_assignment", "billing.insurer_claim_batches",
                "billing.insurer_claim_lines", "billing.insurer_payments", "billing.insurer_payment_allocations",
                "billing.insurer_claim_refusals", "billing.insurer_claim_write_offs",
                "billing.invoice_payer_share_lines")) {
            jdbc.execute("ALTER TABLE " + table + " DISABLE TRIGGER ALL");
        }
        tx = new TransactionTemplate(transactions);
        hospitalA = hospital();
        hospitalB = hospital();
        accountant = UUID.randomUUID();
        admin = UUID.randomUUID();
        UUID role = UUID.randomUUID();
        jdbc.update("INSERT INTO security.roles (id, code, name, created_at, updated_at) VALUES (?, ?, ?, now(), now())",
            role, "ROLE_C_" + role.toString().substring(0, 8), "Caisse " + role.toString().substring(0, 8));
        desk = UUID.randomUUID();
        jdbc.update("""
            INSERT INTO security.user_role_hospital_assignment (id, user_id, role_id, hospital_id, is_active,
                assigned_at, created_at, updated_at)
            VALUES (?, ?, ?, ?, true, now(), now(), now())
            """, desk, UUID.randomUUID(), role, hospitalA);
        payerP = payer(hospitalA, "Mutuelle P");
        planP = plan(hospitalA, payerP);
        payerQ = payer(hospitalA, "Assureur Q");
        planQ = plan(hospitalA, payerQ);
        when(roles.canDecidePayerShare(any(), any())).thenReturn(true);
        when(roles.canSettleInsurerClaims(any(), any())).thenReturn(true);
        actAs(accountant, hospitalA);
    }

    private void actAs(UUID user, UUID hospital) {
        when(roles.getCurrentUserId()).thenReturn(user);
        when(scope.requirePinned()).thenReturn(hospital);
        when(roles.requireActiveHospitalId()).thenReturn(hospital);
    }

    private UUID hospital() {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO hospital.hospitals (id, name, code, active, created_at, updated_at)"
            + " VALUES (?, ?, ?, TRUE, now(), now())", id, "Clinique " + id.toString().substring(0, 6),
            "ICL-" + id.toString().substring(0, 8));
        return id;
    }

    private UUID payer(UUID hospital, String name) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO billing.payers (id, hospital_id, code, name, payer_type) VALUES (?, ?, ?, ?, 'MUTUELLE')",
            id, hospital, "P" + id.toString().substring(0, 6).toUpperCase(), name);
        return id;
    }

    /** A plan at 80 % with no ceiling. */
    private UUID plan(UUID hospital, UUID payer) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
            INSERT INTO billing.payer_plans (id, hospital_id, payer_id, code, name, effective_from)
            VALUES (?, ?, ?, 'BASE', 'Formule Base', DATE '2026-01-01')
            """, id, hospital, payer);
        jdbc.update("""
            INSERT INTO billing.payer_plan_terms (hospital_id, plan_id, default_coverage_percent, effective_from)
            VALUES (?, ?, 80, DATE '2026-01-01')
            """, hospital, id);
        return id;
    }

    /** One invoice of a new insured patient, issued: its payer share is 80 % of each line. */
    private record Issued(UUID invoice, UUID patient, UUID insurance, UUID share) {
    }

    private Issued issued(String lastName, UUID plan, LocalDate day, String... linePrices) {
        UUID patient = UUID.randomUUID();
        jdbc.update("""
            INSERT INTO clinical.patients (id, user_id, first_name, last_name, date_of_birth, phone_number_primary,
                is_active, chart_restricted, created_at, updated_at)
            VALUES (?, ?, 'Awa', ?, DATE '1990-06-15', ?, true, false, now(), now())
            """, patient, UUID.randomUUID(), lastName, "+226" + Math.abs(patient.hashCode()));
        UUID insurance = UUID.randomUUID();
        jdbc.update("""
            INSERT INTO clinical.patient_insurances (id, patient_id, assignment_id, provider_name, policy_number,
                is_primary, payer_plan_id, effective_date, created_at, updated_at)
            VALUES (?, ?, ?, 'P', ?, true, ?, DATE '2026-01-01', now(), now())
            """, insurance, patient, desk, "POL-" + lastName, plan);
        UUID invoice = UUID.randomUUID();
        BigDecimal total = BigDecimal.ZERO;
        for (String price : linePrices) {
            total = total.add(new BigDecimal(price));
        }
        jdbc.update("""
            INSERT INTO billing.billing_invoices (id, patient_id, hospital_id, invoice_number, invoice_date, due_date,
                total_amount, amount_paid, status, check_in_copay, created_at, updated_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, 0, 'DRAFT', false, now(), now())
            """, invoice, patient, hospitalA, "F-" + invoice.toString().substring(0, 8), day, day.plusDays(30), total);
        int minute = 1;
        for (String price : linePrices) {
            jdbc.update("""
                INSERT INTO billing.invoice_items (id, billing_invoice_id, item_description, quantity, item_category,
                    unit_price, total_price, assignment_id, price_source, coverage_category, created_at, updated_at)
                VALUES (gen_random_uuid(), ?, ?, 1, 'SERVICE', ?, ?, ?, 'MANUAL', 'CONSULTATION',
                    TIMESTAMP '2026-11-10 09:00' + make_interval(mins => ?), now())
                """, invoice, "Acte " + minute, new BigDecimal(price), new BigDecimal(price), desk, minute++);
        }
        tx.executeWithoutResult(status -> {
            BillingInvoice entity = invoices.findLockedById(invoice).orElseThrow();
            entity.setStatus(InvoiceStatus.SENT);
            coverage.applyAtIssue(entity, accountant);
            entity.setStatus(InvoiceBalance.settledStatusOf(entity));
            invoices.save(entity);
        });
        UUID share = jdbc.queryForObject("SELECT id FROM billing.invoice_payer_shares WHERE invoice_id = ?",
            UUID.class, invoice);
        return new Issued(invoice, patient, insurance, share);
    }

    private InsurerClaimBatchDTO draft(UUID payer) {
        return draft(payer, FROM, TO);
    }

    /** A draft asked for under a new key each time, as a page opened again asks for it. */
    private InsurerClaimBatchDTO draft(UUID payer, LocalDate from, LocalDate to) {
        return batches.create(InsurerClaimBatchRequestDTO.builder().payerId(payer).periodFrom(from).periodTo(to)
            .clientRequestId(UUID.randomUUID()).build());
    }

    @Test
    @DisplayName("QA r129 B-08: a period that has a draft is not prepared twice, even by two requests at once; "
        + "another period, another payer and a period whose draft was sent still get their own draft")
    void aPeriodIsPreparedOnce() throws Exception {
        Issued first = issued("Premier", planP, NOVEMBER, "5000");
        issued("AutrePayeur", planQ, NOVEMBER, "4000");

        InsurerClaimBatchDTO draft = draft(payerP);
        assertThat(draft.getLines()).extracting(InsurerClaimLineDTO::getShareId).containsOnly(first.share());
        // Asked again under another key (the page opened again): the standing draft, with its lines.
        InsurerClaimBatchDTO again = draft(payerP);
        assertThat(again.getId()).isEqualTo(draft.getId());
        assertThat(again.getLines()).extracting(InsurerClaimLineDTO::getShareId).containsOnly(first.share());
        assertThat(draftsOf(payerP)).isEqualTo(1);
        // Another period and another payer are other bordereaux.
        assertThat(draft(payerP, FROM.plusDays(1), TO).getId()).isNotEqualTo(draft.getId());
        assertThat(draft(payerQ).getId()).isNotEqualTo(draft.getId());
        assertThat(draftsOf(payerP)).isEqualTo(2);

        // Two requests at the same moment, each under its own key, for a period with no draft yet: one draft.
        LocalDate from = FROM.plusDays(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<UUID>> asked = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            Callable<UUID> attempt = () -> {
                LocaleContextHolder.setLocale(Locale.FRENCH);
                start.await();
                return draft(payerP, from, TO).getId();
            };
            asked.add(pool.submit(attempt));
        }
        start.countDown();
        UUID one = asked.get(0).get(60, TimeUnit.SECONDS);
        UUID other = asked.get(1).get(60, TimeUnit.SECONDS);
        pool.shutdownNow();
        assertThat(one).isEqualTo(other);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM billing.insurer_claim_batches WHERE hospital_id = ?"
            + " AND payer_id = ? AND period_from = ?", Integer.class, hospitalA, payerP, from)).isEqualTo(1);

        // Once the draft is sent, the period can be prepared again (for what became claimable since).
        batches.submit(draft.getId(), new InsurerClaimBatchSubmitRequestDTO());
        assertThat(draft(payerP).getId()).isNotEqualTo(draft.getId());
    }

    private int draftsOf(UUID payer) {
        return jdbc.queryForObject("SELECT count(*) FROM billing.insurer_claim_batches WHERE hospital_id = ?"
            + " AND payer_id = ? AND status = 'DRAFT'", Integer.class, hospitalA, payer);
    }

    private InsurerClaimBatchDTO sent(UUID payer) {
        InsurerClaimBatchDTO draft = draft(payer);
        return batches.submit(draft.getId(),
            InsurerClaimBatchSubmitRequestDTO.builder().submittedOn(TODAY.minusDays(40)).build());
    }

    private InsurerPaymentRequestDTO payment(String amount, String reference, InsurerPaymentAllocationRequestDTO... on) {
        return InsurerPaymentRequestDTO.builder().payerId(payerP).amount(new BigDecimal(amount))
            .receivedDate(TODAY).method(InsurerPaymentMethod.BANK_TRANSFER).reference(reference)
            .allocations(List.of(on)).clientRequestId(UUID.randomUUID()).build();
    }

    private static InsurerPaymentAllocationRequestDTO on(UUID line, String amount) {
        return new InsurerPaymentAllocationRequestDTO(line, new BigDecimal(amount));
    }

    private InsurerClaimRefusalRequestDTO refusal(String amount, ClaimRefusalClass reasonClass,
                                                  ClaimRefusalResolution resolution) {
        return InsurerClaimRefusalRequestDTO.builder().amount(new BigDecimal(amount)).reasonClass(reasonClass)
            .reason("Motif de l'organisme").resolution(resolution).decidedOn(TODAY)
            .writeOffReason(resolution == ClaimRefusalResolution.WRITE_OFF_REQUEST
                ? ClaimWriteOffReason.CONTRACTUAL_ADJUSTMENT : null)
            .supportingDocument(resolution == ClaimRefusalResolution.WRITE_OFF_REQUEST ? "Courrier du 12/11" : null)
            .clientRequestId(UUID.randomUUID()).build();
    }

    private BigDecimal money(String sql, Object... args) {
        return jdbc.queryForObject(sql, BigDecimal.class, args);
    }

    private String text(String sql, Object... args) {
        return jdbc.queryForObject(sql, String.class, args);
    }

    /* ---------------------------------------------------------------- tests */

    /**
     * The insurance identifiers behind their switch, on the migrated schema (V533). In both positions the
     * bordereau, its CSV and its PDF show the same record number, policy number and subscriber, and claim the
     * same amounts; only what the tables hold differs. The policy lookups, the rebuild run and the usage report
     * run on PostgreSQL.
     */
    @org.junit.jupiter.params.ParameterizedTest(name = "identifiers stored encrypted: {0}")
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    @DisplayName("the bordereau, its CSV and its PDF are the same whether the insurance identifiers are stored "
        + "encrypted or not; the policy is found by its number; the index run completes")
    void theBordereauIsTheSameWithTheInsuranceIdentifiersEncrypted(boolean encrypted) throws Exception {
        com.example.hms.security.crypto.EncryptionKeyRing indexRingBefore =
            com.example.hms.security.BlindIndexKeyHolder.getRing();
        boolean switchBefore = com.example.hms.security.IdentifierEncryptionSwitch.isOn();
        com.example.hms.security.BlindIndexKeyHolder.setRingForTesting(
            com.example.hms.security.index.IndexTestKeys.single());
        com.example.hms.security.IdentifierEncryptionSwitch.setForTesting(encrypted);
        try {
            // V533: the entry column is there, and the identifier columns can hold an encrypted value.
            assertThat(jdbc.queryForList("""
                SELECT table_name || '.' || column_name FROM information_schema.columns
                 WHERE data_type = 'text' AND (
                       (table_schema = 'clinical' AND table_name = 'patient_insurances'
                            AND column_name IN ('policy_number', 'group_number', 'subscriber_name'))
                    OR (table_schema = 'clinical' AND table_name = 'patient_guarantors'
                            AND column_name IN ('full_name', 'phone', 'email', 'address'))
                    OR (table_schema = 'billing' AND table_name = 'insurer_claim_lines'
                            AND column_name IN ('patient_mrn', 'policy_number'))
                    OR (table_schema = 'clinical' AND table_name = 'eligibility_checks'
                            AND column_name IN ('member_id', 'payer_response_text')))
                """, String.class)).hasSize(11);
            assertThat(jdbc.queryForObject("""
                SELECT character_maximum_length FROM information_schema.columns
                 WHERE table_schema = 'clinical' AND table_name = 'patient_insurances'
                   AND column_name = 'policy_number_bidx'
                """, Integer.class)).isEqualTo(com.example.hms.security.BlindIndex.MAX_STORED_LENGTH);

            Issued kone = issued("Kone", planP, NOVEMBER, "6000");
            jdbc.update("""
                INSERT INTO clinical.patient_hospital_registrations
                    (id, mrn, patient_id, hospital_id, registration_date, is_active, stay_status, created_at, updated_at)
                VALUES (gen_random_uuid(), 'MRN-KONE-01', ?, ?, CURRENT_DATE, true, 'REGISTERED', now(), now())
                """, kone.patient(), hospitalA);
            // The desk completes the coverage: the row is written by the application, as the switch says.
            tx.executeWithoutResult(status -> {
                com.example.hms.model.PatientInsurance row = policies.findById(kone.insurance()).orElseThrow();
                row.setSubscriberName("Moussa Kone");
                row.setGroupNumber("GRP-42");
                policies.save(row);
            });
            java.util.Map<String, Object> coverageRow = jdbc.queryForMap(
                "SELECT policy_number, group_number, subscriber_name, policy_number_bidx"
                    + " FROM clinical.patient_insurances WHERE id = ?", kone.insurance());
            assertThat(coverageRow).containsEntry("policy_number_bidx",
                com.example.hms.security.index.InsurancePolicyIndex.entry("POL-Kone"));
            if (encrypted) {
                assertThat(coverageRow.get("policy_number").toString()).startsWith("gcm").doesNotContain("POL-Kone");
                assertThat(coverageRow.get("group_number").toString()).startsWith("gcm");
                assertThat(coverageRow.get("subscriber_name").toString()).startsWith("gcm").doesNotContain("Kone");
            } else {
                assertThat(coverageRow).containsEntry("policy_number", "POL-Kone").containsEntry("group_number", "GRP-42")
                    .containsEntry("subscriber_name", "Moussa Kone");
            }

            // The policy is found by its number, whatever its case, at its hospital only.
            assertThat(policies
                .findFirstByPatient_IdAndAssignment_Hospital_IdAndProviderNameIgnoreCaseAndPolicyNumberIgnoreCase(
                    kone.patient(), hospitalA, "p", "pol-kone"))
                .map(com.example.hms.model.PatientInsurance::getId).contains(kone.insurance());
            assertThat(policies
                .findFirstByPatient_IdAndAssignment_Hospital_IdAndProviderNameIgnoreCaseAndPolicyNumberIgnoreCase(
                    kone.patient(), hospitalB, "p", "pol-kone")).isEmpty();
            assertThat(policies.existsByPatient_IdAndPolicyNumberIgnoreCaseAndAssignment_Hospital_Id(
                kone.patient(), "POL-KONE", hospitalA)).isTrue();
            assertThat(policies.existsByPatient_IdAndPolicyNumberIgnoreCaseAndAssignment_Hospital_Id(
                kone.patient(), "POLKONE", hospitalA)).as("the whole number: its separator counts").isFalse();

            // The bordereau: the same lines and the same money in both positions.
            InsurerClaimBatchDTO draft = draft(payerP);
            InsurerClaimBatchDTO submitted = batches.submit(draft.getId(), new InsurerClaimBatchSubmitRequestDTO());
            assertThat(submitted.getLines()).singleElement().satisfies(line -> {
                assertThat(line.getPatientName()).isEqualTo("Awa Kone");
                assertThat(line.getPatientMrn()).isEqualTo("MRN-KONE-01");
                assertThat(line.getPolicyNumber()).isEqualTo("POL-Kone");
                assertThat(line.getSubscriberName()).isEqualTo("Moussa Kone");
                assertThat(line.getGrossAmount()).isEqualByComparingTo("6000");
                assertThat(line.getClaimedAmount()).isEqualByComparingTo("4800");
            });
            assertThat(submitted.getGrossTotal()).isEqualByComparingTo("6000");
            assertThat(submitted.getPatientTotal()).isEqualByComparingTo("1200");
            assertThat(submitted.getClaimedTotal()).isEqualByComparingTo("4800");
            assertThat(money("SELECT sum(claimed_amount) FROM billing.insurer_claim_lines WHERE batch_id = ?",
                draft.getId())).isEqualByComparingTo("4800");

            // What the line snapshot holds in the table.
            java.util.Map<String, Object> lineRow = jdbc.queryForMap(
                "SELECT patient_mrn, policy_number FROM billing.insurer_claim_lines WHERE batch_id = ?", draft.getId());
            if (encrypted) {
                assertThat(lineRow.get("patient_mrn").toString()).startsWith("gcm").doesNotContain("MRN-KONE");
                assertThat(lineRow.get("policy_number").toString()).startsWith("gcm").doesNotContain("POL-Kone");
            } else {
                assertThat(lineRow).containsEntry("patient_mrn", "MRN-KONE-01").containsEntry("policy_number", "POL-Kone");
            }

            // The exports print what they printed: never a stored form.
            String csv = new String(reports.bordereauCsv(draft.getId(), Locale.FRENCH).content(), StandardCharsets.UTF_8);
            assertThat(csv).contains("\"MRN-KONE-01\"").contains("\"POL-Kone\"").contains("\"Moussa Kone\"")
                .contains(";6000;1200;4800;").doesNotContain("gcm1:").doesNotContain("gcm2:");
            String pdf;
            try (org.apache.pdfbox.pdmodel.PDDocument document = org.apache.pdfbox.pdmodel.PDDocument.load(
                    reports.bordereauPdf(draft.getId(), Locale.FRENCH).content())) {
                pdf = new org.apache.pdfbox.text.PDFTextStripper().getText(document);
            }
            assertThat(pdf).contains("POL-Kone").contains("Moussa Kone").contains("Awa Kone").doesNotContain("gcm1:")
                .doesNotContain("gcm2:");

            // The index run and the usage report on PostgreSQL: every coverage row ends up indexed.
            com.example.hms.security.rotation.KeyRings rings = new com.example.hms.security.rotation.KeyRings(null);
            com.example.hms.security.rotation.IdentifierIndexReport run =
                new com.example.hms.security.rotation.IdentifierIndexRebuildService(jdbc, transactions, rings, audit, 0,
                    false).run(10_000, null);
            assertThat(run.outcome()).as(run.toString())
                .isEqualTo(com.example.hms.security.rotation.IdentifierIndexReport.Outcome.COMPLETE);
            com.example.hms.security.rotation.IdentifierIndexUsageScanner.Result usage =
                new com.example.hms.security.rotation.IdentifierIndexUsageScanner(jdbc, rings).scan("legacy");
            assertThat(usage.tables()).filteredOn(table -> "clinical.patient_insurances".equals(table.table()))
                .singleElement().satisfies(table -> {
                    assertThat(table.isCurrent()).isTrue();
                    assertThat(table.rows()).isEqualTo(table.onActiveKey()).isPositive();
                });
            assertThat(usage.keyIds()).containsExactly("legacy");
        } finally {
            com.example.hms.security.BlindIndexKeyHolder.setRingForTesting(indexRingBefore);
            com.example.hms.security.IdentifierEncryptionSwitch.setForTesting(switchBefore);
        }
    }

    @Test
    @DisplayName("a November draft for payer P proposes exactly P's open November shares; sent, it is numbered, "
        + "frozen and reprints the same; a share is on one bordereau at a time; cancelled, its shares are open again")
    void theBordereauFromDraftToSent() {
        Issued sawadogo = issued("Sawadogo", planP, NOVEMBER, "2000", "5000");
        Issued kabore = issued("Kabore", planP, NOVEMBER, "10000");
        jdbc.update("UPDATE clinical.patients SET first_name = '=CMD|calc' WHERE id = ?", kabore.patient());
        Issued october = issued("Octobre", planP, OCTOBER, "3000");
        issued("AutrePayeur", planQ, NOVEMBER, "4000");

        InsurerClaimBatchDTO draft = draft(payerP);
        assertThat(draft.getStatus()).isEqualTo("DRAFT");
        assertThat(draft.getNumber()).isNull();
        assertThat(draft.getLines()).extracting(InsurerClaimLineDTO::getShareId)
            .containsOnly(sawadogo.share(), kabore.share()).hasSize(3);
        assertThat(draft.getClaimedTotal()).isEqualByComparingTo("13600");
        // The coverage was never verified: a warning, which does not stop the sending.
        assertThat(draft.getWarningCount()).isPositive();

        // A share is on one bordereau at a time: a second draft finds nothing, and adding it by hand is refused.
        // QA r129 B-08: the same period again answers the first draft, so the second one is of another period.
        InsurerClaimBatchDTO second = draft(payerP, FROM.plusDays(1), TO);
        assertThat(second.getLines()).isEmpty();
        UUID secondId = second.getId();
        InsurerClaimBatchSharesRequestDTO add = InsurerClaimBatchSharesRequestDTO.builder()
            .add(List.of(sawadogo.share())).build();
        assertThatThrownBy(() -> batches.changeShares(secondId, add))
            .isInstanceOfSatisfying(FieldBusinessException.class,
                refused -> assertThat(refused.getFieldErrors()).containsOnlyKeys("add"));
        // QA D6206, D6311 (r94): the October share of the same payer is not added by hand to the November
        // bordereau: a bordereau claims the care of its own period only.
        InsurerClaimBatchSharesRequestDTO addOctober = InsurerClaimBatchSharesRequestDTO.builder()
            .add(List.of(october.share())).build();
        refusedOn(() -> batches.changeShares(secondId, addOctober), "add", "au 30 nov. 2026");
        assertThat(batches.get(secondId).getLines()).isEmpty();
        // The draft screen is offered only the shares it accepts: never the October one.
        assertThat(batches.addableShareIds(secondId)).doesNotContain(october.share());
        batches.deleteDraft(secondId);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM billing.insurer_claim_lines WHERE batch_id = ?",
            Integer.class, secondId)).isZero();

        // The documents sent with an act are typed on the draft and read back; a card number is never one.
        UUID documented = draft.getLines().get(0).getId();
        assertThat(batches.setLineDocuments(draft.getId(), documented, " Ordonnance, compte rendu ").getLines())
            .filteredOn(line -> line.getId().equals(documented)).singleElement()
            .satisfies(line -> assertThat(line.getAttachedDocuments()).isEqualTo("Ordonnance, compte rendu"));
        assertThatThrownBy(() -> batches.setLineDocuments(draft.getId(), documented, "4111 1111 1111 1111"))
            .isInstanceOf(FieldBusinessException.class);

        InsurerClaimBatchDTO submitted = batches.submit(draft.getId(), new InsurerClaimBatchSubmitRequestDTO());
        assertThat(submitted.getLines()).filteredOn(line -> line.getId().equals(documented)).singleElement()
            .satisfies(line -> assertThat(line.getAttachedDocuments()).isEqualTo("Ordonnance, compte rendu"));
        // The day the payer received the file is kept apart from the sending date, never before it, never to come.
        com.example.hms.payload.dto.billing.InsurerClaimBatchReceiptRequestDTO early =
            new com.example.hms.payload.dto.billing.InsurerClaimBatchReceiptRequestDTO(TODAY.minusDays(1),
                null);
        assertThatThrownBy(() -> batches.recordPayerReceipt(draft.getId(), early))
            .isInstanceOf(FieldBusinessException.class);
        assertThat(batches.recordPayerReceipt(draft.getId(),
            new com.example.hms.payload.dto.billing.InsurerClaimBatchReceiptRequestDTO(TODAY, "REC-981"))
            .getPayerReceivedOn()).isEqualTo(TODAY);
        assertThat(batches.get(draft.getId()).getPayerReference()).isEqualTo("REC-981");
        assertThat(submitted.getStatus()).isEqualTo("SUBMITTED");
        // A sent bordereau takes no more shares: none is offered to add.
        assertThat(batches.addableShareIds(draft.getId())).isEmpty();
        // QA D4856 (r82): one invoice's acts are listed in the invoice's own order (posted 09:01, then 09:02).
        assertThat(submitted.getLines()).filteredOn(line -> line.getInvoiceId().equals(sawadogo.invoice()))
            .extracting(line -> line.getGrossAmount().intValue()).containsExactly(2000, 5000);
        assertThat(submitted.getNumber()).isEqualTo("BORD-" + TODAY.getYear() + "-0001");
        assertThat(submitted.getGrossTotal()).isEqualByComparingTo("17000");
        assertThat(submitted.getPatientTotal()).isEqualByComparingTo("3400");
        assertThat(submitted.getClaimedTotal()).isEqualByComparingTo("13600");
        // The totals are the sum of the lines and the sum of the shares.
        assertThat(money("SELECT sum(claimed_amount) FROM billing.insurer_claim_lines WHERE batch_id = ?",
            draft.getId())).isEqualByComparingTo("13600");
        assertThat(money("SELECT sum(amount) FROM billing.invoice_payer_shares WHERE id IN (?, ?)", sawadogo.share(),
            kabore.share())).isEqualByComparingTo("13600");
        assertThat(text("SELECT status FROM billing.invoice_payer_shares WHERE id = ?", sawadogo.share()))
            .isEqualTo("CLAIMED");
        // QA D3983: a claimed share is refused on its bordereau, never wholly from the share list; the database
        // update itself only refuses an open share, so the patient's balance never moves from here.
        assertThatThrownBy(() -> coverage.reject(sawadogo.invoice(), sawadogo.share(), "Hors délai"))
            .isInstanceOf(ConflictException.class);
        Integer rejectedWhole = tx.execute(status -> shares.rejectWhole(sawadogo.share(), hospitalA, accountant,
            java.time.LocalDateTime.now(), "Hors délai"));
        assertThat(rejectedWhole).isZero();
        assertThat(text("SELECT status FROM billing.invoice_payer_shares WHERE id = ?", sawadogo.share()))
            .isEqualTo("CLAIMED");
        // Sent again (a retry): the same bordereau, the same number, nothing claimed twice.
        assertThat(batches.submit(draft.getId(), null).getNumber()).isEqualTo(submitted.getNumber());

        // A rename and a policy edit after the sending change nothing on the bordereau.
        jdbc.update("UPDATE clinical.patients SET last_name = 'Renomme' WHERE id = ?", sawadogo.patient());
        jdbc.update("UPDATE clinical.patient_insurances SET policy_number = 'CHANGED' WHERE id = ?",
            sawadogo.insurance());
        InsurerClaimBatchDTO reread = batches.get(draft.getId());
        assertThat(reread.getLines()).extracting(InsurerClaimLineDTO::getPatientName)
            .contains("Awa Sawadogo").doesNotContain("Awa Renomme");
        assertThat(reread.getLines()).extracting(InsurerClaimLineDTO::getPolicyNumber).doesNotContain("CHANGED");

        // The CSV and the PDF: the same lines and totals; a name that starts like a formula is neutralised.
        String csv = new String(reports.bordereauCsv(draft.getId(), Locale.FRENCH).content(), StandardCharsets.UTF_8);
        assertThat(csv).startsWith("﻿").contains("\"'=CMD|calc").doesNotContain(";\"=CMD");
        // the head, three lines, the total, and the fiscal notice row (an unknown attachment: « Document de gestion »)
        assertThat(csv.split("\r\n")).hasSize(1 + 3 + 1 + 1).endsWith("\"Document de gestion\"");
        assertThat(csv).contains("\"TOTAL\"").contains(";17000;3400;13600;");
        assertThat(new String(reports.bordereauPdf(draft.getId(), Locale.FRENCH).content(), 0, 4,
            StandardCharsets.ISO_8859_1)).isEqualTo("%PDF");

        // The database itself refuses a second live line for the same act, and a line closed above its claim.
        UUID lineId = submitted.getLines().get(0).getId();
        assertThatThrownBy(() -> jdbc.update("""
            INSERT INTO billing.insurer_claim_lines (hospital_id, batch_id, share_id, invoice_id, invoice_item_id,
                claimed_amount)
            SELECT hospital_id, batch_id, share_id, invoice_id, invoice_item_id, claimed_amount
              FROM billing.insurer_claim_lines WHERE id = ?
            """, lineId)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(
            "UPDATE billing.insurer_claim_lines SET paid_amount = claimed_amount + 1 WHERE id = ?", lineId))
            .isInstanceOf(DataIntegrityViolationException.class);

        // Cancelled with a reason while the payer has not answered: the shares are open again and claimable.
        assertThatThrownBy(() -> batches.cancel(draft.getId(), " ")).isInstanceOf(FieldBusinessException.class);
        InsurerClaimBatchDTO cancelled = batches.cancel(draft.getId(), "Envoyé au mauvais organisme");
        assertThat(cancelled.getStatus()).isEqualTo("CANCELLED");
        // QA r117 M-06: the answer, the detail and the list say the same: the payer, what was asked, nothing due.
        InsurerClaimBatchDTO listed = batches.list(List.of(InsurerClaimBatchStatus.CANCELLED), null, null, null)
            .content().stream().filter(row -> row.getId().equals(draft.getId())).findFirst().orElseThrow();
        for (InsurerClaimBatchDTO read : List.of(cancelled, batches.get(draft.getId()), listed)) {
            assertThat(read.getPayerName()).isEqualTo(submitted.getPayerName()).isNotBlank();
            assertThat(read.getClaimedTotal()).isEqualByComparingTo(submitted.getClaimedTotal()).isPositive();
            assertThat(read.getOutstandingTotal()).isZero();
        }
        assertThat(cancelled.getLines()).isNotEmpty()
            .allSatisfy(line -> assertThat(line.getOutstandingAmount()).isZero());
        assertThat(text("SELECT status FROM billing.invoice_payer_shares WHERE id = ?", sawadogo.share()))
            .isEqualTo("OPEN");
        assertThat(draft(payerP).getLines()).hasSize(3);
    }

    @Test
    @DisplayName("QA r77: a share of 11 800, the payer pays 9 000 with a date and a reference, refuses 2 800 for a "
        + "patient-side reason: the patient's balance rises by exactly 2 800; a retry records one payment; the "
        + "payment is reversed only by another person")
    void aPartialPaymentThenARebilledRefusal() {
        Issued invoice = issued("Ouedraogo", planP, NOVEMBER, "14750");
        InsurerClaimBatchDTO batch = sent(payerP);
        UUID line = batch.getLines().get(0).getId();
        BigDecimal dueBefore = tx.execute(s -> InvoiceBalance.dueOf(invoices.findById(invoice.invoice()).orElseThrow()));
        assertThat(dueBefore).isEqualByComparingTo("2950");

        InsurerPaymentRequestDTO request = payment("9000", "VIR-2026-0042", on(line, "9000"));
        InsurerPaymentDTO paid = settlement.recordPayment(request);
        assertThat(settlement.recordPayment(request).getId()).as("the same key answers with the same payment")
            .isEqualTo(paid.getId());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM billing.insurer_payments WHERE hospital_id = ?",
            Integer.class, hospitalA)).isEqualTo(1);
        assertThat(paid.getUnallocatedAmount()).isEqualByComparingTo("0");
        assertThat(text("SELECT status FROM billing.invoice_payer_shares WHERE id = ?", invoice.share()))
            .isEqualTo("PARTIALLY_PAID");
        assertThat(batches.get(batch.getId()).getOutstandingTotal()).isEqualByComparingTo("2800");
        // The same reference under another key is the same remittance: refused.
        assertThatThrownBy(() -> settlement.recordPayment(payment("9000", "vir-2026-0042")))
            .isInstanceOfSatisfying(FieldBusinessException.class,
                refused -> assertThat(refused.getFieldErrors()).containsOnlyKeys("reference"));
        // No more than the line still expects, and a card number is never a reference.
        assertThatThrownBy(() -> settlement.recordPayment(payment("5000", "VIR-2", on(line, "2801"))))
            .isInstanceOf(FieldBusinessException.class);
        assertThatThrownBy(() -> settlement.recordPayment(payment("100", "4111 1111 1111 1111")))
            .isInstanceOf(FieldBusinessException.class);

        // A provider fault is never the patient's debt; a patient-side reason can be, for exactly the amount.
        assertThatThrownBy(() -> settlement.refuse(line,
            refusal("2800", ClaimRefusalClass.PROVIDER_FAULT, ClaimRefusalResolution.REBILL_PATIENT)))
            .isInstanceOfSatisfying(FieldBusinessException.class,
                refused -> assertThat(refused.getFieldErrors()).containsOnlyKeys("resolution"));
        InsurerClaimBatchDTO after = settlement.refuse(line,
            refusal("2800", ClaimRefusalClass.PATIENT_SIDE, ClaimRefusalResolution.REBILL_PATIENT));
        assertThat(after.getStatus()).isEqualTo("SETTLED");
        assertThat(after.getLines().get(0).getRefusals()).singleElement()
            .satisfies(row -> assertThat(row.getResolution()).isEqualTo("REBILL_PATIENT"));
        BigDecimal dueAfter = tx.execute(s -> InvoiceBalance.dueOf(invoices.findById(invoice.invoice()).orElseThrow()));
        assertThat(dueAfter.subtract(dueBefore)).isEqualByComparingTo("2800");
        assertThat(money("SELECT payer_share_total FROM billing.billing_invoices WHERE id = ?", invoice.invoice()))
            .isEqualByComparingTo("9000");
        assertThat(money("SELECT sum(payer_share_amount) FROM billing.invoice_items WHERE billing_invoice_id = ?",
            invoice.invoice())).as("the lines still add up to the invoice's payer share").isEqualByComparingTo("9000");
        assertThat(money("SELECT total_amount FROM billing.billing_invoices WHERE id = ?", invoice.invoice()))
            .as("the invoice total never moves").isEqualByComparingTo("14750");
        assertThat(text("SELECT status FROM billing.invoice_payer_shares WHERE id = ?", invoice.share()))
            .isEqualTo("PAID");
        // The refused amount is available again under the beneficiary's annual ceiling.
        assertThat(shares.sumUsedInYear(invoice.insurance(), hospitalA, 2026, UUID.randomUUID()))
            .isEqualByComparingTo("9000");

        // Reversed by another hospital admin or accountant, never by the person who recorded it.
        assertThatThrownBy(() -> settlement.reversePayment(paid.getId(), "Erreur de saisie"))
            .isInstanceOf(ConflictException.class);
        actAs(admin, hospitalA);
        assertThat(settlement.reversePayment(paid.getId(), "Erreur de saisie").getStatus()).isEqualTo("REVERSED");
        assertThat(text("SELECT status FROM billing.invoice_payer_shares WHERE id = ?", invoice.share()))
            .isEqualTo("CLAIMED");
        InsurerClaimBatchDTO reopened = batches.get(batch.getId());
        assertThat(reopened.getStatus()).isEqualTo("PARTIALLY_SETTLED");
        assertThat(reopened.getPaidTotal()).isEqualByComparingTo("0");
        assertThat(reopened.getOutstandingTotal()).isEqualByComparingTo("9000");
        assertThat(money("SELECT amount_paid FROM billing.billing_invoices WHERE id = ?", invoice.invoice()))
            .as("an insurer payment never touches what the patient paid").isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("a write-off is asked by one person and approved by another; it never raises what the patient owes; "
        + "another hospital finds nothing")
    void writeOffsAreFourEyesAndTenancyHolds() {
        Issued invoice = issued("Traore", planP, NOVEMBER, "10000");
        InsurerClaimBatchDTO batch = sent(payerP);
        UUID line = batch.getLines().get(0).getId();

        InsurerClaimWriteOffRequestDTO ask = InsurerClaimWriteOffRequestDTO.builder().amount(new BigDecimal("3000"))
            .reasonCode(ClaimWriteOffReason.COMMERCIAL_WAIVER).reason("Accord amiable").supportingDocument("Lettre 14")
            .clientRequestId(UUID.randomUUID()).build();
        InsurerClaimWriteOffDTO asked = settlement.requestWriteOff(line, ask);
        assertThat(settlement.requestWriteOff(line, ask).getId()).isEqualTo(asked.getId());
        assertThat(asked.getStatus()).isEqualTo("REQUESTED");
        // Held: the line takes at most 5 000 more while the request waits.
        assertThatThrownBy(() -> settlement.recordPayment(payment("8000", "VIR-9", on(line, "5001"))))
            .isInstanceOf(FieldBusinessException.class);
        assertThatThrownBy(() -> settlement.approveWriteOff(asked.getId())).isInstanceOf(ConflictException.class);

        // Another hospital: the line, the bordereau, the write-off and the reports hold nothing of hospital A.
        actAs(admin, hospitalB);
        assertThatThrownBy(() -> batches.get(batch.getId())).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> settlement.approveWriteOff(asked.getId()))
            .isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> settlement.refuse(line,
            refusal("100", ClaimRefusalClass.DISPUTED, ClaimRefusalResolution.CONTEST)))
            .isInstanceOf(ResourceNotFoundException.class);
        assertThat(batches.list(null, null, null, null).content()).isEmpty();
        assertThat(settlement.listWriteOffs(null)).isEmpty();
        assertThat(reports.ageing(null).rows()).isEmpty();

        actAs(admin, hospitalA);
        assertThat(settlement.listWriteOffs(null)).singleElement()
            .satisfies(row -> assertThat(row.isRequestedByMe()).isFalse());
        assertThat(settlement.approveWriteOff(asked.getId()).getStatus()).isEqualTo("APPROVED");
        assertThat(money("SELECT written_off_amount FROM billing.invoice_payer_shares WHERE id = ?", invoice.share()))
            .isEqualByComparingTo("3000");
        assertThat(money("SELECT payer_share_total FROM billing.billing_invoices WHERE id = ?", invoice.invoice()))
            .as("a write-off is never the patient's debt").isEqualByComparingTo("8000");
        assertThat(shares.sumUsedInYear(invoice.insurance(), hospitalA, 2026, UUID.randomUUID()))
            .isEqualByComparingTo("5000");

        // A role that settles nothing is refused before anything is read.
        when(roles.canSettleInsurerClaims(any(), any())).thenReturn(false);
        assertThatThrownBy(() -> settlement.recordPayment(payment("100", "VIR-X")))
            .isInstanceOf(ClientSafeAccessDeniedException.class);
        assertThatThrownBy(() -> settlement.refuse(line,
            refusal("100", ClaimRefusalClass.PATIENT_SIDE, ClaimRefusalResolution.REBILL_PATIENT)))
            .isInstanceOf(ClientSafeAccessDeniedException.class);
    }

    @Test
    @DisplayName("two people allocating to the same line at the same moment cannot overpay it")
    void concurrentAllocationsNeverOverpay() throws Exception {
        issued("Zongo", planP, NOVEMBER, "5000");
        UUID line = sent(payerP).getLines().get(0).getId();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            String reference = "VIR-C" + i;
            Callable<Boolean> attempt = () -> {
                LocaleContextHolder.setLocale(Locale.FRENCH);
                start.await();
                try {
                    settlement.recordPayment(payment("3000", reference, on(line, "3000")));
                    return true;
                } catch (FieldBusinessException | ConflictException refused) {
                    return false;
                }
            };
            results.add(pool.submit(attempt));
        }
        start.countDown();
        int won = 0;
        for (Future<Boolean> result : results) {
            won += Boolean.TRUE.equals(result.get(60, TimeUnit.SECONDS)) ? 1 : 0;
        }
        pool.shutdownNow();
        assertThat(won).isEqualTo(1);
        assertThat(money("SELECT paid_amount FROM billing.insurer_claim_lines WHERE id = ?", line))
            .isEqualByComparingTo("3000");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM billing.insurer_payments WHERE hospital_id = ?",
            Integer.class, hospitalA)).isEqualTo(1);
    }

    @Test
    @DisplayName("review of #1394 (F1): a credit note that would move a share's split while its bordereau is being "
        + "sent waits for the sending, then is refused; the bordereau, the share and the invoice keep the same acts "
        + "and nothing deadlocks")
    void aCreditNoteRacingTheSendingNeverLeavesAStaleBordereau() throws Exception {
        UUID payerR = payer(hospitalA, "Mutuelle R");
        UUID planR = plan(hospitalA, payerR);
        jdbc.update("UPDATE billing.payer_plan_terms SET per_invoice_ceiling = 10000 WHERE plan_id = ?", planR);
        // 80 % with a ceiling of 10 000 per invoice, in line order: 5 000 and 20 000 give 4 000 + 6 000.
        Issued invoice = issued("Plafond", planR, NOVEMBER, "5000", "20000");
        assertThat(money("SELECT amount FROM billing.invoice_payer_shares WHERE id = ?", invoice.share()))
            .isEqualByComparingTo("10000");
        InsurerClaimBatchDTO draft = draft(payerR);
        assertThat(draft.getLines()).extracting(InsurerClaimLineDTO::getClaimedAmount)
            .usingComparatorForType(BigDecimal::compareTo, BigDecimal.class)
            .containsExactlyInAnyOrder(new BigDecimal("4000"), new BigDecimal("6000"));
        UUID firstAct = jdbc.queryForObject("""
            SELECT id FROM billing.invoice_items WHERE billing_invoice_id = ? ORDER BY created_at LIMIT 1
            """, UUID.class, invoice.invoice());

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch bordereauLocked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        // The sending holds the bordereau's row lock until the credit note is seen waiting on a lock.
        Future<String> sending = pool.submit(() -> {
            LocaleContextHolder.setLocale(Locale.FRENCH);
            return tx.execute(status -> {
                jdbc.queryForObject("SELECT id FROM billing.insurer_claim_batches WHERE id = ? FOR UPDATE",
                    UUID.class, draft.getId());
                bordereauLocked.countDown();
                awaitQuietly(release);
                return batches.submit(draft.getId(), null).getStatus();
            });
        });
        // A credit note brings the first act down to 1 000: 800 + 9 200, still 10 000, but another split.
        Future<String> creditNote = pool.submit(() -> {
            LocaleContextHolder.setLocale(Locale.FRENCH);
            awaitQuietly(bordereauLocked);
            try {
                tx.executeWithoutResult(status -> {
                    BillingInvoice entity = invoices.findLockedById(invoice.invoice()).orElseThrow();
                    jdbc.update("UPDATE billing.invoice_items SET unit_price = 1000, total_price = 1000 WHERE id = ?",
                        firstAct);
                    coverage.recomputeAfterLineChange(entity, accountant);
                    invoices.save(entity);
                });
                return "APPLIED";
            } catch (ConflictException refused) {
                return "REFUSED";
            }
        });
        assertThat(bordereauLocked.await(30, TimeUnit.SECONDS)).isTrue();
        long until = System.currentTimeMillis() + 20_000;
        while (System.currentTimeMillis() < until && jdbc.queryForObject("""
                SELECT count(*) FROM pg_stat_activity WHERE datname = current_database() AND wait_event_type = 'Lock'
                """, Integer.class) == 0) {
            Thread.sleep(50);
        }
        release.countDown();
        String sent = sending.get(60, TimeUnit.SECONDS);
        String credited = creditNote.get(60, TimeUnit.SECONDS);
        pool.shutdownNow();

        assertThat(sent).isEqualTo("SUBMITTED");
        assertThat(credited).as("the credit note reads the share as the sending left it: claimed, its split frozen")
            .isEqualTo("REFUSED");
        // No stale snapshot: the bordereau sent, the share's acts and the invoice lines agree act by act.
        for (java.util.Map<String, Object> act : jdbc.queryForList("""
                SELECT l.invoice_item_id, l.claimed_amount, s.amount AS share_amount, i.payer_share_amount
                  FROM billing.insurer_claim_lines l
                  JOIN billing.invoice_payer_share_lines s
                    ON s.share_id = l.share_id AND s.invoice_item_id = l.invoice_item_id
                  JOIN billing.invoice_items i ON i.id = l.invoice_item_id
                 WHERE l.batch_id = ?
                """, draft.getId())) {
            BigDecimal claimedOnBordereau = (BigDecimal) act.get("claimed_amount");
            assertThat((BigDecimal) act.get("share_amount")).isEqualByComparingTo(claimedOnBordereau);
            assertThat((BigDecimal) act.get("payer_share_amount")).isEqualByComparingTo(claimedOnBordereau);
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM billing.insurer_claim_lines WHERE batch_id = ?",
            Integer.class, draft.getId())).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM billing.invoice_payer_share_lines WHERE share_id = ?",
            Integer.class, invoice.share())).isEqualTo(2);
        assertThat(money("SELECT total_price FROM billing.invoice_items WHERE id = ?", firstAct))
            .as("the refused credit note changed nothing").isEqualByComparingTo("5000");
    }

    /** What issuing a draft does with a share left on it: taken off, computed again, followed by the bordereau. */
    private void issueAgain(UUID invoice) {
        tx.executeWithoutResult(status -> {
            BillingInvoice entity = invoices.findLockedById(invoice).orElseThrow();
            List<com.example.hms.model.InvoicePayerShare> left = coverage.takeOffDraft(entity, accountant);
            entity.setStatus(InvoiceStatus.SENT);
            coverage.applyAtIssue(entity, accountant);
            coverage.followReplacement(left, entity);
            invoices.save(entity);
        });
    }

    @Test
    @DisplayName("review of #1835: a draft left with its share and issued again keeps its place on the bordereau being "
        + "prepared, unless its coverage is another payer's now")
    void aDraftIssuedAgainStaysOnTheBordereau() {
        UUID payerD = payer(hospitalA, "Mutuelle D35");
        UUID planD = plan(hospitalA, payerD);
        Issued left = issued("Reste", planD, NOVEMBER, "5000", "20000");
        Issued moved = issued("Change", planD, NOVEMBER, "4000");
        Issued redated = issued("Redate", planD, NOVEMBER, "3000");
        UUID batch = draft(payerD).getId();
        String claimed = "SELECT COALESCE(SUM(claimed_amount), 0) FROM billing.insurer_claim_lines WHERE batch_id = ? AND invoice_id = ?";
        BigDecimal before = money(claimed, batch, left.invoice());
        assertThat(before).as("the share is claimed").isPositive();
        jdbc.update("UPDATE billing.billing_invoices SET status = 'DRAFT' WHERE id IN (?, ?, ?)", left.invoice(), moved.invoice(),
            redated.invoice());
        jdbc.update("UPDATE billing.billing_invoices SET invoice_date = ? WHERE id = ?", OCTOBER, redated.invoice());
        jdbc.update("UPDATE clinical.patient_insurances SET payer_plan_id = ? WHERE id = ?", planQ, moved.insurance());

        issueAgain(left.invoice());
        issueAgain(moved.invoice());
        issueAgain(redated.invoice());

        assertThat(money(claimed, batch, redated.invoice())).as("dated outside the bordereau's period now").isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM billing.invoice_payer_shares WHERE invoice_id = ? AND status = 'OPEN'",
            Integer.class, redated.invoice())).as("its share waits for the right period").isEqualTo(1);
        assertThat(money(claimed, batch, left.invoice())).isEqualByComparingTo(before);
        assertThat(jdbc.queryForList("SELECT DISTINCT s.status FROM billing.insurer_claim_lines l JOIN billing.invoice_payer_shares s "
            + "ON s.id = l.share_id WHERE l.batch_id = ?", String.class, batch)).containsExactly("OPEN");
        assertThat(money(claimed, batch, moved.invoice())).as("the other payer's bordereau").isZero();

        // Already sent to the payer, and still what the draft stores: issued with it, as it was sent.
        batches.submit(batch, InsurerClaimBatchSubmitRequestDTO.builder().submittedOn(TODAY.minusDays(40)).build());
        jdbc.update("UPDATE billing.billing_invoices SET status = 'DRAFT' WHERE id = ?", left.invoice());
        UUID invoice = left.invoice();
        issueAgain(invoice);
        assertThat(jdbc.queryForList("SELECT status FROM billing.invoice_payer_shares WHERE invoice_id = ? AND status <> 'CANCELLED'",
            String.class, invoice)).containsExactly("CLAIMED");
        assertThat(money("SELECT payer_share_total FROM billing.billing_invoices WHERE id = ?", invoice)).isEqualByComparingTo(before);

        // The draft stores none of it: the patient would be billed what the payer is asked too.
        jdbc.update("UPDATE billing.billing_invoices SET status = 'DRAFT', payer_share_total = 0 WHERE id = ?", invoice);
        assertThatThrownBy(() -> issueAgain(invoice)).hasMessageContaining("le brouillon ne peut pas être émis");
    }

    @Test
    @DisplayName("QA r125 (M-01, M-02): one of two capped acts credited: the insurer is asked one ceiling, and the "
        + "statement (screen, CSV, snapshot) lists the act left, with billed = patient + insurer")
    void aCreditNoteShowsOnTheStatement() {
        UUID payerC = payer(hospitalA, "Mutuelle R125");
        UUID planC = plan(hospitalA, payerC);
        // 80 %, consultations capped at 9 000 F per act. One line of 2 acts at 12 500 F, one act of 5 000 F.
        jdbc.update("""
            INSERT INTO billing.payer_plan_rules (hospital_id, plan_id, category, coverage_percent, per_act_ceiling,
                effective_from)
            VALUES (?, ?, 'CONSULTATION', 80, 9000, DATE '2026-01-01')
            """, hospitalA, planC);
        Issued issued = issued("Credite", planC, NOVEMBER, "25000", "5000");
        UUID twoActs = jdbc.queryForObject("SELECT id FROM billing.invoice_items WHERE billing_invoice_id = ? "
            + "AND total_price = 25000", UUID.class, issued.invoice());
        tx.executeWithoutResult(status -> {
            BillingInvoice entity = invoices.findLockedById(issued.invoice()).orElseThrow();
            jdbc.update("UPDATE billing.invoice_items SET quantity = 2, unit_price = 12500 WHERE id = ?", twoActs);
            coverage.recomputeAfterLineChange(entity, accountant);
            invoices.save(entity);
        });
        assertThat(money("SELECT amount FROM billing.invoice_payer_shares WHERE invoice_id = ? AND status = 'OPEN'",
            issued.invoice())).as("2 x 9 000 + 4 000").isEqualByComparingTo("22000");

        // One of the two acts is credited.
        tx.executeWithoutResult(status -> {
            BillingInvoice entity = invoices.findLockedById(issued.invoice()).orElseThrow();
            jdbc.update("""
                INSERT INTO billing.invoice_adjustments (invoice_id, invoice_item_id, adjustment_type, amount, reason)
                VALUES (?, ?, 'CREDIT_NOTE', 12500, 'Un acte non fait')
                """, issued.invoice(), twoActs);
            coverage.recomputeAfterLineChange(entity, accountant);
            invoices.save(entity);
        });
        assertThat(money("SELECT amount FROM billing.invoice_payer_shares WHERE invoice_id = ? AND status = 'OPEN'",
            issued.invoice())).as("M-01: one ceiling (9 000), not 80 % of 12 500, + 4 000").isEqualByComparingTo("13000");

        // The draft statement: the act left, what it bills, and columns that add up.
        InsurerClaimBatchDTO draft = batches.get(draft(payerC).getId());
        InsurerClaimLineDTO credited = draft.getLines().stream()
            .filter(line -> twoActs.equals(line.getInvoiceItemId())).findFirst().orElseThrow();
        assertThat(credited.getQuantity()).isEqualTo(1);
        assertThat(credited.getGrossAmount()).isEqualByComparingTo("12500");
        assertThat(credited.getClaimedAmount()).isEqualByComparingTo("9000");
        assertThat(credited.getPatientAmount()).isEqualByComparingTo("3500");
        assertThat(draft.getGrossTotal()).isEqualByComparingTo("17500");
        assertThat(draft.getPatientTotal()).isEqualByComparingTo("4500");
        assertThat(draft.getClaimedTotal()).isEqualByComparingTo("13000");
        String csv = new String(reports.bordereauCsv(draft.getId(), Locale.FRENCH).content(), StandardCharsets.UTF_8);
        assertThat(csv).contains(";1;12500;3500;9000;").contains(";17500;4500;13000;").doesNotContain(";25000;");

        // Sent: the snapshot keeps those figures.
        InsurerClaimBatchDTO submitted = batches.submit(draft.getId(),
            InsurerClaimBatchSubmitRequestDTO.builder().submittedOn(TODAY.minusDays(40)).build());
        assertThat(submitted.getGrossTotal()).isEqualByComparingTo("17500");
        assertThat(submitted.getPatientTotal()).isEqualByComparingTo("4500");
        java.util.Map<String, Object> row = jdbc.queryForMap("SELECT quantity, gross_amount, patient_amount "
            + "FROM billing.insurer_claim_lines WHERE batch_id = ? AND invoice_item_id = ?", draft.getId(), twoActs);
        assertThat(row.get("quantity")).isEqualTo(1);
        assertThat((BigDecimal) row.get("gross_amount")).isEqualByComparingTo("12500");
        assertThat((BigDecimal) row.get("patient_amount")).isEqualByComparingTo("3500");
    }

    @Test
    @DisplayName("review of #1942: a refused share keeps the lines it was refused on: a credit note made before the "
        + "refusal is taken off them, one made after is not")
    void aRefusedShareKeepsTheLinesItWasRefusedOn() {
        UUID payerR = payer(hospitalA, "Mutuelle Refus");
        UUID planR = plan(hospitalA, payerR);
        Issued issued = issued("Refusee", planR, NOVEMBER, "10000", "5000");
        UUID credited = jdbc.queryForObject("SELECT id FROM billing.invoice_items WHERE billing_invoice_id = ? "
            + "AND total_price = 10000", UUID.class, issued.invoice());
        // Before the refusal: 2 000 off the first act; the open share follows (6 400 + 4 000).
        creditNote(issued.invoice(), credited, "2000");
        UUID open = jdbc.queryForObject("SELECT id FROM billing.invoice_payer_shares WHERE invoice_id = ? "
            + "AND status = 'OPEN'", UUID.class, issued.invoice());
        assertThat(money("SELECT amount FROM billing.invoice_payer_shares WHERE id = ?", open))
            .isEqualByComparingTo("10400");

        coverage.reject(issued.invoice(), open, "Droits non ouverts");
        // After it: the act, the patient's again, is credited in full. No share is left to follow.
        creditNote(issued.invoice(), credited, "8000");
        // The test clock is fixed, the rows' own dates are not: each credit note is dated from the refusal, as
        // stored, one hour before it and one hour after.
        jdbc.update("""
            UPDATE billing.invoice_adjustments a
               SET created_at = s.decided_at + (CASE WHEN a.amount = 2000 THEN -1 ELSE 1 END) * INTERVAL '1 hour'
              FROM billing.invoice_payer_shares s
             WHERE s.id = ? AND a.invoice_item_id = ?
            """, open, credited);

        var page = coverage.searchAtHospital(new InvoiceCoverageService.ShareFilter(
            java.util.EnumSet.of(PayerShareStatus.REJECTED), null, planR, null, null, null, null, null));
        assertThat(page.getContent()).singleElement().satisfies(row -> {
            assertThat(row.getId()).isEqualTo(open);
            assertThat(row.getAmount()).isEqualByComparingTo("10400");
            assertThat(row.getLines()).hasSize(2);
            var first = row.getLines().stream().filter(line -> credited.equals(line.getItemId())).findFirst()
                .orElseThrow();
            // What the share was refused on: 8 000 billed, 6 400 the insurer's. It read 0 act, 0 billed, 6 400.
            assertThat(first.getQuantity()).isEqualTo(1);
            assertThat(first.getGrossAmount()).isEqualByComparingTo("8000");
            assertThat(first.getPayerShare()).isEqualByComparingTo("6400");
            assertThat(first.getPatientShare()).isEqualByComparingTo("1600");
            assertThat(row.getLines()).allSatisfy(line ->
                assertThat(line.getGrossAmount()).isEqualByComparingTo(line.getPayerShare().add(line.getPatientShare())));
        });
    }

    /** A credit note on one line, and the insurer's share computed again. */
    private void creditNote(UUID invoice, UUID line, String amount) {
        tx.executeWithoutResult(status -> {
            BillingInvoice entity = invoices.findLockedById(invoice).orElseThrow();
            jdbc.update("""
                INSERT INTO billing.invoice_adjustments (invoice_id, invoice_item_id, adjustment_type, amount, reason)
                VALUES (?, ?, 'CREDIT_NOTE', ?, 'Acte non fait')
                """, invoice, line, new BigDecimal(amount));
            coverage.recomputeAfterLineChange(entity, accountant);
            invoices.save(entity);
        });
    }

    @Test
    @DisplayName("QA R117-M-01: a credit note that moves the insurer's share, and a cancellation, close the open share "
        + "with who decided it; the database refused both")
    void anOpenShareIsReplacedOrCancelledWithItsDecision() {
        UUID payerM = payer(hospitalA, "Mutuelle M01");
        UUID planM = plan(hospitalA, payerM);
        Issued credited = issued("Avoir", planM, NOVEMBER, "5000", "20000");
        BigDecimal before = money("SELECT amount FROM billing.invoice_payer_shares WHERE id = ?", credited.share());
        tx.executeWithoutResult(status -> {
            BillingInvoice entity = invoices.findLockedById(credited.invoice()).orElseThrow();
            jdbc.update("UPDATE billing.invoice_items SET unit_price = 1000, total_price = 1000 "
                + "WHERE billing_invoice_id = ? AND total_price = 20000", credited.invoice());
            coverage.recomputeAfterLineChange(entity, accountant);
            invoices.save(entity);
        });
        assertThat(text("SELECT status FROM billing.invoice_payer_shares WHERE id = ?", credited.share()))
            .isEqualTo("CANCELLED");
        assertThat(jdbc.queryForObject("SELECT decided_by FROM billing.invoice_payer_shares WHERE id = ?",
            UUID.class, credited.share())).isEqualTo(accountant);
        assertThat(money("SELECT amount FROM billing.invoice_payer_shares WHERE invoice_id = ? AND status = 'OPEN'",
            credited.invoice())).isLessThan(before);

        Issued cancelled = issued("Annulee", planM, NOVEMBER, "5000");
        tx.executeWithoutResult(status -> {
            BillingInvoice entity = invoices.findLockedById(cancelled.invoice()).orElseThrow();
            coverage.cancelWithInvoice(entity, accountant);
            invoices.save(entity);
        });
        assertThat(text("SELECT status FROM billing.invoice_payer_shares WHERE id = ?", cancelled.share()))
            .isEqualTo("CANCELLED");
        assertThat(jdbc.queryForObject("SELECT decided_by FROM billing.invoice_payer_shares WHERE id = ?",
            UUID.class, cancelled.share())).isEqualTo(accountant);
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            if (!latch.await(30, TimeUnit.SECONDS)) {
                throw new IllegalStateException("the other transaction never got there");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(interrupted);
        }
    }

    @Test
    @DisplayName("money: after every step of a random run of payments, refusals, write-offs and reversals, the "
        + "shares' totals = claimed = paid + re-billed + written off + outstanding, and the reports add up")
    void everyAmountReconciles() {
        List<Issued> all = List.of(issued("Alpha", planP, NOVEMBER, "2000", "5000", "12500"),
            issued("Beta", planP, NOVEMBER, "10000", "7500"), issued("Gamma", planP, NOVEMBER, "30000"));
        BigDecimal invoiceTotals = money("SELECT sum(total_amount) FROM billing.billing_invoices WHERE hospital_id = ?",
            hospitalA);
        InsurerClaimBatchDTO batch = sent(payerP);
        List<UUID> lines = batch.getLines().stream().map(InsurerClaimLineDTO::getId).toList();
        BigDecimal claimed = batch.getClaimedTotal();
        assertThat(claimed).isEqualByComparingTo("53600");
        Random random = new Random(20261127L);
        List<UUID> payments = new ArrayList<>();
        List<UUID> writeOffs = new ArrayList<>();
        for (int step = 0; step < 60; step++) {
            UUID line = lines.get(random.nextInt(lines.size()));
            BigDecimal available = money("""
                SELECT claimed_amount - paid_amount - rebilled_amount - written_off_amount - write_off_pending_amount
                  FROM billing.insurer_claim_lines WHERE id = ?
                """, line);
            String amount = String.valueOf(1 + random.nextInt(4000));
            boolean fits = new BigDecimal(amount).compareTo(available) <= 0;
            int action = random.nextInt(6);
            try {
                actAs(accountant, hospitalA);
                switch (action) {
                    case 0, 1 -> payments.add(settlement.recordPayment(
                        payment(String.valueOf(Integer.parseInt(amount) + random.nextInt(500)), "VIR-R" + step,
                            on(line, amount))).getId());
                    case 2 -> settlement.refuse(line,
                        refusal(amount, ClaimRefusalClass.PATIENT_SIDE, ClaimRefusalResolution.REBILL_PATIENT));
                    case 3 -> settlement.refuse(line,
                        refusal(amount, ClaimRefusalClass.TARIFF_REDUCTION, ClaimRefusalResolution.WRITE_OFF_REQUEST));
                    case 4 -> {
                        if (!writeOffs.isEmpty()) {
                            actAs(admin, hospitalA);
                            UUID id = writeOffs.remove(random.nextInt(writeOffs.size()));
                            if (random.nextBoolean()) {
                                settlement.approveWriteOff(id);
                            } else {
                                settlement.refuseWriteOff(id, "Pièce insuffisante");
                            }
                        }
                    }
                    default -> {
                        if (!payments.isEmpty()) {
                            actAs(admin, hospitalA);
                            settlement.reversePayment(payments.remove(random.nextInt(payments.size())), "Erreur");
                        }
                    }
                }
                if (action <= 3) {
                    assertThat(fits).as("step %s: an amount above what the line expects was accepted", step).isTrue();
                }
            } catch (FieldBusinessException refused) {
                assertThat(fits).as("step %s: an amount that fits was refused: %s", step, refused.getFieldErrors())
                    .isFalse();
            }
            writeOffs.clear();
            writeOffs.addAll(jdbc.queryForList(
                "SELECT id FROM billing.insurer_claim_write_offs WHERE status = 'REQUESTED' AND hospital_id = ?",
                UUID.class, hospitalA));
            reconciles(batch.getId(), claimed, all, invoiceTotals, step);
        }
        assertThat(money("SELECT sum(paid_amount + rebilled_amount + written_off_amount) FROM"
            + " billing.insurer_claim_lines WHERE hospital_id = ?", hospitalA)).as("the run moved money").isPositive();
    }

    /** The identities that must hold after any step. */
    private void reconciles(UUID batchId, BigDecimal claimed, List<Issued> all, BigDecimal invoiceTotals, int step) {
        String at = "step " + step;
        // Every line: nothing negative, never more closed than claimed (the CHECK would have refused it too).
        assertThat(jdbc.queryForObject("""
            SELECT count(*) FROM billing.insurer_claim_lines
             WHERE hospital_id = ?
               AND (paid_amount < 0 OR rebilled_amount < 0 OR written_off_amount < 0 OR write_off_pending_amount < 0
                OR paid_amount + rebilled_amount + written_off_amount + write_off_pending_amount > claimed_amount)
            """, Integer.class, hospitalA)).as(at).isZero();
        InsurerClaimBatchDTO batch = batches.get(batchId);
        assertThat(batch.getClaimedTotal()).as(at).isEqualByComparingTo(claimed);
        assertThat(batch.getPaidTotal().add(batch.getRebilledTotal()).add(batch.getWrittenOffTotal())
            .add(batch.getOutstandingTotal())).as(at + ": claimed = paid + re-billed + written off + outstanding")
            .isEqualByComparingTo(claimed);
        for (Issued one : all) {
            // Each share agrees with its lines, amount by amount.
            assertThat(jdbc.queryForObject("""
                SELECT s.amount = l.claimed AND s.paid_amount = l.paid AND s.rejected_amount = l.rebilled
                       AND s.written_off_amount = l.written_off
                  FROM billing.invoice_payer_shares s,
                       (SELECT sum(claimed_amount) claimed, sum(paid_amount) paid, sum(rebilled_amount) rebilled,
                               sum(written_off_amount) written_off
                          FROM billing.insurer_claim_lines WHERE share_id = ? AND released = false) l
                 WHERE s.id = ?
                """, Boolean.class, one.share(), one.share())).as(at + ": the share agrees with its lines").isTrue();
            // The invoice's payer share is the share less what was re-billed, and its lines add up to it.
            assertThat(jdbc.queryForObject("""
                SELECT i.payer_share_total = s.amount - s.rejected_amount
                       AND i.payer_share_total = (SELECT sum(payer_share_amount) FROM billing.invoice_items
                                                   WHERE billing_invoice_id = i.id)
                  FROM billing.billing_invoices i, billing.invoice_payer_shares s
                 WHERE i.id = ? AND s.id = ?
                """, Boolean.class, one.invoice(), one.share())).as(at + ": the invoice agrees with its share")
                .isTrue();
        }
        // The shares' totals = claimed = paid + outstanding + written off + re-billed.
        assertThat(money("SELECT sum(amount) FROM billing.invoice_payer_shares WHERE hospital_id = ?", hospitalA))
            .as(at).isEqualByComparingTo(claimed);
        assertThat(money("""
            SELECT sum(paid_amount + rejected_amount + written_off_amount
                       + (amount - paid_amount - rejected_amount - written_off_amount))
              FROM billing.invoice_payer_shares WHERE hospital_id = ?
            """, hospitalA)).as(at).isEqualByComparingTo(claimed);
        // No invoice total and no patient payment moved.
        assertThat(money("SELECT sum(total_amount) FROM billing.billing_invoices WHERE hospital_id = ?", hospitalA))
            .as(at).isEqualByComparingTo(invoiceTotals);
        assertThat(money("SELECT sum(amount_paid) FROM billing.billing_invoices WHERE hospital_id = ?", hospitalA))
            .as(at).isEqualByComparingTo("0");
        // A payment never allocates more than it holds; what the lines were paid is what is allocated.
        assertThat(jdbc.queryForObject("""
            SELECT count(*) FROM billing.insurer_payments p
             WHERE p.hospital_id = ?
               AND p.amount < (SELECT coalesce(sum(a.amount), 0) FROM billing.insurer_payment_allocations a
                                WHERE a.payment_id = p.id AND a.voided_at IS NULL)
            """, Integer.class, hospitalA)).as(at).isZero();
        assertThat(money("SELECT coalesce(sum(amount), 0) FROM billing.insurer_payment_allocations"
            + " WHERE voided_at IS NULL AND hospital_id = ?", hospitalA)).as(at)
            .isEqualByComparingTo(batch.getPaidTotal());
        // The reports: the buckets add up to the outstanding total; the reconciliation identity holds.
        actAs(accountant, hospitalA);
        InsurerReceivablesDTO.AgeingRow ageing = reports.ageing(null).total();
        assertThat(ageing.days0To30().add(ageing.days31To60()).add(ageing.days61To90()).add(ageing.over90Days()))
            .as(at).isEqualByComparingTo(ageing.outstanding());
        assertThat(ageing.outstanding()).as(at).isEqualByComparingTo(batch.getOutstandingTotal());
        assertThat(ageing.days31To60()).as(at + ": sent 40 days ago").isEqualByComparingTo(ageing.outstanding());
        InsurerReceivablesDTO.ReconciliationRow total = reports.reconciliation(null, null, null).total();
        assertThat(total.claimed()).as(at).isEqualByComparingTo(
            total.paid().add(total.rebilled()).add(total.writtenOff()).add(total.outstanding()));
        assertThat(total.received().subtract(total.unallocated())).as(at + ": received = allocated + to allocate")
            .isEqualByComparingTo(total.paid());
    }

    @Test
    @DisplayName("review of #1421 (F2): a deactivated payer takes a bordereau only for the shares it still owes")
    void aDeactivatedPayerIsClaimedOnlyForWhatItStillOwes() {
        Issued owed = issued("Desactive", planQ, NOVEMBER, "4000");
        jdbc.update("UPDATE billing.payers SET active = false, deactivated_at = now(),"
            + " deactivation_reason = 'Fin de convention' WHERE id = ?", payerQ);

        InsurerClaimBatchDTO lastClaim = draft(payerQ);
        assertThat(lastClaim.getLines()).extracting(InsurerClaimLineDTO::getShareId).containsOnly(owed.share());

        // Review of #1955 (F4): asked again for the same period, the standing draft is answered, not "nothing
        // owed" (its own lines took the payer's last claimable share). No second bordereau.
        InsurerClaimBatchDTO again = draft(payerQ);
        assertThat(again.getId()).isEqualTo(lastClaim.getId());
        assertThat(draftsOf(payerQ)).isEqualTo(1);

        // Nothing left to claim once that share is on a bordereau: no new bordereau for it, in another period
        // or once the draft is sent.
        assertThatThrownBy(() -> draft(payerQ, FROM.plusDays(1), TO))
            .isInstanceOfSatisfying(FieldBusinessException.class,
                refused -> assertThat(refused.getFieldErrors()).containsOnlyKeys("payerId"));
        batches.submit(lastClaim.getId(), new InsurerClaimBatchSubmitRequestDTO());
        assertThatThrownBy(() -> draft(payerQ))
            .isInstanceOfSatisfying(FieldBusinessException.class,
                refused -> assertThat(refused.getFieldErrors()).containsOnlyKeys("payerId"));
    }

    private static void refusedOn(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, String field,
                                  String text) {
        assertThatThrownBy(call).isInstanceOfSatisfying(FieldBusinessException.class, refused -> {
            assertThat(refused.getFieldErrors()).containsOnlyKeys(field);
            assertThat(refused.getFieldErrors().get(field)).contains(text);
        });
    }

    @Test
    @DisplayName("QA D4850, D4851 (r82): a bordereau is sent after its period and its care, never in the future; the "
        + "payer receives, pays and refuses it on or after that day; finance corrects a wrong send date with a "
        + "reason, never after the payer answered, the amounts unchanged, and the ageing runs from the new day")
    void claimDatesFollowTheCare() {
        issued("Novembre", planP, NOVEMBER, "10000", "5000");
        Issued december = issued("Decembre", planP, LocalDate.of(2026, 12, 15), "5000");
        InsurerClaimBatchDTO draft = draft(payerP);
        UUID batchId = draft.getId();
        // QA D6206, D6311 (r94): a December act is never added by hand to the November bordereau.
        InsurerClaimBatchSharesRequestDTO addDecember = InsurerClaimBatchSharesRequestDTO.builder()
            .add(List.of(december.share())).build();
        refusedOn(() -> batches.changeShares(batchId, addDecember), "add", "au 30 nov. 2026");

        refusedOn(() -> batches.submit(batchId, sendOn(LocalDate.of(2026, 11, 1))), "submittedOn",
            "jusqu’au 30 nov. 2026 inclus");
        // r94: the last day of the period is still in it; the bordereau goes from the next day.
        refusedOn(() -> batches.submit(batchId, sendOn(LocalDate.of(2026, 11, 30))), "submittedOn",
            "jusqu’au 30 nov. 2026 inclus");
        refusedOn(() -> batches.submit(batchId, sendOn(TODAY.plusDays(1))), "submittedOn", "dans le futur");
        assertThat(text("SELECT status FROM billing.insurer_claim_batches WHERE id = ?", batchId)).isEqualTo("DRAFT");

        // r94: a draft written before that rule, still holding an act of another period, is not sent either.
        jdbc.update("UPDATE billing.insurer_claim_batches SET period_to = ? WHERE id = ?",
            java.sql.Date.valueOf(LocalDate.of(2026, 11, 5)), batchId);
        InsurerClaimBatchSubmitRequestDTO onFifth = sendOn(LocalDate.of(2027, 1, 5));
        assertThatThrownBy(() -> batches.submit(batchId, onFifth))
            .isInstanceOf(ConflictException.class).hasMessageContaining("hors de sa période");
        jdbc.update("UPDATE billing.insurer_claim_batches SET period_to = ? WHERE id = ?", java.sql.Date.valueOf(TO),
            batchId);
        assertThat(text("SELECT status FROM billing.insurer_claim_batches WHERE id = ?", batchId)).isEqualTo("DRAFT");

        // Sent on 5 January (a typo for 16 December): 15 days old, the ageing puts it in 0-30.
        InsurerClaimBatchDTO sent = batches.submit(batchId, sendOn(LocalDate.of(2027, 1, 5)));
        assertThat(sent.getSubmittedOn()).isEqualTo(LocalDate.of(2027, 1, 5));
        assertThat(reports.ageing(null).total().days0To30()).isEqualByComparingTo("12000");

        // The payer received it, paid it and refused part of it on or after that day only.
        refusedOn(() -> batches.recordPayerReceipt(batchId,
                new com.example.hms.payload.dto.billing.InsurerClaimBatchReceiptRequestDTO(LocalDate.of(2027, 1, 4),
                    null)), "receivedOn", "avant son envoi");
        UUID first = sent.getLines().get(0).getId();
        UUID second = sent.getLines().get(1).getId();
        InsurerPaymentRequestDTO early = payment("3000", "VIR-D4850-0", on(first, "3000"));
        early.setReceivedDate(LocalDate.of(2026, 1, 5));
        refusedOn(() -> settlement.recordPayment(early), "receivedDate", "avant l’envoi du bordereau "
            + sent.getNumber() + " (5 janv. 2027)");
        InsurerPaymentRequestDTO paid = payment("3000", "VIR-D4850-1", on(first, "3000"));
        paid.setReceivedDate(LocalDate.of(2027, 1, 8));
        settlement.recordPayment(paid);
        InsurerClaimRefusalRequestDTO before = refusal("1000", ClaimRefusalClass.DISPUTED,
            ClaimRefusalResolution.CONTEST);
        before.setDecidedOn(LocalDate.of(2027, 1, 4));
        refusedOn(() -> settlement.refuse(second, before), "decidedOn", "avant l’envoi du bordereau");
        InsurerClaimRefusalRequestDTO noDate = refusal("1000", ClaimRefusalClass.DISPUTED,
            ClaimRefusalResolution.CONTEST);
        noDate.setDecidedOn(null);
        refusedOn(() -> settlement.refuse(second, noDate), "decidedOn", "date de la décision");
        InsurerClaimRefusalRequestDTO decided = refusal("1000", ClaimRefusalClass.DISPUTED,
            ClaimRefusalResolution.CONTEST);
        decided.setDecidedOn(LocalDate.of(2027, 1, 10));
        InsurerClaimBatchDTO refused = settlement.refuse(second, decided);
        assertThat(refused.getLines()).flatExtracting(InsurerClaimLineDTO::getRefusals).singleElement()
            .satisfies(row -> {
                assertThat(row.getDecidedOn()).isEqualTo(LocalDate.of(2027, 1, 10));
                assertThat(row.getRecordedAt()).isNotNull();
            });

        // The payer answered: it can no longer be cancelled, but finance corrects the send date with a reason.
        assertThatThrownBy(() -> batches.cancel(batchId, "Mauvaise date")).isInstanceOf(ConflictException.class);
        refusedOn(() -> batches.correctSendDate(batchId, correction(LocalDate.of(2027, 1, 9), "Faute de frappe")),
            "submittedOn", "première réponse de l’organisme sur ce bordereau (8 janv. 2027)");
        refusedOn(() -> batches.correctSendDate(batchId, correction(LocalDate.of(2026, 11, 30), "Faute de frappe")),
            "submittedOn", "jusqu’au 30 nov. 2026 inclus");
        refusedOn(() -> batches.correctSendDate(batchId, correction(LocalDate.of(2026, 12, 16), " ")), "reason",
            "");
        when(roles.canSettleInsurerClaims(any(), any())).thenReturn(false);
        InsurerClaimSendDateRequestDTO byDesk = correction(LocalDate.of(2026, 12, 16), "Faute de frappe");
        assertThatThrownBy(() -> batches.correctSendDate(batchId, byDesk))
            .isInstanceOf(ClientSafeAccessDeniedException.class);
        when(roles.canSettleInsurerClaims(any(), any())).thenReturn(true);

        InsurerClaimBatchDTO corrected = batches.correctSendDate(batchId,
            correction(LocalDate.of(2026, 12, 16), "Faute de frappe à l’envoi"));
        assertThat(corrected.getSubmittedOn()).isEqualTo(LocalDate.of(2026, 12, 16));
        assertThat(corrected.getSubmittedOnFirst()).isEqualTo(LocalDate.of(2027, 1, 5));
        assertThat(corrected.getSendDateCorrectionReason()).isEqualTo("Faute de frappe à l’envoi");
        assertThat(corrected.getSendDateCorrectedAt()).isNotNull();
        // The number and every amount stay as they were sent.
        assertThat(corrected.getNumber()).isEqualTo(sent.getNumber());
        assertThat(corrected.getClaimedTotal()).isEqualByComparingTo(sent.getClaimedTotal());
        assertThat(corrected.getGrossTotal()).isEqualByComparingTo(sent.getGrossTotal());
        assertThat(corrected.getPaidTotal()).isEqualByComparingTo("3000");
        // The ageing runs from the corrected day: 35 days old on 20 January, so 31-60.
        InsurerReceivablesDTO.AgeingRow aged = reports.ageing(null).total();
        assertThat(aged.days0To30()).isZero();
        assertThat(aged.days31To60()).isEqualByComparingTo(aged.outstanding());
        // The date first typed is kept through a second correction.
        assertThat(batches.correctSendDate(batchId, correction(LocalDate.of(2026, 12, 17), "Relevé de la poste"))
            .getSubmittedOnFirst()).isEqualTo(LocalDate.of(2027, 1, 5));
        refusedOn(() -> batches.correctSendDate(batchId, correction(LocalDate.of(2026, 12, 17), "Encore")),
            "submittedOn", "déjà la date d’envoi");
        // A draft has no send date to correct.
        UUID other = draft(payerQ).getId();
        InsurerClaimSendDateRequestDTO onDraft = correction(LocalDate.of(2026, 12, 16), "Essai");
        assertThatThrownBy(() -> batches.correctSendDate(other, onDraft)).isInstanceOf(ConflictException.class);
    }

    private static InsurerClaimBatchSubmitRequestDTO sendOn(LocalDate day) {
        return InsurerClaimBatchSubmitRequestDTO.builder().submittedOn(day).build();
    }

    private static InsurerClaimSendDateRequestDTO correction(LocalDate day, String reason) {
        return InsurerClaimSendDateRequestDTO.builder().submittedOn(day).reason(reason).build();
    }
}

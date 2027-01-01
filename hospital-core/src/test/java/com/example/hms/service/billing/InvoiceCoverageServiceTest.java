package com.example.hms.service.billing;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.InvoiceStatus;
import com.example.hms.enums.ItemCategory;
import com.example.hms.enums.PayerShareStatus;
import com.example.hms.enums.PriceListCategory;
import com.example.hms.exception.ClientSafeAccessDeniedException;
import com.example.hms.exception.ConflictException;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.i18n.TestMessageSources;
import com.example.hms.model.BillingInvoice;
import com.example.hms.model.Hospital;
import com.example.hms.model.InvoiceItem;
import com.example.hms.model.InvoicePayerShare;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientInsurance;
import com.example.hms.model.Payer;
import com.example.hms.model.PayerPlan;
import com.example.hms.model.PayerPlanRule;
import com.example.hms.model.PayerPlanTerms;
import com.example.hms.model.PriceListItem;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.payload.dto.billing.InvoicePayerShareDTO;
import com.example.hms.repository.BillingInvoiceRepository;
import com.example.hms.repository.InvoiceAdjustmentRepository;
import com.example.hms.repository.InvoiceItemRepository;
import com.example.hms.repository.InvoicePayerShareRepository;
import com.example.hms.repository.PatientInsuranceRepository;
import com.example.hms.repository.PayerPlanRepository;
import com.example.hms.repository.PayerPlanRuleRepository;
import com.example.hms.repository.PayerPlanTermsRepository;
import com.example.hms.repository.PayerRepository;
import com.example.hms.repository.PriceListItemRepository;
import com.example.hms.security.tenant.ActingScopeResolver;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.utility.InvoiceBalance;
import com.example.hms.utility.MessageUtil;
import com.example.hms.utility.RoleValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.i18n.LocaleContextHolder;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Billing-money plan PR 7: the coverage applied when an invoice is issued (BC2 with RAMU 80 %, lab excluded), the
 * plan and coverage dates, the payer's decisions (a rejection with its reason moves the share back to the patient),
 * the roles, tenancy, the cancel and the credit-note recomputation, over an in-memory share ledger whose conditional
 * UPDATE behaves like the real one.
 */
@DisplayName("Payer coverage applied to the invoice")
class InvoiceCoverageServiceTest {

    private static final UUID HOSPITAL_A = UUID.randomUUID();
    private static final UUID HOSPITAL_B = UUID.randomUUID();
    private static final UUID BILLING_A = UUID.randomUUID();
    private static final UUID DOCTOR_A = UUID.randomUUID();
    private static final LocalDate SERVICE_DAY = LocalDate.of(2026, 11, 17);

    private final InvoicePayerShareRepository shares = mock(InvoicePayerShareRepository.class);
    private final BillingInvoiceRepository invoices = mock(BillingInvoiceRepository.class);
    private final InvoiceItemRepository items = mock(InvoiceItemRepository.class);
    private final InvoiceAdjustmentRepository adjustments = mock(InvoiceAdjustmentRepository.class);
    private final PatientInsuranceRepository insurances = mock(PatientInsuranceRepository.class);
    private final PayerRepository payers = mock(PayerRepository.class);
    private final PayerPlanRepository plans = mock(PayerPlanRepository.class);
    private final PayerPlanTermsRepository terms = mock(PayerPlanTermsRepository.class);
    private final PayerPlanRuleRepository rules = mock(PayerPlanRuleRepository.class);
    private final PriceListItemRepository priceItems = mock(PriceListItemRepository.class);
    private final RoleValidator roles = mock(RoleValidator.class);
    private final ActingScopeResolver scope = mock(ActingScopeResolver.class);
    private final AuditEventLogService audit = mock(AuditEventLogService.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-11-17T10:00:00Z"), ZoneOffset.UTC);

    private final Map<UUID, InvoicePayerShare> ledger = new HashMap<>();
    private final Map<UUID, BigDecimal> creditNotes = new HashMap<>();
    private InvoiceCoverageService service;
    private BillingInvoice invoice;
    private PatientInsurance coverage;
    private PayerPlan plan;
    private List<InvoiceItem> lines;
    private InvoiceItem consultation;
    private InvoiceItem tdr;
    private InvoiceItem xray;

    /** The French locale set for the refusals never leaks into a test run after this one. */
    @org.junit.jupiter.api.AfterEach
    void resetLocale() {
        LocaleContextHolder.resetLocaleContext();
    }

    @BeforeEach
    void setUp() {
        MessageUtil.setMessageSource(TestMessageSources.bundles());
        LocaleContextHolder.setLocale(Locale.FRENCH);
        service = new InvoiceCoverageService(shares, invoices, items, adjustments, insurances, payers, plans, terms,
            rules, priceItems, roles, scope, audit, clock);
        when(scope.requirePinned()).thenReturn(HOSPITAL_A);
        when(roles.requireActiveHospitalId()).thenReturn(HOSPITAL_A);
        when(roles.getCurrentUserId()).thenReturn(BILLING_A);
        when(roles.canDecidePayerShare(BILLING_A, HOSPITAL_A)).thenReturn(true);
        // Review of #1394 (F2): the user who refuses a whole share is a hospital admin or an accountant.
        when(roles.canSettleInsurerClaims(BILLING_A, HOSPITAL_A)).thenReturn(true);

        invoice = invoice(HOSPITAL_A);
        // RAMU, Formule Base 80 %, laboratoire exclu, plafond annuel 150 000 F.
        Payer ramu = Payer.builder().hospitalId(HOSPITAL_A).code("RAMU").name("RAMU").build();
        ramu.setId(UUID.randomUUID());
        plan = PayerPlan.builder().hospitalId(HOSPITAL_A).payerId(ramu.getId()).code("BASE").name("Formule Base")
            .effectiveFrom(LocalDate.of(2026, 1, 1)).build();
        plan.setId(UUID.randomUUID());
        PayerPlanTerms base = PayerPlanTerms.builder().hospitalId(HOSPITAL_A).planId(plan.getId())
            .defaultCoveragePercent(80).annualCeilingPerBeneficiary(new BigDecimal("150000"))
            .effectiveFrom(LocalDate.of(2026, 1, 1)).build();
        PayerPlanRule lab = PayerPlanRule.builder().hospitalId(HOSPITAL_A).planId(plan.getId())
            .category(PriceListCategory.LAB_TEST).excluded(true).effectiveFrom(LocalDate.of(2026, 1, 1)).build();
        when(payers.findByIdAndHospitalId(ramu.getId(), HOSPITAL_A)).thenReturn(Optional.of(ramu));
        when(plans.findByIdAndHospitalId(plan.getId(), HOSPITAL_A)).thenReturn(Optional.of(plan));
        when(terms.findByPlanIdAndHospitalIdOrderByEffectiveFromAscCreatedAtAsc(plan.getId(), HOSPITAL_A))
            .thenReturn(List.of(base));
        when(rules.findByPlanIdAndHospitalIdOrderByEffectiveFromAscCreatedAtAsc(plan.getId(), HOSPITAL_A))
            .thenReturn(List.of(lab));

        coverage = PatientInsurance.builder().primary(true).providerName("RAMU").policyNumber("BC2-001")
            .payerPlanId(plan.getId()).effectiveDate(LocalDate.of(2026, 1, 1)).build();
        coverage.setId(UUID.randomUUID());
        when(insurances.findByPatient_IdAndAssignment_Hospital_Id(invoice.getPatient().getId(), HOSPITAL_A))
            .thenReturn(List.of(coverage));
        when(insurances.findByIdAndAssignment_Hospital_Id(coverage.getId(), HOSPITAL_A)).thenReturn(Optional.of(coverage));
        when(insurances.lockById(coverage.getId())).thenReturn(Optional.of(coverage));

        // Consultation 2 000 + TDR 1 500 (a lab test of the price list) + X-ray 5 000.
        PriceListItem tdrItem = PriceListItem.builder().hospitalId(HOSPITAL_A).category(PriceListCategory.LAB_TEST)
            .build();
        tdrItem.setId(UUID.randomUUID());
        when(priceItems.findAllById(any())).thenReturn(List.of(tdrItem));
        // QA D3980: the checkout stamps what each line bills (a line with no category is never covered).
        consultation = line("2000", ItemCategory.SERVICE, null, 1);
        consultation.setCoverageCategory(PriceListCategory.CONSULTATION);
        tdr = line("1500", ItemCategory.GENERAL, tdrItem.getId(), 2);
        xray = line("5000", ItemCategory.SERVICE, null, 3);
        xray.setCoverageCategory(PriceListCategory.IMAGING);
        lines = new ArrayList<>(List.of(consultation, tdr, xray));
        when(items.findByBillingInvoiceId(invoice.getId())).thenAnswer(call -> lines);
        invoice.setTotalAmount(new BigDecimal("8500"));

        when(adjustments.sumCreditNotesByInvoiceItemId(any())).thenAnswer(call ->
            creditNotes.getOrDefault(call.<UUID>getArgument(0), BigDecimal.ZERO));
        when(shares.saveAndFlush(any(InvoicePayerShare.class))).thenAnswer(call -> {
            InvoicePayerShare share = call.getArgument(0);
            share.setId(UUID.randomUUID());
            share.setCreatedAt(LocalDateTime.now(clock));
            ledger.put(share.getId(), share);
            return share;
        });
        when(shares.findByInvoiceIdAndHospitalIdAndStatusIn(any(), any(), any())).thenAnswer(call ->
            ledger.values().stream()
                .filter(s -> s.getInvoiceId().equals(call.getArgument(0)) && s.getHospitalId().equals(call.getArgument(1)))
                .filter(s -> call.<Collection<PayerShareStatus>>getArgument(2).contains(s.getStatus()))
                .toList());
        when(shares.findByInvoiceIdAndHospitalIdOrderByCreatedAtAsc(any(), any())).thenAnswer(call ->
            ledger.values().stream()
                .filter(s -> s.getInvoiceId().equals(call.getArgument(0)) && s.getHospitalId().equals(call.getArgument(1)))
                .toList());
        when(shares.findByIdAndInvoiceIdAndHospitalId(any(), any(), any())).thenAnswer(call ->
            Optional.ofNullable(ledger.get(call.<UUID>getArgument(0)))
                .filter(s -> s.getInvoiceId().equals(call.getArgument(1)) && s.getHospitalId().equals(call.getArgument(2))));
        when(shares.sumUsedInYear(any(), any(), anyInt(), any())).thenReturn(BigDecimal.ZERO);
        // Review of #1394 (F1): the status as the database holds it, read again under the share's lock.
        when(shares.statusOf(any(), any())).thenAnswer(call ->
            Optional.ofNullable(ledger.get(call.<UUID>getArgument(0)))
                .filter(s -> s.getHospitalId().equals(call.getArgument(1)))
                .map(InvoicePayerShare::getStatus));
        when(shares.decide(any(), any(), any(), any(), any(), any(), any())).thenAnswer(call -> {
            InvoicePayerShare share = ledger.get(call.<UUID>getArgument(0));
            if (share == null || !share.getHospitalId().equals(call.getArgument(1))
                    || !call.<Collection<PayerShareStatus>>getArgument(2).contains(share.getStatus())) {
                return 0;
            }
            share.setStatus(call.getArgument(3));
            share.setDecidedBy(call.getArgument(4));
            share.setDecidedAt(call.getArgument(5));
            share.setRejectionReason(call.getArgument(6));
            return 1;
        });
        when(shares.rejectWhole(any(), any(), any(), any(), any())).thenAnswer(call -> {
            InvoicePayerShare share = ledger.get(call.<UUID>getArgument(0));
            if (share == null || !share.getHospitalId().equals(call.getArgument(1))
                    || share.getStatus() != PayerShareStatus.OPEN) {
                return 0;
            }
            share.setStatus(PayerShareStatus.REJECTED);
            share.setRejectedAmount(share.getAmount());
            return 1;
        });
    }

    /** The share as it stands once its bordereau was sent (insurer claims plan PR 2). */
    private static void sentOnABordereau(InvoicePayerShare share) {
        share.setStatus(PayerShareStatus.CLAIMED);
    }

    private BillingInvoice invoice(UUID hospitalId) {
        Hospital hospital = new Hospital();
        hospital.setId(hospitalId);
        Patient patient = new Patient();
        patient.setId(UUID.randomUUID());
        BillingInvoice built = BillingInvoice.builder().hospital(hospital).patient(patient)
            .invoiceNumber("CHWF-2026-000042").invoiceDate(SERVICE_DAY).totalAmount(BigDecimal.ZERO)
            .amountPaid(BigDecimal.ZERO).status(InvoiceStatus.SENT).build();
        built.setId(UUID.randomUUID());
        when(invoices.findLockedAtHospital(eq(built.getId()), any())).thenReturn(Optional.of(built));
        when(invoices.findById(built.getId())).thenReturn(Optional.of(built));
        return built;
    }

    private static InvoiceItem line(String total, ItemCategory category, UUID priceListItemId, int order) {
        InvoiceItem item = InvoiceItem.builder().itemDescription("line " + order).quantity(1).itemCategory(category)
            .unitPrice(new BigDecimal(total)).totalPrice(new BigDecimal(total)).priceListItemId(priceListItemId)
            .build();
        item.setId(UUID.randomUUID());
        item.setCreatedAt(LocalDateTime.of(2026, 11, 17, 9, order));
        return item;
    }

    private InvoicePayerShare onlyShare() {
        assertThat(ledger.values().stream().filter(s -> s.getStatus().isLive()).toList()).hasSize(1);
        return ledger.values().stream().filter(s -> s.getStatus().isLive()).findFirst().orElseThrow();
    }

    @Test
    @DisplayName("QA D3258 / D3408 (r70): a quote is the invoice rule on one charge: payer, plan, policy and the split")
    void quoteIsTheInvoiceRuleOnOneCharge() {
        UUID patientId = invoice.getPatient().getId();
        LocalDate day = LocalDate.of(2026, 11, 22);

        InvoiceCoverageService.CoverageQuote quote = service.quote(patientId, HOSPITAL_A, day,
            new BigDecimal("2000"), PriceListCategory.CONSULTATION, null).orElseThrow();
        assertThat(quote.payerName()).isEqualTo("RAMU");
        assertThat(quote.planName()).isEqualTo("Formule Base");
        assertThat(quote.policyNumber()).isEqualTo("BC2-001");
        assertThat(quote.payerShare()).isEqualByComparingTo("1600");
        assertThat(quote.patientShare()).isEqualByComparingTo("400");
        // An excluded category: the payer pays nothing of it.
        assertThat(service.quote(patientId, HOSPITAL_A, day, new BigDecimal("1500"), PriceListCategory.LAB_TEST, null)
            .orElseThrow().payerShare()).isEqualByComparingTo("0");
        assertThat(service.billedCoverage(patientId, HOSPITAL_A, day)).contains(coverage);
    }

    @Test
    @DisplayName("QA D2706, claims PR 1 (G1): « Parts assureurs » rows carry the payer, policy and claimed acts")
    void d2706_theHospitalWideListOfInsurerShares() {
        InvoicePayerShare open = InvoicePayerShare.builder().invoiceId(invoice.getId()).hospitalId(HOSPITAL_A)
            .patientInsuranceId(coverage.getId()).payerPlanId(plan.getId()).amount(new BigDecimal("5600"))
            .status(PayerShareStatus.OPEN).build();
        open.setId(UUID.randomUUID());
        BillingInvoice elsewhere = invoice(HOSPITAL_B);
        InvoicePayerShare stray = InvoicePayerShare.builder().invoiceId(elsewhere.getId()).hospitalId(HOSPITAL_A)
            .payerPlanId(plan.getId()).amount(BigDecimal.TEN).status(PayerShareStatus.OPEN).build();
        stray.setId(UUID.randomUUID());
        coverage.setSubscriberName("Awa Ouédraogo");
        coverage.setSubscriberRelationship("SPOUSE");
        // The covered lines as fixed at issue: the consultation (1 600) and the X-ray (4 000), with its « bon ».
        consultation.setPayerShareAmount(new BigDecimal("1600"));
        xray.setPayerShareAmount(new BigDecimal("4000"));
        xray.setPreAuthorisationNumber("BON-2026-117");
        consultation.setBillingInvoice(invoice);
        tdr.setBillingInvoice(invoice);
        xray.setBillingInvoice(invoice);
        when(items.findByBillingInvoice_IdInAndBillingInvoice_Hospital_Id(any(), eq(HOSPITAL_A))).thenReturn(lines);
        when(shares.searchAtHospital(eq(HOSPITAL_A), any(), any(), any(), eq(true), any(), eq(true), any(), eq(true),
                any(), any()))
            .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(open, stray),
                org.springframework.data.domain.PageRequest.of(0, 25), 2));
        when(shares.sumSearchAtHospital(eq(HOSPITAL_A), any(), any(), any(), eq(true), any(), eq(true), any(),
                eq(true), any())).thenReturn(new BigDecimal("5610"));

        com.example.hms.payload.dto.billing.PayerSharePageDTO page = service.searchAtHospital(null);

        assertThat(page.getTotalElements()).isEqualTo(2);
        assertThat(page.getTotalAmount()).isEqualByComparingTo("5610");
        assertThat(page.getSize()).isEqualTo(25);
        // The share whose invoice is of another hospital is never shown.
        assertThat(page.getContent()).singleElement().satisfies(row -> {
            assertThat(row.getInvoiceNumber()).isEqualTo("CHWF-2026-000042");
            assertThat(row.getPayerName()).isEqualTo("RAMU");
            assertThat(row.getPlanName()).isEqualTo("Formule Base");
            assertThat(row.getPolicyNumber()).isEqualTo("BC2-001");
            assertThat(row.getSubscriberName()).isEqualTo("Awa Ouédraogo");
            assertThat(row.getSubscriberRelationship()).isEqualTo("SPOUSE");
            assertThat(row.getAmount()).isEqualByComparingTo("5600");
            assertThat(row.getStatus()).isEqualTo("OPEN");
            // The acts the payer pays part of: the lab test it excludes is not claimed.
            assertThat(row.getLines()).extracting(com.example.hms.payload.dto.billing.PayerShareLineDTO::getItemId)
                .containsExactly(consultation.getId(), xray.getId());
            assertThat(row.getLines().get(1).getCategory()).isEqualTo("IMAGING");
            assertThat(row.getLines().get(1).getPreAuthorisationNumber()).isEqualTo("BON-2026-117");
            assertThat(row.getLines().get(1).getPayerShare()).isEqualByComparingTo("4000");
            assertThat(row.getLines().get(1).getPatientShare()).isEqualByComparingTo("1000");
        });
    }

    @Test
    @DisplayName("review of #1942: « Parts assureurs » reads a refused share on the lines as they stood when it was "
        + "refused; a share the payer paid follows every credit note; a cancelled one keeps the line as it stood "
        + "when it was written (QA r127: one written after a credit note was listed on the full line)")
    void aShareThatEndedKeepsTheLineItClaimedOn() {
        com.example.hms.repository.InvoicePayerShareLineRepository shareLines =
            mock(com.example.hms.repository.InvoicePayerShareLineRepository.class);
        service.setShareLineRepository(shareLines);
        // Two consultations at 5 000 F on one line, 80 %.
        InvoiceItem acts = line("10000", ItemCategory.SERVICE, null, 1);
        acts.setQuantity(2);
        acts.setUnitPrice(new BigDecimal("5000"));
        acts.setBillingInvoice(invoice);
        // Refused whole: the line is the patient's again.
        acts.setPayerShareAmount(BigDecimal.ZERO);
        LocalDateTime refusedAt = LocalDateTime.of(2026, 11, 17, 10, 0);
        // One act was credited before the refusal (the share then claimed 4 000 of the act left), the other after.
        com.example.hms.model.InvoiceAdjustment before = com.example.hms.model.InvoiceAdjustment.builder()
            .invoiceItem(acts).type(com.example.hms.enums.InvoiceAdjustmentType.CREDIT_NOTE)
            .amount(new BigDecimal("5000")).build();
        before.setCreatedAt(refusedAt.minusHours(1));
        com.example.hms.model.InvoiceAdjustment after = com.example.hms.model.InvoiceAdjustment.builder()
            .invoiceItem(acts).type(com.example.hms.enums.InvoiceAdjustmentType.CREDIT_NOTE)
            .amount(new BigDecimal("5000")).build();
        after.setCreatedAt(refusedAt.plusHours(1));
        when(adjustments.findByInvoiceItem_IdInAndType(any(),
            eq(com.example.hms.enums.InvoiceAdjustmentType.CREDIT_NOTE))).thenReturn(List.of(before, after));
        when(adjustments.creditNotesByInvoiceItem(any())).thenReturn(Map.of(acts.getId(), new BigDecimal("10000")));

        InvoicePayerShare refused = endedShare(PayerShareStatus.REJECTED, refusedAt);
        InvoicePayerShare cancelled = endedShare(PayerShareStatus.CANCELLED, refusedAt);
        InvoicePayerShare paid = endedShare(PayerShareStatus.PAID, refusedAt);
        // QA r127: written by the first credit note (after it), then replaced by the second.
        cancelled.setCreatedAt(refusedAt.minusHours(2));
        InvoicePayerShare replaced = endedShare(PayerShareStatus.CANCELLED, refusedAt.plusHours(1));
        replaced.setCreatedAt(refusedAt.minusHours(1));
        List<com.example.hms.model.InvoicePayerShareLine> claimed = new ArrayList<>();
        for (InvoicePayerShare share : List.of(refused, cancelled, paid, replaced)) {
            claimed.add(com.example.hms.model.InvoicePayerShareLine.builder().hospitalId(HOSPITAL_A)
                .shareId(share.getId()).invoiceItemId(acts.getId()).amount(new BigDecimal("4000")).build());
        }
        when(shareLines.findByShareIdInAndHospitalId(any(), eq(HOSPITAL_A))).thenReturn(claimed);
        when(items.findByBillingInvoice_IdInAndBillingInvoice_Hospital_Id(any(), eq(HOSPITAL_A)))
            .thenReturn(List.of(acts));
        when(shares.searchAtHospital(eq(HOSPITAL_A), any(), any(), any(), eq(true), any(), eq(true), any(), eq(true),
                any(), any()))
            .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(refused, cancelled, paid, replaced),
                org.springframework.data.domain.PageRequest.of(0, 25), 4));

        List<com.example.hms.payload.dto.billing.OpenPayerShareDTO> rows = service.searchAtHospital(null).getContent();

        assertThat(rows).hasSize(4);
        // Refused: the act left when it was refused, 5 000 billed, 4 000 claimed. It read 0 act and 0 billed.
        com.example.hms.payload.dto.billing.PayerShareLineDTO onRefused = rows.get(0).getLines().get(0);
        assertThat(onRefused.getQuantity()).isEqualTo(1);
        assertThat(onRefused.getGrossAmount()).isEqualByComparingTo("5000");
        assertThat(onRefused.getPayerShare()).isEqualByComparingTo("4000");
        assertThat(onRefused.getPatientShare()).isEqualByComparingTo("1000");
        // Cancelled, written before any credit note: the line as billed, as before.
        com.example.hms.payload.dto.billing.PayerShareLineDTO onCancelled = rows.get(1).getLines().get(0);
        assertThat(onCancelled.getQuantity()).isEqualTo(2);
        assertThat(onCancelled.getGrossAmount()).isEqualByComparingTo("10000");
        // QA r127: cancelled, written after the first credit note: the act left then. It read 2 acts and 10 000.
        com.example.hms.payload.dto.billing.PayerShareLineDTO onReplaced = rows.get(3).getLines().get(0);
        assertThat(onReplaced.getQuantity()).isEqualTo(1);
        assertThat(onReplaced.getGrossAmount()).isEqualByComparingTo("5000");
        assertThat(onReplaced.getPayerShare()).isEqualByComparingTo("4000");
        assertThat(onReplaced.getPatientShare()).isEqualByComparingTo("1000");
        // Paid: still counted on the invoice, so it reads the credit notes in force today (QA r125, M-02). In life
        // a credit note that moves a paid share is refused; only the reading is checked here.
        com.example.hms.payload.dto.billing.PayerShareLineDTO onPaid = rows.get(2).getLines().get(0);
        assertThat(onPaid.getQuantity()).isZero();
        assertThat(onPaid.getGrossAmount()).isEqualByComparingTo("0");
    }

    private InvoicePayerShare endedShare(PayerShareStatus status, LocalDateTime decidedAt) {
        InvoicePayerShare share = InvoicePayerShare.builder().invoiceId(invoice.getId()).hospitalId(HOSPITAL_A)
            .patientInsuranceId(coverage.getId()).payerPlanId(plan.getId()).amount(new BigDecimal("4000"))
            .status(status).decidedAt(decidedAt).build();
        share.setId(UUID.randomUUID());
        return share;
    }

    @Test
    @DisplayName("review of #1353: a share keeps what it claimed of each line, so a rejected one still lists its acts")
    void aRejectedShareStillListsItsActs() {
        com.example.hms.repository.InvoicePayerShareLineRepository shareLines =
            mock(com.example.hms.repository.InvoicePayerShareLineRepository.class);
        service.setShareLineRepository(shareLines);
        List<com.example.hms.model.InvoicePayerShareLine> written = new ArrayList<>();
        when(shareLines.saveAll(any())).thenAnswer(call -> {
            call.<Iterable<com.example.hms.model.InvoicePayerShareLine>>getArgument(0).forEach(written::add);
            return written;
        });
        when(shareLines.findByShareIdInAndHospitalId(any(), eq(HOSPITAL_A))).thenAnswer(call -> written);

        service.applyAtIssue(invoice, BILLING_A);
        InvoicePayerShare share = onlyShare();
        // The consultation (1 600) and the X-ray (4 000); the excluded lab test is not a row.
        assertThat(written).extracting(com.example.hms.model.InvoicePayerShareLine::getInvoiceItemId)
            .containsExactlyInAnyOrder(consultation.getId(), xray.getId());
        assertThat(written).allSatisfy(row -> {
            assertThat(row.getShareId()).isEqualTo(share.getId());
            assertThat(row.getHospitalId()).isEqualTo(HOSPITAL_A);
        });

        service.reject(invoice.getId(), share.getId(), "Hors délai");
        assertThat(consultation.getPayerShareAmount()).isEqualByComparingTo("0");
        consultation.setBillingInvoice(invoice);
        tdr.setBillingInvoice(invoice);
        xray.setBillingInvoice(invoice);
        when(items.findByBillingInvoice_IdInAndBillingInvoice_Hospital_Id(any(), eq(HOSPITAL_A))).thenReturn(lines);
        when(shares.searchAtHospital(eq(HOSPITAL_A), any(), any(), any(), eq(true), any(), eq(true), any(), eq(true),
                any(), any()))
            .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(share),
                org.springframework.data.domain.PageRequest.of(0, 25), 1));

        com.example.hms.payload.dto.billing.PayerSharePageDTO page = service.searchAtHospital(
            new InvoiceCoverageService.ShareFilter(List.of(PayerShareStatus.REJECTED), null, null, null, null, null,
                null, null));

        assertThat(page.getContent()).singleElement().satisfies(row -> {
            assertThat(row.getStatus()).isEqualTo("REJECTED");
            assertThat(row.getLines()).extracting(com.example.hms.payload.dto.billing.PayerShareLineDTO::getItemId)
                .containsExactly(consultation.getId(), xray.getId());
            assertThat(row.getLines().get(0).getPayerShare()).isEqualByComparingTo("1600");
            assertThat(row.getLines().get(1).getPayerShare()).isEqualByComparingTo("4000");
        });
    }

    @Test
    @DisplayName("claims PR 1 (G2): the filters reach the query, the page is capped, defaults are OPEN and CLAIMED")
    void searchPassesItsFiltersAndCapsThePage() {
        UUID payerId = UUID.randomUUID();
        when(shares.searchAtHospital(any(), any(), any(), any(), org.mockito.ArgumentMatchers.anyBoolean(), any(),
                org.mockito.ArgumentMatchers.anyBoolean(), any(), org.mockito.ArgumentMatchers.anyBoolean(), any(),
                any()))
            .thenReturn(org.springframework.data.domain.Page.empty());
        LocalDate from = LocalDate.of(2026, 11, 1);
        LocalDate to = LocalDate.of(2026, 11, 30);

        service.searchAtHospital(new InvoiceCoverageService.ShareFilter(null, payerId, null, null, from, to, 2,
            500));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Collection<PayerShareStatus>> statuses = ArgumentCaptor.forClass(Collection.class);
        ArgumentCaptor<org.springframework.data.domain.Pageable> paging =
            ArgumentCaptor.forClass(org.springframework.data.domain.Pageable.class);
        verify(shares).searchAtHospital(eq(HOSPITAL_A), statuses.capture(), eq(from), eq(to), eq(false), eq(payerId),
            eq(true), any(), eq(true), any(), paging.capture());
        assertThat(statuses.getValue()).containsExactlyInAnyOrder(PayerShareStatus.OPEN, PayerShareStatus.CLAIMED);
        assertThat(paging.getValue().getPageNumber()).isEqualTo(2);
        assertThat(paging.getValue().getPageSize()).isEqualTo(InvoiceCoverageService.SHARE_PAGE_MAX);
    }

    @Test
    @DisplayName("claims PR 1 (G2): a period ending before it starts is refused")
    void aReversedPeriodIsRefused() {
        InvoiceCoverageService.ShareFilter reversed = new InvoiceCoverageService.ShareFilter(null, null, null, null,
            LocalDate.of(2026, 11, 30), LocalDate.of(2026, 11, 1), null, null);

        assertThatThrownBy(() -> service.searchAtHospital(reversed)).isInstanceOf(FieldBusinessException.class);
    }

    @Test
    @DisplayName("QA D2706 (r70): a role that decides no share reads no list")
    void d2706_onlyTheDecidersReadTheList() {
        when(roles.canDecidePayerShare(BILLING_A, HOSPITAL_A)).thenReturn(false);
        InvoiceCoverageService.ShareFilter paid = new InvoiceCoverageService.ShareFilter(
            List.of(PayerShareStatus.PAID), null, null, null, null, null, null, null);

        assertThatThrownBy(() -> service.searchAtHospital(paid))
            .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
    }

    @Test
    @DisplayName("claims PR 1 (QA D2712): the invoice's shares name the policy and subscriber of their coverage")
    void sharesNameTheirPolicy() {
        service.applyAtIssue(invoice, BILLING_A);

        assertThat(service.sharesOf(invoice)).singleElement().satisfies(share -> {
            assertThat(share.getPolicyNumber()).isEqualTo("BC2-001");
            assertThat(share.getPayerName()).isEqualTo("RAMU");
        });
        // The receipt of money received after issue names the same share.
        assertThat(service.sharesStandingAt(invoice, LocalDateTime.now(clock).plusHours(1))).hasSize(1);
        // Money received before the share existed names none.
        assertThat(service.sharesStandingAt(invoice, LocalDateTime.now(clock).minusDays(1))).isEmpty();
    }

    @Test
    @DisplayName("review of #1284: the pharmacy insurer shares of the year use the plan's annual ceiling too")
    void pharmacySharesUseTheAnnualCeiling() {
        UUID patientId = invoice.getPatient().getId();
        LocalDate day = LocalDate.of(2026, 11, 22);
        UUID prescriptionId = UUID.randomUUID();
        com.example.hms.service.pharmacy.PharmacyCoverUsage usage =
            mock(com.example.hms.service.pharmacy.PharmacyCoverUsage.class);
        // 150 000 F a year; the pharmacy covers already used 149 500 of it.
        when(usage.usedInYear(patientId, HOSPITAL_A, 2026, prescriptionId)).thenReturn(new BigDecimal("149500"));
        service.setPharmacyCoverUsage(usage);

        assertThat(service.quoteForPrescription(patientId, HOSPITAL_A, day, new BigDecimal("2000"), prescriptionId)
            .orElseThrow().payerShare()).isEqualByComparingTo("500");
    }

    @Test
    @DisplayName("QA D3250 (r70): the only coverage, never ticked primary, is billed by the same order the desk reads")
    void theOnlyCoverageIsBilledThoughNotPrimary() {
        coverage.setPrimary(false);
        UUID patientId = invoice.getPatient().getId();

        assertThat(service.billedCoverage(patientId, HOSPITAL_A, LocalDate.of(2026, 11, 22))).contains(coverage);
        assertThat(service.quote(patientId, HOSPITAL_B, LocalDate.of(2026, 11, 22), BigDecimal.TEN, null, null))
            .as("another hospital never quotes this coverage").isEmpty();
    }

    @Test
    @DisplayName("QA D4228: a coverage of RAMU linked to a plan of another payer bills no payer share at all, never "
        + "the other payer; linked to RAMU's own plan it bills RAMU")
    void aPlanOfAnotherPayerIsNeverBilled() {
        Payer ramu = payers.findByIdAndHospitalId(plan.getPayerId(), HOSPITAL_A).orElseThrow();
        Payer other = Payer.builder().hospitalId(HOSPITAL_A).code("MUT-TEST-A").name("Mutuelle Test A").build();
        other.setId(UUID.randomUUID());
        when(payers.findByHospitalIdOrderByCodeAsc(HOSPITAL_A)).thenReturn(List.of(other, ramu));
        coverage.setPayerCode("MUT-TEST-A");
        coverage.setProviderName("Mutuelle Test A");
        UUID patientId = invoice.getPatient().getId();
        LocalDate day = LocalDate.of(2026, 11, 22);

        assertThat(service.billedCoverage(patientId, HOSPITAL_A, day)).isEmpty();
        assertThat(service.quote(patientId, HOSPITAL_A, day, new BigDecimal("2000"), null, null)).isEmpty();
        assertThat(service.applyAtIssue(invoice, BILLING_A)).isEqualByComparingTo("0");
        assertThat(ledger).isEmpty();

        // Review of #1418 (F4): a share already recorded (a pharmacy cover, a fill handed over) is still priced.
        assertThat(service.quoteForPrescription(patientId, HOSPITAL_A, day, new BigDecimal("2000"), null)).isEmpty();
        assertThat(service.quoteForRecordedPrescription(patientId, HOSPITAL_A, day, new BigDecimal("2000"), null))
            .hasValueSatisfying(quote -> assertThat(quote.payerShare()).isEqualByComparingTo("1600"));

        coverage.setPayerCode("RAMU");
        coverage.setProviderName("RAMU");
        assertThat(service.billedCoverage(patientId, HOSPITAL_A, day)).contains(coverage);
    }

    @Test
    @DisplayName("R116-P1-02: a pharmacy claim is asked of the payer, else of the insurer the coverage names; never the "
        + "policy number, never another hospital's coverage")
    void theInsurerOfAPharmacyClaim() {
        UUID patientId = invoice.getPatient().getId();
        LocalDate day = LocalDate.of(2026, 11, 22);
        String payer = payers.findByIdAndHospitalId(plan.getPayerId(), HOSPITAL_A).orElseThrow().getName();
        assertThat(service.insurerNameOn(patientId, HOSPITAL_A, day, true)).contains(payer);

        coverage.setPayerPlanId(null);
        coverage.setProviderName("Mutuelle Test A");
        assertThat(service.insurerNameOn(patientId, HOSPITAL_A, day, true)).contains("Mutuelle Test A");
        assertThat(service.insurerNameOn(patientId, HOSPITAL_B, day, true)).isEmpty();
        assertThat(service.insurerNameOn(patientId, null, day, true)).isEmpty();

        coverage.setExpirationDate(day.minusDays(1));
        assertThat(service.insurerNameOn(patientId, HOSPITAL_A, day, true)).as("lapsed").isEmpty();
    }

    @Test
    @DisplayName("review of #1775: a new share passes over a deactivated payer, and the claim names the insurer it chose; a "
        + "recorded one keeps the first")
    void theInsurerIsTheOneTheShareWasMeasuredOn() {
        UUID patientId = invoice.getPatient().getId();
        LocalDate day = LocalDate.of(2026, 11, 22);
        Payer first = payers.findByIdAndHospitalId(plan.getPayerId(), HOSPITAL_A).orElseThrow();
        first.setActive(false);
        Payer second = Payer.builder().hospitalId(HOSPITAL_A).code("MUT-TEST-A").name("Mutuelle Test A").build();
        second.setId(UUID.randomUUID());
        when(payers.findByIdAndHospitalId(second.getId(), HOSPITAL_A)).thenReturn(Optional.of(second));
        when(payers.findByHospitalIdOrderByCodeAsc(HOSPITAL_A)).thenReturn(List.of(second, first));
        PayerPlan secondPlan = org.mockito.Mockito.spy(plan);
        secondPlan.setId(UUID.randomUUID());
        secondPlan.setPayerId(second.getId());
        when(plans.findByIdAndHospitalId(secondPlan.getId(), HOSPITAL_A)).thenReturn(Optional.of(secondPlan));
        List<PayerPlanTerms> sameTerms = terms.findByPlanIdAndHospitalIdOrderByEffectiveFromAscCreatedAtAsc(
            plan.getId(), HOSPITAL_A);
        when(terms.findByPlanIdAndHospitalIdOrderByEffectiveFromAscCreatedAtAsc(secondPlan.getId(), HOSPITAL_A))
            .thenReturn(sameTerms);
        coverage.setPrimary(true);
        PatientInsurance other = PatientInsurance.builder().patient(coverage.getPatient())
            .assignment(coverage.getAssignment()).payerCode("MUT-TEST-A").providerName("Mutuelle Test A")
            .payerPlanId(secondPlan.getId()).build();
        other.setId(UUID.randomUUID());
        when(insurances.findByPatient_IdAndAssignment_Hospital_Id(patientId, HOSPITAL_A))
            .thenReturn(List.of(coverage, other));

        assertThat(service.quoteForPrescription(patientId, HOSPITAL_A, day, new BigDecimal("2000"), null))
            .hasValueSatisfying(quote -> assertThat(quote.payerName()).isEqualTo("Mutuelle Test A"));
        assertThat(service.insurerNameOn(patientId, HOSPITAL_A, day, true)).contains("Mutuelle Test A");
        assertThat(service.insurerNameOn(patientId, HOSPITAL_A, day, false)).contains(first.getName());
    }

    @Test
    @DisplayName("BC2 issued with RAMU 80 %, lab excluded: payers 5 600 (1 600 + 0 + 4 000), patient 2 900")
    void issuingAppliesTheCoverage() {
        BigDecimal applied = service.applyAtIssue(invoice, BILLING_A);

        assertThat(applied).isEqualByComparingTo("5600");
        assertThat(invoice.getPayerShareTotal()).isEqualByComparingTo("5600");
        assertThat(InvoiceBalance.patientShareOf(invoice)).isEqualByComparingTo("2900");
        assertThat(InvoiceBalance.dueOf(invoice)).isEqualByComparingTo("2900");
        assertThat(consultation.getPayerShareAmount()).isEqualByComparingTo("1600");
        assertThat(tdr.getPayerShareAmount()).isEqualByComparingTo("0");
        assertThat(xray.getPayerShareAmount()).isEqualByComparingTo("4000");
        InvoicePayerShare share = onlyShare();
        assertThat(share.getStatus()).isEqualTo(PayerShareStatus.OPEN);
        assertThat(share.getCoverageYear()).isEqualTo(2026);
        assertThat(share.getPatientInsuranceId()).isEqualTo(coverage.getId());
        assertThat(share.getHospitalId()).isEqualTo(HOSPITAL_A);
        // The annual ceiling was read under the coverage's row lock.
        verify(insurances).lockById(coverage.getId());
        ArgumentCaptor<AuditEventRequestDTO> audited = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(audit).logEvent(audited.capture());
        assertThat(audited.getValue().getEventType()).isEqualTo(AuditEventType.PAYER_SHARE_APPLIED);

        // A retried issue does not apply it twice.
        assertThat(service.applyAtIssue(invoice, BILLING_A)).isEqualByComparingTo("5600");
        assertThat(ledger).hasSize(1);
    }

    @Test
    @DisplayName("QA D2437: a draft previews the split issue would apply, per line, writing nothing")
    void aDraftPreviewsTheSplit() {
        invoice.setStatus(InvoiceStatus.DRAFT);

        CoverageCalculator.Result preview = service.previewForDraft(invoice).orElseThrow();

        assertThat(preview.total()).isEqualByComparingTo("5600");
        assertThat(preview.lines()).extracting(CoverageCalculator.LineShare::id)
            .contains(consultation.getId(), xray.getId());
        assertThat(preview.lines().stream().filter(l -> l.id().equals(xray.getId())).findFirst().orElseThrow()
            .share()).isEqualByComparingTo("4000");
        // Read-only: no lock, no share, nothing on the lines or the invoice, no audit row.
        verify(insurances, org.mockito.Mockito.never()).lockById(any());
        assertThat(ledger).isEmpty();
        assertThat(xray.getPayerShareAmount()).isEqualByComparingTo("0");
        assertThat(invoice.getPayerShareTotal()).isEqualByComparingTo("0");
        org.mockito.Mockito.verifyNoInteractions(audit);
    }

    @Test
    @DisplayName("QA D2437: no preview on an issued invoice, a copay, or without coverage")
    void noPreviewOutsideADraft() {
        assertThat(service.previewForDraft(invoice)).isEmpty();
        invoice.setStatus(InvoiceStatus.DRAFT);
        when(insurances.findByPatient_IdAndAssignment_Hospital_Id(invoice.getPatient().getId(), HOSPITAL_A))
            .thenReturn(List.of());
        assertThat(service.previewForDraft(invoice)).isEmpty();
    }

    @Test
    @DisplayName("the annual ceiling: with 148 000 F used this year, the share is capped at 2 000")
    void theAnnualCeilingIsReadForThisCoverageAndYear() {
        when(shares.sumUsedInYear(coverage.getId(), HOSPITAL_A, 2026, invoice.getId()))
            .thenReturn(new BigDecimal("148000"));

        assertThat(service.applyAtIssue(invoice, BILLING_A)).isEqualByComparingTo("2000");
        assertThat(InvoiceBalance.dueOf(invoice)).isEqualByComparingTo("6500");
    }

    @Test
    @DisplayName("no coverage: a plan expired on the service date, a coverage expired, or no plan linked")
    void noCoverageWithoutAPlanInForceOnTheServiceDate() {
        plan.setEffectiveTo(SERVICE_DAY.minusDays(1));
        assertThat(service.applyAtIssue(invoice, BILLING_A)).isEqualByComparingTo("0");

        plan.setEffectiveTo(null);
        coverage.setExpirationDate(SERVICE_DAY.minusDays(1));
        assertThat(service.applyAtIssue(invoice, BILLING_A)).isEqualByComparingTo("0");

        coverage.setExpirationDate(null);
        coverage.setPayerPlanId(null);
        assertThat(service.applyAtIssue(invoice, BILLING_A)).isEqualByComparingTo("0");

        assertThat(ledger).isEmpty();
        assertThat(invoice.getPayerShareTotal()).isEqualByComparingTo("0");
        assertThat(InvoiceBalance.dueOf(invoice)).isEqualByComparingTo("8500");
    }

    @Test
    @DisplayName("the plan's terms that apply are the ones in force on the service date, not today's")
    void termsInForceOnTheServiceDate() {
        PayerPlanTerms later = PayerPlanTerms.builder().hospitalId(HOSPITAL_A).planId(plan.getId())
            .defaultCoveragePercent(50).effectiveFrom(SERVICE_DAY.plusDays(1)).build();
        PayerPlanTerms base = terms.findByPlanIdAndHospitalIdOrderByEffectiveFromAscCreatedAtAsc(plan.getId(),
            HOSPITAL_A).get(0);
        base.setEffectiveTo(SERVICE_DAY);
        when(terms.findByPlanIdAndHospitalIdOrderByEffectiveFromAscCreatedAtAsc(plan.getId(), HOSPITAL_A))
            .thenReturn(List.of(base, later));

        assertThat(service.applyAtIssue(invoice, BILLING_A)).isEqualByComparingTo("5600");
    }

    @Test
    @DisplayName("a rejection needs the payer's reason, never a card number, and moves 5 600 back to the patient")
    void rejectingNeedsTheReasonAndNeverACardNumber() {
        service.applyAtIssue(invoice, BILLING_A);
        invoice.setAmountPaid(new BigDecimal("2900"));
        invoice.setStatus(InvoiceStatus.PAID);
        UUID invoiceId = invoice.getId();
        UUID shareId = onlyShare().getId();

        assertThatThrownBy(() -> service.reject(invoiceId, shareId, "  "))
            .isInstanceOfSatisfying(FieldBusinessException.class, refusal ->
                assertThat(refusal.getFieldErrors()).containsOnlyKeys("reason"));
        assertThatThrownBy(() -> service.reject(invoiceId, shareId, "Carte 4111 1111 1111 1111"))
            .isInstanceOfSatisfying(FieldBusinessException.class, refusal ->
                assertThat(refusal.getFieldErrors()).containsOnlyKeys("reason"));

        List<InvoicePayerShareDTO> after = service.reject(invoiceId, shareId, "Bénéficiaire non à jour de cotisation");

        assertThat(after).singleElement().satisfies(dto -> {
            assertThat(dto.getStatus()).isEqualTo("REJECTED");
            assertThat(dto.getAmount()).as("the history keeps the original share").isEqualByComparingTo("5600");
            assertThat(dto.getRejectionReason()).isEqualTo("Bénéficiaire non à jour de cotisation");
            assertThat(dto.getPayerName()).isEqualTo("RAMU");
            assertThat(dto.getPlanName()).isEqualTo("Formule Base");
        });
        assertThat(invoice.getPayerShareTotal()).isEqualByComparingTo("0");
        assertThat(InvoiceBalance.dueOf(invoice)).as("the balance rose by 5 600").isEqualByComparingTo("5600");
        assertThat(invoice.getStatus()).isEqualTo(InvoiceStatus.PARTIALLY_PAID);
        assertThat(xray.getPayerShareAmount()).isEqualByComparingTo("0");

        assertThat(ledger.get(shareId).getRejectedAmount()).as("the whole share is recorded as re-billed")
            .isEqualByComparingTo("5600");
        // Decided once: a second refusal is refused with the share's status named.
        assertThatThrownBy(() -> service.reject(invoiceId, shareId, "Encore")).isInstanceOf(ConflictException.class);
    }

    @Test
    @DisplayName("insurer claims PR 3: a share on a sent bordereau is refused line by line there, never whole here")
    void aClaimedShareIsNotRejectedWhole() {
        service.applyAtIssue(invoice, BILLING_A);
        InvoicePayerShare share = onlyShare();
        sentOnABordereau(share);
        UUID invoiceId = invoice.getId();
        UUID shareId = share.getId();
        assertThatThrownBy(() -> service.reject(invoiceId, shareId, "Hors délai"))
            .isInstanceOf(ConflictException.class);
        assertThat(share.getStatus()).isEqualTo(PayerShareStatus.CLAIMED);
        assertThat(InvoiceBalance.dueOf(invoice)).as("the patient's balance does not move").isEqualByComparingTo("2900");
    }

    @Test
    @DisplayName("review of #1394 (F2): the billing specialist and the claims reviewer never move a whole share to "
        + "the patient; only the hospital admin or the accountant refuses it")
    void aWholeRefusalIsAFinanceDecision() {
        service.applyAtIssue(invoice, BILLING_A);
        UUID invoiceId = invoice.getId();
        InvoicePayerShare share = onlyShare();
        UUID shareId = share.getId();
        // A role that decides shares (it reads the list) but settles no claim.
        when(roles.canSettleInsurerClaims(BILLING_A, HOSPITAL_A)).thenReturn(false);

        assertThatThrownBy(() -> service.reject(invoiceId, shareId, "Hors délai"))
            .isInstanceOf(ClientSafeAccessDeniedException.class);
        assertThat(share.getStatus()).isEqualTo(PayerShareStatus.OPEN);
        assertThat(InvoiceBalance.dueOf(invoice)).as("the patient's balance does not move").isEqualByComparingTo("2900");

        when(roles.canSettleInsurerClaims(BILLING_A, HOSPITAL_A)).thenReturn(true);
        service.reject(invoiceId, shareId, "Hors délai");
        assertThat(share.getStatus()).isEqualTo(PayerShareStatus.REJECTED);
    }

    @Test
    @DisplayName("review of #1394 (F1): a share read OPEN but sent on a bordereau before its lock is taken is not "
        + "refused from the stale read")
    void aShareSentBeforeItsLockIsReadAgain() {
        service.applyAtIssue(invoice, BILLING_A);
        UUID invoiceId = invoice.getId();
        InvoicePayerShare share = onlyShare();
        UUID shareId = share.getId();
        // The entity still says OPEN; the database, read under the lock, says a bordereau claimed it meanwhile.
        when(shares.statusOf(shareId, HOSPITAL_A)).thenReturn(Optional.of(PayerShareStatus.CLAIMED));

        assertThatThrownBy(() -> service.reject(invoiceId, shareId, "Hors délai"))
            .isInstanceOf(ConflictException.class);
        assertThat(share.getStatus()).isEqualTo(PayerShareStatus.OPEN);
        assertThat(InvoiceBalance.dueOf(invoice)).as("the patient's balance does not move").isEqualByComparingTo("2900");
        org.mockito.Mockito.verify(shares).lockAllByIdInAndHospitalId(java.util.Set.of(shareId), HOSPITAL_A);
    }

    @Test
    @DisplayName("only the payer-share roles decide, at their hospital; another hospital's invoice is not found")
    void rolesAndTenancy() {
        service.applyAtIssue(invoice, BILLING_A);
        UUID invoiceId = invoice.getId();
        UUID shareId = onlyShare().getId();

        when(roles.getCurrentUserId()).thenReturn(DOCTOR_A);
        assertThatThrownBy(() -> service.reject(invoiceId, shareId, "Hors délai"))
            .isInstanceOf(ClientSafeAccessDeniedException.class);

        when(roles.getCurrentUserId()).thenReturn(BILLING_A);
        when(scope.requirePinned()).thenReturn(HOSPITAL_B);
        when(roles.canDecidePayerShare(BILLING_A, HOSPITAL_B)).thenReturn(true);
        when(roles.canSettleInsurerClaims(BILLING_A, HOSPITAL_B)).thenReturn(true);
        when(roles.requireActiveHospitalId()).thenReturn(HOSPITAL_B);
        assertThatThrownBy(() -> service.reject(invoiceId, shareId, "Hors délai"))
            .isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.list(invoiceId)).isInstanceOf(ResourceNotFoundException.class);
        assertThat(onlyShare().getStatus()).isEqualTo(PayerShareStatus.OPEN);
    }

    @Test
    @DisplayName("a credit note on a covered line replaces the open share; once claimed it is refused")
    void aCreditNoteRecomputesTheShare() {
        service.applyAtIssue(invoice, BILLING_A);
        InvoicePayerShare first = onlyShare();
        // Credit note of 1 000 on the X-ray: net 4 000, its share 3 200; the invoice share 4 800.
        creditNotes.put(xray.getId(), new BigDecimal("1000"));
        invoice.setTotalAmount(new BigDecimal("7500"));

        assertThat(service.recomputeAfterLineChange(invoice, BILLING_A)).isEqualByComparingTo("4800");

        assertThat(first.getStatus()).isEqualTo(PayerShareStatus.CANCELLED);
        InvoicePayerShare second = onlyShare();
        assertThat(second.getAmount()).isEqualByComparingTo("4800");
        assertThat(xray.getPayerShareAmount()).isEqualByComparingTo("3200");
        assertThat(InvoiceBalance.patientShareOf(invoice)).isEqualByComparingTo("2700");

        sentOnABordereau(second);
        creditNotes.put(xray.getId(), new BigDecimal("2000"));
        invoice.setTotalAmount(new BigDecimal("6500"));
        assertThatThrownBy(() -> service.recomputeAfterLineChange(invoice, BILLING_A))
            .isInstanceOf(ConflictException.class);
    }

    @Test
    @DisplayName("review of #1421 (F2): a deactivated payer takes no new share, and a share it already holds is "
        + "still recomputed by a credit note")
    void aDeactivatedPayerTakesNoNewShare() {
        service.applyAtIssue(invoice, BILLING_A);
        InvoicePayerShare first = onlyShare();
        Payer ramu = payers.findByIdAndHospitalId(plan.getPayerId(), HOSPITAL_A).orElseThrow();
        ramu.setActive(false);
        UUID patientId = invoice.getPatient().getId();
        LocalDate day = LocalDate.of(2026, 11, 22);

        assertThat(service.billedCoverage(patientId, HOSPITAL_A, day)).isEmpty();
        assertThat(service.quote(patientId, HOSPITAL_A, day, new BigDecimal("2000"), null, null)).isEmpty();
        creditNotes.put(xray.getId(), new BigDecimal("1000"));
        invoice.setTotalAmount(new BigDecimal("7500"));
        assertThat(service.recomputeAfterLineChange(invoice, BILLING_A)).isEqualByComparingTo("4800");
        assertThat(first.getStatus()).isEqualTo(PayerShareStatus.CANCELLED);
    }

    @Test
    @DisplayName("review of #1418 (F1): a coverage linked to another payer's plan before D4228 keeps the share it "
        + "already bills: a credit note recomputes it, open or claimed, and never cancels it for the mislink")
    void aLegacyMislinkedCoverageKeepsItsShareThroughACreditNote() {
        service.applyAtIssue(invoice, BILLING_A);
        InvoicePayerShare first = onlyShare();
        // The link is now one D4228 refuses: the coverage names Mutuelle Test A, its plan is RAMU's.
        Payer ramu = payers.findByIdAndHospitalId(plan.getPayerId(), HOSPITAL_A).orElseThrow();
        Payer other = Payer.builder().hospitalId(HOSPITAL_A).code("MUT-TEST-A").name("Mutuelle Test A").build();
        other.setId(UUID.randomUUID());
        when(payers.findByHospitalIdOrderByCodeAsc(HOSPITAL_A)).thenReturn(List.of(other, ramu));
        coverage.setPayerCode("MUT-TEST-A");
        coverage.setProviderName("Mutuelle Test A");
        creditNotes.put(xray.getId(), new BigDecimal("1000"));
        invoice.setTotalAmount(new BigDecimal("7500"));

        assertThat(service.recomputeAfterLineChange(invoice, BILLING_A)).isEqualByComparingTo("4800");
        assertThat(first.getStatus()).isEqualTo(PayerShareStatus.CANCELLED);
        InvoicePayerShare second = onlyShare();
        assertThat(second.getAmount()).isEqualByComparingTo("4800");

        // Claimed, a credit note that leaves the insurer's split as it is still goes through.
        sentOnABordereau(second);
        creditNotes.put(tdr.getId(), new BigDecimal("500"));
        invoice.setTotalAmount(new BigDecimal("7000"));
        assertThat(service.recomputeAfterLineChange(invoice, BILLING_A)).isEqualByComparingTo("4800");
        assertThat(second.getStatus()).isEqualTo(PayerShareStatus.CLAIMED);
    }

    @Test
    @DisplayName("QA r125 (M-01): a credit note for one of two capped acts bills the insurer one ceiling, not 90 % of "
        + "the act left")
    void aCreditNoteOnCappedActsKeepsTheCeilingPerActLeft() {
        // Imaging at 90 %, capped at 10 000 F per act; two ultrasounds at 12 500 F on one line.
        PayerPlanRule imaging = PayerPlanRule.builder().hospitalId(HOSPITAL_A).planId(plan.getId())
            .category(PriceListCategory.IMAGING).coveragePercent(90).perActCeiling(new BigDecimal("10000"))
            .effectiveFrom(LocalDate.of(2026, 1, 1)).build();
        when(rules.findByPlanIdAndHospitalIdOrderByEffectiveFromAscCreatedAtAsc(plan.getId(), HOSPITAL_A))
            .thenReturn(List.of(imaging));
        InvoiceItem ultrasounds = line("25000", ItemCategory.SERVICE, null, 1);
        ultrasounds.setQuantity(2);
        ultrasounds.setUnitPrice(new BigDecimal("12500"));
        ultrasounds.setCoverageCategory(PriceListCategory.IMAGING);
        lines = new ArrayList<>(List.of(ultrasounds));
        invoice.setTotalAmount(new BigDecimal("25000"));

        assertThat(service.applyAtIssue(invoice, BILLING_A)).as("two acts, two ceilings").isEqualByComparingTo("20000");

        // One ultrasound is credited: one act is left, the insurer pays its ceiling and the patient the rest.
        creditNotes.put(ultrasounds.getId(), new BigDecimal("12500"));
        invoice.setTotalAmount(new BigDecimal("12500"));
        assertThat(service.recomputeAfterLineChange(invoice, BILLING_A)).isEqualByComparingTo("10000");
        assertThat(ultrasounds.getPayerShareAmount()).isEqualByComparingTo("10000");
        assertThat(onlyShare().getAmount()).isEqualByComparingTo("10000");
    }

    @Test
    @DisplayName("review of #1353 (F1): a credit note that keeps the total under a ceiling re-splits an open share; "
        + "once the share is on a sent bordereau its split is frozen and the credit note is refused")
    void aCreditNoteThatKeepsTheTotalMovesTheClaimedActs() {
        // 80 %, per-invoice ceiling 10 000 F: A 5 000 (posted first) and B 20 000 give A 4 000 + B 6 000 = 10 000.
        PayerPlanTerms capped = PayerPlanTerms.builder().hospitalId(HOSPITAL_A).planId(plan.getId())
            .defaultCoveragePercent(80).perInvoiceCeiling(new BigDecimal("10000"))
            .effectiveFrom(LocalDate.of(2026, 1, 1)).build();
        when(terms.findByPlanIdAndHospitalIdOrderByEffectiveFromAscCreatedAtAsc(plan.getId(), HOSPITAL_A))
            .thenReturn(List.of(capped));
        InvoiceItem first = line("5000", ItemCategory.SERVICE, null, 1);
        first.setCoverageCategory(PriceListCategory.IMAGING);
        InvoiceItem second = line("20000", ItemCategory.SERVICE, null, 2);
        second.setCoverageCategory(PriceListCategory.IMAGING);
        lines = new ArrayList<>(List.of(first, second));
        invoice.setTotalAmount(new BigDecimal("25000"));
        com.example.hms.repository.InvoicePayerShareLineRepository shareLines =
            mock(com.example.hms.repository.InvoicePayerShareLineRepository.class);
        service.setShareLineRepository(shareLines);
        List<com.example.hms.model.InvoicePayerShareLine> stored = new ArrayList<>();
        when(shareLines.saveAll(any())).thenAnswer(call -> {
            call.<Iterable<com.example.hms.model.InvoicePayerShareLine>>getArgument(0).forEach(stored::add);
            return stored;
        });
        when(shareLines.findByShareIdInAndHospitalId(any(), eq(HOSPITAL_A))).thenAnswer(call -> List.copyOf(stored));
        when(shareLines.findByShareIdAndHospitalId(any(), eq(HOSPITAL_A))).thenAnswer(call -> stored.stream()
            .filter(row -> row.getShareId().equals(call.getArgument(0))).toList());
        when(shareLines.deleteByShareAndHospital(any(), eq(HOSPITAL_A))).thenAnswer(call -> {
            int before = stored.size();
            stored.removeIf(row -> row.getShareId().equals(call.getArgument(0)));
            return before - stored.size();
        });

        assertThat(service.applyAtIssue(invoice, BILLING_A)).isEqualByComparingTo("10000");
        InvoicePayerShare share = onlyShare();
        assertThat(first.getPayerShareAmount()).isEqualByComparingTo("4000");
        assertThat(second.getPayerShareAmount()).isEqualByComparingTo("6000");
        // A is credited in full: A 0, B 16 000 capped at 10 000; the total is still 10 000.
        creditNotes.put(first.getId(), new BigDecimal("5000"));
        invoice.setTotalAmount(new BigDecimal("20000"));
        assertThat(service.recomputeAfterLineChange(invoice, BILLING_A)).isEqualByComparingTo("10000");

        assertThat(onlyShare().getId()).isEqualTo(share.getId());
        assertThat(share.getStatus()).isEqualTo(PayerShareStatus.OPEN);
        assertThat(first.getPayerShareAmount()).isEqualByComparingTo("0");
        assertThat(second.getPayerShareAmount()).isEqualByComparingTo("10000");
        assertThat(stored).singleElement().satisfies(row -> {
            assertThat(row.getShareId()).isEqualTo(share.getId());
            assertThat(row.getInvoiceItemId()).isEqualTo(second.getId());
            assertThat(row.getAmount()).isEqualByComparingTo("10000");
        });

        // « Parts assureurs » lists what the invoice lines now say.
        first.setBillingInvoice(invoice);
        second.setBillingInvoice(invoice);
        when(items.findByBillingInvoice_IdInAndBillingInvoice_Hospital_Id(any(), eq(HOSPITAL_A))).thenReturn(lines);
        when(shares.searchAtHospital(eq(HOSPITAL_A), any(), any(), any(), eq(true), any(), eq(true), any(), eq(true),
                any(), any()))
            .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(share),
                org.springframework.data.domain.PageRequest.of(0, 25), 1));
        com.example.hms.payload.dto.billing.PayerSharePageDTO page = service.searchAtHospital(null);
        assertThat(page.getContent()).singleElement().satisfies(row -> {
            assertThat(row.getLines()).extracting(com.example.hms.payload.dto.billing.PayerShareLineDTO::getItemId)
                .containsExactly(second.getId());
            assertThat(row.getLines().get(0).getPayerShare()).isEqualByComparingTo("10000");
        });

        // Recomputed again with nothing changed: the rows are not rewritten.
        org.mockito.Mockito.clearInvocations(shareLines);
        service.recomputeAfterLineChange(invoice, BILLING_A);
        org.mockito.Mockito.verify(shareLines, org.mockito.Mockito.never()).deleteByShareAndHospital(any(), any());
        org.mockito.Mockito.verify(shareLines, org.mockito.Mockito.never()).saveAll(any());

        // Insurer claims plan PR 2: sent on a bordereau, the split is frozen. A credit note that leaves it alone
        // passes; one that would move it (the total still 10 000) is refused, and nothing is rewritten.
        sentOnABordereau(share);
        assertThat(service.recomputeAfterLineChange(invoice, BILLING_A)).isEqualByComparingTo("10000");
        creditNotes.put(first.getId(), BigDecimal.ZERO);
        invoice.setTotalAmount(new BigDecimal("25000"));
        assertThatThrownBy(() -> service.recomputeAfterLineChange(invoice, BILLING_A))
            .isInstanceOf(ConflictException.class);
        org.mockito.Mockito.verify(shareLines, org.mockito.Mockito.never()).deleteByShareAndHospital(any(), any());
        assertThat(second.getPayerShareAmount()).isEqualByComparingTo("10000");
    }

    @Test
    @DisplayName("cancelling the invoice cancels its open share (the ceiling is freed); a claimed share refuses it")
    void cancellingTheInvoice() {
        service.applyAtIssue(invoice, BILLING_A);
        service.cancelWithInvoice(invoice, BILLING_A);
        assertThat(ledger.values()).singleElement().extracting(InvoicePayerShare::getStatus)
            .isEqualTo(PayerShareStatus.CANCELLED);
        assertThat(invoice.getPayerShareTotal()).isEqualByComparingTo("0");

        BillingInvoice other = invoice(HOSPITAL_A);
        other.setPatient(invoice.getPatient());
        other.setTotalAmount(new BigDecimal("8500"));
        when(items.findByBillingInvoiceId(other.getId())).thenAnswer(call -> lines);
        service.applyAtIssue(other, BILLING_A);
        UUID shareId = ledger.values().stream().filter(s -> s.getInvoiceId().equals(other.getId())).findFirst()
            .orElseThrow().getId();
        sentOnABordereau(ledger.get(shareId));
        assertThatThrownBy(() -> service.cancelWithInvoice(other, BILLING_A)).isInstanceOf(ConflictException.class);
    }

    @Test
    @DisplayName("the receipt's payer share is the one standing when the money came in")
    void theShareAtAMoment() {
        service.applyAtIssue(invoice, BILLING_A);
        InvoicePayerShare share = onlyShare();
        share.setCreatedAt(LocalDateTime.of(2026, 11, 17, 10, 0));
        assertThat(service.shareAt(invoice, LocalDateTime.of(2026, 11, 17, 9, 0))).isEqualByComparingTo("0");
        assertThat(service.shareAt(invoice, LocalDateTime.of(2026, 11, 17, 11, 0))).isEqualByComparingTo("5600");
        share.setStatus(PayerShareStatus.REJECTED);
        share.setDecidedAt(LocalDateTime.of(2026, 11, 17, 12, 0));
        assertThat(service.shareAt(invoice, LocalDateTime.of(2026, 11, 17, 11, 0))).isEqualByComparingTo("5600");
        assertThat(service.shareAt(invoice, LocalDateTime.of(2026, 11, 17, 13, 0))).isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("QA r127 (B-01): the payers' part of each line when the money came in: the standing share's own "
        + "rows first, the lines as they are today next, and no split at all rather than one that does not add up")
    void thePayerPartOfEachLineAtAMoment() {
        com.example.hms.repository.InvoicePayerShareLineRepository shareLines =
            mock(com.example.hms.repository.InvoicePayerShareLineRepository.class);
        service.setShareLineRepository(shareLines);
        service.applyAtIssue(invoice, BILLING_A);
        InvoicePayerShare then = onlyShare();
        then.setCreatedAt(LocalDateTime.of(2026, 11, 17, 10, 0));
        LocalDateTime paidAt = LocalDateTime.of(2026, 11, 17, 11, 0);
        // What the share claimed when it was written: 80 % of the consultation and of the X-ray, no lab test.
        when(shareLines.findByShareIdInAndHospitalId(any(), eq(HOSPITAL_A))).thenReturn(List.of(
            com.example.hms.model.InvoicePayerShareLine.builder().hospitalId(HOSPITAL_A).shareId(then.getId())
                .invoiceItemId(consultation.getId()).amount(new BigDecimal("1600")).build(),
            com.example.hms.model.InvoicePayerShareLine.builder().hospitalId(HOSPITAL_A).shareId(then.getId())
                .invoiceItemId(xray.getId()).amount(new BigDecimal("4000")).build()));

        // Nothing stood before the share was written.
        assertThat(service.payerByLineAt(invoice, LocalDateTime.of(2026, 11, 17, 9, 0), lines)).isEmpty();
        assertSplit(service.payerByLineAt(invoice, paidAt, lines));

        // A credit note made since replaced the share and emptied the X-ray line: a receipt of the earlier payment
        // still reads the split of its own moment, from the rows of the share that stood then.
        then.setStatus(PayerShareStatus.CANCELLED);
        then.setDecidedAt(LocalDateTime.of(2026, 11, 17, 12, 0));
        xray.setPayerShareAmount(BigDecimal.ZERO);
        assertSplit(service.payerByLineAt(invoice, paidAt, lines));

        // A share with no rows of its own (written before they were kept): the lines as they are today, when they
        // add up to the share standing then ...
        then.setStatus(PayerShareStatus.OPEN);
        then.setDecidedAt(null);
        when(shareLines.findByShareIdInAndHospitalId(any(), eq(HOSPITAL_A))).thenReturn(List.of());
        xray.setPayerShareAmount(new BigDecimal("4000"));
        assertSplit(service.payerByLineAt(invoice, paidAt, lines));
        // ... and no split when they do not: the receipt then prints none.
        xray.setPayerShareAmount(new BigDecimal("1000"));
        assertThat(service.payerByLineAt(invoice, paidAt, lines)).isNull();
    }

    /** 1 600 of the consultation, 4 000 of the X-ray, nothing else. */
    private void assertSplit(Map<UUID, BigDecimal> split) {
        assertThat(split).containsOnlyKeys(consultation.getId(), xray.getId());
        assertThat(split.get(consultation.getId())).isEqualByComparingTo("1600");
        assertThat(split.get(xray.getId())).isEqualByComparingTo("4000");
    }

    @Test
    @DisplayName("QA D3980: a line typed at the till with no act has no category, whatever its label or item category")
    void aTypedLineWithNoActHasNoCategory() {
        assertThat(InvoiceCoverageService.categoryOf(
            InvoiceItem.builder().itemCategory(ItemCategory.LAB_TEST).build(), Map.of())).isNull();
        assertThat(InvoiceCoverageService.categoryOf(
            InvoiceItem.builder().itemCategory(ItemCategory.SERVICE).build(), Map.of())).isNull();
        assertThat(InvoiceCoverageService.coveredNet(null, new BigDecimal("3500"))).isEqualByComparingTo("0");
        assertThat(InvoiceCoverageService.coveredNet(PriceListCategory.LAB_TEST, new BigDecimal("3500")))
            .isEqualByComparingTo("3500");
    }

    @Test
    @DisplayName("QA D3980 (r77, invoice 000016): typed lines with no act are the patient's; a picked act takes its rules")
    void d3980_typedLinesAreNeverClaimedAndPickedActsTakeTheirRules() {
        // MUT-TEST-A 75 %: the Widal act excluded by an item rule, the other services excluded as a category.
        PayerPlanTerms mut = PayerPlanTerms.builder().hospitalId(HOSPITAL_A).planId(plan.getId())
            .defaultCoveragePercent(75).effectiveFrom(LocalDate.of(2026, 1, 1)).build();
        PriceListItem widal = PriceListItem.builder().hospitalId(HOSPITAL_A).code("LAB-WIDAL")
            .category(PriceListCategory.LAB_TEST).build();
        widal.setId(UUID.randomUUID());
        PriceListItem nfs = PriceListItem.builder().hospitalId(HOSPITAL_A).code("LAB-NFS")
            .category(PriceListCategory.LAB_TEST).build();
        nfs.setId(UUID.randomUUID());
        PayerPlanRule widalExcluded = PayerPlanRule.builder().hospitalId(HOSPITAL_A).planId(plan.getId())
            .priceListItemId(widal.getId()).excluded(true).effectiveFrom(LocalDate.of(2026, 1, 1)).build();
        PayerPlanRule otherExcluded = PayerPlanRule.builder().hospitalId(HOSPITAL_A).planId(plan.getId())
            .category(PriceListCategory.OTHER_SERVICE).excluded(true).effectiveFrom(LocalDate.of(2026, 1, 1))
            .build();
        when(terms.findByPlanIdAndHospitalIdOrderByEffectiveFromAscCreatedAtAsc(plan.getId(), HOSPITAL_A))
            .thenReturn(List.of(mut));
        when(rules.findByPlanIdAndHospitalIdOrderByEffectiveFromAscCreatedAtAsc(plan.getId(), HOSPITAL_A))
            .thenReturn(List.of(widalExcluded, otherExcluded));
        when(priceItems.findAllById(any())).thenReturn(List.of(widal, nfs));

        // CS 2 000 + Widal 3 500, health booklet 500, syringes 2 x 100, all typed by hand (no act).
        InvoiceItem cs = line("2000", ItemCategory.SERVICE, null, 1);
        cs.setCoverageCategory(PriceListCategory.CONSULTATION);
        InvoiceItem typedWidal = line("3500", ItemCategory.LAB_TEST, null, 2);
        InvoiceItem booklet = line("500", ItemCategory.GENERAL, null, 3);
        InvoiceItem syringes = line("200", ItemCategory.MEDICATION, null, 4);
        syringes.setQuantity(2);
        syringes.setUnitPrice(new BigDecimal("100"));
        lines = new ArrayList<>(List.of(cs, typedWidal, booklet, syringes));
        invoice.setTotalAmount(new BigDecimal("6200"));

        // The insurer pays 75 % of the consultation only: 1 500, not 4 650 (3 150 F overstated before).
        assertThat(service.applyAtIssue(invoice, BILLING_A)).isEqualByComparingTo("1500");
        assertThat(typedWidal.getPayerShareAmount()).isEqualByComparingTo("0");
        assertThat(booklet.getPayerShareAmount()).isEqualByComparingTo("0");
        assertThat(syringes.getPayerShareAmount()).isEqualByComparingTo("0");
        assertThat(InvoiceBalance.dueOf(invoice)).isEqualByComparingTo("4700");

        // Picked from the price list instead: the Widal act stays excluded, a covered act takes the default 75 %.
        ledger.clear();
        invoice.setPayerShareTotal(BigDecimal.ZERO);
        typedWidal.setPriceListItemId(widal.getId());
        typedWidal.setCoverageCategory(PriceListCategory.LAB_TEST);
        InvoiceItem pickedNfs = line("4000", ItemCategory.LAB_TEST, nfs.getId(), 5);
        pickedNfs.setCoverageCategory(PriceListCategory.LAB_TEST);
        lines.add(pickedNfs);
        invoice.setTotalAmount(new BigDecimal("10200"));

        assertThat(service.applyAtIssue(invoice, BILLING_A)).isEqualByComparingTo("4500");
        assertThat(typedWidal.getPayerShareAmount()).isEqualByComparingTo("0");
        assertThat(pickedNfs.getPayerShareAmount()).isEqualByComparingTo("3000");
    }

    @Test
    @DisplayName("QA R97-14: a pharmacy fill is quoted under the medicine category, so the plan's rule for it applies")
    void r97_14_aPharmacyFillTakesThePlanRuleForMedicines() {
        UUID patientId = invoice.getPatient().getId();
        LocalDate day = LocalDate.of(2026, 12, 12);
        // MUT-TEST-A 75 %: « Autre (médicaments, consommables, frais) » excluded.
        PayerPlanTerms mut = PayerPlanTerms.builder().hospitalId(HOSPITAL_A).planId(plan.getId())
            .defaultCoveragePercent(75).effectiveFrom(LocalDate.of(2026, 1, 1)).build();
        PayerPlanRule otherExcluded = PayerPlanRule.builder().hospitalId(HOSPITAL_A).planId(plan.getId())
            .category(PriceListCategory.OTHER_SERVICE).excluded(true).effectiveFrom(LocalDate.of(2026, 1, 1))
            .build();
        when(terms.findByPlanIdAndHospitalIdOrderByEffectiveFromAscCreatedAtAsc(plan.getId(), HOSPITAL_A))
            .thenReturn(List.of(mut));
        when(rules.findByPlanIdAndHospitalIdOrderByEffectiveFromAscCreatedAtAsc(plan.getId(), HOSPITAL_A))
            .thenReturn(List.of(otherExcluded));

        // 450 F of paracetamol: 337 F were billed to the mutuelle at its default rate.
        InvoiceCoverageService.CoverageQuote excluded = service.quoteForPrescription(patientId, HOSPITAL_A, day,
            new BigDecimal("450"), UUID.randomUUID()).orElseThrow();
        assertThat(excluded.payerShare()).isEqualByComparingTo("0");
        assertThat(excluded.patientShare()).isEqualByComparingTo("450");
        assertThat(service.quoteForRecordedPrescription(patientId, HOSPITAL_A, day, new BigDecimal("450"),
            UUID.randomUUID()).orElseThrow().payerShare()).isEqualByComparingTo("0");

        // A rate on the category is the rate of the fill; with no rule for medicines the default rate stays.
        PayerPlanRule otherAtForty = PayerPlanRule.builder().hospitalId(HOSPITAL_A).planId(plan.getId())
            .category(PriceListCategory.OTHER_SERVICE).coveragePercent(40).effectiveFrom(LocalDate.of(2026, 1, 1))
            .build();
        when(rules.findByPlanIdAndHospitalIdOrderByEffectiveFromAscCreatedAtAsc(plan.getId(), HOSPITAL_A))
            .thenReturn(List.of(otherAtForty));
        assertThat(service.quoteForPrescription(patientId, HOSPITAL_A, day, new BigDecimal("450"),
            UUID.randomUUID()).orElseThrow().payerShare()).isEqualByComparingTo("180");
        when(rules.findByPlanIdAndHospitalIdOrderByEffectiveFromAscCreatedAtAsc(plan.getId(), HOSPITAL_A))
            .thenReturn(List.of());
        assertThat(service.quoteForPrescription(patientId, HOSPITAL_A, day, new BigDecimal("450"),
            UUID.randomUUID()).orElseThrow().payerShare()).isEqualByComparingTo("337");
    }

    @Test
    @DisplayName("QA R97-14: a quote with no category fails closed, as an invoice line with none does")
    void r97_14_aQuoteWithNoCategoryIsNeverCovered() {
        UUID patientId = invoice.getPatient().getId();

        assertThat(service.quote(patientId, HOSPITAL_A, LocalDate.of(2026, 11, 22), new BigDecimal("2000"), null,
            null)).hasValueSatisfying(quote -> assertThat(quote.payerShare()).isEqualByComparingTo("0"));
    }
}

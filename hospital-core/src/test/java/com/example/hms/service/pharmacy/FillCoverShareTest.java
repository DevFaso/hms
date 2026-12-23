package com.example.hms.service.pharmacy;

import com.example.hms.enums.DispenseBillingDeferralKind;
import com.example.hms.enums.DispenseBillingDeferralStatus;
import com.example.hms.enums.DispenseStatus;
import com.example.hms.model.Hospital;
import com.example.hms.model.Prescription;
import com.example.hms.model.medication.MedicationCatalogItem;
import com.example.hms.model.pharmacy.Dispense;
import com.example.hms.model.pharmacy.DispenseBillingDeferral;
import com.example.hms.model.pharmacy.InventoryItem;
import com.example.hms.model.pharmacy.Pharmacy;
import com.example.hms.repository.pharmacy.DispenseBillingDeferralRepository;
import com.example.hms.repository.pharmacy.DispenseRepository;
import com.example.hms.repository.pharmacy.InventoryItemRepository;
import com.example.hms.repository.pharmacy.PharmacyClaimRepository;
import com.example.hms.repository.pharmacy.PharmacyPaymentRepository;
import com.example.hms.service.billing.InvoiceCoverageService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * QA D3406 / D3408 (r70): one reader of what a fill costs and who pays which part: the prepared fill, the insurer
 * share by the patient's coverage, and the share a cover recorded or a live claim asks for.
 */
class FillCoverShareTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-22T09:00:00Z"), ZoneOffset.UTC);

    private final DispenseRepository dispenses = mock(DispenseRepository.class);
    private final DispenseBillingDeferralRepository deferrals = mock(DispenseBillingDeferralRepository.class);
    private final InventoryItemRepository inventory = mock(InventoryItemRepository.class);
    private final PharmacyPaymentRepository payments = mock(PharmacyPaymentRepository.class);
    private final PharmacyClaimRepository claims = mock(PharmacyClaimRepository.class);
    private final InvoiceCoverageService coverage = mock(InvoiceCoverageService.class);
    private final FillCoverShare share = new FillCoverShare(dispenses, deferrals, inventory, payments, claims,
        coverage, CLOCK);

    private final UUID hospitalId = UUID.randomUUID();
    private final UUID prescriptionId = UUID.randomUUID();
    private Dispense fill;

    @BeforeEach
    void setUp() {
        Hospital hospital = new Hospital();
        hospital.setId(hospitalId);
        Pharmacy pharmacy = new Pharmacy();
        pharmacy.setId(UUID.randomUUID());
        pharmacy.setHospital(hospital);
        MedicationCatalogItem item = MedicationCatalogItem.builder().build();
        item.setId(UUID.randomUUID());
        Prescription prescription = new Prescription();
        prescription.setId(prescriptionId);
        fill = new Dispense();
        fill.setId(UUID.randomUUID());
        fill.setPharmacy(pharmacy);
        fill.setPrescription(prescription);
        fill.setMedicationCatalogItem(item);
        fill.setQuantityDispensed(new BigDecimal("20"));
        fill.setStatus(DispenseStatus.PENDING);
        com.example.hms.model.Patient patient = new com.example.hms.model.Patient();
        patient.setId(UUID.randomUUID());
        fill.setPatient(patient);
        InventoryItem stocked = InventoryItem.builder().unitPrice(new BigDecimal("78")).build();
        when(inventory.findByPharmacyIdAndMedicationCatalogItemId(pharmacy.getId(), item.getId()))
            .thenReturn(Optional.of(stocked));
        when(dispenses.findFirstByPrescription_IdAndStatus(prescriptionId, DispenseStatus.PENDING))
            .thenReturn(Optional.of(fill));
    }

    private DispenseBillingDeferral cover(DispenseBillingDeferralStatus status, String insurer) {
        DispenseBillingDeferral row = DispenseBillingDeferral.builder().hospitalId(hospitalId)
            .prescriptionId(prescriptionId).kind(DispenseBillingDeferralKind.THIRD_PARTY_COVER).status(status)
            .creditLimit(insurer == null ? null : new BigDecimal(insurer)).build();
        row.setId(UUID.randomUUID());
        return row;
    }

    @Test
    @DisplayName("the prepared fill: its charge (20 x 78 = 1 560), what was paid, and what is still due")
    void thePreparedFill() {
        when(payments.sumPostedForDispense(fill.getId())).thenReturn(new BigDecimal("390"));

        FillCoverShare.PreparedFill prepared = share.preparedFill(prescriptionId, hospitalId).orElseThrow();

        assertThat(prepared.charge()).isEqualByComparingTo("1560");
        assertThat(prepared.paid()).isEqualByComparingTo("390");
        assertThat(prepared.due()).isEqualByComparingTo("1170");
        assertThat(share.preparedFill(prescriptionId, UUID.randomUUID())).as("another hospital's fill").isEmpty();
        assertThat(share.preparedFill(null, hospitalId)).isEmpty();
    }

    @Test
    @DisplayName("the plan share is the invoice rule on the charge, today; none without a plan coverage")
    void thePlanShare() {
        UUID patientId = UUID.randomUUID();
        when(coverage.quoteForPrescription(patientId, hospitalId, LocalDate.of(2026, 11, 22), new BigDecimal("1560"),
            prescriptionId))
            .thenReturn(Optional.of(new InvoiceCoverageService.CoverageQuote(UUID.randomUUID(), "Mutuelle Test A",
                "Formule", "P-1", null, null, 75, new BigDecimal("1560"), new BigDecimal("1170"),
                new BigDecimal("390"))));

        assertThat(share.planShare(patientId, hospitalId, new BigDecimal("1560"), prescriptionId))
            .contains(new BigDecimal("1170"));
        assertThat(share.planShare(UUID.randomUUID(), hospitalId, new BigDecimal("1560"), prescriptionId)).isEmpty();
        assertThat(share.planShare(patientId, null, BigDecimal.ONE, prescriptionId)).isEmpty();
    }

    @Test
    @DisplayName("QA R97-15: the plan's share of a fill at the counter is read from the plan, never from a claim")
    void thePlanReceivableIsThePlanRuleAlone() {
        UUID patientId = fill.getPatient().getId();
        BigDecimal charge = new BigDecimal("1560");
        when(coverage.quoteForPrescription(patientId, hospitalId, LocalDate.of(2026, 11, 22), charge, prescriptionId))
            .thenReturn(Optional.of(new InvoiceCoverageService.CoverageQuote(UUID.randomUUID(), "Mutuelle Test A",
                "Formule", "P-1", null, null, 75, charge, new BigDecimal("1170"), new BigDecimal("390"))));
        // A draft the dispenser typed for the whole charge takes nothing more off the fill.
        when(claims.sumLiveForDispense(fill.getId())).thenReturn(charge);

        assertThat(share.planReceivable(fill, hospitalId, charge)).isEqualByComparingTo("1170");
        assertThat(share.planReceivable(fill, null, charge)).isEqualByComparingTo("0");
        assertThat(share.planReceivable(fill, hospitalId, BigDecimal.ZERO)).isEqualByComparingTo("0");

        // The plan excludes medicines (QA R97-14), or no plan applies: nothing is receivable.
        when(coverage.quoteForPrescription(patientId, hospitalId, LocalDate.of(2026, 11, 22), charge, prescriptionId))
            .thenReturn(Optional.of(new InvoiceCoverageService.CoverageQuote(UUID.randomUUID(), "Mutuelle Test A",
                "Formule", "P-1", null, null, 75, charge, BigDecimal.ZERO, charge)));
        assertThat(share.planReceivable(fill, hospitalId, charge)).isEqualByComparingTo("0");
        when(coverage.quoteForPrescription(patientId, hospitalId, LocalDate.of(2026, 11, 22), charge, prescriptionId))
            .thenReturn(Optional.empty());
        assertThat(share.planReceivable(fill, hospitalId, charge)).isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("QA R97-15: once the insurer refused the claim and none replaces it, nothing is receivable")
    void aRefusedClaimLeavesNothingReceivable() {
        when(claims.existsByDispenseIdAndClaimStatus(fill.getId(),
            com.example.hms.enums.PharmacyClaimStatus.REJECTED)).thenReturn(true);
        when(claims.existsByDispenseIdAndClaimStatusNot(fill.getId(),
            com.example.hms.enums.PharmacyClaimStatus.REJECTED)).thenReturn(false);

        assertThat(share.planReceivable(fill, hospitalId, new BigDecimal("1560"))).isEqualByComparingTo("0");
        org.mockito.Mockito.verifyNoInteractions(coverage);
    }

    /** The plan pays 75 % of whatever this fill costs. */
    private void planPaysThreeQuarters() {
        org.mockito.stubbing.Answer<Optional<InvoiceCoverageService.CoverageQuote>> threeQuarters = call -> {
            BigDecimal charge = call.getArgument(3);
            BigDecimal payer = charge.multiply(new BigDecimal("0.75"));
            return Optional.of(new InvoiceCoverageService.CoverageQuote(UUID.randomUUID(), "Mutuelle Test A", "F",
                "P-1", null, null, 75, charge, payer, charge.subtract(payer)));
        };
        when(coverage.quoteForPrescription(any(), eq(hospitalId), any(), any(), any())).thenAnswer(threeQuarters);
        when(coverage.quoteForRecordedPrescription(any(), eq(hospitalId), any(), any(), any()))
            .thenAnswer(threeQuarters);
    }

    @Test
    @DisplayName("review of #1284: the cover share is never more than the plan's share of THIS fill")
    void theCoverShareIsMeasuredOnThisFill() {
        planPaysThreeQuarters();
        // Approved on a larger fill (1 500); this fill costs 1 560 x 0.25 less: 20 x 78 = 1 560 -> plan 1 170.
        when(deferrals.findByHospitalIdAndPrescriptionIdAndStatusInOrderByRequestedAtAsc(eq(hospitalId),
            eq(prescriptionId), any())).thenReturn(List.of(cover(DispenseBillingDeferralStatus.APPROVED, "1500")));
        assertThat(share.coverShare(fill, hospitalId)).contains(new BigDecimal("1170.00"));
        // No plan any more: the insurer pays nothing of this fill.
        when(coverage.quoteForPrescription(any(), any(), any(), any(), any())).thenReturn(Optional.empty());
        when(coverage.quoteForRecordedPrescription(any(), any(), any(), any(), any())).thenReturn(Optional.empty());
        assertThat(share.coverShare(fill, hospitalId)).contains(BigDecimal.ZERO);
        assertThat(share.capOf(null, null, hospitalId, BigDecimal.TEN, prescriptionId)).isEqualByComparingTo("0");
        assertThat(share.capOf(BigDecimal.TEN, null, hospitalId, null, prescriptionId)).isEqualByComparingTo("10");
    }

    @Test
    @DisplayName("the cover share: the one the fill left on, else the cover approved for its prescription")
    void theCoverShare() {
        planPaysThreeQuarters();
        DispenseBillingDeferral approved = cover(DispenseBillingDeferralStatus.APPROVED, "1170");
        when(deferrals.findByHospitalIdAndPrescriptionIdAndStatusInOrderByRequestedAtAsc(eq(hospitalId),
            eq(prescriptionId), any())).thenReturn(List.of(approved));
        assertThat(share.coverShare(fill, hospitalId)).contains(new BigDecimal("1170"));

        DispenseBillingDeferral executed = cover(DispenseBillingDeferralStatus.EXECUTED, "1000");
        fill.setBillingDeferralId(executed.getId());
        when(deferrals.findByHospitalIdAndIdIn(eq(hospitalId), any())).thenReturn(List.of(executed));
        assertThat(share.coverShare(fill, hospitalId)).contains(new BigDecimal("1000"));

        DispenseBillingDeferral credit = cover(DispenseBillingDeferralStatus.EXECUTED, "500");
        credit.setKind(DispenseBillingDeferralKind.OUTPATIENT_CREDIT);
        when(deferrals.findByHospitalIdAndIdIn(eq(hospitalId), any())).thenReturn(List.of(credit));
        assertThat(share.coverShare(fill, hospitalId)).as("a credit is no insurer share").isEmpty();
        assertThat(share.coverShare(null, hospitalId)).isEmpty();
    }

    private FillCoverShare at(String instant) {
        return new FillCoverShare(dispenses, deferrals, inventory, payments, claims, coverage,
            Clock.fixed(Instant.parse(instant), ZoneOffset.UTC));
    }

    private void planOn(LocalDate day, String payerShare) {
        Optional<InvoiceCoverageService.CoverageQuote> quote = Optional.of(
            new InvoiceCoverageService.CoverageQuote(UUID.randomUUID(), "Mutuelle Test A", "F", "P-1", null, null, 75,
                new BigDecimal("1560"), new BigDecimal(payerShare), BigDecimal.ZERO));
        when(coverage.quoteForPrescription(any(), eq(hospitalId), eq(day), any(), any())).thenReturn(quote);
        when(coverage.quoteForRecordedPrescription(any(), eq(hospitalId), eq(day), any(), any())).thenReturn(quote);
    }

    @Test
    @DisplayName("review of #1418 (F4): a cover already recorded, and a fill already handed over, keep their insurer "
        + "share when the coverage no longer qualifies for a NEW share (plan of another payer, payer deactivated)")
    void aRecordedShareIsNeverTakenBack() {
        // The new-share rule finds no coverage now; the coverage the share was recorded on still prices it.
        when(coverage.quoteForPrescription(any(), any(), any(), any(), any())).thenReturn(Optional.empty());
        when(coverage.quoteForRecordedPrescription(any(), eq(hospitalId), any(), any(), any())).thenReturn(
            Optional.of(new InvoiceCoverageService.CoverageQuote(UUID.randomUUID(), "Mutuelle Test A", "F", "P-1",
                null, null, 75, new BigDecimal("1560"), new BigDecimal("1170"), new BigDecimal("390"))));
        handedOverOn(2026, 11, 20);
        assertThat(share.coverShare(fill, hospitalId)).contains(new BigDecimal("1170"));
        // Handed over with no cover: the claim rule still gives the insurer its share, so the patient owes 390.
        when(deferrals.findByHospitalIdAndPrescriptionIdAndStatusInOrderByRequestedAtAsc(eq(hospitalId),
            eq(prescriptionId), any())).thenReturn(List.of());
        assertThat(share.claimRuleShare(fill, hospitalId)).contains(new BigDecimal("1170"));
        assertThat(share.insurerShare(fill, hospitalId)).isEqualByComparingTo("1170"); // the patient owes 390
        // Still at the counter, the fill is a NEW share and the new-share rule decides: none.
        fill.setStatus(DispenseStatus.PENDING);
        assertThat(share.claimRuleShare(fill, hospitalId)).isEmpty();
    }

    private void handedOverOn(int year, int month, int day) {
        fill.setStatus(DispenseStatus.COMPLETED);
        fill.setDispensedAt(java.time.LocalDateTime.of(year, month, day, 10, 0));
        when(deferrals.findByHospitalIdAndPrescriptionIdAndStatusInOrderByRequestedAtAsc(eq(hospitalId),
            eq(prescriptionId), any())).thenReturn(List.of(cover(DispenseBillingDeferralStatus.APPROVED, "1170")));
    }

    @Test
    @DisplayName("review of #1284: a policy that ended 31 Dec does not change the claim made on 5 Jan")
    void aPolicyThatEndedAfterTheHandOver() {
        handedOverOn(2026, 12, 20);
        planOn(LocalDate.of(2026, 12, 20), "1170");
        // From 1 Jan the policy is over: a quote on 5 Jan would find no plan (the mock answers empty for any other day).
        FillCoverShare onJanuaryFifth = at("2027-01-05T09:00:00Z");

        assertThat(onJanuaryFifth.serviceDay(fill)).isEqualTo(LocalDate.of(2026, 12, 20));
        assertThat(onJanuaryFifth.coverShare(fill, hospitalId)).contains(new BigDecimal("1170"));
    }

    @Test
    @DisplayName("review of #1284: a rate lowered on 1 Dec does not change a fill handed over in November")
    void aRateLoweredAfterTheHandOver() {
        handedOverOn(2026, 11, 25);
        planOn(LocalDate.of(2026, 11, 25), "1170");
        planOn(LocalDate.of(2026, 12, 3), "780");
        FillCoverShare onDecemberThird = at("2026-12-03T09:00:00Z");

        assertThat(onDecemberThird.coverShare(fill, hospitalId)).contains(new BigDecimal("1170"));
        assertThat(onDecemberThird.planShareOn(fill.getPatient().getId(), hospitalId, new BigDecimal("1560"),
            prescriptionId, onDecemberThird.serviceDay(fill))).contains(new BigDecimal("1170"));
        // A fill not handed over yet is read today.
        fill.setStatus(DispenseStatus.PENDING);
        assertThat(onDecemberThird.serviceDay(fill)).isEqualTo(LocalDate.of(2026, 12, 3));
    }

    @Test
    @DisplayName("the insurer share is the larger of a live claim and the claim rule's share (cover, else plan)")
    void theInsurerShare() {
        when(deferrals.findByHospitalIdAndPrescriptionIdAndStatusInOrderByRequestedAtAsc(eq(hospitalId),
            eq(prescriptionId), any())).thenReturn(List.of());
        assertThat(share.insurerShare(fill, hospitalId)).as("no plan, no cover, no claim").isEqualByComparingTo("0");

        planPaysThreeQuarters();
        // QA D4753 (r82): with a plan and no claim yet, the share is the plan's (it read 0, and the patient paid all).
        assertThat(share.insurerShare(fill, hospitalId)).isEqualByComparingTo("1170");
        assertThat(share.claimRuleShare(fill, hospitalId)).contains(new BigDecimal("1170.00"));
        // A claim the insurer rejected, with none replacing it: the patient pays the whole charge.
        when(claims.existsByDispenseIdAndClaimStatus(fill.getId(),
            com.example.hms.enums.PharmacyClaimStatus.REJECTED)).thenReturn(true);
        assertThat(share.insurerShare(fill, hospitalId)).isEqualByComparingTo("0");

        when(claims.sumLiveForDispense(fill.getId())).thenReturn(new BigDecimal("1170"));
        assertThat(share.insurerShare(fill, hospitalId)).isEqualByComparingTo("1170");

        when(deferrals.findByHospitalIdAndPrescriptionIdAndStatusInOrderByRequestedAtAsc(eq(hospitalId),
            eq(prescriptionId), any())).thenReturn(List.of(cover(DispenseBillingDeferralStatus.APPROVED, "1200")));
        // The cover recorded 1 200, but the plan pays 1 170 of this fill: the larger share standing is the claim's.
        assertThat(share.insurerShare(fill, hospitalId)).isEqualByComparingTo("1170");
    }

    @Test
    @DisplayName("QA D4753 (r82): no fill, an unsaved fill or an unpriced one has no insurer share; the share never exceeds the charge")
    void theInsurerShareEdges() {
        planPaysThreeQuarters();
        assertThat(share.insurerShare(null, hospitalId)).isEqualByComparingTo("0");
        assertThat(share.claimRuleShare(null, hospitalId)).isEmpty();
        Dispense unsaved = new Dispense();
        assertThat(share.insurerShare(unsaved, hospitalId)).isEqualByComparingTo("0");

        // A claim above the charge (an old one) is capped at the charge.
        when(claims.sumLiveForDispense(fill.getId())).thenReturn(new BigDecimal("9999"));
        assertThat(share.insurerShare(fill, hospitalId)).isEqualByComparingTo("1560");

        // Unpriced: the plan has nothing to share.
        when(claims.sumLiveForDispense(fill.getId())).thenReturn(BigDecimal.ZERO);
        when(inventory.findByPharmacyIdAndMedicationCatalogItemId(any(), any())).thenReturn(Optional.empty());
        assertThat(share.claimRuleShare(fill, hospitalId)).isEmpty();
        assertThat(share.insurerShare(fill, hospitalId)).isEqualByComparingTo("0");
    }

    @org.junit.jupiter.api.Test
    @org.junit.jupiter.api.DisplayName("review of #1775: the insurer named is chosen by the rule the claim's amount is: "
            + "new at the counter and at the hand-over, recorded afterwards")
    void theInsurerFollowsTheShare() {
        UUID hospital = UUID.randomUUID();
        com.example.hms.model.Patient who = new com.example.hms.model.Patient();
        who.setId(UUID.randomUUID());
        com.example.hms.model.pharmacy.Dispense fill = new com.example.hms.model.pharmacy.Dispense();
        fill.setPatient(who);
        when(coverage.insurerNameOn(eq(who.getId()), eq(hospital), any(), eq(true))).thenReturn(Optional.of("Nouvel"));
        when(coverage.insurerNameOn(eq(who.getId()), eq(hospital), any(), eq(false))).thenReturn(Optional.of("Ancien"));

        fill.setStatus(com.example.hms.enums.DispenseStatus.PENDING);
        assertThat(share.insurerName(fill, hospital)).contains("Nouvel");
        fill.setStatus(com.example.hms.enums.DispenseStatus.COMPLETED);
        assertThat(share.insurerName(fill, hospital)).contains("Ancien");
        assertThat(share.insurerNameAtHandOver(fill, hospital)).contains("Nouvel");
    }
}

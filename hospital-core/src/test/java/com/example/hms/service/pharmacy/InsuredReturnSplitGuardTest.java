package com.example.hms.service.pharmacy;

import com.example.hms.enums.DispenseStatus;
import com.example.hms.enums.PharmacyClaimStatus;
import com.example.hms.enums.PharmacyPaymentMethod;
import com.example.hms.enums.PharmacyPaymentStatus;
import com.example.hms.enums.StockTransactionType;
import com.example.hms.mapper.pharmacy.PharmacyClaimMapper;
import com.example.hms.mapper.pharmacy.PharmacyPaymentMapper;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.Prescription;
import com.example.hms.model.User;
import com.example.hms.model.medication.MedicationCatalogItem;
import com.example.hms.model.pharmacy.Dispense;
import com.example.hms.model.pharmacy.InventoryItem;
import com.example.hms.model.pharmacy.Pharmacy;
import com.example.hms.model.pharmacy.PharmacyClaim;
import com.example.hms.model.pharmacy.PharmacyClaimAdjustment;
import com.example.hms.model.pharmacy.PharmacyPayment;
import com.example.hms.model.pharmacy.StockTransaction;
import com.example.hms.payload.dto.pharmacy.PharmacyClaimRequestDTO;
import com.example.hms.payload.dto.pharmacy.PharmacyClaimResponseDTO;
import com.example.hms.payload.dto.pharmacy.PharmacyPaymentRequestDTO;
import com.example.hms.payload.dto.pharmacy.PharmacyPaymentResponseDTO;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.pharmacy.DispenseBillingDeferralRepository;
import com.example.hms.repository.pharmacy.DispenseRepository;
import com.example.hms.repository.pharmacy.InventoryItemRepository;
import com.example.hms.repository.pharmacy.PharmacyClaimAdjustmentRepository;
import com.example.hms.repository.pharmacy.PharmacyClaimRepository;
import com.example.hms.repository.pharmacy.PharmacyPaymentRepository;
import com.example.hms.repository.pharmacy.PharmacyRefundRepository;
import com.example.hms.repository.pharmacy.StockTransactionRepository;
import com.example.hms.service.billing.InvoiceCoverageService;
import com.example.hms.service.payment.PaymentReferenceRegistry;
import com.example.hms.service.pharmacy.payment.MobileMoneyGateway;
import com.example.hms.utility.RoleValidator;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;

/**
 * QA D5041 (r83) guard: after any return of an insured pharmacy fill, in any order of the payment, the claim, the
 * payer's answer, a top-up and the returns, what the patient paid less their refunds plus what the live claims still
 * ask the payer is the fill's net sale ({@code gross - gross × returned / dispensed}), to the franc. Before, a return of
 * 4 of 12 tablets of a 240 F fill (180 F insurer) refunded the patient 20 F and left the accepted claim at 180 F: 220 F
 * collected for a 160 F sale.
 *
 * <p>The checkout ({@link PharmacyPaymentServiceImpl}), the claim desk ({@link PharmacyClaimServiceImpl}), the shares
 * ({@link FillCoverShare}) and the returns ({@link InsuredFillReturns}) run for real over in-memory rows; the refund of
 * each return is the amount {@link PharmacyRefundService} asks ({@link FillCoverShare#refundDueFor}).
 */
@ExtendWith(com.example.hms.i18n.EnglishMessageBundles.class)
class InsuredReturnSplitGuardTest {

    private final PharmacyPaymentRepository payments = mock(PharmacyPaymentRepository.class);
    private final PharmacyClaimRepository claimRepository = mock(PharmacyClaimRepository.class);
    private final PharmacyClaimAdjustmentRepository adjustmentRepository = mock(PharmacyClaimAdjustmentRepository.class);
    private final PharmacyRefundRepository refundRepository = mock(PharmacyRefundRepository.class);
    private final StockTransactionRepository movements = mock(StockTransactionRepository.class);
    private final DispenseRepository dispenses = mock(DispenseRepository.class);
    private final InventoryItemRepository inventory = mock(InventoryItemRepository.class);
    private final PatientRepository patients = mock(PatientRepository.class);
    private final HospitalRepository hospitals = mock(HospitalRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final RoleValidator roles = mock(RoleValidator.class);
    private final InvoiceCoverageService coverage = mock(InvoiceCoverageService.class);
    private final PharmacyPaymentMapper paymentMapper = mock(PharmacyPaymentMapper.class);
    private final PharmacyClaimMapper claimMapper = mock(PharmacyClaimMapper.class);

    private final UUID hospitalId = UUID.randomUUID();
    private final UUID patientId = UUID.randomUUID();
    private final UUID cashierId = UUID.randomUUID();

    private final List<PharmacyPayment> paid = new ArrayList<>();
    private final List<PharmacyClaim> claims = new ArrayList<>();
    private final List<PharmacyClaimAdjustment> adjustments = new ArrayList<>();
    private final List<StockTransaction> returns = new ArrayList<>();
    private final List<BigDecimal> refunds = new ArrayList<>();

    private Dispense fill;
    private Hospital hospital;
    private FillCoverShare share;
    private InsuredFillReturns insuredReturns;
    private PharmacyPaymentServiceImpl checkout;
    private PharmacyClaimServiceImpl claimDesk;
    private LocalDateTime clock = LocalDateTime.of(2026, 12, 4, 9, 0);

    /** Builds the fill: {@code quantity} units at {@code unitPrice}, a plan paying {@code percent} %, rounded down. */
    private void fill(String unitPrice, int quantity, int percent) {
        hospital = new Hospital();
        hospital.setId(hospitalId);
        Patient patient = new Patient();
        patient.setId(patientId);
        Pharmacy pharmacy = new Pharmacy();
        pharmacy.setId(UUID.randomUUID());
        pharmacy.setHospital(hospital);
        MedicationCatalogItem medication = new MedicationCatalogItem();
        medication.setId(UUID.randomUUID());
        Prescription prescription = new Prescription();
        prescription.setId(UUID.randomUUID());
        fill = new Dispense();
        fill.setId(UUID.randomUUID());
        fill.setPatient(patient);
        fill.setPharmacy(pharmacy);
        fill.setPrescription(prescription);
        fill.setMedicationCatalogItem(medication);
        fill.setMedicationName("Amoxicilline 500 mg");
        fill.setQuantityDispensed(BigDecimal.valueOf(quantity));
        fill.setStatus(DispenseStatus.COMPLETED);
        fill.setDispensedAt(clock);
        fill.setCreatedAt(clock);
        InventoryItem stocked = new InventoryItem();
        stocked.setUnitPrice(new BigDecimal(unitPrice));
        lenient().when(inventory.findByPharmacyIdAndMedicationCatalogItemId(pharmacy.getId(), medication.getId()))
                .thenReturn(Optional.of(stocked));

        BigDecimal rate = BigDecimal.valueOf(percent).movePointLeft(2);
        lenient().when(coverage.quoteForRecordedPrescription(eq(patientId), eq(hospitalId), any(), any(), any()))
                .thenAnswer(call -> {
                    BigDecimal charge = call.getArgument(3);
                    BigDecimal payer = charge.multiply(rate).setScale(0, RoundingMode.DOWN);
                    return Optional.of(new InvoiceCoverageService.CoverageQuote(UUID.randomUUID(), "MUT-TEST",
                            "Formule test", "P-1", null, null, percent, charge, payer, charge.subtract(payer)));
                });
        lenient().when(coverage.quoteForPrescription(eq(patientId), eq(hospitalId), any(), any(), any()))
                .thenAnswer(call -> coverage.quoteForRecordedPrescription(patientId, hospitalId, call.getArgument(2),
                        call.getArgument(3), call.getArgument(4)));

        lenient().when(roles.requireActiveHospitalId()).thenReturn(hospitalId);
        lenient().when(roles.getCurrentUserId()).thenReturn(cashierId);
        lenient().when(dispenses.findLockedById(fill.getId())).thenReturn(Optional.of(fill));
        lenient().when(dispenses.findById(fill.getId())).thenReturn(Optional.of(fill));
        lenient().when(patients.findById(patientId)).thenReturn(Optional.of(patient));
        lenient().when(hospitals.findById(hospitalId)).thenReturn(Optional.of(hospital));
        User cashier = new User();
        cashier.setId(cashierId);
        lenient().when(users.findById(cashierId)).thenReturn(Optional.of(cashier));

        // Payments, claims, returns and refunds, kept in memory.
        lenient().when(payments.sumPostedForDispense(fill.getId())).thenAnswer(call -> paidTotal());
        lenient().when(payments.findFirstByDispense_IdOrderByCreatedAtAsc(fill.getId()))
                .thenAnswer(call -> paid.stream().findFirst());
        lenient().when(payments.findByDispense_IdAndStatus(fill.getId(), PharmacyPaymentStatus.POSTED))
                .thenAnswer(call -> List.copyOf(paid));
        lenient().when(paymentMapper.toEntity(any(), any(), any(), any(), any())).thenAnswer(call -> {
            PharmacyPaymentRequestDTO dto = call.getArgument(0);
            PharmacyPayment payment = new PharmacyPayment();
            payment.setAmount(dto.getAmount());
            payment.setPaymentMethod(dto.getPaymentMethod());
            payment.setDispense(fill);
            payment.setPatient(patient);
            payment.setHospital(hospital);
            payment.setStatus(PharmacyPaymentStatus.POSTED);
            return payment;
        });
        lenient().when(payments.save(any())).thenAnswer(call -> {
            PharmacyPayment payment = call.getArgument(0);
            payment.setId(UUID.randomUUID());
            paid.add(payment);
            return payment;
        });
        lenient().when(paymentMapper.toResponseDTO(any())).thenReturn(PharmacyPaymentResponseDTO.builder().build());

        lenient().when(claimRepository.findByDispenseIdAndClaimStatusIn(eq(fill.getId()), any()))
                .thenAnswer(call -> {
                    Collection<PharmacyClaimStatus> wanted = call.getArgument(1);
                    return claims.stream().filter(c -> wanted.contains(c.getClaimStatus())).toList();
                });
        lenient().when(claimRepository.findByDispenseIdAndClaimStatusNot(fill.getId(), PharmacyClaimStatus.REJECTED))
                .thenAnswer(call -> claims.stream()
                        .filter(c -> c.getClaimStatus() != PharmacyClaimStatus.REJECTED).toList());
        lenient().when(claimRepository.sumLiveForDispense(fill.getId())).thenAnswer(call -> liveClaimsLeft());
        lenient().when(claimRepository.existsByDispenseIdAndClaimStatusNot(fill.getId(), PharmacyClaimStatus.REJECTED))
                .thenAnswer(call -> claims.stream().anyMatch(c -> c.getClaimStatus() != PharmacyClaimStatus.REJECTED));
        lenient().when(claimRepository.existsByDispenseIdAndClaimStatus(fill.getId(), PharmacyClaimStatus.REJECTED))
                .thenAnswer(call -> claims.stream().anyMatch(c -> c.getClaimStatus() == PharmacyClaimStatus.REJECTED));
        lenient().when(claimMapper.toEntity(any(), any(), any(), any())).thenAnswer(call -> PharmacyClaim.builder()
                .amount(call.<PharmacyClaimRequestDTO>getArgument(0).getAmount()).currency("XOF")
                .claimStatus(PharmacyClaimStatus.DRAFT).hospital(hospital).dispense(fill).build());
        lenient().when(claimRepository.save(any())).thenAnswer(call -> {
            PharmacyClaim claim = call.getArgument(0);
            if (claim.getId() == null) {
                claim.setId(UUID.randomUUID());
                claims.add(claim);
            }
            return claim;
        });
        lenient().when(claimMapper.toResponseDTO(any())).thenReturn(PharmacyClaimResponseDTO.builder().build());
        lenient().when(adjustmentRepository.save(any())).thenAnswer(call -> {
            adjustments.add(call.getArgument(0));
            return call.getArgument(0);
        });

        lenient().when(movements.findByReferenceIdAndTransactionTypeOrderByCreatedAtAscIdAsc(fill.getId(),
                StockTransactionType.RETURN)).thenAnswer(call -> List.copyOf(returns));
        lenient().when(refundRepository.sumForDispense(eq(fill.getId()), any()))
                .thenAnswer(call -> refunds.stream().reduce(BigDecimal.ZERO, BigDecimal::add));

        PharmacyServiceSupport support = mock(PharmacyServiceSupport.class);
        insuredReturns = new InsuredFillReturns(dispenses, movements, claimRepository, adjustmentRepository, payments,
                refundRepository, inventory, support);
        share = new FillCoverShare(dispenses, mock(DispenseBillingDeferralRepository.class), inventory, payments,
                claimRepository, coverage, Clock.fixed(Instant.parse("2026-12-04T10:00:00Z"), ZoneOffset.UTC));
        share.setInsuredFillReturns(insuredReturns);
        checkout = new PharmacyPaymentServiceImpl(payments, dispenses, patients, hospitals, users, paymentMapper,
                mock(MobileMoneyGateway.class), roles, support, inventory, mock(PaymentReferenceRegistry.class),
                claimRepository);
        checkout.setFillCoverShare(share);
        checkout.setInsuredFillReturns(insuredReturns);
        claimDesk = new PharmacyClaimServiceImpl(claimRepository, dispenses, patients, hospitals, users, claimMapper,
                inventory, payments, roles, support);
        claimDesk.setFillCoverShare(share);
        claimDesk.setInsuredFillReturns(insuredReturns);
    }

    // ───────────────────────────── steps ─────────────────────────────

    /** The patient pays exactly what the checkout asks (their share, or the top-up). */
    private BigDecimal pay() {
        BigDecimal due = share.netCharge(fill).orElseThrow()
                .subtract(share.insurerShare(fill, hospitalId)).subtract(share.patientHeld(fill));
        assertThat(due.signum()).as("something to pay").isPositive();
        checkout.createPayment(PharmacyPaymentRequestDTO.builder().dispenseId(fill.getId()).patientId(patientId)
                .hospitalId(hospitalId).paymentMethod(PharmacyPaymentMethod.CASH).amount(due).currency("XOF").build());
        return due;
    }

    private void claim() {
        claimDesk.createClaim(PharmacyClaimRequestDTO.builder().dispenseId(fill.getId()).patientId(patientId)
                .hospitalId(hospitalId).currency("XOF").build());
    }

    private void payerAccepts() {
        claims.forEach(c -> c.setClaimStatus(PharmacyClaimStatus.ACCEPTED));
    }

    private void payerRejects() {
        claims.forEach(c -> c.setClaimStatus(PharmacyClaimStatus.REJECTED));
    }

    /** {@code quantity} units come back, and the refund {@link PharmacyRefundService} asks for is paid out. */
    private BigDecimal giveBack(int quantity) {
        return refund(bringBack(quantity));
    }

    /** {@code quantity} units come back; no refund is asked yet. */
    private StockTransaction bringBack(int quantity) {
        clock = clock.plusMinutes(5);
        StockTransaction ret = StockTransaction.builder().transactionType(StockTransactionType.RETURN)
                .referenceId(fill.getId()).quantity(BigDecimal.valueOf(quantity)).build();
        ret.setId(UUID.randomUUID());
        ret.setCreatedAt(clock);
        returns.add(ret);
        insuredReturns.afterReturn(ret, cashierId);
        return ret;
    }

    /** The refund {@link PharmacyRefundService} asks for the return {@code ret}, paid out. */
    private BigDecimal refund(StockTransaction ret) {
        BigDecimal refund = share.refundDueFor(fill, hospitalId, ret);
        if (refund.signum() > 0) {
            refunds.add(refund);
        }
        return refund;
    }

    // ───────────────────────────── the sums ─────────────────────────────

    private BigDecimal paidTotal() {
        return paid.stream().map(PharmacyPayment::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private BigDecimal liveClaimsLeft() {
        return claims.stream().filter(c -> c.getClaimStatus() != PharmacyClaimStatus.REJECTED)
                .map(PharmacyClaim::netAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private BigDecimal returnedUnits() {
        return returns.stream().map(StockTransaction::getQuantity).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** The net sale, computed here from the stock alone: the gross less its returned part, half up. */
    private BigDecimal netSale(BigDecimal gross) {
        BigDecimal returned = returnedUnits();
        BigDecimal part = returned.compareTo(fill.getQuantityDispensed()) >= 0 ? gross
                : gross.multiply(returned).divide(fill.getQuantityDispensed(), 0, RoundingMode.HALF_UP);
        return gross.subtract(part);
    }

    private void assertReconciles(BigDecimal gross) {
        BigDecimal patientKept = paidTotal().subtract(refunds.stream().reduce(BigDecimal.ZERO, BigDecimal::add));
        assertThat(patientKept.add(liveClaimsLeft()))
                .as("patient payments - refunds + live claims = net sale after %s of %s returned", returnedUnits(),
                        fill.getQuantityDispensed())
                .isEqualByComparingTo(netSale(gross));
        assertThat(share.netCharge(fill).orElseThrow()).isEqualByComparingTo(netSale(gross));
        BigDecimal adjusted = adjustments.stream().map(PharmacyClaimAdjustment::getAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add).negate();
        BigDecimal returnedOnClaims = claims.stream().map(PharmacyClaim::getReturnedAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        assertThat(adjusted).as("every change to a claim is an adjustment row").isEqualByComparingTo(returnedOnClaims);
    }

    // ───────────────────────────── the cases ─────────────────────────────

    @Test
    @DisplayName("D5041 as reported: 240 F, 180 F claimed and accepted, 4 of 12 back: 20 F refunded, claim 120 F")
    void theReportedCase() {
        fill("20", 12, 75);
        assertThat(pay()).isEqualByComparingTo("60");
        claim();
        payerAccepts();
        assertThat(liveClaimsLeft()).isEqualByComparingTo("180");

        assertThat(giveBack(4)).isEqualByComparingTo("20");

        assertThat(liveClaimsLeft()).isEqualByComparingTo("120");
        assertThat(claims.get(0).getAmount()).as("the claim sent is never edited").isEqualByComparingTo("180");
        assertThat(adjustments).singleElement().satisfies(a -> {
            assertThat(a.getAmount()).isEqualByComparingTo("-60");
            assertThat(a.getClaimStatus()).isEqualTo(PharmacyClaimStatus.ACCEPTED);
            assertThat(a.getReturnTransactionId()).isEqualTo(returns.get(0).getId());
        });
        assertReconciles(new BigDecimal("240"));
    }

    @ParameterizedTest(name = "{0} F x {1}, plan {2} %, returns {3}")
    @CsvSource({
        "20, 12, 75, 4",
        "20, 12, 75, 4;4;4",
        "100, 1, 33, 1",
        "33, 3, 33, 1;1",
        "130, 7, 33, 1;2;3",
        "15, 7, 75, 3;1",
        "35, 3, 75, 2",
        "1, 9, 50, 1;1;1;1;1",
        "7, 11, 90, 5;6",
    })
    @DisplayName("paid, claimed and accepted, then any partial returns: the sums hold after each one")
    void returnsAfterTheClaim(String unitPrice, int quantity, int percent, String sequence) {
        fill(unitPrice, quantity, percent);
        pay();
        claim();
        payerAccepts();
        BigDecimal gross = new BigDecimal(unitPrice).multiply(BigDecimal.valueOf(quantity));
        for (String q : sequence.split(";")) {
            giveBack(Integer.parseInt(q));
            assertReconciles(gross);
        }
    }

    @ParameterizedTest(name = "{0} F x {1}, plan {2} %, returns {3}")
    @CsvSource({
        "20, 12, 75, 4",
        "33, 3, 33, 1;1",
        "130, 7, 33, 2;3",
    })
    @DisplayName("returns before the claim is made: the claim counts them when it is made")
    void returnsBeforeTheClaim(String unitPrice, int quantity, int percent, String sequence) {
        fill(unitPrice, quantity, percent);
        pay();
        BigDecimal gross = new BigDecimal(unitPrice).multiply(BigDecimal.valueOf(quantity));
        for (String q : sequence.split(";")) {
            giveBack(Integer.parseInt(q));
        }
        claim();
        assertReconciles(gross);
    }

    @Test
    @DisplayName("a return, then the payer rejects the claim: the top-up is the rest of the patient's share")
    void returnThenRejectionThenTopUp() {
        fill("20", 12, 75);
        pay();
        claim();
        assertThat(giveBack(4)).isEqualByComparingTo("20");
        payerRejects();

        assertThat(pay()).as("160 F kept for 8 tablets, 40 F held").isEqualByComparingTo("120");
        assertReconciles(new BigDecimal("240"));

        assertThat(giveBack(2)).as("2 tablets at 20 F, all the patient's now").isEqualByComparingTo("40");
        assertReconciles(new BigDecimal("240"));
    }

    @Test
    @DisplayName("the payer rejects first, the patient pays it all, then a return: all of it goes back to the patient")
    void rejectionThenTopUpThenReturn() {
        fill("20", 12, 75);
        pay();
        claim();
        payerRejects();
        assertThat(pay()).isEqualByComparingTo("180");

        assertThat(giveBack(3)).isEqualByComparingTo("60");
        assertReconciles(new BigDecimal("240"));
    }

    @Test
    @DisplayName("everything comes back: nothing is kept from the patient and the claim asks nothing more")
    void everythingBack() {
        fill("20", 12, 75);
        pay();
        claim();
        payerAccepts();
        giveBack(5);
        giveBack(7);

        assertThat(liveClaimsLeft()).isEqualByComparingTo("0");
        assertReconciles(new BigDecimal("240"));
    }

    @Test
    @DisplayName("a cancelled fill: its live claim is adjusted to nothing, never edited")
    void cancelledFill() {
        fill("20", 12, 75);
        pay();
        claim();
        payerAccepts();
        fill.setStatus(DispenseStatus.CANCELLED);
        insuredReturns.afterCancel(fill, cashierId);

        assertThat(liveClaimsLeft()).isEqualByComparingTo("0");
        assertThat(claims.get(0).getAmount()).isEqualByComparingTo("180");
        assertThat(adjustments).singleElement().satisfies(a -> assertThat(a.getAmount()).isEqualByComparingTo("-180"));
    }

    @ParameterizedTest(name = "{0} F x {1}, plan {2} %, returns {3}, refunds asked in order {4}")
    @CsvSource({
        "20, 12, 75, 4;2, 1;0",
        "20, 12, 75, 4;2, 0;1",
        "33, 3, 33, 1;1, 1;0",
        "130, 7, 33, 2;3;1, 2;0;1",
        "15, 7, 75, 3;1, 1;0",
    })
    @DisplayName("returns first, refunds later, in any order: each return gives back what it adds, and the sums hold")
    void returnsFirstRefundsLater(String unitPrice, int quantity, int percent, String sequence, String order) {
        fill(unitPrice, quantity, percent);
        pay();
        claim();
        payerAccepts();
        BigDecimal gross = new BigDecimal(unitPrice).multiply(BigDecimal.valueOf(quantity));
        List<StockTransaction> back = new ArrayList<>();
        for (String q : sequence.split(";")) {
            back.add(bringBack(Integer.parseInt(q)));
        }
        // What each return adds, read before any refund is asked.
        List<BigDecimal> adds = back.stream().map(r -> share.refundDueFor(fill, hospitalId, r)).toList();
        for (String i : order.split(";")) {
            int at = Integer.parseInt(i);
            assertThat(refund(back.get(at))).as("return %s refunded after the others were asked", at)
                    .isEqualByComparingTo(adds.get(at));
        }
        assertReconciles(gross);
    }

    @Test
    @DisplayName("the list price changes between the sale and the return: the refund and the claim follow the sale")
    void aPriceChangeAfterTheSale() {
        fill("20", 12, 75);
        assertThat(pay()).isEqualByComparingTo("60");
        claim();
        payerAccepts();
        // The store manager raises the price to 25 F: the fill was sold at 240 F, not 300 F.
        inventory.findByPharmacyIdAndMedicationCatalogItemId(fill.getPharmacy().getId(),
                fill.getMedicationCatalogItem().getId()).orElseThrow().setUnitPrice(new BigDecimal("25"));

        assertThat(giveBack(4)).isEqualByComparingTo("20");
        assertThat(liveClaimsLeft()).isEqualByComparingTo("120");
        BigDecimal patientKept = paidTotal().subtract(refunds.stream().reduce(BigDecimal.ZERO, BigDecimal::add));
        assertThat(patientKept.add(liveClaimsLeft())).as("the net sale at the price charged").isEqualByComparingTo("160");
    }

    @Test
    @DisplayName("review of #1482: a return on a PAID claim locks the fill first, keeps it PAID and leaves a credit owed to the payer")
    void aReturnOnAPaidClaim() {
        fill("20", 12, 75);
        pay();
        claim();
        payerAccepts();
        claims.forEach(c -> c.setClaimStatus(PharmacyClaimStatus.PAID));
        org.mockito.Mockito.clearInvocations(dispenses, claimRepository);

        assertThat(giveBack(4)).isEqualByComparingTo("20");

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(dispenses, claimRepository);
        order.verify(dispenses).findLockedById(fill.getId());
        order.verify(claimRepository, org.mockito.Mockito.atLeastOnce())
                .findByDispenseIdAndClaimStatusNot(fill.getId(), PharmacyClaimStatus.REJECTED);
        assertThat(claims.get(0).getClaimStatus()).as("a return never turns PAID back").isEqualTo(PharmacyClaimStatus.PAID);
        assertThat(adjustments).singleElement()
                .satisfies(a -> assertThat(a.getClaimStatus()).isEqualTo(PharmacyClaimStatus.PAID));
        assertThat(claims.get(0).creditDue()).as("60 F to give back to the payer").isEqualByComparingTo("60");
        assertReconciles(new BigDecimal("240"));
    }

    @Test
    @DisplayName("everything back before the claim: there is nothing left to ask the payer, so no claim is made")
    void everythingBackBeforeTheClaim() {
        fill("20", 12, 75);
        BigDecimal paidNow = pay();
        giveBack(12);

        assertThatThrownBy(this::claim).isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                .extracting("messageKey").isEqualTo("pharmacy.claim.everythingReturned");
        assertThat(claims).isEmpty();
        assertThat(refunds.stream().reduce(BigDecimal.ZERO, BigDecimal::add)).isEqualByComparingTo(paidNow);
    }

    @Test
    @DisplayName("only a return of the fill moves its claim: a transfer, an unreferenced return, a replay or a cancelled fill leave it")
    void onlyAFillReturnMovesTheClaim() {
        fill("20", 12, 75);
        pay();
        claim();
        payerAccepts();
        StockTransaction transfer = StockTransaction.builder().transactionType(StockTransactionType.TRANSFER)
                .referenceId(fill.getId()).quantity(BigDecimal.valueOf(4)).build();
        insuredReturns.afterReturn(transfer, cashierId);
        insuredReturns.afterReturn(StockTransaction.builder().transactionType(StockTransactionType.RETURN)
                .quantity(BigDecimal.ONE).build(), cashierId);
        insuredReturns.afterReturn(null, cashierId);
        assertThat(adjustments).isEmpty();

        giveBack(4);
        // The same return handed over again (a retried request) takes nothing more off.
        insuredReturns.afterReturn(returns.get(0), cashierId);
        assertThat(adjustments).hasSize(1);
        assertThat(liveClaimsLeft()).isEqualByComparingTo("120");

        // A later return recorded against the fill once it is cancelled is the cancellation's business.
        fill.setStatus(DispenseStatus.CANCELLED);
        StockTransaction late = StockTransaction.builder().transactionType(StockTransactionType.RETURN)
                .referenceId(fill.getId()).quantity(BigDecimal.ONE).build();
        late.setId(UUID.randomUUID());
        insuredReturns.afterReturn(late, cashierId);
        assertThat(adjustments).hasSize(1);
    }

    @Test
    @DisplayName("a return already recorded on the claim is never counted twice, even when the returns grew since")
    void aRecordedReturnIsNotCountedTwice() {
        fill("20", 12, 75);
        pay();
        claim();
        payerAccepts();
        giveBack(4);
        StockTransaction second = StockTransaction.builder().transactionType(StockTransactionType.RETURN)
                .referenceId(fill.getId()).quantity(BigDecimal.valueOf(2)).build();
        second.setId(UUID.randomUUID());
        returns.add(second);
        lenient().when(adjustmentRepository.existsByClaimIdAndReturnTransactionId(claims.get(0).getId(), second.getId()))
                .thenReturn(true);

        insuredReturns.afterReturn(second, cashierId);

        assertThat(adjustments).hasSize(1);
        assertThat(liveClaimsLeft()).isEqualByComparingTo("120");
    }

    @Test
    @DisplayName("an unknown or unsaved fill reads as nothing returned, nothing held and nothing sold; no claim is touched")
    void nothingKnownNothingTaken() {
        fill("20", 12, 75);
        Dispense unsaved = new Dispense();
        assertThat(insuredReturns.returnedUnits(null)).isEqualByComparingTo("0");
        assertThat(insuredReturns.returnedUnits(unsaved)).isEqualByComparingTo("0");
        assertThat(insuredReturns.heldFrom(unsaved)).isEqualByComparingTo("0");
        assertThat(insuredReturns.grossOf(unsaved)).isEmpty();
        insuredReturns.afterCancel(null, cashierId);
        insuredReturns.afterCancel(unsaved, cashierId);
        insuredReturns.afterClaimCreated(null, cashierId);
        insuredReturns.afterClaimCreated(new PharmacyClaim(), cashierId);
        assertThat(adjustments).isEmpty();

        assertThat(InsuredFillReturns.returnedPart(null, BigDecimal.ONE, BigDecimal.TEN)).isEqualByComparingTo("0");
        assertThat(InsuredFillReturns.returnedPart(BigDecimal.TEN, BigDecimal.ZERO, BigDecimal.TEN)).isEqualByComparingTo("0");
        assertThat(InsuredFillReturns.returnedPart(BigDecimal.TEN, BigDecimal.ONE, BigDecimal.ZERO)).isEqualByComparingTo("0");
        assertThat(InsuredFillReturns.netOf(null, BigDecimal.ONE, BigDecimal.TEN)).isNull();
        assertThat(InsuredFillReturns.insurerReturned(null, BigDecimal.TEN, BigDecimal.ONE, BigDecimal.TEN))
                .isEqualByComparingTo("0");

        StockTransaction none = StockTransaction.builder().transactionType(StockTransactionType.RETURN)
                .referenceId(fill.getId()).quantity(BigDecimal.ONE).build();
        assertThat(share.refundDueFor(fill, hospitalId, none)).as("nothing paid, nothing owed back")
                .isEqualByComparingTo("0");
        assertThat(share.refundDueFor(null, hospitalId, none)).isEqualByComparingTo("0");
        assertThat(share.refundDueFor(fill, hospitalId, null)).isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("shares built without the returns reader keep today's figures: the charge and the payments")
    void withoutTheReturnsReader() {
        fill("20", 12, 75);
        pay();
        FillCoverShare plain = new FillCoverShare(dispenses, mock(DispenseBillingDeferralRepository.class), inventory,
                payments, claimRepository, coverage, Clock.fixed(Instant.parse("2026-12-04T10:00:00Z"), ZoneOffset.UTC));
        assertThat(plain.netCharge(fill)).hasValueSatisfying(v -> assertThat(v).isEqualByComparingTo("240"));
        assertThat(plain.patientHeld(fill)).isEqualByComparingTo(paidTotal());
        assertThat(plain.patientHeld(new Dispense())).isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("an uninsured fill: the refund is the returned share of what was paid, and the sums hold")
    void uninsured() {
        fill("20", 12, 0);
        assertThat(pay()).isEqualByComparingTo("240");
        assertThat(giveBack(4)).isEqualByComparingTo("80");
        assertReconciles(new BigDecimal("240"));
    }

    @Test
    @DisplayName("the split rule: the patient's part is proportional, the insurer's takes the rounding")
    void theRule() {
        // 33 % of 100 F (33 / 67), one of three back: the patient gets 22 F, the insurer's claim drops 11 F.
        assertThat(InsuredFillReturns.returnedPart(new BigDecimal("67"), BigDecimal.ONE, new BigDecimal("3")))
                .isEqualByComparingTo("22");
        assertThat(InsuredFillReturns.insurerReturned(new BigDecimal("100"), new BigDecimal("33"), BigDecimal.ONE,
                new BigDecimal("3"))).isEqualByComparingTo("11");
        assertThat(InsuredFillReturns.netOf(new BigDecimal("100"), BigDecimal.ONE, new BigDecimal("3")))
                .isEqualByComparingTo("67");
        // Never more than the share, never below zero.
        assertThat(InsuredFillReturns.insurerReturned(new BigDecimal("100"), new BigDecimal("33"), BigDecimal.TEN,
                new BigDecimal("3"))).isEqualByComparingTo("33");
        assertThat(InsuredFillReturns.insurerReturned(new BigDecimal("100"), BigDecimal.ZERO, BigDecimal.ONE,
                new BigDecimal("3"))).isEqualByComparingTo("0");
    }
}

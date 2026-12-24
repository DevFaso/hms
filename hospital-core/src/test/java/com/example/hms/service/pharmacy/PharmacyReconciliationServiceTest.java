package com.example.hms.service.pharmacy;

import com.example.hms.enums.DispenseStatus;
import com.example.hms.enums.PharmacyPaymentMethod;
import com.example.hms.enums.PharmacyPaymentStatus;
import com.example.hms.enums.PharmacyRefundStatus;
import com.example.hms.enums.PharmacySaleStatus;
import com.example.hms.enums.StockTransactionType;
import com.example.hms.exception.ClientSafeAccessDeniedException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.Hospital;
import com.example.hms.model.medication.MedicationCatalogItem;
import com.example.hms.model.pharmacy.Dispense;
import com.example.hms.model.pharmacy.InventoryItem;
import com.example.hms.model.pharmacy.Pharmacy;
import com.example.hms.model.pharmacy.PharmacyPayment;
import com.example.hms.model.pharmacy.PharmacyRefund;
import com.example.hms.model.pharmacy.PharmacySale;
import com.example.hms.model.pharmacy.SaleLine;
import com.example.hms.model.pharmacy.StockLot;
import com.example.hms.model.pharmacy.StockTransaction;
import com.example.hms.payload.dto.pharmacy.PharmacyReconciliationDTO;
import com.example.hms.repository.pharmacy.DispenseRepository;
import com.example.hms.repository.pharmacy.InventoryItemRepository;
import com.example.hms.repository.pharmacy.PharmacyClaimRepository;
import com.example.hms.repository.pharmacy.PharmacyPaymentRepository;
import com.example.hms.repository.pharmacy.PharmacyRefundRepository;
import com.example.hms.repository.pharmacy.PharmacyRepository;
import com.example.hms.repository.pharmacy.PharmacySaleRepository;
import com.example.hms.repository.pharmacy.StockLotRepository;
import com.example.hms.repository.pharmacy.StockTransactionRepository;
import com.example.hms.utility.RoleValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * QA D2673 (r65), billing plan PR 13 acceptance: a day with 3 dispenses, 2 counter sales and 1 refund reconciles to
 * no difference; a dispense whose stock movement is missing is listed; controlled balances equal the register.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("PharmacyReconciliationService (QA D2673)")
class PharmacyReconciliationServiceTest {

    @Mock private PharmacyRepository pharmacyRepository;
    @Mock private PharmacySaleRepository saleRepository;
    @Mock private DispenseRepository dispenseRepository;
    @Mock private PharmacyPaymentRepository paymentRepository;
    @Mock private PharmacyClaimRepository claimRepository;
    @Mock private PharmacyRefundRepository refundRepository;
    @Mock private StockTransactionRepository stockTransactionRepository;
    @Mock private StockLotRepository stockLotRepository;
    @Mock private InventoryItemRepository inventoryItemRepository;
    @Mock private com.example.hms.repository.pharmacy.PharmacyPriceChangeRepository priceChangeRepository;
    @Mock private RoleValidator roleValidator;

    private static final LocalDate DAY = LocalDate.of(2026, 11, 20);
    private final Clock clock = Clock.fixed(Instant.parse("2026-11-20T18:00:00Z"), ZoneOffset.UTC);
    private PharmacyReconciliationService service;

    private final UUID hospitalId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();
    private Pharmacy pharmacy;
    private InventoryItem paracetamol;
    private InventoryItem morphine;
    private StockLot lot;
    private StockLot morphineLot;
    private final List<PharmacySale> sales = new ArrayList<>();
    private final List<Dispense> fills = new ArrayList<>();
    private final List<PharmacyPayment> payments = new ArrayList<>();
    private final List<PharmacyRefund> refunds = new ArrayList<>();
    private final List<StockTransaction> movements = new ArrayList<>();

    @BeforeEach
    void setUp() {
        service = new PharmacyReconciliationService(pharmacyRepository, saleRepository, dispenseRepository,
                paymentRepository, claimRepository, refundRepository, stockTransactionRepository, stockLotRepository,
                inventoryItemRepository, new PharmacyPriceHistory(priceChangeRepository), roleValidator, clock);
        Hospital hospital = new Hospital();
        hospital.setId(hospitalId);
        pharmacy = Pharmacy.builder().hospital(hospital).name("Pharmacie centrale").build();
        pharmacy.setId(UUID.randomUUID());

        MedicationCatalogItem para = MedicationCatalogItem.builder().nameFr("Paracétamol").hospital(hospital).build();
        para.setId(UUID.randomUUID());
        paracetamol = InventoryItem.builder().pharmacy(pharmacy).medicationCatalogItem(para)
                .unitPrice(new BigDecimal("250")).unit("comprimé").build();
        paracetamol.setId(UUID.randomUUID());
        lot = StockLot.builder().inventoryItem(paracetamol).lotNumber("LOT-A-R65-1").build();
        lot.setId(UUID.randomUUID());

        MedicationCatalogItem morph = MedicationCatalogItem.builder().nameFr("Morphine").hospital(hospital)
                .controlled(true).build();
        morph.setId(UUID.randomUUID());
        morphine = InventoryItem.builder().pharmacy(pharmacy).medicationCatalogItem(morph).unit("ampoule").build();
        morphine.setId(UUID.randomUUID());
        morphineLot = StockLot.builder().inventoryItem(morphine).lotNumber("LOT-MORPH-R65")
                .remainingQuantity(new BigDecimal("18")).build();
        morphineLot.setId(UUID.randomUUID());

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(roleValidator.getCurrentUserId()).thenReturn(userId);
        when(roleValidator.canReadPharmacyReconciliation(userId, hospitalId)).thenReturn(true);
        when(pharmacyRepository.findByIdAndHospital_Id(pharmacy.getId(), hospitalId)).thenReturn(Optional.of(pharmacy));
        when(inventoryItemRepository.findByPharmacyIdAndMedicationCatalogItemId(pharmacy.getId(), para.getId()))
                .thenReturn(Optional.of(paracetamol));
        when(inventoryItemRepository.findAllWithCatalogItemByPharmacyId(pharmacy.getId()))
                .thenReturn(List.of(paracetamol, morphine));
        when(stockLotRepository.existsByInventoryItemId(morphine.getId())).thenReturn(true);
        when(stockLotRepository.findAllByInventoryItemIdOrderByExpiryDateAsc(morphine.getId()))
                .thenReturn(List.of(morphineLot));
        // The register: +20 received, -2 dispensed = 18, as the lot holds.
        List<Object[]> register = new ArrayList<>();
        register.add(new Object[] {morphine.getId(), StockTransactionType.RECEIPT, new BigDecimal("20")});
        register.add(new Object[] {morphine.getId(), StockTransactionType.DISPENSE, new BigDecimal("2")});
        when(stockTransactionRepository.sumByItemAndTypeBefore(anyCollection(), any())).thenReturn(register);

        when(saleRepository.findForDay(eq(hospitalId), eq(pharmacy.getId()), any(), any())).thenReturn(sales);
        when(dispenseRepository.findCreatedForDay(eq(pharmacy.getId()), any(), any())).thenReturn(fills);
        when(dispenseRepository.findHandedOverForDay(eq(pharmacy.getId()), any(), any())).thenReturn(fills);
        when(paymentRepository.findPostedForPharmacyDay(eq(hospitalId), eq(pharmacy.getId()), any(), any()))
                .thenReturn(payments);
        when(refundRepository.findPaidBetween(eq(hospitalId), eq(pharmacy.getId()), any(), any())).thenReturn(refunds);
        when(stockTransactionRepository.findForDay(eq(pharmacy.getId()), any(), any())).thenReturn(movements);
        when(claimRepository.findByDispenseIdAndClaimStatusIn(any(), any())).thenReturn(List.of());
    }

    /**
     * Policy rule 6 (review of #1244): a claim a billing specialist of the hospital stands behind covers the fill.
     * Review round 2: {@code moneyDesk} is what was RECORDED when the claim was sent; nothing is asked today.
     */
    private UUID aClaimSentBy(Dispense fill, String amount, boolean moneyDesk) {
        UUID sender = UUID.randomUUID();
        com.example.hms.model.User submitter = new com.example.hms.model.User();
        submitter.setId(sender);
        when(claimRepository.findByDispenseIdAndClaimStatusIn(eq(fill.getId()), any())).thenReturn(List.of(
                com.example.hms.model.pharmacy.PharmacyClaim.builder()
                        .claimStatus(com.example.hms.enums.PharmacyClaimStatus.SUBMITTED)
                        .amount(new BigDecimal(amount)).submittedByUser(submitter)
                        .vouchedBy(moneyDesk ? sender : null).build()));
        return sender;
    }

    private void sale(String quantity, PharmacyPaymentMethod method) {
        BigDecimal q = new BigDecimal(quantity);
        BigDecimal total = q.multiply(new BigDecimal("250"));
        PharmacySale s = PharmacySale.builder().pharmacy(pharmacy).paymentMethod(method)
                .status(PharmacySaleStatus.COMPLETED).totalAmount(total).saleDate(DAY.atTime(9, 0)).build();
        s.setId(UUID.randomUUID());
        s.addLine(SaleLine.builder().medicationCatalogItem(paracetamol.getMedicationCatalogItem()).stockLot(lot)
                .quantity(q).unitPrice(new BigDecimal("250")).lineTotal(total).build());
        sales.add(s);
        movements.add(StockTransaction.builder().inventoryItem(paracetamol).stockLot(lot)
                .transactionType(StockTransactionType.SALE).quantity(q).referenceId(s.getId()).build());
    }

    private Dispense fill(String quantity, boolean paid, boolean moved) {
        BigDecimal q = new BigDecimal(quantity);
        Dispense d = Dispense.builder().pharmacy(pharmacy).stockLot(lot)
                .medicationCatalogItem(paracetamol.getMedicationCatalogItem()).medicationName("Paracétamol")
                .quantityRequested(q).quantityDispensed(q).status(DispenseStatus.COMPLETED)
                .dispensedAt(DAY.atTime(10, 0)).build();
        d.setId(UUID.randomUUID());
        fills.add(d);
        BigDecimal charge = q.multiply(new BigDecimal("250"));
        if (paid) {
            PharmacyPayment p = PharmacyPayment.builder().dispense(d).amount(charge)
                    .paymentMethod(PharmacyPaymentMethod.CASH).status(PharmacyPaymentStatus.POSTED).build();
            payments.add(p);
        }
        when(paymentRepository.sumPostedForDispense(d.getId())).thenReturn(paid ? charge : BigDecimal.ZERO);
        if (moved) {
            movements.add(StockTransaction.builder().inventoryItem(paracetamol).stockLot(lot)
                    .transactionType(StockTransactionType.DISPENSE).quantity(q).build());
        }
        return d;
    }

    /** A movement of the day on the paracetamol lot, written at {@code at}. */
    private StockTransaction movement(StockTransactionType type, String quantity, String reason, LocalDateTime at) {
        StockTransaction row = StockTransaction.builder().inventoryItem(paracetamol).stockLot(lot)
                .transactionType(type).quantity(new BigDecimal(quantity)).reason(reason).build();
        row.setCreatedAt(at);
        movements.add(row);
        return row;
    }

    @org.junit.jupiter.params.ParameterizedTest(name = "a conversion written as {0}")
    @org.junit.jupiter.params.provider.EnumSource(value = StockTransactionType.class,
            names = {"CONVERSION", "ADJUSTMENT"})
    @DisplayName("QA R97-35: 100 packs of 10 received then converted read 1 000 tablets received and nothing adjusted")
    void aPackConversionIsNeitherAReceiptShortfallNorAnAdjustment(StockTransactionType writtenAs) {
        // 100 blister packs received at 08:00, converted to 1 000 tablets at 09:00, 18 tablets dispensed at 10:00.
        movement(StockTransactionType.RECEIPT, "100", null, DAY.atTime(8, 0));
        movement(writtenAs, "900", PackConversionMovement.reasonOf("plaquette", 10, "comprimé", "Stock en plaquettes"),
                DAY.atTime(9, 0));
        Dispense fill = fill("18", true, true);
        fill.setCreatedAt(DAY.atTime(10, 0));

        PharmacyReconciliationDTO day = service.daily(pharmacy.getId(), DAY);

        assertThat(day.getStock()).singleElement().satisfies(line -> {
            assertThat(line.getReceived()).as("received, in the unit the line reports").isEqualByComparingTo("1000");
            assertThat(line.getAdjusted()).as("a conversion adjusts nothing").isEqualByComparingTo("0");
            assertThat(line.getDispensedMoved()).isEqualByComparingTo("18");
            assertThat(line.getDispensedRecorded()).isEqualByComparingTo("18");
            assertThat(line.getConvertedFromUnit()).isEqualTo("plaquette");
            assertThat(line.getConvertedPerPack()).isEqualTo(10);
            assertThat(line.isDifference()).isFalse();
        });
    }

    @Test
    @DisplayName("QA R97-35: a fill made in packs before the conversion still matches its movement, both restated")
    void aFillMadeBeforeTheConversionIsRestatedWithItsMovement() {
        Dispense early = fill("2", true, true);
        early.setCreatedAt(DAY.atTime(8, 30));
        movements.get(movements.size() - 1).setCreatedAt(DAY.atTime(8, 30));
        movement(StockTransactionType.CONVERSION, "882",
                PackConversionMovement.reasonOf("plaquette", 10, "comprimé", "Stock en plaquettes"), DAY.atTime(9, 0));

        PharmacyReconciliationDTO day = service.daily(pharmacy.getId(), DAY);

        assertThat(day.getDifferences()).isEmpty();
        assertThat(day.getStock()).singleElement().satisfies(line -> {
            assertThat(line.getDispensedMoved()).isEqualByComparingTo("20");
            assertThat(line.getDispensedRecorded()).isEqualByComparingTo("20");
            assertThat(line.getAdjusted()).isEqualByComparingTo("0");
        });
    }

    @Test
    void conversionAfterDepletionDoesNotRelabelThePreviousDay() {
        movement(StockTransactionType.RECEIPT, "2", "Receipt", DAY.atTime(8, 0)).setUnitSnapshot("box");
        fill("2", true, true);
        movements.getLast().setUnitSnapshot("box");
        paracetamol.setQuantityOnHand(BigDecimal.ZERO);
        paracetamol.setUnit("tablet");
        assertThat(service.daily(pharmacy.getId(), DAY).getStock()).singleElement().satisfies(line -> {
            assertThat(line.getUnit()).isEqualTo("box");
            assertThat(line.getReceived()).isEqualByComparingTo("2");
            assertThat(line.getDispensedMoved()).isEqualByComparingTo("2");
        });
    }

    @Test
    void historicalReceiptKeepsItsOriginalUnit() {
        movement(StockTransactionType.RECEIPT, "30", "Receipt", DAY.atTime(8, 0));
        movement(StockTransactionType.CONVERSION, "690",
            PackConversionMovement.reasonOf("box", 24, "tablet", "Conversion"), DAY.plusDays(1).atTime(9, 0));
        StockTransaction later = movements.removeLast();
        when(stockTransactionRepository.findLaterConversions(eq(pharmacy.getId()), any())).thenReturn(List.of(later));
        assertThat(service.daily(pharmacy.getId(), DAY).getStock()).singleElement().satisfies(line -> {
            assertThat(line.getUnit()).isEqualTo("box");
            assertThat(line.getReceived()).isEqualByComparingTo("30");
        });
    }

    @Test
    void aFillBeforeTwoConversionsUsesBothFactors() {
        Dispense early = fill("2", true, true);
        early.setCreatedAt(DAY.atTime(8, 30));
        movements.get(movements.size() - 1).setCreatedAt(DAY.atTime(8, 30));
        movement(StockTransactionType.CONVERSION, "882",
                PackConversionMovement.reasonOf("plaquette", 10, "comprimé", "Stock en plaquettes"), DAY.atTime(9, 0));

        movement(StockTransactionType.CONVERSION, "980",
                PackConversionMovement.reasonOf("comprimé", 2, "demi", "Conversion"), DAY.atTime(10, 0));
        PharmacyReconciliationDTO day = service.daily(pharmacy.getId(), DAY);

        assertThat(day.getDifferences()).isEmpty();
        assertThat(day.getStock()).singleElement().satisfies(line -> {
            assertThat(line.getDispensedMoved()).isEqualByComparingTo("40");
            assertThat(line.getDispensedRecorded()).isEqualByComparingTo("40");
            assertThat(line.getAdjusted()).isEqualByComparingTo("0");
        });
    }

    @Test
    @DisplayName("QA R97-35: an adjustment somebody typed stays an adjustment")
    void aTypedAdjustmentStaysAnAdjustment() {
        movement(StockTransactionType.ADJUSTMENT, "900", "COUNT_CORRECTION", DAY.atTime(9, 0));

        assertThat(service.daily(pharmacy.getId(), DAY).getStock()).singleElement()
                .satisfies(line -> assertThat(line.getAdjusted()).isEqualByComparingTo("900"));
    }

    private void refund(String amount, String quantity) {
        PharmacyRefund r = PharmacyRefund.builder().amount(new BigDecimal(amount))
                .status(PharmacyRefundStatus.PAID).paidAt(DAY.atTime(16, 0)).build();
        refunds.add(r);
        movements.add(StockTransaction.builder().inventoryItem(paracetamol).stockLot(lot)
                .transactionType(StockTransactionType.RETURN).quantity(new BigDecimal(quantity)).build());
    }

    @Test
    @DisplayName("PR 13: 3 dispenses, 2 counter sales and 1 refund reconcile with no difference")
    void aReconciledDay() {
        fill("10", true, true);
        fill("20", true, true);
        fill("4", true, true);
        sale("10", PharmacyPaymentMethod.CASH);
        sale("2", PharmacyPaymentMethod.MOBILE_MONEY);
        refund("500", "2");

        PharmacyReconciliationDTO day = service.daily(pharmacy.getId(), DAY);

        assertThat(day.getDifferences()).isEmpty();
        assertThat(day.getMoney().getSalesTotal()).isEqualByComparingTo("3000");
        assertThat(day.getMoney().getSalesByMethod()).containsKeys("CASH", "MOBILE_MONEY");
        assertThat(day.getMoney().getDispensePaymentsTotal()).isEqualByComparingTo("8500");
        assertThat(day.getMoney().getRefundsPaid()).isEqualByComparingTo("500");
        assertThat(day.getMoney().getNetCollected()).isEqualByComparingTo("11000");
        assertThat(day.getStock()).singleElement().satisfies(line -> {
            assertThat(line.getSoldMoved()).isEqualByComparingTo("12");
            assertThat(line.getDispensedMoved()).isEqualByComparingTo("34");
            assertThat(line.getReturned()).isEqualByComparingTo("2");
            assertThat(line.isDifference()).isFalse();
        });
    }

    @Test
    @DisplayName("PR 13: a dispense whose stock movement is missing is listed as a difference")
    void aMissingDispenseMovementIsListed() {
        fill("10", true, true);
        fill("20", true, false);

        PharmacyReconciliationDTO day = service.daily(pharmacy.getId(), DAY);

        assertThat(day.getDifferences()).singleElement().satisfies(d -> {
            assertThat(d.getType()).isEqualTo("DISPENSE_STOCK_MISMATCH");
            assertThat(d.getExpected()).isEqualByComparingTo("30");
            assertThat(d.getActual()).isEqualByComparingTo("10");
            assertThat(d.getLotNumber()).isEqualTo("LOT-A-R65-1");
        });
    }

    @Test
    @DisplayName("QA D2670: a counter sale that moved no stock (as before the fix) is listed")
    void aSaleWithoutMovementIsListed() {
        sale("10", PharmacyPaymentMethod.CASH);
        movements.clear();

        assertThat(service.daily(pharmacy.getId(), DAY).getDifferences())
                .extracting(PharmacyReconciliationDTO.Difference::getType).containsExactly("SALE_STOCK_MISMATCH");
    }

    @Test
    @DisplayName("QA D2671: a sale line priced away from the list (1 F CFA for 250) is listed with the shortfall")
    void aSaleOffTheListIsListed() {
        sale("10", PharmacyPaymentMethod.CASH);
        sales.get(0).getLines().get(0).setUnitPrice(BigDecimal.ONE);

        assertThat(service.daily(pharmacy.getId(), DAY).getDifferences()).singleElement().satisfies(d -> {
            assertThat(d.getType()).isEqualTo("PRICE_NOT_LIST");
            assertThat(d.getAmount()).isEqualByComparingTo("2490");
        });
    }

    @Test
    @DisplayName("QA R97-15: a fill released on the plan's share is no unpaid hand-over; the day reads the figure recorded at hand-over")
    void aFillReleasedOnThePlanShareIsNotUnpaid() {
        // 200 at 250 = 50 000 F: the plan's rule put 37 500 on the insurer, the patient paid her 12 500.
        Dispense insured = fill("200", false, true);
        when(paymentRepository.sumPostedForDispense(insured.getId())).thenReturn(new BigDecimal("12500"));
        insured.setInsurerShareAtHandOver(new BigDecimal("37500"));

        PharmacyReconciliationDTO day = service.daily(pharmacy.getId(), DAY);

        assertThat(day.getDifferences()).extracting(PharmacyReconciliationDTO.Difference::getType)
                .doesNotContain("UNPAID_HANDED_OVER");
        assertThat(day.getMoney().getUnpaidTotal()).isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("QA R97-15: the plan's share never covers the patient's: what she left unpaid is still a difference")
    void thePlanShareLeavesThePatientShareUnpaid() {
        Dispense insured = fill("200", false, true);
        insured.setInsurerShareAtHandOver(new BigDecimal("37500"));

        PharmacyReconciliationDTO day = service.daily(pharmacy.getId(), DAY);

        assertThat(day.getDifferences()).extracting(PharmacyReconciliationDTO.Difference::getType)
                .containsExactly("UNPAID_HANDED_OVER");
        assertThat(day.getMoney().getUnpaidTotal()).isEqualByComparingTo("12500");
    }

    @Test
    @DisplayName("QA R97-15: a claim the insurer refuses later does not rewrite the closed day: the figure recorded at "
            + "hand-over is read, not the plan again")
    void aLaterRefusalDoesNotChangeTheClosedDay() {
        Dispense insured = fill("200", false, true);
        when(paymentRepository.sumPostedForDispense(insured.getId())).thenReturn(new BigDecimal("12500"));
        insured.setInsurerShareAtHandOver(new BigDecimal("37500"));
        // The day as it closed: the draft made at hand-over is live.
        FillCoverShare live = mock(FillCoverShare.class);
        when(live.planReceivable(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any())).thenReturn(new BigDecimal("37500"));
        service.setFillCoverShare(live);
        PharmacyReconciliationDTO closed = service.daily(pharmacy.getId(), DAY);

        // Weeks later the insurer refuses the claim and nothing replaces it: read today, the plan's share is nil.
        when(claimRepository.existsByDispenseIdAndClaimStatus(insured.getId(),
                com.example.hms.enums.PharmacyClaimStatus.REJECTED)).thenReturn(true);
        when(claimRepository.existsByDispenseIdAndClaimStatusNot(insured.getId(),
                com.example.hms.enums.PharmacyClaimStatus.REJECTED)).thenReturn(false);
        when(live.planReceivable(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any())).thenReturn(BigDecimal.ZERO);
        PharmacyReconciliationDTO reread = service.daily(pharmacy.getId(), DAY);

        assertThat(reread.getMoney().getUnpaidTotal()).isEqualByComparingTo(closed.getMoney().getUnpaidTotal())
                .isEqualByComparingTo("0");
        assertThat(reread.getDifferences()).extracting(PharmacyReconciliationDTO.Difference::getType)
                .doesNotContain("UNPAID_HANDED_OVER");
    }

    @Test
    @DisplayName("QA D2675: an unpaid hand-over is a difference; one « à facturer » is listed apart, not a difference")
    void unpaidAndDeferredHandOvers() {
        fill("200", false, true);
        Dispense deferred = fill("2", false, true);
        deferred.setBillingDeferredReason("Hospitalisé, facture du séjour");

        PharmacyReconciliationDTO day = service.daily(pharmacy.getId(), DAY);

        assertThat(day.getDifferences()).extracting(PharmacyReconciliationDTO.Difference::getType)
                .containsExactly("UNPAID_HANDED_OVER");
        assertThat(day.getMoney().getUnpaidTotal()).isEqualByComparingTo("50000");
        assertThat(day.getMoney().getDeferredTotal()).isEqualByComparingTo("500");
        assertThat(day.getDeferred()).singleElement().extracting(PharmacyReconciliationDTO.DeferredFill::getReason)
                .isEqualTo("Hospitalisé, facture du séjour");
    }

    @Test
    @DisplayName("review of #1244: a claim the pharmacy sent alone covers nothing; the fill stays listed with what it owes")
    void aClaimThePharmacySentAloneIsNotCover() {
        Dispense unvouched = fill("4", false, true);
        aClaimSentBy(unvouched, "1000", false);
        com.example.hms.model.User dispenser = new com.example.hms.model.User();
        dispenser.setId(UUID.randomUUID());
        unvouched.setDispensedByUser(dispenser);
        UUID overrideId = UUID.randomUUID();
        unvouched.setBillingDeferralId(overrideId);
        unvouched.setBillingDeferredReason("Crise, caisse fermée");
        com.example.hms.model.Patient patient = new com.example.hms.model.Patient();
        patient.setId(UUID.randomUUID());
        patient.setFirstName("Awa");
        patient.setLastName("Traoré");
        unvouched.setPatient(patient);
        DispenseBillingDeferralService deferrals = mock(DispenseBillingDeferralService.class);
        UUID stayId = UUID.randomUUID();
        when(deferrals.byIds(eq(hospitalId), org.mockito.ArgumentMatchers.anyCollection())).thenReturn(java.util.Map.of(
                overrideId, com.example.hms.payload.dto.pharmacy.DispenseBillingDeferralDTO.builder()
                        .id(overrideId).kind("URGENCY_OVERRIDE").admissionId(stayId).build()));
        service.setBillingDeferrals(deferrals);

        PharmacyReconciliationDTO day = service.daily(pharmacy.getId(), DAY);

        assertThat(day.getDeferred()).singleElement().satisfies(f -> {
            assertThat(f.getDue()).as("the claim covers nothing").isEqualByComparingTo("1000");
            assertThat(f.getKind()).isEqualTo("URGENCY_OVERRIDE");
            assertThat(f.getPatientName()).isEqualTo("Awa Traoré");
            assertThat(f.getAdmissionId()).isEqualTo(stayId);
        });
        String csv = new String(service.exportCsv(pharmacy.getId(), DAY), StandardCharsets.UTF_8);
        assertThat(csv).contains("patient", "dossier", "sejour", "Awa Traoré", stayId.toString());
    }

    @Test
    @DisplayName("review round 2: a closed day stays covered when the pharmacist later records the payment, or the clerk leaves")
    void aClosedDayDoesNotMove() {
        Dispense covered = fill("4", false, true);
        com.example.hms.model.User dispenser = new com.example.hms.model.User();
        dispenser.setId(UUID.randomUUID());
        covered.setDispensedByUser(dispenser);
        UUID clerk = UUID.randomUUID();
        com.example.hms.model.pharmacy.PharmacyClaim claim = com.example.hms.model.pharmacy.PharmacyClaim.builder()
                .claimStatus(com.example.hms.enums.PharmacyClaimStatus.ACCEPTED).amount(new BigDecimal("1000"))
                .vouchedBy(clerk).hospital(pharmacy.getHospital()).build();
        when(claimRepository.findByDispenseIdAndClaimStatusIn(eq(covered.getId()), any())).thenReturn(List.of(claim));
        assertThat(service.daily(pharmacy.getId(), DAY).getDifferences()).isEmpty();

        // (A) The pharmacist who handed the fill over records the insurer's payment days later.
        claim.setClaimStatus(com.example.hms.enums.PharmacyClaimStatus.PAID);
        ClaimVouching.recordVoucher(claim, dispenser.getId(), roleValidator, java.time.LocalDateTime.now(clock));
        // (B) The clerk's assignment ended: they hold no role at the hospital today.
        org.mockito.Mockito.lenient().when(roleValidator.vouchesForClaimCover(clerk, hospitalId)).thenReturn(false);

        PharmacyReconciliationDTO day = service.daily(pharmacy.getId(), DAY);
        assertThat(day.getDifferences()).as("an insurer-paid fill is not an unpaid hand-over").isEmpty();
        assertThat(day.getDeferred()).isEmpty();
        assertThat(claim.getVouchedBy()).isEqualTo(clerk);
        verify(roleValidator, never()).vouchesForClaimCover(clerk, hospitalId);
    }

    @Test
    @DisplayName("policy rule 6: every « à facturer » fill names the deferral behind it; one marked before the rule is UNAPPROVED")
    void deferredFillsNameTheirDeferral() {
        Dispense legacy = fill("2", false, true);
        legacy.setBillingDeferredReason("Hospitalisé, facture du séjour");
        Dispense override = fill("4", false, true);
        UUID overrideId = UUID.randomUUID();
        override.setBillingDeferralId(overrideId);
        override.setBillingDeferredReason("Crise, caisse fermée");
        Dispense inpatient = fill("6", false, true);
        UUID stayId = UUID.randomUUID();
        inpatient.setBillingDeferralId(stayId);
        DispenseBillingDeferralService deferrals = mock(DispenseBillingDeferralService.class);
        when(deferrals.byIds(org.mockito.ArgumentMatchers.eq(hospitalId), org.mockito.ArgumentMatchers.anyCollection()))
                .thenReturn(java.util.Map.of(
                        overrideId, com.example.hms.payload.dto.pharmacy.DispenseBillingDeferralDTO.builder()
                                .id(overrideId).kind("URGENCY_OVERRIDE").requestedByName("Awa Pharmacienne")
                                .executedByName("Awa Pharmacienne").build(),
                        stayId, com.example.hms.payload.dto.pharmacy.DispenseBillingDeferralDTO.builder()
                                .id(stayId).kind("ADMISSION_ACCOUNT").executedByName("Awa Pharmacienne").build()));
        service.setBillingDeferrals(deferrals);

        PharmacyReconciliationDTO day = service.daily(pharmacy.getId(), DAY);

        assertThat(day.getDifferences()).as("a deferred fill is listed apart, never a difference").isEmpty();
        assertThat(day.getDeferred()).extracting(PharmacyReconciliationDTO.DeferredFill::getKind)
                .containsExactlyInAnyOrder("UNAPPROVED", "URGENCY_OVERRIDE", "ADMISSION_ACCOUNT");
        assertThat(day.getDeferred()).filteredOn(f -> "URGENCY_OVERRIDE".equals(f.getKind())).singleElement()
                .satisfies(f -> {
                    assertThat(f.getReviewed()).as("not reviewed yet").isFalse();
                    assertThat(f.getRequestedByName()).isEqualTo("Awa Pharmacienne");
                    assertThat(f.getApprovedByName()).isNull();
                });
        assertThat(day.getMoney().getDeferredTotal()).isEqualByComparingTo("3000");
        assertThat(day.getMoney().getUrgencyOverrideTotal()).isEqualByComparingTo("1000");
        assertThat(day.getMoney().getAdmissionAccountTotal()).isEqualByComparingTo("1500");

        String csv = new String(service.exportCsv(pharmacy.getId(), DAY), StandardCharsets.UTF_8);
        assertThat(csv).contains("a_facturer_urgence", "a_facturer_compte_hospitalisation", "URGENCY_OVERRIDE",
                "ADMISSION_ACCOUNT", "UNAPPROVED", "Awa Pharmacienne", "demande_par", "approuve_par");
    }

    @Test
    @DisplayName("PR 13: controlled balances equal the register; a lot that drifted is a difference")
    void controlledBalances() {
        PharmacyReconciliationDTO day = service.daily(pharmacy.getId(), DAY);
        assertThat(day.getControlled()).singleElement().satisfies(c -> {
            assertThat(c.getRegisterBalance()).isEqualByComparingTo("18");
            assertThat(c.isMatches()).isTrue();
        });

        morphineLot.setRemainingQuantity(new BigDecimal("17"));
        assertThat(service.daily(pharmacy.getId(), DAY).getDifferences())
                .extracting(PharmacyReconciliationDTO.Difference::getType).containsExactly("CONTROLLED_BALANCE");
    }

    @Test
    @DisplayName("a reader without the role is refused; another hospital's pharmacy answers as missing")
    void scope() {
        when(roleValidator.canReadPharmacyReconciliation(userId, hospitalId)).thenReturn(false);
        UUID pharmacyId = pharmacy.getId();
        assertThatThrownBy(() -> service.daily(pharmacyId, DAY))
                .isInstanceOf(ClientSafeAccessDeniedException.class);

        when(roleValidator.canReadPharmacyReconciliation(userId, hospitalId)).thenReturn(true);
        UUID foreign = UUID.randomUUID();
        when(pharmacyRepository.findByIdAndHospital_Id(foreign, hospitalId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.daily(foreign, DAY)).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    @DisplayName("the export neutralises a formula in a cell (CSV injection)")
    void exportNeutralisesFormulas() {
        sale("1", PharmacyPaymentMethod.CASH);
        paracetamol.getMedicationCatalogItem().setNameFr("=HYPERLINK(\"x\")");

        String csv = new String(service.exportCsv(pharmacy.getId(), DAY), StandardCharsets.UTF_8);

        assertThat(csv).doesNotContain(";\"=HYPERLINK").contains("ventes_comptoir");
    }

    @Test
    @DisplayName("the day defaults to today on the server clock")
    void defaultDay() {
        assertThat(service.daily(pharmacy.getId(), null).getDate()).isEqualTo(LocalDate.now(clock));
        assertThat(service.daily(pharmacy.getId(), null).getGeneratedAt()).isEqualTo(LocalDateTime.now(clock));
    }

    @Test
    @DisplayName("the picker lists the acting hospital's pharmacies, for a reader only")
    void pharmaciesForTheReader() {
        when(pharmacyRepository.findByHospitalIdAndActiveTrueOrderByNameAsc(hospitalId)).thenReturn(List.of(pharmacy));

        assertThat(service.pharmacies()).singleElement().satisfies(p -> {
            assertThat(p.getPharmacyId()).isEqualTo(pharmacy.getId());
            assertThat(p.getPharmacyName()).isEqualTo("Pharmacie centrale");
        });
        assertThat(service.dayOf(DAY)).isEqualTo(DAY);
    }

    @Test
    @DisplayName("a sale line with no lot is counted on its item; the export lists money, stock and differences")
    void unlottedSaleAndFullExport() {
        sale("3", PharmacyPaymentMethod.CASH);
        sales.get(0).getLines().get(0).setStockLot(null);
        movements.clear();
        fill("2", true, false);
        refund("250", "1");

        PharmacyReconciliationDTO day = service.daily(pharmacy.getId(), DAY);
        assertThat(day.getStock()).extracting(PharmacyReconciliationDTO.StockLine::getLotNumber)
                .contains((String) null, "LOT-A-R65-1");
        assertThat(day.getDifferences()).extracting(PharmacyReconciliationDTO.Difference::getType)
                .contains("SALE_STOCK_MISMATCH", "DISPENSE_STOCK_MISMATCH");

        String csv = new String(service.exportCsv(pharmacy.getId(), DAY), StandardCharsets.UTF_8);
        assertThat(csv).startsWith("﻿").contains("ventes_CASH", "paiements_CASH", "remboursements",
                "SALE_STOCK_MISMATCH", "LOT-A-R65-1", "oui");
    }

    @Test
    @DisplayName("a controlled item kept without lots compares the register with its stock on hand")
    void controlledWithoutLots() {
        when(stockLotRepository.existsByInventoryItemId(morphine.getId())).thenReturn(false);
        morphine.setQuantityOnHand(new BigDecimal("18"));

        assertThat(service.daily(pharmacy.getId(), DAY).getControlled()).singleElement()
                .satisfies(c -> assertThat(c.isMatches()).isTrue());
    }

    @Test
    @DisplayName("a fill with no price, or fully covered by its claim, owes nothing at hand-over")
    void unpricedOrCoveredFillsOweNothing() {
        Dispense covered = fill("4", false, true);
        aClaimSentBy(covered, "1000", true);
        Dispense unpriced = fill("1", false, true);
        unpriced.setMedicationCatalogItem(null);

        PharmacyReconciliationDTO day = service.daily(pharmacy.getId(), DAY);

        assertThat(day.getDifferences()).isEmpty();
        assertThat(day.getMoney().getDispenseCharges()).isEqualByComparingTo("1000");
    }

    // ───────────────────────── review of #1239 ─────────────────────────

    @Test
    @DisplayName("review of #1239: a DRAFT claim covers nothing; the fill handed over on it is an unpaid hand-over")
    void aDraftClaimIsNotCoverage() {
        Dispense fill = fill("4", false, true);
        // The claim exists (it bounds what may be claimed) but was never sent to the payer.
        when(claimRepository.sumLiveForDispense(fill.getId())).thenReturn(new BigDecimal("1000"));

        PharmacyReconciliationDTO day = service.daily(pharmacy.getId(), DAY);

        assertThat(day.getDifferences()).singleElement().satisfies(d -> {
            assertThat(d.getType()).isEqualTo("UNPAID_HANDED_OVER");
            assertThat(d.getAmount()).isEqualByComparingTo("1000");
        });
    }

    private void priceChanged(String oldPrice, String newPrice, LocalDateTime at) {
        com.example.hms.model.pharmacy.PharmacyPriceChange change =
                com.example.hms.model.pharmacy.PharmacyPriceChange.builder().inventoryItemId(paracetamol.getId())
                        .oldPrice(new BigDecimal(oldPrice)).newPrice(new BigDecimal(newPrice)).changedAt(at)
                        .reason("Nouveau tarif fournisseur").build();
        paracetamol.setUnitPrice(new BigDecimal(newPrice));
        when(priceChangeRepository
                .findFirstByInventoryItemIdAndChangedAtLessThanEqualOrderByChangedAtDescCreatedAtDesc(
                        eq(paracetamol.getId()), any()))
                .thenAnswer(inv -> ((LocalDateTime) inv.getArgument(1)).isBefore(at)
                        ? Optional.empty() : Optional.of(change));
        when(priceChangeRepository
                .findFirstByInventoryItemIdAndChangedAtGreaterThanOrderByChangedAtAscCreatedAtAsc(
                        eq(paracetamol.getId()), any()))
                .thenAnswer(inv -> ((LocalDateTime) inv.getArgument(1)).isBefore(at)
                        ? Optional.of(change) : Optional.empty());
    }

    @Test
    @DisplayName("review of #1239: a sale is compared with the price in force when it was made, not with today's")
    void aSaleIsComparedWithThePriceOfItsDay() {
        // Sold at 9:00 at the 250 of that morning; the price went to 300 at noon.
        sale("10", PharmacyPaymentMethod.CASH);
        priceChanged("250", "300", DAY.atTime(12, 0));

        assertThat(service.daily(pharmacy.getId(), DAY).getDifferences())
                .as("250 was the list price at 9:00").isEmpty();

        // A sale made AFTER the change and still at 250 is 50 a unit under the list.
        sales.get(0).setSaleDate(DAY.atTime(13, 0));
        assertThat(service.daily(pharmacy.getId(), DAY).getDifferences()).singleElement().satisfies(d -> {
            assertThat(d.getType()).isEqualTo("PRICE_NOT_LIST");
            assertThat(d.getExpected()).isEqualByComparingTo("300");
            assertThat(d.getAmount()).isEqualByComparingTo("500");
        });
    }

    private void ledger(LocalDateTime before, StockTransactionType type, String quantity) {
        List<Object[]> rows = new ArrayList<>();
        rows.add(new Object[] {lot.getId(), type, new BigDecimal(quantity)});
        when(stockTransactionRepository.sumByLotAndTypeBefore(pharmacy.getId(), before)).thenReturn(rows);
    }

    @Test
    @DisplayName("review of #1239: every lot's opening + movements is its closing; a lot that drifted is listed")
    void everyLotBalances() {
        when(stockLotRepository.findAllWithItemByPharmacyId(pharmacy.getId())).thenReturn(List.of(lot));
        // 100 received before the day; 12 sold during it (the ledger at closing: +100 -12).
        ledger(DAY.atStartOfDay(), StockTransactionType.RECEIPT, "100");
        List<Object[]> closing = new ArrayList<>();
        closing.add(new Object[] {lot.getId(), StockTransactionType.RECEIPT, new BigDecimal("100")});
        closing.add(new Object[] {lot.getId(), StockTransactionType.SALE, new BigDecimal("12")});
        when(stockTransactionRepository.sumByLotAndTypeBefore(pharmacy.getId(), DAY.plusDays(1).atStartOfDay()))
                .thenReturn(closing);
        lot.setRemainingQuantity(new BigDecimal("88"));

        PharmacyReconciliationDTO day = service.daily(pharmacy.getId(), DAY);
        assertThat(day.getDifferences()).isEmpty();
        assertThat(day.getLotBalances()).singleElement().satisfies(l -> {
            assertThat(l.getOpening()).isEqualByComparingTo("100");
            assertThat(l.getMovements()).isEqualByComparingTo("-12");
            assertThat(l.getClosing()).isEqualByComparingTo("88");
            assertThat(l.isMatches()).isTrue();
        });

        // 5 more left the lot since the day closed: its closing is what it holds now, less what moved since.
        List<Object[]> since = new ArrayList<>();
        since.add(new Object[] {lot.getId(), StockTransactionType.DISPENSE, new BigDecimal("5")});
        when(stockTransactionRepository.sumByLotAndTypeFrom(pharmacy.getId(), DAY.plusDays(1).atStartOfDay()))
                .thenReturn(since);
        lot.setRemainingQuantity(new BigDecimal("83"));
        assertThat(service.daily(pharmacy.getId(), DAY).getDifferences()).isEmpty();

        // The lot holds 8 fewer than its movements explain (a quantity changed with no movement).
        lot.setRemainingQuantity(new BigDecimal("75"));
        PharmacyReconciliationDTO drifted = service.daily(pharmacy.getId(), DAY);
        assertThat(drifted.getDifferences()).singleElement().satisfies(d -> {
            assertThat(d.getType()).isEqualTo("LOT_BALANCE_MISMATCH");
            assertThat(d.getLotNumber()).isEqualTo("LOT-A-R65-1");
            assertThat(d.getExpected()).isEqualByComparingTo("88");
            assertThat(d.getActual()).isEqualByComparingTo("80");
        });
        assertThat(new String(service.exportCsv(pharmacy.getId(), DAY), StandardCharsets.UTF_8))
                .contains("solde_lot", "LOT_BALANCE_MISMATCH");
    }

    private StockTransaction patientReturn(UUID referenceId, String quantity) {
        StockTransaction ret = StockTransaction.builder().inventoryItem(paracetamol).stockLot(lot)
                .transactionType(StockTransactionType.RETURN).quantity(new BigDecimal(quantity))
                .referenceId(referenceId).build();
        ret.setId(UUID.randomUUID());
        movements.add(ret);
        return ret;
    }

    @Test
    @DisplayName("review of #1239: a patient return of a paid sale with no refund asked is listed with what it owes")
    void aReturnNobodyRefundedIsListed() {
        sale("10", PharmacyPaymentMethod.CASH);
        PharmacySale sold = sales.get(0);
        when(saleRepository.findByIdAndPharmacy_Id(sold.getId(), pharmacy.getId())).thenReturn(Optional.of(sold));
        StockTransaction ret = patientReturn(sold.getId(), "4");

        assertThat(service.daily(pharmacy.getId(), DAY).getDifferences()).singleElement().satisfies(d -> {
            assertThat(d.getType()).isEqualTo("RETURN_NOT_REFUNDED");
            assertThat(d.getReferenceId()).isEqualTo(ret.getId());
            assertThat(d.getAmount()).as("4 returned at the 250 paid").isEqualByComparingTo("1000");
        });

        // Once a refund is asked (or decided) for that return, it is no longer a forgotten return.
        when(refundRepository.findRefundedReturnIds(anyCollection(), anyCollection())).thenReturn(List.of(ret.getId()));
        assertThat(service.daily(pharmacy.getId(), DAY).getDifferences()).isEmpty();
    }

    @Test
    @DisplayName("review of #1239: a return of a paid fill is listed; the stock a cancelled fill puts back is not")
    void aReturnOfAFill() {
        Dispense paid = fill("10", true, true);
        when(dispenseRepository.findByIdAndPharmacy_Id(paid.getId(), pharmacy.getId())).thenReturn(Optional.of(paid));
        patientReturn(paid.getId(), "2");

        assertThat(service.daily(pharmacy.getId(), DAY).getDifferences()).singleElement().satisfies(d -> {
            assertThat(d.getType()).isEqualTo("RETURN_NOT_REFUNDED");
            assertThat(d.getAmount()).as("2 500 paid / 10 x 2").isEqualByComparingTo("500");
        });

        paid.setStatus(DispenseStatus.CANCELLED);
        assertThat(service.daily(pharmacy.getId(), DAY).getDifferences())
                .extracting(PharmacyReconciliationDTO.Difference::getType).doesNotContain("RETURN_NOT_REFUNDED");
    }

    /** QA D5041: the returns of a fill and its net sale, read for real over the mocked rows. */
    private void withInsuredReturns() {
        service.setInsuredFillReturns(new InsuredFillReturns(dispenseRepository, stockTransactionRepository,
                claimRepository, mock(com.example.hms.repository.pharmacy.PharmacyClaimAdjustmentRepository.class),
                paymentRepository, refundRepository, inventoryItemRepository, mock(PharmacyServiceSupport.class)));
    }

    @Test
    @DisplayName("QA D5041: a claim left whole after a return is listed; one adjusted by the return is not")
    void aClaimLeftWholeAfterAReturnIsListed() {
        withInsuredReturns();
        // 12 at 250 = 3 000 F: the plan pays 2 250, the patient paid 750, then 4 came back and 250 F was refunded.
        Dispense insured = fill("12", false, true);
        when(paymentRepository.sumPostedForDispense(insured.getId())).thenReturn(new BigDecimal("750"));
        when(dispenseRepository.findByIdAndPharmacy_Id(insured.getId(), pharmacy.getId()))
                .thenReturn(Optional.of(insured));
        com.example.hms.model.pharmacy.PharmacyClaim claim = com.example.hms.model.pharmacy.PharmacyClaim.builder()
                .claimStatus(com.example.hms.enums.PharmacyClaimStatus.ACCEPTED).amount(new BigDecimal("2250"))
                .vouchedBy(UUID.randomUUID()).build();
        when(claimRepository.findByDispenseIdAndClaimStatusIn(eq(insured.getId()), any())).thenReturn(List.of(claim));
        when(claimRepository.findByDispenseIdAndClaimStatusNot(insured.getId(),
                com.example.hms.enums.PharmacyClaimStatus.REJECTED)).thenReturn(List.of(claim));
        StockTransaction ret = patientReturn(insured.getId(), "4");
        when(stockTransactionRepository.findByReferenceIdAndTransactionTypeOrderByCreatedAtAscIdAsc(insured.getId(),
                StockTransactionType.RETURN)).thenReturn(List.of(ret));
        when(refundRepository.findRefundedReturnIds(anyCollection(), anyCollection())).thenReturn(List.of(ret.getId()));
        when(refundRepository.sumForDispense(eq(insured.getId()), anyCollection())).thenReturn(new BigDecimal("250"));

        assertThat(service.daily(pharmacy.getId(), DAY).getDifferences()).singleElement().satisfies(d -> {
            assertThat(d.getType()).isEqualTo("CLAIM_RETURN_MISMATCH");
            assertThat(d.getReferenceId()).isEqualTo(insured.getId());
            assertThat(d.getExpected()).as("2 250 less the insurer's part of 4 of 12").isEqualByComparingTo("1500");
            assertThat(d.getActual()).isEqualByComparingTo("2250");
            assertThat(d.getAmount()).isEqualByComparingTo("750");
        });

        claim.setReturnedAmount(new BigDecimal("750"));
        assertThat(service.daily(pharmacy.getId(), DAY).getDifferences()).as("500 kept + 1 500 claimed = 2 000 net")
                .isEmpty();

        // The patient's refund was refused: 750 kept + 1 500 claimed for a 2 000 F net sale.
        when(refundRepository.sumForDispense(eq(insured.getId()), anyCollection())).thenReturn(BigDecimal.ZERO);
        assertThat(service.daily(pharmacy.getId(), DAY).getDifferences()).singleElement().satisfies(d -> {
            assertThat(d.getType()).isEqualTo("RETURN_SPLIT_MISMATCH");
            assertThat(d.getExpected()).isEqualByComparingTo("2000");
            assertThat(d.getActual()).isEqualByComparingTo("2250");
        });
    }

    @Test
    @DisplayName("review of #1482: two returns before any refund, one refunded: the other is listed with what it adds, by the refund desk's rule")
    void twoReturnsOneRefundedTheOtherIsListedWithWhatItAdds() {
        withInsuredReturns();
        FillCoverShare share = new FillCoverShare(dispenseRepository,
                mock(com.example.hms.repository.pharmacy.DispenseBillingDeferralRepository.class), inventoryItemRepository,
                paymentRepository, claimRepository, mock(com.example.hms.service.billing.InvoiceCoverageService.class),
                java.time.Clock.systemDefaultZone());
        InsuredFillReturns returnsReader = new InsuredFillReturns(dispenseRepository, stockTransactionRepository,
                claimRepository, mock(com.example.hms.repository.pharmacy.PharmacyClaimAdjustmentRepository.class),
                paymentRepository, refundRepository, inventoryItemRepository, mock(PharmacyServiceSupport.class));
        share.setInsuredFillReturns(returnsReader);
        service.setInsuredFillReturns(returnsReader);
        service.setFillCoverShare(share);
        // 12 at 250 = 3 000 F: the plan pays 2 250, the patient paid 750; 4 came back, then 2, before any refund.
        Dispense insured = fill("12", false, true);
        when(paymentRepository.sumPostedForDispense(insured.getId())).thenReturn(new BigDecimal("750"));
        when(dispenseRepository.findByIdAndPharmacy_Id(insured.getId(), pharmacy.getId()))
                .thenReturn(Optional.of(insured));
        com.example.hms.model.pharmacy.PharmacyClaim claim = com.example.hms.model.pharmacy.PharmacyClaim.builder()
                .claimStatus(com.example.hms.enums.PharmacyClaimStatus.ACCEPTED).amount(new BigDecimal("2250"))
                .returnedAmount(new BigDecimal("1125")).vouchedBy(UUID.randomUUID()).build();
        when(claimRepository.findByDispenseIdAndClaimStatusIn(eq(insured.getId()), any())).thenReturn(List.of(claim));
        when(claimRepository.findByDispenseIdAndClaimStatusNot(insured.getId(),
                com.example.hms.enums.PharmacyClaimStatus.REJECTED)).thenReturn(List.of(claim));
        StockTransaction first = patientReturn(insured.getId(), "4");
        StockTransaction second = patientReturn(insured.getId(), "2");
        when(stockTransactionRepository.findByReferenceIdAndTransactionTypeOrderByCreatedAtAscIdAsc(insured.getId(),
                StockTransactionType.RETURN)).thenReturn(List.of(first, second));
        // The second return's refund was asked first (250 F would be the first return's whole-fill figure).
        when(refundRepository.findRefundedReturnIds(anyCollection(), anyCollection())).thenReturn(List.of(second.getId()));
        when(refundRepository.sumForDispense(eq(insured.getId()), anyCollection())).thenReturn(new BigDecimal("125"));

        assertThat(share.refundDueFor(insured, hospitalId, first)).isEqualByComparingTo("250");
        assertThat(share.refundDueFor(insured, hospitalId, second)).isEqualByComparingTo("125");
        assertThat(service.daily(pharmacy.getId(), DAY).getDifferences()).singleElement().satisfies(d -> {
            assertThat(d.getType()).isEqualTo("RETURN_NOT_REFUNDED");
            assertThat(d.getReferenceId()).isEqualTo(first.getId());
            assertThat(d.getAmount()).as("what the first return adds, not refused for the second's").isEqualByComparingTo("250");
        });
    }

    @Test
    @DisplayName("QA r117: a box handed over before its conversion and paid after it: 5 of 12 back are listed at 708 F, and the fill then reads 992")
    void aReturnOfAPackFillPaidAfterItsConversion() {
        withInsuredReturns();
        FillCoverShare share = new FillCoverShare(dispenseRepository,
                mock(com.example.hms.repository.pharmacy.DispenseBillingDeferralRepository.class), inventoryItemRepository,
                paymentRepository, claimRepository, mock(com.example.hms.service.billing.InvoiceCoverageService.class),
                java.time.Clock.systemDefaultZone());
        InsuredFillReturns returnsReader = new InsuredFillReturns(dispenseRepository, stockTransactionRepository,
                claimRepository, mock(com.example.hms.repository.pharmacy.PharmacyClaimAdjustmentRepository.class),
                paymentRepository, refundRepository, inventoryItemRepository, mock(PharmacyServiceSupport.class));
        share.setInsuredFillReturns(returnsReader);
        service.setInsuredFillReturns(returnsReader);
        service.setFillCoverShare(share);
        // The stock counts capsules at 141.67 F since the conversion of the day before: a box of 12 was 1 700 F.
        LocalDateTime converted = DAY.minusDays(1).atTime(12, 0);
        paracetamol.setUnit("gélule");
        paracetamol.setUnitPrice(new BigDecimal("141.67"));
        paracetamol.setUnitsPerPack(12);
        paracetamol.setPackSizeSetAt(converted);
        // 1 box handed over before the conversion, paid 1 700 F after it; the payment kept the capsule's price
        // as its line total.
        Dispense box = Dispense.builder().pharmacy(pharmacy).stockLot(lot)
                .medicationCatalogItem(paracetamol.getMedicationCatalogItem()).medicationName("Paracétamol")
                .quantityRequested(BigDecimal.ONE).quantityDispensed(BigDecimal.ONE).unit("boîte de 12")
                .status(DispenseStatus.COMPLETED).build();
        box.setId(UUID.randomUUID());
        box.setCreatedAt(converted.minusHours(3));
        PharmacyPayment kept = PharmacyPayment.builder().dispense(box).amount(new BigDecimal("1700"))
                .paymentMethod(PharmacyPaymentMethod.CASH).status(PharmacyPaymentStatus.POSTED)
                .chargedUnitPrice(new BigDecimal("141.67")).chargedLineTotal(new BigDecimal("142")).build();
        kept.setCreatedAt(converted.plusHours(2));
        when(paymentRepository.findFirstByDispense_IdOrderByCreatedAtAsc(box.getId())).thenReturn(Optional.of(kept));
        when(paymentRepository.sumPostedForDispense(box.getId())).thenReturn(new BigDecimal("1700"));
        when(dispenseRepository.findByIdAndPharmacy_Id(box.getId(), pharmacy.getId())).thenReturn(Optional.of(box));
        // 5 capsules come back on the day.
        StockTransaction ret = patientReturn(box.getId(), "5");
        ret.setCreatedAt(DAY.atTime(9, 0));
        when(stockTransactionRepository.findByReferenceIdAndTransactionTypeOrderByCreatedAtAscIdAsc(box.getId(),
                StockTransactionType.RETURN)).thenReturn(List.of(ret));
        when(refundRepository.sumForDispense(eq(box.getId()), anyCollection())).thenReturn(BigDecimal.ZERO);

        assertThat(service.daily(pharmacy.getId(), DAY).getDifferences()).singleElement().satisfies(d -> {
            assertThat(d.getType()).isEqualTo("RETURN_NOT_REFUNDED");
            assertThat(d.getReferenceId()).isEqualTo(ret.getId());
            assertThat(d.getExpected()).as("1 700 x 5/12 (it read 59: 142 x 5/12)").isEqualByComparingTo("708");
            assertThat(d.getAmount()).isEqualByComparingTo("708");
        });

        // The refund is asked for but not what is due (59 F, as the defect proposed): the fill is worth 992 and
        // the hospital holds 1 641 (it read « expected 83, found 1 641 »).
        when(refundRepository.findRefundedReturnIds(anyCollection(), anyCollection())).thenReturn(List.of(ret.getId()));
        when(refundRepository.sumForDispense(eq(box.getId()), anyCollection())).thenReturn(new BigDecimal("59"));
        assertThat(service.daily(pharmacy.getId(), DAY).getDifferences()).singleElement().satisfies(d -> {
            assertThat(d.getType()).isEqualTo("RETURN_SPLIT_MISMATCH");
            assertThat(d.getExpected()).as("the fill after the return").isEqualByComparingTo("992");
            assertThat(d.getActual()).isEqualByComparingTo("1641");
            assertThat(d.getAmount()).as("what is still owed back").isEqualByComparingTo("649");
        });

        // With the 708 asked for, nothing is left to list.
        when(refundRepository.sumForDispense(eq(box.getId()), anyCollection())).thenReturn(new BigDecimal("708"));
        assertThat(service.daily(pharmacy.getId(), DAY).getDifferences()).isEmpty();

        // All 12 back, nothing asked: the 1 700 paid are listed.
        ret.setQuantity(new BigDecimal("12"));
        when(refundRepository.findRefundedReturnIds(anyCollection(), anyCollection())).thenReturn(List.of());
        when(refundRepository.sumForDispense(eq(box.getId()), anyCollection())).thenReturn(BigDecimal.ZERO);
        assertThat(service.daily(pharmacy.getId(), DAY).getDifferences())
                .filteredOn(d -> "RETURN_NOT_REFUNDED".equals(d.getType())).singleElement()
                .satisfies(d -> assertThat(d.getAmount()).isEqualByComparingTo("1700"));
    }

    @Test
    @DisplayName("review of #1482: a PAID claim a return took something off is listed as owed back to the payer until settled")
    void aCreditOwedToThePayerIsListedUntilSettled() {
        Dispense insured = fill("12", true, false);
        com.example.hms.model.pharmacy.PharmacyClaim claim = com.example.hms.model.pharmacy.PharmacyClaim.builder()
                .dispense(insured).claimStatus(com.example.hms.enums.PharmacyClaimStatus.PAID)
                .amount(new BigDecimal("180")).returnedAmount(new BigDecimal("60")).build();
        claim.setId(UUID.randomUUID());
        when(claimRepository.findCreditDueForPharmacy(pharmacy.getId())).thenReturn(List.of(claim));

        assertThat(service.daily(pharmacy.getId(), DAY).getDifferences())
                .filteredOn(d -> "CLAIM_CREDIT_DUE".equals(d.getType())).singleElement().satisfies(d -> {
                    assertThat(d.getReferenceId()).isEqualTo(claim.getId());
                    assertThat(d.getExpected()).as("what the payer owes after the return").isEqualByComparingTo("120");
                    assertThat(d.getActual()).as("what it paid").isEqualByComparingTo("180");
                    assertThat(d.getAmount()).isEqualByComparingTo("60");
                });

        claim.setCreditClearedAmount(new BigDecimal("60"));
        assertThat(service.daily(pharmacy.getId(), DAY).getDifferences())
                .extracting(PharmacyReconciliationDTO.Difference::getType).doesNotContain("CLAIM_CREDIT_DUE");
    }

    @Test
    @DisplayName("review of #1239 (money back twice): refunds paid out above what is still counted as paid are listed")
    void aRefundAboveWhatIsStillPaidIsListed() {
        // 500 paid, 250 refunded and paid out, then the payment voided: 750 out for 500 in.
        Dispense fill = fill("2", false, true);
        fill.setStatus(DispenseStatus.CANCELLED);
        fills.clear();
        when(dispenseRepository.findByIdAndPharmacy_Id(fill.getId(), pharmacy.getId())).thenReturn(Optional.of(fill));
        when(refundRepository.findRefundedDispensesVoidedBetween(eq(hospitalId), eq(pharmacy.getId()), any(), any()))
                .thenReturn(List.of(fill.getId()));
        when(refundRepository.sumForDispense(eq(fill.getId()), anyCollection())).thenReturn(new BigDecimal("250"));
        movements.clear();

        assertThat(service.daily(pharmacy.getId(), DAY).getDifferences()).singleElement().satisfies(d -> {
            assertThat(d.getType()).isEqualTo("REFUND_EXCEEDS_PAID");
            assertThat(d.getReferenceId()).isEqualTo(fill.getId());
            assertThat(d.getExpected()).isEqualByComparingTo("0");
            assertThat(d.getActual()).isEqualByComparingTo("250");
            assertThat(d.getAmount()).isEqualByComparingTo("250");
        });

        // The same refund on a payment still counted is no difference.
        when(paymentRepository.sumPostedForDispense(fill.getId())).thenReturn(new BigDecimal("500"));
        assertThat(service.daily(pharmacy.getId(), DAY).getDifferences()).isEmpty();
    }

    @Test
    @DisplayName("review of #1239: a sale refunded above its total is listed on the day the refund is paid")
    void aSaleRefundedAboveItsTotalIsListed() {
        sale("2", PharmacyPaymentMethod.CASH);
        PharmacySale sold = sales.get(0);
        when(saleRepository.findByIdAndPharmacy_Id(sold.getId(), pharmacy.getId())).thenReturn(Optional.of(sold));
        refunds.add(PharmacyRefund.builder().saleId(sold.getId()).amount(new BigDecimal("600"))
                .status(PharmacyRefundStatus.PAID).paidAt(DAY.atTime(16, 0)).build());
        when(refundRepository.sumForSale(eq(sold.getId()), anyCollection())).thenReturn(new BigDecimal("600"));

        assertThat(service.daily(pharmacy.getId(), DAY).getDifferences()).singleElement().satisfies(d -> {
            assertThat(d.getType()).isEqualTo("REFUND_EXCEEDS_PAID");
            assertThat(d.getAmount()).as("600 out for 500 in").isEqualByComparingTo("100");
        });
    }
}

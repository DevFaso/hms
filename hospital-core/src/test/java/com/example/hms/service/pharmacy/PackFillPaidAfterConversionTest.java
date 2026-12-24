package com.example.hms.service.pharmacy;

import com.example.hms.enums.DispenseStatus;
import com.example.hms.enums.PharmacyClaimStatus;
import com.example.hms.enums.PharmacyPaymentMethod;
import com.example.hms.enums.PharmacyPaymentStatus;
import com.example.hms.enums.StockTransactionType;
import com.example.hms.model.Hospital;
import com.example.hms.model.medication.MedicationCatalogItem;
import com.example.hms.model.pharmacy.Dispense;
import com.example.hms.model.pharmacy.InventoryItem;
import com.example.hms.model.pharmacy.Pharmacy;
import com.example.hms.model.pharmacy.PharmacyClaim;
import com.example.hms.model.pharmacy.PharmacyPayment;
import com.example.hms.model.pharmacy.StockTransaction;
import com.example.hms.repository.pharmacy.DispenseBillingDeferralRepository;
import com.example.hms.repository.pharmacy.DispenseRepository;
import com.example.hms.repository.pharmacy.InventoryItemRepository;
import com.example.hms.repository.pharmacy.PharmacyClaimAdjustmentRepository;
import com.example.hms.repository.pharmacy.PharmacyClaimRepository;
import com.example.hms.repository.pharmacy.PharmacyPaymentRepository;
import com.example.hms.repository.pharmacy.PharmacyRefundRepository;
import com.example.hms.repository.pharmacy.StockTransactionRepository;
import com.example.hms.service.billing.InvoiceCoverageService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * QA r117 (re-test): a fill of 1 box of 12 capsules recorded BEFORE its item's stock was converted to capsules and
 * paid 1 700 F AFTER it kept, on its payment, the price of one capsule as its line total (142). Everything that
 * prices a return read that line: 5 capsules back gave 59 F instead of 708, the fill then came to 83 F instead of
 * 992, and all 12 back would have given 142 of the 1 700 paid.
 *
 * <p>The reads here are the real ones ({@link InsuredFillReturns}, {@link FillCoverShare}) on mocked repositories:
 * the refund desk ({@code PharmacyRefundService}), the fill's payment status ({@code DispenseServiceImpl#getDispense},
 * the checkout's top-up) and the reconciliation all take their figures from them. The mirror cases (paid before the
 * conversion, everything after it, never paid, a counter sale) keep their figures.
 */
@DisplayName("QA r117: the money of a return of a fill recorded in packs and paid after its conversion")
class PackFillPaidAfterConversionTest {

    private static final LocalDateTime CONVERTED = LocalDateTime.of(2026, 12, 23, 10, 0);

    private final PharmacyPaymentRepository payments = mock(PharmacyPaymentRepository.class);
    private final PharmacyClaimRepository claims = mock(PharmacyClaimRepository.class);
    private final DispenseRepository dispenses = mock(DispenseRepository.class);
    private final InventoryItemRepository inventory = mock(InventoryItemRepository.class);
    private final StockTransactionRepository movements = mock(StockTransactionRepository.class);
    private final PharmacyRefundRepository refunds = mock(PharmacyRefundRepository.class);

    private final UUID hospitalId = UUID.randomUUID();
    private InsuredFillReturns returns;
    private FillCoverShare share;
    private InventoryItem capsules;
    private Dispense fill;
    private PharmacyPayment payment;

    @BeforeEach
    void aBoxHandedOverBeforeTheConversionAndPaidAfterIt() {
        Hospital hospital = new Hospital();
        hospital.setId(hospitalId);
        Pharmacy pharmacy = new Pharmacy();
        pharmacy.setId(UUID.randomUUID());
        pharmacy.setHospital(hospital);
        MedicationCatalogItem amoxicillin = new MedicationCatalogItem();
        amoxicillin.setId(UUID.randomUUID());
        // The stock counts capsules at 141.67 F since the conversion: 1 box of 12 was 1 700 F.
        capsules = new InventoryItem();
        capsules.setId(UUID.randomUUID());
        capsules.setPharmacy(pharmacy);
        capsules.setMedicationCatalogItem(amoxicillin);
        capsules.setUnit("gélule");
        capsules.setUnitPrice(new BigDecimal("141.67"));
        capsules.setUnitsPerPack(12);
        capsules.setPackSizeSetAt(CONVERTED);
        when(inventory.findByPharmacyIdAndMedicationCatalogItemId(pharmacy.getId(), amoxicillin.getId()))
            .thenReturn(Optional.of(capsules));

        fill = new Dispense();
        fill.setId(UUID.randomUUID());
        fill.setPharmacy(pharmacy);
        fill.setMedicationCatalogItem(amoxicillin);
        fill.setQuantityDispensed(BigDecimal.ONE);
        fill.setUnit("boîte de 12");
        fill.setStatus(DispenseStatus.COMPLETED);
        fill.setCreatedAt(CONVERTED.minusDays(1));

        // Paid after the conversion, as the defect kept it: the capsule's price as unit price AND as line total.
        payment = PharmacyPayment.builder().dispense(fill).amount(new BigDecimal("1700"))
            .paymentMethod(PharmacyPaymentMethod.CASH).status(PharmacyPaymentStatus.POSTED)
            .chargedUnitPrice(new BigDecimal("141.67")).chargedLineTotal(new BigDecimal("142")).build();
        payment.setCreatedAt(CONVERTED.plusHours(1));
        when(payments.findFirstByDispense_IdOrderByCreatedAtAsc(fill.getId())).thenReturn(Optional.of(payment));
        when(payments.sumPostedForDispense(fill.getId())).thenReturn(new BigDecimal("1700"));

        returns = new InsuredFillReturns(dispenses, movements, claims, mock(PharmacyClaimAdjustmentRepository.class),
            payments, refunds, inventory, mock(PharmacyServiceSupport.class));
        share = new FillCoverShare(dispenses, mock(DispenseBillingDeferralRepository.class), inventory, payments,
            claims, mock(InvoiceCoverageService.class), Clock.systemDefaultZone());
        share.setInsuredFillReturns(returns);
    }

    /** {@code quantity} capsules of the fill come back, after the conversion. */
    private StockTransaction capsulesBack(String quantity) {
        StockTransaction ret = StockTransaction.builder().inventoryItem(capsules)
            .transactionType(StockTransactionType.RETURN).quantity(new BigDecimal(quantity))
            .referenceId(fill.getId()).build();
        ret.setId(UUID.randomUUID());
        ret.setCreatedAt(CONVERTED.plusHours(2));
        when(movements.findByReferenceIdAndTransactionTypeOrderByCreatedAtAscIdAsc(fill.getId(),
            StockTransactionType.RETURN)).thenReturn(List.of(ret));
        return ret;
    }

    @Test
    @DisplayName("the fill was sold 1 700 F, whatever line its payment kept")
    void theFillWasSoldForTwelveCapsules() {
        assertThat(returns.grossOf(fill)).hasValueSatisfying(gross -> assertThat(gross).isEqualByComparingTo("1700"));
        assertThat(returns.netCharge(fill)).as("nothing came back")
            .hasValueSatisfying(net -> assertThat(net).isEqualByComparingTo("1700"));
    }

    @Test
    @DisplayName("5 of 12 capsules back: 708 F to give back, and the fill comes to 992 F, all the patient's")
    void fiveOfTwelveBack() {
        StockTransaction ret = capsulesBack("5");

        assertThat(share.refundDueFor(fill, hospitalId, ret)).as("1 700 x 5/12").isEqualByComparingTo("708");
        assertThat(returns.netCharge(fill)).as("the charge the payment status shows")
            .hasValueSatisfying(net -> assertThat(net).isEqualByComparingTo("992"));
        assertThat(share.netCharge(fill)).hasValueSatisfying(net -> assertThat(net).isEqualByComparingTo("992"));
        assertThat(share.insurerShare(fill, hospitalId)).as("no insurer: the patient share is the 992")
            .isEqualByComparingTo("0");
        // What the patient holds above the fill's value once the 708 is given back: nothing.
        when(refunds.sumForDispense(org.mockito.ArgumentMatchers.eq(fill.getId()), org.mockito.ArgumentMatchers.any()))
            .thenReturn(new BigDecimal("708"));
        assertThat(returns.heldFrom(fill).subtract(returns.netCharge(fill).orElseThrow()))
            .as("held 992 for a fill of 992 (it read 1 641 held against 83)").isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("all 12 capsules back: the 1 700 F paid are given back, and the fill comes to nothing")
    void allTwelveBack() {
        StockTransaction ret = capsulesBack("12");

        assertThat(share.refundDueFor(fill, hospitalId, ret)).isEqualByComparingTo("1700");
        assertThat(returns.netCharge(fill)).hasValueSatisfying(net -> assertThat(net).isEqualByComparingTo("0"));
    }

    @Test
    @DisplayName("two returns, 5 then 7: each gives back what it adds, 708 then 992")
    void twoReturnsAddUpToWhatWasPaid() {
        StockTransaction first = capsulesBack("5");
        StockTransaction second = capsulesBack("7");
        second.setCreatedAt(CONVERTED.plusHours(3));
        when(movements.findByReferenceIdAndTransactionTypeOrderByCreatedAtAscIdAsc(fill.getId(),
            StockTransactionType.RETURN)).thenReturn(List.of(first, second));

        assertThat(share.refundDueFor(fill, hospitalId, first)).isEqualByComparingTo("708");
        assertThat(share.refundDueFor(fill, hospitalId, second)).isEqualByComparingTo("992");
    }

    @Test
    @DisplayName("insured (claim of 1 275, patient paid 425): 5 of 12 back give the patient 177 and take 531 off the claim")
    void anInsuredFill() {
        when(payments.sumPostedForDispense(fill.getId())).thenReturn(new BigDecimal("425"));
        payment.setAmount(new BigDecimal("425"));
        PharmacyClaim claim = PharmacyClaim.builder().claimStatus(PharmacyClaimStatus.ACCEPTED)
            .amount(new BigDecimal("1275")).build();
        when(claims.findByDispenseIdAndClaimStatusNot(fill.getId(), PharmacyClaimStatus.REJECTED))
            .thenReturn(List.of(claim));
        when(claims.existsByDispenseIdAndClaimStatusNot(fill.getId(), PharmacyClaimStatus.REJECTED)).thenReturn(true);
        StockTransaction ret = capsulesBack("5");

        assertThat(returns.netCharge(fill)).hasValueSatisfying(net -> assertThat(net).isEqualByComparingTo("992"));
        assertThat(returns.insurerReturnedOf(fill, new BigDecimal("1275")))
            .as("708 of the fill came back, 177 of them the patient's").isEqualByComparingTo("531");
        assertThat(share.refundDueFor(fill, hospitalId, ret)).as("425 x 5/12").isEqualByComparingTo("177");
        // The claim once adjusted for the return (1 275 - 531): the cover share is that, within the fill's 992.
        when(claims.sumLiveForDispense(fill.getId())).thenReturn(new BigDecimal("744"));
        assertThat(share.insurerShare(fill, hospitalId)).isEqualByComparingTo("744");
        assertThat(returns.netCharge(fill).orElseThrow().subtract(share.insurerShare(fill, hospitalId)))
            .as("the patient share after the return: 425 - 177").isEqualByComparingTo("248");
    }

    @Test
    @DisplayName("review of #1798: a box really paid 142 F (charged as one capsule) is read on the 142 kept: 5 back give 59, the fill 83")
    void aBoxChargedAsOneCapsuleKeepsItsFigures() {
        // Paid on code that charged one capsule for the box: 142 F taken, 142 F kept. Nothing above the line was paid.
        payment.setAmount(new BigDecimal("142"));
        payment.setInsurerShare(BigDecimal.ZERO);
        payment.setPreviouslyPaid(BigDecimal.ZERO);
        when(payments.sumPostedForDispense(fill.getId())).thenReturn(new BigDecimal("142"));
        StockTransaction ret = capsulesBack("5");

        assertThat(returns.grossOf(fill)).as("sold for what was charged")
            .hasValueSatisfying(gross -> assertThat(gross).isEqualByComparingTo("142"));
        assertThat(share.refundDueFor(fill, hospitalId, ret)).as("142 x 5/12 (it read 0: 992 owed against 142 held)")
            .isEqualByComparingTo("59");
        assertThat(returns.netCharge(fill)).hasValueSatisfying(net -> assertThat(net).isEqualByComparingTo("83"));

        // All 12 back: the 142 paid are given back, never more.
        ret.setQuantity(new BigDecimal("12"));
        assertThat(share.refundDueFor(fill, hospitalId, ret)).isEqualByComparingTo("142");
    }

    @Test
    @DisplayName("review of #1798: insured and charged as one capsule (insurer 107, patient 35): read on the 142 kept, 5 back give the patient 15")
    void anInsuredBoxChargedAsOneCapsuleKeepsItsFigures() {
        payment.setAmount(new BigDecimal("35"));
        payment.setInsurerShare(new BigDecimal("107"));
        payment.setPreviouslyPaid(BigDecimal.ZERO);
        when(payments.sumPostedForDispense(fill.getId())).thenReturn(new BigDecimal("35"));
        PharmacyClaim claim = PharmacyClaim.builder().claimStatus(PharmacyClaimStatus.ACCEPTED)
            .amount(new BigDecimal("107")).build();
        when(claims.findByDispenseIdAndClaimStatusNot(fill.getId(), PharmacyClaimStatus.REJECTED))
            .thenReturn(List.of(claim));
        when(claims.existsByDispenseIdAndClaimStatusNot(fill.getId(), PharmacyClaimStatus.REJECTED)).thenReturn(true);
        StockTransaction ret = capsulesBack("5");

        assertThat(returns.grossOf(fill)).hasValueSatisfying(gross -> assertThat(gross).isEqualByComparingTo("142"));
        assertThat(returns.netCharge(fill)).hasValueSatisfying(net -> assertThat(net).isEqualByComparingTo("83"));
        assertThat(share.refundDueFor(fill, hospitalId, ret)).as("35 x 5/12").isEqualByComparingTo("15");
    }

    @Test
    @DisplayName("review of #1798: a box paid 1 000 F of its 1 700 was charged the box: sold 1 700, 992 after 5 back, 8 F above it given back")
    void aBoxPartlyPaidWasChargedTheBox() {
        // 1 000 F cannot be the payment of a 142 F line: the box's price was charged, and 700 F were still owed.
        payment.setAmount(new BigDecimal("1000"));
        payment.setInsurerShare(BigDecimal.ZERO);
        payment.setPreviouslyPaid(BigDecimal.ZERO);
        when(payments.sumPostedForDispense(fill.getId())).thenReturn(new BigDecimal("1000"));
        StockTransaction ret = capsulesBack("5");

        assertThat(returns.grossOf(fill)).hasValueSatisfying(gross -> assertThat(gross).isEqualByComparingTo("1700"));
        assertThat(returns.netCharge(fill)).hasValueSatisfying(net -> assertThat(net).isEqualByComparingTo("992"));
        assertThat(share.refundDueFor(fill, hospitalId, ret))
            .as("the fill is worth 992 after the return and 1 000 are held").isEqualByComparingTo("8");
    }

    @Test
    @DisplayName("review of #1798: a top-up counts what was paid before it: 700 F after 1 000 is still the box's price")
    void aTopUpCountsWhatWasPaidBefore() {
        payment.setAmount(new BigDecimal("100"));
        payment.setInsurerShare(BigDecimal.ZERO);
        payment.setPreviouslyPaid(new BigDecimal("1600"));

        assertThat(PharmacyReceiptDetails.chargedOf(payment, inventory, false).lineTotal())
            .isEqualByComparingTo("1700");
    }

    @Test
    @DisplayName("the line kept right (as it is from now on) reads the same: 708 and 992")
    void aPaymentKeptRight() {
        payment.setChargedLineTotal(new BigDecimal("1700"));
        StockTransaction ret = capsulesBack("5");

        assertThat(share.refundDueFor(fill, hospitalId, ret)).isEqualByComparingTo("708");
        assertThat(returns.netCharge(fill)).hasValueSatisfying(net -> assertThat(net).isEqualByComparingTo("992"));
    }

    @Test
    @DisplayName("mirror: fill and payment both before the conversion, the return after: 708 and 992, as before")
    void paidBeforeTheConversion() {
        payment.setChargedUnitPrice(new BigDecimal("1700"));
        payment.setChargedLineTotal(new BigDecimal("1700"));
        payment.setCreatedAt(CONVERTED.minusHours(12));
        StockTransaction ret = capsulesBack("5");

        assertThat(returns.grossOf(fill)).hasValueSatisfying(gross -> assertThat(gross).isEqualByComparingTo("1700"));
        assertThat(share.refundDueFor(fill, hospitalId, ret)).isEqualByComparingTo("708");
        assertThat(returns.netCharge(fill)).hasValueSatisfying(net -> assertThat(net).isEqualByComparingTo("992"));
    }

    @Test
    @DisplayName("mirror: fill, payment and return all after the conversion: 12 capsules at 1 700, 5 back give 708")
    void everythingAfterTheConversion() {
        fill.setQuantityDispensed(new BigDecimal("12"));
        fill.setUnit("gélule");
        fill.setCreatedAt(CONVERTED.plusMinutes(30));
        payment.setChargedLineTotal(new BigDecimal("1700"));
        StockTransaction ret = capsulesBack("5");

        assertThat(returns.grossOf(fill)).hasValueSatisfying(gross -> assertThat(gross).isEqualByComparingTo("1700"));
        assertThat(share.refundDueFor(fill, hospitalId, ret)).isEqualByComparingTo("708");
        assertThat(returns.netCharge(fill)).hasValueSatisfying(net -> assertThat(net).isEqualByComparingTo("992"));
    }

    @Test
    @DisplayName("mirror: a fill never paid (deferred) is priced at today's price on its 12 capsules: 992 after 5 back")
    void neverPaid() {
        when(payments.findFirstByDispense_IdOrderByCreatedAtAsc(fill.getId())).thenReturn(Optional.empty());
        when(payments.sumPostedForDispense(fill.getId())).thenReturn(BigDecimal.ZERO);
        StockTransaction ret = capsulesBack("5");

        assertThat(returns.netCharge(fill)).hasValueSatisfying(net -> assertThat(net).isEqualByComparingTo("992"));
        assertThat(share.refundDueFor(fill, hospitalId, ret)).as("nothing was paid").isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("mirror: a counter sale gives back the returned quantity at its line's price, before or after the conversion")
    void aCounterSale() {
        StockTransaction ret = capsulesBack("5");

        assertThat(PharmacyRefundAmount.ofSaleLine(new BigDecimal("1700"), ret, CONVERTED.minusDays(1)))
            .as("sold as 1 box at 1 700: 5 capsules are 5/12 of it").isEqualByComparingTo("708");
        assertThat(PharmacyRefundAmount.ofSaleLine(new BigDecimal("141.67"), ret, CONVERTED.plusMinutes(30)))
            .as("sold as capsules at 141.67").isEqualByComparingTo("708");
    }
}

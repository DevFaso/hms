package com.example.hms.service.pharmacy;

import com.example.hms.enums.PharmacyPaymentMethod;
import com.example.hms.enums.PharmacyRefundStatus;
import com.example.hms.enums.PharmacySaleStatus;
import com.example.hms.enums.StockTransactionType;
import com.example.hms.exception.ClientSafeAccessDeniedException;
import com.example.hms.exception.ConflictException;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.Hospital;
import com.example.hms.model.medication.MedicationCatalogItem;
import com.example.hms.model.pharmacy.InventoryItem;
import com.example.hms.model.pharmacy.Pharmacy;
import com.example.hms.model.pharmacy.PharmacyRefund;
import com.example.hms.model.pharmacy.PharmacySale;
import com.example.hms.model.pharmacy.SaleLine;
import com.example.hms.model.pharmacy.StockLot;
import com.example.hms.model.pharmacy.StockTransaction;
import com.example.hms.payload.dto.pharmacy.PharmacyRefundDTO;
import com.example.hms.payload.dto.pharmacy.PharmacyRefundReasonRequestDTO;
import com.example.hms.payload.dto.pharmacy.PharmacyRefundRequestDTO;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.pharmacy.DispenseRepository;
import com.example.hms.repository.pharmacy.PharmacyPaymentRepository;
import com.example.hms.repository.pharmacy.PharmacyRefundRepository;
import com.example.hms.repository.pharmacy.PharmacySaleRepository;
import com.example.hms.repository.pharmacy.StockTransactionRepository;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.service.payment.PaymentReferenceRegistry;
import com.example.hms.utility.RoleValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** QA D2676 (r65, billing plan PR 13): a patient return's refund follows the two-person rule. */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("PharmacyRefundService (QA D2676)")
class PharmacyRefundServiceTest {

    @Mock private PharmacyRefundRepository refundRepository;
    @Mock private StockTransactionRepository stockTransactionRepository;
    @Mock private PharmacySaleRepository saleRepository;
    @Mock private DispenseRepository dispenseRepository;
    @Mock private PharmacyPaymentRepository paymentRepository;
    @Mock private UserRepository userRepository;
    @Mock private PaymentReferenceRegistry referenceRegistry;
    @Mock private RoleValidator roleValidator;
    @Mock private PharmacyServiceSupport support;
    @Mock private AuditEventLogService auditEventLogService;

    private final Clock clock = Clock.fixed(Instant.parse("2026-11-20T10:00:00Z"), ZoneOffset.UTC);
    private PharmacyRefundService service;

    private final UUID hospitalId = UUID.randomUUID();
    private final UUID pharmacist = UUID.randomUUID();
    private final UUID approver = UUID.randomUUID();
    private Pharmacy pharmacy;
    private StockLot lot;
    private PharmacySale sale;
    private StockTransaction ret;

    @BeforeEach
    void setUp() {
        service = new PharmacyRefundService(refundRepository, stockTransactionRepository, saleRepository,
                dispenseRepository, paymentRepository, userRepository, referenceRegistry,
                roleValidator, support, auditEventLogService, clock);
        Hospital hospital = new Hospital();
        hospital.setId(hospitalId);
        pharmacy = Pharmacy.builder().hospital(hospital).name("Pharmacie").build();
        pharmacy.setId(UUID.randomUUID());
        MedicationCatalogItem med = MedicationCatalogItem.builder().nameFr("Paracétamol").hospital(hospital).build();
        med.setId(UUID.randomUUID());
        InventoryItem item = InventoryItem.builder().pharmacy(pharmacy).medicationCatalogItem(med)
                .unitPrice(new BigDecimal("250")).build();
        item.setId(UUID.randomUUID());
        lot = StockLot.builder().inventoryItem(item).lotNumber("LOT-A-R65-1").build();
        lot.setId(UUID.randomUUID());

        // A counter sale of 10 at 250 = 2 500 F CFA, paid cash.
        sale = PharmacySale.builder().hospital(hospital).pharmacy(pharmacy)
                .paymentMethod(PharmacyPaymentMethod.CASH).status(PharmacySaleStatus.COMPLETED)
                .totalAmount(new BigDecimal("2500")).build();
        sale.setId(UUID.randomUUID());
        sale.addLine(SaleLine.builder().medicationCatalogItem(med).stockLot(lot).quantity(BigDecimal.TEN)
                .unitPrice(new BigDecimal("250")).lineTotal(new BigDecimal("2500")).build());

        // 4 of them came back.
        ret = StockTransaction.builder().inventoryItem(item).stockLot(lot).transactionType(StockTransactionType.RETURN)
                .quantity(new BigDecimal("4")).referenceId(sale.getId()).build();
        ret.setId(UUID.randomUUID());

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(stockTransactionRepository.findById(ret.getId())).thenReturn(Optional.of(ret));
        when(saleRepository.findLockedById(sale.getId())).thenReturn(Optional.of(sale));
        when(refundRepository.sumForSale(eq(sale.getId()), any())).thenReturn(BigDecimal.ZERO);
        when(refundRepository.save(any(PharmacyRefund.class))).thenAnswer(inv -> {
            PharmacyRefund r = inv.getArgument(0);
            if (r.getId() == null) {
                r.setId(UUID.randomUUID());
            }
            return r;
        });
    }

    private void actAs(UUID userId) {
        when(roleValidator.getCurrentUserId()).thenReturn(userId);
        boolean decides = userId.equals(approver);
        when(roleValidator.canRequestPharmacyRefund(userId, hospitalId)).thenReturn(true);
        when(roleValidator.canApprovePharmacyRefund(userId, hospitalId)).thenReturn(decides);
        when(roleValidator.canPayPharmacyRefund(userId, hospitalId)).thenReturn(!decides);
    }

    private PharmacyRefundRequestDTO body() {
        return PharmacyRefundRequestDTO.builder().returnTransactionId(ret.getId())
                .reasonCode(com.example.hms.enums.MedicineRefundReason.DISPENSING_ERROR)
                .reason("Erreur de produit").build();
    }

    private PharmacyRefund stored(PharmacyRefundStatus status, UUID requestedBy) {
        PharmacyRefund r = PharmacyRefund.builder().hospitalId(hospitalId).pharmacyId(pharmacy.getId())
                .returnTransactionId(ret.getId()).saleId(sale.getId()).quantity(new BigDecimal("4"))
                .amount(new BigDecimal("1000")).method(PharmacyPaymentMethod.CASH).reason("Erreur")
                .status(status).requestedBy(requestedBy).build();
        r.setId(UUID.randomUUID());
        when(refundRepository.findLockedByIdAndHospitalId(r.getId(), hospitalId)).thenReturn(Optional.of(r));
        return r;
    }

    @Test
    @DisplayName("a request is priced by the server: 4 returned at the 250 paid = 1 000 F CFA, REQUESTED, cash as paid")
    void requestIsPricedFromThePricePaid() {
        actAs(pharmacist);

        PharmacyRefundDTO dto = service.request(body());

        assertThat(dto.getAmount()).isEqualByComparingTo("1000");
        assertThat(dto.getStatus()).isEqualTo("REQUESTED");
        assertThat(dto.getMethod()).isEqualTo("CASH");
        assertThat(dto.getSaleId()).isEqualTo(sale.getId());
    }

    @Test
    @DisplayName("a refund never gives back more than was paid less the sale's other live refunds")
    void requestIsBoundedByWhatWasPaid() {
        actAs(pharmacist);
        when(refundRepository.sumForSale(eq(sale.getId()), any())).thenReturn(new BigDecimal("2000"));

        assertThat(service.request(body()).getAmount()).isEqualByComparingTo("500");
    }

    @Test
    @DisplayName("QA r117: the desk reads, before it asks, the amount the request will store")
    void theProposedAmountIsTheOneTheRequestStores() {
        actAs(pharmacist);

        assertThat(service.proposedFor(ret.getId())).as("4 returned at the 250 paid").isEqualByComparingTo("1000");
        assertThat(service.request(body()).getAmount()).isEqualByComparingTo("1000");
        verify(refundRepository, times(1)).save(any(PharmacyRefund.class));

        // Bounded by what was paid less the sale's other live refunds, as the request is.
        when(refundRepository.sumForSale(eq(sale.getId()), any())).thenReturn(new BigDecimal("2000"));
        assertThat(service.proposedFor(ret.getId())).isEqualByComparingTo("500");
        // Nothing left to give back, or a refund already asked for this return: zero, not a refusal.
        when(refundRepository.sumForSale(eq(sale.getId()), any())).thenReturn(new BigDecimal("2500"));
        assertThat(service.proposedFor(ret.getId())).isEqualByComparingTo("0");
        when(refundRepository.sumForSale(eq(sale.getId()), any())).thenReturn(BigDecimal.ZERO);
        when(refundRepository.existsByReturnTransactionIdAndStatusIn(eq(ret.getId()), any())).thenReturn(true);
        assertThat(service.proposedFor(ret.getId())).isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("QA r117: the proposed amount is read by who may ask for the refund, on a return of their hospital")
    void theProposedAmountIsForRequestersOfTheHospital() {
        actAs(pharmacist);
        UUID unknown = UUID.randomUUID();
        when(stockTransactionRepository.findById(unknown)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.proposedFor(unknown))
                .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
        // A return of another hospital's pharmacy answers as one that does not exist.
        Hospital other = new Hospital();
        other.setId(UUID.randomUUID());
        pharmacy.setHospital(other);
        assertThatThrownBy(() -> service.proposedFor(ret.getId()))
                .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);

        when(roleValidator.canRequestPharmacyRefund(pharmacist, hospitalId)).thenReturn(false);
        assertThatThrownBy(() -> service.proposedFor(ret.getId()))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
    }

    @Test
    @DisplayName("a second refund of the same return is refused")
    void oneLiveRefundPerReturn() {
        actAs(pharmacist);
        when(refundRepository.existsByReturnTransactionIdAndStatusIn(eq(ret.getId()), any())).thenReturn(true);

        PharmacyRefundRequestDTO request = body();
        assertThatThrownBy(() -> service.request(request)).isInstanceOf(ConflictException.class);
        verify(refundRepository, never()).save(any());
    }

    @Test
    @DisplayName("a return of another hospital answers as missing")
    void anotherHospitalsReturnIsMissing() {
        actAs(pharmacist);
        when(roleValidator.requireActiveHospitalId()).thenReturn(UUID.randomUUID());
        when(roleValidator.canRequestPharmacyRefund(any(), any())).thenReturn(true);

        PharmacyRefundRequestDTO request = body();
        assertThatThrownBy(() -> service.request(request)).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    @DisplayName("a request without a reason is refused on reason")
    void reasonIsRequired() {
        actAs(pharmacist);
        PharmacyRefundRequestDTO request = body();
        request.setReason(" ");

        assertThatThrownBy(() -> service.request(request))
                .isInstanceOf(FieldBusinessException.class).extracting("field").isEqualTo("reason");
    }

    @Test
    @DisplayName("a role that may not ask for a refund is refused before any lookup")
    void requesterRoleIsChecked() {
        when(roleValidator.getCurrentUserId()).thenReturn(pharmacist);
        when(roleValidator.canRequestPharmacyRefund(pharmacist, hospitalId)).thenReturn(false);

        PharmacyRefundRequestDTO request = body();
        assertThatThrownBy(() -> service.request(request)).isInstanceOf(ClientSafeAccessDeniedException.class);
        verify(stockTransactionRepository, never()).findById(any());
    }

    @Test
    @DisplayName("two-person rule: the person who asked cannot approve, even holding an approver role")
    void noSelfApproval() {
        actAs(approver);
        PharmacyRefund refund = stored(PharmacyRefundStatus.REQUESTED, approver);

        UUID id = refund.getId();
        assertThatThrownBy(() -> service.approve(id)).isInstanceOf(ConflictException.class);
        assertThat(refund.getStatus()).isEqualTo(PharmacyRefundStatus.REQUESTED);
    }

    @Test
    @DisplayName("two-person rule: someone who holds no approver role there cannot approve")
    void approverRoleIsChecked() {
        actAs(pharmacist);
        PharmacyRefund refund = stored(PharmacyRefundStatus.REQUESTED, UUID.randomUUID());

        UUID id = refund.getId();
        assertThatThrownBy(() -> service.approve(id)).isInstanceOf(ClientSafeAccessDeniedException.class);
    }

    @Test
    @DisplayName("another person approves; the requester pays it out; the fully refunded sale is REFUNDED")
    void approveThenPay() {
        actAs(approver);
        PharmacyRefund refund = stored(PharmacyRefundStatus.REQUESTED, pharmacist);
        refund.setAmount(new BigDecimal("2500"));

        assertThat(service.approve(refund.getId()).getStatus()).isEqualTo("APPROVED");
        assertThat(refund.getDecidedBy()).isEqualTo(approver);

        actAs(pharmacist);
        // Nothing paid out yet when the payout re-checks the sale; the whole total once this refund is paid.
        when(refundRepository.sumForSale(eq(sale.getId()), any())).thenReturn(BigDecimal.ZERO, new BigDecimal("2500"));
        PharmacyRefundDTO paid = service.pay(refund.getId(), null);

        assertThat(paid.getStatus()).isEqualTo("PAID");
        assertThat(paid.getPaidBy()).isEqualTo(pharmacist);
        assertThat(paid.getPaidAt()).isEqualTo(java.time.LocalDateTime.now(clock));
        assertThat(sale.getStatus()).isEqualTo(PharmacySaleStatus.REFUNDED);
    }

    @Test
    @DisplayName("a refund not approved is never paid")
    void onlyApprovedIsPaid() {
        actAs(pharmacist);
        PharmacyRefund refund = stored(PharmacyRefundStatus.REQUESTED, UUID.randomUUID());

        UUID id = refund.getId();
        assertThatThrownBy(() -> service.pay(id, null)).isInstanceOf(ConflictException.class);
    }

    @Test
    @DisplayName("a rejection needs its reason and keeps it")
    void rejectKeepsTheReason() {
        actAs(approver);
        PharmacyRefund refund = stored(PharmacyRefundStatus.REQUESTED, pharmacist);

        UUID id = refund.getId();
        PharmacyRefundReasonRequestDTO none = new PharmacyRefundReasonRequestDTO(null);
        assertThatThrownBy(() -> service.reject(id, none))
                .isInstanceOf(FieldBusinessException.class);
        service.reject(refund.getId(), new PharmacyRefundReasonRequestDTO("Produit entamé"));

        assertThat(refund.getStatus()).isEqualTo(PharmacyRefundStatus.REJECTED);
        assertThat(refund.getDecisionReason()).isEqualTo("Produit entamé");
    }

    @Test
    @DisplayName("a reason holding a card number is refused")
    void cardNumbersAreRefused() {
        actAs(pharmacist);
        PharmacyRefundRequestDTO request = body();
        request.setReason("carte 4111 1111 1111 1111");

        assertThatThrownBy(() -> service.request(request)).isInstanceOf(FieldBusinessException.class);
        ArgumentCaptor<PharmacyRefund> saved = ArgumentCaptor.forClass(PharmacyRefund.class);
        verify(refundRepository, never()).save(saved.capture());
    }

    @Test
    @DisplayName("a withdrawal needs its reason, only before payment; a paid refund cannot be cancelled")
    void cancelNeedsAReason() {
        actAs(pharmacist);
        PharmacyRefund refund = stored(PharmacyRefundStatus.REQUESTED, pharmacist);

        UUID id = refund.getId();
        PharmacyRefundReasonRequestDTO blank = new PharmacyRefundReasonRequestDTO(" ");
        assertThatThrownBy(() -> service.cancel(id, blank))
                .isInstanceOf(FieldBusinessException.class);
        service.cancel(refund.getId(), new PharmacyRefundReasonRequestDTO("Erreur de saisie"));
        assertThat(refund.getStatus()).isEqualTo(PharmacyRefundStatus.CANCELLED);
        assertThat(refund.getCancelReason()).isEqualTo("Erreur de saisie");

        PharmacyRefund paid = stored(PharmacyRefundStatus.PAID, pharmacist);
        UUID paidId = paid.getId();
        PharmacyRefundReasonRequestDTO late = new PharmacyRefundReasonRequestDTO("trop tard");
        assertThatThrownBy(() -> service.cancel(paidId, late))
                .isInstanceOf(ConflictException.class);
    }

    @Test
    @DisplayName("a mobile-money payout needs its reference and operator, and records them once across the tills")
    void mobileMoneyPayout() {
        actAs(pharmacist);
        PharmacyRefund refund = stored(PharmacyRefundStatus.APPROVED, UUID.randomUUID());
        refund.setMethod(PharmacyPaymentMethod.MOBILE_MONEY);
        UUID id = refund.getId();
        com.example.hms.payload.dto.pharmacy.PharmacyRefundPayRequestDTO noReference =
                new com.example.hms.payload.dto.pharmacy.PharmacyRefundPayRequestDTO(null,
                        com.example.hms.enums.MobileMoneyOperator.ORANGE_MONEY);
        assertThatThrownBy(() -> service.pay(id, noReference)).isInstanceOf(FieldBusinessException.class);

        PharmacyRefundDTO paid = service.pay(id, new com.example.hms.payload.dto.pharmacy.PharmacyRefundPayRequestDTO(
                "OM-RB-1", com.example.hms.enums.MobileMoneyOperator.ORANGE_MONEY));

        assertThat(paid.getStatus()).isEqualTo("PAID");
        assertThat(paid.getReference()).isEqualTo("OM-RB-1");
        assertThat(paid.getMobileMoneyOperator()).isEqualTo("ORANGE_MONEY");
        verify(referenceRegistry).requireUnused(hospitalId, "OM-RB-1", "reference");
        // A repeated payout answers with the refund already paid.
        assertThat(service.pay(id, null).getStatus()).isEqualTo("PAID");
    }

    @Test
    @DisplayName("the queue lists the hospital's open refunds; the approver may decide another's request")
    void listOpenRefunds() {
        actAs(approver);
        PharmacyRefund refund = stored(PharmacyRefundStatus.REQUESTED, pharmacist);
        when(refundRepository.findByHospitalIdAndStatusInOrderByCreatedAtAsc(eq(hospitalId), any()))
                .thenReturn(java.util.List.of(refund));
        when(stockTransactionRepository.findById(ret.getId())).thenReturn(Optional.of(ret));

        java.util.List<PharmacyRefundDTO> open = service.list(null);

        assertThat(open).singleElement().satisfies(dto -> {
            assertThat(dto.isCanDecide()).isTrue();
            assertThat(dto.getMedicationName()).isEqualTo("Paracétamol");
        });
    }

    @Test
    @DisplayName("review of #1239: a return of a dispense gives back the share PAID for it, never today's list price")
    void dispenseReturn() {
        actAs(pharmacist);
        com.example.hms.model.pharmacy.Dispense dispense = com.example.hms.model.pharmacy.Dispense.builder()
                .pharmacy(pharmacy).medicationCatalogItem(lot.getInventoryItem().getMedicationCatalogItem())
                .quantityDispensed(BigDecimal.TEN).build();
        dispense.setId(UUID.randomUUID());
        ret.setReferenceId(dispense.getId());
        when(saleRepository.findLockedById(dispense.getId())).thenReturn(Optional.empty());
        when(dispenseRepository.findLockedById(dispense.getId())).thenReturn(Optional.of(dispense));
        // 10 units dispensed; the patient paid a 2 000 F co-payment (200 a unit). The list price has since gone
        // from 250 to 400: at today's price the 4 returned units gave back 1 600, at the old one 1 000.
        lot.getInventoryItem().setUnitPrice(new BigDecimal("400"));
        when(paymentRepository.sumPostedForDispense(dispense.getId())).thenReturn(new BigDecimal("2000"));
        when(refundRepository.sumForDispense(eq(dispense.getId()), any())).thenReturn(BigDecimal.ZERO);
        when(paymentRepository.findFirstByDispense_IdOrderByCreatedAtAsc(dispense.getId())).thenReturn(Optional.empty());
        PharmacyRefundRequestDTO request = body();
        request.setMethod(PharmacyPaymentMethod.CASH);

        PharmacyRefundDTO dto = service.request(request);

        assertThat(dto.getDispenseId()).isEqualTo(dispense.getId());
        assertThat(dto.getAmount()).as("2 000 paid / 10 dispensed x 4 returned").isEqualByComparingTo("800");
    }

    @Test
    @DisplayName("review of #1239: a return counted in units of a sale made in packs is converted before it is priced")
    void aReturnAfterAPackConversionIsConvertedToPacks() {
        actAs(pharmacist);
        // The sale: 10 boxes at 250. Then the pack size is set (1 box = 10 tablets). Then 4 TABLETS come back.
        InventoryItem item = lot.getInventoryItem();
        item.setUnitsPerPack(10);
        item.setPackSizeSetAt(java.time.LocalDateTime.of(2026, 11, 19, 12, 0));
        sale.setCreatedAt(java.time.LocalDateTime.of(2026, 11, 18, 9, 0));
        ret.setCreatedAt(java.time.LocalDateTime.of(2026, 11, 20, 9, 0));

        assertThat(service.request(body()).getAmount())
                .as("4 tablets are 0.4 box at 250, not 4 boxes").isEqualByComparingTo("100");

        // A return recorded BEFORE the conversion counted boxes, like the sale: it is priced as it is.
        ret.setCreatedAt(java.time.LocalDateTime.of(2026, 11, 18, 15, 0));
        when(refundRepository.existsByReturnTransactionIdAndStatusIn(eq(ret.getId()), any())).thenReturn(false);
        assertThat(service.request(body()).getAmount()).isEqualByComparingTo("1000");
    }

    @Test
    @DisplayName("QA r117: a box handed over before its conversion and paid after it: the desk proposes 708 F for 5 of 12 capsules, 1 700 for the 12")
    void aReturnOfAPackFillPaidAfterItsConversion() {
        actAs(pharmacist);
        com.example.hms.repository.pharmacy.InventoryItemRepository inventory =
                mock(com.example.hms.repository.pharmacy.InventoryItemRepository.class);
        com.example.hms.repository.pharmacy.PharmacyClaimRepository claims =
                mock(com.example.hms.repository.pharmacy.PharmacyClaimRepository.class);
        FillCoverShare share = new FillCoverShare(dispenseRepository,
                mock(com.example.hms.repository.pharmacy.DispenseBillingDeferralRepository.class), inventory,
                paymentRepository, claims, mock(com.example.hms.service.billing.InvoiceCoverageService.class), clock);
        share.setInsuredFillReturns(new InsuredFillReturns(dispenseRepository, stockTransactionRepository, claims,
                mock(com.example.hms.repository.pharmacy.PharmacyClaimAdjustmentRepository.class), paymentRepository,
                refundRepository, inventory, support));
        service.setFillCoverShare(share);
        // The stock counts capsules at 141.67 F since the conversion: a box of 12 was 1 700 F.
        java.time.LocalDateTime converted = java.time.LocalDateTime.of(2026, 11, 19, 12, 0);
        InventoryItem item = lot.getInventoryItem();
        item.setUnit("gélule");
        item.setUnitPrice(new BigDecimal("141.67"));
        item.setUnitsPerPack(12);
        item.setPackSizeSetAt(converted);
        when(inventory.findByPharmacyIdAndMedicationCatalogItemId(pharmacy.getId(),
                item.getMedicationCatalogItem().getId())).thenReturn(Optional.of(item));
        com.example.hms.model.pharmacy.Dispense box = com.example.hms.model.pharmacy.Dispense.builder()
                .pharmacy(pharmacy).medicationCatalogItem(item.getMedicationCatalogItem())
                .quantityDispensed(BigDecimal.ONE).unit("boîte de 12")
                .status(com.example.hms.enums.DispenseStatus.COMPLETED).build();
        box.setId(UUID.randomUUID());
        box.setCreatedAt(converted.minusHours(3));
        // Paid after the conversion: the payment kept the capsule's price as its line total.
        com.example.hms.model.pharmacy.PharmacyPayment kept = com.example.hms.model.pharmacy.PharmacyPayment.builder()
                .dispense(box).amount(new BigDecimal("1700")).paymentMethod(PharmacyPaymentMethod.CASH)
                .status(com.example.hms.enums.PharmacyPaymentStatus.POSTED)
                .chargedUnitPrice(new BigDecimal("141.67")).chargedLineTotal(new BigDecimal("142")).build();
        kept.setCreatedAt(converted.plusHours(2));
        when(paymentRepository.findFirstByDispense_IdOrderByCreatedAtAsc(box.getId())).thenReturn(Optional.of(kept));
        when(paymentRepository.sumPostedForDispense(box.getId())).thenReturn(new BigDecimal("1700"));
        when(refundRepository.sumForDispense(eq(box.getId()), any())).thenReturn(BigDecimal.ZERO);
        when(saleRepository.findLockedById(box.getId())).thenReturn(Optional.empty());
        when(dispenseRepository.findLockedById(box.getId())).thenReturn(Optional.of(box));
        // 5 capsules come back after the conversion.
        ret.setReferenceId(box.getId());
        ret.setQuantity(new BigDecimal("5"));
        ret.setCreatedAt(converted.plusHours(20));
        when(stockTransactionRepository.findByReferenceIdAndTransactionTypeOrderByCreatedAtAscIdAsc(box.getId(),
                StockTransactionType.RETURN)).thenReturn(List.of(ret));

        assertThat(service.proposedFor(ret.getId())).as("shown before the request").isEqualByComparingTo("708");
        assertThat(service.request(body()).getAmount()).as("1 700 x 5/12 (it proposed 59)").isEqualByComparingTo("708");

        ret.setQuantity(new BigDecimal("12"));
        when(refundRepository.existsByReturnTransactionIdAndStatusIn(eq(ret.getId()), any())).thenReturn(false);
        assertThat(service.request(body()).getAmount()).as("the whole box back").isEqualByComparingTo("1700");
    }

    @Test
    @DisplayName("review of #1239 (money back twice): an approved refund is not paid once its fill was cancelled or its payment voided")
    void payIsRefusedOnceThePaymentIsGone() {
        actAs(pharmacist);
        com.example.hms.model.pharmacy.Dispense dispense = com.example.hms.model.pharmacy.Dispense.builder()
                .pharmacy(pharmacy).quantityDispensed(BigDecimal.TEN)
                .status(com.example.hms.enums.DispenseStatus.COMPLETED).build();
        dispense.setId(UUID.randomUUID());
        PharmacyRefund refund = stored(PharmacyRefundStatus.APPROVED, UUID.randomUUID());
        refund.setSaleId(null);
        refund.setDispenseId(dispense.getId());
        refund.setAmount(new BigDecimal("250"));
        UUID id = refund.getId();
        when(dispenseRepository.findLockedById(dispense.getId())).thenReturn(Optional.of(dispense));
        when(refundRepository.sumForDispense(eq(dispense.getId()), any())).thenReturn(BigDecimal.ZERO);

        // The payment was voided between the approval and the payout (500 F in, already owed back whole).
        when(paymentRepository.sumPostedForDispense(dispense.getId())).thenReturn(BigDecimal.ZERO);
        assertThatThrownBy(() -> service.pay(id, null)).isInstanceOf(ConflictException.class);
        assertThat(refund.getStatus()).isEqualTo(PharmacyRefundStatus.APPROVED);
        assertThat(refund.getPaidAt()).isNull();

        // A cancelled fill never pays a refund, whatever its payment rows say.
        dispense.setStatus(com.example.hms.enums.DispenseStatus.CANCELLED);
        when(paymentRepository.sumPostedForDispense(dispense.getId())).thenReturn(new BigDecimal("500"));
        assertThatThrownBy(() -> service.pay(id, null)).isInstanceOf(ConflictException.class);

        // The payment still counted and not yet given back: the payout goes through, under the dispense row lock.
        dispense.setStatus(com.example.hms.enums.DispenseStatus.COMPLETED);
        assertThat(service.pay(id, null).getStatus()).isEqualTo("PAID");
        verify(dispenseRepository, times(3)).findLockedById(dispense.getId());
    }

    @Test
    @DisplayName("review of #1239: a payout above what the sale still holds after the refunds already paid is refused")
    void payIsBoundedByWhatIsStillHeld() {
        actAs(pharmacist);
        PharmacyRefund refund = stored(PharmacyRefundStatus.APPROVED, UUID.randomUUID());
        UUID id = refund.getId();
        // 2 500 sold, 2 000 already paid out: 1 000 more is not there.
        when(refundRepository.sumForSale(eq(sale.getId()), any())).thenReturn(new BigDecimal("2000"));

        assertThatThrownBy(() -> service.pay(id, null)).isInstanceOf(ConflictException.class);
        assertThat(refund.getStatus()).isEqualTo(PharmacyRefundStatus.APPROVED);
    }

    @Test
    @DisplayName("only the requester or an approver withdraws; a decided request is not decided again")
    void whoMayCancelAndDecideOnce() {
        actAs(pharmacist);
        PharmacyRefund others = stored(PharmacyRefundStatus.REQUESTED, UUID.randomUUID());
        UUID othersId = others.getId();
        PharmacyRefundReasonRequestDTO reason = new PharmacyRefundReasonRequestDTO("erreur");
        assertThatThrownBy(() -> service.cancel(othersId, reason)).isInstanceOf(ClientSafeAccessDeniedException.class);

        actAs(approver);
        PharmacyRefund approved = stored(PharmacyRefundStatus.APPROVED, pharmacist);
        UUID approvedId = approved.getId();
        assertThatThrownBy(() -> service.approve(approvedId)).isInstanceOf(ConflictException.class);
        service.cancel(approvedId, reason);
        assertThat(approved.getStatus()).isEqualTo(PharmacyRefundStatus.CANCELLED);
    }

    @Test
    @DisplayName("withdrawing follows the approval tier: above the threshold a non-admin cannot, an admin may")
    void cancelFollowsTheApprovalTier() {
        PharmacyRefundReasonRequestDTO reason = new PharmacyRefundReasonRequestDTO("erreur");
        actAs(approver);
        when(roleValidator.isHospitalAdmin(approver, hospitalId)).thenReturn(false);
        PharmacyRefund requested = stored(PharmacyRefundStatus.REQUESTED, UUID.randomUUID());
        requested.setAmount(new BigDecimal("60000"));
        UUID requestedId = requested.getId();
        assertThatThrownBy(() -> service.cancel(requestedId, reason)).isInstanceOf(ClientSafeAccessDeniedException.class);
        assertThat(requested.getStatus()).isEqualTo(PharmacyRefundStatus.REQUESTED);

        PharmacyRefund approved = stored(PharmacyRefundStatus.APPROVED, UUID.randomUUID());
        approved.setAmount(new BigDecimal("60000"));
        UUID approvedId = approved.getId();
        assertThatThrownBy(() -> service.cancel(approvedId, reason)).isInstanceOf(ClientSafeAccessDeniedException.class);
        assertThat(approved.getStatus()).isEqualTo(PharmacyRefundStatus.APPROVED);

        when(roleValidator.isHospitalAdmin(approver, hospitalId)).thenReturn(true);
        assertThat(service.cancel(approvedId, reason).getStatus()).isEqualTo("CANCELLED");

        actAs(pharmacist);
        PharmacyRefund own = stored(PharmacyRefundStatus.REQUESTED, pharmacist);
        own.setAmount(new BigDecimal("60000"));
        assertThat(service.cancel(own.getId(), reason).getStatus()).isEqualTo("CANCELLED");
    }

    @Test
    @DisplayName("a mobile-money request checks its reference once across the tills; a return of another pharmacy's sale is refused")
    void mobileMoneyRequestAndForeignSale() {
        actAs(pharmacist);
        PharmacyRefundRequestDTO request = body();
        request.setMethod(PharmacyPaymentMethod.MOBILE_MONEY);
        request.setMobileMoneyOperator(com.example.hms.enums.MobileMoneyOperator.MOOV_MONEY);
        request.setReference("MM-RB-9");

        assertThat(service.request(request).getMobileMoneyOperator()).isEqualTo("MOOV_MONEY");
        verify(referenceRegistry).requireUnused(hospitalId, "MM-RB-9", "reference");

        Pharmacy other = Pharmacy.builder().hospital(sale.getHospital()).name("Autre").build();
        other.setId(UUID.randomUUID());
        sale.setPharmacy(other);
        when(refundRepository.existsByReturnTransactionIdAndStatusIn(eq(ret.getId()), any())).thenReturn(false);
        PharmacyRefundRequestDTO again = body();
        assertThatThrownBy(() -> service.request(again))
                .isInstanceOf(FieldBusinessException.class)
                .extracting("messageKey").isEqualTo("pharmacy.refund.returnUnreferenced");
    }

    @Test
    @DisplayName("a return that names nothing, or a dispense nobody paid, has nothing to refund")
    void nothingToRefund() {
        actAs(pharmacist);
        ret.setReferenceId(null);
        PharmacyRefundRequestDTO request = body();
        assertThatThrownBy(() -> service.request(request))
                .extracting("messageKey").isEqualTo("pharmacy.refund.returnUnreferenced");

        com.example.hms.model.pharmacy.Dispense dispense = com.example.hms.model.pharmacy.Dispense.builder()
                .pharmacy(pharmacy).medicationCatalogItem(lot.getInventoryItem().getMedicationCatalogItem()).build();
        dispense.setId(UUID.randomUUID());
        ret.setReferenceId(dispense.getId());
        when(dispenseRepository.findLockedById(dispense.getId())).thenReturn(Optional.of(dispense));
        when(paymentRepository.sumPostedForDispense(dispense.getId())).thenReturn(BigDecimal.ZERO);
        when(refundRepository.sumForDispense(eq(dispense.getId()), any())).thenReturn(BigDecimal.ZERO);
        PharmacyRefundRequestDTO unpaid = body();
        assertThatThrownBy(() -> service.request(unpaid))
                .extracting("messageKey").isEqualTo("pharmacy.refund.nothingPaid");
    }

    @Test
    @DisplayName("QA D2950: the payout is money out of the payer's PHARMACY till, stamped on the refund")
    void payoutIsStampedOnThePayersPharmacyTill() {
        com.example.hms.service.billing.cash.CashSessionService tills =
                mock(com.example.hms.service.billing.cash.CashSessionService.class);
        service.setCashSessionService(tills);
        UUID sessionId = UUID.randomUUID();
        when(tills.stampPayout(eq(com.example.hms.enums.CashTill.PHARMACY), eq(hospitalId), eq(pharmacist), any(), any())).thenReturn(sessionId);
        actAs(pharmacist);
        PharmacyRefund refund = stored(PharmacyRefundStatus.APPROVED, UUID.randomUUID());

        assertThat(service.pay(refund.getId(), null).getStatus()).isEqualTo("PAID");

        assertThat(refund.getCashSessionId()).isEqualTo(sessionId);
        verify(tills, times(1)).stampPayout(eq(com.example.hms.enums.CashTill.PHARMACY), eq(hospitalId), eq(pharmacist),
                any(), any());
        verify(tills, never()).stamp(any(), any(), any());

        // Paid once: asking again answers the paid refund and takes nothing more out of the till.
        assertThat(service.pay(refund.getId(), null).getStatus()).isEqualTo("PAID");
        verify(tills, times(1)).stampPayout(any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("QA D2950: a closed till refuses the payout; the refund stays APPROVED and names no till")
    void aClosedTillRefusesThePayout() {
        com.example.hms.service.billing.cash.CashSessionService tills =
                mock(com.example.hms.service.billing.cash.CashSessionService.class);
        service.setCashSessionService(tills);
        when(tills.stampPayout(eq(com.example.hms.enums.CashTill.PHARMACY), eq(hospitalId), eq(pharmacist), any(), any()))
                .thenThrow(new ConflictException("closed"));
        actAs(pharmacist);
        PharmacyRefund refund = stored(PharmacyRefundStatus.APPROVED, UUID.randomUUID());
        UUID id = refund.getId();

        assertThatThrownBy(() -> service.pay(id, null)).isInstanceOf(ConflictException.class);

        assertThat(refund.getStatus()).isEqualTo(PharmacyRefundStatus.APPROVED);
        assertThat(refund.getCashSessionId()).isNull();
        assertThat(refund.getPaidAt()).isNull();
        verify(refundRepository, never()).save(any(PharmacyRefund.class));
    }

    // ── Owner decision 2026-12-05: vente ferme, listed reasons, approval tiers ──

    private com.example.hms.service.billing.RefundPolicy policyOf(String reasons, String threshold) {
        com.example.hms.repository.HospitalBillingPolicyRepository policies =
                org.mockito.Mockito.mock(com.example.hms.repository.HospitalBillingPolicyRepository.class);
        com.example.hms.model.HospitalBillingPolicy row = com.example.hms.model.HospitalBillingPolicy.builder()
                .hospitalId(hospitalId).medicineRefundReasons(reasons)
                .refundAdminThreshold(threshold == null ? null : new BigDecimal(threshold)).build();
        when(policies.findByHospitalId(hospitalId)).thenReturn(Optional.of(row));
        com.example.hms.service.billing.RefundPolicy policy = new com.example.hms.service.billing.RefundPolicy(policies);
        service.setRefundPolicy(policy);
        return policy;
    }

    @Test
    @DisplayName("vente ferme: a request with no listed reason is refused on reasonCode, before anything is read")
    void aRequestNeedsAListedReason() {
        actAs(pharmacist);
        PharmacyRefundRequestDTO request = body();
        request.setReasonCode(null);

        assertThatThrownBy(() -> service.request(request))
                .isInstanceOf(FieldBusinessException.class).extracting("field").isEqualTo("reasonCode");
        verify(refundRepository, never()).save(any());
        verify(saleRepository, never()).findLockedById(any());
    }

    @Test
    @DisplayName("vente ferme: the patient changing their mind is not a reason by default; a hospital may allow it")
    void goodwillIsOffUnlessTheHospitalAllowsIt() {
        actAs(pharmacist);
        PharmacyRefundRequestDTO request = body();
        request.setReasonCode(com.example.hms.enums.MedicineRefundReason.GOODWILL);

        // No settings at all (a hand-built service) and a hospital that never chose: the default list.
        assertThatThrownBy(() -> service.request(request))
                .isInstanceOf(FieldBusinessException.class).extracting("messageKey")
                .isEqualTo("pharmacy.refund.reasonNotAllowed");
        policyOf(null, null);
        assertThatThrownBy(() -> service.request(request)).isInstanceOf(FieldBusinessException.class);
        verify(refundRepository, never()).save(any());

        policyOf("GOODWILL", null);
        PharmacyRefundDTO asked = service.request(request);
        assertThat(asked.getReasonCode()).isEqualTo("GOODWILL");
    }

    @Test
    @DisplayName("a hospital may drop a dispensing error from its list, never a recalled batch or an overcharge")
    void aRecallAndAnOverchargeAreAlwaysRefundable() {
        actAs(pharmacist);
        policyOf("", null);
        PharmacyRefundRequestDTO dropped = body();
        assertThatThrownBy(() -> service.request(dropped)).isInstanceOf(FieldBusinessException.class);

        for (com.example.hms.enums.MedicineRefundReason always : List.of(
                com.example.hms.enums.MedicineRefundReason.RECALLED_BATCH,
                com.example.hms.enums.MedicineRefundReason.OVERCHARGE)) {
            when(refundRepository.existsByReturnTransactionIdAndStatusIn(any(), any())).thenReturn(false);
            PharmacyRefundRequestDTO request = body();
            request.setReasonCode(always);
            assertThat(service.request(request).getReasonCode()).isEqualTo(always.name());
        }
    }

    @Test
    @DisplayName("approval tier: above 50 000 F CFA only a hospital administrator approves; at 50 000 the pharmacist does")
    void aboveTheThresholdOnlyAnAdministratorApproves() {
        actAs(approver);
        PharmacyRefund atThreshold = stored(PharmacyRefundStatus.REQUESTED, pharmacist);
        atThreshold.setAmount(new BigDecimal("50000"));
        assertThat(service.approve(atThreshold.getId()).getStatus()).isEqualTo("APPROVED");

        PharmacyRefund above = stored(PharmacyRefundStatus.REQUESTED, pharmacist);
        above.setAmount(new BigDecimal("50001"));
        UUID id = above.getId();
        when(roleValidator.isHospitalAdmin(approver, hospitalId)).thenReturn(false);
        assertThatThrownBy(() -> service.approve(id)).isInstanceOf(ClientSafeAccessDeniedException.class);
        assertThat(above.getStatus()).isEqualTo(PharmacyRefundStatus.REQUESTED);
        assertThat(service.list(null)).isNotNull();

        when(roleValidator.isHospitalAdmin(approver, hospitalId)).thenReturn(true);
        assertThat(service.approve(id).getStatus()).isEqualTo("APPROVED");
    }

    @Test
    @DisplayName("approval tier: rejecting follows the same tier as approving")
    void aboveTheThresholdOnlyAnAdministratorRejects() {
        actAs(approver);
        PharmacyRefund above = stored(PharmacyRefundStatus.REQUESTED, pharmacist);
        above.setAmount(new BigDecimal("50001"));
        UUID id = above.getId();
        PharmacyRefundReasonRequestDTO why = new PharmacyRefundReasonRequestDTO("Produit entamé");
        when(roleValidator.isHospitalAdmin(approver, hospitalId)).thenReturn(false);
        assertThatThrownBy(() -> service.reject(id, why)).isInstanceOf(ClientSafeAccessDeniedException.class);
        assertThat(above.getStatus()).isEqualTo(PharmacyRefundStatus.REQUESTED);

        when(roleValidator.isHospitalAdmin(approver, hospitalId)).thenReturn(true);
        assertThat(service.reject(id, why).getStatus()).isEqualTo("REJECTED");

        PharmacyRefund below = stored(PharmacyRefundStatus.REQUESTED, pharmacist);
        below.setAmount(new BigDecimal("50000"));
        when(roleValidator.isHospitalAdmin(approver, hospitalId)).thenReturn(false);
        assertThat(service.reject(below.getId(), why).getStatus()).isEqualTo("REJECTED");
    }

    @Test
    @DisplayName("approval tier: the hospital's own threshold applies, and the queue says who may decide")
    void theHospitalSetsItsThreshold() {
        policyOf(null, "1000");
        actAs(approver);
        PharmacyRefund refund = stored(PharmacyRefundStatus.REQUESTED, pharmacist);
        refund.setAmount(new BigDecimal("1001"));
        when(refundRepository.findByHospitalIdAndStatusInOrderByCreatedAtAsc(eq(hospitalId), any()))
                .thenReturn(List.of(refund));

        UUID id = refund.getId();
        assertThatThrownBy(() -> service.approve(id)).isInstanceOf(ClientSafeAccessDeniedException.class);
        PharmacyRefundDTO listed = service.list(null).get(0);
        assertThat(listed.isNeedsAdministrator()).isTrue();
        assertThat(listed.isCanDecide()).isFalse();

        when(roleValidator.isHospitalAdmin(approver, hospitalId)).thenReturn(true);
        assertThat(service.list(null).get(0).isCanDecide()).isTrue();
    }
}

package com.example.hms.service.pharmacy;

import com.example.hms.enums.PharmacyPaymentMethod;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.pharmacy.PharmacyPaymentMapper;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.User;
import com.example.hms.model.pharmacy.Dispense;
import com.example.hms.model.pharmacy.Pharmacy;
import com.example.hms.model.pharmacy.PharmacyPayment;
import com.example.hms.payload.dto.pharmacy.PharmacyPaymentRequestDTO;
import com.example.hms.payload.dto.pharmacy.PharmacyPaymentResponseDTO;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.pharmacy.DispenseRepository;
import com.example.hms.repository.pharmacy.InventoryItemRepository;
import com.example.hms.model.medication.MedicationCatalogItem;
import com.example.hms.model.pharmacy.InventoryItem;
import com.example.hms.repository.pharmacy.PharmacyPaymentRepository;
import com.example.hms.service.pharmacy.payment.MobileMoneyGateway;
import com.example.hms.utility.RoleValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;

/**
 * T-41: pharmacy payment service unit tests. Covers validation, tenant isolation,
 * cash vs mobile-money dispatch, and gateway failure handling.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("PharmacyPaymentServiceImpl")
@org.junit.jupiter.api.extension.ExtendWith(com.example.hms.i18n.EnglishMessageBundles.class)
class PharmacyPaymentServiceImplTest {

    @Mock private PharmacyPaymentRepository paymentRepository;
    @Mock private com.example.hms.repository.pharmacy.PharmacyClaimRepository claimRepository;
    @Mock private DispenseRepository dispenseRepository;
    @Mock private PatientRepository patientRepository;
    @Mock private HospitalRepository hospitalRepository;
    @Mock private UserRepository userRepository;
    @Mock private PharmacyPaymentMapper paymentMapper;
    @Mock private MobileMoneyGateway mobileMoneyGateway;
    @Mock private RoleValidator roleValidator;
    @Mock private PharmacyServiceSupport support;
    @Mock private InventoryItemRepository inventoryItemRepository;
    @Mock private com.example.hms.service.payment.PaymentReferenceRegistry referenceRegistry;

    @InjectMocks private PharmacyPaymentServiceImpl service;

    private UUID hospitalId;
    private UUID dispenseId;
    private UUID patientId;
    private UUID userId;
    private Hospital hospital;
    private Patient patient;
    private Pharmacy pharmacy;
    private Dispense dispense;
    private User user;
    private MedicationCatalogItem catalogItem;
    private InventoryItem inventoryItem;

    @BeforeEach
    void setUp() {
        hospitalId = UUID.randomUUID();
        dispenseId = UUID.randomUUID();
        patientId = UUID.randomUUID();
        userId = UUID.randomUUID();

        hospital = new Hospital();
        hospital.setId(hospitalId);

        patient = new Patient();
        patient.setId(patientId);
        patient.setFirstName("Awa");
        patient.setPhoneNumberPrimary("+22670000000");

        pharmacy = new Pharmacy();
        pharmacy.setId(UUID.randomUUID());
        pharmacy.setHospital(hospital);

        dispense = new Dispense();
        dispense.setId(dispenseId);
        dispense.setPatient(patient);
        dispense.setPharmacy(pharmacy);
        dispense.setMedicationName("Amoxicilline 500mg");
        catalogItem = new MedicationCatalogItem();
        catalogItem.setId(UUID.randomUUID());
        dispense.setMedicationCatalogItem(catalogItem);
        dispense.setQuantityDispensed(new BigDecimal("10"));
        // QA D264: 10 units at 250 XOF, so the dispense costs 2 500.
        inventoryItem = new InventoryItem();
        inventoryItem.setUnitPrice(new BigDecimal("250.00"));
        lenient().when(inventoryItemRepository.findByPharmacyIdAndMedicationCatalogItemId(
                pharmacy.getId(), catalogItem.getId())).thenReturn(Optional.of(inventoryItem));

        user = new User();
        user.setId(userId);
    }

    private PharmacyPaymentRequestDTO request(PharmacyPaymentMethod method) {
        return PharmacyPaymentRequestDTO.builder()
                .dispenseId(dispenseId)
                .patientId(patientId)
                .hospitalId(hospitalId)
                .paymentMethod(method)
                // Billing plan PR 9: a Mobile Money payment names its operator.
                .mobileMoneyOperator(method == PharmacyPaymentMethod.MOBILE_MONEY
                        ? com.example.hms.enums.MobileMoneyOperator.MOOV_MONEY : null)
                .amount(new BigDecimal("2500"))
                .currency("XOF")
                .receivedBy(userId)
                .build();
    }

    @Test
    @DisplayName("Billing plan PR 9: a Mobile Money checkout without an operator is refused on mobileMoneyOperator")
    void mobileMoneyWithoutOperatorIsRefused() {
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        PharmacyPaymentRequestDTO dto = request(PharmacyPaymentMethod.MOBILE_MONEY);
        dto.setReferenceNumber("MOOV-778812");
        dto.setMobileMoneyOperator(null);

        assertThatThrownBy(() -> service.createPayment(dto))
                .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                .satisfies(e -> {
                    com.example.hms.exception.FieldBusinessException f = (com.example.hms.exception.FieldBusinessException) e;
                    org.assertj.core.api.Assertions.assertThat(f.getField()).isEqualTo("mobileMoneyOperator");
                    org.assertj.core.api.Assertions.assertThat(f.getMessageKey()).isEqualTo("billing.payment.operatorRequired");
                });
        verify(paymentRepository, never()).save(any());
    }

    @Test
    @DisplayName("QA D1611: an insurer's share is refused on paymentMethod, never stored as paid")
    void d1611_insuranceIsNotAPayment() {
        PharmacyPaymentRequestDTO dto = request(PharmacyPaymentMethod.INSURANCE);
        dto.setReferenceNumber("MUT-R44-001");
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);

        assertThatThrownBy(() -> service.createPayment(dto))
                .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                .satisfies(e -> assertThat(((com.example.hms.exception.FieldBusinessException) e).getField())
                        .isEqualTo("paymentMethod"))
                .extracting("messageKey").isEqualTo("billing.payment.insuranceNotAPayment");
        verify(paymentRepository, never()).save(any());
    }

    @Test
    @DisplayName("QA D1613 (Rex on #1130): the full charge is refused on amount once an insurer claim covers part of it")
    void d1613_fullChargeRefusedOverALiveClaim() {
        PharmacyPaymentRequestDTO dto = request(PharmacyPaymentMethod.CASH); // 2 500, the whole charge
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(dispenseRepository.findLockedById(dispenseId)).thenReturn(Optional.of(dispense));
        when(claimRepository.sumLiveForDispense(dispenseId)).thenReturn(new BigDecimal("1000"));

        assertThatThrownBy(() -> service.createPayment(dto))
                .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                .satisfies(e -> {
                    com.example.hms.exception.FieldBusinessException fe =
                            (com.example.hms.exception.FieldBusinessException) e;
                    assertThat(fe.getField()).isEqualTo("amount");
                    // QA D3408 (r70): the patient pays exactly the rest, named with both amounts.
                    assertThat(fe.getMessageKey()).isEqualTo("pharmacy.payment.patientShareOnly");
                });
        verify(paymentRepository, never()).save(any());
    }

    @Test
    @DisplayName("QA D1613: a replayed receipt still answers with the recorded payment when a claim exists")
    void d1613_replayStaysIdempotentWithAClaim() {
        PharmacyPaymentRequestDTO dto = request(PharmacyPaymentMethod.CASH);
        PharmacyPayment prior = new PharmacyPayment();
        prior.setId(UUID.randomUUID());
        prior.setAmount(new BigDecimal("2500"));
        prior.setPaymentMethod(PharmacyPaymentMethod.CASH);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(dispenseRepository.findLockedById(dispenseId)).thenReturn(Optional.of(dispense));
        when(paymentRepository.findFirstByDispense_IdOrderByCreatedAtAsc(dispenseId)).thenReturn(Optional.of(prior));
        lenient().when(claimRepository.sumLiveForDispense(dispenseId)).thenReturn(new BigDecimal("1000"));
        when(paymentMapper.toResponseDTO(any())).thenReturn(PharmacyPaymentResponseDTO.builder().build());
        prior.setDispense(dispense);

        PharmacyPaymentResponseDTO answer = service.createPayment(dto);
        assertThat(answer).isNotNull();
        // Review F2: a replay found without a key prints no price line either (no time window bounds it).
        assertThat(answer.getReceipt()).isNotNull();
        assertThat(answer.getReceipt().getUnitPrice()).isNull();
        assertThat(answer.getReceipt().getInsurerShare()).isNull();
        verify(paymentRepository, never()).save(any());
    }

    @Test
    @DisplayName("QA D3408 (r70): with a third-party cover approved by the coverage, the patient pays exactly the rest")
    void d3408_thePatientPaysThePatientShareOfACoveredFill() {
        FillCoverShare cover = mock(FillCoverShare.class);
        service.setFillCoverShare(cover);
        when(cover.insurerShare(dispense, hospitalId)).thenReturn(new BigDecimal("1875"));
        PharmacyPaymentRequestDTO share = request(PharmacyPaymentMethod.CASH);
        share.setAmount(new BigDecimal("625"));
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(roleValidator.getCurrentUserId()).thenReturn(userId);
        when(dispenseRepository.findLockedById(dispenseId)).thenReturn(Optional.of(dispense));
        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findById(hospitalId)).thenReturn(Optional.of(hospital));
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        when(paymentMapper.toEntity(any(), any(), any(), any(), any())).thenReturn(new PharmacyPayment());
        when(paymentRepository.save(any())).thenAnswer(inv -> {
            PharmacyPayment p = inv.getArgument(0);
            p.setId(UUID.randomUUID());
            return p;
        });
        when(paymentMapper.toResponseDTO(any())).thenReturn(PharmacyPaymentResponseDTO.builder().build());

        assertThat(service.createPayment(share)).isNotNull();
        verify(paymentRepository).save(any());

        // The whole charge, on the same covered fill, is refused naming both shares.
        PharmacyPaymentRequestDTO whole = request(PharmacyPaymentMethod.CASH);
        when(paymentRepository.findFirstByDispense_IdOrderByCreatedAtAsc(dispenseId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.createPayment(whole))
                .extracting("messageKey").isEqualTo("pharmacy.payment.patientShareOnly");
    }

    @Test
    @DisplayName("QA D4186: the price charged is kept on the payment, and the history reprints it as a duplicate whatever the price is today")
    void d4186_thePriceChargedIsKeptAndReprinted() {
        PharmacyPaymentRequestDTO dto = request(PharmacyPaymentMethod.CASH);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(roleValidator.getCurrentUserId()).thenReturn(userId);
        when(dispenseRepository.findLockedById(dispenseId)).thenReturn(Optional.of(dispense));
        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findById(hospitalId)).thenReturn(Optional.of(hospital));
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        PharmacyPayment taken = new PharmacyPayment();
        taken.setDispense(dispense);
        taken.setPatient(patient);
        taken.setHospital(hospital);
        taken.setAmount(new BigDecimal("2500"));
        when(paymentMapper.toEntity(any(), any(), any(), any(), any())).thenReturn(taken);
        when(paymentRepository.save(any())).thenAnswer(inv -> {
            PharmacyPayment p = inv.getArgument(0);
            p.setId(UUID.randomUUID());
            return p;
        });
        when(paymentMapper.toResponseDTO(any())).thenAnswer(inv -> PharmacyPaymentResponseDTO.builder().build());

        PharmacyPaymentResponseDTO first = service.createPayment(dto);

        assertThat(taken.getChargedUnitPrice()).isEqualByComparingTo("250");
        assertThat(taken.getChargedLineTotal()).isEqualByComparingTo("2500");
        assertThat(first.getReceipt().isDuplicate()).as("the first answer is the original").isFalse();
        assertThat(first.getReceipt().getUnitPrice()).isEqualByComparingTo("250");

        // The store manager changes the price afterwards; the reprint must not move.
        inventoryItem.setUnitPrice(new BigDecimal("400.00"));
        when(paymentRepository.findById(taken.getId())).thenReturn(Optional.of(taken));
        PharmacyPaymentResponseDTO reopened = service.getPayment(taken.getId());
        assertThat(reopened.getReceipt().isDuplicate()).isTrue();
        assertThat(reopened.getReceipt().getUnitPrice()).isEqualByComparingTo("250");
        assertThat(reopened.getReceipt().getLineTotal()).isEqualByComparingTo("2500");
        assertThat(reopened.getReceipt().getPatientName()).contains("Awa");

        when(paymentRepository.findHistoryForPharmacy(eq(hospitalId), eq(pharmacy.getId()), any()))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(java.util.List.of(taken)));
        var history = service.listByPharmacy(pharmacy.getId(), org.springframework.data.domain.PageRequest.of(0, 20));
        assertThat(history.getContent()).singleElement().satisfies(row -> {
            assertThat(row.getReceipt().isDuplicate()).isTrue();
            assertThat(row.getReceipt().getUnitPrice()).isEqualByComparingTo("250");
            assertThat(row.getReceipt().getMedicationName()).isEqualTo("Amoxicilline 500mg");
        });
    }

    @Test
    @DisplayName("QA D5040: a reprint of a top-up taken before V491 prints the patient's earlier payment as already paid, not as the insurer's")
    void d5040_aReprintOfAnOldTopUpNamesTheRealPayer() {
        // TWP-PH-2026-000033 as reported: a 240 F fill, the patient paid 65 F, the payer rejected, the top-up was 175 F.
        PharmacyPayment topUp = new PharmacyPayment();
        topUp.setId(UUID.randomUUID());
        topUp.setDispense(dispense);
        topUp.setPatient(patient);
        topUp.setHospital(hospital);
        topUp.setAmount(new BigDecimal("175"));
        topUp.setChargedUnitPrice(new BigDecimal("20"));
        topUp.setChargedLineTotal(new BigDecimal("240"));
        topUp.setCreatedAt(java.time.LocalDateTime.of(2026, 12, 3, 10, 0));
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(paymentRepository.findById(topUp.getId())).thenReturn(Optional.of(topUp));
        when(paymentRepository.sumPostedForDispenseBefore(dispenseId, topUp.getId(), topUp.getCreatedAt()))
                .thenReturn(new BigDecimal("65"));
        when(paymentMapper.toResponseDTO(any())).thenAnswer(inv -> PharmacyPaymentResponseDTO.builder().build());

        var receipt = service.getPayment(topUp.getId()).getReceipt();

        assertThat(receipt.getPreviouslyPaid()).isEqualByComparingTo("65");
        assertThat(receipt.getInsurerShare()).as("nothing is left for an insurer").isNull();

        // Recorded since V491: the figures kept on the payment are printed as they are.
        topUp.setPreviouslyPaid(new BigDecimal("65"));
        topUp.setInsurerShare(BigDecimal.ZERO);
        var kept = service.getPayment(topUp.getId()).getReceipt();
        assertThat(kept.getPreviouslyPaid()).isEqualByComparingTo("65");
        assertThat(kept.getInsurerShare()).isNull();
    }

    @Test
    @DisplayName("cash payment: persists record and does not call mobile-money gateway")
    void cashPaymentSucceeds() {
        PharmacyPaymentRequestDTO dto = request(PharmacyPaymentMethod.CASH);

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(roleValidator.getCurrentUserId()).thenReturn(userId);
        when(dispenseRepository.findLockedById(dispenseId)).thenReturn(Optional.of(dispense));
        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findById(hospitalId)).thenReturn(Optional.of(hospital));
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        when(paymentMapper.toEntity(any(), any(), any(), any(), any()))
                .thenReturn(new PharmacyPayment());
        when(paymentRepository.save(any())).thenAnswer(inv -> {
            PharmacyPayment p = inv.getArgument(0);
            p.setId(UUID.randomUUID());
            return p;
        });
        when(paymentMapper.toResponseDTO(any()))
                .thenReturn(PharmacyPaymentResponseDTO.builder().build());

        PharmacyPaymentResponseDTO result = service.createPayment(dto);

        assertThat(result).isNotNull();
        verify(mobileMoneyGateway, never()).charge(any());
        verify(paymentRepository).save(any());
    }

    @Test
    @DisplayName("mobile-money payment: charges gateway and stores provider reference")
    void mobileMoneyPaymentUsesGateway() {
        PharmacyPaymentRequestDTO dto = request(PharmacyPaymentMethod.MOBILE_MONEY);

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(roleValidator.getCurrentUserId()).thenReturn(userId);
        when(dispenseRepository.findLockedById(dispenseId)).thenReturn(Optional.of(dispense));
        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findById(hospitalId)).thenReturn(Optional.of(hospital));
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        when(mobileMoneyGateway.charge(any())).thenReturn(
                new MobileMoneyGateway.MobileMoneyCharge(
                        "MOCK-abc", "COMPLETED", new BigDecimal("2500"), "XOF"));
        when(paymentMapper.toEntity(any(), any(), any(), any(), any()))
                .thenReturn(new PharmacyPayment());
        when(paymentRepository.save(any())).thenAnswer(inv -> {
            PharmacyPayment p = inv.getArgument(0);
            p.setId(UUID.randomUUID());
            return p;
        });
        when(paymentMapper.toResponseDTO(any()))
                .thenReturn(PharmacyPaymentResponseDTO.builder().build());

        service.createPayment(dto);

        // QA D1079: the French description the payer sees writes a space before the colon.
        verify(mobileMoneyGateway).charge(org.mockito.ArgumentMatchers.argThat(
                r -> "Pharmacie : Amoxicilline 500mg".equals(r.description())));
        verify(paymentRepository).save(org.mockito.ArgumentMatchers.argThat(
                p -> "MOCK-abc".equals(p.getReferenceNumber())));
    }

    /**
     * QA D1033: with no real provider (the mock is the fallback bean in every
     * environment) the receipt printed "MOCK-<uuid>" and the typed reference
     * was dropped, and the payment counted as charged with no money moved.
     * The cashier records what the patient's phone shows; nothing is charged.
     */
    @Test
    @DisplayName("QA D1033: with the mock gateway, the typed mobile-money reference is required and kept")
    void d1033_withoutARealProviderTheTypedReferenceIsKept() {
        PharmacyPaymentRequestDTO dto = request(PharmacyPaymentMethod.MOBILE_MONEY);
        dto.setReferenceNumber("  OM-R17-662001 ");

        when(mobileMoneyGateway.providerCode()).thenReturn("MOCK");
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(roleValidator.getCurrentUserId()).thenReturn(userId);
        when(dispenseRepository.findLockedById(dispenseId)).thenReturn(Optional.of(dispense));
        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findById(hospitalId)).thenReturn(Optional.of(hospital));
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        when(paymentMapper.toEntity(any(), any(), any(), any(), any())).thenReturn(new PharmacyPayment());
        when(paymentRepository.save(any())).thenAnswer(inv -> {
            PharmacyPayment p = inv.getArgument(0);
            p.setId(UUID.randomUUID());
            return p;
        });
        when(paymentMapper.toResponseDTO(any())).thenReturn(PharmacyPaymentResponseDTO.builder().build());

        service.createPayment(dto);

        verify(mobileMoneyGateway, never()).charge(any());
        verify(paymentRepository).save(org.mockito.ArgumentMatchers.argThat(
                p -> "OM-R17-662001".equals(p.getReferenceNumber())));
    }

    @Test
    @DisplayName("QA D1129: a typed mobile-money reference already recorded on another payment is refused")
    void d1129_aReusedReferenceIsRefusedBeforeAnythingIsSaved() {
        PharmacyPaymentRequestDTO dto = request(PharmacyPaymentMethod.MOBILE_MONEY);
        dto.setReferenceNumber("OM-R20-77812");

        when(mobileMoneyGateway.providerCode()).thenReturn("MOCK");
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(roleValidator.getCurrentUserId()).thenReturn(userId);
        when(dispenseRepository.findLockedById(dispenseId)).thenReturn(Optional.of(dispense));
        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findById(hospitalId)).thenReturn(Optional.of(hospital));
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        doThrow(new BusinessException("billing.payment.duplicateReference"))
                .when(referenceRegistry).requireUnused(hospitalId, "OM-R20-77812", "referenceNumber");

        assertThatThrownBy(() -> service.createPayment(dto))
                .isInstanceOf(BusinessException.class)
                .extracting("messageKey").isEqualTo("billing.payment.duplicateReference");
        verify(paymentRepository, never()).save(any());
        verify(mobileMoneyGateway, never()).charge(any());
    }

    @Test
    @DisplayName("QA D1033: with the mock gateway, a mobile-money payment without a reference is refused")
    void d1033_withoutARealProviderAReferenceIsRequired() {
        PharmacyPaymentRequestDTO dto = request(PharmacyPaymentMethod.MOBILE_MONEY);
        dto.setReferenceNumber(" ");

        when(mobileMoneyGateway.providerCode()).thenReturn("MOCK");
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(roleValidator.getCurrentUserId()).thenReturn(userId);
        when(dispenseRepository.findLockedById(dispenseId)).thenReturn(Optional.of(dispense));
        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findById(hospitalId)).thenReturn(Optional.of(hospital));
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));

        assertThatThrownBy(() -> service.createPayment(dto))
                .isInstanceOf(BusinessException.class)
                .extracting("messageKey").isEqualTo("pharmacy.payment.mobileMoneyReferenceRequired");
        verify(paymentRepository, never()).save(any());
        verify(mobileMoneyGateway, never()).charge(any());
    }

    /**
     * QA D1032 (review of #978): the receipt number is allocated once when the
     * payment is recorded and stored, never recomputed on a read, so a reprint
     * shows the number first printed.
     */
    @Test
    @DisplayName("QA D1032: a recorded payment stores its allocated receipt number, and a read returns it")
    void d1032_aPaymentStoresItsReceiptNumberAndAReadReturnsIt() {
        PharmacyReceiptNumberAllocator allocator = mock(PharmacyReceiptNumberAllocator.class);
        service.setReceiptNumberAllocator(allocator);
        when(allocator.next(eq(hospital), any())).thenReturn("CHW75C64-PH-2026-000012");
        PharmacyPaymentRequestDTO dto = request(PharmacyPaymentMethod.CASH);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(roleValidator.getCurrentUserId()).thenReturn(userId);
        when(dispenseRepository.findLockedById(dispenseId)).thenReturn(Optional.of(dispense));
        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findById(hospitalId)).thenReturn(Optional.of(hospital));
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        when(paymentMapper.toEntity(any(), any(), any(), any(), any())).thenReturn(new PharmacyPayment());
        when(paymentRepository.save(any())).thenAnswer(inv -> {
            PharmacyPayment p = inv.getArgument(0);
            p.setId(UUID.randomUUID());
            return p;
        });
        when(paymentMapper.toResponseDTO(any())).thenReturn(PharmacyPaymentResponseDTO.builder().build());

        assertThat(service.createPayment(dto).getReceiptNumber()).isEqualTo("CHW75C64-PH-2026-000012");
        verify(paymentRepository).save(org.mockito.ArgumentMatchers.argThat(
                p -> "CHW75C64-PH-2026-000012".equals(p.getReceiptNumber())));

        PharmacyPayment stored = new PharmacyPayment();
        stored.setId(UUID.randomUUID());
        stored.setHospital(hospital);
        stored.setReceiptNumber("CHW75C64-PH-2026-000012");
        when(paymentRepository.findById(stored.getId())).thenReturn(Optional.of(stored));
        assertThat(service.getPayment(stored.getId()).getReceiptNumber()).isEqualTo("CHW75C64-PH-2026-000012");
        verify(allocator, times(1)).next(any(), any());
    }

    @Test
    @DisplayName("mobile-money payment: gateway failure surfaces as BusinessException")
    void mobileMoneyGatewayFailureThrowsBusinessException() {
        PharmacyPaymentRequestDTO dto = request(PharmacyPaymentMethod.MOBILE_MONEY);

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(roleValidator.getCurrentUserId()).thenReturn(userId);
        when(dispenseRepository.findLockedById(dispenseId)).thenReturn(Optional.of(dispense));
        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findById(hospitalId)).thenReturn(Optional.of(hospital));
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        when(mobileMoneyGateway.charge(any()))
                .thenThrow(new MobileMoneyGateway.MobileMoneyException("declined"));

        assertThatThrownBy(() -> service.createPayment(dto))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("mobile-money charge failed");

        verify(paymentRepository, never()).save(any());
    }

    @Test
    @DisplayName("mobile-money payment: rejects patient with no phone on file")
    void mobileMoneyRejectsPatientWithoutPhone() {
        patient.setPhoneNumberPrimary(null);
        PharmacyPaymentRequestDTO dto = request(PharmacyPaymentMethod.MOBILE_MONEY);

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(roleValidator.getCurrentUserId()).thenReturn(userId);
        when(dispenseRepository.findLockedById(dispenseId)).thenReturn(Optional.of(dispense));
        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findById(hospitalId)).thenReturn(Optional.of(hospital));
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));

        assertThatThrownBy(() -> service.createPayment(dto))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("phone");
        verify(mobileMoneyGateway, never()).charge(any());
    }

    @Test
    @DisplayName("rejects non-positive amount")
    void rejectsZeroAmount() {
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        PharmacyPaymentRequestDTO dto = PharmacyPaymentRequestDTO.builder()
                .dispenseId(dispenseId)
                .patientId(patientId)
                .hospitalId(hospitalId)
                .paymentMethod(PharmacyPaymentMethod.CASH)
                .amount(BigDecimal.ZERO)
                .receivedBy(userId)
                .build();

        assertThatThrownBy(() -> service.createPayment(dto))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("positive");
    }

    @Test
    @DisplayName("rejects cross-hospital dispense (tenant isolation)")
    void rejectsCrossHospitalDispense() {
        Hospital other = new Hospital();
        other.setId(UUID.randomUUID());
        pharmacy.setHospital(other);

        PharmacyPaymentRequestDTO dto = request(PharmacyPaymentMethod.CASH);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(dispenseRepository.findLockedById(dispenseId)).thenReturn(Optional.of(dispense));

        assertThatThrownBy(() -> service.createPayment(dto))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    @DisplayName("QA D404: a cancelled dispense cannot be paid")
    void rejectsACancelledDispense() {
        dispense.setStatus(com.example.hms.enums.DispenseStatus.CANCELLED);
        PharmacyPaymentRequestDTO dto = request(PharmacyPaymentMethod.CASH);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(dispenseRepository.findLockedById(dispenseId)).thenReturn(Optional.of(dispense));

        assertThatThrownBy(() -> service.createPayment(dto))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("cancelled");
        verify(paymentRepository, never()).save(any());
    }

    @Test
    @DisplayName("rejects dispense whose patient does not match the request")
    void rejectsPatientMismatch() {
        PharmacyPaymentRequestDTO dto = request(PharmacyPaymentMethod.CASH);
        Patient other = new Patient();
        other.setId(UUID.randomUUID());
        dispense.setPatient(other);

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(dispenseRepository.findLockedById(dispenseId)).thenReturn(Optional.of(dispense));

        assertThatThrownBy(() -> service.createPayment(dto))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("patient does not match");
    }

    @Test
    @DisplayName("rejects null DTO")
    void rejectsNullDto() {
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);

        assertThatThrownBy(() -> service.createPayment(null))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("required");
    }

    @Test
    @DisplayName("rejects null payment method")
    void rejectsNullPaymentMethod() {
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        PharmacyPaymentRequestDTO dto = PharmacyPaymentRequestDTO.builder()
                .dispenseId(dispenseId)
                .patientId(patientId)
                .hospitalId(hospitalId)
                .paymentMethod(null)
                .amount(new BigDecimal("100"))
                .build();

        assertThatThrownBy(() -> service.createPayment(dto))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("method");
    }

    @Test
    @DisplayName("rejects null amount")
    void rejectsNullAmount() {
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        PharmacyPaymentRequestDTO dto = PharmacyPaymentRequestDTO.builder()
                .dispenseId(dispenseId)
                .patientId(patientId)
                .hospitalId(hospitalId)
                .paymentMethod(PharmacyPaymentMethod.CASH)
                .amount(null)
                .build();

        assertThatThrownBy(() -> service.createPayment(dto))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("positive");
    }

    @Test
    @DisplayName("rejects when DTO hospitalId does not match active hospital")
    void rejectsHospitalIdMismatch() {
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        PharmacyPaymentRequestDTO dto = request(PharmacyPaymentMethod.CASH);
        dto.setHospitalId(UUID.randomUUID());

        assertThatThrownBy(() -> service.createPayment(dto))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("hospital");
    }

    @Test
    @DisplayName("rejects when dispense is not found")
    void rejectsDispenseNotFound() {
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(dispenseRepository.findLockedById(dispenseId)).thenReturn(Optional.empty());
        PharmacyPaymentRequestDTO dto = request(PharmacyPaymentMethod.CASH);

        assertThatThrownBy(() -> service.createPayment(dto))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    @DisplayName("rejects when dispense.patient is null")
    void rejectsDispenseWithNullPatient() {
        dispense.setPatient(null);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(dispenseRepository.findLockedById(dispenseId)).thenReturn(Optional.of(dispense));
        PharmacyPaymentRequestDTO dto = request(PharmacyPaymentMethod.CASH);

        assertThatThrownBy(() -> service.createPayment(dto))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("patient does not match");
    }

    @Test
    @DisplayName("rejects when dispense.pharmacy is null (tenant check)")
    void rejectsDispenseWithNullPharmacy() {
        dispense.setPharmacy(null);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(dispenseRepository.findLockedById(dispenseId)).thenReturn(Optional.of(dispense));
        PharmacyPaymentRequestDTO dto = request(PharmacyPaymentMethod.CASH);

        assertThatThrownBy(() -> service.createPayment(dto))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    @DisplayName("rejects when pharmacy.hospital is null (tenant check)")
    void rejectsDispenseWithNullHospitalOnPharmacy() {
        pharmacy.setHospital(null);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(dispenseRepository.findLockedById(dispenseId)).thenReturn(Optional.of(dispense));
        PharmacyPaymentRequestDTO dto = request(PharmacyPaymentMethod.CASH);

        assertThatThrownBy(() -> service.createPayment(dto))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    @DisplayName("rejects when patient is not found in repository")
    void rejectsPatientNotFound() {
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(dispenseRepository.findLockedById(dispenseId)).thenReturn(Optional.of(dispense));
        when(patientRepository.findById(patientId)).thenReturn(Optional.empty());
        PharmacyPaymentRequestDTO dto = request(PharmacyPaymentMethod.CASH);

        assertThatThrownBy(() -> service.createPayment(dto))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    @DisplayName("rejects when hospital is not found in repository")
    void rejectsHospitalNotFound() {
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(dispenseRepository.findLockedById(dispenseId)).thenReturn(Optional.of(dispense));
        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findById(hospitalId)).thenReturn(Optional.empty());
        PharmacyPaymentRequestDTO dto = request(PharmacyPaymentMethod.CASH);

        assertThatThrownBy(() -> service.createPayment(dto))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    @DisplayName("rejects when current user id is null")
    void rejectsNullCurrentUserId() {
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(dispenseRepository.findLockedById(dispenseId)).thenReturn(Optional.of(dispense));
        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findById(hospitalId)).thenReturn(Optional.of(hospital));
        when(roleValidator.getCurrentUserId()).thenReturn(null);
        PharmacyPaymentRequestDTO dto = request(PharmacyPaymentMethod.CASH);

        assertThatThrownBy(() -> service.createPayment(dto))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("current user");
    }

    @Test
    @DisplayName("rejects when receivedBy does not match the authenticated user")
    void rejectsReceivedByMismatch() {
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(dispenseRepository.findLockedById(dispenseId)).thenReturn(Optional.of(dispense));
        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findById(hospitalId)).thenReturn(Optional.of(hospital));
        when(roleValidator.getCurrentUserId()).thenReturn(userId);

        PharmacyPaymentRequestDTO dto = request(PharmacyPaymentMethod.CASH);
        dto.setReceivedBy(UUID.randomUUID());

        assertThatThrownBy(() -> service.createPayment(dto))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("receiver must be the signed-in user");
    }

    @Test
    @DisplayName("rejects when current user record is missing")
    void rejectsCurrentUserNotFound() {
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(dispenseRepository.findLockedById(dispenseId)).thenReturn(Optional.of(dispense));
        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findById(hospitalId)).thenReturn(Optional.of(hospital));
        when(roleValidator.getCurrentUserId()).thenReturn(userId);
        when(userRepository.findById(userId)).thenReturn(Optional.empty());
        PharmacyPaymentRequestDTO dto = request(PharmacyPaymentMethod.CASH);

        assertThatThrownBy(() -> service.createPayment(dto))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    @DisplayName("mobile-money: rejects patient with blank phone number")
    void mobileMoneyRejectsBlankPhone() {
        patient.setPhoneNumberPrimary("   ");
        PharmacyPaymentRequestDTO dto = request(PharmacyPaymentMethod.MOBILE_MONEY);

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(roleValidator.getCurrentUserId()).thenReturn(userId);
        when(dispenseRepository.findLockedById(dispenseId)).thenReturn(Optional.of(dispense));
        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findById(hospitalId)).thenReturn(Optional.of(hospital));
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));

        assertThatThrownBy(() -> service.createPayment(dto))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("phone");
    }

    @Test
    @DisplayName("defaults currency to XOF when DTO currency is null")
    void defaultsCurrencyToXof() {
        PharmacyPaymentRequestDTO dto = request(PharmacyPaymentMethod.CASH);
        dto.setCurrency(null);

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(roleValidator.getCurrentUserId()).thenReturn(userId);
        when(dispenseRepository.findLockedById(dispenseId)).thenReturn(Optional.of(dispense));
        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findById(hospitalId)).thenReturn(Optional.of(hospital));
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        when(paymentMapper.toEntity(any(), any(), any(), any(), any()))
                .thenReturn(new PharmacyPayment());
        when(paymentRepository.save(any())).thenAnswer(inv -> {
            PharmacyPayment p = inv.getArgument(0);
            p.setId(UUID.randomUUID());
            return p;
        });
        when(paymentMapper.toResponseDTO(any()))
                .thenReturn(PharmacyPaymentResponseDTO.builder().build());

        service.createPayment(dto);

        verify(paymentRepository).save(org.mockito.ArgumentMatchers.argThat(
                p -> "XOF".equals(p.getCurrency())));
    }

    @Test
    @DisplayName("accepts null receivedBy (no identity-mismatch check)")
    void acceptsNullReceivedBy() {
        PharmacyPaymentRequestDTO dto = request(PharmacyPaymentMethod.CASH);
        dto.setReceivedBy(null);

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(roleValidator.getCurrentUserId()).thenReturn(userId);
        when(dispenseRepository.findLockedById(dispenseId)).thenReturn(Optional.of(dispense));
        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findById(hospitalId)).thenReturn(Optional.of(hospital));
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        when(paymentMapper.toEntity(any(), any(), any(), any(), any()))
                .thenReturn(new PharmacyPayment());
        when(paymentRepository.save(any())).thenAnswer(inv -> {
            PharmacyPayment p = inv.getArgument(0);
            p.setId(UUID.randomUUID());
            return p;
        });
        when(paymentMapper.toResponseDTO(any()))
                .thenReturn(PharmacyPaymentResponseDTO.builder().build());

        assertThat(service.createPayment(dto)).isNotNull();
    }

    @Test
    @DisplayName("getPayment: returns payment when in active hospital scope")
    void getPaymentReturnsInScope() {
        UUID paymentId = UUID.randomUUID();
        PharmacyPayment entity = new PharmacyPayment();
        entity.setId(paymentId);
        entity.setHospital(hospital);

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(paymentRepository.findById(paymentId)).thenReturn(Optional.of(entity));
        when(paymentMapper.toResponseDTO(entity))
                .thenReturn(PharmacyPaymentResponseDTO.builder().build());

        assertThat(service.getPayment(paymentId)).isNotNull();
    }

    @Test
    @DisplayName("getPayment: throws when payment not found")
    void getPaymentNotFound() {
        UUID paymentId = UUID.randomUUID();
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(paymentRepository.findById(paymentId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getPayment(paymentId))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    @DisplayName("getPayment: rejects cross-hospital read")
    void getPaymentCrossHospitalRejected() {
        UUID paymentId = UUID.randomUUID();
        Hospital other = new Hospital();
        other.setId(UUID.randomUUID());
        PharmacyPayment entity = new PharmacyPayment();
        entity.setId(paymentId);
        entity.setHospital(other);

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(paymentRepository.findById(paymentId)).thenReturn(Optional.of(entity));

        assertThatThrownBy(() -> service.getPayment(paymentId))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    @DisplayName("getPayment: rejects payment with null hospital")
    void getPaymentNullHospitalRejected() {
        UUID paymentId = UUID.randomUUID();
        PharmacyPayment entity = new PharmacyPayment();
        entity.setId(paymentId);
        entity.setHospital(null);

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(paymentRepository.findById(paymentId)).thenReturn(Optional.of(entity));

        assertThatThrownBy(() -> service.getPayment(paymentId))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    @DisplayName("listByDispense: delegates to repository with pageable")
    void listByDispenseDelegates() {
        UUID id = UUID.randomUUID();
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(paymentRepository.findByDispenseIdAndHospital_Id(eq(id), any(), any()))
                .thenReturn(org.springframework.data.domain.Page.empty());

        assertThat(service.listByDispense(id, org.springframework.data.domain.PageRequest.of(0, 10)))
                .isNotNull();
    }

    @Test
    @DisplayName("listByPatient: delegates to repository with pageable")
    void listByPatientDelegates() {
        UUID id = UUID.randomUUID();
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(paymentRepository.findByPatientIdAndHospital_Id(eq(id), any(), any()))
                .thenReturn(org.springframework.data.domain.Page.empty());

        assertThat(service.listByPatient(id, org.springframework.data.domain.PageRequest.of(0, 10)))
                .isNotNull();
    }

    @Test
    @DisplayName("QA D204: a fractional franc amount is refused before anything is read")
    void fractionalAmountIsRefused() {
        PharmacyPaymentRequestDTO dto = request(PharmacyPaymentMethod.CASH);
        dto.setAmount(new BigDecimal("0.5"));
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);

        assertThatThrownBy(() -> service.createPayment(dto))
                .isInstanceOf(com.example.hms.exception.BusinessException.class);
        verify(paymentRepository, never()).save(any());
    }

    @Test
    @DisplayName("QA D204: a second, different payment on a paid dispense is refused")
    void secondDifferentPaymentIsRefused() {
        PharmacyPaymentRequestDTO dto = request(PharmacyPaymentMethod.CASH);
        dto.setAmount(new BigDecimal("999999"));
        PharmacyPayment prior = new PharmacyPayment();
        prior.setAmount(new BigDecimal("2500"));
        prior.setPaymentMethod(PharmacyPaymentMethod.CASH);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(dispenseRepository.findLockedById(dispenseId)).thenReturn(Optional.of(dispense));
        when(paymentRepository.findFirstByDispense_IdOrderByCreatedAtAsc(dispenseId)).thenReturn(Optional.of(prior));

        assertThatThrownBy(() -> service.createPayment(dto))
                .isInstanceOf(com.example.hms.exception.BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getMessageKey())
                        .isEqualTo("pharmacy.payment.alreadyPaid"));
        verify(paymentRepository, never()).save(any());
    }

    @Test
    @DisplayName("QA D204: the same payment sent twice answers with the first one")
    void repeatedPaymentIsIdempotent() {
        PharmacyPaymentRequestDTO dto = request(PharmacyPaymentMethod.CASH);
        PharmacyPayment prior = new PharmacyPayment();
        prior.setAmount(new BigDecimal("2500.00"));
        prior.setPaymentMethod(PharmacyPaymentMethod.CASH);
        PharmacyPaymentResponseDTO priorDto = PharmacyPaymentResponseDTO.builder().build();
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(dispenseRepository.findLockedById(dispenseId)).thenReturn(Optional.of(dispense));
        when(paymentRepository.findFirstByDispense_IdOrderByCreatedAtAsc(dispenseId)).thenReturn(Optional.of(prior));
        lenient().when(paymentRepository.sumPostedForDispense(dispenseId)).thenReturn(new BigDecimal("2500"));
        when(paymentMapper.toResponseDTO(prior)).thenReturn(priorDto);

        assertThat(service.createPayment(dto)).isSameAs(priorDto);
        verify(paymentRepository, never()).save(any());
    }

    /** Review of #1408: the patient paid their 625 share of a 2 500 fill; the insurer's share is now {@code insurer}. */
    private FillCoverShare paidShareThenInsurerShareIs(String insurer) {
        FillCoverShare cover = mock(FillCoverShare.class);
        service.setFillCoverShare(cover);
        // Lenient: the refusals were already refused before the top-up, without reading the shares.
        lenient().when(cover.insurerShare(dispense, hospitalId)).thenReturn(new BigDecimal(insurer));
        PharmacyPayment prior = new PharmacyPayment();
        prior.setId(UUID.randomUUID());
        prior.setDispense(dispense);
        prior.setAmount(new BigDecimal("625"));
        prior.setPaymentMethod(PharmacyPaymentMethod.CASH);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(dispenseRepository.findLockedById(dispenseId)).thenReturn(Optional.of(dispense));
        when(paymentRepository.findFirstByDispense_IdOrderByCreatedAtAsc(dispenseId)).thenReturn(Optional.of(prior));
        lenient().when(paymentRepository.sumPostedForDispense(dispenseId)).thenReturn(new BigDecimal("625"));
        return cover;
    }

    private void stubRecording() {
        when(roleValidator.getCurrentUserId()).thenReturn(userId);
        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findById(hospitalId)).thenReturn(Optional.of(hospital));
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        when(paymentMapper.toEntity(any(), any(), any(), any(), any())).thenAnswer(inv -> {
            PharmacyPaymentRequestDTO sent = inv.getArgument(0);
            PharmacyPayment p = new PharmacyPayment();
            p.setAmount(sent.getAmount());
            p.setPaymentMethod(sent.getPaymentMethod());
            return p;
        });
        when(paymentRepository.save(any())).thenAnswer(inv -> {
            PharmacyPayment p = inv.getArgument(0);
            p.setId(UUID.randomUUID());
            return p;
        });
        when(paymentMapper.toResponseDTO(any())).thenReturn(PharmacyPaymentResponseDTO.builder().build());
    }

    @Test
    @DisplayName("Review of #1408: after the claim is rejected, the rest of the charge is taken as an audited top-up")
    void topUp_afterARejectedClaim() {
        paidShareThenInsurerShareIs("0");
        stubRecording();
        PharmacyPaymentRequestDTO rest = request(PharmacyPaymentMethod.CASH);
        rest.setAmount(new BigDecimal("1875"));

        assertThat(service.createPayment(rest)).isNotNull();

        verify(paymentRepository).save(any());
        verify(support).logPaymentPostedAfterCommit(
                org.mockito.ArgumentMatchers.startsWith("Pharmacy top-up payment CASH"), any(), eq("PHARMACY_PAYMENT"), eq(hospitalId));
    }

    @Test
    @DisplayName("Review of #1408: after the plan's rate drops, the difference is taken, even when it equals the first payment")
    void topUp_afterTheRateDrops() {
        paidShareThenInsurerShareIs("1250");
        stubRecording();
        PharmacyPaymentRequestDTO difference = request(PharmacyPaymentMethod.CASH);
        difference.setAmount(new BigDecimal("625")); // 1 250 owed now, 625 paid

        assertThat(service.createPayment(difference)).isNotNull();

        verify(paymentRepository).save(any());
        verify(support).logPaymentPostedAfterCommit(
                org.mockito.ArgumentMatchers.startsWith("Pharmacy top-up payment"), any(), any(), eq(hospitalId));
    }

    @Test
    @DisplayName("Review of #1408: a second payment above the difference is refused as already paid")
    void topUp_overpaymentIsRefused() {
        paidShareThenInsurerShareIs("1250");
        PharmacyPaymentRequestDTO tooMuch = request(PharmacyPaymentMethod.CASH);
        tooMuch.setAmount(new BigDecimal("1875")); // only 625 is owed

        assertThatThrownBy(() -> service.createPayment(tooMuch))
                .isInstanceOf(BusinessException.class)
                .extracting("messageKey").isEqualTo("pharmacy.payment.alreadyPaid");
        verify(paymentRepository, never()).save(any());
    }

    @Test
    @DisplayName("Review of #1408: with nothing more owed, a second payment is refused as before")
    void topUp_nothingOwedRefusesASecondPayment() {
        paidShareThenInsurerShareIs("1875");
        PharmacyPaymentRequestDTO again = request(PharmacyPaymentMethod.CASH);
        again.setAmount(new BigDecimal("100"));

        assertThatThrownBy(() -> service.createPayment(again))
                .extracting("messageKey").isEqualTo("pharmacy.payment.alreadyPaid");
        verify(paymentRepository, never()).save(any());
    }

    @Test
    @DisplayName("Review of #1408: a top-up sent again answers with the top-up already recorded")
    void topUp_sentAgainIsAReplay() {
        paidShareThenInsurerShareIs("0");
        when(paymentRepository.sumPostedForDispense(dispenseId)).thenReturn(new BigDecimal("2500"));
        PharmacyPayment recorded = new PharmacyPayment();
        recorded.setId(UUID.randomUUID());
        recorded.setDispense(dispense);
        recorded.setAmount(new BigDecimal("1875"));
        recorded.setPaymentMethod(PharmacyPaymentMethod.CASH);
        when(paymentRepository.findByDispense_IdAndStatus(dispenseId,
                com.example.hms.enums.PharmacyPaymentStatus.POSTED)).thenReturn(java.util.List.of(recorded));
        PharmacyPaymentResponseDTO recordedDto = PharmacyPaymentResponseDTO.builder().build();
        when(paymentMapper.toResponseDTO(recorded)).thenReturn(recordedDto);
        PharmacyPaymentRequestDTO again = request(PharmacyPaymentMethod.CASH);
        again.setAmount(new BigDecimal("1875"));

        assertThat(service.createPayment(again)).isSameAs(recordedDto);
        verify(paymentRepository, never()).save(any());
    }

    @Test
    @DisplayName("QA D264: 999 999 XOF on a 9-tablet dispense is refused; the amount must be the charge")
    void overpaymentOnNineTabletsIsRefused() {
        dispense.setQuantityDispensed(new BigDecimal("9"));
        PharmacyPaymentRequestDTO dto = request(PharmacyPaymentMethod.CASH);
        dto.setAmount(new BigDecimal("999999"));
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(dispenseRepository.findLockedById(dispenseId)).thenReturn(Optional.of(dispense));

        assertThatThrownBy(() -> service.createPayment(dto))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getMessageKey())
                        .isEqualTo("pharmacy.payment.amountMismatch"));
        verify(paymentRepository, never()).save(any());
    }

    @Test
    @DisplayName("QA D828: the refusal names the charge grouped and in F CFA, never a bare figure or XOF")
    void chargeMismatchNamesTheChargeInFCfa() {
        dispense.setQuantityDispensed(new BigDecimal("9")); // 9 x 250 = 2 250
        PharmacyPaymentRequestDTO dto = request(PharmacyPaymentMethod.CASH);
        dto.setAmount(new BigDecimal("999999"));
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(dispenseRepository.findLockedById(dispenseId)).thenReturn(Optional.of(dispense));

        BusinessException refused = (BusinessException) org.assertj.core.api.Assertions
                .catchThrowable(() -> service.createPayment(dto));

        org.springframework.context.MessageSource bundles = com.example.hms.i18n.TestMessageSources.bundles();
        java.util.function.Function<java.util.Locale, String> render = locale -> bundles
                .getMessage(refused.getMessageKey(), refused.getArgs(), locale)
                .replace(' ', ' ').replace(' ', ' ');
        assertThat(render.apply(java.util.Locale.FRENCH))
                .isEqualTo("Le montant doit être celui de la délivrance : 2 250 F CFA.");
        assertThat(render.apply(java.util.Locale.forLanguageTag("es")))
                .isEqualTo("El importe debe ser el de la dispensación: 2.250 F CFA.");
        assertThat(render.apply(java.util.Locale.ENGLISH))
                .isEqualTo("The amount must be the dispense charge: 2,250 F CFA.");
    }

    @Test
    @DisplayName("QA D264: an underpayment is refused too")
    void underpaymentIsRefused() {
        PharmacyPaymentRequestDTO dto = request(PharmacyPaymentMethod.CASH);
        dto.setAmount(new BigDecimal("1"));
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(dispenseRepository.findLockedById(dispenseId)).thenReturn(Optional.of(dispense));

        assertThatThrownBy(() -> service.createPayment(dto))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getMessageKey())
                        .isEqualTo("pharmacy.payment.amountMismatch"));
        verify(paymentRepository, never()).save(any());
    }

    @Test
    @DisplayName("QA D264: a dispense whose medication has no price cannot be paid")
    void unpricedDispenseIsRefused() {
        inventoryItem.setUnitPrice(null);
        PharmacyPaymentRequestDTO dto = request(PharmacyPaymentMethod.CASH);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(dispenseRepository.findLockedById(dispenseId)).thenReturn(Optional.of(dispense));

        assertThatThrownBy(() -> service.createPayment(dto))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getMessageKey())
                        .isEqualTo("pharmacy.payment.noPrice"));
        verify(paymentRepository, never()).save(any());
    }

    /* PR11-idempotency */
    @Test
    @DisplayName("PR 11 (QA D2430): a keyed checkout stores its key and is flushed")
    void d2430_aKeyedPaymentStoresItsKey() {
        PharmacyPaymentRequestDTO dto = request(PharmacyPaymentMethod.CASH);
        UUID key = UUID.randomUUID();
        dto.setClientRequestId(key);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(roleValidator.getCurrentUserId()).thenReturn(userId);
        when(dispenseRepository.findLockedById(dispenseId)).thenReturn(Optional.of(dispense));
        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findById(hospitalId)).thenReturn(Optional.of(hospital));
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        when(paymentMapper.toEntity(any(), any(), any(), any(), any())).thenReturn(new PharmacyPayment());
        when(paymentRepository.saveAndFlush(any())).thenAnswer(inv -> {
            PharmacyPayment p = inv.getArgument(0);
            p.setId(UUID.randomUUID());
            return p;
        });
        when(paymentMapper.toResponseDTO(any())).thenReturn(PharmacyPaymentResponseDTO.builder().build());

        service.createPayment(dto);

        org.mockito.ArgumentCaptor<PharmacyPayment> saved = org.mockito.ArgumentCaptor.forClass(PharmacyPayment.class);
        verify(paymentRepository).saveAndFlush(saved.capture());
        assertThat(saved.getValue().getClientRequestId()).isEqualTo(key);
        verify(paymentRepository, never()).save(any());
    }

    @Test
    @DisplayName("PR 11 (QA D2430): a checkout retried with its key answers with the first and records nothing")
    void d2430_aRetriedPaymentIsAnsweredAgain() {
        PharmacyPaymentRequestDTO dto = request(PharmacyPaymentMethod.CASH);
        UUID key = UUID.randomUUID();
        dto.setClientRequestId(key);
        PharmacyPayment prior = new PharmacyPayment();
        prior.setId(UUID.randomUUID());
        prior.setDispense(dispense);
        prior.setAmount(new BigDecimal("2500"));
        prior.setPaymentMethod(PharmacyPaymentMethod.CASH);
        prior.setClientRequestId(key);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(dispenseRepository.findLockedById(dispenseId)).thenReturn(Optional.of(dispense));
        when(paymentRepository.findByHospital_IdAndClientRequestId(hospitalId, key)).thenReturn(Optional.of(prior));
        when(paymentMapper.toResponseDTO(prior)).thenReturn(PharmacyPaymentResponseDTO.builder().build());

        PharmacyPaymentResponseDTO answer = service.createPayment(dto);
        assertThat(answer).isNotNull();
        // An earlier payment: today's list price may not be what it charged, so no price line and no insurer share.
        assertThat(answer.getReceipt()).isNotNull();
        assertThat(answer.getReceipt().getUnitPrice()).isNull();
        assertThat(answer.getReceipt().getLineTotal()).isNull();
        assertThat(answer.getReceipt().getInsurerShare()).isNull();
        verify(paymentRepository, never()).save(any());
        verify(paymentRepository, never()).saveAndFlush(any());
        verify(mobileMoneyGateway, never()).charge(any());
    }

    @Test
    @DisplayName("PR 11 (QA D2430): the key of another dispense's payment is refused, never answered")
    void d2430_theKeyOfAnotherPaymentIsRefused() {
        PharmacyPaymentRequestDTO dto = request(PharmacyPaymentMethod.CASH);
        UUID key = UUID.randomUUID();
        dto.setClientRequestId(key);
        Dispense other = new Dispense();
        other.setId(UUID.randomUUID());
        PharmacyPayment prior = new PharmacyPayment();
        prior.setDispense(other);
        prior.setAmount(new BigDecimal("2500"));
        prior.setPaymentMethod(PharmacyPaymentMethod.CASH);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(dispenseRepository.findLockedById(dispenseId)).thenReturn(Optional.of(dispense));
        when(paymentRepository.findByHospital_IdAndClientRequestId(hospitalId, key)).thenReturn(Optional.of(prior));

        assertThatThrownBy(() -> service.createPayment(dto))
                .isInstanceOf(com.example.hms.exception.ConflictException.class);
        verify(paymentRepository, never()).saveAndFlush(any());
    }

    /* PR11-idempotency-race */
    @Test
    @DisplayName("PR 11 (QA D2430): a key another dispense took meanwhile (V310 index) is a 409, any other violation is not hidden")
    void d2430_aKeyTakenMeanwhileIsAConflict() {
        PharmacyPaymentRequestDTO dto = request(PharmacyPaymentMethod.CASH);
        dto.setClientRequestId(UUID.randomUUID());
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(roleValidator.getCurrentUserId()).thenReturn(userId);
        when(dispenseRepository.findLockedById(dispenseId)).thenReturn(Optional.of(dispense));
        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findById(hospitalId)).thenReturn(Optional.of(hospital));
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        when(paymentMapper.toEntity(any(), any(), any(), any(), any())).thenAnswer(inv -> new PharmacyPayment());
        when(paymentRepository.saveAndFlush(any()))
                .thenThrow(new org.springframework.dao.DataIntegrityViolationException(
                        "duplicate key value violates unique constraint \"uk_pp_hospital_client_request\""))
                .thenThrow(new org.springframework.dao.DataIntegrityViolationException("fk_pp_patient"));

        assertThatThrownBy(() -> service.createPayment(dto))
                .isInstanceOf(com.example.hms.exception.ConflictException.class);
        assertThatThrownBy(() -> service.createPayment(dto))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    }

    @Test
    @org.junit.jupiter.api.DisplayName("QA r127 A-19: the patient's own payment row names the medicine paid for")
    void thePatientsOwnPaymentRowNamesTheMedicine() {
        UUID patientId = UUID.randomUUID();
        com.example.hms.model.pharmacy.Dispense dispense = new com.example.hms.model.pharmacy.Dispense();
        dispense.setMedicationName("Amoxicilline 500 mg");
        PharmacyPayment forAMedicine = new PharmacyPayment();
        forAMedicine.setDispense(dispense);
        PharmacyPayment withoutADispense = new PharmacyPayment();
        org.springframework.data.domain.Pageable page = org.springframework.data.domain.PageRequest.of(0, 20);
        when(paymentRepository.findByPatientId(patientId, page))
            .thenReturn(new org.springframework.data.domain.PageImpl<>(java.util.List.of(forAMedicine, withoutADispense)));
        when(paymentMapper.toResponseDTO(any())).thenAnswer(inv -> PharmacyPaymentResponseDTO.builder().build());

        java.util.List<PharmacyPaymentResponseDTO> rows = service.listByPatientForSelf(patientId, page).getContent();

        assertThat(rows).extracting(PharmacyPaymentResponseDTO::getMedicationName)
            .containsExactly("Amoxicilline 500 mg", null);
    }
}

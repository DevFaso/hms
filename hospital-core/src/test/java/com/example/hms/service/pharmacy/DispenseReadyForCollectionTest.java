package com.example.hms.service.pharmacy;

import static org.mockito.Mockito.doReturn;
import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.CdsAlertSeverity;
import com.example.hms.enums.StockTransactionType;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.pharmacy.Dispense;
import com.example.hms.model.pharmacy.StockTransaction;
import com.example.hms.payload.dto.pharmacy.CdsAlertResult;
import com.example.hms.payload.dto.pharmacy.DispenseResponseDTO;
import org.mockito.ArgumentCaptor;
import com.example.hms.enums.DispenseStatus;
import com.example.hms.enums.DispenseVerificationStatus;
import com.example.hms.enums.ReadyCancelReason;
import com.example.hms.enums.RefillStatus;
import com.example.hms.payload.dto.pharmacy.CancelReadyRequestDTO;
import com.example.hms.payload.dto.pharmacy.HandOverRequestDTO;
import java.time.LocalDateTime;
import com.example.hms.enums.PharmacyClaimStatus;
import com.example.hms.enums.PrescriptionStatus;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ConflictException;
import com.example.hms.i18n.TestMessageSources;
import com.example.hms.mapper.pharmacy.DispenseMapper;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.Prescription;
import com.example.hms.model.User;
import com.example.hms.model.medication.MedicationCatalogItem;
import com.example.hms.model.pharmacy.InventoryItem;
import com.example.hms.model.pharmacy.Pharmacy;
import com.example.hms.model.pharmacy.StockLot;
import com.example.hms.payload.dto.pharmacy.DispenseRequestDTO;
import com.example.hms.repository.MedicationCatalogItemRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.PrescriptionRepository;
import com.example.hms.repository.RefillRequestRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.pharmacy.DispenseRepository;
import com.example.hms.repository.pharmacy.InventoryItemRepository;
import com.example.hms.repository.pharmacy.PharmacyRepository;
import com.example.hms.repository.pharmacy.PrescriptionRoutingDecisionRepository;
import com.example.hms.repository.pharmacy.StockLotRepository;
import com.example.hms.repository.pharmacy.StockTransactionRepository;
import com.example.hms.utility.LotBarcode;
import com.example.hms.utility.MessageUtil;
import com.example.hms.utility.RoleValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.i18n.LocaleContextHolder;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Ready for collection (G15): the prepared-fill paths of
 * {@link DispenseServiceImpl}. The one-step dispense keeps its own test,
 * {@code DispenseServiceImplTest}.
 */
@ExtendWith(MockitoExtension.class)
class DispenseReadyForCollectionTest {

    /** QA D1069: every cancel of a fill names why (the service refuses one without). */
    private static final String CANCEL_REASON = "Erreur de délivrance : mauvais dosage";

    @Mock private DispenseRepository dispenseRepository;
    @Mock private PrescriptionRepository prescriptionRepository;
    @Mock private PatientRepository patientRepository;
    @Mock private PharmacyRepository pharmacyRepository;
    @Mock private StockLotRepository stockLotRepository;
    @Mock private InventoryItemRepository inventoryItemRepository;
    @Mock private StockTransactionRepository stockTransactionRepository;
    @Mock private UserRepository userRepository;
    @Mock private MedicationCatalogItemRepository medicationCatalogItemRepository;
    @Mock private RefillRequestRepository refillRequestRepository;
    @Mock private DispenseMapper dispenseMapper;
    @Mock private RoleValidator roleValidator;
    @Mock private PharmacyServiceSupport support;
    @Mock private CdsCheckService cdsCheckService;
    @Mock private PrescriberPharmacyNotifier prescriberNotifier;
    @Mock private PrescriptionRoutingDecisionRepository routingDecisionRepository;
    @Mock private PreparedFillVoider preparedFillVoider;
    @Mock private jakarta.persistence.EntityManager entityManager;

    @org.mockito.Spy
    private ControlledSubstanceGuard controlledSubstanceGuard =
        new ControlledSubstanceGuard(new PrescriptionControlledResolver(null) {
            // QA D922: the guard reads the catalogue (the test's @Mock repository, assigned after this
            // initialiser runs, so it is looked up at each call).
            @Override
            public boolean catalogControlled(UUID hospitalId, UUID catalogItemId, String medicationCode) {
                return new PrescriptionControlledResolver(medicationCatalogItemRepository)
                    .catalogControlled(hospitalId, catalogItemId, medicationCode);
            }
        });

    static final LocalDate TODAY = LocalDate.of(2026, 10, 7);

    /** QA D922: the order's catalogue item is controlled at its hospital; the prescriber's tick is unset. */
    void catalogueControlledWithoutTick() {
        UUID morphineItem = UUID.randomUUID();
        com.example.hms.model.medication.MedicationCatalogItem morphine =
            new com.example.hms.model.medication.MedicationCatalogItem();
        morphine.setControlled(true);
        when(medicationCatalogItemRepository.findByIdAndHospital_Id(morphineItem, hospitalId)).thenReturn(Optional.of(morphine));
        prescription.setMedicationCatalogItemId(morphineItem);
        prescription.setControlledSubstance(false);
    }
    static final java.time.Clock FIXED_CLOCK = java.time.Clock.fixed(
            TODAY.atTime(9, 0).toInstant(java.time.ZoneOffset.UTC), java.time.ZoneOffset.UTC);

    @org.mockito.Spy
    private DispenseVerificationService dispenseVerificationService = new DispenseVerificationService(FIXED_CLOCK);

    @org.mockito.Spy
    private java.time.Clock clock = FIXED_CLOCK;

    /** G13: the work-queue claim; exit-path releases are verified where they matter. */
    @Mock private com.example.hms.service.pharmacy.PrescriptionQueueClaimService queueClaimService;

    /** QA D404: the money follows a cancelled dispense. */
    @Mock private PharmacyPaymentVoider paymentVoider;

    @Mock private com.example.hms.service.pharmacy.PrescriptionControlledResolver controlledResolver;

    /** QA D792: real, over an empty stay history, so the guards apply the rule itself. */
    @org.mockito.Spy
    private com.example.hms.service.EndedStayOrderGuard endedStayOrders =
        new com.example.hms.service.EndedStayOrderGuard(mock(com.example.hms.repository.AdmissionRepository.class));

    /** QA D792 (#953 review, round 2): ends an ended-stay order once its hold goes. */

    @Mock private com.example.hms.service.StayOrderDiscontinuation stayOrderDiscontinuation;


    /** QA D964: FEFO is followed unless a test says otherwise (null = no override recorded). */
    @org.mockito.Mock private FefoLotPolicy fefoLotPolicy;
    @InjectMocks
    private DispenseServiceImpl service;

    final UUID prescriptionId = UUID.randomUUID();
    final UUID patientId = UUID.randomUUID();
    final UUID pharmacyId = UUID.randomUUID();
    final UUID hospitalId = UUID.randomUUID();
    final UUID userId = UUID.randomUUID();
    final UUID stockLotId = UUID.randomUUID();

    Hospital hospital;
    Pharmacy pharmacy;
    Prescription prescription;
    Patient patient;
    User user;
    StockLot stockLot;
    InventoryItem inventoryItem;

    @BeforeEach
    void setUp() {
        MessageUtil.setMessageSource(TestMessageSources.bundles());
        LocaleContextHolder.setLocale(Locale.ENGLISH);

        hospital = new Hospital();
        hospital.setId(hospitalId);
        pharmacy = Pharmacy.builder().hospital(hospital).name("Main Pharmacy").build();
        pharmacy.setId(pharmacyId);

        patient = new Patient();
        patient.setId(patientId);

        prescription = new Prescription();
        // QA D512: a fill needs a pharmacist verification.
        prescription.setPharmacistVerifiedAt(java.time.LocalDateTime.now());
        prescription.setId(prescriptionId);
        prescription.setStatus(PrescriptionStatus.SIGNED);
        prescription.setMedicationName("Amoxicillin");
        prescription.setQuantity(BigDecimal.TEN);
        prescription.setHospital(hospital);
        prescription.setPatient(patient);

        user = new User();
        user.setId(userId);

        MedicationCatalogItem catalogItem = new MedicationCatalogItem();
        catalogItem.setId(UUID.randomUUID());
        catalogItem.setGenericName("Amoxicillin");
        inventoryItem = InventoryItem.builder()
                .pharmacy(pharmacy)
                .medicationCatalogItem(catalogItem)
                .quantityOnHand(BigDecimal.valueOf(100))
                .build();
        inventoryItem.setId(UUID.randomUUID());
        stockLot = StockLot.builder()
                .inventoryItem(inventoryItem)
                .lotNumber("AMX-2291")
                .expiryDate(TODAY.plusMonths(9))
                .remainingQuantity(BigDecimal.valueOf(50))
                .barcodeValue(LotBarcode.mint())
                .build();
        stockLot.setId(stockLotId);
        // QA D4181 (r81): a fill leaves only from an item that is priced or documented as free. The fixture's
        // item is documented free (no charge, as these tests assumed of an unpriced item); a test about money
        // prices it and withdraws the reason.
        inventoryItem.setFreeOfChargeReason("Programme national (fixture)");
        org.mockito.Mockito.lenient().when(inventoryItemRepository
                .findByPharmacyIdAndMedicationCatalogItemId(any(), any())).thenReturn(Optional.of(inventoryItem));
        org.mockito.Mockito.lenient().when(medicationCatalogItemRepository.findById(catalogItem.getId()))
                .thenReturn(Optional.of(inventoryItem.getMedicationCatalogItem()));
        stockMovesLikeTheDatabase();
    }

    /**
     * The atomic stock UPDATEs (#825 security finding 1) act on the fixture
     * as the database would: a decrement applies only when enough is left.
     */
    private void stockMovesLikeTheDatabase() {
        org.mockito.Mockito.lenient().when(stockLotRepository.decrementRemaining(any(), any(), any()))
                .thenAnswer(inv -> {
                    java.math.BigDecimal q = inv.getArgument(1);
                    if (stockLot.getRemainingQuantity().compareTo(q) < 0) return 0;
                    stockLot.setRemainingQuantity(stockLot.getRemainingQuantity().subtract(q));
                    return 1;
                });
        org.mockito.Mockito.lenient().when(stockLotRepository.incrementRemaining(any(), any(), any()))
                .thenAnswer(inv -> {
                    stockLot.setRemainingQuantity(stockLot.getRemainingQuantity().add(inv.getArgument(1)));
                    return 1;
                });
        org.mockito.Mockito.lenient().when(inventoryItemRepository.decrementOnHand(any(), any(), any()))
                .thenAnswer(inv -> {
                    java.math.BigDecimal q = inv.getArgument(1);
                    if (inventoryItem.getQuantityOnHand().compareTo(q) < 0) return 0;
                    inventoryItem.setQuantityOnHand(inventoryItem.getQuantityOnHand().subtract(q));
                    return 1;
                });
        org.mockito.Mockito.lenient().when(inventoryItemRepository.incrementOnHand(any(), any(), any()))
                .thenAnswer(inv -> {
                    inventoryItem.setQuantityOnHand(inventoryItem.getQuantityOnHand().add(inv.getArgument(1)));
                    return 1;
                });
    }

    @org.junit.jupiter.api.AfterEach
    void resetLocale() {
        LocaleContextHolder.resetLocaleContext();
    }

    DispenseRequestDTO request() {
        return DispenseRequestDTO.builder()
                .prescriptionId(prescriptionId)
                .patientId(patientId)
                .pharmacyId(pharmacyId)
                // QA D4181 (r81): the product the fill is priced on (the lot's, when a lot is named).
                .medicationCatalogItemId(inventoryItem.getMedicationCatalogItem().getId())
                .medicationName("Amoxicillin")
                .quantityRequested(BigDecimal.TEN)
                .quantityDispensed(BigDecimal.TEN)
                // QA D1141: every fill carries its unit (the server refuses one without).
                .unit("capsule")
                .build();
    }

    @Nested
    @DisplayName("one-step dispense (AC-15, AC-3)")
    class OneStep {

        @ParameterizedTest
        @EnumSource(value = DispenseStatus.class, names = {"PENDING", "CANCELLED"})
        @DisplayName("a client may not assert PENDING or CANCELLED: 400, nothing read or written")
        void clientCannotAssertStatus(DispenseStatus status) {
            DispenseRequestDTO dto = request();
            dto.setStatus(status);

            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(BusinessException.class)
                    .hasMessage("The dispense status cannot be set directly; use the ready-for-collection actions.");
            verify(prescriptionRepository, never()).findByIdForUpdate(any());
            verify(dispenseRepository, never()).save(any());
        }

        @Test
        @DisplayName("an open preparation refuses the one-step fill with 409, before any stock moves")
        void openPreparationRefusesOneStep() {
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(dispenseRepository.existsByPrescription_IdAndStatus(prescriptionId, DispenseStatus.PENDING))
                    .thenReturn(true);
            DispenseRequestDTO dto = request();
            dto.setStockLotId(stockLotId);

            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(ConflictException.class)
                    .hasMessage("A fill is prepared for this prescription. Hand it over or cancel the preparation first.");
            verify(stockLotRepository, never()).save(any());
            verify(dispenseRepository, never()).save(any());
        }
    }

    /** Stubs the reads a successful ready makes, up to the save. */
    void stubReadyPath(boolean withLot) {
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(roleValidator.getCurrentUserId()).thenReturn(userId);
        when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        if (withLot) {
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));
        }
        when(dispenseMapper.toEntity(any(), any())).thenAnswer(inv -> {
            DispenseMapper.DispenseContext ctx = inv.getArgument(1);
            return Dispense.builder()
                    .prescription(ctx.prescription())
                    .patient(ctx.patient())
                    .pharmacy(ctx.pharmacy())
                    .stockLot(ctx.stockLot())
                    .dispensedByUser(ctx.dispensedByUser())
                    .medicationName("Amoxicillin")
                    .quantityRequested(BigDecimal.TEN)
                    .quantityDispensed(BigDecimal.TEN)
                    .build();
        });
        // lenient: a test that makes the save fail never reaches the mapping
        org.mockito.Mockito.lenient().when(dispenseRepository.save(any(Dispense.class))).thenAnswer(inv -> {
            Dispense d = inv.getArgument(0);
            d.setId(UUID.randomUUID());
            return d;
        });
        org.mockito.Mockito.lenient().when(dispenseMapper.toResponseDTO(any(Dispense.class)))
                .thenAnswer(inv -> DispenseResponseDTO.builder()
                        .status(((Dispense) inv.getArgument(0)).getStatus().name()).build());
    }

    @Nested
    @DisplayName("mark ready (AC-1, AC-2, AC-3, AC-17)")
    class MarkReady {

        @Test
        @DisplayName("QA D964: a prepared fill that skips a shorter-dated lot with no reason is refused; nothing is set aside")
        void aPreparationSkippingTheShorterDatedLotIsRefused() {
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            org.mockito.Mockito.lenient().when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any()))
                    .thenReturn(Optional.of(prescription));
            when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            org.mockito.Mockito.lenient().when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));
            DispenseRequestDTO dto = request();
            dto.setStockLotId(stockLotId);
            when(fefoLotPolicy.requireFefoOrReason(eq(stockLot), org.mockito.ArgumentMatchers.isNull()))
                    .thenThrow(new BusinessException("pharmacy.fefo.reasonRequired", "R16-MOR-COURT", "1 déc. 2026"));

            assertThatThrownBy(() -> service.markReadyForCollection(dto))
                    .isInstanceOf(BusinessException.class)
                    .extracting("messageKey").isEqualTo("pharmacy.fefo.reasonRequired");
            verify(stockLotRepository, never()).decrementRemaining(any(), any(), any());
            verify(dispenseRepository, never()).save(any());
        }

        @Test
        @DisplayName("AC-1: a PENDING row, not handed over, prepared and dispensed by the caller; stock moves, the order does not")
        void preparesAPendingFill() {
            stubReadyPath(true);
            DispenseRequestDTO dto = request();
            dto.setStockLotId(stockLotId);

            DispenseResponseDTO result = service.markReadyForCollection(dto);

            assertThat(result.getStatus()).isEqualTo("PENDING");
            ArgumentCaptor<Dispense> saved = ArgumentCaptor.forClass(Dispense.class);
            verify(dispenseRepository).save(saved.capture());
            assertThat(saved.getValue().getStatus()).isEqualTo(DispenseStatus.PENDING);
            assertThat(saved.getValue().getDispensedAt()).isNull();
            assertThat(saved.getValue().getPreparedByUser()).isSameAs(user);
            assertThat(saved.getValue().getDispensedByUser()).isSameAs(user);
            // the lot and the inventory come off the shelf, with a DISPENSE movement
            assertThat(stockLot.getRemainingQuantity()).isEqualByComparingTo("40");
            assertThat(inventoryItem.getQuantityOnHand()).isEqualByComparingTo("90");
            ArgumentCaptor<StockTransaction> tx = ArgumentCaptor.forClass(StockTransaction.class);
            verify(stockTransactionRepository).save(tx.capture());
            assertThat(tx.getValue().getTransactionType()).isEqualTo(StockTransactionType.DISPENSE);
            // the prescription is untouched and the prescriber hears nothing
            assertThat(prescription.getStatus()).isEqualTo(PrescriptionStatus.SIGNED);
            verify(prescriptionRepository, never()).save(any());
            verify(dispenseRepository, never()).sumQuantityDispensedForPrescription(any(), any());
            verifyNoInteractions(prescriberNotifier);
            verify(support).logAudit(eq(AuditEventType.DISPENSE_READY), anyString(), anyString(), eq("DISPENSE"));
            verify(support).notifyReadyForCollection(any(), eq(patient), eq(pharmacy));
            verify(support, never()).notifyDispensed(any(), any(), any());
            verify(prescriptionRepository, never()).findById(any());
        }

        @Test
        @DisplayName("AC-1: the wristband is not checked at ready, even when one is sent")
        void patientScanIsIgnoredAtReady() {
            stubReadyPath(false);
            DispenseRequestDTO dto = request();
            dto.setPatientScanValue(UUID.randomUUID().toString()); // somebody else

            assertThatCode(() -> service.markReadyForCollection(dto)).doesNotThrowAnyException();
            ArgumentCaptor<Dispense> saved = ArgumentCaptor.forClass(Dispense.class);
            verify(dispenseRepository).save(saved.capture());
            assertThat(saved.getValue().getPatientScanValue()).isNull();
        }

        @ParameterizedTest
        @EnumSource(value = PrescriptionStatus.class, names = {"CANCELLED", "DISCONTINUED", "PENDING_CLARIFICATION",
                "PARTNER_ACCEPTED", "SENT_TO_PARTNER", "DISPENSED", "DRAFT", "PENDING_SIGNATURE"})
        @DisplayName("AC-2: an order that cannot be dispensed cannot be prepared: 400, nothing written, no SMS")
        void notDispensableIsRefused(PrescriptionStatus status) {
            prescription.setStatus(status);
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));

            DispenseRequestDTO req = request();
            assertThatThrownBy(() -> service.markReadyForCollection(req))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("not in a dispensable state");
            assertNothingPrepared();
        }

        @Test
        @DisplayName("AC-2: a controlled substance without 2FA is refused like a dispense")
        void controlledSubstanceIsRefused() {
            prescription.setControlledSubstance(true);
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));

            DispenseRequestDTO req = request();
            assertThatThrownBy(() -> service.markReadyForCollection(req))
                    .isInstanceOf(BusinessException.class)
                    .extracting("messageKey").isEqualTo("prescription.safeguard.CONTROLLED_SUBSTANCE.dispense");
            assertNothingPrepared();
        }

        /**
         * Round-18 merge (QA D922 at the dispense): the catalogue marks the drug
         * controlled, the prescriber left the tick unset, and the order carries
         * no two-factor proof. It is refused like a ticked one; before, it was
         * prepared as an ordinary drug.
         */
        @Test
        @DisplayName("QA D922: a catalogue-controlled order without 2FA is refused whatever the tick")
        void catalogueControlledSubstanceIsRefused() {
            catalogueControlledWithoutTick();
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));

            DispenseRequestDTO req = request();
            assertThatThrownBy(() -> service.markReadyForCollection(req))
                    .isInstanceOf(BusinessException.class)
                    .extracting("messageKey").isEqualTo("prescription.safeguard.CONTROLLED_SUBSTANCE.dispense");
            assertNothingPrepared();
        }

        @Test
        @DisplayName("QA D1141: a prepared fill with no unit, of an order with none, is refused; the shelf is left alone")
        void aPreparedFillWithoutAUnitIsRefused() {
            prescription.setQuantityUnit(null);
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any()))
                    .thenReturn(Optional.of(prescription));
            DispenseRequestDTO dto = request();
            dto.setUnit(" ");
            dto.setStockLotId(stockLotId);

            assertThatThrownBy(() -> service.markReadyForCollection(dto))
                    .isInstanceOf(BusinessException.class)
                    .extracting("messageKey").isEqualTo("dispense.unit.required");
            assertThat(stockLot.getRemainingQuantity()).isEqualByComparingTo("50");
            assertNothingPrepared();
        }

        @Test
        @DisplayName("AC-2: an expired lot is refused and the shelf is left alone")
        void expiredLotIsRefused() {
            stockLot.setExpiryDate(TODAY.minusDays(1));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));
            DispenseRequestDTO dto = request();
            dto.setStockLotId(stockLotId);

            assertThatThrownBy(() -> service.markReadyForCollection(dto))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("expired on");
            assertThat(stockLot.getRemainingQuantity()).isEqualByComparingTo("50");
            assertNothingPrepared();
        }

        @Test
        @DisplayName("QA D779: half a tablet is not prepared either; the shelf is left alone")
        void aFractionOfATabletIsNotPrepared() {
            inventoryItem.setUnit("comprimé");
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));
            DispenseRequestDTO dto = request();
            dto.setStockLotId(stockLotId);
            dto.setQuantityRequested(new BigDecimal("2.5"));
            dto.setQuantityDispensed(new BigDecimal("2.5"));

            assertThatThrownBy(() -> service.markReadyForCollection(dto))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("whole units");
            assertThat(stockLot.getRemainingQuantity()).isEqualByComparingTo("50");
            verify(stockLotRepository, never()).decrementRemaining(any(), any(), any());
            assertNothingPrepared();
        }

        @Test
        @DisplayName("AC-2: a CRITICAL CDS alert without an override reason is refused")
        void criticalCdsIsRefused() {
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(cdsCheckService.checkAtDispense(prescription, patientId)).thenReturn(
                    new CdsAlertResult(CdsAlertSeverity.CRITICAL, java.util.List.of("interaction"), true));

            DispenseRequestDTO req = request();
            assertThatThrownBy(() -> service.markReadyForCollection(req))
                    // QA D1102 class (round 19): the alerts come back as cards for the
                    // screen's override field, in a sentence without the old
                    // CDS_CRITICAL developer token (was hasMessageContaining("CDS_CRITICAL")).
                    .isInstanceOf(com.example.hms.cdshooks.CdsCriticalBlockException.class)
                    .hasMessageNotContaining("CDS_CRITICAL")
                    .extracting("cards", org.assertj.core.api.InstanceOfAssertFactories.LIST)
                    .hasSize(1);
            assertNothingPrepared();
        }

        @Test
        @DisplayName("AC-3: a second preparation of the same order is a 409, checked under the lock")
        void secondPreparationIsAConflict() {
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(dispenseRepository.existsByPrescription_IdAndStatus(prescriptionId, DispenseStatus.PENDING))
                    .thenReturn(true);

            DispenseRequestDTO req = request();
            assertThatThrownBy(() -> service.markReadyForCollection(req))
                    .isInstanceOf(ConflictException.class)
                    .hasMessage("This prescription already has a fill prepared for collection.");
            assertNothingPrepared();
        }

        @Test
        @DisplayName("AC-3: a lost race on the one-open-preparation index is a 409 too, not a 400")
        void lostIndexRaceIsAConflict() {
            stubReadyPath(false);
            when(dispenseRepository.save(any(Dispense.class)))
                    .thenThrow(new org.springframework.dao.DataIntegrityViolationException("uq_disp_one_pending_per_rx"));
            when(dispenseRepository.existsByPrescription_IdAndStatus(prescriptionId, DispenseStatus.PENDING))
                    .thenReturn(false, true);

            DispenseRequestDTO req = request();
            assertThatThrownBy(() -> service.markReadyForCollection(req))
                    .isInstanceOf(ConflictException.class)
                    .hasMessage("This prescription already has a fill prepared for collection.");
        }

        @Test
        @DisplayName("AC-15: a status in the ready body is refused")
        void statusInBodyIsRefused() {
            DispenseRequestDTO dto = request();
            dto.setStatus(DispenseStatus.COMPLETED);

            assertThatThrownBy(() -> service.markReadyForCollection(dto))
                    .isInstanceOf(BusinessException.class)
                    .hasMessage("The dispense status cannot be set directly; use the ready-for-collection actions.");
            assertNothingPrepared();
        }

        @Test
        @DisplayName("AC-17: with the flag off, ready is a 404 and the settings say so")
        void flagOffIsNotFound() {
            org.springframework.test.util.ReflectionTestUtils.setField(service, "readyForCollectionEnabled", false);

            DispenseRequestDTO req = request();
            assertThatThrownBy(() -> service.markReadyForCollection(req))
                    .isInstanceOf(ResourceNotFoundException.class)
                    .hasMessage("Ready for collection is not enabled.");
            assertThatThrownBy(() -> service.markReadyForCollectionTransactionally(req))
                    .isInstanceOf(ResourceNotFoundException.class)
                    .hasMessage("Ready for collection is not enabled.");
            verifyNoInteractions(prescriptionRepository);
            assertThat(service.isReadyForCollectionEnabled()).isFalse();
            assertNothingPrepared();
        }

        @Test
        @DisplayName("AC-17: the flag is on by default")
        void flagOnByDefault() {
            assertThat(service.isReadyForCollectionEnabled()).isTrue();
        }

        @Test
        @DisplayName("G13 AC-9/AC-10: preparing ends the work-queue claim, PREPARED, by the preparer as a queue role")
        void preparingEndsTheClaim() {
            stubReadyPath(false);

            service.markReadyForCollection(request());

            verify(queueClaimService).releaseOnExit(prescription,
                    com.example.hms.enums.QueueClaimReleaseReason.PREPARED, userId,
                    com.example.hms.enums.QueueClaimExitActor.QUEUE_ROLE);
        }

        private void assertNothingPrepared() {
            // G13 AC-9: a refused preparation keeps the work-queue claim.
            verify(queueClaimService, never()).releaseOnExit(any(), any(), any(), any());
            verify(dispenseRepository, never()).save(any());
            verify(stockLotRepository, never()).save(any());
            verify(stockTransactionRepository, never()).save(any());
            verify(support, never()).notifyReadyForCollection(any(), any(), any());
        }
    }

    /** A fill prepared earlier by {@link #user}, waiting at {@link #pharmacy}. */
    Dispense preparedFill() {
        Dispense d = Dispense.builder()
                .prescription(prescription)
                .patient(patient)
                .pharmacy(pharmacy)
                .stockLot(stockLot)
                .dispensedByUser(user)
                .preparedByUser(user)
                .medicationCatalogItem(inventoryItem.getMedicationCatalogItem())
                .medicationName("Amoxicillin")
                .quantityRequested(BigDecimal.TEN)
                .quantityDispensed(BigDecimal.TEN)
                .status(DispenseStatus.PENDING)
                .dispensedAt(null)
                .build();
        d.setId(dispenseId);
        return d;
    }

    /** Scope and lock succeed for {@code d}; the resync re-reads it (not managed in a unit test). */
    void stubLocked(Dispense d) {
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(dispenseRepository.findPrescriptionIdById(dispenseId)).thenReturn(Optional.of(prescriptionId));
        when(dispenseRepository.findById(dispenseId)).thenReturn(Optional.of(d));
        when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
        org.mockito.Mockito.lenient().when(dispenseMapper.toResponseDTO(any(Dispense.class)))
                .thenAnswer(inv -> DispenseResponseDTO.builder()
                        .id(((Dispense) inv.getArgument(0)).getId())
                        .status(((Dispense) inv.getArgument(0)).getStatus().name()).build());
    }

    /** The conditional UPDATE succeeds, and the resync sees what it wrote. */
    void stubHandOverWrites(Dispense d) {
        when(roleValidator.getCurrentUserId()).thenReturn(userId);
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        when(dispenseRepository.completePreparedFill(eq(dispenseId), any(), eq(user), any(), any(), any()))
                .thenAnswer(inv -> {
                    d.setStatus(DispenseStatus.COMPLETED);
                    d.setDispensedAt(inv.getArgument(1));
                    d.setVerificationStatus(inv.getArgument(3));
                    d.setPatientScanValue(inv.getArgument(4));
                    d.setScanVerifiedAt(inv.getArgument(5));
                    return 1;
                });
        org.mockito.Mockito.lenient()
                .when(dispenseRepository.sumQuantityDispensedForPrescription(prescriptionId, DispenseRepository.NOT_A_FILL))
                .thenReturn(BigDecimal.TEN);
    }

    final UUID dispenseId = UUID.randomUUID();

    @Mock private com.example.hms.repository.pharmacy.PharmacyPaymentRepository paymentRepository;
    @Mock private com.example.hms.repository.pharmacy.PharmacyClaimRepository claimRepository;

    /** QA D2675 (r65): the fill of {@link #preparedFill()} priced at 100 F CFA a capsule (charge 1 000). */
    Dispense pricedPreparedFill() {
        Dispense d = preparedFill();
        d.setMedicationCatalogItem(inventoryItem.getMedicationCatalogItem());
        inventoryItem.setUnitPrice(new BigDecimal("100"));
        inventoryItem.setFreeOfChargeReason(null);
        when(inventoryItemRepository.findByPharmacyIdAndMedicationCatalogItemId(pharmacyId,
                inventoryItem.getMedicationCatalogItem().getId())).thenReturn(Optional.of(inventoryItem));
        return d;
    }


    /** Policy rule 6 (V345): the real deferral gate over mocked stores, wired into the service under test. */
    @Mock private com.example.hms.repository.pharmacy.DispenseBillingDeferralRepository deferralRepository;
    @Mock private DispenseBillingDeferralFollowUp deferralFollowUp;

    DispenseBillingDeferralService wireTheDeferralGate() {
        org.mockito.Mockito.lenient().when(deferralRepository.save(any(
                com.example.hms.model.pharmacy.DispenseBillingDeferral.class))).thenAnswer(saved -> {
                    com.example.hms.model.pharmacy.DispenseBillingDeferral row = saved.getArgument(0);
                    if (row.getId() == null) {
                        row.setId(UUID.randomUUID());
                    }
                    return row;
                });
        DispenseBillingDeferralService gate = new DispenseBillingDeferralService(deferralRepository,
                prescriptionRepository, mock(com.example.hms.repository.AdmissionRepository.class),
                userRepository, roleValidator, support, deferralFollowUp,
                mock(com.example.hms.service.AuditEventLogService.class), FIXED_CLOCK);
        service.setBillingDeferrals(gate);
        return gate;
    }

    com.example.hms.model.pharmacy.DispenseBillingDeferral approvedDeferral(UUID approver) {
        com.example.hms.model.pharmacy.DispenseBillingDeferral row =
                com.example.hms.model.pharmacy.DispenseBillingDeferral.builder()
                        .hospitalId(hospitalId).prescriptionId(prescriptionId).patientId(patientId)
                        .kind(com.example.hms.enums.DispenseBillingDeferralKind.OUTPATIENT_CREDIT)
                        .status(com.example.hms.enums.DispenseBillingDeferralStatus.APPROVED)
                        .reason("Cannot pay today").requestedBy(userId).requestedAt(LocalDateTime.now(FIXED_CLOCK))
                        .decidedBy(approver).decidedAt(LocalDateTime.now(FIXED_CLOCK)).build();
        row.setId(UUID.randomUUID());
        when(deferralRepository.findLockedByIdAndHospitalId(row.getId(), hospitalId)).thenReturn(Optional.of(row));
        return row;
    }

    // Policy rule 6 (review of #1244): a claim covers a fill only when a money desk, other than the person handing
    // it over, stands behind it.

    void noClaimCovers() {
        when(claimRepository.findByDispenseIdAndClaimStatusIn(eq(dispenseId), any())).thenReturn(java.util.List.of());
    }

    /** A billing specialist of the hospital, somebody other than the pharmacist at the counter. */
    UUID billingClerk() {
        return UUID.randomUUID();
    }

    /**
     * The one claim of the fill, with who was recorded as standing behind it when they sent or answered it (review
     * round 2: stored facts; the counter asks nobody about roles).
     */
    void aClaim(com.example.hms.enums.PharmacyClaimStatus status, String amount, UUID vouchedBy,
                UUID secondVouchedBy) {
        com.example.hms.model.pharmacy.PharmacyClaim claim = com.example.hms.model.pharmacy.PharmacyClaim.builder()
                .claimStatus(status).amount(new BigDecimal(amount)).vouchedBy(vouchedBy)
                .secondVouchedBy(secondVouchedBy).build();
        when(claimRepository.findByDispenseIdAndClaimStatusIn(eq(dispenseId), any())).thenReturn(java.util.List.of(claim));
    }

    @Nested
    @DisplayName("QA D4181 (r81): a fill from a store whose item has no selling price is refused, never free")
    class UnpricedStore {

        /**
         * The round's scenario: a medicine sold 900 F at the main pharmacy was transferred to the second store,
         * whose item took no price. The fixture's item becomes that item: no price, no free reason.
         */
        private void theSecondStoreHoldsTheSyrupWithNoPrice() {
            pharmacy.setName("Réserve de service Médecine");
            inventoryItem.setUnitPrice(null);
            inventoryItem.setFreeOfChargeReason(null);
        }

        private void stubValidationUpToTheLot() {
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            org.mockito.Mockito.lenient().when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any()))
                    .thenReturn(Optional.of(prescription));
            when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            org.mockito.Mockito.lenient().when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));
        }

        @Test
        @DisplayName("preparing the 900 F syrup from the unpriced second store is refused: no stock moves, no fill is written")
        void preparingFromAnUnpricedStoreIsRefused() {
            theSecondStoreHoldsTheSyrupWithNoPrice();
            stubValidationUpToTheLot();
            DispenseRequestDTO dto = request();
            dto.setStockLotId(stockLotId);

            assertThatThrownBy(() -> service.markReadyForCollection(dto))
                    .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                    .extracting("field", "messageKey")
                    .containsExactly("pharmacyId", FillPriceGate.NO_PRICE_KEY);
            verify(stockLotRepository, never()).decrementRemaining(any(), any(), any());
            verify(inventoryItemRepository, never()).decrementOnHand(any(), any(), any());
            verify(dispenseRepository, never()).save(any());
        }

        @Test
        @DisplayName("the refusal tells the pharmacist, in French, who sets the price")
        void theRefusalSaysWhoSetsThePrice() {
            theSecondStoreHoldsTheSyrupWithNoPrice();
            stubValidationUpToTheLot();
            LocaleContextHolder.setLocale(Locale.FRENCH);
            DispenseRequestDTO dto = request();
            dto.setStockLotId(stockLotId);

            assertThatThrownBy(() -> service.markReadyForCollection(dto))
                    .hasMessageContaining("n’a pas de prix de vente à « Réserve de service Médecine »")
                    .hasMessageContaining("responsable du magasin")
                    .hasMessageContaining("fixer le prix de vente");
        }

        @Test
        @DisplayName("the one-step fill is refused the same way")
        void theOneStepFillIsRefusedToo() {
            theSecondStoreHoldsTheSyrupWithNoPrice();
            stubValidationUpToTheLot();
            DispenseRequestDTO dto = request();
            dto.setStockLotId(stockLotId);

            assertThatThrownBy(() -> service.createDispense(dto))
                    .extracting("messageKey").isEqualTo(FillPriceGate.NO_PRICE_KEY);
            verify(stockLotRepository, never()).decrementRemaining(any(), any(), any());
            verify(dispenseRepository, never()).save(any());
        }

        @Test
        @DisplayName("a fill prepared before the rule, from an item still unpriced, is not handed over; it says NOT_PRICED, not « rien à encaisser »")
        void anUnpricedPreparedFillIsNotHandedOver() {
            theSecondStoreHoldsTheSyrupWithNoPrice();
            Dispense d = preparedFill();
            stubLocked(d);
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));

            assertThatThrownBy(() -> service.handOver(dispenseId, null))
                    .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                    .extracting("messageKey").isEqualTo(FillPriceGate.NO_PRICE_KEY);
            verify(dispenseRepository, never()).completePreparedFill(any(), any(), any(), any(), any(), any());

            var status = service.getPaymentStatus(dispenseId);
            assertThat(status.getStatus()).isEqualTo("NOT_PRICED");
            assertThat(status.getPriceStanding()).isEqualTo("UNPRICED");
        }

        @Test
        @DisplayName("once the store's item is priced 900 F the same fill is owed 9 000 F and waits for its payment")
        void oncePricedTheFillIsOwed() {
            theSecondStoreHoldsTheSyrupWithNoPrice();
            inventoryItem.setUnitPrice(new BigDecimal("900"));
            Dispense d = preparedFill();
            stubLocked(d);
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(paymentRepository.sumPostedForDispense(dispenseId)).thenReturn(BigDecimal.ZERO);
            noClaimCovers();

            assertThatThrownBy(() -> service.handOver(dispenseId, null))
                    .extracting("messageKey").isEqualTo("pharmacy.handOver.unpaid");
            assertThat(service.getPaymentStatus(dispenseId).getDue()).isEqualByComparingTo("9000");
        }

        @Test
        @DisplayName("QA D4753 (r82): an insured fill with no claim yet reads both shares; the patient owes only theirs")
        void anInsuredFillReadsBothSharesBeforeAnyClaim() {
            theSecondStoreHoldsTheSyrupWithNoPrice();
            inventoryItem.setUnitPrice(new BigDecimal("900"));
            Dispense d = preparedFill();
            stubLocked(d);
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(paymentRepository.sumPostedForDispense(dispenseId)).thenReturn(BigDecimal.ZERO);
            noClaimCovers();
            FillCoverShare cover = mock(FillCoverShare.class);
            when(cover.insurerShare(any(), eq(hospitalId))).thenReturn(new BigDecimal("6750"));
            service.setFillCoverShare(cover);

            when(cover.planReceivable(any(), eq(hospitalId), any())).thenReturn(new BigDecimal("6750"));

            // The hand-over waits for the patient's share, and for that alone (QA R97-15).
            assertThatThrownBy(() -> service.handOver(dispenseId, null))
                    .extracting("messageKey").isEqualTo("pharmacy.handOver.unpaid");
            var status = service.getPaymentStatus(dispenseId);

            assertThat(status.getInsurerShare()).isEqualByComparingTo("6750");
            assertThat(status.getPatientShare()).isEqualByComparingTo("2250");
            assertThat(status.getPatientDue()).isEqualByComparingTo("2250");
            assertThat(status.getDue()).as("one figure: what is still due is the patient's share left to collect")
                    .isEqualByComparingTo(status.getPatientDue());
            assertThat(status.getStatus()).isEqualTo("UNPAID");
        }

        @Test
        @DisplayName("QA R97-15: an insured patient who paid her share takes her medicine; the insurer's share is a "
                + "receivable, not a deferral")
        void anInsuredPatientWhoPaidHerShareIsHandedHerMedicine() {
            Dispense d = pricedPreparedFill();
            stubLocked(d);
            stubHandOverWrites(d);
            // 1 000 F: the plan pays 750 by its rules, she paid her 250 at the checkout. No claim, no deferral.
            when(paymentRepository.sumPostedForDispense(dispenseId)).thenReturn(new BigDecimal("250"));
            noClaimCovers();
            FillCoverShare cover = mock(FillCoverShare.class);
            when(cover.planReceivable(any(), eq(hospitalId), any())).thenReturn(new BigDecimal("750"));
            when(cover.insurerShare(any(), eq(hospitalId))).thenReturn(new BigDecimal("750"));
            service.setFillCoverShare(cover);

            var status = service.getPaymentStatus(dispenseId);
            assertThat(status.getDue()).isEqualByComparingTo("0");
            assertThat(status.getPatientDue()).isEqualByComparingTo("0");
            assertThat(status.getStatus()).isEqualTo("COVERED");
            assertThat(status.isInsurerClaimMissing()).as("the counter offers to create the claim").isTrue();
            assertThat(status.getHospitalId()).isEqualTo(hospitalId);

            assertThat(service.handOver(dispenseId, null).getStatus()).isEqualTo("COMPLETED");
            assertThat(d.getBillingDeferredReason()).isNull();
        }

        /** The plan pays 750 of the 1 000 F fill; the hand-over records it and drafts its claim. */
        private Dispense fillLeavingOnThePlanShare(String paid) {
            Dispense d = pricedPreparedFill();
            stubLocked(d);
            stubHandOverWrites(d);
            when(paymentRepository.sumPostedForDispense(dispenseId)).thenReturn(new BigDecimal(paid));
            noClaimCovers();
            FillCoverShare cover = mock(FillCoverShare.class);
            org.mockito.Mockito.lenient().when(cover.planReceivable(any(), eq(hospitalId), any()))
                    .thenReturn(new BigDecimal("1000").subtract(new BigDecimal(paid)).min(new BigDecimal("750")));
            service.setFillCoverShare(cover);
            HandOverInsurerReceivable receivable = new HandOverInsurerReceivable(claimRepository, support);
            receivable.setFillCoverShare(cover);
            org.mockito.Mockito.lenient().when(cover.insurerNameAtHandOver(any(), eq(hospitalId)))
                    .thenReturn(Optional.of("Mutuelle Test"));
            service.setHandOverInsurerReceivable(receivable);
            return d;
        }

        @Test
        @DisplayName("QA R97-15: the fill that leaves on the plan's share has its claim drafted and its share recorded "
                + "at hand-over, not by a button")
        void theInsurerClaimIsDraftedAtHandOver() {
            Dispense d = fillLeavingOnThePlanShare("250");
            when(claimRepository.existsByDispenseIdAndClaimStatusNot(dispenseId,
                    com.example.hms.enums.PharmacyClaimStatus.REJECTED)).thenReturn(false);
            when(claimRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

            assertThat(service.handOver(dispenseId, null).getStatus()).isEqualTo("COMPLETED");

            org.mockito.ArgumentCaptor<com.example.hms.model.pharmacy.PharmacyClaim> drafted =
                    org.mockito.ArgumentCaptor.forClass(com.example.hms.model.pharmacy.PharmacyClaim.class);
            verify(claimRepository).save(drafted.capture());
            assertThat(drafted.getValue().getClaimStatus())
                    .as("a draft: a money desk sends it").isEqualTo(com.example.hms.enums.PharmacyClaimStatus.DRAFT);
            assertThat(drafted.getValue().getAmount()).isEqualByComparingTo("750");
            assertThat(drafted.getValue().getDispense()).isSameAs(d);
            assertThat(drafted.getValue().getSubmittedAt()).isNull();
            assertThat(drafted.getValue().getCoverageReference()).as("R116-P1-02").isEqualTo("Mutuelle Test");
            assertThat(d.getInsurerShareAtHandOver()).isEqualByComparingTo("750");
        }

        @Test
        @DisplayName("QA R97-15: one claim per fill: a fill that already has a live claim gets no second one at hand-over")
        void aFillWithALiveClaimGetsNoSecondOne() {
            Dispense d = fillLeavingOnThePlanShare("250");
            // The counter's button was pressed before the hand-over: the draft exists.
            when(claimRepository.existsByDispenseIdAndClaimStatusNot(dispenseId,
                    com.example.hms.enums.PharmacyClaimStatus.REJECTED)).thenReturn(true);

            assertThat(service.handOver(dispenseId, null).getStatus()).isEqualTo("COMPLETED");

            verify(claimRepository, never()).save(any());
            assertThat(d.getInsurerShareAtHandOver()).isEqualByComparingTo("750");
        }

        @Test
        @DisplayName("QA R97-15: a fill that leaves on no plan share drafts nothing and records no share")
        void aFillWithNoPlanShareDraftsNothing() {
            Dispense d = fillLeavingOnThePlanShare("1000");

            assertThat(service.handOver(dispenseId, null).getStatus()).isEqualTo("COMPLETED");

            verify(claimRepository, never()).save(any());
            assertThat(d.getInsurerShareAtHandOver()).isNull();
        }

        @Test
        @DisplayName("QA R97-15: the insurer's share never pays the patient's: one franc short of her share, the fill waits")
        void thePlanShareNeverCoversThePatientShare() {
            Dispense d = pricedPreparedFill();
            stubLocked(d);
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(paymentRepository.sumPostedForDispense(dispenseId)).thenReturn(new BigDecimal("249"));
            noClaimCovers();
            FillCoverShare cover = mock(FillCoverShare.class);
            when(cover.planReceivable(any(), eq(hospitalId), any())).thenReturn(new BigDecimal("750"));
            service.setFillCoverShare(cover);

            assertThatThrownBy(() -> service.handOver(dispenseId, null))
                    .extracting("messageKey").isEqualTo("pharmacy.handOver.unpaid");
            verify(dispenseRepository, never()).completePreparedFill(any(), any(), any(), any(), any(), any());
            assertThat(service.getPaymentStatus(dispenseId).getDue()).isEqualByComparingTo("1");
        }

        @Test
        @DisplayName("QA D4753 (r82): the checkout reads the patient share, on the fill and in the pharmacy's list")
        void theCheckoutReadsThePatientShare() {
            inventoryItem.setFreeOfChargeReason(null);
            inventoryItem.setUnitPrice(new BigDecimal("900"));
            Dispense d = preparedFill();
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(dispenseRepository.findById(dispenseId)).thenReturn(Optional.of(d));
            when(dispenseMapper.toResponseDTO(any(Dispense.class)))
                    .thenAnswer(inv -> DispenseResponseDTO.builder().id(((Dispense) inv.getArgument(0)).getId()).build());
            FillCoverShare cover = mock(FillCoverShare.class);
            when(cover.insurerShare(any(), eq(hospitalId))).thenReturn(new BigDecimal("6750"));
            service.setFillCoverShare(cover);

            DispenseResponseDTO one = service.getDispense(dispenseId);
            assertThat(one.getInsurerShareAmount()).isEqualByComparingTo("6750");
            assertThat(one.getPatientShareAmount()).isEqualByComparingTo("2250");

            when(pharmacyRepository.findById(d.getPharmacy().getId())).thenReturn(Optional.of(d.getPharmacy()));
            when(dispenseRepository.findByPharmacyId(eq(d.getPharmacy().getId()), any()))
                    .thenReturn(new org.springframework.data.domain.PageImpl<>(java.util.List.of(d)));
            DispenseResponseDTO listed = service.listByPharmacy(d.getPharmacy().getId(),
                    org.springframework.data.domain.PageRequest.of(0, 20)).getContent().get(0);
            assertThat(listed.getPatientShareAmount()).isEqualByComparingTo("2250");

            // No insurer share: nothing is set, the checkout takes the charge.
            when(cover.insurerShare(any(), eq(hospitalId))).thenReturn(BigDecimal.ZERO);
            assertThat(service.getDispense(dispenseId).getPatientShareAmount()).isNull();
        }

        @Test
        @DisplayName("an item the store documented as free is handed over with nothing to pay, and the status carries the reason")
        void aDocumentedFreeItemIsHandedOver() {
            inventoryItem.setUnitPrice(null);
            inventoryItem.setFreeOfChargeReason("Gratuité des soins des enfants de moins de 5 ans");
            Dispense d = preparedFill();
            stubLocked(d);
            stubHandOverWrites(d);

            assertThat(service.handOver(dispenseId, null).getStatus()).isEqualTo("COMPLETED");
            var status = service.getPaymentStatus(dispenseId);
            assertThat(status.getStatus()).isEqualTo("NO_CHARGE");
            assertThat(status.getFreeOfChargeReason()).isEqualTo("Gratuité des soins des enfants de moins de 5 ans");
        }

        @Test
        @DisplayName("review of #1380 (F3): the night pharmacist hands the unpriced syrup over on a logged urgency "
                + "override: NOT_PRICED, audited, finance reviews the override and the price roles get a task")
        void anUnpricedFillLeavesOnAnUrgencyOverride() {
            theSecondStoreHoldsTheSyrupWithNoPrice();
            Dispense d = preparedFill();
            stubLocked(d);
            stubHandOverWrites(d);
            wireTheDeferralGate();
            UnpricedFillRelease pricingTask = mock(UnpricedFillRelease.class);
            service.setUnpricedFillRelease(pricingTask);
            when(roleValidator.canOverrideDispenseBillingForUrgency(userId, hospitalId)).thenReturn(true);

            assertThat(service.handOver(dispenseId, HandOverRequestDTO.builder()
                    .billingUrgencyReason("Crise d'asthme, nuit, responsable absent").build()).getStatus())
                    .isEqualTo("COMPLETED");

            ArgumentCaptor<com.example.hms.model.pharmacy.DispenseBillingDeferral> row =
                    ArgumentCaptor.forClass(com.example.hms.model.pharmacy.DispenseBillingDeferral.class);
            verify(deferralRepository).save(row.capture());
            assertThat(row.getValue().getKind())
                    .isEqualTo(com.example.hms.enums.DispenseBillingDeferralKind.URGENCY_OVERRIDE);
            assertThat(row.getValue().getAmountDue()).isEqualByComparingTo("0");
            verify(deferralFollowUp).reviewNeeded(eq(row.getValue()), any(), any());
            verify(support).logAudit(eq(AuditEventType.DISPENSE_RELEASED_UNPRICED), anyString(),
                    eq(dispenseId.toString()), eq("DISPENSE"));
            verify(pricingTask).priceNeeded(pharmacy, inventoryItem.getMedicationCatalogItem(), "Amoxicillin", userId);
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            assertThat(service.getPaymentStatus(dispenseId).getStatus()).isEqualTo("NOT_PRICED");
        }

        @Test
        @DisplayName("review of #1380 (F3): an unpriced fill of an order charged to the open stay is handed over with "
                + "no override, on the stay's account, audited, with a pricing task")
        void anUnpricedFillOfAnOpenStayIsHandedOver() {
            theSecondStoreHoldsTheSyrupWithNoPrice();
            Dispense d = preparedFill();
            stubLocked(d);
            stubHandOverWrites(d);
            DispenseBillingDeferralService gate = mock(DispenseBillingDeferralService.class);
            service.setBillingDeferrals(gate);
            UnpricedFillRelease pricingTask = mock(UnpricedFillRelease.class);
            service.setUnpricedFillRelease(pricingTask);
            when(gate.chargedToOpenStay(prescription, hospitalId)).thenReturn(true);
            com.example.hms.model.pharmacy.DispenseBillingDeferral stayAccount =
                    com.example.hms.model.pharmacy.DispenseBillingDeferral.builder()
                            .kind(com.example.hms.enums.DispenseBillingDeferralKind.ADMISSION_ACCOUNT).build();
            stayAccount.setId(UUID.randomUUID());
            ArgumentCaptor<DispenseBillingDeferralService.Choice> choice =
                    ArgumentCaptor.forClass(DispenseBillingDeferralService.Choice.class);
            when(gate.admit(eq(prescription), eq(hospitalId), eq(BigDecimal.ZERO), choice.capture(), eq(user), any(),
                    any())).thenReturn(stayAccount);

            assertThat(service.handOver(dispenseId, null).getStatus()).isEqualTo("COMPLETED");

            assertThat(choice.getValue().deferralId()).as("never on an approved deferral").isNull();
            verify(gate).executed(stayAccount, d, prescription);
            verify(support).logAudit(eq(AuditEventType.DISPENSE_RELEASED_UNPRICED), anyString(),
                    eq(dispenseId.toString()), eq("DISPENSE"));
            verify(pricingTask).priceNeeded(pharmacy, inventoryItem.getMedicationCatalogItem(), "Amoxicillin", userId);
        }

        @Test
        @DisplayName("review of #1380 (F5): a prepared fill with no catalogue item is never released unpriced, even on "
                + "an open stay")
        void aFillWithNoCatalogueItemIsNeverReleased() {
            theSecondStoreHoldsTheSyrupWithNoPrice();
            Dispense d = preparedFill();
            d.setMedicationCatalogItem(null);
            stubLocked(d);
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            DispenseBillingDeferralService gate = mock(DispenseBillingDeferralService.class);
            org.mockito.Mockito.lenient().when(gate.chargedToOpenStay(prescription, hospitalId)).thenReturn(true);
            service.setBillingDeferrals(gate);
            UnpricedFillRelease pricingTask = mock(UnpricedFillRelease.class);
            service.setUnpricedFillRelease(pricingTask);

            assertThatThrownBy(() -> service.handOver(dispenseId, null))
                    .extracting("messageKey").isEqualTo(FillPriceGate.NO_PRICE_KEY);
            verify(dispenseRepository, never()).completePreparedFill(any(), any(), any(), any(), any(), any());
            verify(gate, never()).admit(any(), any(), any(), any(), any(), any(), any());
            verifyNoInteractions(pricingTask);
        }

        @Test
        @DisplayName("review of #1380 (F3): an outpatient unpriced fill with no urgency override stays refused, "
                + "with the gate wired; nothing is logged")
        void anOutpatientUnpricedFillStaysRefused() {
            theSecondStoreHoldsTheSyrupWithNoPrice();
            Dispense d = preparedFill();
            stubLocked(d);
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            wireTheDeferralGate();
            UnpricedFillRelease pricingTask = mock(UnpricedFillRelease.class);
            service.setUnpricedFillRelease(pricingTask);

            assertThatThrownBy(() -> service.handOver(dispenseId, null))
                    .extracting("messageKey").isEqualTo(FillPriceGate.NO_PRICE_KEY);
            verify(dispenseRepository, never()).completePreparedFill(any(), any(), any(), any(), any(), any());
            verify(deferralRepository, never()).save(any());
            verifyNoInteractions(pricingTask);
        }
    }

    @Nested
    @DisplayName("QA D2675: a fill is handed over paid, covered, free, or « à facturer »")
    class UnpaidHandOver {

        @Test
        @DisplayName("an unpaid priced fill with no reason is refused with the amount due; nothing is written")
        void unpaidWithoutReasonIsRefused() {
            Dispense d = pricedPreparedFill();
            stubLocked(d);
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(paymentRepository.sumPostedForDispense(dispenseId)).thenReturn(BigDecimal.ZERO);
            noClaimCovers();

            assertThatThrownBy(() -> service.handOver(dispenseId, null))
                    .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                    .extracting("field", "messageKey")
                    .containsExactly("billingDeferralId", "pharmacy.handOver.unpaid");
            verify(dispenseRepository, never()).completePreparedFill(any(), any(), any(), any(), any(), any());
        }

        @Test
        @DisplayName("a paid fill is handed over with no reason")
        void paidIsHandedOver() {
            Dispense d = pricedPreparedFill();
            stubLocked(d);
            stubHandOverWrites(d);
            when(paymentRepository.sumPostedForDispense(dispenseId)).thenReturn(new BigDecimal("1000"));
            noClaimCovers();

            assertThat(service.handOver(dispenseId, null).getStatus()).isEqualTo("COMPLETED");
            assertThat(d.getBillingDeferredReason()).isNull();
        }

        @Test
        @DisplayName("QA D2929 (r66): a paid hand-over that completes the order closes the credit request still open for it")
        void aPaidHandOverClosesTheOpenRequest() {
            Dispense d = pricedPreparedFill();
            stubLocked(d);
            stubHandOverWrites(d);
            wireTheDeferralGate();
            when(paymentRepository.sumPostedForDispense(dispenseId)).thenReturn(new BigDecimal("1000"));
            noClaimCovers();
            com.example.hms.model.pharmacy.DispenseBillingDeferral asked = approvedDeferral(null);
            asked.setStatus(com.example.hms.enums.DispenseBillingDeferralStatus.REQUESTED);
            when(deferralRepository.findByHospitalIdAndPrescriptionIdAndStatusInOrderByRequestedAtAsc(
                    eq(hospitalId), eq(prescriptionId), any())).thenReturn(java.util.List.of(asked));

            assertThat(service.handOver(dispenseId, null).getStatus()).isEqualTo("COMPLETED");

            assertThat(prescription.getStatus()).isEqualTo(PrescriptionStatus.DISPENSED);
            assertThat(asked.getStatus()).isEqualTo(com.example.hms.enums.DispenseBillingDeferralStatus.CANCELLED);
            assertThat(asked.getCancelledBy()).isEqualTo(userId);
            assertThat(asked.getCancelReason()).isNotBlank();
            verify(deferralFollowUp).close(asked);
        }

        @Test
        @DisplayName("QA D2929 (r66): a paid part of an order with more to dispense keeps its deferral for the next fill")
        void aPaidPartialFillKeepsTheDeferral() {
            Dispense d = pricedPreparedFill();
            stubLocked(d);
            stubHandOverWrites(d);
            wireTheDeferralGate();
            when(paymentRepository.sumPostedForDispense(dispenseId)).thenReturn(new BigDecimal("1000"));
            noClaimCovers();
            // Half of what was prescribed has left the counter.
            prescription.setQuantity(new BigDecimal("20"));

            assertThat(service.handOver(dispenseId, null).getStatus()).isEqualTo("COMPLETED");

            assertThat(prescription.getStatus()).isNotEqualTo(PrescriptionStatus.DISPENSED);
            verify(deferralRepository, never()).findByHospitalIdAndPrescriptionIdAndStatusInOrderByRequestedAtAsc(
                    any(), any(), any());
        }

        @Test
        @DisplayName("a fill a claim sent by billing covers is handed over with no reason")
        void coveredIsHandedOver() {
            Dispense d = pricedPreparedFill();
            stubLocked(d);
            stubHandOverWrites(d);
            when(paymentRepository.sumPostedForDispense(dispenseId)).thenReturn(new BigDecimal("200"));
            aClaim(PharmacyClaimStatus.SUBMITTED, "800", billingClerk(), null);

            assertThat(service.handOver(dispenseId, null).getStatus()).isEqualTo("COMPLETED");
        }

        @Test
        @DisplayName("review of #1244: a claim the pharmacist created and submitted alone covers nothing; the hand-over goes through the gate")
        void aClaimThePharmacistSentAloneIsNotCover() {
            Dispense d = pricedPreparedFill();
            stubLocked(d);
            wireTheDeferralGate();
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(paymentRepository.sumPostedForDispense(dispenseId)).thenReturn(BigDecimal.ZERO);
            // The whole charge claimed and sent by the person now handing the fill over: a pharmacist, so nobody
            // was recorded as standing behind it.
            aClaim(PharmacyClaimStatus.SUBMITTED, "1000", null, null);

            // QA D2931 (r66): told why the claim does not cover, not that the fill « is not paid ».
            assertThatThrownBy(() -> service.handOver(dispenseId, null))
                    .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                    .extracting("field", "messageKey")
                    .containsExactly("billingDeferralId", "pharmacy.handOver.claimNotVouched");
            verify(dispenseRepository, never()).completePreparedFill(any(), any(), any(), any(), any(), any());
        }

        @Test
        @DisplayName("review of #1244: nor does a claim the pharmacy accepted alone, nor one only the person handing over stands behind")
        void aClaimOnlyThePharmacyTouchedIsNotCover() {
            Dispense d = pricedPreparedFill();
            stubLocked(d);
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(paymentRepository.sumPostedForDispense(dispenseId)).thenReturn(BigDecimal.ZERO);

            // Created, sent and accepted inside the pharmacy: no money desk was ever recorded behind it.
            wireTheDeferralGate();
            aClaim(PharmacyClaimStatus.ACCEPTED, "1000", null, null);
            assertThatThrownBy(() -> service.handOver(dispenseId, null))
                    .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                    .extracting("messageKey").isEqualTo("pharmacy.handOver.claimNotVouched");
            assertThat(service.getPaymentStatus(dispenseId).getClaimCoverGap()).isEqualTo("NO_VOUCHER");

            // The person handing over holds a money desk too and is the only one behind the claim: never the same.
            // QA D2931 (r66): the refusal names that reason, and the dialog reads it before the hand-over.
            aClaim(PharmacyClaimStatus.ACCEPTED, "1000", userId, null);
            assertThatThrownBy(() -> service.handOver(dispenseId, null))
                    .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                    .extracting("messageKey").isEqualTo("pharmacy.handOver.claimVouchedBySelf");
            var status = service.getPaymentStatus(dispenseId);
            assertThat(status.getStatus()).isEqualTo("UNPAID");
            assertThat(status.getDue()).isEqualByComparingTo("1000");
            assertThat(status.getClaimCoverGap()).isEqualTo("OWN_VOUCHER");
            verify(dispenseRepository, never()).completePreparedFill(any(), any(), any(), any(), any(), any());
            // Review round 2: the counter reads what was recorded, and asks nobody what role they hold today.
            verify(roleValidator, never()).vouchesForClaimCover(any(), any());
        }

        @Test
        @DisplayName("review of #1244: a claim whose acceptance billing recorded covers the fill, whoever sent it")
        void aClaimBillingAcceptedIsCover() {
            Dispense d = pricedPreparedFill();
            stubLocked(d);
            stubHandOverWrites(d);
            when(paymentRepository.sumPostedForDispense(dispenseId)).thenReturn(BigDecimal.ZERO);
            // Sent by the person handing over (who holds a money desk too), accepted by billing: two people.
            aClaim(PharmacyClaimStatus.ACCEPTED, "1000", userId, billingClerk());

            assertThat(service.handOver(dispenseId, null).getStatus()).isEqualTo("COMPLETED");
            assertThat(d.getBillingDeferralId()).isNull();
        }

        @Test
        @DisplayName("review of #1239: a DRAFT claim covers nothing; the fill is refused as unpaid, with what is really due")
        void aDraftClaimIsNotCoverage() {
            Dispense d = pricedPreparedFill();
            stubLocked(d);
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(paymentRepository.sumPostedForDispense(dispenseId)).thenReturn(new BigDecimal("200"));
            // An 800 F claim exists as a DRAFT: live for the claim screen, never sent to the payer.
            org.mockito.Mockito.lenient().when(claimRepository.sumLiveForDispense(dispenseId))
                    .thenReturn(new BigDecimal("800"));
            noClaimCovers();

            assertThatThrownBy(() -> service.handOver(dispenseId, null))
                    .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                    .extracting("messageKey").isEqualTo("pharmacy.handOver.unpaid");
            verify(dispenseRepository, never()).completePreparedFill(any(), any(), any(), any(), any(), any());
            verify(claimRepository, never()).sumLiveForDispense(any());
        }

        @Test
        @DisplayName("policy rule 6: a reason alone no longer defers; the pharmacist's own word is refused as unpaid")
        void aReasonWithNoApproverIsRefused() {
            Dispense d = pricedPreparedFill();
            stubLocked(d);
            wireTheDeferralGate();
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(paymentRepository.sumPostedForDispense(dispenseId)).thenReturn(BigDecimal.ZERO);
            noClaimCovers();

            assertThatThrownBy(() -> service.handOver(dispenseId, HandOverRequestDTO.builder()
                    .notes("à facturer, sur la facture du séjour").build()))
                    .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                    .extracting("field", "messageKey")
                    .containsExactly("billingDeferralId", "pharmacy.handOver.unpaid");
            verify(dispenseRepository, never()).completePreparedFill(any(), any(), any(), any(), any(), any());
            verify(deferralRepository, never()).save(any());
        }

        @Test
        @DisplayName("policy rule 6: a deferral somebody else approved is executed: handed over, the fill names it, audited")
        void anApprovedDeferralIsExecuted() {
            Dispense d = pricedPreparedFill();
            stubLocked(d);
            stubHandOverWrites(d);
            wireTheDeferralGate();
            when(paymentRepository.sumPostedForDispense(dispenseId)).thenReturn(BigDecimal.ZERO);
            noClaimCovers();
            com.example.hms.model.pharmacy.DispenseBillingDeferral approved = approvedDeferral(UUID.randomUUID());

            service.handOver(dispenseId, HandOverRequestDTO.builder().billingDeferralId(approved.getId()).build());

            assertThat(d.getBillingDeferralId()).isEqualTo(approved.getId());
            assertThat(d.getBillingDeferredReason()).isEqualTo("Cannot pay today");
            assertThat(d.getBillingDeferredBy()).isEqualTo(userId);
            assertThat(d.getBillingDeferredAt()).isEqualTo(LocalDateTime.now(FIXED_CLOCK));
            assertThat(approved.getStatus()).isEqualTo(com.example.hms.enums.DispenseBillingDeferralStatus.EXECUTED);
            assertThat(approved.getExecutedBy()).isEqualTo(userId);
            assertThat(approved.getDispenseId()).isEqualTo(dispenseId);
            assertThat(approved.getAmountDue()).isEqualByComparingTo("1000");
            assertThat(d.getBillingDeferredAmount()).as("what this fill left owing").isEqualByComparingTo("1000");
            // QA D2924 (r66): the row names the hospital of the deferral.
            verify(support).logAudit(eq(AuditEventType.DISPENSE_BILLING_DEFERRED), anyString(),
                    eq(dispenseId.toString()), eq("DISPENSE"), eq(hospitalId));
        }

        @Test
        @DisplayName("policy rule 6: a hand-over lost to somebody else is refused when a deferral was admitted for it; with none it answers as the first did")
        void aLostRaceNeverKeepsADeferral() {
            Dispense d = pricedPreparedFill();
            stubLocked(d);
            wireTheDeferralGate();
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            noClaimCovers();
            when(roleValidator.canOverrideDispenseBillingForUrgency(userId, hospitalId)).thenReturn(true);
            // Somebody else hands the fill over between the gate and the conditional UPDATE: no row changes.
            when(dispenseRepository.completePreparedFill(eq(dispenseId), any(), eq(user), any(), any(), any()))
                    .thenAnswer(lost -> {
                        d.setStatus(DispenseStatus.COMPLETED);
                        return 0;
                    });

            // Paid, so nothing was admitted: the call answers as the hand-over that won did.
            when(paymentRepository.sumPostedForDispense(dispenseId)).thenReturn(new BigDecimal("1000"));
            assertThat(service.handOver(dispenseId, null).getStatus()).isEqualTo("COMPLETED");

            // Unpaid, on an urgency override: the override was written by the gate, so the call is refused and
            // the refusal rolls it back. Never an override logged with no fill behind it.
            d.setStatus(DispenseStatus.PENDING);
            when(paymentRepository.sumPostedForDispense(dispenseId)).thenReturn(BigDecimal.ZERO);
            assertThatThrownBy(() -> service.handOver(dispenseId, HandOverRequestDTO.builder()
                    .billingUrgencyReason("Crise, caisse fermée").build()))
                    .isInstanceOf(com.example.hms.exception.ConflictException.class);
            assertThat(d.getBillingDeferralId()).isNull();
            verify(deferralFollowUp, never()).reviewNeeded(any(), any(), any());
        }

        @Test
        @DisplayName("policy rule 6: whoever approved a deferral does not hand the fill over on it")
        void theApproverDoesNotHandOver() {
            Dispense d = pricedPreparedFill();
            stubLocked(d);
            wireTheDeferralGate();
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(paymentRepository.sumPostedForDispense(dispenseId)).thenReturn(BigDecimal.ZERO);
            noClaimCovers();
            com.example.hms.model.pharmacy.DispenseBillingDeferral approved = approvedDeferral(userId);

            assertThatThrownBy(() -> service.handOver(dispenseId,
                    HandOverRequestDTO.builder().billingDeferralId(approved.getId()).build()))
                    .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                    .extracting("messageKey").isEqualTo("pharmacy.handOver.deferralApproverHandsOver");
            verify(dispenseRepository, never()).completePreparedFill(any(), any(), any(), any(), any(), any());
        }

        @Test
        @DisplayName("policy rule 6: an urgency override by a pharmacist, with a reason: handed over, logged, a review task filed")
        void anUrgencyOverrideIsHandedOverAndReviewed() {
            Dispense d = pricedPreparedFill();
            stubLocked(d);
            stubHandOverWrites(d);
            wireTheDeferralGate();
            when(paymentRepository.sumPostedForDispense(dispenseId)).thenReturn(BigDecimal.ZERO);
            noClaimCovers();
            when(roleValidator.canOverrideDispenseBillingForUrgency(userId, hospitalId)).thenReturn(true);

            service.handOver(dispenseId, HandOverRequestDTO.builder()
                    .billingUrgencyReason("  Crise d'asthme, caisse fermée ").build());

            org.mockito.ArgumentCaptor<com.example.hms.model.pharmacy.DispenseBillingDeferral> row =
                    org.mockito.ArgumentCaptor.forClass(com.example.hms.model.pharmacy.DispenseBillingDeferral.class);
            verify(deferralRepository).save(row.capture());
            assertThat(row.getValue().getKind())
                    .isEqualTo(com.example.hms.enums.DispenseBillingDeferralKind.URGENCY_OVERRIDE);
            assertThat(row.getValue().getReason()).isEqualTo("Crise d'asthme, caisse fermée");
            assertThat(row.getValue().getRequestedBy()).isEqualTo(userId);
            assertThat(row.getValue().getReviewedAt()).isNull();
            assertThat(row.getValue().getDispenseId()).isEqualTo(dispenseId);
            assertThat(d.getBillingDeferralId()).isEqualTo(row.getValue().getId());
            assertThat(d.getBillingDeferredReason()).isEqualTo("Crise d'asthme, caisse fermée");
            // QA D2924 (r66): the row names the hospital of the deferral.
            verify(support).logAudit(eq(AuditEventType.DISPENSE_BILLING_URGENCY_OVERRIDE), anyString(),
                    eq(dispenseId.toString()), eq("DISPENSE"), eq(hospitalId));
            verify(deferralFollowUp).reviewNeeded(eq(row.getValue()), any(), any());
        }

        @Test
        @DisplayName("the hand-over dialog reads the charge, what is paid and due, and the status")
        void paymentStatusForTheDialog() {
            Dispense d = pricedPreparedFill();
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(dispenseRepository.findById(dispenseId)).thenReturn(Optional.of(d));
            when(paymentRepository.sumPostedForDispense(dispenseId)).thenReturn(new BigDecimal("400"));
            noClaimCovers();

            var unpaid = service.getPaymentStatus(dispenseId);
            assertThat(unpaid.getCharge()).isEqualByComparingTo("1000");
            assertThat(unpaid.getDue()).isEqualByComparingTo("600");
            assertThat(unpaid.getStatus()).isEqualTo("UNPAID");

            d.setBillingDeferredReason("séjour");
            assertThat(service.getPaymentStatus(dispenseId).getStatus()).isEqualTo("DEFERRED");
            aClaim(PharmacyClaimStatus.SUBMITTED, "600", billingClerk(), null);
            assertThat(service.getPaymentStatus(dispenseId).getStatus()).isEqualTo("COVERED");
            when(paymentRepository.sumPostedForDispense(dispenseId)).thenReturn(new BigDecimal("1000"));
            assertThat(service.getPaymentStatus(dispenseId).getStatus()).isEqualTo("PAID");
            // QA D4181 (r81): no price is no longer "nothing to collect": the fill is NOT_PRICED and cannot leave;
            // only an item documented as free reads NO_CHARGE, with its reason.
            inventoryItem.setUnitPrice(null);
            assertThat(service.getPaymentStatus(dispenseId).getStatus()).isEqualTo("NOT_PRICED");
            inventoryItem.setFreeOfChargeReason("Programme national de lutte contre le paludisme");
            var free = service.getPaymentStatus(dispenseId);
            assertThat(free.getStatus()).isEqualTo("NO_CHARGE");
            assertThat(free.getFreeOfChargeReason()).isEqualTo("Programme national de lutte contre le paludisme");
        }

        @Test
        @DisplayName("another hospital's fill answers as missing")
        void paymentStatusOfAnotherHospital() {
            Dispense d = preparedFill();
            when(roleValidator.requireActiveHospitalId()).thenReturn(UUID.randomUUID());
            when(dispenseRepository.findById(dispenseId)).thenReturn(Optional.of(d));

            assertThatThrownBy(() -> service.getPaymentStatus(dispenseId))
                    .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
        }

        @Test
        @DisplayName("an urgency override by a role that may not make one (a verifier) is refused")

        void deferredByAnotherRoleIsRefused() {
            Dispense d = pricedPreparedFill();
            stubLocked(d);
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(paymentRepository.sumPostedForDispense(dispenseId)).thenReturn(BigDecimal.ZERO);
            noClaimCovers();
            wireTheDeferralGate();
            when(roleValidator.canOverrideDispenseBillingForUrgency(userId, hospitalId)).thenReturn(false);

            assertThatThrownBy(() -> service.handOver(dispenseId, HandOverRequestDTO.builder()
                    .billingUrgencyReason("plus tard").build()))
                    .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                    .extracting("messageKey").isEqualTo("pharmacy.handOver.urgencyRoleRequired");
            verify(deferralRepository, never()).save(any());
            verify(dispenseRepository, never()).completePreparedFill(any(), any(), any(), any(), any(), any());
        }
    }

    @Nested
    @DisplayName("hand-over (AC-4, AC-5, AC-6)")
    class HandOver {


        @Test
        @DisplayName("AC-4: COMPLETED, handed over now by the caller, the order DISPENSED and announced, receipt and audit")
        void handsOver() {
            Dispense d = preparedFill();
            stubLocked(d);
            stubHandOverWrites(d);

            DispenseResponseDTO result = service.handOver(dispenseId, null);

            assertThat(result.getStatus()).isEqualTo("COMPLETED");
            verify(dispenseRepository).completePreparedFill(dispenseId, LocalDateTime.now(FIXED_CLOCK), user,
                    DispenseVerificationStatus.NOT_VERIFIED, null, null);
            assertThat(d.getPreparedByUser()).isSameAs(user);
            assertThat(prescription.getStatus()).isEqualTo(PrescriptionStatus.DISPENSED);
            verify(prescriberNotifier).notifyPrescriber(prescription, PrescriptionStatus.DISPENSED);
            verify(refillRequestRepository).findFirstByPrescription_IdAndStatusOrderByUpdatedAtDesc(
                    prescriptionId, RefillStatus.APPROVED);
            verify(support).notifyDispensed(any(), eq(patient), eq(pharmacy));
            verify(support).logAudit(eq(AuditEventType.DISPENSE_HANDED_OVER), anyString(),
                    eq(dispenseId.toString()), eq("DISPENSE"));
            // no stock moves at hand-over: it moved at ready
            verifyNoInteractions(stockLotRepository, stockTransactionRepository);
        }

        @Test
        @DisplayName("AC-4: a partial fill hands over as PARTIALLY_FILLED and sends no receipt yet")
        void partialHandOver() {
            prescription.setQuantity(BigDecimal.valueOf(30));
            Dispense d = preparedFill();
            stubLocked(d);
            stubHandOverWrites(d);

            service.handOver(dispenseId, null);

            assertThat(prescription.getStatus()).isEqualTo(PrescriptionStatus.PARTIALLY_FILLED);
            verify(support, never()).notifyDispensed(any(), any(), any());
        }

        @Test
        @DisplayName("AC-5: a repeated hand-over of a prepared fill answers 200 and does nothing")
        void replayDoesNothing() {
            Dispense d = preparedFill();
            d.setStatus(DispenseStatus.COMPLETED);
            stubLocked(d);

            DispenseResponseDTO result = service.handOver(dispenseId, null);

            assertThat(result.getStatus()).isEqualTo("COMPLETED");
            verify(dispenseRepository, never()).completePreparedFill(any(), any(), any(), any(), any(), any());
            verify(support, never()).logAudit(any(), any(), any(), any());
            verify(support, never()).notifyDispensed(any(), any(), any());
            verifyNoInteractions(prescriberNotifier);
        }

        @Test
        @DisplayName("AC-5: a racing hand-over that lost the conditional UPDATE answers the winner's body, once")
        void lostRaceIsAReplay() {
            Dispense d = preparedFill();
            stubLocked(d);
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(dispenseRepository.completePreparedFill(any(), any(), any(), any(), any(), any()))
                    .thenAnswer(inv -> {
                        d.setStatus(DispenseStatus.COMPLETED); // the other one won
                        return 0;
                    });

            DispenseResponseDTO result = service.handOver(dispenseId, null);

            assertThat(result.getStatus()).isEqualTo("COMPLETED");
            verify(support, never()).logAudit(any(), any(), any(), any());
            verifyNoInteractions(prescriberNotifier);
        }

        @Test
        @DisplayName("AC-5: a one-step COMPLETED fill was never prepared: 409")
        void oneStepFillIsNotPending() {
            Dispense d = preparedFill();
            d.setStatus(DispenseStatus.COMPLETED);
            d.setPreparedByUser(null);
            stubLocked(d);

            assertThatThrownBy(() -> service.handOver(dispenseId, null))
                    .isInstanceOf(ConflictException.class)
                    .hasMessage("This fill is no longer waiting for collection.");
            verify(dispenseRepository, never()).completePreparedFill(any(), any(), any(), any(), any(), any());
        }

        @ParameterizedTest
        @EnumSource(value = PrescriptionStatus.class, names = {"CANCELLED", "DISCONTINUED",
                "PENDING_CLARIFICATION", "PARTNER_ACCEPTED", "DISPENSED"})
        @DisplayName("AC-6: the order re-read under the lock is no longer dispensable: 409, nothing changes")
        void orderNoLongerDispensable(PrescriptionStatus status) {
            prescription.setStatus(status);
            stubLocked(preparedFill());

            assertThatThrownBy(() -> service.handOver(dispenseId, null))
                    .isInstanceOf(ConflictException.class)
                    .hasMessage("This prescription can no longer be handed over.");
            verify(dispenseRepository, never()).completePreparedFill(any(), any(), any(), any(), any(), any());
        }

        @Test
        @DisplayName("AC-6: the lot expired while the bag waited: 400, never overridable")
        void expiredAtHandOver() {
            stockLot.setExpiryDate(TODAY.minusDays(1));
            stubLocked(preparedFill());

            assertThatThrownBy(() -> service.handOver(dispenseId, null))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("expired on");
            verify(dispenseRepository, never()).completePreparedFill(any(), any(), any(), any(), any(), any());
        }

        @Test
        @DisplayName("AC-6: a wristband that is somebody else's: 400")
        void wrongPatient() {
            stubLocked(preparedFill());
            HandOverRequestDTO body = HandOverRequestDTO.builder()
                    .patientScanValue(UUID.randomUUID().toString()).build();

            assertThatThrownBy(() -> service.handOver(dispenseId, body))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("different patient");
            verify(dispenseRepository, never()).completePreparedFill(any(), any(), any(), any(), any(), any());
        }

        @Test
        @DisplayName("QA D792: a fill prepared for a ward order of a stay that has since ended is not handed over")
        void wardOrderOfAnEndedStayIsNotHandedOver() {
            // A legacy row: still SIGNED on its closed stay encounter (V233
            // leaves an order with a prepared fill for the application).
            prescription.setEncounter(closedStayEncounter());
            stubLocked(preparedFill());

            assertThatThrownBy(() -> service.handOver(dispenseId, null))
                    .isInstanceOf(BusinessException.class)
                    .hasMessage(com.example.hms.utility.MessageUtil.resolveOrRaw("pharmacy.prescription.stayEnded"));
            verify(dispenseRepository, never()).completePreparedFill(any(), any(), any(), any(), any(), any());
        }

        @Test
        @DisplayName("QA D792 (#953 review): a fill V233 held on any ended-stay shape is not handed over")
        void heldOrderOfAnyEndedStayShapeIsNotHandedOver() {
            prescription.setEncounter(null);
            doReturn(true).when(endedStayOrders).endedWithAStay(prescription);
            stubLocked(preparedFill());

            assertThatThrownBy(() -> service.handOver(dispenseId, null))
                    .isInstanceOf(BusinessException.class)
                    .hasMessage(com.example.hms.utility.MessageUtil.resolveOrRaw("pharmacy.prescription.stayEnded"));
            verify(dispenseRepository, never()).completePreparedFill(any(), any(), any(), any(), any(), any());
        }

        @Test
        @DisplayName("QA D792 path re-verified: a take-home order of the ended stay is still handed over")
        void takeHomeOrderOfAnEndedStayIsHandedOver() {
            prescription.setEncounter(closedStayEncounter());
            prescription.setTakeHome(true);
            Dispense d = preparedFill();
            stubLocked(d);
            stubHandOverWrites(d);

            DispenseResponseDTO result = service.handOver(dispenseId, null);

            assertThat(result.getStatus()).isEqualTo("COMPLETED");
        }

        private com.example.hms.model.Encounter closedStayEncounter() {
            com.example.hms.model.Encounter stay = new com.example.hms.model.Encounter();
            stay.setAdmissionId(UUID.randomUUID());
            stay.setStatus(com.example.hms.enums.EncounterStatus.COMPLETED);
            return stay;
        }

        @Test
        @DisplayName("AC-6: the controlled-substance guard is re-run: 400")
        void controlledAtHandOver() {
            prescription.setControlledSubstance(true);
            stubLocked(preparedFill());

            assertThatThrownBy(() -> service.handOver(dispenseId, null))
                    .isInstanceOf(BusinessException.class)
                    .extracting("messageKey").isEqualTo("prescription.safeguard.CONTROLLED_SUBSTANCE.dispense");
            verify(dispenseRepository, never()).completePreparedFill(any(), any(), any(), any(), any(), any());
        }

        @Test
        @DisplayName("QA D922: a catalogue-controlled order without 2FA is not handed over whatever the tick")
        void catalogueControlledAtHandOver() {
            catalogueControlledWithoutTick();
            stubLocked(preparedFill());

            assertThatThrownBy(() -> service.handOver(dispenseId, null))
                    .isInstanceOf(BusinessException.class)
                    .extracting("messageKey").isEqualTo("prescription.safeguard.CONTROLLED_SUBSTANCE.dispense");
            verify(dispenseRepository, never()).completePreparedFill(any(), any(), any(), any(), any(), any());
        }

        @Test
        @DisplayName("rule 5: the right wristband makes the fill VERIFIED and is stored with its time")
        void rightWristbandVerifies() {
            Dispense d = preparedFill();
            stubLocked(d);
            stubHandOverWrites(d);
            HandOverRequestDTO body = HandOverRequestDTO.builder()
                    .patientScanValue(" " + patientId + " ").notes("Collected by the patient").build();

            service.handOver(dispenseId, body);

            verify(dispenseRepository).completePreparedFill(dispenseId, LocalDateTime.now(FIXED_CLOCK), user,
                    DispenseVerificationStatus.VERIFIED, patientId.toString(), LocalDateTime.now(FIXED_CLOCK));
            assertThat(d.getNotes()).isEqualTo("Collected by the patient");
        }

        @Test
        @DisplayName("rule 5: OVERRIDDEN at ready stays OVERRIDDEN; a product scan at ready alone is VERIFIED")
        void mergeRule() {
            Dispense overridden = preparedFill();
            overridden.setVerificationStatus(DispenseVerificationStatus.OVERRIDDEN);
            stubLocked(overridden);
            stubHandOverWrites(overridden);

            service.handOver(dispenseId, null);

            verify(dispenseRepository).completePreparedFill(eq(dispenseId), any(), eq(user),
                    eq(DispenseVerificationStatus.OVERRIDDEN), any(), any());

            Dispense scanned = preparedFill();
            scanned.setProductScanValue("LOT-LABEL");
            scanned.setScanVerifiedAt(LocalDateTime.of(2026, 10, 6, 8, 0));
            prescription.setStatus(PrescriptionStatus.SIGNED);
            when(dispenseRepository.findById(dispenseId)).thenReturn(Optional.of(scanned));
            stubHandOverWrites(scanned);

            service.handOver(dispenseId, null);

            verify(dispenseRepository).completePreparedFill(dispenseId, LocalDateTime.now(FIXED_CLOCK), user,
                    DispenseVerificationStatus.VERIFIED, null, LocalDateTime.of(2026, 10, 6, 8, 0));
        }

        @Test
        @DisplayName("#825 round 2: a hand-over note that fits exactly is appended")
        void noteThatFitsIsAppended() {
            Dispense d = preparedFill();
            d.setNotes("p".repeat(600));
            stubLocked(d);
            stubHandOverWrites(d);

            service.handOver(dispenseId, HandOverRequestDTO.builder().notes("h".repeat(399)).build());

            assertThat(d.getNotes()).hasSize(1000);
        }

        @Test
        @DisplayName("#825 round 2: a note one character too long is refused before any write, naming what fits")
        void noteTooLongIsRefusedBeforeAnyWrite() {
            Dispense d = preparedFill();
            d.setNotes("p".repeat(600));
            stubLocked(d);

            HandOverRequestDTO tooLong = HandOverRequestDTO.builder().notes("h".repeat(400)).build();
            assertThatThrownBy(() -> service.handOver(dispenseId, tooLong))
                    .isInstanceOf(BusinessException.class)
                    .hasMessage("The hand-over note is too long for this fill's notes; at most 399 characters fit.");
            verify(dispenseRepository, never()).completePreparedFill(any(), any(), any(), any(), any(), any());
            verifyNoInteractions(prescriberNotifier);
        }

        @Test
        @DisplayName("#825 round 3: a retried hand-over carrying its note answers the same 200; the stored note does not refuse it")
        void retryWithItsNoteIsAReplay() {
            Dispense d = preparedFill();
            stubLocked(d);
            stubHandOverWrites(d);
            HandOverRequestDTO body = HandOverRequestDTO.builder().notes("h".repeat(600)).build();

            DispenseResponseDTO first = service.handOver(dispenseId, body);
            DispenseResponseDTO retry = service.handOver(dispenseId, body);

            assertThat(first.getStatus()).isEqualTo("COMPLETED");
            assertThat(retry.getStatus()).isEqualTo("COMPLETED");
            assertThat(retry.getId()).isEqualTo(first.getId());
            assertThat(d.getNotes()).hasSize(600);
            // the side effects ran once, for the first call only
            verify(dispenseRepository, times(1))
                    .completePreparedFill(any(), any(), any(), any(), any(), any());
            verify(support, times(1)).logAudit(eq(AuditEventType.DISPENSE_HANDED_OVER),
                    anyString(), anyString(), eq("DISPENSE"));
            verify(support, times(1)).notifyDispensed(any(), any(), any());
            verify(prescriberNotifier, times(1)).notifyPrescriber(any(), any());
        }

        @Test
        @DisplayName("#825 round 2: with no preparation note the whole 1000 is available")
        void noPreparationNoteLeavesTheWholeField() {
            Dispense d = preparedFill();
            stubLocked(d);
            stubHandOverWrites(d);

            service.handOver(dispenseId, HandOverRequestDTO.builder().notes("h".repeat(1000)).build());

            assertThat(d.getNotes()).hasSize(1000);
        }

        @Test
        @DisplayName("AC-17: hand-over still works with the flag off")
        void flagOffStillHandsOver() {
            org.springframework.test.util.ReflectionTestUtils.setField(service, "readyForCollectionEnabled", false);
            Dispense d = preparedFill();
            stubLocked(d);
            stubHandOverWrites(d);

            assertThat(service.handOver(dispenseId, null).getStatus()).isEqualTo("COMPLETED");
        }
    }

    @Nested
    @DisplayName("cancel preparation (AC-7)")
    class CancelReady {

        @ParameterizedTest
        @EnumSource(value = ReadyCancelReason.class, names = {"PRESCRIPTION_WITHDRAWN", "PRESCRIPTION_CHANGED"})
        @DisplayName("a system reason, or none, is a 400 before anything is read")
        void systemReasonIsRefused(ReadyCancelReason reason) {
            CancelReadyRequestDTO systemReason = new CancelReadyRequestDTO(reason, com.example.hms.enums.ReturnedStockCondition.INTACT, null);
            CancelReadyRequestDTO noReason = new CancelReadyRequestDTO(null, com.example.hms.enums.ReturnedStockCondition.INTACT, null);
            assertThatThrownBy(() -> service.cancelReady(dispenseId, systemReason))
                    .isInstanceOf(BusinessException.class);
            assertThatThrownBy(() -> service.cancelReady(dispenseId, noReason))
                    .isInstanceOf(BusinessException.class);
            verifyNoInteractions(dispenseRepository, preparedFillVoider);
        }

        @Test
        @DisplayName("QA D3403: the stock's state is said, never assumed: none is a 400 naming stockCondition")
        void noStockConditionIsRefused() {
            CancelReadyRequestDTO noCondition = new CancelReadyRequestDTO(ReadyCancelReason.STOCK_UNAVAILABLE, null, null);
            assertThatThrownBy(() -> service.cancelReady(dispenseId, noCondition))
                    .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                    .extracting("field").isEqualTo("stockCondition");
            verifyNoInteractions(dispenseRepository, preparedFillVoider);
        }

        @Test
        @DisplayName("review of #1285: « stock manquant ou endommagé » never goes back on sale as intact")
        void stockUnavailableIsNeverIntact() {
            CancelReadyRequestDTO intact = new CancelReadyRequestDTO(ReadyCancelReason.STOCK_UNAVAILABLE,
                    com.example.hms.enums.ReturnedStockCondition.INTACT, null);
            assertThatThrownBy(() -> service.cancelReady(dispenseId, intact))
                    .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                    .hasFieldOrPropertyWithValue("messageKey", "dispense.ready.stockUnavailableNotIntact");
            verifyNoInteractions(dispenseRepository, preparedFillVoider);
        }

        @Test
        @DisplayName("scope, the lock, then the voider with the pharmacist's reason")
        void delegatesToTheVoider() {
            Dispense d = preparedFill();
            stubLocked(d);
            when(preparedFillVoider.cancel(d, ReadyCancelReason.STOCK_UNAVAILABLE, com.example.hms.enums.ReturnedStockCondition.DAMAGED, null)).thenAnswer(inv -> {
                d.setStatus(DispenseStatus.CANCELLED);
                return d;
            });

            DispenseResponseDTO result = service.cancelReady(dispenseId,
                    new CancelReadyRequestDTO(ReadyCancelReason.STOCK_UNAVAILABLE, com.example.hms.enums.ReturnedStockCondition.DAMAGED, null));

            assertThat(result.getStatus()).isEqualTo("CANCELLED");
            org.mockito.InOrder order = org.mockito.Mockito.inOrder(prescriptionRepository, preparedFillVoider);
            order.verify(prescriptionRepository).findByIdAndHospitalIdForUpdate(eq(prescriptionId), any());
            order.verify(preparedFillVoider).cancel(d, ReadyCancelReason.STOCK_UNAVAILABLE, com.example.hms.enums.ReturnedStockCondition.DAMAGED, null);
        }

        @Test
        @DisplayName("QA D792 (#953 review, round 2): cancelling the fill V233 held on an open stay encounter "
                + "discontinues the order and takes it off the queue")
        void cancellingTheHeldFillOfAnEndedStayOrderDiscontinuesIt() {
            // The open_stay_encounter shape V233 holds: filed on the stay's own
            // encounter, left IN_PROGRESS, while the admission is DISCHARGED.
            com.example.hms.repository.AdmissionRepository admissions =
                    mock(com.example.hms.repository.AdmissionRepository.class);
            com.example.hms.model.Admission stay = new com.example.hms.model.Admission();
            stay.setId(UUID.randomUUID());
            stay.setHospital(hospital);
            stay.setStatus(com.example.hms.enums.AdmissionStatus.DISCHARGED);
            stay.setAdmissionDateTime(java.time.LocalDateTime.of(2026, 10, 24, 4, 0));
            stay.setActualDischargeDateTime(java.time.LocalDateTime.of(2026, 10, 24, 4, 43));
            when(admissions.findByPatient_IdAndHospital_Id(patientId, hospitalId)).thenReturn(java.util.List.of(stay));
            com.example.hms.model.Encounter openStayEncounter = new com.example.hms.model.Encounter();
            openStayEncounter.setAdmissionId(stay.getId());
            openStayEncounter.setEncounterType(com.example.hms.enums.EncounterType.INPATIENT);
            openStayEncounter.setStatus(com.example.hms.enums.EncounterStatus.IN_PROGRESS);
            prescription.setEncounter(openStayEncounter);
            prescription.setCreatedAt(java.time.LocalDateTime.of(2026, 10, 24, 4, 30));

            com.example.hms.service.pharmacy.partner.WithdrawnOrderPartnerHandler withdrawnOrders =
                    mock(com.example.hms.service.pharmacy.partner.WithdrawnOrderPartnerHandler.class);
            com.example.hms.service.AuditEventLogService audit = mock(com.example.hms.service.AuditEventLogService.class);
            org.springframework.test.util.ReflectionTestUtils.setField(service, "stayOrderDiscontinuation",
                    new com.example.hms.service.StayOrderDiscontinuation(prescriptionRepository, preparedFillVoider,
                            queueClaimService, withdrawnOrders, TestMessageSources.bundles(),
                            new com.example.hms.service.EndedStayOrderGuard(admissions),
                            routingDecisionRepository, audit, dispenseRepository));

            Dispense d = preparedFill();
            stubLocked(d);
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(preparedFillVoider.cancel(d, ReadyCancelReason.NOT_COLLECTED, com.example.hms.enums.ReturnedStockCondition.INTACT, null)).thenAnswer(inv -> {
                d.setStatus(DispenseStatus.CANCELLED);
                return d;
            });

            DispenseResponseDTO result = service.cancelReady(dispenseId,
                    new CancelReadyRequestDTO(ReadyCancelReason.NOT_COLLECTED, com.example.hms.enums.ReturnedStockCondition.INTACT, null));

            assertThat(result.getStatus()).isEqualTo("CANCELLED");
            assertThat(prescription.getStatus()).isEqualTo(PrescriptionStatus.DISCONTINUED);
            assertThat(prescription.getWithdrawalReason()).isNotBlank();
            // Off the work queue: every queue query filters on these statuses.
            assertThat(prescription.getStatus()).isNotIn(DispenseServiceImpl.WORK_QUEUE_STATUSES);
            verify(prescriptionRepository).save(prescription);
            verify(withdrawnOrders).withdrawPartnerOffers(prescription);
            verify(queueClaimService).releaseOnExit(prescription,
                    com.example.hms.enums.QueueClaimReleaseReason.WITHDRAWN, userId,
                    com.example.hms.enums.QueueClaimExitActor.OTHER);
            verify(audit).logEvent(org.mockito.ArgumentMatchers.argThat(e ->
                    e.getEventType() == AuditEventType.PRESCRIPTION_DISCONTINUED
                            && prescriptionId.toString().equals(e.getResourceId())
                            && !String.valueOf(e.getEventDescription()).contains("Amoxicillin")));
            // The fill was voided once, by the pharmacist's cancel, never a second time.
            verify(preparedFillVoider, never()).voidPreparedFill(any(), any());
        }

        @Test
        @DisplayName("QA D792 path re-verified: cancelling a fill of an order of a stay still in progress leaves the order live")
        void cancellingTheFillOfALiveStayOrderLeavesItSigned() {
            com.example.hms.repository.AdmissionRepository admissions =
                    mock(com.example.hms.repository.AdmissionRepository.class);
            com.example.hms.model.Admission stay = new com.example.hms.model.Admission();
            stay.setId(UUID.randomUUID());
            stay.setHospital(hospital);
            stay.setStatus(com.example.hms.enums.AdmissionStatus.ACTIVE);
            stay.setAdmissionDateTime(java.time.LocalDateTime.of(2026, 10, 24, 4, 0));
            when(admissions.findByPatient_IdAndHospital_Id(patientId, hospitalId)).thenReturn(java.util.List.of(stay));
            com.example.hms.model.Encounter openStayEncounter = new com.example.hms.model.Encounter();
            openStayEncounter.setAdmissionId(stay.getId());
            openStayEncounter.setEncounterType(com.example.hms.enums.EncounterType.INPATIENT);
            openStayEncounter.setStatus(com.example.hms.enums.EncounterStatus.IN_PROGRESS);
            prescription.setEncounter(openStayEncounter);

            org.springframework.test.util.ReflectionTestUtils.setField(service, "stayOrderDiscontinuation",
                    new com.example.hms.service.StayOrderDiscontinuation(prescriptionRepository, preparedFillVoider,
                            queueClaimService, mock(com.example.hms.service.pharmacy.partner.WithdrawnOrderPartnerHandler.class),
                            TestMessageSources.bundles(), new com.example.hms.service.EndedStayOrderGuard(admissions),
                            routingDecisionRepository, mock(com.example.hms.service.AuditEventLogService.class),
                            dispenseRepository));

            Dispense d = preparedFill();
            stubLocked(d);
            when(preparedFillVoider.cancel(d, ReadyCancelReason.NOT_COLLECTED, com.example.hms.enums.ReturnedStockCondition.INTACT, null)).thenAnswer(inv -> {
                d.setStatus(DispenseStatus.CANCELLED);
                return d;
            });

            service.cancelReady(dispenseId, new CancelReadyRequestDTO(ReadyCancelReason.NOT_COLLECTED, com.example.hms.enums.ReturnedStockCondition.INTACT, null));

            assertThat(prescription.getStatus()).isEqualTo(PrescriptionStatus.SIGNED);
            verify(prescriptionRepository, never()).save(any());
            verify(queueClaimService, never()).releaseOnExit(any(), any(), any(), any());
        }

        @Test
        @DisplayName("a row that is not PENDING: 409, the voider is not called")
        void notPending() {
            Dispense d = preparedFill();
            d.setStatus(DispenseStatus.COMPLETED);
            stubLocked(d);

            CancelReadyRequestDTO other = new CancelReadyRequestDTO(ReadyCancelReason.OTHER, com.example.hms.enums.ReturnedStockCondition.INTACT, null);
            assertThatThrownBy(() -> service.cancelReady(dispenseId, other))
                    .isInstanceOf(ConflictException.class);
            verifyNoInteractions(preparedFillVoider);
        }

        @Test
        @DisplayName("the old /cancel still refuses a PENDING row")
        void oldCancelRefusesPending() {
            Dispense d = preparedFill();
            when(dispenseRepository.findById(dispenseId)).thenReturn(Optional.of(d));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findByIdForUpdate(prescriptionId)).thenReturn(Optional.of(prescription));
            when(dispenseRepository.findLockedById(dispenseId)).thenReturn(Optional.of(d));

            assertThatThrownBy(() -> service.cancelDispense(dispenseId, null, CANCEL_REASON))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("Only completed or partial");
        }
    }

    @Nested
    @DisplayName("tenancy (AC-14)")
    class Tenancy {

        private final com.example.hms.exception.GlobalExceptionHandler handler =
                new com.example.hms.exception.GlobalExceptionHandler();

        @SuppressWarnings("unchecked")
        private java.util.Map<String, Object> bodyOf(Runnable call) {
            org.springframework.web.context.request.WebRequest request =
                    mock(org.springframework.web.context.request.WebRequest.class);
            when(request.getDescription(false)).thenReturn("uri=/api/pharmacy/dispense/x");
            try {
                call.run();
            } catch (com.example.hms.exception.ResourceNotFoundException ex) {
                java.util.Map<String, Object> body = new java.util.HashMap<>(
                        (java.util.Map<String, Object>) handler.handleResourceNotFoundException(ex, request).getBody());
                body.remove("timestamp");
                body.remove("path");
                return body;
            }
            throw new AssertionError("expected a 404");
        }

        private java.util.List<java.util.Map<String, Object>> threeRefusals(Runnable call) {
            // a random id
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(dispenseRepository.findPrescriptionIdById(dispenseId)).thenReturn(Optional.empty());
            java.util.Map<String, Object> randomId = bodyOf(call);

            // a dispense at another hospital's pharmacy
            Hospital other = new Hospital();
            other.setId(UUID.randomUUID());
            Pharmacy foreign = Pharmacy.builder().hospital(other).name("Elsewhere").build();
            Dispense d = preparedFill();
            d.setPharmacy(foreign);
            when(dispenseRepository.findPrescriptionIdById(dispenseId)).thenReturn(Optional.of(prescriptionId));
            when(dispenseRepository.findById(dispenseId)).thenReturn(Optional.of(d));
            java.util.Map<String, Object> foreignHospital = bodyOf(call);

            // a caller with no hospital scope
            when(roleValidator.requireActiveHospitalId()).thenReturn(null);
            java.util.Map<String, Object> nullScope = bodyOf(call);

            return java.util.List.of(randomId, foreignHospital, nullScope);
        }

        @Test
        @DisplayName("hand-over: a random id, another hospital's fill and a null scope answer the same 404 body")
        void handOverAnswersTheSame() {
            var bodies = threeRefusals(() -> service.handOver(dispenseId, null));

            assertThat(bodies.get(0)).containsEntry("status", 404)
                    .containsEntry("message", "Dispense record not found");
            assertThat(bodies.get(1)).isEqualTo(bodies.get(0));
            assertThat(bodies.get(2)).isEqualTo(bodies.get(0));
            verify(prescriptionRepository, never()).findByIdForUpdate(any());
        }

        @Test
        @DisplayName("cancel-ready: the same three answer the same 404 body")
        void cancelReadyAnswersTheSame() {
            var bodies = threeRefusals(() -> service.cancelReady(dispenseId,
                    new CancelReadyRequestDTO(ReadyCancelReason.OTHER, com.example.hms.enums.ReturnedStockCondition.INTACT, null)));

            assertThat(bodies.get(0)).containsEntry("status", 404)
                    .containsEntry("message", "Dispense record not found");
            assertThat(bodies.get(1)).isEqualTo(bodies.get(0));
            assertThat(bodies.get(2)).isEqualTo(bodies.get(0));
            verifyNoInteractions(preparedFillVoider);
        }
    }

    @Nested
    @DisplayName("work queue (AC-11)")
    class WorkQueue {

        private final LocalDateTime now = LocalDateTime.now(FIXED_CLOCK);

        private Dispense preparedAt(Prescription rx, LocalDateTime readyAt) {
            User preparer = new User();
            preparer.setId(UUID.randomUUID());
            preparer.setFirstName("Awa");
            preparer.setLastName("Ouedraogo");
            Dispense d = Dispense.builder()
                    .prescription(rx)
                    .preparedByUser(preparer)
                    .dispensedByUser(preparer)
                    .medicationName("Amoxicillin")
                    .quantityRequested(BigDecimal.TEN)
                    .quantityDispensed(BigDecimal.TEN)
                    .unit("tablets")
                    .status(DispenseStatus.PENDING)
                    .dispensedAt(null)
                    .build();
            d.setId(UUID.randomUUID());
            d.setCreatedAt(readyAt);
            return d;
        }

        private java.util.List<com.example.hms.payload.dto.pharmacy.WorkQueuePrescriptionDTO> queue(
                java.util.List<Prescription> rows, java.util.List<Dispense> open) {
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findWorkQueue(any(), any(), any()))
                    .thenReturn(new org.springframework.data.domain.PageImpl<>(rows));
            when(dispenseRepository.findByPrescription_IdInAndStatus(any(), eq(DispenseStatus.PENDING)))
                    .thenReturn(open);
            return service.getWorkQueue(org.springframework.data.domain.PageRequest.of(0, 20)).getContent();
        }

        private Prescription another() {
            Prescription rx = new Prescription();
            rx.setId(UUID.randomUUID());
            rx.setStatus(PrescriptionStatus.SIGNED);
            rx.setPharmacistVerifiedAt(java.time.LocalDateTime.now());
            rx.setMedicationName("Paracetamol");
            return rx;
        }

        @Test
        @DisplayName("a prepared order carries its preparation; the others carry none; one query for the page")
        void decoratesThePreparedRows() {
            Prescription plain = another();
            Dispense prepared = preparedAt(prescription, now.minusHours(2));

            var rows = queue(java.util.List.of(prescription, plain), java.util.List.of(prepared));

            var ready = rows.get(0).getReadyForCollection();
            assertThat(ready).isNotNull();
            assertThat(ready.getDispenseId()).isEqualTo(prepared.getId());
            assertThat(ready.getReadyAt()).isEqualTo(now.minusHours(2));
            assertThat(ready.getPreparedByName()).isEqualTo("Awa Ouedraogo");
            assertThat(ready.getQuantity()).isEqualByComparingTo("10");
            assertThat(ready.getUnit()).isEqualTo("tablets");
            assertThat(ready.getReminderSentAt()).isNull();
            assertThat(rows.get(0).getAttentionReason()).isNull();
            assertThat(rows.get(1).getReadyForCollection()).isNull();
            verify(dispenseRepository, times(1))
                    .findByPrescription_IdInAndStatus(any(), eq(DispenseStatus.PENDING));
        }

        @Test
        @DisplayName("READY_UNCOLLECTED once it has waited longer than 7 days, not before")
        void uncollectedAfterSevenDays() {
            Prescription fresh = another();
            var rows = queue(java.util.List.of(prescription, fresh), java.util.List.of(
                    preparedAt(prescription, now.minusDays(7).minusMinutes(1)),
                    preparedAt(fresh, now.minusDays(6))));

            assertThat(rows.get(0).getAttentionReason()).isEqualTo("READY_UNCOLLECTED");
            assertThat(rows.get(0).isNeedsAttention()).isTrue();
            assertThat(rows.get(1).getAttentionReason()).isNull();
            assertThat(rows.get(1).isNeedsAttention()).isFalse();
        }

        @Test
        @DisplayName("READY_UNCOLLECTED is the lowest precedence: a status reason wins")
        void statusReasonWins() {
            prescription.setStatus(PrescriptionStatus.PENDING_STOCK);

            var rows = queue(java.util.List.of(prescription), java.util.List.of(
                    preparedAt(prescription, now.minusDays(30))));

            assertThat(rows.get(0).getAttentionReason()).isEqualTo("PENDING_STOCK");
        }

        @Test
        @DisplayName("preparing is acting on an answered question: the CLARIFICATION_RESOLVED cue clears (coalesce)")
        void preparingActsOnTheAnswer() {
            prescription.setClarificationResolvedAt(now.minusHours(5));
            Dispense prepared = preparedAt(prescription, now.minusHours(1));
            when(dispenseRepository.findByPrescription_IdInAndStatusNotOrderByDispensedAtDesc(any(), eq(DispenseStatus.CANCELLED)))
                    .thenReturn(java.util.List.of(prepared));

            var rows = queue(java.util.List.of(prescription), java.util.List.of(prepared));

            assertThat(rows.get(0).getAttentionReason()).isNull();
            assertThat(rows.get(0).getClarificationResolvedAt()).isNull();
        }
    }

    @Nested
    @DisplayName("QA D3940 / D3942: the prepared product is the prescribed one, at ready and at hand-over")
    class PreparedProduct {

        private void twoHundredFiftyMilligramLot() {
            prescription.setMedicationName("Amoxicillin 500 mg");
            MedicationCatalogItem lotItem = inventoryItem.getMedicationCatalogItem();
            lotItem.setNameFr("P77 Amoxicilline 250 mg");
            lotItem.setStrength("250");
            lotItem.setStrengthUnit("mg");
        }

        @Test
        @DisplayName("a 250 mg lot is not prepared for a 500 mg order; nothing is set aside")
        void anotherStrengthIsNotPrepared() {
            twoHundredFiftyMilligramLot();
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            org.mockito.Mockito.lenient().when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any()))
                    .thenReturn(Optional.of(prescription));
            when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            org.mockito.Mockito.lenient().when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));
            DispenseRequestDTO dto = request();
            dto.setStockLotId(stockLotId);

            assertThatThrownBy(() -> service.markReadyForCollection(dto))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("another strength");
            verify(stockLotRepository, never()).decrementRemaining(any(), any(), any());
            verify(dispenseRepository, never()).save(any());
        }

        @Test
        @DisplayName("a fill prepared from another strength before the check is not handed over")
        void aMismatchedPreparationIsNotHandedOver() {
            twoHundredFiftyMilligramLot();
            Dispense d = preparedFill();
            stubLocked(d);

            assertThatThrownBy(() -> service.handOver(dispenseId, null))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("another strength");
            verify(dispenseRepository, never()).completePreparedFill(any(), any(), any(), any(), any(), any());
        }

        @Test
        @DisplayName("D3942: the queue row names the product prepared and the substitution")
        void theQueueRowNamesThePreparedProduct() {
            Dispense d = preparedFill();
            d.setMedicationName("Amoxicilline 500 mg comprimé");
            d.setSubstitution(true);
            d.setSubstitutionReason("Rupture des gélules");
            com.example.hms.payload.dto.pharmacy.WorkQueuePrescriptionDTO.ReadyForCollection ready =
                    org.springframework.test.util.ReflectionTestUtils.invokeMethod(
                            DispenseServiceImpl.class, "toReadyForCollection", d);

            assertThat(ready.getMedicationName()).isEqualTo("Amoxicilline 500 mg comprimé");
            assertThat(ready.isSubstitution()).isTrue();
            assertThat(ready.getSubstitutionReason()).isEqualTo("Rupture des gélules");
        }
    }

    @Nested
    @DisplayName("an order whose name states another strength than its item leaves by no path")
    class StrengthConflictGate {

        /** « Paracétamol 1 g » linked to a 500 mg item: signed before the rule, and verified since. */
        private void theOrderStatesAnotherStrengthThanItsItem() {
            MedicationCatalogItem tablet = new MedicationCatalogItem();
            tablet.setId(UUID.randomUUID());
            tablet.setNameFr("Paracétamol");
            tablet.setGenericName("Paracétamol");
            tablet.setStrength("500");
            tablet.setStrengthUnit("mg");
            prescription.setMedicationName("Paracétamol 1 g");
            prescription.setMedicationCatalogItemId(tablet.getId());
            prescription.setPharmacistVerifiedAt(LocalDateTime.now(FIXED_CLOCK).minusDays(1));
            org.mockito.Mockito.doReturn(tablet).when(dispenseVerificationService).prescribedItemOf(any());
        }

        private void stubTheFill() {
            org.mockito.Mockito.lenient().when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            org.mockito.Mockito.lenient().when(roleValidator.getCurrentUserId()).thenReturn(userId);
            org.mockito.Mockito.lenient().when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any()))
                    .thenReturn(Optional.of(prescription));
            org.mockito.Mockito.lenient().when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            org.mockito.Mockito.lenient().when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            org.mockito.Mockito.lenient().when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            org.mockito.Mockito.lenient().when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));
        }

        private void assertRefusedAndNothingMoved(org.assertj.core.api.ThrowableAssert.ThrowingCallable fill) {
            assertThatThrownBy(fill)
                    .isInstanceOf(BusinessException.class)
                    .extracting("messageKey").isEqualTo("pharmacy.r7.nameStrengthConflict");
            verify(stockLotRepository, never()).decrementRemaining(any(), any(), any());
            verify(dispenseRepository, never()).save(any());
            verify(dispenseRepository, never()).completePreparedFill(any(), any(), any(), any(), any(), any());
        }

        @Test
        @DisplayName("a one-step fill with no lot and no product named: the linked item is not restored and dispensed")
        void aOneStepFillThatNamesNoProduct() {
            theOrderStatesAnotherStrengthThanItsItem();
            stubTheFill();
            DispenseRequestDTO dto = request();
            dto.setMedicationCatalogItemId(null);

            assertRefusedAndNothingMoved(() -> service.createDispense(dto));
        }

        @Test
        @DisplayName("a one-step fill from a lot")
        void aOneStepFillFromALot() {
            theOrderStatesAnotherStrengthThanItsItem();
            stubTheFill();
            DispenseRequestDTO dto = request();
            dto.setStockLotId(stockLotId);

            assertRefusedAndNothingMoved(() -> service.createDispense(dto));
        }

        @Test
        @DisplayName("a partial fill")
        void aPartialFill() {
            theOrderStatesAnotherStrengthThanItsItem();
            stubTheFill();
            DispenseRequestDTO dto = request();
            dto.setStockLotId(stockLotId);
            dto.setQuantityDispensed(BigDecimal.ONE);

            assertRefusedAndNothingMoved(() -> service.createDispense(dto));
        }

        @Test
        @DisplayName("a recorded substitution")
        void aSubstitution() {
            theOrderStatesAnotherStrengthThanItsItem();
            stubTheFill();
            DispenseRequestDTO dto = request();
            dto.setStockLotId(stockLotId);
            dto.setSubstitution(true);
            dto.setSubstitutionReason("Rupture du dosage prescrit");

            assertRefusedAndNothingMoved(() -> service.createDispense(dto));
        }

        @Test
        @DisplayName("a fill attested at the counter by the dispensing pharmacist, on an order nobody verified")
        void aFillVerifiedAtTheCounter() {
            theOrderStatesAnotherStrengthThanItsItem();
            prescription.setPharmacistVerifiedAt(null);
            stubTheFill();
            DispenseRequestDTO dto = request();
            dto.setVerifiedBy(userId);

            assertRefusedAndNothingMoved(() -> service.createDispense(dto));
            assertThat(prescription.getPharmacistVerifiedAt()).isNull();
        }

        @Test
        @DisplayName("a fill prepared for collection, with a lot and with none")
        void aPreparedFill() {
            theOrderStatesAnotherStrengthThanItsItem();
            stubTheFill();
            DispenseRequestDTO withLot = request();
            withLot.setStockLotId(stockLotId);
            DispenseRequestDTO withNone = request();
            withNone.setMedicationCatalogItemId(null);

            assertRefusedAndNothingMoved(() -> service.markReadyForCollection(withLot));
            assertRefusedAndNothingMoved(() -> service.markReadyForCollection(withNone));
        }

        @Test
        @DisplayName("a fill prepared before the rule is not handed over")
        void aFillPreparedEarlierIsNotHandedOver() {
            theOrderStatesAnotherStrengthThanItsItem();
            stubLocked(preparedFill());

            assertRefusedAndNothingMoved(() -> service.handOver(dispenseId, null));
        }

        @Test
        @DisplayName("an order whose name and item agree is handed over as before")
        void anOrderThatAgreesIsHandedOver() {
            Dispense d = preparedFill();
            stubLocked(d);
            stubHandOverWrites(d);

            assertThat(service.handOver(dispenseId, null).getStatus()).isEqualTo("COMPLETED");
        }
    }
}

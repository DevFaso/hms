package com.example.hms.service.pharmacy;

import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.CdsAlertSeverity;
import com.example.hms.enums.DispenseStatus;
import com.example.hms.enums.DispenseVerificationStatus;
import com.example.hms.enums.PharmacyType;
import com.example.hms.enums.PrescriptionStatus;
import com.example.hms.enums.RefillStatus;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.pharmacy.DispenseMapper;
import com.example.hms.model.Hospital;
import com.example.hms.model.medication.MedicationCatalogItem;
import com.example.hms.model.Patient;
import com.example.hms.model.Prescription;
import com.example.hms.model.RefillRequest;
import com.example.hms.model.User;
import com.example.hms.model.pharmacy.Dispense;
import com.example.hms.model.pharmacy.InventoryItem;
import com.example.hms.model.pharmacy.Pharmacy;
import com.example.hms.model.pharmacy.StockLot;
import com.example.hms.payload.dto.pharmacy.CdsAlertResult;
import com.example.hms.payload.dto.pharmacy.DispenseRequestDTO;
import com.example.hms.payload.dto.pharmacy.DispenseResponseDTO;
import com.example.hms.repository.MedicationCatalogItemRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.PrescriptionRepository;
import com.example.hms.repository.RefillRequestRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.pharmacy.DispenseRepository;
import com.example.hms.repository.pharmacy.InventoryItemRepository;
import com.example.hms.repository.pharmacy.PharmacyRepository;
import com.example.hms.repository.pharmacy.StockLotRepository;
import com.example.hms.repository.pharmacy.StockTransactionRepository;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.utility.LotBarcode;
import com.example.hms.utility.RoleValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

import com.example.hms.enums.StockTransactionType;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@org.junit.jupiter.api.extension.ExtendWith(com.example.hms.i18n.EnglishMessageBundles.class)
class DispenseServiceImplTest {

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
    @Mock private AuditEventLogService auditEventLogService;
    @Mock private PharmacyServiceSupport support;
    @Mock private CdsCheckService cdsCheckService;
    @Mock private PrescriberPharmacyNotifier prescriberNotifier;
    @Mock private com.example.hms.repository.pharmacy.PrescriptionRoutingDecisionRepository routingDecisionRepository;

    // Real, not mocked: the guard is a pure rule with its own test.
    @org.mockito.Spy
    private ControlledSubstanceGuard controlledSubstanceGuard =
        new ControlledSubstanceGuard(new PrescriptionControlledResolver(mock(MedicationCatalogItemRepository.class)));

    /**
     * Also real, for the same reason — a pure rule with its own test
     * (DispenseVerificationServiceTest). Mocking it here would make these
     * tests assert that the service CALLS a gate rather than that the gate
     * stops anything, which is exactly how the reservation transitions in
     * #515 ended up with no test at all.
     */
    private static final java.time.LocalDate TODAY = java.time.LocalDate.of(2026, 8, 25);

    private static final java.time.Clock FIXED_CLOCK = java.time.Clock.fixed(
        TODAY.atStartOfDay(java.time.ZoneOffset.UTC).toInstant(), java.time.ZoneOffset.UTC);

    @org.mockito.Spy
    private DispenseVerificationService dispenseVerificationService =
        new DispenseVerificationService(FIXED_CLOCK);

    /** The service's own clock, so dispensedAt and scanVerifiedAt are pinned too. */
    @org.mockito.Spy
    private java.time.Clock clock = FIXED_CLOCK;

    /** QA D156: real, so the tests exercise the rule and not a stub of it. */
    @org.mockito.Spy
    private PharmacistVerificationService pharmacistVerificationService =
        new PharmacistVerificationService(null, null, null, FIXED_CLOCK, new com.example.hms.service.EndedStayOrderGuard(mock(com.example.hms.repository.AdmissionRepository.class)));

    /** G13: the work-queue claim; exit-path releases are verified where they matter. */
    @Mock private com.example.hms.service.pharmacy.PrescriptionQueueClaimService queueClaimService;

    /** QA D241: real, so the lot picker's response is what the portal gets. */
    @org.mockito.Spy
    private com.example.hms.mapper.pharmacy.StockLotMapper stockLotMapper =
        new com.example.hms.mapper.pharmacy.StockLotMapper();

    /** QA D404: the money follows a cancelled dispense. */
    @Mock private PharmacyPaymentVoider paymentVoider;
    @Mock private com.example.hms.repository.pharmacy.PharmacyPaymentRepository paymentRepository;
    /** QA D654: the controlled-stock witness rule. */
    @Mock private ControlledStockWitness controlledStockWitness;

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

    private final UUID prescriptionId = UUID.randomUUID();
    private final UUID patientId = UUID.randomUUID();
    private final UUID pharmacyId = UUID.randomUUID();
    private final UUID hospitalId = UUID.randomUUID();
    private final UUID dispenseId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();
    private final UUID stockLotId = UUID.randomUUID();

    private Hospital hospital;
    private Pharmacy pharmacy;
    private Prescription prescription;
    private Patient patient;
    private User user;
    private StockLot stockLot;
    private InventoryItem inventoryItem;
    private MedicationCatalogItem catalogItem;

    @BeforeEach
    void setUp() {
        hospital = new Hospital();
        hospital.setId(hospitalId);

        pharmacy = Pharmacy.builder().hospital(hospital).name("Main Pharmacy").build();
        pharmacy.setId(pharmacyId);

        prescription = new Prescription();
        prescription.setId(prescriptionId);
        prescription.setStatus(PrescriptionStatus.SIGNED);
        // QA D512: every fill needs a pharmacist verification; the fixture is
        // verified unless a test is about the verification itself.
        prescription.setPharmacistVerifiedAt(java.time.LocalDateTime.of(2026, 8, 24, 8, 0));
        prescription.setMedicationName("Amoxicillin");
        prescription.setQuantity(BigDecimal.TEN);

        patient = new Patient();
        patient.setId(patientId);
        prescription.setHospital(hospital);
        prescription.setPatient(patient);

        user = new User();
        user.setId(userId);

        // The catalogue item and the expiry date are not decoration: expiry
        // is NOT NULL in the schema, so the lot this fixture used to build —
        // no expiry, no linked medication — could never have existed in a
        // real database. V138 made that unreality visible by giving the
        // columns their first reader.
        catalogItem = new MedicationCatalogItem();
        catalogItem.setId(UUID.randomUUID());
        catalogItem.setGenericName("Amoxicillin");
        catalogItem.setNameFr("Amoxicilline");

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
        // #926 review: by default the lot has issued plenty, so the lot cap does not bind.
        org.mockito.Mockito.lenient().when(stockTransactionRepository.sumQuantityForLot(any(),
                eq(StockTransactionServiceImpl.ISSUED_TYPES)))
                .thenReturn(new BigDecimal("1000"));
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

    private DispenseRequestDTO buildRequest() {
        return DispenseRequestDTO.builder()
                .prescriptionId(prescriptionId)
                .patientId(patientId)
                .pharmacyId(pharmacyId)
                .dispensedBy(userId)
                // QA D4181 (r81): the product the fill is priced on (the lot's, when a lot is named).
                .medicationCatalogItemId(catalogItem.getId())
                .medicationName("Amoxicillin")
                .quantityRequested(BigDecimal.TEN)
                .quantityDispensed(BigDecimal.TEN)
                // QA D1141: every fill carries its unit (the server refuses one without).
                .unit("capsule")
                .build();
    }

    private Dispense buildDispense(DispenseStatus status) {
        Dispense d = Dispense.builder()
                .prescription(prescription)
                .patient(patient)
                .pharmacy(pharmacy)
                .dispensedByUser(user)
                .medicationName("Amoxicillin")
                .quantityRequested(BigDecimal.TEN)
                .quantityDispensed(BigDecimal.TEN)
                .status(status)
                .build();
        d.setId(dispenseId);
        return d;
    }

    @Test
    void reviewsTheSelectedOrderBeforePreparation() {
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(prescriptionRepository.findById(prescriptionId)).thenReturn(java.util.Optional.of(prescription));
        prescription.setOverrideReason("Reviewed");
        when(cdsCheckService.checkAtDispense(prescription, patientId))
            .thenReturn(com.example.hms.payload.dto.pharmacy.CdsAlertResult.clear());
        assertThat(service.reviewForDispense(prescriptionId).prescriberReason()).isEqualTo("Reviewed");
        when(roleValidator.requireActiveHospitalId()).thenReturn(UUID.randomUUID());
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.reviewForDispense(prescriptionId))
            .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
    }

    @Nested
    @DisplayName("G13: the work-queue claim")
    class QueueClaim {

        private void stubFullFill(DispenseRequestDTO dto) {
            Dispense entity = buildDispense(DispenseStatus.COMPLETED);
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(dispenseMapper.toEntity(eq(dto), any())).thenReturn(entity);
            when(dispenseRepository.save(any(Dispense.class))).thenReturn(entity);
            when(dispenseRepository.sumQuantityDispensedForPrescription(prescriptionId, DispenseRepository.NOT_A_FILL))
                    .thenReturn(BigDecimal.TEN);
            when(prescriptionRepository.save(any(Prescription.class))).thenReturn(prescription);
            when(dispenseMapper.toResponseDTO(entity)).thenReturn(DispenseResponseDTO.builder().id(dispenseId).build());
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
        }

        @Test
        @DisplayName("AC-8/AC-9: a one-step fill ends the claim in its transaction: DISPENSED, the dispenser, QUEUE_ROLE")
        void oneStepFillEndsTheClaim() {
            DispenseRequestDTO dto = buildRequest();
            stubFullFill(dto);

            service.createDispense(dto);

            verify(queueClaimService).releaseOnExit(prescription,
                    com.example.hms.enums.QueueClaimReleaseReason.DISPENSED, userId,
                    com.example.hms.enums.QueueClaimExitActor.QUEUE_ROLE);
        }

        @Test
        @DisplayName("AC-9: a refused fill (400, not dispensable) keeps the claim: no release")
        void refusedFillKeepsTheClaim() {
            prescription.setStatus(PrescriptionStatus.PENDING_CLARIFICATION);
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));

            DispenseRequestDTO request = buildRequest();
            assertThatThrownBy(() -> service.createDispense(request)).isInstanceOf(BusinessException.class);
            verify(queueClaimService, never()).releaseOnExit(any(), any(), any(), any());
        }

        private com.example.hms.payload.dto.pharmacy.WorkQueueClaimDTO claimDto(boolean mine) {
            return com.example.hms.payload.dto.pharmacy.WorkQueueClaimDTO.builder()
                    .prescriptionId(prescriptionId).claimedByUserId(UUID.randomUUID())
                    .claimedByName("Awa Sanou").mine(mine).build();
        }

        @Test
        @DisplayName("AC-2: each row carries its active claim from ONE batched lookup per page; rows without one carry none")
        void queueRowsCarryTheirClaim() {
            Pageable pageable = PageRequest.of(0, 20);
            Prescription other = new Prescription();
            other.setId(UUID.randomUUID());
            other.setStatus(PrescriptionStatus.SIGNED);
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findWorkQueue(eq(hospitalId), any(), eq(pageable)))
                    .thenReturn(new PageImpl<>(List.of(prescription, other)));
            when(queueClaimService.activeClaimsFor(List.of(prescription, other)))
                    .thenReturn(java.util.Map.of(prescriptionId, claimDto(false)));

            List<com.example.hms.payload.dto.pharmacy.WorkQueuePrescriptionDTO> rows =
                    service.getWorkQueue(pageable, com.example.hms.enums.QueueClaimFilter.ALL).getContent();

            verify(queueClaimService, times(1)).activeClaimsFor(any());
            assertThat(rows.get(0).getClaim().getClaimedByName()).isEqualTo("Awa Sanou");
            assertThat(rows.get(0).getClaim().isMine()).isFalse();
            assertThat(rows.get(1).getClaim()).isNull();
        }

        @Test
        @DisplayName("QA D1001: each row carries what remains to dispense (prescribed minus fills not cancelled), one query")
        void queueRowsCarryTheRemainingQuantity() {
            Pageable pageable = PageRequest.of(0, 20);
            prescription.setQuantity(new BigDecimal("20"));
            Prescription untouched = new Prescription();
            untouched.setId(UUID.randomUUID());
            untouched.setStatus(PrescriptionStatus.SIGNED);
            untouched.setQuantity(new BigDecimal("40"));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findWorkQueue(eq(hospitalId), any(), eq(pageable)))
                    .thenReturn(new PageImpl<>(List.of(prescription, untouched)));
            when(dispenseRepository.sumQuantityCommittedByPrescriptionIds(any()))
                    .thenReturn(List.<Object[]>of(new Object[] {prescriptionId, new BigDecimal("10")}));

            List<com.example.hms.payload.dto.pharmacy.WorkQueuePrescriptionDTO> rows =
                    service.getWorkQueue(pageable, com.example.hms.enums.QueueClaimFilter.ALL).getContent();

            verify(dispenseRepository, times(1)).sumQuantityCommittedByPrescriptionIds(any());
            assertThat(rows.get(0).getQuantity()).isEqualByComparingTo("20");
            assertThat(rows.get(0).getRemainingQuantity()).isEqualByComparingTo("10");
            assertThat(rows.get(1).getRemainingQuantity()).isEqualByComparingTo("40");
        }

        @Test
        @DisplayName("QA D2319: a typed term searches the caller's hospital queue, accents folded, and the rows carry their claims")
        void searchNarrowsTheSameQueue() {
            Pageable pageable = PageRequest.of(0, 20);
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.searchWorkQueue(eq(hospitalId), any(), eq("%kabore%"), eq(pageable)))
                    .thenReturn(new PageImpl<>(List.of(prescription)));
            when(queueClaimService.activeClaimsFor(List.of(prescription)))
                    .thenReturn(java.util.Map.of(prescriptionId, claimDto(true)));

            List<com.example.hms.payload.dto.pharmacy.WorkQueuePrescriptionDTO> rows = service
                    .searchWorkQueue("  Kaboré ", pageable, com.example.hms.enums.QueueClaimFilter.ALL).getContent();

            assertThat(rows).hasSize(1);
            assertThat(rows.get(0).getClaim().isMine()).isTrue();
            verify(prescriptionRepository, never()).findWorkQueue(any(), any(), any());
        }

        @Test
        @DisplayName("QA D2319: the search keeps the MINE filter, and a blank term is the queue itself")
        void searchKeepsTheClaimFilter() {
            Pageable pageable = PageRequest.of(0, 20);
            java.time.LocalDateTime activeAfter = java.time.LocalDateTime.now(FIXED_CLOCK).minusMinutes(15);
            when(queueClaimService.isEnabled()).thenReturn(true);
            when(queueClaimService.activeAfter()).thenReturn(activeAfter);
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(prescriptionRepository.searchWorkQueueClaimedBy(eq(hospitalId), any(), eq("%chw-000123%"), eq(userId),
                    eq(activeAfter), eq(pageable))).thenReturn(new PageImpl<>(List.of(prescription)));
            when(prescriptionRepository.findWorkQueueClaimedBy(eq(hospitalId), any(), eq(userId), eq(activeAfter),
                    eq(pageable))).thenReturn(new PageImpl<>(List.of()));

            assertThat(service.searchWorkQueue("CHW-000123", pageable, com.example.hms.enums.QueueClaimFilter.MINE)
                    .getContent()).hasSize(1);
            assertThat(service.searchWorkQueue("   ", pageable, com.example.hms.enums.QueueClaimFilter.MINE)
                    .getContent()).isEmpty();
            verify(prescriptionRepository).findWorkQueueClaimedBy(eq(hospitalId), any(), eq(userId), eq(activeAfter),
                    eq(pageable));
        }

        @Test
        @DisplayName("AC-13: MINE pages the caller's active claims, with the clock's activeAfter")
        void mineUsesItsOwnQuery() {
            Pageable pageable = PageRequest.of(0, 20);
            java.time.LocalDateTime activeAfter = java.time.LocalDateTime.now(FIXED_CLOCK).minusMinutes(15);
            when(queueClaimService.isEnabled()).thenReturn(true);
            when(queueClaimService.activeAfter()).thenReturn(activeAfter);
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(prescriptionRepository.findWorkQueueClaimedBy(eq(hospitalId), any(), eq(userId), eq(activeAfter),
                    eq(pageable))).thenReturn(new PageImpl<>(List.of(prescription)));

            assertThat(service.getWorkQueue(pageable, com.example.hms.enums.QueueClaimFilter.MINE).getContent())
                    .hasSize(1);
            verify(prescriptionRepository, never()).findWorkQueue(any(), any(), any());
        }

        @Test
        @DisplayName("AC-13: UNCLAIMED has its own query")
        void unclaimedUsesItsOwnQuery() {
            Pageable pageable = PageRequest.of(0, 20);
            java.time.LocalDateTime activeAfter = java.time.LocalDateTime.now(FIXED_CLOCK).minusMinutes(15);
            when(queueClaimService.isEnabled()).thenReturn(true);
            when(queueClaimService.activeAfter()).thenReturn(activeAfter);
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findWorkQueueUnclaimed(eq(hospitalId), any(), eq(activeAfter), eq(pageable)))
                    .thenReturn(new PageImpl<>(List.of(prescription)));

            assertThat(service.getWorkQueue(pageable, com.example.hms.enums.QueueClaimFilter.UNCLAIMED).getContent())
                    .hasSize(1);
            verify(prescriptionRepository, never()).findWorkQueue(any(), any(), any());
        }

        @Test
        @DisplayName("AC-16: with claims off, claim=MINE is ignored and the list is ALL")
        void flagOffIgnoresTheFilter() {
            Pageable pageable = PageRequest.of(0, 20);
            when(queueClaimService.isEnabled()).thenReturn(false);
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findWorkQueue(eq(hospitalId), any(), eq(pageable)))
                    .thenReturn(new PageImpl<>(List.of(prescription)));

            assertThat(service.getWorkQueue(pageable, com.example.hms.enums.QueueClaimFilter.MINE).getContent())
                    .hasSize(1);
            verify(prescriptionRepository, never()).findWorkQueueClaimedBy(any(), any(), any(), any(), any());
        }
    }

    @Nested
    @DisplayName("QA D1141: the unit of a fill")
    class FillUnit {

        @Test
        @DisplayName("the unit typed wins, a blank one is the order's unit, neither is refused")
        void unitResolution() {
            Prescription withUnit = new Prescription();
            withUnit.setQuantityUnit(" comprimé ");
            assertThat(DispenseServiceImpl.requireUnit(" ml ", withUnit)).isEqualTo("ml");
            assertThat(DispenseServiceImpl.requireUnit("  ", withUnit)).isEqualTo("comprimé");
            assertThat(DispenseServiceImpl.requireUnit(null, withUnit)).isEqualTo("comprimé");

            Prescription withoutUnit = new Prescription();
            assertThatThrownBy(() -> DispenseServiceImpl.requireUnit(" ", withoutUnit))
                .isInstanceOf(BusinessException.class)
                .extracting("messageKey").isEqualTo("dispense.unit.required");
        }

        @Test
        @DisplayName("a fill with no unit, of an order with none, is refused before anything is written")
        void aFillWithoutAUnitIsRefused() {
            DispenseRequestDTO dto = buildRequest();
            dto.setUnit(null);
            prescription.setQuantityUnit(null);
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any()))
                .thenReturn(Optional.of(prescription));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);

            assertThatThrownBy(() -> service.createDispense(dto))
                .isInstanceOf(BusinessException.class)
                .extracting("messageKey").isEqualTo("dispense.unit.required");
            verify(dispenseRepository, never()).save(any(Dispense.class));
        }

        @Test
        @DisplayName("a fill with no unit takes the order's unit")
        void aBlankUnitTakesTheOrdersUnit() {
            DispenseRequestDTO dto = buildRequest();
            dto.setUnit("");
            prescription.setQuantityUnit("gélule");
            Dispense entity = buildDispense(DispenseStatus.COMPLETED);
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any()))
                .thenReturn(Optional.of(prescription));
            when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(dispenseMapper.toEntity(eq(dto), any())).thenReturn(entity);
            when(dispenseRepository.save(any(Dispense.class))).thenReturn(entity);
            when(dispenseRepository.sumQuantityDispensedForPrescription(prescriptionId, DispenseRepository.NOT_A_FILL))
                .thenReturn(BigDecimal.TEN);
            when(prescriptionRepository.save(any(Prescription.class))).thenReturn(prescription);
            when(dispenseMapper.toResponseDTO(entity)).thenReturn(DispenseResponseDTO.builder().build());
            when(roleValidator.getCurrentUserId()).thenReturn(userId);

            service.createDispense(dto);

            assertThat(dto.getUnit()).isEqualTo("gélule");
        }
    }

    @Nested
    @DisplayName("createDispense")
    class CreateDispense {

        @Test
        @DisplayName("should dispense fully without stock lot")
        void shouldDispenseFullyWithoutStockLot() {
            DispenseRequestDTO dto = buildRequest();
            Dispense entity = buildDispense(DispenseStatus.COMPLETED);
            DispenseResponseDTO responseDTO = DispenseResponseDTO.builder()
                    .id(dispenseId).medicationName("Amoxicillin").status("COMPLETED").build();

            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(dispenseMapper.toEntity(eq(dto), any())).thenReturn(entity);
            when(dispenseRepository.save(any(Dispense.class))).thenReturn(entity);
            when(dispenseRepository.sumQuantityDispensedForPrescription(prescriptionId, DispenseRepository.NOT_A_FILL))
                    .thenReturn(BigDecimal.TEN);
            when(prescriptionRepository.save(any(Prescription.class))).thenReturn(prescription);
            when(dispenseMapper.toResponseDTO(entity)).thenReturn(responseDTO);
            when(roleValidator.getCurrentUserId()).thenReturn(userId);

            DispenseResponseDTO result = service.createDispense(dto);

            assertThat(result.getMedicationName()).isEqualTo("Amoxicillin");
            verify(dispenseRepository).save(any(Dispense.class));
            verify(prescriptionRepository).save(any(Prescription.class));
            verify(stockLotRepository, never()).save(any());
        }

        /** Review of #1239: a one-step fill of 10 capsules priced 100 F CFA each (charge 1 000), nothing paid yet. */
        private Dispense stubThePricedOneStepFill(DispenseRequestDTO dto) {
            Dispense entity = buildDispense(DispenseStatus.COMPLETED);
            entity.setMedicationCatalogItem(catalogItem);
            inventoryItem.setUnitPrice(new BigDecimal("100"));
            inventoryItem.setFreeOfChargeReason(null);
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(dispenseMapper.toEntity(eq(dto), any())).thenReturn(entity);
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(inventoryItemRepository.findByPharmacyIdAndMedicationCatalogItemId(pharmacyId, catalogItem.getId()))
                    .thenReturn(Optional.of(inventoryItem));
            return entity;
        }

        @Test
        @DisplayName("review of #1239: a priced one-step fill with no « à facturer » reason is refused with the amount due; nothing is saved")
        void aPricedOneStepFillNeedsAReason() {
            DispenseRequestDTO dto = buildRequest();
            stubThePricedOneStepFill(dto);

            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                    .satisfies(e -> {
                        com.example.hms.exception.FieldBusinessException refused =
                                (com.example.hms.exception.FieldBusinessException) e;
                        assertThat(refused.getField()).isEqualTo("billingDeferralId");
                        assertThat(refused.getMessageKey()).isEqualTo("pharmacy.handOver.unpaid");
                    });
            verify(dispenseRepository, never()).save(any());
        }

        /** Policy rule 6 (V345): the real deferral gate over a mocked store, wired into the service under test. */
        private com.example.hms.repository.pharmacy.DispenseBillingDeferralRepository wireTheDeferralGate() {
            com.example.hms.repository.pharmacy.DispenseBillingDeferralRepository deferrals =
                    mock(com.example.hms.repository.pharmacy.DispenseBillingDeferralRepository.class);
            org.mockito.Mockito.lenient().when(deferrals.save(any(com.example.hms.model.pharmacy.DispenseBillingDeferral.class))).thenAnswer(saved -> {
                com.example.hms.model.pharmacy.DispenseBillingDeferral row = saved.getArgument(0);
                row.setId(UUID.randomUUID());
                return row;
            });
            service.setBillingDeferrals(new DispenseBillingDeferralService(deferrals, prescriptionRepository,
                    mock(com.example.hms.repository.AdmissionRepository.class), userRepository, roleValidator, support,
                    mock(DispenseBillingDeferralFollowUp.class), auditEventLogService, FIXED_CLOCK));
            return deferrals;
        }

        @Test
        @DisplayName("policy rule 6: an urgency override on a one-step fill is refused from a role that may not make one")
        void aOneStepUrgencyOverrideNeedsTheRole() {
            DispenseRequestDTO dto = buildRequest();
            dto.setBillingUrgencyReason("plus tard");
            stubThePricedOneStepFill(dto);
            com.example.hms.repository.pharmacy.DispenseBillingDeferralRepository deferrals = wireTheDeferralGate();
            when(roleValidator.canOverrideDispenseBillingForUrgency(userId, hospitalId)).thenReturn(false);

            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                    .extracting("messageKey").isEqualTo("pharmacy.handOver.urgencyRoleRequired");
            verify(dispenseRepository, never()).save(any());
            verify(deferrals, never()).save(any());
        }

        @Test
        @DisplayName("policy rule 6: a priced one-step fill on an urgency override is saved with the reason, author, time and its deferral, and audited")
        void aPricedOneStepFillLeavesOnAnUrgencyOverride() {
            DispenseRequestDTO dto = buildRequest();
            dto.setBillingUrgencyReason("  Crise, caisse fermée ");
            Dispense entity = stubThePricedOneStepFill(dto);
            wireTheDeferralGate();
            when(roleValidator.canOverrideDispenseBillingForUrgency(userId, hospitalId)).thenReturn(true);
            when(dispenseRepository.save(any(Dispense.class))).thenReturn(entity);
            when(dispenseRepository.sumQuantityDispensedForPrescription(prescriptionId, DispenseRepository.NOT_A_FILL))
                    .thenReturn(BigDecimal.TEN);
            when(prescriptionRepository.save(any(Prescription.class))).thenReturn(prescription);

            service.createDispense(dto);

            assertThat(entity.getBillingDeferredReason()).isEqualTo("Crise, caisse fermée");
            assertThat(entity.getBillingDeferralId()).isNotNull();
            assertThat(entity.getBillingDeferredBy()).isEqualTo(userId);
            assertThat(entity.getBillingDeferredAt()).isNotNull().isEqualTo(entity.getDispensedAt());
            verify(support).logAudit(eq(AuditEventType.DISPENSE_BILLING_URGENCY_OVERRIDE), any(),
                    eq(dispenseId.toString()), any(), any());
        }

        @Test
        @DisplayName("review of #1380 (F2): a dispensary that only priced the item (no lot of it) fills it without a lot, "
                + "although it holds an active item")
        void aPriceOnlyItemFillsWithoutALot() {
            DispenseRequestDTO dto = buildRequest();
            dto.setBillingUrgencyReason("Crise, caisse fermée");
            Dispense entity = stubThePricedOneStepFill(dto);
            wireTheDeferralGate();
            when(roleValidator.canOverrideDispenseBillingForUrgency(userId, hospitalId)).thenReturn(true);
            // The old rule: any active item at the pharmacy switched the lot rule on for every fill there.
            lenient().when(inventoryItemRepository.existsByPharmacyIdAndActiveTrue(pharmacyId)).thenReturn(true);
            when(stockLotRepository.existsByInventoryItemId(inventoryItem.getId())).thenReturn(false);
            when(dispenseRepository.save(any(Dispense.class))).thenReturn(entity);
            when(dispenseRepository.sumQuantityDispensedForPrescription(prescriptionId, DispenseRepository.NOT_A_FILL))
                    .thenReturn(BigDecimal.TEN);
            when(prescriptionRepository.save(any(Prescription.class))).thenReturn(prescription);

            service.createDispense(dto);

            verify(dispenseRepository).save(any(Dispense.class));
        }

        /** Review of #1380 (F3): the order's item at this pharmacy has no price and no free-of-charge reason. */
        private Dispense stubTheUnpricedOneStepFill(DispenseRequestDTO dto) {
            Dispense entity = stubThePricedOneStepFill(dto);
            inventoryItem.setUnitPrice(null);
            inventoryItem.setFreeOfChargeReason(null);
            return entity;
        }

        @Test
        @DisplayName("review of #1380 (F3): an unpriced one-step fill on a logged urgency override leaves NOT_PRICED, "
                + "is audited and raises a pricing task")
        void anUnpricedOneStepFillLeavesOnAnUrgencyOverride() {
            DispenseRequestDTO dto = buildRequest();
            dto.setBillingUrgencyReason("Crise d'asthme, nuit");
            Dispense entity = stubTheUnpricedOneStepFill(dto);
            com.example.hms.repository.pharmacy.DispenseBillingDeferralRepository deferrals = wireTheDeferralGate();
            UnpricedFillRelease pricingTask = mock(UnpricedFillRelease.class);
            service.setUnpricedFillRelease(pricingTask);
            when(roleValidator.canOverrideDispenseBillingForUrgency(userId, hospitalId)).thenReturn(true);
            when(dispenseRepository.save(any(Dispense.class))).thenReturn(entity);
            when(dispenseRepository.sumQuantityDispensedForPrescription(prescriptionId, DispenseRepository.NOT_A_FILL))
                    .thenReturn(BigDecimal.TEN);
            when(prescriptionRepository.save(any(Prescription.class))).thenReturn(prescription);

            service.createDispense(dto);

            org.mockito.ArgumentCaptor<com.example.hms.model.pharmacy.DispenseBillingDeferral> row =
                    org.mockito.ArgumentCaptor.forClass(com.example.hms.model.pharmacy.DispenseBillingDeferral.class);
            verify(deferrals).save(row.capture());
            assertThat(row.getValue().getKind()).isEqualTo(com.example.hms.enums.DispenseBillingDeferralKind.URGENCY_OVERRIDE);
            assertThat(row.getValue().getAmountDue()).isEqualByComparingTo("0");
            assertThat(entity.getBillingDeferredReason()).isEqualTo("Crise d'asthme, nuit");
            verify(support).logAudit(eq(AuditEventType.DISPENSE_RELEASED_UNPRICED), org.mockito.ArgumentMatchers.anyString(),
                    eq(dispenseId.toString()), eq("DISPENSE"));
            verify(pricingTask).priceNeeded(eq(pharmacy), eq(catalogItem), any(), eq(userId));
        }

        @Test
        @DisplayName("review of #1380 (F3): an ordinary outpatient unpriced one-step fill stays refused; nothing is logged")
        void anOrdinaryUnpricedOneStepFillStaysRefused() {
            DispenseRequestDTO dto = buildRequest();
            inventoryItem.setUnitPrice(null);
            inventoryItem.setFreeOfChargeReason(null);
            // Lenient: the refusal comes before the fill is mapped or the actors are read.
            lenient().when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            lenient().when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            lenient().when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            lenient().when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            lenient().when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            lenient().when(roleValidator.getCurrentUserId()).thenReturn(userId);
            com.example.hms.repository.pharmacy.DispenseBillingDeferralRepository deferrals = wireTheDeferralGate();
            UnpricedFillRelease pricingTask = mock(UnpricedFillRelease.class);
            service.setUnpricedFillRelease(pricingTask);

            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                    .extracting("messageKey").isEqualTo(FillPriceGate.NO_PRICE_KEY);
            verify(dispenseRepository, never()).save(any());
            verify(deferrals, never()).save(any());
            org.mockito.Mockito.verifyNoInteractions(pricingTask);
        }

        @org.junit.jupiter.params.ParameterizedTest
        @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
        @DisplayName("review of #1380 (F5): an unlinked order filled with no lot and no product, on an urgency reason "
                + "or an open stay, is refused: the pharmacist names the product; nothing moves or is logged")
        void anUnlinkedOrderIsNeverReleasedUnpriced(boolean onOpenStay) {
            DispenseRequestDTO dto = buildRequest();
            dto.setMedicationCatalogItemId(null);
            prescription.setMedicationCatalogItemId(null);
            if (!onOpenStay) {
                dto.setBillingUrgencyReason("Crise d'asthme, nuit");
            }
            lenient().when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            lenient().when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            lenient().when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            lenient().when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            lenient().when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            lenient().when(roleValidator.getCurrentUserId()).thenReturn(userId);
            lenient().when(roleValidator.canOverrideDispenseBillingForUrgency(userId, hospitalId)).thenReturn(true);
            // The dispensary keeps lots of the drug (D138); the order names no catalogue item to find them by.
            lenient().when(inventoryItemRepository.existsByPharmacyIdAndActiveTrue(pharmacyId)).thenReturn(true);
            lenient().when(stockLotRepository.existsByInventoryItemId(any())).thenReturn(true);
            DispenseBillingDeferralService gate = mock(DispenseBillingDeferralService.class);
            lenient().when(gate.chargedToOpenStay(any(), any())).thenReturn(onOpenStay);
            service.setBillingDeferrals(gate);
            UnpricedFillRelease pricingTask = mock(UnpricedFillRelease.class);
            service.setUnpricedFillRelease(pricingTask);

            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                    .extracting("field", "messageKey")
                    .containsExactly("medicationCatalogItemId", "dispense.productRequired");
            verify(dispenseRepository, never()).save(any());
            verify(gate, never()).admit(any(), any(), any(), any(), any(), any(), any());
            org.mockito.Mockito.verifyNoInteractions(pricingTask);
        }

        /** QA D1555: the patient's allergies, read by the real re-check (no catalogue, no audit). */
        private com.example.hms.repository.PatientAllergyRepository allergiesOnRecord(
                com.example.hms.model.PatientAllergy... allergies) {
            com.example.hms.repository.PatientAllergyRepository repo =
                    mock(com.example.hms.repository.PatientAllergyRepository.class);
            lenient().when(repo.findByPatient_Id(patientId)).thenReturn(List.of(allergies));
            lenient().when(repo.findByPatient_IdIn(any())).thenReturn(List.of(allergies));
            service.setAllergyRecheck(new com.example.hms.service.allergy.CurrentAllergyRecheck(repo, null, null));
            return repo;
        }

        /** A SEVERE penicillin allergy recorded after the order was signed (QA round 43). */
        private com.example.hms.model.PatientAllergy severePenicillinAllergy() {
            com.example.hms.model.PatientAllergy allergy = new com.example.hms.model.PatientAllergy();
            allergy.setId(UUID.randomUUID());
            allergy.setActive(true);
            allergy.setPatient(patient);
            allergy.setAllergenDisplay("Pénicilline");
            allergy.setSeverity(com.example.hms.enums.AllergySeverity.SEVERE);
            return allergy;
        }

        private Dispense stubTheFill(DispenseRequestDTO dto) {
            Dispense entity = buildDispense(DispenseStatus.COMPLETED);
            lenient().when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            lenient().when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            lenient().when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            lenient().when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            lenient().when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            lenient().when(dispenseMapper.toEntity(eq(dto), any())).thenReturn(entity);
            lenient().when(dispenseRepository.save(any(Dispense.class))).thenReturn(entity);
            lenient().when(dispenseRepository.sumQuantityDispensedForPrescription(prescriptionId, DispenseRepository.NOT_A_FILL))
                    .thenReturn(BigDecimal.TEN);
            lenient().when(prescriptionRepository.save(any(Prescription.class))).thenReturn(prescription);
            lenient().when(dispenseMapper.toResponseDTO(entity)).thenReturn(DispenseResponseDTO.builder().id(dispenseId).build());
            lenient().when(roleValidator.getCurrentUserId()).thenReturn(userId);
            return entity;
        }

        @Test
        @DisplayName("Policy 4: amoxicillin for a patient whose penicillin allergy was recorded after signing is held for the prescriber, nothing written")
        void d1555_aFillOfADrugThePatientIsAllergicToIsRefused() {
            allergiesOnRecord(severePenicillinAllergy());
            DispenseRequestDTO dto = buildRequest();
            stubTheFill(dto);

            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(com.example.hms.cdshooks.CdsCriticalBlockException.class)
                    .hasFieldOrPropertyWithValue("field", com.example.hms.service.allergy.CurrentAllergyRecheck.HOLD_FIELD)
                    .satisfies(e -> assertThat(((com.example.hms.cdshooks.CdsCriticalBlockException) e).getCards())
                            .singleElement()
                            .satisfies(c -> assertThat(c.exceptionKey()).startsWith(
                                    com.example.hms.service.allergy.CurrentAllergyRecheck.KEY_PREFIX)));
            verify(dispenseRepository, never()).save(any(Dispense.class));
        }

        @Test
        @DisplayName("Policy 4: the same fill under the prescriber's CONTINUE review is recorded with the review line and audited")
        void policy4_aFillUnderThePrescribersReviewIsRecorded() {
            var allergies = allergiesOnRecord(severePenicillinAllergy());
            var audit = mock(com.example.hms.service.AuditEventLogService.class);
            var check = new com.example.hms.service.allergy.CurrentAllergyRecheck(allergies, null, audit);
            service.setAllergyRecheck(check);
            DispenseRequestDTO dto = buildRequest();
            Dispense entity = stubTheFill(dto);
            com.example.hms.model.User reviewer = new com.example.hms.model.User();
            reviewer.setId(UUID.randomUUID());
            prescription.setAllergyReviewDecision(com.example.hms.enums.AllergyReviewDecision.CONTINUE);
            prescription.setAllergyReviewToken(check.currentConflict(prescription).orElseThrow().reviewToken());
            prescription.setAllergyReviewedBy(reviewer);
            prescription.setAllergyReviewedAt(java.time.LocalDateTime.now());

            service.createDispense(dto);

            var event = ArgumentCaptor.forClass(com.example.hms.payload.dto.AuditEventRequestDTO.class);
            verify(audit).logEvent(event.capture());
            assertThat(event.getValue().getEntityType()).isEqualTo("DISPENSE");
            assertThat(event.getValue().getResourceId()).isEqualTo(entity.getId().toString());
            assertThat(event.getValue().getDetails().toString()).contains(reviewer.getId().toString());
            verify(dispenseRepository).save(any(Dispense.class));
            assertThat(entity.getNotes()).contains("Pénicilline");
        }

        @Test
        @DisplayName("Policy 4: a fill the prescriber STOPPED is refused, nothing written")
        void policy4_aStoppedOrderIsNeverFilled() {
            var allergies = allergiesOnRecord(severePenicillinAllergy());
            var check = new com.example.hms.service.allergy.CurrentAllergyRecheck(allergies, null, null);
            service.setAllergyRecheck(check);
            DispenseRequestDTO dto = buildRequest();
            stubTheFill(dto);
            prescription.setAllergyReviewDecision(com.example.hms.enums.AllergyReviewDecision.STOP);
            prescription.setAllergyReviewToken(check.currentConflict(prescription).orElseThrow().reviewToken());

            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(com.example.hms.cdshooks.CdsCriticalBlockException.class)
                    .hasFieldOrPropertyWithValue("field", com.example.hms.service.allergy.CurrentAllergyRecheck.HOLD_FIELD);
            verify(dispenseRepository, never()).save(any(Dispense.class));
        }

        @Test
        @DisplayName("QA D1555: the work-queue row carries the allergy card and ALLERGY as its reason for attention")
        void d1555_theQueueRowSaysTheAllergy() {
            allergiesOnRecord(severePenicillinAllergy());
            Pageable pageable = PageRequest.of(0, 20);
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findWorkQueue(eq(hospitalId), any(), eq(pageable)))
                    .thenReturn(new PageImpl<>(List.of(prescription)));

            com.example.hms.payload.dto.pharmacy.WorkQueuePrescriptionDTO row =
                    service.getWorkQueue(pageable, com.example.hms.enums.QueueClaimFilter.ALL).getContent().get(0);

            assertThat(row.isNeedsAttention()).isTrue();
            assertThat(row.getAttentionReason()).isEqualTo("ALLERGY");
            assertThat(row.getAllergyAlerts()).isNotEmpty();
            assertThat(row.getAllergyAlerts().get(0).summary()).contains("Pénicilline");
        }

        @Test
        @DisplayName("QA D757: a SIGNED ward order of a discharged stay is refused at the counter; a take-home one is not")
        void aWardOrderOfAnEndedStayIsNotDispensed() {
            // The QA scenario: IV ceftriaxone, signed on the stay, still SIGNED
            // after discharge (a row from before the discharge ended orders).
            com.example.hms.model.Encounter stayEncounter = new com.example.hms.model.Encounter();
            stayEncounter.setAdmissionId(UUID.randomUUID());
            stayEncounter.setStatus(com.example.hms.enums.EncounterStatus.COMPLETED);
            prescription.setEncounter(stayEncounter);
            DispenseRequestDTO dto = buildRequest();
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);

            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(BusinessException.class)
                    .hasMessage(com.example.hms.utility.MessageUtil.resolveOrRaw("pharmacy.prescription.stayEnded"));
            verify(dispenseRepository, never()).save(any(Dispense.class));

            // Path re-verified: the same order marked take-home passes this gate.
            prescription.setTakeHome(true);
            assertThat(com.example.hms.service.InpatientOrderEnd.endedWithItsStay(prescription)).isFalse();
        }

        @Test
        @DisplayName("QA D138: a medication the pharmacy keeps in lots refuses a fill that names none, and nothing moves")
        void aFillWithNoLotIsRefusedWhereThePharmacyKeepsLots() {
            DispenseRequestDTO dto = buildRequest();
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            // Review of #1380 (F2): the rule is the item's: this item has lots at this pharmacy.
            when(stockLotRepository.existsByInventoryItemId(inventoryItem.getId())).thenReturn(true);

            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(BusinessException.class)
                    .matches(e -> e.getMessage().contains("dispense.lot.required") || e.getMessage().contains("in lots"));
            verify(dispenseRepository, never()).save(any(Dispense.class));
            verify(stockLotRepository, never()).decrementRemaining(any(), any(), any());
        }

        @Test
        @DisplayName("QA D512: an ordinary prescription nobody verified is not filled (POST /pharmacy/dispense, no verifiedBy)")
        void d512_anUnverifiedOrdinaryPrescriptionIsRefused() {
            prescription.setPharmacistVerifiedAt(null);
            DispenseRequestDTO dto = buildRequest();
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));

            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(BusinessException.class)
                    .matches(e -> e.getMessage().contains("dispense.verification.required") || e.getMessage().contains("verified by a pharmacist"));
            verify(dispenseRepository, never()).save(any(Dispense.class));
            assertThat(prescription.getPharmacistVerifiedAt()).isNull();
        }

        @Test
        @DisplayName("QA D512: the dispensing pharmacist's attestation is recorded as the verification")
        void d512_theAttestedVerificationIsStampedWithTheFill() {
            prescription.setPharmacistVerifiedAt(null);
            DispenseRequestDTO dto = buildRequest();
            dto.setVerifiedBy(userId);
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(roleValidator.hasAnyAuthority("PHARMACIST", "PHARMACY_VERIFIER", "SUPER_ADMIN")).thenReturn(true);

            try {
                service.createDispense(dto);
            } catch (RuntimeException downstream) {
                // Later stages (stock, mapping) are not stubbed here; the
                // verification is stamped before any of them runs.
            }

            assertThat(prescription.getPharmacistVerifiedAt()).isNotNull();
            assertThat(prescription.getPharmacistVerifiedBy()).isSameAs(user);
        }

        @Test
        @DisplayName("#922 review: a HOSPITAL_ADMIN filling cannot attest the pharmacist verification")
        void d512_aHospitalAdminCannotAttestTheVerification() {
            prescription.setPharmacistVerifiedAt(null);
            DispenseRequestDTO dto = buildRequest();
            dto.setVerifiedBy(userId);
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(roleValidator.hasAnyAuthority("PHARMACIST", "PHARMACY_VERIFIER", "SUPER_ADMIN")).thenReturn(false);

            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
            assertThat(prescription.getPharmacistVerifiedAt()).isNull();
            assertThat(prescription.getPharmacistVerifiedBy()).isNull();
            verify(dispenseRepository, never()).save(any(Dispense.class));
        }

        @Test
        @DisplayName("QA D512: the prescriber cannot attest their own prescription at the counter")
        void d512_thePrescriberCannotVerifyTheirOwn() {
            prescription.setPharmacistVerifiedAt(null);
            com.example.hms.model.Staff prescriber = new com.example.hms.model.Staff();
            prescriber.setUser(user);
            prescription.setStaff(prescriber);
            DispenseRequestDTO dto = buildRequest();
            dto.setVerifiedBy(userId);
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(roleValidator.hasAnyAuthority("PHARMACIST", "PHARMACY_VERIFIER", "SUPER_ADMIN")).thenReturn(true);

            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(BusinessException.class);
            assertThat(prescription.getPharmacistVerifiedAt()).isNull();
            verify(dispenseRepository, never()).save(any(Dispense.class));
        }

        @Test
        @DisplayName("QA D706: morphine prescribed x3 - a fill of 4, then of 40, is refused")
        void aFillAbovePrescribedQuantityIsRefused() {
            prescription.setQuantity(new BigDecimal("3"));
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(dispenseRepository.sumQuantityCommittedForPrescription(prescriptionId)).thenReturn(BigDecimal.ZERO);

            for (String qty : new String[] {"4", "40"}) {
                DispenseRequestDTO dto = buildRequest();
                dto.setQuantityRequested(new BigDecimal(qty));
                dto.setQuantityDispensed(new BigDecimal(qty));
                assertThatThrownBy(() -> service.createDispense(dto))
                        .isInstanceOf(BusinessException.class)
                        .matches(e -> "pharmacy.dispense.exceedsPrescribed".equals(((BusinessException) e).getMessageKey()));
            }
            verify(dispenseRepository, never()).save(any(Dispense.class));
        }

        @Test
        @DisplayName("QA D706: the fills to date count - 2 of 3 given, a further 2 is refused")
        void cumulativeFillsAreCappedAtThePrescribedQuantity() {
            prescription.setQuantity(new BigDecimal("3"));
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(dispenseRepository.sumQuantityCommittedForPrescription(prescriptionId)).thenReturn(new BigDecimal("2"));
            DispenseRequestDTO dto = buildRequest();
            dto.setQuantityRequested(new BigDecimal("2"));
            dto.setQuantityDispensed(new BigDecimal("2"));

            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(BusinessException.class)
                    .matches(e -> "pharmacy.dispense.exceedsPrescribed".equals(((BusinessException) e).getMessageKey()));
            verify(dispenseRepository, never()).save(any(Dispense.class));
        }

        @Test
        @DisplayName("QA D706 re-test: legacy catalog morphine (tick false, no quantity), 40 with a witness, is refused")
        void aControlledPrescriptionWithNoQuantityIsRefused() {
            prescription.setQuantity(null);
            // The legacy row: the prescriber never ticked it, the catalog item is controlled.
            prescription.setControlledSubstance(false);
            when(controlledResolver.isControlled(prescription)).thenReturn(true);
            prescription.setTwoFactorVerifiedAt(java.time.LocalDateTime.of(2026, 8, 24, 9, 0));
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            DispenseRequestDTO dto = buildRequest();

            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(BusinessException.class)
                    .matches(e -> "pharmacy.dispense.quantityUnknownControlled".equals(((BusinessException) e).getMessageKey()));
            verify(dispenseRepository, never()).save(any(Dispense.class));
        }

        @ParameterizedTest
        @CsvSource({"three times a day,3 days,90", "three times a day,3 days,60", "3 fois par jour,3 jours,90",
                "TID,3 days,10"})
        @DisplayName("QA D706 retest 2: legacy paracetamol 500 mg x3/day x3 days (no quantity) caps at 9")
        void aLegacyNonControlledPrescriptionIsCappedAtItsRegimen(String frequency, String duration, String qty) {
            prescription.setQuantity(null);
            prescription.setMedicationName("Paracétamol 500 mg");
            prescription.setDosage("500 mg");
            prescription.setFrequency(frequency);
            prescription.setDuration(duration);
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(dispenseRepository.sumQuantityCommittedForPrescription(prescriptionId)).thenReturn(BigDecimal.ZERO);
            DispenseRequestDTO dto = buildRequest();
            dto.setQuantityRequested(new BigDecimal(qty));
            dto.setQuantityDispensed(new BigDecimal(qty));

            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(BusinessException.class)
                    .matches(e -> "pharmacy.dispense.exceedsPrescribed".equals(((BusinessException) e).getMessageKey()));
            verify(dispenseRepository, never()).save(any(Dispense.class));
        }

        @Test
        @DisplayName("QA D706 retest 2: a legacy fill of 5 after 5 already given (of 9) is refused")
        void aLegacyRegimenCountsTheFillsToDate() {
            prescription.setQuantity(null);
            prescription.setMedicationName("Paracétamol 500 mg");
            prescription.setDosage("500 mg");
            prescription.setFrequency("three times a day");
            prescription.setDuration("3 days");
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(dispenseRepository.sumQuantityCommittedForPrescription(prescriptionId)).thenReturn(new BigDecimal("5"));
            DispenseRequestDTO dto = buildRequest();
            dto.setQuantityRequested(new BigDecimal("5"));
            dto.setQuantityDispensed(new BigDecimal("5"));

            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(BusinessException.class)
                    .matches(e -> "pharmacy.dispense.exceedsPrescribed".equals(((BusinessException) e).getMessageKey())
                            && e.getMessage().contains("4"))
                    // QA D1354 (round 30): on the quantity dispensed, so the form marks it.
                    .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                    .hasFieldOrPropertyWithValue("field", "quantityDispensed");
        }

        @Test
        @DisplayName("QA D706 retest 2: a legacy prescription whose regimen cannot be read is refused until a quantity is recorded")
        void aLegacyPrescriptionWithAnUnreadableRegimenIsRefused() {
            prescription.setQuantity(null);
            prescription.setDosage("500 mg");
            prescription.setFrequency("as needed");
            prescription.setDuration("3 days");
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            DispenseRequestDTO dto = buildRequest();

            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(BusinessException.class)
                    .matches(e -> "pharmacy.dispense.quantityUnknown".equals(((BusinessException) e).getMessageKey()));
            verify(dispenseRepository, never()).save(any(Dispense.class));
        }

        @Test
        @DisplayName("QA D156: a controlled prescription nobody verified is not filled")
        void anUnverifiedControlledPrescriptionIsRefusedAtTheCounter() {
            prescription.setPharmacistVerifiedAt(null);
            prescription.setControlledSubstance(true);
            prescription.setTwoFactorVerifiedAt(java.time.LocalDateTime.of(2026, 8, 24, 9, 0));
            DispenseRequestDTO dto = buildRequest();
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);

            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(BusinessException.class)
                    .matches(e -> e.getMessage().contains("dispense.verification.required") || e.getMessage().contains("verified by a pharmacist"));
            verify(dispenseRepository, never()).save(any(Dispense.class));
        }

        /**
         * QA D1028: morphine could not be dispensed from the dispensing
         * screen: the controlled gate refused the fill before the
         * pharmacist's own attest ("J'ai vérifié cette ordonnance") was
         * read, so the attest did nothing and the only way through was
         * another screen. The attest is the verification, stamped with the
         * fill, for a controlled prescription too.
         */
        @Test
        @DisplayName("QA D1028: a controlled prescription is filled on the dispensing pharmacist's attest, which is stamped")
        void d1028_theAttestVerifiesAControlledPrescriptionAtTheCounter() {
            prescription.setPharmacistVerifiedAt(null);
            prescription.setControlledSubstance(true);
            prescription.setTwoFactorVerifiedAt(java.time.LocalDateTime.of(2026, 8, 24, 9, 0));
            DispenseRequestDTO dto = buildRequest();
            dto.setVerifiedBy(userId);
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(roleValidator.hasAnyAuthority("PHARMACIST", "PHARMACY_VERIFIER", "SUPER_ADMIN")).thenReturn(true);

            try {
                service.createDispense(dto);
            } catch (BusinessException refused) {
                assertThat(refused.getMessage()).doesNotContain("dispense.verification.required");
            } catch (RuntimeException downstream) {
                // Later stages are not stubbed here; the verification runs before them.
            }

            assertThat(prescription.getPharmacistVerifiedAt()).isNotNull();
            assertThat(prescription.getPharmacistVerifiedBy()).isSameAs(user);
        }

        @Test
        @DisplayName("QA D1028: a nurse or admin cannot use the attest to pass a controlled prescription")
        void d1028_onlyAPharmacistsAttestPassesTheControlledGate() {
            prescription.setPharmacistVerifiedAt(null);
            prescription.setControlledSubstance(true);
            prescription.setTwoFactorVerifiedAt(java.time.LocalDateTime.of(2026, 8, 24, 9, 0));
            DispenseRequestDTO dto = buildRequest();
            dto.setVerifiedBy(userId);
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(roleValidator.hasAnyAuthority("PHARMACIST", "PHARMACY_VERIFIER", "SUPER_ADMIN")).thenReturn(false);

            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
            assertThat(prescription.getPharmacistVerifiedAt()).isNull();
            verify(dispenseRepository, never()).save(any(Dispense.class));
        }

        @Test
        @DisplayName("should dispense with stock lot and decrement inventory")
        void shouldDispenseWithStockLot() {
            DispenseRequestDTO dto = buildRequest();
            dto.setStockLotId(stockLotId);
            Dispense entity = buildDispense(DispenseStatus.COMPLETED);
            DispenseResponseDTO responseDTO = DispenseResponseDTO.builder()
                    .id(dispenseId).status("COMPLETED").build();

            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));
            when(dispenseMapper.toEntity(eq(dto), any())).thenReturn(entity);
            when(dispenseRepository.save(any(Dispense.class))).thenReturn(entity);
            when(dispenseRepository.sumQuantityDispensedForPrescription(prescriptionId, DispenseRepository.NOT_A_FILL))
                    .thenReturn(BigDecimal.TEN);
            when(prescriptionRepository.save(any())).thenReturn(prescription);
            when(dispenseMapper.toResponseDTO(entity)).thenReturn(responseDTO);
            when(roleValidator.getCurrentUserId()).thenReturn(userId);

            service.createDispense(dto);

            assertThat(stockLot.getRemainingQuantity()).isEqualByComparingTo(BigDecimal.valueOf(40));
            assertThat(inventoryItem.getQuantityOnHand()).isEqualByComparingTo(BigDecimal.valueOf(90));
            verify(stockLotRepository).decrementRemaining(eq(stockLotId), eq(BigDecimal.TEN), any());
            verify(inventoryItemRepository).decrementOnHand(eq(inventoryItem.getId()), eq(BigDecimal.TEN), any());
            verify(stockTransactionRepository).save(any());
        }

        @Test
        @DisplayName("QA D964: a fill that skips a shorter-dated lot with no reason is refused before any stock moves")
        void aFillSkippingTheShorterDatedLotWithoutAReasonIsRefused() {
            DispenseRequestDTO dto = buildRequest();
            dto.setStockLotId(stockLotId);
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            org.mockito.Mockito.lenient().when(roleValidator.getCurrentUserId()).thenReturn(userId);
            org.mockito.Mockito.lenient().when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));
            when(fefoLotPolicy.requireFefoOrReason(eq(stockLot), org.mockito.ArgumentMatchers.isNull()))
                    .thenThrow(new BusinessException("pharmacy.fefo.reasonRequired", "R16-PCM-COURT", "10 nov. 2026"));

            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(BusinessException.class)
                    .extracting("messageKey").isEqualTo("pharmacy.fefo.reasonRequired");
            verify(stockLotRepository, never()).decrementRemaining(any(), any(), any());
            verify(dispenseRepository, never()).save(any(Dispense.class));
        }

        /**
         * QA D1221 (round 23): a paracetamol order filled from an amoxicillin
         * lot was first told to take another (shorter-dated) amoxicillin lot.
         * The wrong-drug refusal comes first; the FEFO rule is never asked.
         */
        @Test
        @DisplayName("QA D1221: a lot of the wrong drug gets the wrong-drug refusal before any FEFO refusal")
        void aWrongDrugLotIsRefusedAsTheWrongDrugBeforeFefo() {
            DispenseRequestDTO dto = buildRequest();
            dto.setStockLotId(stockLotId);
            prescription.setMedicationName("Paracétamol 500 mg");
            prescription.setMedicationCode(null);
            prescription.setMedicationCatalogItemId(null);
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            org.mockito.Mockito.lenient().when(roleValidator.getCurrentUserId()).thenReturn(userId);
            org.mockito.Mockito.lenient().when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));
            org.mockito.Mockito.lenient().when(fefoLotPolicy.requireFefoOrReason(any(), any()))
                    .thenThrow(new BusinessException("pharmacy.fefo.reasonRequired", "LOT-A-R21-02b", "10 nov. 2026"));

            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(BusinessException.class)
                    .extracting("messageKey").isEqualTo("pharmacy.dispense.refused");
            verify(fefoLotPolicy, never()).requireFefoOrReason(any(), any());
            verify(stockLotRepository, never()).decrementRemaining(any(), any(), any());
        }

        @Test
        @DisplayName("QA D964: the reason for skipping the shorter-dated lot is kept in the fill's notes")
        void aFefoOverrideReasonIsRecordedOnTheFill() {
            DispenseRequestDTO dto = buildRequest();
            dto.setStockLotId(stockLotId);
            dto.setNotes("Patient habituel");
            dto.setFefoOverrideReason("lot court réservé au service des urgences");
            Dispense entity = buildDispense(DispenseStatus.COMPLETED);
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));
            when(fefoLotPolicy.requireFefoOrReason(stockLot, "lot court réservé au service des urgences"))
                    .thenReturn("lot court réservé au service des urgences");
            when(dispenseMapper.toEntity(eq(dto), any())).thenReturn(entity);
            when(dispenseRepository.save(any(Dispense.class))).thenReturn(entity);
            when(dispenseRepository.sumQuantityDispensedForPrescription(prescriptionId, DispenseRepository.NOT_A_FILL))
                    .thenReturn(BigDecimal.TEN);
            when(prescriptionRepository.save(any())).thenReturn(prescription);
            when(dispenseMapper.toResponseDTO(entity)).thenReturn(DispenseResponseDTO.builder().id(dispenseId).build());
            when(roleValidator.getCurrentUserId()).thenReturn(userId);

            service.createDispense(dto);

            assertThat(dto.getNotes()).isEqualTo("Patient habituel\nFEFO: lot court réservé au service des urgences");
            verify(stockLotRepository).decrementRemaining(eq(stockLotId), eq(BigDecimal.TEN), any());
        }

        @Test
        @DisplayName("QA D416: a fill from a lot with no catalog id is saved with the lot's medication, so it can be priced")
        void aFillFromALotTakesTheLotsMedication() {
            DispenseRequestDTO dto = buildRequest();
            dto.setStockLotId(stockLotId);
            dto.setMedicationCatalogItemId(null); // what the dispensing screen sends
            Dispense entity = buildDispense(DispenseStatus.COMPLETED);
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));
            when(dispenseMapper.toEntity(eq(dto), any())).thenReturn(entity);
            when(dispenseRepository.save(any(Dispense.class))).thenReturn(entity);
            when(dispenseRepository.sumQuantityDispensedForPrescription(prescriptionId, DispenseRepository.NOT_A_FILL))
                    .thenReturn(BigDecimal.TEN);
            when(prescriptionRepository.save(any())).thenReturn(prescription);
            when(roleValidator.getCurrentUserId()).thenReturn(userId);

            service.createDispense(dto);

            org.mockito.ArgumentCaptor<com.example.hms.mapper.pharmacy.DispenseMapper.DispenseContext> ctx =
                    org.mockito.ArgumentCaptor.forClass(com.example.hms.mapper.pharmacy.DispenseMapper.DispenseContext.class);
            verify(dispenseMapper).toEntity(eq(dto), ctx.capture());
            assertThat(ctx.getValue().medicationCatalogItem()).isSameAs(catalogItem);
        }

        @Test
        @DisplayName("QA D416: a body naming another medication than the lot's is refused, nothing moves")
        void aCatalogIdThatIsNotTheLotsIsRefused() {
            MedicationCatalogItem other = new MedicationCatalogItem();
            other.setId(UUID.randomUUID());
            DispenseRequestDTO dto = buildRequest();
            dto.setStockLotId(stockLotId);
            dto.setMedicationCatalogItemId(other.getId());
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));
            when(medicationCatalogItemRepository.findById(other.getId())).thenReturn(Optional.of(other));
            when(roleValidator.getCurrentUserId()).thenReturn(userId);

            assertThatThrownBy(() -> service.createDispense(dto)).isInstanceOf(BusinessException.class);
            verify(dispenseRepository, never()).save(any(Dispense.class));
            verify(stockLotRepository, never()).decrementRemaining(any(), any(), any());
        }

        @Test
        @DisplayName("G5: a prescription awaiting clarification is not dispensable")
        void shouldRejectPendingClarification() {
            prescription.setStatus(PrescriptionStatus.PENDING_CLARIFICATION);
            DispenseRequestDTO dto = buildRequest();

            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));

            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("not in a dispensable state");
            verify(dispenseRepository, never()).save(any());
        }

        @Test
        @DisplayName("G3: a back-ordered prescription is dispensable once stock lands, and the back order closes")
        void shouldDispensePendingStockAndCloseTheBackOrder() {
            prescription.setStatus(PrescriptionStatus.PENDING_STOCK);
            com.example.hms.model.pharmacy.PrescriptionRoutingDecision backOrder =
                    com.example.hms.model.pharmacy.PrescriptionRoutingDecision.builder()
                            .prescription(prescription)
                            .routingType(com.example.hms.enums.RoutingType.BACKORDER)
                            .status(com.example.hms.enums.RoutingDecisionStatus.PENDING)
                            .build();
            backOrder.setId(UUID.randomUUID());
            DispenseRequestDTO dto = buildRequest();
            Dispense entity = buildDispense(DispenseStatus.COMPLETED);

            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(dispenseMapper.toEntity(eq(dto), any())).thenReturn(entity);
            when(dispenseRepository.save(any(Dispense.class))).thenReturn(entity);
            when(dispenseRepository.sumQuantityDispensedForPrescription(prescriptionId, DispenseRepository.NOT_A_FILL))
                    .thenReturn(BigDecimal.TEN);
            when(prescriptionRepository.save(any())).thenReturn(prescription);
            when(dispenseMapper.toResponseDTO(entity)).thenReturn(DispenseResponseDTO.builder().id(dispenseId).build());
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(routingDecisionRepository.findByPrescriptionIdOrderByDecidedAtDesc(prescriptionId))
                    .thenReturn(List.of(backOrder));

            service.createDispense(dto);

            assertThat(prescription.getStatus()).isEqualTo(PrescriptionStatus.DISPENSED);
            assertThat(backOrder.getStatus()).isEqualTo(com.example.hms.enums.RoutingDecisionStatus.COMPLETED);
            verify(routingDecisionRepository).save(backOrder);
        }

        @Test
        @DisplayName("a back order filled over two dispenses closes when the second fill reaches DISPENSED")
        void secondFillClosesTheBackOrder() {
            prescription.setStatus(PrescriptionStatus.PARTIALLY_FILLED);
            com.example.hms.model.pharmacy.PrescriptionRoutingDecision backOrder =
                    com.example.hms.model.pharmacy.PrescriptionRoutingDecision.builder()
                            .prescription(prescription)
                            .routingType(com.example.hms.enums.RoutingType.BACKORDER)
                            .status(com.example.hms.enums.RoutingDecisionStatus.PENDING)
                            .build();
            backOrder.setId(UUID.randomUUID());
            DispenseRequestDTO dto = buildRequest();
            dto.setQuantityDispensed(BigDecimal.valueOf(6));
            Dispense entity = buildDispense(DispenseStatus.COMPLETED);

            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(dispenseMapper.toEntity(eq(dto), any())).thenReturn(entity);
            when(dispenseRepository.save(any(Dispense.class))).thenReturn(entity);
            when(dispenseRepository.sumQuantityDispensedForPrescription(prescriptionId, DispenseRepository.NOT_A_FILL))
                    .thenReturn(BigDecimal.TEN);
            when(prescriptionRepository.save(any())).thenReturn(prescription);
            when(dispenseMapper.toResponseDTO(entity)).thenReturn(DispenseResponseDTO.builder().id(dispenseId).build());
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(routingDecisionRepository.findByPrescriptionIdOrderByDecidedAtDesc(prescriptionId))
                    .thenReturn(List.of(backOrder));

            service.createDispense(dto);

            assertThat(prescription.getStatus()).isEqualTo(PrescriptionStatus.DISPENSED);
            assertThat(backOrder.getStatus()).isEqualTo(com.example.hms.enums.RoutingDecisionStatus.COMPLETED);
        }

        @Test
        @DisplayName("a PARTIAL fill against a back order leaves the back order pending — the remainder is still unavailable")
        void partialFillKeepsTheBackOrderPending() {
            prescription.setStatus(PrescriptionStatus.PENDING_STOCK);
            DispenseRequestDTO dto = buildRequest();
            dto.setQuantityDispensed(BigDecimal.valueOf(4));
            Dispense entity = buildDispense(DispenseStatus.PARTIAL);

            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(dispenseMapper.toEntity(eq(dto), any())).thenReturn(entity);
            when(dispenseRepository.save(any(Dispense.class))).thenReturn(entity);
            when(dispenseRepository.sumQuantityDispensedForPrescription(prescriptionId, DispenseRepository.NOT_A_FILL))
                    .thenReturn(BigDecimal.valueOf(4));
            when(prescriptionRepository.save(any())).thenReturn(prescription);
            when(dispenseMapper.toResponseDTO(entity)).thenReturn(DispenseResponseDTO.builder().id(dispenseId).build());
            when(roleValidator.getCurrentUserId()).thenReturn(userId);

            service.createDispense(dto);

            assertThat(prescription.getStatus()).isEqualTo(PrescriptionStatus.PARTIALLY_FILLED);
            verify(routingDecisionRepository, never()).findByPrescriptionIdOrderByDecidedAtDesc(any());
            verify(routingDecisionRepository, never()).save(any());
        }

        @Test
        @DisplayName("G3: a partner-rejected prescription can be filled in-house")
        void shouldDispensePartnerRejected() {
            prescription.setStatus(PrescriptionStatus.PARTNER_REJECTED);
            DispenseRequestDTO dto = buildRequest();
            Dispense entity = buildDispense(DispenseStatus.PARTIAL);
            dto.setQuantityDispensed(BigDecimal.valueOf(4));

            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(dispenseMapper.toEntity(eq(dto), any())).thenReturn(entity);
            when(dispenseRepository.save(any(Dispense.class))).thenReturn(entity);
            when(dispenseRepository.sumQuantityDispensedForPrescription(prescriptionId, DispenseRepository.NOT_A_FILL))
                    .thenReturn(BigDecimal.valueOf(4));
            when(prescriptionRepository.save(any())).thenReturn(prescription);
            when(dispenseMapper.toResponseDTO(entity)).thenReturn(DispenseResponseDTO.builder().id(dispenseId).build());
            when(roleValidator.getCurrentUserId()).thenReturn(userId);

            service.createDispense(dto);

            assertThat(prescription.getStatus()).isEqualTo(PrescriptionStatus.PARTIALLY_FILLED);
            // G6: a partial fill is reported to the prescriber too
            verify(prescriberNotifier).notifyPrescriber(prescription, PrescriptionStatus.PARTIALLY_FILLED);
            verify(routingDecisionRepository, never()).findByPrescriptionIdOrderByDecidedAtDesc(any());
        }

        @Test
        @DisplayName("G3 round 4: an order a partner accepted is NOT fillable in-house — the no-show has to be recorded first")
        void partnerAcceptedIsNotDispensable() {
            prescription.setStatus(PrescriptionStatus.PARTNER_ACCEPTED);
            DispenseRequestDTO dto = buildRequest();

            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));

            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("not in a dispensable state");
            verify(dispenseRepository, never()).save(any());
        }

        @Test
        @DisplayName("should reject non-dispensable prescription status")
        void shouldRejectNonDispensableStatus() {
            prescription.setStatus(PrescriptionStatus.DRAFT);
            DispenseRequestDTO dto = buildRequest();

            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));

            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("not in a dispensable state");
        }

        private void stubUpToTheShelf(DispenseRequestDTO dto) {
            dto.setStockLotId(stockLotId);
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));
        }

        /**
         * QA D654, the exact replay: morphine (catalog item controlled) on a
         * prescription whose own flag reads controlledSubstance:false,
         * dispensed by PHARMACIST_A with no witness: 201 and witnessed_by
         * NULL. The catalog decides, and nothing leaves the shelf unwitnessed.
         */
        @Test
        @DisplayName("D654: a controlled substance is not dispensed without a witness, whatever the prescription flag")
        void d654_controlledDispenseNeedsAWitness() {
            catalogItem.setControlled(true);
            prescription.setControlledSubstance(false);
            DispenseRequestDTO dto = buildRequest();
            stubUpToTheShelf(dto);
            when(controlledStockWitness.resolve(null, inventoryItem, user))
                    .thenThrow(new BusinessException("stockTransaction.witness.required"));

            assertThatThrownBy(() -> service.createDispense(dto)).isInstanceOf(BusinessException.class);

            verify(stockLotRepository, never()).decrementRemaining(any(), any(), any());
            verify(stockTransactionRepository, never()).save(any());
        }

        @Test
        @DisplayName("D654: a witnessed controlled dispense records its witness on the stock movement")
        void d654_witnessedControlledDispenseIsRecorded() {
            catalogItem.setControlled(true);
            UUID witnessId = UUID.randomUUID();
            User witness = new User();
            witness.setId(witnessId);
            DispenseRequestDTO dto = buildRequest();
            dto.setWitnessedBy(witnessId);
            stubUpToTheShelf(dto);
            Dispense entity = buildDispense(DispenseStatus.COMPLETED);
            when(controlledStockWitness.resolve(witnessId, inventoryItem, user)).thenReturn(witness);
            when(dispenseMapper.toEntity(eq(dto), any())).thenReturn(entity);
            when(dispenseRepository.save(any(Dispense.class))).thenReturn(entity);
            when(dispenseRepository.sumQuantityDispensedForPrescription(prescriptionId, DispenseRepository.NOT_A_FILL))
                    .thenReturn(BigDecimal.TEN);
            when(prescriptionRepository.save(any())).thenReturn(prescription);
            when(dispenseMapper.toResponseDTO(entity)).thenReturn(DispenseResponseDTO.builder().id(dispenseId).build());

            service.createDispense(dto);

            org.mockito.ArgumentCaptor<com.example.hms.model.pharmacy.StockTransaction> tx =
                    org.mockito.ArgumentCaptor.forClass(com.example.hms.model.pharmacy.StockTransaction.class);
            verify(stockTransactionRepository).save(tx.capture());
            assertThat(tx.getValue().getWitnessedByUser()).isSameAs(witness);
        }

        @Test
        @DisplayName("should reject when stock lot has insufficient quantity")
        void shouldRejectInsufficientLotStock() {
            stockLot.setRemainingQuantity(BigDecimal.valueOf(5));
            DispenseRequestDTO dto = buildRequest();
            dto.setStockLotId(stockLotId);

            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));

            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("Insufficient lot stock");
        }

        @Test
        @DisplayName("should throw when prescription not found")
        void shouldThrowWhenPrescriptionNotFound() {
            DispenseRequestDTO dto = buildRequest();
            // Scoped caller: the lookup is the thing under test here, so the
            // hospital must be present or the null-scope guard answers first.
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(ResourceNotFoundException.class);
        }

        @Test
        @DisplayName("policy 2026-11-09: another hospital's signed prescription cannot be dispensed here (404, nothing written)")
        void aForeignPrescriptionCannotBeDispensed() {
            DispenseRequestDTO dto = buildRequest();
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            // The lock is taken inside the acting hospital: the foreign row is not found.
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(dto.getPrescriptionId(), hospitalId))
                    .thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(ResourceNotFoundException.class);
            verify(dispenseRepository, never()).save(any());
        }

        @Test
        @DisplayName("a super-admin in GLOBAL view is refused: recording a fill is a write")
        void globalViewSuperAdminCannotRecordAFill() {
            DispenseRequestDTO dto = buildRequest();

            // Reading across tenants is what global view is for; booking a
            // stock movement against one hospital's order is not. Refused
            // before this change too — as a 500 from the dereference.
            when(roleValidator.requireActiveHospitalId()).thenReturn(null);

            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(ResourceNotFoundException.class);
            verify(dispenseRepository, never()).save(any());
        }

        @Test
        @DisplayName("should set PARTIALLY_FILLED when quantity dispensed < requested")
        void shouldSetPartiallyFilled() {
            DispenseRequestDTO dto = buildRequest();
            dto.setQuantityDispensed(BigDecimal.valueOf(5));
            Dispense entity = buildDispense(DispenseStatus.PARTIAL);
            DispenseResponseDTO responseDTO = DispenseResponseDTO.builder()
                    .id(dispenseId).status("PARTIAL").build();

            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(dispenseMapper.toEntity(eq(dto), any())).thenReturn(entity);
            when(dispenseRepository.save(any(Dispense.class))).thenReturn(entity);
            when(dispenseRepository.sumQuantityDispensedForPrescription(prescriptionId, DispenseRepository.NOT_A_FILL))
                    .thenReturn(BigDecimal.valueOf(5));
            when(prescriptionRepository.save(any())).thenReturn(prescription);
            when(dispenseMapper.toResponseDTO(entity)).thenReturn(responseDTO);
            when(roleValidator.getCurrentUserId()).thenReturn(userId);

            service.createDispense(dto);

            assertThat(prescription.getStatus()).isEqualTo(PrescriptionStatus.PARTIALLY_FILLED);
        }

        @Test
        @DisplayName("D95: a complete fill of a prescription with no quantity is DISPENSED")
        void completeFillWithoutPrescribedQuantityIsDispensed() {
            prescription.setQuantity(null);
            // A legacy regimen the dispense can read: 1 tablet x 2/day x 5 days = 10.
            prescription.setDosage("1 comprimé");
            prescription.setFrequency("2 fois par jour");
            prescription.setDuration("5 jours");
            DispenseRequestDTO dto = buildRequest();
            Dispense entity = buildDispense(DispenseStatus.COMPLETED);

            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(dispenseMapper.toEntity(eq(dto), any())).thenReturn(entity);
            when(dispenseRepository.save(any(Dispense.class))).thenReturn(entity);
            when(dispenseRepository.sumQuantityDispensedForPrescription(prescriptionId, DispenseRepository.NOT_A_FILL))
                    .thenReturn(BigDecimal.valueOf(10));
            // QA D752: the derived cap decides, not the count of complete fills.
            org.mockito.Mockito.lenient().when(dispenseRepository.countCompleteFillsForPrescription(prescriptionId, DispenseRepository.NOT_A_FILL))
                    .thenReturn(1L);
            when(prescriptionRepository.save(any())).thenReturn(prescription);
            when(dispenseMapper.toResponseDTO(entity)).thenReturn(DispenseResponseDTO.builder().id(dispenseId).build());
            when(roleValidator.getCurrentUserId()).thenReturn(userId);

            service.createDispense(dto);

            assertThat(prescription.getStatus()).isEqualTo(PrescriptionStatus.DISPENSED);
        }

        @Test
        @DisplayName("D95 + QA D752: a short fill below the derived cap stays PARTIALLY_FILLED even when the fill itself is complete")
        void shortFillWithoutPrescribedQuantityStaysPartial() {
            prescription.setQuantity(null);
            // A legacy regimen the dispense can read: 1 tablet x 2/day x 5 days = 10.
            prescription.setDosage("1 comprimé");
            prescription.setFrequency("2 fois par jour");
            prescription.setDuration("5 jours");
            DispenseRequestDTO dto = buildRequest();
            dto.setQuantityDispensed(BigDecimal.valueOf(5));
            Dispense entity = buildDispense(DispenseStatus.PARTIAL);

            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(dispenseMapper.toEntity(eq(dto), any())).thenReturn(entity);
            when(dispenseRepository.save(any(Dispense.class))).thenReturn(entity);
            when(dispenseRepository.sumQuantityDispensedForPrescription(prescriptionId, DispenseRepository.NOT_A_FILL))
                    .thenReturn(BigDecimal.valueOf(5));
            // QA D752: the derived cap decides, not the count of complete fills.
            org.mockito.Mockito.lenient().when(dispenseRepository.countCompleteFillsForPrescription(prescriptionId, DispenseRepository.NOT_A_FILL))
                    .thenReturn(1L);
            when(prescriptionRepository.save(any())).thenReturn(prescription);
            when(dispenseMapper.toResponseDTO(entity)).thenReturn(DispenseResponseDTO.builder().id(dispenseId).build());
            when(roleValidator.getCurrentUserId()).thenReturn(userId);

            service.createDispense(dto);

            assertThat(prescription.getStatus()).isEqualTo(PrescriptionStatus.PARTIALLY_FILLED);
        }

        @Test
        @DisplayName("refill fill: a partial second fill is PARTIALLY_FILLED, not DISPENSED")
        void refillPartialFillIsNotMistakenForComplete() {
            // Approving a refill returns the prescription to the queue, so the
            // lifetime dispensed sum already covers the first fill. Comparing
            // against `quantity` alone would call this second, partial fill
            // complete. Entitlement is quantity * (1 + refillsUsed).
            prescription.setRefillsUsed(1);
            DispenseRequestDTO dto = buildRequest();
            dto.setQuantityDispensed(BigDecimal.valueOf(3));
            Dispense entity = buildDispense(DispenseStatus.PARTIAL);

            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(dispenseMapper.toEntity(eq(dto), any())).thenReturn(entity);
            when(dispenseRepository.save(any(Dispense.class))).thenReturn(entity);
            // 10 from the original fill + 3 of the refill's 10.
            when(dispenseRepository.sumQuantityDispensedForPrescription(prescriptionId, DispenseRepository.NOT_A_FILL))
                    .thenReturn(BigDecimal.valueOf(13));
            when(prescriptionRepository.save(any())).thenReturn(prescription);
            when(dispenseMapper.toResponseDTO(entity)).thenReturn(
                    DispenseResponseDTO.builder().id(dispenseId).status("PARTIAL").build());
            when(roleValidator.getCurrentUserId()).thenReturn(userId);

            service.createDispense(dto);

            assertThat(prescription.getStatus()).isEqualTo(PrescriptionStatus.PARTIALLY_FILLED);
            verify(refillRequestRepository, never()).save(any(RefillRequest.class));
        }

        @Test
        @DisplayName("refill fill: completing it closes the approved refill out as DISPENSED")
        void completedRefillFillClosesOutTheRequest() {
            // RefillStatus.DISPENSED was declared when the feature shipped and
            // nothing ever wrote it, so a collected refill still read "Approved".
            prescription.setRefillsUsed(1);
            RefillRequest approved = new RefillRequest();
            approved.setId(UUID.randomUUID());
            approved.setStatus(RefillStatus.APPROVED);

            DispenseRequestDTO dto = buildRequest();
            Dispense entity = buildDispense(DispenseStatus.COMPLETED);

            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(dispenseMapper.toEntity(eq(dto), any())).thenReturn(entity);
            when(dispenseRepository.save(any(Dispense.class))).thenReturn(entity);
            when(dispenseRepository.sumQuantityDispensedForPrescription(prescriptionId, DispenseRepository.NOT_A_FILL))
                    .thenReturn(BigDecimal.valueOf(20));
            when(prescriptionRepository.save(any())).thenReturn(prescription);
            when(dispenseMapper.toResponseDTO(entity)).thenReturn(
                    DispenseResponseDTO.builder().id(dispenseId).status("COMPLETED").build());
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(refillRequestRepository.findFirstByPrescription_IdAndStatusOrderByUpdatedAtDesc(
                    prescriptionId, RefillStatus.APPROVED)).thenReturn(Optional.of(approved));

            service.createDispense(dto);

            assertThat(prescription.getStatus()).isEqualTo(PrescriptionStatus.DISPENSED);
            assertThat(approved.getStatus()).isEqualTo(RefillStatus.DISPENSED);
            verify(refillRequestRepository).save(approved);
        }

        @Test
        @DisplayName("refill bookkeeping never fails a dispense that physically happened")
        void refillCloseOutFailureDoesNotFailTheDispense() {
            DispenseRequestDTO dto = buildRequest();
            Dispense entity = buildDispense(DispenseStatus.COMPLETED);

            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(dispenseMapper.toEntity(eq(dto), any())).thenReturn(entity);
            when(dispenseRepository.save(any(Dispense.class))).thenReturn(entity);
            when(dispenseRepository.sumQuantityDispensedForPrescription(prescriptionId, DispenseRepository.NOT_A_FILL))
                    .thenReturn(BigDecimal.valueOf(10));
            when(prescriptionRepository.save(any())).thenReturn(prescription);
            when(dispenseMapper.toResponseDTO(entity)).thenReturn(
                    DispenseResponseDTO.builder().id(dispenseId).status("COMPLETED").build());
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(refillRequestRepository.findFirstByPrescription_IdAndStatusOrderByUpdatedAtDesc(
                    prescriptionId, RefillStatus.APPROVED)).thenThrow(new RuntimeException("db down"));

            assertThatCode(() -> service.createDispense(dto)).doesNotThrowAnyException();
            assertThat(prescription.getStatus()).isEqualTo(PrescriptionStatus.DISPENSED);
        }

        @Test
        @DisplayName("T-38: should send ready-for-pickup SMS when Rx is fully DISPENSED")
        void shouldSendReadyForPickupSmsOnFullDispense() {
            DispenseRequestDTO dto = buildRequest();
            Dispense entity = buildDispense(DispenseStatus.COMPLETED);
            DispenseResponseDTO responseDTO = DispenseResponseDTO.builder()
                    .id(dispenseId).medicationName("Amoxicillin").status("COMPLETED").build();

            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(dispenseMapper.toEntity(eq(dto), any())).thenReturn(entity);
            when(dispenseRepository.save(any(Dispense.class))).thenReturn(entity);
            when(dispenseRepository.sumQuantityDispensedForPrescription(prescriptionId, DispenseRepository.NOT_A_FILL))
                    .thenReturn(BigDecimal.TEN);
            when(prescriptionRepository.save(any())).thenReturn(prescription);
            when(dispenseMapper.toResponseDTO(entity)).thenReturn(responseDTO);
            when(roleValidator.getCurrentUserId()).thenReturn(userId);

            service.createDispense(dto);

            assertThat(prescription.getStatus()).isEqualTo(PrescriptionStatus.DISPENSED);
            verify(support).notifyDispensed(any(), eq(patient), eq(pharmacy));
            // G6: the prescriber is told the order was filled
            verify(prescriberNotifier).notifyPrescriber(prescription, PrescriptionStatus.DISPENSED);
        }

        @Test
        @DisplayName("P-04: should emit DISPENSE_SUBSTITUTED audit event when substitution flag is true")
        void shouldEmitSubstitutedAuditOnSubstitution() {
            // QA D3940: a substitution names its product (a lot of a substitute: same ingredient and strength).
            MedicationCatalogItem prescribed = new MedicationCatalogItem();
            prescribed.setId(UUID.randomUUID());
            prescribed.setNameFr("Amoxicilline 500 mg gélule");
            prescribed.setGenericName("Amoxicillin");
            prescribed.setAtcCode("J01CA04");
            prescribed.setForm("CAPSULE");
            prescribed.setStrength("500");
            prescribed.setStrengthUnit("mg");
            prescription.setMedicationCatalogItemId(prescribed.getId());
            prescription.setMedicationName("Amoxicilline 500 mg gélule");
            doReturn(prescribed).when(dispenseVerificationService).prescribedItemOf(any());
            catalogItem.setNameFr("Amoxicilline 500 mg comprimé");
            catalogItem.setAtcCode("J01CA04");
            catalogItem.setForm("TABLET");
            catalogItem.setStrength("500");
            catalogItem.setStrengthUnit("mg");
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));
            DispenseRequestDTO dto = buildRequest();
            dto.setStockLotId(stockLotId);
            dto.setSubstitution(Boolean.TRUE);
            dto.setSubstitutionReason("Brand X out of stock; substituted with Brand Y");
            Dispense entity = buildDispense(DispenseStatus.COMPLETED);
            DispenseResponseDTO responseDTO = DispenseResponseDTO.builder()
                    .id(dispenseId).medicationName("Amoxicillin").status("COMPLETED").build();

            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(dispenseMapper.toEntity(eq(dto), any())).thenReturn(entity);
            when(dispenseRepository.save(any(Dispense.class))).thenReturn(entity);
            when(dispenseRepository.sumQuantityDispensedForPrescription(prescriptionId, DispenseRepository.NOT_A_FILL))
                    .thenReturn(BigDecimal.TEN);
            when(prescriptionRepository.save(any())).thenReturn(prescription);
            when(dispenseMapper.toResponseDTO(entity)).thenReturn(responseDTO);
            when(roleValidator.getCurrentUserId()).thenReturn(userId);

            service.createDispense(dto);

            // The DISPENSE_CREATED event always fires; the new DISPENSE_SUBSTITUTED event
            // fires in addition when substitution=true so substitutions are queryable.
            verify(support).logAudit(eq(AuditEventType.DISPENSE_CREATED), any(), any(), any());
            verify(support).logAudit(eq(AuditEventType.DISPENSE_SUBSTITUTED),
                    contains("Brand X out of stock"), eq(dispenseId.toString()), any());
        }

        @Test
        @DisplayName("P-04: should NOT emit DISPENSE_SUBSTITUTED when substitution flag is absent")
        void shouldNotEmitSubstitutedAuditWhenNoSubstitution() {
            DispenseRequestDTO dto = buildRequest();
            // substitution flag deliberately left null
            Dispense entity = buildDispense(DispenseStatus.COMPLETED);
            DispenseResponseDTO responseDTO = DispenseResponseDTO.builder()
                    .id(dispenseId).medicationName("Amoxicillin").status("COMPLETED").build();

            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(dispenseMapper.toEntity(eq(dto), any())).thenReturn(entity);
            when(dispenseRepository.save(any(Dispense.class))).thenReturn(entity);
            when(dispenseRepository.sumQuantityDispensedForPrescription(prescriptionId, DispenseRepository.NOT_A_FILL))
                    .thenReturn(BigDecimal.TEN);
            when(prescriptionRepository.save(any())).thenReturn(prescription);
            when(dispenseMapper.toResponseDTO(entity)).thenReturn(responseDTO);
            when(roleValidator.getCurrentUserId()).thenReturn(userId);

            service.createDispense(dto);

            verify(support, never()).logAudit(eq(AuditEventType.DISPENSE_SUBSTITUTED), any(), any(), any());
        }

        @Test
        @DisplayName("P-08: should block dispense on CRITICAL CDS alert without override reason")
        void shouldBlockOnCriticalCdsWithoutOverride() {
            DispenseRequestDTO dto = buildRequest();
            // No cdsOverrideReason set — must block

            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(cdsCheckService.checkAtDispense(prescription, patientId)).thenReturn(
                    new CdsAlertResult(CdsAlertSeverity.CRITICAL,
                            java.util.List.of("[CONTRAINDICATED] Drug A ↔ Drug B"), true));

            assertThatThrownBy(() -> service.createDispense(dto))
                    // QA D1102 class (round 19): the alerts come back as cards for the
                    // screen's override field, in a sentence without the old
                    // CDS_CRITICAL developer token (was hasMessageContaining("CDS_CRITICAL")).
                    .isInstanceOf(com.example.hms.cdshooks.CdsCriticalBlockException.class)
                    .hasMessageNotContaining("CDS_CRITICAL")
                    .extracting("cards", org.assertj.core.api.InstanceOfAssertFactories.LIST)
                    .hasSize(1);

            // No state should have mutated.
            verify(dispenseRepository, never()).save(any(Dispense.class));
        }

        @Test
        @DisplayName("QA r81 D4108: a CRITICAL CDS override reason shorter than 10 characters blocks the dispense")
        void shouldBlockOnCriticalCdsWithAShortOverrideReason() {
            DispenseRequestDTO dto = buildRequest();
            dto.setCdsOverrideReason("  ok  ");

            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(cdsCheckService.checkAtDispense(prescription, patientId)).thenReturn(
                    new CdsAlertResult(CdsAlertSeverity.CRITICAL,
                            java.util.List.of("[CONTRAINDICATED] Drug A ↔ Drug B"), true));

            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(com.example.hms.cdshooks.CdsCriticalBlockException.class)
                    .hasMessageContaining("10");
            verify(dispenseRepository, never()).save(any(Dispense.class));
        }

        @Test
        @DisplayName("P-08: should proceed when CRITICAL CDS alert is overridden with a reason")
        void shouldProceedOnCriticalCdsWithOverride() {
            DispenseRequestDTO dto = buildRequest();
            dto.setCdsOverrideReason("Specialist consulted; benefit outweighs risk");
            Dispense entity = buildDispense(DispenseStatus.COMPLETED);
            DispenseResponseDTO responseDTO = DispenseResponseDTO.builder()
                    .id(dispenseId).medicationName("Amoxicillin").status("COMPLETED").build();

            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(dispenseMapper.toEntity(eq(dto), any())).thenReturn(entity);
            when(dispenseRepository.save(any(Dispense.class))).thenReturn(entity);
            when(dispenseRepository.sumQuantityDispensedForPrescription(prescriptionId, DispenseRepository.NOT_A_FILL))
                    .thenReturn(BigDecimal.TEN);
            when(prescriptionRepository.save(any())).thenReturn(prescription);
            when(dispenseMapper.toResponseDTO(entity)).thenReturn(responseDTO);
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(cdsCheckService.checkAtDispense(prescription, patientId)).thenReturn(
                    new CdsAlertResult(CdsAlertSeverity.CRITICAL,
                            java.util.List.of("[MAJOR] Drug A ↔ Drug B"), true));

            DispenseResponseDTO result = service.createDispense(dto);

            assertThat(result.getId()).isEqualTo(dispenseId);
            verify(dispenseRepository).save(any(Dispense.class));
        }

        @Test
        @DisplayName("T-38: should NOT send ready-for-pickup SMS on partial fill")
        void shouldNotSendSmsOnPartialFill() {
            DispenseRequestDTO dto = buildRequest();
            dto.setQuantityDispensed(BigDecimal.valueOf(5));
            Dispense entity = buildDispense(DispenseStatus.PARTIAL);
            DispenseResponseDTO responseDTO = DispenseResponseDTO.builder()
                    .id(dispenseId).status("PARTIAL").build();

            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(dispenseMapper.toEntity(eq(dto), any())).thenReturn(entity);
            when(dispenseRepository.save(any(Dispense.class))).thenReturn(entity);
            when(dispenseRepository.sumQuantityDispensedForPrescription(prescriptionId, DispenseRepository.NOT_A_FILL))
                    .thenReturn(BigDecimal.valueOf(5));
            when(prescriptionRepository.save(any())).thenReturn(prescription);
            when(dispenseMapper.toResponseDTO(entity)).thenReturn(responseDTO);
            when(roleValidator.getCurrentUserId()).thenReturn(userId);

            service.createDispense(dto);

            verify(support, never()).notifyDispensed(any(), any(), any());
        }
    }

    /**
     * QA D779 re-test: receipt, adjustment and lot PUT refused 2.5 tablets,
     * but POST /pharmacy/dispense took 2.5 then 9.5 Paracetamol 500 mg
     * tablets (prescription of 12) and the order became DISPENSED through
     * half-tablet movements. The fill now asks the same rule.
     */
    @Nested
    @DisplayName("QA D779: whole units on every fill")
    class WholeUnitFill {

        @BeforeEach
        void paracetamolTablets() {
            catalogItem.setGenericName("Paracetamol");
            catalogItem.setNameFr("Paracétamol 500 mg comprimé");
            inventoryItem.setUnit("comprimé");
            prescription.setMedicationName("Paracétamol 500 mg comprimé");
            prescription.setQuantity(new BigDecimal("12"));
            prescription.setQuantityUnit("comprimé");
        }

        private DispenseRequestDTO fill(String requested, String dispensed) {
            DispenseRequestDTO dto = buildRequest();
            dto.setStockLotId(stockLotId);
            dto.setMedicationName("paracetamol");
            dto.setUnit("comprimé");
            dto.setQuantityRequested(new BigDecimal(requested));
            dto.setQuantityDispensed(new BigDecimal(dispensed));
            return dto;
        }

        private void stubUpToTheLot(boolean withLot) {
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            if (withLot) {
                when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));
            }
        }

        private void assertRefusedAndNothingMoved(DispenseRequestDTO dto) {
            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(BusinessException.class)
                    .matches(e -> WholeUnitQuantity.DEFAULT_KEY.equals(((BusinessException) e).getMessageKey()));
            assertThat(stockLot.getRemainingQuantity()).isEqualByComparingTo("50");
            assertThat(inventoryItem.getQuantityOnHand()).isEqualByComparingTo("100");
            verify(stockLotRepository, never()).decrementRemaining(any(), any(), any());
            verify(inventoryItemRepository, never()).decrementOnHand(any(), any(), any());
            verify(stockTransactionRepository, never()).save(any());
            verify(dispenseRepository, never()).save(any(Dispense.class));
        }

        @ParameterizedTest
        @CsvSource({"2.5,2.5", "9.5,9.5", "12,2.5", "2.5,2"})
        @DisplayName("a fraction of a tablet from a lot is refused before anything moves (the re-test 2.5 and 9.5)")
        void aFractionOfATabletIsRefused(String requested, String dispensed) {
            stubUpToTheLot(true);
            assertRefusedAndNothingMoved(fill(requested, dispensed));
        }

        @Test
        @DisplayName("a lot with no unit on record is counted: 2.5 is refused")
        void aLotWithNoUnitIsCounted() {
            inventoryItem.setUnit(null);
            stubUpToTheLot(true);
            assertRefusedAndNothingMoved(fill("2.5", "2.5"));
        }

        @Test
        @DisplayName("a fill with no lot is refused on the prescription's counted unit")
        void aFillWithNoLotUsesThePrescriptionUnit() {
            stubUpToTheLot(false);
            DispenseRequestDTO dto = fill("2.5", "2.5");
            dto.setStockLotId(null);
            dto.setUnit(null);
            assertRefusedAndNothingMoved(dto);
        }

        @Test
        @DisplayName("a fill with no lot counts in the prescription's unit, not the one the request claims: 'ml' on tablets still refuses 2.5")
        void aFillWithNoLotIgnoresTheRequestUnitWhenThePrescriptionNamesOne() {
            stubUpToTheLot(false);
            DispenseRequestDTO dto = fill("2.5", "2.5");
            dto.setStockLotId(null);
            dto.setUnit("ml");
            assertRefusedAndNothingMoved(dto);
        }

        @Test
        @DisplayName("a fill with no lot claiming 'comprimé' on a 7.5 ml order does not earn the next whole unit: 8 is refused")
        void aFillWithNoLotCannotClaimACountedUnitOnAMeasuredOrder() {
            prescription.setQuantity(new BigDecimal("7.5"));
            prescription.setQuantityUnit("ml");
            // refused at the ceiling, before the patient, pharmacy and actors are read
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            DispenseRequestDTO eight = fill("8", "8");
            eight.setStockLotId(null);
            eight.setUnit("comprimé");
            assertThatThrownBy(() -> service.createDispense(eight))
                    .isInstanceOf(BusinessException.class)
                    .matches(e -> "pharmacy.dispense.exceedsPrescribed".equals(((BusinessException) e).getMessageKey()))
                    .matches(e -> "7.5".equals(((BusinessException) e).getArgs()[0]));
            verify(dispenseRepository, never()).save(any(Dispense.class));
        }

        @Test
        @DisplayName("a whole partial fill of the same tablets still goes through")
        void aWholePartialFillIsAccepted() {
            stubUpToTheLot(true);
            DispenseRequestDTO dto = fill("12", "3");
            Dispense entity = buildDispense(DispenseStatus.COMPLETED);
            when(dispenseMapper.toEntity(eq(dto), any())).thenReturn(entity);
            when(dispenseRepository.save(any(Dispense.class))).thenReturn(entity);
            when(dispenseRepository.sumQuantityDispensedForPrescription(prescriptionId, DispenseRepository.NOT_A_FILL))
                    .thenReturn(new BigDecimal("3"));
            when(prescriptionRepository.save(any())).thenReturn(prescription);

            service.createDispense(dto);

            assertThat(stockLot.getRemainingQuantity()).isEqualByComparingTo("47");
            assertThat(inventoryItem.getQuantityOnHand()).isEqualByComparingTo("97");
        }

        private void stubAcceptedFill(DispenseRequestDTO dto, String dispensedAfter) {
            Dispense entity = buildDispense(DispenseStatus.COMPLETED);
            when(dispenseMapper.toEntity(eq(dto), any())).thenReturn(entity);
            when(dispenseRepository.save(any(Dispense.class))).thenReturn(entity);
            when(dispenseRepository.sumQuantityDispensedForPrescription(prescriptionId, DispenseRepository.NOT_A_FILL))
                    .thenReturn(new BigDecimal(dispensedAfter));
            when(prescriptionRepository.save(any())).thenReturn(prescription);
        }

        @Test
        @DisplayName("the re-test order (12, a legacy 2.5 given): 9.5 is refused, 10 completes it, 11 is above the prescription")
        void aLegacyHalfTabletRemainderIsMetByTheNextWholeTablet() {
            when(dispenseRepository.sumQuantityCommittedForPrescription(prescriptionId)).thenReturn(new BigDecimal("2.5"));
            stubUpToTheLot(true);
            assertThatThrownBy(() -> service.createDispense(fill("9.5", "9.5")))
                    .matches(e -> WholeUnitQuantity.DEFAULT_KEY.equals(((BusinessException) e).getMessageKey()));
            DispenseRequestDTO eleven = fill("11", "11");
            // the refusal names the 10 that is accepted, not the 9.5 the whole-unit rule refuses
            assertThatThrownBy(() -> service.createDispense(eleven))
                    .matches(e -> "pharmacy.dispense.exceedsPrescribed".equals(((BusinessException) e).getMessageKey()))
                    .matches(e -> "10".equals(((BusinessException) e).getArgs()[0]));

            DispenseRequestDTO ten = fill("10", "10");
            stubAcceptedFill(ten, "12.5");
            service.createDispense(ten);

            assertThat(stockLot.getRemainingQuantity()).isEqualByComparingTo("40");
            assertThat(prescription.getStatus()).isEqualTo(PrescriptionStatus.DISPENSED);
        }

        @Test
        @DisplayName("a half-tablet regimen of 7.5 tablets is filled with 8")
        void aFractionalPrescriptionOfTabletsIsFilledWithTheNextWholeTablet() {
            prescription.setQuantity(new BigDecimal("7.5"));
            stubUpToTheLot(true);
            DispenseRequestDTO eight = fill("8", "8");
            stubAcceptedFill(eight, "8");

            service.createDispense(eight);

            assertThat(stockLot.getRemainingQuantity()).isEqualByComparingTo("42");
            assertThat(prescription.getStatus()).isEqualTo(PrescriptionStatus.DISPENSED);
        }

        @Test
        @DisplayName("the next-whole-unit ceiling is for counted items only: 8 ml against 7.5 ml is refused")
        void aMeasuredItemKeepsTheExactCeiling() {
            inventoryItem.setUnit("ml");
            prescription.setQuantity(new BigDecimal("7.5"));
            // refused at the ceiling, before the patient, pharmacy and actors are read
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));
            DispenseRequestDTO eight = fill("8", "8");
            assertThatThrownBy(() -> service.createDispense(eight))
                    .matches(e -> "pharmacy.dispense.exceedsPrescribed".equals(((BusinessException) e).getMessageKey()));
            verify(stockLotRepository, never()).decrementRemaining(any(), any(), any());
        }

        @Test
        @DisplayName("a controlled substance is never met by the next whole unit: 8 tablets against 7.5 is refused, and the message names 7")
        void aControlledSubstanceNamesTheWholeUnitsBelowTheCeiling() {
            prescription.setQuantity(new BigDecimal("7.5"));
            when(controlledResolver.isControlled(prescription)).thenReturn(true);
            prescription.setTwoFactorVerifiedAt(java.time.LocalDateTime.of(2026, 8, 24, 9, 0));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));
            DispenseRequestDTO eight = fill("8", "8");
            // 7.5 would be refused as fractional; 7 is the most that is accepted
            assertThatThrownBy(() -> service.createDispense(eight))
                    .matches(e -> "pharmacy.dispense.exceedsPrescribed".equals(((BusinessException) e).getMessageKey()))
                    .matches(e -> "7".equals(((BusinessException) e).getArgs()[0]));
            verify(stockLotRepository, never()).decrementRemaining(any(), any(), any());
            verify(dispenseRepository, never()).save(any(Dispense.class));
        }

        @Test
        @DisplayName("a controlled substance with 9.5 left after a legacy 2.5 fill: 10 is refused, and the message names 9")
        void aControlledSubstanceAfterALegacyHalfFillNamesNine() {
            when(controlledResolver.isControlled(prescription)).thenReturn(true);
            prescription.setTwoFactorVerifiedAt(java.time.LocalDateTime.of(2026, 8, 24, 9, 0));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));
            when(dispenseRepository.sumQuantityCommittedForPrescription(prescriptionId)).thenReturn(new BigDecimal("2.5"));
            DispenseRequestDTO ten = fill("10", "10");
            assertThatThrownBy(() -> service.createDispense(ten))
                    .matches(e -> "pharmacy.dispense.exceedsPrescribed".equals(((BusinessException) e).getMessageKey()))
                    .matches(e -> "9".equals(((BusinessException) e).getArgs()[0]));
            verify(stockLotRepository, never()).decrementRemaining(any(), any(), any());
            verify(dispenseRepository, never()).save(any(Dispense.class));
        }

        @Test
        @DisplayName("a measured item (ml) still dispenses a fraction")
        void aMeasuredItemDispensesAFraction() {
            inventoryItem.setUnit("ml");
            prescription.setQuantityUnit("ml");
            stubUpToTheLot(true);
            DispenseRequestDTO dto = fill("12", "2.5");
            dto.setUnit("ml");
            Dispense entity = buildDispense(DispenseStatus.COMPLETED);
            when(dispenseMapper.toEntity(eq(dto), any())).thenReturn(entity);
            when(dispenseRepository.save(any(Dispense.class))).thenReturn(entity);
            when(dispenseRepository.sumQuantityDispensedForPrescription(prescriptionId, DispenseRepository.NOT_A_FILL))
                    .thenReturn(new BigDecimal("2.5"));
            when(prescriptionRepository.save(any())).thenReturn(prescription);

            service.createDispense(dto);

            assertThat(stockLot.getRemainingQuantity()).isEqualByComparingTo("47.5");
        }
    }

    @Nested
    @DisplayName("getDispense")
    class GetDispense {

        @Test
        @DisplayName("should return dispense when found")
        void shouldReturnDispense() {
            Dispense dispense = buildDispense(DispenseStatus.COMPLETED);
            DispenseResponseDTO responseDTO = DispenseResponseDTO.builder().id(dispenseId).build();

            when(dispenseRepository.findById(dispenseId)).thenReturn(Optional.of(dispense));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(dispenseMapper.toResponseDTO(dispense)).thenReturn(responseDTO);

            DispenseResponseDTO result = service.getDispense(dispenseId);

            assertThat(result.getId()).isEqualTo(dispenseId);
            assertThat(result.getPaid()).isFalse();
        }

        /** QA D843: the checkout opens a paid fill and must be told it is paid. */
        @Test
        @DisplayName("getDispense says when the fill is already paid (D843)")
        void getDispenseSaysWhenPaid_D843() {
            Dispense dispense = buildDispense(DispenseStatus.COMPLETED);
            DispenseResponseDTO responseDTO = DispenseResponseDTO.builder().id(dispenseId).build();

            when(dispenseRepository.findById(dispenseId)).thenReturn(Optional.of(dispense));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(dispenseMapper.toResponseDTO(dispense)).thenReturn(responseDTO);
            when(paymentRepository.existsByDispense_IdAndStatus(
                    dispense.getId(), com.example.hms.enums.PharmacyPaymentStatus.POSTED)).thenReturn(true);

            assertThat(service.getDispense(dispenseId).getPaid()).isTrue();
        }

        /** QA r117: 1 box of 12 handed over before the conversion, paid 1 700 F after it, 5 capsules back. */
        @Test
        @DisplayName("QA r117: a box paid after its conversion reads 992 F once 5 of its 12 capsules came back, not 83")
        void r117_aPackFillPaidAfterItsConversionReadsItsChargeAfterAReturn() {
            java.time.LocalDateTime converted = java.time.LocalDateTime.of(2026, 8, 20, 12, 0);
            Dispense dispense = buildDispense(DispenseStatus.COMPLETED);
            dispense.setMedicationCatalogItem(catalogItem);
            dispense.setQuantityDispensed(BigDecimal.ONE);
            dispense.setUnit("boîte de 12");
            dispense.setCreatedAt(converted.minusHours(3));
            inventoryItem.setUnit("gélule");
            inventoryItem.setUnitPrice(new BigDecimal("141.67"));
            inventoryItem.setFreeOfChargeReason(null);
            inventoryItem.setUnitsPerPack(12);
            inventoryItem.setPackSizeSetAt(converted);
            when(inventoryItemRepository.findByPharmacyIdAndMedicationCatalogItemId(pharmacyId, catalogItem.getId()))
                    .thenReturn(Optional.of(inventoryItem));
            com.example.hms.repository.pharmacy.PharmacyRefundRepository refunds =
                    mock(com.example.hms.repository.pharmacy.PharmacyRefundRepository.class);
            com.example.hms.repository.pharmacy.PharmacyClaimRepository claims =
                    mock(com.example.hms.repository.pharmacy.PharmacyClaimRepository.class);
            InsuredFillReturns returns = new InsuredFillReturns(dispenseRepository, stockTransactionRepository, claims,
                    mock(com.example.hms.repository.pharmacy.PharmacyClaimAdjustmentRepository.class), paymentRepository,
                    refunds, inventoryItemRepository, support);
            FillCoverShare cover = new FillCoverShare(dispenseRepository,
                    mock(com.example.hms.repository.pharmacy.DispenseBillingDeferralRepository.class),
                    inventoryItemRepository, paymentRepository, claims,
                    mock(com.example.hms.service.billing.InvoiceCoverageService.class), FIXED_CLOCK);
            cover.setInsuredFillReturns(returns);
            service.setInsuredFillReturns(returns);
            service.setFillCoverShare(cover);
            // The payment kept the capsule's price as its line total.
            com.example.hms.model.pharmacy.PharmacyPayment kept = com.example.hms.model.pharmacy.PharmacyPayment.builder()
                    .dispense(dispense).amount(new BigDecimal("1700"))
                    .status(com.example.hms.enums.PharmacyPaymentStatus.POSTED)
                    .chargedUnitPrice(new BigDecimal("141.67")).chargedLineTotal(new BigDecimal("142")).build();
            kept.setCreatedAt(converted.plusHours(2));
            when(paymentRepository.findFirstByDispense_IdOrderByCreatedAtAsc(dispenseId)).thenReturn(Optional.of(kept));
            when(paymentRepository.sumPostedForDispense(dispenseId)).thenReturn(new BigDecimal("1700"));
            when(paymentRepository.existsByDispense_IdAndStatus(dispenseId,
                    com.example.hms.enums.PharmacyPaymentStatus.POSTED)).thenReturn(true);
            com.example.hms.model.pharmacy.StockTransaction back = com.example.hms.model.pharmacy.StockTransaction.builder().inventoryItem(inventoryItem)
                    .transactionType(StockTransactionType.RETURN).quantity(new BigDecimal("5"))
                    .referenceId(dispenseId).build();
            back.setId(UUID.randomUUID());
            back.setCreatedAt(converted.plusHours(20));
            when(stockTransactionRepository.findByReferenceIdAndTransactionTypeOrderByCreatedAtAscIdAsc(dispenseId,
                    StockTransactionType.RETURN)).thenReturn(List.of(back));
            when(dispenseRepository.findById(dispenseId)).thenReturn(Optional.of(dispense));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(dispenseMapper.toResponseDTO(dispense))
                    .thenAnswer(inv -> DispenseResponseDTO.builder().id(dispenseId).build());

            DispenseResponseDTO read = service.getDispense(dispenseId);

            assertThat(read.getChargeAmount()).as("1 700 less 5/12 of it").isEqualByComparingTo("992");
            assertThat(read.getInsurerShareAmount()).as("no insurer").isNull();
            assertThat(read.getPatientDueAmount()).as("1 700 are held for a fill of 992: nothing more is due").isNull();
        }

        /** Review of #1408: 10 x 100 = 1 000; the patient paid 250 of it; the insurer's share now is 500. */
        @Test
        @DisplayName("review of #1408: a paid fill whose patient share grew says what is still due, a top-up")
        void reviewOf1408_aPaidFillSaysWhatIsStillDue() {
            Dispense dispense = buildDispense(DispenseStatus.COMPLETED);
            dispense.setMedicationCatalogItem(catalogItem);
            inventoryItem.setUnitPrice(new BigDecimal("100"));
            inventoryItem.setFreeOfChargeReason(null);
            when(inventoryItemRepository.findByPharmacyIdAndMedicationCatalogItemId(pharmacyId, catalogItem.getId()))
                    .thenReturn(Optional.of(inventoryItem));
            FillCoverShare cover = mock(FillCoverShare.class);
            service.setFillCoverShare(cover);
            when(cover.insurerShare(dispense, hospitalId)).thenReturn(new BigDecimal("500"));
            when(dispenseRepository.findById(dispenseId)).thenReturn(Optional.of(dispense));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(dispenseMapper.toResponseDTO(dispense)).thenReturn(DispenseResponseDTO.builder().id(dispenseId).build());
            when(paymentRepository.existsByDispense_IdAndStatus(
                    dispense.getId(), com.example.hms.enums.PharmacyPaymentStatus.POSTED)).thenReturn(true);
            when(paymentRepository.sumPostedForDispense(dispenseId)).thenReturn(new BigDecimal("250"));

            DispenseResponseDTO read = service.getDispense(dispenseId);

            assertThat(read.getPaid()).isTrue();
            assertThat(read.getPatientDueAmount()).isEqualByComparingTo("250");

            // Paid in full for the share it owes now: nothing more is due.
            when(paymentRepository.sumPostedForDispense(dispenseId)).thenReturn(new BigDecimal("500"));
            assertThat(service.getDispense(dispenseId).getPatientDueAmount()).isNull();
        }

        @Test
        @DisplayName("should throw when dispense not found")
        void shouldThrowWhenNotFound() {
            when(dispenseRepository.findById(dispenseId)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.getDispense(dispenseId))
                    .isInstanceOf(ResourceNotFoundException.class);
        }
    }

    @Nested
    @DisplayName("listByPrescription")
    class ListByPrescription {

        @Test
        @DisplayName("should return page of dispenses")
        void shouldReturnPage() {
            Pageable pageable = PageRequest.of(0, 20);
            Dispense d = buildDispense(DispenseStatus.COMPLETED);
            DispenseResponseDTO dto = DispenseResponseDTO.builder().id(dispenseId).build();

            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findById(prescriptionId)).thenReturn(Optional.of(prescription));
            when(dispenseRepository.findByPrescriptionId(prescriptionId, pageable))
                    .thenReturn(new PageImpl<>(List.of(d)));
            when(dispenseMapper.toResponseDTO(d)).thenReturn(dto);

            Page<DispenseResponseDTO> result = service.listByPrescription(prescriptionId, pageable);

            assertThat(result.getContent()).hasSize(1);
        }

        @Test
        @DisplayName("a super-admin in GLOBAL view has no hospital: the read is unscoped, not a 500")
        void globalViewSuperAdminReadsUnscoped() {
            Pageable pageable = PageRequest.of(0, 20);
            Dispense d = buildDispense(DispenseStatus.COMPLETED);
            DispenseResponseDTO dto = DispenseResponseDTO.builder().id(dispenseId).build();
            Hospital other = new Hospital();
            other.setId(UUID.randomUUID());
            prescription.setHospital(other);

            // requireActiveHospitalId returns null for that caller, and the
            // discrete JWT claim is what says the null is a real super-admin
            // rather than an inflated authorities collection.
            when(roleValidator.requireActiveHospitalId()).thenReturn(null);
            when(roleValidator.isSuperAdminFromJwtClaim()).thenReturn(true);
            when(prescriptionRepository.findById(prescriptionId)).thenReturn(Optional.of(prescription));
            when(dispenseRepository.findByPrescriptionId(prescriptionId, pageable))
                    .thenReturn(new PageImpl<>(List.of(d)));
            when(dispenseMapper.toResponseDTO(d)).thenReturn(dto);

            assertThat(service.listByPrescription(prescriptionId, pageable).getContent())
                    .containsExactly(dto);
        }

        @Test
        @DisplayName("a null hospital WITHOUT the JWT claim is refused, not served cross-tenant")
        void inflatedAuthoritiesDoNotEarnAnUnscopedRead() {
            Pageable pageable = PageRequest.of(0, 20);
            Hospital other = new Hospital();
            other.setId(UUID.randomUUID());
            prescription.setHospital(other);

            // The step-4 fallback in requireActiveHospitalId reads the
            // AUTHORITIES, which RoleValidator warns can be inflated.
            when(roleValidator.requireActiveHospitalId()).thenReturn(null);
            when(roleValidator.isSuperAdminFromJwtClaim()).thenReturn(false);
            when(prescriptionRepository.findById(prescriptionId)).thenReturn(Optional.of(prescription));

            assertThatThrownBy(() -> service.listByPrescription(prescriptionId, pageable))
                    .isInstanceOf(ResourceNotFoundException.class);
        }

        @Test
        @DisplayName("a scoped caller still gets 404 for a prescription at another hospital")
        void scopedCallerStillNarrowed() {
            Pageable pageable = PageRequest.of(0, 20);
            Hospital other = new Hospital();
            other.setId(UUID.randomUUID());
            prescription.setHospital(other);

            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findById(prescriptionId)).thenReturn(Optional.of(prescription));

            assertThatThrownBy(() -> service.listByPrescription(prescriptionId, pageable))
                    .isInstanceOf(ResourceNotFoundException.class);
        }
    }

    @Nested
    @DisplayName("cancelDispense")
    class CancelDispense {

        /** Rule 1 (#825 security finding 2): the legacy cancel locks the prescription first. */
        @BeforeEach
        void prescriptionLock() {
            org.mockito.Mockito.lenient().when(prescriptionRepository.findByIdForUpdate(prescriptionId))
                    .thenReturn(Optional.of(prescription));
            // QA D404: the dispense row lock answers with the row findById gives.
            org.mockito.Mockito.lenient().when(dispenseRepository.findLockedById(dispenseId))
                    .thenAnswer(inv -> dispenseRepository.findById(dispenseId));
        }

        @Test
        @DisplayName("#825 finding 2: the prescription is locked before the dispense is touched")
        void locksThePrescriptionFirst() {
            Dispense dispense = buildDispense(DispenseStatus.COMPLETED);
            when(dispenseRepository.findById(dispenseId)).thenReturn(Optional.of(dispense));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(dispenseRepository.save(any(Dispense.class))).thenReturn(dispense);

            service.cancelDispense(dispenseId, null, CANCEL_REASON);

            org.mockito.InOrder order = org.mockito.Mockito.inOrder(prescriptionRepository, dispenseRepository);
            order.verify(prescriptionRepository).findByIdForUpdate(prescriptionId);
            order.verify(dispenseRepository).save(dispense);
        }

        @Test
        @DisplayName("QA D5041: a cancelled fill hands its live claim to the insured-fill returns, in the same transaction")
        void d5041_aCancelledFillHandsItsClaimOver() {
            Dispense dispense = buildDispense(DispenseStatus.COMPLETED);
            when(dispenseRepository.findById(dispenseId)).thenReturn(Optional.of(dispense));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(dispenseRepository.save(any(Dispense.class))).thenReturn(dispense);
            InsuredFillReturns insuredReturns = mock(InsuredFillReturns.class);
            service.setInsuredFillReturns(insuredReturns);

            service.cancelDispense(dispenseId, null, CANCEL_REASON);

            verify(insuredReturns).afterCancel(dispense, userId);
        }

        @Test
        @DisplayName("F1: a cancel that puts an order back in use asks whether an event stands over it")
        void aCancelAsksForAHold() {
            Dispense dispense = buildDispense(DispenseStatus.COMPLETED);
            dispense.getPrescription().setStatus(PrescriptionStatus.DISPENSED);
            when(dispenseRepository.findById(dispenseId)).thenReturn(Optional.of(dispense));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(dispenseRepository.save(any(Dispense.class))).thenReturn(dispense);
            com.example.hms.service.OrderReviewHoldService review = org.mockito.Mockito.mock(com.example.hms.service.OrderReviewHoldService.class);
            com.example.hms.service.support.OrderReviewHoldGuard.useReview(review);
            try {
                service.cancelDispense(dispenseId, null, CANCEL_REASON);

                verify(review).holdIfEventStands(dispense.getPrescription());
            } finally {
                com.example.hms.service.support.OrderReviewHoldGuard.useReview(null);
            }
        }

        @Test
        @DisplayName("QA D404: a paid fill's payment is voided after the dispense row is locked")
        void voidsThePaymentOfACancelledFill() {
            Dispense dispense = buildDispense(DispenseStatus.COMPLETED);
            when(dispenseRepository.findById(dispenseId)).thenReturn(Optional.of(dispense));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(dispenseRepository.save(any(Dispense.class))).thenReturn(dispense);

            service.cancelDispense(dispenseId, null, CANCEL_REASON);

            org.mockito.InOrder order = org.mockito.Mockito.inOrder(prescriptionRepository, dispenseRepository,
                    paymentVoider);
            order.verify(prescriptionRepository).findByIdForUpdate(prescriptionId);
            order.verify(dispenseRepository).findLockedById(dispenseId);
            order.verify(dispenseRepository).save(dispense);
            order.verify(paymentVoider).voidForCancelledDispense(eq(dispense), any());
        }

        @org.junit.jupiter.params.ParameterizedTest
        @org.junit.jupiter.params.provider.NullAndEmptySource
        @org.junit.jupiter.params.provider.ValueSource(strings = {"   ", "\t"})
        @DisplayName("QA D1069: a cancel with no reason is refused before anything moves")
        void aCancelWithoutAReasonIsRefused(String reason) {
            assertThatThrownBy(() -> service.cancelDispense(dispenseId, null, reason))
                    .isInstanceOf(BusinessException.class)
                    .hasFieldOrPropertyWithValue("messageKey", "pharmacy.dispense.cancelReasonRequired");
            verify(dispenseRepository, never()).save(any());
            verify(paymentVoider, never()).voidForCancelledDispense(any(), any());
            verify(stockLotRepository, never()).incrementRemaining(any(), any(), any());
        }

        @Test
        @DisplayName("QA D1069: a reason over 500 characters is refused with the limit")
        void aTooLongReasonIsRefused() {
            assertThatThrownBy(() -> service.cancelDispense(dispenseId, null, "x".repeat(501)))
                    .hasFieldOrPropertyWithValue("messageKey", "pharmacy.dispense.cancelReasonTooLong");
            verify(paymentVoider, never()).voidForCancelledDispense(any(), any());
        }

        @Test
        @DisplayName("QA D1069: the reason is kept on the dispense and on the voided payment")
        void theReasonIsKeptOnTheFillAndThePayment() {
            Dispense dispense = buildDispense(DispenseStatus.COMPLETED);
            when(dispenseRepository.findById(dispenseId)).thenReturn(Optional.of(dispense));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(dispenseRepository.save(any(Dispense.class))).thenReturn(dispense);

            service.cancelDispense(dispenseId, null, "  " + CANCEL_REASON + "  ");

            assertThat(dispense.getCancelNote()).isEqualTo(CANCEL_REASON);
            verify(paymentVoider).voidForCancelledDispense(dispense, CANCEL_REASON);
        }

        @Test
        @DisplayName("QA D404: a refused cancel voids nothing")
        void aRefusedCancelVoidsNothing() {
            Dispense dispense = buildDispense(DispenseStatus.CANCELLED);
            when(dispenseRepository.findById(dispenseId)).thenReturn(Optional.of(dispense));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);

            assertThatThrownBy(() -> service.cancelDispense(dispenseId, null, CANCEL_REASON)).isInstanceOf(BusinessException.class);

            verify(paymentVoider, never()).voidForCancelledDispense(any(), any());
        }

        @Test
        @DisplayName("a global-view caller cannot undo another tenant's fill")
        void refusesWithoutAHospital() {
            // Cancelling reverses a stock lot and rewrites the prescription's
            // status. enforceHospitalScope(Pharmacy) tolerates a null on its
            // own, so this write sat outside the read/write split until now.
            Dispense dispense = buildDispense(DispenseStatus.COMPLETED);
            when(dispenseRepository.findById(dispenseId)).thenReturn(Optional.of(dispense));
            when(roleValidator.requireActiveHospitalId()).thenReturn(null);

            assertThatThrownBy(() -> service.cancelDispense(dispenseId, null, CANCEL_REASON))
                    .isInstanceOf(ResourceNotFoundException.class);

            assertThat(dispense.getStatus()).isEqualTo(DispenseStatus.COMPLETED);
            verify(dispenseRepository, never()).save(any());
            verify(stockLotRepository, never()).save(any());
        }

        @Test
        @DisplayName("should cancel and quarantine the stock: a handed-over fill never goes back on sale")
        void shouldCancelAndReverseStock() {
            Dispense dispense = buildDispense(DispenseStatus.COMPLETED);
            dispense.setStockLot(stockLot);
            stockLot.setRemainingQuantity(BigDecimal.valueOf(40));
            inventoryItem.setQuantityOnHand(BigDecimal.valueOf(90));
            DispenseResponseDTO responseDTO = DispenseResponseDTO.builder()
                    .id(dispenseId).status("CANCELLED").build();

            when(dispenseRepository.findById(dispenseId)).thenReturn(Optional.of(dispense));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(dispenseRepository.save(any(Dispense.class))).thenReturn(dispense);
            when(dispenseMapper.toResponseDTO(dispense)).thenReturn(responseDTO);

            DispenseResponseDTO result = service.cancelDispense(dispenseId, null, CANCEL_REASON);

            assertThat(result.getStatus()).isEqualTo("CANCELLED");
            assertThat(stockLot.getRemainingQuantity()).isEqualByComparingTo(BigDecimal.valueOf(40));
            assertThat(inventoryItem.getQuantityOnHand()).isEqualByComparingTo(BigDecimal.valueOf(90));
            verify(stockLotRepository, never()).incrementRemaining(any(), any(), any());
            verify(inventoryItemRepository, never()).incrementOnHand(any(), any(), any());
            // The RETURN that closes the fill, then the QUARANTINE of the same units.
            org.mockito.ArgumentCaptor<com.example.hms.model.pharmacy.StockTransaction> rows =
                    org.mockito.ArgumentCaptor.forClass(com.example.hms.model.pharmacy.StockTransaction.class);
            verify(stockTransactionRepository, times(2)).save(rows.capture());
            assertThat(rows.getAllValues()).extracting(com.example.hms.model.pharmacy.StockTransaction::getTransactionType)
                    .containsExactly(StockTransactionType.RETURN, StockTransactionType.QUARANTINE);
            assertThat(rows.getAllValues()).allSatisfy(row -> assertThat(row.getQuantity()).isEqualByComparingTo("10"));
            // Undoing a fill is bookkeeping, not a pharmacy outcome: nothing is announced.
            verify(prescriberNotifier, never()).notifyPrescriber(any(), any());
        }

        @Test
        @DisplayName("closed circuit: the cancel of an inpatient fill signed off by a pharmacist puts intact units "
                + "back on the shelf; the same sign-off on an outpatient fill is refused")
        void aSignedOffInpatientFillGoesBackOnTheShelf() {
            Dispense dispense = buildDispense(DispenseStatus.COMPLETED);
            dispense.setStockLot(stockLot);
            when(dispenseRepository.findById(dispenseId)).thenReturn(Optional.of(dispense));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            org.mockito.Mockito.lenient().when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            org.mockito.Mockito.lenient().when(dispenseRepository.save(any(Dispense.class))).thenReturn(dispense);

            // An outpatient fill: the sign-off does not apply, nothing moves.
            prescription.setInpatientOrder(false);
            assertThatThrownBy(() -> service.cancelDispense(dispenseId, null, CANCEL_REASON, true))
                    .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                    .extracting("messageKey").isEqualTo(ClosedCircuitReturn.INPATIENT_ONLY_KEY);
            verify(stockLotRepository, never()).incrementRemaining(any(), any(), any());

            // An inpatient order, the hospital's own store, a pharmacist there.
            dispense.setStatus(DispenseStatus.COMPLETED);
            prescription.setInpatientOrder(true);
            stockLot.getInventoryItem().getPharmacy().setPharmacyType(
                    com.example.hms.enums.PharmacyType.HOSPITAL_DISPENSARY);
            when(roleValidator.canSignOffClosedCircuitReturn(userId, hospitalId)).thenReturn(true);

            service.cancelDispense(dispenseId, null, CANCEL_REASON, true);

            verify(stockLotRepository).incrementRemaining(eq(stockLotId), eq(BigDecimal.TEN), any());
            verify(stockTransactionRepository).save(org.mockito.ArgumentMatchers.argThat(
                    row -> row.getTransactionType() == StockTransactionType.RETURN
                            && row.getReason().endsWith(StockQuarantine.CLOSED_CIRCUIT_SIGN_OFF)));
        }

        /** S1777-1: the fill was recorded in blisters; the item counts tablets since its pack size was set. */
        private Dispense fillOfThreeBlistersBeforeTheConversion() {
            java.time.LocalDateTime setAt = java.time.LocalDateTime.of(2026, 12, 20, 10, 0);
            stockLot.getInventoryItem().setUnitsPerPack(10);
            stockLot.getInventoryItem().setPackSizeSetAt(setAt);
            Dispense dispense = buildDispense(DispenseStatus.COMPLETED);
            dispense.setQuantityDispensed(new BigDecimal("3"));
            dispense.setCreatedAt(setAt.minusDays(1));
            dispense.setStockLot(stockLot);
            when(dispenseRepository.findById(dispenseId)).thenReturn(Optional.of(dispense));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            org.mockito.Mockito.lenient().when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            org.mockito.Mockito.lenient().when(dispenseRepository.save(any(Dispense.class))).thenReturn(dispense);
            return dispense;
        }

        @Test
        @DisplayName("S1777-1: the cancel of a fill of 3 blisters, after the stock was converted to tablets, gives "
                + "back 30 tablets, not 3")
        void s1777_aFillRecordedInPacksComesBackInUnits() {
            fillOfThreeBlistersBeforeTheConversion();
            prescription.setInpatientOrder(true);
            stockLot.getInventoryItem().getPharmacy().setPharmacyType(
                    com.example.hms.enums.PharmacyType.HOSPITAL_DISPENSARY);
            when(roleValidator.canSignOffClosedCircuitReturn(userId, hospitalId)).thenReturn(true);

            service.cancelDispense(dispenseId, null, CANCEL_REASON, true);

            verify(stockLotRepository).incrementRemaining(eq(stockLotId),
                    org.mockito.ArgumentMatchers.argThat(q -> q.compareTo(new BigDecimal("30")) == 0), any());
            verify(inventoryItemRepository).incrementOnHand(any(),
                    org.mockito.ArgumentMatchers.argThat(q -> q.compareTo(new BigDecimal("30")) == 0), any());
            verify(stockTransactionRepository).save(org.mockito.ArgumentMatchers.argThat(
                    row -> row.getTransactionType() == StockTransactionType.RETURN
                            && row.getQuantity().compareTo(new BigDecimal("30")) == 0));
        }

        @Test
        @DisplayName("S1777-1: what already came back is counted in tablets too: 10 returned of 3 blisters leave 20")
        void s1777_theCancelOfAPackFillSubtractsWhatCameBackInUnits() {
            Dispense dispense = fillOfThreeBlistersBeforeTheConversion();
            // The query sums the returns in today's unit: 1 blister given back before the conversion is 10.
            when(stockTransactionRepository.sumQuantityForReference(dispense.getId(),
                    java.util.EnumSet.of(StockTransactionType.RETURN))).thenReturn(BigDecimal.TEN);

            service.cancelDispense(dispenseId, null, CANCEL_REASON);

            // A patient's fill: quarantined, never put back on sale; the ledger says how many.
            verify(stockLotRepository, never()).incrementRemaining(any(), any(), any());
            verify(stockTransactionRepository).save(org.mockito.ArgumentMatchers.argThat(
                    row -> row.getTransactionType() == StockTransactionType.RETURN
                            && row.getQuantity().compareTo(new BigDecimal("20")) == 0));
        }

        /**
         * QA D792 (#953 review, round 3): the emergency_carry_over shape. A
         * department order carried onto the ward, fully dispensed before the
         * discharge. Cancelling its only fill afterwards put it back to SIGNED,
         * listed in the work queue with every action refused (stayEnded) and
         * nothing to end it. It ends in the same cancel.
         */
        @Test
        @DisplayName("QA D792: cancelling the only fill of a DISPENSED emergency carry-over order of a discharged "
                + "stay discontinues it")
        void cancellingTheFillOfAnEndedStayOrderDiscontinuesIt() {
            java.time.LocalDateTime admitted = java.time.LocalDateTime.of(2026, 10, 24, 4, 0);
            com.example.hms.repository.AdmissionRepository admissions =
                    mock(com.example.hms.repository.AdmissionRepository.class);
            com.example.hms.model.Admission stay = new com.example.hms.model.Admission();
            stay.setId(UUID.randomUUID());
            stay.setHospital(hospital);
            stay.setStatus(com.example.hms.enums.AdmissionStatus.DISCHARGED);
            stay.setAdmissionDateTime(admitted);
            stay.setActualDischargeDateTime(admitted.plusMinutes(43));
            when(admissions.findByPatient_IdAndHospital_Id(patientId, hospitalId)).thenReturn(List.of(stay));
            // The emergency visit that led to the stay, never checked out, no admission link.
            com.example.hms.model.Encounter ed = new com.example.hms.model.Encounter();
            ed.setEncounterType(com.example.hms.enums.EncounterType.EMERGENCY);
            ed.setStatus(com.example.hms.enums.EncounterStatus.IN_PROGRESS);
            prescription.setEncounter(ed);
            prescription.setCreatedAt(admitted.minusHours(2));
            prescription.setStatus(PrescriptionStatus.DISPENSED);

            com.example.hms.service.pharmacy.partner.WithdrawnOrderPartnerHandler withdrawnOrders =
                    mock(com.example.hms.service.pharmacy.partner.WithdrawnOrderPartnerHandler.class);
            AuditEventLogService audit = mock(AuditEventLogService.class);
            org.springframework.test.util.ReflectionTestUtils.setField(service, "stayOrderDiscontinuation",
                    new com.example.hms.service.StayOrderDiscontinuation(prescriptionRepository,
                            mock(PreparedFillVoider.class), queueClaimService, withdrawnOrders,
                            com.example.hms.i18n.TestMessageSources.bundles(),
                            new com.example.hms.service.EndedStayOrderGuard(admissions),
                            routingDecisionRepository, audit, dispenseRepository));

            Dispense dispense = buildDispense(DispenseStatus.COMPLETED);
            when(dispenseRepository.findById(dispenseId)).thenReturn(Optional.of(dispense));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(dispenseRepository.save(any(Dispense.class))).thenReturn(dispense);
            // The only fill is cancelled: nothing dispensed to date.
            when(dispenseRepository.sumQuantityDispensedForPrescription(prescriptionId, DispenseRepository.NOT_A_FILL))
                    .thenReturn(BigDecimal.ZERO);

            service.cancelDispense(dispenseId, null, CANCEL_REASON);

            assertThat(dispense.getStatus()).isEqualTo(DispenseStatus.CANCELLED);
            assertThat(prescription.getStatus()).isEqualTo(PrescriptionStatus.DISCONTINUED);
            assertThat(prescription.getWithdrawalReason()).isNotBlank();
            assertThat(prescription.getStatus()).isNotIn(DispenseServiceImpl.WORK_QUEUE_STATUSES);
            verify(withdrawnOrders).withdrawPartnerOffers(prescription);
            verify(queueClaimService).releaseOnExit(prescription,
                    com.example.hms.enums.QueueClaimReleaseReason.WITHDRAWN, userId,
                    com.example.hms.enums.QueueClaimExitActor.OTHER);
            verify(audit).logEvent(org.mockito.ArgumentMatchers.argThat(e ->
                    e.getEventType() == AuditEventType.PRESCRIPTION_DISCONTINUED
                            && prescriptionId.toString().equals(e.getResourceId())
                            && String.valueOf(e.getDetails()).contains("SIGNED")
                            && !String.valueOf(e.getEventDescription()).contains("Amoxicillin")));
        }

        @Test
        @DisplayName("QA D792: cancelling a fill of an order whose stay is still going only recomputes its status")
        void cancellingTheFillOfALiveStayOrderLeavesItInTheQueue() {
            Dispense dispense = buildDispense(DispenseStatus.COMPLETED);
            prescription.setStatus(PrescriptionStatus.DISPENSED);
            when(dispenseRepository.findById(dispenseId)).thenReturn(Optional.of(dispense));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(dispenseRepository.save(any(Dispense.class))).thenReturn(dispense);
            when(dispenseRepository.sumQuantityDispensedForPrescription(prescriptionId, DispenseRepository.NOT_A_FILL))
                    .thenReturn(BigDecimal.ZERO);

            service.cancelDispense(dispenseId, null, CANCEL_REASON);

            assertThat(prescription.getStatus()).isEqualTo(PrescriptionStatus.SIGNED);
            verify(stayOrderDiscontinuation).discontinueIfStayEnded(prescription, userId, "dispense cancelled");
        }

        private Dispense controlledFillToCancel() {
            catalogItem.setControlled(true);
            Dispense dispense = buildDispense(DispenseStatus.COMPLETED);
            dispense.setQuantityDispensed(new BigDecimal("3"));
            dispense.setStockLot(stockLot);
            when(dispenseRepository.findById(dispenseId)).thenReturn(Optional.of(dispense));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            return dispense;
        }

        /**
         * QA D654, the exact replay: POST /pharmacy/dispense/b0d16827/cancel
         * on a morphine fill, no body: 200, 2 units back, witnessed_by NULL.
         */
        @Test
        @DisplayName("D654: a controlled fill is not cancelled back onto the shelf without a witness")
        void d654_controlledCancelNeedsAWitness() {
            controlledFillToCancel();
            when(controlledStockWitness.resolve(null, inventoryItem, user))
                    .thenThrow(new BusinessException("stockTransaction.witness.required"));

            assertThatThrownBy(() -> service.cancelDispense(dispenseId, null, CANCEL_REASON)).isInstanceOf(BusinessException.class);

            verify(stockLotRepository, never()).incrementRemaining(any(), any(), any());
            verify(inventoryItemRepository, never()).incrementOnHand(any(), any(), any());
            verify(stockTransactionRepository, never()).save(any());
        }

        @Test
        @DisplayName("D654: a witnessed controlled cancel records its witness on the return")
        void d654_witnessedControlledCancelIsRecorded() {
            Dispense dispense = controlledFillToCancel();
            UUID witnessId = UUID.randomUUID();
            User witness = new User();
            witness.setId(witnessId);
            when(controlledStockWitness.resolve(witnessId, inventoryItem, user)).thenReturn(witness);
            when(dispenseRepository.save(any(Dispense.class))).thenReturn(dispense);

            service.cancelDispense(dispenseId, witnessId, CANCEL_REASON);

            org.mockito.ArgumentCaptor<com.example.hms.model.pharmacy.StockTransaction> tx =
                    org.mockito.ArgumentCaptor.forClass(com.example.hms.model.pharmacy.StockTransaction.class);
            verify(stockTransactionRepository, times(2)).save(tx.capture());
            assertThat(tx.getAllValues().get(0).getWitnessedByUser()).isSameAs(witness);
            assertThat(tx.getAllValues().get(0).getQuantity()).isEqualByComparingTo("3");
            // Review of #1285: a handed-over controlled drug is quarantined, never put straight back on sale.
            assertThat(tx.getAllValues()).extracting(com.example.hms.model.pharmacy.StockTransaction::getTransactionType)
                    .containsExactly(com.example.hms.enums.StockTransactionType.RETURN,
                            com.example.hms.enums.StockTransactionType.QUARANTINE);
            assertThat(tx.getAllValues().get(1).getWitnessedByUser()).isSameAs(witness);
            verify(stockLotRepository, never()).incrementRemaining(any(), any(), any());
            verify(inventoryItemRepository, never()).incrementOnHand(any(), any(), any());
        }

        /**
         * QA D604: dispense 63a1f3fb delivered 4, 2 came back by a RETURN
         * referencing it; the cancel then put the whole 4 back (9 for 4).
         * It now puts back only the 2 still out, and its reversal names the
         * dispense so it counts as one of its returns.
         */
        @Test
        @DisplayName("D604: a cancel takes back only what was not already returned against the fill")
        void cancelReturnsOnlyTheRemainder() {
            Dispense dispense = buildDispense(DispenseStatus.COMPLETED);
            dispense.setQuantityDispensed(new BigDecimal("4"));
            dispense.setStockLot(stockLot);
            stockLot.setRemainingQuantity(BigDecimal.valueOf(40));
            inventoryItem.setQuantityOnHand(BigDecimal.valueOf(90));
            when(dispenseRepository.findById(dispenseId)).thenReturn(Optional.of(dispense));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(dispenseRepository.save(any(Dispense.class))).thenReturn(dispense);
            when(stockTransactionRepository.sumQuantityForReference(dispenseId,
                    java.util.EnumSet.of(StockTransactionType.RETURN))).thenReturn(new BigDecimal("2"));

            service.cancelDispense(dispenseId, null, CANCEL_REASON);

            verify(stockLotRepository, never()).incrementRemaining(any(), any(), any());
            verify(inventoryItemRepository, never()).incrementOnHand(any(), any(), any());
            org.mockito.ArgumentCaptor<com.example.hms.model.pharmacy.StockTransaction> tx =
                    org.mockito.ArgumentCaptor.forClass(com.example.hms.model.pharmacy.StockTransaction.class);
            verify(stockTransactionRepository, times(2)).save(tx.capture());
            assertThat(tx.getAllValues()).allSatisfy(row -> {
                assertThat(row.getReferenceId()).isEqualTo(dispenseId);
                assertThat(row.getQuantity()).isEqualByComparingTo("2");
            });
            assertThat(tx.getAllValues().get(0).getTransactionType()).isEqualTo(StockTransactionType.RETURN);
        }

        /**
         * #926 review: the portal RETURN form names no dispense, so a RETURN
         * of 4 on a lot whose only issue is this 4-unit fill was not counted
         * against the fill, and the cancel put 4 more back (8 for 4). The
         * reversal is now capped at what is still out of the lot.
         */
        @Test
        @DisplayName("D604: an unreferenced return of the whole fill leaves the cancel nothing to move")
        void unreferencedReturnLeavesNothingToCancel() {
            Dispense dispense = buildDispense(DispenseStatus.COMPLETED);
            dispense.setQuantityDispensed(new BigDecimal("4"));
            dispense.setStockLot(stockLot);
            when(dispenseRepository.findById(dispenseId)).thenReturn(Optional.of(dispense));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(dispenseRepository.save(any(Dispense.class))).thenReturn(dispense);
            when(stockTransactionRepository.sumQuantityForReference(dispenseId,
                    java.util.EnumSet.of(StockTransactionType.RETURN))).thenReturn(BigDecimal.ZERO);
            when(stockTransactionRepository.sumQuantityForLot(stockLotId, StockTransactionServiceImpl.ISSUED_TYPES))
                    .thenReturn(new BigDecimal("4"));
            when(stockTransactionRepository.sumQuantityForLot(stockLotId,
                    java.util.EnumSet.of(StockTransactionType.RETURN))).thenReturn(new BigDecimal("4"));

            service.cancelDispense(dispenseId, null, CANCEL_REASON);

            verify(inventoryItemRepository).lockById(inventoryItem.getId());
            verify(stockLotRepository, never()).incrementRemaining(any(), any(), any());
            verify(inventoryItemRepository, never()).incrementOnHand(any(), any(), any());
            verify(stockTransactionRepository, never()).save(any());
            assertThat(dispense.getStatus()).isEqualTo(DispenseStatus.CANCELLED);
        }

        /**
         * Review of #1239: what is still out of a lot counted fills and transfers only, while the returns it
         * subtracted included the returns of counter sales. On a lot that also sold 6 units, all returned, a 4-unit
         * fill looked already back (4 issued - 6 returned) and its cancel put nothing on the shelf.
         */
        @Test
        @DisplayName("review of #1239: a cancel counts counter sales among what left the lot (one list with the manual return)")
        void aCancelCountsSoldUnitsAmongWhatLeftTheLot() {
            Dispense dispense = buildDispense(DispenseStatus.COMPLETED);
            dispense.setQuantityDispensed(new BigDecimal("4"));
            dispense.setStockLot(stockLot);
            when(dispenseRepository.findById(dispenseId)).thenReturn(Optional.of(dispense));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(dispenseRepository.save(any(Dispense.class))).thenReturn(dispense);
            when(stockTransactionRepository.sumQuantityForReference(dispenseId,
                    java.util.EnumSet.of(StockTransactionType.RETURN))).thenReturn(BigDecimal.ZERO);
            // The lot's ledger: this fill of 4, a counter sale of 6, and the 6 sold units returned.
            when(stockTransactionRepository.sumQuantityForLot(eq(stockLotId), any())).thenAnswer(inv -> {
                java.util.Collection<StockTransactionType> types = inv.getArgument(1);
                BigDecimal total = BigDecimal.ZERO;
                if (types.contains(StockTransactionType.DISPENSE)) total = total.add(new BigDecimal("4"));
                if (types.contains(StockTransactionType.SALE)) total = total.add(new BigDecimal("6"));
                if (types.contains(StockTransactionType.RETURN)) total = total.add(new BigDecimal("6"));
                return total;
            });

            service.cancelDispense(dispenseId, null, CANCEL_REASON);

            verify(stockTransactionRepository).save(org.mockito.ArgumentMatchers.argThat(
                    row -> row.getTransactionType() == StockTransactionType.RETURN
                            && row.getQuantity().compareTo(new BigDecimal("4")) == 0));
            verify(stockLotRepository, never()).incrementRemaining(any(), any(), any());
            assertThat(StockTransactionServiceImpl.ISSUED_TYPES).containsExactlyInAnyOrder(
                    StockTransactionType.DISPENSE, StockTransactionType.TRANSFER, StockTransactionType.SALE);
        }

        @Test
        @DisplayName("review of #1239 (money back twice): a fill with a live refund is not cancelled; nothing moves")
        void aFillWithALiveRefundIsNotCancelled() {
            Dispense dispense = buildDispense(DispenseStatus.COMPLETED);
            dispense.setStockLot(stockLot);
            when(dispenseRepository.findById(dispenseId)).thenReturn(Optional.of(dispense));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            doThrow(new com.example.hms.exception.ConflictException("refund"))
                    .when(paymentVoider).requireNoLiveRefund(dispense);

            assertThatThrownBy(() -> service.cancelDispense(dispenseId, null, CANCEL_REASON))
                    .isInstanceOf(com.example.hms.exception.ConflictException.class);

            assertThat(dispense.getStatus()).isEqualTo(DispenseStatus.COMPLETED);
            verify(stockLotRepository, never()).incrementRemaining(any(), any(), any());
            verify(inventoryItemRepository, never()).incrementOnHand(any(), any(), any());
            verify(stockTransactionRepository, never()).save(any());
            verify(dispenseRepository, never()).save(any());
            verify(paymentVoider, never()).voidForCancelledDispense(any(), any());
        }

        @Test
        @DisplayName("D604: a fill returned in full is cancelled with no stock movement")
        void cancelOfAFullyReturnedFillMovesNothing() {
            Dispense dispense = buildDispense(DispenseStatus.COMPLETED);
            dispense.setQuantityDispensed(new BigDecimal("4"));
            dispense.setStockLot(stockLot);
            when(dispenseRepository.findById(dispenseId)).thenReturn(Optional.of(dispense));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(dispenseRepository.save(any(Dispense.class))).thenReturn(dispense);
            when(stockTransactionRepository.sumQuantityForReference(dispenseId,
                    java.util.EnumSet.of(StockTransactionType.RETURN))).thenReturn(new BigDecimal("4"));

            service.cancelDispense(dispenseId, null, CANCEL_REASON);

            verify(stockLotRepository, never()).incrementRemaining(any(), any(), any());
            verify(inventoryItemRepository, never()).incrementOnHand(any(), any(), any());
            verify(stockTransactionRepository, never()).save(any());
            assertThat(dispense.getStatus()).isEqualTo(DispenseStatus.CANCELLED);
        }

        @Test
        @DisplayName("cancelling an earlier partial on an order that is with a partner keeps SENT_TO_PARTNER")
        void cancelKeepsPharmacyOwnedStates() {
            for (PrescriptionStatus owned : List.of(PrescriptionStatus.SENT_TO_PARTNER,
                    PrescriptionStatus.PENDING_STOCK, PrescriptionStatus.PARTNER_ACCEPTED)) {
                prescription.setStatus(owned);
                Dispense dispense = buildDispense(DispenseStatus.PARTIAL);
                when(dispenseRepository.findById(dispenseId)).thenReturn(Optional.of(dispense));
                when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
                when(dispenseRepository.save(any(Dispense.class))).thenReturn(dispense);
                when(dispenseMapper.toResponseDTO(dispense))
                        .thenReturn(DispenseResponseDTO.builder().id(dispenseId).status("CANCELLED").build());

                service.cancelDispense(dispenseId, null, CANCEL_REASON);

                assertThat(prescription.getStatus()).as(owned.name()).isEqualTo(owned);
            }
            verify(prescriptionRepository, never()).save(any());
            verify(dispenseRepository, never()).sumQuantityDispensedForPrescription(any(), any());
        }

        @Test
        @DisplayName("cancelling a dispense on an order awaiting clarification keeps PENDING_CLARIFICATION")
        void cancelKeepsPendingClarification() {
            prescription.setStatus(PrescriptionStatus.PENDING_CLARIFICATION);
            Dispense dispense = buildDispense(DispenseStatus.PARTIAL);
            when(dispenseRepository.findById(dispenseId)).thenReturn(Optional.of(dispense));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(dispenseRepository.save(any(Dispense.class))).thenReturn(dispense);
            when(dispenseMapper.toResponseDTO(dispense))
                    .thenReturn(DispenseResponseDTO.builder().id(dispenseId).status("CANCELLED").build());

            service.cancelDispense(dispenseId, null, CANCEL_REASON);

            assertThat(prescription.getStatus()).isEqualTo(PrescriptionStatus.PENDING_CLARIFICATION);
            verify(prescriptionRepository, never()).save(any());
            verify(dispenseRepository, never()).sumQuantityDispensedForPrescription(any(), any());
            verify(prescriberNotifier, never()).notifyPrescriber(any(), any());
        }

        @Test
        @DisplayName("should reject cancellation of already cancelled dispense")
        void shouldRejectAlreadyCancelled() {
            Dispense dispense = buildDispense(DispenseStatus.CANCELLED);

            when(dispenseRepository.findById(dispenseId)).thenReturn(Optional.of(dispense));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);

            assertThatThrownBy(() -> service.cancelDispense(dispenseId, null, CANCEL_REASON))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("already cancelled");
        }

        @Test
        @DisplayName("should reject cancellation of PENDING dispense")
        void shouldRejectPendingCancellation() {
            Dispense dispense = buildDispense(DispenseStatus.PENDING);

            when(dispenseRepository.findById(dispenseId)).thenReturn(Optional.of(dispense));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);

            assertThatThrownBy(() -> service.cancelDispense(dispenseId, null, CANCEL_REASON))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("Only completed or partial");
        }
    }

    @Nested
    @DisplayName("createDispense validation")
    class CreateDispenseValidation {

        @Test
        @DisplayName("should reject zero quantity requested")
        void shouldRejectZeroQuantityRequested() {
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            DispenseRequestDTO dto = buildRequest();
            dto.setQuantityRequested(BigDecimal.ZERO);

            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("quantity requested");
        }

        @Test
        @DisplayName("should reject zero quantity dispensed")
        void shouldRejectZeroQuantityDispensed() {
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            DispenseRequestDTO dto = buildRequest();
            dto.setQuantityDispensed(BigDecimal.ZERO);

            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("quantity dispensed must");
        }

        @Test
        @DisplayName("should reject dispensed greater than requested")
        void shouldRejectDispensedGreaterThanRequested() {
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            DispenseRequestDTO dto = buildRequest();
            dto.setQuantityRequested(BigDecimal.valueOf(5));
            dto.setQuantityDispensed(BigDecimal.TEN);

            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("cannot exceed");
        }

        @Test
        @DisplayName("should reject when prescription hospital != active hospital")
        void shouldRejectCrossHospital() {
            Hospital other = new Hospital();
            other.setId(UUID.randomUUID());
            prescription.setHospital(other);

            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));

            DispenseRequestDTO dto = buildRequest();
            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(ResourceNotFoundException.class);
        }

        @Test
        @DisplayName("should reject when dto.patientId != prescription.patient")
        void shouldRejectPatientMismatch() {
            DispenseRequestDTO dto = buildRequest();
            dto.setPatientId(UUID.randomUUID());

            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));

            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("patient does not match");
        }

        @Test
        @DisplayName("should reject when verifiedBy != authenticated user")
        void shouldRejectVerifierMismatch() {
            DispenseRequestDTO dto = buildRequest();
            dto.setVerifiedBy(UUID.randomUUID());

            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));

            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("verifier must be the signed-in user");
        }

        @Test
        @DisplayName("should reject when stockLot belongs to another pharmacy")
        void shouldRejectStockLotFromOtherPharmacy() {
            Pharmacy otherPharmacy = Pharmacy.builder().hospital(hospital).build();
            otherPharmacy.setId(UUID.randomUUID());
            inventoryItem.setPharmacy(otherPharmacy);
            DispenseRequestDTO dto = buildRequest();
            dto.setStockLotId(stockLotId);

            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));

            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("does not belong");
        }
    }

    @Nested
    @DisplayName("listByPatient / listByPharmacy / getWorkQueue")
    class ListAndQueue {

        @Test
        @DisplayName("listByPatient should map dispenses in scope")
        void listByPatientShouldMap() {
            Pageable pageable = PageRequest.of(0, 20);
            Dispense d = buildDispense(DispenseStatus.COMPLETED);
            DispenseResponseDTO dto = DispenseResponseDTO.builder().id(dispenseId).build();

            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(dispenseRepository.findByPatientId(patientId, pageable))
                    .thenReturn(new PageImpl<>(List.of(d)));
            when(dispenseMapper.toResponseDTO(d)).thenReturn(dto);

            Page<DispenseResponseDTO> result = service.listByPatient(patientId, pageable);
            assertThat(result.getContent()).hasSize(1);
        }

        @Test
        @DisplayName("listByPharmacy should enforce scope and map")
        void listByPharmacyShouldMap() {
            Pageable pageable = PageRequest.of(0, 20);
            Dispense d = buildDispense(DispenseStatus.COMPLETED);
            DispenseResponseDTO dto = DispenseResponseDTO.builder().id(dispenseId).build();

            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(dispenseRepository.findByPharmacyId(pharmacyId, pageable))
                    .thenReturn(new PageImpl<>(List.of(d)));
            when(dispenseMapper.toResponseDTO(d)).thenReturn(dto);

            Page<DispenseResponseDTO> result = service.listByPharmacy(pharmacyId, pageable);
            assertThat(result.getContent()).hasSize(1);
        }

        /**
         * QA D843: BILLING_A opened /pharmacy/checkout and dispense e9a33ec4,
         * paid 3 600 F CFA cash, was still listed with nothing saying so. The
         * list the checkout reads says which rows are paid, in one query.
         */
        @Test
        @DisplayName("listByPharmacy marks the rows that already carry a posted payment (D843)")
        void listByPharmacyMarksPaidRows_D843() {
            Pageable pageable = PageRequest.of(0, 50);
            Dispense paidFill = buildDispense(DispenseStatus.COMPLETED);
            Dispense openFill = buildDispense(DispenseStatus.COMPLETED);
            openFill.setId(UUID.randomUUID());
            DispenseResponseDTO paidDto = DispenseResponseDTO.builder().id(paidFill.getId()).build();
            DispenseResponseDTO openDto = DispenseResponseDTO.builder().id(openFill.getId()).build();

            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(dispenseRepository.findByPharmacyId(pharmacyId, pageable))
                    .thenReturn(new PageImpl<>(List.of(paidFill, openFill)));
            when(dispenseMapper.toResponseDTO(paidFill)).thenReturn(paidDto);
            when(dispenseMapper.toResponseDTO(openFill)).thenReturn(openDto);
            when(paymentRepository.findPaidDispenseIds(List.of(paidFill.getId(), openFill.getId())))
                    .thenReturn(List.of(paidFill.getId()));

            Page<DispenseResponseDTO> result = service.listByPharmacy(pharmacyId, pageable);

            assertThat(result.getContent()).extracting(DispenseResponseDTO::getPaid).containsExactly(true, false);
        }

        @Test
        @DisplayName("review of #1408: the checkout's list offers a paid fill a top-up only while its patient owes more")
        void reviewOf1408_listOffersATopUp() {
            Pageable pageable = PageRequest.of(0, 50);
            Dispense shortFill = buildDispense(DispenseStatus.COMPLETED);
            shortFill.setMedicationCatalogItem(catalogItem);
            Dispense wholeFill = buildDispense(DispenseStatus.COMPLETED);
            wholeFill.setId(UUID.randomUUID());
            wholeFill.setMedicationCatalogItem(catalogItem);
            inventoryItem.setUnitPrice(new BigDecimal("100"));
            inventoryItem.setFreeOfChargeReason(null);
            when(inventoryItemRepository.findByPharmacyIdAndMedicationCatalogItemId(pharmacyId, catalogItem.getId()))
                    .thenReturn(Optional.of(inventoryItem));
            FillCoverShare cover = mock(FillCoverShare.class);
            service.setFillCoverShare(cover);
            // The claim was rejected: the insurer pays nothing of the 1 000 now; 250 was paid.
            when(cover.insurerShare(shortFill, hospitalId)).thenReturn(BigDecimal.ZERO);
            DispenseResponseDTO shortDto = DispenseResponseDTO.builder().id(shortFill.getId()).build();
            DispenseResponseDTO wholeDto = DispenseResponseDTO.builder().id(wholeFill.getId()).build();
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(dispenseRepository.findByPharmacyId(pharmacyId, pageable))
                    .thenReturn(new PageImpl<>(List.of(shortFill, wholeFill)));
            when(dispenseMapper.toResponseDTO(shortFill)).thenReturn(shortDto);
            when(dispenseMapper.toResponseDTO(wholeFill)).thenReturn(wholeDto);
            when(paymentRepository.findPaidDispenseIds(List.of(shortFill.getId(), wholeFill.getId())))
                    .thenReturn(List.of(shortFill.getId(), wholeFill.getId()));
            when(paymentRepository.sumPostedByDispense(any())).thenReturn(List.of(
                    new Object[] {shortFill.getId(), new BigDecimal("250")},
                    new Object[] {wholeFill.getId(), new BigDecimal("1000")}));

            List<DispenseResponseDTO> rows = service.listByPharmacy(pharmacyId, pageable).getContent();

            assertThat(rows.get(0).getPatientDueAmount()).isEqualByComparingTo("750");
            assertThat(rows.get(0).getChargeAmount()).isEqualByComparingTo("1000");
            // A fill paid whole is never priced again: no share is read for it.
            assertThat(rows.get(1).getPatientDueAmount()).isNull();
            verify(cover, never()).insurerShare(eq(wholeFill), any());
        }

        @Test
        @DisplayName("getWorkQueue should return mapped DTOs")
        void getWorkQueueShouldMap() {
            Pageable pageable = PageRequest.of(0, 20);
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findWorkQueue(
                    eq(hospitalId), any(), eq(pageable)))
                    .thenReturn(new PageImpl<>(List.of(prescription)));

            Page<com.example.hms.payload.dto.pharmacy.WorkQueuePrescriptionDTO> result =
                    service.getWorkQueue(pageable);
            assertThat(result.getContent()).hasSize(1);
            assertThat(result.getContent().get(0).getId()).isEqualTo(prescriptionId);
            assertThat(result.getContent().get(0).getPatient().getId()).isEqualTo(patientId);
            assertThat(result.getContent().get(0).isNeedsAttention()).isFalse();
            assertThat(result.getContent().get(0).getAttentionReason()).isNull();
        }

        @Test
        @DisplayName("G3/G13: the queue asks for the dead-end statuses and flags them as needing attention")
        void getWorkQueueListsDeadEndStatusesWithNeedsAttention() {
            Pageable pageable = PageRequest.of(0, 20);
            Prescription backOrdered = new Prescription();
            backOrdered.setId(UUID.randomUUID());
            backOrdered.setStatus(PrescriptionStatus.PENDING_STOCK);
            backOrdered.setMedicationName("Amoxicillin");
            Prescription refused = new Prescription();
            refused.setId(UUID.randomUUID());
            refused.setStatus(PrescriptionStatus.PARTNER_REJECTED);
            refused.setPharmacyName("Pharmacie du Marché");
            Prescription answered = new Prescription();
            answered.setId(UUID.randomUUID());
            answered.setStatus(PrescriptionStatus.SIGNED);
            answered.setClarificationResolvedAt(java.time.LocalDateTime.now(FIXED_CLOCK));

            @SuppressWarnings("unchecked")
            org.mockito.ArgumentCaptor<List<PrescriptionStatus>> asked =
                    org.mockito.ArgumentCaptor.forClass(List.class);
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findWorkQueue(
                    eq(hospitalId), asked.capture(), eq(pageable)))
                    .thenReturn(new PageImpl<>(List.of(backOrdered, refused, answered)));

            List<com.example.hms.payload.dto.pharmacy.WorkQueuePrescriptionDTO> rows =
                    service.getWorkQueue(pageable).getContent();

            // The queue lists more than it may dispense: an order sitting with
            // a partner that accepted it is on the screen (flagged) but is
            // not fillable until a no-show is recorded.
            assertThat(asked.getValue()).contains(PrescriptionStatus.PENDING_STOCK,
                    PrescriptionStatus.PARTNER_REJECTED, PrescriptionStatus.PARTNER_ACCEPTED)
                    .doesNotContain(PrescriptionStatus.PENDING_CLARIFICATION);
            assertThat(DispenseServiceImpl.DISPENSABLE_STATUSES)
                    .doesNotContain(PrescriptionStatus.PARTNER_ACCEPTED);
            assertThat(rows).extracting(
                    com.example.hms.payload.dto.pharmacy.WorkQueuePrescriptionDTO::isNeedsAttention)
                    .containsExactly(true, true, true);
            assertThat(rows).extracting(
                    com.example.hms.payload.dto.pharmacy.WorkQueuePrescriptionDTO::getAttentionReason)
                    .containsExactly("PENDING_STOCK", "PARTNER_REJECTED", "CLARIFICATION_RESOLVED");
            assertThat(rows.get(1).getPharmacyName()).isEqualTo("Pharmacie du Marché");
        }

        @Test
        @DisplayName("an order whose SMS dispatch failed is on the queue, flagged, and fillable at the counter")
        void transmissionFailedIsQueuedFlaggedAndDispensable() {
            Pageable pageable = PageRequest.of(0, 20);
            Prescription failed = new Prescription();
            failed.setId(UUID.randomUUID());
            failed.setStatus(PrescriptionStatus.TRANSMISSION_FAILED);

            @SuppressWarnings("unchecked")
            org.mockito.ArgumentCaptor<List<PrescriptionStatus>> asked =
                    org.mockito.ArgumentCaptor.forClass(List.class);
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findWorkQueue(
                    eq(hospitalId), asked.capture(), eq(pageable)))
                    .thenReturn(new PageImpl<>(List.of(failed)));

            List<com.example.hms.payload.dto.pharmacy.WorkQueuePrescriptionDTO> rows =
                    service.getWorkQueue(pageable).getContent();

            assertThat(asked.getValue()).contains(PrescriptionStatus.TRANSMISSION_FAILED);
            assertThat(DispenseServiceImpl.DISPENSABLE_STATUSES).contains(PrescriptionStatus.TRANSMISSION_FAILED);
            assertThat(rows).singleElement().satisfies(row -> {
                assertThat(row.isNeedsAttention()).isTrue();
                assertThat(row.getAttentionReason()).isEqualTo("TRANSMISSION_FAILED");
            });
        }

        @Test
        @DisplayName("a partial fill keeps the queue cue while the supplier order is still outstanding")
        void outstandingBackOrderKeepsNeedsAttention() {
            Pageable pageable = PageRequest.of(0, 20);
            Prescription partiallyFilled = new Prescription();
            partiallyFilled.setId(UUID.randomUUID());
            partiallyFilled.setStatus(PrescriptionStatus.PARTIALLY_FILLED);
            com.example.hms.model.pharmacy.PrescriptionRoutingDecision backOrder =
                    com.example.hms.model.pharmacy.PrescriptionRoutingDecision.builder()
                            .prescription(partiallyFilled)
                            .routingType(com.example.hms.enums.RoutingType.BACKORDER)
                            .status(com.example.hms.enums.RoutingDecisionStatus.PENDING)
                            .decidedAt(java.time.LocalDateTime.now(FIXED_CLOCK))
                            .build();
            backOrder.setId(UUID.randomUUID());

            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findWorkQueue(eq(hospitalId), any(), eq(pageable)))
                    .thenReturn(new PageImpl<>(List.of(partiallyFilled)));
            when(routingDecisionRepository.findByPrescription_IdInOrderByDecidedAtDesc(any()))
                    .thenReturn(List.of(backOrder));

            com.example.hms.payload.dto.pharmacy.WorkQueuePrescriptionDTO row =
                    service.getWorkQueue(pageable).getContent().get(0);

            assertThat(row.isNeedsAttention()).isTrue();
            assertThat(row.getAttentionReason()).isEqualTo("BACK_ORDER_OUTSTANDING");
        }

        @Test
        @DisplayName("a completed back order no longer flags the row")
        void completedBackOrderClearsTheCue() {
            Pageable pageable = PageRequest.of(0, 20);
            Prescription filled = new Prescription();
            filled.setId(UUID.randomUUID());
            filled.setStatus(PrescriptionStatus.PARTIALLY_FILLED);
            com.example.hms.model.pharmacy.PrescriptionRoutingDecision backOrder =
                    com.example.hms.model.pharmacy.PrescriptionRoutingDecision.builder()
                            .prescription(filled)
                            .routingType(com.example.hms.enums.RoutingType.BACKORDER)
                            .status(com.example.hms.enums.RoutingDecisionStatus.COMPLETED)
                            .decidedAt(java.time.LocalDateTime.now(FIXED_CLOCK))
                            .build();
            backOrder.setId(UUID.randomUUID());

            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findWorkQueue(eq(hospitalId), any(), eq(pageable)))
                    .thenReturn(new PageImpl<>(List.of(filled)));
            when(routingDecisionRepository.findByPrescription_IdInOrderByDecidedAtDesc(any()))
                    .thenReturn(List.of(backOrder));

            com.example.hms.payload.dto.pharmacy.WorkQueuePrescriptionDTO row =
                    service.getWorkQueue(pageable).getContent().get(0);

            assertThat(row.isNeedsAttention()).isFalse();
        }

        @Test
        @DisplayName("CLARIFICATION_RESOLVED is flagged only until the pharmacy acts on the answer")
        void clarificationResolvedFlagClearsAfterTheNextPharmacyAction() {
            Pageable pageable = PageRequest.of(0, 20);
            java.time.LocalDateTime resolvedAt = java.time.LocalDateTime.now(FIXED_CLOCK);
            Prescription justAnswered = new Prescription();
            justAnswered.setId(UUID.randomUUID());
            justAnswered.setStatus(PrescriptionStatus.SIGNED);
            justAnswered.setClarificationResolvedAt(resolvedAt);
            Prescription actedOn = new Prescription();
            actedOn.setId(UUID.randomUUID());
            actedOn.setStatus(PrescriptionStatus.PARTIALLY_FILLED);
            actedOn.setClarificationResolvedAt(resolvedAt);
            Dispense later = buildDispense(DispenseStatus.PARTIAL);
            later.setPrescription(actedOn);
            later.setDispensedAt(resolvedAt.plusHours(1));

            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findWorkQueue(eq(hospitalId), any(), eq(pageable)))
                    .thenReturn(new PageImpl<>(List.of(justAnswered, actedOn)));
            when(dispenseRepository.findByPrescription_IdInAndStatusNotOrderByDispensedAtDesc(
                    any(), eq(DispenseStatus.CANCELLED))).thenReturn(List.of(later));

            List<com.example.hms.payload.dto.pharmacy.WorkQueuePrescriptionDTO> rows =
                    service.getWorkQueue(pageable).getContent();

            assertThat(rows.get(0).getAttentionReason()).isEqualTo("CLARIFICATION_RESOLVED");
            assertThat(rows.get(1).isNeedsAttention()).isFalse();
            assertThat(rows.get(1).getAttentionReason()).isNull();
        }

        @Test
        @DisplayName("an answer on a PENDING_STOCK row is reported although the status wins the reason")
        void clarificationAnswerSurvivesTheAttentionPrecedence() {
            Pageable pageable = PageRequest.of(0, 20);
            java.time.LocalDateTime resolvedAt = java.time.LocalDateTime.now(FIXED_CLOCK);
            Prescription answeredOnBackOrder = new Prescription();
            answeredOnBackOrder.setId(UUID.randomUUID());
            // resolveClarification restores the status the question was asked
            // from, so this is exactly what the pharmacist sees come back.
            answeredOnBackOrder.setStatus(PrescriptionStatus.PENDING_STOCK);
            answeredOnBackOrder.setClarificationResolvedAt(resolvedAt);
            Prescription plain = new Prescription();
            plain.setId(UUID.randomUUID());
            plain.setStatus(PrescriptionStatus.SIGNED);

            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findWorkQueue(eq(hospitalId), any(), eq(pageable)))
                    .thenReturn(new PageImpl<>(List.of(answeredOnBackOrder, plain)));

            List<com.example.hms.payload.dto.pharmacy.WorkQueuePrescriptionDTO> rows =
                    service.getWorkQueue(pageable).getContent();

            // The single attentionReason still reports the status, by
            // precedence — and the answer is no longer invisible next to it.
            assertThat(rows.get(0).getAttentionReason()).isEqualTo("PENDING_STOCK");
            assertThat(rows.get(0).getClarificationResolvedAt()).isEqualTo(resolvedAt);
            assertThat(rows.get(1).getClarificationResolvedAt()).isNull();
        }

        @Test
        @DisplayName("the answer cue clears once the pharmacy has acted on it")
        void clarificationAnswerCueClearsAfterAPharmacyAction() {
            Pageable pageable = PageRequest.of(0, 20);
            java.time.LocalDateTime resolvedAt = java.time.LocalDateTime.now(FIXED_CLOCK);
            Prescription actedOn = new Prescription();
            actedOn.setId(UUID.randomUUID());
            actedOn.setStatus(PrescriptionStatus.PARTIALLY_FILLED);
            actedOn.setClarificationResolvedAt(resolvedAt);
            Dispense later = buildDispense(DispenseStatus.PARTIAL);
            later.setPrescription(actedOn);
            later.setDispensedAt(resolvedAt.plusHours(1));

            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findWorkQueue(eq(hospitalId), any(), eq(pageable)))
                    .thenReturn(new PageImpl<>(List.of(actedOn)));
            when(dispenseRepository.findByPrescription_IdInAndStatusNotOrderByDispensedAtDesc(
                    any(), eq(DispenseStatus.CANCELLED))).thenReturn(List.of(later));

            assertThat(service.getWorkQueue(pageable).getContent().get(0).getClarificationResolvedAt())
                    .isNull();
        }

        @Test
        @DisplayName("a PARTNER_REJECTED row groups in-house and names the partner that refused it")
        void partnerRejectedRowNamesTheRefusingPartner() {
            Pageable pageable = PageRequest.of(0, 20);
            Prescription refused = new Prescription();
            refused.setId(UUID.randomUUID());
            refused.setStatus(PrescriptionStatus.PARTNER_REJECTED);
            Pharmacy partner = Pharmacy.builder().hospital(hospital).name("Pharmacie du Marché").build();
            partner.setId(UUID.randomUUID());
            com.example.hms.model.pharmacy.PrescriptionRoutingDecision refusal =
                    com.example.hms.model.pharmacy.PrescriptionRoutingDecision.builder()
                            .prescription(refused)
                            .targetPharmacy(partner)
                            .routingType(com.example.hms.enums.RoutingType.PARTNER)
                            .status(com.example.hms.enums.RoutingDecisionStatus.REJECTED)
                            .decidedAt(java.time.LocalDateTime.now(FIXED_CLOCK))
                            .build();
            refusal.setId(UUID.randomUUID());

            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findWorkQueue(eq(hospitalId), any(), eq(pageable)))
                    .thenReturn(new PageImpl<>(List.of(refused)));
            when(routingDecisionRepository.findByPrescription_IdInOrderByDecidedAtDesc(any()))
                    .thenReturn(List.of(refusal));

            com.example.hms.payload.dto.pharmacy.WorkQueuePrescriptionDTO row =
                    service.getWorkQueue(pageable).getContent().get(0);

            assertThat(row.getPharmacyName()).isNull();
            assertThat(row.getLastRefusedBy()).isEqualTo("Pharmacie du Marché");
            assertThat(row.getAttentionReason()).isEqualTo("PARTNER_REJECTED");
        }
    }

    /**
     * Roadmap row 4 / T-68 — offline dispense queue replay path.
     *
     * <p>The contract under test: when the same {@code idempotencyKey} is
     * POSTed twice (the second POST being the offline-queue replay after
     * connectivity returns), the second call must return the existing
     * DispenseResponseDTO and skip every side-effect — no second stock
     * decrement, no second audit, no second SMS, no validation re-run.
     *
     * <p>We deliberately do NOT stub any of the validation collaborators
     * (prescription/patient/pharmacy lookups, RoleValidator, CDS check,
     * stock-lot consume) on the replay path. If the implementation were
     * to fall through to the create branch, Mockito would throw on the
     * unstubbed strict-stubs and the test would surface the regression.
     */
    @Nested
    @DisplayName("createDispense — idempotency (T-68)")
    class CreateDispenseIdempotency {

        private static final String KEY = "user-001-rx-002-2026-05-10T13:45:30.123456789Z";

        @Test
        @DisplayName("replay with known key returns existing dispense and skips all side-effects")
        void replayReturnsExistingAndSkipsSideEffects() {
            DispenseRequestDTO replay = buildRequest();
            replay.setIdempotencyKey(KEY);

            Dispense existing = buildDispense(DispenseStatus.COMPLETED);
            DispenseResponseDTO existingDto = DispenseResponseDTO.builder()
                    .id(dispenseId).medicationName("Amoxicillin").status("COMPLETED").build();

            when(dispenseRepository.findByIdempotencyKey(KEY)).thenReturn(Optional.of(existing));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(dispenseRepository.findHospitalIdById(dispenseId)).thenReturn(Optional.of(hospitalId));
            when(dispenseMapper.toResponseDTO(existing)).thenReturn(existingDto);

            DispenseResponseDTO result = service.createDispense(replay);

            assertThat(result).isSameAs(existingDto);
            // No write, no stock decrement, no audit, no SMS — the create
            // branch is fully short-circuited.
            verify(dispenseRepository, never()).save(any());
            verify(prescriptionRepository, never()).save(any());
            verify(stockLotRepository, never()).save(any());
            verify(support, never()).notifyDispensed(any(), any(), any());
            verify(auditEventLogService, never()).logEvent(any());
        }

        @Test
        @DisplayName("#825 finding 4: a key that names another hospital's dispense answers as a missing one")
        void replayOfAnotherHospitalsKeyIsNotFound() {
            DispenseRequestDTO replay = buildRequest();
            replay.setIdempotencyKey(KEY);
            Dispense foreign = buildDispense(DispenseStatus.COMPLETED);
            when(dispenseRepository.findByIdempotencyKey(KEY)).thenReturn(Optional.of(foreign));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(dispenseRepository.findHospitalIdById(dispenseId)).thenReturn(Optional.of(UUID.randomUUID()));

            assertThatThrownBy(() -> service.createDispense(replay))
                    .isInstanceOf(ResourceNotFoundException.class);
            assertThatThrownBy(() -> service.markReadyForCollection(replay))
                    .isInstanceOf(ResourceNotFoundException.class);
            verify(dispenseMapper, never()).toResponseDTO(any());
        }

        @Test
        @DisplayName("#825 finding 4: a global-view caller gets no replay either")
        void replayWithoutAHospitalIsNotFound() {
            DispenseRequestDTO replay = buildRequest();
            replay.setIdempotencyKey(KEY);
            when(dispenseRepository.findByIdempotencyKey(KEY)).thenReturn(Optional.of(buildDispense(DispenseStatus.COMPLETED)));
            when(roleValidator.requireActiveHospitalId()).thenReturn(null);
            when(dispenseRepository.findHospitalIdById(dispenseId)).thenReturn(Optional.of(hospitalId));

            assertThatThrownBy(() -> service.createDispense(replay))
                    .isInstanceOf(ResourceNotFoundException.class);
            verify(dispenseMapper, never()).toResponseDTO(any());
        }

        @Test
        @DisplayName("blank idempotency key falls through to the normal create path")
        void blankKeyFallsThroughToCreate() {
            DispenseRequestDTO dto = buildRequest();
            dto.setIdempotencyKey("   ");
            Dispense entity = buildDispense(DispenseStatus.COMPLETED);
            DispenseResponseDTO responseDTO = DispenseResponseDTO.builder()
                    .id(dispenseId).medicationName("Amoxicillin").status("COMPLETED").build();

            // The replay lookup must NOT be consulted for a blank key — that's
            // wasted IO. Verified via never() below.
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(dispenseMapper.toEntity(eq(dto), any())).thenReturn(entity);
            when(dispenseRepository.save(any(Dispense.class))).thenReturn(entity);
            when(dispenseRepository.sumQuantityDispensedForPrescription(prescriptionId, DispenseRepository.NOT_A_FILL))
                    .thenReturn(BigDecimal.TEN);
            when(prescriptionRepository.save(any(Prescription.class))).thenReturn(prescription);
            when(dispenseMapper.toResponseDTO(entity)).thenReturn(responseDTO);
            when(roleValidator.getCurrentUserId()).thenReturn(userId);

            service.createDispense(dto);

            verify(dispenseRepository, never()).findByIdempotencyKey(any());
            verify(dispenseRepository).save(any(Dispense.class));
        }

        @Test
        @DisplayName("unknown key falls through to create — second POST persists with the key")
        void unknownKeyCreatesNewRow() {
            DispenseRequestDTO dto = buildRequest();
            dto.setIdempotencyKey(KEY);
            Dispense entity = buildDispense(DispenseStatus.COMPLETED);
            DispenseResponseDTO responseDTO = DispenseResponseDTO.builder()
                    .id(dispenseId).status("COMPLETED").build();

            when(dispenseRepository.findByIdempotencyKey(KEY)).thenReturn(Optional.empty());
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(dispenseMapper.toEntity(eq(dto), any())).thenReturn(entity);
            when(dispenseRepository.save(any(Dispense.class))).thenReturn(entity);
            when(dispenseRepository.sumQuantityDispensedForPrescription(prescriptionId, DispenseRepository.NOT_A_FILL))
                    .thenReturn(BigDecimal.TEN);
            when(prescriptionRepository.save(any(Prescription.class))).thenReturn(prescription);
            when(dispenseMapper.toResponseDTO(entity)).thenReturn(responseDTO);
            when(roleValidator.getCurrentUserId()).thenReturn(userId);

            service.createDispense(dto);

            verify(dispenseRepository).findByIdempotencyKey(KEY);
            verify(dispenseRepository).save(any(Dispense.class));
        }

        @Test
        @DisplayName("race recovery: V94 unique violation on save → re-lookup returns winning DTO")
        void racingWriteRecoversByLookingUpWinner() {
            // Concurrency model: this thread's pre-check returns empty (the
            // racing tx has not committed yet). The save then throws because
            // the racing tx committed in between. The implementation must
            // catch DataIntegrityViolationException and re-look up — the
            // winner is now visible — and return that DTO instead of
            // bubbling a 500.
            DispenseRequestDTO racing = buildRequest();
            racing.setIdempotencyKey(KEY);

            Dispense winner = buildDispense(DispenseStatus.COMPLETED);
            DispenseResponseDTO winnerDto = DispenseResponseDTO.builder()
                    .id(dispenseId).medicationName("Amoxicillin").status("COMPLETED").build();

            // First lookup (pre-check) sees empty; second lookup (post-rollback
            // race recovery) sees the winning row.
            when(dispenseRepository.findByIdempotencyKey(KEY))
                    .thenReturn(Optional.empty())
                    .thenReturn(Optional.of(winner));

            // Stub everything the create branch touches, up to and including
            // the save() that explodes. Spring would normally roll back the
            // tx here; in this unit test there is no real tx to roll back —
            // we only need to verify the catch-and-recover path.
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(dispenseMapper.toEntity(eq(racing), any())).thenReturn(buildDispense(DispenseStatus.COMPLETED));
            when(dispenseRepository.save(any(Dispense.class)))
                    .thenThrow(new org.springframework.dao.DataIntegrityViolationException(
                            "duplicate key value violates unique constraint \"uq_disp_idempotency_key\""));
            when(dispenseMapper.toResponseDTO(winner)).thenReturn(winnerDto);
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(dispenseRepository.findHospitalIdById(dispenseId)).thenReturn(Optional.of(hospitalId));

            DispenseResponseDTO result = service.createDispense(racing);

            assertThat(result).isSameAs(winnerDto);
            // Both lookups happened (pre-check + post-violation recovery).
            verify(dispenseRepository, org.mockito.Mockito.times(2)).findByIdempotencyKey(KEY);
            // We ATTEMPTED to save — that's how we discovered the race.
            verify(dispenseRepository).save(any(Dispense.class));
            // No prescription save / SMS / audit got committed because the
            // tx (in production) would have rolled back. Mockito verifies
            // we never reached those code paths after the violation.
            verify(prescriptionRepository, never()).save(any(Prescription.class));
            verify(support, never()).notifyDispensed(any(), any(), any());
            verify(auditEventLogService, never()).logEvent(any());
        }

        @Test
        @DisplayName("race recovery: violation with no recoverable winner → original exception bubbles")
        void racingWriteWithNoWinnerRethrowsViolation() {
            // Defensive case: V94 unique-index violation but the second
            // lookup still finds nothing (should not happen — the constraint
            // exists precisely because somebody won — but be honest about
            // the failure rather than silently returning null).
            DispenseRequestDTO racing = buildRequest();
            racing.setIdempotencyKey(KEY);

            when(dispenseRepository.findByIdempotencyKey(KEY))
                    .thenReturn(Optional.empty())
                    .thenReturn(Optional.empty());
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(dispenseMapper.toEntity(eq(racing), any())).thenReturn(buildDispense(DispenseStatus.COMPLETED));
            when(dispenseRepository.save(any(Dispense.class)))
                    .thenThrow(new org.springframework.dao.DataIntegrityViolationException("constraint violation"));
            when(roleValidator.getCurrentUserId()).thenReturn(userId);

            assertThatThrownBy(() -> service.createDispense(racing))
                    .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        }
    }

    /**
     * Tier 2 item 34 — the counter-side gate, tested through the service
     * rather than only against the rule class, because what matters here is
     * that a refusal happens BEFORE stock moves. The rule returning
     * "expired" is worth nothing if the shelf has already been decremented
     * by the time anybody reads it.
     */
    @Nested
    @DisplayName("dispense-time verification")
    class DispenseVerification {

        /** Everything a create needs up to the point verification runs. */
        private void stubUpToVerification() {
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
        }

        /** The rest, for the paths that are expected to succeed. */
        private void stubThroughSave(DispenseRequestDTO dto, Dispense entity) {
            DispenseResponseDTO responseDTO = DispenseResponseDTO.builder()
                    .id(dispenseId).status("COMPLETED").build();
            when(dispenseMapper.toEntity(eq(dto), any())).thenReturn(entity);
            when(dispenseRepository.save(any(Dispense.class))).thenReturn(entity);
            when(dispenseRepository.sumQuantityDispensedForPrescription(prescriptionId, DispenseRepository.NOT_A_FILL))
                    .thenReturn(BigDecimal.TEN);
            when(prescriptionRepository.save(any())).thenReturn(prescription);
            when(dispenseMapper.toResponseDTO(entity)).thenReturn(responseDTO);
        }

        @Test
        @DisplayName("expired stock is refused and the shelf is left alone")
        void expiredStockIsRefusedWithoutDecrementingAnything() {
            // The defect this closes: expiry_date was written at goods-in and
            // read by NOTHING. findAvailableLotsByFEFO filters it; the
            // dispense path called findById and went straight past.
            stockLot.setExpiryDate(TODAY.minusDays(1));
            DispenseRequestDTO dto = buildRequest();
            dto.setStockLotId(stockLotId);
            stubUpToVerification();

            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("expired on");

            // The whole point of splitting load from consume.
            assertThat(stockLot.getRemainingQuantity()).isEqualByComparingTo(BigDecimal.valueOf(50));
            assertThat(inventoryItem.getQuantityOnHand()).isEqualByComparingTo(BigDecimal.valueOf(100));
            verify(stockLotRepository, never()).save(any());
            verify(inventoryItemRepository, never()).save(any());
            verify(stockTransactionRepository, never()).save(any());
            verify(dispenseRepository, never()).save(any());
        }

        @Test
        @DisplayName("a lot of the wrong drug is refused")
        void aLotOfTheWrongDrugIsRefused() {
            catalogItem.setGenericName("Methotrexate");
            catalogItem.setNameFr("Methotrexate");
            DispenseRequestDTO dto = buildRequest();
            dto.setStockLotId(stockLotId);
            stubUpToVerification();

            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("Methotrexate")
                    .hasMessageContaining("Amoxicillin")
                    .hasMessageNotContaining("%s");

            verify(stockLotRepository, never()).save(any());
        }

        /** QA D3940: the order is written from its own catalogue item, the lot's item is {@code catalogItem}. */
        private MedicationCatalogItem prescribe(String nameFr, String atc, String generic, String form,
                                                String strength) {
            MedicationCatalogItem prescribed = new MedicationCatalogItem();
            prescribed.setId(UUID.randomUUID());
            prescribed.setNameFr(nameFr);
            prescribed.setGenericName(generic);
            prescribed.setAtcCode(atc);
            prescribed.setForm(form);
            prescribed.setStrength(strength);
            prescribed.setStrengthUnit("mg");
            prescription.setMedicationCatalogItemId(prescribed.getId());
            prescription.setMedicationName(nameFr);
            doReturn(prescribed).when(dispenseVerificationService).prescribedItemOf(any());
            return prescribed;
        }

        private void lotIs(String nameFr, String atc, String generic, String form, String strength) {
            catalogItem.setNameFr(nameFr);
            catalogItem.setGenericName(generic);
            catalogItem.setAtcCode(atc);
            catalogItem.setForm(form);
            catalogItem.setStrength(strength);
            catalogItem.setStrengthUnit("mg");
        }

        private void assertNothingMoved() {
            assertThat(stockLot.getRemainingQuantity()).isEqualByComparingTo(BigDecimal.valueOf(50));
            verify(stockLotRepository, never()).decrementRemaining(any(), any(), any());
            verify(dispenseRepository, never()).save(any(Dispense.class));
        }

        @Test
        @DisplayName("QA D3940: a substitute (same ingredient and strength, another form) IS allowed as a recorded substitution")
        void aRecordedSubstitutionCarriesTheDrugCheck() {
            // Capsules out of stock, tablets of the same molecule and strength:
            // one unit is one prescribed unit, so the quantity is dose-equivalent.
            prescribe("Amoxicilline 500 mg gélule", "J01CA04", "Amoxicillin", "CAPSULE", "500");
            lotIs("Amoxicilline 500 mg comprimé", "J01CA04", "Amoxicillin", "TABLET", "500");
            DispenseRequestDTO dto = buildRequest();
            dto.setStockLotId(stockLotId);
            dto.setSubstitution(true);
            dto.setSubstitutionReason("Prescribed brand out of stock");
            Dispense entity = buildDispense(DispenseStatus.COMPLETED);
            stubUpToVerification();
            stubThroughSave(dto, entity);

            service.createDispense(dto);

            assertThat(entity.getVerificationStatus())
                    .isEqualTo(DispenseVerificationStatus.OVERRIDDEN);
            assertThat(entity.getVerificationOverrides()).contains("DRUG");
            assertThat(entity.getVerificationOverrideReason()).isEqualTo("Prescribed brand out of stock");
            assertThat(stockLot.getRemainingQuantity()).isEqualByComparingTo(BigDecimal.valueOf(40));
            // The fill is named after what left the shelf, not what the client sent.
            assertThat(dto.getMedicationName()).isEqualTo("Amoxicilline 500 mg comprimé");
        }

        /** R116-P5-03: the order is in tablets, the stock in {@code lotUnit}; the fill names {@code fillUnit}. */
        private DispenseRequestDTO tabletFill(String lotUnit, String fillUnit) {
            prescription.setQuantityUnit("comprimé");
            stockLot.getInventoryItem().setUnit(lotUnit);
            DispenseRequestDTO dto = buildRequest();
            dto.setStockLotId(stockLotId);
            dto.setUnit(fillUnit);
            stubUpToVerification();
            return dto;
        }

        @Test
        @DisplayName("R116-P5-03: a blister lot is not taken one blister per tablet, whatever unit the fill names")
        void aBlisterLotIsNotTakenForTablets() {
            for (String fillUnit : List.of("comprimé", "plaquette")) {
                DispenseRequestDTO dto = tabletFill("plaquette", fillUnit);
                dto.setSubstitution(true);
                dto.setSubstitutionReason("Rupture");

                assertThatThrownBy(() -> service.createDispense(dto)).as(fillUnit)
                        .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                        .hasFieldOrPropertyWithValue("messageKey", "pharmacy.dispense.unitPack");
                assertNothingMoved();
            }
        }

        @Test
        @DisplayName("R116-P5-03: a sachet leaves for a tablet order with a recorded reason, never without")
        void aSachetLeavesForATabletAsARecordedSubstitution() {
            lotIs("Paracétamol 500 mg", "N02BE01", "Paracétamol", "POWDER", "500");
            prescription.setMedicationCode(null);
            prescription.setMedicationName("Paracétamol 500 mg comprimé");
            DispenseRequestDTO dto = tabletFill("sachet", "comprimé");
            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                    .hasFieldOrPropertyWithValue("messageKey", "pharmacy.dispense.unitSubstitution");
            assertNothingMoved();

            dto.setSubstitution(true);
            dto.setSubstitutionReason("Comprimés en rupture");
            Dispense entity = buildDispense(DispenseStatus.COMPLETED);
            stubThroughSave(dto, entity);
            service.createDispense(dto);
            assertThat(stockLot.getRemainingQuantity()).isEqualByComparingTo(BigDecimal.valueOf(40));
        }

        @Test
        @DisplayName("review of #1777: an order that states no strength is not filled from a sachet, a reason or not")
        void aSachetNeedsAStrengthTheOrderStates() {
            lotIs("Paracétamol 500 mg", "N02BE01", "Paracétamol", "POWDER", "500");
            DispenseRequestDTO dto = tabletFill("sachet", "comprimé");
            prescription.setMedicationCatalogItemId(null);
            prescription.setMedicationCode(null);
            prescription.setMedicationName("Paracétamol");
            prescription.setMedicationDisplayName(null);
            dto.setSubstitution(true);
            dto.setSubstitutionReason("Comprimés en rupture");

            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                    .hasFieldOrPropertyWithValue("messageKey", "pharmacy.dispense.substituteStrength");
            assertNothingMoved();
        }

        private DispenseRequestDTO blisterOrderOnTabletStock(String fillUnit) {
            DispenseRequestDTO dto = tabletFill("comprimé", fillUnit);
            prescription.setQuantity(BigDecimal.valueOf(3));
            prescription.setQuantityUnit("plaquette");
            stockLot.getInventoryItem().setUnitsPerPack(10);
            stockLot.getInventoryItem().setPackUnit("plaquette");
            dto.setQuantityRequested(BigDecimal.valueOf(3));
            dto.setQuantityDispensed(BigDecimal.valueOf(3));
            return dto;
        }

        @Test
        @DisplayName("review of #1777: 3 blisters ordered leave as 30 tablets, and count as 3 blisters of the order")
        void anOrderInPacksLeavesInUnits() {
            DispenseRequestDTO dto = blisterOrderOnTabletStock("plaquette");
            Dispense entity = buildDispense(DispenseStatus.COMPLETED);
            stubThroughSave(dto, entity);

            service.createDispense(dto);

            assertThat(dto.getQuantityDispensed()).isEqualByComparingTo("30");
            assertThat(dto.getQuantityRequested()).isEqualByComparingTo("30");
            assertThat(dto.getUnit()).isEqualTo("comprimé");
            assertThat(entity.getOrderQuantity()).isEqualByComparingTo("3");
            assertThat(entity.getOrderUnit()).isEqualTo("plaquette");
            verify(stockLotRepository).decrementRemaining(eq(stockLotId),
                    org.mockito.ArgumentMatchers.argThat(q -> q.compareTo(BigDecimal.valueOf(30)) == 0), any());
        }

        /** R117-D-11: the order is in mL, the stock in bottles that state their volume. */
        private DispenseRequestDTO millilitreOrderOnBottleStock(String fillUnit, String quantity) {
            DispenseRequestDTO dto = tabletFill("flacon de 100 mL", fillUnit);
            prescription.setQuantity(new BigDecimal("150"));
            prescription.setQuantityUnit("mL");
            dto.setQuantityRequested(new BigDecimal(quantity));
            dto.setQuantityDispensed(new BigDecimal(quantity));
            return dto;
        }

        @Test
        @DisplayName("R117-D-11: 150 mL ordered leave as 2 bottles of 100 mL, and count as 150 mL of the order")
        void anOrderInMillilitresLeavesInWholeBottles() {
            DispenseRequestDTO dto = millilitreOrderOnBottleStock("mL", "150");
            Dispense entity = buildDispense(DispenseStatus.COMPLETED);
            stubThroughSave(dto, entity);

            service.createDispense(dto);

            assertThat(dto.getQuantityDispensed()).isEqualByComparingTo("2");
            assertThat(dto.getQuantityRequested()).isEqualByComparingTo("2");
            assertThat(dto.getUnit()).isEqualTo("flacon de 100 mL");
            assertThat(entity.getOrderQuantity()).isEqualByComparingTo("150");
            assertThat(entity.getOrderUnit()).isEqualTo("mL");
            verify(stockLotRepository).decrementRemaining(eq(stockLotId),
                    org.mockito.ArgumentMatchers.argThat(q -> q.compareTo(BigDecimal.valueOf(2)) == 0), any());
        }

        @Test
        @DisplayName("R117-D-11: bottles typed on an order in mL never count as mL")
        void anOrderInMillilitresIsGivenInMillilitres() {
            DispenseRequestDTO bottles = millilitreOrderOnBottleStock("flacon", "1");

            assertThatThrownBy(() -> service.createDispense(bottles))
                    .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                    .hasFieldOrPropertyWithValue("messageKey", "pharmacy.dispense.unitAsOrdered");
            assertNothingMoved();
        }

        @Test
        @DisplayName("R117-D-11: a controlled liquid never leaves above the order: part of a bottle is refused")
        void aControlledLiquidLeavesInExactBottles() {
            DispenseRequestDTO dto = millilitreOrderOnBottleStock("mL", "150");
            catalogItem.setControlled(true);

            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                    .hasFieldOrPropertyWithValue("messageKey", "pharmacy.dispense.wholeContainersControlled");
            assertNothingMoved();
        }

        /** Review of #1798: {@code order} mL prescribed, {@code given} mL already counted on it, bottles of 100 mL. */
        private Dispense fillOfBottles(DispenseRequestDTO dto, String order, String given) {
            prescription.setQuantity(new BigDecimal(order));
            when(dispenseRepository.sumQuantityCommittedForPrescription(prescriptionId))
                    .thenReturn(new BigDecimal(given));
            Dispense entity = buildDispense(DispenseStatus.COMPLETED);
            stubThroughSave(dto, entity);
            service.createDispense(dto);
            return entity;
        }

        @org.junit.jupiter.params.ParameterizedTest(name = "order {0} mL, {1} mL counted, {2} mL typed: {3} bottle(s), {4} mL on the order")
        @org.junit.jupiter.params.provider.CsvSource({
            // order, already counted, typed, bottles that leave, what counts on the order
            "150,   0, 150, 2, 150",   // the last bottle holds more than is owed: it completes the order
            "100,   0,  50, 1, 100",   // part of a bottle is the bottle: the order is complete, no second bottle
            "250,   0, 100, 1, 100",   // an exact bottle, partial
            "250, 100, 150, 2, 150",   // then the rest: 3 bottles in all for 250 mL
            "250,   0,  50, 1, 100",   // a partial smaller than a bottle counts for the bottle
            "250,   0, 150, 2, 200",   // a partial between two bottles counts for both
            "250, 200,  50, 1,  50",   // the rest, smaller than a bottle: one bottle, the 50 owed
            "300,   0, 300, 3, 300",   // exact multiples
            "300, 100, 200, 2, 200",
        })
        @DisplayName("review of #1798: what counts on the order is what leaves the stock, in whole bottles")
        void whatCountsOnTheOrderIsWhatLeavesTheStock(String order, String given, String typed, String bottles,
                                                      String credited) {
            DispenseRequestDTO dto = millilitreOrderOnBottleStock("mL", typed);

            Dispense entity = fillOfBottles(dto, order, given);

            assertThat(dto.getQuantityDispensed()).as("bottles that leave").isEqualByComparingTo(bottles);
            assertThat(entity.getOrderQuantity()).as("mL counted on the order").isEqualByComparingTo(credited);
            assertThat(entity.getOrderUnit()).isEqualTo("mL");
            verify(stockLotRepository).decrementRemaining(eq(stockLotId),
                    org.mockito.ArgumentMatchers.argThat(q -> q.compareTo(new BigDecimal(bottles)) == 0), any());
        }

        @org.junit.jupiter.params.ParameterizedTest(name = "controlled by the {0}: order {1} mL, {2} mL typed")
        @org.junit.jupiter.params.provider.CsvSource({
            "order, 150, 150",   // 2 bottles would give 200 mL for 150 prescribed
            "item,  150, 150",
            "order, 250, 250",
        })
        @DisplayName("review of #1798: a liquid controlled by its ORDER or by its stock item never leaves above the order")
        void aControlledLiquidNeverLeavesAboveTheOrder(String by, String order, String typed) {
            DispenseRequestDTO dto = millilitreOrderOnBottleStock("mL", typed);
            prescription.setQuantity(new BigDecimal(order));
            if ("order".equals(by)) {
                // The order is marked controlled; its catalogue item carries no flag.
                when(controlledResolver.isControlled(prescription)).thenReturn(true);
            } else {
                catalogItem.setControlled(true);
            }

            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                    .hasFieldOrPropertyWithValue("messageKey", "pharmacy.dispense.wholeContainersControlled");
            assertNothingMoved();
        }

        @Test
        @DisplayName("review of #1798: a fill prepared for collection counts its bottles by the same rule as a fill handed over")
        void aPreparedFillCountsItsBottlesAsAFillDoes() {
            // 50 mL typed on an order of 100 mL from bottles of 100 mL: one bottle, the 100 mL of the order.
            DispenseRequestDTO dto = millilitreOrderOnBottleStock("mL", "50");
            prescription.setQuantity(new BigDecimal("100"));
            Dispense entity = buildDispense(DispenseStatus.PENDING);
            when(dispenseMapper.toEntity(eq(dto), any())).thenReturn(entity);
            when(dispenseRepository.save(any(Dispense.class))).thenReturn(entity);
            when(dispenseMapper.toResponseDTO(entity))
                    .thenReturn(DispenseResponseDTO.builder().id(dispenseId).status("PENDING").build());

            service.markReadyForCollectionTransactionally(dto);

            assertThat(dto.getQuantityDispensed()).isEqualByComparingTo("1");
            assertThat(entity.getOrderQuantity()).isEqualByComparingTo("100");
            assertThat(entity.getOrderUnit()).isEqualTo("mL");
            verify(stockLotRepository).decrementRemaining(eq(stockLotId),
                    org.mockito.ArgumentMatchers.argThat(q -> q.compareTo(BigDecimal.ONE) == 0), any());

            // And a controlled order is refused there too, above what it owes.
            DispenseRequestDTO above = millilitreOrderOnBottleStock("mL", "150");
            when(controlledResolver.isControlled(prescription)).thenReturn(true);
            assertThatThrownBy(() -> service.markReadyForCollectionTransactionally(above))
                    .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                    .hasFieldOrPropertyWithValue("messageKey", "pharmacy.dispense.wholeContainersControlled");
        }

        /** The stock check of the routing page, over this test's own repositories. */
        private StockOutRoutingServiceImpl stockCheck() {
            StockOutRoutingServiceImpl routing = new StockOutRoutingServiceImpl(prescriptionRepository,
                    pharmacyRepository, inventoryItemRepository, medicationCatalogItemRepository,
                    routingDecisionRepository, dispenseRepository, userRepository,
                    mock(com.example.hms.mapper.pharmacy.PrescriptionRoutingMapper.class), roleValidator, support,
                    new DispenseVerificationService(FIXED_CLOCK),
                    mock(com.example.hms.service.pharmacy.partner.PartnerNotificationChannel.class), prescriberNotifier,
                    mock(com.example.hms.service.pharmacy.partner.WithdrawnOrderPartnerHandler.class),
                    queueClaimService, mock(com.example.hms.service.EndedStayOrderGuard.class),
                    stayOrderDiscontinuation,
                    mock(com.example.hms.service.pharmacy.partner.PartnerSmsPrivacyGate.class));
            routing.setControlledResolver(controlledResolver);
            return routing;
        }

        @org.junit.jupiter.params.ParameterizedTest(name = "order {0} mL, {1} bottle(s) of 100 mL, controlled by {2}: fillable {3}")
        @org.junit.jupiter.params.provider.CsvSource({
            // order, bottles on the shelf, controlled by, whether the whole order can be given
            "150,  2, nothing, true",
            "150,  1, nothing, false",
            "150,  2, item,    false",   // 2 bottles looked « in stock » and the fill refused them
            "150,  2, order,   false",
            "200,  2, item,    true",
            "200,  2, order,   true",
            "200,  1, order,   false",
            "100, 18, nothing, true",
            "250,  3, nothing, true",
            "250,  2, nothing, false",
            "250,  3, order,   false",
        })
        @DisplayName("review of #1798: the stock check says « sufficient » exactly when the fill of the whole order is accepted")
        void theStockCheckAndTheFillAgree(String order, String bottles, String controlledBy, boolean fillable) {
            DispenseRequestDTO dto = millilitreOrderOnBottleStock("mL", order);
            prescription.setQuantity(new BigDecimal(order));
            dto.setQuantityRequested(new BigDecimal(order));
            dto.setQuantityDispensed(new BigDecimal(order));
            stockLot.setRemainingQuantity(new BigDecimal(bottles));
            inventoryItem.setQuantityOnHand(new BigDecimal(bottles));
            inventoryItem.setActive(true);
            pharmacy.setPharmacyType(com.example.hms.enums.PharmacyType.HOSPITAL_DISPENSARY);
            if ("order".equals(controlledBy)) {
                when(controlledResolver.isControlled(prescription)).thenReturn(true);
            } else if ("item".equals(controlledBy)) {
                catalogItem.setControlled(true);
            }
            prescription.setMedicationCatalogItemId(catalogItem.getId());
            when(prescriptionRepository.findById(prescriptionId)).thenReturn(Optional.of(prescription));
            when(medicationCatalogItemRepository.findByIdAndHospital_Id(catalogItem.getId(), hospitalId))
                    .thenReturn(Optional.of(catalogItem));
            when(inventoryItemRepository.findByPharmacyHospitalIdAndMedicationCatalogItemIdAndActiveTrue(hospitalId,
                    catalogItem.getId())).thenReturn(List.of(inventoryItem));

            boolean sufficient = stockCheck().checkStock(prescriptionId).isSufficient();

            // The fill of everything owed: refused by the bottle rule, or for want of bottles on the lot.
            Dispense entity = buildDispense(DispenseStatus.COMPLETED);
            org.mockito.Mockito.lenient().when(dispenseMapper.toEntity(eq(dto), any())).thenReturn(entity);
            org.mockito.Mockito.lenient().when(dispenseRepository.save(any(Dispense.class))).thenReturn(entity);
            org.mockito.Mockito.lenient().when(prescriptionRepository.save(any())).thenReturn(prescription);
            org.mockito.Mockito.lenient().when(dispenseMapper.toResponseDTO(entity))
                    .thenReturn(DispenseResponseDTO.builder().id(dispenseId).status("COMPLETED").build());
            String refusal = null;
            try {
                service.createDispense(dto);
            } catch (BusinessException e) {
                refusal = String.valueOf(e.getMessageKey());
            }
            boolean bottleRuleOrStock = refusal == null
                    || "pharmacy.dispense.wholeContainersControlled".equals(refusal)
                    || new BigDecimal(bottles).multiply(new BigDecimal("100")).compareTo(new BigDecimal(order)) < 0;
            assertThat(bottleRuleOrStock).as("a refusal this test is not about: %s", refusal).isTrue();
            assertThat(refusal == null).as("the fill is accepted (refusal: %s)", refusal).isEqualTo(fillable);
            assertThat(sufficient).as("« sufficient » means the fill will be accepted").isEqualTo(refusal == null);
        }

        @Test
        @DisplayName("R117-D-11: « 1 flacon » ordered is filled from a lot counted in « flacon de 100 mL », one for one")
        void aBottleOrderedIsFilledFromBottlesThatStateTheirVolume() {
            DispenseRequestDTO dto = tabletFill("flacon de 100 mL", "flacon");
            prescription.setQuantity(BigDecimal.ONE);
            prescription.setQuantityUnit("flacon");
            dto.setQuantityRequested(BigDecimal.ONE);
            dto.setQuantityDispensed(BigDecimal.ONE);
            Dispense entity = buildDispense(DispenseStatus.COMPLETED);
            stubThroughSave(dto, entity);

            service.createDispense(dto);

            assertThat(dto.getQuantityDispensed()).isEqualByComparingTo("1");
            assertThat(entity.getOrderQuantity()).isNull();
            verify(stockLotRepository).decrementRemaining(eq(stockLotId),
                    org.mockito.ArgumentMatchers.argThat(q -> q.compareTo(BigDecimal.ONE) == 0), any());
        }

        @Test
        @DisplayName("R117-D-12: a substitution ticked on the prescribed product itself is refused: it names no substitute")
        void aSubstitutionOfTheProductByItselfIsRefused() {
            DispenseRequestDTO dto = tabletFill("comprimé", "comprimé");
            prescription.setMedicationCatalogItemId(catalogItem.getId());
            dto.setSubstitution(true);
            dto.setSubstitutionReason("Rupture de la marque prescrite");

            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                    .hasFieldOrPropertyWithValue("messageKey", "pharmacy.dispense.substitutionSameProduct")
                    .hasFieldOrPropertyWithValue("field", "substitution");
            assertNothingMoved();
        }

        @Test
        @DisplayName("review of #1777: a pack size set while the fill was being checked refuses it: 3 blisters are not 3 tablets")
        void aFillCheckedBeforeARecountIsRefused() {
            DispenseRequestDTO dto = tabletFill("plaquette", "plaquette");
            prescription.setQuantityUnit("plaquette");
            // The other session's conversion commits just before this fill takes the rows.
            org.mockito.Mockito.doAnswer(call -> {
                stockLot.getInventoryItem().setUnitsPerPack(10);
                stockLot.getInventoryItem().setUnit("comprimé");
                return 1;
            }).when(stockLotRepository).decrementRemaining(eq(stockLotId), any(), any());

            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                    .hasFieldOrPropertyWithValue("messageKey", "pharmacy.dispense.stockRecounted");
            verify(dispenseRepository, never()).save(any());
        }

        @Test
        @DisplayName("review of #1777: tablets typed on an order of blisters never count as blisters; half a pack is refused")
        void anOrderInPacksIsGivenInPacks() {
            DispenseRequestDTO tablets = blisterOrderOnTabletStock("comprimé");
            assertThatThrownBy(() -> service.createDispense(tablets))
                    .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                    .hasFieldOrPropertyWithValue("messageKey", "pharmacy.dispense.unitAsOrdered");
            DispenseRequestDTO half = blisterOrderOnTabletStock("plaquette");
            half.setQuantityDispensed(new BigDecimal("1.5"));
            assertThatThrownBy(() -> service.createDispense(half))
                    .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                    .hasFieldOrPropertyWithValue("messageKey", "pharmacy.pack.wholePacksOnly");
            assertNothingMoved();
        }

        @Test
        @DisplayName("QA D3940: a substitute without the flag is refused")
        void aSubstituteWithoutTheFlagIsRefused() {
            prescribe("Amoxicilline 500 mg gélule", "J01CA04", "Amoxicillin", "CAPSULE", "500");
            lotIs("Amoxicilline 500 mg comprimé", "J01CA04", "Amoxicillin", "TABLET", "500");
            DispenseRequestDTO dto = buildRequest();
            dto.setStockLotId(stockLotId);
            stubUpToVerification();

            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("substitution");
            assertNothingMoved();
        }

        @Test
        @DisplayName("QA D3940 (a): a 250 mg lot for a free-text 500 mg order is refused, no product id sent")
        void anotherStrengthForAFreeTextOrderIsRefused() {
            prescription.setMedicationName("Amoxicilline 500 mg");
            lotIs("P77 Amoxicilline 250 mg", "J01CA04", "Amoxicilline", "CAPSULE", "250");
            DispenseRequestDTO dto = buildRequest();
            dto.setStockLotId(stockLotId);
            dto.setMedicationName("Amoxicilline 500 mg");
            stubUpToVerification();

            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("250 mg")
                    .hasMessageContaining("another strength");
            assertNothingMoved();
        }

        @Test
        @DisplayName("QA D3940: another strength is refused even as a recorded substitution (dose-equivalence is D3952)")
        void anotherStrengthIsRefusedAsASubstitution() {
            prescribe("P77 Ibuprofène 400 mg", "M01AE01", "Ibuprofen", "TABLET", "400");
            lotIs("P77 Ibuprofène 200 mg", "M01AE01", "Ibuprofen", "TABLET", "200");
            DispenseRequestDTO dto = buildRequest();
            dto.setStockLotId(stockLotId);
            dto.setSubstitution(true);
            dto.setSubstitutionReason("Rupture du 400 mg");
            stubUpToVerification();

            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("another strength");
            assertNothingMoved();
        }

        @Test
        @DisplayName("QA D3940 (b): a « substitution » by another molecule is refused")
        void anotherMoleculeIsRefusedAsASubstitution() {
            prescribe("P77 Ibuprofène 400 mg", "M01AE01", "Ibuprofen", "TABLET", "400");
            lotIs("P77 Diclofénac 50 mg", "M01AB05", "Diclofenac", "TABLET", "50");
            DispenseRequestDTO dto = buildRequest();
            dto.setStockLotId(stockLotId);
            dto.setSubstitution(true);
            dto.setSubstitutionReason("Rupture");
            stubUpToVerification();

            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                    .matches(e -> "pharmacy.dispense.substitutionOtherDrug"
                            .equals(((BusinessException) e).getMessageKey()));
            assertNothingMoved();
        }

        @Test
        @DisplayName("QA D3940 (b): a substitute the patient's current allergies stop is refused")
        void aSubstituteTheAllergiesStopIsRefused() {
            prescribe("Amoxicilline 500 mg gélule", "J01CA04", "Amoxicillin", "CAPSULE", "500");
            lotIs("Amoxicilline 500 mg comprimé", "J01CA04", "Amoxicillin", "TABLET", "500");
            com.example.hms.service.allergy.CurrentAllergyRecheck recheck =
                    mock(com.example.hms.service.allergy.CurrentAllergyRecheck.class);
            service.setAllergyRecheck(recheck);
            com.example.hms.model.PatientAllergy penicillin = new com.example.hms.model.PatientAllergy();
            penicillin.setId(UUID.randomUUID());
            penicillin.setAllergenDisplay("Pénicilline");
            when(recheck.stopForProduct(any(), any())).thenReturn(Optional.of(
                    new com.example.hms.service.allergy.CurrentAllergyRecheck.Stop(null, penicillin, "documented", "t")));
            DispenseRequestDTO dto = buildRequest();
            dto.setStockLotId(stockLotId);
            dto.setSubstitution(true);
            dto.setSubstitutionReason("Rupture");
            stubUpToVerification();

            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                    .hasMessageContaining("Pénicilline")
                    .hasMessageContaining("500 mg");
            assertNothingMoved();
        }

        @Test
        @DisplayName("QA D3940: a substitution names the product dispensed (a lot, or the item when stock is not in lots)")
        void aSubstitutionWithNoProductIsRefused() {
            DispenseRequestDTO dto = buildRequest();
            // The fixture's request names its product (QA D4181); this one is about a fill that names none.
            dto.setMedicationCatalogItemId(null);
            dto.setSubstitution(true);
            dto.setSubstitutionReason("Rupture");
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any()))
                    .thenReturn(Optional.of(prescription));
            when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(roleValidator.getCurrentUserId()).thenReturn(userId);

            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                    .matches(e -> "pharmacy.dispense.substitutionNeedsProduct"
                            .equals(((BusinessException) e).getMessageKey()));
            verify(dispenseRepository, never()).save(any(Dispense.class));
        }

        @Test
        @DisplayName("substitution without a reason does not carry the drug check")
        void aSubstitutionFlagWithoutAReasonIsNotAnOverride() {
            // Otherwise a single boolean is a one-click bypass of the only
            // check standing between a prescription and the wrong drug.
            catalogItem.setGenericName("Methotrexate");
            catalogItem.setNameFr("Methotrexate");
            DispenseRequestDTO dto = buildRequest();
            dto.setStockLotId(stockLotId);
            dto.setSubstitution(true);
            dto.setSubstitutionReason("   ");
            stubUpToVerification();

            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(BusinessException.class);
            verify(stockLotRepository, never()).save(any());
        }

        @Test
        @DisplayName("a substitution never carries an expired lot")
        void aSubstitutionDoesNotCarryAnExpiredLot() {
            // EXPIRY is the one check with no override at all: unlike the
            // isolation override in V137, there is no circumstance where
            // out-of-date medication is the better of two options.
            stockLot.setExpiryDate(TODAY.minusMonths(2));
            DispenseRequestDTO dto = buildRequest();
            dto.setStockLotId(stockLotId);
            dto.setSubstitution(true);
            dto.setSubstitutionReason("Prescribed brand out of stock");
            stubUpToVerification();

            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("expired on");
            verify(stockLotRepository, never()).save(any());
        }

        @Test
        @DisplayName("the wrong wristband is refused, substitution or not")
        void theWrongWristbandIsRefusedAndIsNotOverridable() {
            DispenseRequestDTO dto = buildRequest();
            dto.setStockLotId(stockLotId);
            dto.setPatientScanValue(UUID.randomUUID().toString());
            dto.setSubstitution(true);
            dto.setSubstitutionReason("Prescribed brand out of stock");
            stubUpToVerification();

            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("different patient");
            verify(dispenseRepository, never()).save(any());
        }

        @Test
        @DisplayName("a clean scan is stamped VERIFIED")
        void aCleanScanIsStampedVerified() {
            DispenseRequestDTO dto = buildRequest();
            dto.setStockLotId(stockLotId);
            dto.setPatientScanValue(patientId.toString());
            dto.setProductScanValue(stockLot.getBarcodeValue());
            Dispense entity = buildDispense(DispenseStatus.COMPLETED);
            stubUpToVerification();
            stubThroughSave(dto, entity);

            service.createDispense(dto);

            assertThat(entity.getVerificationStatus())
                    .isEqualTo(DispenseVerificationStatus.VERIFIED);
            assertThat(entity.getPatientScanValue()).isEqualTo(patientId.toString());
            assertThat(entity.getProductScanValue()).isEqualTo(stockLot.getBarcodeValue());
            assertThat(entity.getScanVerifiedAt()).isNotNull();
        }

        @Test
        @DisplayName("dispensing without a scan is NOT_VERIFIED, not a failure")
        void thePaperFallbackPathIsNotVerifiedRatherThanRefused() {
            // Most sites here have no scanner. Requiring one would take the
            // pharmacy offline rather than make it safer.
            DispenseRequestDTO dto = buildRequest();
            dto.setStockLotId(stockLotId);
            Dispense entity = buildDispense(DispenseStatus.COMPLETED);
            stubUpToVerification();
            stubThroughSave(dto, entity);

            service.createDispense(dto);

            assertThat(entity.getVerificationStatus())
                    .isEqualTo(DispenseVerificationStatus.NOT_VERIFIED);
            assertThat(entity.getScanVerifiedAt()).isNull();
            // ...but the checks that need no scan still ran and passed.
            assertThat(stockLot.getRemainingQuantity()).isEqualByComparingTo(BigDecimal.valueOf(40));
        }

        @Test
        @DisplayName("an unscanned dispense is never recorded as VERIFIED")
        void anUnscannedDispenseIsNeverRecordedAsVerified() {
            // The record must not be able to claim the right patient was
            // confirmed when nobody confirmed anything. With no lot named
            // there is nothing at all to evaluate.
            DispenseRequestDTO dto = buildRequest();
            Dispense entity = buildDispense(DispenseStatus.COMPLETED);
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            stubThroughSave(dto, entity);

            service.createDispense(dto);

            assertThat(entity.getVerificationStatus())
                    .isEqualTo(DispenseVerificationStatus.NOT_VERIFIED);
            assertThat(entity.getVerificationOverrides()).isNull();
        }
    }

    @Nested
    @DisplayName("G12: in-house dispenses are booked against dispensaries only")
    class DispensaryOnly {

        @Test
        @DisplayName("a COMMUNITY_PHARMACY row at the same hospital is refused before any state moves")
        void rejectsCommunityPharmacy() {
            pharmacy.setPharmacyType(PharmacyType.COMMUNITY_PHARMACY);
            DispenseRequestDTO dto = buildRequest();

            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));

            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("hospital dispensary")
                    .hasMessageContaining("COMMUNITY_PHARMACY");

            verify(dispenseRepository, never()).save(any());
            verify(cdsCheckService, never()).checkAtDispense(any(), any());
            assertThat(prescription.getStatus()).isEqualTo(PrescriptionStatus.SIGNED);
        }

        @Test
        @DisplayName("a PARTNER_PHARMACY row is refused the same way")
        void rejectsPartnerPharmacy() {
            pharmacy.setPharmacyType(PharmacyType.PARTNER_PHARMACY);
            DispenseRequestDTO dto = buildRequest();

            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));

            assertThatThrownBy(() -> service.createDispense(dto))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("PARTNER_PHARMACY");

            verify(dispenseRepository, never()).save(any());
        }
    }

    /**
     * QA D241: the counter's lot picker listed every lot of the pharmacy,
     * morphine included, for a paracetamol order. The server lists only
     * lots of the prescribed drug with stock left, for a prescription of the
     * caller's own hospital.
     */
    @Nested
    @DisplayName("listDispensableLots (QA D241)")
    class ListDispensableLots {

        private StockLot lot(String genericName, String lotNumber, BigDecimal remaining) {
            MedicationCatalogItem drug = new MedicationCatalogItem();
            drug.setId(UUID.randomUUID());
            drug.setGenericName(genericName);
            // Review of #1336: the orders here state 500 mg, which an item of unknown strength does not meet.
            drug.setNameFr(genericName + " 500 mg");
            InventoryItem item = InventoryItem.builder().pharmacy(pharmacy).medicationCatalogItem(drug)
                    .quantityOnHand(BigDecimal.valueOf(100)).build();
            item.setId(UUID.randomUUID());
            StockLot lot = StockLot.builder().inventoryItem(item).lotNumber(lotNumber)
                    .expiryDate(TODAY.plusMonths(6)).remainingQuantity(remaining)
                    .barcodeValue(LotBarcode.mint()).build();
            lot.setId(UUID.randomUUID());
            return lot;
        }

        /** QA D335: an expired lot is not offered, and the rest come shortest-dated first. */
        @Test
        void expiredLotsAreDroppedAndTheRestAreFefoOrdered() {
            prescription.setMedicationName("Paracétamol 500 mg comprimé");
            StockLot late = lot("paracetamol", "PCM-LATE", BigDecimal.valueOf(10));
            late.setExpiryDate(java.time.LocalDate.now().plusYears(2));
            StockLot expired = lot("paracetamol", "PCM-OLD", BigDecimal.valueOf(10));
            expired.setExpiryDate(java.time.LocalDate.now().minusDays(1));
            StockLot soon = lot("paracetamol", "PCM-SOON", BigDecimal.valueOf(10));
            soon.setExpiryDate(java.time.LocalDate.now().plusDays(10));
            // QA D710: expiring today is expired, and was listed FIRST.
            StockLot today = lot("paracetamol", "PCM-TODAY", BigDecimal.valueOf(10));
            today.setExpiryDate(java.time.LocalDate.now());
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findById(prescriptionId)).thenReturn(Optional.of(prescription));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(stockLotRepository.findByInventoryItemPharmacyId(eq(pharmacyId), any()))
                    .thenReturn(new PageImpl<>(List.of(late, expired, today, soon)));

            assertThat(service.listDispensableLots(prescriptionId, pharmacyId))
                    .extracting(com.example.hms.payload.dto.pharmacy.StockLotResponseDTO::getLotNumber)
                    .containsExactly("PCM-SOON", "PCM-LATE");
        }

        @Test
        void onlyLotsOfThePrescribedDrugWithStockLeftAreListed() {
            prescription.setMedicationName("Paracétamol 500 mg comprimé");
            StockLot paracetamol = lot("paracetamol", "PCM-1", BigDecimal.valueOf(40));
            StockLot emptyParacetamol = lot("paracetamol", "PCM-0", BigDecimal.ZERO);
            StockLot morphine = lot("morphine", "MOR-1", BigDecimal.valueOf(20));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findById(prescriptionId)).thenReturn(Optional.of(prescription));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(stockLotRepository.findByInventoryItemPharmacyId(eq(pharmacyId), any()))
                    .thenReturn(new PageImpl<>(List.of(paracetamol, emptyParacetamol, morphine)));

            assertThat(service.listDispensableLots(prescriptionId, pharmacyId))
                    .extracting(com.example.hms.payload.dto.pharmacy.StockLotResponseDTO::getLotNumber)
                    .containsExactly("PCM-1");
        }

        @Test
        @DisplayName("QA D3940: another strength is never listed; a substitute comes after the prescribed product, labelled")
        void theLotsSayTheirProductAndASubstituteComesLast() {
            prescription.setMedicationName("Amoxicilline 500 mg");
            StockLot fiveHundred = lot("Amoxicilline", "AMX-500", BigDecimal.valueOf(40));
            fiveHundred.getInventoryItem().getMedicationCatalogItem().setNameFr("Amoxicilline 500 mg");
            fiveHundred.setExpiryDate(java.time.LocalDate.now().plusYears(2));
            StockLot twoFifty = lot("Amoxicilline", "AMX-250", BigDecimal.valueOf(69));
            twoFifty.getInventoryItem().getMedicationCatalogItem().setNameFr("P77 Amoxicilline 250 mg");
            twoFifty.setExpiryDate(java.time.LocalDate.now().plusMonths(3));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findById(prescriptionId)).thenReturn(Optional.of(prescription));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(stockLotRepository.findByInventoryItemPharmacyId(eq(pharmacyId), any()))
                    .thenReturn(new PageImpl<>(List.of(twoFifty, fiveHundred)));

            List<com.example.hms.payload.dto.pharmacy.StockLotResponseDTO> lots =
                    service.listDispensableLots(prescriptionId, pharmacyId);
            // The shorter-dated 250 mg lot was preselected for the 500 mg order: it is not offered at all.
            assertThat(lots).extracting(com.example.hms.payload.dto.pharmacy.StockLotResponseDTO::getLotNumber)
                    .containsExactly("AMX-500");
            assertThat(lots.get(0).getProductName()).isEqualTo("Amoxicilline 500 mg");
            assertThat(lots.get(0).getStrength()).isEqualTo("500 mg");
            assertThat(lots.get(0).getProductMatch()).isEqualTo("PRESCRIBED");
        }

        /**
         * QA D3949 (r77): each lot says whether the fill's unit rule accepts it for the order's unit, so the panel
         * offers exactly what the fill accepts. Review F1/F2: a pack with contents fits only the same pack with the
         * same contents; a bare pack never fits it, whatever the item's units per pack.
         */
        @Test
        void eachLotSaysWhetherTheOrdersUnitFitsByTheFillsRule() {
            prescription.setMedicationName("Paracétamol 500 mg comprimé");
            prescription.setQuantityUnit("Plaquettes de 10 comprimés");
            StockLot same = lot("paracetamol", "PCM-PQ10", BigDecimal.valueOf(30));
            same.getInventoryItem().setUnit("plaquette de 10 comprimés");
            StockLot tablets = lot("paracetamol", "PCM-CP", BigDecimal.valueOf(300));
            tablets.getInventoryItem().setUnit("comprimé");
            tablets.setExpiryDate(same.getExpiryDate().plusMonths(1));
            StockLot noUnit = lot("paracetamol", "PCM-NU", BigDecimal.valueOf(5));
            noUnit.setExpiryDate(same.getExpiryDate().plusMonths(2));
            StockLot otherSize = lot("paracetamol", "PCM-PQ20", BigDecimal.valueOf(30));
            otherSize.getInventoryItem().setUnit("plaquette de 20 comprimés");
            otherSize.setExpiryDate(same.getExpiryDate().plusMonths(3));
            // Review F2: an item counted in bare plaquettes, 10 of them per carton, is not « plaquette de 10 ».
            StockLot bare = lot("paracetamol", "PCM-PQ", BigDecimal.valueOf(30));
            bare.getInventoryItem().setUnit("plaquette");
            bare.getInventoryItem().setUnitsPerPack(10);
            bare.setExpiryDate(same.getExpiryDate().plusMonths(4));
            List<StockLot> all = List.of(same, tablets, noUnit, otherSize, bare);
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findById(prescriptionId)).thenReturn(Optional.of(prescription));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(stockLotRepository.findByInventoryItemPharmacyId(eq(pharmacyId), any()))
                    .thenReturn(new PageImpl<>(all));

            List<com.example.hms.payload.dto.pharmacy.StockLotResponseDTO> lots =
                    service.listDispensableLots(prescriptionId, pharmacyId);

            assertThat(lots).extracting(com.example.hms.payload.dto.pharmacy.StockLotResponseDTO::getLotNumber,
                            com.example.hms.payload.dto.pharmacy.StockLotResponseDTO::getUnitFits)
                    .containsExactly(org.assertj.core.groups.Tuple.tuple("PCM-PQ10", true),
                            org.assertj.core.groups.Tuple.tuple("PCM-CP", false),
                            org.assertj.core.groups.Tuple.tuple("PCM-NU", true),
                            org.assertj.core.groups.Tuple.tuple("PCM-PQ20", false),
                            org.assertj.core.groups.Tuple.tuple("PCM-PQ", false));
            // The same answer as the fill's own check.
            for (StockLot each : all) {
                assertThat(DispenseUnitForms.fits("Plaquettes de 10 comprimés", each.getInventoryItem().getUnit()))
                        .isEqualTo(lots.stream().filter(l -> l.getLotNumber().equals(each.getLotNumber()))
                                .findFirst().orElseThrow().getUnitFits());
            }
        }

        /** R116-P5-03: a lot left out for its unit says why: a pack to open, a controlled pack, or another unit. */
        @Test
        void aLotCountedInPacksSaysSoAndASachetComesAsASubstitute() {
            prescription.setMedicationName("Paracétamol 500 mg comprimé");
            prescription.setQuantityUnit("comprimé");
            List<StockLot> all = new java.util.ArrayList<>();
            for (String unit : List.of("sachet", "plaquette de 10 comprimés", "boîte", "ml", "comprimé")) {
                StockLot each = lot("paracetamol", unit, BigDecimal.TEN);
                each.getInventoryItem().setUnit(unit);
                each.setExpiryDate(java.time.LocalDate.now().plusMonths(2L + all.size()));
                all.add(each);
            }
            all.get(2).getInventoryItem().getMedicationCatalogItem().setControlled(true);
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findById(prescriptionId)).thenReturn(Optional.of(prescription));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(stockLotRepository.findByInventoryItemPharmacyId(eq(pharmacyId), any()))
                    .thenReturn(new PageImpl<>(all));

            assertThat(service.listDispensableLots(prescriptionId, pharmacyId))
                    .extracting("lotNumber", "productMatch", "unitFits", "packStanding", "unitsInPack")
                    .containsExactly(
                            org.assertj.core.groups.Tuple.tuple("plaquette de 10 comprimés", "PRESCRIBED", false, "SIZE_NEEDED", 10),
                            org.assertj.core.groups.Tuple.tuple("boîte", "PRESCRIBED", false, "CONTROLLED", null),
                            org.assertj.core.groups.Tuple.tuple("ml", "PRESCRIBED", false, null, null),
                            org.assertj.core.groups.Tuple.tuple("comprimé", "PRESCRIBED", true, null, null),
                            org.assertj.core.groups.Tuple.tuple("sachet", "SUBSTITUTE", true, null, null));
            // An order that states no strength is not offered the sachet.
            prescription.setMedicationName("Paracétamol");
            assertThat(service.listDispensableLots(prescriptionId, pharmacyId))
                    .filteredOn(l -> "sachet".equals(l.getLotNumber())).extracting("unitFits").containsExactly(false);
        }

        /** R117-D-11: a syrup stocked in bottles that state their volume is offered for « mL », « flacon » and « sirop ». */
        @Test
        void aBottleThatStatesItsVolumeIsOfferedForALiquidOrder() {
            prescription.setMedicationName("Paracétamol 500 mg comprimé");
            List<StockLot> all = new java.util.ArrayList<>();
            for (String unit : List.of("flacon de 100 mL", "flacon", "comprimé")) {
                StockLot each = lot("paracetamol", unit, BigDecimal.TEN);
                each.getInventoryItem().setUnit(unit);
                each.setExpiryDate(java.time.LocalDate.now().plusMonths(2L + all.size()));
                all.add(each);
            }
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findById(prescriptionId)).thenReturn(Optional.of(prescription));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(stockLotRepository.findByInventoryItemPharmacyId(eq(pharmacyId), any()))
                    .thenReturn(new PageImpl<>(all));

            prescription.setQuantityUnit("mL");
            assertThat(service.listDispensableLots(prescriptionId, pharmacyId))
                    .extracting("lotNumber", "unitFits", "orderMeasurePerContainer")
                    .containsExactly(
                            org.assertj.core.groups.Tuple.tuple("flacon de 100 mL", true, new BigDecimal("100")),
                            // What a bare bottle holds is not known: nothing says how many give 100 mL.
                            org.assertj.core.groups.Tuple.tuple("flacon", false, null),
                            org.assertj.core.groups.Tuple.tuple("comprimé", false, null));
            for (String ordered : List.of("flacon", "sirop")) {
                prescription.setQuantityUnit(ordered);
                assertThat(service.listDispensableLots(prescriptionId, pharmacyId)).as(ordered)
                        .extracting("lotNumber", "unitFits", "orderMeasurePerContainer")
                        .containsExactly(
                                org.assertj.core.groups.Tuple.tuple("flacon de 100 mL", true, null),
                                org.assertj.core.groups.Tuple.tuple("flacon", true, null),
                                org.assertj.core.groups.Tuple.tuple("comprimé", false, null));
            }
        }

        @org.junit.jupiter.params.ParameterizedTest(name = "{0} mL owed, controlled by {1}: a bottle of 100 mL fits {2}")
        @org.junit.jupiter.params.provider.CsvSource({
            "150, nothing, true",
            " 50, nothing, true",    // the last bottle completes the order
            "150, order,   true",    // one bottle is within the order
            "100, item,    true",
            " 50, order,   false",   // the fill refuses a bottle above what a controlled order owes
            " 50, item,    false",
        })
        @DisplayName("review of #1798: the lot picker offers a bottle by the rule the fill applies")
        void theLotPickerOffersABottleByTheFillsRule(String owed, String controlledBy, boolean fits) {
            prescription.setMedicationName("Paracétamol 500 mg comprimé");
            prescription.setQuantityUnit("mL");
            prescription.setQuantity(new BigDecimal(owed));
            StockLot bottles = lot("paracetamol", "flacon de 100 mL", BigDecimal.TEN);
            bottles.getInventoryItem().setUnit("flacon de 100 mL");
            if ("order".equals(controlledBy)) {
                when(controlledResolver.isControlled(prescription)).thenReturn(true);
            } else if ("item".equals(controlledBy)) {
                bottles.getInventoryItem().getMedicationCatalogItem().setControlled(true);
            }
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findById(prescriptionId)).thenReturn(Optional.of(prescription));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(stockLotRepository.findByInventoryItemPharmacyId(eq(pharmacyId), any()))
                    .thenReturn(new PageImpl<>(List.of(bottles)));

            assertThat(service.listDispensableLots(prescriptionId, pharmacyId))
                    .extracting("unitFits", "orderMeasurePerContainer")
                    .containsExactly(org.assertj.core.groups.Tuple.tuple(fits, new BigDecimal("100")));
            assertThat(DispenseUnitForms.containerRelease(new BigDecimal(owed).min(new BigDecimal("100")),
                    new BigDecimal(owed), new BigDecimal("100"), !"nothing".equals(controlledBy)).isPresent())
                    .as("the fill's own answer for one bottle").isEqualTo(fits);
        }

        /** Review of #1777: the picker says what leaves the shelf for each pack ordered, and which pack may hold one. */
        @Test
        void anOrderInPacksIsOfferedTheStockCountedInUnits() {
            prescription.setMedicationName("Paracétamol 500 mg comprimé");
            prescription.setQuantity(BigDecimal.valueOf(3));
            prescription.setQuantityUnit("plaquette");
            StockLot tablets = lot("paracetamol", "CP", BigDecimal.TEN);
            tablets.getInventoryItem().setUnit("comprimé");
            tablets.getInventoryItem().setPackUnit("plaquette");
            tablets.getInventoryItem().setUnitsPerPack(10);
            tablets.setExpiryDate(java.time.LocalDate.now().plusMonths(2));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findById(prescriptionId)).thenReturn(Optional.of(prescription));
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            when(stockLotRepository.findByInventoryItemPharmacyId(eq(pharmacyId), any()))
                    .thenReturn(new PageImpl<>(List.of(tablets)));

            assertThat(service.listDispensableLots(prescriptionId, pharmacyId))
                    .extracting("unitFits", "unitsPerOrderedPack", "packStanding")
                    .containsExactly(org.assertj.core.groups.Tuple.tuple(true, 10, null));
            prescription.setQuantityUnit("comprimé");
            tablets.getInventoryItem().setUnit("plaquette");
            tablets.getInventoryItem().setPackUnit(null);
            tablets.getInventoryItem().setUnitsPerPack(null);
            assertThat(service.listDispensableLots(prescriptionId, pharmacyId))
                    .extracting("unitFits", "unitsPerOrderedPack", "smallestPack")
                    .containsExactly(org.assertj.core.groups.Tuple.tuple(false, null, 2));
        }

        @Test
        void withoutAnActiveHospitalNothingIsListed() {
            when(roleValidator.requireActiveHospitalId()).thenReturn(null);

            assertThatThrownBy(() -> service.listDispensableLots(prescriptionId, pharmacyId))
                    .isInstanceOf(ResourceNotFoundException.class);
            verify(prescriptionRepository, never()).findById(any());
        }

        @Test
        void aPrescriptionOfAnotherHospitalIsRefusedLikeAMissingOne() {
            Hospital other = new Hospital();
            other.setId(UUID.randomUUID());
            prescription.setHospital(other);
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findById(prescriptionId)).thenReturn(Optional.of(prescription));

            assertThatThrownBy(() -> service.listDispensableLots(prescriptionId, pharmacyId))
                    .isInstanceOf(ResourceNotFoundException.class);
            verify(stockLotRepository, never()).findByInventoryItemPharmacyId(any(), any());
        }
    }

    @Nested
    @DisplayName("QA D780: the not-dispensable refusal names the status in words")
    class NotDispensableLabel {

        @org.junit.jupiter.api.AfterEach
        void resetLocale() {
            org.springframework.context.i18n.LocaleContextHolder.resetLocaleContext();
        }

        @Test
        @DisplayName("a second fill of a DISPENSED order reads 'délivrée' in French, never the raw code")
        void dispensedIsWordedInFrench() {
            com.example.hms.utility.MessageUtil.setMessageSource(com.example.hms.i18n.TestMessageSources.bundles());
            org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.FRENCH);
            prescription.setStatus(PrescriptionStatus.DISPENSED);
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));

            DispenseRequestDTO request = buildRequest();
            assertThatThrownBy(() -> service.createDispense(request))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("délivrée")
                    .satisfies(e -> org.assertj.core.api.Assertions.assertThat(e.getMessage()).doesNotContain("DISPENSED"));
        }

        @org.junit.jupiter.params.ParameterizedTest
        @org.junit.jupiter.params.provider.EnumSource(PrescriptionStatus.class)
        @DisplayName("every status has a label in EN, FR and ES (no raw code can leak)")
        void everyStatusIsLabelled(PrescriptionStatus status) {
            com.example.hms.utility.MessageUtil.setMessageSource(com.example.hms.i18n.TestMessageSources.bundles());
            for (java.util.Locale locale : java.util.List.of(java.util.Locale.ENGLISH, java.util.Locale.FRENCH, java.util.Locale.of("es"))) {
                org.springframework.context.i18n.LocaleContextHolder.setLocale(locale);
                org.assertj.core.api.Assertions.assertThat(status.localizedLabel()).isNotEqualTo(status.name());
            }
        }
    }
}

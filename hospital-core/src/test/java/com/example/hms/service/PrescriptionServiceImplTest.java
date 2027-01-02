package com.example.hms.service;

import static com.example.hms.testsupport.RandomIds.withoutRandomIds;
import static org.mockito.Mockito.mock;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.PrescriptionMapper;
import com.example.hms.model.Encounter;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientAllergy;
import com.example.hms.model.Prescription;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.payload.dto.PrescriptionRequestDTO;
import com.example.hms.payload.dto.PrescriptionResponseDTO;
import com.example.hms.repository.EncounterRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.PatientAllergyRepository;
import com.example.hms.repository.PrescriptionRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.i18n.TestMessageSources;
import com.example.hms.utility.MessageUtil;
import com.example.hms.utility.RoleValidator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.as;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import org.assertj.core.api.InstanceOfAssertFactories;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import java.util.Map;
import java.util.Set;

@ExtendWith(MockitoExtension.class)
@SuppressWarnings("java:S5976") // Individual tests preferred over parameterized for clarity
class PrescriptionServiceImplTest {

    private static final String TEST_MEDICATION = "Ibuprofen";
    private static final String TEST_DOSAGE = "200mg";
    private static final String TEST_FREQUENCY = "BID";

    @Mock
    private com.example.hms.service.support.PatientRegistrationGuard patientRegistrationGuard;

    @Mock
    private PrescriptionRepository prescriptionRepository;
    @Mock
    private PatientRepository patientRepository;
    @Mock
    private PatientAllergyRepository patientAllergyRepository;
    @Mock
    private StaffRepository staffRepository;
    @Mock
    private EncounterRepository encounterRepository;
    @Mock
    private PrescriptionMapper prescriptionMapper;
    @Mock
    private RoleValidator roleValidator;
    @Mock
    private AuthService authService;
    @Mock
    private UserRoleHospitalAssignmentRepository urhaRepository;
    @Mock
    private com.example.hms.cdshooks.rules.CdsRuleEngine cdsRuleEngine;

    // Real, not mocked: the guard is a pure rule with its own test; a mock here
    // would let the service pass while the rule refuses.
    @org.mockito.Spy
    private com.example.hms.service.pharmacy.ControlledSubstanceGuard controlledSubstanceGuard =
        new com.example.hms.service.pharmacy.ControlledSubstanceGuard(
            new com.example.hms.service.pharmacy.PrescriptionControlledResolver(mock(com.example.hms.repository.MedicationCatalogItemRepository.class)));

    // Also real, same reasoning. updatePrescription calls invalidateOnChange,
    // which is a pure mutation of the passed Prescription — mocking it would
    // let an edit keep a stale pharmacist verification while these tests
    // still passed, which is exactly the failure the rule exists to stop.
    @org.mockito.Spy
    private com.example.hms.service.pharmacy.PharmacistVerificationService
        pharmacistVerificationService =
            new com.example.hms.service.pharmacy.PharmacistVerificationService(
                null, null, null, java.time.Clock.systemUTC(),
                new com.example.hms.service.EndedStayOrderGuard(mock(com.example.hms.repository.AdmissionRepository.class)));

    @Mock
    private com.example.hms.service.recordaccess.RecordAccessPolicy recordAccessPolicy;
    @Mock
    private com.example.hms.service.recordaccess.CrossHospitalReachRecorder reachRecorder;
    @Mock
    private com.example.hms.service.pharmacy.partner.WithdrawnOrderPartnerHandler withdrawnOrders;
    @Mock
    private com.example.hms.service.pharmacy.PreparedFillVoider preparedFills;
    @Mock
    private com.example.hms.service.pharmacy.ReadyForCollectionLookup readyForCollection;
    /**
     * Not optional: getPrescriptionById dereferences this whenever the thread's
     * SecurityContext holds a patient-only principal. No test here sets one
     * today, so @InjectMocks would leave it null and the next patient-context
     * case added to this class would NPE instead of answering 404.
     */
    @Mock
    private com.example.hms.controller.support.ControllerAuthUtils authUtils;
    /** Server clock, as the service takes it from config/TimeConfig. */
    @org.mockito.Spy
    private java.time.Clock clock = java.time.Clock.fixed(
        java.time.Instant.parse("2026-09-22T10:30:00Z"), java.time.ZoneOffset.UTC);

    /** G13: the work-queue claim; exit-path releases are verified where they matter. */
    @Mock private com.example.hms.service.pharmacy.PrescriptionQueueClaimService queueClaimService;

    /** QA D1432: the fills on record decide whether an order can still be cancelled. */
    @Mock private com.example.hms.repository.pharmacy.DispenseRepository dispenseRepository;

    /** D83: allergy overrides are audited. */
    @Mock private AuditEventLogService auditEventLogService;
    /** D414: the open stay a consultant's order belongs to. */
    @Mock private com.example.hms.repository.AdmissionRepository admissionRepository;
    /** D654: a catalog pick carries its code into the order. */
    @Mock private com.example.hms.repository.MedicationCatalogItemRepository catalogRepo;
    @Mock private AdmissionStayEncounterService stayEncounters;
    /** Round 18: controlled orders (tick or catalogue) re-authenticate the prescriber at signing. */
    @Mock private com.example.hms.service.pharmacy.PrescriptionControlledResolver controlledResolver;
    @Mock private PrescriberReauthenticationService prescriberReauthentication;

    @InjectMocks
    private PrescriptionServiceImpl prescriptionService;

    private UUID patientId;
    private UUID staffId;
    private UUID encounterId;
    private UUID hospitalId;
    private Patient patient;
    private Staff staff;
    private Encounter encounter;
    private UserRoleHospitalAssignment assignment;

    @AfterEach
    void resetLocale() {
        LocaleContextHolder.resetLocaleContext();
    }

    @BeforeEach
    void setUp() {
        // BusinessException resolves its key through MessageUtil, so the
        // refusals below are asserted as the English a clinician reads.
        MessageUtil.setMessageSource(TestMessageSources.bundles());
        LocaleContextHolder.setLocale(Locale.ENGLISH);
        // The services ask the one PatientSubjectReadGuard; it is built here over
        // this class's authUtils and patientRepository so ownership is decided
        // exactly as before, by those two.
        org.springframework.test.util.ReflectionTestUtils.setField(prescriptionService, "subjectReadGuard",
            new PatientSubjectReadGuard(authUtils, patientRepository));
        patientId = UUID.randomUUID();
        staffId = UUID.randomUUID();
        encounterId = UUID.randomUUID();
        hospitalId = UUID.randomUUID();

        patient = new Patient();
        patient.setId(patientId);

    Hospital hospital = new Hospital();
    hospital.setId(hospitalId);

        staff = new Staff();
        staff.setId(staffId);
        staff.setHospital(hospital);
        User user = new User();
        user.setId(UUID.randomUUID());
        staff.setUser(user);

        encounter = new Encounter();
        encounter.setId(encounterId);
        encounter.setHospital(hospital);
        encounter.setPatient(patient);
        encounter.setStaff(staff);

        lenient().when(patientAllergyRepository.findByPatient_Id(any()))
            .thenReturn(List.of());
        lenient().when(cdsRuleEngine.evaluateProposedPrescription(any(), any(), any(com.example.hms.cdshooks.rules.CdsRuleEngine.ProposedOrder.class)))
            .thenReturn(List.of());
        // QA D922: an order without id or code is resolved by name in the catalogue.
        lenient().when(catalogRepo.findByHospital_IdAndActiveTrue(any(), any()))
            .thenReturn(org.springframework.data.domain.Page.empty());

        assignment = new UserRoleHospitalAssignment();
        assignment.setId(UUID.randomUUID());
        assignment.setHospital(encounter.getHospital());

        lenient().when(prescriptionMapper.toEntity(any(), any(), any(), any()))
            .thenReturn(mappedOrder());
        // QA D1314: the list maps a page at once; these tests state each row's answer.
        lenient().when(prescriptionMapper.toResponseDTOs(any())).thenAnswer(inv ->
            inv.<List<Prescription>>getArgument(0).stream().map(prescriptionMapper::toResponseDTO).toList());
        // The named prescriber holds a prescribing role unless a test says otherwise.
        lenient().when(roleValidator.canCreatePrescription(user.getId(), hospitalId)).thenReturn(true);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void onlyTheActualSignerMayActForAnotherDrafter(boolean actualSigner) {
        Staff signer = new Staff();
        signer.setUser(new User());
        signer.getUser().setId(UUID.randomUUID());
        signer.setHospital(staff.getHospital());
        Prescription order = new Prescription();
        order.setId(UUID.randomUUID());
        order.setStaff(staff);
        order.setSignedBy(signer);
        order.setHospital(staff.getHospital());
        order.setStatus(com.example.hms.enums.PrescriptionStatus.SIGNED);
        UUID caller = actualSigner ? signer.getUser().getId() : UUID.randomUUID();
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(roleValidator.getCurrentUserId()).thenReturn(caller);
        when(prescriptionRepository.findByIdAndHospitalIdForUpdate(order.getId(), hospitalId))
            .thenReturn(java.util.Optional.of(order));
        org.mockito.Mockito.lenient().when(roleValidator.draftsForPhysicianSignature(staff.getUser().getId(), hospitalId)).thenReturn(true);
        org.mockito.Mockito.lenient().when(roleValidator.isSigningPhysician(caller, hospitalId)).thenReturn(true);
        org.mockito.Mockito.lenient().when(staffRepository.findByUserIdAndHospitalId(caller, hospitalId))
            .thenReturn(java.util.Optional.of(new Staff()));
        if (actualSigner) {
            prescriptionService.markSmsSensitive(order.getId());
            org.assertj.core.api.Assertions.assertThat(order.isSmsSensitive()).isTrue();
            org.mockito.Mockito.verify(withdrawnOrders).recallForReview(order);
        } else {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> prescriptionService.markSmsSensitive(order.getId()))
                .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
            org.assertj.core.api.Assertions.assertThat(order.isSmsSensitive()).isFalse();
            org.mockito.Mockito.verifyNoInteractions(withdrawnOrders);
            org.mockito.Mockito.verify(prescriptionRepository, org.mockito.Mockito.never()).save(order);
        }
    }

    @Test
    void prescriberCanTightenPrivacyAfterSignatureAndRecallOffersOnce() {
        Prescription order = new Prescription();
        order.setId(UUID.randomUUID());
        order.setStaff(staff);
        order.setHospital(staff.getHospital());
        order.setStatus(com.example.hms.enums.PrescriptionStatus.SIGNED);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(roleValidator.getCurrentUserId()).thenReturn(staff.getUser().getId());
        when(prescriptionRepository.findByIdAndHospitalIdForUpdate(order.getId(), hospitalId))
            .thenReturn(java.util.Optional.of(order));
        prescriptionService.markSmsSensitive(order.getId());
        prescriptionService.markSmsSensitive(order.getId());
        org.assertj.core.api.Assertions.assertThat(order.isSmsSensitive()).isTrue();
        org.mockito.Mockito.verify(withdrawnOrders).recallForReview(order);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"true,false", "true,true", "false,false", "false,true"})
    @org.junit.jupiter.api.DisplayName("QA D1314: the search box asks the query of its scope and tab, with the typed text folded")
    void d1314SearchPicksTheQueryOfItsScopeAndTab(boolean atHospital, boolean inTab) {
        Pageable page = PageRequest.of(0, 50);
        List<com.example.hms.enums.PrescriptionStatus> statuses = inTab ? List.of(com.example.hms.enums.PrescriptionStatus.SIGNED) : List.of();
        Page<Prescription> rows = new PageImpl<>(List.of());
        when(roleValidator.requireActiveHospitalId()).thenReturn(atHospital ? hospitalId : null);
        String folded = "%kiemde%";
        if (atHospital && inTab) {
            when(prescriptionRepository.searchAtHospitalInStatuses(hospitalId, statuses, folded, page)).thenReturn(rows);
        } else if (atHospital) {
            when(prescriptionRepository.searchAtHospital(hospitalId, folded, page)).thenReturn(rows);
        } else if (inTab) {
            when(prescriptionRepository.searchEveryHospitalInStatuses(statuses, folded, page)).thenReturn(rows);
        } else {
            when(prescriptionRepository.searchEveryHospital(folded, page)).thenReturn(rows);
        }

        assertThat(prescriptionService.search("  KIEMDÉ ", statuses, page, Locale.ENGLISH).getContent()).isEmpty();
    }

    @Test
    @org.junit.jupiter.api.DisplayName("QA D1314: a search with nothing to search for is the plain list")
    void d1314BlankSearchIsTheList() {
        Pageable page = PageRequest.of(0, 50);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(prescriptionRepository.findByHospital_Id(hospitalId, page)).thenReturn(new PageImpl<>(List.of()));

        assertThat(prescriptionService.search("   ", null, page, Locale.ENGLISH).getContent()).isEmpty();
    }

    @Test
    void createPrescriptionRefusesAPrescriberWithoutAPrescribingRole() {
        // QA D28/D84: a doctor named a receptionist, a colleague or a nurse as
        // the prescriber of record. The prescriber is the signed-in prescriber.
        PrescriptionRequestDTO request = buildRequest();
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(authService.getCurrentUserId()).thenReturn(UUID.randomUUID());

        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class)
            .hasMessage("The prescriber must be the signed-in prescriber. A prescription cannot be written under another person's name.");

        verify(prescriptionRepository, never()).save(any());
    }

    @Test
    void updatePrescriptionRefusesAPrescriberWithoutAPrescribingRole() {
        // QA D28/D84: a doctor named a receptionist, a colleague or a nurse as
        // the prescriber of record. The prescriber is the signed-in prescriber.
        UUID prescriptionId = UUID.randomUUID();
        Prescription existing = new Prescription();
        existing.setId(prescriptionId);
        when(prescriptionRepository.findByIdForUpdate(prescriptionId)).thenReturn(Optional.of(existing));
        PrescriptionRequestDTO request = buildRequest();
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(authService.getCurrentUserId()).thenReturn(UUID.randomUUID());

        assertThatThrownBy(() -> prescriptionService.updatePrescription(prescriptionId, request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class)
            .hasMessage("The prescriber must be the signed-in prescriber. A prescription cannot be written under another person's name.");

        verify(prescriptionRepository, never()).save(any());
    }

    @Test
    void qaD706_controlledSubstanceWithoutQuantityIsRefusedOnEveryCreatePath() {
        PrescriptionRequestDTO request = buildRequest();
        UserRoleHospitalAssignment encounterAssignment = new UserRoleHospitalAssignment();
        encounterAssignment.setId(UUID.randomUUID());
        encounterAssignment.setHospital(encounter.getHospital());
        encounter.setAssignment(encounterAssignment);
        UUID currentUser = staff.getUser().getId();
        Prescription mappedEntity = mappedOrder();
        mappedEntity.setControlledSubstance(true);

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);
        when(prescriptionMapper.toEntity(request, patient, staff, encounter)).thenReturn(mappedEntity);

        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class);
        verify(prescriptionRepository, never()).save(any());
    }

    @Test
    void createPrescriptionWhenAuthorizedPersistsEntityAndReturnsDto() {
        PrescriptionRequestDTO request = buildRequest();
        UserRoleHospitalAssignment encounterAssignment = new UserRoleHospitalAssignment();
        encounterAssignment.setId(UUID.randomUUID());
    encounterAssignment.setHospital(encounter.getHospital());
        encounter.setAssignment(encounterAssignment);

        UUID currentUser = staff.getUser().getId();
        Prescription mappedEntity = mappedOrder();
        PrescriptionResponseDTO responseDTO = PrescriptionResponseDTO.builder()
            .id(UUID.randomUUID())
            .build();

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);
        when(prescriptionMapper.toEntity(request, patient, staff, encounter)).thenReturn(mappedEntity);
        when(prescriptionRepository.save(mappedEntity)).thenReturn(mappedEntity);
        when(prescriptionMapper.toResponseDTO(mappedEntity)).thenReturn(responseDTO);

        PrescriptionResponseDTO result = prescriptionService.createPrescription(request, Locale.ENGLISH);

        assertThat(result).isSameAs(responseDTO);
        assertThat(mappedEntity.getAssignment()).isEqualTo(encounterAssignment);
        verify(prescriptionRepository).save(mappedEntity);
    }

    /**
     * D654 replay: ctl3.js posts medicationCatalogItemId (morphine) and no
     * medicationCode. The order must take the item's code, which is what the
     * mapper reads the catalog's controlled flag by.
     */
    @Test
    void createPrescriptionFromACatalogPickTakesTheItemCode() {
        PrescriptionRequestDTO request = buildRequest();
        // QA D922: a catalogue-controlled drug states its quantity, as the form always sends it.
        request.setQuantity(java.math.BigDecimal.TEN);
        request.setMedicationCode(null);
        UUID catalogId = UUID.randomUUID();
        request.setMedicationCatalogItemId(catalogId);
        com.example.hms.model.medication.MedicationCatalogItem item =
            new com.example.hms.model.medication.MedicationCatalogItem();
        item.setCode("N02AA01");
        item.setControlled(true);
        // QA D1223: the picked item is the drug the order names (a real item has
        // its NOT NULL names; a typed name naming another drug is refused).
        item.setNameFr("Morphine");
        item.setGenericName("morphine");
        request.setMedicationName("Morphine 10 mg");
        UserRoleHospitalAssignment encounterAssignment = new UserRoleHospitalAssignment();
        encounterAssignment.setId(UUID.randomUUID());
        encounterAssignment.setHospital(encounter.getHospital());
        encounter.setAssignment(encounterAssignment);
        UUID currentUser = staff.getUser().getId();
        Prescription mappedEntity = mappedOrder();
        mappedEntity.setQuantity(java.math.BigDecimal.TEN); // the mapper copies the request's quantity

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);
        when(catalogRepo.findByIdAndHospital_Id(catalogId, hospitalId)).thenReturn(Optional.of(item));
        when(prescriptionMapper.toEntity(request, patient, staff, encounter)).thenReturn(mappedEntity);
        when(prescriptionRepository.save(mappedEntity)).thenReturn(mappedEntity);
        when(prescriptionMapper.toResponseDTO(mappedEntity)).thenReturn(PrescriptionResponseDTO.builder().build());

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        assertThat(request.getMedicationCode()).isEqualTo("N02AA01");
        // the signing block stays on the prescriber's tick
        assertThat(request.getControlledSubstance()).isNull();
    }

    @Test
    void createPrescriptionRefusesACatalogItemOfAnotherHospital() {
        PrescriptionRequestDTO request = buildRequest();
        UUID catalogId = UUID.randomUUID();
        request.setMedicationCatalogItemId(catalogId);
        UserRoleHospitalAssignment encounterAssignment = new UserRoleHospitalAssignment();
        encounterAssignment.setId(UUID.randomUUID());
        encounterAssignment.setHospital(encounter.getHospital());
        encounter.setAssignment(encounterAssignment);
        UUID currentUser = staff.getUser().getId();
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);
        when(catalogRepo.findByIdAndHospital_Id(catalogId, hospitalId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
        verify(prescriptionRepository, never()).save(any());
    }

    @Test
    void createPrescriptionWhenRoleValidationFailsThrowsBusinessException() {
        PrescriptionRequestDTO request = buildRequest();

        UUID currentUser = staff.getUser().getId();

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(false);

        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class)
            .hasMessage("Only a doctor, nurse, nurse practitioner, or hospital admin can create or update prescriptions.");

        verify(prescriptionRepository, never()).save(any());
    }

    @Test
    void createPrescriptionWhenAssignmentResolvedViaUrhaUsesRepositoryLookup() {
        PrescriptionRequestDTO request = buildRequest();
        encounter.setAssignment(null);
        staff.setAssignment(null);

        UUID currentUser = staff.getUser().getId();
        UserRoleHospitalAssignment resolvedAssignment = new UserRoleHospitalAssignment();
        resolvedAssignment.setId(UUID.randomUUID());

        Prescription mappedEntity = mappedOrder();
        PrescriptionResponseDTO responseDTO = PrescriptionResponseDTO.builder().id(UUID.randomUUID()).build();

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);
        when(urhaRepository.findByUserIdAndHospitalIdAndRole_CodeIgnoreCaseAndActiveTrue(
            staff.getUser().getId(), hospitalId, "DOCTOR"))
            .thenReturn(Optional.empty());
        when(urhaRepository.findByUserIdAndHospitalIdAndRole_CodeIgnoreCaseAndActiveTrue(
            staff.getUser().getId(), hospitalId, "ROLE_DOCTOR"))
            .thenReturn(Optional.of(resolvedAssignment));
        when(prescriptionMapper.toEntity(request, patient, staff, encounter)).thenReturn(mappedEntity);
        when(prescriptionRepository.save(mappedEntity)).thenReturn(mappedEntity);
        when(prescriptionMapper.toResponseDTO(mappedEntity)).thenReturn(responseDTO);

        PrescriptionResponseDTO result = prescriptionService.createPrescription(request, Locale.ENGLISH);

        assertThat(result).isSameAs(responseDTO);
        assertThat(mappedEntity.getAssignment()).isEqualTo(resolvedAssignment);
        verify(urhaRepository).findByUserIdAndHospitalIdAndRole_CodeIgnoreCaseAndActiveTrue(
            staff.getUser().getId(), hospitalId, "DOCTOR");
        verify(urhaRepository).findByUserIdAndHospitalIdAndRole_CodeIgnoreCaseAndActiveTrue(
            staff.getUser().getId(), hospitalId, "ROLE_DOCTOR");
    }

    @Test
    void createPrescriptionWithoutStaffOrEncounterUsesCurrentDoctorContext() {
        PrescriptionRequestDTO request = PrescriptionRequestDTO.builder()
            .patientId(patientId)
            .medicationName(TEST_MEDICATION)
            .dosage(TEST_DOSAGE)
            .frequency(TEST_FREQUENCY)
            .build();

        UUID currentUser = staff.getUser().getId();
        UserRoleHospitalAssignment encounterAssignment = new UserRoleHospitalAssignment();
        encounterAssignment.setId(UUID.randomUUID());
        encounter.setAssignment(encounterAssignment);

        Prescription mappedEntity = mappedOrder();
        PrescriptionResponseDTO responseDTO = PrescriptionResponseDTO.builder().id(UUID.randomUUID()).build();

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(staffRepository.findFirstByUserIdOrderByCreatedAtAsc(currentUser)).thenReturn(Optional.of(staff));
        when(encounterRepository.findFirstByPatient_IdAndStaff_IdAndHospital_IdOrderByEncounterDateDesc(
            patientId, staffId, hospitalId)).thenReturn(Optional.of(encounter));
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);
        when(prescriptionMapper.toEntity(request, patient, staff, encounter)).thenReturn(mappedEntity);
        when(prescriptionRepository.save(mappedEntity)).thenReturn(mappedEntity);
        when(prescriptionMapper.toResponseDTO(mappedEntity)).thenReturn(responseDTO);

        PrescriptionResponseDTO result = prescriptionService.createPrescription(request, Locale.ENGLISH);

        assertThat(result).isSameAs(responseDTO);
        verify(staffRepository).findFirstByUserIdOrderByCreatedAtAsc(currentUser);
        verify(encounterRepository, never()).save(any());
    }

    @Test
    void createPrescriptionWithoutEncounterCreatesSnapshotWhenMissing() {
        PrescriptionRequestDTO request = PrescriptionRequestDTO.builder()
            .patientId(patientId)
            .medicationName(TEST_MEDICATION)
            .dosage(TEST_DOSAGE)
            .frequency(TEST_FREQUENCY)
            .build();

        UUID currentUser = staff.getUser().getId();
        UserRoleHospitalAssignment staffAssignment = new UserRoleHospitalAssignment();
        staffAssignment.setId(UUID.randomUUID());
        staffAssignment.setHospital(encounter.getHospital());
        staff.setAssignment(staffAssignment);
        com.example.hms.model.Department staffDepartment = new com.example.hms.model.Department();
        staffDepartment.setId(UUID.randomUUID());
        staffDepartment.setHospital(encounter.getHospital());
        staff.setDepartment(staffDepartment);

        Prescription mappedEntity = mappedOrder();
        PrescriptionResponseDTO responseDTO = PrescriptionResponseDTO.builder().id(UUID.randomUUID()).build();

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(staffRepository.findFirstByUserIdOrderByCreatedAtAsc(currentUser)).thenReturn(Optional.of(staff));
        when(encounterRepository.findFirstByPatient_IdAndStaff_IdAndHospital_IdOrderByEncounterDateDesc(
            patientId, staffId, hospitalId)).thenReturn(Optional.empty());
        when(encounterRepository.save(any(Encounter.class))).thenAnswer(invocation -> {
            Encounter generated = invocation.getArgument(0);
            generated.setId(UUID.randomUUID());
            return generated;
        });
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);
        when(prescriptionMapper.toEntity(any(), any(), any(), any())).thenReturn(mappedEntity);
        when(prescriptionRepository.save(mappedEntity)).thenReturn(mappedEntity);
        when(prescriptionMapper.toResponseDTO(mappedEntity)).thenReturn(responseDTO);

        PrescriptionResponseDTO result = prescriptionService.createPrescription(request, Locale.ENGLISH);

        assertThat(result).isSameAs(responseDTO);

        ArgumentCaptor<Encounter> encounterCaptor = ArgumentCaptor.forClass(Encounter.class);
        verify(encounterRepository).save(encounterCaptor.capture());
        Encounter generatedEncounter = encounterCaptor.getValue();
        assertThat(generatedEncounter.getPatient()).isEqualTo(patient);
        assertThat(generatedEncounter.getStaff()).isEqualTo(staff);
        assertThat(generatedEncounter.getAssignment()).isEqualTo(staffAssignment);
        // QA D41: the anchor is a finished visit, never an open one with no department.
        assertThat(generatedEncounter.getStatus()).isEqualTo(com.example.hms.enums.EncounterStatus.COMPLETED);
        assertThat(generatedEncounter.getCheckoutTimestamp()).isNotNull();
        assertThat(generatedEncounter.getDepartment()).isEqualTo(staffDepartment);

        verify(prescriptionMapper).toEntity(request, patient, staff, generatedEncounter);
    }

    @Test
    void createPrescriptionForPatientNotRegisteredAtTheHospitalIsRefusedAndSavesNothing() {
        // QA D401: hospital B's doctor prescribed for a patient registered only
        // at A; the prescription and an auto-created encounter were written at B.
        PrescriptionRequestDTO request = PrescriptionRequestDTO.builder()
            .patientId(patientId)
            .medicationName(TEST_MEDICATION)
            .dosage(TEST_DOSAGE)
            .frequency(TEST_FREQUENCY)
            .build();
        UUID currentUser = staff.getUser().getId();
        UserRoleHospitalAssignment staffAssignment = new UserRoleHospitalAssignment();
        staffAssignment.setId(UUID.randomUUID());
        staffAssignment.setHospital(encounter.getHospital());
        staff.setAssignment(staffAssignment);
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(staffRepository.findFirstByUserIdOrderByCreatedAtAsc(currentUser)).thenReturn(Optional.of(staff));
        when(encounterRepository.save(any(Encounter.class))).thenAnswer(invocation -> invocation.getArgument(0));
        doThrow(new ResourceNotFoundException("patient.notfound", patientId))
            .when(patientRegistrationGuard).requireRegisteredAt(patientId, hospitalId);

        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(ResourceNotFoundException.class);

        verify(patientRegistrationGuard).requireRegisteredAt(patientId, hospitalId);
        verify(prescriptionRepository, never()).save(any());
    }

    @Test
    void createPrescriptionAnchorsAtTheActingHospitalNotTheFirstStaffRow() {
        // QA D85: a doctor with staff rows in two hospitals. The FIRST row is at
        // the home hospital; the caller acts in the other one. The order must be
        // written where the caller acts, or the acting hospital's chart and
        // record PDF never show it.
        PrescriptionRequestDTO request = PrescriptionRequestDTO.builder()
            .patientId(patientId)
            .medicationName(TEST_MEDICATION)
            .dosage(TEST_DOSAGE)
            .frequency(TEST_FREQUENCY)
            .build();
        UUID currentUser = staff.getUser().getId();

        UUID actingId = UUID.randomUUID();
        Hospital acting = new Hospital();
        acting.setId(actingId);
        Staff actingStaff = new Staff();
        actingStaff.setId(UUID.randomUUID());
        actingStaff.setHospital(acting);
        actingStaff.setUser(staff.getUser());
        UserRoleHospitalAssignment actingAssignment = new UserRoleHospitalAssignment();
        actingAssignment.setId(UUID.randomUUID());
        actingAssignment.setHospital(acting);
        actingStaff.setAssignment(actingAssignment);

        Prescription mappedEntity = mappedOrder();
        PrescriptionResponseDTO responseDTO = PrescriptionResponseDTO.builder().id(UUID.randomUUID()).build();

        when(roleValidator.requireActiveHospitalId()).thenReturn(actingId);
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        lenient().when(staffRepository.findFirstByUserIdOrderByCreatedAtAsc(currentUser)).thenReturn(Optional.of(staff));
        when(staffRepository.findByUserIdAndHospitalId(currentUser, actingId)).thenReturn(Optional.of(actingStaff));
        when(encounterRepository.findFirstByPatient_IdAndStaff_IdAndHospital_IdOrderByEncounterDateDesc(
            patientId, actingStaff.getId(), actingId)).thenReturn(Optional.empty());
        when(encounterRepository.save(any(Encounter.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(roleValidator.canCreatePrescription(currentUser, actingId)).thenReturn(true);
        when(prescriptionMapper.toEntity(any(), any(), any(), any())).thenReturn(mappedEntity);
        when(prescriptionRepository.save(mappedEntity)).thenReturn(mappedEntity);
        when(prescriptionMapper.toResponseDTO(mappedEntity)).thenReturn(responseDTO);

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        ArgumentCaptor<Encounter> encounterCaptor = ArgumentCaptor.forClass(Encounter.class);
        verify(encounterRepository).save(encounterCaptor.capture());
        Encounter anchor = encounterCaptor.getValue();
        assertThat(anchor.getHospital().getId()).isEqualTo(actingId);
        assertThat(anchor.getStaff()).isEqualTo(actingStaff);
        assertThat(anchor.getNotes()).isEqualTo(Encounter.PRESCRIPTION_ANCHOR_NOTE);
        verify(prescriptionMapper).toEntity(request, patient, actingStaff, anchor);
    }

    @Test
    void createPrescriptionWithPatientIdentifierResolvesPatientByUsernameOrEmail() {
        String patientIdentifier = "dev_patient_0014@seed.dev";
        PrescriptionRequestDTO request = PrescriptionRequestDTO.builder()
            .patientIdentifier(patientIdentifier)
            .medicationName(TEST_MEDICATION)
            .dosage(TEST_DOSAGE)
            .frequency(TEST_FREQUENCY)
            .build();

        UUID currentUser = staff.getUser().getId();
        UserRoleHospitalAssignment encounterAssignment = new UserRoleHospitalAssignment();
        encounterAssignment.setId(UUID.randomUUID());
        encounter.setAssignment(encounterAssignment);

        Prescription mappedEntity = mappedOrder();
        PrescriptionResponseDTO responseDTO = PrescriptionResponseDTO.builder().id(UUID.randomUUID()).build();

        when(patientRepository.findByUsernameOrEmail(patientIdentifier)).thenReturn(Optional.of(patient));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(staffRepository.findFirstByUserIdOrderByCreatedAtAsc(currentUser)).thenReturn(Optional.of(staff));
        when(encounterRepository.findFirstByPatient_IdAndStaff_IdAndHospital_IdOrderByEncounterDateDesc(
            patientId, staffId, hospitalId)).thenReturn(Optional.of(encounter));
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);
        when(prescriptionMapper.toEntity(request, patient, staff, encounter)).thenReturn(mappedEntity);
        when(prescriptionRepository.save(mappedEntity)).thenReturn(mappedEntity);
        when(prescriptionMapper.toResponseDTO(mappedEntity)).thenReturn(responseDTO);

        PrescriptionResponseDTO result = prescriptionService.createPrescription(request, Locale.ENGLISH);

        assertThat(result).isSameAs(responseDTO);
        verify(patientRepository).findByUsernameOrEmail(patientIdentifier);
        verify(patientRepository, never()).findById(any());
    }

    @Test
    void createPrescriptionWhenEncounterPatientMismatchThrowsBusinessException() {
        PrescriptionRequestDTO request = buildRequest();
        Patient differentPatient = new Patient();
        differentPatient.setId(UUID.randomUUID());
        encounter.setPatient(differentPatient);

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));

        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class)
            .hasMessage("Encounter does not belong to the specified patient.");
    }

    @Test
    void createPrescriptionWhenPatientMissingThrowsResourceNotFound() {
        PrescriptionRequestDTO request = buildRequest();
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.empty());

        assertThatExceptionOfType(ResourceNotFoundException.class)
            .isThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .satisfies(e -> assertThat(e.getMessageKey()).isEqualTo("patient.notfound"));
    }

    @Test
    void updatePrescriptionWhenAuthorizedUpdatesExistingEntity() {
        UUID prescriptionId = UUID.randomUUID();
        PrescriptionRequestDTO request = buildRequest();
        Prescription existing = new Prescription();
        existing.setId(prescriptionId);

        UserRoleHospitalAssignment staffAssignment = new UserRoleHospitalAssignment();
        staffAssignment.setId(UUID.randomUUID());
    staffAssignment.setHospital(encounter.getHospital());
        staff.setAssignment(staffAssignment);

        UUID currentUser = staff.getUser().getId();
        PrescriptionResponseDTO responseDTO = PrescriptionResponseDTO.builder().id(prescriptionId).build();

        when(prescriptionRepository.findByIdForUpdate(prescriptionId)).thenReturn(Optional.of(existing));
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);
        when(prescriptionRepository.save(existing)).thenReturn(existing);
        when(prescriptionMapper.toResponseDTO(existing)).thenReturn(responseDTO);

        PrescriptionResponseDTO result = prescriptionService.updatePrescription(prescriptionId, request, Locale.ENGLISH);

        assertThat(result).isSameAs(responseDTO);
        assertThat(existing.getAssignment()).isEqualTo(staffAssignment);
        verify(prescriptionMapper).updateEntity(existing, request, patient, staff, encounter);
        verify(prescriptionRepository).save(existing);
    }

    /** Review of #1807: the author's record moved to another hospital since the draft was written here. */
    @org.junit.jupiter.params.ParameterizedTest(name = "a new record here: {0}, prescribing role here: {1}")
    @org.junit.jupiter.params.provider.CsvSource({"true, true", "false, true", "false, false"})
    void theAuthorEditsTheirDraftOnceTheirRecordHasMoved(boolean newRecordHere, boolean roleHere) {
        UUID prescriptionId = UUID.randomUUID();
        Hospital elsewhere = new Hospital();
        elsewhere.setId(UUID.randomUUID());
        staff.setHospital(elsewhere);
        User author = staff.getUser();
        Staff here = new Staff();
        here.setId(UUID.randomUUID());
        here.setUser(author);
        here.setHospital(encounter.getHospital());
        UserRoleHospitalAssignment assignmentHere = new UserRoleHospitalAssignment();
        assignmentHere.setId(UUID.randomUUID());
        assignmentHere.setHospital(encounter.getHospital());
        encounter.setAssignment(assignmentHere);
        Prescription existing = new Prescription();
        existing.setId(prescriptionId);
        existing.setPatient(patient);
        existing.setStaff(staff);
        existing.setEncounter(encounter);
        existing.setHospital(encounter.getHospital());
        PrescriptionRequestDTO request = buildRequest();
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
            new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(author, null, List.of()));
        when(prescriptionRepository.findByIdForUpdate(prescriptionId)).thenReturn(Optional.of(existing));
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(staffRepository.findByUserIdAndHospitalId(author.getId(), hospitalId))
            .thenReturn(newRecordHere ? Optional.of(here) : Optional.empty());
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(author.getId());
        lenient().when(prescriptionMapper.toResponseDTO(existing))
            .thenReturn(PrescriptionResponseDTO.builder().id(prescriptionId).build());
        when(roleValidator.getCurrentUserId()).thenReturn(author.getId());
        lenient().when(roleValidator.canCreatePrescription(author.getId(), hospitalId)).thenReturn(roleHere);
        lenient().when(prescriptionRepository.save(existing)).thenReturn(existing);
        try {
            if (roleHere) {
                prescriptionService.updatePrescription(prescriptionId, request, Locale.ENGLISH);
                verify(prescriptionMapper).updateEntity(existing, request, patient, newRecordHere ? here : staff, encounter);
                verify(prescriptionRepository).save(existing);
            } else {
                assertThatThrownBy(() -> prescriptionService.updatePrescription(prescriptionId, request, Locale.ENGLISH))
                    .isInstanceOf(BusinessException.class);
                verify(prescriptionRepository, never()).save(any());
            }
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }

    /** QA R108-03: an edit that writes a bare count is refused on the field; one echoing a legacy « 3 » is not. */
    @Test
    void updatePrescriptionRefusesADurationChangedToABareCount() {
        UUID prescriptionId = UUID.randomUUID();
        Prescription existing = new Prescription();
        existing.setId(prescriptionId);
        existing.setDuration("5 days");
        UserRoleHospitalAssignment staffAssignment = new UserRoleHospitalAssignment();
        staffAssignment.setId(UUID.randomUUID());
        staffAssignment.setHospital(encounter.getHospital());
        staff.setAssignment(staffAssignment);
        UUID currentUser = staff.getUser().getId();
        when(prescriptionRepository.findByIdForUpdate(prescriptionId)).thenReturn(Optional.of(existing));
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);
        when(prescriptionRepository.save(existing)).thenReturn(existing);
        when(prescriptionMapper.toResponseDTO(existing))
            .thenReturn(PrescriptionResponseDTO.builder().id(prescriptionId).build());

        PrescriptionRequestDTO bare = buildRequest();
        bare.setDuration("3");
        assertThatThrownBy(() -> prescriptionService.updatePrescription(prescriptionId, bare, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .hasFieldOrPropertyWithValue("field", "duration");
        verify(prescriptionRepository, never()).save(existing);

        existing.setDuration("3");
        PrescriptionRequestDTO echoed = buildRequest();
        echoed.setDuration("3");
        prescriptionService.updatePrescription(prescriptionId, echoed, Locale.ENGLISH);
        verify(prescriptionRepository).save(existing);
    }

    /**
     * QA round 30 (user decision 2026-11-02): an as-needed order names its
     * minimum interval on every path that writes it - here the service, which
     * order sets reach without the request constraints. Nothing is saved.
     */
    @Test
    void prn_createOfAnAsNeededOrderWithoutItsIntervalIsRefusedOnTheField() {
        PrescriptionRequestDTO request = buildRequest();
        UserRoleHospitalAssignment encounterAssignment = new UserRoleHospitalAssignment();
        encounterAssignment.setId(UUID.randomUUID());
        encounterAssignment.setHospital(encounter.getHospital());
        encounter.setAssignment(encounterAssignment);
        UUID currentUser = staff.getUser().getId();
        Prescription mappedEntity = mappedOrder();
        mappedEntity.setFrequency("si besoin");

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);
        when(prescriptionMapper.toEntity(request, patient, staff, encounter)).thenReturn(mappedEntity);

        // QA D1378 (round 32): not ticked, the as-needed wording is refused on the tick (safety net).
        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .hasFieldOrPropertyWithValue("field", "asNeeded");
        mappedEntity.setFrequency("SOS");
        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .hasFieldOrPropertyWithValue("field", "asNeeded");
        // Ticked, the interval is required.
        mappedEntity.setAsNeeded(true);
        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .hasFieldOrPropertyWithValue("field", "prnMinIntervalHours");
        verify(prescriptionRepository, never()).save(any());

        mappedEntity.setPrnMinIntervalHours(6);
        when(prescriptionRepository.save(mappedEntity)).thenReturn(mappedEntity);
        when(prescriptionMapper.toResponseDTO(mappedEntity))
            .thenReturn(PrescriptionResponseDTO.builder().id(UUID.randomUUID()).build());
        prescriptionService.createPrescription(request, Locale.ENGLISH);
        verify(prescriptionRepository).save(mappedEntity);
        assertThat(mappedEntity.getPrnMinIntervalHours()).isEqualTo(6);
    }

    /**
     * QA D1359: an edit names a known route or echoes the order's own; a new
     * unknown route is refused on the field and nothing is saved.
     */
    @Test
    void d1359_anEditToAnUnknownRouteIsRefusedButTheOrdersOwnRouteIsEchoed() {
        UUID prescriptionId = UUID.randomUUID();
        PrescriptionRequestDTO request = buildRequest();
        request.setRoute("BOGUS");
        Prescription existing = new Prescription();
        existing.setId(prescriptionId);
        existing.setRoute("PO");
        UserRoleHospitalAssignment staffAssignment = new UserRoleHospitalAssignment();
        staffAssignment.setId(UUID.randomUUID());
        staffAssignment.setHospital(encounter.getHospital());
        staff.setAssignment(staffAssignment);
        UUID currentUser = staff.getUser().getId();
        when(prescriptionRepository.findByIdForUpdate(prescriptionId)).thenReturn(Optional.of(existing));
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);

        assertThatThrownBy(() -> prescriptionService.updatePrescription(prescriptionId, request, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .hasFieldOrPropertyWithValue("field", "route");
        verify(prescriptionRepository, never()).save(any());

        existing.setRoute("BOGUS");
        when(prescriptionRepository.save(existing)).thenReturn(existing);
        when(prescriptionMapper.toResponseDTO(existing))
            .thenReturn(PrescriptionResponseDTO.builder().id(prescriptionId).build());
        prescriptionService.updatePrescription(prescriptionId, request, Locale.ENGLISH);
        verify(prescriptionRepository).save(existing);
    }

    /** QA round 30: an edit of an as-needed order's content keeps or names its interval; nothing saved without it. */
    @Test
    void prn_anEditOfAnAsNeededOrderWithoutAnIntervalIsRefused() {
        UUID prescriptionId = UUID.randomUUID();
        PrescriptionRequestDTO request = buildRequest();
        Prescription existing = new Prescription();
        existing.setId(prescriptionId);
        existing.setFrequency("PRN");
        existing.setAsNeeded(true);
        UserRoleHospitalAssignment staffAssignment = new UserRoleHospitalAssignment();
        staffAssignment.setId(UUID.randomUUID());
        staffAssignment.setHospital(encounter.getHospital());
        staff.setAssignment(staffAssignment);
        UUID currentUser = staff.getUser().getId();

        when(prescriptionRepository.findByIdForUpdate(prescriptionId)).thenReturn(Optional.of(existing));
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);

        assertThatThrownBy(() -> prescriptionService.updatePrescription(prescriptionId, request, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .hasFieldOrPropertyWithValue("field", "prnMinIntervalHours");
        verify(prescriptionRepository, never()).save(any());
    }

    @Test
    void d739_anEditKeepingTheOrdersOwnCompletedEncounterIsAccepted() {
        UUID prescriptionId = UUID.randomUUID();
        PrescriptionRequestDTO request = buildRequest();
        Prescription existing = new Prescription();
        existing.setId(prescriptionId);
        // The anchor of an outpatient order is completed by design (QA D41);
        // editing the order keeps it and must not be refused as a new attachment.
        encounter.setStatus(com.example.hms.enums.EncounterStatus.COMPLETED);
        existing.setEncounter(encounter);

        UserRoleHospitalAssignment staffAssignment = new UserRoleHospitalAssignment();
        staffAssignment.setId(UUID.randomUUID());
    staffAssignment.setHospital(encounter.getHospital());
        staff.setAssignment(staffAssignment);

        UUID currentUser = staff.getUser().getId();
        PrescriptionResponseDTO responseDTO = PrescriptionResponseDTO.builder().id(prescriptionId).build();

        when(prescriptionRepository.findByIdForUpdate(prescriptionId)).thenReturn(Optional.of(existing));
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);
        when(prescriptionRepository.save(existing)).thenReturn(existing);
        when(prescriptionMapper.toResponseDTO(existing)).thenReturn(responseDTO);

        PrescriptionResponseDTO result = prescriptionService.updatePrescription(prescriptionId, request, Locale.ENGLISH);

        assertThat(result).isSameAs(responseDTO);
        assertThat(existing.getAssignment()).isEqualTo(staffAssignment);
        verify(prescriptionMapper).updateEntity(existing, request, patient, staff, encounter);
        verify(prescriptionRepository).save(existing);
    }

    @Test
    void listWhenPatientFilterProvidedUsesPatientRepository() {
        Pageable pageable = PageRequest.of(0, 5);
        Prescription prescription = new Prescription();
        PrescriptionResponseDTO dto = PrescriptionResponseDTO.builder().id(UUID.randomUUID()).build();
        Page<Prescription> page = new PageImpl<>(List.of(prescription));

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(recordAccessPolicy.readableHospitalIds(any(), eq(patientId), eq(hospitalId))).thenReturn(Set.of(hospitalId));
        // QA D1537 review: one query for one hospital or several, leaving out a proposal withdrawn
        // before signing at the acting hospital too.
        when(prescriptionRepository.findSentAcrossHospitals(patientId, Set.of(hospitalId), hospitalId,
            PrescriptionServiceImpl.NEVER_SENT, pageable)).thenReturn(page);
        when(prescriptionMapper.toResponseDTO(prescription)).thenReturn(dto);

        Page<PrescriptionResponseDTO> result = prescriptionService.list(patientId, null, null, null, pageable, Locale.ENGLISH);

        assertThat(result.getContent()).containsExactly(dto);
        verify(prescriptionRepository).findSentAcrossHospitals(patientId, Set.of(hospitalId), hospitalId,
            PrescriptionServiceImpl.NEVER_SENT, pageable);
        verify(prescriptionRepository, never()).findAll(any(Pageable.class));
    }

    @Test
    void listWhenNoFiltersFallsBackToFindAll() {
        Pageable pageable = PageRequest.of(0, 10);
        Prescription prescription = new Prescription();
        PrescriptionResponseDTO dto = PrescriptionResponseDTO.builder().id(UUID.randomUUID()).build();
        Page<Prescription> page = new PageImpl<>(List.of(prescription));

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(prescriptionRepository.findByHospital_Id(hospitalId, pageable)).thenReturn(page);
        when(prescriptionMapper.toResponseDTO(prescription)).thenReturn(dto);

        Page<PrescriptionResponseDTO> result = prescriptionService.list(null, null, null, null, pageable, Locale.ENGLISH);

        assertThat(result.getContent()).containsExactly(dto);
        verify(prescriptionRepository).findByHospital_Id(hospitalId, pageable);
    }

    /** What the mapper makes of a request: QA D1491, a new order states its frequency. */
    private static Prescription mappedOrder() {
        Prescription order = new Prescription();
        order.setFrequency(TEST_FREQUENCY);
        return order;
    }

    private PrescriptionRequestDTO buildRequest() {
        return PrescriptionRequestDTO.builder()
            .patientId(patientId)
            .staffId(staffId)
            .encounterId(encounterId)
            .medicationName(TEST_MEDICATION)
            .dosage(TEST_DOSAGE)
            .frequency(TEST_FREQUENCY)
            .duration("5d")
            .notes("Take with food")
            .build();
    }

    // ═══════════════ getPrescriptionById ═══════════════

    @Test
    void getPrescriptionByIdReturnsDto() {
        UUID id = UUID.randomUUID();
        Prescription prescription = new Prescription();
        prescription.setId(id);
        PrescriptionResponseDTO dto = PrescriptionResponseDTO.builder().id(id).build();

        // A null scope reads across tenants only for a VERIFIED super-admin.
        when(roleValidator.isSuperAdminFromJwtClaim()).thenReturn(true);
        when(prescriptionRepository.findById(id)).thenReturn(Optional.of(prescription));
        when(prescriptionMapper.toResponseDTO(prescription)).thenReturn(dto);

        assertThat(prescriptionService.getPrescriptionById(id, Locale.ENGLISH)).isSameAs(dto);
    }

    @Test
    void getPrescriptionByIdThrowsWhenNotFound() {
        UUID id = UUID.randomUUID();
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(prescriptionRepository.findById(id)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> prescriptionService.getPrescriptionById(id, Locale.ENGLISH))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    // ═══════════════ deletePrescription ═══════════════

    @Test
    void deletePrescriptionWhenExistsDeletesById() {
        UUID id = UUID.randomUUID();
        Prescription prescription = new Prescription();
        prescription.setId(id);
        // Lane K-W12 (RX1): only a proposal nobody signed is deleted.
        prescription.setStatus(com.example.hms.enums.PrescriptionStatus.DRAFT);
        when(prescriptionRepository.findById(id)).thenReturn(Optional.of(prescription));

        prescriptionService.deletePrescription(id, Locale.ENGLISH);

        verify(prescriptionRepository).deleteById(id);
    }

    /** Lane K-W12 (RX1): a signed order is withdrawn with a reason, never deleted, whoever asks. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = com.example.hms.enums.PrescriptionStatus.class,
        names = {"SIGNED", "TRANSMITTED", "CANCELLED", "DISCONTINUED"})
    void deletePrescriptionRefusesAnOrderThatWasSigned(com.example.hms.enums.PrescriptionStatus status) {
        UUID id = UUID.randomUUID();
        Prescription prescription = new Prescription();
        prescription.setId(id);
        // Signed first: a withdrawal after the signature stays an issued order (one before it is a discarded proposal).
        prescription.setStatus(com.example.hms.enums.PrescriptionStatus.SIGNED);
        prescription.setStatus(status);
        when(prescriptionRepository.findById(id)).thenReturn(Optional.of(prescription));

        assertThatThrownBy(() -> prescriptionService.deletePrescription(id, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class)
            .extracting("messageKey").isEqualTo("prescription.issued.noDelete");
        verify(prescriptionRepository, never()).deleteById(any());
    }

    @Test
    void deletePrescriptionThrowsWhenNotExists() {
        UUID id = UUID.randomUUID();
        when(prescriptionRepository.findById(id)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> prescriptionService.deletePrescription(id, Locale.ENGLISH))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    // ═══════════════ list (staff / encounter filters) ═══════════════

    @Test
    void listWhenStaffFilterProvidedUsesStaffRepository() {
        Pageable pageable = PageRequest.of(0, 5);
        Prescription prescription = new Prescription();
        PrescriptionResponseDTO dto = PrescriptionResponseDTO.builder().id(UUID.randomUUID()).build();
        Page<Prescription> page = new PageImpl<>(List.of(prescription));

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(prescriptionRepository.findByStaff_IdAndHospital_Id(staffId, hospitalId, pageable)).thenReturn(page);
        when(prescriptionMapper.toResponseDTO(prescription)).thenReturn(dto);

        Page<PrescriptionResponseDTO> result = prescriptionService.list(null, staffId, null, null, pageable, Locale.ENGLISH);

        assertThat(result.getContent()).containsExactly(dto);
        verify(prescriptionRepository).findByStaff_IdAndHospital_Id(staffId, hospitalId, pageable);
    }

    @Test
    void listWhenEncounterFilterProvidedUsesEncounterRepository() {
        Pageable pageable = PageRequest.of(0, 5);
        Prescription prescription = new Prescription();
        PrescriptionResponseDTO dto = PrescriptionResponseDTO.builder().id(UUID.randomUUID()).build();
        Page<Prescription> page = new PageImpl<>(List.of(prescription));

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(prescriptionRepository.findByEncounter_IdAndHospital_Id(encounterId, hospitalId, pageable)).thenReturn(page);
        when(prescriptionMapper.toResponseDTO(prescription)).thenReturn(dto);

        Page<PrescriptionResponseDTO> result = prescriptionService.list(null, null, encounterId, null, pageable, Locale.ENGLISH);

        assertThat(result.getContent()).containsExactly(dto);
        verify(prescriptionRepository).findByEncounter_IdAndHospital_Id(encounterId, hospitalId, pageable);
    }

    // ═══════════════ getPrescriptionsByPatientId/StaffId/EncounterId ═══════════════

    @Test
    void getPrescriptionsByPatientIdReturnsList() {
        Prescription prescription = new Prescription();
        PrescriptionResponseDTO dto = PrescriptionResponseDTO.builder().id(UUID.randomUUID()).build();

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(recordAccessPolicy.readableHospitalIds(any(), eq(patientId), eq(hospitalId))).thenReturn(Set.of(hospitalId));
        when(prescriptionRepository.findByPatient_IdAndHospital_IdIn(patientId, Set.of(hospitalId))).thenReturn(List.of(prescription));
        when(prescriptionMapper.toResponseDTO(prescription)).thenReturn(dto);

        List<PrescriptionResponseDTO> result = prescriptionService.getPrescriptionsByPatientId(patientId, Locale.ENGLISH);
        assertThat(result).containsExactly(dto);
    }

    @Test
    void getPrescriptionsByStaffIdReturnsList() {
        Prescription prescription = new Prescription();
        PrescriptionResponseDTO dto = PrescriptionResponseDTO.builder().id(UUID.randomUUID()).build();
        Page<Prescription> page = new PageImpl<>(List.of(prescription));

        when(prescriptionRepository.findByStaff_Id(eq(staffId), any(Pageable.class))).thenReturn(page);
        when(prescriptionMapper.toResponseDTO(prescription)).thenReturn(dto);

        List<PrescriptionResponseDTO> result = prescriptionService.getPrescriptionsByStaffId(staffId, Locale.ENGLISH);
        assertThat(result).containsExactly(dto);
    }

    @Test
    void getPrescriptionsByEncounterIdReturnsList() {
        Prescription prescription = new Prescription();
        PrescriptionResponseDTO dto = PrescriptionResponseDTO.builder().id(UUID.randomUUID()).build();
        Page<Prescription> page = new PageImpl<>(List.of(prescription));

        when(prescriptionRepository.findByEncounter_Id(eq(encounterId), any(Pageable.class))).thenReturn(page);
        when(prescriptionMapper.toResponseDTO(prescription)).thenReturn(dto);

        List<PrescriptionResponseDTO> result = prescriptionService.getPrescriptionsByEncounterId(encounterId, Locale.ENGLISH);
        assertThat(result).containsExactly(dto);
    }

    // ═══════════════ resolvePatient edge cases ═══════════════

    @Test
    void createPrescriptionWithPatientIdentifierByMrnResolves() {
        String mrn = "MRN-0001";
        PrescriptionRequestDTO request = PrescriptionRequestDTO.builder()
            .patientIdentifier(mrn)
            .medicationName(TEST_MEDICATION)
            .dosage(TEST_DOSAGE)
            .frequency(TEST_FREQUENCY)
            .build();

        UserRoleHospitalAssignment encounterAssignment = new UserRoleHospitalAssignment();
        encounterAssignment.setId(UUID.randomUUID());
        encounter.setAssignment(encounterAssignment);

        UUID currentUser = staff.getUser().getId();
        Prescription mappedEntity = mappedOrder();
        PrescriptionResponseDTO responseDTO = PrescriptionResponseDTO.builder().id(UUID.randomUUID()).build();

        when(patientRepository.findByUsernameOrEmail(mrn)).thenReturn(Optional.empty());
        when(patientRepository.findByMrn(mrn)).thenReturn(List.of(patient));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(staffRepository.findFirstByUserIdOrderByCreatedAtAsc(currentUser)).thenReturn(Optional.of(staff));
        when(encounterRepository.findFirstByPatient_IdAndStaff_IdAndHospital_IdOrderByEncounterDateDesc(
            patientId, staffId, hospitalId)).thenReturn(Optional.of(encounter));
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);
        when(prescriptionMapper.toEntity(request, patient, staff, encounter)).thenReturn(mappedEntity);
        when(prescriptionRepository.save(mappedEntity)).thenReturn(mappedEntity);
        when(prescriptionMapper.toResponseDTO(mappedEntity)).thenReturn(responseDTO);

        PrescriptionResponseDTO result = prescriptionService.createPrescription(request, Locale.ENGLISH);
        assertThat(result).isSameAs(responseDTO);
        verify(patientRepository).findByMrn(mrn);
    }

    @Test
    void createPrescriptionWithPatientIdentifierByUuidResolves() {
        UUID patientUuid = patientId;
        PrescriptionRequestDTO request = PrescriptionRequestDTO.builder()
            .patientIdentifier(patientUuid.toString())
            .medicationName(TEST_MEDICATION)
            .dosage(TEST_DOSAGE)
            .frequency(TEST_FREQUENCY)
            .build();

        UserRoleHospitalAssignment encounterAssignment = new UserRoleHospitalAssignment();
        encounterAssignment.setId(UUID.randomUUID());
        encounter.setAssignment(encounterAssignment);

        UUID currentUser = staff.getUser().getId();
        Prescription mappedEntity = mappedOrder();
        PrescriptionResponseDTO responseDTO = PrescriptionResponseDTO.builder().id(UUID.randomUUID()).build();

        when(patientRepository.findByUsernameOrEmail(patientUuid.toString())).thenReturn(Optional.empty());
        when(patientRepository.findByMrn(patientUuid.toString())).thenReturn(List.of());
        when(patientRepository.findByIdUnscoped(patientUuid)).thenReturn(Optional.of(patient));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(staffRepository.findFirstByUserIdOrderByCreatedAtAsc(currentUser)).thenReturn(Optional.of(staff));
        when(encounterRepository.findFirstByPatient_IdAndStaff_IdAndHospital_IdOrderByEncounterDateDesc(
            patientId, staffId, hospitalId)).thenReturn(Optional.of(encounter));
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);
        when(prescriptionMapper.toEntity(request, patient, staff, encounter)).thenReturn(mappedEntity);
        when(prescriptionRepository.save(mappedEntity)).thenReturn(mappedEntity);
        when(prescriptionMapper.toResponseDTO(mappedEntity)).thenReturn(responseDTO);

        PrescriptionResponseDTO result = prescriptionService.createPrescription(request, Locale.ENGLISH);
        assertThat(result).isSameAs(responseDTO);
    }

    @Test
    void createPrescriptionWithPatientIdentifierNotFoundThrows() {
        String identifier = "nonexistent";
        PrescriptionRequestDTO request = PrescriptionRequestDTO.builder()
            .patientIdentifier(identifier)
            .medicationName(TEST_MEDICATION)
            .dosage(TEST_DOSAGE)
            .frequency(TEST_FREQUENCY)
            .build();

        when(patientRepository.findByUsernameOrEmail(identifier)).thenReturn(Optional.empty());
        when(patientRepository.findByMrn(identifier)).thenReturn(List.of());

        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void createPrescriptionNoPatientIdOrIdentifierThrowsBusiness() {
        PrescriptionRequestDTO request = PrescriptionRequestDTO.builder()
            .medicationName(TEST_MEDICATION)
            .dosage(TEST_DOSAGE)
            .frequency(TEST_FREQUENCY)
            .build();

        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class)
            .hasMessage("A patient is required to create a prescription.");
    }

    // ═══════════════ ensureContextConsistency edge cases ═══════════════

    @Test
    void createPrescriptionWhenHospitalLinkMissingOnEncounterThrows() {
        PrescriptionRequestDTO request = buildRequest();
        encounter.setHospital(null);

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));

        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class)
            .hasMessage("Prescriptions must be linked to a hospital via an encounter.");
    }

    @Test
    void createPrescriptionWhenEncounterStaffMismatchThrows() {
        PrescriptionRequestDTO request = buildRequest();
        Staff differentStaff = new Staff();
        differentStaff.setId(UUID.randomUUID());
        encounter.setStaff(differentStaff);

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));

        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class)
            .hasMessage("The encounter belongs to a different staff member.");
    }

    @Test
    void createPrescriptionWhenStaffHospitalMismatchThrows() {
        PrescriptionRequestDTO request = buildRequest();
        Hospital differentHospital = new Hospital();
        differentHospital.setId(UUID.randomUUID());
        staff.setHospital(differentHospital);

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));

        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class)
            .hasMessage("The prescriber does not belong to the encounter's hospital.");
    }

    // ═══════════════ resolveStaffContext edge cases ═══════════════

    @Test
    void createPrescriptionWhenStaffNotFoundByIdThrows() {
        PrescriptionRequestDTO request = buildRequest();
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void createPrescriptionWhenNoStaffAndNullCurrentUserThrows() {
        PrescriptionRequestDTO request = PrescriptionRequestDTO.builder()
            .patientId(patientId)
            .medicationName(TEST_MEDICATION)
            .dosage(TEST_DOSAGE)
            .frequency(TEST_FREQUENCY)
            .build();

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(authService.getCurrentUserId()).thenReturn(null);

        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class)
            .hasMessage("No prescriber could be determined for the current user.");
    }

    @Test
    void createPrescriptionWhenNoStaffFoundForCurrentUserThrows() {
        PrescriptionRequestDTO request = PrescriptionRequestDTO.builder()
            .patientId(patientId)
            .medicationName(TEST_MEDICATION)
            .dosage(TEST_DOSAGE)
            .frequency(TEST_FREQUENCY)
            .build();

        UUID currentUser = staff.getUser().getId();
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(staffRepository.findFirstByUserIdOrderByCreatedAtAsc(currentUser)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class)
            .hasMessage("No prescriber could be determined for the current user.");
    }

    // ═══════════════ resolveEncounterContext edge cases ═══════════════

    @Test
    void createPrescriptionWhenEncounterNotFoundByIdThrows() {
        PrescriptionRequestDTO request = buildRequest();
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    // ═══════════════ allergy checks ═══════════════

    @Test
    void createPrescriptionWithSevereAllergyNoOverrideThrowsBusiness() {
        PrescriptionRequestDTO request = buildRequest();
        UserRoleHospitalAssignment encounterAssignment = new UserRoleHospitalAssignment();
        encounterAssignment.setId(UUID.randomUUID());
        encounterAssignment.setHospital(encounter.getHospital());
        encounter.setAssignment(encounterAssignment);

        UUID currentUser = staff.getUser().getId();

        PatientAllergy allergy = new PatientAllergy();
        allergy.setActive(true);
        allergy.setAllergenDisplay("Ibuprofen");
        allergy.setSeverity(com.example.hms.enums.AllergySeverity.SEVERE);
        allergy.setReaction("Anaphylaxis");

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);
        when(patientAllergyRepository.findByPatient_Id(patientId))
            .thenReturn(List.of(allergy));

        // QA r81 review F4: the refusal names its source once (« Alerte allergie : » not twice).
        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("Allergy alert")
            .satisfies(e -> assertThat(e.getMessage().split("Allergy alert", -1)).hasSize(2));
    }

    @Test
    void createPrescriptionWithSevereAllergyRefusesShortOverrideReasons() {
        PrescriptionRequestDTO request = buildRequest();
        request.setForceOverride(true);
        UserRoleHospitalAssignment encounterAssignment = new UserRoleHospitalAssignment();
        encounterAssignment.setId(UUID.randomUUID());
        encounterAssignment.setHospital(encounter.getHospital());
        encounter.setAssignment(encounterAssignment);

        UUID currentUser = staff.getUser().getId();

        PatientAllergy allergy = new PatientAllergy();
        allergy.setActive(true);
        allergy.setAllergenDisplay("Ibuprofen");
        allergy.setSeverity(com.example.hms.enums.AllergySeverity.SEVERE);
        allergy.setReaction("Anaphylaxis");

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);
        when(patientAllergyRepository.findByPatient_Id(patientId))
            .thenReturn(List.of(allergy));

        for (String reason : List.of("ok", "          ", "123456789")) {
            request.setOverrideReason(reason);
            assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
                .isInstanceOf(com.example.hms.cdshooks.CdsCriticalBlockException.class);
        }
        verify(prescriptionRepository, never()).save(any());
    }

    @Test
    void createPrescriptionWithSevereAllergyAndOverrideProceeds() {
        PrescriptionRequestDTO request = PrescriptionRequestDTO.builder()
            .patientId(patientId)
            .staffId(staffId)
            .encounterId(encounterId)
            .medicationName(TEST_MEDICATION)
            .dosage(TEST_DOSAGE)
            .frequency(TEST_FREQUENCY)
            .forceOverride(true)
            .overrideReason("Benefit outweighs risk, monitored")
            .build();

        UserRoleHospitalAssignment encounterAssignment = new UserRoleHospitalAssignment();
        encounterAssignment.setId(UUID.randomUUID());
        encounterAssignment.setHospital(encounter.getHospital());
        encounter.setAssignment(encounterAssignment);

        UUID currentUser = staff.getUser().getId();
        Prescription mappedEntity = mappedOrder();
        PrescriptionResponseDTO responseDTO = PrescriptionResponseDTO.builder().id(UUID.randomUUID()).build();

        PatientAllergy allergy = new PatientAllergy();
        allergy.setActive(true);
        allergy.setAllergenDisplay("Ibuprofen");
        allergy.setSeverity(com.example.hms.enums.AllergySeverity.SEVERE);
        allergy.setReaction("Rash");

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);
        when(patientAllergyRepository.findByPatient_Id(patientId))
            .thenReturn(List.of(allergy));
        when(prescriptionMapper.toEntity(request, patient, staff, encounter)).thenReturn(mappedEntity);
        when(prescriptionRepository.save(mappedEntity)).thenReturn(mappedEntity);
        when(prescriptionMapper.toResponseDTO(mappedEntity)).thenReturn(responseDTO);

        PrescriptionResponseDTO result = prescriptionService.createPrescription(request, Locale.ENGLISH);
        assertThat(result).isSameAs(responseDTO);
        assertThat(mappedEntity.getOverrideReason()).isEqualTo("Benefit outweighs risk, monitored");
        assertThat(mappedEntity.isAllergiesReviewed()).isTrue();
        org.mockito.ArgumentCaptor<com.example.hms.payload.dto.AuditEventRequestDTO> audit =
            org.mockito.ArgumentCaptor.forClass(com.example.hms.payload.dto.AuditEventRequestDTO.class);
        verify(auditEventLogService).logEvent(audit.capture());
        assertThat(audit.getValue().getEventType())
            .isEqualTo(com.example.hms.enums.AuditEventType.PRESCRIPTION_ALLERGY_OVERRIDDEN);
        assertThat(audit.getValue().getUserId()).isEqualTo(currentUser);
        // the free-text reason never lands in the unencrypted audit row
        assertThat(String.valueOf(audit.getValue().getDetails())).doesNotContain("Benefit");
        assertThat(audit.getValue().getEventDescription()).doesNotContain("Benefit");
    }

    // ═══════════════ QA D1183 / D1149 round 23: INN class + safety net ═══════════════

    /** QA D1183: an active catalogue item (this hospital's or the national list) named {@code generic}. */
    private void stubCatalogueKnows(String generic) {
        com.example.hms.model.medication.MedicationCatalogItem item =
            new com.example.hms.model.medication.MedicationCatalogItem();
        item.setId(UUID.randomUUID());
        item.setNameFr(generic);
        item.setGenericName(generic);
        lenient().when(catalogRepo.findActivePage(any(), any()))
            .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(item)));
    }

    private PrescriptionRequestDTO d1183Request(String medication, boolean force, String reason) {
        return PrescriptionRequestDTO.builder()
            .patientId(patientId).staffId(staffId).encounterId(encounterId)
            .medicationName(medication).dosage(TEST_DOSAGE).frequency(TEST_FREQUENCY)
            .forceOverride(force).overrideReason(reason)
            .build();
    }

    private void d1183StubCreate(String allergen) {
        UserRoleHospitalAssignment encounterAssignment = new UserRoleHospitalAssignment();
        encounterAssignment.setId(UUID.randomUUID());
        encounterAssignment.setHospital(encounter.getHospital());
        encounter.setAssignment(encounterAssignment);
        UUID currentUser = staff.getUser().getId();
        PatientAllergy allergy = new PatientAllergy();
        allergy.setActive(true);
        allergy.setAllergenDisplay(allergen);
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);
        when(patientAllergyRepository.findByPatient_Id(patientId)).thenReturn(List.of(allergy));
    }

    @org.junit.jupiter.params.ParameterizedTest(name = "create {1} typed free-text, allergy {0}: blocked")
    @org.junit.jupiter.params.provider.CsvSource({
        "Sulfamides, Septrin", "Sulfamides, Septrin forte", "Sulfamides, Fansidar", "Sulfamides, Eusaprim",
        "Sulfamides, Bactrim", "Pénicilline, Totapen", "Pénicilline, Orbénine", "Pénicilline, Ospen",
        "Pénicilline, Augmentin",
    })
    void d1183_everyQaBrandTypedFreeTextIsBlockedAtCreation(String allergen, String medication) {
        d1183StubCreate(allergen);
        PrescriptionRequestDTO request = d1183Request(medication, false, null);
        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.FRENCH))
            .isInstanceOf(com.example.hms.cdshooks.CdsCriticalBlockException.class);
        verify(prescriptionRepository, never()).save(any());
    }

    @org.junit.jupiter.params.ParameterizedTest(name = "create {1} picked from the catalogue, allergy {0}: blocked")
    @org.junit.jupiter.params.provider.CsvSource({
        "Sulfamides, Septrin, Sulfaméthoxazole + Triméthoprime",
        "Sulfamides, Septrin forte, Sulfaméthoxazole + Triméthoprime",
        "Sulfamides, Fansidar, Sulfadoxine + Pyriméthamine",
        "Sulfamides, Eusaprim, Sulfaméthoxazole + Triméthoprime",
        "Sulfamides, Bactrim, Sulfaméthoxazole + Triméthoprime",
        "Pénicilline, Totapen, Ampicilline",
        "Pénicilline, Orbénine, Cloxacilline",
        "Pénicilline, Ospen, Phénoxyméthylpénicilline",
        "Pénicilline, Augmentin, Amoxicilline + acide clavulanique",
    })
    void d1183_everyQaBrandPickedFromTheCatalogueIsBlockedAtCreation(String allergen, String brand, String generic) {
        d1183StubCreate(allergen);
        com.example.hms.model.medication.MedicationCatalogItem item =
            new com.example.hms.model.medication.MedicationCatalogItem();
        item.setId(UUID.randomUUID());
        item.setNameFr(brand);
        item.setGenericName(generic);
        PrescriptionRequestDTO request = d1183Request(brand, false, null);
        request.setMedicationCatalogItemId(item.getId());
        lenient().when(catalogRepo.findByIdAndHospital_Id(item.getId(), hospitalId))
            .thenReturn(Optional.of(item));
        lenient().when(catalogRepo.findActivePage(any(), any()))
            .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(item)));
        lenient().when(catalogRepo.findByHospital_IdAndActiveTrue(any(), any()))
            .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(item)));
        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.FRENCH))
            .isInstanceOf(com.example.hms.cdshooks.CdsCriticalBlockException.class);
        verify(prescriptionRepository, never()).save(any());
    }

    @Test
    void d1183_anUnknownFreeTextNameWithAClassAllergyNeedsAnAcknowledgement() {
        d1183StubCreate("Pénicilline");
        PrescriptionRequestDTO request = d1183Request("Zorbalix 500 mg", false, null);
        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.FRENCH))
            .isInstanceOfSatisfying(com.example.hms.cdshooks.CdsCriticalBlockException.class, ex ->
                assertThat(ex.getCards()).singleElement().satisfies(card -> {
                    assertThat(card.indicator())
                        .isEqualTo(com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard.Indicator.CRITICAL);
                    assertThat(card.summary()).contains("Zorbalix").contains("Pénicilline");
                }));
        verify(prescriptionRepository, never()).save(any());
    }

    @Test
    void d1183_theSafetyNetAcknowledgementIsRecordedAndAudited() {
        PrescriptionRequestDTO request =
            d1183Request("Zorbalix 500 mg", true, "Checked with the pharmacist: not a penicillin");
        d1183StubCreate("Pénicilline");
        Prescription mappedEntity = mappedOrder();
        when(prescriptionMapper.toEntity(request, patient, staff, encounter)).thenReturn(mappedEntity);
        when(prescriptionRepository.save(mappedEntity)).thenReturn(mappedEntity);
        when(prescriptionMapper.toResponseDTO(mappedEntity)).thenReturn(PrescriptionResponseDTO.builder().build());

        prescriptionService.createPrescription(request, Locale.FRENCH);

        assertThat(mappedEntity.isAllergiesReviewed()).isTrue();
        assertThat(mappedEntity.getOverrideReason()).isEqualTo("Checked with the pharmacist: not a penicillin");
        verify(auditEventLogService).logEvent(org.mockito.ArgumentMatchers.argThat(e ->
            e.getEventType() == com.example.hms.enums.AuditEventType.PRESCRIPTION_ALLERGY_OVERRIDDEN));
    }

    @Test
    void d1183_anUnknownNameWithoutAClassAllergyIsNotBlocked() {
        PrescriptionRequestDTO request = d1183Request("Zorbalix 500 mg", false, null);
        d1183StubCreate("Latex");
        Prescription mappedEntity = mappedOrder();
        when(prescriptionMapper.toEntity(request, patient, staff, encounter)).thenReturn(mappedEntity);
        when(prescriptionRepository.save(mappedEntity)).thenReturn(mappedEntity);
        when(prescriptionMapper.toResponseDTO(mappedEntity)).thenReturn(PrescriptionResponseDTO.builder().build());

        prescriptionService.createPrescription(request, Locale.FRENCH);

        assertThat(mappedEntity.isAllergiesReviewed()).isFalse();
    }

    @Test
    void d1488_aDraftIsNotSignedForAPatientWhoHasDied() {
        UUID prescriberUserId = UUID.randomUUID();
        Prescription rx = signablePrescription(prescriberUserId);
        rx.getPatient().setDeceasedAt(java.time.LocalDateTime.now().minusHours(1));
        when(prescriptionRepository.findById(rx.getId())).thenReturn(java.util.Optional.of(rx));
        UUID rxId = rx.getId();

        assertThatThrownBy(() -> prescriptionService.signPrescription(rxId, null, Locale.FRENCH))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class);
        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.DRAFT);
    }

    @Test
    void d1183_aTotapenDraftSavedBeforeTheRuleIsNotSignedWithoutAnAcknowledgement() {
        UUID prescriberUserId = UUID.randomUUID();
        Prescription rx = signablePrescription(prescriberUserId);
        rx.setMedicationName("Totapen 1 g");
        PatientAllergy allergy = new PatientAllergy();
        allergy.setActive(true);
        allergy.setAllergenDisplay("Pénicilline");
        stubSignable(rx, prescriberUserId);
        when(patientAllergyRepository.findByPatient_Id(rx.getPatient().getId())).thenReturn(List.of(allergy));
        UUID rxId = rx.getId();

        assertThatThrownBy(() -> prescriptionService.signPrescription(rxId, null, Locale.FRENCH))
            .isInstanceOf(com.example.hms.cdshooks.CdsCriticalBlockException.class);
        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.DRAFT);
        assertThat(rx.getSignatureValue()).isNull();
    }

    @Test
    void d1183_theSignerMayAcknowledgeTheAllergyAtTheSignatureAndItIsRecorded() {
        UUID prescriberUserId = UUID.randomUUID();
        Prescription rx = signablePrescription(prescriberUserId);
        rx.setMedicationName("Septrin forte");
        PatientAllergy allergy = new PatientAllergy();
        allergy.setActive(true);
        allergy.setAllergenDisplay("Sulfamides");
        allergy.setId(UUID.randomUUID());
        stubSignable(rx, prescriberUserId);
        when(patientAllergyRepository.findByPatient_Id(rx.getPatient().getId())).thenReturn(List.of(allergy));
        when(prescriptionRepository.save(any(Prescription.class))).thenAnswer(i -> i.getArgument(0));
        when(prescriptionMapper.toResponseDTO(any(Prescription.class))).thenReturn(new PrescriptionResponseDTO());
        String token = policy3_tokenOfARefusal(rx);

        prescriptionService.signPrescription(rx.getId(),
            com.example.hms.payload.dto.SignPrescriptionRequestDTO.builder()
                .allergyOverrideReason("Tolerated co-trimoxazole in 2025, documented")
                .doseExceptionToken(token).build(),
            Locale.FRENCH);

        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.SIGNED);
        assertThat(rx.isAllergiesReviewed()).isTrue();
        assertThat(rx.getOverrideReason()).isEqualTo("Tolerated co-trimoxazole in 2025, documented");
        // r23 residual: an acknowledgement given at the signature says so in
        // the audit log (it read "recorded on edit", an edit nobody made).
        // Policy 3: the row names the signer, the allergy the warning named and the reason's digest.
        verify(auditEventLogService).logEvent(org.mockito.ArgumentMatchers.argThat(e ->
            e.getEventType() == com.example.hms.enums.AuditEventType.PRESCRIPTION_ALLERGY_OVERRIDDEN
                && "Allergy override recorded at signature".equals(e.getEventDescription())
                && prescriberUserId.equals(e.getUserId())
                && String.valueOf(e.getDetails()).contains("\"allergyId\":\"" + allergy.getId() + "\"")
                && String.valueOf(e.getDetails()).contains("\"warning\":\"documented\"")
                && String.valueOf(e.getDetails()).contains("\"reasonSha256\":")
                && String.valueOf(e.getDetails()).contains("\"signedAt\":")
                && !String.valueOf(e.getDetails()).contains("co-trimoxazole")));
    }

    /* ── Policy 3 (2026-11-09, provisional): the reason is the signer's, for the allergy named ── */

    /** The token a refused signature put on its allergy card. */
    private String policy3_tokenOfARefusal(Prescription rx) {
        com.example.hms.cdshooks.CdsCriticalBlockException refused = catchThrowableOfType(
            com.example.hms.cdshooks.CdsCriticalBlockException.class,
            () -> prescriptionService.signPrescription(rx.getId(), null, Locale.ENGLISH));
        assertThat(refused).as("the allergy stop refuses a signature with no reason").isNotNull();
        assertThat(refused.getField()).isEqualTo("allergyOverrideReason");
        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.DRAFT);
        String key = refused.getCards().get(refused.getCards().size() - 1).exceptionKey();
        assertThat(key).startsWith(PrescriptionServiceImpl.ALLERGY_KEY_PREFIX);
        return key;
    }

    private Prescription policy3_acknowledgedAtCreation(UUID prescriberUserId, PatientAllergy allergy) {
        Prescription rx = signablePrescription(prescriberUserId);
        rx.setMedicationName("Totapen 1 g");
        rx.setVersion(2L);
        // QA rounds 38-40: acknowledged at creation, then signed with no reason - and it was signed.
        rx.setAllergiesReviewed(true);
        rx.setOverrideReason("reviewed");
        stubSignable(rx, prescriberUserId);
        lenient().when(patientAllergyRepository.findByPatient_Id(rx.getPatient().getId())).thenReturn(List.of(allergy));
        lenient().when(prescriptionRepository.save(any(Prescription.class))).thenAnswer(i -> i.getArgument(0));
        lenient().when(prescriptionMapper.toResponseDTO(any(Prescription.class))).thenReturn(new PrescriptionResponseDTO());
        return rx;
    }

    private static PatientAllergy policy3_allergy(String allergen) {
        PatientAllergy allergy = new PatientAllergy();
        allergy.setId(UUID.randomUUID());
        allergy.setActive(true);
        allergy.setAllergenDisplay(allergen);
        return allergy;
    }

    @Test
    void policy3_anOrderAcknowledgedAtCreationIsNotSignedWithoutTheSignersReason() {
        UUID prescriberUserId = UUID.randomUUID();
        Prescription rx = policy3_acknowledgedAtCreation(prescriberUserId, policy3_allergy("Pénicilline"));
        UUID rxId = rx.getId();

        assertThatThrownBy(() -> prescriptionService.signPrescription(rxId, null, Locale.FRENCH))
            .isInstanceOfSatisfying(com.example.hms.cdshooks.CdsCriticalBlockException.class, ex -> {
                assertThat(ex.getField()).isEqualTo("allergyOverrideReason");
                assertThat(ex.getCards()).hasSize(1);
                assertThat(ex.getCards().get(0).exceptionKey()).startsWith(PrescriptionServiceImpl.ALLERGY_KEY_PREFIX);
            });
        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.DRAFT);
        assertThat(rx.getSignatureValue()).isNull();
    }

    @Test
    void policy3_aBlankReasonWithTheTokenIsRefused() {
        UUID prescriberUserId = UUID.randomUUID();
        Prescription rx = policy3_acknowledgedAtCreation(prescriberUserId, policy3_allergy("Pénicilline"));
        String token = policy3_tokenOfARefusal(rx);
        UUID rxId = rx.getId();
        com.example.hms.payload.dto.SignPrescriptionRequestDTO blank =
            com.example.hms.payload.dto.SignPrescriptionRequestDTO.builder()
                .allergyOverrideReason("   ").doseExceptionToken(token).build();

        for (String reason : List.of("ok", "          ", "123456789")) {
            blank.setAllergyOverrideReason(reason);
            assertThatThrownBy(() -> prescriptionService.signPrescription(rxId, blank, Locale.FRENCH))
                .isInstanceOf(com.example.hms.cdshooks.CdsCriticalBlockException.class);
        }
        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.DRAFT);
    }

    @Test
    void policy3_aReasonWithoutTheTokenAcknowledgesNoAllergy() {
        UUID prescriberUserId = UUID.randomUUID();
        Prescription rx = policy3_acknowledgedAtCreation(prescriberUserId, policy3_allergy("Pénicilline"));
        UUID rxId = rx.getId();
        com.example.hms.payload.dto.SignPrescriptionRequestDTO reasonOnly =
            com.example.hms.payload.dto.SignPrescriptionRequestDTO.builder()
                .allergyOverrideReason("Tolerated amoxicillin last year").build();

        assertThatThrownBy(() -> prescriptionService.signPrescription(rxId, reasonOnly, Locale.FRENCH))
            .isInstanceOfSatisfying(com.example.hms.cdshooks.CdsCriticalBlockException.class, ex ->
                assertThat(ex.getField()).isEqualTo("allergyOverrideReason"));
        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.DRAFT);
    }

    @Test
    void policy3_anAcknowledgementOfOneAllergyDoesNotAnswerAnother() {
        UUID prescriberUserId = UUID.randomUUID();
        PatientAllergy first = policy3_allergy("Pénicilline");
        Prescription rx = policy3_acknowledgedAtCreation(prescriberUserId, first);
        String token = policy3_tokenOfARefusal(rx);
        // A more severe penicillin allergy recorded since: the warning now names that one.
        PatientAllergy second = policy3_allergy("Pénicilline");
        second.setSeverity(com.example.hms.enums.AllergySeverity.LIFE_THREATENING);
        when(patientAllergyRepository.findByPatient_Id(rx.getPatient().getId())).thenReturn(List.of(first, second));
        UUID rxId = rx.getId();
        com.example.hms.payload.dto.SignPrescriptionRequestDTO stale =
            com.example.hms.payload.dto.SignPrescriptionRequestDTO.builder()
                .allergyOverrideReason("Tolerated amoxicillin last year").doseExceptionToken(token).build();

        assertThatThrownBy(() -> prescriptionService.signPrescription(rxId, stale, Locale.FRENCH))
            .isInstanceOfSatisfying(com.example.hms.cdshooks.CdsCriticalBlockException.class, ex ->
                assertThat(ex.getCards().get(0).exceptionKey()).isNotEqualTo(token));
        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.DRAFT);
    }

    @Test
    void rexReview_changedSeverityOfSameAllergyInvalidatesAcknowledgement() {
        UUID prescriberUserId = UUID.randomUUID();
        PatientAllergy allergy = policy3_allergy("Pénicilline");
        allergy.setSeverity(com.example.hms.enums.AllergySeverity.MILD);
        Prescription rx = policy3_acknowledgedAtCreation(prescriberUserId, allergy);
        String token = policy3_tokenOfARefusal(rx);
        // Review of #1104 (P1): the same row is edited in place; neither its id nor the order's version moves.
        allergy.setSeverity(com.example.hms.enums.AllergySeverity.LIFE_THREATENING);
        UUID rxId = rx.getId();
        com.example.hms.payload.dto.SignPrescriptionRequestDTO stale =
            com.example.hms.payload.dto.SignPrescriptionRequestDTO.builder()
                .allergyOverrideReason("Mild rash only, tolerated").doseExceptionToken(token).build();

        assertThatThrownBy(() -> prescriptionService.signPrescription(rxId, stale, Locale.FRENCH))
            .isInstanceOfSatisfying(com.example.hms.cdshooks.CdsCriticalBlockException.class, ex -> {
                assertThat(ex.getField()).isEqualTo("allergyOverrideReason");
                assertThat(ex.getCards().get(0).exceptionKey()).isNotEqualTo(token);
            });
        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.DRAFT);
        assertThat(rx.getSignatureValue()).isNull();
    }

    @Test
    void policy3_anAllergyEditInvalidatesOnlyThatAllergysAcknowledgement() {
        UUID prescriberUserId = UUID.randomUUID();
        PatientAllergy penicillin = policy3_allergy("Pénicilline");
        PatientAllergy peanut = policy3_allergy("Arachide");
        Prescription rx = policy3_acknowledgedAtCreation(prescriberUserId, penicillin);
        when(patientAllergyRepository.findByPatient_Id(rx.getPatient().getId())).thenReturn(List.of(penicillin, peanut));
        String first = policy3_tokenOfARefusal(rx);
        UUID rxId = rx.getId();

        // The allergy the warning names is edited: its acknowledgement no longer answers it.
        penicillin.setReaction("Anaphylaxie");
        com.example.hms.cdshooks.CdsCriticalBlockException refused = catchThrowableOfType(
            com.example.hms.cdshooks.CdsCriticalBlockException.class,
            () -> prescriptionService.signPrescription(rxId,
                com.example.hms.payload.dto.SignPrescriptionRequestDTO.builder()
                    .allergyOverrideReason("Tolerated").doseExceptionToken(first).build(), Locale.FRENCH));
        assertThat(refused).isNotNull();
        String current = refused.getCards().get(0).exceptionKey();
        assertThat(current).isNotEqualTo(first);

        // Another allergy the warning does not name is edited: the current acknowledgement still stands.
        peanut.setReaction("Urticaire");
        peanut.setSeverity(com.example.hms.enums.AllergySeverity.SEVERE);
        prescriptionService.signPrescription(rxId,
            com.example.hms.payload.dto.SignPrescriptionRequestDTO.builder()
                .allergyOverrideReason("Tolerated under observation").doseExceptionToken(current).build(),
            Locale.FRENCH);

        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.SIGNED);
    }

    @Test
    void policy3_theSignersReasonWithTheTokenSignsAndIsRecorded() {
        UUID prescriberUserId = UUID.randomUUID();
        Prescription rx = policy3_acknowledgedAtCreation(prescriberUserId, policy3_allergy("Pénicilline"));
        String token = policy3_tokenOfARefusal(rx);

        prescriptionService.signPrescription(rx.getId(),
            com.example.hms.payload.dto.SignPrescriptionRequestDTO.builder()
                .allergyOverrideReason("Skin test negative 2026-10").doseExceptionToken(token).build(),
            Locale.FRENCH);

        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.SIGNED);
        assertThat(rx.getSignedAt()).isNotNull();
        assertThat(rx.getSignedBy()).isNotNull();
        // The creation reason is kept, the signer's is beside it.
        assertThat(rx.getOverrideReason()).contains("reviewed").contains("Skin test negative 2026-10");
    }

    @Test
    void policy3_theUrgentFlagDoesNotSkipTheAllergyReason() {
        UUID prescriberUserId = UUID.randomUUID();
        Prescription rx = policy3_acknowledgedAtCreation(prescriberUserId, policy3_allergy("Pénicilline"));
        UUID rxId = rx.getId();
        com.example.hms.payload.dto.SignPrescriptionRequestDTO urgent =
            com.example.hms.payload.dto.SignPrescriptionRequestDTO.builder().urgentDoseException(true).build();

        assertThatThrownBy(() -> prescriptionService.signPrescription(rxId, urgent, Locale.FRENCH))
            .isInstanceOfSatisfying(com.example.hms.cdshooks.CdsCriticalBlockException.class, ex ->
                assertThat(ex.getField()).isEqualTo("allergyOverrideReason"));
        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.DRAFT);
    }

    @Test
    void policy3_aReasonNeverPassesANonOverridableContraindication() {
        UUID prescriberUserId = UUID.randomUUID();
        Prescription rx = policy3_acknowledgedAtCreation(prescriberUserId, policy3_allergy("Pénicilline"));
        when(cdsRuleEngine.evaluateProposedPrescription(any(), any(),
            any(com.example.hms.cdshooks.rules.CdsRuleEngine.ProposedOrder.class)))
            .thenReturn(List.of(new com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard("Above the absolute daily maximum",
                null, com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard.Indicator.CRITICAL,
                new com.example.hms.cdshooks.dto.CdsHookDtos.Source("Dose", null, null),
                null, null, null, UUID.randomUUID().toString(), Boolean.TRUE)));
        UUID rxId = rx.getId();
        com.example.hms.payload.dto.SignPrescriptionRequestDTO withReason =
            com.example.hms.payload.dto.SignPrescriptionRequestDTO.builder()
                .allergyOverrideReason("I accept the risk").doseExceptionToken("allergy:anything").build();

        assertThatThrownBy(() -> prescriptionService.signPrescription(rxId, withReason, Locale.FRENCH))
            .isInstanceOfSatisfying(com.example.hms.cdshooks.CdsCriticalBlockException.class, ex ->
                assertThat(ex.getCards()).anyMatch(com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard::blocksOverride));
        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.DRAFT);
        assertThat(rx.getSignatureValue()).isNull();
    }

    @Test
    void updateThatNoLongerConflictsClearsTheStaleAllergyOverrideAndAuditsIt() {
        UUID prescriptionId = UUID.randomUUID();
        PrescriptionRequestDTO request = buildRequest();
        Prescription existing = new Prescription();
        existing.setId(prescriptionId);
        existing.setOverrideReason("old reason");
        existing.setAllergiesReviewed(true);

        UserRoleHospitalAssignment staffAssignment = new UserRoleHospitalAssignment();
        staffAssignment.setId(UUID.randomUUID());
        staffAssignment.setHospital(encounter.getHospital());
        staff.setAssignment(staffAssignment);
        UUID currentUser = staff.getUser().getId();

        when(prescriptionRepository.findByIdForUpdate(prescriptionId)).thenReturn(Optional.of(existing));
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);
        when(prescriptionRepository.save(existing)).thenReturn(existing);
        when(prescriptionMapper.toResponseDTO(existing)).thenReturn(PrescriptionResponseDTO.builder().id(prescriptionId).build());

        prescriptionService.updatePrescription(prescriptionId, request, Locale.ENGLISH);

        assertThat(existing.getOverrideReason()).isNull();
        assertThat(existing.isAllergiesReviewed()).isFalse();
        verify(auditEventLogService).logEvent(org.mockito.ArgumentMatchers.argThat(e ->
            e.getEventType() == com.example.hms.enums.AuditEventType.PRESCRIPTION_ALLERGY_OVERRIDDEN));
    }

    @Test
    void createPrescriptionWithLifeThreateningAllergyNoOverrideThrows() {
        PrescriptionRequestDTO request = buildRequest();
        UserRoleHospitalAssignment encounterAssignment = new UserRoleHospitalAssignment();
        encounterAssignment.setId(UUID.randomUUID());
        encounterAssignment.setHospital(encounter.getHospital());
        encounter.setAssignment(encounterAssignment);

        UUID currentUser = staff.getUser().getId();

        PatientAllergy allergy = new PatientAllergy();
        allergy.setActive(true);
        allergy.setAllergenDisplay("Ibuprofen");
        allergy.setSeverity(com.example.hms.enums.AllergySeverity.LIFE_THREATENING);
        allergy.setReaction("Anaphylaxis");

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);
        when(patientAllergyRepository.findByPatient_Id(patientId))
            .thenReturn(List.of(allergy));

        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("Allergy alert");
    }

    @Test
    void createPrescriptionWithMildAllergyNoOverrideIsRefused() {
        PrescriptionRequestDTO request = buildRequest();
        UserRoleHospitalAssignment encounterAssignment = new UserRoleHospitalAssignment();
        encounterAssignment.setId(UUID.randomUUID());
        encounterAssignment.setHospital(encounter.getHospital());
        encounter.setAssignment(encounterAssignment);

        UUID currentUser = staff.getUser().getId();
        Prescription mappedEntity = mappedOrder();
        PrescriptionResponseDTO responseDTO = PrescriptionResponseDTO.builder().id(UUID.randomUUID()).build();

        PatientAllergy allergy = new PatientAllergy();
        allergy.setActive(true);
        allergy.setAllergenDisplay("Ibuprofen");
        allergy.setSeverity(com.example.hms.enums.AllergySeverity.MILD);
        allergy.setReaction("Mild rash");

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);
        when(patientAllergyRepository.findByPatient_Id(patientId))
            .thenReturn(List.of(allergy));

        // QA D83: any documented allergy that matches needs an explicit override.
        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("Allergy alert");
        assertThat(mappedEntity.getOverrideReason()).isNull();
        assertThat(responseDTO).isNotNull();
    }

    @Test
    void createPrescriptionWithNullSeverityAllergyNoOverrideIsRefused() {
        PrescriptionRequestDTO request = buildRequest();
        UserRoleHospitalAssignment encounterAssignment = new UserRoleHospitalAssignment();
        encounterAssignment.setId(UUID.randomUUID());
        encounterAssignment.setHospital(encounter.getHospital());
        encounter.setAssignment(encounterAssignment);

        UUID currentUser = staff.getUser().getId();
        Prescription mappedEntity = mappedOrder();
        PrescriptionResponseDTO responseDTO = PrescriptionResponseDTO.builder().id(UUID.randomUUID()).build();

        PatientAllergy allergy = new PatientAllergy();
        allergy.setActive(true);
        allergy.setAllergenDisplay("Ibuprofen");
        allergy.setSeverity(null);
        allergy.setReaction(null);

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);
        when(patientAllergyRepository.findByPatient_Id(patientId))
            .thenReturn(List.of(allergy));

        // QA D83: any documented allergy that matches needs an explicit override.
        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("Allergy alert");
        assertThat(mappedEntity.getOverrideReason()).isNull();
        assertThat(responseDTO).isNotNull();
    }

    @Test
    void createPrescriptionWithInactiveAllergySkipsCheck() {
        PrescriptionRequestDTO request = buildRequest();
        UserRoleHospitalAssignment encounterAssignment = new UserRoleHospitalAssignment();
        encounterAssignment.setId(UUID.randomUUID());
        encounterAssignment.setHospital(encounter.getHospital());
        encounter.setAssignment(encounterAssignment);

        UUID currentUser = staff.getUser().getId();
        Prescription mappedEntity = mappedOrder();
        PrescriptionResponseDTO responseDTO = PrescriptionResponseDTO.builder().id(UUID.randomUUID()).build();

        PatientAllergy allergy = new PatientAllergy();
        allergy.setActive(false); // inactive
        allergy.setAllergenDisplay("Ibuprofen");
        allergy.setSeverity(com.example.hms.enums.AllergySeverity.SEVERE);

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);
        when(patientAllergyRepository.findByPatient_Id(patientId))
            .thenReturn(List.of(allergy));
        when(prescriptionMapper.toEntity(request, patient, staff, encounter)).thenReturn(mappedEntity);
        when(prescriptionRepository.save(mappedEntity)).thenReturn(mappedEntity);
        when(prescriptionMapper.toResponseDTO(mappedEntity)).thenReturn(responseDTO);

        PrescriptionResponseDTO result = prescriptionService.createPrescription(request, Locale.ENGLISH);
        assertThat(result).isSameAs(responseDTO);
    }

    @org.junit.jupiter.params.ParameterizedTest(name = "{0}")
    @org.junit.jupiter.params.provider.EnumSource(value = com.example.hms.enums.AllergyVerificationStatus.class,
        names = {"REFUTED", "ENTERED_IN_ERROR"})
    @org.junit.jupiter.api.DisplayName("QA r117 RT-N: a refuted or entered-in-error allergy does not stop the order")
    void createPrescriptionWithAnAllergyThatIsNotCurrentSkipsCheck(com.example.hms.enums.AllergyVerificationStatus status) {
        PrescriptionRequestDTO request = buildRequest();
        UserRoleHospitalAssignment encounterAssignment = new UserRoleHospitalAssignment();
        encounterAssignment.setId(UUID.randomUUID());
        encounterAssignment.setHospital(encounter.getHospital());
        encounter.setAssignment(encounterAssignment);

        UUID currentUser = staff.getUser().getId();
        Prescription mappedEntity = mappedOrder();
        PrescriptionResponseDTO responseDTO = PrescriptionResponseDTO.builder().id(UUID.randomUUID()).build();

        PatientAllergy allergy = new PatientAllergy();
        allergy.setActive(true); // still active: only the verification says it is not the patient's
        allergy.setVerificationStatus(status);
        allergy.setAllergenDisplay("Ibuprofen");
        allergy.setSeverity(com.example.hms.enums.AllergySeverity.SEVERE);

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);
        when(patientAllergyRepository.findByPatient_Id(patientId))
            .thenReturn(List.of(allergy));
        when(prescriptionMapper.toEntity(request, patient, staff, encounter)).thenReturn(mappedEntity);
        when(prescriptionRepository.save(mappedEntity)).thenReturn(mappedEntity);
        when(prescriptionMapper.toResponseDTO(mappedEntity)).thenReturn(responseDTO);

        PrescriptionResponseDTO result = prescriptionService.createPrescription(request, Locale.ENGLISH);
        assertThat(result).isSameAs(responseDTO);
    }

    @Test
    void createPrescriptionWithNonMatchingAllergenProceeds() {
        PrescriptionRequestDTO request = buildRequest();
        UserRoleHospitalAssignment encounterAssignment = new UserRoleHospitalAssignment();
        encounterAssignment.setId(UUID.randomUUID());
        encounterAssignment.setHospital(encounter.getHospital());
        encounter.setAssignment(encounterAssignment);

        UUID currentUser = staff.getUser().getId();
        Prescription mappedEntity = mappedOrder();
        PrescriptionResponseDTO responseDTO = PrescriptionResponseDTO.builder().id(UUID.randomUUID()).build();

        PatientAllergy allergy = new PatientAllergy();
        allergy.setActive(true);
        allergy.setAllergenDisplay("Penicillin"); // does not match Ibuprofen
        allergy.setSeverity(com.example.hms.enums.AllergySeverity.SEVERE);
        // QA D1183 (round 23): the drug is known to the catalogue, so the check
        // judges it (a free-text name nobody recorded reaches the safety net).
        stubCatalogueKnows("Ibuprofen");

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);
        when(patientAllergyRepository.findByPatient_Id(patientId))
            .thenReturn(List.of(allergy));
        when(prescriptionMapper.toEntity(request, patient, staff, encounter)).thenReturn(mappedEntity);
        when(prescriptionRepository.save(mappedEntity)).thenReturn(mappedEntity);
        when(prescriptionMapper.toResponseDTO(mappedEntity)).thenReturn(responseDTO);

        PrescriptionResponseDTO result = prescriptionService.createPrescription(request, Locale.ENGLISH);
        assertThat(result).isSameAs(responseDTO);
    }

    @Test
    @org.junit.jupiter.api.DisplayName("QA D793: ceftriaxone for a penicillin-allergic patient is created with a cross-reactivity WARNING, never blocked")
    void createCeftriaxoneForPenicillinAllergyCarriesACrossReactivityWarning() {
        // The QA call: MULTI_A prescribes Ceftriaxone 1 g IV for the QA patient, whose
        // chart has a penicillin allergy. It was 201 with no advisory.
        PrescriptionRequestDTO request = buildRequest();
        request.setMedicationName("Ceftriaxone injectable 1 g");
        request.setRoute("IV");
        UserRoleHospitalAssignment encounterAssignment = new UserRoleHospitalAssignment();
        encounterAssignment.setId(UUID.randomUUID());
        encounterAssignment.setHospital(encounter.getHospital());
        encounter.setAssignment(encounterAssignment);
        UUID currentUser = staff.getUser().getId();
        Prescription mappedEntity = mappedOrder();
        PrescriptionResponseDTO responseDTO = PrescriptionResponseDTO.builder().id(UUID.randomUUID()).build();
        PatientAllergy allergy = new PatientAllergy();
        allergy.setActive(true);
        allergy.setAllergenDisplay("Pénicilline");
        allergy.setSeverity(com.example.hms.enums.AllergySeverity.SEVERE);

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);
        when(patientAllergyRepository.findByPatient_Id(patientId)).thenReturn(List.of(allergy));
        when(prescriptionMapper.toEntity(request, patient, staff, encounter)).thenReturn(mappedEntity);
        when(prescriptionRepository.save(mappedEntity)).thenReturn(mappedEntity);
        when(prescriptionMapper.toResponseDTO(mappedEntity)).thenReturn(responseDTO);

        PrescriptionResponseDTO result = prescriptionService.createPrescription(request, Locale.ENGLISH);

        assertThat(result.getCdsAdvisories()).hasSize(1);
        com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard card = result.getCdsAdvisories().get(0);
        assertThat(card.indicator()).isEqualTo(com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard.Indicator.WARNING);
        assertThat(card.summary()).contains("cross-reactivity").contains("Ceftriaxone").contains("Pénicilline");
        // An advisory, not an override: nothing is recorded on the order.
        assertThat(mappedEntity.isAllergiesReviewed()).isFalse();
        assertThat(mappedEntity.getOverrideReason()).isNull();
    }

    @Test
    @org.junit.jupiter.api.DisplayName("QA D793 path re-verified: amoxicillin for a penicillin allergy is still BLOCKED, with no extra advisory")
    void amoxicillinForPenicillinAllergyIsStillBlocked() {
        PrescriptionRequestDTO request = buildRequest();
        request.setMedicationName("Amoxicilline 1 g");
        UUID currentUser = staff.getUser().getId();
        PatientAllergy allergy = new PatientAllergy();
        allergy.setActive(true);
        allergy.setAllergenDisplay("Pénicilline");
        allergy.setSeverity(com.example.hms.enums.AllergySeverity.SEVERE);
        UserRoleHospitalAssignment encounterAssignment = new UserRoleHospitalAssignment();
        encounterAssignment.setId(UUID.randomUUID());
        encounterAssignment.setHospital(encounter.getHospital());
        encounter.setAssignment(encounterAssignment);
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);
        when(patientAllergyRepository.findByPatient_Id(patientId)).thenReturn(List.of(allergy));

        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.cdshooks.CdsCriticalBlockException.class)
            .satisfies(e -> assertThat(((com.example.hms.cdshooks.CdsCriticalBlockException) e).getCards())
                .extracting(com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard::indicator).containsExactly(com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard.Indicator.CRITICAL));
        verify(prescriptionRepository, never()).save(any());
    }

    @Test
    @org.junit.jupiter.api.DisplayName("QA D793: signing ceftriaxone for a penicillin-allergic patient returns the cross-reactivity WARNING")
    void signCeftriaxoneForPenicillinAllergyCarriesTheWarning() {
        UUID prescriberUserId = UUID.randomUUID();
        Prescription rx = signablePrescription(prescriberUserId);
        rx.setMedicationName("Ceftriaxone injectable 1 g");
        PatientAllergy allergy = new PatientAllergy();
        allergy.setActive(true);
        allergy.setAllergenDisplay("Pénicilline");
        when(prescriptionRepository.findById(rx.getId())).thenReturn(java.util.Optional.of(rx));
        when(roleValidator.requireActiveHospitalId()).thenReturn(rx.getHospital().getId());
        when(roleValidator.getCurrentUserId()).thenReturn(prescriberUserId);
        when(prescriptionRepository.save(any(Prescription.class))).thenAnswer(i -> i.getArgument(0));
        when(prescriptionMapper.toResponseDTO(any(Prescription.class))).thenReturn(new PrescriptionResponseDTO());
        when(patientAllergyRepository.findByPatient_Id(rx.getPatient().getId())).thenReturn(List.of(allergy));

        PrescriptionResponseDTO signed = prescriptionService.signPrescription(rx.getId(), null, Locale.ENGLISH);

        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.SIGNED);
        assertThat(signed.getCdsAdvisories()).singleElement()
            .satisfies(card -> assertThat(card.indicator()).isEqualTo(com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard.Indicator.WARNING));
    }

    /** QA D1523: the warning cards the signature computed (a duplicate of another draft) reach its response. */
    @Test
    void signCarriesTheWarningCardsItComputed() {
        UUID prescriberUserId = UUID.randomUUID();
        Prescription rx = signablePrescription(prescriberUserId);
        com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard duplicate =
            new com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard(
                "Possible duplicate order", "status: draft",
                com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard.Indicator.WARNING,
                new com.example.hms.cdshooks.dto.CdsHookDtos.Source("HMS Duplicate-Order Check", null, null),
                null, null, null, "dup");
        when(prescriptionRepository.findById(rx.getId())).thenReturn(java.util.Optional.of(rx));
        when(roleValidator.requireActiveHospitalId()).thenReturn(rx.getHospital().getId());
        when(roleValidator.getCurrentUserId()).thenReturn(prescriberUserId);
        when(prescriptionRepository.save(any(Prescription.class))).thenAnswer(i -> i.getArgument(0));
        when(prescriptionMapper.toResponseDTO(any(Prescription.class))).thenReturn(new PrescriptionResponseDTO());
        when(cdsRuleEngine.evaluateProposedPrescription(any(), any(), any(com.example.hms.cdshooks.rules.CdsRuleEngine.ProposedOrder.class)))
            .thenReturn(List.of(duplicate));

        PrescriptionResponseDTO signed = prescriptionService.signPrescription(rx.getId(), null, Locale.ENGLISH);

        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.SIGNED);
        assertThat(signed.getCdsAdvisories()).containsExactly(duplicate);
    }

    /** Round 18: a controlled order (catalogue flag, no tick) is signed only after re-authentication. */
    @Test
    void signingAControlledOrderReAuthenticatesThePrescriberAndRecordsTheProof() {
        UUID prescriberUserId = UUID.randomUUID();
        Prescription rx = signablePrescription(prescriberUserId);
        rx.setMedicationName("Morphine 10 mg");
        when(prescriptionRepository.findById(rx.getId())).thenReturn(java.util.Optional.of(rx));
        when(roleValidator.requireActiveHospitalId()).thenReturn(rx.getHospital().getId());
        when(roleValidator.getCurrentUserId()).thenReturn(prescriberUserId);
        when(prescriptionRepository.save(any(Prescription.class))).thenAnswer(i -> i.getArgument(0));
        when(prescriptionMapper.toResponseDTO(any(Prescription.class))).thenReturn(new PrescriptionResponseDTO());
        when(controlledResolver.isControlled(rx)).thenReturn(true);
        java.time.LocalDateTime at = java.time.LocalDateTime.of(2026, 10, 30, 9, 0);
        when(prescriberReauthentication.requireForControlledSigning(prescriberUserId, rx.getId(), "s3cret", null))
            .thenReturn(new PrescriberReauthenticationService.Verified("PASSWORD", at));

        prescriptionService.signPrescription(rx.getId(),
            com.example.hms.payload.dto.SignPrescriptionRequestDTO.builder().password("s3cret").build(), Locale.ENGLISH);

        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.SIGNED);
        assertThat(rx.getTwoFactorVerifiedAt()).isEqualTo(at);
        assertThat(rx.getTwoFactorMethod()).isEqualTo("PASSWORD");
    }

    /** Round 18: a ticked controlled order, unsignable before (nothing wrote the proof), now signs after re-authentication. */
    @Test
    void aTickedControlledOrderIsSignableOnceThePrescriberReAuthenticates() {
        UUID prescriberUserId = UUID.randomUUID();
        Prescription rx = signablePrescription(prescriberUserId);
        rx.setControlledSubstance(true);
        when(prescriptionRepository.findById(rx.getId())).thenReturn(java.util.Optional.of(rx));
        when(roleValidator.requireActiveHospitalId()).thenReturn(rx.getHospital().getId());
        when(roleValidator.getCurrentUserId()).thenReturn(prescriberUserId);
        when(prescriptionRepository.save(any(Prescription.class))).thenAnswer(i -> i.getArgument(0));
        when(prescriptionMapper.toResponseDTO(any(Prescription.class))).thenReturn(new PrescriptionResponseDTO());
        when(controlledResolver.isControlled(rx)).thenReturn(true);
        when(prescriberReauthentication.requireForControlledSigning(any(), any(), any(), any()))
            .thenReturn(new PrescriberReauthenticationService.Verified("TOTP", java.time.LocalDateTime.now()));

        prescriptionService.signPrescription(rx.getId(),
            com.example.hms.payload.dto.SignPrescriptionRequestDTO.builder().mfaCode("123456").build(), Locale.ENGLISH);

        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.SIGNED);
        assertThat(rx.getTwoFactorMethod()).isEqualTo("TOTP");
    }

    /** Round 18: a refused re-authentication leaves the order unsigned. */
    @Test
    void aRefusedReAuthenticationLeavesTheOrderUnsigned() {
        UUID prescriberUserId = UUID.randomUUID();
        Prescription rx = signablePrescription(prescriberUserId);
        when(prescriptionRepository.findById(rx.getId())).thenReturn(java.util.Optional.of(rx));
        when(roleValidator.requireActiveHospitalId()).thenReturn(rx.getHospital().getId());
        when(roleValidator.getCurrentUserId()).thenReturn(prescriberUserId);
        when(controlledResolver.isControlled(rx)).thenReturn(true);
        when(prescriberReauthentication.requireForControlledSigning(any(), any(), any(), any()))
            .thenThrow(new com.example.hms.exception.MfaStepUpRefusedException(
                com.example.hms.exception.MfaStepUpRefusedException.Reason.INVALID));

        assertThatThrownBy(() -> prescriptionService.signPrescription(rx.getId(), null, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.MfaStepUpRefusedException.class);
        assertThat(rx.getSignatureValue()).isNull();
        assertThat(rx.getTwoFactorVerifiedAt()).isNull();
        verify(prescriptionRepository, never()).save(any());
    }

    /** Review of round 18: a missing co-signature is refused before the prescriber's code is spent. */
    @Test
    void aMissingCosignatureIsRefusedBeforeTheReAuthentication() {
        UUID prescriberUserId = UUID.randomUUID();
        Prescription rx = signablePrescription(prescriberUserId);
        rx.setRequiresCosign(true);
        when(prescriptionRepository.findById(rx.getId())).thenReturn(java.util.Optional.of(rx));
        when(roleValidator.requireActiveHospitalId()).thenReturn(rx.getHospital().getId());
        when(roleValidator.getCurrentUserId()).thenReturn(prescriberUserId);
        when(controlledResolver.isControlled(rx)).thenReturn(true);

        assertThatThrownBy(() -> prescriptionService.signPrescription(rx.getId(),
            com.example.hms.payload.dto.SignPrescriptionRequestDTO.builder().mfaCode("123456").build(), Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.BusinessException.class);
        verify(prescriberReauthentication, never()).requireForControlledSigning(any(), any(), any(), any());
    }

    /** Review round 2: a hard stop on a draft saved before the cap existed is refused at the signature, before any code is spent. */
    @Test
    void aHardStopIsRefusedAtTheSignatureBeforeTheReAuthentication() {
        UUID prescriberUserId = UUID.randomUUID();
        Prescription rx = signablePrescription(prescriberUserId);
        when(prescriptionRepository.findById(rx.getId())).thenReturn(java.util.Optional.of(rx));
        when(roleValidator.requireActiveHospitalId()).thenReturn(rx.getHospital().getId());
        when(roleValidator.getCurrentUserId()).thenReturn(prescriberUserId);
        com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard hardStop =
            new com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard(
                "Paracetamol: 6000 mg per day is above the absolute daily maximum of 4000 mg", null,
                com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard.Indicator.CRITICAL,
                new com.example.hms.cdshooks.dto.CdsHookDtos.Source("HMS Pediatric Dose Check", null, null),
                null, null, null, "uuid", Boolean.TRUE);
        when(cdsRuleEngine.evaluateProposedPrescription(any(), any(), any(com.example.hms.cdshooks.rules.CdsRuleEngine.ProposedOrder.class)))
            .thenReturn(List.of(hardStop));

        assertThatThrownBy(() -> prescriptionService.signPrescription(rx.getId(), null, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.cdshooks.CdsCriticalBlockException.class);
        assertThat(rx.getSignatureValue()).isNull();
        verify(prescriberReauthentication, never()).requireForControlledSigning(any(), any(), any(), any());
    }

    /** Review round 3: an unlinked order is re-checked against the strictest item its name names (the daily cap decides). */
    @Test
    void anUnlinkedOrderIsReCheckedAgainstTheItemWithTheLowestDailyCap() {
        UUID prescriberUserId = UUID.randomUUID();
        Prescription rx = signablePrescription(prescriberUserId);
        rx.setMedicationName("Paracétamol");
        com.example.hms.model.medication.MedicationCatalogItem uncapped =
            com.example.hms.model.medication.MedicationCatalogItem.builder()
                .nameFr("Paracétamol").genericName("Paracetamol").strength("250").strengthUnit("mg")
                .pediatricMaxDoseMgPerKg(new java.math.BigDecimal("10")).build();
        com.example.hms.model.medication.MedicationCatalogItem capped =
            com.example.hms.model.medication.MedicationCatalogItem.builder()
                .nameFr("Paracétamol").genericName("Paracetamol").strength("500").strengthUnit("mg")
                .pediatricMaxDailyMg(new java.math.BigDecimal("4000")).build();
        when(prescriptionRepository.findById(rx.getId())).thenReturn(java.util.Optional.of(rx));
        when(roleValidator.requireActiveHospitalId()).thenReturn(rx.getHospital().getId());
        when(roleValidator.getCurrentUserId()).thenReturn(prescriberUserId);
        when(prescriptionRepository.save(any(Prescription.class))).thenAnswer(i -> i.getArgument(0));
        when(prescriptionMapper.toResponseDTO(any(Prescription.class))).thenReturn(new PrescriptionResponseDTO());
        when(catalogRepo.findByHospital_IdAndActiveTrue(eq(rx.getHospital().getId()), any()))
            .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(uncapped, capped)));

        prescriptionService.signPrescription(rx.getId(), null, Locale.ENGLISH);

        verify(cdsRuleEngine).evaluateProposedPrescription(any(), any(), org.mockito.ArgumentMatchers.argThat(
            o -> o.catalogItem() == capped && rx.getId().equals(o.excludedPrescriptionId())));
    }

    /** Round 18: an ordinary drug signs without any re-authentication. */
    @Test
    void anOrdinaryOrderSignsWithoutReAuthentication() {
        UUID prescriberUserId = UUID.randomUUID();
        Prescription rx = signablePrescription(prescriberUserId);
        when(prescriptionRepository.findById(rx.getId())).thenReturn(java.util.Optional.of(rx));
        when(roleValidator.requireActiveHospitalId()).thenReturn(rx.getHospital().getId());
        when(roleValidator.getCurrentUserId()).thenReturn(prescriberUserId);
        when(prescriptionRepository.save(any(Prescription.class))).thenAnswer(i -> i.getArgument(0));
        when(prescriptionMapper.toResponseDTO(any(Prescription.class))).thenReturn(new PrescriptionResponseDTO());

        prescriptionService.signPrescription(rx.getId(), null, Locale.ENGLISH);

        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.SIGNED);
        verify(prescriberReauthentication, never()).requireForControlledSigning(any(), any(), any(), any());
    }

    @Test
    @org.junit.jupiter.api.DisplayName("QA D793 path re-verified: signing an order no allergy concerns carries no advisory")
    void signWithoutCrossReactivityCarriesNoAdvisory() {
        UUID prescriberUserId = UUID.randomUUID();
        Prescription rx = signablePrescription(prescriberUserId);
        rx.setMedicationName("Paracétamol 1 g");
        PatientAllergy allergy = new PatientAllergy();
        allergy.setActive(true);
        allergy.setAllergenDisplay("Pénicilline");
        // QA D1183 (round 23): the catalogue knows the drug, so the check judges it.
        stubCatalogueKnows("Paracétamol");
        when(prescriptionRepository.findById(rx.getId())).thenReturn(java.util.Optional.of(rx));
        when(roleValidator.requireActiveHospitalId()).thenReturn(rx.getHospital().getId());
        when(roleValidator.getCurrentUserId()).thenReturn(prescriberUserId);
        when(prescriptionRepository.save(any(Prescription.class))).thenAnswer(i -> i.getArgument(0));
        when(prescriptionMapper.toResponseDTO(any(Prescription.class))).thenReturn(new PrescriptionResponseDTO());
        when(patientAllergyRepository.findByPatient_Id(rx.getPatient().getId())).thenReturn(List.of(allergy));

        PrescriptionResponseDTO signed = prescriptionService.signPrescription(rx.getId(), null, Locale.ENGLISH);

        assertThat(signed.getCdsAdvisories()).isNullOrEmpty();
    }

    @Test
    void createPrescriptionWithNullAllergenDisplaySkips() {
        PrescriptionRequestDTO request = buildRequest();
        UserRoleHospitalAssignment encounterAssignment = new UserRoleHospitalAssignment();
        encounterAssignment.setId(UUID.randomUUID());
        encounterAssignment.setHospital(encounter.getHospital());
        encounter.setAssignment(encounterAssignment);

        UUID currentUser = staff.getUser().getId();
        Prescription mappedEntity = mappedOrder();
        PrescriptionResponseDTO responseDTO = PrescriptionResponseDTO.builder().id(UUID.randomUUID()).build();

        PatientAllergy allergy = new PatientAllergy();
        allergy.setActive(true);
        allergy.setAllergenDisplay(null);
        allergy.setSeverity(com.example.hms.enums.AllergySeverity.SEVERE);

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);
        when(patientAllergyRepository.findByPatient_Id(patientId))
            .thenReturn(List.of(allergy));
        when(prescriptionMapper.toEntity(request, patient, staff, encounter)).thenReturn(mappedEntity);
        when(prescriptionRepository.save(mappedEntity)).thenReturn(mappedEntity);
        when(prescriptionMapper.toResponseDTO(mappedEntity)).thenReturn(responseDTO);

        PrescriptionResponseDTO result = prescriptionService.createPrescription(request, Locale.ENGLISH);
        assertThat(result).isSameAs(responseDTO);
    }

    @Test
    void createPrescriptionWithNullMedicationNameSkipsAllergyCheck() {
        PrescriptionRequestDTO request = PrescriptionRequestDTO.builder()
            .patientId(patientId)
            .staffId(staffId)
            .encounterId(encounterId)
            .medicationName(null)
            .dosage(TEST_DOSAGE)
            .frequency(TEST_FREQUENCY)
            .build();

        UserRoleHospitalAssignment encounterAssignment = new UserRoleHospitalAssignment();
        encounterAssignment.setId(UUID.randomUUID());
        encounterAssignment.setHospital(encounter.getHospital());
        encounter.setAssignment(encounterAssignment);

        UUID currentUser = staff.getUser().getId();
        Prescription mappedEntity = mappedOrder();
        PrescriptionResponseDTO responseDTO = PrescriptionResponseDTO.builder().id(UUID.randomUUID()).build();

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);
        when(prescriptionMapper.toEntity(request, patient, staff, encounter)).thenReturn(mappedEntity);
        when(prescriptionRepository.save(mappedEntity)).thenReturn(mappedEntity);
        when(prescriptionMapper.toResponseDTO(mappedEntity)).thenReturn(responseDTO);

        PrescriptionResponseDTO result = prescriptionService.createPrescription(request, Locale.ENGLISH);
        assertThat(result).isSameAs(responseDTO);
        // null medication → checkAllergyConflicts returns early, no allergy repo call
        verify(patientAllergyRepository, never()).findByPatient_Id(any());
    }

    @Test
    void createPrescriptionWithBlankMedicationNameSkipsAllergyCheck() {
        PrescriptionRequestDTO request = PrescriptionRequestDTO.builder()
            .patientId(patientId)
            .staffId(staffId)
            .encounterId(encounterId)
            .medicationName("   ")
            .dosage(TEST_DOSAGE)
            .frequency(TEST_FREQUENCY)
            .build();

        UserRoleHospitalAssignment encounterAssignment = new UserRoleHospitalAssignment();
        encounterAssignment.setId(UUID.randomUUID());
        encounterAssignment.setHospital(encounter.getHospital());
        encounter.setAssignment(encounterAssignment);

        UUID currentUser = staff.getUser().getId();
        Prescription mappedEntity = mappedOrder();
        PrescriptionResponseDTO responseDTO = PrescriptionResponseDTO.builder().id(UUID.randomUUID()).build();

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);
        when(prescriptionMapper.toEntity(request, patient, staff, encounter)).thenReturn(mappedEntity);
        when(prescriptionRepository.save(mappedEntity)).thenReturn(mappedEntity);
        when(prescriptionMapper.toResponseDTO(mappedEntity)).thenReturn(responseDTO);

        PrescriptionResponseDTO result = prescriptionService.createPrescription(request, Locale.ENGLISH);
        assertThat(result).isSameAs(responseDTO);
        verify(patientAllergyRepository, never()).findByPatient_Id(any());
    }

    // ═══════════════ resolveAssignmentForStaff edge cases ═══════════════

    @Test
    void createPrescriptionWhenStaffAssignmentMatchesHospitalUsesIt() {
        PrescriptionRequestDTO request = buildRequest();
        encounter.setAssignment(null);

        UserRoleHospitalAssignment staffAssignment = new UserRoleHospitalAssignment();
        staffAssignment.setId(UUID.randomUUID());
        staffAssignment.setHospital(encounter.getHospital());
        staff.setAssignment(staffAssignment);

        UUID currentUser = staff.getUser().getId();
        Prescription mappedEntity = mappedOrder();
        PrescriptionResponseDTO responseDTO = PrescriptionResponseDTO.builder().id(UUID.randomUUID()).build();

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);
        when(prescriptionMapper.toEntity(request, patient, staff, encounter)).thenReturn(mappedEntity);
        when(prescriptionRepository.save(mappedEntity)).thenReturn(mappedEntity);
        when(prescriptionMapper.toResponseDTO(mappedEntity)).thenReturn(responseDTO);

        PrescriptionResponseDTO result = prescriptionService.createPrescription(request, Locale.ENGLISH);

        assertThat(result).isSameAs(responseDTO);
        assertThat(mappedEntity.getAssignment()).isEqualTo(staffAssignment);
    }

    @Test
    void createPrescriptionWhenNoAssignmentFoundThrows() {
        PrescriptionRequestDTO request = buildRequest();
        encounter.setAssignment(null);
        staff.setAssignment(null);

        UUID currentUser = staff.getUser().getId();

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);
        when(urhaRepository.findByUserIdAndHospitalIdAndRole_CodeIgnoreCaseAndActiveTrue(
            staff.getUser().getId(), hospitalId, "DOCTOR"))
            .thenReturn(Optional.empty());
        when(urhaRepository.findByUserIdAndHospitalIdAndRole_CodeIgnoreCaseAndActiveTrue(
            staff.getUser().getId(), hospitalId, "ROLE_DOCTOR"))
            .thenReturn(Optional.empty());

        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class)
            .hasMessage("The prescriber has no active doctor assignment at this hospital.");
    }

    @Test
    void createPrescriptionWhenStaffUserNullThrows() {
        PrescriptionRequestDTO request = buildRequest();
        encounter.setAssignment(null);
        staff.setAssignment(null);
        staff.setUser(null);

        UUID currentUser = UUID.randomUUID();

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);

        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class)
            .hasMessage("The prescriber's staff record is not linked to a user account.");
    }

    // ═══════════════ updatePrescription not found ═══════════════

    @Test
    void updatePrescriptionWhenNotFoundThrows() {
        UUID prescriptionId = UUID.randomUUID();
        when(prescriptionRepository.findByIdForUpdate(prescriptionId)).thenReturn(Optional.empty());

        var request = buildRequest();
        assertThatThrownBy(() -> prescriptionService.updatePrescription(prescriptionId, request, Locale.ENGLISH))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    // ═══════════════ hospital context null on createPrescription ═══════════════

    @Test
    void createPrescriptionWhenHospitalIdNullAfterContextThrows() {
        PrescriptionRequestDTO request = buildRequest();
        encounter.getHospital().setId(null);

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));

        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(NullPointerException.class);
    }

    // ═══════════════ determineHospitalId fallbacks ═══════════════

    @Test
    void createPrescriptionWithoutEncounterUsesPatientHospitalId() {
        PrescriptionRequestDTO request = PrescriptionRequestDTO.builder()
            .patientId(patientId)
            .medicationName(TEST_MEDICATION)
            .dosage(TEST_DOSAGE)
            .frequency(TEST_FREQUENCY)
            .build();

        // staff has no hospital → fallback to patient hospitalId
        Staff noHospitalStaff = new Staff();
        noHospitalStaff.setId(staffId);
        noHospitalStaff.setHospital(null);
        User staffUser = new User();
        staffUser.setId(UUID.randomUUID());
        noHospitalStaff.setUser(staffUser);

        patient.setHospitalId(hospitalId);

        UUID currentUser = staff.getUser().getId();
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(staffRepository.findFirstByUserIdOrderByCreatedAtAsc(currentUser)).thenReturn(Optional.of(noHospitalStaff));

        // encounterRepository lookup by patient/staff/hospital returns empty → auto-create
        when(encounterRepository.findFirstByPatient_IdAndStaff_IdAndHospital_IdOrderByEncounterDateDesc(
            patientId, staffId, hospitalId)).thenReturn(Optional.empty());

        // resolveAssignmentForStaff: staff has no assignment → URHA lookup
        when(urhaRepository.findByUserIdAndHospitalIdAndRole_CodeIgnoreCaseAndActiveTrue(
            staffUser.getId(), hospitalId, "DOCTOR"))
            .thenReturn(Optional.empty());
        when(urhaRepository.findByUserIdAndHospitalIdAndRole_CodeIgnoreCaseAndActiveTrue(
            staffUser.getId(), hospitalId, "ROLE_DOCTOR"))
            .thenReturn(Optional.empty());

        // staff hospital null → createEncounterSnapshot throws
        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class);
    }

    // ═══════════════ Policy 2026-11-09: another hospital's SIGNED prescription is read-only here ═══════════════

    @Test
    void sharedRx_aForeignOrderWithdrawnBeforeSigningStaysHome_byIdAndInTheUnpagedList() {
        UUID hospitalA = UUID.randomUUID();
        Prescription thrownAway = foreignPrescription(hospitalA, com.example.hms.enums.PrescriptionStatus.DRAFT);
        thrownAway.setStatus(com.example.hms.enums.PrescriptionStatus.CANCELLED);
        assertThat(thrownAway.isWithdrawnBeforeSigning()).isTrue();
        UUID id = thrownAway.getId();
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(prescriptionRepository.findById(id)).thenReturn(Optional.of(thrownAway));
        when(recordAccessPolicy.readableHospitalIds(any(), eq(patientId), eq(hospitalId)))
            .thenReturn(Set.of(hospitalId, hospitalA));
        when(prescriptionRepository.findByPatient_IdAndHospital_IdIn(patientId, Set.of(hospitalId, hospitalA)))
            .thenReturn(List.of(thrownAway));

        assertThatThrownBy(() -> prescriptionService.getPrescriptionById(id, Locale.ENGLISH))
            .isInstanceOf(ResourceNotFoundException.class);
        assertThat(prescriptionService.getPrescriptionsByPatientId(patientId, Locale.ENGLISH)).isEmpty();
    }

    @Test
    void sharedRx_aForeignSignedOrderIsReadAndEveryReadWritesTheDisclosureAudit() {
        UUID hospitalA = UUID.randomUUID();
        Prescription signedAtA = foreignPrescription(hospitalA, com.example.hms.enums.PrescriptionStatus.SIGNED);
        UUID id = signedAtA.getId();
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(prescriptionRepository.findById(id)).thenReturn(Optional.of(signedAtA));
        when(recordAccessPolicy.readableHospitalIds(any(), eq(patientId), eq(hospitalId)))
            .thenReturn(Set.of(hospitalId, hospitalA));
        when(prescriptionMapper.toResponseDTO(signedAtA))
            .thenReturn(PrescriptionResponseDTO.builder().id(id).build());

        prescriptionService.getPrescriptionById(id, Locale.ENGLISH);
        prescriptionService.getPrescriptionById(id, Locale.ENGLISH);

        verify(reachRecorder, org.mockito.Mockito.times(2)).recordReach(eq(patientId), eq(hospitalId), any(), isNull(),
            eq(Map.of(hospitalA.toString(), 1L)), anyString());
    }

    @Test
    void sharedRx_aForeignOrderCannotBeCosignedAtTheReadingHospital() {
        Prescription foreign = foreignPrescription(UUID.randomUUID(), com.example.hms.enums.PrescriptionStatus.SIGNED);
        UUID id = foreign.getId();
        when(prescriptionRepository.findById(id)).thenReturn(Optional.of(foreign));
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);

        assertThatThrownBy(() -> prescriptionService.cosignPrescription(id, Locale.ENGLISH))
            .isInstanceOf(ResourceNotFoundException.class);
        verify(prescriptionRepository, never()).save(any());
    }

    @Test
    void sharedRx_aForeignOrderCannotBeDoseReviewedAtTheReadingHospital() {
        UUID id = UUID.randomUUID();
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        // The lock is taken inside the acting hospital, so another hospital's row is simply not found.
        when(prescriptionRepository.findByIdAndHospitalIdForUpdate(id, hospitalId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> prescriptionService.recordPediatricDoseReview(id, "Dose checked against the weight", Locale.ENGLISH))
            .isInstanceOf(ResourceNotFoundException.class);
        verify(prescriptionRepository, never()).save(any());
    }

    // ═══════════════ updatePrescription is held to the acting hospital ═══════════════

    @Test
    void updateOfAnotherHospitalsPrescriptionAnswersExactlyAsAMissingOne() {
        UUID prescriptionId = UUID.randomUUID();
        when(roleValidator.requireActiveHospitalId()).thenReturn(UUID.randomUUID());
        PrescriptionRequestDTO request = buildRequest();

        when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.empty());
        ResourceNotFoundException missing = catchThrowableOfType(ResourceNotFoundException.class,
            () -> prescriptionService.updatePrescription(prescriptionId, request, Locale.ENGLISH));

        Prescription foreign = new Prescription();
        foreign.setId(prescriptionId);
        foreign.setHospital(encounter.getHospital());
        when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(foreign));
        ResourceNotFoundException refused = catchThrowableOfType(ResourceNotFoundException.class,
            () -> prescriptionService.updatePrescription(prescriptionId, request, Locale.ENGLISH));

        assertThat(refused.getMessageKey()).isEqualTo(missing.getMessageKey());
        assertThat(refused.getMessage()).isEqualTo(missing.getMessage());
        verify(prescriptionRepository, never()).save(any());
        verifyNoInteractions(prescriptionMapper);
    }

    @Test
    void updateCannotMoveAPrescriptionOntoAnotherHospitalsEncounter() {
        UUID prescriptionId = UUID.randomUUID();
        UUID actingHospitalId = UUID.randomUUID();
        Hospital acting = new Hospital();
        acting.setId(actingHospitalId);
        Prescription own = new Prescription();
        own.setId(prescriptionId);
        own.setHospital(acting);
        PrescriptionRequestDTO request = buildRequest();

        when(roleValidator.requireActiveHospitalId()).thenReturn(actingHospitalId);
        when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(own));
        when(authService.getCurrentUserId()).thenReturn(staff.getUser().getId());
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        // The request's encounter belongs to another hospital, not the acting one.
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));

        assertThatThrownBy(() -> prescriptionService.updatePrescription(prescriptionId, request, Locale.ENGLISH))
            .isInstanceOfSatisfying(ResourceNotFoundException.class,
                e -> assertThat(e.getMessageKey()).isEqualTo("encounter.notfound"));
        assertThat(own.getHospital().getId()).isEqualTo(actingHospitalId);
        verify(prescriptionRepository, never()).save(any());
        verify(roleValidator, never()).canCreatePrescription(any(), any());
    }

    @Test
    void theLockQueryCarriesTheActingHospital_soAnotherTenantsRowIsNeverLocked() {
        // #825 security finding 3
        UUID prescriptionId = UUID.randomUUID();
        UUID actingHospitalId = UUID.randomUUID();
        when(roleValidator.requireActiveHospitalId()).thenReturn(actingHospitalId);
        when(prescriptionRepository.findByIdAndHospitalIdForUpdate(prescriptionId, actingHospitalId))
            .thenReturn(Optional.empty());
        PrescriptionRequestDTO request = buildRequest();

        assertThatThrownBy(() -> prescriptionService.updatePrescription(prescriptionId, request, Locale.ENGLISH))
            .isInstanceOf(ResourceNotFoundException.class);
        verify(prescriptionRepository, never()).findByIdForUpdate(any());
        verify(prescriptionRepository, never()).findById(any());
    }

    @Test
    void updateAtTheActingHospitalStillWorks() {
        UUID prescriptionId = UUID.randomUUID();
        Prescription own = new Prescription();
        own.setId(prescriptionId);
        own.setHospital(encounter.getHospital());
        PrescriptionRequestDTO request = buildRequest();

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(own));
        when(authService.getCurrentUserId()).thenReturn(staff.getUser().getId());
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(roleValidator.canCreatePrescription(any(), eq(hospitalId))).thenReturn(true);
        when(urhaRepository.findByUserIdAndHospitalIdAndRole_CodeIgnoreCaseAndActiveTrue(
            any(), eq(hospitalId), eq("DOCTOR")))
            .thenReturn(Optional.of(assignment));
        when(prescriptionRepository.save(any())).thenReturn(own);
        when(prescriptionMapper.toResponseDTO(any())).thenReturn(
            PrescriptionResponseDTO.builder().id(prescriptionId).build());

        assertThat(prescriptionService.updatePrescription(prescriptionId, request, Locale.ENGLISH).getId())
            .isEqualTo(prescriptionId);
        verify(prescriptionRepository).save(own);
    }

    // ═══════════════ updatePrescription full path ═══════════════

    @Test
    void updatePrescriptionHappyPath() {
        UUID prescriptionId = UUID.randomUUID();
        Prescription existing = new Prescription();
        existing.setId(prescriptionId);

        PrescriptionRequestDTO request = buildRequest();

        when(prescriptionRepository.findByIdForUpdate(prescriptionId)).thenReturn(Optional.of(existing));
        when(authService.getCurrentUserId()).thenReturn(staff.getUser().getId());
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(roleValidator.canCreatePrescription(any(), eq(hospitalId))).thenReturn(true);
        when(urhaRepository.findByUserIdAndHospitalIdAndRole_CodeIgnoreCaseAndActiveTrue(
            any(), eq(hospitalId), eq("DOCTOR")))
            .thenReturn(Optional.of(assignment));
        when(prescriptionRepository.save(any())).thenReturn(existing);
        when(prescriptionMapper.toResponseDTO(any())).thenReturn(
            PrescriptionResponseDTO.builder().id(prescriptionId).build());

        PrescriptionResponseDTO result = prescriptionService.updatePrescription(prescriptionId, request, Locale.ENGLISH);
        assertThat(result.getId()).isEqualTo(prescriptionId);
    }

    /**
     * Tier 2 item 33 — the load-bearing rule, proved through the real update
     * path rather than against the service in isolation.
     *
     * <p>A TRANSMITTED prescription's medication and dosage stay editable
     * (a SIGNED one no longer is, QA D660). A verification that outlived that
     * edit would assert a pharmacist checked a drug they never saw, which is
     * a false assurance rather than an absent one.
     */
    @Test
    void updatingAPrescriptionClearsAnyPharmacistVerification() {
        UUID prescriptionId = UUID.randomUUID();
        Prescription existing = new Prescription();
        existing.setId(prescriptionId);
        existing.setStatus(com.example.hms.enums.PrescriptionStatus.TRANSMITTED);
        existing.setControlledSubstance(true);
        // The real ControlledSubstanceGuard refuses a signed controlled
        // substance without two-factor, so this is what a valid one looks
        // like — the test stays about the verification rule, not that one.
        existing.setTwoFactorVerifiedAt(java.time.LocalDateTime.now().minusHours(3));
        existing.setPharmacistVerifiedAt(java.time.LocalDateTime.now().minusHours(2));
        existing.setPharmacistVerificationNote("Dose checked");
        PrescriptionRequestDTO request = buildRequest();

        when(prescriptionRepository.findByIdForUpdate(prescriptionId)).thenReturn(Optional.of(existing));
        when(authService.getCurrentUserId()).thenReturn(staff.getUser().getId());
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(roleValidator.canCreatePrescription(any(), eq(hospitalId))).thenReturn(true);
        when(urhaRepository.findByUserIdAndHospitalIdAndRole_CodeIgnoreCaseAndActiveTrue(
            any(), eq(hospitalId), eq("DOCTOR")))
            .thenReturn(Optional.of(assignment));
        when(prescriptionRepository.save(any())).thenReturn(existing);
        when(prescriptionMapper.toResponseDTO(any())).thenReturn(
            PrescriptionResponseDTO.builder().id(prescriptionId).build());

        prescriptionService.updatePrescription(prescriptionId, request, Locale.ENGLISH);

        assertThat(existing.getPharmacistVerifiedAt()).isNull();
        assertThat(existing.getPharmacistVerifiedBy()).isNull();
        assertThat(existing.getPharmacistVerificationNote()).isNull();
    }

    @Test
    void updatePrescriptionWhenHospitalIdNullThrows() {
        UUID prescriptionId = UUID.randomUUID();
        Prescription existing = new Prescription();
        existing.setId(prescriptionId);

        PrescriptionRequestDTO request = buildRequest();
        encounter.setHospital(null);

        when(prescriptionRepository.findByIdForUpdate(prescriptionId)).thenReturn(Optional.of(existing));
        when(authService.getCurrentUserId()).thenReturn(staff.getUser().getId());
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));

        // encounter.getHospital() is null → ensureContextConsistency throws
        assertThatThrownBy(() -> prescriptionService.updatePrescription(prescriptionId, request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class);
    }

    @Test
    void updatePrescriptionNotAuthorizedThrows() {
        UUID prescriptionId = UUID.randomUUID();
        Prescription existing = new Prescription();
        existing.setId(prescriptionId);

        PrescriptionRequestDTO request = buildRequest();

        when(prescriptionRepository.findByIdForUpdate(prescriptionId)).thenReturn(Optional.of(existing));
        when(authService.getCurrentUserId()).thenReturn(staff.getUser().getId());
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(roleValidator.canCreatePrescription(any(), eq(hospitalId))).thenReturn(false);

        assertThatThrownBy(() -> prescriptionService.updatePrescription(prescriptionId, request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class);
    }

    // ═══════════════ resolveAssignmentForStaff ROLE_DOCTOR fallback ═══════════════

    @Test
    void createPrescriptionUsesRoleDoctorFallback() {
        PrescriptionRequestDTO request = buildRequest();

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(staff.getUser().getId());
        when(roleValidator.canCreatePrescription(any(), eq(hospitalId))).thenReturn(true);

        // DOCTOR lookup returns empty, ROLE_DOCTOR returns assignment
        when(urhaRepository.findByUserIdAndHospitalIdAndRole_CodeIgnoreCaseAndActiveTrue(
            any(), eq(hospitalId), eq("DOCTOR")))
            .thenReturn(Optional.empty());
        when(urhaRepository.findByUserIdAndHospitalIdAndRole_CodeIgnoreCaseAndActiveTrue(
            any(), eq(hospitalId), eq("ROLE_DOCTOR")))
            .thenReturn(Optional.of(assignment));
        when(prescriptionRepository.save(any())).thenReturn(new Prescription());
        when(prescriptionMapper.toResponseDTO(any())).thenReturn(
            PrescriptionResponseDTO.builder().id(UUID.randomUUID()).build());

        PrescriptionResponseDTO result = prescriptionService.createPrescription(request, Locale.ENGLISH);
        assertThat(result).isNotNull();
    }

    // ═══════════════ resolveAssignmentForStaff: staff.getAssignment() matches ═══════════════

    @Test
    void createPrescriptionUsesStaffDirectAssignment() {
        PrescriptionRequestDTO request = buildRequest();

        // Set staff's assignment to match hospitalId
        com.example.hms.model.Hospital assignmentHospital = new com.example.hms.model.Hospital();
        assignmentHospital.setId(hospitalId);
        UserRoleHospitalAssignment directAssignment = new UserRoleHospitalAssignment();
        directAssignment.setHospital(assignmentHospital);
        staff.setAssignment(directAssignment);

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(staff.getUser().getId());
        when(roleValidator.canCreatePrescription(any(), eq(hospitalId))).thenReturn(true);
        when(prescriptionRepository.save(any())).thenReturn(new Prescription());
        when(prescriptionMapper.toResponseDTO(any())).thenReturn(
            PrescriptionResponseDTO.builder().id(UUID.randomUUID()).build());

        PrescriptionResponseDTO result = prescriptionService.createPrescription(request, Locale.ENGLISH);
        assertThat(result).isNotNull();
        // staff's direct assignment was used - no URHA lookup needed
        verify(urhaRepository, never()).findByUserIdAndHospitalIdAndRole_CodeIgnoreCaseAndActiveTrue(any(), any(), any());
    }

    // ═══════════════ resolveEncounterContext: auto-create with existing encounter ═══════════════

    @Test
    void createPrescriptionAutoCreatesEncounterWhenExistingFound() {
        PrescriptionRequestDTO request = PrescriptionRequestDTO.builder()
            .patientId(patientId)
            .staffId(staffId)
            // no encounterId → auto-resolve
            .medicationName(TEST_MEDICATION)
            .dosage(TEST_DOSAGE)
            .frequency(TEST_FREQUENCY)
            .build();

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(authService.getCurrentUserId()).thenReturn(staff.getUser().getId());

        // determineHospitalId → staff.getHospital().getId()
        // encounterRepository lookup returns existing encounter
        when(encounterRepository.findFirstByPatient_IdAndStaff_IdAndHospital_IdOrderByEncounterDateDesc(
            patientId, staffId, hospitalId)).thenReturn(Optional.of(encounter));
        when(roleValidator.canCreatePrescription(any(), eq(hospitalId))).thenReturn(true);
        when(urhaRepository.findByUserIdAndHospitalIdAndRole_CodeIgnoreCaseAndActiveTrue(
            any(), eq(hospitalId), eq("DOCTOR"))).thenReturn(Optional.of(assignment));
        when(prescriptionRepository.save(any())).thenReturn(new Prescription());
        when(prescriptionMapper.toResponseDTO(any())).thenReturn(
            PrescriptionResponseDTO.builder().id(UUID.randomUUID()).build());

        PrescriptionResponseDTO result = prescriptionService.createPrescription(request, Locale.ENGLISH);
        assertThat(result).isNotNull();
    }

    // ═══════════════ resolveEncounterContext: auto-create new encounter ═══════════════

    @Test
    void createPrescriptionAutoCreatesNewEncounter() {
        PrescriptionRequestDTO request = PrescriptionRequestDTO.builder()
            .patientId(patientId)
            .staffId(staffId)
            .medicationName(TEST_MEDICATION)
            .dosage(TEST_DOSAGE)
            .frequency(TEST_FREQUENCY)
            .build();

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(authService.getCurrentUserId()).thenReturn(staff.getUser().getId());

        // no existing encounter found → createEncounterSnapshot
        when(encounterRepository.findFirstByPatient_IdAndStaff_IdAndHospital_IdOrderByEncounterDateDesc(
            patientId, staffId, hospitalId)).thenReturn(Optional.empty());
        when(urhaRepository.findByUserIdAndHospitalIdAndRole_CodeIgnoreCaseAndActiveTrue(
            any(), eq(hospitalId), eq("DOCTOR"))).thenReturn(Optional.of(assignment));
        // createEncounterSnapshot saves new encounter
        when(encounterRepository.save(any())).thenReturn(encounter);
        when(roleValidator.canCreatePrescription(any(), eq(hospitalId))).thenReturn(true);
        when(prescriptionRepository.save(any())).thenReturn(new Prescription());
        when(prescriptionMapper.toResponseDTO(any())).thenReturn(
            PrescriptionResponseDTO.builder().id(UUID.randomUUID()).build());

        PrescriptionResponseDTO result = prescriptionService.createPrescription(request, Locale.ENGLISH);
        assertThat(result).isNotNull();
        verify(encounterRepository).save(any(Encounter.class));
    }

    // ═══════════════ determineHospitalId: roleValidator fallback ═══════════════

    @Test
    void createPrescriptionUsesRoleValidatorHospitalIdFallback() {
        PrescriptionRequestDTO request = PrescriptionRequestDTO.builder()
            .patientId(patientId)
            .staffId(staffId)
            .medicationName(TEST_MEDICATION)
            .dosage(TEST_DOSAGE)
            .frequency(TEST_FREQUENCY)
            .build();

        // staff has no hospital, patient has no hospitalId
        Staff noHospStaff = new Staff();
        noHospStaff.setId(staffId);
        noHospStaff.setHospital(null);
        User sUser = new User();
        sUser.setId(UUID.randomUUID());
        noHospStaff.setUser(sUser);

        patient.setHospitalId(null);

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(noHospStaff));
        when(authService.getCurrentUserId()).thenReturn(sUser.getId());
        when(roleValidator.getCurrentHospitalId()).thenReturn(hospitalId);

        when(encounterRepository.findFirstByPatient_IdAndStaff_IdAndHospital_IdOrderByEncounterDateDesc(
            patientId, staffId, hospitalId)).thenReturn(Optional.empty());

        // resolveAssignmentForStaff: no direct assignment, lookup DOCTOR
        when(urhaRepository.findByUserIdAndHospitalIdAndRole_CodeIgnoreCaseAndActiveTrue(
            sUser.getId(), hospitalId, "DOCTOR")).thenReturn(Optional.of(assignment));

        // createEncounterSnapshot will fail because staff.getHospital() is null
        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class);
    }

    // ═══════════════ resolvePatient: findByUsernameOrEmail path ═══════════════

    @Test
    void createPrescriptionResolvesPatientByUsernameOrEmail() {
        PrescriptionRequestDTO request = PrescriptionRequestDTO.builder()
            .patientIdentifier("john@example.com")
            .staffId(staffId)
            .encounterId(encounterId)
            .medicationName(TEST_MEDICATION)
            .dosage(TEST_DOSAGE)
            .frequency(TEST_FREQUENCY)
            .build();

        when(patientRepository.findByUsernameOrEmail("john@example.com")).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(staff.getUser().getId());
        when(roleValidator.canCreatePrescription(any(), eq(hospitalId))).thenReturn(true);
        when(urhaRepository.findByUserIdAndHospitalIdAndRole_CodeIgnoreCaseAndActiveTrue(
            any(), eq(hospitalId), eq("DOCTOR"))).thenReturn(Optional.of(assignment));
        when(prescriptionRepository.save(any())).thenReturn(new Prescription());
        when(prescriptionMapper.toResponseDTO(any())).thenReturn(
            PrescriptionResponseDTO.builder().id(UUID.randomUUID()).build());

        PrescriptionResponseDTO result = prescriptionService.createPrescription(request, Locale.ENGLISH);
        assertThat(result).isNotNull();
    }

    // ═══════════════ resolveAssignmentForStaff: staff assignment hospital mismatch ═══════════════

    @Test
    void createPrescriptionStaffAssignmentHospitalMismatchFallsToUrha() {
        PrescriptionRequestDTO request = buildRequest();

        // Set staff's assignment with a DIFFERENT hospital
        com.example.hms.model.Hospital otherHospital = new com.example.hms.model.Hospital();
        otherHospital.setId(UUID.randomUUID());
        UserRoleHospitalAssignment mismatchAssignment = new UserRoleHospitalAssignment();
        mismatchAssignment.setHospital(otherHospital);
        staff.setAssignment(mismatchAssignment);

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(staff.getUser().getId());
        when(roleValidator.canCreatePrescription(any(), eq(hospitalId))).thenReturn(true);
        when(urhaRepository.findByUserIdAndHospitalIdAndRole_CodeIgnoreCaseAndActiveTrue(
            any(), eq(hospitalId), eq("DOCTOR"))).thenReturn(Optional.of(assignment));
        when(prescriptionRepository.save(any())).thenReturn(new Prescription());
        when(prescriptionMapper.toResponseDTO(any())).thenReturn(
            PrescriptionResponseDTO.builder().id(UUID.randomUUID()).build());

        PrescriptionResponseDTO result = prescriptionService.createPrescription(request, Locale.ENGLISH);
        assertThat(result).isNotNull();
        // Falls through to URHA lookup because assignment hospital doesn't match
        verify(urhaRepository).findByUserIdAndHospitalIdAndRole_CodeIgnoreCaseAndActiveTrue(
            any(), eq(hospitalId), eq("DOCTOR"));
    }

    // ═══════════════ resolveAssignmentForStaff: assignment with null hospital ═══════════════

    @Test
    void createPrescriptionStaffAssignmentNullHospitalFallsToUrha() {
        PrescriptionRequestDTO request = buildRequest();

        UserRoleHospitalAssignment nullHospAssignment = new UserRoleHospitalAssignment();
        nullHospAssignment.setHospital(null);
        staff.setAssignment(nullHospAssignment);

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(staff.getUser().getId());
        when(roleValidator.canCreatePrescription(any(), eq(hospitalId))).thenReturn(true);
        when(urhaRepository.findByUserIdAndHospitalIdAndRole_CodeIgnoreCaseAndActiveTrue(
            any(), eq(hospitalId), eq("DOCTOR"))).thenReturn(Optional.of(assignment));
        when(prescriptionRepository.save(any())).thenReturn(new Prescription());
        when(prescriptionMapper.toResponseDTO(any())).thenReturn(
            PrescriptionResponseDTO.builder().id(UUID.randomUUID()).build());

        PrescriptionResponseDTO result = prescriptionService.createPrescription(request, Locale.ENGLISH);
        assertThat(result).isNotNull();
    }

    // ═══════════════ createPrescription: encounter assignment present ═══════════════

    @Test
    void createPrescriptionUsesEncounterAssignment() {
        PrescriptionRequestDTO request = buildRequest();

        // Set encounter's assignment directly
        encounter.setAssignment(assignment);

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(staff.getUser().getId());
        when(roleValidator.canCreatePrescription(any(), eq(hospitalId))).thenReturn(true);
        when(prescriptionRepository.save(any())).thenReturn(new Prescription());
        when(prescriptionMapper.toResponseDTO(any())).thenReturn(
            PrescriptionResponseDTO.builder().id(UUID.randomUUID()).build());

        PrescriptionResponseDTO result = prescriptionService.createPrescription(request, Locale.ENGLISH);
        assertThat(result).isNotNull();
        // encounter's assignment was used directly - no URHA lookup
        verify(urhaRepository, never()).findByUserIdAndHospitalIdAndRole_CodeIgnoreCaseAndActiveTrue(any(), any(), any());
    }

    // ═══════════════ resolveAssignmentForStaff: staff null hospitalId ═══════════════

    @Test
    void resolveAssignmentForStaffWithNullHospitalIdThrows() {
        PrescriptionRequestDTO request = PrescriptionRequestDTO.builder()
            .patientId(patientId)
            .staffId(staffId)
            .encounterId(encounterId)
            .medicationName(TEST_MEDICATION)
            .dosage(TEST_DOSAGE)
            .frequency(TEST_FREQUENCY)
            .build();

        // encounter has no hospital → ensureContextConsistency throws
        Encounter noHospEncounter = Encounter.builder()
            .patient(patient).staff(staff).hospital(null).build();
        noHospEncounter.setId(encounterId);

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(noHospEncounter));
        when(authService.getCurrentUserId()).thenReturn(staff.getUser().getId());

        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class);
    }

    // ═══════════════ list: findAll fallback ═══════════════

    @Test
    void listWithNoFiltersCallsFindAll() {
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(prescriptionRepository.findByHospital_Id(eq(hospitalId), any(Pageable.class)))
            .thenReturn(Page.empty());

        Page<PrescriptionResponseDTO> result = prescriptionService.list(null, null, null, null,
            org.springframework.data.domain.PageRequest.of(0, 10), Locale.ENGLISH);
        assertThat(result).isEmpty();
        verify(prescriptionRepository).findByHospital_Id(eq(hospitalId), any(Pageable.class));
    }

    // ═══════════════ determineHospitalId: null staff ═══════════════

    @Test
    void determineHospitalIdWithNullStaffUsesPatient() {
        PrescriptionRequestDTO request = PrescriptionRequestDTO.builder()
            .patientId(patientId)
            .encounterId(encounterId)
            .medicationName(TEST_MEDICATION)
            .dosage(TEST_DOSAGE)
            .frequency(TEST_FREQUENCY)
            .build();

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        UUID currentUserId = UUID.randomUUID();
        when(authService.getCurrentUserId()).thenReturn(currentUserId);
        when(staffRepository.findFirstByUserIdOrderByCreatedAtAsc(currentUserId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(roleValidator.canCreatePrescription(any(), eq(hospitalId))).thenReturn(true);
        when(urhaRepository.findByUserIdAndHospitalIdAndRole_CodeIgnoreCaseAndActiveTrue(
            any(), eq(hospitalId), eq("DOCTOR"))).thenReturn(Optional.of(assignment));
        when(prescriptionRepository.save(any())).thenReturn(new Prescription());
        when(prescriptionMapper.toResponseDTO(any())).thenReturn(
            PrescriptionResponseDTO.builder().id(UUID.randomUUID()).build());

        PrescriptionResponseDTO result = prescriptionService.createPrescription(request, Locale.ENGLISH);
        assertThat(result).isNotNull();
    }

    // ═══════════════ resolvePatient: UUID found but patient not found throws ═══════════════

    @Test
    void createPrescriptionResolvesPatientByUuidStringNotFound() {
        UUID unknownPatientId = UUID.randomUUID();
        PrescriptionRequestDTO request = PrescriptionRequestDTO.builder()
            .patientIdentifier(unknownPatientId.toString())
            .staffId(staffId)
            .encounterId(encounterId)
            .medicationName(TEST_MEDICATION)
            .dosage(TEST_DOSAGE)
            .frequency(TEST_FREQUENCY)
            .build();

        when(patientRepository.findByUsernameOrEmail(unknownPatientId.toString())).thenReturn(Optional.empty());
        when(patientRepository.findByMrn(unknownPatientId.toString())).thenReturn(List.of());
        when(patientRepository.findByIdUnscoped(unknownPatientId)).thenReturn(Optional.empty());
        when(authService.getCurrentUserId()).thenReturn(staff.getUser().getId());

        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    // ═══════════════ ensureContextConsistency: encounter.getPatient() null ═══════════════

    @Test
    void createPrescriptionWhenEncounterPatientNullThrows() {
        PrescriptionRequestDTO request = buildRequest();
        encounter.setPatient(null); // patient is null on encounter

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(staff.getUser().getId());

        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class);
    }

    // ═══════════════ ensureContextConsistency: encounter.getStaff() null ═══════════════

    @Test
    void createPrescriptionWhenEncounterStaffNullThrows() {
        PrescriptionRequestDTO request = buildRequest();
        encounter.setStaff(null); // staff is null on encounter

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(staff.getUser().getId());

        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class);
    }

    // ═══════════════ resolveEncounterContext: determineHospitalId returns null ═══════════════

    @Test
    void createPrescriptionWhenDetermineHospitalIdReturnsNullThrows() {
        PrescriptionRequestDTO request = PrescriptionRequestDTO.builder()
            .patientId(patientId)
            .staffId(staffId)
            // no encounterId → triggers resolveEncounterContext
            .medicationName(TEST_MEDICATION)
            .dosage(TEST_DOSAGE)
            .frequency(TEST_FREQUENCY)
            .build();

        Staff noHospStaff = new Staff();
        noHospStaff.setId(staffId);
        noHospStaff.setHospital(null);
        User sUser = new User();
        sUser.setId(UUID.randomUUID());
        noHospStaff.setUser(sUser);

        patient.setHospitalId(null);

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(noHospStaff));
        when(authService.getCurrentUserId()).thenReturn(sUser.getId());
        when(roleValidator.getCurrentHospitalId()).thenReturn(null);

        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class);
    }

    // ═══════════════ resolveAssignmentForStaff: null staff throws ═══════════════

    @Test
    void createPrescriptionWhenResolveAssignmentWithNullStaffThrows() {
        PrescriptionRequestDTO request = PrescriptionRequestDTO.builder()
            .patientId(patientId)
            .staffId(staffId)
            .medicationName(TEST_MEDICATION)
            .dosage(TEST_DOSAGE)
            .frequency(TEST_FREQUENCY)
            .build();

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(authService.getCurrentUserId()).thenReturn(staff.getUser().getId());

        // no existing encounter, auto-resolve
        when(encounterRepository.findFirstByPatient_IdAndStaff_IdAndHospital_IdOrderByEncounterDateDesc(
            any(), any(), any())).thenReturn(Optional.empty());

        // resolveAssignmentForStaff: staff has no direct assignment
        // DOCTOR and ROLE_DOCTOR both empty → throws
        when(urhaRepository.findByUserIdAndHospitalIdAndRole_CodeIgnoreCaseAndActiveTrue(
            any(), eq(hospitalId), eq("DOCTOR"))).thenReturn(Optional.empty());
        when(urhaRepository.findByUserIdAndHospitalIdAndRole_CodeIgnoreCaseAndActiveTrue(
            any(), eq(hospitalId), eq("ROLE_DOCTOR"))).thenReturn(Optional.empty());

        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class);
    }

    // ═══════════════ resolveAssignmentForStaff: fromStaff non-null but hospital null ═══════════════

    @Test
    void createPrescriptionWhenStaffAssignmentHospitalNullFallsToUrha() {
        PrescriptionRequestDTO request = buildRequest();

        UserRoleHospitalAssignment badAssignment = new UserRoleHospitalAssignment();
        badAssignment.setId(UUID.randomUUID());
        badAssignment.setHospital(null); // null hospital on assignment
        staff.setAssignment(badAssignment);

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(staff.getUser().getId());

        // encounter has assignment → resolvePrescriberAssignmentOrThrow returns it directly
        UserRoleHospitalAssignment encAssignment = new UserRoleHospitalAssignment();
        encAssignment.setId(UUID.randomUUID());
        encounter.setAssignment(encAssignment);

        when(roleValidator.canCreatePrescription(any(), eq(hospitalId))).thenReturn(true);
        when(prescriptionMapper.toEntity(any(), any(), any(), any())).thenReturn(mappedOrder());
        when(prescriptionRepository.save(any())).thenReturn(new Prescription());
        when(prescriptionMapper.toResponseDTO(any())).thenReturn(PrescriptionResponseDTO.builder().build());

        PrescriptionResponseDTO result = prescriptionService.createPrescription(request, Locale.ENGLISH);
        assertThat(result).isNotNull();
    }

    // ═══════════════ resolveAssignmentForStaff: fromStaff non-null, hospital non-null, but ID doesn't match ═══════════════

    @Test
    void createPrescriptionWhenStaffAssignmentHospitalIdMismatchFallsToUrha() {
        PrescriptionRequestDTO request = PrescriptionRequestDTO.builder()
            .patientId(patientId)
            .staffId(staffId)
            // no encounterId → triggers auto-create
            .medicationName(TEST_MEDICATION)
            .dosage(TEST_DOSAGE)
            .frequency(TEST_FREQUENCY)
            .build();

        Hospital otherHospital = new Hospital();
        otherHospital.setId(UUID.randomUUID()); // different hospital ID

        UserRoleHospitalAssignment mismatchedAssignment = new UserRoleHospitalAssignment();
        mismatchedAssignment.setId(UUID.randomUUID());
        mismatchedAssignment.setHospital(otherHospital); // hospital doesn't match
        staff.setAssignment(mismatchedAssignment);

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(authService.getCurrentUserId()).thenReturn(staff.getUser().getId());

        // no existing encounter
        when(encounterRepository.findFirstByPatient_IdAndStaff_IdAndHospital_IdOrderByEncounterDateDesc(
            any(), any(), any())).thenReturn(Optional.empty());

        // URHA lookup returns a valid assignment
        UserRoleHospitalAssignment urhaAssignment = new UserRoleHospitalAssignment();
        urhaAssignment.setId(UUID.randomUUID());
        when(urhaRepository.findByUserIdAndHospitalIdAndRole_CodeIgnoreCaseAndActiveTrue(
            any(), eq(hospitalId), eq("DOCTOR"))).thenReturn(Optional.of(urhaAssignment));

        // auto-create encounter
        when(encounterRepository.save(any())).thenReturn(encounter);
        when(roleValidator.canCreatePrescription(any(), eq(hospitalId))).thenReturn(true);
        when(prescriptionMapper.toEntity(any(), any(), any(), any())).thenReturn(mappedOrder());
        when(prescriptionRepository.save(any())).thenReturn(new Prescription());
        when(prescriptionMapper.toResponseDTO(any())).thenReturn(PrescriptionResponseDTO.builder().build());

        PrescriptionResponseDTO result = prescriptionService.createPrescription(request, Locale.ENGLISH);
        assertThat(result).isNotNull();
    }

    // ═══════════════ resolveAssignmentForStaff: staff.getUser() == null throws ═══════════════

    @Test
    void createPrescriptionWhenStaffUserNullThrowsMissingUser() {
        PrescriptionRequestDTO request = PrescriptionRequestDTO.builder()
            .patientId(patientId)
            .staffId(staffId)
            .medicationName(TEST_MEDICATION)
            .dosage(TEST_DOSAGE)
            .frequency(TEST_FREQUENCY)
            .build();

        staff.setUser(null); // null user on staff
        staff.setAssignment(null); // no direct assignment

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(authService.getCurrentUserId()).thenReturn(UUID.randomUUID());

        // no existing encounter
        when(encounterRepository.findFirstByPatient_IdAndStaff_IdAndHospital_IdOrderByEncounterDateDesc(
            any(), any(), any())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class);
    }

    // ═══════════════ matchesAllergen: reverse match (allergen contains medication) ═══════════════

    @Test
    void createPrescriptionWithAllergenContainingMedication() {
        // Set encounter assignment so resolvePrescriberAssignmentOrThrow returns immediately
        encounter.setAssignment(assignment);

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(staff.getUser().getId());
        when(roleValidator.canCreatePrescription(any(), eq(hospitalId))).thenReturn(true);

        // allergen display is broader than medication name: "Amoxicillin Penicillin Compound"
        // medication is "penicillin" — allergenLower.contains(medLower) → true
        PatientAllergy allergy = PatientAllergy.builder()
            .allergenDisplay("Amoxicillin Penicillin Compound")
            .severity(com.example.hms.enums.AllergySeverity.MILD)
            .reaction("Rash")
            .active(true)
            .build();
        when(patientAllergyRepository.findByPatient_Id(patientId))
            .thenReturn(List.of(allergy));

        when(prescriptionMapper.toEntity(any(), any(), any(), any())).thenReturn(mappedOrder());
        when(prescriptionRepository.save(any())).thenReturn(new Prescription());
        when(prescriptionMapper.toResponseDTO(any())).thenReturn(PrescriptionResponseDTO.builder().build());

        // A match proceeds only with an override and its reason (QA D83).
        PrescriptionRequestDTO allergenRequest = PrescriptionRequestDTO.builder()
            .patientId(patientId)
            .staffId(staffId)
            .encounterId(encounterId)
            .forceOverride(true)
            .overrideReason("Tolerated before, monitored")
            .medicationName("penicillin")
            .dosage(TEST_DOSAGE)
            .frequency(TEST_FREQUENCY)
            .build();

        PrescriptionResponseDTO result = prescriptionService.createPrescription(allergenRequest, Locale.ENGLISH);
        assertThat(result).isNotNull();
    }

    // ═══════════════ determineHospitalId: staff null, patient has hospitalId ═══════════════

    @Test
    void createPrescriptionDetermineHospitalIdFromPatientWhenStaffHospitalNull() {
        PrescriptionRequestDTO request = PrescriptionRequestDTO.builder()
            .patientId(patientId)
            .staffId(staffId)
            .medicationName(TEST_MEDICATION)
            .dosage(TEST_DOSAGE)
            .frequency(TEST_FREQUENCY)
            .build();

        // staff has no hospital → determineHospitalId falls to patient.getHospitalId()
        Staff noHospStaff = new Staff();
        noHospStaff.setId(staffId);
        noHospStaff.setHospital(null);
        User sUser = new User();
        sUser.setId(UUID.randomUUID());
        noHospStaff.setUser(sUser);

        // patient has hospitalId
        patient.setHospitalId(hospitalId);

        Hospital resolvedHosp = new Hospital();
        resolvedHosp.setId(hospitalId);

        // Build an encounter that passes ensureContextConsistency:
        // encounter.hospital != null, encounter.patient matches, encounter.staff matches noHospStaff
        // staff.hospital must not be null for consistency check → set it here after determineHospitalId
        // Actually, the found encounter sets its own staff to noHospStaff. But staff.hospital is null → throws.
        // This means the patient.hospitalId branch in determineHospitalId is tested but ensureContextConsistency fails.
        // We should expect BusinessException for the hospital mismatch.
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(noHospStaff));
        when(authService.getCurrentUserId()).thenReturn(sUser.getId());

        // The encounter found must also have noHospStaff as staff to pass consistency
        Encounter foundEnc = new Encounter();
        foundEnc.setId(UUID.randomUUID());
        foundEnc.setHospital(resolvedHosp);
        foundEnc.setPatient(patient);
        foundEnc.setStaff(noHospStaff);

        when(encounterRepository.findFirstByPatient_IdAndStaff_IdAndHospital_IdOrderByEncounterDateDesc(
            patientId, staffId, hospitalId)).thenReturn(Optional.of(foundEnc));

        // staff.getHospital() is null → ensureContextConsistency throws
        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class);
    }

    // ═══════════════ determineHospitalId: staff null hospital, patient null hospitalId → roleValidator ═══════════════

    @Test
    void createPrescriptionDetermineHospitalIdFromRoleValidator() {
        PrescriptionRequestDTO request = PrescriptionRequestDTO.builder()
            .patientId(patientId)
            .staffId(staffId)
            .medicationName(TEST_MEDICATION)
            .dosage(TEST_DOSAGE)
            .frequency(TEST_FREQUENCY)
            .build();

        // staff has no hospital, patient has no hospitalId
        // → determineHospitalId falls through to roleValidator.getCurrentHospitalId()
        Staff noHospStaff = new Staff();
        noHospStaff.setId(staffId);
        noHospStaff.setHospital(null);
        User sUser = new User();
        sUser.setId(UUID.randomUUID());
        noHospStaff.setUser(sUser);

        patient.setHospitalId(null);

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(noHospStaff));
        when(authService.getCurrentUserId()).thenReturn(sUser.getId());
        when(roleValidator.getCurrentHospitalId()).thenReturn(hospitalId);

        Hospital resolvedHosp = new Hospital();
        resolvedHosp.setId(hospitalId);

        Encounter foundEnc = new Encounter();
        foundEnc.setId(UUID.randomUUID());
        foundEnc.setHospital(resolvedHosp);
        foundEnc.setPatient(patient);
        foundEnc.setStaff(noHospStaff); // matching staff

        when(encounterRepository.findFirstByPatient_IdAndStaff_IdAndHospital_IdOrderByEncounterDateDesc(
            patientId, staffId, hospitalId)).thenReturn(Optional.of(foundEnc));

        // staff.getHospital() is null → ensureContextConsistency throws
        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class);
    }

    // ═══════════════ updatePrescription: hospital null after ensureContextConsistency ═══════════════

    @Test
    void updatePrescriptionWhenHospitalNullAfterConsistencyThrows() {
        UUID prescId = UUID.randomUUID();
        PrescriptionRequestDTO request = buildRequest();

        Prescription existing = new Prescription();
        existing.setId(prescId);

        // encounter with null hospital will fail in ensureContextConsistency
        Encounter noHospEnc = Encounter.builder()
            .patient(patient)
            .staff(staff)
            .hospital(null)
            .build();
        noHospEnc.setId(encounterId);

        when(prescriptionRepository.findByIdForUpdate(prescId)).thenReturn(Optional.of(existing));
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(noHospEnc));
        when(authService.getCurrentUserId()).thenReturn(staff.getUser().getId());

        assertThatThrownBy(() -> prescriptionService.updatePrescription(prescId, request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class);
    }

    // ═══════════════ updatePrescription: happy path all branches ═══════════════

    @Test
    void updatePrescriptionHappyPathFullFlow() {
        UUID prescId = UUID.randomUUID();
        PrescriptionRequestDTO request = buildRequest();

        Prescription existing = new Prescription();
        existing.setId(prescId);

        // Set encounter assignment so resolvePrescriberAssignmentOrThrow returns immediately
        encounter.setAssignment(assignment);

        when(prescriptionRepository.findByIdForUpdate(prescId)).thenReturn(Optional.of(existing));
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(staff.getUser().getId());
        when(roleValidator.canCreatePrescription(any(), eq(hospitalId))).thenReturn(true);
        when(prescriptionRepository.save(any())).thenReturn(existing);
        when(prescriptionMapper.toResponseDTO(any())).thenReturn(PrescriptionResponseDTO.builder().build());

        PrescriptionResponseDTO result = prescriptionService.updatePrescription(prescId, request, Locale.ENGLISH);
        assertThat(result).isNotNull();
    }

    // ═══════════════ resolvePrescriberAssignmentOrThrow: encounter null ═══════════════

    @Test
    void createPrescriptionResolvePrescriberWhenEncounterAssignmentNull() {
        PrescriptionRequestDTO request = buildRequest();

        // encounter has no assignment → falls to resolveAssignmentForStaff
        encounter.setAssignment(null);
        // staff assignment matches hospital → resolveAssignmentForStaff returns it
        staff.setAssignment(assignment);

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(staff.getUser().getId());
        when(roleValidator.canCreatePrescription(any(), eq(hospitalId))).thenReturn(true);

        when(prescriptionMapper.toEntity(any(), any(), any(), any())).thenReturn(mappedOrder());
        when(prescriptionRepository.save(any())).thenReturn(new Prescription());
        when(prescriptionMapper.toResponseDTO(any())).thenReturn(PrescriptionResponseDTO.builder().build());

        PrescriptionResponseDTO result = prescriptionService.createPrescription(request, Locale.ENGLISH);
        assertThat(result).isNotNull();
    }

    // ═══════════════ ensureContextConsistency: encounter.getStaff() non-null but ID mismatch ═══════════════

    @Test
    void createPrescriptionWhenEncounterStaffIdMismatchThrows() {
        PrescriptionRequestDTO request = buildRequest();

        Staff otherStaff = new Staff();
        otherStaff.setId(UUID.randomUUID()); // different staff ID
        encounter.setStaff(otherStaff);

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(staff.getUser().getId());

        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class);
    }

    // ═══════════════ Hospital scope enforcement tests ═══════════════

    @Test
    void getPrescriptionById_crossHospital_throws404() {
        UUID id = UUID.randomUUID();
        UUID otherHospId = UUID.randomUUID();
        Hospital hosp = new Hospital(); hosp.setId(UUID.randomUUID());
        Prescription prescription = new Prescription();
        prescription.setId(id);
        prescription.setHospital(hosp);

        when(prescriptionRepository.findById(id)).thenReturn(Optional.of(prescription));
        when(roleValidator.requireActiveHospitalId()).thenReturn(otherHospId);

        assertThatThrownBy(() -> prescriptionService.getPrescriptionById(id, Locale.ENGLISH))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void getPrescriptionById_sameHospital_success() {
        UUID id = UUID.randomUUID();
        UUID hospId = UUID.randomUUID();
        Hospital hosp = new Hospital(); hosp.setId(hospId);
        Prescription prescription = new Prescription();
        prescription.setId(id);
        prescription.setHospital(hosp);
        PrescriptionResponseDTO dto = PrescriptionResponseDTO.builder().id(id).build();

        when(prescriptionRepository.findById(id)).thenReturn(Optional.of(prescription));
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospId);
        when(prescriptionMapper.toResponseDTO(prescription)).thenReturn(dto);

        assertThat(prescriptionService.getPrescriptionById(id, Locale.ENGLISH)).isSameAs(dto);
    }

    @Test
    void deletePrescription_crossHospital_throws404() {
        UUID id = UUID.randomUUID();
        UUID otherHospId = UUID.randomUUID();
        Hospital hosp = new Hospital(); hosp.setId(UUID.randomUUID());
        Prescription prescription = new Prescription();
        prescription.setId(id);
        prescription.setHospital(hosp);

        when(prescriptionRepository.findById(id)).thenReturn(Optional.of(prescription));
        when(roleValidator.requireActiveHospitalId()).thenReturn(otherHospId);

        assertThatThrownBy(() -> prescriptionService.deletePrescription(id, Locale.ENGLISH))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void list_withPatientFilter_usesHospitalScopedQuery() {
        UUID hospId = UUID.randomUUID();
        Pageable pageable = PageRequest.of(0, 10);

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospId);
        when(recordAccessPolicy.readableHospitalIds(any(), eq(patientId), eq(hospId))).thenReturn(Set.of(hospId));
        when(prescriptionRepository.findSentAcrossHospitals(patientId, Set.of(hospId), hospId,
            PrescriptionServiceImpl.NEVER_SENT, pageable)).thenReturn(Page.empty());

        Page<PrescriptionResponseDTO> result = prescriptionService.list(patientId, null, null, null, pageable, Locale.ENGLISH);
        assertThat(result).isEmpty();
    }

    @Test
    void list_withStaffFilter_usesHospitalScopedQuery() {
        UUID hospId = UUID.randomUUID();
        Pageable pageable = PageRequest.of(0, 10);

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospId);
        when(prescriptionRepository.findByStaff_IdAndHospital_Id(staffId, hospId, pageable))
            .thenReturn(Page.empty());

        Page<PrescriptionResponseDTO> result = prescriptionService.list(null, staffId, null, null, pageable, Locale.ENGLISH);
        assertThat(result).isEmpty();
    }

    @Test
    void list_withEncounterFilter_usesHospitalScopedQuery() {
        UUID hospId = UUID.randomUUID();
        Pageable pageable = PageRequest.of(0, 10);

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospId);
        when(prescriptionRepository.findByEncounter_IdAndHospital_Id(encounterId, hospId, pageable))
            .thenReturn(Page.empty());

        Page<PrescriptionResponseDTO> result = prescriptionService.list(null, null, encounterId, null, pageable, Locale.ENGLISH);
        assertThat(result).isEmpty();
    }

    @Test
    void list_withNoFilter_usesHospitalScopedQuery() {
        UUID hospId = UUID.randomUUID();
        Pageable pageable = PageRequest.of(0, 10);

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospId);
        when(prescriptionRepository.findByHospital_Id(hospId, pageable))
            .thenReturn(Page.empty());

        Page<PrescriptionResponseDTO> result = prescriptionService.list(null, null, null, null, pageable, Locale.ENGLISH);
        assertThat(result).isEmpty();
    }

    /* ── Gap G12: the status filter ──────────────────────────────────── */

    @Test
    void list_withStatusFilter_usesTheStatusScopedQuery() {
        UUID hospId = UUID.randomUUID();
        Pageable pageable = PageRequest.of(0, 10);
        List<com.example.hms.enums.PrescriptionStatus> statuses =
            List.of(com.example.hms.enums.PrescriptionStatus.PENDING_CLARIFICATION,
                    com.example.hms.enums.PrescriptionStatus.PENDING_STOCK);

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospId);
        when(prescriptionRepository.findByHospital_IdAndStatusIn(hospId, statuses, pageable))
            .thenReturn(Page.empty());

        assertThat(prescriptionService.list(null, null, null, statuses, pageable, Locale.ENGLISH)).isEmpty();
        verify(prescriptionRepository).findByHospital_IdAndStatusIn(hospId, statuses, pageable);
        verify(prescriptionRepository, never()).findByHospital_Id(any(UUID.class), any(Pageable.class));
    }

    @Test
    void list_withEmptyStatusFilter_behavesAsNoFilter() {
        // `?status=` binds to an empty list. Returning an empty page for it
        // would be the same silent lie the filter exists to remove.
        UUID hospId = UUID.randomUUID();
        Pageable pageable = PageRequest.of(0, 10);

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospId);
        when(prescriptionRepository.findByHospital_Id(hospId, pageable)).thenReturn(Page.empty());

        assertThat(prescriptionService.list(null, null, null, List.of(), pageable, Locale.ENGLISH)).isEmpty();
        verify(prescriptionRepository).findByHospital_Id(hospId, pageable);
    }

    @Test
    void list_withStatusFilter_andStaffFilter_usesTheCombinedQuery() {
        UUID hospId = UUID.randomUUID();
        Pageable pageable = PageRequest.of(0, 10);
        List<com.example.hms.enums.PrescriptionStatus> statuses =
            List.of(com.example.hms.enums.PrescriptionStatus.PENDING_CLARIFICATION);

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospId);
        when(prescriptionRepository.findByStaff_IdAndHospital_IdAndStatusIn(staffId, hospId, statuses, pageable))
            .thenReturn(Page.empty());

        assertThat(prescriptionService.list(null, staffId, null, statuses, pageable, Locale.ENGLISH)).isEmpty();
        verify(prescriptionRepository).findByStaff_IdAndHospital_IdAndStatusIn(staffId, hospId, statuses, pageable);
    }

    @Test
    void list_withStatusFilter_andPatientFilter_stillCrossesTheReadableHospitals() {
        UUID hospId = UUID.randomUUID();
        Pageable pageable = PageRequest.of(0, 10);
        List<com.example.hms.enums.PrescriptionStatus> statuses =
            List.of(com.example.hms.enums.PrescriptionStatus.SIGNED);

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospId);
        when(recordAccessPolicy.readableHospitalIds(any(), eq(patientId), eq(hospId))).thenReturn(Set.of(hospId));
        when(prescriptionRepository.findSentAcrossHospitalsAndStatusIn(
                patientId, Set.of(hospId), hospId, PrescriptionServiceImpl.NEVER_SENT, statuses, pageable)).thenReturn(Page.empty());

        assertThat(prescriptionService.list(patientId, null, null, statuses, pageable, Locale.ENGLISH)).isEmpty();
        verify(prescriptionRepository)
            .findSentAcrossHospitalsAndStatusIn(patientId, Set.of(hospId), hospId, PrescriptionServiceImpl.NEVER_SENT, statuses, pageable);
    }

    @Test
    void list_withStatusFilter_andEncounterFilter_usesTheCombinedQuery() {
        UUID hospId = UUID.randomUUID();
        Pageable pageable = PageRequest.of(0, 10);
        List<com.example.hms.enums.PrescriptionStatus> statuses =
            List.of(com.example.hms.enums.PrescriptionStatus.DISPENSED);

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospId);
        when(prescriptionRepository.findByEncounter_IdAndHospital_IdAndStatusIn(encounterId, hospId, statuses, pageable))
            .thenReturn(Page.empty());

        assertThat(prescriptionService.list(null, null, encounterId, statuses, pageable, Locale.ENGLISH)).isEmpty();
        verify(prescriptionRepository)
            .findByEncounter_IdAndHospital_IdAndStatusIn(encounterId, hospId, statuses, pageable);
    }

    @Test
    void list_withStatusFilter_andNoHospitalScope_usesTheCrossTenantStatusQuery() {
        // The super-admin global view: requireActiveHospitalId returns null.
        Pageable pageable = PageRequest.of(0, 10);
        List<com.example.hms.enums.PrescriptionStatus> statuses =
            List.of(com.example.hms.enums.PrescriptionStatus.PENDING_CLARIFICATION);

        when(roleValidator.requireActiveHospitalId()).thenReturn(null);
        when(prescriptionRepository.findByStatusIn(statuses, pageable)).thenReturn(Page.empty());

        assertThat(prescriptionService.list(null, null, null, statuses, pageable, Locale.ENGLISH)).isEmpty();
        verify(prescriptionRepository).findByStatusIn(statuses, pageable);
        verify(prescriptionRepository, never()).findAll(any(Pageable.class));
    }

    /* ── The super-admin global view: requireActiveHospitalId returns null ── */

    @Test
    void list_withPatientFilter_andNoHospitalScope_usesTheUnscopedQueries() {
        Pageable pageable = PageRequest.of(0, 10);
        List<com.example.hms.enums.PrescriptionStatus> statuses =
            List.of(com.example.hms.enums.PrescriptionStatus.SIGNED);

        when(roleValidator.requireActiveHospitalId()).thenReturn(null);
        when(prescriptionRepository.findByPatient_Id(patientId, pageable)).thenReturn(Page.empty());
        when(prescriptionRepository.findByPatient_IdAndStatusIn(patientId, statuses, pageable))
            .thenReturn(Page.empty());

        assertThat(prescriptionService.list(patientId, null, null, null, pageable, Locale.ENGLISH)).isEmpty();
        assertThat(prescriptionService.list(patientId, null, null, statuses, pageable, Locale.ENGLISH)).isEmpty();

        verify(prescriptionRepository).findByPatient_Id(patientId, pageable);
        verify(prescriptionRepository).findByPatient_IdAndStatusIn(patientId, statuses, pageable);
        // No hospital scope means no cross-hospital reach to record.
        verifyNoInteractions(reachRecorder);
    }

    @Test
    void list_withStaffFilter_andNoHospitalScope_usesTheUnscopedQueries() {
        Pageable pageable = PageRequest.of(0, 10);
        List<com.example.hms.enums.PrescriptionStatus> statuses =
            List.of(com.example.hms.enums.PrescriptionStatus.DISPENSED);

        when(roleValidator.requireActiveHospitalId()).thenReturn(null);
        when(prescriptionRepository.findByStaff_Id(staffId, pageable)).thenReturn(Page.empty());
        when(prescriptionRepository.findByStaff_IdAndStatusIn(staffId, statuses, pageable))
            .thenReturn(Page.empty());

        assertThat(prescriptionService.list(null, staffId, null, null, pageable, Locale.ENGLISH)).isEmpty();
        assertThat(prescriptionService.list(null, staffId, null, statuses, pageable, Locale.ENGLISH)).isEmpty();

        verify(prescriptionRepository).findByStaff_Id(staffId, pageable);
        verify(prescriptionRepository).findByStaff_IdAndStatusIn(staffId, statuses, pageable);
    }

    @Test
    void list_withEncounterFilter_andNoHospitalScope_usesTheUnscopedQueries() {
        Pageable pageable = PageRequest.of(0, 10);
        List<com.example.hms.enums.PrescriptionStatus> statuses =
            List.of(com.example.hms.enums.PrescriptionStatus.CANCELLED);

        when(roleValidator.requireActiveHospitalId()).thenReturn(null);
        when(prescriptionRepository.findByEncounter_Id(encounterId, pageable)).thenReturn(Page.empty());
        when(prescriptionRepository.findByEncounter_IdAndStatusIn(encounterId, statuses, pageable))
            .thenReturn(Page.empty());

        assertThat(prescriptionService.list(null, null, encounterId, null, pageable, Locale.ENGLISH)).isEmpty();
        assertThat(prescriptionService.list(null, null, encounterId, statuses, pageable, Locale.ENGLISH)).isEmpty();

        verify(prescriptionRepository).findByEncounter_Id(encounterId, pageable);
        verify(prescriptionRepository).findByEncounter_IdAndStatusIn(encounterId, statuses, pageable);
    }

    @Test
    void list_withNoFilterAtAll_andNoHospitalScope_fallsBackToFindAll() {
        Pageable pageable = PageRequest.of(0, 10);

        when(roleValidator.requireActiveHospitalId()).thenReturn(null);
        when(prescriptionRepository.findAll(pageable)).thenReturn(Page.empty());

        assertThat(prescriptionService.list(null, null, null, null, pageable, Locale.ENGLISH)).isEmpty();
        verify(prescriptionRepository).findAll(pageable);
    }

    @Test
    void list_withAnAllNullStatusList_behavesAsNoFilter() {
        // Spring binds `?status=` to a single-element list holding null. It is
        // not "no status can match" — see list_withEmptyStatusFilter.
        Pageable pageable = PageRequest.of(0, 10);
        List<com.example.hms.enums.PrescriptionStatus> statuses =
            java.util.Arrays.asList((com.example.hms.enums.PrescriptionStatus) null);

        when(roleValidator.requireActiveHospitalId()).thenReturn(null);
        when(prescriptionRepository.findAll(pageable)).thenReturn(Page.empty());

        assertThat(prescriptionService.list(null, null, null, statuses, pageable, Locale.ENGLISH)).isEmpty();
        verify(prescriptionRepository).findAll(pageable);
        verify(prescriptionRepository, never()).findByStatusIn(any(), any(Pageable.class));
    }

    @Test
    void getPrescriptionsByPatientId_usesHospitalScopedQuery() {
        UUID hospId = UUID.randomUUID();

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospId);
        when(recordAccessPolicy.readableHospitalIds(any(), eq(patientId), eq(hospId))).thenReturn(Set.of(hospId));
        when(prescriptionRepository.findByPatient_IdAndHospital_IdIn(patientId, Set.of(hospId)))
            .thenReturn(List.of());

        List<PrescriptionResponseDTO> result = prescriptionService.getPrescriptionsByPatientId(patientId, Locale.ENGLISH);
        assertThat(result).isEmpty();
    }

    // ---------- resolvePatient unscoped lookup ----------

    @Test
    void createPrescription_usesUnscopedPatientLookup() {
        // Verifies that findByIdUnscoped is used (not tenant-scoped findById)
        // so multi-hospital patients are found regardless of caller's hospital context
        PrescriptionRequestDTO request = buildRequest();
        UUID currentUser = staff.getUser().getId();

        UserRoleHospitalAssignment encounterAssignment = new UserRoleHospitalAssignment();
        encounterAssignment.setId(UUID.randomUUID());
        encounterAssignment.setHospital(encounter.getHospital());
        encounter.setAssignment(encounterAssignment);

        Prescription mappedEntity = mappedOrder();
        PrescriptionResponseDTO responseDTO = PrescriptionResponseDTO.builder()
            .id(UUID.randomUUID()).build();

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);
        when(prescriptionMapper.toEntity(request, patient, staff, encounter)).thenReturn(mappedEntity);
        when(prescriptionRepository.save(mappedEntity)).thenReturn(mappedEntity);
        when(prescriptionMapper.toResponseDTO(mappedEntity)).thenReturn(responseDTO);

        PrescriptionResponseDTO result = prescriptionService.createPrescription(request, Locale.ENGLISH);

        assertThat(result).isSameAs(responseDTO);
        verify(patientRepository).findByIdUnscoped(patientId);
        verify(patientRepository, never()).findById(patientId);
    }

    @Test
    void createPrescriptionAttachesCdsAdvisoriesToResponse() {
        PrescriptionRequestDTO request = buildRequest();
        UserRoleHospitalAssignment encAssignment = new UserRoleHospitalAssignment();
        encAssignment.setId(UUID.randomUUID());
        encAssignment.setHospital(encounter.getHospital());
        encounter.setAssignment(encAssignment);

        UUID currentUser = staff.getUser().getId();
        Prescription mappedEntity = mappedOrder();
        PrescriptionResponseDTO responseDTO = PrescriptionResponseDTO.builder()
            .id(UUID.randomUUID()).build();

        com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard warning =
            new com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard(
                "Possible duplicate order: Ibuprofen", null,
                com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard.Indicator.WARNING,
                new com.example.hms.cdshooks.dto.CdsHookDtos.Source("HMS Duplicate-Order Check", null, null),
                null, null, null, "uuid");

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);
        when(prescriptionMapper.toEntity(request, patient, staff, encounter)).thenReturn(mappedEntity);
        when(prescriptionRepository.save(mappedEntity)).thenReturn(mappedEntity);
        when(prescriptionMapper.toResponseDTO(mappedEntity)).thenReturn(responseDTO);
        when(cdsRuleEngine.evaluateProposedPrescription(
                eq(patient), eq(hospitalId), org.mockito.ArgumentMatchers.argThat(
                    o -> TEST_MEDICATION.equals(o.medicationName()) && TEST_DOSAGE.equals(o.dosage()))))
            .thenReturn(List.of(warning));

        PrescriptionResponseDTO result = prescriptionService.createPrescription(request, Locale.ENGLISH);

        assertThat(result.getCdsAdvisories()).containsExactly(warning);
        verify(prescriptionRepository).save(mappedEntity);
    }

    @Test
    void createPrescriptionWithCriticalCdsAdvisoryAndNoOverrideBlocks() {
        PrescriptionRequestDTO request = buildRequest();
        UserRoleHospitalAssignment encAssignment = new UserRoleHospitalAssignment();
        encAssignment.setId(UUID.randomUUID());
        encAssignment.setHospital(encounter.getHospital());
        encounter.setAssignment(encAssignment);

        UUID currentUser = staff.getUser().getId();
        com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard critical =
            new com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard(
                "Drug-drug interaction: warfarin ↔ aspirin (MAJOR)", null,
                com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard.Indicator.CRITICAL,
                new com.example.hms.cdshooks.dto.CdsHookDtos.Source("HMS Drug-Drug Interaction Check", null, null),
                null, null, null, "uuid");

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);
        when(cdsRuleEngine.evaluateProposedPrescription(any(), any(), any(com.example.hms.cdshooks.rules.CdsRuleEngine.ProposedOrder.class)))
            .thenReturn(List.of(critical));

        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.cdshooks.CdsCriticalBlockException.class)
            // QA D1102: the box on the form, never the API field.
            .hasMessageContaining("Override critical advisory after clinical review")
            .hasMessageNotContaining("forceOverride")
            .hasMessageContaining("warfarin")
            .extracting("cards", as(InstanceOfAssertFactories.LIST))
            .hasSize(1);

        verify(prescriptionRepository, never()).save(any());
    }

    @Test
    void createPrescriptionWithCriticalCdsAdvisoryAndForceOverridePersists() {
        PrescriptionRequestDTO request = buildRequest();
        request.setForceOverride(true);
        // Round 18 (QA D935): an override of a critical alert states its reason.
        request.setOverrideReason("Benefit outweighs risk, INR monitored");
        UserRoleHospitalAssignment encAssignment = new UserRoleHospitalAssignment();
        encAssignment.setId(UUID.randomUUID());
        encAssignment.setHospital(encounter.getHospital());
        encounter.setAssignment(encAssignment);

        UUID currentUser = staff.getUser().getId();
        Prescription mappedEntity = mappedOrder();
        PrescriptionResponseDTO responseDTO = PrescriptionResponseDTO.builder()
            .id(UUID.randomUUID()).build();

        com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard critical =
            new com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard(
                "Drug-drug interaction: warfarin ↔ aspirin (MAJOR)", null,
                com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard.Indicator.CRITICAL,
                new com.example.hms.cdshooks.dto.CdsHookDtos.Source("HMS DDI", null, null),
                null, null, null, "uuid");

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);
        when(prescriptionMapper.toEntity(request, patient, staff, encounter)).thenReturn(mappedEntity);
        when(prescriptionRepository.save(mappedEntity)).thenReturn(mappedEntity);
        when(prescriptionMapper.toResponseDTO(mappedEntity)).thenReturn(responseDTO);
        when(cdsRuleEngine.evaluateProposedPrescription(any(), any(), any(com.example.hms.cdshooks.rules.CdsRuleEngine.ProposedOrder.class)))
            .thenReturn(List.of(critical));

        PrescriptionResponseDTO result = prescriptionService.createPrescription(request, Locale.ENGLISH);

        assertThat(result.getCdsAdvisories()).containsExactly(critical);
        verify(prescriptionRepository).save(mappedEntity);
        // Round 18 (QA D935): the reason is kept on the order.
        assertThat(mappedEntity.getOverrideReason()).isEqualTo("Benefit outweighs risk, INR monitored");
    }

    /** Round 18 (QA D935): forceOverride alone no longer passes a critical alert. */
    @Test
    void criticalCdsOverrideWithoutReasonIsRefused() {
        PrescriptionRequestDTO request = buildRequest();
        request.setForceOverride(true);
        request.setOverrideReason("   ");
        UserRoleHospitalAssignment encAssignment = new UserRoleHospitalAssignment();
        encAssignment.setId(UUID.randomUUID());
        encAssignment.setHospital(encounter.getHospital());
        encounter.setAssignment(encAssignment);
        UUID currentUser = staff.getUser().getId();
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);
        com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard softStop =
            new com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard(
                "Paracetamol: 52.63 mg/kg per dose is above 15 mg/kg", null,
                com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard.Indicator.CRITICAL,
                new com.example.hms.cdshooks.dto.CdsHookDtos.Source("HMS Pediatric Dose Check", null, null),
                null, null, null, "uuid");
        when(cdsRuleEngine.evaluateProposedPrescription(any(), any(), any(com.example.hms.cdshooks.rules.CdsRuleEngine.ProposedOrder.class)))
            .thenReturn(List.of(softStop));

        for (String reason : List.of("ok", "          ", "123456789")) {
            request.setOverrideReason(reason);
            assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
                .isInstanceOf(com.example.hms.cdshooks.CdsCriticalBlockException.class);
        }
        verify(prescriptionRepository, never()).save(any());
    }

    /** Round 18 (QA D935): a hard stop is refused even with an override and a reason. */
    @Test
    void cdsHardStopIsRefusedWhateverTheOverride() {
        PrescriptionRequestDTO request = buildRequest();
        request.setForceOverride(true);
        request.setOverrideReason("Prescriber insists");
        UserRoleHospitalAssignment encAssignment = new UserRoleHospitalAssignment();
        encAssignment.setId(UUID.randomUUID());
        encAssignment.setHospital(encounter.getHospital());
        encounter.setAssignment(encAssignment);
        UUID currentUser = staff.getUser().getId();
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);
        com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard hardStop =
            new com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard(
                "Paracetamol: 6000 mg per day is above the absolute daily maximum of 4000 mg", null,
                com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard.Indicator.CRITICAL,
                new com.example.hms.cdshooks.dto.CdsHookDtos.Source("HMS Pediatric Dose Check", null, null),
                null, null, null, "uuid", Boolean.TRUE);
        when(cdsRuleEngine.evaluateProposedPrescription(any(), any(), any(com.example.hms.cdshooks.rules.CdsRuleEngine.ProposedOrder.class)))
            .thenReturn(List.of(hardStop));

        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.cdshooks.CdsCriticalBlockException.class);
        verify(prescriptionRepository, never()).save(any());
    }

    // ── The signing ceremony (P2 #16) ─────────────────────────────────────
    // SIGNED was a status a client could simply assert. PrescriptionMapper
    // wrote dto.getStatus() straight onto the entity, and the table carried no
    // digest, signer or timestamp to contradict it — "signed" meant "a client
    // sent the string SIGNED".

    private Prescription signablePrescription(UUID prescriberUserId) {
        com.example.hms.model.User user = new com.example.hms.model.User();
        user.setId(prescriberUserId);
        com.example.hms.model.Staff prescriber = com.example.hms.model.Staff.builder().build();
        prescriber.setId(UUID.randomUUID());
        prescriber.setUser(user);

        com.example.hms.model.Hospital hospital =
            com.example.hms.model.Hospital.builder().name("CHU").code("CHU").build();
        hospital.setId(UUID.randomUUID());

        com.example.hms.model.Patient patient = new com.example.hms.model.Patient();
        patient.setId(UUID.randomUUID());

        Prescription rx = new Prescription();
        rx.setId(UUID.randomUUID());
        rx.setStatus(com.example.hms.enums.PrescriptionStatus.DRAFT);
        rx.setStaff(prescriber);
        rx.setHospital(hospital);
        rx.setPatient(patient);
        rx.setMedicationName("Amoxicillin");
        rx.setDosage(TEST_DOSAGE);
        rx.setFrequency(TEST_FREQUENCY);
        return rx;
    }

    // ── The co-sign ceremony + safeguard writers (P2 #15) ────────────────
    // The reassessment found the gates guarded a flag nothing could set, and
    // cosignedBy/cosignedAt had no writer — a requiresCosign prescription was
    // permanently unsignable once the gates went in.

    @Test
    void cosignRecordsASecondPrescriber() {
        UUID prescriberUserId = UUID.randomUUID();
        Prescription rx = signablePrescription(prescriberUserId);
        rx.setRequiresCosign(true);

        UUID cosignerUserId = UUID.randomUUID();
        Staff cosigner = Staff.builder().build();
        cosigner.setId(UUID.randomUUID());

        when(prescriptionRepository.findById(rx.getId())).thenReturn(Optional.of(rx));
        when(roleValidator.requireActiveHospitalId()).thenReturn(rx.getHospital().getId());
        when(roleValidator.getCurrentUserId()).thenReturn(cosignerUserId);
        when(roleValidator.isDoctor(cosignerUserId, rx.getHospital().getId())).thenReturn(true);
        when(staffRepository.findFirstByUserIdOrderByCreatedAtAsc(cosignerUserId))
            .thenReturn(Optional.of(cosigner));
        when(prescriptionRepository.save(any(Prescription.class))).thenAnswer(i -> i.getArgument(0));
        when(prescriptionMapper.toResponseDTO(any(Prescription.class)))
            .thenReturn(new PrescriptionResponseDTO());

        prescriptionService.cosignPrescription(rx.getId(), Locale.ENGLISH);

        assertThat(rx.getCosignedBy()).isSameAs(cosigner);
        assertThat(rx.getCosignedAt()).isNotNull();
    }

    @Test
    void cosignRefusesThePrescriberCosigningTheirOwnOrder() {
        // Letting the prescriber co-sign their own order would satisfy the
        // letter of the gate while deleting its point.
        UUID prescriberUserId = UUID.randomUUID();
        Prescription rx = signablePrescription(prescriberUserId);
        rx.setRequiresCosign(true);

        when(prescriptionRepository.findById(rx.getId())).thenReturn(Optional.of(rx));
        when(roleValidator.requireActiveHospitalId()).thenReturn(rx.getHospital().getId());
        when(roleValidator.getCurrentUserId()).thenReturn(prescriberUserId);
        when(roleValidator.isDoctor(prescriberUserId, rx.getHospital().getId())).thenReturn(true);
        when(staffRepository.findFirstByUserIdOrderByCreatedAtAsc(prescriberUserId))
            .thenReturn(Optional.of(rx.getStaff()));

        UUID rxId = rx.getId();
        assertThatThrownBy(() -> prescriptionService.cosignPrescription(rxId, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("own prescriber");
        assertThat(rx.getCosignedAt()).isNull();
    }

    @Test
    void cosignRefusesThePrescriberUnderAnotherOfTheirStaffRecords() {
        // Review of #1788: the record they prescribed under moved to another hospital and a new one was made here.
        UUID prescriberUserId = UUID.randomUUID();
        Prescription rx = signablePrescription(prescriberUserId);
        rx.setRequiresCosign(true);
        Staff newRecord = Staff.builder().hospital(rx.getHospital()).user(rx.getStaff().getUser()).build();
        newRecord.setId(UUID.randomUUID());
        when(prescriptionRepository.findById(rx.getId())).thenReturn(Optional.of(rx));
        when(roleValidator.requireActiveHospitalId()).thenReturn(rx.getHospital().getId());
        when(roleValidator.getCurrentUserId()).thenReturn(prescriberUserId);
        when(roleValidator.isDoctor(prescriberUserId, rx.getHospital().getId())).thenReturn(true);
        when(staffRepository.findByUserIdAndHospitalId(prescriberUserId, rx.getHospital().getId()))
            .thenReturn(Optional.of(newRecord));

        UUID rxId = rx.getId();
        assertThatThrownBy(() -> prescriptionService.cosignPrescription(rxId, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class).hasMessageContaining("own prescriber");
        assertThat(rx.getCosignedAt()).isNull();
    }

    @Test
    void cosignAdmitsADoctorWhoseStaffRowIsFiledAtAnotherHospital() {
        // A clinician given a role at a second hospital before V743 may still
        // have only their first staff row - membership lives in the assignment.
        // Anchoring the credential on a staff row AT the prescription's hospital
        // would refuse this person; the active doctor assignment there is what
        // makes them a co-signer.
        UUID prescriberUserId = UUID.randomUUID();
        Prescription rx = signablePrescription(prescriberUserId);
        rx.setRequiresCosign(true);

        UUID cosignerUserId = UUID.randomUUID();
        com.example.hms.model.Hospital otherHospital =
            com.example.hms.model.Hospital.builder().name("CSREF").code("CSREF").build();
        otherHospital.setId(UUID.randomUUID());
        Staff soleStaffRowFiledElsewhere = Staff.builder().hospital(otherHospital).build();
        soleStaffRowFiledElsewhere.setId(UUID.randomUUID());

        when(prescriptionRepository.findById(rx.getId())).thenReturn(Optional.of(rx));
        when(roleValidator.requireActiveHospitalId()).thenReturn(rx.getHospital().getId());
        when(roleValidator.getCurrentUserId()).thenReturn(cosignerUserId);
        when(roleValidator.isDoctor(cosignerUserId, rx.getHospital().getId())).thenReturn(true);
        when(staffRepository.findFirstByUserIdOrderByCreatedAtAsc(cosignerUserId))
            .thenReturn(Optional.of(soleStaffRowFiledElsewhere));
        when(prescriptionRepository.save(any(Prescription.class))).thenAnswer(i -> i.getArgument(0));
        when(prescriptionMapper.toResponseDTO(any(Prescription.class)))
            .thenReturn(new PrescriptionResponseDTO());

        prescriptionService.cosignPrescription(rx.getId(), Locale.ENGLISH);

        assertThat(rx.getCosignedBy()).isSameAs(soleStaffRowFiledElsewhere);
        assertThat(rx.getCosignedAt()).isNotNull();

        // With a row at the prescription's hospital too (V743), that one is recorded as the co-signer.
        Staff rowHere = Staff.builder().hospital(rx.getHospital()).build();
        rowHere.setId(UUID.randomUUID());
        when(staffRepository.findByUserIdAndHospitalId(cosignerUserId, rx.getHospital().getId()))
            .thenReturn(Optional.of(rowHere));
        rx.setCosignedAt(null);
        rx.setCosignedBy(null);

        prescriptionService.cosignPrescription(rx.getId(), Locale.ENGLISH);

        assertThat(rx.getCosignedBy()).isSameAs(rowHere);
    }

    @Test
    void cosignRefusesADoctorWithNoAssignmentAtThePrescriptionsHospital() {
        // Holding ROLE_DOCTOR somewhere and a staff row somewhere used to be
        // enough to co-sign an order at a hospital the caller has no active
        // assignment at.
        UUID prescriberUserId = UUID.randomUUID();
        Prescription rx = signablePrescription(prescriberUserId);
        rx.setRequiresCosign(true);

        UUID cosignerUserId = UUID.randomUUID();
        Staff staffElsewhere = Staff.builder().build();
        staffElsewhere.setId(UUID.randomUUID());

        when(prescriptionRepository.findById(rx.getId())).thenReturn(Optional.of(rx));
        when(roleValidator.requireActiveHospitalId()).thenReturn(rx.getHospital().getId());
        when(roleValidator.getCurrentUserId()).thenReturn(cosignerUserId);
        when(roleValidator.isDoctor(cosignerUserId, rx.getHospital().getId())).thenReturn(false);
        when(roleValidator.isPhysician(cosignerUserId, rx.getHospital().getId())).thenReturn(false);
        when(roleValidator.isSurgeon(cosignerUserId, rx.getHospital().getId())).thenReturn(false);
        lenient().when(staffRepository.findFirstByUserIdOrderByCreatedAtAsc(cosignerUserId))
            .thenReturn(Optional.of(staffElsewhere));

        UUID rxId = rx.getId();
        assertThatThrownBy(() -> prescriptionService.cosignPrescription(rxId, Locale.ENGLISH))
            // Client-safe: the row was already resolved in scope, so the
            // caller is told what they would need (GlobalExceptionHandler).
            .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class)
            .hasMessageContaining("active prescribing assignment");
        assertThat(rx.getCosignedAt()).isNull();
        assertThat(rx.getCosignedBy()).isNull();
    }

    @Test
    void cosignAdmitsASurgeonTheAnnotationAlreadyAdmits() {
        // RoleExpansion makes a surgeon a doctor before the controller's
        // hasAuthority('ROLE_DOCTOR') runs; the per-hospital RoleValidator
        // checks match the stored assignment code and do not know that, so
        // naming only DOCTOR here would refuse someone the annotation admits.
        UUID prescriberUserId = UUID.randomUUID();
        Prescription rx = signablePrescription(prescriberUserId);
        rx.setRequiresCosign(true);

        UUID cosignerUserId = UUID.randomUUID();
        Staff cosigner = Staff.builder().build();
        cosigner.setId(UUID.randomUUID());

        when(prescriptionRepository.findById(rx.getId())).thenReturn(Optional.of(rx));
        when(roleValidator.requireActiveHospitalId()).thenReturn(rx.getHospital().getId());
        when(roleValidator.getCurrentUserId()).thenReturn(cosignerUserId);
        when(roleValidator.isDoctor(cosignerUserId, rx.getHospital().getId())).thenReturn(false);
        when(roleValidator.isPhysician(cosignerUserId, rx.getHospital().getId())).thenReturn(false);
        when(roleValidator.isSurgeon(cosignerUserId, rx.getHospital().getId())).thenReturn(true);
        when(staffRepository.findFirstByUserIdOrderByCreatedAtAsc(cosignerUserId))
            .thenReturn(Optional.of(cosigner));
        when(prescriptionRepository.save(any(Prescription.class))).thenAnswer(i -> i.getArgument(0));
        when(prescriptionMapper.toResponseDTO(any(Prescription.class)))
            .thenReturn(new PrescriptionResponseDTO());

        prescriptionService.cosignPrescription(rx.getId(), Locale.ENGLISH);

        assertThat(rx.getCosignedBy()).isSameAs(cosigner);
    }

    @Test
    void cosignInTheUnscopedViewCredentialsAgainstThePrescriptionsHospital() {
        // The positive half, and the only test that can tell the two candidate
        // anchors apart: no active scope, but an assignment at the ORDER's
        // hospital, and the co-signature goes through. An implementation that
        // anchored on the acting scope would ask isDoctor(user, null) here and
        // refuse.
        UUID prescriberUserId = UUID.randomUUID();
        Prescription rx = signablePrescription(prescriberUserId);
        rx.setRequiresCosign(true);

        UUID cosignerUserId = UUID.randomUUID();
        Staff cosigner = Staff.builder().build();
        cosigner.setId(UUID.randomUUID());

        when(prescriptionRepository.findById(rx.getId())).thenReturn(Optional.of(rx));
        when(roleValidator.requireActiveHospitalId()).thenReturn(null);
        when(roleValidator.getCurrentUserId()).thenReturn(cosignerUserId);
        when(roleValidator.isDoctor(cosignerUserId, rx.getHospital().getId())).thenReturn(true);
        when(staffRepository.findFirstByUserIdOrderByCreatedAtAsc(cosignerUserId))
            .thenReturn(Optional.of(cosigner));
        when(prescriptionRepository.save(any(Prescription.class))).thenAnswer(i -> i.getArgument(0));
        when(prescriptionMapper.toResponseDTO(any(Prescription.class)))
            .thenReturn(new PrescriptionResponseDTO());

        prescriptionService.cosignPrescription(rx.getId(), Locale.ENGLISH);

        assertThat(rx.getCosignedBy()).isSameAs(cosigner);
        assertThat(rx.getCosignedAt()).isNotNull();
        verify(roleValidator, never()).isDoctor(cosignerUserId, null);
    }

    @Test
    void cosignInTheUnscopedViewStillAnchorsOnThePrescriptionsHospital() {
        // No active hospital scope: the prescription's own hospital is the
        // only defined anchor, and the assignment there still has to hold.
        UUID prescriberUserId = UUID.randomUUID();
        Prescription rx = signablePrescription(prescriberUserId);
        rx.setRequiresCosign(true);

        UUID cosignerUserId = UUID.randomUUID();

        when(prescriptionRepository.findById(rx.getId())).thenReturn(Optional.of(rx));
        when(roleValidator.requireActiveHospitalId()).thenReturn(null);
        when(roleValidator.getCurrentUserId()).thenReturn(cosignerUserId);
        when(roleValidator.isDoctor(cosignerUserId, rx.getHospital().getId())).thenReturn(false);
        when(roleValidator.isPhysician(cosignerUserId, rx.getHospital().getId())).thenReturn(false);
        when(roleValidator.isSurgeon(cosignerUserId, rx.getHospital().getId())).thenReturn(false);

        UUID rxId = rx.getId();
        assertThatThrownBy(() -> prescriptionService.cosignPrescription(rxId, Locale.ENGLISH))
            // Client-safe: the row was already resolved in scope, so the
            // caller is told what they would need (GlobalExceptionHandler).
            .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class)
            .hasMessageContaining("active prescribing assignment");
        assertThat(rx.getCosignedBy()).isNull();
    }

    @Test
    void cosignRefusesAPrescriptionThatNeverDeclaredTheRequirement() {
        Prescription rx = signablePrescription(UUID.randomUUID());

        UUID cosignerUserId = UUID.randomUUID();
        Staff cosigner = Staff.builder().build();
        cosigner.setId(UUID.randomUUID());

        when(prescriptionRepository.findById(rx.getId())).thenReturn(Optional.of(rx));
        when(roleValidator.requireActiveHospitalId()).thenReturn(rx.getHospital().getId());
        when(roleValidator.getCurrentUserId()).thenReturn(cosignerUserId);
        when(roleValidator.isDoctor(cosignerUserId, rx.getHospital().getId())).thenReturn(true);
        when(staffRepository.findFirstByUserIdOrderByCreatedAtAsc(cosignerUserId))
            .thenReturn(Optional.of(cosigner));

        UUID rxId = rx.getId();
        assertThatThrownBy(() -> prescriptionService.cosignPrescription(rxId, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("does not declare");
    }

    @Test
    void createPrescriptionRefusesAClientAssertedTransmitted() {
        // Blocking only SIGNED protected the word, not the capability: a
        // client-asserted TRANSMITTED still landed on the entity, and
        // TRANSMITTED is dispensable. Nothing in the backend ever writes
        // TRANSMITTED, so the only writer it ever had was this hole.
        PrescriptionRequestDTO request = PrescriptionRequestDTO.builder()
            .patientId(patientId)
            .medicationName(TEST_MEDICATION)
            .dosage(TEST_DOSAGE)
            .frequency(TEST_FREQUENCY)
            .status(com.example.hms.enums.PrescriptionStatus.TRANSMITTED)
            .build();

        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).getMessageKey()).isEqualTo("prescription.status.notAssertable");
        verify(prescriptionRepository, never()).save(any());
    }

    @Test
    void updatePrescriptionAcceptsTheCurrentStatusEchoedBackWhileAwaitingClarification() {
        // The portal echoes the current status into every PUT (prescriptions.ts);
        // the "doctor edits first" path of gap G5 depends on that echo being
        // a no-op rather than a refused client assertion.
        UUID rxId = UUID.randomUUID();
        Prescription existing = new Prescription();
        existing.setId(rxId);
        existing.setStatus(com.example.hms.enums.PrescriptionStatus.PENDING_CLARIFICATION);
        existing.setControlledSubstance(true);

        PrescriptionRequestDTO request = PrescriptionRequestDTO.builder()
            .patientId(patientId)
            .medicationName(TEST_MEDICATION)
            .dosage(TEST_DOSAGE)
            .frequency(TEST_FREQUENCY)
            .status(com.example.hms.enums.PrescriptionStatus.PENDING_CLARIFICATION)
            .controlledSubstance(false)
            .build();

        when(prescriptionRepository.findByIdForUpdate(rxId)).thenReturn(Optional.of(existing));

        // The echoed status passes the status rule; the safeguard rule, which
        // runs next, is what refuses this request — proving the status check
        // did not.
        assertThatThrownBy(() -> prescriptionService.updatePrescription(rxId, request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("cannot be removed by editing");
    }

    @Test
    void updatePrescriptionStillRefusesAnEchoedWorkflowStatusOutsideClarification() {
        // The echo exemption is PENDING_CLARIFICATION only: updatePrescription
        // rewrites the drug and the dose, and a portal PUT echoing DISPENSED
        // must not be a way to edit an order already handed over.
        UUID rxId = UUID.randomUUID();
        Prescription existing = new Prescription();
        existing.setId(rxId);
        existing.setStatus(com.example.hms.enums.PrescriptionStatus.DISPENSED);

        PrescriptionRequestDTO request = PrescriptionRequestDTO.builder()
            .patientId(patientId)
            .medicationName(TEST_MEDICATION)
            .dosage(TEST_DOSAGE)
            .frequency(TEST_FREQUENCY)
            .status(com.example.hms.enums.PrescriptionStatus.DISPENSED)
            .build();

        when(prescriptionRepository.findByIdForUpdate(rxId)).thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> prescriptionService.updatePrescription(rxId, request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).getMessageKey()).isEqualTo("prescription.status.notAssertable");
        verify(prescriptionRepository, never()).save(any());
    }

    @Test
    void updatePrescriptionAllowsWithdrawalWhileAwaitingClarificationAndClosesTheQuestion() {
        // A contraindicated order must be cancellable on the spot, not first
        // resolved back into the pharmacy queue.
        UUID rxId = UUID.randomUUID();
        UUID doctorUserId = UUID.randomUUID();
        Prescription existing = new Prescription();
        existing.setId(rxId);
        existing.setStatus(com.example.hms.enums.PrescriptionStatus.PENDING_CLARIFICATION);
        existing.setClarificationReason("Dose au-dessus du plafond rénal");
        existing.setControlledSubstance(true);

        PrescriptionRequestDTO request = PrescriptionRequestDTO.builder()
            .patientId(patientId)
            .medicationName(TEST_MEDICATION)
            .dosage(TEST_DOSAGE)
            .frequency(TEST_FREQUENCY)
            .status(com.example.hms.enums.PrescriptionStatus.CANCELLED)
            .withdrawalReason("Contre-indiqué, remplacé par une autre molécule")
            .controlledSubstance(false)
            .build();

        when(prescriptionRepository.findByIdForUpdate(rxId)).thenReturn(Optional.of(existing));
        when(roleValidator.getCurrentUserId()).thenReturn(doctorUserId);

        // The status rule lets the withdrawal through; the safeguard rule,
        // which runs next, is what refuses this particular request — so the
        // 409 did not fire.
        assertThatThrownBy(() -> prescriptionService.updatePrescription(rxId, request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("cannot be removed by editing");
        assertThat(existing.getClarificationResolvedAt()).isNotNull();
        assertThat(existing.getClarificationResolvedByUserId()).isEqualTo(doctorUserId);
        assertThat(existing.getClarificationReason()).isEqualTo("Dose au-dessus du plafond rénal");
    }

    @Test
    void updatePrescriptionRefusesAWithdrawalWithoutReasonWhileAwaitingClarification_D1098() {
        // QA D1098 class: the order was signed before the pharmacist asked;
        // withdrawing it states why, exactly as a SIGNED withdrawal does.
        UUID rxId = UUID.randomUUID();
        Prescription existing = new Prescription();
        existing.setId(rxId);
        existing.setStatus(com.example.hms.enums.PrescriptionStatus.PENDING_CLARIFICATION);

        PrescriptionRequestDTO request = PrescriptionRequestDTO.builder()
            .patientId(patientId)
            .medicationName(TEST_MEDICATION)
            .dosage(TEST_DOSAGE)
            .frequency(TEST_FREQUENCY)
            .status(com.example.hms.enums.PrescriptionStatus.CANCELLED)
            .withdrawalReason("   ")
            .build();

        when(prescriptionRepository.findByIdForUpdate(rxId)).thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> prescriptionService.updatePrescription(rxId, request, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .satisfies(e -> assertThat(((com.example.hms.exception.FieldBusinessException) e).getField())
                .as("QA D1368: the request's own key").isEqualTo("withdrawalReason"))
            .extracting(e -> ((BusinessException) e).getMessageKey())
            .isEqualTo("prescription.signed.withdrawalReason.required");
        assertThat(existing.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.PENDING_CLARIFICATION);
        assertThat(existing.getClarificationResolvedAt()).isNull();
        verify(prescriptionRepository, never()).save(any());
    }

    @Test
    void updatePrescriptionRefusesLeavingClarificationByStatus() {
        // The only exit from PENDING_CLARIFICATION is resolve-clarification.
        UUID rxId = UUID.randomUUID();
        Prescription existing = new Prescription();
        existing.setId(rxId);
        existing.setStatus(com.example.hms.enums.PrescriptionStatus.PENDING_CLARIFICATION);

        PrescriptionRequestDTO request = PrescriptionRequestDTO.builder()
            .patientId(patientId)
            .medicationName(TEST_MEDICATION)
            .dosage(TEST_DOSAGE)
            .frequency(TEST_FREQUENCY)
            .status(com.example.hms.enums.PrescriptionStatus.DRAFT)
            .build();

        when(prescriptionRepository.findByIdForUpdate(rxId)).thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> prescriptionService.updatePrescription(rxId, request, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.ConflictException.class)
            // QA D934 class: a sentence for the prescriber, no longer an API path.
            .hasMessageContaining("awaiting the prescriber's clarification");
        verify(prescriptionRepository, never()).save(any());
    }

    @Test
    void updatePrescriptionStillRefusesAClientAssertedWorkflowStatus() {
        UUID rxId = UUID.randomUUID();
        Prescription existing = new Prescription();
        existing.setId(rxId);
        existing.setStatus(com.example.hms.enums.PrescriptionStatus.DRAFT);

        PrescriptionRequestDTO request = PrescriptionRequestDTO.builder()
            .patientId(patientId)
            .medicationName(TEST_MEDICATION)
            .dosage(TEST_DOSAGE)
            .frequency(TEST_FREQUENCY)
            .status(com.example.hms.enums.PrescriptionStatus.DISPENSED)
            .build();

        when(prescriptionRepository.findByIdForUpdate(rxId)).thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> prescriptionService.updatePrescription(rxId, request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).getMessageKey()).isEqualTo("prescription.status.notAssertable");
        verify(prescriptionRepository, never()).save(any());
    }

    @Test
    void updatePrescriptionRefusesWithdrawingTheControlledFlag() {
        // Clearing controlledSubstance on an edit would drop the two-factor
        // gate an earlier revision declared it needed.
        UUID rxId = UUID.randomUUID();
        Prescription existing = new Prescription();
        existing.setId(rxId);
        existing.setControlledSubstance(true);

        PrescriptionRequestDTO request = PrescriptionRequestDTO.builder()
            .patientId(patientId)
            .medicationName(TEST_MEDICATION)
            .dosage(TEST_DOSAGE)
            .frequency(TEST_FREQUENCY)
            .controlledSubstance(false)
            .build();

        when(prescriptionRepository.findByIdForUpdate(rxId)).thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> prescriptionService.updatePrescription(rxId, request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("cannot be removed by editing");
        verify(prescriptionRepository, never()).save(any());
    }

    @Test
    void signPrescriptionRecordsSignerTimeAndDigest() {
        UUID prescriberUserId = UUID.randomUUID();
        Prescription rx = signablePrescription(prescriberUserId);

        when(prescriptionRepository.findById(rx.getId())).thenReturn(java.util.Optional.of(rx));
        when(roleValidator.requireActiveHospitalId()).thenReturn(rx.getHospital().getId());
        when(roleValidator.getCurrentUserId()).thenReturn(prescriberUserId);
        when(prescriptionRepository.save(any(Prescription.class))).thenAnswer(i -> i.getArgument(0));
        when(prescriptionMapper.toResponseDTO(any(Prescription.class)))
            .thenReturn(new PrescriptionResponseDTO());

        prescriptionService.signPrescription(rx.getId(), null, java.util.Locale.ENGLISH);

        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.SIGNED);
        assertThat(rx.getSignedAt()).isNotNull();
        assertThat(rx.getSignedBy()).isNotNull();
        assertThat(rx.getSignatureAlgorithm()).isEqualTo("SHA-256");
        // 64 hex characters — a SHA-256 digest, not a placeholder.
        assertThat(rx.getSignatureValue()).hasSize(64).matches("[0-9a-f]{64}");
    }

    @Test
    void signPrescriptionRefusesSomebodyElsesPrescription() {
        // A co-signature is a separate act with its own columns. Borrowing this
        // endpoint to sign another clinician's order would make the signature
        // attest to something it cannot know.
        Prescription rx = signablePrescription(UUID.randomUUID());

        when(prescriptionRepository.findById(rx.getId())).thenReturn(java.util.Optional.of(rx));
        when(roleValidator.requireActiveHospitalId()).thenReturn(rx.getHospital().getId());
        when(roleValidator.getCurrentUserId()).thenReturn(UUID.randomUUID());

        UUID rxId = rx.getId();
        assertThatThrownBy(() -> prescriptionService.signPrescription(rxId, null, java.util.Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class)
            .hasMessage("Only the prescribing clinician can sign this prescription.");
        assertThat(rx.getSignatureValue()).isNull();
    }

    @Test
    void signPrescriptionRefusesToSignTwice() {
        UUID prescriberUserId = UUID.randomUUID();
        Prescription rx = signablePrescription(prescriberUserId);
        rx.setSignatureValue("deadbeef");

        when(prescriptionRepository.findById(rx.getId())).thenReturn(java.util.Optional.of(rx));
        when(roleValidator.requireActiveHospitalId()).thenReturn(rx.getHospital().getId());

        UUID rxId = rx.getId();
        assertThatThrownBy(() -> prescriptionService.signPrescription(rxId, null, java.util.Locale.ENGLISH))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("already been signed");
    }

    @Test
    void signPrescriptionRefusesAControlledSubstanceWithoutTwoFactor() {
        // Signing IS the act of authorising, so this is the last place the
        // safeguard can be checked before the prescription becomes actionable.
        UUID prescriberUserId = UUID.randomUUID();
        Prescription rx = signablePrescription(prescriberUserId);
        rx.setControlledSubstance(true);

        when(prescriptionRepository.findById(rx.getId())).thenReturn(java.util.Optional.of(rx));
        when(roleValidator.requireActiveHospitalId()).thenReturn(rx.getHospital().getId());
        when(roleValidator.getCurrentUserId()).thenReturn(prescriberUserId);

        UUID rxId = rx.getId();
        assertThatThrownBy(() -> prescriptionService.signPrescription(rxId, null, java.util.Locale.ENGLISH))
            .isInstanceOf(BusinessException.class)
            .extracting("messageKey").isEqualTo("prescription.safeguard.CONTROLLED_SUBSTANCE.status");
        assertThat(rx.getSignatureValue()).isNull();
    }

    @Test
    void signPrescriptionRefusesAnAlreadyDispensedPrescription() {
        UUID prescriberUserId = UUID.randomUUID();
        Prescription rx = signablePrescription(prescriberUserId);
        rx.setStatus(com.example.hms.enums.PrescriptionStatus.DISPENSED);

        when(prescriptionRepository.findById(rx.getId())).thenReturn(java.util.Optional.of(rx));
        when(roleValidator.requireActiveHospitalId()).thenReturn(rx.getHospital().getId());

        UUID rxId = rx.getId();
        assertThatThrownBy(() -> prescriptionService.signPrescription(rxId, null, java.util.Locale.ENGLISH))
            .isInstanceOf(BusinessException.class)
            // QA D934 class: the status in words, not the enum constant.
            .hasMessageContaining("draft or awaiting signature")
            .hasMessageNotContaining("PENDING_SIGNATURE");
    }

    @Test
    void signPrescriptionIsNotReachableAcrossHospitals() {
        UUID prescriberUserId = UUID.randomUUID();
        Prescription rx = signablePrescription(prescriberUserId);

        when(prescriptionRepository.findById(rx.getId())).thenReturn(java.util.Optional.of(rx));
        when(roleValidator.requireActiveHospitalId()).thenReturn(UUID.randomUUID());

        UUID rxId = rx.getId();
        assertThatThrownBy(() -> prescriptionService.signPrescription(rxId, null, java.util.Locale.ENGLISH))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void getPrescriptionsByPatientIdFollowsThePatientAndAccountsTheReach() {
        // E9 #59c — the amoxicillin prescribed at Hôpital B is on the list at
        // Hôpital A when the policy reads B for this patient, and the
        // disclosure is accounted per source hospital.
        UUID otherHospitalId = UUID.randomUUID();
        Hospital other = new Hospital();
        other.setId(otherHospitalId);
        Hospital local = new Hospital();
        local.setId(hospitalId);
        Prescription localRx = new Prescription();
        localRx.setId(UUID.randomUUID());
        localRx.setHospital(local);
        Prescription foreignRx = new Prescription();
        foreignRx.setId(UUID.randomUUID());
        foreignRx.setHospital(other);
        foreignRx.setStatus(com.example.hms.enums.PrescriptionStatus.SIGNED);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(recordAccessPolicy.readableHospitalIds(any(), eq(patientId), eq(hospitalId)))
            .thenReturn(Set.of(hospitalId, otherHospitalId));
        when(prescriptionRepository.findByPatient_IdAndHospital_IdIn(patientId, Set.of(hospitalId, otherHospitalId)))
            .thenReturn(List.of(localRx, foreignRx));
        when(prescriptionMapper.toResponseDTO(any(Prescription.class)))
            .thenAnswer(inv -> PrescriptionResponseDTO.builder().id(((Prescription) inv.getArgument(0)).getId()).build());

        List<PrescriptionResponseDTO> result = prescriptionService.getPrescriptionsByPatientId(patientId, Locale.ENGLISH);

        assertThat(result).extracting(PrescriptionResponseDTO::getId).containsExactly(localRx.getId(), foreignRx.getId());
        verify(reachRecorder).recordReach(eq(patientId), eq(hospitalId), any(), isNull(),
            eq(Map.of(otherHospitalId.toString(), 1L)), anyString());
    }

    // ═══════════════ QA D652: a list never shows what its by-id read refuses ═══════════════

    /** Hospital A's prescription for the patient, as DOCTOR_A wrote it (8b3ca231 in the re-test was a DRAFT). */
    private Prescription foreignPrescription(UUID otherHospitalId, com.example.hms.enums.PrescriptionStatus status) {
        Hospital other = new Hospital();
        other.setId(otherHospitalId);
        Prescription rx = new Prescription();
        rx.setId(UUID.randomUUID());
        rx.setHospital(other);
        rx.setPatient(patient);
        rx.setStatus(status);
        return rx;
    }

    @Test
    void d652PagedListAcrossHospitalsAsksForTheSentRowsOnly() {
        // GET /prescriptions?patientId=<A3> as DOCTOR_B, X-Hospital-Id=B.
        UUID hospitalA = UUID.randomUUID();
        Pageable pageable = PageRequest.of(0, 100);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(recordAccessPolicy.readableHospitalIds(any(), eq(patientId), eq(hospitalId)))
            .thenReturn(Set.of(hospitalId, hospitalA));
        when(prescriptionRepository.findSentAcrossHospitals(patientId, Set.of(hospitalId, hospitalA),
            hospitalId, PrescriptionServiceImpl.NEVER_SENT, pageable))
            .thenReturn(new PageImpl<>(List.of()));

        prescriptionService.list(patientId, null, null, null, pageable, Locale.ENGLISH);

        verify(prescriptionRepository, never()).findByPatient_IdAndHospital_IdIn(any(), any(), any(Pageable.class));
        assertThat(PrescriptionServiceImpl.NEVER_SENT).containsExactlyInAnyOrder(
            com.example.hms.enums.PrescriptionStatus.DRAFT, com.example.hms.enums.PrescriptionStatus.PENDING_SIGNATURE);
    }

    @Test
    void d652UnpagedPatientListLeavesOutAnotherHospitalsDraft() {
        UUID hospitalA = UUID.randomUUID();
        Prescription draftAtA = foreignPrescription(hospitalA, com.example.hms.enums.PrescriptionStatus.DRAFT);
        Prescription signedAtA = foreignPrescription(hospitalA, com.example.hms.enums.PrescriptionStatus.SIGNED);
        Hospital local = new Hospital();
        local.setId(hospitalId);
        Prescription ownDraft = new Prescription();
        ownDraft.setId(UUID.randomUUID());
        ownDraft.setHospital(local);
        ownDraft.setStatus(com.example.hms.enums.PrescriptionStatus.DRAFT);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(recordAccessPolicy.readableHospitalIds(any(), eq(patientId), eq(hospitalId)))
            .thenReturn(Set.of(hospitalId, hospitalA));
        when(prescriptionRepository.findByPatient_IdAndHospital_IdIn(patientId, Set.of(hospitalId, hospitalA)))
            .thenReturn(List.of(draftAtA, signedAtA, ownDraft));
        when(prescriptionMapper.toResponseDTO(any(Prescription.class)))
            .thenAnswer(inv -> PrescriptionResponseDTO.builder().id(((Prescription) inv.getArgument(0)).getId()).build());

        List<PrescriptionResponseDTO> result = prescriptionService.getPrescriptionsByPatientId(patientId, Locale.ENGLISH);

        assertThat(result).extracting(PrescriptionResponseDTO::getId)
            .containsExactly(signedAtA.getId(), ownDraft.getId());
    }

    @Test
    void d652ByIdReadOfAnotherHospitalsDraftIs404() {
        // GET /prescriptions/<8b3ca231> as DOCTOR_B, X-Hospital-Id=B: 404, so the list must not show it.
        UUID hospitalA = UUID.randomUUID();
        Prescription draftAtA = foreignPrescription(hospitalA, com.example.hms.enums.PrescriptionStatus.DRAFT);
        UUID id = draftAtA.getId();
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(prescriptionRepository.findById(id)).thenReturn(Optional.of(draftAtA));
        org.mockito.Mockito.lenient().when(recordAccessPolicy.readableHospitalIds(any(), eq(patientId), eq(hospitalId)))
            .thenReturn(Set.of(hospitalId, hospitalA));

        assertThatThrownBy(() -> prescriptionService.getPrescriptionById(id, Locale.ENGLISH))
            .isInstanceOf(ResourceNotFoundException.class);
        verify(reachRecorder, never()).recordReach(any(), any(), any(), any(), any(), anyString());
    }

    @Test
    void d652ByIdReadOpensAnotherHospitalsSentPrescriptionTheListShows() {
        UUID hospitalA = UUID.randomUUID();
        Prescription signedAtA = foreignPrescription(hospitalA, com.example.hms.enums.PrescriptionStatus.SIGNED);
        UUID id = signedAtA.getId();
        PrescriptionResponseDTO dto = PrescriptionResponseDTO.builder().id(id).build();
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(prescriptionRepository.findById(id)).thenReturn(Optional.of(signedAtA));
        when(recordAccessPolicy.readableHospitalIds(any(), eq(patientId), eq(hospitalId)))
            .thenReturn(Set.of(hospitalId, hospitalA));
        when(prescriptionMapper.toResponseDTO(signedAtA)).thenReturn(dto);

        assertThat(prescriptionService.getPrescriptionById(id, Locale.ENGLISH)).isSameAs(dto);
        verify(reachRecorder).recordReach(eq(patientId), eq(hospitalId), any(), isNull(),
            eq(Map.of(hospitalA.toString(), 1L)), anyString());
    }

    @Test
    void d652ByIdReadOfAHospitalOutsideTheReadableSetIs404() {
        UUID hospitalA = UUID.randomUUID();
        Prescription signedAtA = foreignPrescription(hospitalA, com.example.hms.enums.PrescriptionStatus.SIGNED);
        UUID id = signedAtA.getId();
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(prescriptionRepository.findById(id)).thenReturn(Optional.of(signedAtA));
        when(recordAccessPolicy.readableHospitalIds(any(), eq(patientId), eq(hospitalId))).thenReturn(Set.of(hospitalId));

        assertThatThrownBy(() -> prescriptionService.getPrescriptionById(id, Locale.ENGLISH))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    // ═══════════════ withdrawal takes the partner offers with it ═══════════════

    private Prescription stubUpdateTo(UUID prescriptionId, com.example.hms.enums.PrescriptionStatus from,
                                      com.example.hms.enums.PrescriptionStatus to) {
        Prescription existing = new Prescription();
        existing.setId(prescriptionId);
        existing.setStatus(from);
        when(prescriptionRepository.findByIdForUpdate(prescriptionId)).thenReturn(Optional.of(existing));
        when(authService.getCurrentUserId()).thenReturn(staff.getUser().getId());
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(roleValidator.canCreatePrescription(any(), eq(hospitalId))).thenReturn(true);
        when(urhaRepository.findByUserIdAndHospitalIdAndRole_CodeIgnoreCaseAndActiveTrue(
            any(), eq(hospitalId), eq("DOCTOR")))
            .thenReturn(Optional.of(assignment));
        // the mapper is a mock: copy the requested status as the real one does
        org.mockito.Mockito.doAnswer(inv -> {
            ((Prescription) inv.getArgument(0)).setStatus(to);
            return null;
        }).when(prescriptionMapper).updateEntity(any(), any(), any(), any(), any());
        when(prescriptionRepository.save(any())).thenReturn(existing);
        when(prescriptionMapper.toResponseDTO(any())).thenReturn(
            PrescriptionResponseDTO.builder().id(prescriptionId).build());
        return existing;
    }

    private PrescriptionRequestDTO requestWithStatus(com.example.hms.enums.PrescriptionStatus status) {
        PrescriptionRequestDTO request = buildRequest();
        request.setStatus(status);
        return request;
    }

    @Test
    void portalPrescriptionsLeaveOutUnsignedDrafts() {
        // QA D101: the prescriber's work in progress is not shown to the patient.
        Prescription draft = new Prescription();
        draft.setId(UUID.randomUUID());
        draft.setStatus(com.example.hms.enums.PrescriptionStatus.DRAFT);
        Prescription pending = new Prescription();
        pending.setId(UUID.randomUUID());
        pending.setStatus(com.example.hms.enums.PrescriptionStatus.PENDING_SIGNATURE);
        Prescription signed = new Prescription();
        signed.setId(UUID.randomUUID());
        signed.setStatus(com.example.hms.enums.PrescriptionStatus.SIGNED);
        when(prescriptionRepository.findByPatient_Id(eq(patientId), any()))
            .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(draft, pending, signed)));
        when(prescriptionMapper.toResponseDTO(any(Prescription.class)))
            .thenAnswer(inv -> PrescriptionResponseDTO.builder().id(((Prescription) inv.getArgument(0)).getId()).build());
        when(readyForCollection.openPreparations(List.of(signed))).thenReturn(java.util.Map.of());

        assertThat(prescriptionService.getPrescriptionsForPortalPatient(patientId, Locale.FRENCH))
            .extracting(PrescriptionResponseDTO::getId)
            .containsExactly(signed.getId());
    }

    /** QA D1537 (round 40): a draft cancelled unsigned is not the patient's prescription; a signed one stopped is. */
    @Test
    void d1537_portalPrescriptionsLeaveOutADiscardedDraft() {
        Prescription discarded = new Prescription();
        discarded.setId(UUID.randomUUID());
        discarded.setStatus(com.example.hms.enums.PrescriptionStatus.CANCELLED);
        Prescription stopped = new Prescription();
        stopped.setId(UUID.randomUUID());
        stopped.setStatus(com.example.hms.enums.PrescriptionStatus.SIGNED);
        stopped.setStatus(com.example.hms.enums.PrescriptionStatus.DISCONTINUED);
        when(prescriptionRepository.findByPatient_Id(eq(patientId), any()))
            .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(discarded, stopped)));
        when(prescriptionMapper.toResponseDTO(any(Prescription.class)))
            .thenAnswer(inv -> PrescriptionResponseDTO.builder().id(((Prescription) inv.getArgument(0)).getId()).build());
        when(readyForCollection.openPreparations(List.of(stopped))).thenReturn(java.util.Map.of());

        assertThat(prescriptionService.getPrescriptionsForPortalPatient(patientId, Locale.FRENCH))
            .extracting(PrescriptionResponseDTO::getId)
            .containsExactly(stopped.getId());
    }

    /**
     * QA D1537 review (round 40): a signed order is never put back to a draft or to awaiting signature by
     * an edit; a signed, part-dispensed order withdrawn "as a draft" was read as never issued.
     */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "PARTIALLY_FILLED, DRAFT", "TRANSMITTED, PENDING_SIGNATURE", "PENDING_STOCK, DRAFT", "SENT_TO_PARTNER, DRAFT"})
    void d1537_aSignedOrderIsNeverPutBackToAProposal(com.example.hms.enums.PrescriptionStatus current,
                                                     com.example.hms.enums.PrescriptionStatus requested) {
        UUID prescriptionId = UUID.randomUUID();
        Prescription existing = new Prescription();
        existing.setId(prescriptionId);
        existing.setStatus(com.example.hms.enums.PrescriptionStatus.SIGNED);
        existing.setStatus(current);
        existing.setSignedAt(java.time.LocalDateTime.now().minusDays(2));
        when(prescriptionRepository.findByIdForUpdate(prescriptionId)).thenReturn(Optional.of(existing));
        org.mockito.Mockito.lenient().when(dispenseRepository.sumQuantityDispensedForPrescription(any(), any()))
            .thenReturn(java.math.BigDecimal.ONE);

        assertThatThrownBy(() -> prescriptionService.updatePrescription(prescriptionId, requestWithStatus(requested), Locale.ENGLISH))
            .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class, e -> {
                assertThat(e.getField()).isEqualTo("status");
                assertThat(e.getMessageKey()).isEqualTo("prescription.signed.noReturnToProposal");
            });
        assertThat(existing.getStatus()).isEqualTo(current);
        verify(prescriptionRepository, never()).save(any());
    }

    @Test
    void portalPrescriptionsCarryReadinessOnTheRowWithAFillWaiting() {
        // G15 AC-12
        Prescription waiting = new Prescription();
        waiting.setId(UUID.randomUUID());
        waiting.setStatus(com.example.hms.enums.PrescriptionStatus.SIGNED);
        Prescription other = new Prescription();
        other.setId(UUID.randomUUID());
        other.setStatus(com.example.hms.enums.PrescriptionStatus.DISPENSED);
        when(prescriptionRepository.findByPatient_Id(eq(patientId), any()))
            .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(waiting, other)));
        when(prescriptionMapper.toResponseDTO(any(Prescription.class)))
            .thenAnswer(inv -> PrescriptionResponseDTO.builder().id(((Prescription) inv.getArgument(0)).getId()).build());
        java.time.LocalDateTime readyAt = java.time.LocalDateTime.of(2026, 10, 6, 15, 30);
        when(readyForCollection.openPreparations(List.of(waiting, other))).thenReturn(java.util.Map.of(
            waiting.getId(), new com.example.hms.service.pharmacy.ReadyForCollectionLookup.Readiness(
                readyAt, "Pharmacie Centrale")));

        List<PrescriptionResponseDTO> result = prescriptionService.getPrescriptionsForPortalPatient(patientId, Locale.FRENCH);

        assertThat(result.get(0).getReadyForCollectionAt()).isEqualTo(readyAt);
        assertThat(result.get(0).getReadyForCollectionPharmacyName()).isEqualTo("Pharmacie Centrale");
        assertThat(result.get(1).getReadyForCollectionAt()).isNull();
    }

    // ═══════════════ G15: withdrawal and edit void a prepared fill (AC-8, AC-9) ═══════════════

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = com.example.hms.enums.PrescriptionStatus.class,
        names = {"CANCELLED", "DISCONTINUED"})
    void withdrawalVoidsTheOpenPreparation(com.example.hms.enums.PrescriptionStatus withdrawnTo) {
        UUID prescriptionId = UUID.randomUUID();
        Prescription existing = stubUpdateTo(prescriptionId,
            com.example.hms.enums.PrescriptionStatus.TRANSMITTED, withdrawnTo);

        prescriptionService.updatePrescription(prescriptionId, requestWithStatus(withdrawnTo), Locale.ENGLISH);

        verify(preparedFills).voidPreparedFill(existing,
            com.example.hms.enums.ReadyCancelReason.PRESCRIPTION_WITHDRAWN);
    }

    @Test
    void anyEditOfALiveOrderVoidsTheOpenPreparation() {
        UUID prescriptionId = UUID.randomUUID();
        Prescription existing = stubUpdateTo(prescriptionId,
            com.example.hms.enums.PrescriptionStatus.PARTIALLY_FILLED,
            com.example.hms.enums.PrescriptionStatus.PARTIALLY_FILLED);

        prescriptionService.updatePrescription(prescriptionId, buildRequest(), Locale.ENGLISH);

        verify(preparedFills).voidPreparedFill(existing,
            com.example.hms.enums.ReadyCancelReason.PRESCRIPTION_CHANGED);
    }

    /** Review of #1955 (QA r129 A-01): cancelling an order nobody signed removes its "to sign" task. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = com.example.hms.enums.PrescriptionStatus.class,
        names = {"DRAFT", "PENDING_SIGNATURE"})
    void withdrawingAnUnsignedOrderRemovesItsSigningTask(com.example.hms.enums.PrescriptionStatus unsigned) {
        UnsignedPrescriptionFollowUp followUp = mock(UnsignedPrescriptionFollowUp.class);
        prescriptionService.setUnsignedFollowUp(followUp);
        UUID prescriptionId = UUID.randomUUID();
        stubUpdateTo(prescriptionId, unsigned, com.example.hms.enums.PrescriptionStatus.CANCELLED);

        prescriptionService.updatePrescription(prescriptionId,
            requestWithStatus(com.example.hms.enums.PrescriptionStatus.CANCELLED), Locale.ENGLISH);

        verify(followUp).settled(prescriptionId);
    }

    // ═══════════════ G13: withdrawal and edit end the work-queue claim (AC-11) ═══════════════

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = com.example.hms.enums.PrescriptionStatus.class,
        names = {"CANCELLED", "DISCONTINUED"})
    void withdrawalEndsTheQueueClaimAsAPlainRelease(com.example.hms.enums.PrescriptionStatus withdrawnTo) {
        // global view (no pinned hospital): findByIdForUpdate, a super-admin's path; no scope call here
        UUID prescriptionId = UUID.randomUUID();
        Prescription existing = stubUpdateTo(prescriptionId,
            com.example.hms.enums.PrescriptionStatus.TRANSMITTED, withdrawnTo);
        UUID actor = staff.getUser().getId();
        when(authService.getCurrentUserId()).thenReturn(actor);

        prescriptionService.updatePrescription(prescriptionId, requestWithStatus(withdrawnTo), Locale.ENGLISH);

        verify(queueClaimService).releaseOnExit(existing,
            com.example.hms.enums.QueueClaimReleaseReason.WITHDRAWN, actor,
            com.example.hms.enums.QueueClaimExitActor.OTHER);
    }

    @Test
    void anyEditEndsTheQueueClaimAsChanged() {
        UUID prescriptionId = UUID.randomUUID();
        Prescription existing = stubUpdateTo(prescriptionId,
            com.example.hms.enums.PrescriptionStatus.TRANSMITTED,
            com.example.hms.enums.PrescriptionStatus.TRANSMITTED);
        UUID actor = staff.getUser().getId();
        when(authService.getCurrentUserId()).thenReturn(actor);

        prescriptionService.updatePrescription(prescriptionId, buildRequest(), Locale.ENGLISH);

        verify(queueClaimService).releaseOnExit(existing,
            com.example.hms.enums.QueueClaimReleaseReason.CHANGED, actor,
            com.example.hms.enums.QueueClaimExitActor.OTHER);
    }

    @Test
    void aRefusedEditKeepsTheQueueClaim() {
        UUID prescriptionId = UUID.randomUUID();
        Prescription existing = new Prescription();
        existing.setId(prescriptionId);
        existing.setStatus(com.example.hms.enums.PrescriptionStatus.CANCELLED);
        when(prescriptionRepository.findByIdForUpdate(prescriptionId)).thenReturn(Optional.of(existing));
        PrescriptionRequestDTO request = requestWithStatus(com.example.hms.enums.PrescriptionStatus.SIGNED);

        assertThatThrownBy(() -> prescriptionService.updatePrescription(prescriptionId, request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class);
        verifyNoInteractions(queueClaimService);
    }

    @Test
    void aRefusedEditVoidsNothing() {
        UUID prescriptionId = UUID.randomUUID();
        Prescription existing = new Prescription();
        existing.setId(prescriptionId);
        existing.setStatus(com.example.hms.enums.PrescriptionStatus.CANCELLED);
        when(prescriptionRepository.findByIdForUpdate(prescriptionId)).thenReturn(Optional.of(existing));
        PrescriptionRequestDTO request = requestWithStatus(com.example.hms.enums.PrescriptionStatus.SIGNED);

        assertThatThrownBy(() -> prescriptionService.updatePrescription(prescriptionId, request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class);
        verifyNoInteractions(preparedFills);
    }

    @Test
    void cancellingWithdrawsThePartnerOffers() {
        UUID prescriptionId = UUID.randomUUID();
        Prescription existing = stubUpdateTo(prescriptionId,
            com.example.hms.enums.PrescriptionStatus.SENT_TO_PARTNER,
            com.example.hms.enums.PrescriptionStatus.CANCELLED);

        prescriptionService.updatePrescription(prescriptionId,
            requestWithStatus(com.example.hms.enums.PrescriptionStatus.CANCELLED), Locale.ENGLISH);

        verify(withdrawnOrders).withdrawPartnerOffers(existing);
    }

    @Test
    void discontinuingWithdrawsThePartnerOffersToo() {
        UUID prescriptionId = UUID.randomUUID();
        Prescription existing = stubUpdateTo(prescriptionId,
            com.example.hms.enums.PrescriptionStatus.PARTNER_ACCEPTED,
            com.example.hms.enums.PrescriptionStatus.DISCONTINUED);

        prescriptionService.updatePrescription(prescriptionId,
            requestWithStatus(com.example.hms.enums.PrescriptionStatus.DISCONTINUED), Locale.ENGLISH);

        verify(withdrawnOrders).withdrawPartnerOffers(existing);
    }

    @Test
    void anEditThatDoesNotWithdrawLeavesPartnerOffersAlone() {
        UUID prescriptionId = UUID.randomUUID();
        stubUpdateTo(prescriptionId, com.example.hms.enums.PrescriptionStatus.SENT_TO_PARTNER,
            com.example.hms.enums.PrescriptionStatus.SENT_TO_PARTNER);

        prescriptionService.updatePrescription(prescriptionId, buildRequest(), Locale.ENGLISH);

        verifyNoInteractions(withdrawnOrders);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "CANCELLED,DRAFT", "CANCELLED,PENDING_SIGNATURE", "CANCELLED,SIGNED",
        "DISCONTINUED,DRAFT", "DISCONTINUED,PENDING_SIGNATURE", "DISCONTINUED,SIGNED"})
    void aWithdrawnPrescriptionCannotBeReopened(com.example.hms.enums.PrescriptionStatus withdrawn,
                                                com.example.hms.enums.PrescriptionStatus requested) {
        UUID prescriptionId = UUID.randomUUID();
        Prescription existing = new Prescription();
        existing.setId(prescriptionId);
        existing.setStatus(withdrawn);
        when(prescriptionRepository.findByIdForUpdate(prescriptionId)).thenReturn(Optional.of(existing));
        PrescriptionRequestDTO request = requestWithStatus(requested);

        assertThatThrownBy(() -> prescriptionService.updatePrescription(prescriptionId, request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).getMessageKey())
            .isEqualTo("prescription.withdrawn.final");
        assertThat(existing.getStatus()).isEqualTo(withdrawn);
        verify(prescriptionRepository, never()).save(any());
        verifyNoInteractions(withdrawnOrders, prescriptionMapper);
    }

    // ═══════════════ QA D83: allergy check covers accents, class, and needs a reason ═══════════════

    @Test
    void allergenMatchIgnoresAccentsAndCoversThePenicillinClass() {
        String allergy = "Pénicilline";
        assertThat(PrescriptionServiceImpl.matchesAllergen(
            PrescriptionServiceImpl.normalizeDrugText("Pénicilline V"), allergy)).isTrue();
        assertThat(PrescriptionServiceImpl.matchesAllergen(
            PrescriptionServiceImpl.normalizeDrugText("Amoxicillin 500 mg"), allergy)).isTrue();
        assertThat(PrescriptionServiceImpl.matchesAllergen(
            PrescriptionServiceImpl.normalizeDrugText("Amoxicilina"), "penicillin")).isTrue();
        assertThat(PrescriptionServiceImpl.matchesAllergen(
            PrescriptionServiceImpl.normalizeDrugText("Paracetamol"), allergy)).isFalse();
    }

    @Test
    void anOverrideWithoutAReasonIsRefusedForAPenicillinAllergicPatient() {
        encounter.setAssignment(assignment);
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(staff.getUser().getId());
        when(roleValidator.canCreatePrescription(any(), eq(hospitalId))).thenReturn(true);
        PatientAllergy allergy = PatientAllergy.builder()
            .allergenDisplay("Pénicilline")
            .severity(com.example.hms.enums.AllergySeverity.MODERATE)
            .active(true)
            .build();
        when(patientAllergyRepository.findByPatient_Id(patientId))
            .thenReturn(List.of(allergy));
        PrescriptionRequestDTO request = PrescriptionRequestDTO.builder()
            .patientId(patientId)
            .staffId(staffId)
            .encounterId(encounterId)
            .forceOverride(true)
            .medicationName("Amoxicilline")
            .dosage(TEST_DOSAGE)
            .frequency(TEST_FREQUENCY)
            .build();

        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class)
            .hasMessage("Enter a reason with at least 10 non-whitespace characters.");
        verify(prescriptionRepository, never()).save(any());
    }

    // ═══════════════ QA round 7 ═══════════════

    private PrescriptionRequestDTO requestWithoutEncounter() {
        return PrescriptionRequestDTO.builder()
            .patientId(patientId)
            .staffId(staffId)
            .medicationName(TEST_MEDICATION)
            .dosage(TEST_DOSAGE)
            .frequency(TEST_FREQUENCY)
            .build();
    }

    private void stubPrescriberWithoutEncounter() {
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(authService.getCurrentUserId()).thenReturn(staff.getUser().getId());
        lenient().when(roleValidator.canCreatePrescription(any(), eq(hospitalId))).thenReturn(true);
        lenient().when(prescriptionRepository.save(any())).thenReturn(new Prescription());
        lenient().when(prescriptionMapper.toResponseDTO(any())).thenReturn(
            PrescriptionResponseDTO.builder().id(UUID.randomUUID()).build());
        // The consultant's own doctor assignment, never the stay lead's.
        lenient().when(urhaRepository.findByUserIdAndHospitalIdAndRole_CodeIgnoreCaseAndActiveTrue(
            any(), eq(hospitalId), eq("DOCTOR"))).thenReturn(Optional.of(assignment));
    }

    @Test
    void d414_aConsultantsOrderForAnInpatientJoinsTheStayLedByAnotherDoctor() {
        stubPrescriberWithoutEncounter();
        Encounter stay = new Encounter();
        stay.setId(UUID.randomUUID());
        stay.setHospital(encounter.getHospital());
        stay.setPatient(patient);
        stay.setAdmissionId(UUID.randomUUID());
        stay.setStatus(com.example.hms.enums.EncounterStatus.IN_PROGRESS);
        com.example.hms.model.Admission stayAdmission = new com.example.hms.model.Admission();
        stayAdmission.setId(stay.getAdmissionId());
        stayAdmission.addConsultingPhysician(staffId, "Consultant", "Cardiology");
        stayAdmission.setHospital(encounter.getHospital());
        when(admissionRepository.findById(stay.getAdmissionId())).thenReturn(Optional.of(stayAdmission));
        Staff lead = new Staff();
        lead.setId(UUID.randomUUID());
        lead.setHospital(encounter.getHospital());
        stay.setStaff(lead);
        UserRoleHospitalAssignment leadAssignment = new UserRoleHospitalAssignment();
        leadAssignment.setId(UUID.randomUUID());
        stay.setAssignment(leadAssignment);
        when(encounterRepository
            .findOpenStayEncounters(eq(patientId), eq(hospitalId), any(), any())).thenReturn(List.of(stay));

        prescriptionService.createPrescription(requestWithoutEncounter(), Locale.ENGLISH);

        // No phantom consultation: nothing is minted, the stay is reused.
        verify(encounterRepository, never()).save(any(Encounter.class));
        verify(prescriptionMapper).toEntity(any(), any(), any(), eq(stay));
        // The stay lead's assignment is not borrowed for the consultant's order.
        verify(urhaRepository).findByUserIdAndHospitalIdAndRole_CodeIgnoreCaseAndActiveTrue(
            any(), eq(hospitalId), eq("DOCTOR"));
    }

    @Test
    void d414_anAdmissionWithoutAStayEncounterOpensItInsteadOfAPhantomConsultation() {
        stubPrescriberWithoutEncounter();
        com.example.hms.model.Admission admission = new com.example.hms.model.Admission();
        admission.setId(UUID.randomUUID());
        admission.setStatus(com.example.hms.enums.AdmissionStatus.ACTIVE);
        admission.setAttendingPhysician(staff);
        when(admissionRepository.findById(admission.getId())).thenReturn(Optional.of(admission));
        Encounter opened = new Encounter();
        opened.setId(UUID.randomUUID());
        opened.setHospital(encounter.getHospital());
        opened.setPatient(patient);
        opened.setAdmissionId(admission.getId());
        when(admissionRepository.findByPatient_IdAndHospital_IdAndStatusIn(eq(patientId), eq(hospitalId), any()))
            .thenReturn(List.of(admission));
        when(stayEncounters.openStayEncounter(admission)).thenReturn(opened);

        prescriptionService.createPrescription(requestWithoutEncounter(), Locale.ENGLISH);

        verify(encounterRepository, never()).save(any(Encounter.class));
        verify(prescriptionMapper).toEntity(any(), any(), any(), eq(opened));
    }

    private Encounter strangersStay(com.example.hms.model.Admission admission) {
        Encounter stay = new Encounter();
        stay.setId(UUID.randomUUID());
        stay.setHospital(encounter.getHospital());
        stay.setPatient(patient);
        stay.setAdmissionId(admission.getId());
        stay.setStatus(com.example.hms.enums.EncounterStatus.IN_PROGRESS);
        Staff lead = new Staff();
        lead.setId(UUID.randomUUID());
        lead.setHospital(encounter.getHospital());
        stay.setStaff(lead);
        admission.setAttendingPhysician(lead);
        admission.addConsultingPhysician(UUID.randomUUID(), "Someone else", "Surgery");
        admission.setHospital(encounter.getHospital());
        return stay;
    }

    /** QA D703: the colleague belongs to another hospital (tenant scoping kept). */
    private void moveAdmissionToAnotherHospital(com.example.hms.model.Admission admission) {
        com.example.hms.model.Hospital other = new com.example.hms.model.Hospital();
        other.setId(UUID.randomUUID());
        admission.setHospital(other);
    }

    @Test
    void d703_aColleagueOfTheSameHospitalMayPrescribeOnAnotherDoctorsStayViaTheImplicitPath() {
        stubPrescriberWithoutEncounter();
        com.example.hms.model.Admission admission = new com.example.hms.model.Admission();
        admission.setId(UUID.randomUUID());
        Encounter stay = strangersStay(admission);
        when(admissionRepository.findById(admission.getId())).thenReturn(Optional.of(admission));
        when(encounterRepository
            .findOpenStayEncounters(eq(patientId), eq(hospitalId), any(), any())).thenReturn(List.of(stay));
        PrescriptionRequestDTO request = requestWithoutEncounter();

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        verify(prescriptionMapper).toEntity(any(), any(), any(), eq(stay));
    }

    @Test
    void d703_aDoctorOfAnotherHospitalIsStillRefusedOnTheStayViaTheImplicitPath() {
        stubPrescriberWithoutEncounter();
        com.example.hms.model.Admission admission = new com.example.hms.model.Admission();
        admission.setId(UUID.randomUUID());
        Encounter stay = strangersStay(admission);
        moveAdmissionToAnotherHospital(admission);
        when(admissionRepository.findById(admission.getId())).thenReturn(Optional.of(admission));
        when(encounterRepository
            .findOpenStayEncounters(eq(patientId), eq(hospitalId), any(), any())).thenReturn(List.of(stay));
        PrescriptionRequestDTO request = requestWithoutEncounter();

        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        verify(prescriptionRepository, never()).save(any());
    }

    @Test
    void d703_aColleagueOfTheSameHospitalMayPrescribeOnAnotherDoctorsStayViaAnExplicitEncounterId() {
        stubPrescriberWithoutEncounter();
        com.example.hms.model.Admission admission = new com.example.hms.model.Admission();
        admission.setId(UUID.randomUUID());
        Encounter stay = strangersStay(admission);
        when(admissionRepository.findById(admission.getId())).thenReturn(Optional.of(admission));
        when(encounterRepository.findById(stay.getId())).thenReturn(Optional.of(stay));
        PrescriptionRequestDTO request = requestWithoutEncounter();
        request.setEncounterId(stay.getId());

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        verify(prescriptionMapper).toEntity(any(), any(), any(), eq(stay));
    }

    @Test
    void d703_aDoctorOfAnotherHospitalIsStillRefusedOnTheStayViaAnExplicitEncounterId() {
        stubPrescriberWithoutEncounter();
        com.example.hms.model.Admission admission = new com.example.hms.model.Admission();
        admission.setId(UUID.randomUUID());
        Encounter stay = strangersStay(admission);
        moveAdmissionToAnotherHospital(admission);
        when(admissionRepository.findById(admission.getId())).thenReturn(Optional.of(admission));
        when(encounterRepository.findById(stay.getId())).thenReturn(Optional.of(stay));
        PrescriptionRequestDTO request = requestWithoutEncounter();
        request.setEncounterId(stay.getId());

        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        verify(prescriptionRepository, never()).save(any());
    }

    @Test
    void d703_aColleagueOfTheSameHospitalOpensTheStayAndPrescribes() {
        stubPrescriberWithoutEncounter();
        com.example.hms.model.Admission admission = new com.example.hms.model.Admission();
        admission.setId(UUID.randomUUID());
        admission.setStatus(com.example.hms.enums.AdmissionStatus.ACTIVE);
        strangersStay(admission);
        when(admissionRepository.findByPatient_IdAndHospital_IdAndStatusIn(eq(patientId), eq(hospitalId), any()))
            .thenReturn(List.of(admission));
        PrescriptionRequestDTO request = requestWithoutEncounter();

        Encounter opened = new Encounter();
        opened.setId(UUID.randomUUID());
        opened.setHospital(encounter.getHospital());
        opened.setPatient(patient);
        opened.setAdmissionId(admission.getId());
        when(stayEncounters.openStayEncounter(admission)).thenReturn(opened);
        lenient().when(admissionRepository.findById(admission.getId())).thenReturn(Optional.of(admission));

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        verify(prescriptionMapper).toEntity(any(), any(), any(), eq(opened));
    }

    @Test
    void d703_aDoctorOfAnotherHospitalDoesNotOpenTheStay() {
        stubPrescriberWithoutEncounter();
        com.example.hms.model.Admission admission = new com.example.hms.model.Admission();
        admission.setId(UUID.randomUUID());
        admission.setStatus(com.example.hms.enums.AdmissionStatus.ACTIVE);
        strangersStay(admission);
        moveAdmissionToAnotherHospital(admission);
        when(admissionRepository.findByPatient_IdAndHospital_IdAndStatusIn(eq(patientId), eq(hospitalId), any()))
            .thenReturn(List.of(admission));
        PrescriptionRequestDTO request = requestWithoutEncounter();

        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        verify(stayEncounters, never()).openStayEncounter(any());
        verify(prescriptionRepository, never()).save(any());
    }

    @Test
    void d414_anOutpatientWithNoVisitStillGetsTheBookkeepingAnchor() {
        // Path re-verified: D41's anchor for a true outpatient stays as it was.
        stubPrescriberWithoutEncounter();
        when(admissionRepository.findByPatient_IdAndHospital_IdAndStatusIn(any(), any(), any())).thenReturn(List.of());
        when(urhaRepository.findByUserIdAndHospitalIdAndRole_CodeIgnoreCaseAndActiveTrue(
            any(), eq(hospitalId), eq("DOCTOR"))).thenReturn(Optional.of(assignment));
        when(encounterRepository.save(any())).thenReturn(encounter);

        prescriptionService.createPrescription(requestWithoutEncounter(), Locale.ENGLISH);

        verify(encounterRepository).save(any(Encounter.class));
    }

    /** QA D739 (r10 re-test s1.js): the prescriber's latest encounter is the stay they led, now discharged. */
    private Encounter dischargedStayLedByThePrescriber() {
        Encounter stay = new Encounter();
        stay.setId(UUID.randomUUID());
        stay.setHospital(encounter.getHospital());
        stay.setPatient(patient);
        stay.setStaff(staff);
        stay.setAdmissionId(UUID.randomUUID());
        stay.setEncounterType(com.example.hms.enums.EncounterType.INPATIENT);
        stay.setStatus(com.example.hms.enums.EncounterStatus.COMPLETED);
        return stay;
    }

    @Test
    void d739_anOutpatientOrderIsNotFiledOnTheDischargedStayThePrescriberLed() {
        stubPrescriberWithoutEncounter();
        when(admissionRepository.findByPatient_IdAndHospital_IdAndStatusIn(any(), any(), any())).thenReturn(List.of());
        Encounter discharged = dischargedStayLedByThePrescriber();
        when(encounterRepository.findFirstByPatient_IdAndStaff_IdAndHospital_IdOrderByEncounterDateDesc(
            patientId, staffId, hospitalId)).thenReturn(Optional.of(discharged));
        when(encounterRepository.save(any())).thenReturn(encounter);

        prescriptionService.createPrescription(requestWithoutEncounter(), Locale.ENGLISH);

        verify(prescriptionMapper, never()).toEntity(any(), any(), any(), eq(discharged));
        verify(encounterRepository).save(org.mockito.ArgumentMatchers.<Encounter>argThat(e ->
            e.getAdmissionId() == null && e.getEncounterType() == com.example.hms.enums.EncounterType.CONSULTATION));
    }

    @Test
    void d739_retest2_anOrderIsNotFiledOnTheCompletedConsultationThePrescriberLed() {
        // r2_3.js: no open encounter; the prescriber's latest one is a finished consultation.
        stubPrescriberWithoutEncounter();
        when(admissionRepository.findByPatient_IdAndHospital_IdAndStatusIn(any(), any(), any())).thenReturn(List.of());
        Encounter finished = dischargedStayLedByThePrescriber();
        finished.setAdmissionId(null);
        finished.setEncounterType(com.example.hms.enums.EncounterType.CONSULTATION);
        when(encounterRepository.findFirstByPatient_IdAndStaff_IdAndHospital_IdOrderByEncounterDateDesc(
            patientId, staffId, hospitalId)).thenReturn(Optional.of(finished));
        when(encounterRepository.save(any())).thenReturn(encounter);

        prescriptionService.createPrescription(requestWithoutEncounter(), Locale.ENGLISH);

        verify(prescriptionMapper, never()).toEntity(any(), any(), any(), eq(finished));
        verify(encounterRepository).save(org.mockito.ArgumentMatchers.<Encounter>argThat(e ->
            Encounter.PRESCRIPTION_ANCHOR_NOTE.equals(e.getNotes())));
    }

    @Test
    void d739_selfReview_theNewAnchorIsAnOutpatientConsultationCompletedByDesign() {
        stubPrescriberWithoutEncounter();
        when(admissionRepository.findByPatient_IdAndHospital_IdAndStatusIn(any(), any(), any())).thenReturn(List.of());
        Encounter finished = dischargedStayLedByThePrescriber();
        finished.setAdmissionId(null);
        finished.setEncounterType(com.example.hms.enums.EncounterType.CONSULTATION);
        when(encounterRepository.findFirstByPatient_IdAndStaff_IdAndHospital_IdOrderByEncounterDateDesc(
            patientId, staffId, hospitalId)).thenReturn(Optional.of(finished));
        when(encounterRepository.save(any())).thenReturn(encounter);

        prescriptionService.createPrescription(requestWithoutEncounter(), Locale.ENGLISH);

        verify(encounterRepository).save(org.mockito.ArgumentMatchers.<Encounter>argThat(e ->
            e.getAdmissionId() == null
                && e.getEncounterType() == com.example.hms.enums.EncounterType.CONSULTATION
                && e.getStatus() == com.example.hms.enums.EncounterStatus.COMPLETED
                && Encounter.PRESCRIPTION_ANCHOR_NOTE.equals(e.getNotes())));
    }

    @Test
    void d739_selfReview_aSecondOrderNeverReusesAnEarlierCompletedAnchor() {
        stubPrescriberWithoutEncounter();
        when(admissionRepository.findByPatient_IdAndHospital_IdAndStatusIn(any(), any(), any())).thenReturn(List.of());
        // The prescriber's latest encounter is an earlier auto-generated anchor
        // (completed by design): the replayed order must not land on it.
        Encounter anchor = dischargedStayLedByThePrescriber();
        anchor.setAdmissionId(null);
        anchor.setEncounterType(com.example.hms.enums.EncounterType.CONSULTATION);
        anchor.setNotes(Encounter.PRESCRIPTION_ANCHOR_NOTE);
        when(encounterRepository.findFirstByPatient_IdAndStaff_IdAndHospital_IdOrderByEncounterDateDesc(
            patientId, staffId, hospitalId)).thenReturn(Optional.of(anchor));
        when(encounterRepository.save(any())).thenReturn(encounter);

        prescriptionService.createPrescription(requestWithoutEncounter(), Locale.ENGLISH);

        verify(prescriptionMapper, never()).toEntity(any(), any(), any(), eq(anchor));
        verify(encounterRepository).save(org.mockito.ArgumentMatchers.<Encounter>argThat(e ->
            e != anchor && Encounter.PRESCRIPTION_ANCHOR_NOTE.equals(e.getNotes())));
    }

    @Test
    void d739_retest2_aCancelledConsultationIsNotReusedEither() {
        stubPrescriberWithoutEncounter();
        when(admissionRepository.findByPatient_IdAndHospital_IdAndStatusIn(any(), any(), any())).thenReturn(List.of());
        Encounter cancelled = dischargedStayLedByThePrescriber();
        cancelled.setAdmissionId(null);
        cancelled.setEncounterType(com.example.hms.enums.EncounterType.OUTPATIENT);
        cancelled.setStatus(com.example.hms.enums.EncounterStatus.CANCELLED);
        when(encounterRepository.findFirstByPatient_IdAndStaff_IdAndHospital_IdOrderByEncounterDateDesc(
            patientId, staffId, hospitalId)).thenReturn(Optional.of(cancelled));
        when(encounterRepository.save(any())).thenReturn(encounter);

        prescriptionService.createPrescription(requestWithoutEncounter(), Locale.ENGLISH);

        verify(prescriptionMapper, never()).toEntity(any(), any(), any(), eq(cancelled));
    }

    @Test
    void d739_aLegacyInpatientEncounterWithoutAnAdmissionLinkIsNotReusedEither() {
        stubPrescriberWithoutEncounter();
        when(admissionRepository.findByPatient_IdAndHospital_IdAndStatusIn(any(), any(), any())).thenReturn(List.of());
        Encounter legacy = dischargedStayLedByThePrescriber();
        legacy.setAdmissionId(null);
        when(encounterRepository.findFirstByPatient_IdAndStaff_IdAndHospital_IdOrderByEncounterDateDesc(
            patientId, staffId, hospitalId)).thenReturn(Optional.of(legacy));
        when(encounterRepository.save(any())).thenReturn(encounter);

        prescriptionService.createPrescription(requestWithoutEncounter(), Locale.ENGLISH);

        verify(prescriptionMapper, never()).toEntity(any(), any(), any(), eq(legacy));
    }

    @Test
    void d739_aClosedLegacyInpatientEncounterNamedExplicitlyIsRefusedAsAClosedStay() {
        stubPrescriberWithoutEncounter();
        Encounter legacy = dischargedStayLedByThePrescriber();
        legacy.setAdmissionId(null);
        when(encounterRepository.findById(legacy.getId())).thenReturn(Optional.of(legacy));
        PrescriptionRequestDTO request = requestWithoutEncounter();
        request.setEncounterId(legacy.getId());

        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class)
            .matches(e -> ((BusinessException) e).getMessageKey().equals("prescription.encounter.stayClosed"));
    }

    @Test
    void d432_theAllergyAlertCitesTheMostSevereMatchingEntry() {
        PrescriptionRequestDTO request = buildRequest();
        UserRoleHospitalAssignment encounterAssignment = new UserRoleHospitalAssignment();
        encounterAssignment.setId(UUID.randomUUID());
        encounterAssignment.setHospital(encounter.getHospital());
        encounter.setAssignment(encounterAssignment);
        UUID currentUser = staff.getUser().getId();

        PatientAllergy moderate = new PatientAllergy();
        moderate.setActive(true);
        moderate.setAllergenDisplay("Ibuprofen");
        moderate.setSeverity(com.example.hms.enums.AllergySeverity.MODERATE);
        PatientAllergy severe = new PatientAllergy();
        severe.setActive(true);
        severe.setAllergenDisplay("Ibuprofen");
        severe.setSeverity(com.example.hms.enums.AllergySeverity.SEVERE);

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);
        // The moderate entry comes first, as on dev.
        when(patientAllergyRepository.findByPatient_Id(patientId)).thenReturn(List.of(moderate, severe));

        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .hasMessageContaining("severity severe")
            .satisfies(ex -> assertThat(ex.getMessage()).doesNotContain("moderate"));
    }

    @Test
    void d525_aPrescriptionOnADischargedStayIsRefused() {
        // QA D525 (D431): POST /prescriptions naming the stay's encounter
        // after the discharge closed it was accepted.
        PrescriptionRequestDTO request = buildRequest();
        encounter.setAdmissionId(UUID.randomUUID());
        encounter.setStatus(com.example.hms.enums.EncounterStatus.COMPLETED);
        UUID currentUser = staff.getUser().getId();
        lenient().when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        lenient().when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        lenient().when(authService.getCurrentUserId()).thenReturn(currentUser);

        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class)
            .matches(e -> ((BusinessException) e).getMessageKey().equals("prescription.encounter.stayClosed"));
        verify(prescriptionRepository, never()).save(any());
    }

    @Test
    void d739_aCompletedConsultationNamedExplicitlyIsRefused() {
        // QA D739 (r10 re-test 3, r3_1.js): POST /prescriptions with the
        // encounterId of a COMPLETED consultation got 201 and attached to it.
        assertExplicitClosedEncounterRefused(com.example.hms.enums.EncounterType.CONSULTATION,
            com.example.hms.enums.EncounterStatus.COMPLETED);
    }

    @Test
    void d739_aCompletedEmergencyEncounterNamedExplicitlyIsRefused() {
        // QA D739 (r10 re-test 3, r3_2.js): the same with a completed ED visit.
        assertExplicitClosedEncounterRefused(com.example.hms.enums.EncounterType.EMERGENCY,
            com.example.hms.enums.EncounterStatus.COMPLETED);
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(com.example.hms.enums.EncounterType.class)
    void d739_everyEncounterTypeClosedIsRefusedWhenNamed(com.example.hms.enums.EncounterType type) {
        assertExplicitClosedEncounterRefused(type, com.example.hms.enums.EncounterStatus.CANCELLED);
    }

    private void assertExplicitClosedEncounterRefused(com.example.hms.enums.EncounterType type,
                                                      com.example.hms.enums.EncounterStatus status) {
        PrescriptionRequestDTO request = buildRequest();
        encounter.setAdmissionId(null);
        encounter.setEncounterType(type);
        encounter.setStatus(status);
        lenient().when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        lenient().when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        lenient().when(authService.getCurrentUserId()).thenReturn(staff.getUser().getId());

        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class)
            .matches(e -> ((BusinessException) e).getMessageKey().equals("prescription.encounter.closed")
                || ((BusinessException) e).getMessageKey().equals("prescription.encounter.stayClosed"));
        verify(prescriptionRepository, never()).save(any());
    }

    // ═══════════════ QA D660: a signed prescription only accepts its withdrawal ═══════════════

    private Prescription signedRow(UUID id) {
        Prescription rx = new Prescription();
        rx.setId(id);
        rx.setHospital(encounter.getHospital());
        rx.setPatient(patient);
        rx.setStaff(staff);
        rx.setEncounter(encounter);
        rx.setMedicationName(TEST_MEDICATION);
        rx.setDosage(TEST_DOSAGE);
        rx.setFrequency(TEST_FREQUENCY);
        rx.setDuration("5d");
        rx.setNotes("Take with food");
        rx.setRoute("PO");
        rx.setStatus(com.example.hms.enums.PrescriptionStatus.SIGNED);
        return rx;
    }

    /** The QA call: the portal's PUT with the whole form echoed and a new dose. */
    @Test
    void qaD660_signedPrescriptionRefusesADoseChange() {
        UUID id = UUID.randomUUID();
        Prescription rx = signedRow(id);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(prescriptionRepository.findByIdAndHospitalIdForUpdate(id, hospitalId)).thenReturn(Optional.of(rx));
        PrescriptionRequestDTO request = buildRequest();
        request.setDosage("1000mg");
        request.setStatus(com.example.hms.enums.PrescriptionStatus.CANCELLED);
        request.setWithdrawalReason("Wrong dose");

        assertThatThrownBy(() -> prescriptionService.updatePrescription(id, request, Locale.FRENCH))
            .isInstanceOf(BusinessException.class)
            .extracting("messageKey").isEqualTo("prescription.signed.onlyWithdrawal");
        assertThat(rx.getDosage()).isEqualTo(TEST_DOSAGE);
        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.SIGNED);
        verify(prescriptionRepository, never()).save(any());
    }

    @Test
    void qaD660_signedPrescriptionRefusesAnUnchangedFormWithoutAWithdrawal() {
        UUID id = UUID.randomUUID();
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(prescriptionRepository.findByIdAndHospitalIdForUpdate(id, hospitalId)).thenReturn(Optional.of(signedRow(id)));
        PrescriptionRequestDTO request = buildRequest();
        request.setStatus(com.example.hms.enums.PrescriptionStatus.DRAFT);

        assertThatThrownBy(() -> prescriptionService.updatePrescription(id, request, Locale.FRENCH))
            .isInstanceOf(BusinessException.class)
            .extracting("messageKey").isEqualTo("prescription.signed.onlyWithdrawal");
        verify(prescriptionRepository, never()).save(any());
    }

    @Test
    void qaD660_signedPrescriptionWithdrawalNeedsAReason() {
        UUID id = UUID.randomUUID();
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(prescriptionRepository.findByIdAndHospitalIdForUpdate(id, hospitalId)).thenReturn(Optional.of(signedRow(id)));
        PrescriptionRequestDTO request = buildRequest();
        request.setStatus(com.example.hms.enums.PrescriptionStatus.DISCONTINUED);
        request.setWithdrawalReason("   ");

        assertThatThrownBy(() -> prescriptionService.updatePrescription(id, request, Locale.FRENCH))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .satisfies(e -> assertThat(((com.example.hms.exception.FieldBusinessException) e).getField())
                .as("QA D1368: the request's own key").isEqualTo("withdrawalReason"))
            .extracting("messageKey").isEqualTo("prescription.signed.withdrawalReason.required");
        verify(prescriptionRepository, never()).save(any());
    }

    @Test
    void qaD660_signedPrescriptionIsCancelledWithItsReasonAndNothingElseChanges() {
        UUID id = UUID.randomUUID();
        Prescription rx = signedRow(id);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(prescriptionRepository.findByIdAndHospitalIdForUpdate(id, hospitalId)).thenReturn(Optional.of(rx));
        when(authService.getCurrentUserId()).thenReturn(staff.getUser().getId());
        when(prescriptionRepository.save(rx)).thenReturn(rx);
        when(prescriptionMapper.toResponseDTO(rx)).thenReturn(PrescriptionResponseDTO.builder().id(id).build());
        PrescriptionRequestDTO request = buildRequest();
        request.setRoute("po");
        request.setStatus(com.example.hms.enums.PrescriptionStatus.CANCELLED);
        request.setWithdrawalReason("  Patient allergic  ");

        prescriptionService.updatePrescription(id, request, Locale.FRENCH);

        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.CANCELLED);
        assertThat(rx.getWithdrawalReason()).isEqualTo("Patient allergic");
        assertThat(rx.getDosage()).isEqualTo(TEST_DOSAGE);
        verify(prescriptionMapper, never()).updateEntity(any(), any(), any(), any(), any());
        verify(withdrawnOrders).withdrawPartnerOffers(rx);
        verify(preparedFills).voidPreparedFill(rx, com.example.hms.enums.ReadyCancelReason.PRESCRIPTION_WITHDRAWN);
        verify(queueClaimService).releaseOnExit(rx, com.example.hms.enums.QueueClaimReleaseReason.WITHDRAWN,
            staff.getUser().getId(), com.example.hms.enums.QueueClaimExitActor.OTHER);
    }

    @Test
    void qaD660_signedPrescriptionWithdrawalStillNeedsAPrescriber() {
        UUID id = UUID.randomUUID();
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(prescriptionRepository.findByIdAndHospitalIdForUpdate(id, hospitalId)).thenReturn(Optional.of(signedRow(id)));
        when(authService.getCurrentUserId()).thenReturn(UUID.randomUUID());
        PrescriptionRequestDTO request = PrescriptionRequestDTO.builder()
            .status(com.example.hms.enums.PrescriptionStatus.DISCONTINUED)
            .withdrawalReason("Course complete")
            .build();

        assertThatThrownBy(() -> prescriptionService.updatePrescription(id, request, Locale.FRENCH))
            .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
        verify(prescriptionRepository, never()).save(any());
    }

    // ═══════════════ QA D660 re-test 2: a withdrawn prescription is read-only ═══════════════

    /**
     * The QA call (r2 rx660b.js): PUT /prescriptions/{id} on a signed order
     * already DISCONTINUED, {status: DISCONTINUED, medicationName: 'morphine QA',
     * dosage: '999 mg'}. It used to reach updateEntity and keep the signature.
     */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "DISCONTINUED,DISCONTINUED", "DISCONTINUED,CANCELLED", "CANCELLED,CANCELLED", "CANCELLED,DISCONTINUED"})
    void qaD660_withdrawnSignedPrescriptionIsReadOnly(com.example.hms.enums.PrescriptionStatus withdrawn,
                                                      com.example.hms.enums.PrescriptionStatus requested) {
        UUID id = UUID.randomUUID();
        Prescription rx = signedRow(id);
        rx.setStatus(withdrawn);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(prescriptionRepository.findByIdAndHospitalIdForUpdate(id, hospitalId)).thenReturn(Optional.of(rx));
        PrescriptionRequestDTO request = buildRequest();
        request.setStatus(requested);
        request.setMedicationName("morphine QA");
        request.setDosage("999 mg");

        assertThatThrownBy(() -> prescriptionService.updatePrescription(id, request, Locale.FRENCH))
            .isInstanceOf(BusinessException.class)
            .extracting("messageKey").isEqualTo("prescription.withdrawn.readOnly");
        assertThat(rx.getMedicationName()).isEqualTo(TEST_MEDICATION);
        assertThat(rx.getDosage()).isEqualTo(TEST_DOSAGE);
        assertThat(rx.getStatus()).isEqualTo(withdrawn);
        verify(prescriptionRepository, never()).save(any());
        verifyNoInteractions(prescriptionMapper, withdrawnOrders, preparedFills);
    }

    // ═══════════════ QA D670: who may withdraw a signed prescription ═══════════════

    /** The QA call (r2 uirx3.js): NURSE_A discontinues DOCTOR_A's signed order. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"NURSE", "MIDWIFE"})
    void qaD670_aNurseOrMidwifeCannotWithdrawAnotherPrescribersSignedOrder(String role) {
        UUID id = UUID.randomUUID();
        Prescription rx = signedRow(id);
        UUID callerId = UUID.randomUUID();
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(prescriptionRepository.findByIdAndHospitalIdForUpdate(id, hospitalId)).thenReturn(Optional.of(rx));
        when(authService.getCurrentUserId()).thenReturn(callerId);
        PrescriptionRequestDTO request = buildRequest();
        request.setStatus(com.example.hms.enums.PrescriptionStatus.DISCONTINUED);
        request.setWithdrawalReason("QA " + role);

        assertThatThrownBy(() -> prescriptionService.updatePrescription(id, request, Locale.FRENCH))
            .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.SIGNED);
        verify(prescriptionRepository, never()).save(any());
    }

    @Test
    void qaD670_anotherDoctorOfTheHospitalMayWithdrawASignedOrder() {
        UUID id = UUID.randomUUID();
        Prescription rx = signedRow(id);
        UUID callerId = UUID.randomUUID();
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(prescriptionRepository.findByIdAndHospitalIdForUpdate(id, hospitalId)).thenReturn(Optional.of(rx));
        when(authService.getCurrentUserId()).thenReturn(callerId);
        when(roleValidator.isDoctor(callerId, hospitalId)).thenReturn(true);
        when(prescriptionRepository.save(rx)).thenReturn(rx);
        when(prescriptionMapper.toResponseDTO(rx)).thenReturn(PrescriptionResponseDTO.builder().id(id).build());
        PrescriptionRequestDTO request = buildRequest();
        request.setStatus(com.example.hms.enums.PrescriptionStatus.DISCONTINUED);
        request.setWithdrawalReason("Course complete");

        prescriptionService.updatePrescription(id, request, Locale.FRENCH);

        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.DISCONTINUED);
    }


    // ═══════════════ QA D1161 (round 21): signed orders, every withdrawal path ═══════════════

    /** A colleague's withdrawal of a signed order is allowed with its reason, and audited as a colleague's. */
    @Test
    void qaD1161_aColleaguesWithdrawalOfASignedOrderIsAuditedAsSuch() {
        UUID id = UUID.randomUUID();
        Prescription rx = signedRow(id);
        UUID callerId = UUID.randomUUID();
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(prescriptionRepository.findByIdAndHospitalIdForUpdate(id, hospitalId)).thenReturn(Optional.of(rx));
        when(authService.getCurrentUserId()).thenReturn(callerId);
        when(roleValidator.isDoctor(callerId, hospitalId)).thenReturn(true);
        when(prescriptionRepository.save(rx)).thenReturn(rx);
        when(prescriptionMapper.toResponseDTO(rx)).thenReturn(PrescriptionResponseDTO.builder().id(id).build());
        PrescriptionRequestDTO request = buildRequest();
        request.setStatus(com.example.hms.enums.PrescriptionStatus.DISCONTINUED);
        request.setWithdrawalReason("Respiratory depression, stopped by the covering doctor");

        prescriptionService.updatePrescription(id, request, Locale.FRENCH);

        org.mockito.ArgumentCaptor<com.example.hms.payload.dto.AuditEventRequestDTO> audit =
            org.mockito.ArgumentCaptor.forClass(com.example.hms.payload.dto.AuditEventRequestDTO.class);
        verify(auditEventLogService).logEvent(audit.capture());
        assertThat(audit.getValue().getEventType()).isEqualTo(com.example.hms.enums.AuditEventType.PRESCRIPTION_DISCONTINUED);
        assertThat(audit.getValue().getUserId()).isEqualTo(callerId);
        assertThat(String.valueOf(audit.getValue().getDetails())).contains("\"byPrescriber\":false").contains("\"from\":\"SIGNED\"")
            .doesNotContain("Respiratory");
        assertThat(audit.getValue().getEventDescription()).contains("another prescriber");
    }

    /** The prescriber's own withdrawal is audited too, as the prescriber's. */
    @Test
    void qaD1161_thePrescribersWithdrawalIsAuditedAsThePrescribers() {
        UUID id = UUID.randomUUID();
        Prescription rx = signedRow(id);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(prescriptionRepository.findByIdAndHospitalIdForUpdate(id, hospitalId)).thenReturn(Optional.of(rx));
        when(authService.getCurrentUserId()).thenReturn(staff.getUser().getId());
        when(prescriptionRepository.save(rx)).thenReturn(rx);
        when(prescriptionMapper.toResponseDTO(rx)).thenReturn(PrescriptionResponseDTO.builder().id(id).build());
        PrescriptionRequestDTO request = buildRequest();
        request.setStatus(com.example.hms.enums.PrescriptionStatus.CANCELLED);
        request.setWithdrawalReason("Wrong patient");

        prescriptionService.updatePrescription(id, request, Locale.FRENCH);

        org.mockito.ArgumentCaptor<com.example.hms.payload.dto.AuditEventRequestDTO> audit =
            org.mockito.ArgumentCaptor.forClass(com.example.hms.payload.dto.AuditEventRequestDTO.class);
        verify(auditEventLogService).logEvent(audit.capture());
        assertThat(String.valueOf(audit.getValue().getDetails())).contains("\"byPrescriber\":true");
    }

    /**
     * Withdrawing an order a signature led to is held to the signed rule: a
     * colleague prescriber of the hospital may, with a reason, audited; a
     * withdrawal with no reason is refused for every such status.
     */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = com.example.hms.enums.PrescriptionStatus.class,
        names = {"TRANSMITTED", "TRANSMISSION_FAILED", "PARTIALLY_FILLED", "PENDING_STOCK", "SENT_TO_PARTNER",
            "PARTNER_ACCEPTED", "PARTNER_REJECTED", "PRINTED_FOR_PATIENT", "DISPENSED", "PARTNER_DISPENSED",
            "PENDING_CLARIFICATION"})
    void qaD1161_aSignedOrderInAnyLaterStatusIsWithdrawnUnderTheSignedRule(
            com.example.hms.enums.PrescriptionStatus status) {
        UUID id = UUID.randomUUID();
        Prescription rx = signedRow(id);
        rx.setStatus(status);
        UUID callerId = UUID.randomUUID();
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(prescriptionRepository.findByIdAndHospitalIdForUpdate(id, hospitalId)).thenReturn(Optional.of(rx));
        PrescriptionRequestDTO blank = buildRequest();
        blank.setStatus(com.example.hms.enums.PrescriptionStatus.DISCONTINUED);
        blank.setWithdrawalReason(" ");

        assertThatThrownBy(() -> prescriptionService.updatePrescription(id, blank, Locale.FRENCH))
            .isInstanceOf(BusinessException.class)
            .extracting("messageKey").isEqualTo("prescription.signed.withdrawalReason.required");
        assertThat(rx.getStatus()).isEqualTo(status);

        when(authService.getCurrentUserId()).thenReturn(callerId);
        lenient().when(roleValidator.getCurrentUserId()).thenReturn(callerId);
        when(roleValidator.isDoctor(callerId, hospitalId)).thenReturn(true);
        when(prescriptionRepository.save(rx)).thenReturn(rx);
        when(prescriptionMapper.toResponseDTO(rx)).thenReturn(PrescriptionResponseDTO.builder().id(id).build());
        PrescriptionRequestDTO reasoned = buildRequest();
        reasoned.setStatus(com.example.hms.enums.PrescriptionStatus.DISCONTINUED);
        reasoned.setWithdrawalReason("Stopped by the covering doctor");

        prescriptionService.updatePrescription(id, reasoned, Locale.FRENCH);

        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.DISCONTINUED);
        verify(auditEventLogService).logEvent(any());
    }

    /** Every status is classified: a new one must be placed as signed or not on purpose. */
    @Test
    void qaD1161_everyStatusIsClassifiedAsSignedOrNot() {
        java.util.Set<com.example.hms.enums.PrescriptionStatus> notSigned = java.util.EnumSet.of(
            com.example.hms.enums.PrescriptionStatus.DRAFT, com.example.hms.enums.PrescriptionStatus.PENDING_SIGNATURE,
            com.example.hms.enums.PrescriptionStatus.CANCELLED, com.example.hms.enums.PrescriptionStatus.DISCONTINUED);
        for (com.example.hms.enums.PrescriptionStatus status : com.example.hms.enums.PrescriptionStatus.values()) {
            assertThat(PrescriptionServiceImpl.isSignedOrder(status)).as(status.name()).isEqualTo(!notSigned.contains(status));
        }
    }

    /** A colleague withdraws an order awaiting clarification under the signed-order rule. */
    @Test
    void qaD1161_aColleagueMayWithdrawAnOrderAwaitingClarificationWithAReason() {
        UUID id = UUID.randomUUID();
        Prescription rx = signedRow(id);
        rx.setStatus(com.example.hms.enums.PrescriptionStatus.PENDING_CLARIFICATION);
        UUID callerId = UUID.randomUUID();
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(prescriptionRepository.findByIdAndHospitalIdForUpdate(id, hospitalId)).thenReturn(Optional.of(rx));
        when(authService.getCurrentUserId()).thenReturn(callerId);
        lenient().when(roleValidator.getCurrentUserId()).thenReturn(callerId);
        when(roleValidator.isDoctor(callerId, hospitalId)).thenReturn(true);
        when(prescriptionRepository.save(rx)).thenReturn(rx);
        when(prescriptionMapper.toResponseDTO(rx)).thenReturn(PrescriptionResponseDTO.builder().id(id).build());
        PrescriptionRequestDTO request = buildRequest();
        request.setStatus(com.example.hms.enums.PrescriptionStatus.CANCELLED);
        request.setWithdrawalReason("Contraindicated");

        prescriptionService.updatePrescription(id, request, Locale.FRENCH);

        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.CANCELLED);
        assertThat(rx.getClarificationResolvedAt()).isNotNull();
    }

    // ── QA round 16 (D922/D935, D934, D970) ─────────────────────────────

    private com.example.hms.model.medication.MedicationCatalogItem catalogItem(String name, boolean controlled) {
        com.example.hms.model.medication.MedicationCatalogItem item =
            new com.example.hms.model.medication.MedicationCatalogItem();
        item.setId(UUID.randomUUID());
        item.setNameFr(name);
        item.setGenericName(name.toLowerCase(Locale.ROOT));
        item.setControlled(controlled);
        return item;
    }

    private void stubCreateContext(PrescriptionRequestDTO request, Prescription mappedEntity) {
        UserRoleHospitalAssignment encounterAssignment = new UserRoleHospitalAssignment();
        encounterAssignment.setId(UUID.randomUUID());
        encounterAssignment.setHospital(encounter.getHospital());
        encounter.setAssignment(encounterAssignment);
        UUID currentUser = staff.getUser().getId();
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);
        lenient().when(prescriptionMapper.toEntity(request, patient, staff, encounter)).thenReturn(mappedEntity);
        lenient().when(prescriptionRepository.save(mappedEntity)).thenReturn(mappedEntity);
        lenient().when(prescriptionMapper.toResponseDTO(mappedEntity)).thenReturn(PrescriptionResponseDTO.builder().build());
    }

    /**
     * QA D922 replay (u18.js / d20.js): the form posts "Morphine" with no
     * catalogue id and no code. The hospital's one Morphine item is written on
     * the order, so its controlled flag reaches verification, the MAR and the
     * patient's refill, and the CDS rules evaluate that item (D935).
     */
    @Test
    void d922_aTypedNameIsResolvedToTheHospitalsOneCatalogItem() {
        PrescriptionRequestDTO request = buildRequest();
        // QA D922: a catalogue-controlled drug states its quantity, as the form always sends it.
        request.setQuantity(java.math.BigDecimal.TEN);
        request.setMedicationName("Morphine 10 mg");
        request.setMedicationCode(null);
        com.example.hms.model.medication.MedicationCatalogItem morphine = catalogItem("Morphine", true);
        com.example.hms.model.medication.MedicationCatalogItem other = catalogItem("Paracétamol", false);
        Prescription mappedEntity = mappedOrder();
        mappedEntity.setQuantity(java.math.BigDecimal.TEN); // the mapper copies the request's quantity
        stubCreateContext(request, mappedEntity);
        when(catalogRepo.findByHospital_IdAndActiveTrue(eq(hospitalId), any()))
            .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(other, morphine)));

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isEqualTo(morphine.getId());
        verify(cdsRuleEngine).evaluateProposedPrescription(eq(patient), eq(hospitalId),
            org.mockito.ArgumentMatchers.argThat(o -> "Morphine 10 mg".equals(o.medicationName())
                && o.catalogItem() == morphine && o.excludedPrescriptionId() == null));
    }

    @Test
    void d922_anAmbiguousNameIsRefusedWhenOneMatchIsControlled() {
        PrescriptionRequestDTO request = buildRequest();
        request.setMedicationName("Morphine");
        request.setMedicationCode(null);
        Prescription mappedEntity = mappedOrder();
        stubCreateContext(request, mappedEntity);
        when(catalogRepo.findByHospital_IdAndActiveTrue(eq(hospitalId), any()))
            .thenReturn(new org.springframework.data.domain.PageImpl<>(
                List.of(catalogItem("Morphine", true), catalogItem("Morphine", false))));

        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("controlled");
        verify(prescriptionRepository, never()).save(any());
    }

    @Test
    void d935_anAmbiguousUncontrolledNameIsEvaluatedAgainstTheStrictestCeiling() {
        PrescriptionRequestDTO request = buildRequest();
        request.setMedicationName("Paracétamol");
        request.setMedicationCode(null);
        com.example.hms.model.medication.MedicationCatalogItem tablets = catalogItem("Paracétamol", false);
        tablets.setPediatricMaxDoseMgPerKg(new java.math.BigDecimal("20"));
        com.example.hms.model.medication.MedicationCatalogItem syrup = catalogItem("Paracétamol", false);
        syrup.setPediatricMaxDoseMgPerKg(new java.math.BigDecimal("15"));
        Prescription mappedEntity = mappedOrder();
        stubCreateContext(request, mappedEntity);
        when(catalogRepo.findByHospital_IdAndActiveTrue(eq(hospitalId), any()))
            .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(tablets, syrup)));

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        // Not tied to one strength: the dispense may still pick either.
        assertThat(request.getMedicationCatalogItemId()).isNull();
        // QA R101-02 (review of #1671): the item kept for the dose limits is not the ordered product.
        verify(cdsRuleEngine).evaluateProposedPrescription(any(), any(), org.mockito.ArgumentMatchers.argThat(
            o -> o.catalogItem() == syrup && o.excludedPrescriptionId() == null && o.productAmbiguous()));
    }

    /** Review of #975: a code names this hospital's item; the order is linked to it. */
    @Test
    void d922_aMedicationCodeResolvesToTheHospitalsItem() {
        PrescriptionRequestDTO request = buildRequest();
        // QA D922: a catalogue-controlled drug states its quantity, as the form always sends it.
        request.setQuantity(java.math.BigDecimal.TEN);
        request.setMedicationCode("N02AA01");
        // QA D1223: the code's item is the drug the order names.
        request.setMedicationName("Morphine 10 mg");
        com.example.hms.model.medication.MedicationCatalogItem morphine = catalogItem("Morphine", true);
        Prescription mappedEntity = mappedOrder();
        mappedEntity.setQuantity(java.math.BigDecimal.TEN); // the mapper copies the request's quantity
        stubCreateContext(request, mappedEntity);
        when(catalogRepo.findByHospitalIdAndCode(hospitalId, "N02AA01")).thenReturn(Optional.of(morphine));

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isEqualTo(morphine.getId());
        verify(cdsRuleEngine).evaluateProposedPrescription(any(), any(), org.mockito.ArgumentMatchers.argThat(
            o -> o.catalogItem() == morphine && o.excludedPrescriptionId() == null));
    }

    /**
     * Review of #975: an edit echoing the same drug name without the catalogue
     * id (a client that never sent one) keeps the item the order was written
     * from, so the controlled flag and the paediatric ceiling survive the edit.
     */
    @Test
    void d922_anEditWithoutTheCatalogIdKeepsTheOrdersItem() {
        UUID prescriptionId = UUID.randomUUID();
        UUID linkedItemId = UUID.randomUUID();
        PrescriptionRequestDTO request = buildRequest();
        Prescription existing = new Prescription();
        existing.setId(prescriptionId);
        existing.setMedicationName(TEST_MEDICATION);
        existing.setMedicationCatalogItemId(linkedItemId);
        UserRoleHospitalAssignment staffAssignment = new UserRoleHospitalAssignment();
        staffAssignment.setId(UUID.randomUUID());
        staffAssignment.setHospital(encounter.getHospital());
        staff.setAssignment(staffAssignment);
        UUID currentUser = staff.getUser().getId();
        when(prescriptionRepository.findByIdForUpdate(prescriptionId)).thenReturn(Optional.of(existing));
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);
        when(prescriptionRepository.save(existing)).thenReturn(existing);
        when(prescriptionMapper.toResponseDTO(existing)).thenReturn(PrescriptionResponseDTO.builder().build());
        com.example.hms.model.medication.MedicationCatalogItem linked = catalogItem(TEST_MEDICATION, true);
        linked.setId(linkedItemId);
        when(catalogRepo.findByIdAndHospital_Id(linkedItemId, hospitalId)).thenReturn(Optional.of(linked));

        prescriptionService.updatePrescription(prescriptionId, request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isEqualTo(linkedItemId);
        // The kept link is the answer: no name resolution runs over the catalogue.
        verify(catalogRepo, never()).findByHospital_IdAndActiveTrue(any(), any());
        verify(cdsRuleEngine).evaluateProposedPrescription(any(), any(), org.mockito.ArgumentMatchers.argThat(
            o -> o.catalogItem() == linked && prescriptionId.equals(o.excludedPrescriptionId())));
    }

    /**
     * Review of #975: a legacy order never linked, whose name matches two
     * controlled items, stays editable: an edit keeping the name leaves it as
     * it was instead of refusing every edit as ambiguous.
     */
    @Test
    void d922_anEditOfAnUnlinkedLegacyOrderKeepingItsNameIsNotRefusedAsAmbiguous() {
        UUID prescriptionId = UUID.randomUUID();
        PrescriptionRequestDTO request = buildRequest();
        request.setMedicationName("Morphine");
        Prescription existing = new Prescription();
        existing.setId(prescriptionId);
        existing.setMedicationName("Morphine");
        UserRoleHospitalAssignment staffAssignment = new UserRoleHospitalAssignment();
        staffAssignment.setId(UUID.randomUUID());
        staffAssignment.setHospital(encounter.getHospital());
        staff.setAssignment(staffAssignment);
        UUID currentUser = staff.getUser().getId();
        when(prescriptionRepository.findByIdForUpdate(prescriptionId)).thenReturn(Optional.of(existing));
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);
        when(prescriptionRepository.save(existing)).thenReturn(existing);
        when(prescriptionMapper.toResponseDTO(existing)).thenReturn(PrescriptionResponseDTO.builder().build());
        when(catalogRepo.findByHospital_IdAndActiveTrue(eq(hospitalId), any()))
            .thenReturn(new org.springframework.data.domain.PageImpl<>(
                List.of(catalogItem("Morphine", true), catalogItem("Morphine", true))));

        prescriptionService.updatePrescription(prescriptionId, request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isNull();
        verify(prescriptionRepository).save(existing);
    }

    /**
     * Review of #975: a same-drug edit whose code resolves to nothing and whose
     * name matches several items keeps the order's link (it used to be nulled).
     */
    @Test
    void d922_aSameDrugEditWithAnUnknownCodeAndAnAmbiguousNameKeepsItsLink() {
        UUID prescriptionId = UUID.randomUUID();
        UUID linkedItemId = UUID.randomUUID();
        PrescriptionRequestDTO request = buildRequest();
        request.setMedicationName("Morphine");
        request.setMedicationCode("7052");
        Prescription existing = new Prescription();
        existing.setId(prescriptionId);
        existing.setMedicationName("Morphine");
        existing.setMedicationCatalogItemId(linkedItemId);
        UserRoleHospitalAssignment staffAssignment = new UserRoleHospitalAssignment();
        staffAssignment.setId(UUID.randomUUID());
        staffAssignment.setHospital(encounter.getHospital());
        staff.setAssignment(staffAssignment);
        UUID currentUser = staff.getUser().getId();
        when(prescriptionRepository.findByIdForUpdate(prescriptionId)).thenReturn(Optional.of(existing));
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);
        when(prescriptionRepository.save(existing)).thenReturn(existing);
        when(prescriptionMapper.toResponseDTO(existing)).thenReturn(PrescriptionResponseDTO.builder().build());
        when(catalogRepo.findByHospitalIdAndCode(hospitalId, "7052")).thenReturn(Optional.empty());
        when(catalogRepo.findByHospital_IdAndActiveTrue(eq(hospitalId), any()))
            .thenReturn(new org.springframework.data.domain.PageImpl<>(
                List.of(catalogItem("Morphine", true), catalogItem("Morphine", true))));

        prescriptionService.updatePrescription(prescriptionId, request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isEqualTo(linkedItemId);
    }

    /** Review of #975: a code no catalogue item carries does not let the name escape the flag. */
    @Test
    void d922_anUnknownCodeFallsThroughToTheName() {
        PrescriptionRequestDTO request = buildRequest();
        // QA D922: a catalogue-controlled drug states its quantity, as the form always sends it.
        request.setQuantity(java.math.BigDecimal.TEN);
        request.setMedicationName("Morphine");
        request.setMedicationCode("7052");
        com.example.hms.model.medication.MedicationCatalogItem morphine = catalogItem("Morphine", true);
        Prescription mappedEntity = mappedOrder();
        mappedEntity.setQuantity(java.math.BigDecimal.TEN); // the mapper copies the request's quantity
        stubCreateContext(request, mappedEntity);
        when(catalogRepo.findByHospitalIdAndCode(hospitalId, "7052")).thenReturn(Optional.empty());
        when(catalogRepo.findByHospital_IdAndActiveTrue(eq(hospitalId), any()))
            .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(morphine)));

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isEqualTo(morphine.getId());
    }

    @Test
    void d922_anEditNamingAnotherDrugDropsTheOldItem() {
        UUID prescriptionId = UUID.randomUUID();
        PrescriptionRequestDTO request = buildRequest();
        request.setMedicationName("Amoxicilline");
        Prescription existing = new Prescription();
        existing.setId(prescriptionId);
        existing.setMedicationName("Morphine");
        existing.setMedicationCatalogItemId(UUID.randomUUID());
        UserRoleHospitalAssignment staffAssignment = new UserRoleHospitalAssignment();
        staffAssignment.setId(UUID.randomUUID());
        staffAssignment.setHospital(encounter.getHospital());
        staff.setAssignment(staffAssignment);
        UUID currentUser = staff.getUser().getId();
        when(prescriptionRepository.findByIdForUpdate(prescriptionId)).thenReturn(Optional.of(existing));
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);
        when(prescriptionRepository.save(existing)).thenReturn(existing);
        when(prescriptionMapper.toResponseDTO(existing)).thenReturn(PrescriptionResponseDTO.builder().build());

        prescriptionService.updatePrescription(prescriptionId, request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isNull();
    }

    /** QA D970: the order being edited is not a duplicate of itself. */
    @Test
    void d970_anEditIsEvaluatedWithoutItself() {
        UUID prescriptionId = UUID.randomUUID();
        PrescriptionRequestDTO request = buildRequest();
        Prescription existing = new Prescription();
        existing.setId(prescriptionId);
        UserRoleHospitalAssignment staffAssignment = new UserRoleHospitalAssignment();
        staffAssignment.setId(UUID.randomUUID());
        staffAssignment.setHospital(encounter.getHospital());
        staff.setAssignment(staffAssignment);
        UUID currentUser = staff.getUser().getId();
        when(prescriptionRepository.findByIdForUpdate(prescriptionId)).thenReturn(Optional.of(existing));
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);
        when(prescriptionRepository.save(existing)).thenReturn(existing);
        when(prescriptionMapper.toResponseDTO(existing)).thenReturn(PrescriptionResponseDTO.builder().build());

        prescriptionService.updatePrescription(prescriptionId, request, Locale.ENGLISH);

        verify(cdsRuleEngine).evaluateProposedPrescription(any(), any(), org.mockito.ArgumentMatchers.argThat(
            o -> prescriptionId.equals(o.excludedPrescriptionId())));
    }

    /**
     * QA D934 replay (u21.js): a midwife drafts SP; a doctor of the hospital
     * signs it. The midwife stays the prescriber of record, the doctor is the signer.
     */
    @Test
    void d934_aDoctorOfTheHospitalSignsAMidwifesDraft() {
        UUID midwifeUserId = UUID.randomUUID();
        Prescription rx = signablePrescription(midwifeUserId);
        UUID rxHospitalId = rx.getHospital().getId();
        UUID doctorUserId = UUID.randomUUID();
        com.example.hms.model.Staff doctor = com.example.hms.model.Staff.builder().build();
        doctor.setId(UUID.randomUUID());
        when(prescriptionRepository.findById(rx.getId())).thenReturn(Optional.of(rx));
        when(roleValidator.requireActiveHospitalId()).thenReturn(rxHospitalId);
        when(roleValidator.getCurrentUserId()).thenReturn(doctorUserId);
        when(roleValidator.draftsForPhysicianSignature(midwifeUserId, rxHospitalId)).thenReturn(true);
        when(roleValidator.isSigningPhysician(doctorUserId, rxHospitalId)).thenReturn(true);
        when(staffRepository.findByUserIdAndHospitalId(doctorUserId, rxHospitalId)).thenReturn(Optional.of(doctor));
        when(prescriptionRepository.save(rx)).thenReturn(rx);
        when(prescriptionMapper.toResponseDTO(rx)).thenReturn(PrescriptionResponseDTO.builder().build());

        prescriptionService.signPrescription(rx.getId(), null, Locale.ENGLISH);

        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.SIGNED);
        assertThat(rx.getSignedBy()).isSameAs(doctor);
        assertThat(rx.getStaff().getUser().getId()).isEqualTo(midwifeUserId);
    }

    /**
     * Review of #975: once a doctor may sign a midwife's draft, the doctor
     * who co-signed it must not sign it too - one judgment would carry both
     * signatures to the pharmacy.
     */
    @Test
    void d934_theCoSignerOfANursesDraftCannotAlsoSignIt() {
        UUID midwifeUserId = UUID.randomUUID();
        Prescription rx = signablePrescription(midwifeUserId);
        UUID rxHospitalId = rx.getHospital().getId();
        UUID doctorUserId = UUID.randomUUID();
        com.example.hms.model.Staff doctor = com.example.hms.model.Staff.builder().build();
        doctor.setId(UUID.randomUUID());
        rx.setRequiresCosign(true);
        rx.setCosignedBy(doctor);
        rx.setCosignedAt(java.time.LocalDateTime.now());
        when(prescriptionRepository.findById(rx.getId())).thenReturn(Optional.of(rx));
        when(roleValidator.requireActiveHospitalId()).thenReturn(rxHospitalId);
        when(roleValidator.getCurrentUserId()).thenReturn(doctorUserId);
        when(roleValidator.draftsForPhysicianSignature(midwifeUserId, rxHospitalId)).thenReturn(true);
        when(roleValidator.isSigningPhysician(doctorUserId, rxHospitalId)).thenReturn(true);
        when(staffRepository.findByUserIdAndHospitalId(doctorUserId, rxHospitalId)).thenReturn(Optional.of(doctor));

        UUID rxId = rx.getId();
        assertThatThrownBy(() -> prescriptionService.signPrescription(rxId, null, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.BusinessException.class)
            .extracting("messageKey").isEqualTo("prescription.sign.ownCosign");
        assertThat(rx.getSignatureValue()).isNull();
        verify(prescriptionRepository, never()).save(any());
    }

    @Test
    void d934_aDoctorStillCannotSignAnotherDoctorsDraft() {
        UUID otherDoctorUserId = UUID.randomUUID();
        Prescription rx = signablePrescription(otherDoctorUserId);
        UUID rxHospitalId = rx.getHospital().getId();
        UUID doctorUserId = UUID.randomUUID();
        when(prescriptionRepository.findById(rx.getId())).thenReturn(Optional.of(rx));
        when(roleValidator.requireActiveHospitalId()).thenReturn(rxHospitalId);
        when(roleValidator.getCurrentUserId()).thenReturn(doctorUserId);
        // The other doctor holds a signature of her own: her draft is not a nurse's.
        when(roleValidator.draftsForPhysicianSignature(otherDoctorUserId, rxHospitalId)).thenReturn(false);
        lenient().when(roleValidator.isSigningPhysician(doctorUserId, rxHospitalId)).thenReturn(true);

        UUID rxId = rx.getId();
        assertThatThrownBy(() -> prescriptionService.signPrescription(rxId, null, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
        assertThat(rx.getSignatureValue()).isNull();
    }

    /**
     * Review of #975: the rule is "a nurse's or a midwife's draft", not "anyone
     * who is not a physician here": a prescriber outside those roles (a doctor
     * credentialed elsewhere, a dentist) keeps "only the prescriber signs".
     */
    @Test
    void d934_aDraftOfAnotherKindOfPrescriberIsNotSignedByALocalDoctor() {
        UUID otherPrescriberUserId = UUID.randomUUID();
        Prescription rx = signablePrescription(otherPrescriberUserId);
        UUID rxHospitalId = rx.getHospital().getId();
        UUID doctorUserId = UUID.randomUUID();
        when(prescriptionRepository.findById(rx.getId())).thenReturn(Optional.of(rx));
        when(roleValidator.requireActiveHospitalId()).thenReturn(rxHospitalId);
        when(roleValidator.getCurrentUserId()).thenReturn(doctorUserId);
        when(roleValidator.draftsForPhysicianSignature(otherPrescriberUserId, rxHospitalId)).thenReturn(false);
        lenient().when(roleValidator.isSigningPhysician(doctorUserId, rxHospitalId)).thenReturn(true);

        UUID rxId = rx.getId();
        assertThatThrownBy(() -> prescriptionService.signPrescription(rxId, null, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
        assertThat(rx.getSignatureValue()).isNull();
        verify(staffRepository, never()).findByUserIdAndHospitalId(any(), any());
    }

    // ═══════════════ QA D930 class (round 16 siblings): draft author ═══════════════

    @Test
    void d930_anotherDoctorCannotRewriteAColleaguesDraft() {
        UUID authorUserId = UUID.randomUUID();
        Prescription rx = signablePrescription(authorUserId);
        UUID rxHospitalId = rx.getHospital().getId();
        UUID colleagueUserId = UUID.randomUUID();
        when(roleValidator.requireActiveHospitalId()).thenReturn(rxHospitalId);
        when(prescriptionRepository.findByIdAndHospitalIdForUpdate(rx.getId(), rxHospitalId))
            .thenReturn(Optional.of(rx));
        when(roleValidator.getCurrentUserId()).thenReturn(colleagueUserId);
        when(roleValidator.draftsForPhysicianSignature(authorUserId, rxHospitalId)).thenReturn(false);

        UUID rxId = rx.getId();
        PrescriptionRequestDTO edit = new PrescriptionRequestDTO();
        edit.setMedicationName("Ciprofloxacin");
        assertThatThrownBy(() -> prescriptionService.updatePrescription(rxId, edit, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
        assertThat(rx.getMedicationName()).isEqualTo("Amoxicillin");
        verify(prescriptionRepository, never()).save(any());
    }

    // ═══════════════ Round 19 rx slice: D1096, D1097, D1102 ═══════════════

    private static com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard reviewCard() {
        return new com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard(
            "Paracétamol: child under 3 months - no automatic mg/kg check; a pharmacist or physician must review the dose",
            null, com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard.Indicator.WARNING,
            new com.example.hms.cdshooks.dto.CdsHookDtos.Source("HMS Pediatric Dose Check", null, null),
            null, null, null, "uuid", null, Boolean.TRUE);
    }

    private void stubSignable(Prescription rx, UUID callerUserId) {
        when(prescriptionRepository.findById(rx.getId())).thenReturn(java.util.Optional.of(rx));
        when(roleValidator.requireActiveHospitalId()).thenReturn(rx.getHospital().getId());
        when(roleValidator.getCurrentUserId()).thenReturn(callerUserId);
    }

    /** QA D1097: the QA call - the author sets Annulée on an unsigned morphine order; no step-up, no CDS re-run. */
    @Test
    void d1097_theAuthorCancelsAnUnsignedControlledOrderWithoutStepUp() {
        UUID authorUserId = UUID.randomUUID();
        Prescription rx = signablePrescription(authorUserId);
        rx.setStatus(com.example.hms.enums.PrescriptionStatus.PENDING_SIGNATURE);
        rx.setControlledSubstance(true);
        rx.setMedicationName("Morphine 10 mg");
        UUID rxHospitalId = rx.getHospital().getId();
        when(roleValidator.requireActiveHospitalId()).thenReturn(rxHospitalId);
        when(prescriptionRepository.findByIdAndHospitalIdForUpdate(rx.getId(), rxHospitalId)).thenReturn(Optional.of(rx));
        when(roleValidator.getCurrentUserId()).thenReturn(authorUserId);
        when(authService.getCurrentUserId()).thenReturn(authorUserId);
        when(prescriptionRepository.save(rx)).thenReturn(rx);
        when(prescriptionMapper.toResponseDTO(rx)).thenReturn(PrescriptionResponseDTO.builder().id(rx.getId()).build());
        PrescriptionRequestDTO request = PrescriptionRequestDTO.builder()
            .medicationName("Morphine 10 mg").dosage(TEST_DOSAGE).frequency(TEST_FREQUENCY)
            .controlledSubstance(true)
            .status(com.example.hms.enums.PrescriptionStatus.CANCELLED).build();

        prescriptionService.updatePrescription(rx.getId(), request, Locale.FRENCH);

        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.CANCELLED);
        assertThat(rx.getTwoFactorVerifiedAt()).isNull();
        verify(prescriberReauthentication, never()).requireForControlledSigning(any(), any(), any(), any());
        verify(cdsRuleEngine, never()).evaluateProposedPrescription(any(), any(), any());
        verify(prescriptionMapper, never()).updateEntity(any(), any(), any(), any(), any());
    }

    /** QA D1097: Discontinued from a draft too, with the optional reason kept. */
    @Test
    void d1097_theAuthorDiscontinuesAnUnsignedCosignOrderAndTheReasonIsKept() {
        UUID authorUserId = UUID.randomUUID();
        Prescription rx = signablePrescription(authorUserId);
        rx.setRequiresCosign(true);
        UUID rxHospitalId = rx.getHospital().getId();
        when(roleValidator.requireActiveHospitalId()).thenReturn(rxHospitalId);
        when(prescriptionRepository.findByIdAndHospitalIdForUpdate(rx.getId(), rxHospitalId)).thenReturn(Optional.of(rx));
        when(roleValidator.getCurrentUserId()).thenReturn(authorUserId);
        when(authService.getCurrentUserId()).thenReturn(authorUserId);
        when(prescriptionRepository.save(rx)).thenReturn(rx);
        when(prescriptionMapper.toResponseDTO(rx)).thenReturn(PrescriptionResponseDTO.builder().id(rx.getId()).build());
        PrescriptionRequestDTO request = PrescriptionRequestDTO.builder()
            .status(com.example.hms.enums.PrescriptionStatus.DISCONTINUED).withdrawalReason("  Wrong patient  ").build();

        prescriptionService.updatePrescription(rx.getId(), request, Locale.ENGLISH);

        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.DISCONTINUED);
        assertThat(rx.getWithdrawalReason()).isEqualTo("Wrong patient");
    }

    /** QA D1097: the author rule is kept - a colleague does not cancel someone else's unsigned order. */
    @Test
    void d1097_aColleagueStillCannotCancelAnUnsignedOrder() {
        UUID authorUserId = UUID.randomUUID();
        Prescription rx = signablePrescription(authorUserId);
        rx.setControlledSubstance(true);
        UUID rxHospitalId = rx.getHospital().getId();
        when(roleValidator.requireActiveHospitalId()).thenReturn(rxHospitalId);
        when(prescriptionRepository.findByIdAndHospitalIdForUpdate(rx.getId(), rxHospitalId)).thenReturn(Optional.of(rx));
        when(roleValidator.getCurrentUserId()).thenReturn(UUID.randomUUID());
        when(roleValidator.draftsForPhysicianSignature(authorUserId, rxHospitalId)).thenReturn(false);
        PrescriptionRequestDTO request = PrescriptionRequestDTO.builder()
            .status(com.example.hms.enums.PrescriptionStatus.CANCELLED).build();

        UUID rxId = rx.getId();
        assertThatThrownBy(() -> prescriptionService.updatePrescription(rxId, request, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.DRAFT);
        verify(prescriptionRepository, never()).save(any());
    }

    /** QA D1096: a review card on creation marks the order as needing a recorded review. */
    @Test
    void d1096_aReviewCardAtCreationMarksTheOrder() {
        PrescriptionRequestDTO request = buildRequest();
        UserRoleHospitalAssignment encAssignment = new UserRoleHospitalAssignment();
        encAssignment.setId(UUID.randomUUID());
        encAssignment.setHospital(encounter.getHospital());
        encounter.setAssignment(encAssignment);
        UUID currentUser = staff.getUser().getId();
        Prescription mappedEntity = mappedOrder();
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);
        when(prescriptionMapper.toEntity(request, patient, staff, encounter)).thenReturn(mappedEntity);
        when(prescriptionRepository.save(mappedEntity)).thenReturn(mappedEntity);
        when(prescriptionMapper.toResponseDTO(mappedEntity)).thenReturn(new PrescriptionResponseDTO());
        when(cdsRuleEngine.evaluateProposedPrescription(any(), any(), any(com.example.hms.cdshooks.rules.CdsRuleEngine.ProposedOrder.class)))
            .thenReturn(List.of(reviewCard()));

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        assertThat(mappedEntity.isPediatricDoseReviewRequired()).isTrue();
        assertThat(mappedEntity.getPediatricDoseReviewedAt()).isNull();
    }

    /** QA D1096: the QA call - the 7-week-old's order is not signed while no review is recorded; no code is spent. */
    @Test
    void d1096_anOrderAwaitingItsDoseReviewIsNotSigned() {
        UUID prescriberUserId = UUID.randomUUID();
        Prescription rx = signablePrescription(prescriberUserId);
        rx.setPediatricDoseReviewRequired(true);
        stubSignable(rx, prescriberUserId);

        UUID rxId = rx.getId();
        com.example.hms.payload.dto.SignPrescriptionRequestDTO signRequest =
            com.example.hms.payload.dto.SignPrescriptionRequestDTO.builder().mfaCode("123456").build();
        assertThatThrownBy(() -> prescriptionService.signPrescription(rxId, signRequest, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class)
            .extracting("messageKey").isEqualTo("prescription.pediatricReview.requiredToSign");
        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.DRAFT);
        assertThat(rx.getSignatureValue()).isNull();
        verify(prescriberReauthentication, never()).requireForControlledSigning(any(), any(), any(), any());
        verify(prescriptionRepository, never()).save(any());
    }

    /** QA D1096: a draft saved before the rule (flag unset) is held by the cards the signature re-runs. */
    @Test
    void d1096_theSignatureReRunsTheCheckAndHoldsADraftSavedBeforeTheRule() {
        UUID prescriberUserId = UUID.randomUUID();
        Prescription rx = signablePrescription(prescriberUserId);
        stubSignable(rx, prescriberUserId);
        when(cdsRuleEngine.evaluateProposedPrescription(any(), any(), any(com.example.hms.cdshooks.rules.CdsRuleEngine.ProposedOrder.class)))
            .thenReturn(List.of(reviewCard()));

        UUID rxId = rx.getId();
        assertThatThrownBy(() -> prescriptionService.signPrescription(rxId, null, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class)
            .extracting("messageKey").isEqualTo("prescription.pediatricReview.requiredToSign");
        assertThat(rx.getSignatureValue()).isNull();
    }

    /** QA D1096: once a pharmacist recorded the review, the prescriber signs. */
    @Test
    void d1096_aReviewedOrderIsSigned() {
        UUID prescriberUserId = UUID.randomUUID();
        Prescription rx = signablePrescription(prescriberUserId);
        rx.setPediatricDoseReviewRequired(true);
        com.example.hms.model.User pharmacist = new com.example.hms.model.User();
        pharmacist.setId(UUID.randomUUID());
        rx.setPediatricDoseReviewedBy(pharmacist);
        rx.setPediatricDoseReviewedAt(java.time.LocalDateTime.now());
        rx.setPediatricDoseReviewReason("Neonatal dose checked against the BNFc");
        stubSignable(rx, prescriberUserId);
        when(prescriptionRepository.save(any(Prescription.class))).thenAnswer(i -> i.getArgument(0));
        when(prescriptionMapper.toResponseDTO(any(Prescription.class))).thenReturn(new PrescriptionResponseDTO());

        prescriptionService.signPrescription(rx.getId(), null, Locale.ENGLISH);

        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.SIGNED);
    }

    /** QA D1096: the physician who reviewed the dose does not also sign it (two judgments). */
    @Test
    void d1096_theReviewerDoesNotAlsoSign() {
        UUID signerUserId = UUID.randomUUID();
        Prescription rx = signablePrescription(signerUserId);
        rx.setPediatricDoseReviewRequired(true);
        rx.setPediatricDoseReviewedBy(rx.getStaff().getUser());
        rx.setPediatricDoseReviewedAt(java.time.LocalDateTime.now());
        stubSignable(rx, signerUserId);

        UUID rxId = rx.getId();
        assertThatThrownBy(() -> prescriptionService.signPrescription(rxId, null, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class)
            .extracting("messageKey").isEqualTo("prescription.pediatricReview.reviewerCannotSign");
        assertThat(rx.getSignatureValue()).isNull();
    }

    /** QA D1096: SIGNED is not a status a PUT may assert, so the edit form is no way round the review. */
    @Test
    void d1096_aPutCannotAssertSignedOnAnOrderAwaitingItsReview() {
        UUID authorUserId = UUID.randomUUID();
        Prescription rx = signablePrescription(authorUserId);
        rx.setPediatricDoseReviewRequired(true);
        UUID rxHospitalId = rx.getHospital().getId();
        when(roleValidator.requireActiveHospitalId()).thenReturn(rxHospitalId);
        when(prescriptionRepository.findByIdAndHospitalIdForUpdate(rx.getId(), rxHospitalId)).thenReturn(Optional.of(rx));
        when(roleValidator.getCurrentUserId()).thenReturn(authorUserId);
        PrescriptionRequestDTO request = PrescriptionRequestDTO.builder()
            .status(com.example.hms.enums.PrescriptionStatus.SIGNED).build();

        UUID rxId = rx.getId();
        assertThatThrownBy(() -> prescriptionService.updatePrescription(rxId, request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class)
            .extracting("messageKey").isEqualTo("prescription.status.notAssertable");
        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.DRAFT);
    }

    private Prescription reviewableRow(UUID prescriberUserId) {
        Prescription rx = signablePrescription(prescriberUserId);
        rx.setPediatricDoseReviewRequired(true);
        UUID rxHospitalId = rx.getHospital().getId();
        when(roleValidator.requireActiveHospitalId()).thenReturn(rxHospitalId);
        when(prescriptionRepository.findByIdAndHospitalIdForUpdate(rx.getId(), rxHospitalId)).thenReturn(Optional.of(rx));
        return rx;
    }

    /** QA D1096: a pharmacist records the review - who, when, why - and it is audited (reason as a digest only). */
    @Test
    void d1096_aPharmacistRecordsTheReviewWithItsReason() {
        Prescription rx = reviewableRow(UUID.randomUUID());
        com.example.hms.model.User pharmacist = new com.example.hms.model.User();
        pharmacist.setId(UUID.randomUUID());
        com.example.hms.repository.UserRepository users = mock(com.example.hms.repository.UserRepository.class);
        prescriptionService.setDoseReviewUsers(users);
        when(users.findById(pharmacist.getId())).thenReturn(Optional.of(pharmacist));
        when(roleValidator.getCurrentUserId()).thenReturn(pharmacist.getId());
        when(roleValidator.hasAnyAuthority("PHARMACIST", "PHARMACY_VERIFIER", "SUPER_ADMIN")).thenReturn(true);
        when(prescriptionRepository.save(rx)).thenReturn(rx);
        when(prescriptionMapper.toResponseDTO(rx)).thenReturn(new PrescriptionResponseDTO());

        prescriptionService.recordPediatricDoseReview(rx.getId(), "  Dose checked: 15 mg/kg q6h  ", Locale.FRENCH);

        assertThat(rx.getPediatricDoseReviewedBy()).isSameAs(pharmacist);
        assertThat(rx.getPediatricDoseReviewedAt()).isEqualTo(java.time.LocalDateTime.now(clock));
        assertThat(rx.getPediatricDoseReviewReason()).isEqualTo("Dose checked: 15 mg/kg q6h");
        org.mockito.ArgumentCaptor<com.example.hms.payload.dto.AuditEventRequestDTO> audit =
            org.mockito.ArgumentCaptor.forClass(com.example.hms.payload.dto.AuditEventRequestDTO.class);
        verify(auditEventLogService).logEvent(audit.capture());
        assertThat(audit.getValue().getEventType())
            .isEqualTo(com.example.hms.enums.AuditEventType.PRESCRIPTION_PEDIATRIC_DOSE_REVIEWED);
        assertThat(String.valueOf(audit.getValue().getDetails())).contains("reasonSha256").doesNotContain("15 mg/kg");
    }

    /** QA D1096: a physician of the hospital may review too; the reason is mandatory. */
    @Test
    void d1096_aReviewWithoutAReasonIsRefused() {
        // QA round 29 (test reshaped): the mandatory reason is read first, named on "reason",
        // before the order is looked up or locked.
        UUID rxId = UUID.randomUUID();
        assertThatThrownBy(() -> prescriptionService.recordPediatricDoseReview(rxId, "   ", Locale.ENGLISH))
            .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class,
                ex -> assertThat(ex.getField()).isEqualTo("reason"))
            .extracting("messageKey").isEqualTo("prescription.pediatricReview.reasonRequired");
        verify(prescriptionRepository, never()).findByIdAndHospitalIdForUpdate(any(), any());
    }

    /** QA D4903 (r82): « ok » was accepted from the pharmacist; the reason holds at least 10 characters. */
    @Test
    void d4903_aShortPaediatricReviewReasonIsRefused() {
        UUID rxId = UUID.randomUUID();
        for (String tooShort : new String[]{"ok", "123456789", "a b c d e f g h i"}) {
            assertThatThrownBy(() -> prescriptionService.recordPediatricDoseReview(rxId, tooShort, Locale.ENGLISH))
                .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class,
                    ex -> assertThat(ex.getField()).isEqualTo("reason"))
                .extracting("messageKey").isEqualTo("clinical.override.reasonMin");
        }
        verify(prescriptionRepository, never()).findByIdAndHospitalIdForUpdate(any(), any());
    }

    /** QA D1096: the prescriber does not review their own order. */
    @Test
    void d1096_thePrescriberCannotReviewTheirOwnOrder() {
        UUID prescriberUserId = UUID.randomUUID();
        Prescription rx = reviewableRow(prescriberUserId);
        when(roleValidator.getCurrentUserId()).thenReturn(prescriberUserId);
        when(roleValidator.isSigningPhysician(prescriberUserId, rx.getHospital().getId())).thenReturn(true);

        UUID rxId = rx.getId();
        assertThatThrownBy(() -> prescriptionService.recordPediatricDoseReview(rxId, "Dose checked against the weight", Locale.ENGLISH))
            .isInstanceOf(BusinessException.class)
            .extracting("messageKey").isEqualTo("prescription.pediatricReview.ownOrder");
    }

    /** QA D1096: a nurse (neither pharmacist nor physician) gets a translated 403. */
    @Test
    void d1096_someoneWhoIsNeitherPharmacistNorPhysicianCannotReview() {
        Prescription rx = reviewableRow(UUID.randomUUID());
        UUID nurse = UUID.randomUUID();
        when(roleValidator.getCurrentUserId()).thenReturn(nurse);

        UUID rxId = rx.getId();
        assertThatThrownBy(() -> prescriptionService.recordPediatricDoseReview(rxId, "Dose checked against the weight", Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
        assertThat(rx.getPediatricDoseReviewedAt()).isNull();
    }

    /** QA D1096: a withdrawn order takes no review; an order that does not need one is refused too. */
    @Test
    void d1096_aWithdrawnOrNotRequiredOrderTakesNoReview() {
        Prescription rx = reviewableRow(UUID.randomUUID());
        UUID pharmacist = UUID.randomUUID();
        when(roleValidator.getCurrentUserId()).thenReturn(pharmacist);
        when(roleValidator.hasAnyAuthority("PHARMACIST", "PHARMACY_VERIFIER", "SUPER_ADMIN")).thenReturn(true);
        UUID rxId = rx.getId();

        rx.setStatus(com.example.hms.enums.PrescriptionStatus.CANCELLED);
        assertThatThrownBy(() -> prescriptionService.recordPediatricDoseReview(rxId, "Dose checked against the weight", Locale.ENGLISH))
            .isInstanceOf(BusinessException.class)
            .extracting("messageKey").isEqualTo("prescription.pediatricReview.wrongStatus");

        rx.setStatus(com.example.hms.enums.PrescriptionStatus.DRAFT);
        rx.setPediatricDoseReviewRequired(false);
        assertThatThrownBy(() -> prescriptionService.recordPediatricDoseReview(rxId, "Dose checked against the weight", Locale.ENGLISH))
            .isInstanceOf(BusinessException.class)
            .extracting("messageKey").isEqualTo("prescription.pediatricReview.notRequired");
    }

    /** QA D1102: the soft-stop refusal names the box on the form and the reason, in the reader's language. */
    @Test
    void d1102_theSoftStopRefusalIsClinicalTextInTheReadersLanguage() {
        PrescriptionRequestDTO request = buildRequest();
        UserRoleHospitalAssignment encAssignment = new UserRoleHospitalAssignment();
        encAssignment.setId(UUID.randomUUID());
        encAssignment.setHospital(encounter.getHospital());
        encounter.setAssignment(encAssignment);
        UUID currentUser = staff.getUser().getId();
        com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard softStop =
            new com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard(
                "Dose pédiatrique au-dessus du plafond : 26,32 mg/kg > 15 mg/kg max pour Paracétamol", null,
                com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard.Indicator.CRITICAL,
                new com.example.hms.cdshooks.dto.CdsHookDtos.Source("HMS Pediatric Dose Check", null, null),
                null, null, null, "uuid");
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);
        when(cdsRuleEngine.evaluateProposedPrescription(any(), any(), any(com.example.hms.cdshooks.rules.CdsRuleEngine.ProposedOrder.class)))
            .thenReturn(List.of(softStop));

        for (Map.Entry<Locale, String> expected : Map.of(
                Locale.FRENCH, "« Outrepasser l’alerte critique après revue clinique »",
                Locale.forLanguageTag("es"), "«Anular alerta crítica tras revisión clínica»",
                Locale.ENGLISH, "“Override critical advisory after clinical review”").entrySet()) {
            LocaleContextHolder.setLocale(expected.getKey());
            assertThatThrownBy(() -> prescriptionService.createPrescription(request, expected.getKey()))
                .isInstanceOf(com.example.hms.cdshooks.CdsCriticalBlockException.class)
                .hasMessageContaining(expected.getValue())
                .hasMessageContaining("26,32 mg/kg")
                .hasMessageNotContaining("forceOverride")
                .hasMessageNotContaining("CDS ALERT");
        }
        verify(prescriptionRepository, never()).save(any());
    }

    // ═══════════════ QA D1223 (round 24): one input never hides the other ═══════════════

    private static com.example.hms.model.medication.MedicationCatalogItem d1223Item(String nameFr, String generic,
                                                                                    String atc) {
        com.example.hms.model.medication.MedicationCatalogItem item =
            new com.example.hms.model.medication.MedicationCatalogItem();
        item.setId(UUID.randomUUID());
        item.setNameFr(nameFr);
        item.setGenericName(generic);
        item.setAtcCode(atc);
        return item;
    }

    private final com.example.hms.model.medication.MedicationCatalogItem d1223Paracetamol =
        d1223Item("Paracétamol", "Paracétamol", "N02BE01");
    private final com.example.hms.model.medication.MedicationCatalogItem d1223Amoxicillin =
        d1223Item("Amoxicilline", "Amoxicilline", "J01CA04");
    private final com.example.hms.model.medication.MedicationCatalogItem d1223Cotrimoxazole =
        d1223Item("Cotrimoxazole", "Sulfaméthoxazole + Triméthoprime", "J01EE01");

    /**
     * {@link #d1183StubCreate} with the patient's allergies stubbed leniently:
     * a mismatched order is refused before the allergy list is read.
     */
    private void d1223StubCreate(String allergen) {
        UserRoleHospitalAssignment encounterAssignment = new UserRoleHospitalAssignment();
        encounterAssignment.setId(UUID.randomUUID());
        encounterAssignment.setHospital(encounter.getHospital());
        encounter.setAssignment(encounterAssignment);
        UUID currentUser = staff.getUser().getId();
        PatientAllergy allergy = new PatientAllergy();
        allergy.setActive(true);
        allergy.setAllergenDisplay(allergen);
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);
        lenient().when(patientAllergyRepository.findByPatient_Id(patientId)).thenReturn(List.of(allergy));
    }

    /** The hospital's catalogue: paracetamol and one member of each allergy class. */
    private void d1223StubCatalogue() {
        List<com.example.hms.model.medication.MedicationCatalogItem> all =
            List.of(d1223Paracetamol, d1223Amoxicillin, d1223Cotrimoxazole);
        for (com.example.hms.model.medication.MedicationCatalogItem item : all) {
            lenient().when(catalogRepo.findByIdAndHospital_Id(eq(item.getId()), any())).thenReturn(Optional.of(item));
        }
        lenient().when(catalogRepo.findActivePage(any(), any())).thenReturn(new PageImpl<>(all));
        lenient().when(catalogRepo.findByHospital_IdAndActiveTrue(any(), any())).thenReturn(new PageImpl<>(all));
    }

    /** How the drug reaches the order (QA D1223 report: free text, catalogue, mismatched id, stale id). */
    enum D1223Input { FREE_TEXT, CATALOGUE, MISMATCHED_ID, STALE_ID }

    /** The typed name and the catalogue id an order carries for the class of an allergen. */
    private record D1223Drug(String typedName, UUID catalogItemId) { }

    private D1223Drug d1223Drug(String allergen, D1223Input input) {
        boolean penicillin = allergen.startsWith("P");
        // Names the system does not recognise, as QA typed them (round 24).
        String unknown = penicillin ? "Bristopen 500 mg" : "Kotrimazol-Faso 480";
        com.example.hms.model.medication.MedicationCatalogItem member =
            penicillin ? d1223Amoxicillin : d1223Cotrimoxazole;
        return switch (input) {
            case FREE_TEXT -> new D1223Drug(unknown, null);
            case CATALOGUE -> new D1223Drug(member.getNameFr() + " 500 mg", member.getId());
            case MISMATCHED_ID, STALE_ID -> new D1223Drug(unknown, d1223Paracetamol.getId());
        };
    }

    private static void d1223AssertRefusedOrBlocked(D1223Input input,
                                                    org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        if (input == D1223Input.MISMATCHED_ID || input == D1223Input.STALE_ID) {
            assertThatThrownBy(call)
                .isInstanceOfSatisfying(BusinessException.class, ex ->
                    assertThat(ex.getMessageKey()).isEqualTo("prescription.catalog.nameMismatch"));
        } else {
            assertThatThrownBy(call).isInstanceOf(com.example.hms.cdshooks.CdsCriticalBlockException.class);
        }
    }

    @ParameterizedTest(name = "create, allergy {0}, {1}: never saved in silence")
    @org.junit.jupiter.params.provider.MethodSource("d1223CreateMatrix")
    void d1223_createMatrix(String allergen, D1223Input input) {
        d1223StubCreate(allergen);
        d1223StubCatalogue();
        D1223Drug drug = d1223Drug(allergen, input);
        PrescriptionRequestDTO request = d1183Request(drug.typedName(), false, null);
        request.setMedicationCatalogItemId(drug.catalogItemId());

        d1223AssertRefusedOrBlocked(input, () -> prescriptionService.createPrescription(request, Locale.FRENCH));
        verify(prescriptionRepository, never()).save(any());
    }

    static java.util.stream.Stream<org.junit.jupiter.params.provider.Arguments> d1223CreateMatrix() {
        return java.util.stream.Stream.of("Pénicilline", "Sulfamides").flatMap(allergen ->
            java.util.stream.Stream.of(D1223Input.FREE_TEXT, D1223Input.CATALOGUE, D1223Input.MISMATCHED_ID)
                .map(input -> org.junit.jupiter.params.provider.Arguments.of(allergen, input)));
    }

    @ParameterizedTest(name = "edit, allergy {0}, {1}: never saved in silence")
    @org.junit.jupiter.params.provider.MethodSource("d1223EditMatrix")
    void d1223_editMatrix(String allergen, D1223Input input) {
        d1223StubCreate(allergen);
        d1223StubCatalogue();
        // The order the QA script edited: a plain paracetamol order the server linked.
        UUID prescriptionId = UUID.randomUUID();
        Prescription existing = new Prescription();
        existing.setId(prescriptionId);
        existing.setMedicationName("Paracétamol 500 mg");
        existing.setMedicationCatalogItemId(d1223Paracetamol.getId());
        when(prescriptionRepository.findByIdForUpdate(prescriptionId)).thenReturn(Optional.of(existing));
        D1223Drug drug = d1223Drug(allergen, input);
        PrescriptionRequestDTO request = d1183Request(drug.typedName(), false, null);
        // STALE_ID: the edit sends the order's own body back, the old id included.
        request.setMedicationCatalogItemId(input == D1223Input.FREE_TEXT ? null : drug.catalogItemId());

        d1223AssertRefusedOrBlocked(input,
            () -> prescriptionService.updatePrescription(prescriptionId, request, Locale.FRENCH));
        verify(prescriptionRepository, never()).save(any());
        assertThat(existing.getMedicationName()).isEqualTo("Paracétamol 500 mg");
    }

    static java.util.stream.Stream<org.junit.jupiter.params.provider.Arguments> d1223EditMatrix() {
        return java.util.stream.Stream.of("Pénicilline", "Sulfamides").flatMap(allergen ->
            java.util.stream.Stream.of(D1223Input.values())
                .map(input -> org.junit.jupiter.params.provider.Arguments.of(allergen, input)));
    }

    @ParameterizedTest(name = "sign, allergy {0}, {1}: never signed in silence")
    @org.junit.jupiter.params.provider.MethodSource("d1223EditMatrix")
    void d1223_signMatrix(String allergen, D1223Input input) {
        d1223StubCatalogue();
        UUID prescriberUserId = UUID.randomUUID();
        Prescription rx = signablePrescription(prescriberUserId);
        D1223Drug drug = d1223Drug(allergen, input);
        // A row saved before round 24: STALE_ID and MISMATCHED_ID both carry paracetamol's link.
        rx.setMedicationName(drug.typedName());
        rx.setMedicationCatalogItemId(drug.catalogItemId());
        PatientAllergy allergy = new PatientAllergy();
        allergy.setActive(true);
        allergy.setAllergenDisplay(allergen);
        stubSignable(rx, prescriberUserId);
        lenient().when(patientAllergyRepository.findByPatient_Id(rx.getPatient().getId())).thenReturn(List.of(allergy));
        UUID rxId = rx.getId();

        d1223AssertRefusedOrBlocked(input, () -> prescriptionService.signPrescription(rxId, null, Locale.FRENCH));
        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.DRAFT);
        assertThat(rx.getSignatureValue()).isNull();
    }

    @Test
    void d1223_anAcknowledgementDoesNotMakeAMismatchedOrderAcceptable() {
        d1223StubCreate("Pénicilline");
        d1223StubCatalogue();
        PrescriptionRequestDTO request = d1183Request("Bristopen 500 mg", true, "Acknowledged");
        request.setMedicationCatalogItemId(d1223Paracetamol.getId());

        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("Bristopen 500 mg")
            .hasMessageContaining("does not name the catalogue item");
        verify(prescriptionRepository, never()).save(any());
    }

    @Test
    void d1223_aCodeForAnotherDrugIsRefusedLikeAnId() {
        d1223StubCreate("Sulfamides");
        d1223StubCatalogue();
        d1223Paracetamol.setCode("PARA500");
        when(catalogRepo.findByHospitalIdAndCode(any(), eq("PARA500"))).thenReturn(Optional.of(d1223Paracetamol));
        PrescriptionRequestDTO request = d1183Request("Kotrimazol-Faso 480", false, null);
        request.setMedicationCode("PARA500");

        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOfSatisfying(BusinessException.class, ex ->
                assertThat(ex.getMessageKey()).isEqualTo("prescription.catalog.nameMismatch"));
        verify(prescriptionRepository, never()).save(any());
    }

    @Test
    void d1223_theAgreeingPickIsStillCreatedForAnAllergicPatient() {
        // Control: paracetamol picked from the catalogue, typed as the form types it, for a
        // penicillin-allergic patient - the drug is known and is not a penicillin.
        d1223StubCreate("Pénicilline");
        d1223StubCatalogue();
        PrescriptionRequestDTO request = d1183Request("Paracétamol 500 mg Comprimé", false, null);
        request.setMedicationCatalogItemId(d1223Paracetamol.getId());
        Prescription mappedEntity = mappedOrder();
        when(prescriptionMapper.toEntity(request, patient, staff, encounter)).thenReturn(mappedEntity);
        when(prescriptionRepository.save(mappedEntity)).thenReturn(mappedEntity);
        when(prescriptionMapper.toResponseDTO(mappedEntity)).thenReturn(PrescriptionResponseDTO.builder().build());

        prescriptionService.createPrescription(request, Locale.FRENCH);

        verify(prescriptionRepository).save(mappedEntity);
        assertThat(mappedEntity.isAllergiesReviewed()).isFalse();
    }

    /**
     * QA D1393: the lookup answers no open stay once the admission was cancelled,
     * so the order gets a finished outpatient anchor, and a stay it does answer
     * is filed on with the prescriber's own first.
     */
    @Test
    void d1393_anOrderWithNoOpenStayGetsAnOutpatientAnchor() {
        stubPrescriberWithoutEncounter();
        when(encounterRepository.save(any(Encounter.class))).thenAnswer(i -> i.getArgument(0));

        prescriptionService.createPrescription(requestWithoutEncounter(), Locale.ENGLISH);

        verify(encounterRepository).findOpenStayEncounters(patientId, hospitalId,
            com.example.hms.enums.EncounterStatus.CLOSED,
            // QA D1516 (changed: CLOSED_IN_ERROR added): a stay a voided death closed has ended too.
            java.util.EnumSet.of(com.example.hms.enums.AdmissionStatus.DISCHARGED,
                com.example.hms.enums.AdmissionStatus.CANCELLED, com.example.hms.enums.AdmissionStatus.CLOSED_IN_ERROR));
        org.mockito.ArgumentCaptor<Encounter> anchor = org.mockito.ArgumentCaptor.forClass(Encounter.class);
        verify(encounterRepository).save(anchor.capture());
        assertThat(anchor.getValue().getAdmissionId()).isNull();
        assertThat(anchor.getValue().getEncounterType()).isEqualTo(com.example.hms.enums.EncounterType.CONSULTATION);
        assertThat(anchor.getValue().getStatus()).isEqualTo(com.example.hms.enums.EncounterStatus.COMPLETED);
    }

    @Test
    void d136_ofTheOpenStaysThePrescribersOwnComesFirst() {
        stubPrescriberWithoutEncounter();
        com.example.hms.model.Admission admission = new com.example.hms.model.Admission();
        admission.setId(UUID.randomUUID());
        Encounter someoneElses = strangersStay(admission);
        Encounter mine = strangersStay(admission);
        mine.setStaff(staff);
        admission.setAttendingPhysician(staff);
        lenient().when(admissionRepository.findById(admission.getId())).thenReturn(Optional.of(admission));
        when(encounterRepository.findOpenStayEncounters(eq(patientId), eq(hospitalId), any(), any()))
            .thenReturn(List.of(someoneElses, mine));

        prescriptionService.createPrescription(requestWithoutEncounter(), Locale.ENGLISH);

        verify(prescriptionMapper).toEntity(any(), any(), any(), eq(mine));
    }

    // ═══════════════ QA D1432 (round 34): what a PUT may do to a dispensed order ═══════════════

    private Prescription dispensedRow(UUID id, com.example.hms.enums.PrescriptionStatus status) {
        Prescription rx = signedRow(id);
        rx.setStatus(status);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(prescriptionRepository.findByIdAndHospitalIdForUpdate(id, hospitalId)).thenReturn(Optional.of(rx));
        return rx;
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = com.example.hms.enums.PrescriptionStatus.class,
        names = {"DISPENSED", "PARTNER_DISPENSED", "PARTIALLY_FILLED"})
    void qaD1432_anOrderDispensedFromIsNeverCancelled(com.example.hms.enums.PrescriptionStatus status) {
        UUID id = UUID.randomUUID();
        Prescription rx = dispensedRow(id, status);
        PrescriptionRequestDTO cancel = buildRequest();
        cancel.setStatus(com.example.hms.enums.PrescriptionStatus.CANCELLED);
        cancel.setWithdrawalReason("Changed my mind");

        assertThatThrownBy(() -> prescriptionService.updatePrescription(id, cancel, Locale.FRENCH))
            .isInstanceOf(BusinessException.class)
            .extracting("messageKey").isEqualTo("prescription.dispensed.noCancel");
        assertThat(rx.getStatus()).isEqualTo(status);
        assertThat(rx.getWithdrawalReason()).isNull();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = com.example.hms.enums.PrescriptionStatus.class,
        names = {"DISPENSED", "PARTNER_DISPENSED"})
    void qaD1432_aWhollyDispensedOrderIsNotRewritten(com.example.hms.enums.PrescriptionStatus status) {
        UUID id = UUID.randomUUID();
        Prescription rx = dispensedRow(id, status);
        PrescriptionRequestDTO edit = buildRequest();
        edit.setDosage("9000 mg");

        assertThatThrownBy(() -> prescriptionService.updatePrescription(id, edit, Locale.FRENCH))
            .isInstanceOf(BusinessException.class)
            .extracting("messageKey").isEqualTo("prescription.dispensed.readOnly");
        assertThat(rx.getDosage()).isEqualTo(TEST_DOSAGE);

        PrescriptionRequestDTO stopAndRewrite = buildRequest();
        stopAndRewrite.setDosage("9000 mg");
        stopAndRewrite.setStatus(com.example.hms.enums.PrescriptionStatus.DISCONTINUED);
        stopAndRewrite.setWithdrawalReason("Stopped");
        assertThatThrownBy(() -> prescriptionService.updatePrescription(id, stopAndRewrite, Locale.FRENCH))
            .isInstanceOf(BusinessException.class)
            .extracting("messageKey").isEqualTo("prescription.dispensed.readOnly");
        assertThat(rx.getDosage()).isEqualTo(TEST_DOSAGE);
    }

    @Test
    void qaD1432_aPartFillStopsItsBalanceWithAReason() {
        UUID id = UUID.randomUUID();
        Prescription rx = dispensedRow(id, com.example.hms.enums.PrescriptionStatus.PARTIALLY_FILLED);
        UUID callerId = UUID.randomUUID();
        when(authService.getCurrentUserId()).thenReturn(callerId);
        lenient().when(roleValidator.getCurrentUserId()).thenReturn(callerId);
        when(roleValidator.isDoctor(callerId, hospitalId)).thenReturn(true);
        when(prescriptionRepository.save(rx)).thenReturn(rx);
        when(prescriptionMapper.toResponseDTO(rx)).thenReturn(PrescriptionResponseDTO.builder().id(id).build());
        PrescriptionRequestDTO stop = buildRequest();
        stop.setStatus(com.example.hms.enums.PrescriptionStatus.DISCONTINUED);
        stop.setWithdrawalReason("Rest no longer needed");

        prescriptionService.updatePrescription(id, stop, Locale.FRENCH);

        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.DISCONTINUED);
        assertThat(rx.getWithdrawalReason()).isEqualTo("Rest no longer needed");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = com.example.hms.enums.PrescriptionStatus.class,
        names = {"DISPENSED", "PARTNER_DISPENSED", "PARTIALLY_FILLED"})
    void qaD1432_anOrderDispensedFromIsNotDeleted(com.example.hms.enums.PrescriptionStatus status) {
        UUID id = UUID.randomUUID();
        Prescription rx = signedRow(id);
        rx.setStatus(status);
        when(prescriptionRepository.findById(id)).thenReturn(Optional.of(rx));
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);

        assertThatThrownBy(() -> prescriptionService.deletePrescription(id, Locale.FRENCH))
            .isInstanceOf(BusinessException.class)
            .extracting("messageKey").isEqualTo("prescription.dispensed.readOnly");
        verify(prescriptionRepository, never()).deleteById(any());
    }

    /** QA D1432 review: a part fill moves on (back-order, partner, clarification, refill); the fill stands. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = com.example.hms.enums.PrescriptionStatus.class,
        names = {"SIGNED", "TRANSMITTED", "PENDING_STOCK", "SENT_TO_PARTNER", "PARTNER_ACCEPTED", "PARTNER_REJECTED",
            "PRINTED_FOR_PATIENT", "PENDING_CLARIFICATION"})
    void qaD1432_aFillOnRecordKeepsAnOrderFromBeingCancelled(com.example.hms.enums.PrescriptionStatus status) {
        UUID id = UUID.randomUUID();
        Prescription rx = dispensedRow(id, status);
        when(dispenseRepository.sumQuantityDispensedForPrescription(id,
            com.example.hms.repository.pharmacy.DispenseRepository.NOT_A_FILL)).thenReturn(java.math.BigDecimal.TEN);
        PrescriptionRequestDTO cancel = buildRequest();
        cancel.setStatus(com.example.hms.enums.PrescriptionStatus.CANCELLED);
        cancel.setWithdrawalReason("Changed my mind");

        assertThatThrownBy(() -> prescriptionService.updatePrescription(id, cancel, Locale.FRENCH))
            .isInstanceOf(BusinessException.class)
            .extracting("messageKey").isEqualTo("prescription.dispensed.noCancel");
        assertThat(rx.getStatus()).isEqualTo(status);
    }

    @Test
    void qaD1432_anOrderWithNoFillIsStillCancelled() {
        UUID id = UUID.randomUUID();
        Prescription rx = dispensedRow(id, com.example.hms.enums.PrescriptionStatus.SIGNED);
        UUID callerId = UUID.randomUUID();
        when(dispenseRepository.sumQuantityDispensedForPrescription(id,
            com.example.hms.repository.pharmacy.DispenseRepository.NOT_A_FILL)).thenReturn(java.math.BigDecimal.ZERO);
        when(authService.getCurrentUserId()).thenReturn(callerId);
        lenient().when(roleValidator.getCurrentUserId()).thenReturn(callerId);
        when(roleValidator.isDoctor(callerId, hospitalId)).thenReturn(true);
        when(prescriptionRepository.save(rx)).thenReturn(rx);
        when(prescriptionMapper.toResponseDTO(rx)).thenReturn(PrescriptionResponseDTO.builder().id(id).build());
        PrescriptionRequestDTO cancel = buildRequest();
        cancel.setStatus(com.example.hms.enums.PrescriptionStatus.CANCELLED);
        cancel.setWithdrawalReason("Wrong patient");

        prescriptionService.updatePrescription(id, cancel, Locale.FRENCH);

        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.CANCELLED);
    }

    /* ── CR-02: the explicit exception at the signature (provisional policy) ───────────── */

    private static com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard cr02_heldFinding(String key) {
        return new com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard("Paracetamol: 1500 mg per dose is above the adult maximum",
            "detail", com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard.Indicator.WARNING,
            new com.example.hms.cdshooks.dto.CdsHookDtos.Source("Adult paracetamol", null, null),
            null, null, null, UUID.randomUUID().toString(), null, null, Boolean.TRUE, key);
    }

    private Prescription cr02_order(UUID prescriberUserId, String findingKey) {
        Prescription rx = signablePrescription(prescriberUserId);
        rx.setMedicationName("Paracetamol");
        rx.setRoute("PO");
        rx.setVersion(3L);
        stubSignable(rx, prescriberUserId);
        cr02_findings(cr02_heldFinding(findingKey));
        return rx;
    }

    private void cr02_findings(com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard... cards) {
        when(cdsRuleEngine.evaluateProposedPrescription(any(), any(), any(com.example.hms.cdshooks.rules.CdsRuleEngine.ProposedOrder.class)))
            .thenReturn(List.of(cards));
    }

    private static com.example.hms.payload.dto.SignPrescriptionRequestDTO cr02_exception(String reason, String token) {
        return com.example.hms.payload.dto.SignPrescriptionRequestDTO.builder()
            .allergyOverrideReason(reason).doseExceptionToken(token).build();
    }

    private String cr02_tokenOfARefusal(Prescription rx) {
        com.example.hms.cdshooks.CdsCriticalBlockException refused = catchThrowableOfType(
            com.example.hms.cdshooks.CdsCriticalBlockException.class,
            () -> prescriptionService.signPrescription(rx.getId(), null, Locale.ENGLISH));
        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.DRAFT);
        return refused.getCards().get(0).exceptionKey();
    }

    private void cr02_mapsTheSave() {
        when(prescriptionRepository.save(any(Prescription.class))).thenAnswer(i -> i.getArgument(0));
        when(prescriptionMapper.toResponseDTO(any(Prescription.class))).thenReturn(new PrescriptionResponseDTO());
    }

    @Test
    void cr02_aFindingHoldsARoutineSignatureAndTheRefusalCarriesATokenNotTheFinding() {
        UUID user = UUID.randomUUID();
        Prescription rx = cr02_order(user, "single:1500.0:1000.0");

        String token = cr02_tokenOfARefusal(rx);

        assertThat(token).isNotBlank().isNotEqualTo("single:1500.0:1000.0");
        verify(prescriptionRepository, never()).save(any());
        assertThat(rx.getSignedAt()).isNull();
    }

    @Test
    void cr02_theExplicitExceptionSignsRecordsWhoWhenWhyAndIsAudited() {
        UUID user = UUID.randomUUID();
        Prescription rx = cr02_order(user, "single:1500.0:1000.0");
        cr02_mapsTheSave();
        String token = cr02_tokenOfARefusal(rx);

        prescriptionService.signPrescription(rx.getId(), cr02_exception("Single loading dose, on my decision", token), Locale.ENGLISH);

        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.SIGNED);
        assertThat(rx.getSignedBy()).isEqualTo(rx.getStaff());
        assertThat(rx.getSignedAt()).isNotNull();
        assertThat(rx.getOverrideReason()).isEqualTo("Single loading dose, on my decision");
        verify(auditEventLogService).logEvent(org.mockito.ArgumentMatchers.argThat(e ->
            e.getEventType() == com.example.hms.enums.AuditEventType.PRESCRIPTION_CDS_OVERRIDDEN
                && "Dose exception recorded at signature".equals(e.getEventDescription())
                && user.equals(e.getUserId())
                && String.valueOf(e.getDetails()).contains("\"orderVersion\":3")
                && String.valueOf(e.getDetails()).contains(token)
                && String.valueOf(e.getDetails()).contains("\"findings\":\"single\"")
                && !String.valueOf(e.getDetails()).contains("Single loading dose")));
    }

    @Test
    void cr02_aReasonWithoutTheTokenDoesNothing() {
        UUID user = UUID.randomUUID();
        Prescription rx = cr02_order(user, "single:1500.0:1000.0");
        UUID id = rx.getId();
        com.example.hms.payload.dto.SignPrescriptionRequestDTO reasonAlone = cr02_exception("Because", null);

        assertThatThrownBy(() -> prescriptionService.signPrescription(id, reasonAlone, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.cdshooks.CdsCriticalBlockException.class);
        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.DRAFT);
        assertThat(rx.getOverrideReason()).isNull();
    }

    @Test
    void cr02_aReasonSavedOnTheDraftBySomeoneDoesNotPassIt() {
        UUID user = UUID.randomUUID();
        Prescription rx = cr02_order(user, "single:1500.0:1000.0");
        rx.setOverrideReason("Typed at creation");
        UUID id = rx.getId();

        assertThatThrownBy(() -> prescriptionService.signPrescription(id, null, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.cdshooks.CdsCriticalBlockException.class);
        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.DRAFT);
    }

    @Test
    void cr02_aNewVersionOfTheOrderVoidsTheException() {
        UUID user = UUID.randomUUID();
        Prescription rx = cr02_order(user, "single:1500.0:1000.0");
        String token = cr02_tokenOfARefusal(rx);
        rx.setVersion(4L);
        UUID id = rx.getId();
        com.example.hms.payload.dto.SignPrescriptionRequestDTO stale = cr02_exception("Decided on the old order", token);

        com.example.hms.cdshooks.CdsCriticalBlockException refused = catchThrowableOfType(
            com.example.hms.cdshooks.CdsCriticalBlockException.class,
            () -> prescriptionService.signPrescription(id, stale, Locale.ENGLISH));

        assertThat(refused.getCards().get(0).exceptionKey()).isNotEqualTo(token);
        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.DRAFT);
    }

    /** A dose given, a lower limit coded: the same version of the order, another finding. */
    @Test
    void cr02_aChangedFindingVoidsTheException() {
        UUID user = UUID.randomUUID();
        Prescription rx = cr02_order(user, "daily:5000.0:4000.0");
        String token = cr02_tokenOfARefusal(rx);
        cr02_findings(cr02_heldFinding("daily:5000.0:2000.0"));
        UUID id = rx.getId();
        com.example.hms.payload.dto.SignPrescriptionRequestDTO stale = cr02_exception("Decided before the code", token);

        assertThatThrownBy(() -> prescriptionService.signPrescription(id, stale, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.cdshooks.CdsCriticalBlockException.class);
        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.DRAFT);
    }

    /** Nothing reads the cards before the signer is settled, and a token proves no one's right to sign. */
    @Test
    void cr02_someoneWhoMayNotSignGetsNothingWithAReasonAndAToken() {
        Prescription rx = signablePrescription(UUID.randomUUID());
        stubSignable(rx, UUID.randomUUID());
        UUID id = rx.getId();
        com.example.hms.payload.dto.SignPrescriptionRequestDTO exception = cr02_exception("I decide", "any-token");

        assertThatThrownBy(() -> prescriptionService.signPrescription(id, exception, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.DRAFT);
        verify(cdsRuleEngine, never()).evaluateProposedPrescription(any(), any(), any());
    }

    /** A pharmacist's review of an adult order: there is nothing to review, and the signature stays held. */
    @Test
    void cr02_aPharmacistReviewDoesNotGrantIt() {
        UUID prescriber = UUID.randomUUID();
        UUID pharmacist = UUID.randomUUID();
        Prescription rx = cr02_order(prescriber, "single:1500.0:1000.0");
        UUID hospital = rx.getHospital().getId();
        UUID id = rx.getId();
        when(roleValidator.getCurrentUserId()).thenReturn(pharmacist);
        when(roleValidator.hasAnyAuthority("PHARMACIST", "PHARMACY_VERIFIER", "SUPER_ADMIN")).thenReturn(true);
        when(prescriptionRepository.findByIdAndHospitalIdForUpdate(id, hospital)).thenReturn(Optional.of(rx));

        assertThatThrownBy(() -> prescriptionService.recordPediatricDoseReview(id, "Dose checked against the weight", Locale.ENGLISH))
            .isInstanceOf(BusinessException.class);
        assertThat(rx.getPediatricDoseReviewedAt()).isNull();

        when(roleValidator.getCurrentUserId()).thenReturn(prescriber);
        assertThatThrownBy(() -> prescriptionService.signPrescription(id, null, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.cdshooks.CdsCriticalBlockException.class);
    }

    /** The existing mechanism stays: a contraindication alone is signed with a fresh reason, no token. */
    @Test
    void cr02_theContraindicationKeepsItsFreshReason() {
        UUID user = UUID.randomUUID();
        Prescription rx = signablePrescription(user);
        stubSignable(rx, user);
        cr02_mapsTheSave();
        cr02_findings(new com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard("Contraindicated", "detail",
            com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard.Indicator.CRITICAL,
            new com.example.hms.cdshooks.dto.CdsHookDtos.Source("Adult paracetamol", null, null),
            null, null, null, UUID.randomUUID().toString(), null, null, Boolean.TRUE));
        UUID id = rx.getId();

        assertThatThrownBy(() -> prescriptionService.signPrescription(id, null, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.cdshooks.CdsCriticalBlockException.class);

        prescriptionService.signPrescription(id, cr02_exception("Bénéfice supérieur au risque", null), Locale.ENGLISH);
        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.SIGNED);
        verify(auditEventLogService).logEvent(org.mockito.ArgumentMatchers.argThat(e ->
            "Critical decision-support alert overridden at signature".equals(e.getEventDescription())));
    }

    /** CR-01: the ordered route reaches the rules at the signature, never the item's. */
    @Test
    void cr01_theSignatureJudgesTheOrdersRoute() {
        UUID user = UUID.randomUUID();
        Prescription rx = signablePrescription(user);
        rx.setRoute("IV");
        stubSignable(rx, user);
        cr02_mapsTheSave();
        cr02_findings();

        prescriptionService.signPrescription(rx.getId(), null, Locale.ENGLISH);

        verify(cdsRuleEngine).evaluateProposedPrescription(any(), any(), org.mockito.ArgumentMatchers.argThat(
            order -> "IV".equals(order.route())));
    }

    /** A linked injectable at the hospital of {@code rx}, found by its id. */
    private com.example.hms.model.medication.MedicationCatalogItem r101_linkedInjection(Prescription rx) {
        com.example.hms.model.medication.MedicationCatalogItem injection =
            com.example.hms.model.medication.MedicationCatalogItem.builder()
                .nameFr("Morphine 10 mg/mL").genericName("Morphine").form("INJECTION").build();
        injection.setId(UUID.randomUUID());
        rx.setMedicationName("Morphine 10 mg/mL");
        rx.setMedicationCatalogItemId(injection.getId());
        when(catalogRepo.findByIdAndHospital_Id(injection.getId(), rx.getHospital().getId()))
            .thenReturn(Optional.of(injection));
        return injection;
    }

    /**
     * QA R101-02 (review of #1671, round 2): a reason written for another alert (an interaction) does not
     * pass the route check at the signature; only the acknowledgement of this product, this form and this
     * route does. A reason given at the signature records that acknowledgement.
     */
    @Test
    void r101_aReasonForAnotherAlertDoesNotPassTheRouteCheckAtTheSignature() {
        UUID user = UUID.randomUUID();
        Prescription rx = signablePrescription(user);
        rx.setRoute("PO");
        rx.setOverrideReason("Interaction acceptée, INR surveillé deux fois par semaine");
        com.example.hms.model.medication.MedicationCatalogItem injection = r101_linkedInjection(rx);
        stubSignable(rx, user);
        cr02_mapsTheSave();
        cr02_findings(r101_routeMismatchCard());
        UUID id = rx.getId();

        assertThatThrownBy(() -> prescriptionService.signPrescription(id, null, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.cdshooks.CdsCriticalBlockException.class);
        // Acknowledged for another route: not this mismatch.
        rx.setRouteOverrideKey(PrescriptionServiceImpl.routeAcknowledgementKey(injection, "IV"));
        assertThatThrownBy(() -> prescriptionService.signPrescription(id, null, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.cdshooks.CdsCriticalBlockException.class);

        prescriptionService.signPrescription(id, cr02_exception("Solution injectable donnée par la bouche, voulu", null),
            Locale.ENGLISH);
        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.SIGNED);
        assertThat(rx.getRouteOverrideKey()).isEqualTo(PrescriptionServiceImpl.routeAcknowledgementKey(injection, "PO"));
    }

    /** QA R101-02 (review of #1671, round 2): the override of a route card at creation records what it answered. */
    @Test
    void r101_anOverrideOfTheRouteCardAtCreationRecordsWhatItAnswered() {
        PrescriptionRequestDTO request = buildRequest();
        request.setMedicationName("Morphine 10 mg/mL");
        request.setMedicationCode(null);
        request.setRoute("PO");
        request.setForceOverride(true);
        request.setOverrideReason("Solution injectable donnée par la bouche, voulu");
        com.example.hms.model.medication.MedicationCatalogItem injection =
            com.example.hms.model.medication.MedicationCatalogItem.builder()
                .nameFr("Morphine 10 mg/mL").genericName("Morphine").form("INJECTION").build();
        injection.setId(UUID.randomUUID());
        request.setMedicationCatalogItemId(injection.getId());
        Prescription mappedEntity = mappedOrder();
        mappedEntity.setRoute("PO");
        stubCreateContext(request, mappedEntity);
        when(catalogRepo.findByIdAndHospital_Id(injection.getId(), hospitalId)).thenReturn(Optional.of(injection));
        when(cdsRuleEngine.evaluateProposedPrescription(any(), any(), any(com.example.hms.cdshooks.rules.CdsRuleEngine.ProposedOrder.class)))
            .thenReturn(List.of(r101_routeMismatchCard()));

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        assertThat(mappedEntity.getRouteOverrideKey())
            .isEqualTo(PrescriptionServiceImpl.routeAcknowledgementKey(injection, "PO"));
    }

    /**
     * QA R101-02 (review of #1671, round 2): a legacy order identified by its hospital code names one product;
     * an injectable ordered by mouth gets the route card at the signature.
     */
    @Test
    void r101_aCodeOnlyOrderIsJudgedAsItsProductAtTheSignature() {
        UUID user = UUID.randomUUID();
        Prescription rx = signablePrescription(user);
        rx.setMedicationName("Morphine 10 mg/mL");
        rx.setMedicationCatalogItemId(null);
        rx.setMedicationCode("N02AA01");
        rx.setRoute("PO");
        com.example.hms.model.medication.MedicationCatalogItem injection =
            com.example.hms.model.medication.MedicationCatalogItem.builder()
                .nameFr("Morphine 10 mg/mL").genericName("Morphine").form("INJECTION").code("N02AA01").build();
        injection.setId(UUID.randomUUID());
        stubSignable(rx, user);
        cr02_mapsTheSave();
        cr02_findings();
        when(catalogRepo.findByHospitalIdAndCode(rx.getHospital().getId(), "N02AA01")).thenReturn(Optional.of(injection));

        prescriptionService.signPrescription(rx.getId(), null, Locale.ENGLISH);

        verify(cdsRuleEngine).evaluateProposedPrescription(any(), any(), org.mockito.ArgumentMatchers.argThat(
            order -> order.catalogItem() == injection && !order.productAmbiguous()));
    }

    /** Review of #1671, round 2: a refused signature answers with every held card, not the first alone. */
    @Test
    void r101_aRefusedSignatureAnswersWithEveryHeldCard() {
        UUID user = UUID.randomUUID();
        Prescription rx = signablePrescription(user);
        rx.setRoute("PO");
        stubSignable(rx, user);
        cr02_findings(r101_routeMismatchCard(), new com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard("Contraindicated", "detail",
            com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard.Indicator.CRITICAL,
            new com.example.hms.cdshooks.dto.CdsHookDtos.Source("Adult paracetamol", null, null),
            null, null, null, UUID.randomUUID().toString(), null, null, Boolean.TRUE));

        com.example.hms.cdshooks.CdsCriticalBlockException refused = catchThrowableOfType(
            com.example.hms.cdshooks.CdsCriticalBlockException.class,
            () -> prescriptionService.signPrescription(rx.getId(), null, Locale.ENGLISH));

        assertThat(refused.getCards()).extracting(com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard::summary)
            .anyMatch(summary -> summary.contains("injectable"))
            .contains("Contraindicated");
    }

    private static com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard r101_routeMismatchCard() {
        return new com.example.hms.cdshooks.rules.RouteFormConsistencyRule().evaluate(
            new com.example.hms.cdshooks.rules.CdsRuleContext(null, UUID.randomUUID(), "Morphine 10 mg/mL", null, null,
                null, null, null, List.of(), List.of()).withRoute("PO", "INJECTION")).get(0);
    }

    /**
     * QA R101-02 (review of #1671): a draft saved before the route check, or before its product's form
     * changed, carries a mismatch nobody answered. It is signed only with a reason given at the signature,
     * which is written on the order and audited.
     */
    @Test
    void r101_aRouteMismatchWithNoReasonOnTheOrderIsSignedOnlyWithOne() {
        UUID user = UUID.randomUUID();
        Prescription rx = signablePrescription(user);
        rx.setRoute("PO");
        stubSignable(rx, user);
        cr02_mapsTheSave();
        cr02_findings(r101_routeMismatchCard());
        UUID id = rx.getId();

        assertThatThrownBy(() -> prescriptionService.signPrescription(id, null, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.cdshooks.CdsCriticalBlockException.class);
        assertThat(rx.getStatus()).isNotEqualTo(com.example.hms.enums.PrescriptionStatus.SIGNED);

        prescriptionService.signPrescription(id, cr02_exception("Solution injectable donnée par la bouche, voulu", null),
            Locale.ENGLISH);
        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.SIGNED);
        assertThat(rx.getOverrideReason()).contains("Solution injectable donnée par la bouche");
        verify(auditEventLogService).logEvent(org.mockito.ArgumentMatchers.argThat(e ->
            "Critical decision-support alert overridden at signature".equals(e.getEventDescription())));
    }

    /** QA R101-02: a mismatch answered when the order was written is shown at the signature, not asked again. */
    @Test
    void r101_aRouteMismatchAnsweredOnTheOrderIsSignedAsItIs() {
        UUID user = UUID.randomUUID();
        Prescription rx = signablePrescription(user);
        rx.setRoute("PO");
        rx.setOverrideReason("Solution injectable donnée par la bouche, voulu");
        rx.setRouteOverrideKey(PrescriptionServiceImpl.routeAcknowledgementKey(r101_linkedInjection(rx), "PO"));
        stubSignable(rx, user);
        cr02_mapsTheSave();
        cr02_findings(r101_routeMismatchCard());

        prescriptionService.signPrescription(rx.getId(), null, Locale.ENGLISH);

        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.SIGNED);
    }

    /**
     * QA R101-02 (review of #1671): an unlinked order's item is one of several its name matches. The engine
     * is told, so its form is not read as the ordered product's; a linked order's item is its product.
     */
    @Test
    void r101_anUnlinkedOrdersItemIsNotItsProductAtTheSignature() {
        UUID user = UUID.randomUUID();
        Prescription rx = signablePrescription(user);
        rx.setMedicationName("Paracétamol");
        rx.setMedicationCatalogItemId(null);
        com.example.hms.model.medication.MedicationCatalogItem tablet =
            com.example.hms.model.medication.MedicationCatalogItem.builder()
                .nameFr("Paracétamol").genericName("Paracetamol").form("TABLET").build();
        com.example.hms.model.medication.MedicationCatalogItem injection =
            com.example.hms.model.medication.MedicationCatalogItem.builder()
                .nameFr("Paracétamol").genericName("Paracetamol").form("INJECTION")
                .pediatricMaxDailyMg(new java.math.BigDecimal("4000")).build();
        stubSignable(rx, user);
        cr02_mapsTheSave();
        cr02_findings();
        when(catalogRepo.findByHospital_IdAndActiveTrue(eq(rx.getHospital().getId()), any()))
            .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(tablet, injection)));

        prescriptionService.signPrescription(rx.getId(), null, Locale.ENGLISH);

        verify(cdsRuleEngine).evaluateProposedPrescription(any(), any(), org.mockito.ArgumentMatchers.argThat(
            order -> order.catalogItem() == injection && order.productAmbiguous()));
    }

    @Test
    void cr01_aSignedStoredRouteOfNoneIsSentAsNone() {
        UUID user = UUID.randomUUID();
        Prescription rx = signablePrescription(user);
        stubSignable(rx, user);
        cr02_mapsTheSave();
        cr02_findings();

        prescriptionService.signPrescription(rx.getId(), null, Locale.ENGLISH);

        verify(cdsRuleEngine).evaluateProposedPrescription(any(), any(), org.mockito.ArgumentMatchers.argThat(
            order -> order.route() == null));
    }

    /** CR-01 and CR-02 on the way in: the order's route and the item's form reach the rules, and the draft is kept. */
    @Test
    void cr02_aHeldFindingStillSavesTheDraftAndCr01TheRulesReadTheRouteAndForm() {
        PrescriptionRequestDTO request = buildRequest();
        request.setRoute("IV");
        request.setMedicationCode("PARA");
        com.example.hms.model.medication.MedicationCatalogItem item = catalogItem(TEST_MEDICATION, false);
        item.setRoute("PO");
        item.setForm("comprimé");
        Prescription mappedEntity = mappedOrder();
        stubCreateContext(request, mappedEntity);
        when(catalogRepo.findByHospitalIdAndCode(hospitalId, "PARA")).thenReturn(Optional.of(item));
        cr02_findings(cr02_heldFinding("route:NO_LIMIT:IV"));

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        verify(prescriptionRepository).save(mappedEntity);
        verify(cdsRuleEngine).evaluateProposedPrescription(any(), any(), org.mockito.ArgumentMatchers.argThat(
            o -> "IV".equals(o.route()) && "comprimé".equals(o.formulation())));
    }

    private Prescription cr01_editable(UUID prescriptionId, String storedRoute) {
        Prescription existing = new Prescription();
        existing.setId(prescriptionId);
        existing.setMedicationName(TEST_MEDICATION);
        existing.setRoute(storedRoute);
        UserRoleHospitalAssignment staffAssignment = new UserRoleHospitalAssignment();
        staffAssignment.setId(UUID.randomUUID());
        staffAssignment.setHospital(encounter.getHospital());
        staff.setAssignment(staffAssignment);
        UUID currentUser = staff.getUser().getId();
        when(prescriptionRepository.findByIdForUpdate(prescriptionId)).thenReturn(Optional.of(existing));
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);
        lenient().when(prescriptionRepository.save(existing)).thenReturn(existing);
        lenient().when(prescriptionMapper.toResponseDTO(existing)).thenReturn(PrescriptionResponseDTO.builder().build());
        return existing;
    }

    /** A route change after a recorded review: judged on the new route, and the review it rested on is gone. */
    @Test
    void cr01_aRouteChangedAfterTheReviewIsJudgedOnTheNewRouteAndVoidsTheReview() {
        UUID id = UUID.randomUUID();
        Prescription existing = cr01_editable(id, "PO");
        existing.setPediatricDoseReviewRequired(true);
        existing.setPediatricDoseReviewedAt(java.time.LocalDateTime.now());
        existing.setPediatricDoseReviewReason("Checked as oral");
        PrescriptionRequestDTO request = buildRequest();
        request.setRoute("IV");

        prescriptionService.updatePrescription(id, request, Locale.ENGLISH);

        verify(cdsRuleEngine).evaluateProposedPrescription(any(), any(), org.mockito.ArgumentMatchers.argThat(
            o -> "IV".equals(o.route())));
        assertThat(existing.getPediatricDoseReviewedAt()).isNull();
        assertThat(existing.getPediatricDoseReviewReason()).isNull();
    }

    @Test
    void cr01_anEditThatSendsNoRouteIsJudgedOnTheStoredOne() {
        UUID id = UUID.randomUUID();
        cr01_editable(id, "PR");

        prescriptionService.updatePrescription(id, buildRequest(), Locale.ENGLISH);

        verify(cdsRuleEngine).evaluateProposedPrescription(any(), any(), org.mockito.ArgumentMatchers.argThat(
            o -> "PR".equals(o.route())));
    }

    /** The review of this wave: an order past its signature gets no second signature, so a held edit is refused. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = com.example.hms.enums.PrescriptionStatus.class,
        names = {"PENDING_CLARIFICATION", "TRANSMITTED", "PENDING_STOCK", "PARTIALLY_FILLED"})
    void cr02_anEditOutsideTheLimitsOfAnOrderPastItsSignatureIsRefused(com.example.hms.enums.PrescriptionStatus status) {
        UUID id = UUID.randomUUID();
        Prescription existing = cr01_editable(id, "PO");
        existing.setStatus(status);
        existing.setDosage("500 mg");
        existing.setFrequency(TEST_FREQUENCY);
        cr02_findings(cr02_heldFinding("single:5000.0:1000.0"));
        PrescriptionRequestDTO request = buildRequest();
        request.setDosage("5000 mg");

        assertThatThrownBy(() -> prescriptionService.updatePrescription(id, request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class)
            .extracting("messageKey").isEqualTo("prescription.cds.exceptionNewOrder");
        assertThat(existing.getDosage()).isEqualTo("500 mg");
        verify(prescriptionRepository, never()).save(any());
    }

    @Test
    void cr02_anEditThatLeavesWhatIsOrderedPassesEvenWithAFindingOnFile() {
        UUID id = UUID.randomUUID();
        Prescription existing = cr01_editable(id, "PO");
        existing.setStatus(com.example.hms.enums.PrescriptionStatus.PENDING_CLARIFICATION);
        existing.setDosage(TEST_DOSAGE);
        existing.setFrequency(TEST_FREQUENCY);
        cr02_findings(cr02_heldFinding("single:5000.0:1000.0"));

        prescriptionService.updatePrescription(id, buildRequest(), Locale.ENGLISH);

        verify(prescriptionRepository).save(existing);
    }

    /** One reason answers both, so an allergy recorded since the refusal voids the token and is shown. */
    @Test
    void cr02_anAllergyRecordedSinceTheRefusalVoidsTheException() {
        UUID user = UUID.randomUUID();
        Prescription rx = cr02_order(user, "single:1500.0:1000.0");
        String token = cr02_tokenOfARefusal(rx);
        PatientAllergy allergy = new PatientAllergy();
        allergy.setActive(true);
        allergy.setAllergenDisplay("Paracetamol");
        when(patientAllergyRepository.findByPatient_Id(rx.getPatient().getId())).thenReturn(List.of(allergy));
        UUID id = rx.getId();
        com.example.hms.payload.dto.SignPrescriptionRequestDTO retry = cr02_exception("Decided before the allergy", token);

        com.example.hms.cdshooks.CdsCriticalBlockException refused = catchThrowableOfType(
            com.example.hms.cdshooks.CdsCriticalBlockException.class,
            () -> prescriptionService.signPrescription(id, retry, Locale.ENGLISH));

        assertThat(refused.getCards()).hasSize(2);
        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.DRAFT);
        assertThat(rx.isAllergiesReviewed()).isFalse();
    }

    /* ── CR-01: a child's cannot-assess order signed as an urgent exception (provisional) ── */

    private static com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard cr01_cannotAssess(String key) {
        return new com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard("Paracetamol: cannot assess, review required",
            "detail", com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard.Indicator.WARNING,
            new com.example.hms.cdshooks.dto.CdsHookDtos.Source("Paediatric dose", null, null),
            null, null, null, UUID.randomUUID().toString(), null, Boolean.TRUE, null, key);
    }

    private static com.example.hms.payload.dto.SignPrescriptionRequestDTO cr01_urgent(String reason, String token) {
        return com.example.hms.payload.dto.SignPrescriptionRequestDTO.builder()
            .urgentDoseException(true).allergyOverrideReason(reason).doseExceptionToken(token).build();
    }

    private Prescription cr01_childOrder(UUID user, com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard card) {
        Prescription rx = signablePrescription(user);
        rx.setVersion(2L);
        stubSignable(rx, user);
        cr02_findings(card);
        return rx;
    }

    /** The routine order is untouched: with a reason, or a token from an urgent refusal, it still waits for the second person. */
    @Test
    void cr01_aRoutineOrderCannotUseTheUrgentException() {
        UUID user = UUID.randomUUID();
        Prescription rx = cr01_childOrder(user, cr01_cannotAssess("paedLimit:IV:PO:APPROVED"));
        UUID id = rx.getId();
        com.example.hms.payload.dto.SignPrescriptionRequestDTO noFlag = cr02_exception("It cannot wait", "any");

        assertThatThrownBy(() -> prescriptionService.signPrescription(id, null, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.PediatricDoseReviewRequiredException.class);
        assertThatThrownBy(() -> prescriptionService.signPrescription(id, noFlag, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.PediatricDoseReviewRequiredException.class);
        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.DRAFT);
        assertThat(rx.getPediatricDoseUrgentExceptionAt()).isNull();
    }

    @Test
    void cr01_anUrgentExceptionNeedsAReasonAndItsTokenThenSignsAuditsAndAsksForTheReview() {
        UUID user = UUID.randomUUID();
        Prescription rx = cr01_childOrder(user, cr01_cannotAssess("paedLimit:IV:PO:APPROVED"));
        UUID id = rx.getId();
        cr02_mapsTheSave();
        com.example.hms.service.InBasketService basket = mock(com.example.hms.service.InBasketService.class);
        prescriptionService.setUrgentReviewBasket(basket);
        com.example.hms.model.User pharmacist = new com.example.hms.model.User();
        pharmacist.setId(UUID.randomUUID());
        when(urhaRepository.findLiveUsersAtHospitalWithRoleCodes(eq(rx.getHospital().getId()), any()))
            .thenReturn(List.of(pharmacist));

        com.example.hms.cdshooks.CdsCriticalBlockException asked = catchThrowableOfType(
            com.example.hms.cdshooks.CdsCriticalBlockException.class,
            () -> prescriptionService.signPrescription(id, cr01_urgent(null, null), Locale.ENGLISH));
        String token = asked.getCards().get(0).exceptionKey();
        assertThat(token).isNotBlank().isNotEqualTo("paedLimit:IV:PO:APPROVED");
        com.example.hms.payload.dto.SignPrescriptionRequestDTO noToken = cr01_urgent("Sepsis, nobody on site", null);
        assertThatThrownBy(() -> prescriptionService.signPrescription(id, noToken, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.cdshooks.CdsCriticalBlockException.class);
        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.DRAFT);

        prescriptionService.signPrescription(id, cr01_urgent("Sepsis, nobody on site", token), Locale.ENGLISH);

        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.SIGNED);
        assertThat(rx.getSignedBy()).isEqualTo(rx.getStaff());
        assertThat(rx.getPediatricDoseUrgentExceptionAt()).isEqualTo(rx.getSignedAt());
        assertThat(rx.getOverrideReason()).isEqualTo("Sepsis, nobody on site");
        assertThat(rx.getPediatricDoseReviewedAt()).as("the review is still due").isNull();
        assertThat(rx.isPediatricDoseReviewRequired()).isTrue();
        verify(auditEventLogService).logEvent(org.mockito.ArgumentMatchers.argThat(e ->
            "Urgent paediatric dose exception recorded at signature".equals(e.getEventDescription())
                && user.equals(e.getUserId())
                && String.valueOf(e.getDetails()).contains(token)
                && !String.valueOf(e.getDetails()).contains("Sepsis")));
        verify(basket).createItemInNewTransaction(org.mockito.ArgumentMatchers.argThat(item ->
            pharmacist.getId().equals(item.getRecipientUserId())
                && item.getPriority() == com.example.hms.enums.InBasketPriority.URGENT
                && item.getItemType() == com.example.hms.enums.InBasketItemType.TASK
                && id.equals(item.getReferenceId())));
    }

    @Test
    void cr01_aFailedItemNeverUndoesTheSignature() {
        UUID user = UUID.randomUUID();
        Prescription rx = cr01_childOrder(user, cr01_cannotAssess("paedNoLimit:IV"));
        UUID id = rx.getId();
        cr02_mapsTheSave();
        com.example.hms.service.InBasketService basket = mock(com.example.hms.service.InBasketService.class);
        prescriptionService.setUrgentReviewBasket(basket);
        when(urhaRepository.findLiveUsersAtHospitalWithRoleCodes(any(), any())).thenThrow(new IllegalStateException("boom"));
        com.example.hms.cdshooks.CdsCriticalBlockException asked = catchThrowableOfType(
            com.example.hms.cdshooks.CdsCriticalBlockException.class,
            () -> prescriptionService.signPrescription(id, cr01_urgent(null, null), Locale.ENGLISH));

        prescriptionService.signPrescription(id, cr01_urgent("Sepsis, urgent care", asked.getCards().get(0).exceptionKey()), Locale.ENGLISH);

        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.SIGNED);
    }

    /** The review by age and the weight band card carry no key: the urgent flag does not pass them. */
    @Test
    void cr01_theReviewByAgeHasNoUrgentException() {
        UUID user = UUID.randomUUID();
        Prescription rx = cr01_childOrder(user, reviewCard());
        UUID id = rx.getId();
        com.example.hms.payload.dto.SignPrescriptionRequestDTO urgent = cr01_urgent("It cannot wait", "any");

        assertThatThrownBy(() -> prescriptionService.signPrescription(id, urgent, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.PediatricDoseReviewRequiredException.class);
        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.DRAFT);
    }

    @Test
    void cr01_anotherVersionVoidsTheUrgentException() {
        UUID user = UUID.randomUUID();
        Prescription rx = cr01_childOrder(user, cr01_cannotAssess("paedLimit:IV:PO:APPROVED"));
        UUID id = rx.getId();
        com.example.hms.cdshooks.CdsCriticalBlockException asked = catchThrowableOfType(
            com.example.hms.cdshooks.CdsCriticalBlockException.class,
            () -> prescriptionService.signPrescription(id, cr01_urgent(null, null), Locale.ENGLISH));
        rx.setVersion(3L);
        com.example.hms.payload.dto.SignPrescriptionRequestDTO stale =
            cr01_urgent("Decided on the old order", asked.getCards().get(0).exceptionKey());

        assertThatThrownBy(() -> prescriptionService.signPrescription(id, stale, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.cdshooks.CdsCriticalBlockException.class);
        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.DRAFT);
    }

    @Test
    void cr01_someoneWhoMayNotSignCannotUseIt() {
        Prescription rx = signablePrescription(UUID.randomUUID());
        stubSignable(rx, UUID.randomUUID());
        UUID id = rx.getId();
        com.example.hms.payload.dto.SignPrescriptionRequestDTO urgent = cr01_urgent("I decide", "any");

        assertThatThrownBy(() -> prescriptionService.signPrescription(id, urgent, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.DRAFT);
    }

    /* ── A child's dose above an approved limit: the fresh decision at the signature (provisional) ── */

    private static com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard paed_aboveLimit(String key) {
        return new com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard("Pediatric dose exceeds ceiling", "detail",
            com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard.Indicator.CRITICAL,
            new com.example.hms.cdshooks.dto.CdsHookDtos.Source("Paediatric dose", null, null),
            null, null, null, UUID.randomUUID().toString(), null, null, Boolean.TRUE, key);
    }

    /** A reason given at creation does not pass the signature, nor one with no token. */
    @Test
    void paed_aDoseAboveTheLimitNeedsAFreshDecisionAtTheSignature() {
        UUID user = UUID.randomUUID();
        Prescription rx = cr01_childOrder(user, paed_aboveLimit("paedAbove:mgPerKg:20.0:15"));
        rx.setOverrideReason("Passed at creation");
        UUID id = rx.getId();
        cr02_mapsTheSave();
        com.example.hms.service.InBasketService basket = mock(com.example.hms.service.InBasketService.class);
        prescriptionService.setUrgentReviewBasket(basket);

        String token = cr02_tokenOfARefusal(rx);
        com.example.hms.payload.dto.SignPrescriptionRequestDTO reasonAlone = cr02_exception("Décision clinique", null);
        assertThatThrownBy(() -> prescriptionService.signPrescription(id, reasonAlone, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.cdshooks.CdsCriticalBlockException.class);
        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.DRAFT);

        prescriptionService.signPrescription(id, cr02_exception("Décision clinique", token), Locale.ENGLISH);

        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.SIGNED);
        assertThat(rx.getOverrideReason()).contains("Décision");
        // Routine: the prescriber's decision stands alone, no review is opened.
        assertThat(rx.isPediatricDoseReviewRequired()).isFalse();
        assertThat(rx.getPediatricDoseUrgentExceptionAt()).isNull();
        verify(basket, never()).createItemInNewTransaction(any());
    }

    @Test
    void paed_anotherVersionOrFindingVoidsTheDecision() {
        UUID user = UUID.randomUUID();
        Prescription rx = cr01_childOrder(user, paed_aboveLimit("paedAbove:mgPerKg:20.0:15"));
        UUID id = rx.getId();
        String token = cr02_tokenOfARefusal(rx);
        cr02_findings(paed_aboveLimit("paedAbove:mgPerKg:25.0:15"));
        com.example.hms.payload.dto.SignPrescriptionRequestDTO stale = cr02_exception("Décision clinique", token);

        assertThatThrownBy(() -> prescriptionService.signPrescription(id, stale, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.cdshooks.CdsCriticalBlockException.class);
        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.DRAFT);
    }

    /** A doctor alone: signed on the prescriber's own decision, and the review is asked for urgently afterwards. */
    @Test
    void paed_anUrgentDecisionSignsAloneAndAsksForTheReviewAfterwards() {
        UUID user = UUID.randomUUID();
        Prescription rx = cr01_childOrder(user, paed_aboveLimit("paedAbove:singleDose:900.0:500"));
        UUID id = rx.getId();
        cr02_mapsTheSave();
        com.example.hms.service.InBasketService basket = mock(com.example.hms.service.InBasketService.class);
        prescriptionService.setUrgentReviewBasket(basket);
        when(urhaRepository.findLiveUsersAtHospitalWithRoleCodes(any(), any())).thenReturn(List.of());
        String token = cr02_tokenOfARefusal(rx);

        prescriptionService.signPrescription(id, cr01_urgent("Crise, seul sur place", token), Locale.ENGLISH);

        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.SIGNED);
        assertThat(rx.getPediatricDoseUrgentExceptionAt()).isEqualTo(rx.getSignedAt());
        assertThat(rx.isPediatricDoseReviewRequired()).as("the reviewer can record it afterwards").isTrue();
        // Nobody else on site: the signer is the one left the item can reach.
        verify(basket).createItemInNewTransaction(org.mockito.ArgumentMatchers.argThat(item ->
            user.equals(item.getRecipientUserId())
                && item.getPriority() == com.example.hms.enums.InBasketPriority.URGENT));
        verify(auditEventLogService).logEvent(org.mockito.ArgumentMatchers.argThat(e ->
            "Urgent paediatric dose exception recorded at signature".equals(e.getEventDescription())));
    }

    /* ── Review of #1071: the review an urgent exception owes ──────────────────────────── */

    /** A nurse drafts, Dr A signs urgent, Dr A tries to record the review. */
    @Test
    void review_theSignerOfAnUrgentExceptionCannotRecordItsReview() {
        UUID nurse = UUID.randomUUID();
        Prescription rx = signablePrescription(nurse);
        com.example.hms.model.User doctorUser = new com.example.hms.model.User();
        doctorUser.setId(UUID.randomUUID());
        Staff doctor = Staff.builder().build();
        doctor.setId(UUID.randomUUID());
        doctor.setUser(doctorUser);
        rx.setSignedBy(doctor);
        rx.setStatus(com.example.hms.enums.PrescriptionStatus.SIGNED);
        rx.setPediatricDoseReviewRequired(true);
        rx.setPediatricDoseUrgentExceptionAt(java.time.LocalDateTime.now());
        UUID hospital = rx.getHospital().getId();
        UUID id = rx.getId();
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospital);
        when(roleValidator.getCurrentUserId()).thenReturn(doctorUser.getId());
        when(roleValidator.isSigningPhysician(doctorUser.getId(), hospital)).thenReturn(true);
        when(prescriptionRepository.findByIdAndHospitalIdForUpdate(id, hospital)).thenReturn(Optional.of(rx));

        assertThatThrownBy(() -> prescriptionService.recordPediatricDoseReview(id, "Dose checked against the weight", Locale.ENGLISH))
            .isInstanceOf(BusinessException.class)
            .extracting("messageKey").isEqualTo("prescription.pediatricReview.ownUrgentException");
        assertThat(rx.getPediatricDoseReviewedAt()).isNull();
    }

    /** A note on the order does not cancel what the urgent exception owes; the pharmacist can still record it. */
    @Test
    void review_anEditThatLeavesWhatIsOrderedKeepsTheReviewOwed() {
        UUID id = UUID.randomUUID();
        Prescription existing = cr01_editable(id, "PO");
        existing.setStatus(com.example.hms.enums.PrescriptionStatus.PENDING_CLARIFICATION);
        existing.setDosage(TEST_DOSAGE);
        existing.setFrequency(TEST_FREQUENCY);
        existing.setPediatricDoseReviewRequired(true);
        java.time.LocalDateTime at = java.time.LocalDateTime.now();
        existing.setPediatricDoseUrgentExceptionAt(at);
        cr02_findings(paed_aboveLimit("paedAbove:singleDose:900.0:500"));
        PrescriptionRequestDTO noteOnly = buildRequest();
        noteOnly.setNotes("Please call the ward");
        noteOnly.setForceOverride(true);
        noteOnly.setOverrideReason("Still above: reason of the edit");

        prescriptionService.updatePrescription(id, noteOnly, Locale.ENGLISH);

        assertThat(existing.isPediatricDoseReviewRequired()).isTrue();
        assertThat(existing.getPediatricDoseUrgentExceptionAt()).isEqualTo(at);
    }

    /** What is ordered changed, back within the limits: the exception no longer applies, its items close. */
    @Test
    void review_anEditOfWhatIsOrderedEndsTheExceptionAndClosesItsItems() {
        UUID id = UUID.randomUUID();
        Prescription existing = cr01_editable(id, "PO");
        existing.setStatus(com.example.hms.enums.PrescriptionStatus.PENDING_CLARIFICATION);
        existing.setDosage("900 mg");
        existing.setFrequency(TEST_FREQUENCY);
        existing.setPediatricDoseReviewRequired(true);
        existing.setPediatricDoseUrgentExceptionAt(java.time.LocalDateTime.now());
        com.example.hms.service.InBasketService basket = mock(com.example.hms.service.InBasketService.class);
        prescriptionService.setUrgentReviewBasket(basket);

        prescriptionService.updatePrescription(id, buildRequest(), Locale.ENGLISH);

        assertThat(existing.getPediatricDoseUrgentExceptionAt()).isNull();
        verify(basket).removeOpenItemsForReference(id, "PRESCRIPTION_URGENT_DOSE_EXCEPTION");
    }

    private Prescription review_signUrgently(UUID user, com.example.hms.service.InBasketService basket) {
        Prescription rx = cr01_childOrder(user, paed_aboveLimit("paedAbove:singleDose:900.0:500"));
        cr02_mapsTheSave();
        prescriptionService.setUrgentReviewBasket(basket);
        String token = cr02_tokenOfARefusal(rx);
        prescriptionService.signPrescription(rx.getId(), cr01_urgent("Crise, seul sur place", token), Locale.ENGLISH);
        return rx;
    }

    /** Nobody else: the signer is told so, in its own words, and the review stays open. */
    @Test
    void review_withNoOtherReviewerTheItemSaysSoAndTheReviewStaysOpen() {
        UUID user = UUID.randomUUID();
        com.example.hms.service.InBasketService basket = mock(com.example.hms.service.InBasketService.class);
        com.example.hms.model.User self = new com.example.hms.model.User();
        self.setId(user);
        when(urhaRepository.findLiveUsersAtHospitalWithRoleCodes(any(), any())).thenReturn(List.of(self));

        Prescription rx = review_signUrgently(user, basket);

        verify(basket).createItemInNewTransaction(org.mockito.ArgumentMatchers.argThat(item ->
            user.equals(item.getRecipientUserId())
                && "prescription.urgentException.noSecondPerson.inBasketBody".equals(item.getBodyKey())));
        assertThat(rx.getPediatricDoseReviewedAt()).isNull();
    }

    /** Every physician role that may record the review is asked, as the review's own check admits them. */
    @Test
    void review_thePhysiciansAskedAreThoseWhoMayRecordIt() {
        UUID user = UUID.randomUUID();
        com.example.hms.service.InBasketService basket = mock(com.example.hms.service.InBasketService.class);
        com.example.hms.model.User surgeon = new com.example.hms.model.User();
        surgeon.setId(UUID.randomUUID());
        when(urhaRepository.findLiveUsersAtHospitalWithRoleCodes(any(), any())).thenAnswer(inv -> {
            java.util.Set<String> codes = inv.getArgument(1);
            return codes.containsAll(java.util.Set.of("ROLE_DOCTOR", "ROLE_PHYSICIAN", "ROLE_SURGEON"))
                ? List.of(surgeon) : List.of();
        });

        review_signUrgently(user, basket);

        verify(basket).createItemInNewTransaction(org.mockito.ArgumentMatchers.argThat(item ->
            surgeon.getId().equals(item.getRecipientUserId())
                && "prescription.urgentException.inBasketBody".equals(item.getBodyKey())));
    }

    @Test
    void review_oneRecipientsFailureDoesNotCostTheOthersTheirs() {
        UUID user = UUID.randomUUID();
        com.example.hms.service.InBasketService basket = mock(com.example.hms.service.InBasketService.class);
        com.example.hms.model.User one = new com.example.hms.model.User();
        one.setId(UUID.randomUUID());
        com.example.hms.model.User two = new com.example.hms.model.User();
        two.setId(UUID.randomUUID());
        when(urhaRepository.findLiveUsersAtHospitalWithRoleCodes(any(), any())).thenReturn(List.of(one, two));
        when(basket.createItemInNewTransaction(any())).thenThrow(new IllegalStateException("boom"))
            .thenReturn(null);

        review_signUrgently(user, basket);

        verify(basket, org.mockito.Mockito.times(2)).createItemInNewTransaction(any());
    }

    @Test
    void review_recordingTheReviewClosesTheOthersItems() {
        UUID prescriber = UUID.randomUUID();
        UUID pharmacist = UUID.randomUUID();
        Prescription rx = signablePrescription(prescriber);
        rx.setStatus(com.example.hms.enums.PrescriptionStatus.SIGNED);
        rx.setPediatricDoseReviewRequired(true);
        rx.setPediatricDoseUrgentExceptionAt(java.time.LocalDateTime.now());
        UUID hospital = rx.getHospital().getId();
        UUID id = rx.getId();
        com.example.hms.service.InBasketService basket = mock(com.example.hms.service.InBasketService.class);
        prescriptionService.setUrgentReviewBasket(basket);
        com.example.hms.repository.UserRepository users = mock(com.example.hms.repository.UserRepository.class);
        prescriptionService.setDoseReviewUsers(users);
        com.example.hms.model.User reviewer = new com.example.hms.model.User();
        reviewer.setId(pharmacist);
        when(users.findById(pharmacist)).thenReturn(Optional.of(reviewer));
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospital);
        when(roleValidator.getCurrentUserId()).thenReturn(pharmacist);
        when(roleValidator.hasAnyAuthority("PHARMACIST", "PHARMACY_VERIFIER", "SUPER_ADMIN")).thenReturn(true);
        when(prescriptionRepository.findByIdAndHospitalIdForUpdate(id, hospital)).thenReturn(Optional.of(rx));
        cr02_mapsTheSave();

        prescriptionService.recordPediatricDoseReview(id, "Dose checked against the weight", Locale.ENGLISH);

        assertThat(rx.getPediatricDoseReviewedAt()).isNotNull();
        verify(basket).removeOpenItemsForReference(id, "PRESCRIPTION_URGENT_DOSE_EXCEPTION");
    }

    /** An order already reviewed: the urgent box stamps nothing and files nothing. */
    @Test
    void review_anOrderAlreadyReviewedGetsNoStampAndNoItem() {
        UUID user = UUID.randomUUID();
        Prescription rx = cr01_childOrder(user, paed_aboveLimit("paedAbove:singleDose:900.0:500"));
        com.example.hms.model.User pharmacist = new com.example.hms.model.User();
        pharmacist.setId(UUID.randomUUID());
        rx.setPediatricDoseReviewedAt(java.time.LocalDateTime.now());
        rx.setPediatricDoseReviewedBy(pharmacist);
        cr02_mapsTheSave();
        com.example.hms.service.InBasketService basket = mock(com.example.hms.service.InBasketService.class);
        prescriptionService.setUrgentReviewBasket(basket);
        String token = cr02_tokenOfARefusal(rx);

        prescriptionService.signPrescription(rx.getId(), cr01_urgent("Crise, seul sur place", token), Locale.ENGLISH);

        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.SIGNED);
        assertThat(rx.getPediatricDoseUrgentExceptionAt()).isNull();
        verify(basket, never()).createItemInNewTransaction(any());
    }

    /* ── The reason given at a signature, on a later edit ───────────────────────────────── */

    private Prescription reason_signedOrder(UUID id, String reason) {
        Prescription existing = cr01_editable(id, "PO");
        existing.setStatus(com.example.hms.enums.PrescriptionStatus.PENDING_CLARIFICATION);
        existing.setDosage(TEST_DOSAGE);
        existing.setFrequency(TEST_FREQUENCY);
        existing.setSignedAt(java.time.LocalDateTime.now());
        existing.setOverrideReason(reason);
        return existing;
    }

    /** A note with no override, on an order signed as an urgent exception: the reason stays. */
    @Test
    void reason_aNoteOnlyEditKeepsTheSignaturesReason() {
        UUID id = UUID.randomUUID();
        Prescription existing = reason_signedOrder(id, "Sepsis, personne sur place");
        existing.setPediatricDoseReviewRequired(true);
        existing.setPediatricDoseUrgentExceptionAt(java.time.LocalDateTime.now());
        PrescriptionRequestDTO noteOnly = buildRequest();
        noteOnly.setNotes("Please call the ward");

        prescriptionService.updatePrescription(id, noteOnly, Locale.ENGLISH);

        assertThat(existing.getOverrideReason()).isEqualTo("Sepsis, personne sur place");
    }

    /** The edit passes a critical stop with its own reason: both are readable. */
    @Test
    void reason_anEditsOwnReasonSitsBesideTheSignaturesAndNeverReplacesIt() {
        UUID id = UUID.randomUUID();
        Prescription existing = reason_signedOrder(id, "Sepsis, personne sur place");
        existing.setPediatricDoseUrgentExceptionAt(java.time.LocalDateTime.now());
        cr02_findings(paed_aboveLimit("paedAbove:singleDose:900.0:500"));
        PrescriptionRequestDTO noteOnly = buildRequest();
        noteOnly.setForceOverride(true);
        noteOnly.setOverrideReason("Toujours au-dessus");

        prescriptionService.updatePrescription(id, noteOnly, Locale.ENGLISH);

        assertThat(existing.getOverrideReason()).startsWith("Sepsis, personne sur place").endsWith("Toujours au-dessus");
    }

    /** When both do not fit, the signature's reason is the one kept whole. */
    @Test
    void reason_whenBothDoNotFitTheSignaturesIsKeptWhole() {
        UUID id = UUID.randomUUID();
        String signed = "s".repeat(1000);
        Prescription existing = reason_signedOrder(id, signed);
        cr02_findings(paed_aboveLimit("paedAbove:singleDose:900.0:500"));
        PrescriptionRequestDTO noteOnly = buildRequest();
        noteOnly.setForceOverride(true);
        noteOnly.setOverrideReason("Une raison assez longue pour ne pas tenir a cote");

        prescriptionService.updatePrescription(id, noteOnly, Locale.ENGLISH);

        assertThat(existing.getOverrideReason()).isEqualTo(signed);
    }

    /** An edit of what is ordered may end it, and the audit says why, with no value and no text. */
    @Test
    void reason_anEditOfWhatIsOrderedEndsItAndTheAuditSaysWhy() {
        UUID id = UUID.randomUUID();
        Prescription existing = reason_signedOrder(id, "Sepsis, personne sur place");
        existing.setDosage("900 mg");
        existing.setPediatricDoseUrgentExceptionAt(java.time.LocalDateTime.now());

        prescriptionService.updatePrescription(id, buildRequest(), Locale.ENGLISH);

        assertThat(existing.getOverrideReason()).isNull();
        assertThat(existing.getPediatricDoseUrgentExceptionAt()).isNull();
        verify(auditEventLogService).logEvent(org.mockito.ArgumentMatchers.argThat(e ->
            "Signature exception ended: what is ordered was changed".equals(e.getEventDescription())
                && String.valueOf(e.getDetails()).contains("\"changed\":\"dosage\"")
                && String.valueOf(e.getDetails()).contains("\"urgent\":true")
                && !String.valueOf(e.getDetails()).contains("Sepsis")
                && !withoutRandomIds(e.getDetails()).contains("900")));
    }

    /** A draft has no signature's reason: an edit still drops a stale override, as it did. */
    @Test
    void reason_aDraftsStaleReasonIsStillDropped() {
        UUID id = UUID.randomUUID();
        Prescription existing = cr01_editable(id, "PO");
        existing.setOverrideReason("Stale");

        prescriptionService.updatePrescription(id, buildRequest(), Locale.ENGLISH);

        assertThat(existing.getOverrideReason()).isNull();
        verify(auditEventLogService, never()).logEvent(org.mockito.ArgumentMatchers.argThat(e ->
            "Signature exception ended: what is ordered was changed".equals(e.getEventDescription())));
    }

    /* ── Policy 4 (2026-11-10, pending clinical approval): the prescriber's review of an allergy conflict ── */

    /** A signed amoxicillin order at its hospital, a SEVERE penicillin allergy on record, the re-check wired. */
    private Prescription policy4_conflictingOrder(UUID callerUserId) {
        Prescription rx = signablePrescription(UUID.randomUUID());
        rx.setStatus(com.example.hms.enums.PrescriptionStatus.SIGNED);
        UUID rxHospitalId = rx.getHospital().getId();
        PatientAllergy allergy = policy3_allergy("Pénicilline");
        allergy.setSeverity(com.example.hms.enums.AllergySeverity.SEVERE);
        lenient().when(patientAllergyRepository.findByPatient_Id(rx.getPatient().getId())).thenReturn(List.of(allergy));
        lenient().when(roleValidator.requireActiveHospitalId()).thenReturn(rxHospitalId);
        lenient().when(roleValidator.getCurrentUserId()).thenReturn(callerUserId);
        lenient().when(prescriptionRepository.findByIdAndHospitalIdForUpdate(rx.getId(), rxHospitalId)).thenReturn(Optional.of(rx));
        lenient().when(prescriptionRepository.save(any(Prescription.class))).thenAnswer(i -> i.getArgument(0));
        prescriptionService.setAllergyRecheck(
            new com.example.hms.service.allergy.CurrentAllergyRecheck(patientAllergyRepository, null, null));
        com.example.hms.repository.UserRepository users = mock(com.example.hms.repository.UserRepository.class);
        User caller = new User();
        caller.setId(callerUserId);
        lenient().when(users.findById(callerUserId)).thenReturn(Optional.of(caller));
        prescriptionService.setDoseReviewUsers(users);
        return rx;
    }

    private com.example.hms.payload.dto.prescription.AllergyConflictReviewRequestDTO policy4_review(
            com.example.hms.enums.AllergyReviewDecision decision, String plan, String rationale, String token) {
        return com.example.hms.payload.dto.prescription.AllergyConflictReviewRequestDTO.builder()
            .decision(decision).plan(plan).rationale(rationale).allergyToken(token).build();
    }

    private String policy4_currentToken(Prescription rx) {
        return new com.example.hms.service.allergy.CurrentAllergyRecheck(patientAllergyRepository, null, null)
            .currentConflict(rx).orElseThrow().reviewToken();
    }

    @Test
    void policy4_aSigningPhysicianOfTheOrdersHospitalReviewsAndTheGatesPassUnderIt() {
        UUID doctorUserId = UUID.randomUUID();
        Prescription rx = policy4_conflictingOrder(doctorUserId);
        when(roleValidator.isSigningPhysician(doctorUserId, rx.getHospital().getId())).thenReturn(true);
        InBasketService notices = mock(InBasketService.class);
        prescriptionService.setUrgentReviewBasket(notices);

        var answer = prescriptionService.reviewAllergyConflict(rx.getId(), policy4_review(
            com.example.hms.enums.AllergyReviewDecision.CONTINUE, "Observe 30 min after each dose",
            "  Reaction was a rash in 2019; graded challenge tolerated  ", policy4_currentToken(rx)));

        assertThat(rx.getAllergyReviewDecision()).isEqualTo(com.example.hms.enums.AllergyReviewDecision.CONTINUE);
        assertThat(rx.getAllergyReviewRationale()).isEqualTo("Reaction was a rash in 2019; graded challenge tolerated");
        assertThat(rx.getAllergyReviewPlan()).isEqualTo("Observe 30 min after each dose");
        assertThat(rx.getAllergyReviewedBy().getId()).isEqualTo(doctorUserId);
        assertThat(rx.getAllergyReviewedAt()).isNotNull();
        assertThat(answer.isReviewCurrent()).isTrue();
        verify(notices).removeAllItemsForReference(rx.getId(),
            com.example.hms.service.allergy.CurrentAllergyRecheck.NOTICE_REFERENCE_TYPE);
        verify(auditEventLogService).logEvent(org.mockito.ArgumentMatchers.argThat(e ->
            e.getEventType() == com.example.hms.enums.AuditEventType.PRESCRIPTION_ALLERGY_REVIEWED
                && doctorUserId.equals(e.getUserId())
                && String.valueOf(e.getDetails()).contains("\"decision\":\"CONTINUE\"")
                && !String.valueOf(e.getDetails()).contains("graded challenge")));
        // Every gate passes under it, with no reason from anybody.
        var gates = new com.example.hms.service.allergy.CurrentAllergyRecheck(patientAllergyRepository, null, null);
        for (var gate : com.example.hms.service.allergy.CurrentAllergyRecheck.Gate.values()) {
            assertThat(gates.requirePrescriberReview(gate, rx, rx.getMedicationName())).isNotNull();
        }
    }

    @Test
    void policy4_aStopIsRecordedAndEveryGateRefusesTheOrder() {
        UUID doctorUserId = UUID.randomUUID();
        Prescription rx = policy4_conflictingOrder(doctorUserId);
        when(roleValidator.isSigningPhysician(doctorUserId, rx.getHospital().getId())).thenReturn(true);

        prescriptionService.reviewAllergyConflict(rx.getId(), policy4_review(
            com.example.hms.enums.AllergyReviewDecision.STOP, "ignored", "Anaphylaxis risk; switch to a macrolide",
            policy4_currentToken(rx)));

        assertThat(rx.getAllergyReviewDecision()).isEqualTo(com.example.hms.enums.AllergyReviewDecision.STOP);
        assertThat(rx.getAllergyReviewPlan()).as("a STOP sets no plan").isNull();
        assertThat(rx.getStatus().isWithdrawn()).isTrue();
        assertThat(rx.getStatus().isInForce()).isFalse();
        assertThat(com.example.hms.service.emar.MarOrderStanding.stands(rx.getStatus())).isFalse();
        verify(auditEventLogService).logEvent(org.mockito.ArgumentMatchers.argThat(e ->
            e.getEventType() == com.example.hms.enums.AuditEventType.PRESCRIPTION_DISCONTINUED
                && doctorUserId.equals(e.getUserId())
                && String.valueOf(e.getDetails()).contains("\"byPrescriber\":false")));
        assertThat(rx.allowsRefill()).isFalse();
        var gates = new com.example.hms.service.allergy.CurrentAllergyRecheck(patientAllergyRepository, null, null);
        for (var gate : com.example.hms.service.allergy.CurrentAllergyRecheck.Gate.values()) {
            assertThatThrownBy(() -> gates.requirePrescriberReview(gate, rx, rx.getMedicationName()))
                .isInstanceOf(com.example.hms.cdshooks.CdsCriticalBlockException.class)
                .hasFieldOrPropertyWithValue("field", com.example.hms.service.allergy.CurrentAllergyRecheck.HOLD_FIELD);
        }
    }

    @Test
    void policy4_aNurseOrAPharmacistWithoutPrescribingAuthorityCannotReview() {
        UUID nurseUserId = UUID.randomUUID();
        Prescription rx = policy4_conflictingOrder(nurseUserId);
        lenient().when(roleValidator.isSigningPhysician(nurseUserId, rx.getHospital().getId())).thenReturn(false);
        lenient().when(roleValidator.hasAnyAuthority(any(String[].class))).thenReturn(true);
        UUID rxId = rx.getId();
        var request = policy4_review(com.example.hms.enums.AllergyReviewDecision.CONTINUE, "Observe",
            "Seen by the nurse", policy4_currentToken(rx));

        assertThatThrownBy(() -> prescriptionService.reviewAllergyConflict(rxId, request))
            .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
        // The order's own drafter (a nurse or a midwife) is no reviewer either: her draft is signed by a doctor.
        rx.getStaff().getUser().setId(nurseUserId);
        when(roleValidator.draftsForPhysicianSignature(nurseUserId, rx.getHospital().getId())).thenReturn(true);
        assertThatThrownBy(() -> prescriptionService.reviewAllergyConflict(rxId, request))
            .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
        assertThat(rx.getAllergyReviewDecision()).isNull();
        verify(prescriptionRepository, never()).save(any());
    }

    @Test
    void policy4_aContinueRationaleShorterThanTenCharactersIsRefused() {
        // QA r81 D4108 class: « ok » does not justify continuing despite an allergy.
        UUID doctorUserId = UUID.randomUUID();
        Prescription rx = policy4_conflictingOrder(doctorUserId);
        UUID rxId = rx.getId();
        String token = policy4_currentToken(rx);

        assertThatThrownBy(() -> prescriptionService.reviewAllergyConflict(rxId, policy4_review(
                com.example.hms.enums.AllergyReviewDecision.CONTINUE, "Observe 30 min", "ok", token)))
            .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class, e -> {
                assertThat(e.getField()).isEqualTo("rationale");
                assertThat(e.getMessageKey()).isEqualTo("clinical.override.reasonMin");
            });
        assertThat(rx.getAllergyReviewDecision()).isNull();
        verify(prescriptionRepository, never()).save(any());
    }

    @Test
    void policy4_theReviewNeedsADecisionARationaleAndForContinueAPlan() {
        UUID doctorUserId = UUID.randomUUID();
        Prescription rx = policy4_conflictingOrder(doctorUserId);
        UUID rxId = rx.getId();
        String token = policy4_currentToken(rx);

        assertThatThrownBy(() -> prescriptionService.reviewAllergyConflict(rxId, policy4_review(null, "p", "r", token)))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class).hasFieldOrPropertyWithValue("field", "decision");
        assertThatThrownBy(() -> prescriptionService.reviewAllergyConflict(rxId, policy4_review(
                com.example.hms.enums.AllergyReviewDecision.STOP, null, "   ", token)))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class).hasFieldOrPropertyWithValue("field", "rationale");
        assertThatThrownBy(() -> prescriptionService.reviewAllergyConflict(rxId, policy4_review(
                com.example.hms.enums.AllergyReviewDecision.CONTINUE, " ", "Tolerated before", token)))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class).hasFieldOrPropertyWithValue("field", "plan");
        assertThat(rx.getAllergyReviewDecision()).isNull();
    }

    @Test
    void policy4_aReviewOfAConflictThatChangedSinceItWasShownIsRefused() {
        UUID doctorUserId = UUID.randomUUID();
        Prescription rx = policy4_conflictingOrder(doctorUserId);
        when(roleValidator.isSigningPhysician(doctorUserId, rx.getHospital().getId())).thenReturn(true);
        String shown = policy4_currentToken(rx);
        rx.setDosage("1 g");
        UUID rxId = rx.getId();

        assertThatThrownBy(() -> prescriptionService.reviewAllergyConflict(rxId, policy4_review(
                com.example.hms.enums.AllergyReviewDecision.CONTINUE, "Observe", "Tolerated before", shown)))
            .isInstanceOfSatisfying(com.example.hms.cdshooks.CdsCriticalBlockException.class, ex -> {
                assertThat(ex.getField()).isEqualTo("allergyToken");
                assertThat(ex.getCards()).hasSize(1);
            });
        assertThat(rx.getAllergyReviewDecision()).isNull();
    }

    @Test
    void policy4_anOrderOfAnotherHospitalOrADraftIsNotReviewedHere() {
        UUID doctorUserId = UUID.randomUUID();
        Prescription rx = policy4_conflictingOrder(doctorUserId);
        when(roleValidator.isSigningPhysician(doctorUserId, rx.getHospital().getId())).thenReturn(true);
        String token = policy4_currentToken(rx);
        UUID rxId = rx.getId();
        var request = policy4_review(com.example.hms.enums.AllergyReviewDecision.CONTINUE, "Observe", "Tolerated before without reaction", token);

        rx.setStatus(com.example.hms.enums.PrescriptionStatus.DRAFT);
        assertThatThrownBy(() -> prescriptionService.reviewAllergyConflict(rxId, request))
            .isInstanceOf(BusinessException.class).extracting("messageKey").isEqualTo("allergy.review.wrongStatus");

        // A shared patient's order elsewhere: the acting hospital's lock never finds it.
        UUID elsewhere = UUID.randomUUID();
        when(roleValidator.requireActiveHospitalId()).thenReturn(elsewhere);
        when(prescriptionRepository.findByIdAndHospitalIdForUpdate(rxId, elsewhere)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> prescriptionService.reviewAllergyConflict(rxId, request))
            .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
        assertThat(rx.getAllergyReviewDecision()).isNull();
    }

    /** Review of #1110 (P1): the signing acknowledgement answers the WHOLE conflict it was shown, not its worst allergy. */
    @Test
    void policy4_aLessSevereAllergyAddedBeforeTheRetryVoidsTheSigningAcknowledgement() {
        UUID prescriberUserId = UUID.randomUUID();
        PatientAllergy shown = policy3_allergy("Pénicilline");
        shown.setSeverity(com.example.hms.enums.AllergySeverity.LIFE_THREATENING);
        Prescription rx = policy3_acknowledgedAtCreation(prescriberUserId, shown);
        prescriptionService.setAllergyRecheck(
            new com.example.hms.service.allergy.CurrentAllergyRecheck(patientAllergyRepository, null, null));
        String token = policy3_tokenOfARefusal(rx);
        PatientAllergy added = policy3_allergy("Amoxicilline");
        added.setSeverity(com.example.hms.enums.AllergySeverity.MILD);
        when(patientAllergyRepository.findByPatient_Id(rx.getPatient().getId())).thenReturn(List.of(shown, added));
        UUID rxId = rx.getId();
        com.example.hms.payload.dto.SignPrescriptionRequestDTO retry =
            com.example.hms.payload.dto.SignPrescriptionRequestDTO.builder()
                .allergyOverrideReason("Tolerated amoxicillin last year").doseExceptionToken(token).build();

        assertThatThrownBy(() -> prescriptionService.signPrescription(rxId, retry, Locale.ENGLISH))
            .isInstanceOfSatisfying(com.example.hms.cdshooks.CdsCriticalBlockException.class, ex ->
                assertThat(ex.getField()).isEqualTo("allergyOverrideReason"));
        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.DRAFT);
        assertThat(rx.getAllergyReviewDecision()).isNull();
    }

    /** Review of #1110 (P1): an allergy recorded during the re-authentication is never released by the signature. */
    @Test
    void policy4_anAllergyRecordedDuringTheReauthenticationStaysHeldAtTheGates() {
        UUID prescriberUserId = UUID.randomUUID();
        PatientAllergy shown = policy3_allergy("Pénicilline");
        shown.setSeverity(com.example.hms.enums.AllergySeverity.SEVERE);
        Prescription rx = policy3_acknowledgedAtCreation(prescriberUserId, shown);
        var gates = new com.example.hms.service.allergy.CurrentAllergyRecheck(patientAllergyRepository, null, null);
        prescriptionService.setAllergyRecheck(gates);
        String token = policy3_tokenOfARefusal(rx);
        PatientAllergy added = policy3_allergy("Amoxicilline");
        added.setSeverity(com.example.hms.enums.AllergySeverity.MILD);
        when(controlledResolver.isControlled(rx)).thenReturn(true);
        when(prescriberReauthentication.requireForControlledSigning(any(), any(), any(), any())).thenAnswer(inv -> {
            // Another user records an allergy while the prescriber re-authenticates.
            when(patientAllergyRepository.findByPatient_Id(rx.getPatient().getId())).thenReturn(List.of(shown, added));
            return new PrescriberReauthenticationService.Verified("TOTP", java.time.LocalDateTime.now());
        });

        prescriptionService.signPrescription(rx.getId(),
            com.example.hms.payload.dto.SignPrescriptionRequestDTO.builder()
                .allergyOverrideReason("Tolerated penicillin since").doseExceptionToken(token).build(),
            Locale.ENGLISH);

        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.SIGNED);
        assertThat(rx.getAllergyReviewDecision()).as("no review of a conflict the signer never saw").isNull();
        for (var gate : com.example.hms.service.allergy.CurrentAllergyRecheck.Gate.values()) {
            assertThatThrownBy(() -> gates.requirePrescriberReview(gate, rx, rx.getMedicationName()))
                .isInstanceOf(com.example.hms.cdshooks.CdsCriticalBlockException.class)
                .hasFieldOrPropertyWithValue("field", com.example.hms.service.allergy.CurrentAllergyRecheck.HOLD_FIELD);
        }
    }

    @Test
    void policy4_theSignersOwnAcknowledgementAtTheSignatureIsTheReviewOfThatConflict() {
        UUID prescriberUserId = UUID.randomUUID();
        PatientAllergy allergy = policy3_allergy("Pénicilline");
        allergy.setSeverity(com.example.hms.enums.AllergySeverity.SEVERE);
        Prescription rx = policy3_acknowledgedAtCreation(prescriberUserId, allergy);
        prescriptionService.setAllergyRecheck(
            new com.example.hms.service.allergy.CurrentAllergyRecheck(patientAllergyRepository, null, null));
        String token = policy3_tokenOfARefusal(rx);

        prescriptionService.signPrescription(rx.getId(),
            com.example.hms.payload.dto.SignPrescriptionRequestDTO.builder()
                .allergyOverrideReason("Tolerated amoxicillin in 2025, documented").doseExceptionToken(token).build(),
            Locale.FRENCH);

        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.SIGNED);
        assertThat(rx.getAllergyReviewDecision()).isEqualTo(com.example.hms.enums.AllergyReviewDecision.CONTINUE);
        assertThat(rx.getAllergyReviewedBy().getId()).isEqualTo(prescriberUserId);
        assertThat(rx.getAllergyReviewToken()).isEqualTo(policy4_currentToken(rx));
        // A new allergy recorded after the signature holds the order again.
        PatientAllergy later = policy3_allergy("Céphalosporines");
        when(patientAllergyRepository.findByPatient_Id(rx.getPatient().getId())).thenReturn(List.of(allergy, later));
        var gates = new com.example.hms.service.allergy.CurrentAllergyRecheck(patientAllergyRepository, null, null);
        assertThatThrownBy(() -> gates.requirePrescriberReview(
                com.example.hms.service.allergy.CurrentAllergyRecheck.Gate.DISPENSE, rx, rx.getMedicationName()))
            .isInstanceOf(com.example.hms.cdshooks.CdsCriticalBlockException.class);
    }

    // ═══════════════ QA D2926 (r66): the refills a prescriber writes on an order ═══════════════

    private Prescription d2926_stubCreate(PrescriptionRequestDTO request) {
        UserRoleHospitalAssignment encounterAssignment = new UserRoleHospitalAssignment();
        encounterAssignment.setId(UUID.randomUUID());
        encounterAssignment.setHospital(encounter.getHospital());
        encounter.setAssignment(encounterAssignment);
        UUID currentUser = staff.getUser().getId();
        Prescription mappedEntity = mappedOrder();
        mappedEntity.setQuantity(java.math.BigDecimal.TEN);
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);
        when(prescriptionMapper.toEntity(request, patient, staff, encounter)).thenReturn(mappedEntity);
        org.mockito.Mockito.lenient().when(prescriptionRepository.save(mappedEntity)).thenReturn(mappedEntity);
        org.mockito.Mockito.lenient().when(prescriptionMapper.toResponseDTO(mappedEntity))
            .thenReturn(PrescriptionResponseDTO.builder().build());
        return mappedEntity;
    }

    @Test
    void d2926_anOrdinaryOrderIsCreatedWithItsWrittenRefills() {
        PrescriptionRequestDTO request = buildRequest();
        request.setRefillsAllowed(2);
        Prescription order = d2926_stubCreate(request);
        order.setRefillsAllowed(2);
        order.setRefillsRemaining(2);

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        verify(prescriptionRepository).save(order);
        assertThat(order.getRefillsAllowed()).isEqualTo(2);
        assertThat(order.getRefillsRemaining()).isEqualTo(2);
    }

    @Test
    void d2926_aControlledSubstanceNeverCarriesAWrittenRefill() {
        // Ticked by the prescriber.
        PrescriptionRequestDTO ticked = buildRequest();
        ticked.setRefillsAllowed(1);
        Prescription order = d2926_stubCreate(ticked);
        order.setControlledSubstance(true);
        order.setRefillsAllowed(1);

        assertThatThrownBy(() -> prescriptionService.createPrescription(ticked, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .extracting("field", "messageKey")
            .containsExactly("refillsAllowed", "prescription.refills.controlledRefused");
        verify(prescriptionRepository, never()).save(any());

        // Zero is not a refill: the same controlled order is not refused for it.
        order.setRefillsAllowed(0);
        prescriptionService.createPrescription(ticked, Locale.ENGLISH);
        verify(prescriptionRepository).save(order);
    }

    @Test
    void d2926_aDrugTheCatalogueMarksControlledNeverCarriesAWrittenRefill() {
        PrescriptionRequestDTO request = buildRequest();
        request.setQuantity(java.math.BigDecimal.TEN);
        request.setRefillsAllowed(2);
        request.setMedicationCode(null);
        request.setMedicationName("Morphine 10 mg");
        UUID catalogId = UUID.randomUUID();
        request.setMedicationCatalogItemId(catalogId);
        com.example.hms.model.medication.MedicationCatalogItem item =
            new com.example.hms.model.medication.MedicationCatalogItem();
        item.setCode("N02AA01");
        item.setControlled(true);
        item.setNameFr("Morphine");
        item.setGenericName("morphine");
        Prescription order = d2926_stubCreate(request);
        order.setRefillsAllowed(2);
        when(catalogRepo.findByIdAndHospital_Id(catalogId, hospitalId)).thenReturn(Optional.of(item));

        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .extracting("field", "messageKey")
            .containsExactly("refillsAllowed", "prescription.refills.controlledRefused");
        verify(prescriptionRepository, never()).save(any());
    }

    private Prescription d2926_stubEdit(UUID prescriptionId) {
        Prescription existing = new Prescription();
        existing.setId(prescriptionId);
        UserRoleHospitalAssignment staffAssignment = new UserRoleHospitalAssignment();
        staffAssignment.setId(UUID.randomUUID());
        staffAssignment.setHospital(encounter.getHospital());
        staff.setAssignment(staffAssignment);
        UUID currentUser = staff.getUser().getId();
        when(prescriptionRepository.findByIdForUpdate(prescriptionId)).thenReturn(Optional.of(existing));
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);
        org.mockito.Mockito.lenient().when(prescriptionRepository.save(existing)).thenReturn(existing);
        org.mockito.Mockito.lenient().when(prescriptionMapper.toResponseDTO(existing))
            .thenReturn(PrescriptionResponseDTO.builder().id(prescriptionId).build());
        return existing;
    }

    @Test
    void d2926_anEditOfAnUnsignedOrderRewritesItsRefills() {
        UUID prescriptionId = UUID.randomUUID();
        Prescription existing = d2926_stubEdit(prescriptionId);
        existing.setRefillsAllowed(1);
        existing.setRefillsRemaining(1);
        PrescriptionRequestDTO request = buildRequest();
        request.setRefillsAllowed(3);

        prescriptionService.updatePrescription(prescriptionId, request, Locale.ENGLISH);

        assertThat(existing.getRefillsAllowed()).isEqualTo(3);
        assertThat(existing.getRefillsRemaining()).as("all of them remain: none was released yet").isEqualTo(3);

        // Null keeps what is stored.
        request.setRefillsAllowed(null);
        prescriptionService.updatePrescription(prescriptionId, request, Locale.ENGLISH);
        assertThat(existing.getRefillsAllowed()).isEqualTo(3);
    }

    @Test
    void d2926_theRefillsOfASignedOrderAreNotRewrittenByAnEdit() {
        UUID prescriptionId = UUID.randomUUID();
        Prescription existing = d2926_stubEdit(prescriptionId);
        existing.setRefillsAllowed(1);
        existing.setRefillsRemaining(0);
        existing.setSignedAt(java.time.LocalDateTime.now());
        PrescriptionRequestDTO request = buildRequest();
        request.setRefillsAllowed(5);

        assertThatThrownBy(() -> prescriptionService.updatePrescription(prescriptionId, request, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .extracting("field", "messageKey")
            .containsExactly("refillsAllowed", "prescription.refills.lockedOnceSigned");
        assertThat(existing.getRefillsAllowed()).isEqualTo(1);
        assertThat(existing.getRefillsRemaining()).as("a used refill is not given back").isZero();

        // The form echoing the stored number changes nothing and is not refused.
        request.setRefillsAllowed(1);
        prescriptionService.updatePrescription(prescriptionId, request, Locale.ENGLISH);
        assertThat(existing.getRefillsRemaining()).isZero();
    }

    @Test
    void d2926_anEditThatMakesTheOrderControlledRefusesItsRefills() {
        UUID prescriptionId = UUID.randomUUID();
        Prescription existing = d2926_stubEdit(prescriptionId);
        existing.setRefillsAllowed(2);
        existing.setRefillsRemaining(2);
        existing.setQuantity(java.math.BigDecimal.TEN);
        // The prescriber ticks « stupéfiant » on a draft that carries refills (the mapper sets the flag).
        existing.setControlledSubstance(true);
        PrescriptionRequestDTO request = buildRequest();

        assertThatThrownBy(() -> prescriptionService.updatePrescription(prescriptionId, request, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .extracting("messageKey").isEqualTo("prescription.refills.controlledRefused");
        verify(prescriptionRepository, never()).save(any());
    }

    // ── Owner decision 2026-12-24: the name states one strength, the catalogue item another ──

    /** The strength alert as the rule builds it: a hard stop, told from the others by its uuid. */
    private static com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard strengthAlert() {
        return new com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard(
            "The name states 1000 mg, the catalogue item 500 mg", null,
            com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard.Indicator.CRITICAL,
            new com.example.hms.cdshooks.dto.CdsHookDtos.Source("HMS Strength Check", null, null),
            null, null, null, com.example.hms.cdshooks.rules.OrderedStrengthAgreementRule.CARD_UUID_PREFIX + "1",
            Boolean.TRUE);
    }

    private com.example.hms.model.medication.MedicationCatalogItem paracetamol500(boolean controlled) {
        com.example.hms.model.medication.MedicationCatalogItem item = catalogItem("Paracétamol", controlled);
        item.setStrength("500");
        item.setStrengthUnit("mg");
        return item;
    }

    private void catalogueHolds(com.example.hms.model.medication.MedicationCatalogItem... items) {
        when(catalogRepo.findByHospital_IdAndActiveTrue(eq(hospitalId), any()))
            .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(items)));
    }

    @Test
    void strengthConflict_theSignatureIsRefusedOnTheServerBeforeAnyReAuthentication() {
        UUID prescriberUserId = UUID.randomUUID();
        Prescription rx = signablePrescription(prescriberUserId);
        when(prescriptionRepository.findById(rx.getId())).thenReturn(java.util.Optional.of(rx));
        when(roleValidator.requireActiveHospitalId()).thenReturn(rx.getHospital().getId());
        when(roleValidator.getCurrentUserId()).thenReturn(prescriberUserId);
        when(cdsRuleEngine.evaluateProposedPrescription(any(), any(), any(com.example.hms.cdshooks.rules.CdsRuleEngine.ProposedOrder.class)))
            .thenReturn(List.of(strengthAlert()));

        assertThatThrownBy(() -> prescriptionService.signPrescription(rx.getId(), null, Locale.ENGLISH))
            .isInstanceOfSatisfying(com.example.hms.cdshooks.CdsCriticalBlockException.class, ex -> {
                // Its own reason, not the absolute maximum's.
                assertThat(ex.getMessage()).contains("two different strengths").contains("1000 mg").contains("500 mg")
                    .doesNotContain("absolute maximum");
                assertThat(ex.getCards()).anyMatch(com.example.hms.cdshooks.rules.OrderedStrengthAgreementRule::isCard);
            });
        assertThat(rx.getSignatureValue()).isNull();
        assertThat(rx.getStatus()).isEqualTo(com.example.hms.enums.PrescriptionStatus.DRAFT);
        verify(prescriberReauthentication, never()).requireForControlledSigning(any(), any(), any(), any());
        verify(prescriptionRepository, never()).save(any());
    }

    /** Review of #1814 (QA R117 RT-K): a renewal's approval reads a hard stop through the signature's gate, message included. */
    @Test
    void rtk_aRenewalIsRefusedAHardStopWithTheSignaturesOwnMessage() {
        Prescription rx = signablePrescription(UUID.randomUUID());
        when(cdsRuleEngine.evaluateProposedPrescription(any(), any(), any(com.example.hms.cdshooks.rules.CdsRuleEngine.ProposedOrder.class)))
            .thenReturn(List.of(strengthAlert()));

        assertThatThrownBy(() -> prescriptionService.holdsAtSignatureOfSavedOrder(rx, UUID.randomUUID()))
            .isInstanceOfSatisfying(com.example.hms.cdshooks.CdsCriticalBlockException.class, ex ->
                assertThat(ex.getMessage()).contains("two different strengths").doesNotContain("absolute maximum"));
    }

    /** Review of #1814: what a signature holds by a card's flags, whatever its colour, a renewal's approval is handed too. */
    @Test
    void rtk_theHoldsOfASavedOrderAreTheSignaturesOwn() {
        UUID releaser = UUID.randomUUID();
        Prescription rx = signablePrescription(UUID.randomUUID());
        com.example.hms.cdshooks.dto.CdsHookDtos.Source source = new com.example.hms.cdshooks.dto.CdsHookDtos.Source("test", null, null);
        com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard held = new com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard(
            "Paracetamol above 4 g in 24 h", "detail", com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard.Indicator.WARNING,
            source, null, null, null, "held", null, null, Boolean.TRUE);
        com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard review = new com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard(
            "Dose to be reviewed", "detail", com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard.Indicator.WARNING,
            source, null, null, null, "review", null, Boolean.TRUE);
        when(cdsRuleEngine.evaluateProposedPrescription(any(), any(), any(com.example.hms.cdshooks.rules.CdsRuleEngine.ProposedOrder.class)))
            .thenReturn(List.of(held, review));

        PrescriptionService.SignatureHolds holds = prescriptionService.holdsAtSignatureOfSavedOrder(rx, releaser);
        assertThat(holds.cards()).filteredOn(com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard::needsReasonAtSignature).hasSize(1);
        assertThat(holds.doseReview()).as("no review recorded, and no key: the urgent exception is not admitted")
            .isEqualTo(PrescriptionService.DoseReview.OPEN);
        assertThat(PrescriptionServiceImpl.doseReviewState(rx, List.of(review.withExceptionKey("paed:1")), releaser))
            .isEqualTo(PrescriptionService.DoseReview.OPEN_URGENT_ADMITTED);

        com.example.hms.model.User reviewer = new com.example.hms.model.User();
        reviewer.setId(UUID.randomUUID());
        rx.setPediatricDoseReviewedAt(java.time.LocalDateTime.now());
        rx.setPediatricDoseReviewedBy(reviewer);
        assertThat(prescriptionService.holdsAtSignatureOfSavedOrder(rx, releaser).doseReview())
            .isEqualTo(PrescriptionService.DoseReview.RECORDED);
        assertThat(prescriptionService.holdsAtSignatureOfSavedOrder(rx, reviewer.getId()).doseReview())
            .as("two judgments: the reviewer is not also the one who releases").isEqualTo(PrescriptionService.DoseReview.RECORDED_BY_RELEASER);

        // An order carrying the requirement from its signature keeps it when no card explains it now.
        rx.setPediatricDoseReviewRequired(true);
        rx.setPediatricDoseReviewedAt(null);
        assertThat(PrescriptionServiceImpl.doseReviewState(rx, List.of(), releaser)).isEqualTo(PrescriptionService.DoseReview.OPEN);
        rx.setPediatricDoseReviewRequired(false);
        assertThat(PrescriptionServiceImpl.doseReviewState(rx, List.of(), releaser)).isEqualTo(PrescriptionService.DoseReview.NOT_NEEDED);
    }

    @Test
    void strengthConflict_noOverrideAndNoReasonSavesTheOrder() {
        PrescriptionRequestDTO request = buildRequest();
        request.setForceOverride(true);
        request.setOverrideReason("The prescriber insists on this strength");
        stubCreateContext(request, mappedOrder());
        when(cdsRuleEngine.evaluateProposedPrescription(any(), any(), any(com.example.hms.cdshooks.rules.CdsRuleEngine.ProposedOrder.class)))
            .thenReturn(List.of(strengthAlert()));

        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.cdshooks.CdsCriticalBlockException.class)
            .hasMessageContaining("two different strengths");
        verify(prescriptionRepository, never()).save(any());
    }

    @Test
    void strengthConflict_aTypedNameIsStillLinkedToTheOneItemItNamesSoTheAlertIsRaised() {
        PrescriptionRequestDTO request = buildRequest();
        request.setMedicationName("Paracétamol 1 g");
        com.example.hms.model.medication.MedicationCatalogItem tablet = paracetamol500(false);
        stubCreateContext(request, mappedOrder());
        catalogueHolds(tablet);

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isEqualTo(tablet.getId());
        verify(cdsRuleEngine).evaluateProposedPrescription(eq(patient), eq(hospitalId),
            org.mockito.ArgumentMatchers.argThat(o -> o.catalogItem() == tablet && !o.productAmbiguous()));
        verify(auditEventLogService, never()).logEvent(org.mockito.ArgumentMatchers.argThat(e ->
            e.getEventType() == com.example.hms.enums.AuditEventType.PRESCRIPTION_STRENGTH_CONFLICT_RESOLVED));
    }

    @Test
    void strengthConflict_theWayOutWritesTheOrderWithoutACatalogueItemAndIsAudited() {
        PrescriptionRequestDTO request = buildRequest();
        request.setMedicationName("Paracétamol 1 g");
        request.setStrengthConflictResolution("WITHOUT_CATALOGUE_ITEM");
        com.example.hms.model.medication.MedicationCatalogItem tablet = paracetamol500(false);
        // The form still holds the item the server linked on the first save, and its code.
        tablet.setCode("PARA500");
        request.setMedicationCatalogItemId(tablet.getId());
        request.setMedicationCode("PARA500");
        when(catalogRepo.findByIdAndHospital_Id(tablet.getId(), hospitalId)).thenReturn(Optional.of(tablet));
        stubCreateContext(request, mappedOrder());
        catalogueHolds(tablet);

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        // No link and no formulary code; the item is kept for the dose limits only, not as the ordered product.
        assertThat(request.getMedicationCatalogItemId()).isNull();
        assertThat(request.getMedicationCode()).isNull();
        verify(cdsRuleEngine).evaluateProposedPrescription(eq(patient), eq(hospitalId),
            org.mockito.ArgumentMatchers.argThat(o -> o.catalogItem() == tablet && o.productAmbiguous()));
        verify(auditEventLogService).logEvent(org.mockito.ArgumentMatchers.argThat(e ->
            e.getEventType() == com.example.hms.enums.AuditEventType.PRESCRIPTION_STRENGTH_CONFLICT_RESOLVED
                && e.getUserId().equals(staff.getUser().getId())
                && String.valueOf(e.getDetails()).contains("\"action\":\"WITHOUT_CATALOGUE_ITEM\"")
                && String.valueOf(e.getDetails()).contains("\"strengthInName\":\"1000 mg\"")
                && String.valueOf(e.getDetails()).contains("\"strengthOfCatalogItem\":\"500 mg\"")
                && !String.valueOf(e.getDetails()).contains("Parac")));
    }

    /** Review: two strengths of one medicine match the name; the audit names the item the alert was raised on. */
    @Test
    void strengthConflict_theWayOutIsAuditedAgainstTheItemThePrescriberWasShown() {
        PrescriptionRequestDTO request = buildRequest();
        request.setMedicationName("Paracétamol 1 g");
        request.setStrengthConflictResolution("WITHOUT_CATALOGUE_ITEM");
        com.example.hms.model.medication.MedicationCatalogItem shown = paracetamol500(false);
        com.example.hms.model.medication.MedicationCatalogItem other = catalogItem("Paracétamol", false);
        other.setStrength("1");
        other.setStrengthUnit("g");
        request.setMedicationCatalogItemId(shown.getId());
        request.setStrengthConflictItemId(shown.getId());
        when(catalogRepo.findByIdAndHospital_Id(shown.getId(), hospitalId)).thenReturn(Optional.of(shown));
        stubCreateContext(request, mappedOrder());
        // The search by name returns the other strength first, then the one shown.
        catalogueHolds(other, shown);

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isNull();
        verify(auditEventLogService).logEvent(org.mockito.ArgumentMatchers.argThat(e ->
            e.getEventType() == com.example.hms.enums.AuditEventType.PRESCRIPTION_STRENGTH_CONFLICT_RESOLVED
                && String.valueOf(e.getDetails()).contains("\"action\":\"WITHOUT_CATALOGUE_ITEM\"")
                && String.valueOf(e.getDetails()).contains("\"strengthInName\":\"1000 mg\"")
                && String.valueOf(e.getDetails()).contains("\"strengthOfCatalogItem\":\"500 mg\"")
                && String.valueOf(e.getDetails()).contains(shown.getId().toString())
                && !String.valueOf(e.getDetails()).contains(other.getId().toString())));
    }

    /** Review: the item the answer names is read at the acting hospital; another hospital's id is refused. */
    @Test
    void strengthConflict_anItemOfAnotherHospitalIsRefused() {
        PrescriptionRequestDTO request = buildRequest();
        request.setMedicationName("Paracétamol 1 g");
        request.setStrengthConflictResolution("WITHOUT_CATALOGUE_ITEM");
        UUID elsewhere = UUID.randomUUID();
        request.setStrengthConflictItemId(elsewhere);
        when(catalogRepo.findByIdAndHospital_Id(elsewhere, hospitalId)).thenReturn(Optional.empty());
        stubCreateContext(request, mappedOrder());
        catalogueHolds(paracetamol500(false));

        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
        verify(prescriptionRepository, never()).save(any());
        verify(auditEventLogService, never()).logEvent(org.mockito.ArgumentMatchers.argThat(e ->
            e.getEventType() == com.example.hms.enums.AuditEventType.PRESCRIPTION_STRENGTH_CONFLICT_RESOLVED));
    }

    @Test
    void strengthConflict_theWayOutUnlinksNothingWhenTheNameAndTheItemAgree() {
        PrescriptionRequestDTO request = buildRequest();
        request.setMedicationName("Paracétamol 500 mg");
        request.setStrengthConflictResolution("WITHOUT_CATALOGUE_ITEM");
        com.example.hms.model.medication.MedicationCatalogItem tablet = paracetamol500(false);
        stubCreateContext(request, mappedOrder());
        catalogueHolds(tablet);

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isEqualTo(tablet.getId());
        verify(auditEventLogService, never()).logEvent(org.mockito.ArgumentMatchers.argThat(e ->
            e.getEventType() == com.example.hms.enums.AuditEventType.PRESCRIPTION_STRENGTH_CONFLICT_RESOLVED));
    }

    @Test
    void strengthConflict_aControlledItemIsNeverLeftThroughTheWayOut() {
        PrescriptionRequestDTO request = buildRequest();
        request.setMedicationName("Paracétamol 1 g");
        request.setQuantity(java.math.BigDecimal.TEN);
        request.setStrengthConflictResolution("WITHOUT_CATALOGUE_ITEM");
        com.example.hms.model.medication.MedicationCatalogItem controlled = paracetamol500(true);
        Prescription mapped = mappedOrder();
        mapped.setQuantity(java.math.BigDecimal.TEN);
        stubCreateContext(request, mapped);
        catalogueHolds(controlled);

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        // Still linked: the engine raises the alert on it (and the service then refuses the save).
        assertThat(request.getMedicationCatalogItemId()).isEqualTo(controlled.getId());
        verify(cdsRuleEngine).evaluateProposedPrescription(eq(patient), eq(hospitalId),
            org.mockito.ArgumentMatchers.argThat(o -> o.catalogItem() == controlled && !o.productAmbiguous()));
    }

    @Test
    void strengthConflict_usingTheItemsStrengthIsAuditedWithBothStrengths() {
        PrescriptionRequestDTO request = buildRequest();
        com.example.hms.model.medication.MedicationCatalogItem tablet = paracetamol500(false);
        // The portal rewrote the name to the item and says what the alert was raised on.
        request.setMedicationName("Paracétamol 500 mg");
        request.setMedicationCatalogItemId(tablet.getId());
        request.setStrengthConflictResolution("USE_ITEM_STRENGTH");
        request.setStrengthConflictName("Paracétamol 1 g");
        request.setStrengthConflictItemId(tablet.getId());
        when(catalogRepo.findByIdAndHospital_Id(tablet.getId(), hospitalId)).thenReturn(Optional.of(tablet));
        stubCreateContext(request, mappedOrder());

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isEqualTo(tablet.getId());
        verify(auditEventLogService).logEvent(org.mockito.ArgumentMatchers.argThat(e ->
            e.getEventType() == com.example.hms.enums.AuditEventType.PRESCRIPTION_STRENGTH_CONFLICT_RESOLVED
                && String.valueOf(e.getDetails()).contains("\"action\":\"USE_ITEM_STRENGTH\"")
                && String.valueOf(e.getDetails()).contains("\"strengthInName\":\"1000 mg\"")
                && String.valueOf(e.getDetails()).contains("\"strengthOfCatalogItem\":\"500 mg\"")));
    }

    /** Review: "another item was chosen" is recorded when one was: linked, of this hospital, not the one shown. */
    @Test
    void strengthConflict_choosingAnotherItemIsAuditedWithTheItemChosen() {
        PrescriptionRequestDTO request = buildRequest();
        com.example.hms.model.medication.MedicationCatalogItem shown = paracetamol500(false);
        com.example.hms.model.medication.MedicationCatalogItem chosen = catalogItem("Paracétamol", false);
        chosen.setStrength("1");
        chosen.setStrengthUnit("g");
        request.setMedicationName("Paracétamol 1 g");
        request.setMedicationCatalogItemId(chosen.getId());
        request.setStrengthConflictResolution("CHOOSE_OTHER_ITEM");
        request.setStrengthConflictName("Paracétamol 1 g");
        request.setStrengthConflictItemId(shown.getId());
        when(catalogRepo.findByIdAndHospital_Id(shown.getId(), hospitalId)).thenReturn(Optional.of(shown));
        when(catalogRepo.findByIdAndHospital_Id(chosen.getId(), hospitalId)).thenReturn(Optional.of(chosen));
        stubCreateContext(request, mappedOrder());

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        verify(auditEventLogService).logEvent(org.mockito.ArgumentMatchers.argThat(e ->
            e.getEventType() == com.example.hms.enums.AuditEventType.PRESCRIPTION_STRENGTH_CONFLICT_RESOLVED
                && String.valueOf(e.getDetails()).contains("\"action\":\"CHOOSE_OTHER_ITEM\"")
                && String.valueOf(e.getDetails()).contains("\"catalogItemId\":\"" + shown.getId() + "\"")
                && String.valueOf(e.getDetails()).contains("\"replacementItemId\":\"" + chosen.getId() + "\"")));
    }

    /** Review: a free-text name that matches nothing, saved after "choose another item", chose no item. */
    @Test
    void strengthConflict_choosingAnotherItemThenSavingNoItemRecordsNothing() {
        PrescriptionRequestDTO request = buildRequest();
        com.example.hms.model.medication.MedicationCatalogItem shown = paracetamol500(false);
        request.setMedicationName("Préparation magistrale 1 g");
        request.setMedicationCatalogItemId(null);
        request.setStrengthConflictResolution("CHOOSE_OTHER_ITEM");
        request.setStrengthConflictName("Paracétamol 1 g");
        request.setStrengthConflictItemId(shown.getId());
        when(catalogRepo.findByIdAndHospital_Id(shown.getId(), hospitalId)).thenReturn(Optional.of(shown));
        stubCreateContext(request, mappedOrder());
        catalogueHolds(shown);

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isNull();
        verify(auditEventLogService, never()).logEvent(org.mockito.ArgumentMatchers.argThat(e ->
            e.getEventType() == com.example.hms.enums.AuditEventType.PRESCRIPTION_STRENGTH_CONFLICT_RESOLVED));
    }

    /** Review: the same item kept under a corrected name is no other item either. */
    @Test
    void strengthConflict_choosingAnotherItemThenKeepingTheSameOneRecordsNothing() {
        PrescriptionRequestDTO request = buildRequest();
        com.example.hms.model.medication.MedicationCatalogItem shown = paracetamol500(false);
        request.setMedicationName("Paracétamol 500 mg");
        request.setMedicationCatalogItemId(shown.getId());
        request.setStrengthConflictResolution("CHOOSE_OTHER_ITEM");
        request.setStrengthConflictName("Paracétamol 1 g");
        request.setStrengthConflictItemId(shown.getId());
        when(catalogRepo.findByIdAndHospital_Id(shown.getId(), hospitalId)).thenReturn(Optional.of(shown));
        stubCreateContext(request, mappedOrder());

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        verify(auditEventLogService, never()).logEvent(org.mockito.ArgumentMatchers.argThat(e ->
            e.getEventType() == com.example.hms.enums.AuditEventType.PRESCRIPTION_STRENGTH_CONFLICT_RESOLVED));
    }

    @Test
    void strengthConflict_anAnswerToAnAlertThatNeverWasIsNotAudited() {
        PrescriptionRequestDTO request = buildRequest();
        com.example.hms.model.medication.MedicationCatalogItem tablet = paracetamol500(false);
        request.setMedicationName("Paracétamol 500 mg");
        request.setMedicationCatalogItemId(tablet.getId());
        request.setStrengthConflictResolution("CHOOSE_OTHER_ITEM");
        request.setStrengthConflictName("Paracétamol 500 mg");
        request.setStrengthConflictItemId(tablet.getId());
        when(catalogRepo.findByIdAndHospital_Id(tablet.getId(), hospitalId)).thenReturn(Optional.of(tablet));
        stubCreateContext(request, mappedOrder());

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        verify(auditEventLogService, never()).logEvent(org.mockito.ArgumentMatchers.argThat(e ->
            e.getEventType() == com.example.hms.enums.AuditEventType.PRESCRIPTION_STRENGTH_CONFLICT_RESOLVED));
    }

    @Test
    void strengthConflict_theWayOutOnAnEditThatKeepsTheNameDropsTheLinkAndTheStoredCode() {
        UUID prescriptionId = UUID.randomUUID();
        com.example.hms.model.medication.MedicationCatalogItem tablet = paracetamol500(false);
        tablet.setCode("PARA500");
        // A draft saved before the rule: its name states 1 g, its link and its code name the 500 mg tablet.
        PrescriptionRequestDTO request = buildRequest();
        request.setMedicationName("Paracétamol 1 g");
        request.setStrengthConflictResolution("WITHOUT_CATALOGUE_ITEM");
        Prescription existing = new Prescription();
        existing.setId(prescriptionId);
        existing.setMedicationName("Paracétamol 1 g");
        existing.setMedicationCatalogItemId(tablet.getId());
        existing.setMedicationCode("PARA500");
        UserRoleHospitalAssignment staffAssignment = new UserRoleHospitalAssignment();
        staffAssignment.setId(UUID.randomUUID());
        staffAssignment.setHospital(encounter.getHospital());
        staff.setAssignment(staffAssignment);
        UUID currentUser = staff.getUser().getId();
        when(prescriptionRepository.findByIdForUpdate(prescriptionId)).thenReturn(Optional.of(existing));
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);
        when(prescriptionRepository.save(existing)).thenReturn(existing);
        when(prescriptionMapper.toResponseDTO(existing)).thenReturn(PrescriptionResponseDTO.builder().build());
        when(catalogRepo.findByIdAndHospital_Id(tablet.getId(), hospitalId)).thenReturn(Optional.of(tablet));
        when(catalogRepo.findByHospitalIdAndCode(hospitalId, "PARA500")).thenReturn(Optional.of(tablet));
        catalogueHolds(tablet);

        prescriptionService.updatePrescription(prescriptionId, request, Locale.ENGLISH);

        // The old link is not given back, and the stored code no longer names the item either.
        assertThat(request.getMedicationCatalogItemId()).isNull();
        assertThat(existing.getMedicationCode()).isNull();
        verify(cdsRuleEngine).evaluateProposedPrescription(eq(patient), eq(hospitalId),
            org.mockito.ArgumentMatchers.argThat(o -> o.catalogItem() == tablet && o.productAmbiguous()));
        verify(auditEventLogService).logEvent(org.mockito.ArgumentMatchers.argThat(e ->
            e.getEventType() == com.example.hms.enums.AuditEventType.PRESCRIPTION_STRENGTH_CONFLICT_RESOLVED
                && String.valueOf(e.getDetails()).contains("WITHOUT_CATALOGUE_ITEM")));
    }

    /** Review: saved without a catalogue item, then only the frequency edited: the order stays without one. */
    @Test
    void strengthConflict_anOrderSavedWithoutAnItemStaysWithoutOneWhenOnlyItsFrequencyIsEdited() {
        UUID prescriptionId = UUID.randomUUID();
        com.example.hms.model.medication.MedicationCatalogItem tablet = paracetamol500(false);
        PrescriptionRequestDTO request = buildRequest();
        request.setMedicationName("Paracétamol 1 g");
        request.setFrequency("q8h");
        Prescription existing = strengthConflict_unlinkedOrderBeingEdited(prescriptionId, "Paracétamol 1 g");
        catalogueHolds(tablet);

        prescriptionService.updatePrescription(prescriptionId, request, Locale.ENGLISH);

        // Not linked again, so no strength alert a second time: the item is kept for the dose limits only.
        assertThat(request.getMedicationCatalogItemId()).isNull();
        verify(cdsRuleEngine).evaluateProposedPrescription(eq(patient), eq(hospitalId),
            org.mockito.ArgumentMatchers.argThat(o -> o.catalogItem() == tablet && o.productAmbiguous()));
        // Nothing was answered on this edit: no second audit row.
        verify(auditEventLogService, never()).logEvent(org.mockito.ArgumentMatchers.argThat(e ->
            e.getEventType() == com.example.hms.enums.AuditEventType.PRESCRIPTION_STRENGTH_CONFLICT_RESOLVED));
        assertThat(existing.getMedicationCatalogItemId()).isNull();
    }

    /** The exception is the contradiction only: an unlinked order whose name agrees with its one item is linked, as before. */
    @Test
    void strengthConflict_anUnlinkedOrderWhoseNameAgreesIsStillLinkedByAnEdit() {
        UUID prescriptionId = UUID.randomUUID();
        com.example.hms.model.medication.MedicationCatalogItem tablet = paracetamol500(false);
        PrescriptionRequestDTO request = buildRequest();
        request.setMedicationName("Paracétamol 500 mg");
        strengthConflict_unlinkedOrderBeingEdited(prescriptionId, "Paracétamol 500 mg");
        catalogueHolds(tablet);

        prescriptionService.updatePrescription(prescriptionId, request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isEqualTo(tablet.getId());
    }

    /** Selecting an item on the edit is a new choice: it is linked, and the alert is the engine's to raise. */
    @Test
    void strengthConflict_anItemSelectedOnTheEditOfAnOrderSavedWithoutOneIsLinked() {
        UUID prescriptionId = UUID.randomUUID();
        com.example.hms.model.medication.MedicationCatalogItem tablet = paracetamol500(false);
        PrescriptionRequestDTO request = buildRequest();
        request.setMedicationName("Paracétamol 1 g");
        request.setMedicationCatalogItemId(tablet.getId());
        strengthConflict_unlinkedOrderBeingEdited(prescriptionId, "Paracétamol 1 g");
        when(catalogRepo.findByIdAndHospital_Id(tablet.getId(), hospitalId)).thenReturn(Optional.of(tablet));

        prescriptionService.updatePrescription(prescriptionId, request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isEqualTo(tablet.getId());
        verify(cdsRuleEngine).evaluateProposedPrescription(eq(patient), eq(hospitalId),
            org.mockito.ArgumentMatchers.argThat(o -> o.catalogItem() == tablet && !o.productAmbiguous()));
    }

    private Prescription strengthConflict_unlinkedOrderBeingEdited(UUID prescriptionId, String name) {
        Prescription existing = new Prescription();
        existing.setId(prescriptionId);
        existing.setMedicationName(name);
        UserRoleHospitalAssignment staffAssignment = new UserRoleHospitalAssignment();
        staffAssignment.setId(UUID.randomUUID());
        staffAssignment.setHospital(encounter.getHospital());
        staff.setAssignment(staffAssignment);
        UUID currentUser = staff.getUser().getId();
        when(prescriptionRepository.findByIdForUpdate(prescriptionId)).thenReturn(Optional.of(existing));
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);
        when(prescriptionRepository.save(existing)).thenReturn(existing);
        when(prescriptionMapper.toResponseDTO(existing)).thenReturn(PrescriptionResponseDTO.builder().build());
        return existing;
    }

    @Test
    void strengthConflict_anEditThatKeepsTheNameKeepsItsLinkWithoutTheWayOut() {
        UUID prescriptionId = UUID.randomUUID();
        com.example.hms.model.medication.MedicationCatalogItem tablet = paracetamol500(false);
        PrescriptionRequestDTO request = buildRequest();
        request.setMedicationName("Paracétamol 1 g");
        Prescription existing = new Prescription();
        existing.setId(prescriptionId);
        existing.setMedicationName("Paracétamol 1 g");
        existing.setMedicationCatalogItemId(tablet.getId());
        UserRoleHospitalAssignment staffAssignment = new UserRoleHospitalAssignment();
        staffAssignment.setId(UUID.randomUUID());
        staffAssignment.setHospital(encounter.getHospital());
        staff.setAssignment(staffAssignment);
        UUID currentUser = staff.getUser().getId();
        when(prescriptionRepository.findByIdForUpdate(prescriptionId)).thenReturn(Optional.of(existing));
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);
        when(prescriptionRepository.save(existing)).thenReturn(existing);
        when(prescriptionMapper.toResponseDTO(existing)).thenReturn(PrescriptionResponseDTO.builder().build());
        when(catalogRepo.findByIdAndHospital_Id(tablet.getId(), hospitalId)).thenReturn(Optional.of(tablet));

        prescriptionService.updatePrescription(prescriptionId, request, Locale.ENGLISH);

        // Still the linked product: the engine raises the alert on it.
        assertThat(request.getMedicationCatalogItemId()).isEqualTo(tablet.getId());
        verify(cdsRuleEngine).evaluateProposedPrescription(eq(patient), eq(hospitalId),
            org.mockito.ArgumentMatchers.argThat(o -> o.catalogItem() == tablet && !o.productAmbiguous()));
    }

    @Test
    void strengthConflict_anOrderWrittenWithoutACatalogueItemIsSignedWithItsItemKeptForTheLimitsOnly() {
        UUID prescriberUserId = UUID.randomUUID();
        Prescription rx = signablePrescription(prescriberUserId);
        rx.setMedicationName("Paracétamol 1 g");
        com.example.hms.model.medication.MedicationCatalogItem tablet = paracetamol500(false);
        when(prescriptionRepository.findById(rx.getId())).thenReturn(java.util.Optional.of(rx));
        when(roleValidator.requireActiveHospitalId()).thenReturn(rx.getHospital().getId());
        when(roleValidator.getCurrentUserId()).thenReturn(prescriberUserId);
        when(prescriptionRepository.save(any(Prescription.class))).thenAnswer(i -> i.getArgument(0));
        when(prescriptionMapper.toResponseDTO(any(Prescription.class))).thenReturn(new PrescriptionResponseDTO());
        when(catalogRepo.findByHospital_IdAndActiveTrue(eq(rx.getHospital().getId()), any()))
            .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(tablet)));

        prescriptionService.signPrescription(rx.getId(), null, Locale.ENGLISH);

        // Unlinked and its name states another strength than the one item it names: not the ordered product.
        verify(cdsRuleEngine).evaluateProposedPrescription(any(), any(), org.mockito.ArgumentMatchers.argThat(
            o -> o.catalogItem() == tablet && o.productAmbiguous()));
        assertThat(rx.getSignatureValue()).isNotNull();
    }

    // ── QA R117-RT-G defects 3 and 4: which item a name is linked to, and a pick the name was edited after ──

    private com.example.hms.model.medication.MedicationCatalogItem r117Link_item(String form, String strength,
                                                                                 String unit) {
        com.example.hms.model.medication.MedicationCatalogItem item = catalogItem("Paracétamol", false);
        item.setForm(form);
        item.setStrength(strength);
        item.setStrengthUnit(unit);
        return item;
    }

    private com.example.hms.model.medication.MedicationCatalogItem r117Link_tablet500() {
        return r117Link_item("Comprimé", "500", "mg");
    }

    private com.example.hms.model.medication.MedicationCatalogItem r117Link_syrup() {
        return r117Link_item("Sirop", "120", "mg/5 mL");
    }

    private PrescriptionRequestDTO r117Link_typed(String name) {
        PrescriptionRequestDTO request = buildRequest();
        request.setMedicationName(name);
        request.setMedicationCode(null);
        stubCreateContext(request, mappedOrder());
        return request;
    }

    /** The item is this hospital's, active, and the one the name was edited after. */
    private void r117Link_picked(PrescriptionRequestDTO request, com.example.hms.model.medication.MedicationCatalogItem item) {
        request.setPickedCatalogItemId(item.getId());
        when(catalogRepo.findByIdAndHospital_Id(item.getId(), hospitalId)).thenReturn(Optional.of(item));
    }

    private com.example.hms.model.medication.MedicationCatalogItem r117Link_itemOf(String generic, String form,
                                                                                   String strength, String unit) {
        com.example.hms.model.medication.MedicationCatalogItem item = catalogItem(generic, false);
        item.setForm(form);
        item.setStrength(strength);
        item.setStrengthUnit(unit);
        return item;
    }

    private void r117Link_refusedOnThePick(PrescriptionRequestDTO request) {
        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class,
                refusal -> assertThat(refusal.getField()).isEqualTo("pickedCatalogItemId"));
        assertThat(request.getMedicationCatalogItemId()).isNull();
        verify(prescriptionRepository, never()).save(any());
    }

    private void r117Link_engineSaw(com.example.hms.model.medication.MedicationCatalogItem item, boolean theProduct) {
        verify(cdsRuleEngine).evaluateProposedPrescription(eq(patient), eq(hospitalId),
            org.mockito.ArgumentMatchers.argThat(o -> o.catalogItem() == item && o.productAmbiguous() != theProduct));
    }

    /**
     * Typed only, two items of the medicine, one of them the form the name states at another strength. Review of
     * #1819: a name alone is linked to the item whose strength it states, and to no other: nothing is chosen.
     */
    @Test
    void r117Link_aNameThatContradictsTheOneItemOfItsFormLinksNoneOfSeveral() {
        PrescriptionRequestDTO request = r117Link_typed("Paracétamol 1 g comprimé");
        catalogueHolds(r117Link_tablet500(), r117Link_syrup());

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isNull();
        verify(cdsRuleEngine).evaluateProposedPrescription(eq(patient), eq(hospitalId),
            org.mockito.ArgumentMatchers.argThat(
                com.example.hms.cdshooks.rules.CdsRuleEngine.ProposedOrder::productAmbiguous));
    }

    /** The same name at a hospital with one item: linked and judged, as before. */
    @Test
    void r117Link_theSameNameAtAHospitalWithOneItemIsLinkedAsBefore() {
        com.example.hms.model.medication.MedicationCatalogItem tablet = r117Link_tablet500();
        PrescriptionRequestDTO request = r117Link_typed("Paracétamol 1 g comprimé");
        catalogueHolds(tablet);

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isEqualTo(tablet.getId());
        r117Link_engineSaw(tablet, true);
    }

    /** Seventh review of #1819: among several items none is chosen by reading the name, as it always was. */
    @Test
    void r117Link_aNameThatStatesTheStrengthOfExactlyOneItemAmongSeveralIsLeftWithoutAnItem() {
        com.example.hms.model.medication.MedicationCatalogItem syrup = r117Link_syrup();
        PrescriptionRequestDTO request = r117Link_typed("Paracétamol 120 mg/5 mL sirop");
        catalogueHolds(r117Link_tablet500(), syrup);

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isNull();
        verify(cdsRuleEngine).evaluateProposedPrescription(eq(patient), eq(hospitalId),
            org.mockito.ArgumentMatchers.argThat(
                com.example.hms.cdshooks.rules.CdsRuleEngine.ProposedOrder::productAmbiguous));
    }

    @ParameterizedTest(name = "\"{0}\" links none of several")
    @org.junit.jupiter.params.provider.CsvSource(nullValues = "-", delimiter = '|', value = {
        // No strength in the name: nothing says which.
        "Paracétamol               | 250 | 500",
        // Two items of the stated strength.
        "Paracétamol 500 mg        | 500 | 500",
        // Two items the name contradicts.
        "Paracétamol 1 g           | 250 | 500",
        // One item it contradicts, and one whose strength nobody recorded: that one may be the 1 g.
        "Paracétamol 1 g           | 500 | -",
        // A strength that is not understood is never guessed.
        "Paracétamol 1.000 mg      | 500 | 1000",
    })
    void r117Link_severalItemsAndNothingThatSaysWhichStayUnlinked(String name, String first, String second) {
        com.example.hms.model.medication.MedicationCatalogItem a = r117Link_item("Comprimé", first, "mg");
        com.example.hms.model.medication.MedicationCatalogItem b =
            r117Link_item("Comprimé", second, second == null ? null : "mg");
        PrescriptionRequestDTO request = r117Link_typed(name);
        catalogueHolds(a, b);

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isNull();
        verify(cdsRuleEngine).evaluateProposedPrescription(eq(patient), eq(hospitalId),
            org.mockito.ArgumentMatchers.argThat(
                com.example.hms.cdshooks.rules.CdsRuleEngine.ProposedOrder::productAmbiguous));
    }

    @Test
    void r117Link_severalItemsOneOfThemControlledAreStillRefusedWhateverTheStrength() {
        com.example.hms.model.medication.MedicationCatalogItem controlled = r117Link_item("Comprimé", "500", "mg");
        controlled.setControlled(true);
        PrescriptionRequestDTO request = r117Link_typed("Paracétamol 500 mg");
        catalogueHolds(controlled, r117Link_item("Comprimé", "250", "mg"));

        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class).hasMessageContaining("controlled");
    }

    /** Defect 4, the pick: the item was picked, then the name edited to another strength; the pick is not dropped. */
    @Test
    void r117Link_aPickTheNameWasEditedAfterIsKeptSoTheAlertIsRaised() {
        com.example.hms.model.medication.MedicationCatalogItem tablet = r117Link_tablet500();
        PrescriptionRequestDTO request = r117Link_typed("Paracétamol 1 g");
        r117Link_picked(request, tablet);
        // Two items the name contradicts: the name alone links neither.
        catalogueHolds(r117Link_item("Comprimé", "250", "mg"), tablet);

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isEqualTo(tablet.getId());
        r117Link_engineSaw(tablet, true);
    }

    @Test
    void r117Link_aPickWhoseNameWasEditedWithoutTouchingTheStrengthIsKept() {
        com.example.hms.model.medication.MedicationCatalogItem tablet = r117Link_tablet500();
        tablet.setCode("PARA500");
        PrescriptionRequestDTO request = r117Link_typed("Paracétamol 500 mg comprimé");
        r117Link_picked(request, tablet);
        catalogueHolds(r117Link_item("Gélule", "500", "mg"), tablet);

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isEqualTo(tablet.getId());
        // As a pick does: the item lends its code.
        assertThat(request.getMedicationCode()).isEqualTo("PARA500");
        r117Link_engineSaw(tablet, true);
    }

    /** Review of #1819 (H1), the owner's rule: a pick is never moved to another item by reading the name. */
    @Test
    void r117Link_aNameEditedToTheStrengthOfAnotherItemStaysOnThePickSoTheAlertIsRaised() {
        com.example.hms.model.medication.MedicationCatalogItem tablet = r117Link_tablet500();
        com.example.hms.model.medication.MedicationCatalogItem oneGram = r117Link_item("Comprimé", "1", "g");
        PrescriptionRequestDTO request = r117Link_typed("Paracétamol 1 g comprimé");
        r117Link_picked(request, tablet);
        catalogueHolds(tablet, oneGram);

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        // Still the 500 mg tablet, which the name now contradicts: the engine raises the strength alert on it.
        assertThat(request.getMedicationCatalogItemId()).isEqualTo(tablet.getId());
        assertThat(com.example.hms.service.pharmacy.ProductStrength
            .nameContradictsItem(request.getMedicationName(), tablet)).isTrue();
        r117Link_engineSaw(tablet, true);
    }

    /**
     * Review of #1819 (H1): a name that no longer agrees with the pick in a way the strength alert does not show
     * is refused on the pick. Never kept without a word, and never linked to the other item it happens to name.
     */
    @ParameterizedTest(name = "{0} {2} {3} picked, renamed \"{4}\": refused")
    @org.junit.jupiter.params.provider.CsvSource(nullValues = "-", delimiter = '|', value = {
        // A word for another form beside the amount of the syrup's concentration.
        "Amoxicilline | Sirop | 250 | mg/5 mL | Amoxicilline 250 mg gélule | Amoxicilline | Gélule | 250 | mg",
        // The tablet's strength, in another form.
        "Paracétamol | Comprimé | 500 | mg | Paracétamol 500 mg suppositoire | Paracétamol | Suppositoire | 500 | mg",
        "Paracétamol | Comprimé | 500 | mg | Paracétamol 500 mg injectable | Paracétamol | INJECTION | 500 | mg",
        // A word for another form and no strength at all.
        "Paracétamol | Comprimé | 500 | mg | Paracétamol Sirop | Paracétamol | Comprimé | 250 | mg",
        "Paracétamol | TABLET | 500 | mg | Paracétamol sirop | - | - | - | -",
        // A further ingredient written over a plain item, with no item of the combination at this hospital.
        "Paracétamol | Comprimé | 500 | mg | Paracétamol/caféine 500/65 mg | - | - | - | -",
        // H3: a strength that is stated and not understood.
        "Paracétamol | Comprimé | 500 | mg | Paracétamol 1.000 mg | Paracétamol | Comprimé | 1 | g",
        "Paracétamol | Comprimé | 500 | mg | Paracétamol 1 g 16 cp | - | - | - | -",
        "Paracétamol | Comprimé | 500 | mg | Paracétamol LP 500 mg | - | - | - | -",
        "Artéméther-luméfantrine | Comprimé | 20/120 | mg | Artéméther-luméfantrine 40/240/5 | - | - | - | -",
        // Second review of #1819 (H-A): an ingredient written after the strength.
        "Amoxicilline | Gélule | 500 | mg | Amoxicilline 500 mg Gélule + acide clavulanique | Amoxicilline | Gélule | 250 | mg",
        "Paracétamol | Comprimé | 500 | mg | Paracétamol 500 mg + codéine | - | - | - | -",
        // Sixth review of #1819: the way it is given is a word for another form than the tablet's.
        "Diclofénac | Comprimé | 75 | mg | Diclofénac IM 75 mg | - | - | - | -",
        // Tenth review of #1819: every word of the name is the pick's, or the pick is refused.
        // Words for forms that do not go together are each found against the tablet.
        "Amoxicilline | Comprimé | 500 | mg | Amoxicilline 500 mg poudre pour suspension buvable | - | - | - | -",
        // A ratio with a unit of its own is not lent the item's.
        "Artéméther-luméfantrine | Comprimé | 20/120 | mg | Artéméther-luméfantrine 20/120 mL | - | - | - | -",
        "Artéméther-luméfantrine | Comprimé | 20/120 | mg | Artéméther-luméfantrine 20/120 (mcg) | - | - | - | -",
        "Artéméther-luméfantrine | Comprimé | 20/120 | mg | Artéméther-luméfantrine 20/120 (en mcg) | - | - | - | -",
        "Artéméther-luméfantrine | Comprimé | 20/120 | mg | Artéméther-luméfantrine 20/120 – mcg | - | - | - | -",
        "Artéméther-luméfantrine | Comprimé | 20/120 | mg | Artéméther-luméfantrine 20/120 = mcg | - | - | - | -",
        "Artéméther-luméfantrine | Comprimé | 20/120 | mg | Artéméther-luméfantrine 20/120 , mcg | - | - | - | -",
        "Artéméther-luméfantrine | Comprimé | 20/120 | mg | Artéméther-luméfantrine 20/120 en mL | - | - | - | -",
        // A unit that is no part of the strength read is not the pick's.
        "Paracétamol | Comprimé | 500 | mg | Paracétamol 500 mg par mL | - | - | - | -",
        "Paracétamol | Comprimé | 500 | mg | Paracétamol 500 mg (mcg) | - | - | - | -",
        "Paracétamol | Comprimé | 500 | mg | Paracétamol 500 mg (%) | - | - | - | -",
        // Recorded, unchanged: the words of a pack are not the pick's either, the pick is refused in sight.
        "Paracétamol | Comprimé | 500 | mg | Paracétamol 500 mg B/16 | - | - | - | -",
        "Paracétamol | Comprimé | 500 | mg | Paracétamol 500 mg boîte de 16 | - | - | - | -",
        "Artéméther-luméfantrine | Comprimé | 20/120 | mg | Artéméther-luméfantrine 20/120 'mcg' | - | - | - | -",
        // A word that qualifies the product is the pick's only when its own names or form say it.
        "Cotrimoxazole | Comprimé | 400/80 | mg | Cotrimoxazole forte | Cotrimoxazole | Comprimé | 800/160 | mg",
        "Paracétamol | Sirop | 120 | mg/5 mL | Paracétamol pelliculé | - | - | - | -",
        "Paracétamol | Comprimé | 500 | mg | Paracétamol 500 mg comprimé pelliculé | Paracétamol | Gélule | 500 | mg",
        "Paracétamol | Comprimé | 500 | mg | Paracétamol 500 mg matin et soir | - | - | - | -",
        "Paracétamol | Comprimé | 500 | mg | Efferalgan 1 g | - | - | - | -",
        // Eleventh review of #1819: a form word that is another item's own, or a pick that lost what set it apart.
        "Ceftriaxone | Injectable IM | 1 | g | Ceftriaxone 1 g IV | Ceftriaxone | Injectable IV | 1 | g",
        "Bétaméthasone | Pommade | 0,05 | % | Bétaméthasone 0,05 % crème | Bétaméthasone | Crème | 0,05 | %",
        "Paracétamol | Sirop | 120 | mg/5 mL | Paracétamol gouttes | Paracétamol | Gouttes | 100 | mg/mL",
        "Metformine | Comprimé LP | 500 | mg | Metformine 500 mg comprimé | Metformine | Comprimé | 500 | mg",
        "Amoxicilline | Poudre pour suspension | 250 | mg | Amoxicilline 250 mg injectable | Amoxicilline | Injectable | 250 | mg",
    })
    void r117Link_aNameThatNoLongerAgreesWithThePickIsRefusedOnIt(String generic, String form, String strength,
            String unit, String name, String otherGeneric, String otherForm, String otherStrength, String otherUnit) {
        com.example.hms.model.medication.MedicationCatalogItem picked = r117Link_itemOf(generic, form, strength, unit);
        PrescriptionRequestDTO request = r117Link_typed(name);
        r117Link_picked(request, picked);
        if (otherGeneric == null) {
            catalogueHolds(picked);
        } else {
            catalogueHolds(picked, r117Link_itemOf(otherGeneric, otherForm, otherStrength, otherUnit));
        }

        r117Link_refusedOnThePick(request);
    }

    /** Review of #1819 (H3): a combination named by its amounts alone is read in the pick's unit, and judged. */
    @ParameterizedTest(name = "\"{0}\" on the 20/120 mg pick: contradicts = {1}")
    @org.junit.jupiter.params.provider.CsvSource(delimiter = '|', value = {
        "Artéméther-luméfantrine 20/120         | false",
        "Artéméther-luméfantrine 40/240         | true",
        "Artéméther-luméfantrine 120/20         | true",
        "Artéméther-luméfantrine 120/20 mg      | true",
        "Artéméther-luméfantrine 20 mg/120 mg   | false",
    })
    void r117Link_aCombinationNamedByItsAmountsAloneStaysOnThePickAndIsJudged(String name, boolean contradicts) {
        com.example.hms.model.medication.MedicationCatalogItem picked =
            r117Link_itemOf("Artéméther-luméfantrine", "Comprimé", "20/120", "mg");
        PrescriptionRequestDTO request = r117Link_typed(name);
        r117Link_picked(request, picked);
        catalogueHolds(picked, r117Link_itemOf("Artéméther-luméfantrine", "Comprimé", "40/240", "mg"));

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        // On the pick, never on the 40/240 item; and what the pharmacy refuses is what the alert is raised on.
        assertThat(request.getMedicationCatalogItemId()).isEqualTo(picked.getId());
        assertThat(com.example.hms.service.pharmacy.ProductStrength.nameContradictsItem(name, picked))
            .isEqualTo(contradicts);
        r117Link_engineSaw(picked, true);
    }

    /** Review of #1819 (M1): a pick is read by its id, whatever the edited name names at this hospital. */
    @Test
    void r117Link_aPickRenamedByItsBrandIsKeptSoTheAlertIsRaised() {
        com.example.hms.model.medication.MedicationCatalogItem tablet = r117Link_tablet500();
        tablet.setBrandName("Efferalgan"); // tenth review of #1819: the item's own brand, as recorded
        PrescriptionRequestDTO request = r117Link_typed("Efferalgan 1 g");
        r117Link_picked(request, tablet);
        // The name starts with no name of any item here: the search by name finds nothing.
        catalogueHolds(tablet);

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isEqualTo(tablet.getId());
        r117Link_engineSaw(tablet, true);
    }

    /** Review of #1819 (H2): a controlled combination typed over an uncontrolled pick is refused as it always was. */
    @Test
    void r117Link_aControlledCombinationTypedOverAnUncontrolledPickIsRefused() {
        com.example.hms.model.medication.MedicationCatalogItem plain = r117Link_tablet500();
        com.example.hms.model.medication.MedicationCatalogItem withCodeine =
            r117Link_itemOf("Paracétamol/codéine", "Comprimé", "500/30", "mg");
        withCodeine.setControlled(true);
        PrescriptionRequestDTO request = r117Link_typed("Paracétamol/codéine 500/30 mg");
        r117Link_picked(request, plain);
        catalogueHolds(plain, withCodeine);

        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class).hasMessageContaining("controlled");
        assertThat(request.getMedicationCatalogItemId()).isNull();
    }

    /** The same through an edit that states no pick: the stored item is the pick, and the refusal is the same. */
    @Test
    void r117Link_aControlledCombinationWrittenOverAnUncontrolledOrderIsRefusedOnAnEditToo() {
        UUID prescriptionId = UUID.randomUUID();
        com.example.hms.model.medication.MedicationCatalogItem plain = r117Link_tablet500();
        com.example.hms.model.medication.MedicationCatalogItem withCodeine =
            r117Link_itemOf("Paracétamol/codéine", "Comprimé", "500/30", "mg");
        withCodeine.setControlled(true);
        PrescriptionRequestDTO request = buildRequest();
        request.setMedicationName("Paracétamol/codéine 500/30 mg");
        request.setMedicationCode(null);
        Prescription existing = new Prescription();
        existing.setId(prescriptionId);
        existing.setMedicationName("Paracétamol 500 mg");
        existing.setMedicationCatalogItemId(plain.getId());
        UserRoleHospitalAssignment staffAssignment = new UserRoleHospitalAssignment();
        staffAssignment.setId(UUID.randomUUID());
        staffAssignment.setHospital(encounter.getHospital());
        staff.setAssignment(staffAssignment);
        UUID currentUser = staff.getUser().getId();
        when(prescriptionRepository.findByIdForUpdate(prescriptionId)).thenReturn(Optional.of(existing));
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);
        when(catalogRepo.findByIdAndHospital_Id(plain.getId(), hospitalId)).thenReturn(Optional.of(plain));
        catalogueHolds(plain, withCodeine);

        assertThatThrownBy(() -> prescriptionService.updatePrescription(prescriptionId, request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class).hasMessageContaining("controlled");
        assertThat(request.getMedicationCatalogItemId()).isNull();
    }

    /** A controlled pick whose name states no strength any more is not kept among several: pick the exact item. */
    @Test
    void r117Link_aControlledPickWhoseStrengthWasDeletedIsRefusedAmongSeveral() {
        com.example.hms.model.medication.MedicationCatalogItem ten = r117Link_itemOf("Morphine", "Comprimé", "10", "mg");
        ten.setControlled(true);
        com.example.hms.model.medication.MedicationCatalogItem thirty = r117Link_itemOf("Morphine", "Comprimé", "30", "mg");
        thirty.setControlled(true);
        PrescriptionRequestDTO request = r117Link_typed("Morphine");
        r117Link_picked(request, ten);
        catalogueHolds(ten, thirty);

        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class).hasMessageContaining("controlled");
    }

    /**
     * Twelfth review of #1819: a controlled item among those named never keeps a pick on an edited name, even
     * when the name only states another strength than the pick's: the exact item is asked for, as it always was.
     */
    @Test
    void r117Link_aPickAmongControlledItemsIsNotKeptOnAnEditedName() {
        com.example.hms.model.medication.MedicationCatalogItem picked = r117Link_tablet500();
        com.example.hms.model.medication.MedicationCatalogItem controlled = r117Link_item("Comprimé", "1", "g");
        controlled.setControlled(true);
        PrescriptionRequestDTO request = r117Link_typed("Paracétamol 1 g comprimé");
        r117Link_withAQuantity(request);
        r117Link_picked(request, picked);
        catalogueHolds(picked, controlled);

        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class).hasMessageContaining("Several catalogue items match");
        assertThat(request.getMedicationCatalogItemId()).isNull();
        verify(prescriptionRepository, never()).save(any());
    }

    /** Review of #1819 (M1): another medicine typed over a pick is refused; the pick is not dropped without a word. */
    @Test
    void r117Link_anotherMedicineTypedOverAPickIsRefusedOnIt() {
        com.example.hms.model.medication.MedicationCatalogItem tablet = r117Link_tablet500();
        PrescriptionRequestDTO request = r117Link_typed("Ibuprofène 400 mg");
        r117Link_picked(request, tablet);
        catalogueHolds(tablet, catalogItem("Ibuprofène", false));

        r117Link_refusedOnThePick(request);
    }

    /** The prescriber told, the client sends the name without the pick: the order is written from its name. */
    @Test
    void r117Link_theNameSentAgainWithoutThePickIsResolvedByItsName() {
        com.example.hms.model.medication.MedicationCatalogItem ibuprofen =
            r117Link_itemOf("Ibuprofène", "Comprimé", "400", "mg");
        PrescriptionRequestDTO request = r117Link_typed("Ibuprofène 400 mg");
        catalogueHolds(r117Link_tablet500(), ibuprofen);

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isEqualTo(ibuprofen.getId());
    }

    /** An edit that states no pick and writes another medicine is a new order, as it always was. */
    @Test
    void r117Link_anEditThatWritesAnotherMedicineAndStatesNoPickIsResolvedByItsName() {
        UUID prescriptionId = UUID.randomUUID();
        com.example.hms.model.medication.MedicationCatalogItem tablet = r117Link_tablet500();
        com.example.hms.model.medication.MedicationCatalogItem ibuprofen =
            r117Link_itemOf("Ibuprofène", "Comprimé", "400", "mg");
        PrescriptionRequestDTO request = buildRequest();
        request.setMedicationName("Ibuprofène 400 mg");
        request.setMedicationCode(null);
        Prescription existing = strengthConflict_unlinkedOrderBeingEdited(prescriptionId, "Paracétamol 500 mg");
        existing.setMedicationCatalogItemId(tablet.getId());
        when(catalogRepo.findByIdAndHospital_Id(tablet.getId(), hospitalId)).thenReturn(Optional.of(tablet));
        catalogueHolds(tablet, ibuprofen);

        prescriptionService.updatePrescription(prescriptionId, request, Locale.ENGLISH);

        assertThat(request.getPickedCatalogItemId()).isNull();
        assertThat(request.getMedicationCatalogItemId()).isEqualTo(ibuprofen.getId());
    }

    @Test
    void r117Link_aPickThatIsNoItemOfThisHospitalIsIgnored() {
        com.example.hms.model.medication.MedicationCatalogItem tablet = r117Link_tablet500();
        PrescriptionRequestDTO request = r117Link_typed("Paracétamol 1 g");
        UUID elsewhere = UUID.randomUUID();
        request.setPickedCatalogItemId(elsewhere);
        catalogueHolds(r117Link_item("Comprimé", "250", "mg"), tablet);

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isNull();
        // Read at the order's hospital only: an id of another hospital names nothing here.
        verify(catalogRepo).findByIdAndHospital_Id(elsewhere, hospitalId);
        verify(catalogRepo, never()).findById(any());
    }

    @Test
    void r117Link_aPickWithdrawnFromTheCatalogueIsIgnored() {
        com.example.hms.model.medication.MedicationCatalogItem withdrawn = r117Link_tablet500();
        withdrawn.setActive(false);
        PrescriptionRequestDTO request = r117Link_typed("Paracétamol 1 g");
        r117Link_picked(request, withdrawn);
        catalogueHolds(r117Link_item("Comprimé", "250", "mg"), r117Link_item("Comprimé", "125", "mg"));

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isNull();
    }

    /** Seventh review of #1819: a name alone is linked to none of several items, whatever it states of one. */
    @ParameterizedTest(name = "\"{0}\" typed alone is linked to the first item = {1}")
    @org.junit.jupiter.params.provider.CsvSource(delimiter = '|', value = {
        // A combination is not the plain item of its first figure.
        "Amoxicilline/acide clavulanique 500 mg | false | Amoxicilline | Comprimé | 500 | mg | Amoxicilline | Comprimé | 250 | mg",
        // The strength of one item, in the form of none.
        "Paracétamol 500 mg suppositoire | false | Paracétamol | Comprimé | 500 | mg | Paracétamol | Comprimé | 250 | mg",
        // Two items of the strength: the form in the name says which.
        "Paracétamol 500 mg suppositoire | false | Paracétamol | Suppositoire | 500 | mg | Paracétamol | Comprimé | 500 | mg",
        "Paracétamol 500 mg | false | Paracétamol | Suppositoire | 500 | mg | Paracétamol | Comprimé | 500 | mg",
        // Second review of #1819 (H-A): an ingredient after the strength is not the plain item of that strength.
        "Amoxicilline 500 mg Gélule + acide clavulanique | false | Amoxicilline | Gélule | 500 | mg | Amoxicilline | Gélule | 250 | mg",
        // The amounts of a combination written alone.
        "Artéméther-luméfantrine 20/120 | false | Artéméther-luméfantrine | Comprimé | 20/120 | mg | Artéméther-luméfantrine | Comprimé | 40/240 | mg",
    })
    void r117Link_aNameTypedAloneIsLinkedOnlyToTheOneItemItStatesInFull(String name, boolean linked,
            String generic, String form, String strength, String unit,
            String otherGeneric, String otherForm, String otherStrength, String otherUnit) {
        com.example.hms.model.medication.MedicationCatalogItem first = r117Link_itemOf(generic, form, strength, unit);
        PrescriptionRequestDTO request = r117Link_typed(name);
        catalogueHolds(first, r117Link_itemOf(otherGeneric, otherForm, otherStrength, otherUnit));

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isEqualTo(linked ? first.getId() : null);
    }

    /**
     * Second review of #1819 (H-B, H-A, M-B): the one item a name names is not linked on its own when the name
     * lists another ingredient, or states a strength nothing says is the item's. A pick refused for it and given
     * up is then an order without an item, as the prescriber was told: the item is kept for the limits only.
     * Fourth review: a strength that is only not compared unlinks when the pick was given up, and not otherwise.
     */
    @ParameterizedTest(name = "\"{0}\" typed alone (pick given up: {2}) at a hospital whose one item is Paracétamol [{1}]: not linked")
    @org.junit.jupiter.params.provider.CsvSource(nullValues = "-", delimiter = '|', value = {
        // Seventh review of #1819: each only once the pick was refused and given up.
        "Paracétamol/caféine 500/65 mg | 500 | true",
        "Paracétamol 1.000 mg          | 500 | true",
        "Paracétamol 500 mg + codéine  | 500 | true",
        "Paracétamol 1 g 16 cp         | 500 | true",
        "Paracétamol LP 500 mg         | 500 | true",
        "Paracétamol sirop             | 500 | true",
        // Rex on #1819: a release qualifier after the strength; the given-up save does not link the plain tablet.
        "Paracétamol 500 mg LP         | 500 | true",
    })
    void r117Link_theOneItemNamedIsNotLinkedWhenNothingSaysItIsTheProduct(String name, String strength, boolean givenUp) {
        com.example.hms.model.medication.MedicationCatalogItem tablet =
            r117Link_item("Comprimé", strength, strength == null ? null : "mg");
        PrescriptionRequestDTO request = r117Link_typed(name);
        request.setCatalogPickGivenUp(givenUp ? Boolean.TRUE : null);
        catalogueHolds(tablet);

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isNull();
        assertThat(request.getMedicationCode()).isNull();
        // Ninth review of #1819: judged against the one item named all the same, as at the signature.
        r117Link_engineSaw(tablet, true);
    }

    /** The one item named is still linked by a name that says nothing against it, with or without a strength. */
    @ParameterizedTest(name = "\"{0}\" typed alone at a hospital whose one item is Paracétamol [{1}]: linked")
    @org.junit.jupiter.params.provider.CsvSource(nullValues = "-", delimiter = '|', value = {
        "Paracétamol 500 mg            | 500",
        "Paracétamol 1 g               | 500",
        "Paracétamol                   | 500",
        "Paracétamol comprimé          | -",
        // Fourth review of #1819: with no pick given up, a strength that is not compared links as it always did.
        "Paracétamol 1 g 16 cp         | 500",
        // Seventh review of #1819: nor does a second ingredient, « LP » or a word for another form unlink it.
        "Paracétamol/caféine 500/65 mg | 500",
        "Paracétamol 500 mg + codéine  | 500",
        "Paracétamol LP 500 mg         | 500",
        "Paracétamol 500 mg suppositoire | 500",
    })
    void r117Link_theOneItemNamedIsLinkedAsBefore(String name, String strength) {
        com.example.hms.model.medication.MedicationCatalogItem tablet =
            r117Link_item("Comprimé", strength, strength == null ? null : "mg");
        PrescriptionRequestDTO request = r117Link_typed(name);
        catalogueHolds(tablet);

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isEqualTo(tablet.getId());
    }

    /**
     * Third review of #1819: the names written every day that an order has always been linked under. Each: the
     * name, the hospital's one item (medicine, form, strength, unit), a dose and the milligrams it is read as
     * with that item (null: none asserted). Seventh and tenth reviews: and whether a pick is kept under the
     * name - none is: each writes a word or a figure that is not the item's own, and is refused on the pick, once.
     */
    static java.util.stream.Stream<org.junit.jupiter.params.provider.Arguments> r117Link_everydayNames() {
        return java.util.stream.Stream.of(
            // The item's strength beside a count of the pack.
            org.junit.jupiter.params.provider.Arguments.of("Paracétamol 500 mg 16 cp", "Paracétamol", "Comprimé", "500", "mg", "4 cp", 2000d, false),
            org.junit.jupiter.params.provider.Arguments.of("Paracétamol 500 mg (16 cp)", "Paracétamol", "Comprimé", "500", "mg", "4 cp", 2000d, false),
            org.junit.jupiter.params.provider.Arguments.of("Paracétamol 500 mg, 16 cp", "Paracétamol", "Comprimé", "500", "mg", "4 cp", 2000d, false),
            org.junit.jupiter.params.provider.Arguments.of("Paracétamol 500 mg 30 comprimés", "Paracétamol", "Comprimé", "500", "mg", "4 cp", 2000d, false),
            org.junit.jupiter.params.provider.Arguments.of("Paracétamol 500 mg x 30", "Paracétamol", "Comprimé", "500", "mg", "4 cp", 2000d, false),
            org.junit.jupiter.params.provider.Arguments.of("Paracétamol 500 mg x 16 cp", "Paracétamol", "Comprimé", "500", "mg", "4 cp", 2000d, false),
            org.junit.jupiter.params.provider.Arguments.of("Paracétamol 500 mg plaquette de 10", "Paracétamol", "Comprimé", "500", "mg", "4 cp", 2000d, false),
            org.junit.jupiter.params.provider.Arguments.of("Paracétamol 120 mg/5 ml 1 flacon", "Paracétamol", "Sirop", "120", "mg/5 mL", null, null, false),
            org.junit.jupiter.params.provider.Arguments.of("Paracétamol 120 mg/5 ml 60 ml", "Paracétamol", "Sirop", "120", "mg/5 mL", null, null, false),
            // A bare number that is the item's amount.
            org.junit.jupiter.params.provider.Arguments.of("Paracétamol 500", "Paracétamol", "Comprimé", "500", "mg", "4 cp", 2000d, false),
            // One figure of a combination: one of its amounts, or their total.
            org.junit.jupiter.params.provider.Arguments.of("Cotrimoxazole 480 mg", "Cotrimoxazole", "Comprimé", "400/80", "mg", null, null, false),
            org.junit.jupiter.params.provider.Arguments.of("Amoxicilline/acide clavulanique 1 g", "Amoxicilline/acide clavulanique", "Comprimé", "875/125", "mg", null, null, false),
            org.junit.jupiter.params.provider.Arguments.of("Amoxicilline/acide clavulanique 500 mg", "Amoxicilline/acide clavulanique", "Comprimé", "500/125", "mg", null, null, false),
            // The amount of the item's concentration.
            org.junit.jupiter.params.provider.Arguments.of("Amoxicilline 250 mg sirop", "Amoxicilline", "Sirop", "250", "mg/5 mL", null, null, false),
            // Who the product is for, and what it is like.
            org.junit.jupiter.params.provider.Arguments.of("Paracétamol enfant 250 mg boîte de 16", "Paracétamol", "Comprimé", "250", "mg", "2 cp", 500d, false),
            org.junit.jupiter.params.provider.Arguments.of("Paracétamol effervescent 500 mg", "Paracétamol", "Comprimé", "500", "mg", "2 cp", 1000d, false),
            org.junit.jupiter.params.provider.Arguments.of("Paracétamol adulte sécable 500 mg", "Paracétamol", "Comprimé", "500", "mg", "2 cp", 1000d, false),
            // An item that records no strength cannot contradict the name.
            org.junit.jupiter.params.provider.Arguments.of("Paracétamol 1 g", "Paracétamol", "Comprimé", null, null, null, null, false));
    }

    private void r117Link_readAndHandedOverAsItsItem(String name, com.example.hms.model.medication.MedicationCatalogItem item,
                                                     String dose, Double milligrams) {
        // The dose such a linked order is read as is asserted where the reader is (OrderedStrengthAgreementRuleTest,
        // anEverydayNameOnItsItemIsReadWithTheItem): the same names, the same items.
        assertThat(dose == null).isEqualTo(milligrams == null);
        if (item.getStrength() == null) {
            return; // the hand-over of an item with no strength is judged elsewhere, and is not changed here
        }
        Prescription linked = new Prescription();
        linked.setId(UUID.randomUUID());
        linked.setMedicationName(name);
        linked.setMedicationCatalogItemId(item.getId());
        assertThat(com.example.hms.service.pharmacy.DispenseVerificationService.classify(linked, item, item))
            .as("the item's own lot is handed over")
            .isEqualTo(com.example.hms.service.pharmacy.DispensedProductMatch.PRESCRIBED);
    }

    @ParameterizedTest(name = "\"{0}\" typed alone at a hospital whose one match is [{3} {4}]: linked, as it always was")
    @org.junit.jupiter.params.provider.MethodSource("r117Link_everydayNames")
    void r117Link_anEverydayNameTypedAloneIsLinkedReadAndHandedOver(String name, String generic, String form,
            String strength, String unit, String dose, Double milligrams, boolean keptOnAPick) {
        com.example.hms.model.medication.MedicationCatalogItem item = r117Link_itemOf(generic, form, strength, unit);
        PrescriptionRequestDTO request = r117Link_typed(name);
        catalogueHolds(item);

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isEqualTo(item.getId());
        r117Link_engineSaw(item, true);
        r117Link_readAndHandedOverAsItsItem(name, item, dose, milligrams);
    }

    @ParameterizedTest(name = "[{3} {4}] picked among several, its name edited to \"{0}\": kept on the pick = {7}, else refused")
    @org.junit.jupiter.params.provider.MethodSource("r117Link_everydayNames")
    void r117Link_aPickedLabelWrittenAnEverydayWayIsKeptOnlyWhenItsStrengthIsReadAsTheItems(String name, String generic,
            String form, String strength, String unit, String dose, Double milligrams, boolean keptOnAPick) {
        com.example.hms.model.medication.MedicationCatalogItem item = r117Link_itemOf(generic, form, strength, unit);
        PrescriptionRequestDTO request = r117Link_typed(name);
        r117Link_picked(request, item);
        catalogueHolds(item, r117Link_itemOf(generic, form, "7", "mg"));
        if (!keptOnAPick) {
            r117Link_refusedOnThePick(request);
            return;
        }

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isEqualTo(item.getId());
        verify(prescriptionRepository).save(any());
        r117Link_engineSaw(item, true);
        r117Link_readAndHandedOverAsItsItem(name, item, dose, milligrams);
    }

    /**
     * Third review of #1819: « pick given up » answers the refusal and nothing else. Sent with a name that still
     * agrees with the stored item, it drops neither the link nor a controlled item's safeguards.
     */
    @Test
    void r117Link_givingThePickUpKeepsAControlledItemWhoseNameStillAgrees() {
        UUID prescriptionId = UUID.randomUUID();
        com.example.hms.model.medication.MedicationCatalogItem morphine = r117Link_itemOf("Morphine", "Comprimé", "10", "mg");
        morphine.setControlled(true);
        PrescriptionRequestDTO request = buildRequest();
        // Thirteenth review of #1819: a name the name match reads as this item (« Morphina » is matched to no
        // item, so the pick is refused on it: r117Link_aControlledPickIsNotKeptUnderANameThatMatchesNoItem).
        request.setMedicationName("Morphine 10 mg Comprimé");
        request.setMedicationCode(null);
        request.setQuantity(java.math.BigDecimal.TEN);
        request.setCatalogPickGivenUp(true);
        Prescription existing = r117Link_linkedDraftBeingEdited(prescriptionId, morphine, true);
        existing.setMedicationName("Morphine 10 mg");
        existing.setQuantity(java.math.BigDecimal.TEN);
        when(catalogRepo.findByIdAndHospital_Id(morphine.getId(), hospitalId)).thenReturn(Optional.of(morphine));

        prescriptionService.updatePrescription(prescriptionId, request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isEqualTo(morphine.getId());
        r117Link_engineSaw(morphine, true);
    }

    /** Nor the strength alert: a name that states another strength stays on the stored item, which raises it. */
    @Test
    void r117Link_givingThePickUpDoesNotLeaveAnItemTheNameOnlyContradictsInStrength() {
        UUID prescriptionId = UUID.randomUUID();
        com.example.hms.model.medication.MedicationCatalogItem tablet = r117Link_tablet500();
        PrescriptionRequestDTO request = buildRequest();
        request.setMedicationName("Paracétamol 1 g");
        request.setMedicationCode(null);
        request.setCatalogPickGivenUp(true);
        r117Link_linkedDraftBeingEdited(prescriptionId, tablet, true);
        when(catalogRepo.findByIdAndHospital_Id(tablet.getId(), hospitalId)).thenReturn(Optional.of(tablet));

        prescriptionService.updatePrescription(prescriptionId, request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isEqualTo(tablet.getId());
        assertThat(com.example.hms.service.pharmacy.ProductStrength.nameContradictsItem("Paracétamol 1 g", tablet))
            .isTrue();
        r117Link_engineSaw(tablet, true);
    }

    // ── Fourth review of #1819: an everyday reading never keeps the pick over the item the name states in full ──

    /** A controlled medicine in two forms: the name states the other item's strength, the exact item is asked for. */
    @ParameterizedTest(name = "{0} [{1} {2} {3}] picked beside [{4} {5} {6}], renamed \"{7}\": pick the exact item")
    @org.junit.jupiter.params.provider.CsvSource(delimiter = '|', value = {
        "Diazépam | Comprimé | 10 | mg | Solution injectable | 10 | mg/2 mL | Diazépam 10 mg 2 ml",
        "Diazépam | Comprimé | 10 | mg | Solution injectable | 10 | mg/2 mL | Diazépam 10 mg 1 flacon",
        "Morphine | Sirop | 10 | mg/5 mL | Comprimé | 10 | mg | Morphine 10 mg",
        // Fifth review of #1819: the other item written with its bottle after the strength.
        "Morphine | Sirop | 10 | mg/5 mL | Solution injectable | 10 | mg/mL | Morphine 10 mg 1 ml",
        "Morphine | Solution injectable | 10 | mg/mL | Sirop | 10 | mg/5 mL | Morphine 10 mg 5 ml",
        // Sixth review of #1819: the way it is given says the injectable, not the tablet that was picked.
        "Morphine | Comprimé | 10 | mg | Solution injectable | 10 | mg/mL | Morphine IV 10 mg",
        "Morphine | Comprimé | 10 | mg | Solution injectable | 10 | mg/mL | Morphine SC 10 mg",
        "Morphine | Comprimé | 10 | mg | Solution injectable | 10 | mg/mL | Morphine 10 mg IV",
        // Seventh review of #1819: nor is the ampoule kept under a strength that is not compared with its own.
        "Morphine | Solution injectable | 10 | mg/mL | Comprimé | 10 | mg | Morphine IV 10 mg",
        // Eighth review of #1819: a word after the strength that is not understood.
        "Morphine | Comprimé | 10 | mg | Comprimé LP | 10 | mg | Morphine 10 mg LP",
        "Morphine | Comprimé | 10 | mg | Solution injectable | 10 | mg/mL | Morphine 10 mg LP",
        "Morphine | Comprimé | 10 | mg | Comprimé LP | 10 | mg | Morphine 10 mg libération prolongée",
        "Morphine | Comprimé | 10 | mg | Solution injectable | 10 | mg/mL | Morphine 10 mg intraveineuse",
        "Morphine | Comprimé | 10 | mg | Solution injectable | 10 | mg/mL | Morphine 10 mg I.V.",
        // Ninth review of #1819: a word with a digit inside is a word, not a number.
        "Morphine | Comprimé | 10 | mg | Comprimé LP | 10 | mg | Morphine 10 mg LP12h",
        // Eleventh review of #1819: the word that set the pick apart was deleted; the plain item is named as well.
        "Morphine | Comprimé LP | 10 | mg | Comprimé | 10 | mg | Morphine 10 mg Comprimé",
        "Morphine | Comprimé LP | 10 | mg | Comprimé | 10 | mg | Morphine 10 mg",
        "Morphine | Comprimé LP | 10 | mg | Comprimé | 10 | mg | Morphine 10 mg cp",
        "Morphine | Comprimé à libération prolongée | 30 | mg | Comprimé | 30 | mg | Morphine 30 mg comprimé",
        "Tramadol | Gélule LP | 100 | mg | Gélule | 100 | mg | Tramadol 100 mg gélule",
        // And the plain item beside the LP one, as it always was.
        "Morphine | Comprimé | 10 | mg | Comprimé LP | 10 | mg | Morphine 10 mg",
        // A form word that is another item's own.
        "Morphine | Injectable SC | 10 | mg | Injectable IV | 10 | mg | Morphine 10 mg IV",
        "Morphine | Injectable | 10 | mg | Solution buvable | 10 | mg | Morphine 10 mg solution",
        // Twelfth review of #1819: a controlled item among several never keeps a pick on an edited name, even
        // the label of the pick with the word that sets it apart.
        "Morphine | Comprimé LP | 10 | mg | Comprimé | 10 | mg | Morphine 10 mg Comprimé LP",
        "Morphine | Comprimé | 10 | mg | Comprimé | 30 | mg | Morphine 30 mg Comprimé",
    })
    void r117Link_aControlledPickIsNotKeptByAnEverydayReadingWhenTheNameStatesAnotherItem(String generic, String form,
            String strength, String unit, String otherForm, String otherStrength, String otherUnit, String name) {
        com.example.hms.model.medication.MedicationCatalogItem picked = r117Link_itemOf(generic, form, strength, unit);
        picked.setControlled(true);
        com.example.hms.model.medication.MedicationCatalogItem other = r117Link_itemOf(generic, otherForm, otherStrength, otherUnit);
        other.setControlled(true);
        PrescriptionRequestDTO request = r117Link_typed(name);
        r117Link_withAQuantity(request); // so that the refusal is the ambiguity's, never the missing quantity's
        r117Link_picked(request, picked);
        catalogueHolds(picked, other);

        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class).hasMessageContaining("Several catalogue items match");
        assertThat(request.getMedicationCatalogItemId()).isNull();
        verify(prescriptionRepository, never()).save(any());
    }

    static java.util.stream.Stream<org.junit.jupiter.params.provider.Arguments> r117Link_picksTheNameLeavesForAnotherItem() {
        return java.util.stream.Stream.of(
            org.junit.jupiter.params.provider.Arguments.of("Dexaméthasone", "Comprimé", "4", "mg", "Solution injectable", "4", "mg/mL", "Dexaméthasone 4 mg 1 ml"),
            org.junit.jupiter.params.provider.Arguments.of("Paracétamol", "Comprimé", null, null, "Comprimé", "1", "g", "Paracétamol 1 g"),
            // Fifth review of #1819: the other item written with a count of its pack.
            org.junit.jupiter.params.provider.Arguments.of("Paracétamol", "Comprimé", null, null, "Comprimé", "1", "g", "Paracétamol 1 g 8 cp"));
    }

    /** Uncontrolled: the pick is not kept without a word; the save is refused on it. */
    @ParameterizedTest(name = "{0} [{2} {3}] picked beside [{5} {6}], renamed \"{7}\": refused on the pick")
    @org.junit.jupiter.params.provider.MethodSource("r117Link_picksTheNameLeavesForAnotherItem")
    void r117Link_aPickIsNotKeptByAnEverydayReadingWhenTheNameStatesAnotherItem(String generic, String form,
            String strength, String unit, String otherForm, String otherStrength, String otherUnit, String name) {
        com.example.hms.model.medication.MedicationCatalogItem picked = r117Link_itemOf(generic, form, strength, unit);
        PrescriptionRequestDTO request = r117Link_typed(name);
        r117Link_picked(request, picked);
        catalogueHolds(picked, r117Link_itemOf(generic, otherForm, otherStrength, otherUnit));

        r117Link_refusedOnThePick(request);
    }

    /** And given up, the order is written from its name, without an item: the pick's lot is not its product. */
    @ParameterizedTest(name = "{0} [{2} {3}] given up beside [{5} {6}], named \"{7}\": no item, the pick's lot is not handed over")
    @org.junit.jupiter.params.provider.MethodSource("r117Link_picksTheNameLeavesForAnotherItem")
    void r117Link_aPickGivenUpForANameThatStatesAnotherItemLeavesTheOrderWithoutAnItem(String generic, String form,
            String strength, String unit, String otherForm, String otherStrength, String otherUnit, String name) {
        com.example.hms.model.medication.MedicationCatalogItem picked = r117Link_itemOf(generic, form, strength, unit);
        com.example.hms.model.medication.MedicationCatalogItem other = r117Link_itemOf(generic, otherForm, otherStrength, otherUnit);
        PrescriptionRequestDTO request = r117Link_typed(name);
        request.setCatalogPickGivenUp(true);
        catalogueHolds(picked, other);

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isNull();
        Prescription unlinked = new Prescription();
        unlinked.setId(UUID.randomUUID());
        unlinked.setMedicationName(name);
        assertThat(com.example.hms.service.pharmacy.DispenseVerificationService.classify(unlinked, null, picked)
            .isPrescribedProduct()).as("the lot of the item that was picked").isFalse();
        if ("Paracétamol 1 g".equals(name)) {
            // « Paracétamol 1 g »: only the 1 g lot is the order's product. (« 4 mg 1 ml » is not read as the
            // ampoule's 4 mg/mL at the hand-over, nor « 1 g 8 cp » as 1 g, on this branch as before it: the
            // pharmacist asks.)
            assertThat(com.example.hms.service.pharmacy.DispenseVerificationService.classify(unlinked, null, other)
                .isPrescribedProduct()).as("the lot of the item the name states").isTrue();
        }
    }

    /**
     * Fourth review of #1819: typed with no pick at a hospital whose one match is the item, a name is linked as
     * it always was, whatever way its strength is written; no list of everyday names decides it.
     */
    @ParameterizedTest(name = "\"{0}\" typed alone at a hospital whose one match is {1} [{3} {4}]: linked, its lot handed over")
    @org.junit.jupiter.params.provider.CsvSource(nullValues = "-", delimiter = '|', value = {
        "Lévothyroxine 100 | Lévothyroxine | Comprimé | 100 | µg | -",
        "Misoprostol 200 | Misoprostol | Comprimé | 200 | mcg | -",
        "Salbutamol 100 | Salbutamol | Aérosol | 100 | µg | -",
        "Cotrimoxazole 480 | Cotrimoxazole | Comprimé | 400/80 | mg | -",
        "Augmentin 625 | Amoxicilline/acide clavulanique | Comprimé | 500/125 | mg | Augmentin",
        "Amoxicilline 250 sirop | Amoxicilline | Sirop | 250 | mg/5 mL | -",
        "Gentamicine 80 mg | Gentamicine | Solution injectable | 40 | mg/mL | -",
        "Magnésium sulfate 5 g | Magnésium sulfate | Solution injectable | 500 | mg/mL | -",
        "Ringer lactate 500 ml | Ringer lactate | Solution pour perfusion | 500 | mL | -",
        "Benzathine benzylpénicilline 2,4 MUI | Benzathine benzylpénicilline | Poudre pour injection | 2,4 | MUI | -",
        "Paracétamol 1000 mg / 2 tablets | Paracétamol | Comprimé | 1 | g | -",
        "Paracétamol 1.000 mg | Paracétamol | Comprimé | 500 | mg | -",
        // Fifth review of #1819: a word for the double strength or the way it is given is no ingredient.
        "Cotrimoxazole forte 960 mg | Cotrimoxazole | Comprimé | 800/160 | mg | -",
        "Gentamicine IM 80 mg | Gentamicine | Solution injectable | 40 | mg/mL | -",
        "Paracétamol IV 1 g/100 ml | Paracétamol | Solution pour perfusion | 10 | mg/mL | -",
        "Ceftriaxone IV 1 g | Ceftriaxone | Poudre pour injection | 1 | g | -",
        "Ceftriaxone 1 g IM | Ceftriaxone | Poudre pour injection | 1 | g | -",
    })
    void r117Link_aNameTypedAloneWithNoPickIsLinkedToItsOneMatchAsItAlwaysWas(String name, String generic,
            String form, String strength, String unit, String brand) {
        com.example.hms.model.medication.MedicationCatalogItem item = r117Link_itemOf(generic, form, strength, unit);
        item.setBrandName(brand);
        PrescriptionRequestDTO request = r117Link_typed(name);
        catalogueHolds(item);

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isEqualTo(item.getId());
        r117Link_engineSaw(item, true);
        Prescription linked = new Prescription();
        linked.setId(UUID.randomUUID());
        linked.setMedicationName(name);
        linked.setMedicationCatalogItemId(item.getId());
        assertThat(com.example.hms.service.pharmacy.DispenseVerificationService.classify(linked, item, item))
            .isEqualTo(com.example.hms.service.pharmacy.DispensedProductMatch.PRESCRIBED);
    }

    /** Seventh review of #1819: an everyday name over a pick among several items gets one clear refusal. */
    @ParameterizedTest(name = "{0} [{1} {2} {3}] picked beside [{4} {5} {6}], renamed \"{7}\": refused on the pick")
    @org.junit.jupiter.params.provider.CsvSource(delimiter = '|', value = {
        "Paracétamol | Comprimé | 500 | mg | Suppositoire | 500 | mg | Paracétamol 500 mg 16 cp",
        "Paracétamol | Comprimé | 500 | mg | Comprimé | 1 | g | Paracétamol 500 mg 16 cp",
        "Cotrimoxazole | Comprimé | 400/80 | mg | Comprimé | 800/160 | mg | Cotrimoxazole 480 mg",
    })
    void r117Link_anEverydayNameOverAPickAmongSeveralIsRefusedOnThePick(String generic, String form,
            String strength, String unit, String otherForm, String otherStrength, String otherUnit, String name) {
        com.example.hms.model.medication.MedicationCatalogItem picked = r117Link_itemOf(generic, form, strength, unit);
        PrescriptionRequestDTO request = r117Link_typed(name);
        r117Link_picked(request, picked);
        catalogueHolds(picked, r117Link_itemOf(generic, otherForm, otherStrength, otherUnit));

        r117Link_refusedOnThePick(request);
    }

    /** Sixth review of #1819: the way it is given agrees with a picked injectable whose strength the name states. */
    @Test
    void r117Link_theWayItIsGivenStaysOnAPickedInjectable() {
        com.example.hms.model.medication.MedicationCatalogItem ampoule = r117Link_itemOf("Gentamicine", "Solution injectable", "40", "mg/mL");
        PrescriptionRequestDTO request = r117Link_typed("Gentamicine IV 40 mg/mL");
        r117Link_picked(request, ampoule);
        catalogueHolds(ampoule, r117Link_itemOf("Gentamicine", "Collyre", "0,3", "%"));

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isEqualTo(ampoule.getId());
        r117Link_engineSaw(ampoule, true);
    }

    /**
     * Seventh review of #1819: typed with no pick, the one item a name matches is linked whatever the name adds
     * (a route, a word for another form, a second ingredient), as it always was: the route alert and the strength
     * alert are raised on that link, and an unlinked order loses both.
     */
    @ParameterizedTest(name = "\"Paracétamol IV 1 g\", route IV, typed alone on the only tablet [{0} {1}]: linked, strength alert = {2}")
    @org.junit.jupiter.params.provider.CsvSource(delimiter = '|', value = {
        "1   | g  | false",
        "500 | mg | true",
    })
    void r117Link_aRouteWrittenInANameTypedAloneStillLinksTheOnlyItemSoItsAlertsAreRaised(String strength, String unit,
            boolean strengthAlert) {
        com.example.hms.model.medication.MedicationCatalogItem tablet = r117Link_item("Comprimé", strength, unit);
        PrescriptionRequestDTO request = r117Link_typed("Paracétamol IV 1 g");
        request.setRoute("IV");
        catalogueHolds(tablet);

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isEqualTo(tablet.getId());
        // The engine is given the tablet as the order's product, with the route: the route card is its rule's.
        r117Link_engineSaw(tablet, true);
        assertThat(com.example.hms.service.pharmacy.ProductStrength.disagreement("Paracétamol IV 1 g", tablet).isPresent())
            .isEqualTo(strengthAlert);
    }

    /** Eighth review of #1819: the words a label writes after its strength are known, and the pick is kept. */
    @ParameterizedTest(name = "{0} [{1} {2} {3}] picked among several, named \"{4}\": kept on the pick")
    @org.junit.jupiter.params.provider.CsvSource(delimiter = '|', value = {
        "Morphine | Comprimé LP | 10 | mg | Morphine 10 mg LP",
        "Paracétamol | Sirop | 120 | mg/5 mL | Paracétamol 120 mg/5 mL Sirop",
        "Salbutamol | Aérosol | 100 | µg/bouffée | Salbutamol 100 µg/bouffée Aérosol",
        "Insuline | Solution injectable | 100 | UI/mL | Insuline 100 UI/mL Solution injectable",
        // Tenth review of #1819: the item's strength written another way, with its unit.
        "Paracétamol | Comprimé | 500 | mg | Paracétamol 0,5 g",
        "Paracétamol | Comprimé pelliculé | 500 | mg | Paracétamol 500 mg comprimé pelliculé",
        "Paracétamol | Comprimé | 500 | mg | Paracétamol 500 mg comprimé",
        "Paracétamol | Comprimé | 500 | mg | Paracétamol 500 mg cp",
        "Lévothyroxine | Comprimé | 50 | mcg | Lévothyroxine 50 µg comprimé",
    })
    void r117Link_aLabelWhoseWordsAfterTheStrengthAreKnownStaysOnThePick(String generic, String form, String strength,
            String unit, String name) {
        com.example.hms.model.medication.MedicationCatalogItem picked = r117Link_itemOf(generic, form, strength, unit);
        PrescriptionRequestDTO request = r117Link_typed(name);
        r117Link_picked(request, picked);
        catalogueHolds(picked, r117Link_itemOf(generic, form, "7", "mg"));

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isEqualTo(picked.getId());
        r117Link_engineSaw(picked, true);
    }

    /**
     * Eighth review of #1819: an order stored without its item (its pick was refused, then given up) is still
     * judged at signature against the one item its name names, as it always was: the engine is given the
     * tablet as the product, with the route, so the route alert is raised.
     */
    @Test
    void r117Link_anOrderStoredWithoutItsItemIsJudgedAtSignatureAgainstTheOneItemItNames() {
        Prescription rx = signablePrescription(UUID.randomUUID());
        rx.setMedicationName("Paracétamol IV 1 g");
        rx.setRoute("IV");
        com.example.hms.model.medication.MedicationCatalogItem tablet = r117Link_item("Comprimé", "1", "g");
        when(catalogRepo.findByHospital_IdAndActiveTrue(eq(rx.getHospital().getId()), any()))
            .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(tablet)));

        prescriptionService.holdsAtSignatureOfSavedOrder(rx, UUID.randomUUID());

        verify(cdsRuleEngine, org.mockito.Mockito.atLeastOnce()).evaluateProposedPrescription(any(), any(),
            org.mockito.ArgumentMatchers.argThat((com.example.hms.cdshooks.rules.CdsRuleEngine.ProposedOrder o) ->
                o.catalogItem() == tablet && !o.productAmbiguous() && "IV".equals(o.route())));
    }

    /**
     * Ninth review of #1819: an order saved without its item after its pick was given up is judged at the save
     * as at the signature: the one tablet its name names is its product, so the route alert is raised.
     */
    @Test
    void r117Link_aGivenUpSaveIsJudgedAgainstTheOneItemItsNameNames() {
        com.example.hms.model.medication.MedicationCatalogItem tablet = r117Link_item("Comprimé", "1", "g");
        PrescriptionRequestDTO request = r117Link_typed("Paracétamol IV 1 g");
        request.setRoute("IV");
        request.setCatalogPickGivenUp(true);
        catalogueHolds(tablet);

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isNull();
        verify(cdsRuleEngine).evaluateProposedPrescription(eq(patient), eq(hospitalId),
            org.mockito.ArgumentMatchers.argThat((com.example.hms.cdshooks.rules.CdsRuleEngine.ProposedOrder o) ->
                o.catalogItem() == tablet && !o.productAmbiguous() && "IV".equals(o.route())));
    }

    /** The same on the edit of a signed order held for the pharmacist's clarification, which is not signed again. */
    @Test
    void r117Link_aGivenUpEditOfAnOrderHeldForClarificationIsJudgedAgainstTheOneItemItsNameNames() {
        UUID prescriptionId = UUID.randomUUID();
        com.example.hms.model.medication.MedicationCatalogItem tablet = r117Link_item("Comprimé", "1", "g");
        PrescriptionRequestDTO request = buildRequest();
        request.setMedicationName("Paracétamol IV 1 g");
        request.setMedicationCode(null);
        request.setRoute("IV");
        request.setCatalogPickGivenUp(true);
        Prescription existing = r117Link_linkedDraftBeingEdited(prescriptionId, tablet, true);
        existing.setMedicationName("Paracétamol 1 g Comprimé");
        existing.setStatus(com.example.hms.enums.PrescriptionStatus.PENDING_CLARIFICATION);
        when(catalogRepo.findByIdAndHospital_Id(tablet.getId(), hospitalId)).thenReturn(Optional.of(tablet));

        prescriptionService.updatePrescription(prescriptionId, request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isNull();
        verify(cdsRuleEngine).evaluateProposedPrescription(eq(patient), eq(hospitalId),
            org.mockito.ArgumentMatchers.argThat((com.example.hms.cdshooks.rules.CdsRuleEngine.ProposedOrder o) ->
                o.catalogItem() == tablet && !o.productAmbiguous() && "IV".equals(o.route())));
    }

    /** Tenth review of #1819: the item's own brand is a word of the pick. */
    @Test
    void r117Link_aPickRenamedByItsOwnBrandStaysOnThePick() {
        com.example.hms.model.medication.MedicationCatalogItem tablet = r117Link_tablet500();
        tablet.setBrandName("Doliprane");
        PrescriptionRequestDTO request = r117Link_typed("Doliprane 500 mg");
        r117Link_picked(request, tablet);
        catalogueHolds(tablet, r117Link_item("Comprimé", "1", "g"));

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isEqualTo(tablet.getId());
        r117Link_engineSaw(tablet, true);
    }

    /** Eleventh review of #1819: the word that sets the pick apart is only in its French name, or only in its brand. */
    @ParameterizedTest(name = "a controlled LP item (LP in its {0}) picked beside the plain tablet, renamed \"Morphine 10 mg\": pick the exact item")
    @org.junit.jupiter.params.provider.ValueSource(strings = {"name", "brand"})
    void r117Link_aControlledPickThatLostWhatSetItApartIsNotKept(String where) {
        com.example.hms.model.medication.MedicationCatalogItem lp = r117Link_itemOf("Morphine", "Comprimé", "10", "mg");
        lp.setControlled(true);
        if ("name".equals(where)) {
            lp.setNameFr("Morphine LP");
        } else {
            lp.setBrandName("Skenan LP");
        }
        com.example.hms.model.medication.MedicationCatalogItem plain = r117Link_itemOf("Morphine", "Comprimé", "10", "mg");
        plain.setControlled(true);
        PrescriptionRequestDTO request = r117Link_typed("Morphine 10 mg");
        r117Link_withAQuantity(request); // the refusal proved is the ambiguity's, not the missing quantity's
        r117Link_picked(request, lp);
        catalogueHolds(lp, plain);

        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class).hasMessageContaining("Several catalogue items match");
        assertThat(request.getMedicationCatalogItemId()).isNull();
        verify(prescriptionRepository, never()).save(any());
    }

    /**
     * Thirteenth review of #1819: a controlled pick is kept only when it is the one item the name matches. A
     * spelling the name match does not read as the pick's (« sulphate ») leaves only the plain neighbour
     * matched; the LP pick is refused, not kept.
     */
    @ParameterizedTest(name = "controlled Morphine sulfate LP picked beside plain Morphine, typed over as \"{0}\": refused, not kept")
    @org.junit.jupiter.params.provider.ValueSource(strings = {
        "Morphine sulphate 10 mg comprimé", "Morphine sulfat 10 mg comprimé", "Morphine sulfato 10 mg comprimé"})
    void r117Link_aControlledPickIsNotKeptUnderASpellingTheNameMatchDoesNotRead(String name) {
        com.example.hms.model.medication.MedicationCatalogItem lp = r117Link_itemOf("Morphine sulfate", "Comprimé LP", "10", "mg");
        lp.setControlled(true);
        com.example.hms.model.medication.MedicationCatalogItem plain = r117Link_itemOf("Morphine", "Comprimé", "10", "mg");
        plain.setControlled(true);
        PrescriptionRequestDTO request = r117Link_typed(name);
        r117Link_withAQuantity(request);
        r117Link_picked(request, lp);
        catalogueHolds(lp, plain);

        r117Link_refusedOnThePick(request);
    }

    /** Nor when the name matches no item at all. */
    @ParameterizedTest(name = "controlled Morphine LP picked, the only item, typed over as \"{0}\": refused on the pick")
    @org.junit.jupiter.params.provider.ValueSource(strings = {"Morphin 10 mg comprimé", "Morfina 10 mg comprimé", "Morphina 10 mg"})
    void r117Link_aControlledPickIsNotKeptUnderANameThatMatchesNoItem(String name) {
        com.example.hms.model.medication.MedicationCatalogItem lp = r117Link_itemOf("Morphine", "Comprimé LP", "10", "mg");
        lp.setControlled(true);
        PrescriptionRequestDTO request = r117Link_typed(name);
        r117Link_withAQuantity(request);
        r117Link_picked(request, lp);
        catalogueHolds(lp);

        r117Link_refusedOnThePick(request);
    }

    /**
     * Rex on #1819, not changed: an edit that keeps the stored name keeps the stored item, whatever pick the
     * request carries (another strength picked, then the original name typed back). The item linked is the one
     * the name states, as before this branch, where the pick was dropped at the first keystroke.
     */
    @Test
    void r117Link_anEditThatKeepsTheStoredNameKeepsTheStoredItemWhateverWasPickedMeanwhile() {
        UUID prescriptionId = UUID.randomUUID();
        com.example.hms.model.medication.MedicationCatalogItem tablet = r117Link_tablet500();
        com.example.hms.model.medication.MedicationCatalogItem oneGram = r117Link_item("Comprimé", "1", "g");
        PrescriptionRequestDTO request = buildRequest();
        request.setMedicationName("Paracétamol 500 mg Comprimé");
        request.setMedicationCode(null);
        request.setPickedCatalogItemId(oneGram.getId());
        r117Link_linkedDraftBeingEdited(prescriptionId, tablet, true);
        when(catalogRepo.findByIdAndHospital_Id(tablet.getId(), hospitalId)).thenReturn(Optional.of(tablet));

        prescriptionService.updatePrescription(prescriptionId, request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isEqualTo(tablet.getId());
        assertThat(com.example.hms.service.pharmacy.ProductStrength.relationOf("Paracétamol 500 mg Comprimé", tablet))
            .isEqualTo(com.example.hms.service.pharmacy.ProductStrength.NameRelation.SAME);
        r117Link_engineSaw(tablet, true);
    }

    /** A controlled order states its quantity: with one on the order, a refusal met is not the missing quantity's. */
    private void r117Link_withAQuantity(PrescriptionRequestDTO request) {
        Prescription order = mappedOrder();
        order.setQuantity(java.math.BigDecimal.TEN);
        stubCreateContext(request, order);
    }

    /**
     * Twelfth review of #1819: the neighbour is recorded under a shorter name, with no form, with no strength,
     * or only at another strength, so that no comparison finds it « as good »: the rule does not compare.
     */
    @ParameterizedTest(name = "controlled {0} [{1} {2} mg] picked beside {3} [{4} {5} {6}], renamed \"{7}\": pick the exact item")
    @org.junit.jupiter.params.provider.CsvSource(nullValues = "-", delimiter = '|', value = {
        "Morphine sulfate | Comprimé LP | 10 | Morphine | Comprimé | 10 | mg | Morphine sulfate 10 mg Comprimé",
        "Morphine sulfate | Comprimé LP | 10 | Morphine | Comprimé | 10 | mg | Morphine sulfate 10 mg",
        "Tramadol chlorhydrate | Gélule LP | 100 | Tramadol | Gélule | 100 | mg | Tramadol chlorhydrate 100 mg gélule",
        "Morphine sulfate | Comprimé LP | 10 | Morphine | - | 10 | mg | Morphine sulfate 10 mg Comprimé",
        "Morphine sulfate | Comprimé LP | 10 | Morphine | Comprimé | - | - | Morphine sulfate 10 mg Comprimé",
        "Morphine sulfate | Comprimé LP | 10 | Morphine | Comprimé | 10 | - | Morphine sulfate 10 mg Comprimé",
        "Morphine sulfate | Comprimé LP | 10 | Morphine | Comprimé | 30 | mg | Morphine sulfate 10 mg Comprimé",
    })
    void r117Link_aControlledPickAmongSeveralIsNeverKeptOnAnEditedName(String generic, String form, String strength,
            String otherGeneric, String otherForm, String otherStrength, String otherUnit, String name) {
        com.example.hms.model.medication.MedicationCatalogItem picked = r117Link_itemOf(generic, form, strength, "mg");
        picked.setControlled(true);
        com.example.hms.model.medication.MedicationCatalogItem other = r117Link_itemOf(otherGeneric, otherForm, otherStrength, otherUnit);
        other.setControlled(true);
        PrescriptionRequestDTO request = r117Link_typed(name);
        r117Link_withAQuantity(request);
        r117Link_picked(request, picked);
        catalogueHolds(picked, other);

        assertThatThrownBy(() -> prescriptionService.createPrescription(request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class).hasMessageContaining("Several catalogue items match");
        assertThat(request.getMedicationCatalogItemId()).isNull();
        verify(prescriptionRepository, never()).save(any());
    }

    /**
     * A label the prescriber did not touch is sent as the order's item, not as a pick (the portal moves it to
     * {@code pickedCatalogItemId} only once the name is typed in): it is the order's item whatever else the
     * name matches.
     */
    @Test
    void r117Link_anUntouchedLabelIsTheOrdersItemWhateverElseItsNameMatches() {
        com.example.hms.model.medication.MedicationCatalogItem plain = r117Link_itemOf("Morphine", "Comprimé", "10", "mg");
        plain.setControlled(true);
        PrescriptionRequestDTO request = r117Link_typed("Morphine 10 mg Comprimé");
        Prescription order = mappedOrder();
        order.setQuantity(java.math.BigDecimal.TEN);
        stubCreateContext(request, order);
        request.setMedicationCatalogItemId(plain.getId());
        when(catalogRepo.findByIdAndHospital_Id(plain.getId(), hospitalId)).thenReturn(Optional.of(plain));

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isEqualTo(plain.getId());
        r117Link_engineSaw(plain, true);
    }

    /** Other figures than the item's, their unit in quotation marks: typed alone, linked, the alert raised as before. */
    @ParameterizedTest(name = "\"{0}\" typed alone on the 20/120 mg item: linked, with its strength alert")
    @org.junit.jupiter.params.provider.ValueSource(strings = {
        "Artéméther-luméfantrine 40/240 'mg'", "Artéméther-luméfantrine 40/240 \u2019mg\u2019",
        "Artéméther-luméfantrine 80/480 'mg' comprimé"})
    void r117Link_otherFiguresWithAUnitWrittenApartStillRaiseTheConflictOnTheOneMatch(String name) {
        com.example.hms.model.medication.MedicationCatalogItem item =
            r117Link_itemOf("Artéméther-luméfantrine", "Comprimé", "20/120", "mg");
        PrescriptionRequestDTO request = r117Link_typed(name);
        catalogueHolds(item);

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isEqualTo(item.getId());
        assertThat(com.example.hms.service.pharmacy.ProductStrength.disagreement(name, item)).isPresent();
        r117Link_engineSaw(item, true);
    }

    /**
     * A unit outside the strength refuses the pick, and is not asked of the neighbours: the item beside the
     * pick that every word of the name fits still competes with it, and the pick is refused.
     */
    @Test
    void r117Link_aNeighbourIsNotJudgedByAUnitOutsideTheStrength() {
        com.example.hms.model.medication.MedicationCatalogItem picked =
            r117Link_itemOf("Lévothyroxine", "Comprimé", "50", "mcg");
        picked.setBrandName("L-Thyroxine");
        PrescriptionRequestDTO request = r117Link_typed("Lévothyroxine L 50 µg");
        r117Link_picked(request, picked);
        catalogueHolds(picked, r117Link_itemOf("Lévothyroxine", "Comprimé", "50", "mcg"));

        r117Link_refusedOnThePick(request);
    }

    /** A strength that is read and differs still links the one match, so the alert is raised on it. */
    @Test
    void r117Link_aStrengthThatIsReadAndDiffersStillRaisesTheConflictOnTheOneMatch() {
        com.example.hms.model.medication.MedicationCatalogItem tablet = r117Link_tablet500();
        PrescriptionRequestDTO request = r117Link_typed("Paracétamol 1 g");
        catalogueHolds(tablet);

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isEqualTo(tablet.getId());
        assertThat(com.example.hms.service.pharmacy.ProductStrength.disagreement("Paracétamol 1 g", tablet)).isPresent();
        r117Link_engineSaw(tablet, true);
    }

    private Prescription r117Link_linkedDraftBeingEdited(UUID prescriptionId, com.example.hms.model.medication.MedicationCatalogItem linked, boolean saved) {
        Prescription existing = new Prescription();
        existing.setId(prescriptionId);
        existing.setMedicationName("Paracétamol 500 mg Comprimé");
        existing.setMedicationCatalogItemId(linked.getId());
        UserRoleHospitalAssignment staffAssignment = new UserRoleHospitalAssignment();
        staffAssignment.setId(UUID.randomUUID());
        staffAssignment.setHospital(encounter.getHospital());
        staff.setAssignment(staffAssignment);
        UUID currentUser = staff.getUser().getId();
        when(prescriptionRepository.findByIdForUpdate(prescriptionId)).thenReturn(Optional.of(existing));
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(authService.getCurrentUserId()).thenReturn(currentUser);
        when(roleValidator.canCreatePrescription(currentUser, hospitalId)).thenReturn(true);
        if (saved) {
            when(prescriptionRepository.save(existing)).thenReturn(existing);
            when(prescriptionMapper.toResponseDTO(existing)).thenReturn(PrescriptionResponseDTO.builder().build());
        } else {
            when(catalogRepo.findByIdAndHospital_Id(linked.getId(), hospitalId)).thenReturn(Optional.of(linked));
        }
        lenient().when(catalogRepo.findByHospital_IdAndActiveTrue(eq(hospitalId), any()))
            .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(linked)));
        return existing;
    }

    /** Second review of #1819 (M-A): on an edit the stored item is the pick, and the refusal is the same. */
    @ParameterizedTest(name = "a linked draft renamed \"{0}\" is refused on the pick")
    @org.junit.jupiter.params.provider.ValueSource(strings = {
        "Paracétamol 500 mg sirop", "Paracétamol/caféine 500/65 mg", "Paracétamol 500 mg + codéine",
        "Paracétamol 500 mg LP"})
    void r117Link_anEditThatNoLongerAgreesWithTheStoredItemIsRefusedOnThePick(String name) {
        UUID prescriptionId = UUID.randomUUID();
        com.example.hms.model.medication.MedicationCatalogItem tablet = r117Link_tablet500();
        PrescriptionRequestDTO request = buildRequest();
        request.setMedicationName(name);
        request.setMedicationCode(null);
        r117Link_linkedDraftBeingEdited(prescriptionId, tablet, false);

        assertThatThrownBy(() -> prescriptionService.updatePrescription(prescriptionId, request, Locale.ENGLISH))
            .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class,
                refusal -> assertThat(refusal.getField()).isEqualTo("pickedCatalogItemId"));
        verify(prescriptionRepository, never()).save(any());
    }

    /** The prescriber told, the edit says the pick is given up: it is saved without the item, not refused again. */
    @ParameterizedTest(name = "a linked draft renamed \"{0}\", the pick given up, is saved without its item")
    @org.junit.jupiter.params.provider.ValueSource(strings = {
        "Paracétamol 500 mg sirop", "Paracétamol/caféine 500/65 mg", "Paracétamol 500 mg + codéine",
        "Paracétamol 500 mg LP"})
    void r117Link_anEditThatGivesThePickUpIsSavedWithoutTheItem(String name) {
        UUID prescriptionId = UUID.randomUUID();
        com.example.hms.model.medication.MedicationCatalogItem tablet = r117Link_tablet500();
        PrescriptionRequestDTO request = buildRequest();
        request.setMedicationName(name);
        request.setMedicationCode(null);
        request.setCatalogPickGivenUp(true);
        r117Link_linkedDraftBeingEdited(prescriptionId, tablet, true);
        when(catalogRepo.findByIdAndHospital_Id(tablet.getId(), hospitalId)).thenReturn(Optional.of(tablet));

        prescriptionService.updatePrescription(prescriptionId, request, Locale.ENGLISH);

        assertThat(request.getPickedCatalogItemId()).isNull();
        assertThat(request.getMedicationCatalogItemId()).isNull();
        // Ninth review of #1819: without its link, the order is still judged against the one item its name
        // names, as at the signature: its alerts are raised at the save.
        r117Link_engineSaw(tablet, true);
    }

    /**
     * A pick given up under a name that states another strength than the one item named: the item is linked as
     * it always was, so the strength alert is raised on it; the foreign word does not take the alert away.
     */
    @ParameterizedTest(name = "a linked draft renamed \"{0}\", the pick given up, keeps the item its strength contradicts")
    @org.junit.jupiter.params.provider.ValueSource(strings = {
        "Paracétamol 1 g LP", "Paracétamol 1 g comprimé pelliculé",
        // The word that is not the item's stands before the strength, or names another form or ingredient.
        "Paracétamol LP 1 g", "Paracétamol 1 g IV", "Paracétamol 1 g sirop", "Paracétamol + codéine 1 g"})
    void r117Link_aGivenUpPickWhoseNameStatesAnotherStrengthIsLinkedSoTheAlertIsRaised(String name) {
        UUID prescriptionId = UUID.randomUUID();
        com.example.hms.model.medication.MedicationCatalogItem tablet = r117Link_tablet500();
        PrescriptionRequestDTO request = buildRequest();
        request.setMedicationName(name);
        request.setMedicationCode(null);
        request.setCatalogPickGivenUp(true);
        r117Link_linkedDraftBeingEdited(prescriptionId, tablet, true);
        when(catalogRepo.findByIdAndHospital_Id(tablet.getId(), hospitalId)).thenReturn(Optional.of(tablet));

        prescriptionService.updatePrescription(prescriptionId, request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isEqualTo(tablet.getId());
        assertThat(com.example.hms.service.pharmacy.ProductStrength.disagreement(name, tablet)).isPresent();
        r117Link_engineSaw(tablet, true);
    }

    /** The same on a new order: typed again after the refusal, the pick given up. */
    @ParameterizedTest(name = "a new order named \"{0}\", the pick given up, is linked to the item its strength contradicts")
    @org.junit.jupiter.params.provider.ValueSource(strings = {
        "Paracétamol 1 g LP", "Paracétamol 1 g comprimé pelliculé",
        // The word that is not the item's stands before the strength, or names another form or ingredient.
        "Paracétamol LP 1 g", "Paracétamol 1 g IV", "Paracétamol 1 g sirop", "Paracétamol + codéine 1 g"})
    void r117Link_aNewOrderWhosePickWasGivenUpIsLinkedWhenItsNameStatesAnotherStrength(String name) {
        com.example.hms.model.medication.MedicationCatalogItem tablet = r117Link_tablet500();
        PrescriptionRequestDTO request = r117Link_typed(name);
        request.setCatalogPickGivenUp(true);
        catalogueHolds(tablet);

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isEqualTo(tablet.getId());
        assertThat(com.example.hms.service.pharmacy.ProductStrength.disagreement(name, tablet)).isPresent();
        r117Link_engineSaw(tablet, true);
    }

    /**
     * Recorded, not decided here: an order stored without an item under « 500 mg LP », edited later in its
     * frequency only (no answer sent with the edit).
     */
    @Test
    void r117Link_anOrderStoredWithoutAnItemUnderAForeignWordEditedInItsFrequencyOnly() {
        UUID prescriptionId = UUID.randomUUID();
        com.example.hms.model.medication.MedicationCatalogItem tablet = r117Link_tablet500();
        PrescriptionRequestDTO request = buildRequest();
        request.setMedicationName("Paracétamol 500 mg LP");
        request.setMedicationCode(null);
        request.setFrequency("q8h");
        strengthConflict_unlinkedOrderBeingEdited(prescriptionId, "Paracétamol 500 mg LP");
        catalogueHolds(tablet);

        prescriptionService.updatePrescription(prescriptionId, request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isEqualTo(tablet.getId());
    }

    /** The answer says nothing of an edit that keeps the name: the order keeps its item. */
    @Test
    void r117Link_givingThePickUpDoesNotUnlinkAnEditThatKeepsTheName() {
        UUID prescriptionId = UUID.randomUUID();
        com.example.hms.model.medication.MedicationCatalogItem tablet = r117Link_tablet500();
        PrescriptionRequestDTO request = buildRequest();
        request.setMedicationName("Paracétamol 500 mg Comprimé");
        request.setMedicationCode(null);
        request.setCatalogPickGivenUp(true);
        r117Link_linkedDraftBeingEdited(prescriptionId, tablet, true);
        when(catalogRepo.findByIdAndHospital_Id(tablet.getId(), hospitalId)).thenReturn(Optional.of(tablet));

        prescriptionService.updatePrescription(prescriptionId, request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isEqualTo(tablet.getId());
    }

    /**
     * Seventh review of #1819: a word for another form, with no strength, is linked to the one item named as it
     * always was: the alerts are raised on that link.
     */
    @Test
    void r117Link_aSyrupNamedWithNoStrengthIsLinkedToTheOneTabletItemAsBefore() {
        com.example.hms.model.medication.MedicationCatalogItem tablet = r117Link_tablet500();
        PrescriptionRequestDTO request = r117Link_typed("Paracétamol sirop");
        catalogueHolds(tablet);

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isEqualTo(tablet.getId());
        r117Link_engineSaw(tablet, true);
    }

    /**
     * Review of #1819: an order answered « without catalogue item » against the 500 mg tablet is not linked, on a
     * later edit that keeps its name, to the 1 g item its name states.
     */
    @Test
    void r117Link_anOrderWrittenWithoutAnItemIsNotLinkedLaterToTheItemOfTheStrengthItNames() {
        UUID prescriptionId = UUID.randomUUID();
        PrescriptionRequestDTO request = buildRequest();
        request.setMedicationName("Paracétamol 1 g");
        request.setMedicationCode(null);
        request.setFrequency("q8h");
        strengthConflict_unlinkedOrderBeingEdited(prescriptionId, "Paracétamol 1 g");
        catalogueHolds(r117Link_tablet500(), r117Link_item("Comprimé", "1", "g"));

        prescriptionService.updatePrescription(prescriptionId, request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isNull();
        verify(cdsRuleEngine).evaluateProposedPrescription(eq(patient), eq(hospitalId),
            org.mockito.ArgumentMatchers.argThat(
                com.example.hms.cdshooks.rules.CdsRuleEngine.ProposedOrder::productAmbiguous));
    }

    /** Review of #1819: a stored code that names an item withdrawn from the catalogue links nothing. */
    @Test
    void r117Link_aStoredCodeOfAWithdrawnItemIsNotResolved() {
        UUID prescriptionId = UUID.randomUUID();
        com.example.hms.model.medication.MedicationCatalogItem withdrawn = r117Link_tablet500();
        withdrawn.setCode("PARA500");
        withdrawn.setActive(false);
        PrescriptionRequestDTO request = buildRequest();
        request.setMedicationName("Paracétamol 1 g");
        request.setMedicationCode(null);
        request.setFrequency("q8h");
        Prescription existing = strengthConflict_unlinkedOrderBeingEdited(prescriptionId, "Paracétamol 1 g");
        existing.setMedicationCode("PARA500");
        when(catalogRepo.findByHospitalIdAndCode(hospitalId, "PARA500")).thenReturn(Optional.of(withdrawn));
        catalogueHolds();

        prescriptionService.updatePrescription(prescriptionId, request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isNull();
        assertThat(request.getMedicationCode()).isNull();
    }

    /** The explicit way out still leaves the pick: the order is written without an item, the pick or not. */
    @Test
    void r117Link_theWayOutWithoutAnItemLeavesAPickTheNameContradicts() {
        com.example.hms.model.medication.MedicationCatalogItem tablet = r117Link_tablet500();
        PrescriptionRequestDTO request = r117Link_typed("Paracétamol 1 g");
        r117Link_picked(request, tablet);
        request.setStrengthConflictResolution("WITHOUT_CATALOGUE_ITEM");
        catalogueHolds(tablet, r117Link_syrup());

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isNull();
        verify(cdsRuleEngine).evaluateProposedPrescription(eq(patient), eq(hospitalId),
            org.mockito.ArgumentMatchers.argThat(
                com.example.hms.cdshooks.rules.CdsRuleEngine.ProposedOrder::productAmbiguous));
    }

    /** The way out is an explicit answer: the order is not then linked to another item its name happens to state. */
    @Test
    void r117Link_theWayOutWithoutAnItemLinksNoOtherItemEither() {
        com.example.hms.model.medication.MedicationCatalogItem tablet = r117Link_tablet500();
        PrescriptionRequestDTO request = r117Link_typed("Paracétamol 1 g");
        r117Link_picked(request, tablet);
        request.setStrengthConflictResolution("WITHOUT_CATALOGUE_ITEM");
        catalogueHolds(tablet, r117Link_item("Comprimé", "1", "g"));

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isNull();
    }

    /** The edit of a saved order: its item is the pick, whatever the client sent. */
    @Test
    void r117Link_anEditThatChangesTheStrengthInTheNameKeepsTheOrdersItemSoTheAlertIsRaised() {
        UUID prescriptionId = UUID.randomUUID();
        com.example.hms.model.medication.MedicationCatalogItem tablet = r117Link_tablet500();
        PrescriptionRequestDTO request = buildRequest();
        request.setMedicationName("Paracétamol 1 g");
        request.setMedicationCode(null);
        Prescription existing = strengthConflict_unlinkedOrderBeingEdited(prescriptionId, "Paracétamol 500 mg");
        existing.setMedicationCatalogItemId(tablet.getId());
        when(catalogRepo.findByIdAndHospital_Id(tablet.getId(), hospitalId)).thenReturn(Optional.of(tablet));
        catalogueHolds(r117Link_item("Comprimé", "250", "mg"), tablet);

        prescriptionService.updatePrescription(prescriptionId, request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isEqualTo(tablet.getId());
        r117Link_engineSaw(tablet, true);
    }

    /** Review of #1805: a legacy order identified by its code alone is not an order written without an item. */
    @Test
    void r117Link_aSameNameEditOfACodeOnlyOrderResolvesItsStoredCodeSoTheAlertIsRaised() {
        UUID prescriptionId = UUID.randomUUID();
        com.example.hms.model.medication.MedicationCatalogItem tablet = r117Link_tablet500();
        tablet.setCode("PARA500");
        PrescriptionRequestDTO request = buildRequest();
        request.setMedicationName("Paracétamol 1 g");
        request.setMedicationCode(null);
        request.setFrequency("q8h");
        Prescription existing = strengthConflict_unlinkedOrderBeingEdited(prescriptionId, "Paracétamol 1 g");
        existing.setMedicationCode("PARA500");
        when(catalogRepo.findByHospitalIdAndCode(hospitalId, "PARA500")).thenReturn(Optional.of(tablet));
        lenient().when(catalogRepo.findByHospital_IdAndActiveTrue(eq(hospitalId), any()))
            .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(tablet)));

        prescriptionService.updatePrescription(prescriptionId, request, Locale.ENGLISH);

        // Linked to the item its code names, and judged against it as the ordered product.
        assertThat(request.getMedicationCatalogItemId()).isEqualTo(tablet.getId());
        assertThat(request.getMedicationCode()).isEqualTo("PARA500");
        r117Link_engineSaw(tablet, true);
    }

    /** A stored code that names no item of this hospital says nothing: the order stays as it was written. */
    @Test
    void r117Link_anOrderWrittenWithoutAnItemUnderAnOutsideCodeStaysWithoutOne() {
        UUID prescriptionId = UUID.randomUUID();
        com.example.hms.model.medication.MedicationCatalogItem tablet = r117Link_tablet500();
        PrescriptionRequestDTO request = buildRequest();
        request.setMedicationName("Paracétamol 1 g");
        request.setMedicationCode(null);
        request.setFrequency("q8h");
        Prescription existing = strengthConflict_unlinkedOrderBeingEdited(prescriptionId, "Paracétamol 1 g");
        existing.setMedicationCode("RX-161");
        when(catalogRepo.findByHospitalIdAndCode(hospitalId, "RX-161")).thenReturn(Optional.empty());
        catalogueHolds(tablet);

        prescriptionService.updatePrescription(prescriptionId, request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isNull();
        assertThat(request.getMedicationCode()).isNull();
        r117Link_engineSaw(tablet, false);
    }

    /** The way out still works on such an order: the answer leaves the item, and the stored code goes with it. */
    @Test
    void r117Link_theWayOutOnACodeOnlyOrderDropsItsStoredCode() {
        UUID prescriptionId = UUID.randomUUID();
        com.example.hms.model.medication.MedicationCatalogItem tablet = r117Link_tablet500();
        tablet.setCode("PARA500");
        PrescriptionRequestDTO request = buildRequest();
        request.setMedicationName("Paracétamol 1 g");
        request.setMedicationCode(null);
        request.setStrengthConflictResolution("WITHOUT_CATALOGUE_ITEM");
        Prescription existing = strengthConflict_unlinkedOrderBeingEdited(prescriptionId, "Paracétamol 1 g");
        existing.setMedicationCode("PARA500");
        when(catalogRepo.findByHospitalIdAndCode(hospitalId, "PARA500")).thenReturn(Optional.of(tablet));
        catalogueHolds(tablet);

        prescriptionService.updatePrescription(prescriptionId, request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isNull();
        assertThat(request.getMedicationCode()).isNull();
        assertThat(existing.getMedicationCode()).isNull();
        r117Link_engineSaw(tablet, false);
    }

    /** The rule kept: an order written without an item, its name unchanged, stays without one at two items too. */
    @Test
    void r117Link_anOrderWrittenWithoutAnItemStaysWithoutOneAtAHospitalWithTwoItems() {
        UUID prescriptionId = UUID.randomUUID();
        PrescriptionRequestDTO request = buildRequest();
        request.setMedicationName("Paracétamol 1 g comprimé");
        request.setMedicationCode(null);
        request.setFrequency("q8h");
        strengthConflict_unlinkedOrderBeingEdited(prescriptionId, "Paracétamol 1 g comprimé");
        catalogueHolds(r117Link_tablet500(), r117Link_syrup());

        prescriptionService.updatePrescription(prescriptionId, request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isNull();
        verify(cdsRuleEngine).evaluateProposedPrescription(eq(patient), eq(hospitalId),
            org.mockito.ArgumentMatchers.argThat(
                com.example.hms.cdshooks.rules.CdsRuleEngine.ProposedOrder::productAmbiguous));
    }

    /** Defect 3: a syrup typed at a hospital whose one item is the tablet is not linked to the tablet. */
    @Test
    void r117Link_aNameOfAnotherFormIsNotLinkedToTheOneItemItNames() {
        com.example.hms.model.medication.MedicationCatalogItem tablet = r117Link_tablet500();
        PrescriptionRequestDTO request = r117Link_typed("Paracétamol 120 mg/5 mL sirop");
        catalogueHolds(tablet);

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        // The tablet is kept for the dose limits only: the volume is then read at the name's own concentration.
        assertThat(request.getMedicationCatalogItemId()).isNull();
        r117Link_engineSaw(tablet, false);
    }

    @Test
    void r117Link_aTabletNamedAtAHospitalWhoseOneItemIsTheSyrupIsNotLinkedEither() {
        com.example.hms.model.medication.MedicationCatalogItem syrup = r117Link_syrup();
        PrescriptionRequestDTO request = r117Link_typed("Paracétamol 500 mg comprimé");
        catalogueHolds(syrup);

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isNull();
        r117Link_engineSaw(syrup, false);
    }

    /** Picked outright, the item of another form stays the order's: the engine raises the alert on it. */
    @Test
    void r117Link_anItemOfAnotherFormPickedOutrightStaysLinked() {
        com.example.hms.model.medication.MedicationCatalogItem tablet = r117Link_tablet500();
        PrescriptionRequestDTO request = r117Link_typed("Paracétamol 120 mg/5 mL sirop");
        request.setMedicationCatalogItemId(tablet.getId());
        when(catalogRepo.findByIdAndHospital_Id(tablet.getId(), hospitalId)).thenReturn(Optional.of(tablet));

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isEqualTo(tablet.getId());
        r117Link_engineSaw(tablet, true);
    }

    @Test
    void r117Link_aControlledItemOfAnotherFormIsStillLinkedByItsName() {
        com.example.hms.model.medication.MedicationCatalogItem tablet = r117Link_tablet500();
        tablet.setControlled(true);
        PrescriptionRequestDTO request = buildRequest();
        request.setMedicationName("Paracétamol 120 mg/5 mL sirop");
        request.setMedicationCode(null);
        request.setQuantity(java.math.BigDecimal.TEN);
        Prescription mapped = mappedOrder();
        mapped.setQuantity(java.math.BigDecimal.TEN); // the mapper copies the request's quantity
        stubCreateContext(request, mapped);
        catalogueHolds(tablet);

        prescriptionService.createPrescription(request, Locale.ENGLISH);

        assertThat(request.getMedicationCatalogItemId()).isEqualTo(tablet.getId());
    }

    /**
     * The signature reads a stored order as the save left it. Review of #1819: an order stored without an item
     * at a hospital with several is not given one by reading its name (it was answered « without catalogue
     * item », or written before a name could choose): the strictest is kept for the limits only, as it was.
     */
    @ParameterizedTest(name = "signing an unlinked \"{0}\": the tablet is the product = {1}")
    @org.junit.jupiter.params.provider.CsvSource(delimiter = '|', value = {
        "Paracétamol 500 mg comprimé   | false",
        "Paracétamol 1 g comprimé      | false",
    })
    void r117Link_theSignatureReadsAnUnlinkedOrderAtTwoItemsAsTheSaveDoes(String name, boolean theProduct) {
        UUID prescriberUserId = UUID.randomUUID();
        Prescription rx = signablePrescription(prescriberUserId);
        rx.setMedicationName(name);
        com.example.hms.model.medication.MedicationCatalogItem tablet = r117Link_tablet500();
        when(prescriptionRepository.findById(rx.getId())).thenReturn(java.util.Optional.of(rx));
        when(roleValidator.requireActiveHospitalId()).thenReturn(rx.getHospital().getId());
        when(roleValidator.getCurrentUserId()).thenReturn(prescriberUserId);
        when(prescriptionRepository.save(any(Prescription.class))).thenAnswer(i -> i.getArgument(0));
        when(prescriptionMapper.toResponseDTO(any(Prescription.class))).thenReturn(new PrescriptionResponseDTO());
        when(catalogRepo.findByHospital_IdAndActiveTrue(eq(rx.getHospital().getId()), any()))
            .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(tablet, r117Link_syrup())));

        prescriptionService.signPrescription(rx.getId(), null, Locale.ENGLISH);

        verify(cdsRuleEngine).evaluateProposedPrescription(any(), any(), org.mockito.ArgumentMatchers.argThat(
            o -> o.catalogItem() == tablet && o.productAmbiguous() != theProduct));
    }
}

package com.example.hms.service.impl;

import com.example.hms.enums.AdmissionStatus;
import com.example.hms.enums.DischargeDisposition;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.AdmissionMapper;
import com.example.hms.model.Admission;
import com.example.hms.model.AdmissionOrderSet;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.Staff;
import com.example.hms.payload.dto.AdmissionDischargeRequestDTO;
import com.example.hms.payload.dto.AdmissionOrderSetResponseDTO;
import com.example.hms.payload.dto.AdmissionRequestDTO;
import com.example.hms.payload.dto.AdmissionResponseDTO;
import com.example.hms.payload.dto.AdmissionUpdateRequestDTO;
import com.example.hms.repository.AdmissionOrderSetRepository;
import com.example.hms.repository.AdmissionRepository;
import com.example.hms.repository.DepartmentRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.service.EncounterAutoCompletionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import java.util.Map;
import java.util.Set;
import com.example.hms.enums.SensitivityCategory;

@org.junit.jupiter.api.extension.ExtendWith(com.example.hms.i18n.EnglishMessageBundles.class)
@ExtendWith(MockitoExtension.class)
class AdmissionServiceImplTest {

    @Mock private AdmissionRepository admissionRepository;
    @Mock private AdmissionOrderSetRepository orderSetRepository;
    @Mock private PatientRepository patientRepository;
    @Mock private com.example.hms.repository.PatientHospitalRegistrationRepository registrationRepository;
    @Mock private HospitalRepository hospitalRepository;
    @Mock private StaffRepository staffRepository;
    @Mock private DepartmentRepository departmentRepository;
    @Mock private EncounterAutoCompletionService encounterAutoCompletion;
    @Mock private com.example.hms.service.AdmissionStayEncounterService stayEncounters;
    @Mock private com.example.hms.service.BedAssignmentService bedAssignmentService;
    @Mock private AdmissionMapper admissionMapper;
    @Mock private com.example.hms.utility.RoleValidator roleValidator;
    @Mock private com.example.hms.service.recordaccess.RecordAccessPolicy recordAccessPolicy;
    @Mock private com.example.hms.service.recordaccess.CrossHospitalReachRecorder reachRecorder;
    @Mock private com.example.hms.service.recordaccess.SensitivityClassifier sensitivityClassifier;
    @Mock private com.example.hms.service.recordaccess.BreakGlassGate breakGlassGate;
    @Mock private com.example.hms.repository.BillingInvoiceRepository billingInvoiceRepository;

    @Mock private jakarta.persistence.EntityManager entityManager;

    @InjectMocks
    private AdmissionServiceImpl service;

    private UUID patientId, hospitalId, staffId, admissionId;
    private Patient patient;
    private Hospital hospital;
    private Staff staff;

    @BeforeEach
    void setUp() {
        org.springframework.test.util.ReflectionTestUtils.setField(service, "entityManager", entityManager);
        patientId = UUID.randomUUID();
        hospitalId = UUID.randomUUID();
        staffId = UUID.randomUUID();
        admissionId = UUID.randomUUID();
        patient = new Patient(); patient.setId(patientId);
        hospital = Hospital.builder().build(); hospital.setId(hospitalId);
        staff = new Staff(); staff.setId(staffId);
        com.example.hms.model.User staffUser = new com.example.hms.model.User();
        staffUser.setId(UUID.randomUUID());
        staff.setUser(staffUser);
        com.example.hms.security.CallerIdentityTestSupport.actAs(staff, hospital);
        // The admitting provider is a doctor unless a test says otherwise.
        org.mockito.Mockito.lenient().when(roleValidator.isDoctor(staffUser.getId(), hospitalId)).thenReturn(true);
        org.mockito.Mockito.lenient().when(roleValidator.getCurrentUserId()).thenReturn(staffUser.getId());
        // QA D262: the patient is registered at the admitting hospital unless a test says otherwise.
        org.mockito.Mockito.lenient().when(registrationRepository.existsByPatientIdAndHospitalId(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any())).thenReturn(true);
    }

    @org.junit.jupiter.api.AfterEach
    void clearCallerIdentity() {
        com.example.hms.security.CallerIdentityTestSupport.clear();
    }

    @Test
    void admitPatient_refusesANurseAsAdmittingProvider() {
        // QA D84: a nurse was accepted as admitting physician.
        AdmissionRequestDTO request = new AdmissionRequestDTO();
        request.setPatientId(patientId);
        request.setHospitalId(hospitalId);
        request.setAdmittingProviderId(staffId);
        // The caller is a doctor; the provider she names is a nurse.
        UUID doctorCaller = UUID.randomUUID();
        when(roleValidator.getCurrentUserId()).thenReturn(doctorCaller);
        when(roleValidator.isDoctor(doctorCaller, hospitalId)).thenReturn(true);
        when(roleValidator.isDoctor(staff.getUser().getId(), hospitalId)).thenReturn(false);
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));

        assertThatThrownBy(() -> service.admitPatient(request))
            .isInstanceOf(com.example.hms.exception.BusinessException.class)
            .hasMessageContaining("The admitting and attending providers must be physicians at this hospital.");
        verify(admissionRepository, never()).save(any());
    }

    /** Policy 2: the caller is a midwife (not a physician) at the hospital, and is the admitting provider. */
    private AdmissionRequestDTO midwifeRequest(com.example.hms.enums.AdmissionType type) {
        UUID midwifeUserId = staff.getUser().getId();
        org.mockito.Mockito.lenient().when(roleValidator.isDoctor(midwifeUserId, hospitalId)).thenReturn(false);
        org.mockito.Mockito.lenient().when(roleValidator.getCurrentUserId()).thenReturn(midwifeUserId);
        org.mockito.Mockito.lenient().when(roleValidator.isMidwife(midwifeUserId, hospitalId)).thenReturn(true);
        AdmissionRequestDTO request = new AdmissionRequestDTO();
        request.setPatientId(patientId);
        request.setHospitalId(hospitalId);
        request.setAdmittingProviderId(staffId);
        request.setAdmissionType(type);
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        return request;
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "ROLE_MIDWIFE,sourceOrderSetId", "ROLE_MIDWIFE,sourceOrderSetVersion", "ROLE_MIDWIFE,orderingStaffId",
        "ROLE_DOCTOR,sourceOrderSetId", "ROLE_DOCTOR,sourceOrderSetVersion", "ROLE_DOCTOR,orderingStaffId"
    })
    void onlyAppliedSetsSupplyInstructionMetadata(String role, String key) {
        var context = org.springframework.security.core.context.SecurityContextHolder.getContext();
        var prior = context.getAuthentication();
        try {
            context.setAuthentication(new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
                staff.getUser(), null, java.util.List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority(role))));
            var request = new AdmissionRequestDTO();
            request.setCustomOrders(java.util.List.of(java.util.Map.of("note", "existing"), java.util.Map.of(key, "example")));
            assertThatThrownBy(() -> service.admitPatient(request))
                .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class,
                    failure -> assertThat(failure.getField()).isEqualTo("customOrders"));
            verify(admissionRepository, never()).save(any());
        } finally {
            context.setAuthentication(prior);
        }
    }

    @Test
    void midwifeAdmitsAWomanInLabour() {
        patient.setGender("FEMALE");
        AdmissionRequestDTO request = midwifeRequest(com.example.hms.enums.AdmissionType.LABOR_DELIVERY);
        Admission admission = new Admission();
        admission.setId(admissionId);
        AdmissionResponseDTO response = new AdmissionResponseDTO();
        when(admissionRepository.save(any(Admission.class))).thenReturn(admission);
        when(admissionMapper.toResponseDTO(admission)).thenReturn(response);

        assertThat(service.admitPatient(request)).isEqualTo(response);
    }

    // ── r53 (provisional rule 2026-11-14): a minor's labour admission is never blocked; it opens a review ──

    private com.example.hms.service.safeguarding.SafeguardingReviewWorker r53SafeguardingWorker;

    /** The real screen, with its after-commit worker mocked (no transaction here, so it runs at once). */
    private void wireSafeguarding() {
        r53SafeguardingWorker = org.mockito.Mockito.mock(com.example.hms.service.safeguarding.SafeguardingReviewWorker.class);
        service.setMinorLabourSafeguarding(
            new com.example.hms.service.safeguarding.MinorLabourSafeguarding(r53SafeguardingWorker));
        when(admissionRepository.save(any(Admission.class))).thenAnswer(inv -> {
            Admission saved = inv.getArgument(0);
            saved.setId(admissionId);
            return saved;
        });
        when(admissionMapper.toResponseDTO(any(Admission.class))).thenReturn(new AdmissionResponseDTO());
    }

    private AdmissionRequestDTO labourAdmissionOfAgedYears(int years) {
        patient.setGender("FEMALE");
        patient.setDateOfBirth(java.time.LocalDate.now().minusYears(years).minusDays(1));
        AdmissionRequestDTO request = midwifeRequest(com.example.hms.enums.AdmissionType.LABOR_DELIVERY);
        request.setAdmissionDateTime(java.time.LocalDateTime.now());
        return request;
    }

    @Test
    void r53_aTenYearOldInLabourIsAdmittedAtOnceAndOpensAnUrgentSafeguardingReview() {
        wireSafeguarding();
        AdmissionRequestDTO request = labourAdmissionOfAgedYears(10);

        assertThat(service.admitPatient(request)).isNotNull();

        verify(admissionRepository).save(any(Admission.class));
        org.mockito.ArgumentCaptor<com.example.hms.service.safeguarding.MinorLabourSafeguarding.LabourAdmission> opened =
            org.mockito.ArgumentCaptor.forClass(com.example.hms.service.safeguarding.MinorLabourSafeguarding.LabourAdmission.class);
        verify(r53SafeguardingWorker).open(opened.capture());
        assertThat(opened.getValue().ageYears()).isEqualTo(10);
        assertThat(opened.getValue().thresholdYears()).isEqualTo(13);
        assertThat(opened.getValue().hospitalId()).isEqualTo(hospitalId);
        assertThat(opened.getValue().sourceType()).isEqualTo("ADMISSION");
        assertThat(opened.getValue().sourceId()).isEqualTo(admissionId);
    }

    @Test
    void r53_theAdmissionStandsWhenTheSafeguardingReviewCannotBeOpened() {
        wireSafeguarding();
        org.mockito.Mockito.doThrow(new IllegalStateException("database down"))
            .when(r53SafeguardingWorker).open(any());
        AdmissionRequestDTO request = labourAdmissionOfAgedYears(10);

        assertThat(service.admitPatient(request)).isNotNull();
        verify(admissionRepository).save(any(Admission.class));
        verify(stayEncounters).openStayEncounter(any(Admission.class));
    }

    @Test
    void r53_aThirteenYearOldOpensNoReviewWithTheProvisionalDefault() {
        wireSafeguarding();
        assertThat(service.admitPatient(labourAdmissionOfAgedYears(13))).isNotNull();
        verify(r53SafeguardingWorker, never()).open(any());
    }

    @Test
    void midwifeIsRefusedAnyNonMaternityAdmission_policy2() {
        // Round 35 / D84: only a physician admits for the other types.
        for (com.example.hms.enums.AdmissionType type : com.example.hms.enums.AdmissionType.values()) {
            if (type == com.example.hms.enums.AdmissionType.LABOR_DELIVERY) {
                continue;
            }
            AdmissionRequestDTO request = midwifeRequest(type);
            assertThatThrownBy(() -> service.admitPatient(request))
                .isInstanceOf(com.example.hms.exception.BusinessException.class)
                .hasMessageContaining("only a woman in labour");
        }
        verify(admissionRepository, never()).save(any());
    }

    @Test
    void midwifeIsRefusedAMalePatientAndAChild_policy2() {
        patient.setGender("MALE");
        AdmissionRequestDTO request = midwifeRequest(com.example.hms.enums.AdmissionType.LABOR_DELIVERY);
        assertThatThrownBy(() -> service.admitPatient(request))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class);

        patient.setGender("FEMALE");
        patient.setDateOfBirth(java.time.LocalDate.now().minusYears(5));
        assertThatThrownBy(() -> service.admitPatient(request))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class);
        verify(admissionRepository, never()).save(any());
    }

    @Test
    void midwifeAtAnotherHospitalOnly_isRefusedWhenPinnedToTheOtherOne_policy2() {
        // Midwife at A, only a nurse at B (the hospital the request is pinned to): she is neither
        // a physician nor a midwife at B, so she is refused and never reaches the physician path.
        patient.setGender("FEMALE");
        AdmissionRequestDTO request = midwifeRequest(com.example.hms.enums.AdmissionType.LABOR_DELIVERY);
        org.mockito.Mockito.when(roleValidator.isMidwife(staff.getUser().getId(), hospitalId)).thenReturn(false);
        assertThatThrownBy(() -> service.admitPatient(request))
            .isInstanceOf(com.example.hms.exception.BusinessException.class)
            .hasMessageContaining("not permitted to admit");
        verify(admissionRepository, never()).save(any());
    }

    @Test
    void midwifeCannotNameAnotherProviderAsAdmitting_policy2() {
        patient.setGender("FEMALE");
        AdmissionRequestDTO request = midwifeRequest(com.example.hms.enums.AdmissionType.LABOR_DELIVERY);
        org.mockito.Mockito.when(roleValidator.getCurrentUserId()).thenReturn(UUID.randomUUID());
        org.mockito.Mockito.when(roleValidator.isMidwife(org.mockito.ArgumentMatchers.any(), eq(hospitalId))).thenReturn(true);
        assertThatThrownBy(() -> service.admitPatient(request))
            .isInstanceOf(com.example.hms.exception.BusinessException.class)
            .hasMessageContaining("admitting provider herself");
        verify(admissionRepository, never()).save(any());
    }

    @Test
    void admitPatient_refusesASecondOpenAdmissionWith409() {
        // QA D304: POST /api/admissions twice for the same patient answered 201 twice.
        AdmissionRequestDTO request = new AdmissionRequestDTO();
        request.setPatientId(patientId);
        request.setHospitalId(hospitalId);
        request.setAdmittingProviderId(staffId);
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        java.time.LocalDateTime since = java.time.LocalDateTime.now().minusDays(1);
        when(admissionRepository.findOpenStayRowsOfPatient(patientId)).thenReturn(
            List.of(new com.example.hms.payload.dto.OpenStayRow(UUID.randomUUID(), patientId, hospitalId, since, false)),
            List.of(new com.example.hms.payload.dto.OpenStayRow(UUID.randomUUID(), patientId, UUID.randomUUID(), since, false)));

        assertThatThrownBy(() -> service.admitPatient(request))
            .isInstanceOf(com.example.hms.exception.ConflictException.class)
            .hasMessageContaining("already has an open admission");
        // QA R117-I-01: this hospital has nothing to close when the open stay is another hospital's.
        assertThatThrownBy(() -> service.admitPatient(request))
            .isInstanceOf(com.example.hms.exception.ConflictException.class)
            .hasMessageContaining("another facility");
        // The check runs under the patient row lock, so two concurrent admits serialise.
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(patientRepository, admissionRepository);
        order.verify(patientRepository).lockByIdUnscoped(patientId);
        order.verify(admissionRepository).findOpenStayRowsOfPatient(patientId);
        verify(admissionRepository, never()).save(any());
    }

    @Test
    void rtF02_admitPatient_refusesAnAdmissionDatedInTheFuture() {
        // QA R117 RT-F-02: an admission dated tomorrow answered 201 and was then discharged before it began.
        AdmissionRequestDTO request = new AdmissionRequestDTO();
        request.setPatientId(patientId);
        request.setHospitalId(hospitalId);
        request.setAdmittingProviderId(staffId);
        request.setAdmissionDateTime(java.time.LocalDateTime.now().plusDays(1));
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));

        assertThatThrownBy(() -> service.admitPatient(request))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .satisfies(e -> {
                assertThat(((com.example.hms.exception.FieldBusinessException) e).getField()).isEqualTo("admissionDateTime");
                assertThat(((com.example.hms.exception.FieldBusinessException) e).getMessageKey())
                    .isEqualTo("clinical.timestamp.future");
            });
        verify(admissionRepository, never()).save(any());
    }

    @Test
    void rtF02_dischargePatient_refusesAStayDatedInTheFutureAndLeavesItOpen() {
        Admission admission = new Admission();
        admission.setId(admissionId);
        admission.setStatus(AdmissionStatus.ACTIVE);
        admission.setPatient(patient);
        admission.setHospital(hospital);
        admission.setAdmissionDateTime(java.time.LocalDateTime.now().plusDays(1));
        AdmissionDischargeRequestDTO request = new AdmissionDischargeRequestDTO();
        request.setDischargingProviderId(staffId);
        request.setDischargeDisposition(DischargeDisposition.HOME);
        when(admissionRepository.findById(admissionId)).thenReturn(Optional.of(admission));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));

        assertThatThrownBy(() -> service.dischargePatient(admissionId, request))
            .isInstanceOf(com.example.hms.exception.ConflictException.class)
            .hasMessage("admission.discharge.beforeAdmission");
        assertThat(admission.getStatus()).isEqualTo(AdmissionStatus.ACTIVE);
        assertThat(admission.getActualDischargeDateTime()).isNull();
        verify(admissionRepository, never()).save(any());
    }

    @Test
    void admitPatient_success() {
        AdmissionRequestDTO request = new AdmissionRequestDTO();
        request.setPatientId(patientId);
        request.setHospitalId(hospitalId);
        request.setAdmittingProviderId(staffId);

        Admission admission = new Admission();
        admission.setId(admissionId);
        AdmissionResponseDTO response = new AdmissionResponseDTO();

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(admissionRepository.save(any(Admission.class))).thenReturn(admission);
        when(admissionMapper.toResponseDTO(admission)).thenReturn(response);

        assertThat(service.admitPatient(request)).isEqualTo(response);
        // QA D98/D135: every admission opens its own INPATIENT encounter.
        verify(stayEncounters).openStayEncounter(admission);
        // QA D712: the visit that led to the stay is closed with the admission.
        verify(encounterAutoCompletion).completeVisitsThatLedToAdmission(admission);
    }

    /**
     * QA D764: every registration said "Statut du séjour: Admis", outpatients
     * included, because the registration was born ADMITTED and nothing moved
     * it. A registration is now REGISTERED; the admission moves it to
     * ADMITTED, a discharge to DISCHARGED, a cancellation back to REGISTERED.
     */
    @Test
    void qaD764_newRegistrationIsNotAdmitted() {
        assertThat(com.example.hms.model.PatientHospitalRegistration.builder().build().getStayStatus())
            .isEqualTo(com.example.hms.enums.PatientStayStatus.REGISTERED);
        assertThat(new com.example.hms.model.PatientHospitalRegistration(patient, hospital).getStayStatus())
            .isEqualTo(com.example.hms.enums.PatientStayStatus.REGISTERED);
    }

    @Test
    void qaD764_admittingMovesTheRegistrationToAdmitted() {
        AdmissionRequestDTO request = new AdmissionRequestDTO();
        request.setPatientId(patientId);
        request.setHospitalId(hospitalId);
        request.setAdmittingProviderId(staffId);
        com.example.hms.model.PatientHospitalRegistration registration =
            com.example.hms.model.PatientHospitalRegistration.builder().build();

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(admissionRepository.save(any(Admission.class))).thenAnswer(inv -> inv.getArgument(0));
        when(registrationRepository.findByPatientIdAndHospitalId(patientId, hospitalId))
            .thenReturn(Optional.of(registration));

        service.admitPatient(request);

        assertThat(registration.getStayStatus()).isEqualTo(com.example.hms.enums.PatientStayStatus.ADMITTED);
        verify(registrationRepository).save(registration);
    }

    @Test
    void qaD764_cancellingTheStayReturnsTheRegistrationToRegistered() {
        Admission admission = new Admission();
        admission.setId(admissionId);
        admission.setStatus(AdmissionStatus.ACTIVE);
        admission.setPatient(patient);
        admission.setHospital(hospital);
        com.example.hms.model.PatientHospitalRegistration registration =
            com.example.hms.model.PatientHospitalRegistration.builder()
                .stayStatus(com.example.hms.enums.PatientStayStatus.ADMITTED).build();
        when(admissionRepository.findById(admissionId)).thenReturn(Optional.of(admission));
        when(registrationRepository.findByPatientIdAndHospitalId(patientId, hospitalId))
            .thenReturn(Optional.of(registration));

        service.cancelAdmission(admissionId, CANCEL_REASON);

        assertThat(registration.getStayStatus()).isEqualTo(com.example.hms.enums.PatientStayStatus.REGISTERED);
    }

    @Test
    void admitPatient_patientNotFound() {
        AdmissionRequestDTO request = new AdmissionRequestDTO();
        request.setPatientId(patientId);
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.admitPatient(request)).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void admitPatient_usesUnscopedPatientLookup() {
        AdmissionRequestDTO request = new AdmissionRequestDTO();
        request.setPatientId(patientId);
        request.setHospitalId(hospitalId);
        request.setAdmittingProviderId(staffId);

        Admission admission = new Admission();
        admission.setId(admissionId);
        AdmissionResponseDTO response = new AdmissionResponseDTO();

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(admissionRepository.save(any(Admission.class))).thenReturn(admission);
        when(admissionMapper.toResponseDTO(admission)).thenReturn(response);

        assertThat(service.admitPatient(request)).isEqualTo(response);
        verify(patientRepository).findByIdUnscoped(patientId);
    }

    @Test
    void getAdmission_found() {
        Admission admission = new Admission();
        AdmissionResponseDTO response = new AdmissionResponseDTO();
        when(admissionRepository.findById(admissionId)).thenReturn(Optional.of(admission));
        when(admissionMapper.toResponseDTO(admission)).thenReturn(response);
        assertThat(service.getAdmission(admissionId)).isEqualTo(response);
    }

    @Test
    void getAdmission_notFound() {
        when(admissionRepository.findById(admissionId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.getAdmission(admissionId)).isInstanceOf(ResourceNotFoundException.class);
    }

    /** QA D1672: the corrected chief complaint is saved, not dropped behind a 200. */
    @Test
    void updateAdmission_savesTheChiefComplaint() {
        Admission admission = new Admission();
        admission.setId(admissionId);
        admission.setChiefComplaint("Surveillance");
        AdmissionUpdateRequestDTO request = new AdmissionUpdateRequestDTO();
        request.setChiefComplaint("  Complainte corrigée ");

        when(admissionRepository.findById(admissionId)).thenReturn(Optional.of(admission));
        when(admissionRepository.save(admission)).thenReturn(admission);
        when(admissionMapper.toResponseDTO(admission)).thenReturn(new AdmissionResponseDTO());

        service.updateAdmission(admissionId, request);
        assertThat(admission.getChiefComplaint()).isEqualTo("Complainte corrigée");
    }

    /** Review of #1814: the same refusal at the admission itself, before anything is saved. */
    @Test
    void rtk_anExpectedDischargeBeforeTheAdmissionIsRefusedAtAdmission() {
        patient.setGender("FEMALE");
        AdmissionRequestDTO request = midwifeRequest(com.example.hms.enums.AdmissionType.LABOR_DELIVERY);
        request.setAdmissionDateTime(java.time.LocalDateTime.now().minusHours(1));
        request.setExpectedDischargeDateTime(java.time.LocalDateTime.now().minusDays(1));

        assertThatThrownBy(() -> service.admitPatient(request))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .satisfies(e -> {
                assertThat(e).extracting("messageKey").isEqualTo("stay.end.beforeStart");
                assertThat(((com.example.hms.exception.FieldBusinessException) e).getField()).isEqualTo("expectedDischargeDateTime");
            });
        verify(admissionRepository, never()).save(any());
    }

    /** QA R117 RT-K: an expected end before the admission is refused on its field, and nothing is saved. */
    @Test
    void rtk_anExpectedDischargeBeforeTheAdmissionIsRefusedOnEdit() {
        Admission admission = new Admission();
        admission.setId(admissionId);
        admission.setAdmissionDateTime(java.time.LocalDateTime.of(2026, 12, 20, 9, 0));
        AdmissionUpdateRequestDTO request = new AdmissionUpdateRequestDTO();
        request.setExpectedDischargeDateTime(java.time.LocalDateTime.of(2026, 12, 19, 9, 0));
        when(admissionRepository.findById(admissionId)).thenReturn(Optional.of(admission));

        assertThatThrownBy(() -> service.updateAdmission(admissionId, request))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .extracting("messageKey").isEqualTo("stay.end.beforeStart");
        assertThat(admission.getExpectedDischargeDateTime()).isNull();
        verify(admissionRepository, never()).save(any());
    }

    @Test
    void updateAdmission_success() {
        Admission admission = new Admission();
        admission.setId(admissionId);
        AdmissionUpdateRequestDTO request = new AdmissionUpdateRequestDTO();
        request.setRoomBed("Room 101");
        AdmissionResponseDTO response = new AdmissionResponseDTO();

        when(admissionRepository.findById(admissionId)).thenReturn(Optional.of(admission));
        when(admissionRepository.save(admission)).thenReturn(admission);
        when(admissionMapper.toResponseDTO(admission)).thenReturn(response);

        assertThat(service.updateAdmission(admissionId, request)).isEqualTo(response);
        assertThat(admission.getRoomBed()).isEqualTo("Room 101");
    }

    @Test
    void d804_updateAdmissionToAnotherDepartmentMovesTheStayEncounter() {
        com.example.hms.model.Hospital stayHospital = new com.example.hms.model.Hospital();
        stayHospital.setId(UUID.randomUUID());
        Admission admission = new Admission();
        admission.setId(admissionId);
        admission.setHospital(stayHospital);
        com.example.hms.model.Department cardiology = new com.example.hms.model.Department();
        cardiology.setId(UUID.randomUUID());
        cardiology.setHospital(stayHospital);
        AdmissionUpdateRequestDTO request = new AdmissionUpdateRequestDTO();
        request.setDepartmentId(cardiology.getId());
        when(admissionRepository.findById(admissionId)).thenReturn(Optional.of(admission));
        when(departmentRepository.findById(cardiology.getId())).thenReturn(Optional.of(cardiology));
        when(admissionRepository.save(admission)).thenReturn(admission);
        when(admissionMapper.toResponseDTO(admission)).thenReturn(new AdmissionResponseDTO());

        service.updateAdmission(admissionId, request);

        assertThat(admission.getDepartment()).isSameAs(cardiology);
        verify(stayEncounters).followStayDepartment(admission);
    }

    @Test
    void d804_anUpdateThatKeepsTheDepartmentDoesNotTouchTheStayEncounter() {
        Admission admission = new Admission();
        admission.setId(admissionId);
        AdmissionUpdateRequestDTO request = new AdmissionUpdateRequestDTO();
        request.setRoomBed("Room 102");
        when(admissionRepository.findById(admissionId)).thenReturn(Optional.of(admission));
        when(admissionRepository.save(admission)).thenReturn(admission);
        when(admissionMapper.toResponseDTO(admission)).thenReturn(new AdmissionResponseDTO());

        service.updateAdmission(admissionId, request);

        verify(stayEncounters, never()).followStayDepartment(any());
    }

    /** QA D1381: the reason a cancel test gives. */
    private static final String CANCEL_REASON = "Admission ouverte par erreur";

    @Test
    void cancelAdmission_success() {
        Admission admission = new Admission();
        admission.setId(admissionId);
        admission.setStatus(AdmissionStatus.ACTIVE);
        when(admissionRepository.findById(admissionId)).thenReturn(Optional.of(admission));

        service.cancelAdmission(admissionId, CANCEL_REASON);

        verify(admissionRepository).save(admission);
    }

    /** QA D1381 (round 32): the reason is kept on the cancelled admission, trimmed, with when. */
    @Test
    void d1381_theCancelKeepsItsReason() {
        Admission admission = new Admission();
        admission.setId(admissionId);
        admission.setStatus(AdmissionStatus.ACTIVE);
        when(admissionRepository.findById(admissionId)).thenReturn(Optional.of(admission));

        service.cancelAdmission(admissionId, "  " + CANCEL_REASON + "  ");

        assertThat(admission.getStatus()).isEqualTo(AdmissionStatus.CANCELLED);
        assertThat(admission.getCancellationReason()).isEqualTo(CANCEL_REASON);
        assertThat(admission.getCancelledAt()).isNotNull();
        // QA D1393: its orders, then its encounter, end with it; never the discharge's meaning.
        org.mockito.InOrder ends = org.mockito.Mockito.inOrder(stayEncounters, encounterAutoCompletion);
        ends.verify(stayEncounters).recordCancellation(eq(admission), any());
        ends.verify(encounterAutoCompletion).cancelAdmissionEncounters(admissionId);
        verify(stayEncounters, never()).recordDischarge(any(), any());
        verify(encounterAutoCompletion, never()).completeAdmissionEncounters(any());
    }

    /** QA D1381 (round 32): a blank, missing or over-long reason is refused on "reason"; nothing changes. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.NullAndEmptySource
    @org.junit.jupiter.params.provider.ValueSource(strings = {"   ", "	"})
    void d1381_aCancelWithoutAReasonIsRefused(String reason) {
        assertThatThrownBy(() -> service.cancelAdmission(admissionId, reason))
            .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class,
                ex -> assertThat(ex.getField()).isEqualTo("reason"));
        assertThatThrownBy(() -> service.cancelAdmission(admissionId, "x".repeat(1001)))
            .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class,
                ex -> assertThat(ex.getField()).isEqualTo("reason"));
        verify(admissionRepository, never()).findById(any());
        verify(admissionRepository, never()).save(any());
    }

    /** QA D1382 (round 32): the second order-set writer (POST /admissions/order-sets) holds items to the PRN rule. */
    @Test
    void d1382_theAdmissionOrderSetWriterRefusesAPrnItemWithoutItsInterval() {
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        com.example.hms.payload.dto.AdmissionOrderSetRequestDTO request =
            new com.example.hms.payload.dto.AdmissionOrderSetRequestDTO();
        request.setName("Douleur");
        request.setHospitalId(hospitalId);
        request.setCreatedByStaffId(staffId);
        request.setOrderItems(java.util.List.of(java.util.Map.of("orderType", "MEDICATION",
            "medicationName", "Morphine 2 mg", "frequency", "SOS")));
        assertThatThrownBy(() -> service.createOrderSet(request))
            .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class,
                ex -> assertThat(ex.getField()).isEqualTo("orderItems[0].asNeeded"));
        verify(orderSetRepository, never()).save(any());
    }

    /** QA D1396 (round 33): the second order-set writer holds a controlled item to the quantity rule. */
    @Test
    void d1396_theAdmissionOrderSetWriterRefusesAControlledItemWithoutItsQuantity() {
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        com.example.hms.repository.MedicationCatalogItemRepository catalog =
            org.mockito.Mockito.mock(com.example.hms.repository.MedicationCatalogItemRepository.class);
        com.example.hms.model.medication.MedicationCatalogItem morphine =
            new com.example.hms.model.medication.MedicationCatalogItem();
        morphine.setNameFr("Morphine");
        morphine.setControlled(true);
        when(catalog.findByHospital_IdAndActiveTrue(any(), any()))
            .thenReturn(new org.springframework.data.domain.PageImpl<>(java.util.List.of(morphine)));
        service.setOrderSetItemQuantityRules(new com.example.hms.service.orderset.OrderSetItemQuantityRules(catalog));
        com.example.hms.payload.dto.AdmissionOrderSetRequestDTO request =
            new com.example.hms.payload.dto.AdmissionOrderSetRequestDTO();
        request.setName("Douleur");
        request.setHospitalId(hospitalId);
        request.setCreatedByStaffId(staffId);
        request.setOrderItems(java.util.List.of(java.util.Map.of("orderType", "MEDICATION",
            "medicationName", "Morphine", "frequency", "Q4H")));
        assertThatThrownBy(() -> service.createOrderSet(request))
            .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class,
                ex -> assertThat(ex.getField()).isEqualTo("orderItems[0].quantity"));
        verify(orderSetRepository, never()).save(any());
    }

    /** QA D1384 (round 32): an unknown status filter is refused on "status", never raw Java text. */
    @Test
    void d1384_anUnknownStatusFilterIsRefusedOnItsName() {
        assertThatThrownBy(() -> AdmissionServiceImpl.admissionStatusParam("BOGUS"))
            .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class,
                ex -> assertThat(ex.getField()).isEqualTo("status"))
            .hasMessageNotContaining("No enum constant");
        assertThat(AdmissionServiceImpl.admissionStatusParam(" active ")).isEqualTo(AdmissionStatus.ACTIVE);
    }

    /** QA D603: DELETE /api/admissions/{id} on a discharged (closed) stay is refused and changes nothing. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = AdmissionStatus.class,
        names = {"DISCHARGED", "AWAITING_DISCHARGE", "TRANSFERRED", "DECEASED", "CANCELLED"})
    void d603_cancelAdmission_refusesAClosedStay(AdmissionStatus status) {
        Admission admission = new Admission();
        admission.setId(admissionId);
        admission.setStatus(status);
        when(admissionRepository.findById(admissionId)).thenReturn(Optional.of(admission));

        assertThatThrownBy(() -> service.cancelAdmission(admissionId, CANCEL_REASON))
            .isInstanceOf(com.example.hms.exception.ConflictException.class)
            .hasMessageContaining("admission.cancel.notInProgress");
        assertThat(admission.getStatus()).isEqualTo(status);
        verify(bedAssignmentService, never()).releaseBed(any());
        verify(admissionRepository, never()).save(any());
    }

    /** QA D603: a stay with a live invoice on its encounter is not cancelled either. */
    @Test
    void d603_cancelAdmission_refusesABilledStay() {
        Admission admission = new Admission();
        admission.setId(admissionId);
        admission.setStatus(AdmissionStatus.ACTIVE);
        when(admissionRepository.findById(admissionId)).thenReturn(Optional.of(admission));
        when(billingInvoiceRepository.existsByEncounter_AdmissionIdAndStatusNot(admissionId,
            com.example.hms.enums.InvoiceStatus.CANCELLED)).thenReturn(true);

        assertThatThrownBy(() -> service.cancelAdmission(admissionId, CANCEL_REASON))
            .isInstanceOf(com.example.hms.exception.ConflictException.class)
            .hasMessageContaining("admission.cancel.billed");
        assertThat(admission.getStatus()).isEqualTo(AdmissionStatus.ACTIVE);
        verify(admissionRepository, never()).save(any());
    }

    @Test
    void cancelAdmission_notFound() {
        when(admissionRepository.findById(admissionId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.cancelAdmission(admissionId, CANCEL_REASON)).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void getAdmissionsByPatient_returnsList() {
        Admission admission = new Admission();
        AdmissionResponseDTO response = new AdmissionResponseDTO();
        when(admissionRepository.findByPatientIdOrderByAdmissionDateTimeDesc(patientId)).thenReturn(List.of(admission));
        when(admissionMapper.toResponseDTO(admission)).thenReturn(response);

        List<AdmissionResponseDTO> result = service.getAdmissionsByPatient(patientId);
        assertThat(result).hasSize(1);
    }

    /**
     * QA D800: the re-test read "active adms" from GET /admissions?patientId=X,
     * which ignored patientId and listed every patient's stays: another
     * patient's ACTIVE stay in Pediatrics read as a second stay of X's.
     */
    @Test
    @org.junit.jupiter.api.DisplayName("QA D800: GET /admissions?patientId= lists only that patient's stays at the acting hospital")
    void getAllAdmissions_patientId_narrowsToThatPatientAtTheActingHospital() {
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        Admission discharged = new Admission();
        discharged.setStatus(AdmissionStatus.DISCHARGED);
        discharged.setAdmissionDateTime(java.time.LocalDateTime.of(2026, 10, 25, 8, 0));
        Admission active = new Admission();
        active.setStatus(AdmissionStatus.ACTIVE);
        active.setAdmissionDateTime(java.time.LocalDateTime.of(2026, 10, 25, 9, 0));
        AdmissionResponseDTO activeDto = new AdmissionResponseDTO();
        when(admissionRepository.findByPatient_IdAndHospital_IdInOrderByAdmissionDateTimeDesc(patientId, java.util.Set.of(hospitalId)))
            .thenReturn(List.of(active, discharged));
        org.mockito.Mockito.lenient().when(admissionMapper.toResponseDTO(active)).thenReturn(activeDto);
        org.mockito.Mockito.lenient().when(admissionMapper.toResponseDTO(discharged)).thenReturn(new AdmissionResponseDTO());

        assertThat(service.getAllAdmissions(null, null, null, patientId)).hasSize(2);
        assertThat(service.getAllAdmissions("active", null, null, patientId)).containsExactly(activeDto);
        // The hospital-wide list (every patient) is never read for a patient query.
        verify(admissionRepository, never()).findByHospitalIdOrderByAdmissionDateTimeDesc(any());
        verify(admissionRepository, never()).findByPatientIdOrderByAdmissionDateTimeDesc(any());
    }

    @Test
    @org.junit.jupiter.api.DisplayName("QA D800 class: startDate/endDate narrow the list instead of being dropped")
    void getAdmissionsByHospital_dateWindowIsApplied() {
        Admission early = new Admission();
        early.setAdmissionDateTime(java.time.LocalDateTime.of(2026, 1, 1, 8, 0));
        Admission inside = new Admission();
        inside.setAdmissionDateTime(java.time.LocalDateTime.of(2026, 1, 15, 8, 0));
        Admission undated = new Admission();
        AdmissionResponseDTO insideDto = new AdmissionResponseDTO();
        when(admissionRepository.findByHospitalIdOrderByAdmissionDateTimeDesc(hospitalId))
            .thenReturn(List.of(early, inside, undated));
        when(admissionMapper.toResponseDTO(inside)).thenReturn(insideDto);

        assertThat(service.getAdmissionsByHospital(hospitalId, null,
            java.time.LocalDateTime.of(2026, 1, 10, 0, 0), java.time.LocalDateTime.of(2026, 1, 31, 23, 59)))
            .containsExactly(insideDto);
        assertThat(AdmissionServiceImpl.admittedWithin(inside, null, null)).isTrue();
        assertThat(AdmissionServiceImpl.admittedWithin(undated, null, null)).isTrue();
        assertThat(AdmissionServiceImpl.admittedWithin(inside, inside.getAdmissionDateTime(), inside.getAdmissionDateTime())).isTrue();
    }

    @Test
    void getAdmissionsByHospital_withStatus_filtersCorrectly() {
        when(admissionRepository.findByHospitalIdAndStatusOrderByAdmissionDateTimeDesc(hospitalId, AdmissionStatus.ACTIVE))
                .thenReturn(List.of());
        assertThat(service.getAdmissionsByHospital(hospitalId, "ACTIVE", null, null)).isEmpty();
    }

    @Test
    void getAdmissionsByHospital_withoutStatus_returnsAll() {
        when(admissionRepository.findByHospitalIdOrderByAdmissionDateTimeDesc(hospitalId)).thenReturn(List.of());
        assertThat(service.getAdmissionsByHospital(hospitalId, null, null, null)).isEmpty();
    }

    @Test
    void getCurrentAdmissionForPatient_noActive_returnsNull() {
        when(admissionRepository.findCurrentAdmissionByPatient(patientId)).thenReturn(Optional.empty());
        assertThat(service.getCurrentAdmissionForPatient(patientId)).isNull();
    }

    @Test
    void getOrderSet_found() {
        AdmissionOrderSet orderSet = new AdmissionOrderSet();
        AdmissionOrderSetResponseDTO response = new AdmissionOrderSetResponseDTO();
        when(orderSetRepository.findById(any())).thenReturn(Optional.of(orderSet));
        when(admissionMapper.toOrderSetResponseDTO(orderSet)).thenReturn(response);
        assertThat(service.getOrderSet(UUID.randomUUID())).isEqualTo(response);
    }

    @Test
    void getOrderSet_notFound() {
        UUID id = UUID.randomUUID();
        when(orderSetRepository.findById(id)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.getOrderSet(id)).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void deactivateOrderSet_success() {
        UUID orderSetId = UUID.randomUUID();
        AdmissionOrderSet orderSet = new AdmissionOrderSet();
        orderSet.setActive(true);
        when(orderSetRepository.findById(orderSetId)).thenReturn(Optional.of(orderSet));
        // QA D1226 class (round 24): the named staff id is no longer looked up,
        // because the actor is the signed-in user, and this test has none.

        service.deactivateOrderSet(orderSetId, "No longer needed", staffId);

        verify(orderSetRepository).save(orderSet);
    }

    @Test
    void dischargePatient_refusesANurseAsDischargingProvider() {
        // QA D176: the discharge picker offered nurses and the server took them.
        Admission admission = new Admission();
        admission.setId(admissionId);
        admission.setStatus(AdmissionStatus.ACTIVE);
        admission.setPatient(patient);
        admission.setHospital(hospital);
        AdmissionDischargeRequestDTO request = new AdmissionDischargeRequestDTO();
        request.setDischargingProviderId(staffId);
        request.setDischargeDisposition(DischargeDisposition.HOME);
        when(roleValidator.isDoctor(staff.getUser().getId(), hospitalId)).thenReturn(false);
        when(admissionRepository.findById(admissionId)).thenReturn(Optional.of(admission));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));

        assertThatThrownBy(() -> service.dischargePatient(admissionId, request))
            .isInstanceOf(com.example.hms.exception.BusinessException.class)
            .extracting(e -> ((com.example.hms.exception.BusinessException) e).getMessageKey())
            .isEqualTo("admission.dischargingProvider.physician.required");
        verify(admissionRepository, never()).save(any());
        assertThat(admission.getStatus()).isEqualTo(AdmissionStatus.ACTIVE);
    }

    @Test
    void dischargePatient_aSecondDischargeIsAConflictAndChangesNothing_D267() {
        Admission admission = new Admission();
        admission.setId(admissionId);
        admission.setStatus(AdmissionStatus.ACTIVE);
        admission.setPatient(patient);
        admission.setHospital(hospital);
        AdmissionDischargeRequestDTO first = new AdmissionDischargeRequestDTO();
        first.setDischargingProviderId(staffId);
        first.setDischargeDisposition(DischargeDisposition.HOME);
        first.setDischargeSummary("Full summary");
        first.setDischargeInstructions("Rest");
        when(admissionRepository.findById(admissionId)).thenReturn(Optional.of(admission));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(admissionRepository.save(admission)).thenReturn(admission);
        service.dischargePatient(admissionId, first);
        java.time.LocalDateTime dischargedAt = admission.getActualDischargeDateTime();

        AdmissionDischargeRequestDTO again = new AdmissionDischargeRequestDTO();
        again.setDischargingProviderId(staffId);
        again.setDischargeDisposition(DischargeDisposition.HOME);
        again.setDischargeSummary("again");

        assertThatThrownBy(() -> service.dischargePatient(admissionId, again))
            .isInstanceOf(com.example.hms.exception.ConflictException.class)
            .hasMessage("admission.discharge.alreadyClosed");
        assertThat(admission.getDischargeSummary()).isEqualTo("Full summary");
        assertThat(admission.getDischargeInstructions()).isEqualTo("Rest");
        assertThat(admission.getActualDischargeDateTime()).isEqualTo(dischargedAt);
        verify(admissionRepository, times(1)).save(admission);
    }

    @Test
    void dischargePatient_success() {
        Admission admission = new Admission();
        admission.setId(admissionId);
        admission.setStatus(AdmissionStatus.ACTIVE);
        admission.setPatient(patient);
        admission.setHospital(hospital);
        AdmissionDischargeRequestDTO request = new AdmissionDischargeRequestDTO();
        request.setDischargingProviderId(staffId);
        request.setDischargeDisposition(DischargeDisposition.HOME);
        request.setDischargeSummary("Recovered");
        request.setDischargeInstructions("Rest");
        AdmissionResponseDTO response = new AdmissionResponseDTO();

        when(admissionRepository.findById(admissionId)).thenReturn(Optional.of(admission));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(admissionRepository.save(admission)).thenReturn(admission);
        when(admissionMapper.toResponseDTO(admission)).thenReturn(response);

        assertThat(service.dischargePatient(admissionId, request)).isEqualTo(response);
    }

    /** QA R117: open urgent alerts are confirmed, never a block, and the audit row of the discharge says so. */
    @Test
    void r117_openUrgentAlertsAreConfirmedAtTheDischarge_andAudited() {
        com.example.hms.service.AuditEventLogService audit =
            mock(com.example.hms.service.AuditEventLogService.class);
        service.setAuditEventLogService(audit);
        com.example.hms.repository.ObstetricAlertEscalationRepository alerts =
            mock(com.example.hms.repository.ObstetricAlertEscalationRepository.class);
        com.example.hms.model.labor.ObstetricAlertEscalation first = new com.example.hms.model.labor.ObstetricAlertEscalation();
        first.setId(UUID.randomUUID());
        com.example.hms.model.labor.ObstetricAlertEscalation second = new com.example.hms.model.labor.ObstetricAlertEscalation();
        second.setId(UUID.randomUUID());
        when(alerts.findOpenOfPatient(hospitalId, patientId)).thenReturn(java.util.List.of(first));
        com.example.hms.service.support.DischargeOpenAlerts openAlerts =
            new com.example.hms.service.support.DischargeOpenAlerts(alerts,
                mock(com.example.hms.service.i18n.NotificationLocalizer.class));
        service.setOpenAlerts(openAlerts);
        Admission admission = new Admission();
        admission.setId(admissionId);
        admission.setStatus(AdmissionStatus.ACTIVE);
        admission.setPatient(patient);
        admission.setHospital(hospital);
        AdmissionDischargeRequestDTO request = new AdmissionDischargeRequestDTO();
        request.setDischargingProviderId(staffId);
        request.setDischargeDisposition(DischargeDisposition.HOME);
        request.setDischargeSummary("Recovered, no complication");
        when(admissionRepository.findById(admissionId)).thenReturn(Optional.of(admission));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));

        assertThatThrownBy(() -> service.dischargePatient(admissionId, request))
            .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class,
                refused -> assertThat(refused.getField()).isEqualTo("confirmedOpenAlerts"));

        // The first alert is confirmed, a second one is raised before the discharge is sent: it is asked for.
        request.setConfirmedOpenAlerts(shownNow(openAlerts));
        when(alerts.findOpenOfPatient(hospitalId, patientId)).thenReturn(java.util.List.of(first, second));
        assertThatThrownBy(() -> service.dischargePatient(admissionId, request))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class);
        assertThat(admission.getStatus()).isEqualTo(AdmissionStatus.ACTIVE);
        verify(audit, never()).logEvent(any());

        request.setConfirmedOpenAlerts(shownNow(openAlerts));
        when(admissionRepository.save(admission)).thenReturn(admission);
        service.dischargePatient(admissionId, request);

        assertThat(admission.getStatus()).isEqualTo(AdmissionStatus.DISCHARGED);
        org.mockito.ArgumentCaptor<com.example.hms.payload.dto.AuditEventRequestDTO> event =
            org.mockito.ArgumentCaptor.forClass(com.example.hms.payload.dto.AuditEventRequestDTO.class);
        verify(audit, times(1)).logEvent(event.capture());
        assertThat(event.getValue().getEventDescription()).isEqualTo("Stay discharged with urgent alerts not "
            + "acknowledged (2), confirmed by the discharging physician");
        assertThat(event.getValue().getDetails())
            .isEqualTo(java.util.Map.of("confirmedOpenAlerts", shownNow(openAlerts)));
    }

    /** The keys of the alerts the discharge dialog lists now. */
    private java.util.List<String> shownNow(com.example.hms.service.support.DischargeOpenAlerts openAlerts) {
        return openAlerts.openAt(patientId, hospitalId).stream()
            .map(com.example.hms.payload.dto.discharge.DischargeOpenAlertDTO::key).toList();
    }

    /** R115: a discharge made in the application is the audit event the cost estimate counts, once. */
    @Test
    void dischargePatient_auditsTheDischargeOnce_andNeverForARefusedSecondOne() {
        com.example.hms.service.AuditEventLogService audit =
            mock(com.example.hms.service.AuditEventLogService.class);
        service.setAuditEventLogService(audit);
        Admission admission = new Admission();
        admission.setId(admissionId);
        admission.setStatus(AdmissionStatus.ACTIVE);
        admission.setPatient(patient);
        admission.setHospital(hospital);
        AdmissionDischargeRequestDTO request = new AdmissionDischargeRequestDTO();
        request.setDischargingProviderId(staffId);
        request.setDischargeDisposition(DischargeDisposition.HOME);
        request.setDischargeSummary("Recovered, no complication");
        request.setDischargeInstructions("Rest");
        when(admissionRepository.findById(admissionId)).thenReturn(Optional.of(admission));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(admissionRepository.save(admission)).thenReturn(admission);

        service.dischargePatient(admissionId, request);
        assertThatThrownBy(() -> service.dischargePatient(admissionId, request))
            .isInstanceOf(com.example.hms.exception.ConflictException.class);

        org.mockito.ArgumentCaptor<com.example.hms.payload.dto.AuditEventRequestDTO> event =
            org.mockito.ArgumentCaptor.forClass(com.example.hms.payload.dto.AuditEventRequestDTO.class);
        verify(audit, times(1)).logEvent(event.capture());
        assertThat(event.getValue().getEventType())
            .isEqualTo(com.example.hms.enums.AuditEventType.ADMISSION_DISCHARGED);
        assertThat(event.getValue().getStatus()).isEqualTo(com.example.hms.enums.AuditStatus.SUCCESS);
        assertThat(event.getValue().getEntityType()).isEqualTo("ADMISSION");
        assertThat(event.getValue().getResourceId()).isEqualTo(admissionId.toString());
        assertThat(event.getValue().getHospitalId()).isEqualTo(hospitalId);
        assertThat(event.getValue().getPatientId()).isEqualTo(patientId);
        // Ids only: nothing the clinician typed.
        assertThat(event.getValue().getEventDescription()).isEqualTo("Stay discharged");
        assertThat(event.getValue().getEventType())
            .isIn(com.example.hms.observability.ChargebackReportService.BILLABLE);
    }

    /**
     * Review of #1753: two discharges sent together both loaded the stay open. The second one takes the
     * row lock after the first committed, reads the stay closed, and is refused: no second discharge row.
     */
    @Test
    void dischargePatient_closedByAnotherRequestSinceItWasLoaded_isRefusedAndAuditsNothing() {
        com.example.hms.service.AuditEventLogService audit =
            mock(com.example.hms.service.AuditEventLogService.class);
        service.setAuditEventLogService(audit);
        Admission admission = new Admission();
        admission.setId(admissionId);
        admission.setStatus(AdmissionStatus.ACTIVE);
        admission.setPatient(patient);
        admission.setHospital(hospital);
        AdmissionDischargeRequestDTO request = new AdmissionDischargeRequestDTO();
        request.setDischargingProviderId(staffId);
        request.setDischargeDisposition(DischargeDisposition.HOME);
        request.setDischargeSummary("Recovered, no complication");
        request.setDischargeInstructions("Rest");
        when(admissionRepository.findById(admissionId)).thenReturn(Optional.of(admission));
        lenient().when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        lenient().when(admissionRepository.save(admission)).thenReturn(admission);

        // What this request loaded is still open; what is committed, read under the lock, is not.
        when(admissionRepository.lockStatusById(admissionId)).thenReturn(Optional.of("DISCHARGED"));

        assertThatThrownBy(() -> service.dischargePatient(admissionId, request))
            .isInstanceOf(com.example.hms.exception.ConflictException.class);

        assertThat(admission.getStatus()).isEqualTo(AdmissionStatus.ACTIVE);
        verify(admissionRepository, never()).save(any());
        verifyNoInteractions(audit);
    }

    /**
     * The lock is taken on every discharge, before the stay is closed, and the stay is read again
     * under it: what a transfer committed while this request waited is not overwritten.
     */
    @Test
    void dischargePatient_takesTheDischargeLockBeforeClosingTheStay() {
        com.example.hms.service.AuditEventLogService audit =
            mock(com.example.hms.service.AuditEventLogService.class);
        service.setAuditEventLogService(audit);
        Admission admission = new Admission();
        admission.setId(admissionId);
        admission.setStatus(AdmissionStatus.ACTIVE);
        admission.setPatient(patient);
        admission.setHospital(hospital);
        AdmissionDischargeRequestDTO request = new AdmissionDischargeRequestDTO();
        request.setDischargingProviderId(staffId);
        request.setDischargeDisposition(DischargeDisposition.HOME);
        request.setDischargeSummary("Recovered, no complication");
        request.setDischargeInstructions("Rest");
        when(admissionRepository.findById(admissionId)).thenReturn(Optional.of(admission));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(admissionRepository.save(admission)).thenReturn(admission);

        when(admissionRepository.lockStatusById(admissionId)).thenReturn(Optional.of("ACTIVE"));

        service.dischargePatient(admissionId, request);

        org.mockito.InOrder order = inOrder(admissionRepository, entityManager);
        order.verify(admissionRepository).lockStatusById(admissionId);
        order.verify(entityManager).refresh(admission);
        order.verify(admissionRepository).save(admission);
        verify(audit, times(1)).logEvent(any());
    }

    /** QA D764: discharging the stay marks the registration DISCHARGED (it stays active). */
    @Test
    void qaD764_dischargingMovesTheRegistrationToDischarged() {
        Admission admission = new Admission();
        admission.setId(admissionId);
        admission.setStatus(AdmissionStatus.ACTIVE);
        admission.setPatient(patient);
        admission.setHospital(hospital);
        AdmissionDischargeRequestDTO request = new AdmissionDischargeRequestDTO();
        request.setDischargingProviderId(staffId);
        request.setDischargeDisposition(DischargeDisposition.HOME);
        request.setDischargeSummary("Recovered");
        request.setDischargeInstructions("Rest");
        com.example.hms.model.PatientHospitalRegistration registration =
            com.example.hms.model.PatientHospitalRegistration.builder()
                .stayStatus(com.example.hms.enums.PatientStayStatus.ADMITTED).active(true).build();

        when(admissionRepository.findById(admissionId)).thenReturn(Optional.of(admission));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(admissionRepository.save(admission)).thenReturn(admission);
        when(registrationRepository.findByPatientIdAndHospitalId(patientId, hospitalId))
            .thenReturn(Optional.of(registration));

        service.dischargePatient(admissionId, request);

        assertThat(registration.getStayStatus()).isEqualTo(com.example.hms.enums.PatientStayStatus.DISCHARGED);
        assertThat(registration.isActive()).isTrue();
    }

    @Test
    void dischargePatient_inAColleaguesName_isRefusedAndChangesNothing_D503() {
        Admission admission = new Admission();
        admission.setId(admissionId);
        admission.setStatus(AdmissionStatus.ACTIVE);
        admission.setPatient(patient);
        admission.setHospital(hospital);
        // QA r8 round 2: a doctor named another doctor as the discharging provider.
        UUID colleagueId = UUID.randomUUID();
        Staff colleague = new Staff(); colleague.setId(colleagueId); colleague.setHospital(hospital);
        com.example.hms.model.User colleagueUser = new com.example.hms.model.User();
        colleagueUser.setId(UUID.randomUUID());
        colleague.setUser(colleagueUser);
        when(roleValidator.isDoctor(colleagueUser.getId(), hospitalId)).thenReturn(true);
        AdmissionDischargeRequestDTO request = new AdmissionDischargeRequestDTO();
        request.setDischargingProviderId(colleagueId);
        request.setDischargeDisposition(DischargeDisposition.HOME);

        when(admissionRepository.findById(admissionId)).thenReturn(Optional.of(admission));
        when(staffRepository.findById(colleagueId)).thenReturn(Optional.of(colleague));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.dischargePatient(admissionId, request))
            .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
        assertThat(admission.getStatus()).isEqualTo(AdmissionStatus.ACTIVE);
        verify(admissionRepository, never()).save(any());
    }

    @Test
    void dischargePatient_delegatesEncounterCompletion() {
        Admission admission = new Admission();
        admission.setId(admissionId);
        admission.setStatus(AdmissionStatus.ACTIVE);
        admission.setPatient(patient);
        admission.setHospital(hospital);

        AdmissionDischargeRequestDTO request = new AdmissionDischargeRequestDTO();
        request.setDischargingProviderId(staffId);
        request.setDischargeDisposition(DischargeDisposition.HOME);
        request.setDischargeSummary("Recovered");
        request.setDischargeInstructions("Rest");

        when(admissionRepository.findById(admissionId)).thenReturn(Optional.of(admission));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(admissionRepository.save(admission)).thenReturn(admission);
        when(admissionMapper.toResponseDTO(admission)).thenReturn(new AdmissionResponseDTO());

        service.dischargePatient(admissionId, request);

        // QA D134: the stay's own encounters, never the patient-wide sweep.
        verify(stayEncounters).recordDischarge(admission, null);
        verify(encounterAutoCompletion).completeAdmissionEncounters(admissionId);
        // QA D760: the walk-in that led to the stay is closed at discharge too.
        verify(encounterAutoCompletion).completeVisitsThatLedToAdmission(admission);
    }

    /* ── P0 #4: structured bed assignment ─────────────────────────────── */

    @Test
    void dischargePatient_releasesBed() {
        Admission admission = new Admission();
        admission.setId(admissionId);
        admission.setStatus(AdmissionStatus.ACTIVE);
        admission.setPatient(patient);
        admission.setHospital(hospital);

        AdmissionDischargeRequestDTO request = new AdmissionDischargeRequestDTO();
        request.setDischargingProviderId(staffId);
        request.setDischargeDisposition(DischargeDisposition.HOME);

        when(admissionRepository.findById(admissionId)).thenReturn(Optional.of(admission));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(admissionRepository.save(admission)).thenReturn(admission);
        when(admissionMapper.toResponseDTO(admission)).thenReturn(new AdmissionResponseDTO());

        service.dischargePatient(admissionId, request);

        verify(bedAssignmentService).releaseBed(admission);
    }

    @Test
    void cancelAdmission_releasesBed() {
        Admission admission = new Admission();
        admission.setId(admissionId);
        admission.setStatus(AdmissionStatus.ACTIVE);
        when(admissionRepository.findById(admissionId)).thenReturn(Optional.of(admission));

        service.cancelAdmission(admissionId, CANCEL_REASON);

        verify(bedAssignmentService).releaseBed(admission);
        verify(admissionRepository).save(admission);
    }

    @Test
    void assignBed_delegatesAndSaves() {
        UUID bedId = UUID.randomUUID();
        Admission admission = new Admission();
        admission.setId(admissionId);
        admission.setStatus(AdmissionStatus.ACTIVE);
        admission.setHospital(hospital);
        AdmissionResponseDTO response = new AdmissionResponseDTO();

        when(admissionRepository.findById(admissionId)).thenReturn(Optional.of(admission));
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(admissionRepository.save(admission)).thenReturn(admission);
        when(admissionMapper.toResponseDTO(admission)).thenReturn(response);

        assertThat(service.assignBed(admissionId, bedId)).isEqualTo(response);
        verify(bedAssignmentService).assignBed(admission, bedId);
    }

    @Test
    void assignBed_crossTenantReadsAsNotFound() {
        Admission admission = new Admission();
        admission.setId(admissionId);
        admission.setHospital(hospital);
        when(admissionRepository.findById(admissionId)).thenReturn(Optional.of(admission));
        when(roleValidator.requireActiveHospitalId()).thenReturn(UUID.randomUUID());

        assertThatThrownBy(() -> service.assignBed(admissionId, UUID.randomUUID()))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void unassignBed_delegatesAndSaves() {
        Admission admission = new Admission();
        admission.setId(admissionId);
        admission.setHospital(hospital);
        when(admissionRepository.findById(admissionId)).thenReturn(Optional.of(admission));
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(admissionRepository.save(admission)).thenReturn(admission);
        when(admissionMapper.toResponseDTO(admission)).thenReturn(new AdmissionResponseDTO());

        // QA D1100: the release now states its reason (the call had none).
        service.unassignBed(admissionId, "Transfert en réanimation");

        verify(bedAssignmentService).unassignBed(admission);
    }

    /** QA D1100 (round 19): "Retirer le lit" freed an inpatient's bed with no reason. */
    @Test
    void unassignBed_refusesABlankReason_D1100() {
        for (String blank : new String[] {null, "", "   "}) {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.unassignBed(admissionId, blank))
                .isInstanceOf(com.example.hms.exception.BusinessException.class)
                .extracting(e -> ((com.example.hms.exception.BusinessException) e).getMessageKey())
                .isEqualTo("admission.bed.unassignReasonRequired");
        }
        org.mockito.Mockito.verifyNoInteractions(bedAssignmentService);
    }

    @Test
    void unassignBed_auditsTheReleaseWithItsReason_D1100() {
        com.example.hms.service.AuditEventLogService audit =
            mock(com.example.hms.service.AuditEventLogService.class);
        service.setAuditEventLogService(audit);
        Admission admission = new Admission();
        admission.setId(admissionId);
        admission.setHospital(hospital);
        com.example.hms.model.Bed bed = new com.example.hms.model.Bed();
        bed.setBedNumber("B-12");
        admission.setBed(bed);
        when(admissionRepository.findById(admissionId)).thenReturn(Optional.of(admission));
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(admissionRepository.save(admission)).thenReturn(admission);
        when(admissionMapper.toResponseDTO(admission)).thenReturn(new AdmissionResponseDTO());

        // No transaction here: TransactionCallbacks runs the after-commit action at once.
        service.unassignBed(admissionId, "  Transfert en réanimation ");

        org.mockito.ArgumentCaptor<com.example.hms.payload.dto.AuditEventRequestDTO> event =
            org.mockito.ArgumentCaptor.forClass(com.example.hms.payload.dto.AuditEventRequestDTO.class);
        verify(audit).logEvent(event.capture());
        assertThat(event.getValue().getEventType()).isEqualTo(com.example.hms.enums.AuditEventType.ADMISSION_BED_RELEASED);
        assertThat(event.getValue().getResourceId()).isEqualTo(admissionId.toString());
        assertThat(event.getValue().getDetails()).isEqualTo(java.util.Map.of("bed", "/B-12", "reason", "Transfert en réanimation"));
        assertThat(event.getValue().getEventDescription()).doesNotContain("réanimation");
    }

    @Test
    void getAdmissionsByPatient_followThePatientAndWithholdAForeignSensitiveAdmission() {
        // E9 #59e — the admission at Hôpital B is on the list at Hôpital A; a
        // foreign admission in a sensitive category (D3) is withheld; accounted.
        UUID otherHospitalId = UUID.randomUUID();
        Hospital other = Hospital.builder().build(); other.setId(otherHospitalId);
        Admission local = new Admission(); local.setId(UUID.randomUUID()); local.setHospital(hospital);
        Admission foreign = new Admission(); foreign.setId(UUID.randomUUID()); foreign.setHospital(other);
        Admission foreignSensitive = new Admission(); foreignSensitive.setId(UUID.randomUUID()); foreignSensitive.setHospital(other);
        AdmissionResponseDTO response = new AdmissionResponseDTO();
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(recordAccessPolicy.readableHospitalIds(any(), eq(patientId), eq(hospitalId))).thenReturn(Set.of(hospitalId, otherHospitalId));
        when(admissionRepository.findByPatient_IdAndHospital_IdInOrderByAdmissionDateTimeDesc(patientId, Set.of(hospitalId, otherHospitalId)))
            .thenReturn(List.of(local, foreign, foreignSensitive));
        when(sensitivityClassifier.effectiveCategory(any(Admission.class)))
            .thenAnswer(inv -> inv.getArgument(0) == foreignSensitive ? SensitivityCategory.BEHAVIOURAL_HEALTH : null);
        when(admissionMapper.toResponseDTO(any(Admission.class))).thenReturn(response);

        assertThat(service.getAdmissionsByPatient(patientId)).hasSize(2);
        verify(admissionRepository, never()).findByPatientIdOrderByAdmissionDateTimeDesc(any());
        verify(reachRecorder).recordReach(eq(patientId), eq(hospitalId), any(), isNull(),
            eq(Map.of(otherHospitalId.toString(), 1L)), anyString());
    }

    // ── QA D262: hospital B may not discharge, edit or cancel hospital A's admission ──

    private Admission activeAdmissionAtHospitalA() {
        Admission admission = new Admission();
        admission.setId(admissionId);
        admission.setStatus(AdmissionStatus.ACTIVE);
        admission.setPatient(patient);
        admission.setHospital(hospital);
        when(admissionRepository.findById(admissionId)).thenReturn(Optional.of(admission));
        // The caller (DOCTOR_B) acts at hospital B.
        when(roleValidator.requireActiveHospitalId()).thenReturn(UUID.randomUUID());
        return admission;
    }

    @Test
    void dischargePatient_fromAnotherHospital_isNotFound_D262() {
        Admission admission = activeAdmissionAtHospitalA();
        AdmissionDischargeRequestDTO request = new AdmissionDischargeRequestDTO();
        request.setDischargingProviderId(staffId);
        request.setDischargeDisposition(DischargeDisposition.HOME);
        request.setDischargeSummary("x");

        assertThatThrownBy(() -> service.dischargePatient(admissionId, request))
            .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
        assertThat(admission.getStatus()).isEqualTo(AdmissionStatus.ACTIVE);
        verify(admissionRepository, never()).save(any());
        verify(bedAssignmentService, never()).releaseBed(any());
        verify(encounterAutoCompletion, never()).completeAdmissionEncounters(any());
    }

    @Test
    void updateAdmission_fromAnotherHospital_isNotFound_D262() {
        Admission admission = activeAdmissionAtHospitalA();
        AdmissionUpdateRequestDTO request = new AdmissionUpdateRequestDTO();
        request.setAcuityLevel(com.example.hms.enums.AcuityLevel.values()[0]);

        assertThatThrownBy(() -> service.updateAdmission(admissionId, request))
            .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
        verify(admissionRepository, never()).save(any());
        assertThat(admission.getAcuityLevel()).isNull();
    }

    @Test
    void cancelAdmission_fromAnotherHospital_isNotFound_D262() {
        Admission admission = activeAdmissionAtHospitalA();

        assertThatThrownBy(() -> service.cancelAdmission(admissionId, CANCEL_REASON))
            .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
        assertThat(admission.getStatus()).isEqualTo(AdmissionStatus.ACTIVE);
        verify(bedAssignmentService, never()).releaseBed(any());
        verify(admissionRepository, never()).save(any());
    }

    @Test
    void admitPatient_atAnotherHospitalThanTheCallers_isNotFound_D262() {
        AdmissionRequestDTO request = new AdmissionRequestDTO();
        request.setPatientId(patientId);
        request.setHospitalId(hospitalId);
        request.setAdmittingProviderId(staffId);
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(roleValidator.requireActiveHospitalId()).thenReturn(UUID.randomUUID());

        assertThatThrownBy(() -> service.admitPatient(request))
            .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
        verify(admissionRepository, never()).save(any());
    }

    @Test
    void admitPatient_notRegisteredAtTheHospital_isNotFound_D262() {
        AdmissionRequestDTO request = new AdmissionRequestDTO();
        request.setPatientId(patientId);
        request.setHospitalId(hospitalId);
        request.setAdmittingProviderId(staffId);
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(registrationRepository.existsByPatientIdAndHospitalId(patientId, hospitalId)).thenReturn(false);

        assertThatThrownBy(() -> service.admitPatient(request))
            .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
        verify(admissionRepository, never()).save(any());
    }

    // ═══════════════ QA D1428 (round 34): a closed stay's record is protected ═══════════════

    private Admission stayInScope(AdmissionStatus status) {
        Admission admission = new Admission();
        admission.setId(admissionId);
        admission.setStatus(status);
        admission.setPatient(patient);
        admission.setHospital(hospital);
        when(admissionRepository.findById(admissionId)).thenReturn(Optional.of(admission));
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        return admission;
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = AdmissionStatus.class,
        names = {"DISCHARGED", "CANCELLED", "TRANSFERRED", "DECEASED"})
    void qaD1428_noFieldOfAClosedStayIsEdited(AdmissionStatus closed) {
        Admission admission = stayInScope(closed);
        admission.setAdmissionNotes("as written");
        AdmissionUpdateRequestDTO request = new AdmissionUpdateRequestDTO();
        request.setAdmissionNotes("rewritten");
        request.setRoomBed("MA-09");

        assertThatThrownBy(() -> service.updateAdmission(admissionId, request))
            .isInstanceOf(com.example.hms.exception.ConflictException.class)
            .hasMessage(closed == AdmissionStatus.CANCELLED ? "admission.cancelled.readOnly" : "admission.closed.readOnly");
        assertThat(admission.getAdmissionNotes()).isEqualTo("as written");
        assertThat(admission.getRoomBed()).isNull();
        verify(admissionRepository, never()).save(any());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = AdmissionStatus.class,
        names = {"PENDING", "ACTIVE", "ON_LEAVE", "AWAITING_DISCHARGE"})
    void qaD1428_everyOpenStayIsStillEdited(AdmissionStatus open) {
        Admission admission = stayInScope(open);
        AdmissionUpdateRequestDTO request = new AdmissionUpdateRequestDTO();
        request.setAdmissionNotes("rewritten");
        when(admissionRepository.save(admission)).thenReturn(admission);

        service.updateAdmission(admissionId, request);

        assertThat(admission.getAdmissionNotes()).isEqualTo("rewritten");
    }

    @Test
    void qaD1428_aDischargedStayStillTakesLateCodingAndNothingElse() {
        Admission admission = stayInScope(AdmissionStatus.DISCHARGED);
        AdmissionUpdateRequestDTO coding = new AdmissionUpdateRequestDTO();
        coding.setSecondaryDiagnosesToAdd(java.util.List.of(java.util.Map.of("code", "E11", "description", "Diabete")));
        when(admissionRepository.save(admission)).thenReturn(admission);

        service.updateAdmission(admissionId, coding);

        assertThat(admission.getSecondaryDiagnoses()).hasSize(1);

        AdmissionUpdateRequestDTO more = new AdmissionUpdateRequestDTO();
        more.setSecondaryDiagnosesToAdd(java.util.List.of(java.util.Map.of("code", "I10", "description", "HTA")));
        more.setAdmissionNotes("and a rewrite");
        assertThatThrownBy(() -> service.updateAdmission(admissionId, more))
            .isInstanceOf(com.example.hms.exception.ConflictException.class);
    }

    @Test
    void qaD1428_aCancelledStayTakesNoCoding() {
        stayInScope(AdmissionStatus.CANCELLED);
        AdmissionUpdateRequestDTO coding = new AdmissionUpdateRequestDTO();
        coding.setSecondaryDiagnosesToAdd(java.util.List.of(java.util.Map.of("code", "E11", "description", "Diabete")));

        assertThatThrownBy(() -> service.updateAdmission(admissionId, coding))
            .isInstanceOf(com.example.hms.exception.ConflictException.class)
            .hasMessage("admission.cancelled.readOnly");
    }

    @Test
    void qaD1428_aClosedStayTakesNoOrderSet() {
        stayInScope(AdmissionStatus.DISCHARGED);
        com.example.hms.payload.dto.AdmissionOrderExecutionRequestDTO request =
            new com.example.hms.payload.dto.AdmissionOrderExecutionRequestDTO();

        assertThatThrownBy(() -> service.applyOrderSets(admissionId, request))
            .isInstanceOf(com.example.hms.exception.ConflictException.class);
        verify(admissionRepository, never()).save(any());
    }

    private com.example.hms.model.Bed heldBed(Admission admission) {
        com.example.hms.model.Ward ward = new com.example.hms.model.Ward();
        ward.setCode("MA");
        com.example.hms.model.Bed bed = new com.example.hms.model.Bed();
        bed.setWard(ward);
        bed.setBedNumber("01");
        admission.setBed(bed);
        admission.setRoomBed(com.example.hms.service.BedAssignmentService.bedLabel(bed));
        return bed;
    }

    @Test
    void qaD1428_aRoomThatDisagreesWithTheHeldBedIsRefusedOnTheField() {
        Admission admission = stayInScope(AdmissionStatus.ACTIVE);
        heldBed(admission);
        String label = admission.getRoomBed();
        AdmissionUpdateRequestDTO request = new AdmissionUpdateRequestDTO();
        request.setRoomBed("MA-09");

        assertThatThrownBy(() -> service.updateAdmission(admissionId, request))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .extracting("field").isEqualTo("roomBed");
        assertThat(admission.getRoomBed()).isEqualTo(label);
    }

    @Test
    void qaD1428_theFormEchoingTheHeldBedIsNoChange() {
        Admission admission = stayInScope(AdmissionStatus.ACTIVE);
        heldBed(admission);
        String label = admission.getRoomBed();
        AdmissionUpdateRequestDTO request = new AdmissionUpdateRequestDTO();
        request.setRoomBed(" " + label.toLowerCase(java.util.Locale.ROOT) + " ");
        request.setAdmissionNotes("noted");
        when(admissionRepository.save(admission)).thenReturn(admission);

        service.updateAdmission(admissionId, request);

        assertThat(admission.getRoomBed()).isEqualTo(label);
        assertThat(admission.getAdmissionNotes()).isEqualTo("noted");
    }

    @Test
    void qaD1428_aStayWithNoStructuredBedKeepsItsFreeTextRoom() {
        Admission admission = stayInScope(AdmissionStatus.ACTIVE);
        AdmissionUpdateRequestDTO request = new AdmissionUpdateRequestDTO();
        request.setRoomBed("Salle 3");
        when(admissionRepository.save(admission)).thenReturn(admission);

        service.updateAdmission(admissionId, request);

        assertThat(admission.getRoomBed()).isEqualTo("Salle 3");
    }

    // ── Policy rule 2 (2026-11-20, provisional): the midwife and the newborn ──

    private com.example.hms.service.maternity.MidwifeNewbornCare policyRule2Care() {
        com.example.hms.service.maternity.MidwifeNewbornCare care =
            mock(com.example.hms.service.maternity.MidwifeNewbornCare.class);
        service.setMidwifeNewbornCare(care);
        return care;
    }

    @Test
    void policyRule2_aMidwifeAdmitsTheNewbornOfADeliverySheAttended() {
        com.example.hms.service.maternity.MidwifeNewbornCare care = policyRule2Care();
        AdmissionRequestDTO request = midwifeRequest(com.example.hms.enums.AdmissionType.NEWBORN);
        Admission admission = new Admission();
        admission.setId(admissionId);
        AdmissionResponseDTO response = new AdmissionResponseDTO();
        when(admissionRepository.save(any(Admission.class))).thenReturn(admission);
        when(admissionMapper.toResponseDTO(admission)).thenReturn(response);

        assertThat(service.admitPatient(request)).isEqualTo(response);

        verify(care).requireNewbornOfHerDelivery(patient, hospitalId, staff.getUser().getId());
        org.mockito.ArgumentCaptor<Admission> saved = org.mockito.ArgumentCaptor.forClass(Admission.class);
        verify(admissionRepository).save(saved.capture());
        // She is the baby's responsible clinician.
        assertThat(saved.getValue().getAdmittingProvider()).isSameAs(staff);
        assertThat(saved.getValue().getAdmissionType()).isEqualTo(com.example.hms.enums.AdmissionType.NEWBORN);
    }

    @Test
    void policyRule2_aMidwifeIsRefusedANewbornThatIsNotHers_andAnotherAdmittingProvider() {
        com.example.hms.service.maternity.MidwifeNewbornCare care = policyRule2Care();
        doThrow(new com.example.hms.exception.FieldBusinessException("patientId",
            "admission.midwife.newbornNotHers")).when(care).requireNewbornOfHerDelivery(any(), any(), any());
        AdmissionRequestDTO request = midwifeRequest(com.example.hms.enums.AdmissionType.NEWBORN);
        assertThatThrownBy(() -> service.admitPatient(request))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .hasMessageContaining("a delivery she attended");

        // Somebody else named as admitting provider: refused before the delivery is even read.
        org.mockito.Mockito.reset(care);
        UUID otherMidwife = UUID.randomUUID();
        when(roleValidator.getCurrentUserId()).thenReturn(otherMidwife);
        when(roleValidator.isMidwife(otherMidwife, hospitalId)).thenReturn(true);
        assertThatThrownBy(() -> service.admitPatient(request))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .hasMessageContaining("admitting provider herself");
        verify(care, never()).requireNewbornOfHerDelivery(any(), any(), any());
        verify(admissionRepository, never()).save(any());
    }

    @Test
    void policyRule2_aNurseGainsNoNewbornAdmission() {
        com.example.hms.service.maternity.MidwifeNewbornCare care = policyRule2Care();
        AdmissionRequestDTO request = midwifeRequest(com.example.hms.enums.AdmissionType.NEWBORN);
        // A nurse at the hospital: neither a physician nor a midwife there.
        when(roleValidator.isMidwife(staff.getUser().getId(), hospitalId)).thenReturn(false);
        org.mockito.Mockito.lenient().when(roleValidator.isNurse(staff.getUser().getId(), hospitalId)).thenReturn(true);

        assertThatThrownBy(() -> service.admitPatient(request))
            .isInstanceOf(com.example.hms.exception.BusinessException.class)
            .hasMessageContaining("not permitted to admit");
        verify(care, never()).requireNewbornOfHerDelivery(any(), any(), any());
        verify(admissionRepository, never()).save(any());
    }

    @Test
    void policyRule2_aNeonatalCotAssignedByAMidwifeAsksAPhysician_aMaternityOneDoesNot() {
        com.example.hms.service.maternity.MidwifeNewbornCare care = policyRule2Care();
        Admission admission = stayInScope(AdmissionStatus.ACTIVE);
        UUID bedId = UUID.randomUUID();
        when(admissionRepository.save(admission)).thenReturn(admission);

        when(care.requireBedAMidwifeMayAssign(admission, bedId)).thenReturn(false);
        service.assignBed(admissionId, bedId);
        verify(care, never()).askPhysicianAfterCommit(any());

        when(care.requireBedAMidwifeMayAssign(admission, bedId)).thenReturn(true);
        service.assignBed(admissionId, bedId);
        verify(care).askPhysicianAfterCommit(admission);
        verify(bedAssignmentService, times(2)).assignBed(admission, bedId);
        // The maternity placement withdrew nothing here (leaving a NICU cot is BedAssignmentService's).
        verify(care, times(1)).withdrawPhysicianTask(admissionId);
    }

    @Test
    void review1243_aSecondNeonatalPlacementWithdrawsTheEarlierTaskFirst_soThePhysiciansAreAlertedAgain() {
        com.example.hms.service.maternity.MidwifeNewbornCare care = policyRule2Care();
        Admission admission = stayInScope(AdmissionStatus.ACTIVE);
        UUID firstCot = UUID.randomUUID();
        UUID secondCot = UUID.randomUUID();
        when(admissionRepository.save(admission)).thenReturn(admission);
        when(care.requireBedAMidwifeMayAssign(any(), any())).thenReturn(true);

        service.assignBed(admissionId, firstCot);
        service.assignBed(admissionId, secondCot);

        // Each placement: the task of the earlier one goes (the in-basket files one item per
        // reference and reader, for good), then a new one is filed.
        org.mockito.InOrder order = inOrder(care);
        order.verify(care).withdrawPhysicianTask(admissionId);
        order.verify(care).askPhysicianAfterCommit(admission);
        order.verify(care).withdrawPhysicianTask(admissionId);
        order.verify(care).askPhysicianAfterCommit(admission);
    }

    @Test
    void review1243_theSameNeonatalCotPostedAgainLeavesThePhysiciansTasksUntouched() {
        // The rule answers "no new placement" for the cot the stay holds: nothing is withdrawn,
        // nothing is filed.
        com.example.hms.service.maternity.MidwifeNewbornCare care = policyRule2Care();
        Admission admission = stayInScope(AdmissionStatus.ACTIVE);
        UUID heldCot = UUID.randomUUID();
        when(admissionRepository.save(admission)).thenReturn(admission);
        when(care.requireBedAMidwifeMayAssign(admission, heldCot)).thenReturn(false);

        service.assignBed(admissionId, heldCot);

        verify(care, never()).withdrawPhysicianTask(any());
        verify(care, never()).askPhysicianAfterCommit(any());
    }

    @Test
    void policyRule2_aBedOutsideHerWardsIsNeverAssignedOrReleasedByAMidwife() {
        com.example.hms.service.maternity.MidwifeNewbornCare care = policyRule2Care();
        Admission admission = stayInScope(AdmissionStatus.ACTIVE);
        UUID bedId = UUID.randomUUID();
        when(care.requireBedAMidwifeMayAssign(admission, bedId)).thenThrow(
            new com.example.hms.exception.FieldBusinessException("bedId", "admission.bed.midwifeWards"));
        assertThatThrownBy(() -> service.assignBed(admissionId, bedId))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class);
        verify(bedAssignmentService, never()).assignBed(any(Admission.class), any(UUID.class));

        doThrow(new com.example.hms.exception.BusinessException("admission.bed.midwifeWards"))
            .when(care).requireBedAMidwifeMayRelease(admission);
        assertThatThrownBy(() -> service.unassignBed(admissionId, "Sortie"))
            .isInstanceOf(com.example.hms.exception.BusinessException.class);
        verify(bedAssignmentService, never()).unassignBed(any());
    }

    /** QA R97-38, episode then admission: a labour admission names itself on her active episode; no other does. */
    @Test
    void aLabourAdmissionLinksHerActiveEpisodeAndAnotherAdmissionDoesNot() {
        wireSafeguarding();
        com.example.hms.service.LaborService labour = org.mockito.Mockito.mock(com.example.hms.service.LaborService.class);
        service.setLaborService(labour);

        assertThat(service.admitPatient(labourAdmissionOfAgedYears(30))).isNotNull();

        verify(labour).linkActiveEpisodeToStay(patientId, hospitalId, admissionId);

        org.mockito.Mockito.clearInvocations(labour);
        AdmissionRequestDTO elective = midwifeRequest(com.example.hms.enums.AdmissionType.ELECTIVE);
        elective.setAdmissionDateTime(java.time.LocalDateTime.now());
        try {
            service.admitPatient(elective);
        } catch (RuntimeException refusedForAnotherReason) {
            // A midwife may not admit electively here; either way no episode is linked.
        }
        verify(labour, org.mockito.Mockito.never()).linkActiveEpisodeToStay(any(), any(), any());
    }
}

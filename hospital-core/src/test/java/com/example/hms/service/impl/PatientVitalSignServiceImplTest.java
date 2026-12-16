package com.example.hms.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.PatientVitalSignMapper;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientHospitalRegistration;
import com.example.hms.model.PatientVitalSign;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.payload.dto.PatientResponseDTO;
import com.example.hms.payload.dto.PatientVitalSignRequestDTO;
import com.example.hms.payload.dto.PatientVitalSignResponseDTO;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.PatientHospitalRegistrationRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.PatientVitalSignRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageRequest;

@ExtendWith(MockitoExtension.class)
class PatientVitalSignServiceImplTest {

    @Mock
    private com.example.hms.service.support.PatientRegistrationGuard patientRegistrationGuard;

    @Mock
    private PatientRepository patientRepository;

    @Mock
    private PatientHospitalRegistrationRepository registrationRepository;

    @Mock
    private HospitalRepository hospitalRepository;

    @Mock
    private StaffRepository staffRepository;

    @Mock
    private UserRoleHospitalAssignmentRepository assignmentRepository;

    @Mock
    private PatientVitalSignRepository vitalSignRepository;

    @Mock
    private com.example.hms.service.support.PatientChartAccess patientChartAccess;

    @Mock
    private com.example.hms.service.recordaccess.RecordAccessPolicy recordAccessPolicy;

    @Mock
    private com.example.hms.service.recordaccess.CrossHospitalReachRecorder reachRecorder;

    private PatientVitalSignServiceImpl service;
    @org.mockito.Mock
    private com.example.hms.service.vitals.News2EscalationService news2EscalationService;

    private final PatientVitalSignMapper mapper = new PatientVitalSignMapper();
    @Mock
    private com.example.hms.repository.AdmissionRepository admissionRepository;
    @Mock
    private com.example.hms.repository.EncounterRepository encounterRepository;

    @BeforeEach
    void setUp() {
        service = new PatientVitalSignServiceImpl(
            patientRepository,
            registrationRepository,
            hospitalRepository,
            staffRepository,
            assignmentRepository,
            vitalSignRepository,
            mapper,
            patientRegistrationGuard,
            patientChartAccess,
            recordAccessPolicy,
            reachRecorder,
            new com.example.hms.service.vitals.VitalSignJudgement(
            org.mockito.Mockito.mock(com.example.hms.repository.NewbornAssessmentRepository.class), news2EscalationService,
            org.mockito.Mockito.mock(com.example.hms.service.NotificationService.class),
            com.example.hms.i18n.TestMessageSources.bundles(),
            org.mockito.Mockito.mock(com.example.hms.repository.DeliveryNewbornRepository.class),
            com.example.hms.service.vitals.SevereHypertensionFixtures.actingHospitalOnly(
                org.mockito.Mockito.mock(com.example.hms.repository.DeliveryRecordRepository.class))),
            new com.example.hms.service.support.DischargedPatientGuard(admissionRepository, encounterRepository),
            encounterRepository,
            new com.example.hms.service.recordaccess.ProxyRecordFilter(
                new com.example.hms.service.recordaccess.SensitivityClassifierImpl(),
                mock(com.example.hms.repository.LabTestDefinitionRepository.class)));
    }

    @org.junit.jupiter.api.AfterEach
    void clearCallerIdentity() {
        com.example.hms.security.CallerIdentityTestSupport.clear();
    }

    @Test
    void recordVitalResolvesContextFromRegistrationAndRecorderUser() {
        UUID patientId = UUID.randomUUID();
        UUID hospitalId = UUID.randomUUID();
        UUID recorderUserId = UUID.randomUUID();

        Patient patient = minimalPatient(patientId);
        Hospital hospital = minimalHospital(hospitalId);
        PatientHospitalRegistration registration = minimalRegistration(patient, hospital);

        UserRoleHospitalAssignment staffAssignment = minimalAssignment(hospital, true);
        Staff staff = minimalStaff(recorderUserId, hospital, staffAssignment);

        PatientVitalSignRequestDTO request = PatientVitalSignRequestDTO.builder()
            .hospitalId(hospitalId)
            .recordedByStaffId(null)
            .recordedByAssignmentId(null)
            .recordedAt(LocalDateTime.now())
            .temperatureCelsius(37.5)
            .heartRateBpm(80)
            .build();

        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(registrationRepository.findByPatientIdAndHospitalIdAndActiveTrue(patientId, hospitalId))
            .thenReturn(Optional.of(registration));
        when(staffRepository.findByUserIdAndHospitalId(recorderUserId, hospitalId))
            .thenReturn(Optional.of(staff));
        when(vitalSignRepository.save(any(PatientVitalSign.class)))
            .thenAnswer(invocation -> {
                PatientVitalSign entity = invocation.getArgument(0);
                entity.setId(UUID.randomUUID());
                return entity;
            });

        PatientVitalSignResponseDTO response = service.recordVital(patientId, request, recorderUserId);

        assertThat(response.getPatientId()).isEqualTo(patientId);
        assertThat(response.getHospitalId()).isEqualTo(hospitalId);
        assertThat(response.getRecordedByStaffId()).isEqualTo(staff.getId());

        ArgumentCaptor<PatientVitalSign> captor = ArgumentCaptor.forClass(PatientVitalSign.class);
        verify(vitalSignRepository).save(captor.capture());
        assertThat(captor.getValue().getRegistration()).isEqualTo(registration);
        assertThat(captor.getValue().getRecordedByAssignment()).isEqualTo(staffAssignment);
    }

    /** QA D1077 (round 19): POST /patients/{id}/vitals stored 56 cm for a 67-year-old. */
    @Test
    void recordVital_refusesAHeadCircumferenceForAnAdult_D1077() {
        UUID patientId = UUID.randomUUID();
        UUID hospitalId = UUID.randomUUID();
        UUID recorderUserId = UUID.randomUUID();
        Patient patient = minimalPatient(patientId);
        patient.setDateOfBirth(java.time.LocalDate.now().minusYears(67));
        Hospital hospital = minimalHospital(hospitalId);
        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(registrationRepository.findByPatientIdAndHospitalIdAndActiveTrue(patientId, hospitalId))
            .thenReturn(Optional.of(minimalRegistration(patient, hospital)));
        when(staffRepository.findByUserIdAndHospitalId(recorderUserId, hospitalId))
            .thenReturn(Optional.of(minimalStaff(recorderUserId, hospital, minimalAssignment(hospital, true))));
        PatientVitalSignRequestDTO request = PatientVitalSignRequestDTO.builder()
            .hospitalId(hospitalId).recordedAt(LocalDateTime.now()).headCircumferenceCm(56.0).build();

        assertThatThrownBy(() -> service.recordVital(patientId, request, recorderUserId))
            .isInstanceOf(BusinessException.class)
            .hasMessage("vitals.headCircumference.notApplicable");
        verify(vitalSignRepository, never()).save(any());
    }

    @Test
    void recordVital_keepsAChildsHeadCircumference_D1077() {
        UUID patientId = UUID.randomUUID();
        UUID hospitalId = UUID.randomUUID();
        UUID recorderUserId = UUID.randomUUID();
        Patient patient = minimalPatient(patientId);
        patient.setDateOfBirth(java.time.LocalDate.now().minusYears(2));
        Hospital hospital = minimalHospital(hospitalId);
        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(registrationRepository.findByPatientIdAndHospitalIdAndActiveTrue(patientId, hospitalId))
            .thenReturn(Optional.of(minimalRegistration(patient, hospital)));
        when(staffRepository.findByUserIdAndHospitalId(recorderUserId, hospitalId))
            .thenReturn(Optional.of(minimalStaff(recorderUserId, hospital, minimalAssignment(hospital, true))));
        when(vitalSignRepository.save(any(PatientVitalSign.class))).thenAnswer(inv -> inv.getArgument(0));
        PatientVitalSignRequestDTO request = PatientVitalSignRequestDTO.builder()
            .hospitalId(hospitalId).recordedAt(LocalDateTime.now()).headCircumferenceCm(47.0).build();

        service.recordVital(patientId, request, recorderUserId);

        ArgumentCaptor<PatientVitalSign> captor = ArgumentCaptor.forClass(PatientVitalSign.class);
        verify(vitalSignRepository).save(captor.capture());
        assertThat(captor.getValue().getHeadCircumferenceCm()).isEqualTo(47.0);
    }

    @Test
    void recordVitalThrowsWhenAssignmentHospitalMismatch() {
        UUID patientId = UUID.randomUUID();
        UUID hospitalId = UUID.randomUUID();
        UUID assignmentId = UUID.randomUUID();
        UUID recorderUserId = UUID.randomUUID();

        Patient patient = minimalPatient(patientId);
        Hospital hospital = minimalHospital(hospitalId);
        PatientHospitalRegistration registration = minimalRegistration(patient, hospital);

        UserRoleHospitalAssignment mismatchedAssignment = minimalAssignment(minimalHospital(UUID.randomUUID()), true);
        PatientVitalSignRequestDTO request = PatientVitalSignRequestDTO.builder()
            .hospitalId(hospitalId)
            .recordedByAssignmentId(assignmentId)
            .recordedAt(LocalDateTime.now())
            .build();

        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(registrationRepository.findByPatientIdAndHospitalIdAndActiveTrue(patientId, hospitalId))
            .thenReturn(Optional.of(registration));
        when(staffRepository.findByUserIdAndHospitalId(recorderUserId, hospitalId))
            .thenReturn(Optional.of(minimalStaff(recorderUserId, hospital, minimalAssignment(hospital, true))));
        when(assignmentRepository.findById(assignmentId)).thenReturn(Optional.of(mismatchedAssignment));

        assertThatThrownBy(() -> service.recordVital(patientId, request, recorderUserId))
            .isInstanceOf(BusinessException.class)
            // QA D1232 (round 24): a keyed refusal now (this test runs without bundles).
            .hasFieldOrPropertyWithValue("messageKey", "vitals.recorderAssignmentOtherHospital");

        verify(vitalSignRepository, never()).save(any());
    }

    @Test
    void recordVitalThrowsWhenRecorderStaffHospitalMismatch() {
        UUID patientId = UUID.randomUUID();
        UUID hospitalId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();

        Patient patient = minimalPatient(patientId);
        Hospital hospital = minimalHospital(hospitalId);
        PatientHospitalRegistration registration = minimalRegistration(patient, hospital);

        Staff staff = minimalStaff(UUID.randomUUID(), minimalHospital(UUID.randomUUID()), null);
        staff.setId(staffId);

        PatientVitalSignRequestDTO request = PatientVitalSignRequestDTO.builder()
            .hospitalId(hospitalId)
            .recordedByStaffId(staffId)
            .recordedAt(LocalDateTime.now())
            .build();

        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(registrationRepository.findByPatientIdAndHospitalIdAndActiveTrue(patientId, hospitalId))
            .thenReturn(Optional.of(registration));
        com.example.hms.security.CallerIdentityTestSupport.actAs(staff, null);
        when(staffRepository.findByIdAndActiveTrue(staffId)).thenReturn(Optional.of(staff));

        UUID randomId = UUID.randomUUID();
        assertThatThrownBy(() -> service.recordVital(patientId, request, randomId))
            .isInstanceOf(BusinessException.class)
            // QA D1232 (round 24): a keyed refusal now (this test runs without bundles).
            .hasFieldOrPropertyWithValue("messageKey", "vitals.recorderStaffOtherHospital");
    }

    @Test
    void recordVitalThrowsWhenRequestedHospitalNotFound() {
        UUID patientId = UUID.randomUUID();
        UUID hospitalId = UUID.randomUUID();

        Patient patient = minimalPatient(patientId);
        patient.setHospitalId(null);

        PatientVitalSignRequestDTO request = PatientVitalSignRequestDTO.builder()
            .hospitalId(hospitalId)
            .recordedAt(LocalDateTime.now())
            .build();

        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(registrationRepository.findByPatientIdAndHospitalIdAndActiveTrue(patientId, hospitalId))
            .thenReturn(Optional.empty());
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.empty());

        UUID randomId = UUID.randomUUID();
        assertThatExceptionOfType(ResourceNotFoundException.class)

            .isThrownBy(() -> service.recordVital(patientId, request, randomId))

            .satisfies(e -> assertThat(e.getMessageKey()).isEqualTo("hospital.notFound"));
    }

    @Test
    void recordVitalUsesFirstActiveRegistrationWhenHospitalNotSpecified() {
        UUID patientId = UUID.randomUUID();
        UUID recorderUserId = UUID.randomUUID();

        Patient patient = minimalPatient(patientId);
        patient.setHospitalId(UUID.randomUUID());
        when(hospitalRepository.findClinicalById(patient.getHospitalId())).thenReturn(Optional.empty());

        UserRoleHospitalAssignment assignment = minimalAssignment(minimalHospital(UUID.randomUUID()), true);
        Staff staff = minimalStaff(recorderUserId, assignment.getHospital(), assignment);

        PatientVitalSignRequestDTO request = PatientVitalSignRequestDTO.builder()
            .recordedAt(LocalDateTime.now())
            .build();

        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(registrationRepository.findByPatientId(patientId)).thenReturn(List.of());
        when(staffRepository.findFirstByUserIdOrderByCreatedAtAsc(recorderUserId)).thenReturn(Optional.of(staff));
        when(vitalSignRepository.save(any(PatientVitalSign.class)))
            .thenAnswer(invocation -> {
                PatientVitalSign entity = invocation.getArgument(0);
                entity.setId(UUID.randomUUID());
                return entity;
            });

        PatientVitalSignResponseDTO response = service.recordVital(patientId, request, recorderUserId);

        assertThat(response.getRegistrationId()).isNull();
        assertThat(response.getHospitalId()).isNull();
    }

    @Test
    void recordVitalThrowsWhenRegistrationBelongsToDifferentPatient() {
        UUID patientId = UUID.randomUUID();
        UUID registrationId = UUID.randomUUID();

        Patient patient = minimalPatient(patientId);
        Patient otherPatient = minimalPatient(UUID.randomUUID());
        PatientHospitalRegistration registration = minimalRegistration(otherPatient, minimalHospital(UUID.randomUUID()));
        registration.setId(registrationId);

        PatientVitalSignRequestDTO request = PatientVitalSignRequestDTO.builder()
            .registrationId(registrationId)
            .recordedAt(LocalDateTime.now())
            .build();

        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(registrationRepository.findById(registrationId)).thenReturn(Optional.of(registration));

        UUID randomId = UUID.randomUUID();
        assertThatThrownBy(() -> service.recordVital(patientId, request, randomId))
            .isInstanceOf(BusinessException.class)
            // QA D1232 (round 24): a keyed refusal now (this test runs without bundles).
            .hasFieldOrPropertyWithValue("messageKey", "vitals.registrationOtherPatient");
    }

    @Test
    void recordVitalThrowsWhenAssignmentInactive() {
        UUID patientId = UUID.randomUUID();
        UUID hospitalId = UUID.randomUUID();
        UUID assignmentId = UUID.randomUUID();

        Patient patient = minimalPatient(patientId);
        Hospital hospital = minimalHospital(hospitalId);
        PatientHospitalRegistration registration = minimalRegistration(patient, hospital);

        UserRoleHospitalAssignment inactiveAssignment = minimalAssignment(hospital, false);

        PatientVitalSignRequestDTO request = PatientVitalSignRequestDTO.builder()
            .hospitalId(hospitalId)
            .recordedByAssignmentId(assignmentId)
            .recordedAt(LocalDateTime.now())
            .build();

        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(registrationRepository.findByPatientIdAndHospitalIdAndActiveTrue(patientId, hospitalId))
            .thenReturn(Optional.of(registration));
        when(staffRepository.findByUserIdAndHospitalId(any(), any()))
            .thenReturn(Optional.of(minimalStaff(UUID.randomUUID(), hospital, null)));
        when(assignmentRepository.findById(assignmentId)).thenReturn(Optional.of(inactiveAssignment));

        UUID randomId = UUID.randomUUID();
        assertThatThrownBy(() -> service.recordVital(patientId, request, randomId))
            .isInstanceOf(BusinessException.class)
            // QA D1232 (round 24): a keyed refusal now (this test runs without bundles).
            .hasFieldOrPropertyWithValue("messageKey", "vitals.assignmentInactive");
    }

    @Test
    void recordVitalThrowsWhenAssignmentNotFound() {
        UUID patientId = UUID.randomUUID();
        UUID hospitalId = UUID.randomUUID();
        UUID assignmentId = UUID.randomUUID();
        UUID recorderUserId = UUID.randomUUID();

        Patient patient = minimalPatient(patientId);
        Hospital hospital = minimalHospital(hospitalId);
        PatientHospitalRegistration registration = minimalRegistration(patient, hospital);
        Staff staff = minimalStaff(recorderUserId, hospital, minimalAssignment(hospital, true));

        PatientVitalSignRequestDTO request = PatientVitalSignRequestDTO.builder()
            .hospitalId(hospitalId)
            .recordedByAssignmentId(assignmentId)
            .recordedAt(LocalDateTime.now())
            .build();

        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(registrationRepository.findByPatientIdAndHospitalIdAndActiveTrue(patientId, hospitalId))
            .thenReturn(Optional.of(registration));
        when(staffRepository.findByUserIdAndHospitalId(recorderUserId, hospitalId)).thenReturn(Optional.of(staff));
        when(assignmentRepository.findById(assignmentId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.recordVital(patientId, request, recorderUserId))
            .isInstanceOf(ResourceNotFoundException.class)
            .hasFieldOrPropertyWithValue("messageKey", "roleAssignment.notFound");
    }

    @Test
    void recordVitalThrowsWhenStaffIdInvalid() {
        UUID patientId = UUID.randomUUID();
        UUID hospitalId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();

        Patient patient = minimalPatient(patientId);
        Hospital hospital = minimalHospital(hospitalId);
        PatientHospitalRegistration registration = minimalRegistration(patient, hospital);

        PatientVitalSignRequestDTO request = PatientVitalSignRequestDTO.builder()
            .hospitalId(hospitalId)
            .recordedByStaffId(staffId)
            .recordedAt(LocalDateTime.now())
            .build();

        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(registrationRepository.findByPatientIdAndHospitalIdAndActiveTrue(patientId, hospitalId))
            .thenReturn(Optional.of(registration));
        when(staffRepository.findByIdAndActiveTrue(staffId)).thenReturn(Optional.empty());

        UUID randomId = UUID.randomUUID();
        assertThatThrownBy(() -> service.recordVital(patientId, request, randomId))
            .isInstanceOf(ResourceNotFoundException.class)
            .hasFieldOrPropertyWithValue("messageKey", "staff.not.found.or.inactive");
    }

    @Test
    void recordVitalThrowsWhenRegistrationMissing() {
        UUID patientId = UUID.randomUUID();
        UUID registrationId = UUID.randomUUID();

        Patient patient = minimalPatient(patientId);

        PatientVitalSignRequestDTO request = PatientVitalSignRequestDTO.builder()
            .registrationId(registrationId)
            .recordedAt(LocalDateTime.now())
            .build();

        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(registrationRepository.findById(registrationId)).thenReturn(Optional.empty());

        UUID randomId = UUID.randomUUID();
        assertThatThrownBy(() -> service.recordVital(patientId, request, randomId))
            .isInstanceOf(ResourceNotFoundException.class)
            .hasFieldOrPropertyWithValue("messageKey", "registration.notFound");
    }

    @Test
    void getRecentVitals_staffWithNoHospitalScope_refusesInsteadOfReadingEveryHospital() {
        UUID patientId = UUID.randomUUID();
        when(patientChartAccess.require(patientId, null)).thenReturn(minimalPatient(patientId));
        // Stubbed so the test would SEE the leak if the fallback ever ran again.
        org.mockito.Mockito.lenient().when(vitalSignRepository.findByPatient_IdOrderByRecordedAtDesc(any(), any()))
            .thenReturn(List.of(PatientVitalSign.builder().build()));

        assertThatThrownBy(() -> service.getRecentVitals(patientId, null, 5))
            .isInstanceOf(ResourceNotFoundException.class)
            .extracting(thrown -> ((ResourceNotFoundException) thrown).getMessageKey())
            .isEqualTo("patient.notFound");

        verify(vitalSignRepository, never()).findByPatient_IdOrderByRecordedAtDesc(any(), any());
        org.mockito.Mockito.verifyNoInteractions(reachRecorder, recordAccessPolicy);
    }

    @Test
    void getRecentVitals_staffRead_goesThroughTheChartGateFirst() {
        UUID patientId = UUID.randomUUID();
        UUID hospitalId = UUID.randomUUID();
        when(patientChartAccess.require(patientId, hospitalId))
            .thenThrow(new ResourceNotFoundException("patient.notFound", patientId));

        assertThatThrownBy(() -> service.getRecentVitals(patientId, hospitalId, 5))
            .isInstanceOf(ResourceNotFoundException.class);

        org.mockito.Mockito.verifyNoInteractions(vitalSignRepository);
    }

    @Test
    void getRecentVitals_readsTheReadableHospitalsAndAccountsTheForeignRows() {
        UUID patientId = UUID.randomUUID();
        UUID hospitalId = UUID.randomUUID();
        UUID otherHospitalId = UUID.randomUUID();
        Patient patient = minimalPatient(patientId);
        PatientVitalSign local = PatientVitalSign.builder()
            .patient(patient).hospital(minimalHospital(hospitalId)).recordedAt(LocalDateTime.now()).build();
        local.setId(UUID.randomUUID());
        PatientVitalSign foreign = PatientVitalSign.builder()
            .patient(patient).hospital(minimalHospital(otherHospitalId)).recordedAt(LocalDateTime.now().minusHours(1)).build();
        foreign.setId(UUID.randomUUID());
        when(patientChartAccess.require(patientId, hospitalId)).thenReturn(patient);
        when(recordAccessPolicy.readableHospitalIds(any(), org.mockito.ArgumentMatchers.eq(patientId),
            org.mockito.ArgumentMatchers.eq(hospitalId))).thenReturn(java.util.Set.of(hospitalId, otherHospitalId));
        when(vitalSignRepository.findByPatient_IdAndHospital_IdInOrderByRecordedAtDesc(patientId,
            java.util.Set.of(hospitalId, otherHospitalId), PageRequest.of(0, 3)))
            .thenReturn(List.of(local, foreign));

        List<PatientVitalSignResponseDTO> responses = service.getRecentVitals(patientId, hospitalId, 3);

        assertThat(responses).extracting(PatientVitalSignResponseDTO::getHospitalId)
            .containsExactly(hospitalId, otherHospitalId);
        verify(reachRecorder).recordReach(org.mockito.ArgumentMatchers.eq(patientId),
            org.mockito.ArgumentMatchers.eq(hospitalId), any(), org.mockito.ArgumentMatchers.isNull(),
            org.mockito.ArgumentMatchers.eq(java.util.Map.of(otherHospitalId.toString(), 1L)),
            org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void review1237_noReassuringNews2ForAPostpartumMother_theScoreStaysForAnAdult() {
        UUID patientId = UUID.randomUUID();
        UUID hospitalId = UUID.randomUUID();
        Patient patient = minimalPatient(patientId);
        PatientVitalSign today = PatientVitalSign.builder().patient(patient).hospital(minimalHospital(hospitalId))
            .respiratoryRateBpm(16).spo2Percent(98).onOxygen(false).temperatureCelsius(37.0).systolicBpMmHg(162)
            .heartRateBpm(80).consciousnessLevel(com.example.hms.enums.ConsciousnessLevel.ALERT)
            .recordedAt(LocalDateTime.now()).source("POSTPARTUM").build();
        today.setId(UUID.randomUUID());
        PatientVitalSign lastMonth = PatientVitalSign.builder().patient(patient).hospital(minimalHospital(hospitalId))
            .respiratoryRateBpm(16).spo2Percent(98).onOxygen(false).temperatureCelsius(37.0).systolicBpMmHg(120)
            .heartRateBpm(80).consciousnessLevel(com.example.hms.enums.ConsciousnessLevel.ALERT)
            .recordedAt(LocalDateTime.now().minusDays(90)).source("NURSE_STATION").build();
        lastMonth.setId(UUID.randomUUID());
        when(patientChartAccess.require(patientId, hospitalId)).thenReturn(patient);
        when(recordAccessPolicy.readableHospitalIds(any(), org.mockito.ArgumentMatchers.eq(patientId),
            org.mockito.ArgumentMatchers.eq(hospitalId))).thenReturn(java.util.Set.of(hospitalId));
        when(vitalSignRepository.findByPatient_IdAndHospital_IdInOrderByRecordedAtDesc(patientId,
            java.util.Set.of(hospitalId), PageRequest.of(0, 2))).thenReturn(List.of(today, lastMonth));
        com.example.hms.service.vitals.News2Applicability applicability =
            org.mockito.Mockito.mock(com.example.hms.service.vitals.News2Applicability.class);
        when(applicability.applicabilityOf(any(), any(), any())).thenAnswer(inv ->
            new com.example.hms.service.vitals.News2Applicability.Applicability(
                ((LocalDateTime) inv.getArgument(2)).isAfter(LocalDateTime.now().minusDays(42))
                    ? com.example.hms.service.vitals.News2Applicability.Status.OBSTETRIC
                    : com.example.hms.service.vitals.News2Applicability.Status.APPLIES, null));
        service.setNews2Applicability(applicability);

        List<PatientVitalSignResponseDTO> responses = service.getRecentVitals(patientId, hospitalId, 2);

        assertThat(responses.get(0).getNewsScore()).isNull();
        assertThat(responses.get(0).getNewsRiskBand()).isNull();
        assertThat(responses.get(0).getNewsNotValidated()).isEqualTo("OBSTETRIC");
        assertThat(responses.get(1).getNewsScore()).isNotNull();
        assertThat(responses.get(1).getNewsNotValidated()).isNull();
    }

    @Test
    void getRecentVitalsForPatientPortal_readsThePatientsOwnRows_withoutTheStaffGate() {
        UUID patientId = UUID.randomUUID();
        PatientVitalSign vitalSign = PatientVitalSign.builder()
            .patient(minimalPatient(patientId))
            .recordedAt(LocalDateTime.now())
            .build();
        vitalSign.setId(UUID.randomUUID());
        when(patientChartAccess.requireOwnRecord(patientId)).thenReturn(minimalPatient(patientId));
        when(vitalSignRepository.findByPatient_IdOrderByRecordedAtDesc(patientId, PageRequest.of(0, 1)))
            .thenReturn(List.of(vitalSign));

        List<PatientVitalSignResponseDTO> responses = service.getRecentVitalsForPatientPortal(patientId, 0);

        assertThat(responses).hasSize(1);
        assertThat(responses.get(0).getPatientId()).isEqualTo(patientId);
        verify(patientChartAccess, never()).require(any(), any());
        org.mockito.Mockito.verifyNoInteractions(reachRecorder);
    }

    @Test
    void patientReadsOfVitals_nameTheRecorderWithoutTheStaffOrAssignmentIds() throws Exception {
        // QA 2026-12-16 Lows: the health summary's recentVitals sent recordedByStaffId and
        // recordedByAssignmentId, the hospital's internal keys, to the patient.
        UUID patientId = UUID.randomUUID();
        com.example.hms.model.Staff nurse = new com.example.hms.model.Staff();
        nurse.setId(UUID.randomUUID());
        nurse.setName("Infirmière Exemplé");
        com.example.hms.model.UserRoleHospitalAssignment assignment = new com.example.hms.model.UserRoleHospitalAssignment();
        assignment.setId(UUID.randomUUID());
        PatientVitalSign vitalSign = PatientVitalSign.builder()
            .patient(minimalPatient(patientId))
            .recordedByStaff(nurse)
            .recordedByAssignment(assignment)
            .notes("Mesure au repos")
            .heartRateBpm(72)
            .recordedAt(LocalDateTime.now())
            .build();
        vitalSign.setId(UUID.randomUUID());
        when(patientChartAccess.requireOwnRecord(patientId)).thenReturn(minimalPatient(patientId));
        when(vitalSignRepository.findByPatient_IdOrderByRecordedAtDesc(patientId, PageRequest.of(0, 5)))
            .thenReturn(List.of(vitalSign));
        when(vitalSignRepository.findPageByPatient_IdOrderByRecordedAtDesc(patientId, PageRequest.of(0, 10)))
            .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(vitalSign), PageRequest.of(0, 10), 1));

        com.fasterxml.jackson.databind.ObjectMapper json = new com.fasterxml.jackson.databind.ObjectMapper()
            .findAndRegisterModules();
        List<PatientVitalSignResponseDTO> patientReads = new java.util.ArrayList<>();
        patientReads.addAll(service.getRecentVitalsForPatientPortal(patientId, 5));
        patientReads.addAll(service.getVitalsPageForPatientPortal(patientId, 0, 10).getContent());
        assertThat(patientReads).hasSize(2);
        for (PatientVitalSignResponseDTO read : patientReads) {
            com.fasterxml.jackson.databind.JsonNode row = json.valueToTree(read);
            assertThat(row.has("recordedByStaffId")).as("no staff id key").isFalse();
            assertThat(row.has("recordedByAssignmentId")).as("no assignment id key").isFalse();
            assertThat(row.get("recordedByName").asText()).isEqualTo("Infirmière Exemplé");
            assertThat(row.get("notes").asText()).contains("Mesure au repos");
            assertThat(row.get("heartRateBpm").asInt()).isEqualTo(72);
        }
        // The staff read keeps both ids.
        PatientVitalSignResponseDTO staffRead = mapper.toResponse(vitalSign);
        assertThat(staffRead.getRecordedByStaffId()).isEqualTo(nurse.getId());
        assertThat(staffRead.getRecordedByAssignmentId()).isEqualTo(assignment.getId());
        assertThat(json.valueToTree(staffRead).has("recordedByStaffId")).isTrue();
    }

    @Test
    void getRecentVitalsForProxy_withholdsAVitalTakenDuringASensitiveVisit_D2730() {
        UUID patientId = UUID.randomUUID();
        com.example.hms.model.Hospital clinic = new com.example.hms.model.Hospital();
        clinic.setId(UUID.randomUUID());
        LocalDateTime hivVisitTime = LocalDateTime.now().minusDays(5);
        com.example.hms.model.Encounter hivVisit = new com.example.hms.model.Encounter();
        hivVisit.setId(UUID.randomUUID());
        hivVisit.setHospital(clinic);
        hivVisit.setSensitivityCategory(com.example.hms.enums.SensitivityCategory.HIV);
        hivVisit.setEncounterDate(hivVisitTime);
        hivVisit.setStatus(com.example.hms.enums.EncounterStatus.COMPLETED);
        hivVisit.setCheckoutTimestamp(hivVisitTime.plusHours(1));
        PatientVitalSign duringTheHivVisit = PatientVitalSign.builder().patient(minimalPatient(patientId))
            .hospital(clinic).recordedAt(hivVisitTime.plusMinutes(10)).weightKg(61.0).build();
        duringTheHivVisit.setId(UUID.randomUUID());
        PatientVitalSign anotherDay = PatientVitalSign.builder().patient(minimalPatient(patientId))
            .hospital(clinic).recordedAt(hivVisitTime.minusDays(20)).weightKg(63.0).build();
        anotherDay.setId(UUID.randomUUID());
        when(patientChartAccess.requireOwnRecord(patientId)).thenReturn(minimalPatient(patientId));
        when(encounterRepository.findVisitsByPatientId(
                org.mockito.ArgumentMatchers.eq(patientId), any()))
            .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(hivVisit)));
        when(vitalSignRepository.findByPatient_IdOrderByRecordedAtDesc(
                org.mockito.ArgumentMatchers.eq(patientId), any()))
            .thenReturn(List.of(duringTheHivVisit, anotherDay));

        List<PatientVitalSignResponseDTO> shown = service.getRecentVitalsForProxy(patientId, 5);

        assertThat(shown).extracting(PatientVitalSignResponseDTO::getId).containsExactly(anotherDay.getId());
        // The patient's own read still holds both.
        assertThat(service.getRecentVitalsForPatientPortal(patientId, 5)).hasSize(2);
    }

    @Test
    void getVitalsPageForPatientPortal_pagesTheWholeHistoryWithItsTotal_D1379() {
        // QA D1379 (D1347 class): /my-vitals showed the 10 newest of 45 records.
        UUID patientId = UUID.randomUUID();
        PatientVitalSign vitalSign = PatientVitalSign.builder()
            .patient(minimalPatient(patientId))
            .recordedAt(LocalDateTime.now())
            .build();
        vitalSign.setId(UUID.randomUUID());
        when(patientChartAccess.requireOwnRecord(patientId)).thenReturn(minimalPatient(patientId));
        when(vitalSignRepository.findPageByPatient_IdOrderByRecordedAtDesc(patientId, PageRequest.of(4, 10)))
            .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(vitalSign), PageRequest.of(4, 10), 41));

        org.springframework.data.domain.Page<PatientVitalSignResponseDTO> page =
            service.getVitalsPageForPatientPortal(patientId, 4, 10);

        assertThat(page.getTotalElements()).isEqualTo(41);
        assertThat(page.getContent()).singleElement()
            .extracting(PatientVitalSignResponseDTO::getPatientId).isEqualTo(patientId);
        verify(patientChartAccess, never()).require(any(), any());
    }

    @Test
    void getVitalsPageForPatientPortal_lowersAnOversizedPageAndANegativeIndex_D1379() {
        UUID patientId = UUID.randomUUID();
        when(patientChartAccess.requireOwnRecord(patientId)).thenReturn(minimalPatient(patientId));
        when(vitalSignRepository.findPageByPatient_IdOrderByRecordedAtDesc(any(), any()))
            .thenReturn(org.springframework.data.domain.Page.empty());

        service.getVitalsPageForPatientPortal(patientId, -3, 5000);

        verify(vitalSignRepository).findPageByPatient_IdOrderByRecordedAtDesc(patientId,
            PageRequest.of(0, com.example.hms.service.PatientVitalSignService.PORTAL_PAGE_MAX));
    }

    @Test
    void getVitals_staffWithNoHospitalScope_refusesBeforeTheRangeQuery() {
        UUID patientId = UUID.randomUUID();
        when(patientChartAccess.require(patientId, null)).thenReturn(minimalPatient(patientId));

        assertThatThrownBy(() -> service.getVitals(patientId, null, null, null, 0, 20))
            .isInstanceOf(ResourceNotFoundException.class);

        verify(vitalSignRepository, never()).findWithinRange(any(), any(), any(), any(), any());
    }

    @Test
    void getVitals_scopedRead_isGatedAndStaysAtTheCallersHospital() {
        UUID patientId = UUID.randomUUID();
        UUID hospitalId = UUID.randomUUID();
        when(patientChartAccess.require(patientId, hospitalId)).thenReturn(minimalPatient(patientId));
        when(vitalSignRepository.findWithinRange(patientId, hospitalId, null, null, PageRequest.of(0, 20)))
            .thenReturn(List.of());

        assertThat(service.getVitals(patientId, hospitalId, null, null, 0, 20)).isEmpty();
    }

    @Test
    void getLatestSnapshotReturnsEmptyWhenNoRecords() {
        UUID patientId = UUID.randomUUID();
        when(vitalSignRepository.findFirstByPatient_IdOrderByRecordedAtDesc(patientId))
            .thenReturn(Optional.empty());

        Optional<PatientResponseDTO.VitalSnapshot> snapshot = service.getLatestSnapshot(patientId, null);

        assertThat(snapshot).isEmpty();
    }

    @Test
    void getLatestSnapshotResolvesHospitalSpecificRecord() {
        UUID patientId = UUID.randomUUID();
        UUID hospitalId = UUID.randomUUID();

        Patient patient = minimalPatient(patientId);
        Hospital hospital = minimalHospital(hospitalId);
        PatientVitalSign vitalSign = PatientVitalSign.builder()
            .patient(patient)
            .hospital(hospital)
            .heartRateBpm(75)
            .systolicBpMmHg(120)
            .diastolicBpMmHg(80)
            .recordedAt(LocalDateTime.now())
            .build();

        when(vitalSignRepository.findFirstByPatient_IdAndHospital_IdOrderByRecordedAtDesc(patientId, hospitalId))
            .thenReturn(Optional.of(vitalSign));

        Optional<PatientResponseDTO.VitalSnapshot> snapshot = service.getLatestSnapshot(patientId, hospitalId);

        assertThat(snapshot).isPresent();
        assertThat(snapshot.get().getHeartRate()).isEqualTo(75);
    }

    private void dischargedWithAStaleVisit() {
        LocalDateTime discharged = LocalDateTime.now().minusDays(1);
        com.example.hms.model.Admission stay = new com.example.hms.model.Admission();
        stay.setStatus(com.example.hms.enums.AdmissionStatus.DISCHARGED);
        stay.setActualDischargeDateTime(discharged);
        org.mockito.Mockito.lenient().when(admissionRepository.findByPatient_IdAndHospital_IdAndStatusIn(any(), any(), any()))
            .thenReturn(List.of(stay));
        com.example.hms.model.Encounter stale = new com.example.hms.model.Encounter();
        stale.setEncounterDate(discharged.minusDays(5));
        org.mockito.Mockito.lenient().when(encounterRepository.findByPatient_IdAndHospital_IdAndStatusNotIn(any(), any(), any()))
            .thenReturn(List.of(stale));
    }

    @Test
    void d525_theChartVitalsEndpointRefusesADischargedPatientWhoseOnlyOpenVisitPredatesTheDischarge() {
        UUID patientId = UUID.randomUUID();
        UUID hospitalId = UUID.randomUUID();
        UUID nurseUserId = UUID.randomUUID();
        Patient patient = minimalPatient(patientId);
        Hospital hospital = minimalHospital(hospitalId);
        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(registrationRepository.findByPatientIdAndHospitalIdAndActiveTrue(patientId, hospitalId))
            .thenReturn(Optional.of(minimalRegistration(patient, hospital)));
        dischargedWithAStaleVisit();
        PatientVitalSignRequestDTO request = PatientVitalSignRequestDTO.builder()
            .hospitalId(hospitalId).recordedAt(LocalDateTime.now()).heartRateBpm(80).build();

        assertThatThrownBy(() -> service.recordVital(patientId, request, nurseUserId))
            .isInstanceOf(BusinessException.class)
            .matches(e -> "nurse.vitals.patientDischarged".equals(((BusinessException) e).getMessageKey()));
        verify(vitalSignRepository, never()).save(any());
    }

    @Test
    void d525_aDischargedPatientMayStillReportAHomeReading() {
        UUID patientId = UUID.randomUUID();
        UUID hospitalId = UUID.randomUUID();
        UUID patientUserId = UUID.randomUUID();
        Patient patient = minimalPatient(patientId);
        User user = new User();
        user.setId(patientUserId);
        patient.setUser(user);
        Hospital hospital = minimalHospital(hospitalId);
        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(registrationRepository.findByPatientIdAndHospitalIdAndActiveTrue(patientId, hospitalId))
            .thenReturn(Optional.of(minimalRegistration(patient, hospital)));
        dischargedWithAStaleVisit();
        when(vitalSignRepository.save(any(PatientVitalSign.class))).thenAnswer(inv -> {
            PatientVitalSign e = inv.getArgument(0);
            e.setId(UUID.randomUUID());
            return e;
        });
        PatientVitalSignRequestDTO request = PatientVitalSignRequestDTO.builder()
            .hospitalId(hospitalId).source("PATIENT_REPORTED").recordedAt(LocalDateTime.now()).heartRateBpm(80).build();

        service.recordVital(patientId, request, patientUserId);

        verify(vitalSignRepository).save(any(PatientVitalSign.class));
    }

    private Patient minimalPatient(UUID id) {
        Patient patient = new Patient();
        patient.setId(id);
        patient.setHospitalId(null);
        return patient;
    }

    private Hospital minimalHospital(UUID id) {
        Hospital hospital = Hospital.builder()
            .name("Test Hospital")
            .code("H-" + id.toString().substring(0, 4))
            .build();
        hospital.setId(id);
        return hospital;
    }

    private PatientHospitalRegistration minimalRegistration(Patient patient, Hospital hospital) {
        PatientHospitalRegistration registration = PatientHospitalRegistration.builder()
            .patient(patient)
            .hospital(hospital)
            .mrn("MRN" + patient.getId().toString().substring(0, 4))
            .build();
        registration.setId(UUID.randomUUID());
        return registration;
    }

    private UserRoleHospitalAssignment minimalAssignment(Hospital hospital, boolean active) {
        UserRoleHospitalAssignment assignment = UserRoleHospitalAssignment.builder()
            .active(active)
            .build();
        assignment.setId(UUID.randomUUID());
        assignment.setHospital(hospital);
        return assignment;
    }

    private Staff minimalStaff(UUID userId, Hospital hospital, UserRoleHospitalAssignment assignment) {
        User user = new User();
        user.setId(userId);
        user.setUsername("user-" + userId);
        user.setPasswordHash("hash");
        user.setEmail("user" + userId + "@example.com");
        user.setPhoneNumber("000-000" + userId.toString().substring(0, 2));

        Staff staff = new Staff();
        staff.setId(UUID.randomUUID());
        staff.setUser(user);
        staff.setHospital(hospital);
        staff.setAssignment(assignment);
        staff.setLicenseNumber("LIC" + userId.toString().substring(0, 4));
        staff.setActive(true);
        return staff;
    }

    @Test
    void policy20261120_theChartCarriesTheMaternalScore_inPlaceOfNews2NonValide() {
        UUID patientId = UUID.randomUUID();
        UUID hospitalId = UUID.randomUUID();
        Patient patient = minimalPatient(patientId);
        patient.setDateOfBirth(java.time.LocalDate.now().minusYears(28));
        LocalDateTime birth = LocalDateTime.now().minusHours(60);
        // Pulse 104: 0 on the antenatal table, 1 on the table that applies from 48 h after the birth.
        PatientVitalSign afterTheSwitch = PatientVitalSign.builder().patient(patient).hospital(minimalHospital(hospitalId))
            .respiratoryRateBpm(16).spo2Percent(98).temperatureCelsius(37.0).systolicBpMmHg(120).diastolicBpMmHg(76)
            .heartRateBpm(104).maternalConcerns("INCREASED_PAIN")
            .recordedAt(LocalDateTime.now().minusMinutes(10)).source("POSTPARTUM").build();
        afterTheSwitch.setId(UUID.randomUUID());
        PatientVitalSign beforeTheSwitch = PatientVitalSign.builder().patient(patient).hospital(minimalHospital(hospitalId))
            .respiratoryRateBpm(16).spo2Percent(98).temperatureCelsius(37.0).systolicBpMmHg(120).diastolicBpMmHg(76)
            .heartRateBpm(104)
            .recordedAt(birth.plusHours(20)).source("POSTPARTUM").build();
        beforeTheSwitch.setId(UUID.randomUUID());
        when(patientChartAccess.require(patientId, hospitalId)).thenReturn(patient);
        when(recordAccessPolicy.readableHospitalIds(any(), org.mockito.ArgumentMatchers.eq(patientId),
            org.mockito.ArgumentMatchers.eq(hospitalId))).thenReturn(java.util.Set.of(hospitalId));
        when(vitalSignRepository.findByPatient_IdAndHospital_IdInOrderByRecordedAtDesc(patientId,
            java.util.Set.of(hospitalId), PageRequest.of(0, 2))).thenReturn(List.of(afterTheSwitch, beforeTheSwitch));
        com.example.hms.service.vitals.News2Applicability applicability =
            mock(com.example.hms.service.vitals.News2Applicability.class);
        // Review of #1241: her birth is on record at ANOTHER hospital; the score rests on that record.
        UUID elsewhere = UUID.randomUUID();
        com.example.hms.service.vitals.News2Applicability.Applicability known =
            new com.example.hms.service.vitals.News2Applicability.Applicability(
                com.example.hms.service.vitals.News2Applicability.Status.OBSTETRIC, birth, elsewhere);
        when(applicability.applicabilityOf(any(), any(), any())).thenReturn(known);
        service.setNews2Applicability(applicability);
        service.setMaternalEarlyWarning(new com.example.hms.service.vitals.MaternalEarlyWarningService(
            new com.example.hms.service.vitals.MaternalEarlyWarningRules(), applicability, null, null, null, null,
            null, java.time.Clock.systemUTC()));

        List<PatientVitalSignResponseDTO> responses = service.getRecentVitals(patientId, hospitalId, 2);

        // Two rows on two days, one read: the foreign record behind the score is accounted once, at the
        // hospital the chart is read at.
        verify(applicability, times(1)).accountForeignRecord(patientId, hospitalId, known);

        PatientVitalSignResponseDTO late = responses.get(0);
        assertThat(late.getNewsScore()).as("never a NEWS2 number for her").isNull();
        assertThat(late.getNewsNotValidated()).isEqualTo("OBSTETRIC");
        assertThat(late.getMewsScore()).isEqualTo(1);
        assertThat(late.getMewsPostBirthPulse()).isTrue();
        // A score of 1 is low; the ticked concern raises the level to low-medium (never the points).
        assertThat(late.getMewsTier()).isEqualTo("LOW_MEDIUM");
        assertThat(late.getMewsConcerns()).containsExactly("INCREASED_PAIN");
        assertThat(late.getMaternalConcerns()).containsExactly("INCREASED_PAIN");
        assertThat(late.getMewsReviewWithinMinutes()).isEqualTo(30);
        assertThat(late.getMewsComplete()).isTrue();

        PatientVitalSignResponseDTO early = responses.get(1);
        assertThat(early.getMewsScore()).isZero();
        assertThat(early.getMewsPostBirthPulse()).isFalse();
        assertThat(early.getMewsTier()).isEqualTo("LOW");
        assertThat(early.getNewsScore()).isNull();
    }

    @Test
    void review1241_herOwnPortalReadAccountsNothing_andNoScoreNoAccount() {
        UUID patientId = UUID.randomUUID();
        UUID hospitalId = UUID.randomUUID();
        Patient patient = minimalPatient(patientId);
        patient.setDateOfBirth(java.time.LocalDate.now().minusYears(28));
        PatientVitalSign scored = PatientVitalSign.builder().patient(patient).hospital(minimalHospital(hospitalId))
            .heartRateBpm(125).systolicBpMmHg(118).diastolicBpMmHg(74).recordedAt(LocalDateTime.now()).build();
        scored.setId(UUID.randomUUID());
        PatientVitalSign weightOnly = PatientVitalSign.builder().patient(patient).hospital(minimalHospital(hospitalId))
            .weightKg(61.0).recordedAt(LocalDateTime.now()).build();
        weightOnly.setId(UUID.randomUUID());
        com.example.hms.service.vitals.News2Applicability applicability =
            mock(com.example.hms.service.vitals.News2Applicability.class);
        when(applicability.applicabilityOf(any(), any(), any())).thenReturn(
            new com.example.hms.service.vitals.News2Applicability.Applicability(
                com.example.hms.service.vitals.News2Applicability.Status.OBSTETRIC, null, UUID.randomUUID()));
        service.setNews2Applicability(applicability);
        service.setMaternalEarlyWarning(new com.example.hms.service.vitals.MaternalEarlyWarningService(
            new com.example.hms.service.vitals.MaternalEarlyWarningRules(), applicability, null, null, null, null,
            null, java.time.Clock.systemUTC()));

        // The patient reads her own record on her portal: she is shown her score, and nothing is disclosed to anyone.
        when(patientChartAccess.requireOwnRecord(patientId)).thenReturn(patient);
        when(vitalSignRepository.findByPatient_IdOrderByRecordedAtDesc(patientId, PageRequest.of(0, 1)))
            .thenReturn(List.of(scored));
        assertThat(service.getRecentVitalsForPatientPortal(patientId, 1).get(0).getMewsScore()).isEqualTo(2);

        // A staff read of a set with nothing to score shows no score: there is no score to account for.
        when(patientChartAccess.require(patientId, hospitalId)).thenReturn(patient);
        when(recordAccessPolicy.readableHospitalIds(any(), org.mockito.ArgumentMatchers.eq(patientId),
            org.mockito.ArgumentMatchers.eq(hospitalId))).thenReturn(java.util.Set.of(hospitalId));
        when(vitalSignRepository.findByPatient_IdAndHospital_IdInOrderByRecordedAtDesc(patientId,
            java.util.Set.of(hospitalId), PageRequest.of(0, 1))).thenReturn(List.of(weightOnly));
        assertThat(service.getRecentVitals(patientId, hospitalId, 1).get(0).getMewsTier()).isNull();

        verify(applicability, never()).accountForeignRecord(any(), any(), any());
    }
}

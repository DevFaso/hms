package com.example.hms.service;

import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.DischargeSummaryMapper;
import com.example.hms.model.Encounter;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.Staff;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.model.discharge.DischargeSummary;
import com.example.hms.payload.dto.discharge.DischargeSummaryRequestDTO;
import com.example.hms.payload.dto.discharge.DischargeSummaryResponseDTO;
import com.example.hms.repository.DischargeApprovalRepository;
import com.example.hms.repository.DischargeSummaryRepository;
import com.example.hms.repository.EncounterRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.PrescriptionRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import java.util.Map;
import java.util.Set;

@ExtendWith(MockitoExtension.class)
class DischargeSummaryServiceImplTest {

    @Mock private DischargeSummaryRepository dischargeSummaryRepository;
    @Mock private DischargeSummaryMapper dischargeSummaryMapper;
    @Mock private PatientRepository patientRepository;
    @Mock private EncounterRepository encounterRepository;
    @Mock private HospitalRepository hospitalRepository;
    @Mock private StaffRepository staffRepository;
    @Mock private UserRoleHospitalAssignmentRepository assignmentRepository;
    @Mock private DischargeApprovalRepository dischargeApprovalRepository;
    @Mock private PrescriptionRepository prescriptionRepository;
    @Mock private com.example.hms.utility.RoleValidator roleValidator;
    @Mock private com.example.hms.service.recordaccess.RecordAccessPolicy recordAccessPolicy;
    @Mock private com.example.hms.repository.EncounterNoteRepository encounterNoteRepository;
    @Mock private com.example.hms.service.recordaccess.CrossHospitalReachRecorder reachRecorder;
    @Mock private com.example.hms.repository.AdmissionRepository admissionRepository;
    /** Real registry so the portal-fetch tests can assert counter values. */
    @Spy private MeterRegistry meterRegistry = new SimpleMeterRegistry();

    @Mock private org.springframework.context.MessageSource messageSource;
    @Mock private com.example.hms.service.i18n.PatientLocaleResolver patientLocaleResolver;

    @InjectMocks private DischargeSummaryServiceImpl service;

    private UUID summaryId, patientId, encounterId, hospitalId, staffId, assignmentId;
    private Patient patient;
    private Encounter encounter;
    private Hospital hospital;
    private Staff staff;
    private UserRoleHospitalAssignment assignment;
    private DischargeSummary summary;
    private DischargeSummaryResponseDTO responseDTO;

    @BeforeEach
    void setUp() {
        summaryId = UUID.randomUUID();
        patientId = UUID.randomUUID();
        encounterId = UUID.randomUUID();
        hospitalId = UUID.randomUUID();
        staffId = UUID.randomUUID();
        assignmentId = UUID.randomUUID();

        patient = new Patient(); patient.setId(patientId);
        encounter = new Encounter(); encounter.setId(encounterId);
        hospital = new Hospital(); hospital.setId(hospitalId);
        // QA r5 tenancy: the summary's encounter is this patient's, at this hospital.
        encounter.setPatient(patient);
        encounter.setHospital(hospital);
        staff = new Staff(); staff.setId(staffId);
        // QA D503: the discharging provider is the signed-in doctor.
        com.example.hms.model.User providerUser = new com.example.hms.model.User();
        providerUser.setId(UUID.randomUUID());
        staff.setUser(providerUser);
        staff.setHospital(hospital);
        actAs(providerUser);
        assignment = new UserRoleHospitalAssignment(); assignment.setId(assignmentId);

        summary = DischargeSummary.builder()
            .patient(patient).encounter(encounter).hospital(hospital)
            .dischargingProvider(staff).assignment(assignment)
            .isFinalized(false)
            .dischargeDate(LocalDate.now())
            .build();
        summary.setId(summaryId);

        responseDTO = DischargeSummaryResponseDTO.builder().id(summaryId).build();
    }

    private DischargeSummaryRequestDTO buildRequest() {
        DischargeSummaryRequestDTO req = new DischargeSummaryRequestDTO();
        req.setPatientId(patientId);
        req.setEncounterId(encounterId);
        req.setHospitalId(hospitalId);
        req.setDischargingProviderId(staffId);
        req.setAssignmentId(assignmentId);
        req.setDischargeDate(LocalDate.now());
        req.setDischargeDiagnosis("Diagnosis");
        req.setHospitalCourse("Course");
        return req;
    }

    @Test void createDischargeSummary_success() {
        DischargeSummaryRequestDTO req = buildRequest();
        when(dischargeSummaryRepository.existsByEncounter_Id(encounterId)).thenReturn(false);
        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(assignmentRepository.findById(assignmentId)).thenReturn(Optional.of(assignment));
        when(dischargeSummaryRepository.save(any())).thenAnswer(inv -> { DischargeSummary s = inv.getArgument(0); s.setId(summaryId); return s; });
        when(dischargeSummaryMapper.toResponseDTO(any())).thenReturn(responseDTO);

        DischargeSummaryResponseDTO result = service.createDischargeSummary(req, Locale.ENGLISH);
        assertThat(result.getId()).isEqualTo(summaryId);
    }

    private void createPathStubs() {
        when(dischargeSummaryRepository.existsByEncounter_Id(encounterId)).thenReturn(false);
        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        org.mockito.Mockito.lenient().when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        org.mockito.Mockito.lenient().when(assignmentRepository.findById(assignmentId)).thenReturn(Optional.of(assignment));
    }

    /** QA D1070: a visit still waiting for its physician has no summary to write yet. */
    @Test void d1070_aVisitNobodyHasSeenGetsNoSummary() {
        for (com.example.hms.enums.EncounterStatus unseen : List.of(com.example.hms.enums.EncounterStatus.ARRIVED,
                com.example.hms.enums.EncounterStatus.TRIAGE, com.example.hms.enums.EncounterStatus.WAITING_FOR_PHYSICIAN,
                com.example.hms.enums.EncounterStatus.LEFT_WITHOUT_BEING_SEEN)) {
            encounter.setStatus(unseen);
            createPathStubs();
            DischargeSummaryRequestDTO req = buildRequest();
            assertThatThrownBy(() -> service.createDischargeSummary(req, Locale.ENGLISH))
                .as(unseen.name())
                .isInstanceOf(BusinessException.class)
                .hasMessage("dischargeSummary.encounter.notSeen");
        }
        verify(dischargeSummaryRepository, never()).save(any());
    }

    /** QA D1070: another physician does not sign the after-visit summary of a visit assigned to a colleague. */
    @Test void d1070_anotherPhysicianCannotSignTheVisitsSummary() {
        encounter.setStatus(com.example.hms.enums.EncounterStatus.IN_PROGRESS);
        encounter.setEncounterType(com.example.hms.enums.EncounterType.OUTPATIENT);
        Staff assigned = new Staff();
        assigned.setId(UUID.randomUUID());
        com.example.hms.model.User assignedUser = new com.example.hms.model.User();
        assignedUser.setId(UUID.randomUUID());
        assigned.setUser(assignedUser);
        encounter.setStaff(assigned);
        when(roleValidator.isDoctor(assignedUser.getId(), hospitalId)).thenReturn(true);
        createPathStubs();

        DischargeSummaryRequestDTO req = buildRequest();
        assertThatThrownBy(() -> service.createDischargeSummary(req, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class)
            .hasMessage("dischargeSummary.encounter.notTreatingClinician");
        verify(dischargeSummaryRepository, never()).save(any());
    }

    /** Review round 1: a physician with two staff records at the hospital is still the visit's physician. */
    @Test void d1070_theSamePhysicianUnderAnotherStaffRecordSignsHerVisit() {
        encounter.setStatus(com.example.hms.enums.EncounterStatus.IN_PROGRESS);
        Staff sameDoctorOtherDept = new Staff();
        sameDoctorOtherDept.setId(UUID.randomUUID());
        sameDoctorOtherDept.setUser(staff.getUser());
        encounter.setStaff(sameDoctorOtherDept);
        createPathStubs();
        when(dischargeSummaryRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(dischargeSummaryMapper.toResponseDTO(any())).thenReturn(responseDTO);

        assertThat(service.createDischargeSummary(buildRequest(), Locale.ENGLISH)).isSameAs(responseDTO);
    }

    /** Review round 1: the emergency department hands over at shift change; the receiving doctor discharges. */
    @Test void d1070_anEmergencyVisitIsDischargedByTheReceivingDoctor() {
        encounter.setStatus(com.example.hms.enums.EncounterStatus.IN_PROGRESS);
        encounter.setEncounterType(com.example.hms.enums.EncounterType.EMERGENCY);
        Staff offShift = new Staff();
        offShift.setId(UUID.randomUUID());
        com.example.hms.model.User offShiftUser = new com.example.hms.model.User();
        offShiftUser.setId(UUID.randomUUID());
        offShift.setUser(offShiftUser);
        encounter.setStaff(offShift);
        createPathStubs();
        when(dischargeSummaryRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(dischargeSummaryMapper.toResponseDTO(any())).thenReturn(responseDTO);

        assertThat(service.createDischargeSummary(buildRequest(), Locale.ENGLISH)).isSameAs(responseDTO);
    }

    /** QA D930 stays true: a walk-in opened by a nurse is summed up by the doctor who saw the patient. */
    @Test void d1070_aVisitOpenedByANurseIsSummedUpByTheDoctor() {
        encounter.setStatus(com.example.hms.enums.EncounterStatus.IN_PROGRESS);
        Staff nurse = new Staff();
        nurse.setId(UUID.randomUUID());
        com.example.hms.model.User nurseUser = new com.example.hms.model.User();
        nurseUser.setId(UUID.randomUUID());
        nurse.setUser(nurseUser);
        encounter.setStaff(nurse);
        createPathStubs();
        when(dischargeSummaryRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(dischargeSummaryMapper.toResponseDTO(any())).thenReturn(responseDTO);

        assertThat(service.createDischargeSummary(buildRequest(), Locale.ENGLISH)).isSameAs(responseDTO);
    }

    /** QA D1070: an inpatient stay is discharged by the ward's physicians, not only the one it names. */
    @Test void d1070_aStayIsDischargedByTheWardsPhysicians() {
        encounter.setStatus(com.example.hms.enums.EncounterStatus.IN_PROGRESS);
        encounter.setEncounterType(com.example.hms.enums.EncounterType.INPATIENT);
        Staff admitting = new Staff();
        admitting.setId(UUID.randomUUID());
        encounter.setStaff(admitting);
        createPathStubs();
        when(dischargeSummaryRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(dischargeSummaryMapper.toResponseDTO(any())).thenReturn(responseDTO);

        assertThat(service.createDischargeSummary(buildRequest(), Locale.ENGLISH)).isSameAs(responseDTO);
    }

    /** QA D1070: the portal publishes a summary once its visit is completed, never a draft of an open visit. */
    @Test void d1070_thePortalShowsOnlyACompletedVisitsSummary() {
        Encounter open = new Encounter();
        open.setStatus(com.example.hms.enums.EncounterStatus.WAITING_FOR_PHYSICIAN);
        Encounter done = new Encounter();
        done.setStatus(com.example.hms.enums.EncounterStatus.COMPLETED);
        DischargeSummary draft = DischargeSummary.builder().encounter(open).isFinalized(false).build();
        DischargeSummary finalisedEarly = DischargeSummary.builder().encounter(open).isFinalized(true).build();
        DischargeSummary published = DischargeSummary.builder().encounter(done).isFinalized(false).build();
        DischargeSummary noVisitFinal = DischargeSummary.builder().isFinalized(true).build();
        DischargeSummary noVisitDraft = DischargeSummary.builder().isFinalized(false).build();

        assertThat(DischargeSummaryServiceImpl.publishedToPatient(draft)).isFalse();
        assertThat(DischargeSummaryServiceImpl.publishedToPatient(finalisedEarly)).isFalse();
        assertThat(DischargeSummaryServiceImpl.publishedToPatient(published)).isTrue();
        assertThat(DischargeSummaryServiceImpl.publishedToPatient(noVisitFinal)).isTrue();
        assertThat(DischargeSummaryServiceImpl.publishedToPatient(noVisitDraft)).isFalse();
    }

    @Test void createDischargeSummary_alreadyExists_throws() {
        DischargeSummaryRequestDTO req = buildRequest();
        when(dischargeSummaryRepository.existsByEncounter_Id(encounterId)).thenReturn(true);
        assertThatThrownBy(() -> service.createDischargeSummary(req, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class);
    }

    @Test void createDischargeSummary_patientNotFound() {
        DischargeSummaryRequestDTO req = buildRequest();
        when(dischargeSummaryRepository.existsByEncounter_Id(encounterId)).thenReturn(false);
        when(patientRepository.findById(patientId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.createDischargeSummary(req, Locale.ENGLISH))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test void updateDischargeSummary_success() {
        DischargeSummaryRequestDTO req = buildRequest();
        when(dischargeSummaryRepository.findById(summaryId)).thenReturn(Optional.of(summary));
        when(dischargeSummaryRepository.save(any())).thenReturn(summary);
        when(dischargeSummaryMapper.toResponseDTO(any())).thenReturn(responseDTO);
        DischargeSummaryResponseDTO result = service.updateDischargeSummary(summaryId, req, Locale.ENGLISH);
        assertThat(result.getId()).isEqualTo(summaryId);
    }

    /** The summarised encounter becomes the stay of an admission that began {@code admittedAt}. */
    private void stayAdmittedAt(java.time.LocalDateTime admittedAt) {
        UUID admissionId = UUID.randomUUID();
        com.example.hms.model.Admission stay = new com.example.hms.model.Admission();
        stay.setId(admissionId);
        stay.setAdmissionDateTime(admittedAt);
        encounter.setAdmissionId(admissionId);
        encounter.setEncounterDate(admittedAt);
        when(admissionRepository.findById(admissionId)).thenReturn(Optional.of(stay));
    }

    /** QA R117 RT-K: « Résumé mis à jour » for a discharge day before the stay's admission. */
    @Test void rtk_anEditToADayBeforeTheAdmissionIsRefusedOnTheDateField() {
        stayAdmittedAt(java.time.LocalDateTime.now().minusDays(3));
        DischargeSummaryRequestDTO req = buildRequest();
        req.setDischargeDate(LocalDate.now().minusDays(4));
        when(dischargeSummaryRepository.findById(summaryId)).thenReturn(Optional.of(summary));

        assertThatThrownBy(() -> service.updateDischargeSummary(summaryId, req, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .satisfies(e -> assertThat(((com.example.hms.exception.FieldBusinessException) e).getField())
                .isEqualTo("dischargeDate"));
        assertThat(summary.getDischargeDate()).as("the stored day is untouched").isEqualTo(LocalDate.now());
        verify(dischargeSummaryRepository, never()).save(any());
    }

    @Test void rtk_theAdmissionDayItselfAndLaterDaysAreAccepted() {
        stayAdmittedAt(java.time.LocalDateTime.now().minusDays(3));
        when(dischargeSummaryRepository.findById(summaryId)).thenReturn(Optional.of(summary));
        when(dischargeSummaryRepository.save(any())).thenReturn(summary);
        when(dischargeSummaryMapper.toResponseDTO(any())).thenReturn(responseDTO);
        for (int daysAgo : new int[] {3, 1, 0}) {
            DischargeSummaryRequestDTO req = buildRequest();
            req.setDischargeDate(LocalDate.now().minusDays(daysAgo));
            assertThat(service.updateDischargeSummary(summaryId, req, Locale.ENGLISH).getId()).isEqualTo(summaryId);
        }
    }

    @Test void rtk_aStaysDischargeTimeBeforeItsAdmissionTimeIsRefusedOnTheSameDay() {
        java.time.LocalDateTime admittedAt = LocalDate.now().atTime(10, 0);
        stayAdmittedAt(admittedAt);
        DischargeSummaryRequestDTO req = buildRequest();
        req.setDischargeDate(LocalDate.now());
        req.setDischargeTime(admittedAt.minusHours(2));
        when(dischargeSummaryRepository.findById(summaryId)).thenReturn(Optional.of(summary));

        assertThatThrownBy(() -> service.updateDischargeSummary(summaryId, req, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .satisfies(e -> assertThat(((com.example.hms.exception.FieldBusinessException) e).getField())
                .isEqualTo("dischargeTime"));
        verify(dischargeSummaryRepository, never()).save(any());
    }

    /** Review of #1814: the portal has no time field and sends the stored time back; that never blocks an edit. */
    @Test void rtk_anUnchangedStoredTimeBeforeTheAdmissionDoesNotBlockAnEdit() {
        java.time.LocalDateTime admittedAt = LocalDate.now().atTime(10, 0);
        stayAdmittedAt(admittedAt);
        // As stored: with the fractions of a second the portal does not send back.
        summary.setDischargeTime(admittedAt.minusHours(2).plusNanos(123_456_000));
        DischargeSummaryRequestDTO req = buildRequest();
        req.setDischargeDate(LocalDate.now());
        req.setDischargeTime(admittedAt.minusHours(2));
        when(dischargeSummaryRepository.findById(summaryId)).thenReturn(Optional.of(summary));
        when(dischargeSummaryRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        org.assertj.core.api.Assertions.assertThatCode(() -> service.updateDischargeSummary(summaryId, req, Locale.ENGLISH))
            .doesNotThrowAnyException();
        assertThat(summary.getDischargeDate()).isEqualTo(LocalDate.now());
    }

    /**
     * Review of #1814: the last signable day is the later of the hospital's day and the server's. On a server at
     * UTC: 23:30 is already tomorrow at UTC+1; and at UTC-5 the automatic summary of a discharge at 20:00 local
     * is dated with the server's day (01:00 the next day), which must not read as the future.
     */
    @Test void rtk_theLastSignableDayIsTheLaterOfTheHospitalsAndTheServers() {
        java.util.TimeZone original = java.util.TimeZone.getDefault();
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"));
        try {
            java.time.LocalDateTime lateEvening = java.time.LocalDateTime.of(2026, 12, 24, 23, 30);
            assertThat(DischargeSummaryServiceImpl.latestSignableDay(lateEvening, java.time.ZoneOffset.ofHours(1)))
                .as("UTC+1: already the 25th at the hospital").isEqualTo(LocalDate.of(2026, 12, 25));
            assertThat(DischargeSummaryServiceImpl.latestSignableDay(lateEvening, java.time.ZoneOffset.UTC))
                .isEqualTo(LocalDate.of(2026, 12, 24));

            java.time.LocalDateTime afterMidnight = java.time.LocalDateTime.of(2026, 12, 25, 1, 0);
            assertThat(DischargeSummaryServiceImpl.latestSignableDay(afterMidnight, java.time.ZoneOffset.ofHours(-5)))
                .as("UTC-5: 20:00 on the 24th at the hospital, and the automatic summary is dated the 25th")
                .isEqualTo(LocalDate.of(2026, 12, 25));
        } finally {
            java.util.TimeZone.setDefault(original);
        }
    }

    /** Review of #1814: the signature reads the stored time of a stay too; saving the summary again drops a time before the admission. */
    @Test void rtk_aStoredTimeBeforeTheAdmissionIsNotSignedAndAnEditDropsIt() {
        java.time.LocalDateTime admittedAt = LocalDate.now().atTime(10, 0);
        stayAdmittedAt(admittedAt);
        summary.setDischargeDate(LocalDate.now());
        summary.setDischargeTime(admittedAt.minusHours(2).plusNanos(123_456_000));
        when(dischargeSummaryRepository.findById(summaryId)).thenReturn(Optional.of(summary));

        assertThatThrownBy(() -> service.finalizeDischargeSummary(summaryId, "Dr. Sig", staffId, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class).extracting("messageKey").isEqualTo("stay.end.beforeStart");
        assertThat(summary.getIsFinalized()).isFalse();

        // The way out: the portal sends the stored time back with the day, and the edit drops it.
        DischargeSummaryRequestDTO req = buildRequest();
        req.setDischargeDate(LocalDate.now());
        req.setDischargeTime(admittedAt.minusHours(2));
        when(dischargeSummaryRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        service.updateDischargeSummary(summaryId, req, Locale.ENGLISH);
        assertThat(summary.getDischargeTime()).isNull();

        // A time at or after the admission is kept as sent.
        req.setDischargeTime(admittedAt.plusHours(3));
        service.updateDischargeSummary(summaryId, req, Locale.ENGLISH);
        assertThat(summary.getDischargeTime()).isEqualTo(admittedAt.plusHours(3));
    }

    @Test void rtk_aNewSummaryDatedBeforeTheAdmissionIsRefused() {
        stayAdmittedAt(java.time.LocalDateTime.now().minusDays(2));
        createPathStubs();
        DischargeSummaryRequestDTO req = buildRequest();
        req.setDischargeDate(LocalDate.now().minusDays(5));

        assertThatThrownBy(() -> service.createDischargeSummary(req, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .satisfies(e -> assertThat(((com.example.hms.exception.FieldBusinessException) e).getField())
                .isEqualTo("dischargeDate"));
        verify(dischargeSummaryRepository, never()).save(any());
    }

    @Test void rtk_aVisitsSummaryIsNotDatedBeforeTheVisit() {
        encounter.setEncounterDate(java.time.LocalDateTime.now().minusDays(1));
        DischargeSummaryRequestDTO req = buildRequest();
        req.setDischargeDate(LocalDate.now().minusDays(2));
        when(dischargeSummaryRepository.findById(summaryId)).thenReturn(Optional.of(summary));

        assertThatThrownBy(() -> service.updateDischargeSummary(summaryId, req, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class);
        verify(dischargeSummaryRepository, never()).save(any());
    }

    @Test void rtk_aDraftDatedBeforeTheAdmissionOrInTheFutureIsNotSigned() {
        stayAdmittedAt(java.time.LocalDateTime.now().minusDays(3));
        when(dischargeSummaryRepository.findById(summaryId)).thenReturn(Optional.of(summary));

        summary.setDischargeDate(LocalDate.now().minusDays(10));
        assertThatThrownBy(() -> service.finalizeDischargeSummary(summaryId, "Dr. Sig", staffId, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class).extracting("messageKey").isEqualTo("stay.end.beforeStart");
        summary.setDischargeDate(LocalDate.now().plusDays(2));
        assertThatThrownBy(() -> service.finalizeDischargeSummary(summaryId, "Dr. Sig", staffId, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class).extracting("messageKey").isEqualTo("dischargeSummary.dischargeDate.future");

        assertThat(summary.getIsFinalized()).isFalse();
        verify(dischargeSummaryRepository, never()).save(any());
    }

    @Test void updateDischargeSummary_notFound() {
        DischargeSummaryRequestDTO req = buildRequest();
        when(dischargeSummaryRepository.findById(summaryId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.updateDischargeSummary(summaryId, req, Locale.ENGLISH))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test void updateDischargeSummary_finalized_throws() {
        summary.setIsFinalized(true);
        DischargeSummaryRequestDTO req = buildRequest();
        when(dischargeSummaryRepository.findById(summaryId)).thenReturn(Optional.of(summary));
        assertThatThrownBy(() -> service.updateDischargeSummary(summaryId, req, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class);
    }

    @Test void finalizeDischargeSummary_success() {
        when(dischargeSummaryRepository.findById(summaryId)).thenReturn(Optional.of(summary));
        when(dischargeSummaryRepository.save(any())).thenReturn(summary);
        when(dischargeSummaryMapper.toResponseDTO(any())).thenReturn(responseDTO);
        DischargeSummaryResponseDTO result = service.finalizeDischargeSummary(summaryId, "Dr. Sig", staffId, Locale.ENGLISH);
        assertThat(result.getId()).isEqualTo(summaryId);
    }

    /** Review of #1807: any staff record of the author names the author; a colleague's does not. */
    @Test void theAuthorFinalizesNamingAnotherOfTheirRecords() {
        UUID moved = UUID.randomUUID();
        UUID colleague = UUID.randomUUID();
        org.mockito.Mockito.lenient().when(staffRepository.existsByIdAndUser_Id(moved, staff.getUser().getId())).thenReturn(true);
        when(dischargeSummaryRepository.findById(summaryId)).thenReturn(Optional.of(summary));
        when(dischargeSummaryRepository.save(any())).thenReturn(summary);
        when(dischargeSummaryMapper.toResponseDTO(any())).thenReturn(responseDTO);
        assertThatThrownBy(() -> service.finalizeDischargeSummary(summaryId, "Dr. Sig", colleague, Locale.ENGLISH))
            .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);

        service.finalizeDischargeSummary(summaryId, "Dr. Sig", moved, Locale.ENGLISH);
        assertThat(summary.getIsFinalized()).isTrue();
    }

    @Test void finalizeDischargeSummary_wrongProvider_throws() {
        when(dischargeSummaryRepository.findById(summaryId)).thenReturn(Optional.of(summary));
        UUID randomId = UUID.randomUUID();
        assertThatThrownBy(() -> service.finalizeDischargeSummary(summaryId, "Dr. Sig", randomId, Locale.ENGLISH))
            .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
    }

    @Test void qaD503_anotherDoctorCannotFinalizeInTheProvidersName() {
        // DOCTOR2 sends POST /finalize?providerId=<DOCTOR_A staffId>.
        com.example.hms.model.User doctorTwo = new com.example.hms.model.User();
        doctorTwo.setId(UUID.randomUUID());
        actAs(doctorTwo);
        when(dischargeSummaryRepository.findById(summaryId)).thenReturn(Optional.of(summary));
        assertThatThrownBy(() -> service.finalizeDischargeSummary(summaryId, "Doctor A", staffId, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class)
            // QA D1112: the authorship rule, not "act in your own name" (identity.notCaller).
            .satisfies(e -> org.assertj.core.api.Assertions.assertThat(e.getMessage())
                .containsAnyOf("dischargeSummary.finalize.authorOnly", "can finalize it", "peut le finaliser"));
        assertThat(summary.getIsFinalized()).isFalse();
        verify(dischargeSummaryRepository, never()).save(any());
    }

    @Test void qaD503_theProviderFinalizesWithoutSendingAProviderId() {
        when(dischargeSummaryRepository.findById(summaryId)).thenReturn(Optional.of(summary));
        when(dischargeSummaryRepository.save(any())).thenReturn(summary);
        when(dischargeSummaryMapper.toResponseDTO(any())).thenReturn(responseDTO);
        assertThat(service.finalizeDischargeSummary(summaryId, "Dr. Sig", null, Locale.ENGLISH).getId()).isEqualTo(summaryId);
    }

    private static void actAs(com.example.hms.model.User user) {
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
            new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(user, null, java.util.List.of()));
    }

    @org.junit.jupiter.api.AfterEach
    void clearSecurity() {
        org.springframework.security.core.context.SecurityContextHolder.clearContext();
    }

    @Test void finalizeDischargeSummary_alreadyFinalized_throws() {
        summary.setIsFinalized(true);
        when(dischargeSummaryRepository.findById(summaryId)).thenReturn(Optional.of(summary));
        assertThatThrownBy(() -> service.finalizeDischargeSummary(summaryId, "Dr. Sig", staffId, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class);
    }

    @Test void getDischargeSummaryById_success() {
        when(dischargeSummaryRepository.findById(summaryId)).thenReturn(Optional.of(summary));
        when(dischargeSummaryMapper.toResponseDTO(summary)).thenReturn(responseDTO);
        assertThat(service.getDischargeSummaryById(summaryId, Locale.ENGLISH).getId()).isEqualTo(summaryId);
    }

    @Test void getDischargeSummaryById_notFound() {
        when(dischargeSummaryRepository.findById(summaryId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.getDischargeSummaryById(summaryId, Locale.ENGLISH))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test void getDischargeSummaryByEncounter_success() {
        when(dischargeSummaryRepository.findByEncounter_Id(encounterId)).thenReturn(Optional.of(summary));
        when(dischargeSummaryMapper.toResponseDTO(summary)).thenReturn(responseDTO);
        assertThat(service.getDischargeSummaryByEncounter(encounterId, Locale.ENGLISH).getId()).isEqualTo(summaryId);
    }

    @Test void findDischargeSummaryByEncounter_success() {
        when(dischargeSummaryRepository.findByEncounter_Id(encounterId)).thenReturn(Optional.of(summary));
        when(dischargeSummaryMapper.toResponseDTO(summary)).thenReturn(responseDTO);
        assertThat(service.findDischargeSummaryByEncounter(encounterId, Locale.ENGLISH))
            .map(DischargeSummaryResponseDTO::getId).contains(summaryId);
    }

    @Test void getDischargeSummariesByPatient() {
        when(dischargeSummaryRepository.findByPatient_IdOrderByDischargeDateDesc(patientId)).thenReturn(List.of(summary));
        when(dischargeSummaryMapper.toResponseDTO(summary)).thenReturn(responseDTO);
        assertThat(service.getDischargeSummariesByPatient(patientId, Locale.ENGLISH)).hasSize(1);
    }

    @Test void getDischargeSummariesByHospitalAndDateRange() {
        LocalDate start = LocalDate.now().minusDays(30); LocalDate end = LocalDate.now();
        when(dischargeSummaryRepository.findByHospitalAndDateRange(hospitalId, start, end)).thenReturn(List.of(summary));
        when(dischargeSummaryMapper.toResponseDTO(summary)).thenReturn(responseDTO);
        assertThat(service.getDischargeSummariesByHospitalAndDateRange(hospitalId, start, end, Locale.ENGLISH)).hasSize(1);
    }

    @Test void getUnfinalizedDischargeSummaries() {
        when(dischargeSummaryRepository.findUnfinalizedByHospital(hospitalId)).thenReturn(List.of(summary));
        when(dischargeSummaryMapper.toResponseDTO(summary)).thenReturn(responseDTO);
        assertThat(service.getUnfinalizedDischargeSummaries(hospitalId, Locale.ENGLISH)).hasSize(1);
    }

    @Test void getDischargeSummariesWithPendingResults() {
        when(dischargeSummaryRepository.findWithPendingTestResults(hospitalId)).thenReturn(List.of(summary));
        when(dischargeSummaryMapper.toResponseDTO(summary)).thenReturn(responseDTO);
        assertThat(service.getDischargeSummariesWithPendingResults(hospitalId, Locale.ENGLISH)).hasSize(1);
    }

    @Test void getDischargeSummariesByProvider() {
        when(dischargeSummaryRepository.findByDischargingProvider_IdOrderByDischargeDateDesc(staffId)).thenReturn(List.of(summary));
        when(dischargeSummaryMapper.toResponseDTO(summary)).thenReturn(responseDTO);
        assertThat(service.getDischargeSummariesByProvider(staffId, Locale.ENGLISH)).hasSize(1);
    }

    @Test void deleteDischargeSummary_success() {
        when(dischargeSummaryRepository.findById(summaryId)).thenReturn(Optional.of(summary));
        service.deleteDischargeSummary(summaryId, staffId);
        verify(dischargeSummaryRepository).delete(summary);
    }

    @Test void deleteDischargeSummary_notFound() {
        when(dischargeSummaryRepository.findById(summaryId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.deleteDischargeSummary(summaryId, staffId))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test void deleteDischargeSummary_finalized_throws() {
        summary.setIsFinalized(true);
        when(dischargeSummaryRepository.findById(summaryId)).thenReturn(Optional.of(summary));
        assertThatThrownBy(() -> service.deleteDischargeSummary(summaryId, staffId))
            .isInstanceOf(BusinessException.class);
    }

    @Test void qaD930_anotherDoctorCannotDeleteTheAuthorsDraft() {
        com.example.hms.model.User doctorTwo = new com.example.hms.model.User();
        doctorTwo.setId(UUID.randomUUID());
        actAs(doctorTwo);
        when(dischargeSummaryRepository.findById(summaryId)).thenReturn(Optional.of(summary));
        UUID doctorTwoStaffId = UUID.randomUUID();
        assertThatThrownBy(() -> service.deleteDischargeSummary(summaryId, doctorTwoStaffId))
            .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class)
            // QA D1112: the authorship rule, not "act in your own name" (identity.notCaller).
            .satisfies(e -> org.assertj.core.api.Assertions.assertThat(e.getMessage())
                .containsAnyOf("dischargeSummary.authorOnly", "Only the doctor who wrote this summary", "Seul le médecin qui a rédigé ce résumé"));
        verify(dischargeSummaryRepository, never()).delete(any(DischargeSummary.class));
    }

    @Test void qaD930_aSummaryWithNoDischargingProviderIsTheTreatingDoctors() {
        // Review of #971: a backfilled summary with no discharging provider is
        // edited by the doctor who wrote the visit's note.
        summary.setDischargingProvider(null);
        com.example.hms.model.User doctor = new com.example.hms.model.User();
        doctor.setId(UUID.randomUUID());
        actAs(doctor);
        when(roleValidator.getCurrentUserId()).thenReturn(doctor.getId());
        org.mockito.Mockito.lenient().when(roleValidator.isDoctor(doctor.getId(), hospitalId)).thenReturn(true);
        when(encounterNoteRepository.existsByEncounter_IdAndAuthor_Id(encounterId, doctor.getId())).thenReturn(true);
        when(dischargeSummaryRepository.findById(summaryId)).thenReturn(Optional.of(summary));
        service.deleteDischargeSummary(summaryId, null);
        verify(dischargeSummaryRepository).delete(summary);
    }

    @Test void qaD930_aConsultantsNoteDoesNotOpenAColleaguesDraft() {
        // Review of #971: the treating-clinician fallback never overrides a named provider.
        com.example.hms.model.User consultant = new com.example.hms.model.User();
        consultant.setId(UUID.randomUUID());
        // The draft's provider is a doctor.
        org.mockito.Mockito.lenient().when(roleValidator.isDoctor(staff.getUser().getId(), hospitalId)).thenReturn(true);
        actAs(consultant);
        org.mockito.Mockito.lenient().when(encounterNoteRepository.existsByEncounter_IdAndAuthor_Id(encounterId, consultant.getId()))
            .thenReturn(true);
        when(dischargeSummaryRepository.findById(summaryId)).thenReturn(Optional.of(summary));
        assertThatThrownBy(() -> service.deleteDischargeSummary(summaryId, null))
            .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
        verify(dischargeSummaryRepository, never()).delete(any(DischargeSummary.class));
    }

    @Test void qaD930_aDraftHeldByTheNurseWhoOpenedTheVisitIsTheTreatingDoctors() {
        // Review of #971: a nurse-held draft is not stuck; the doctor who wrote the note finishes it.
        com.example.hms.model.User doctor = new com.example.hms.model.User();
        doctor.setId(UUID.randomUUID());
        actAs(doctor);
        when(roleValidator.getCurrentUserId()).thenReturn(doctor.getId());
        org.mockito.Mockito.lenient().when(roleValidator.isDoctor(doctor.getId(), hospitalId)).thenReturn(true);
        when(encounterNoteRepository.existsByEncounter_IdAndAuthor_Id(encounterId, doctor.getId())).thenReturn(true);
        when(dischargeSummaryRepository.findById(summaryId)).thenReturn(Optional.of(summary));
        service.deleteDischargeSummary(summaryId, null);
        verify(dischargeSummaryRepository).delete(summary);
    }

    @Test void qaD930_theTreatingDoctorWhoEditsANurseHeldDraftBecomesItsProviderAndCanFinalizeIt() {
        // Review of #971: editing a nurse-held draft hands it to the doctor, so
        // the finalize rule (discharging provider only) lets her sign it.
        com.example.hms.model.User doctor = new com.example.hms.model.User();
        doctor.setId(UUID.randomUUID());
        Staff doctorStaff = new Staff();
        doctorStaff.setId(UUID.randomUUID());
        doctorStaff.setUser(doctor);
        com.example.hms.model.UserRoleHospitalAssignment doctorAssignment = new com.example.hms.model.UserRoleHospitalAssignment();
        doctorAssignment.setId(UUID.randomUUID());
        doctorStaff.setAssignment(doctorAssignment);
        actAs(doctor);
        when(roleValidator.getCurrentUserId()).thenReturn(doctor.getId());
        org.mockito.Mockito.lenient().when(roleValidator.isDoctor(doctor.getId(), hospitalId)).thenReturn(true);
        when(encounterNoteRepository.existsByEncounter_IdAndAuthor_Id(encounterId, doctor.getId())).thenReturn(true);
        when(staffRepository.findByUserIdAndHospitalId(doctor.getId(), hospitalId)).thenReturn(Optional.of(doctorStaff));
        when(dischargeSummaryRepository.findById(summaryId)).thenReturn(Optional.of(summary));
        when(dischargeSummaryRepository.save(any(DischargeSummary.class))).thenAnswer(inv -> inv.getArgument(0));

        service.updateDischargeSummary(summaryId, buildRequest(), Locale.ENGLISH);

        assertThat(summary.getDischargingProvider()).isEqualTo(doctorStaff);
        // Her doctor assignment, never another one she holds at the hospital.
        assertThat(summary.getAssignment()).isSameAs(doctorAssignment);
    }

    @Test void qaD930_aHandOverNeverFilesTheSummaryUnderAnotherAssignmentSheHolds() {
        // Review of #971: with no assignment on her doctor staff record, the
        // summary keeps its own; any active assignment she holds could be a nurse one.
        com.example.hms.model.User doctor = new com.example.hms.model.User();
        doctor.setId(UUID.randomUUID());
        Staff doctorStaff = new Staff();
        doctorStaff.setId(UUID.randomUUID());
        doctorStaff.setUser(doctor);
        com.example.hms.model.UserRoleHospitalAssignment nurseAssignment = new com.example.hms.model.UserRoleHospitalAssignment();
        nurseAssignment.setId(UUID.randomUUID());
        org.mockito.Mockito.lenient().when(assignmentRepository.findFirstByUser_IdAndHospital_IdAndActiveTrue(doctor.getId(), hospitalId))
            .thenReturn(Optional.of(nurseAssignment));
        com.example.hms.model.UserRoleHospitalAssignment before = summary.getAssignment();
        actAs(doctor);
        when(roleValidator.getCurrentUserId()).thenReturn(doctor.getId());
        org.mockito.Mockito.lenient().when(roleValidator.isDoctor(doctor.getId(), hospitalId)).thenReturn(true);
        when(encounterNoteRepository.existsByEncounter_IdAndAuthor_Id(encounterId, doctor.getId())).thenReturn(true);
        when(staffRepository.findByUserIdAndHospitalId(doctor.getId(), hospitalId)).thenReturn(Optional.of(doctorStaff));
        when(dischargeSummaryRepository.findById(summaryId)).thenReturn(Optional.of(summary));
        when(dischargeSummaryRepository.save(any(DischargeSummary.class))).thenAnswer(inv -> inv.getArgument(0));

        service.updateDischargeSummary(summaryId, buildRequest(), Locale.ENGLISH);

        assertThat(summary.getDischargingProvider()).isEqualTo(doctorStaff);
        assertThat(summary.getAssignment()).isSameAs(before).isNotSameAs(nurseAssignment);
    }

    @Test void qaD930_aNurseWhoWroteANoteCannotDeleteAColleaguesNurseHeldDraft() {
        // Review of #971: the treating-clinician fallback is for physicians only.
        com.example.hms.model.User nurseB = new com.example.hms.model.User();
        nurseB.setId(UUID.randomUUID());
        actAs(nurseB);
        when(roleValidator.getCurrentUserId()).thenReturn(nurseB.getId());
        org.mockito.Mockito.lenient().when(encounterNoteRepository.existsByEncounter_IdAndAuthor_Id(encounterId, nurseB.getId()))
            .thenReturn(true);
        when(dischargeSummaryRepository.findById(summaryId)).thenReturn(Optional.of(summary));
        assertThatThrownBy(() -> service.deleteDischargeSummary(summaryId, null))
            .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
        verify(dischargeSummaryRepository, never()).delete(any(DischargeSummary.class));
    }

    @Test void qaD930_theRowSaysWhetherTheCallerMayEditIt() {
        // Review of #971: the portal shows the buttons the server accepts.
        DischargeSummaryResponseDTO own = DischargeSummaryResponseDTO.builder().id(summaryId).build();
        when(dischargeSummaryRepository.findById(summaryId)).thenReturn(Optional.of(summary));
        when(dischargeSummaryMapper.toResponseDTO(summary)).thenReturn(own);
        assertThat(service.getDischargeSummaryById(summaryId, Locale.ENGLISH).getEditableByCaller()).isTrue();
        assertThat(own.getWrittenByCaller()).as("the only one who finalizes it").isTrue();

        com.example.hms.model.User doctorTwo = new com.example.hms.model.User();
        doctorTwo.setId(UUID.randomUUID());
        actAs(doctorTwo);
        org.mockito.Mockito.lenient().when(roleValidator.getCurrentUserId()).thenReturn(doctorTwo.getId());
        org.mockito.Mockito.lenient().when(roleValidator.isDoctor(staff.getUser().getId(), hospitalId)).thenReturn(true);
        DischargeSummaryResponseDTO theirs = DischargeSummaryResponseDTO.builder().id(summaryId).build();
        when(dischargeSummaryMapper.toResponseDTO(summary)).thenReturn(theirs);
        assertThat(service.getDischargeSummaryById(summaryId, Locale.ENGLISH).getEditableByCaller()).isFalse();
        assertThat(theirs.getWrittenByCaller()).isFalse();
    }

    @Test void qaD930_anotherDoctorCannotRewriteTheAuthorsDraft() {
        com.example.hms.model.User doctorTwo = new com.example.hms.model.User();
        doctorTwo.setId(UUID.randomUUID());
        actAs(doctorTwo);
        DischargeSummaryRequestDTO req = buildRequest();
        req.setDischargeDiagnosis("Rewritten by another doctor");
        when(dischargeSummaryRepository.findById(summaryId)).thenReturn(Optional.of(summary));
        assertThatThrownBy(() -> service.updateDischargeSummary(summaryId, req, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class)
            // QA D1112: the authorship rule, not "act in your own name" (identity.notCaller).
            .satisfies(e -> org.assertj.core.api.Assertions.assertThat(e.getMessage())
                .containsAnyOf("dischargeSummary.authorOnly", "Only the doctor who wrote this summary", "Seul le médecin qui a rédigé ce résumé"));
        assertThat(summary.getDischargeDiagnosis()).isNotEqualTo("Rewritten by another doctor");
        verify(dischargeSummaryRepository, never()).save(any());
    }

    // ── enforceHospitalScope: cross-hospital → 404 ────────────────────

    @Test void getDischargeSummaryById_crossHospital_throws() {
        UUID otherHospitalId = UUID.randomUUID();
        when(roleValidator.requireActiveHospitalId()).thenReturn(otherHospitalId);
        when(dischargeSummaryRepository.findById(summaryId)).thenReturn(Optional.of(summary));
        assertThatThrownBy(() -> service.getDischargeSummaryById(summaryId, Locale.ENGLISH))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test void getDischargeSummaryById_sameHospital_success() {
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(dischargeSummaryRepository.findById(summaryId)).thenReturn(Optional.of(summary));
        when(dischargeSummaryMapper.toResponseDTO(summary)).thenReturn(responseDTO);
        assertThat(service.getDischargeSummaryById(summaryId, Locale.ENGLISH).getId()).isEqualTo(summaryId);
    }

    @Test void updateDischargeSummary_crossHospital_throws() {
        UUID otherHospitalId = UUID.randomUUID();
        when(roleValidator.requireActiveHospitalId()).thenReturn(otherHospitalId);
        DischargeSummaryRequestDTO req = buildRequest();
        when(dischargeSummaryRepository.findById(summaryId)).thenReturn(Optional.of(summary));
        assertThatThrownBy(() -> service.updateDischargeSummary(summaryId, req, Locale.ENGLISH))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test void finalizeDischargeSummary_crossHospital_throws() {
        UUID otherHospitalId = UUID.randomUUID();
        when(roleValidator.requireActiveHospitalId()).thenReturn(otherHospitalId);
        when(dischargeSummaryRepository.findById(summaryId)).thenReturn(Optional.of(summary));
        assertThatThrownBy(() -> service.finalizeDischargeSummary(summaryId, "Dr. Sig", staffId, Locale.ENGLISH))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    /** QA D3155: no summary yet, and a summary of another hospital, both answer empty (alike, no leak). */
    @Test void findDischargeSummaryByEncounter_noneOrForeign_isEmpty() {
        when(dischargeSummaryRepository.findByEncounter_Id(encounterId)).thenReturn(Optional.empty());
        assertThat(service.findDischargeSummaryByEncounter(encounterId, Locale.ENGLISH)).isEmpty();

        when(roleValidator.requireActiveHospitalId()).thenReturn(UUID.randomUUID());
        when(dischargeSummaryRepository.findByEncounter_Id(encounterId)).thenReturn(Optional.of(summary));
        assertThat(service.findDischargeSummaryByEncounter(encounterId, Locale.ENGLISH)).isEmpty();
    }

    @Test void getDischargeSummaryByEncounter_crossHospital_throws() {
        UUID otherHospitalId = UUID.randomUUID();
        when(roleValidator.requireActiveHospitalId()).thenReturn(otherHospitalId);
        when(dischargeSummaryRepository.findByEncounter_Id(encounterId)).thenReturn(Optional.of(summary));
        assertThatThrownBy(() -> service.getDischargeSummaryByEncounter(encounterId, Locale.ENGLISH))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test void deleteDischargeSummary_crossHospital_throws() {
        UUID otherHospitalId = UUID.randomUUID();
        when(roleValidator.requireActiveHospitalId()).thenReturn(otherHospitalId);
        when(dischargeSummaryRepository.findById(summaryId)).thenReturn(Optional.of(summary));
        assertThatThrownBy(() -> service.deleteDischargeSummary(summaryId, staffId))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    // ── Scoped list queries: activeHospitalId non-null ─────────────────

    @Test void getDischargeSummariesByPatient_scoped() {
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(recordAccessPolicy.readableHospitalIds(any(), eq(patientId), eq(hospitalId))).thenReturn(Set.of(hospitalId));
        when(dischargeSummaryRepository.findByPatient_IdAndHospital_IdInOrderByDischargeDateDesc(patientId, Set.of(hospitalId)))
            .thenReturn(List.of(summary));
        when(dischargeSummaryMapper.toResponseDTO(summary)).thenReturn(responseDTO);
        assertThat(service.getDischargeSummariesByPatient(patientId, Locale.ENGLISH)).hasSize(1);
    }

    @Test void getDischargeSummariesByProvider_scoped() {
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(dischargeSummaryRepository.findByDischargingProvider_IdAndHospital_IdOrderByDischargeDateDesc(staffId, hospitalId))
            .thenReturn(List.of(summary));
        when(dischargeSummaryMapper.toResponseDTO(summary)).thenReturn(responseDTO);
        assertThat(service.getDischargeSummariesByProvider(staffId, Locale.ENGLISH)).hasSize(1);
    }

    // ── effectiveHospitalId override: activeHospitalId overrides param ─

    @Test void getDischargeSummariesByHospitalAndDateRange_scopedOverride() {
        UUID otherHospitalId = UUID.randomUUID();
        LocalDate start = LocalDate.now().minusDays(30);
        LocalDate end = LocalDate.now();
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(dischargeSummaryRepository.findByHospitalAndDateRange(hospitalId, start, end)).thenReturn(List.of(summary));
        when(dischargeSummaryMapper.toResponseDTO(summary)).thenReturn(responseDTO);
        // passes otherHospitalId but activeHospitalId overrides it
        assertThat(service.getDischargeSummariesByHospitalAndDateRange(otherHospitalId, start, end, Locale.ENGLISH)).hasSize(1);
    }

    @Test void getUnfinalizedDischargeSummaries_scopedOverride() {
        UUID otherHospitalId = UUID.randomUUID();
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(dischargeSummaryRepository.findUnfinalizedByHospital(hospitalId)).thenReturn(List.of(summary));
        when(dischargeSummaryMapper.toResponseDTO(summary)).thenReturn(responseDTO);
        assertThat(service.getUnfinalizedDischargeSummaries(otherHospitalId, Locale.ENGLISH)).hasSize(1);
    }

    @Test void getDischargeSummariesWithPendingResults_scopedOverride() {
        UUID otherHospitalId = UUID.randomUUID();
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(dischargeSummaryRepository.findWithPendingTestResults(hospitalId)).thenReturn(List.of(summary));
        when(dischargeSummaryMapper.toResponseDTO(summary)).thenReturn(responseDTO);
        assertThat(service.getDischargeSummariesWithPendingResults(otherHospitalId, Locale.ENGLISH)).hasSize(1);
    }

    // ════════════════════════════════════════════════════════════════════════
    // getDischargeSummariesForPortalPatient — root-cause coverage for the
    // 2026-04-11 incident (encounter COMPLETED yesterday but mobile AVS empty).
    // See docs/avs-mobile-user-stories.md (US-AVS-008, US-AVS-009).
    // ════════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("Portal-patient AVS retrieval — observability + backfill")
    class PortalPatientAvs {

        /** QA D1070: the portal publishes a completed visit's summary, so the shared visit is completed here. */
        @org.junit.jupiter.api.BeforeEach
        void theVisitIsCompleted() {
            encounter.setStatus(com.example.hms.enums.EncounterStatus.COMPLETED);
        }

        private double counterCount(String name, String outcome) {
            io.micrometer.core.instrument.Counter c = meterRegistry.find(name)
                    .tag(DischargeSummaryServiceImpl.TAG_OUTCOME, outcome)
                    .counter();
            return c == null ? 0.0d : c.count();
        }

        /** QA D1070: Salif's visit still waiting for the physician: its draft summary is not his yet. */
        @Test
        void d1070_theOpenVisitsDraftIsNotOnThePortal() {
            Encounter waiting = new Encounter();
            waiting.setId(UUID.randomUUID());
            waiting.setStatus(com.example.hms.enums.EncounterStatus.WAITING_FOR_PHYSICIAN);
            DischargeSummary early = DischargeSummary.builder().patient(patient).encounter(waiting)
                .hospital(hospital).isFinalized(false).hospitalCourse("seen").dischargeDate(LocalDate.now()).build();
            org.mockito.Mockito.lenient().when(encounterRepository.findCompletedWithoutDischargeSummary(patientId))
                .thenReturn(List.of());
            when(dischargeSummaryRepository.findByPatient_IdOrderByDischargeDateDesc(patientId))
                .thenReturn(List.of(early, summary));
            org.mockito.Mockito.lenient().when(dischargeSummaryMapper.toResponseDTO(summary)).thenReturn(responseDTO);

            assertThat(service.getDischargeSummariesForPortalPatient(patientId)).containsExactly(responseDTO);
            verify(dischargeSummaryMapper, never()).toResponseDTO(early);
        }

        /** Data minimisation: the portal copy keeps what is written for the patient, not the staff fields. */
        @Test
        void thePortalCopyCarriesNoStaffIdSignatureOrPrescriberNote() {
            DischargeSummaryResponseDTO staffCopy = DischargeSummaryResponseDTO.builder().id(summaryId)
                .dischargingProviderId(UUID.randomUUID()).dischargingProviderName("Dr Test")
                .assignmentId(UUID.randomUUID()).approvalRecordId(UUID.randomUUID())
                .providerSignature("SIGNATURE-VALUE").editableByCaller(true).version(3L)
                .warningSigns("Fièvre > 39").additionalNotes("Revenir avec le carnet")
                .medicationReconciliation(List.of(com.example.hms.payload.dto.discharge.MedicationReconciliationDTO.builder()
                    .medicationName("Paracétamol").dosage("500 mg").frequency("3 x/j")
                    .prescriberNotes("NOTE-PRESCRIPTEUR").build()))
                .build();
            org.mockito.Mockito.lenient().when(encounterRepository.findCompletedWithoutDischargeSummary(patientId))
                .thenReturn(List.of());
            when(dischargeSummaryRepository.findByPatient_IdOrderByDischargeDateDesc(patientId))
                .thenReturn(List.of(summary));
            when(dischargeSummaryMapper.toResponseDTO(summary)).thenReturn(staffCopy);

            DischargeSummaryResponseDTO portal = service.getDischargeSummariesForPortalPatient(patientId).get(0);

            assertThat(portal.getDischargingProviderId()).isNull();
            assertThat(portal.getAssignmentId()).isNull();
            assertThat(portal.getApprovalRecordId()).isNull();
            assertThat(portal.getProviderSignature()).isNull();
            assertThat(portal.getEditableByCaller()).isNull();
            assertThat(portal.getVersion()).isNull();
            assertThat(portal.getMedicationReconciliation()).singleElement().satisfies(med -> {
                assertThat(med.getPrescriberNotes()).isNull();
                assertThat(med.getMedicationName()).isEqualTo("Paracétamol");
                assertThat(med.getDosage()).isEqualTo("500 mg");
            });
            assertThat(portal.getDischargingProviderName()).isEqualTo("Dr Test");
            assertThat(portal.getWarningSigns()).isEqualTo("Fièvre > 39");
            assertThat(portal.getAdditionalNotes()).isEqualTo("Revenir avec le carnet");
        }

        /** Provisional platform rule: "not finalised" while a note of the visit is unsigned, normal once signed. */
        @Test
        void theSummaryIsNotFinalisedWhileANoteOfItsVisitIsUnsigned() {
            com.example.hms.model.encounter.EncounterNote draft = com.example.hms.model.encounter.EncounterNote.builder()
                .encounter(encounter).assessment("Paludisme simple").build();
            org.mockito.Mockito.lenient().when(encounterRepository.findCompletedWithoutDischargeSummary(patientId))
                .thenReturn(List.of());
            when(dischargeSummaryRepository.findByPatient_IdOrderByDischargeDateDesc(patientId))
                .thenReturn(List.of(summary));
            org.mockito.Mockito.lenient().when(dischargeSummaryMapper.toResponseDTO(summary)).thenReturn(responseDTO);
            when(encounterNoteRepository.findByEncounter_IdIn(org.mockito.ArgumentMatchers.anyCollection()))
                .thenReturn(List.of(draft));

            assertThat(service.getDischargeSummariesForPortalPatient(patientId))
                .singleElement().extracting(DischargeSummaryResponseDTO::isPendingSignature).isEqualTo(true);

            draft.setSignedAt(java.time.LocalDateTime.now());
            assertThat(service.getDischargeSummariesForPortalPatient(patientId))
                .singleElement().extracting(DischargeSummaryResponseDTO::isPendingSignature).isEqualTo(false);
        }

        @Test
        @DisplayName("empty patient → counter tagged outcome=empty, no save calls")
        void portalFetch_empty_taggedEmpty() {
            when(encounterRepository.findCompletedWithoutDischargeSummary(patientId))
                    .thenReturn(List.of());
            when(dischargeSummaryRepository.findByPatient_IdOrderByDischargeDateDesc(patientId))
                    .thenReturn(List.of());

            List<DischargeSummaryResponseDTO> result =
                    service.getDischargeSummariesForPortalPatient(patientId);

            assertThat(result).isEmpty();
            assertThat(counterCount(
                    DischargeSummaryServiceImpl.METRIC_AVS_FETCH_TOTAL,
                    DischargeSummaryServiceImpl.OUTCOME_EMPTY)).isEqualTo(1.0d);
            assertThat(counterCount(
                    DischargeSummaryServiceImpl.METRIC_AVS_FETCH_TOTAL,
                    DischargeSummaryServiceImpl.OUTCOME_HIT)).isZero();
        }

        @Test
        @DisplayName("existing summary returned → counter tagged outcome=hit")
        void portalFetch_existingSummary_taggedHit() {
            // Prime the existing summary with hospitalCourse + a medication so the
            // enrichment branch does not fire and the outcome resolves to "hit".
            summary.setHospitalCourse("seen");
            summary.addMedicationReconciliation(
                    com.example.hms.model.discharge.MedicationReconciliationEntry.builder()
                        .medicationName("Aspirin").dosage("81mg")
                        .reconciliationAction(com.example.hms.enums.MedicationReconciliationAction.CONTINUED)
                        .continueAtDischarge(true)
                        .build());

            when(encounterRepository.findCompletedWithoutDischargeSummary(patientId))
                    .thenReturn(List.of());
            when(dischargeSummaryRepository.findByPatient_IdOrderByDischargeDateDesc(patientId))
                    .thenReturn(List.of(summary));
            when(dischargeSummaryMapper.toResponseDTO(summary)).thenReturn(responseDTO);

            List<DischargeSummaryResponseDTO> result =
                    service.getDischargeSummariesForPortalPatient(patientId);

            assertThat(result).hasSize(1);
            assertThat(counterCount(
                    DischargeSummaryServiceImpl.METRIC_AVS_FETCH_TOTAL,
                    DischargeSummaryServiceImpl.OUTCOME_HIT)).isEqualTo(1.0d);
            assertThat(counterCount(
                    DischargeSummaryServiceImpl.METRIC_AVS_FETCH_TOTAL,
                    DischargeSummaryServiceImpl.OUTCOME_BACKFILLED)).isZero();
        }

        @Test
        @DisplayName("QA D744: the patient AVS carries the signed note's instructions and plan")
        void qaD744_portalFetch_addsSignedNoteInstructionsAndPlan() {
            // Round 10 re-test (encounter 81b42d8d): the patient saw only the
            // checkout follow-up; the staff AVS also showed the instructions and plan.
            com.example.hms.model.encounter.EncounterNote note = new com.example.hms.model.encounter.EncounterNote();
            note.setPatientInstructions("Marcher 30 minutes par jour.");
            note.setPlan("Metformine 500 mg deux fois par jour.");
            note.setSignedAt(java.time.LocalDateTime.of(2026, 10, 24, 8, 0));
            encounter.setEncounterNote(note);
            summary.setEncounter(encounter);
            summary.setFollowUpInstructions("Revoir dans 3 mois avec le résultat HbA1c");
            summary.setHospitalCourse("seen");

            when(encounterRepository.findCompletedWithoutDischargeSummary(patientId)).thenReturn(List.of());
            when(dischargeSummaryRepository.findByPatient_IdOrderByDischargeDateDesc(patientId))
                    .thenReturn(List.of(summary));
            when(dischargeSummaryMapper.toResponseDTO(summary)).thenReturn(responseDTO);

            service.getDischargeSummariesForPortalPatient(patientId);

            assertThat(summary.getFollowUpInstructions())
                    .contains("Revoir dans 3 mois avec le résultat HbA1c")
                    .contains("Marcher 30 minutes par jour.")
                    .contains("Metformine 500 mg deux fois par jour.");
            verify(dischargeSummaryRepository).save(summary);

            // A second read adds nothing twice.
            String once = summary.getFollowUpInstructions();
            service.getDischargeSummariesForPortalPatient(patientId);
            assertThat(summary.getFollowUpInstructions()).isEqualTo(once);
        }

        @Test
        @DisplayName("QA D744: an unsigned draft never reaches the patient AVS")
        void qaD744_portalFetch_ignoresUnsignedDraft() {
            com.example.hms.model.encounter.EncounterNote note = new com.example.hms.model.encounter.EncounterNote();
            note.setPatientInstructions("brouillon");
            encounter.setEncounterNote(note);
            summary.setEncounter(encounter);
            summary.setFollowUpInstructions("Revoir dans 3 mois");

            when(encounterRepository.findCompletedWithoutDischargeSummary(patientId)).thenReturn(List.of());
            when(dischargeSummaryRepository.findByPatient_IdOrderByDischargeDateDesc(patientId))
                    .thenReturn(List.of(summary));

            service.getDischargeSummariesForPortalPatient(patientId);

            assertThat(summary.getFollowUpInstructions()).isEqualTo("Revoir dans 3 mois");
        }

        @Test
        @DisplayName("QA D151: a prescription's anchor consultation gets no after-visit summary, old or new")
        void portalFetch_prescriptionAnchor_isNeitherBackfilledNorShown() {
            Encounter anchor = new Encounter();
            anchor.setId(UUID.randomUUID());
            anchor.setPatient(patient);
            anchor.setHospital(hospital);
            anchor.setStatus(com.example.hms.enums.EncounterStatus.COMPLETED);
            anchor.setNotes(Encounter.PRESCRIPTION_ANCHOR_NOTE);
            DischargeSummary phantom = new DischargeSummary();
            phantom.setEncounter(anchor);
            when(encounterRepository.findCompletedWithoutDischargeSummary(patientId))
                    .thenReturn(List.of(anchor));
            when(dischargeSummaryRepository.findByPatient_IdOrderByDischargeDateDesc(patientId))
                    .thenReturn(List.of(phantom));

            List<DischargeSummaryResponseDTO> result =
                    service.getDischargeSummariesForPortalPatient(patientId);

            assertThat(result).isEmpty();
            verify(dischargeSummaryRepository, never()).save(any());
        }

        @Test
        @DisplayName("QA D151: the missing-diagnosis placeholder is written in the patient's language")
        void portalFetch_missingDiagnosis_isLocalised() {
            Encounter orphan = new Encounter();
            orphan.setId(UUID.randomUUID());
            orphan.setPatient(patient);
            orphan.setHospital(hospital);
            orphan.setStaff(staff);
            orphan.setAssignment(assignment);
            orphan.setStatus(com.example.hms.enums.EncounterStatus.COMPLETED);
            orphan.setCheckoutTimestamp(java.time.LocalDateTime.now().minusDays(1));
            when(encounterRepository.findCompletedWithoutDischargeSummary(patientId))
                    .thenReturn(List.of(orphan));
            when(patientLocaleResolver.resolve(any(), any())).thenReturn(java.util.Locale.FRENCH);
            when(messageSource.getMessage(eq("dischargeSummary.diagnosis.notSpecified"), any(), any(),
                    eq(java.util.Locale.FRENCH))).thenReturn("Diagnostic de sortie non précisé lors de la sortie.");
            when(dischargeSummaryRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
            when(dischargeSummaryRepository.findByPatient_IdOrderByDischargeDateDesc(patientId))
                    .thenReturn(List.of());

            service.getDischargeSummariesForPortalPatient(patientId);

            org.mockito.ArgumentCaptor<DischargeSummary> saved = org.mockito.ArgumentCaptor.forClass(DischargeSummary.class);
            verify(dischargeSummaryRepository).save(saved.capture());
            assertThat(saved.getValue().getDischargeDiagnosis())
                    .isEqualTo("Diagnostic de sortie non précisé lors de la sortie.");
        }

        @Test
        @DisplayName("orphan COMPLETED encounter → backfilled, counter tagged backfilled")
        void portalFetch_orphanEncounter_backfilled() {
            // Simulate the 2026-04-11 incident: encounter COMPLETED with notes +
            // discharge_diagnoses + checkout_timestamp but no DischargeSummary row.
            Encounter orphan = new Encounter();
            orphan.setId(UUID.randomUUID());
            orphan.setPatient(patient);
            orphan.setHospital(hospital);
            orphan.setStaff(staff);
            orphan.setAssignment(assignment);
            orphan.setStatus(com.example.hms.enums.EncounterStatus.COMPLETED);
            orphan.setCheckoutTimestamp(java.time.LocalDateTime.now().minusDays(1));
            orphan.setNotes("testing updates");
            orphan.setDischargeDiagnoses("[\"Patient is suffering from testing workflow\"]");
            orphan.setFollowUpInstructions("return to clinic after seeing the Cardiologist in 2 weeks");

            when(encounterRepository.findCompletedWithoutDischargeSummary(patientId))
                    .thenReturn(List.of(orphan));
            when(dischargeSummaryRepository.save(any())).thenAnswer(inv -> {
                DischargeSummary s = inv.getArgument(0);
                if (s.getId() == null) s.setId(UUID.randomUUID());
                return s;
            });
            when(dischargeSummaryRepository.findByPatient_IdOrderByDischargeDateDesc(patientId))
                    .thenReturn(List.of(summary));
            when(dischargeSummaryMapper.toResponseDTO(any())).thenReturn(responseDTO);

            List<DischargeSummaryResponseDTO> result =
                    service.getDischargeSummariesForPortalPatient(patientId);

            assertThat(result).hasSize(1);
            assertThat(counterCount(
                    DischargeSummaryServiceImpl.METRIC_AVS_FETCH_TOTAL,
                    DischargeSummaryServiceImpl.OUTCOME_BACKFILLED)).isEqualTo(1.0d);
            assertThat(counterCount(
                    DischargeSummaryServiceImpl.METRIC_AVS_BACKFILL_TOTAL,
                    DischargeSummaryServiceImpl.OUTCOME_BACKFILLED)).isEqualTo(1.0d);
        }

        @Test
        @DisplayName("calling twice with no orphans is idempotent — no duplicate writes")
        void portalFetch_idempotent_noDuplicateWrites() {
            summary.setHospitalCourse("already enriched");
            summary.addMedicationReconciliation(
                    com.example.hms.model.discharge.MedicationReconciliationEntry.builder()
                        .medicationName("Aspirin").dosage("81mg")
                        .reconciliationAction(com.example.hms.enums.MedicationReconciliationAction.CONTINUED)
                        .continueAtDischarge(true)
                        .build());

            when(encounterRepository.findCompletedWithoutDischargeSummary(patientId))
                    .thenReturn(List.of());
            when(dischargeSummaryRepository.findByPatient_IdOrderByDischargeDateDesc(patientId))
                    .thenReturn(List.of(summary));
            when(dischargeSummaryMapper.toResponseDTO(summary)).thenReturn(responseDTO);

            service.getDischargeSummariesForPortalPatient(patientId);
            service.getDischargeSummariesForPortalPatient(patientId);

            // No saves at all — the existing summary is already enriched.
            verify(dischargeSummaryRepository, org.mockito.Mockito.never()).save(any());
            assertThat(counterCount(
                    DischargeSummaryServiceImpl.METRIC_AVS_FETCH_TOTAL,
                    DischargeSummaryServiceImpl.OUTCOME_HIT)).isEqualTo(2.0d);
        }

        @Test
        @DisplayName("QA D152: the medication reconciliation leaves out DRAFT, unsigned and withdrawn orders")
        void portalFetch_reconciliation_leavesOutDraftUnsignedAndWithdrawn() {
            summary.setHospitalCourse("already enriched");
            when(encounterRepository.findCompletedWithoutDischargeSummary(patientId)).thenReturn(List.of());
            when(dischargeSummaryRepository.findByPatient_IdOrderByDischargeDateDesc(patientId))
                    .thenReturn(List.of(summary));
            List<com.example.hms.model.Prescription> rxs = new java.util.ArrayList<>();
            for (com.example.hms.enums.PrescriptionStatus st : List.of(
                    com.example.hms.enums.PrescriptionStatus.DRAFT,
                    com.example.hms.enums.PrescriptionStatus.PENDING_SIGNATURE,
                    com.example.hms.enums.PrescriptionStatus.CANCELLED,
                    com.example.hms.enums.PrescriptionStatus.DISCONTINUED,
                    com.example.hms.enums.PrescriptionStatus.SIGNED)) {
                com.example.hms.model.Prescription rx = new com.example.hms.model.Prescription();
                rx.setMedicationName(st.name());
                rx.setStatus(st);
                rxs.add(rx);
            }
            when(prescriptionRepository.findByEncounter_Id(eq(encounterId), any()))
                    .thenReturn(new org.springframework.data.domain.PageImpl<>(rxs));

            service.getDischargeSummariesForPortalPatient(patientId);

            assertThat(summary.getMedicationReconciliation())
                    .extracting(com.example.hms.model.discharge.MedicationReconciliationEntry::getMedicationName)
                    .containsExactly("SIGNED");
        }

        /**
         * Concurrency contract for the portal-side backfill.
         *
         * <p>Two concurrent {@code /me/patient/after-visit-summaries} calls can
         * both observe the same orphan COMPLETED encounter. One wins the
         * insert; the other's {@code save()} surfaces as a
         * {@link org.springframework.dao.DataIntegrityViolationException} thanks
         * to the unique constraint on {@code discharge_summaries.encounter_id}
         * added in V92. The service must catch that exception, log a friendly
         * message, and let the GET endpoint return 200 with the row that
         * landed first. (Copilot review on PR #259.)
         */
        @Test
        @DisplayName("backfill is race-safe — DataIntegrityViolationException treated as no-op")
        void portalFetch_concurrentInsertRace_isHandled() {
            Encounter orphan = new Encounter();
            orphan.setId(UUID.randomUUID());
            orphan.setPatient(patient);
            orphan.setHospital(hospital);
            orphan.setStaff(staff);
            orphan.setAssignment(assignment);
            orphan.setStatus(com.example.hms.enums.EncounterStatus.COMPLETED);
            orphan.setCheckoutTimestamp(java.time.LocalDateTime.now().minusDays(1));

            when(encounterRepository.findCompletedWithoutDischargeSummary(patientId))
                    .thenReturn(List.of(orphan));
            when(dischargeSummaryRepository.save(any()))
                    .thenThrow(new org.springframework.dao.DataIntegrityViolationException(
                            "duplicate key value violates unique constraint "
                                + "\"uk_discharge_summaries_encounter_id\""));
            when(dischargeSummaryRepository.findByPatient_IdOrderByDischargeDateDesc(patientId))
                    .thenReturn(List.of(summary));
            when(dischargeSummaryMapper.toResponseDTO(any())).thenReturn(responseDTO);

            List<DischargeSummaryResponseDTO> result =
                    service.getDischargeSummariesForPortalPatient(patientId);

            assertThat(result).hasSize(1);
            verify(dischargeSummaryRepository, org.mockito.Mockito.times(1)).save(any());
        }
    }

    @Test void getDischargeSummariesByPatient_followThePatientAndAccountTheReach() {
        // E9 #59e — the discharge summary written at Hôpital B is on the list at
        // Hôpital A when the policy reads B for this patient; accounted.
        UUID otherHospitalId = UUID.randomUUID();
        Hospital other = new Hospital(); other.setId(otherHospitalId);
        DischargeSummary foreign = DischargeSummary.builder().patient(patient).hospital(other).build();
        foreign.setId(UUID.randomUUID());
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(recordAccessPolicy.readableHospitalIds(any(), eq(patientId), eq(hospitalId))).thenReturn(Set.of(hospitalId, otherHospitalId));
        when(dischargeSummaryRepository.findByPatient_IdAndHospital_IdInOrderByDischargeDateDesc(patientId, Set.of(hospitalId, otherHospitalId)))
            .thenReturn(List.of(summary, foreign));
        when(dischargeSummaryMapper.toResponseDTO(any(DischargeSummary.class))).thenReturn(responseDTO);

        assertThat(service.getDischargeSummariesByPatient(patientId, Locale.ENGLISH)).hasSize(2);
        verify(dischargeSummaryRepository, never()).findByPatient_IdOrderByDischargeDateDesc(any());
        verify(reachRecorder).recordReach(eq(patientId), eq(hospitalId), any(), isNull(),
            eq(Map.of(otherHospitalId.toString(), 1L)), anyString());
    }

    /**
     * QA D1711 (round 46): every staff read answers {@code pendingSignature} as the patient list and the visit
     * summary do. It was false on every staff path, so an API client read an unsigned visit as finalised.
     */
    @Test void d1711_everyStaffReadSaysTheVisitWaitsForASignature() {
        com.example.hms.model.encounter.EncounterNote draft = com.example.hms.model.encounter.EncounterNote.builder()
            .encounter(encounter).assessment("Paludisme simple").build();
        when(encounterNoteRepository.findByEncounter_IdIn(org.mockito.ArgumentMatchers.anyCollection()))
            .thenReturn(List.of(draft));
        when(dischargeSummaryMapper.toResponseDTO(summary))
            .thenAnswer(inv -> DischargeSummaryResponseDTO.builder().id(summaryId).build());
        when(dischargeSummaryRepository.findById(summaryId)).thenReturn(Optional.of(summary));
        when(dischargeSummaryRepository.findByEncounter_Id(encounterId)).thenReturn(Optional.of(summary));
        when(dischargeSummaryRepository.findByPatient_IdOrderByDischargeDateDesc(patientId)).thenReturn(List.of(summary));
        LocalDate start = LocalDate.now().minusDays(30);
        LocalDate end = LocalDate.now();
        when(dischargeSummaryRepository.findByHospitalAndDateRange(hospitalId, start, end)).thenReturn(List.of(summary));
        when(dischargeSummaryRepository.findUnfinalizedByHospital(hospitalId)).thenReturn(List.of(summary));
        when(dischargeSummaryRepository.findWithPendingTestResults(hospitalId)).thenReturn(List.of(summary));
        when(dischargeSummaryRepository.findByDischargingProvider_IdOrderByDischargeDateDesc(staffId))
            .thenReturn(List.of(summary));

        List<DischargeSummaryResponseDTO> read = new java.util.ArrayList<>();
        read.add(service.getDischargeSummaryById(summaryId, Locale.FRENCH));
        read.add(service.getDischargeSummaryByEncounter(encounterId, Locale.FRENCH));
        read.addAll(service.getDischargeSummariesByPatient(patientId, Locale.FRENCH));
        read.addAll(service.getDischargeSummariesByHospitalAndDateRange(hospitalId, start, end, Locale.FRENCH));
        read.addAll(service.getUnfinalizedDischargeSummaries(hospitalId, Locale.FRENCH));
        read.addAll(service.getDischargeSummariesWithPendingResults(hospitalId, Locale.FRENCH));
        read.addAll(service.getDischargeSummariesByProvider(staffId, Locale.FRENCH));

        assertThat(read).hasSize(7).allMatch(DischargeSummaryResponseDTO::isPendingSignature);

        draft.setSignedAt(java.time.LocalDateTime.now());
        assertThat(service.getDischargeSummaryById(summaryId, Locale.FRENCH).isPendingSignature()).isFalse();
        assertThat(service.getDischargeSummariesByPatient(patientId, Locale.FRENCH))
            .noneMatch(DischargeSummaryResponseDTO::isPendingSignature);
    }
}

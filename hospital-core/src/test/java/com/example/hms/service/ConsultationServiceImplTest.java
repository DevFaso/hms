package com.example.hms.service;

import com.example.hms.controller.support.ControllerAuthUtils;
import java.time.Clock;
import com.example.hms.enums.ConsultationStatus;
import com.example.hms.enums.ConsultationType;
import com.example.hms.enums.ConsultationUrgency;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.Consultation;
import com.example.hms.model.Encounter;
import com.example.hms.model.Hospital;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.model.Patient;
import com.example.hms.model.Staff;
import com.example.hms.payload.dto.consultation.ConsultationRequestDTO;
import com.example.hms.payload.dto.consultation.ConsultationResponseDTO;
import com.example.hms.payload.dto.consultation.ConsultationStatsDTO;
import com.example.hms.payload.dto.consultation.ConsultationUpdateDTO;
import com.example.hms.payload.dto.consultation.CompleteConsultationRequestDTO;
import com.example.hms.repository.ConsultationRepository;
import com.example.hms.repository.EncounterRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.PatientHospitalRegistrationRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.service.impl.ConsultationServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Spy;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.security.access.AccessDeniedException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.ArgumentMatchers.anyString;
import java.util.Map;
import java.util.Set;
import com.example.hms.enums.SensitivityCategory;

@ExtendWith(MockitoExtension.class)
class ConsultationServiceImplTest {

    @Mock private ConsultationRepository consultationRepository;
    @Mock private PatientRepository patientRepository;
    @Mock private PatientHospitalRegistrationRepository patientHospitalRegistrationRepository;
    @Mock private HospitalRepository hospitalRepository;
    @Mock private StaffRepository staffRepository;
    @Mock private EncounterRepository encounterRepository;
    @Mock private com.example.hms.utility.RoleValidator roleValidator;
    @Mock private NotificationService notificationService;
    @Mock private org.springframework.context.MessageSource messageSource;
    @Mock private com.example.hms.security.audit.CrossTenantReadAudit crossTenantReadAudit;
    @Mock private com.example.hms.service.recordaccess.RecordAccessPolicy recordAccessPolicy;
    @Mock private com.example.hms.service.recordaccess.CrossHospitalReachRecorder reachRecorder;
    @Mock private com.example.hms.service.recordaccess.SensitivityClassifier sensitivityClassifier;
    @Mock private com.example.hms.service.recordaccess.BreakGlassGate breakGlassGate;
    /** Real system clock — the production bean is Clock.systemDefaultZone(). */
    @Spy private Clock clock = Clock.systemDefaultZone();

    @Mock private com.example.hms.repository.UserRoleHospitalAssignmentRepository assignmentRepository;
    @Mock private com.example.hms.security.tenant.ActingScopeResolver scopeResolver;

    @InjectMocks
    private ConsultationServiceImpl service;

    /**
     * The real subject guard. These tests set no authentication, so it waves
     * every read through, as it does for any caller that is not patient-only;
     * the patient cases are in PatientSubjectReadGuardTest and the
     * per-service ownership tests.
     */
    @Spy
    private PatientSubjectReadGuard subjectReadGuard =
        new PatientSubjectReadGuard(mock(ControllerAuthUtils.class), mock(PatientRepository.class));

    private final UUID patientId = UUID.randomUUID();
    private final UUID hospitalId = UUID.randomUUID();
    private final UUID staffId = UUID.randomUUID();
    private final UUID consultantId = UUID.randomUUID();
    private final UUID encounterId = UUID.randomUUID();
    private final UUID consultationId = UUID.randomUUID();

    private Patient patient;
    private Hospital hospital;
    private Staff staff;
    private Staff consultant;
    private Encounter encounter;

    @BeforeEach
    void setUp() {
        // Review of #1739: the practitioner is read fresh under the staff lock, active and at the work's hospital;
        // the tests about a practitioner who left or moved say so themselves.
        org.mockito.Mockito.lenient().when(staffRepository.isActivePractitionerNow(any()))
            .thenReturn(true);
        org.mockito.Mockito.lenient().when(staffRepository.belongsToHospitalNow(
            any(), any())).thenReturn(true);
        // Consultants in these fixtures hold an active assignment at the
        // consultation's hospital unless a test says otherwise.
        org.mockito.Mockito.lenient().when(assignmentRepository.findFirstByUser_IdAndHospital_IdAndActiveTrue(
            any(), any()))
            .thenReturn(java.util.Optional.of(new com.example.hms.model.UserRoleHospitalAssignment()));
        // HospitalContextHolder is a ThreadLocal and JUnit reuses the thread.
        // Several tests here read it without setting it, so a context left
        // behind by a sibling silently flips isSuperAdmin and changes the scope
        // under them. Clearing per test makes the order irrelevant.
        HospitalContextHolder.clear();

        patient = new Patient();
        patient.setId(patientId);
        patient.setFirstName("John");
        patient.setLastName("Doe");

        hospital = new Hospital();
        hospital.setId(hospitalId);
        hospital.setName("General Hospital");

        staff = new Staff();
        staff.setId(staffId);

        consultant = new Staff();
        consultant.setId(consultantId);
        // QA D704/D715/D716 fixtures: both staff work at this hospital, the
        // consultant is a doctor there, and the caller is the consultant unless
        // a test says otherwise (cancellation tests act as the requester).
        staff.setHospital(hospital);
        consultant.setHospital(hospital);
        com.example.hms.model.User requesterUser = new com.example.hms.model.User();
        requesterUser.setId(UUID.randomUUID());
        staff.setUser(requesterUser);
        com.example.hms.model.User consultantUser = new com.example.hms.model.User();
        consultantUser.setId(UUID.randomUUID());
        consultant.setUser(consultantUser);
        org.mockito.Mockito.lenient().when(roleValidator.isDoctor(any(), any())).thenReturn(true);
        org.mockito.Mockito.lenient().when(roleValidator.getCurrentUserId()).thenReturn(consultantUser.getId());

        encounter = new Encounter();
        encounter.setId(encounterId);
        encounter.setHospital(hospital);
        encounter.setPatient(patient);
    }

    private ConsultationRequestDTO buildRequest() {
        return ConsultationRequestDTO.builder()
                .patientId(patientId)
                .hospitalId(hospitalId)
                .consultationType(ConsultationType.INPATIENT_CONSULT)
                .specialtyRequested("Cardiology")
                .reasonForConsult("Chest pain evaluation")
                .clinicalQuestion("Rule out ACS?")
                .urgency(ConsultationUrgency.URGENT)
                .build();
    }

    private Consultation buildConsultation(ConsultationStatus status) {
        Consultation c = Consultation.builder()
                .patient(patient)
                .hospital(hospital)
                .requestingProvider(staff)
                .consultant(consultant)
                .consultationType(ConsultationType.INPATIENT_CONSULT)
                .specialtyRequested("Cardiology")
                .reasonForConsult("Chest pain evaluation")
                .urgency(ConsultationUrgency.URGENT)
                .status(status)
                .requestedAt(LocalDateTime.now())
                .build();
        c.setId(consultationId);
        return c;
    }

    // ── createConsultation ──────────────────────────────────────────────────

    @Nested
    @DisplayName("createConsultation")
    class CreateConsultation {

        @Test
        @DisplayName("creates with encounter and preferred consultant")
        void createWithEncounterAndConsultant() {
            var notices = org.mockito.Mockito.mock(com.example.hms.service.notification.ConsultationNotices.class);
            service.setWorkNotices(notices);
            staff.getUser().setUsername("requester");
            ConsultationRequestDTO request = buildRequest();
            request.setEncounterId(encounterId);
            request.setPreferredConsultantId(consultantId);

            when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
            when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
            when(patientHospitalRegistrationRepository.existsByPatientIdAndHospitalId(patientId, hospitalId)).thenReturn(true);
            when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
            when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
            when(staffRepository.findById(consultantId)).thenReturn(Optional.of(consultant));
            when(consultationRepository.save(any(Consultation.class))).thenAnswer(inv -> {
                Consultation c = inv.getArgument(0);
                c.setId(consultationId);
                return c;
            });

            ConsultationResponseDTO result = service.createConsultation(request, staffId);
            org.mockito.Mockito.verify(notices).requested(ConsultationUrgency.URGENT, consultant, hospitalId, consultationId, "requester");

            assertThat(result).isNotNull();
            assertThat(result.getPatientId()).isEqualTo(patientId);
            assertThat(result.getStatus()).isEqualTo(ConsultationStatus.REQUESTED);
            verify(consultationRepository).save(any(Consultation.class));
        }

        @Test
        @DisplayName("creates without encounter and without consultant")
        void createWithoutEncounterAndConsultant() {
            ConsultationRequestDTO request = buildRequest();

            when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
            when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
            when(patientHospitalRegistrationRepository.existsByPatientIdAndHospitalId(patientId, hospitalId)).thenReturn(true);
            when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
            when(consultationRepository.save(any(Consultation.class))).thenAnswer(inv -> {
                Consultation c = inv.getArgument(0);
                c.setId(consultationId);
                return c;
            });

            ConsultationResponseDTO result = service.createConsultation(request, staffId);

            assertThat(result).isNotNull();
            assertThat(result.getConsultantId()).isNull();
        }

        @Test
        @DisplayName("creates with isCurbside set to true")
        void createWithCurbside() {
            ConsultationRequestDTO request = buildRequest();
            request.setIsCurbside(true);

            when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
            when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
            when(patientHospitalRegistrationRepository.existsByPatientIdAndHospitalId(patientId, hospitalId)).thenReturn(true);
            when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
            when(consultationRepository.save(any(Consultation.class))).thenAnswer(inv -> {
                Consultation c = inv.getArgument(0);
                c.setId(consultationId);
                return c;
            });

            ConsultationResponseDTO result = service.createConsultation(request, staffId);

            assertThat(result.getIsCurbside()).isTrue();
        }

        @Test
        @DisplayName("throws when patient not found")
        void throwsWhenPatientNotFound() {
            ConsultationRequestDTO request = buildRequest();
            when(patientHospitalRegistrationRepository.existsByPatientIdAndHospitalId(patientId, hospitalId)).thenReturn(true);
            when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.createConsultation(request, staffId))
                    .isInstanceOf(ResourceNotFoundException.class);
        }

        @Test
        @DisplayName("throws when hospital not found")
        void throwsWhenHospitalNotFound() {
            ConsultationRequestDTO request = buildRequest();
            when(patientHospitalRegistrationRepository.existsByPatientIdAndHospitalId(patientId, hospitalId)).thenReturn(true);
            when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
            when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.createConsultation(request, staffId))
                    .isInstanceOf(ResourceNotFoundException.class);
        }

        @Test
        @DisplayName("SLA calculation for STAT urgency")
        void slaDueByForStat() {
            ConsultationRequestDTO request = buildRequest();
            request.setUrgency(ConsultationUrgency.STAT);

            when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
            when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
            when(patientHospitalRegistrationRepository.existsByPatientIdAndHospitalId(patientId, hospitalId)).thenReturn(true);
            when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
            when(consultationRepository.save(any(Consultation.class))).thenAnswer(inv -> {
                Consultation c = inv.getArgument(0);
                c.setId(consultationId);
                return c;
            });

            ConsultationResponseDTO result = service.createConsultation(request, staffId);

            assertThat(result.getSlaDueBy()).isNotNull();
            assertThat(result.getSlaDueBy()).isBefore(LocalDateTime.now().plusHours(3));
        }

        @Test
        @DisplayName("SLA calculation for ROUTINE urgency")
        void slaDueByForRoutine() {
            ConsultationRequestDTO request = buildRequest();
            request.setUrgency(ConsultationUrgency.ROUTINE);

            when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
            when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
            when(patientHospitalRegistrationRepository.existsByPatientIdAndHospitalId(patientId, hospitalId)).thenReturn(true);
            when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
            when(consultationRepository.save(any(Consultation.class))).thenAnswer(inv -> {
                Consultation c = inv.getArgument(0);
                c.setId(consultationId);
                return c;
            });

            ConsultationResponseDTO result = service.createConsultation(request, staffId);

            assertThat(result.getSlaDueBy()).isAfter(LocalDateTime.now().plusDays(6));
        }

        @Test
        @DisplayName("resolves provider via userId fallback")
        void resolvesProviderViaUserId() {
            ConsultationRequestDTO request = buildRequest();
            UUID userId = UUID.randomUUID();

            when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
            when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
            when(patientHospitalRegistrationRepository.existsByPatientIdAndHospitalId(patientId, hospitalId)).thenReturn(true);
            when(staffRepository.findById(userId)).thenReturn(Optional.empty());
            when(staffRepository.findByUserIdAndHospitalId(userId, hospitalId)).thenReturn(Optional.of(staff));
            when(consultationRepository.save(any(Consultation.class))).thenAnswer(inv -> {
                Consultation c = inv.getArgument(0);
                c.setId(consultationId);
                return c;
            });

            ConsultationResponseDTO result = service.createConsultation(request, userId);

            assertThat(result).isNotNull();
        }

        @Test
        @DisplayName("resolves provider via firstByUserId fallback")
        void resolvesProviderViaFirstByUserId() {
            ConsultationRequestDTO request = buildRequest();
            UUID userId = UUID.randomUUID();

            when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
            when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
            when(patientHospitalRegistrationRepository.existsByPatientIdAndHospitalId(patientId, hospitalId)).thenReturn(true);
            when(staffRepository.findById(userId)).thenReturn(Optional.empty());
            when(staffRepository.findByUserIdAndHospitalId(userId, hospitalId)).thenReturn(Optional.empty());
            when(staffRepository.findFirstByUserIdOrderByCreatedAtAsc(userId)).thenReturn(Optional.of(staff));
            when(consultationRepository.save(any(Consultation.class))).thenAnswer(inv -> {
                Consultation c = inv.getArgument(0);
                c.setId(consultationId);
                return c;
            });

            ConsultationResponseDTO result = service.createConsultation(request, userId);

            assertThat(result).isNotNull();
        }

        @Test
        @DisplayName("a patient not registered at the hospital answers exactly as a missing patient, before any load")
        void patientNotRegisteredAtHospitalAnswersAsMissing() {
            ConsultationRequestDTO request = buildRequest();
            when(patientHospitalRegistrationRepository.existsByPatientIdAndHospitalId(patientId, hospitalId)).thenReturn(false);

            assertThatThrownBy(() -> service.createConsultation(request, staffId))
                .isInstanceOfSatisfying(ResourceNotFoundException.class, e -> {
                    assertThat(e.getMessageKey()).isEqualTo("patient.notFound");
                    assertThat(e.getMessage()).isEqualTo(
                        new ResourceNotFoundException("patient.notFound", patientId).getMessage());
                });
            verify(patientRepository, never()).findByIdUnscoped(any());
            verify(consultationRepository, never()).save(any());
        }

        @Test
        @DisplayName("a consultation cannot be requested at a hospital other than the acting one: answered as a missing hospital")
        void createAtAnotherHospitalAnswersAsMissingHospital() {
            ConsultationRequestDTO request = buildRequest();
            when(roleValidator.requireActiveHospitalId()).thenReturn(UUID.randomUUID());

            assertThatThrownBy(() -> service.createConsultation(request, staffId))
                .isInstanceOfSatisfying(ResourceNotFoundException.class, e -> {
                    assertThat(e.getMessageKey()).isEqualTo("hospital.notFound");
                    assertThat(e.getMessage()).isEqualTo(
                        new ResourceNotFoundException("hospital.notFound", hospitalId).getMessage());
                });
            verifyNoInteractions(patientHospitalRegistrationRepository);
            verify(consultationRepository, never()).save(any());
        }
        @Test
        @DisplayName("a consultation cannot be filed against another hospital's (or patient's) encounter: answered as a missing encounter")
        void foreignEncounterAnswersAsMissing() {
            ConsultationRequestDTO request = buildRequest();
            request.setEncounterId(encounterId);
            when(patientHospitalRegistrationRepository.existsByPatientIdAndHospitalId(patientId, hospitalId)).thenReturn(true);
            when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
            when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
            when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
            Hospital elsewhere = new Hospital();
            elsewhere.setId(UUID.randomUUID());
            Encounter foreign = new Encounter();
            foreign.setId(encounterId);
            foreign.setHospital(elsewhere);
            foreign.setPatient(patient);

            when(encounterRepository.findById(encounterId)).thenReturn(Optional.empty());
            String missing = org.assertj.core.api.Assertions.catchThrowableOfType(ResourceNotFoundException.class,
                () -> service.createConsultation(request, staffId)).getMessage();
            when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(foreign));
            String refused = org.assertj.core.api.Assertions.catchThrowableOfType(ResourceNotFoundException.class,
                () -> service.createConsultation(request, staffId)).getMessage();

            assertThat(refused).isEqualTo(missing);
            verify(consultationRepository, never()).save(any());
        }

    }

    // ── writes are held to the acting hospital ──────────────────────────────

    @Nested
    @DisplayName("writes on another hospital's consultation")
    class ForeignConsultationWrites {

        private String missingMessage;
        private Consultation foreign;

        @BeforeEach
        void foreignConsultation() {
            when(roleValidator.requireActiveHospitalId()).thenReturn(UUID.randomUUID());
            when(consultationRepository.findById(consultationId)).thenReturn(Optional.empty());
            missingMessage = catchNotFound(() -> service.startConsultation(consultationId));
            foreign = Consultation.builder().hospital(hospital).patient(patient)
                .status(ConsultationStatus.REQUESTED).build();
            foreign.setId(consultationId);
            when(consultationRepository.findById(consultationId)).thenReturn(Optional.of(foreign));
        }

        private String catchNotFound(Runnable call) {
            try {
                call.run();
            } catch (ResourceNotFoundException e) {
                return e.getMessage();
            }
            throw new AssertionError("expected a ResourceNotFoundException");
        }

        @Test
        @DisplayName("every write answers exactly as a missing id and changes nothing")
        void everyWriteAnswersAsMissing() {
            UUID otherConsultantId = UUID.randomUUID();
            List<Runnable> writes = List.of(
                () -> service.acknowledgeConsultation(consultationId, otherConsultantId),
                () -> service.updateConsultation(consultationId, new ConsultationUpdateDTO()),
                () -> service.completeConsultation(consultationId, new CompleteConsultationRequestDTO()),
                () -> service.cancelConsultation(consultationId, "x"),
                () -> service.scheduleConsultation(consultationId, LocalDateTime.now(), null),
                () -> service.startConsultation(consultationId),
                () -> service.declineConsultation(consultationId, "x"),
                () -> service.assignConsultation(consultationId, otherConsultantId, otherConsultantId, null),
                () -> service.reassignConsultation(consultationId, otherConsultantId, otherConsultantId, null));
            for (Runnable write : writes) {
                assertThat(catchNotFound(write)).isEqualTo(missingMessage);
            }
            assertThat(foreign.getStatus()).isEqualTo(ConsultationStatus.REQUESTED);
            verify(consultationRepository, never()).save(any());
            verifyNoInteractions(staffRepository, notificationService);
        }
    }

    // ── getConsultation ─────────────────────────────────────────────────────

    @Nested
    @DisplayName("getConsultation")
    class GetConsultation {

        @Test
        @DisplayName("returns consultation by ID")
        void getById() {
            Consultation consultation = buildConsultation(ConsultationStatus.REQUESTED);
            when(consultationRepository.findById(consultationId)).thenReturn(Optional.of(consultation));

            ConsultationResponseDTO result = service.getConsultation(consultationId);

            assertThat(result.getId()).isEqualTo(consultationId);
        }

        @Test
        @DisplayName("throws when not found")
        void throwsWhenNotFound() {
            when(consultationRepository.findById(consultationId)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.getConsultation(consultationId))
                    .isInstanceOf(ResourceNotFoundException.class);
        }
    }

    // ── getConsultationsForHospital ──────────────────────────────────────────

    @Nested
    @DisplayName("getConsultationsForHospital")
    class GetConsultationsForHospital {

        @Test
        @DisplayName("filters by status when provided")
        void filtersByStatus() {
            Consultation c = buildConsultation(ConsultationStatus.REQUESTED);
            when(consultationRepository.findByHospital_IdAndStatusOrderByRequestedAtDesc(hospitalId, ConsultationStatus.REQUESTED))
                    .thenReturn(List.of(c));

            List<ConsultationResponseDTO> result = service.getConsultationsForHospital(hospitalId, ConsultationStatus.REQUESTED);

            assertThat(result).hasSize(1);
        }

        @Test
        @DisplayName("returns ALL statuses when status is null (matches dashboard count(*) tile)")
        void returnsAllWhenNull() {
            // Was previously filtered to [REQUESTED, ACKNOWLEDGED, SCHEDULED, IN_PROGRESS],
            // which silently hid COMPLETED / CANCELLED rows and produced the
            // "Dashboard says 3 Consultations, list shows 0" UX bug. Pending /
            // active-only worklists already have a dedicated endpoint
            // (`/consultations/hospital/{id}/pending`).
            when(consultationRepository.findByHospital_IdOrderByRequestedAtDesc(hospitalId))
                    .thenReturn(List.of());

            List<ConsultationResponseDTO> result = service.getConsultationsForHospital(hospitalId, null);

            assertThat(result).isEmpty();
            verify(consultationRepository).findByHospital_IdOrderByRequestedAtDesc(hospitalId);
        }
    }

    // ── getAllConsultations ──────────────────────────────────────────────────

    @Nested
    @DisplayName("getAllConsultations")
    class GetAllConsultations {

        @Test
        @DisplayName("filters by status when provided")
        void filtersByStatus() {
            when(consultationRepository.findByStatusOrderByRequestedAtDesc(ConsultationStatus.COMPLETED))
                    .thenReturn(List.of());

            List<ConsultationResponseDTO> result = service.getAllConsultations(ConsultationStatus.COMPLETED);

            assertThat(result).isEmpty();
            verify(consultationRepository).findByStatusOrderByRequestedAtDesc(ConsultationStatus.COMPLETED);
        }

        @Test
        @DisplayName("returns all when status is null")
        void returnsAllWhenNull() {
            when(consultationRepository.findAllByOrderByRequestedAtDesc()).thenReturn(List.of());

            List<ConsultationResponseDTO> result = service.getAllConsultations(null);

            assertThat(result).isEmpty();
            verify(consultationRepository).findAllByOrderByRequestedAtDesc();
        }
    }

    // ── getConsultationsAssignedTo ───────────────────────────────────────────

    @Nested
    @DisplayName("getConsultationsAssignedTo")
    class GetConsultationsAssignedTo {

        @Test
        @DisplayName("filters by status when provided")
        void filtersByStatus() {
            when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(consultantId), any(), eq(ConsultationStatus.IN_PROGRESS)))
                    .thenReturn(List.of());

            service.getConsultationsAssignedTo(consultantId, ConsultationStatus.IN_PROGRESS);

            verify(consultationRepository).findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(consultantId), any(), eq(ConsultationStatus.IN_PROGRESS));
        }

        @Test
        @DisplayName("returns all when status is null")
        void returnsAllWhenNull() {
            when(consultationRepository.findByConsultant_IdOrderByRequestedAtDesc(eq(consultantId), any()))
                    .thenReturn(List.of());

            service.getConsultationsAssignedTo(consultantId, null);

            verify(consultationRepository).findByConsultant_IdOrderByRequestedAtDesc(eq(consultantId), any());
        }
    }

    // ── acknowledgeConsultation ─────────────────────────────────────────────

    @Nested
    @DisplayName("acknowledgeConsultation")
    class AcknowledgeConsultation {

        @Test
        @DisplayName("acknowledges a REQUESTED consultation")
        void acknowledgesRequested() {
            Consultation consultation = buildConsultation(ConsultationStatus.REQUESTED);
            when(consultationRepository.findById(consultationId)).thenReturn(Optional.of(consultation));
            when(staffRepository.findById(consultantId)).thenReturn(Optional.of(consultant));
            when(consultationRepository.save(any(Consultation.class))).thenAnswer(inv -> inv.getArgument(0));

            ConsultationResponseDTO result = service.acknowledgeConsultation(consultationId, consultantId);

            assertThat(result.getStatus()).isEqualTo(ConsultationStatus.ACKNOWLEDGED);
            assertThat(result.getAcknowledgedAt()).isNotNull();
        }

        @Test
        @DisplayName("acknowledges when the caller id is a users.id, as the controller supplies")
        void acknowledgesWhenCallerIdIsAUserId() {
            // The regression this covers: the controller derives the caller from
            // the authenticated principal, which yields a users.id, but Staff
            // has its own primary key. The sibling test above hands the service
            // a Staff id, which no real caller does — so it stayed green while
            // the Acknowledge button 404'd for every doctor in production.
            UUID callerUserId = UUID.randomUUID();
            Consultation consultation = buildConsultation(ConsultationStatus.REQUESTED);
            when(consultationRepository.findById(consultationId)).thenReturn(Optional.of(consultation));
            when(staffRepository.findById(callerUserId)).thenReturn(Optional.empty());
            when(staffRepository.findByUserIdAndHospitalId(callerUserId, hospitalId))
                .thenReturn(Optional.of(consultant));
            when(consultationRepository.save(any(Consultation.class))).thenAnswer(inv -> inv.getArgument(0));

            ConsultationResponseDTO result = service.acknowledgeConsultation(consultationId, callerUserId);

            assertThat(result.getStatus()).isEqualTo(ConsultationStatus.ACKNOWLEDGED);
            assertThat(consultation.getConsultant()).isEqualTo(consultant);
        }

        @Test
        @DisplayName("throws when already acknowledged")
        void throwsWhenAlreadyAcknowledged() {
            Consultation consultation = buildConsultation(ConsultationStatus.ACKNOWLEDGED);
            when(consultationRepository.findById(consultationId)).thenReturn(Optional.of(consultation));

            assertThatThrownBy(() -> service.acknowledgeConsultation(consultationId, consultantId))
                    .isInstanceOf(BusinessException.class)
                    .extracting("messageKey").isEqualTo("consultation.acknowledge.badStatus");
        }
    }

    // ── updateConsultation ──────────────────────────────────────────────────

    @Nested
    @DisplayName("updateConsultation")
    class UpdateConsultation {

        @Test
        @DisplayName("updates consultant, scheduledAt, and transitions to SCHEDULED")
        void updatesConsultantAndSchedules() {
            when(roleValidator.getCurrentUserId()).thenReturn(staff.getUser().getId()); // the requester coordinates (QA D735)
            Consultation consultation = buildConsultation(ConsultationStatus.ACKNOWLEDGED);
            UUID newConsultantId = UUID.randomUUID();
            Staff newConsultant = new Staff();
            newConsultant.setId(newConsultantId);
            newConsultant.setHospital(hospital);
            newConsultant.setUser(new com.example.hms.model.User());
            newConsultant.getUser().setId(UUID.randomUUID());

            when(consultationRepository.findById(consultationId)).thenReturn(Optional.of(consultation));
            when(staffRepository.findById(newConsultantId)).thenReturn(Optional.of(newConsultant));
            when(consultationRepository.save(any(Consultation.class))).thenAnswer(inv -> inv.getArgument(0));

            ConsultationUpdateDTO updateDTO = ConsultationUpdateDTO.builder()
                    .consultantId(newConsultantId)
                    .scheduledAt(LocalDateTime.now().plusDays(1))
                    .build();

            ConsultationResponseDTO result = service.updateConsultation(consultationId, updateDTO);

            assertThat(result.getStatus()).isEqualTo(ConsultationStatus.SCHEDULED);
            assertThat(consultation.getConsultant()).isEqualTo(newConsultant);

            // QA D735: the clinical answer stays the assigned consultant's, even for the requester.
            ConsultationUpdateDTO answer = ConsultationUpdateDTO.builder().recommendations("Rest").build();
            assertThatThrownBy(() -> service.updateConsultation(consultationId, answer))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        }

        @Test
        @DisplayName("does not change consultant when same")
        void doesNotChangeConsultantWhenSame() {
            Consultation consultation = buildConsultation(ConsultationStatus.ACKNOWLEDGED);

            when(consultationRepository.findById(consultationId)).thenReturn(Optional.of(consultation));
            when(consultationRepository.save(any(Consultation.class))).thenAnswer(inv -> inv.getArgument(0));

            ConsultationUpdateDTO updateDTO = ConsultationUpdateDTO.builder()
                    .consultantId(consultantId)
                    .build();

            service.updateConsultation(consultationId, updateDTO);

            verify(consultationRepository).save(any(Consultation.class));
        }
    }

    // ── completeConsultation ────────────────────────────────────────────────

    @Nested
    @DisplayName("completeConsultation")
    class CompleteConsultation {

        @Test
        @DisplayName("completes an in-progress consultation")
        void completesInProgress() {
            Consultation consultation = buildConsultation(ConsultationStatus.IN_PROGRESS);
            when(consultationRepository.findById(consultationId)).thenReturn(Optional.of(consultation));
            when(consultationRepository.save(any(Consultation.class))).thenAnswer(inv -> inv.getArgument(0));

            CompleteConsultationRequestDTO updateDTO = CompleteConsultationRequestDTO.builder()
                    .consultantNote("Final note")
                    .recommendations("Discharge")
                    .followUpRequired(false)
                    .followUpInstructions("None")
                    .build();

            ConsultationResponseDTO result = service.completeConsultation(consultationId, updateDTO);

            assertThat(result.getStatus()).isEqualTo(ConsultationStatus.COMPLETED);
            assertThat(result.getCompletedAt()).isNotNull();
        }

        @Test
        @DisplayName("throws when already completed")
        void throwsWhenAlreadyCompleted() {
            Consultation consultation = buildConsultation(ConsultationStatus.COMPLETED);
            when(consultationRepository.findById(consultationId)).thenReturn(Optional.of(consultation));

            CompleteConsultationRequestDTO updateDTO = CompleteConsultationRequestDTO.builder().recommendations("x").build();

            assertThatThrownBy(() -> service.completeConsultation(consultationId, updateDTO))
                    .isInstanceOf(BusinessException.class)
                    .extracting("messageKey").isEqualTo("consultation.complete.alreadyCompleted");
        }

        @Test
        @DisplayName("throws when cancelled")
        void throwsWhenCancelled() {
            Consultation consultation = buildConsultation(ConsultationStatus.CANCELLED);
            when(consultationRepository.findById(consultationId)).thenReturn(Optional.of(consultation));

            CompleteConsultationRequestDTO updateDTO = CompleteConsultationRequestDTO.builder().recommendations("x").build();

            assertThatThrownBy(() -> service.completeConsultation(consultationId, updateDTO))
                    .isInstanceOf(BusinessException.class)
                    .extracting("messageKey").isEqualTo("consultation.complete.cancelled");
        }
    }

    // ── cancelConsultation ──────────────────────────────────────────────────

    @Nested
    @DisplayName("cancelConsultation")
    class CancelConsultation {

        @Test
        @DisplayName("cancels a requested consultation")
        void cancelsRequested() {
            Consultation consultation = buildConsultation(ConsultationStatus.REQUESTED);
            when(consultationRepository.findById(consultationId)).thenReturn(Optional.of(consultation));
            when(roleValidator.getCurrentUserId()).thenReturn(staff.getUser().getId());
            when(consultationRepository.save(any(Consultation.class))).thenAnswer(inv -> inv.getArgument(0));

            ConsultationResponseDTO result = service.cancelConsultation(consultationId, "No longer needed");

            assertThat(result.getStatus()).isEqualTo(ConsultationStatus.CANCELLED);
            assertThat(result.getCancellationReason()).isEqualTo("No longer needed");
        }

        @Test
        @DisplayName("throws when already completed")
        void throwsWhenCompleted() {
            Consultation consultation = buildConsultation(ConsultationStatus.COMPLETED);
            when(consultationRepository.findById(consultationId)).thenReturn(Optional.of(consultation));

            assertThatThrownBy(() -> service.cancelConsultation(consultationId, "reason"))
                    .isInstanceOf(BusinessException.class)
                    .extracting("messageKey").isEqualTo("consultation.cancel.completed");
        }

        @Test
        @DisplayName("throws when already cancelled")
        void throwsWhenAlreadyCancelled() {
            Consultation consultation = buildConsultation(ConsultationStatus.CANCELLED);
            when(consultationRepository.findById(consultationId)).thenReturn(Optional.of(consultation));

            assertThatThrownBy(() -> service.cancelConsultation(consultationId, "reason"))
                    .isInstanceOf(BusinessException.class)
                    .extracting("messageKey").isEqualTo("consultation.cancel.alreadyCancelled");
        }
    }

    @Test
    @DisplayName("a path hospital outside the caller's scope is refused, not answered")
    void getConsultationsForHospital_refusesForeignTenant() {
        // The path variable used to be taken on trust: a doctor at hospital A
        // reading /consultations/hospital/<B> got B's rows. Refused rather than
        // silently rewritten to A, because the caller named the tenant — an
        // answer about a different one would be wrong, not merely narrowed.
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        UUID foreign = UUID.randomUUID();

        assertThatThrownBy(() -> service.getConsultationsForHospital(foreign, null))
            .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> service.getPendingConsultations(foreign))
            .isInstanceOf(AccessDeniedException.class);

        verify(consultationRepository, never()).findByHospital_IdOrderByRequestedAtDesc(foreign);
        verify(consultationRepository, never()).findByHospitalAndStatuses(eq(foreign), any());
    }

    @Test
    @DisplayName("a super-admin in global view may still name a hospital on the path")
    void getConsultationsForHospital_superAdminGlobalMayNameATenant() {
        when(roleValidator.requireActiveHospitalId()).thenReturn(null);
        UUID other = UUID.randomUUID();
        when(consultationRepository.findByHospital_IdOrderByRequestedAtDesc(other))
            .thenReturn(List.of());

        assertThat(service.getConsultationsForHospital(other, null)).isEmpty();
        verify(consultationRepository).findByHospital_IdOrderByRequestedAtDesc(other);
    }

    // ── getPendingConsultations ──────────────────────────────────────────────

    @Test
    @DisplayName("getPendingConsultations returns REQUESTED and ACKNOWLEDGED")
    void getPendingConsultations() {
        when(consultationRepository.findByHospitalAndStatuses(eq(hospitalId), any()))
                .thenReturn(List.of());

        List<ConsultationResponseDTO> result = service.getPendingConsultations(hospitalId);

        assertThat(result).isEmpty();
        verify(consultationRepository).findByHospitalAndStatuses(hospitalId,
                Arrays.asList(ConsultationStatus.REQUESTED, ConsultationStatus.ACKNOWLEDGED));
    }

    // ── getConsultationsForPatient ───────────────────────────────────────────

    @Test
    @DisplayName("QA D1910 class: the patient reads the consultant's text only once the consultation is completed")
    void d1910_thePatientReadsNoUnfinishedConsultantText() {
        Consultation open = buildConsultation(ConsultationStatus.IN_PROGRESS);
        open.setConsultantNote("NOTE-INTERNE en cours");
        open.setRecommendations("RECO-INTERNE en cours");
        open.setFollowUpInstructions("SUIVI-INTERNE en cours");
        Consultation done = buildConsultation(ConsultationStatus.COMPLETED);
        done.setId(UUID.randomUUID());
        done.setConsultantNote("Avis final");
        done.setRecommendations("Recommandation finale");
        when(consultationRepository.findByPatient_IdOrderByRequestedAtDesc(patientId)).thenReturn(List.of(open, done));

        List<ConsultationResponseDTO> result = service.getConsultationsForPortalPatient(patientId);

        assertThat(result).hasSize(2);
        assertThat(result.get(0).getConsultantNote()).isNull();
        assertThat(result.get(0).getRecommendations()).isNull();
        assertThat(result.get(0).getFollowUpInstructions()).isNull();
        assertThat(result.get(0).getReasonForConsult()).as("the request itself stays").isNotNull();
        assertThat(result.get(1).getConsultantNote()).isEqualTo("Avis final");
        assertThat(result.get(1).getRecommendations()).isEqualTo("Recommandation finale");
    }

    @Test
    @DisplayName("getConsultationsForPatient delegates to repository")
    void getConsultationsForPatient() {
        Consultation c = buildConsultation(ConsultationStatus.REQUESTED);
        when(consultationRepository.findByPatient_IdOrderByRequestedAtDesc(patientId))
                .thenReturn(List.of(c));

        List<ConsultationResponseDTO> result = service.getConsultationsForPatient(patientId);

        assertThat(result).hasSize(1);
    }

    @Test
    @DisplayName("getConsultationsForPatient follows the patient and withholds a foreign sensitive consultation")
    void getConsultationsForPatientFollowsThePatient() {
        // E9 #59b — a cardiology consult at Hôpital B is on the list at Hôpital A;
        // a foreign consult in a sensitive category (D3) is withheld here and
        // opens through break-the-glass; the foreign row surfaced is accounted.
        UUID otherHospitalId = UUID.randomUUID();
        Hospital other = new Hospital();
        other.setId(otherHospitalId);
        other.setName("Hôpital B");
        Consultation local = buildConsultation(ConsultationStatus.REQUESTED);
        Consultation foreign = buildConsultation(ConsultationStatus.COMPLETED);
        foreign.setId(UUID.randomUUID());
        foreign.setHospital(other);
        Consultation foreignSensitive = buildConsultation(ConsultationStatus.COMPLETED);
        foreignSensitive.setId(UUID.randomUUID());
        foreignSensitive.setHospital(other);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(recordAccessPolicy.readableHospitalIds(any(), eq(patientId), eq(hospitalId)))
                .thenReturn(Set.of(hospitalId, otherHospitalId));
        when(consultationRepository.findByPatient_IdAndHospital_IdInOrderByRequestedAtDesc(patientId, Set.of(hospitalId, otherHospitalId)))
                .thenReturn(List.of(local, foreign, foreignSensitive));
        when(sensitivityClassifier.effectiveCategory(any(Consultation.class)))
                .thenAnswer(inv -> inv.getArgument(0) == foreignSensitive ? SensitivityCategory.HIV : null);

        List<ConsultationResponseDTO> result = service.getConsultationsForPatient(patientId);

        assertThat(result).extracting(ConsultationResponseDTO::getId).containsExactly(local.getId(), foreign.getId());
        verify(reachRecorder).recordReach(eq(patientId), eq(hospitalId), any(), isNull(),
                eq(Map.of(otherHospitalId.toString(), 1L)), anyString());
    }

    @Test
    @DisplayName("a live break-the-glass session surfaces the foreign sensitive consultation (E9 #62)")
    void breakGlassUnlocksTheForeignSensitiveConsultation() {
        UUID otherHospitalId = UUID.randomUUID();
        Hospital other = new Hospital();
        other.setId(otherHospitalId);
        Consultation foreignSensitive = buildConsultation(ConsultationStatus.COMPLETED);
        foreignSensitive.setId(UUID.randomUUID());
        foreignSensitive.setHospital(other);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(recordAccessPolicy.readableHospitalIds(any(), eq(patientId), eq(hospitalId)))
                .thenReturn(Set.of(hospitalId, otherHospitalId));
        when(breakGlassGate.isUnlocked(any(), eq(patientId), eq(hospitalId))).thenReturn(true);
        when(consultationRepository.findByPatient_IdAndHospital_IdInOrderByRequestedAtDesc(patientId, Set.of(hospitalId, otherHospitalId)))
                .thenReturn(List.of(foreignSensitive));
        when(sensitivityClassifier.effectiveCategory(any(Consultation.class))).thenReturn(SensitivityCategory.HIV);

        assertThat(service.getConsultationsForPatient(patientId)).extracting(ConsultationResponseDTO::getId)
                .containsExactly(foreignSensitive.getId());
        verify(reachRecorder).recordReach(eq(patientId), eq(hospitalId), any(), isNull(),
                eq(Map.of(otherHospitalId.toString(), 1L)), anyString());
    }

    // ── getConsultationsRequestedBy ─────────────────────────────────────────

    @Test
    @DisplayName("getConsultationsRequestedBy delegates to repository")
    void getConsultationsRequestedBy() {
        when(consultationRepository.findByRequestingProvider_IdOrderByRequestedAtDesc(eq(staffId), any()))
                .thenReturn(List.of());

        List<ConsultationResponseDTO> result = service.getConsultationsRequestedBy(staffId);

        assertThat(result).isEmpty();
    }

    // ── scheduleConsultation ─────────────────────────────────────────────────

    @Nested
    @DisplayName("scheduleConsultation")
    class ScheduleConsultation {

        @Test
        @DisplayName("schedules a requested consultation")
        void schedulesRequested() {
            Consultation consultation = buildConsultation(ConsultationStatus.REQUESTED);
            when(consultationRepository.findById(consultationId)).thenReturn(Optional.of(consultation));
            when(consultationRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

            LocalDateTime scheduledAt = LocalDateTime.now().plusDays(2);
            ConsultationResponseDTO result = service.scheduleConsultation(consultationId, scheduledAt, "Room 5");

            assertThat(result.getStatus()).isEqualTo(ConsultationStatus.SCHEDULED);
            assertThat(result.getScheduledAt()).isEqualTo(scheduledAt);
            assertThat(result.getConsultantNote()).isEqualTo("Room 5");
        }

        @Test
        @DisplayName("throws for completed consultation")
        void throwsForCompleted() {
            Consultation consultation = buildConsultation(ConsultationStatus.COMPLETED);
            when(consultationRepository.findById(consultationId)).thenReturn(Optional.of(consultation));

            LocalDateTime now = LocalDateTime.now();
            assertThatThrownBy(() -> service.scheduleConsultation(consultationId, now, null))
                    .isInstanceOf(BusinessException.class)
                    .extracting("messageKey").isEqualTo("consultation.schedule.badStatus");
        }

        @Test
        @DisplayName("throws for cancelled consultation")
        void throwsForCancelled() {
            Consultation consultation = buildConsultation(ConsultationStatus.CANCELLED);
            when(consultationRepository.findById(consultationId)).thenReturn(Optional.of(consultation));

            LocalDateTime now = LocalDateTime.now();
            assertThatThrownBy(() -> service.scheduleConsultation(consultationId, now, null))
                    .isInstanceOf(BusinessException.class);
        }

        @Test
        @DisplayName("throws for declined consultation")
        void throwsForDeclined() {
            Consultation consultation = buildConsultation(ConsultationStatus.DECLINED);
            when(consultationRepository.findById(consultationId)).thenReturn(Optional.of(consultation));

            LocalDateTime now = LocalDateTime.now();
            assertThatThrownBy(() -> service.scheduleConsultation(consultationId, now, null))
                    .isInstanceOf(BusinessException.class);
        }

        @Test
        @DisplayName("does not overwrite note when blank")
        void doesNotOverwriteNoteWhenBlank() {
            Consultation consultation = buildConsultation(ConsultationStatus.REQUESTED);
            consultation.setConsultantNote("Existing note");
            when(consultationRepository.findById(consultationId)).thenReturn(Optional.of(consultation));
            when(consultationRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

            service.scheduleConsultation(consultationId, LocalDateTime.now().plusDays(1), "  ");

            assertThat(consultation.getConsultantNote()).isEqualTo("Existing note");
        }
    }

    // ── startConsultation ────────────────────────────────────────────────────

    @Nested
    @DisplayName("startConsultation")
    class StartConsultation {

        @Test
        @DisplayName("starts a scheduled consultation")
        void startsScheduled() {
            Consultation consultation = buildConsultation(ConsultationStatus.SCHEDULED);
            when(consultationRepository.findById(consultationId)).thenReturn(Optional.of(consultation));
            when(consultationRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

            ConsultationResponseDTO result = service.startConsultation(consultationId);

            assertThat(result.getStatus()).isEqualTo(ConsultationStatus.IN_PROGRESS);
            assertThat(consultation.getStartedAt()).isNotNull();
        }

        @Test
        @DisplayName("starts an acknowledged consultation")
        void startsAcknowledged() {
            Consultation consultation = buildConsultation(ConsultationStatus.ACKNOWLEDGED);
            when(consultationRepository.findById(consultationId)).thenReturn(Optional.of(consultation));
            when(consultationRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

            ConsultationResponseDTO result = service.startConsultation(consultationId);

            assertThat(result.getStatus()).isEqualTo(ConsultationStatus.IN_PROGRESS);
        }

        @Test
        @DisplayName("throws when status is REQUESTED")
        void throwsWhenRequested() {
            Consultation consultation = buildConsultation(ConsultationStatus.REQUESTED);
            when(consultationRepository.findById(consultationId)).thenReturn(Optional.of(consultation));

            assertThatThrownBy(() -> service.startConsultation(consultationId))
                    .isInstanceOf(BusinessException.class)
                    .extracting("messageKey").isEqualTo("consultation.start.badStatus");
        }
    }

    // ── declineConsultation ──────────────────────────────────────────────────

    @Nested
    @DisplayName("declineConsultation")
    class DeclineConsultation {

        @Test
        @DisplayName("declines a requested consultation")
        void declinesRequested() {
            Consultation consultation = buildConsultation(ConsultationStatus.REQUESTED);
            when(consultationRepository.findById(consultationId)).thenReturn(Optional.of(consultation));
            when(consultationRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

            ConsultationResponseDTO result = service.declineConsultation(consultationId, "Not my specialty");

            assertThat(result.getStatus()).isEqualTo(ConsultationStatus.DECLINED);
            assertThat(result.getDeclineReason()).isEqualTo("Not my specialty");
        }

        @Test
        @DisplayName("throws when completed")
        void throwsWhenCompleted() {
            Consultation consultation = buildConsultation(ConsultationStatus.COMPLETED);
            when(consultationRepository.findById(consultationId)).thenReturn(Optional.of(consultation));

            assertThatThrownBy(() -> service.declineConsultation(consultationId, "reason"))
                    .isInstanceOf(BusinessException.class);
        }

        @Test
        @DisplayName("throws when cancelled")
        void throwsWhenCancelled() {
            Consultation consultation = buildConsultation(ConsultationStatus.CANCELLED);
            when(consultationRepository.findById(consultationId)).thenReturn(Optional.of(consultation));

            assertThatThrownBy(() -> service.declineConsultation(consultationId, "reason"))
                    .isInstanceOf(BusinessException.class);
        }

        @Test
        @DisplayName("throws when already declined")
        void throwsWhenAlreadyDeclined() {
            Consultation consultation = buildConsultation(ConsultationStatus.DECLINED);
            when(consultationRepository.findById(consultationId)).thenReturn(Optional.of(consultation));

            assertThatThrownBy(() -> service.declineConsultation(consultationId, "reason"))
                    .isInstanceOf(BusinessException.class)
                    .extracting("messageKey").isEqualTo("consultation.decline.alreadyDeclined");
        }
    }

    // ── assignConsultation ───────────────────────────────────────────────────

    @Nested
    @DisplayName("assignConsultation")
    class AssignConsultation {

        @Test
        @DisplayName("assigns a requested consultation to a consultant")
        void assignsRequested() {
            when(roleValidator.getCurrentUserId()).thenReturn(staff.getUser().getId()); // the requester coordinates (QA D735)
            Consultation consultation = buildConsultation(ConsultationStatus.REQUESTED);
            consultation.setConsultant(null);
            com.example.hms.model.User consultantUser = new com.example.hms.model.User();
            consultantUser.setId(UUID.randomUUID());
            consultantUser.setUsername("dr.smith");
            consultant.setUser(consultantUser);

            when(consultationRepository.findById(consultationId)).thenReturn(Optional.of(consultation));
            when(staffRepository.findById(consultantId)).thenReturn(Optional.of(consultant));
            when(consultationRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

            UUID assignedById = UUID.randomUUID();
            ConsultationResponseDTO result = service.assignConsultation(consultationId, consultantId, assignedById, "Please prioritize");

            assertThat(result.getStatus()).isEqualTo(ConsultationStatus.ASSIGNED);
            assertThat(result.getConsultantId()).isEqualTo(consultantId);
        }

        /**
         * Review of #1739: the account's active assignment at the consultation's hospital passed for a staff record
         * of another hospital (one person, two staff records). The record chosen must itself be this hospital's.
         */
        @Test
        @DisplayName("review of #1739: refuses another hospital's staff record of a person also assigned here")
        void refusesAnotherHospitalsStaffRecord() {
            Consultation consultation = buildConsultation(ConsultationStatus.REQUESTED);
            com.example.hms.model.User consultantUser = new com.example.hms.model.User();
            consultantUser.setId(UUID.randomUUID());
            consultant.setUser(consultantUser);
            com.example.hms.model.Hospital elsewhere = new com.example.hms.model.Hospital();
            elsewhere.setId(UUID.randomUUID());
            consultant.setHospital(elsewhere);
            UUID hospitalId = consultation.getHospital().getId();

            // Every caller resolves the record at the consultation's hospital first (a 404 otherwise); the check
            // itself no longer relies on that, so it is asked directly with another hospital's record.
            assertThatThrownBy(() -> org.springframework.test.util.ReflectionTestUtils.invokeMethod(
                    service, "requireConsultantAtHospital", consultant, hospitalId))
                    .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                    .extracting("messageKey").isEqualTo("consultation.consultant.notAtHospital");
            verify(staffRepository, never()).findLockedById(any());
        }

        /** Review of #1739: a consultant moved to another hospital while the assignment waited for the lock. */
        @Test
        @DisplayName("review of #1739: refuses a consultant whose record moved to another hospital under the lock")
        void refusesAConsultantMovedWhileWaitingForTheLock() {
            when(roleValidator.getCurrentUserId()).thenReturn(staff.getUser().getId());
            Consultation consultation = buildConsultation(ConsultationStatus.REQUESTED);
            consultation.setConsultant(null);
            com.example.hms.model.User consultantUser = new com.example.hms.model.User();
            consultantUser.setId(UUID.randomUUID());
            consultant.setUser(consultantUser);
            when(consultationRepository.findById(consultationId)).thenReturn(Optional.of(consultation));
            when(staffRepository.findById(consultantId)).thenReturn(Optional.of(consultant));
            when(staffRepository.belongsToHospitalNow(consultantId, consultation.getHospital().getId()))
                    .thenReturn(false);

            assertThatThrownBy(() -> service.assignConsultation(consultationId, consultantId, UUID.randomUUID(), null))
                    .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                    .extracting("messageKey").isEqualTo(com.example.hms.service.support.ActivePractitionerGuard.INACTIVE_KEY);
            org.mockito.InOrder order = org.mockito.Mockito.inOrder(staffRepository);
            order.verify(staffRepository).findLockedById(consultantId);
            order.verify(staffRepository).belongsToHospitalNow(consultantId, consultation.getHospital().getId());
            verify(consultationRepository, never()).save(any());
        }

        /** QA r112 R112-01: an active assignment alone passed while the consultant's staff record was deactivated. */
        @Test
        @DisplayName("refuses a consultant who has left, on assign, reassign and update, and saves nothing")
        void refusesAConsultantWhoHasLeft() {
            when(roleValidator.getCurrentUserId()).thenReturn(staff.getUser().getId()); // the requester coordinates (QA D735)
            Consultation consultation = buildConsultation(ConsultationStatus.REQUESTED);
            consultation.setConsultant(null);
            com.example.hms.model.User consultantUser = new com.example.hms.model.User();
            consultantUser.setId(UUID.randomUUID());
            consultant.setUser(consultantUser);
            consultant.setActive(false);
            when(consultationRepository.findById(consultationId)).thenReturn(Optional.of(consultation));
            when(staffRepository.findById(consultantId)).thenReturn(Optional.of(consultant));
            UUID assignedById = UUID.randomUUID();
            ConsultationUpdateDTO update = new ConsultationUpdateDTO();
            update.setConsultantId(consultantId);

            assertThatThrownBy(() -> service.assignConsultation(consultationId, consultantId, assignedById, null))
                    .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                    .extracting("messageKey").isEqualTo(com.example.hms.service.support.ActivePractitionerGuard.INACTIVE_KEY);
            assertThatThrownBy(() -> service.reassignConsultation(consultationId, consultantId, assignedById, "cover"))
                    .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                    .extracting("messageKey").isEqualTo(com.example.hms.service.support.ActivePractitionerGuard.INACTIVE_KEY);
            assertThatThrownBy(() -> service.updateConsultation(consultationId, update))
                    .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                    .extracting("messageKey").isEqualTo(com.example.hms.service.support.ActivePractitionerGuard.INACTIVE_KEY);
            verify(consultationRepository, never()).save(any());
        }

        @Test
        @DisplayName("throws when consultation is not REQUESTED")
        void throwsWhenNotRequested() {
            Consultation consultation = buildConsultation(ConsultationStatus.IN_PROGRESS);
            when(consultationRepository.findById(consultationId)).thenReturn(Optional.of(consultation));

            UUID assignedById = UUID.randomUUID();
            assertThatThrownBy(() -> service.assignConsultation(consultationId, consultantId, assignedById, null))
                    .isInstanceOf(BusinessException.class)
                    .extracting("messageKey").isEqualTo("consultation.assign.badStatus");
        }

        @Test
        @DisplayName("throws when consultant not found")
        void throwsWhenConsultantNotFound() {
            when(roleValidator.getCurrentUserId()).thenReturn(staff.getUser().getId()); // the requester coordinates (QA D735)
            Consultation consultation = buildConsultation(ConsultationStatus.REQUESTED);
            when(consultationRepository.findById(consultationId)).thenReturn(Optional.of(consultation));
            when(staffRepository.findById(consultantId)).thenReturn(Optional.empty());

            UUID assignedById = UUID.randomUUID();
            assertThatThrownBy(() -> service.assignConsultation(consultationId, consultantId, assignedById, null))
                    .isInstanceOf(ResourceNotFoundException.class);
        }
    }

    // ── the consultant must work at the consultation's hospital ─────────────

    @Nested
    @DisplayName("a consultant from another hospital")
    class ConsultantAtAnotherHospital {

        private Staff elsewhere;

        @BeforeEach
        void consultantWithoutAnAssignmentHere() {
            com.example.hms.model.User user = new com.example.hms.model.User();
            user.setId(UUID.randomUUID());
            elsewhere = new Staff();
            elsewhere.setId(UUID.randomUUID());
            elsewhere.setUser(user);
            elsewhere.setHospital(hospital);
            when(staffRepository.findById(elsewhere.getId())).thenReturn(Optional.of(elsewhere));
            when(assignmentRepository.findFirstByUser_IdAndHospital_IdAndActiveTrue(user.getId(), hospitalId))
                .thenReturn(Optional.empty());
        }

        @Test
        @DisplayName("is refused on assign, reassign and update with a 400, and nothing is saved")
        void isRefusedEverywhere() {
            when(roleValidator.getCurrentUserId()).thenReturn(staff.getUser().getId()); // the requester coordinates (QA D735)
            Consultation requested = buildConsultation(ConsultationStatus.REQUESTED);
            requested.setConsultant(null);
            when(consultationRepository.findById(consultationId)).thenReturn(Optional.of(requested));
            UUID assigner = UUID.randomUUID();
            ConsultationUpdateDTO update = new ConsultationUpdateDTO();
            update.setConsultantId(elsewhere.getId());

            for (Runnable call : List.<Runnable>of(
                    () -> service.assignConsultation(consultationId, elsewhere.getId(), assigner, null),
                    () -> service.reassignConsultation(consultationId, elsewhere.getId(), assigner, "reason"),
                    () -> service.updateConsultation(consultationId, update))) {
                assertThatThrownBy(call::run)
                    .isInstanceOf(BusinessException.class)
                    .extracting("messageKey").isEqualTo("consultation.consultant.notAtHospital");
            }
            assertThat(requested.getConsultant()).isNull();
            verify(consultationRepository, never()).save(any());
        }
    }

    // ── reassignConsultation ─────────────────────────────────────────────────

    @Nested
    @DisplayName("reassignConsultation")
    class ReassignConsultation {

        @Test
        @DisplayName("reassigns an assigned consultation")
        void reassignsAssigned() {
            when(roleValidator.getCurrentUserId()).thenReturn(staff.getUser().getId()); // the requester coordinates (QA D735)
            Consultation consultation = buildConsultation(ConsultationStatus.ASSIGNED);
            UUID newConsultantId = UUID.randomUUID();
            Staff newConsultant = new Staff();
            newConsultant.setId(newConsultantId);
            newConsultant.setHospital(hospital);
            newConsultant.setUser(new com.example.hms.model.User());
            newConsultant.getUser().setId(UUID.randomUUID());

            when(consultationRepository.findById(consultationId)).thenReturn(Optional.of(consultation));
            when(staffRepository.findById(newConsultantId)).thenReturn(Optional.of(newConsultant));
            when(consultationRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

            ConsultationResponseDTO result = service.reassignConsultation(consultationId, newConsultantId, UUID.randomUUID(), "out of office");

            assertThat(result.getStatus()).isEqualTo(ConsultationStatus.ASSIGNED);
            assertThat(result.getConsultantId()).isEqualTo(newConsultantId);
        }

        @Test
        @DisplayName("throws when completed")
        void throwsWhenCompleted() {
            Consultation consultation = buildConsultation(ConsultationStatus.COMPLETED);
            when(consultationRepository.findById(consultationId)).thenReturn(Optional.of(consultation));

            UUID newConsultantId = UUID.randomUUID();
            UUID reassignedById = UUID.randomUUID();
            assertThatThrownBy(() -> service.reassignConsultation(consultationId, newConsultantId, reassignedById, "reason"))
                    .isInstanceOf(BusinessException.class);
        }

        @Test
        @DisplayName("throws when cancelled")
        void throwsWhenCancelled() {
            Consultation consultation = buildConsultation(ConsultationStatus.CANCELLED);
            when(consultationRepository.findById(consultationId)).thenReturn(Optional.of(consultation));

            UUID newConsultantId = UUID.randomUUID();
            UUID reassignedById = UUID.randomUUID();
            assertThatThrownBy(() -> service.reassignConsultation(consultationId, newConsultantId, reassignedById, "reason"))
                    .isInstanceOf(BusinessException.class);
        }
    }

    // ── getMyConsultations ───────────────────────────────────────────────────

    @Test
    @DisplayName("getMyConsultations returns consultant's consultations")
    void getMyConsultations_returnsForConsultant() {
        Consultation c = buildConsultation(ConsultationStatus.ASSIGNED);
        when(consultationRepository.findByConsultant_IdOrderByRequestedAtDesc(eq(consultantId), any()))
                .thenReturn(List.of(c));

        List<ConsultationResponseDTO> result = service.getMyConsultations(consultantId);

        assertThat(result).hasSize(1);
    }

    // ── getOverdueConsultations ──────────────────────────────────────────────

    @Test
    @DisplayName("getOverdueConsultations passes the resolved scope to the query")
    void getOverdueConsultations_returnsOverdue() {
        // This used to leave requireActiveHospitalId unstubbed, so the mock
        // returned null, the scope was null and the hospital filter was skipped
        // entirely — the test named "returns overdue for hospital" would have
        // passed with the scoping deleted. Stub it, and assert the scope
        // actually reaches the query.
        Consultation c = buildConsultation(ConsultationStatus.REQUESTED);
        c.setSlaDueBy(LocalDateTime.now().minusHours(1));
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(consultationRepository.findOverdueConsultations(any(), any(), any()))
                .thenReturn(List.of(c));

        List<ConsultationResponseDTO> result = service.getOverdueConsultations(hospitalId);

        assertThat(result).hasSize(1);
        verify(consultationRepository).findOverdueConsultations(any(), any(), eq(hospitalId));
    }

    @Test
    @DisplayName("a caller-supplied hospitalId cannot widen scope — the active hospital wins")
    void getOverdueConsultations_ignoresCallerSuppliedHospital() {
        // These assert on the scope handed to the QUERY, not on how many rows
        // came back. Counting rows was too weak: with the old in-memory filter,
        // inverting the predicate to `!scope.equals(...)` dropped the caller's
        // own row and kept the foreign one — still exactly one row, still green,
        // while every nurse read another tenant's overdue list.
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(consultationRepository.findOverdueConsultations(any(), any(), any()))
                .thenReturn(List.of());

        service.getOverdueConsultations(otherHospitalId());
        service.getOverdueConsultations(null);

        verify(consultationRepository, times(2))
            .findOverdueConsultations(any(), any(), eq(hospitalId));
        verify(consultationRepository, never())
            .findOverdueConsultations(any(), any(), isNull());
    }

    @Test
    @DisplayName("a super-admin in global view may still ask across tenants, or for one")
    void getOverdueConsultations_superAdminGlobalView() {
        // The carve-out getAllConsultations documents: a super-admin with no
        // hospital chip is cross-tenant by design, and the dashboard tile they
        // sit beside counts the same way. Pinned so the tenant fix above cannot
        // be "tidied" into scoping them too.
        UUID other = otherHospitalId();
        HospitalContextHolder.setContext(HospitalContext.builder()
            .superAdmin(true)
            .headerOverridden(false)
            .build());
        try {
            when(consultationRepository.findOverdueConsultations(any(), any(), any()))
                    .thenReturn(List.of());

            service.getOverdueConsultations(null);
            verify(consultationRepository).findOverdueConsultations(any(), any(), isNull());

            service.getOverdueConsultations(other);
            verify(consultationRepository).findOverdueConsultations(any(), any(), eq(other));
        } finally {
            HospitalContextHolder.clear();
        }
    }

    @Test
    @DisplayName("a cross-tenant read is audited; a scoped one is not")
    void getOverdueConsultations_auditsCrossTenantReadOnly() {
        // The unscoped branch is the only way a read leaves its tenant, so it
        // is the one that must leave a trace.
        HospitalContextHolder.setContext(HospitalContext.builder()
            .superAdmin(true)
            .headerOverridden(false)
            .build());
        try {
            when(consultationRepository.findOverdueConsultations(any(), any(), any()))
                    .thenReturn(List.of());
            service.getOverdueConsultations(null);
            verify(crossTenantReadAudit)
                .recordCrossTenantRead("CONSULTATION", "overdue-consultations", 0);
        } finally {
            HospitalContextHolder.clear();
        }

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        service.getOverdueConsultations(null);
        verifyNoMoreInteractions(crossTenantReadAudit);
    }

    @Test
    @DisplayName("a super-admin who picked a hospital is scoped to it, not to the query param")
    void getOverdueConsultations_superAdminWithHeaderOverrideIsScoped() {
        // isHeaderOverridden means they chose a hospital via the scope chip, so
        // they are acting inside one tenant and the param must not widen them.
        HospitalContextHolder.setContext(HospitalContext.builder()
            .superAdmin(true)
            .headerOverridden(true)
            .build());
        try {
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(consultationRepository.findOverdueConsultations(any(), any(), any()))
                    .thenReturn(List.of());

            service.getOverdueConsultations(otherHospitalId());

            verify(consultationRepository).findOverdueConsultations(any(), any(), eq(hospitalId));
        } finally {
            HospitalContextHolder.clear();
        }
    }

    /** A tenant that is never the caller's own. */
    private static UUID otherHospitalId() {
        return UUID.randomUUID();
    }

    // ── getStats ─────────────────────────────────────────────────────────────

    @Nested
    @DisplayName("getStats")
    class GetStats {

        @Test
        @DisplayName("returns correct stats for hospital consultations")
        void returnsStats() {
            Consultation requested = buildConsultation(ConsultationStatus.REQUESTED);
            Consultation completed = buildConsultation(ConsultationStatus.COMPLETED);
            completed.setRequestedAt(LocalDateTime.now().minusHours(10));
            completed.setAssignedAt(LocalDateTime.now().minusHours(8));
            completed.setCompletedAt(LocalDateTime.now().minusHours(1));
            Consultation overdue = buildConsultation(ConsultationStatus.ASSIGNED);
            overdue.setSlaDueBy(LocalDateTime.now().minusHours(2));

            when(consultationRepository.findAllByOrderByRequestedAtDesc())
                    .thenReturn(List.of(requested, completed, overdue));

            ConsultationStatsDTO result = service.getStats(hospitalId);

            assertThat(result.getTotal()).isEqualTo(3);
            assertThat(result.getRequested()).isEqualTo(1);
            assertThat(result.getCompleted()).isEqualTo(1);
            assertThat(result.getOverdue()).isEqualTo(1);
        }

        @Test
        @DisplayName("returns zero stats when no consultations")
        void returnsZeroStats() {
            when(consultationRepository.findAllByOrderByRequestedAtDesc())
                    .thenReturn(List.of());

            ConsultationStatsDTO result = service.getStats(null);

            assertThat(result.getTotal()).isZero();
            assertThat(result.getAvgHoursToAssign()).isZero();
            assertThat(result.getAvgHoursToComplete()).isZero();
        }

        @Test
        @DisplayName("groups by specialty")
        void groupsBySpecialty() {
            Consultation c1 = buildConsultation(ConsultationStatus.REQUESTED);
            c1.setSpecialtyRequested("Cardiology");
            Consultation c2 = buildConsultation(ConsultationStatus.REQUESTED);
            c2.setSpecialtyRequested("Cardiology");
            Consultation c3 = buildConsultation(ConsultationStatus.REQUESTED);
            c3.setSpecialtyRequested("Neurology");

            when(consultationRepository.findAllByOrderByRequestedAtDesc())
                    .thenReturn(List.of(c1, c2, c3));

            ConsultationStatsDTO result = service.getStats(hospitalId);

            assertThat(result.getBySpecialty()).containsEntry("Cardiology", 2L);
            assertThat(result.getBySpecialty()).containsEntry("Neurology", 1L);
        }

        @Test
        @DisplayName("a caller-supplied hospitalId cannot widen the aggregate")
        void ignoresCallerSuppliedHospital() {
            // The leak this closes: getStats took the optional @RequestParam at
            // face value, so omitting it aggregated every tenant — totals,
            // per-status counts, SLA averages and the specialty breakdown — on
            // the widest guard of the consultation reads (NURSE and MIDWIFE
            // included). The sibling tests above leave
            // requireActiveHospitalId unstubbed, so the mock returns null, the
            // filter is skipped and they would pass with the scoping deleted.
            Consultation mine = buildConsultation(ConsultationStatus.REQUESTED);

            Hospital otherHospital = new Hospital();
            otherHospital.setId(UUID.randomUUID());
            Consultation foreign = buildConsultation(ConsultationStatus.REQUESTED);
            foreign.setHospital(otherHospital);

            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(consultationRepository.findAllByOrderByRequestedAtDesc())
                    .thenReturn(List.of(mine, foreign));

            assertThat(service.getStats(otherHospital.getId()).getTotal())
                .as("asking for another tenant counts only the caller's own")
                .isEqualTo(1);
            assertThat(service.getStats(null).getTotal())
                .as("omitting the param must not count every tenant")
                .isEqualTo(1);
        }

        @Test
        @DisplayName("a super-admin in global view still aggregates across tenants")
        void superAdminGlobalViewAggregatesEverything() {
            Consultation mine = buildConsultation(ConsultationStatus.REQUESTED);
            Hospital otherHospital = new Hospital();
            otherHospital.setId(UUID.randomUUID());
            Consultation foreign = buildConsultation(ConsultationStatus.REQUESTED);
            foreign.setHospital(otherHospital);

            HospitalContextHolder.setContext(HospitalContext.builder()
                .superAdmin(true)
                .headerOverridden(false)
                .build());
            try {
                when(consultationRepository.findAllByOrderByRequestedAtDesc())
                        .thenReturn(List.of(mine, foreign));

                assertThat(service.getStats(null).getTotal()).isEqualTo(2);
            } finally {
                HospitalContextHolder.clear();
            }
        }
    }

    // ── QA round 10: who may act on a consultation ──────────────────────────

    @Nested
    @DisplayName("QA r10 D704/D715/D716: the consultation's actors")
    class Round10Actors {

        private final CompleteConsultationRequestDTO done =
            CompleteConsultationRequestDTO.builder().recommendations("Start aspirin").build();

        @Test
        @DisplayName("D704: the requesting doctor cannot complete a consult addressed to another consultant")
        void requesterCannotCompleteSomeoneElsesConsult() {
            // DOCTOR_A requests with DOCTOR2_A as preferred consultant, then POSTs /complete.
            Consultation consultation = buildConsultation(ConsultationStatus.REQUESTED);
            when(consultationRepository.findById(consultationId)).thenReturn(Optional.of(consultation));
            when(roleValidator.getCurrentUserId()).thenReturn(staff.getUser().getId());

            assertThatThrownBy(() -> service.completeConsultation(consultationId, done))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
            assertThat(consultation.getStatus()).isEqualTo(ConsultationStatus.REQUESTED);
            verify(consultationRepository, never()).save(any());
        }

        @Test
        @DisplayName("D704: even the assigned consultant cannot complete straight from REQUESTED")
        void consultantCannotCompleteFromRequested() {
            Consultation consultation = buildConsultation(ConsultationStatus.REQUESTED);
            when(consultationRepository.findById(consultationId)).thenReturn(Optional.of(consultation));

            assertThatThrownBy(() -> service.completeConsultation(consultationId, done))
                .isInstanceOf(BusinessException.class)
                .extracting("messageKey").isEqualTo("consultation.complete.badStatus");
            verify(consultationRepository, never()).save(any());
        }

        @Test
        @DisplayName("D704: the assigned consultant completes once acknowledged")
        void consultantCompletesAcknowledged() {
            Consultation consultation = buildConsultation(ConsultationStatus.ACKNOWLEDGED);
            when(consultationRepository.findById(consultationId)).thenReturn(Optional.of(consultation));
            when(consultationRepository.save(any(Consultation.class))).thenAnswer(inv -> inv.getArgument(0));

            assertThat(service.completeConsultation(consultationId, done).getStatus()).isEqualTo(ConsultationStatus.COMPLETED);
        }

        @Test
        @DisplayName("D704: another doctor can neither start, decline nor acknowledge a consult addressed to someone else")
        void otherDoctorCannotTakeTheConsultantSteps() {
            UUID otherDoctor = UUID.randomUUID();
            Staff otherStaff = new Staff();
            otherStaff.setId(UUID.randomUUID());
            otherStaff.setHospital(hospital);
            otherStaff.setUser(new com.example.hms.model.User());
            otherStaff.getUser().setId(otherDoctor);
            Consultation consultation = buildConsultation(ConsultationStatus.ASSIGNED);
            when(consultationRepository.findById(consultationId)).thenReturn(Optional.of(consultation));
            when(roleValidator.getCurrentUserId()).thenReturn(otherDoctor);
            when(staffRepository.findByUserIdAndHospitalId(otherDoctor, hospitalId)).thenReturn(Optional.of(otherStaff));

            for (Runnable call : List.<Runnable>of(
                    () -> service.startConsultation(consultationId),
                    () -> service.declineConsultation(consultationId, "not mine"),
                    () -> service.acknowledgeConsultation(consultationId, otherDoctor))) {
                assertThatThrownBy(call::run).isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
            }
            assertThat(consultation.getStatus()).isEqualTo(ConsultationStatus.ASSIGNED);
            assertThat(consultation.getConsultant()).isEqualTo(consultant);
            verify(consultationRepository, never()).save(any());
        }

        @Test
        @DisplayName("D704: a reassignment still hands the consult to another doctor")
        void reassignmentStillWorks() {
            when(roleValidator.getCurrentUserId()).thenReturn(staff.getUser().getId()); // the requester coordinates (QA D735)
            Consultation consultation = buildConsultation(ConsultationStatus.ACKNOWLEDGED);
            Staff other = new Staff();
            other.setId(UUID.randomUUID());
            other.setHospital(hospital);
            other.setUser(new com.example.hms.model.User());
            other.getUser().setId(UUID.randomUUID());
            when(consultationRepository.findById(consultationId)).thenReturn(Optional.of(consultation));
            when(staffRepository.findById(other.getId())).thenReturn(Optional.of(other));
            when(consultationRepository.save(any(Consultation.class))).thenAnswer(inv -> inv.getArgument(0));

            service.reassignConsultation(consultationId, other.getId(), staff.getUser().getId(), "on call");

            assertThat(consultation.getConsultant()).isEqualTo(other);
            assertThat(consultation.getStatus()).isEqualTo(ConsultationStatus.ASSIGNED);
        }

        @Test
        @DisplayName("D715: a nurse cannot be the consultant, on create, assign, reassign or update")
        void nurseCannotBeTheConsultant() {
            when(roleValidator.getCurrentUserId()).thenReturn(staff.getUser().getId()); // the requester coordinates (QA D735)
            when(roleValidator.isDoctor(consultant.getUser().getId(), hospitalId)).thenReturn(false);
            when(staffRepository.findById(consultantId)).thenReturn(Optional.of(consultant));
            Consultation requested = buildConsultation(ConsultationStatus.REQUESTED);
            requested.setConsultant(null);
            when(consultationRepository.findById(consultationId)).thenReturn(Optional.of(requested));
            ConsultationUpdateDTO update = new ConsultationUpdateDTO();
            update.setConsultantId(consultantId);

            for (Runnable call : List.<Runnable>of(
                    () -> service.assignConsultation(consultationId, consultantId, UUID.randomUUID(), null),
                    () -> service.reassignConsultation(consultationId, consultantId, UUID.randomUUID(), "r"),
                    () -> service.updateConsultation(consultationId, update))) {
                assertThatThrownBy(call::run).isInstanceOf(BusinessException.class)
                    .extracting("messageKey").isEqualTo("consultation.consultant.notPhysician");
            }

            ConsultationRequestDTO request = buildRequest();
            request.setPreferredConsultantId(consultantId);
            when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
            when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
            when(patientHospitalRegistrationRepository.existsByPatientIdAndHospitalId(patientId, hospitalId)).thenReturn(true);
            when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
            assertThatThrownBy(() -> service.createConsultation(request, staffId))
                .isInstanceOf(BusinessException.class).extracting("messageKey").isEqualTo("consultation.consultant.notPhysician");
            verify(consultationRepository, never()).save(any());
        }

        @Test
        @DisplayName("D715: a doctor of another hospital is refused as preferred consultant instead of being stored")
        void doctorOfAnotherHospitalRefusedOnCreate() {
            Hospital b = new Hospital();
            b.setId(UUID.randomUUID());
            consultant.setHospital(b);
            ConsultationRequestDTO request = buildRequest();
            request.setPreferredConsultantId(consultantId);
            when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
            when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
            when(patientHospitalRegistrationRepository.existsByPatientIdAndHospitalId(patientId, hospitalId)).thenReturn(true);
            when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
            when(staffRepository.findById(consultantId)).thenReturn(Optional.of(consultant));

            assertThatThrownBy(() -> service.createConsultation(request, staffId))
                .isInstanceOf(BusinessException.class).extracting("messageKey").isEqualTo("consultation.consultant.notAtHospital");
            verify(consultationRepository, never()).save(any());
        }

        @Test
        @DisplayName("D735 replay: an uninvolved doctor POSTs /assign to himself on a REQUESTED consult and is refused")
        void uninvolvedDoctorCannotAssignToHimself() {
            UUID hijacker = UUID.randomUUID();
            Staff hijackerStaff = new Staff();
            hijackerStaff.setId(UUID.randomUUID());
            hijackerStaff.setHospital(hospital);
            hijackerStaff.setUser(new com.example.hms.model.User());
            hijackerStaff.getUser().setId(hijacker);
            // As in the re-test: requested with a preferred consultant, still REQUESTED.
            Consultation consultation = buildConsultation(ConsultationStatus.REQUESTED);
            when(consultationRepository.findById(consultationId)).thenReturn(Optional.of(consultation));
            when(roleValidator.getCurrentUserId()).thenReturn(hijacker);
            org.mockito.Mockito.lenient().when(staffRepository.findByUserIdAndHospitalId(hijacker, hospitalId)).thenReturn(Optional.of(hijackerStaff));
            ConsultationUpdateDTO update = new ConsultationUpdateDTO();
            update.setConsultantId(hijackerStaff.getId());
            ConsultationUpdateDTO answer = new ConsultationUpdateDTO();
            answer.setRecommendations("mine now");

            for (Runnable call : List.<Runnable>of(
                    () -> service.assignConsultation(consultationId, hijacker, hijacker, null),
                    () -> service.reassignConsultation(consultationId, hijacker, hijacker, "taking it"),
                    () -> service.updateConsultation(consultationId, update),
                    () -> service.updateConsultation(consultationId, answer),
                    () -> service.scheduleConsultation(consultationId, LocalDateTime.now().plusDays(1), null))) {
                assertThatThrownBy(call::run).isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
            }
            assertThat(consultation.getConsultant()).isEqualTo(consultant);
            assertThat(consultation.getStatus()).isEqualTo(ConsultationStatus.REQUESTED);
            verify(consultationRepository, never()).save(any());
        }

        @Test
        @DisplayName("D735 replay: an uninvolved doctor acknowledges an unassigned REQUESTED consult and is refused")
        void uninvolvedDoctorCannotAcknowledgeUnassigned() {
            UUID hijacker = UUID.randomUUID();
            Staff hijackerStaff = new Staff();
            hijackerStaff.setId(UUID.randomUUID());
            hijackerStaff.setHospital(hospital);
            hijackerStaff.setUser(new com.example.hms.model.User());
            hijackerStaff.getUser().setId(hijacker);
            Consultation consultation = buildConsultation(ConsultationStatus.REQUESTED);
            consultation.setConsultant(null);
            when(consultationRepository.findById(consultationId)).thenReturn(Optional.of(consultation));
            when(roleValidator.getCurrentUserId()).thenReturn(hijacker);
            org.mockito.Mockito.lenient().when(staffRepository.findByUserIdAndHospitalId(hijacker, hospitalId)).thenReturn(Optional.of(hijackerStaff));
            org.mockito.Mockito.lenient().when(roleValidator.isDoctor(hijacker, hospitalId)).thenReturn(true);

            assertThatThrownBy(() -> service.acknowledgeConsultation(consultationId, hijacker))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
            assertThat(consultation.getConsultant()).isNull();
            assertThat(consultation.getStatus()).isEqualTo(ConsultationStatus.REQUESTED);
            verify(consultationRepository, never()).save(any());
        }

        @Test
        @DisplayName("D735: the current consultant can neither /assign nor reassign (to himself or another doctor); the requester can, a hospital admin cannot")
        void onlyCoordinatorsAssign() {
            Consultation consultation = buildConsultation(ConsultationStatus.REQUESTED);
            when(consultationRepository.findById(consultationId)).thenReturn(Optional.of(consultation));
            when(staffRepository.findById(consultantId)).thenReturn(Optional.of(consultant));
            when(consultationRepository.save(any(Consultation.class))).thenAnswer(inv -> inv.getArgument(0));

            // default caller = the consultant
            assertThatThrownBy(() -> service.assignConsultation(consultationId, consultantId, consultant.getUser().getId(), null))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
            assertThatThrownBy(() -> service.reassignConsultation(consultationId, consultantId, consultant.getUser().getId(), "me"))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
            Staff colleague = new Staff();
            colleague.setId(UUID.randomUUID());
            colleague.setHospital(hospital);
            colleague.setUser(new com.example.hms.model.User());
            colleague.getUser().setId(UUID.randomUUID());
            org.mockito.Mockito.lenient().when(staffRepository.findById(colleague.getId())).thenReturn(Optional.of(colleague));
            // D749: the consultant handing over is covered by the currentConsultantHandsOver test,
            // another doctor who is neither requester nor consultant is refused.
            UUID otherDoctor = UUID.randomUUID();
            when(roleValidator.getCurrentUserId()).thenReturn(otherDoctor);
            assertThatThrownBy(() -> service.reassignConsultation(consultationId, colleague.getId(), otherDoctor, "handover"))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
            assertThat(consultation.getConsultant()).isEqualTo(consultant);

            when(roleValidator.getCurrentUserId()).thenReturn(staff.getUser().getId());
            assertThat(service.assignConsultation(consultationId, consultantId, staff.getUser().getId(), null).getStatus())
                .isEqualTo(ConsultationStatus.ASSIGNED);

            // QA D749: a hospital admin is not a coordinator (decision D5).
            UUID admin = UUID.randomUUID();
            when(roleValidator.getCurrentUserId()).thenReturn(admin);
            org.mockito.Mockito.lenient().when(roleValidator.isHospitalAdmin(admin, hospitalId)).thenReturn(true);
            assertThatThrownBy(() -> service.reassignConsultation(consultationId, consultantId, admin, "cover"))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        }

        @Test
        @DisplayName("D749: the current consultant hands over to another doctor with a reason; not to himself, not without a reason; a bystander never")
        void currentConsultantHandsOver() {
            Consultation consultation = buildConsultation(ConsultationStatus.ASSIGNED);
            when(consultationRepository.findById(consultationId)).thenReturn(Optional.of(consultation));
            org.mockito.Mockito.lenient().when(staffRepository.findById(consultantId)).thenReturn(Optional.of(consultant));
            org.mockito.Mockito.lenient().when(consultationRepository.save(any(Consultation.class))).thenAnswer(inv -> inv.getArgument(0));
            Staff colleague = new Staff();
            colleague.setId(UUID.randomUUID());
            colleague.setHospital(hospital);
            colleague.setUser(new com.example.hms.model.User());
            colleague.getUser().setId(UUID.randomUUID());
            when(staffRepository.findById(colleague.getId())).thenReturn(Optional.of(colleague));
            org.mockito.Mockito.lenient().when(assignmentRepository.findFirstByUser_IdAndHospital_IdAndActiveTrue(colleague.getUser().getId(), hospitalId))
                .thenReturn(Optional.of(new com.example.hms.model.UserRoleHospitalAssignment()));
            org.mockito.Mockito.lenient().when(roleValidator.isDoctor(colleague.getUser().getId(), hospitalId)).thenReturn(true);

            UUID me = consultant.getUser().getId();
            when(roleValidator.getCurrentUserId()).thenReturn(me);
            assertThatThrownBy(() -> service.reassignConsultation(consultationId, consultantId, me, "me again"))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
            assertThatThrownBy(() -> service.reassignConsultation(consultationId, colleague.getId(), me, "  "))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);

            UUID bystander = UUID.randomUUID();
            when(roleValidator.getCurrentUserId()).thenReturn(bystander);
            assertThatThrownBy(() -> service.reassignConsultation(consultationId, colleague.getId(), bystander, "cover"))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
            assertThat(consultation.getConsultant()).isEqualTo(consultant);

            when(roleValidator.getCurrentUserId()).thenReturn(me);
            assertThat(service.reassignConsultation(consultationId, colleague.getId(), me, "going on leave").getStatus())
                .isEqualTo(ConsultationStatus.ASSIGNED);
            assertThat(consultation.getConsultant()).isEqualTo(colleague);
        }

        @Test
        @DisplayName("D716: a nurse who did not request the consult cannot cancel it")
        void otherNurseCannotCancel() {
            Consultation consultation = buildConsultation(ConsultationStatus.REQUESTED);
            when(consultationRepository.findById(consultationId)).thenReturn(Optional.of(consultation));
            when(roleValidator.getCurrentUserId()).thenReturn(UUID.randomUUID());

            assertThatThrownBy(() -> service.cancelConsultation(consultationId, "not needed"))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
            assertThat(consultation.getStatus()).isEqualTo(ConsultationStatus.REQUESTED);
            verify(consultationRepository, never()).save(any());
        }

        @Test
        @DisplayName("D716: the requester may cancel, and so may a verified super-admin")
        void requesterAndSuperAdminMayCancel() {
            Consultation consultation = buildConsultation(ConsultationStatus.REQUESTED);
            when(consultationRepository.findById(consultationId)).thenReturn(Optional.of(consultation));
            when(scopeResolver.isVerifiedSuperAdmin()).thenReturn(true);
            when(consultationRepository.save(any(Consultation.class))).thenAnswer(inv -> inv.getArgument(0));

            assertThat(service.cancelConsultation(consultationId, "duplicate").getStatus()).isEqualTo(ConsultationStatus.CANCELLED);
        }

        private void signedInWith(String... authorities) {
            org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
                new org.springframework.security.authentication.TestingAuthenticationToken("reader", "n/a", authorities));
        }

        @Test
        @DisplayName("review of #1955: each row says what its reader may do, by the endpoints' own rules")
        void theRowSaysWhatItsReaderMayDo() {
            Consultation consultation = buildConsultation(ConsultationStatus.ASSIGNED);
            when(consultationRepository.findById(consultationId)).thenReturn(Optional.of(consultation));
            try {
                // A doctor who neither asked nor answers: nothing.
                signedInWith("ROLE_DOCTOR");
                when(roleValidator.getCurrentUserId()).thenReturn(UUID.randomUUID());
                var bystander = service.getConsultation(consultationId);
                assertThat(bystander.getViewerMayAssign()).isFalse();
                assertThat(bystander.getViewerMaySchedule()).isFalse();
                assertThat(bystander.getViewerIsConsultant()).isFalse();

                // F3: a nurse who requested it chooses the consultant; scheduling asks for a doctor.
                signedInWith("ROLE_NURSE");
                when(roleValidator.getCurrentUserId()).thenReturn(staff.getUser().getId());
                var nurseRequester = service.getConsultation(consultationId);
                assertThat(nurseRequester.getViewerMayAssign()).isTrue();
                assertThat(nurseRequester.getViewerMaySchedule()).isFalse();
                signedInWith("ROLE_DOCTOR");
                assertThat(service.getConsultation(consultationId).getViewerMaySchedule()).isTrue();

                // The assigned consultant: the consultant's steps and the date, not the choice of consultant.
                when(roleValidator.getCurrentUserId()).thenReturn(consultant.getUser().getId());
                var answering = service.getConsultation(consultationId);
                assertThat(answering.getViewerIsConsultant()).isTrue();
                assertThat(answering.getViewerMaySchedule()).isTrue();
                assertThat(answering.getViewerMayAssign()).isFalse();

                // High finding: a verified super-admin who holds a clinical role coordinates any request...
                when(roleValidator.getCurrentUserId()).thenReturn(UUID.randomUUID());
                when(scopeResolver.isVerifiedSuperAdmin()).thenReturn(true);
                signedInWith("ROLE_SUPER_ADMIN", "ROLE_DOCTOR");
                // The doctor role is the super-admin's own assignment, not one the super-admin rule lends.
                com.example.hms.security.context.HospitalContextHolder.setContext(
                    com.example.hms.security.context.HospitalContext.builder().superAdmin(true)
                        .assignedRoles(java.util.Set.of("ROLE_SUPER_ADMIN", "ROLE_DOCTOR")).build());
                var superAdminDoctor = service.getConsultation(consultationId);
                assertThat(superAdminDoctor.getViewerMayAssign()).isTrue();
                assertThat(superAdminDoctor.getViewerMaySchedule()).isTrue();
                assertThat(superAdminDoctor.getViewerIsConsultant()).isFalse();
                // ...and one with no clinical role is refused by the endpoints, so is offered nothing.
                signedInWith("ROLE_SUPER_ADMIN", "ROLE_DOCTOR");
                com.example.hms.security.context.HospitalContextHolder.setContext(
                    com.example.hms.security.context.HospitalContext.builder().superAdmin(true)
                        .assignedRoles(java.util.Set.of("ROLE_SUPER_ADMIN")).build());
                var superAdminOnly = service.getConsultation(consultationId);
                assertThat(superAdminOnly.getViewerMayAssign()).isFalse();
                assertThat(superAdminOnly.getViewerMaySchedule()).isFalse();
            } finally {
                org.springframework.security.core.context.SecurityContextHolder.clearContext();
                com.example.hms.security.context.HospitalContextHolder.clear();
            }
        }
    }
    @Test
    void recentOversight_appliesVerifiedHospitalPinBeforePageLimit() {
        var hospitalId = java.util.UUID.randomUUID();
        var pageable = org.springframework.data.domain.PageRequest.of(0, 3);
        com.example.hms.security.context.HospitalContextHolder.setContext(
            com.example.hms.security.context.HospitalContext.builder()
                .superAdmin(true).headerOverridden(true).activeHospitalId(hospitalId).build());
        try {
            org.mockito.Mockito.when(consultationRepository.findByHospital_Id(hospitalId, pageable))
                .thenReturn(org.springframework.data.domain.Page.empty());
            service.getRecentForSuperAdmin(pageable);
            org.mockito.Mockito.verify(consultationRepository).findByHospital_Id(hospitalId, pageable);
            org.mockito.Mockito.verify(consultationRepository, org.mockito.Mockito.never()).findAll(pageable);
        } finally {
            com.example.hms.security.context.HospitalContextHolder.clear();
        }
    }

}

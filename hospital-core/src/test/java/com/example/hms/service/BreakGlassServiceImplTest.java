package com.example.hms.service;

import com.example.hms.enums.FacilityType;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.exception.UnauthorizedAccessException;
import com.example.hms.model.BreakGlassSession;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.User;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.payload.dto.BreakGlassDeclareRequestDTO;
import com.example.hms.payload.dto.BreakGlassRevokeRequestDTO;
import com.example.hms.payload.dto.BreakGlassSessionResponseDTO;
import com.example.hms.repository.BreakGlassSessionRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.security.provider.ClinicalHospitals;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link BreakGlassServiceImpl}.
 *
 * <p>The service does role-gating and audit emission, both of which are easy
 * to mis-wire. These tests pin the behaviour at the boundary the controller
 * relies on: a non-privileged user cannot declare; a declared session emits a
 * BREAK_GLASS_ACCESS audit; consumeIfLive increments the audit count and
 * emits an audit event; revoke is restricted to the owner / hospital admin.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("BreakGlassServiceImpl")
class BreakGlassServiceImplTest {

    @Mock private BreakGlassSessionRepository sessionRepository;
    @Mock private UserRepository userRepository;
    @Mock private PatientRepository patientRepository;
    @Mock private HospitalRepository hospitalRepository;
    @Mock private UserRoleHospitalAssignmentRepository assignmentRepository;
    @Mock private AuditEventLogService auditService;
    @Mock private BreakGlassPatientNotifier patientNotifier;

    /** Real system clock — the production bean is Clock.systemDefaultZone() (TimeConfig). */
    @Spy private Clock clock = Clock.systemDefaultZone();

    @InjectMocks private BreakGlassServiceImpl service;

    private User caller;
    private Hospital hospital;
    private Patient patient;
    private UUID hospitalId;
    private UUID patientId;
    private UUID userId;

    @BeforeEach
    void setUp() {
        // findClinicalById answers as the database does: the stubbed row, when it is a hospital.
        lenient().when(hospitalRepository.findClinicalById(any()))
            .thenAnswer(invocation -> hospitalRepository.findById(invocation.getArgument(0))
                .filter(ClinicalHospitals::isClinical));
        userId = UUID.randomUUID();
        hospitalId = UUID.randomUUID();
        patientId = UUID.randomUUID();
        // D624: the caller's patient search finds the patient unless a test says otherwise.
        lenient().when(patientRepository.isFindableByPatientSearch(patientId)).thenReturn(true);

        caller = new User();
        caller.setId(userId);
        caller.setUsername("dr.alice");

        hospital = Hospital.builder().name("City Clinic").build();
        hospital.setId(hospitalId);

        patient = new Patient();
        patient.setId(patientId);

        // Authenticate as dr.alice
        SecurityContextHolder.getContext().setAuthentication(
            new TestingAuthenticationToken("dr.alice", "n/a"));
    }

    @AfterEach
    void clearAuth() {
        SecurityContextHolder.clearContext();
    }

    // -------------------------------------------------------------------- declare

    @Nested
    @DisplayName("declare")
    class Declare {
        @Test
        @DisplayName("creates session, applies default 240 min TTL, emits audit")
        void declareSuccess() {
            stubAuthenticatedDoctor();

            when(sessionRepository.save(any(BreakGlassSession.class)))
                .thenAnswer(inv -> {
                    BreakGlassSession bg = inv.getArgument(0);
                    bg.setId(UUID.randomUUID());
                    return bg;
                });

            BreakGlassDeclareRequestDTO req = BreakGlassDeclareRequestDTO.builder()
                .patientId(patientId)
                .hospitalId(hospitalId)
                .reason("Unconscious trauma patient, no family reachable.")
                .build();

            BreakGlassSessionResponseDTO out = service.declare(req);

            ArgumentCaptor<BreakGlassSession> captor = ArgumentCaptor.forClass(BreakGlassSession.class);
            verify(sessionRepository).save(captor.capture());
            BreakGlassSession saved = captor.getValue();

            assertThat(saved.getReason()).startsWith("Unconscious");
            assertThat(saved.getUser().getId()).isEqualTo(userId);
            assertThat(saved.getPatient().getId()).isEqualTo(patientId);
            // Default TTL = 240 min
            assertThat(saved.getExpiresAt()).isAfter(LocalDateTime.now().plusMinutes(239));
            assertThat(saved.getExpiresAt()).isBefore(LocalDateTime.now().plusMinutes(241));
            assertThat(out.getReason()).startsWith("Unconscious");

            verify(auditService).logEvent(any());
        }

        @Test
        void refusesReasonsWithFewerThanTenNonWhitespaceCharacters() {
            stubAuthenticatedDoctor();
            for (String reason : List.of("ok", "          ", "123456789   ")) {
                var req = BreakGlassDeclareRequestDTO.builder().patientId(patientId)
                    .hospitalId(hospitalId).reason(reason).build();
                assertThatThrownBy(() -> service.declare(req))
                    .isInstanceOf(com.example.hms.exception.FieldBusinessException.class);
            }
            verify(sessionRepository, never()).save(any());
        }

        @Test
        @DisplayName("D409/D410: a patient unknown to the reader's hospital can be broken into, and is told")
        void declareForAPatientRegisteredElsewhere() {
            // The tenant-scoped findById is never asked: it answered 404 for
            // exactly the patient break-the-glass exists for.
            stubAuthenticatedDoctor();
            when(sessionRepository.save(any(BreakGlassSession.class)))
                .thenAnswer(inv -> {
                    BreakGlassSession bg = inv.getArgument(0);
                    bg.setId(UUID.randomUUID());
                    return bg;
                });
            BreakGlassDeclareRequestDTO req = BreakGlassDeclareRequestDTO.builder()
                .patientId(patientId)
                .hospitalId(hospitalId)
                .reason("Unconscious trauma patient, no family reachable.")
                .build();

            service.declare(req);

            verify(patientRepository).findByIdUnscoped(patientId);
            verify(patientRepository, never()).findById(any());
            verify(patientNotifier).notifyIfOptedOut(patient, hospital);
        }

        @Test
        @DisplayName("stamps the patient on the audit row so emergency access reaches the patient's own list")
        void declareStampsPatientOnAuditRow() {
            // THE REGRESSION. These rows carry entityType=BREAK_GLASS_SESSION
            // and resourceId=<session id>, and the patient portal's "who
            // viewed my records" list queried
            // (entityType='PATIENT', resourceId=patientId). So every
            // emergency override of a chart was invisible to the patient it
            // happened to -- the one category that list exists for -- with
            // nothing on the page saying it was partial. The old test here
            // only asserted logEvent was called at all, which is why the
            // payload could be wrong for as long as it was. Tier 2 item 39.
            stubAuthenticatedDoctor();
            when(sessionRepository.save(any(BreakGlassSession.class)))
                .thenAnswer(inv -> {
                    BreakGlassSession bg = inv.getArgument(0);
                    bg.setId(UUID.randomUUID());
                    return bg;
                });

            service.declare(BreakGlassDeclareRequestDTO.builder()
                .patientId(patientId)
                .hospitalId(hospitalId)
                .reason("Unconscious trauma patient, no family reachable.")
                .build());

            ArgumentCaptor<AuditEventRequestDTO> audit =
                ArgumentCaptor.forClass(AuditEventRequestDTO.class);
            verify(auditService).logEvent(audit.capture());

            assertThat(audit.getValue().getPatientId())
                .as("without this the row never reaches the patient's disclosure list")
                .isEqualTo(patientId);
            // The session key stays: it is still a session audit, and the
            // patient key is an addition rather than a replacement.
            assertThat(audit.getValue().getEntityType()).isEqualTo("BREAK_GLASS_SESSION");
        }

        @Test
        @DisplayName("QA D165: the audit row carries the actor's ACTIVE assignment at the session hospital")
        void declareLinksTheActingAssignment() {
            // Without it the audit service took the first user_roles link: a
            // doctor's break-glass at B was filed as ROLE_NURSE from an
            // inactive assignment at another hospital.
            stubAuthenticatedDoctor();
            when(sessionRepository.save(any(BreakGlassSession.class)))
                .thenAnswer(inv -> {
                    BreakGlassSession bg = inv.getArgument(0);
                    bg.setId(UUID.randomUUID());
                    return bg;
                });
            com.example.hms.model.UserRoleHospitalAssignment doctorHere = new com.example.hms.model.UserRoleHospitalAssignment();
            doctorHere.setId(UUID.randomUUID());
            when(assignmentRepository.findAllByUser_IdAndHospital_IdAndActiveTrue(userId, hospitalId))
                .thenReturn(java.util.List.of(doctorHere));

            service.declare(BreakGlassDeclareRequestDTO.builder()
                .patientId(patientId)
                .hospitalId(hospitalId)
                .reason("Unconscious trauma patient, no family reachable.")
                .build());

            ArgumentCaptor<AuditEventRequestDTO> audit =
                ArgumentCaptor.forClass(AuditEventRequestDTO.class);
            verify(auditService).logEvent(audit.capture());
            assertThat(audit.getValue().getAssignmentId()).isEqualTo(doctorHere.getId());
        }

        @Test
        @DisplayName("QA D186: rejects a TTL above the 240-min ceiling instead of silently capping it")
        void declareRejectsHighTtl() {
            stubAuthenticatedDoctor();

            BreakGlassDeclareRequestDTO req = BreakGlassDeclareRequestDTO.builder()
                .patientId(patientId)
                .hospitalId(hospitalId)
                .reason("Override needed for trauma chart.")
                .ttlMinutes(9999)
                .build();

            assertThatThrownBy(() -> service.declare(req))
                .isInstanceOf(BusinessException.class);

            verify(sessionRepository, never()).save(any());
        }

        @Test
        @DisplayName("rejects TTL below the 15-minute floor")
        void declareRejectsLowTtl() {
            stubAuthenticatedDoctor();

            BreakGlassDeclareRequestDTO req = BreakGlassDeclareRequestDTO.builder()
                .patientId(patientId)
                .hospitalId(hospitalId)
                .reason("Override needed for trauma chart.")
                .ttlMinutes(5)
                .build();

            assertThatThrownBy(() -> service.declare(req))
                .isInstanceOf(BusinessException.class);

            verify(sessionRepository, never()).save(any());
        }

        @Test
        @DisplayName("rejects callers without a privileged role at the hospital")
        void declareRejectsUnprivileged() {
            when(userRepository.findByUsernameIgnoreCase("dr.alice")).thenReturn(Optional.of(caller));
            when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
            when(assignmentRepository.findFirstByUserIdAndRole_CodeIgnoreCaseAndActiveTrue(userId, "ROLE_SUPER_ADMIN"))
                .thenReturn(Optional.empty());
            when(assignmentRepository.existsActiveByUserAndHospitalAndAnyRoleCode(eq(userId), eq(hospitalId), any()))
                .thenReturn(false);

            BreakGlassDeclareRequestDTO req = BreakGlassDeclareRequestDTO.builder()
                .patientId(patientId)
                .hospitalId(hospitalId)
                .reason("Trying to override.")
                .build();

            assertThatThrownBy(() -> service.declare(req))
                .isInstanceOf(UnauthorizedAccessException.class);

            verify(sessionRepository, never()).save(any());
        }

        @Test
        @DisplayName("an unprivileged caller gets the same 403 for an existing and an unknown patient id")
        void declareUnprivilegedCannotProbePatientIds() {
            when(userRepository.findByUsernameIgnoreCase("dr.alice")).thenReturn(Optional.of(caller));
            when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
            when(assignmentRepository.findFirstByUserIdAndRole_CodeIgnoreCaseAndActiveTrue(userId, "ROLE_SUPER_ADMIN"))
                .thenReturn(Optional.empty());
            when(assignmentRepository.existsActiveByUserAndHospitalAndAnyRoleCode(eq(userId), eq(hospitalId), any()))
                .thenReturn(false);

            for (UUID probe : List.of(patientId, UUID.randomUUID())) {
                BreakGlassDeclareRequestDTO req = BreakGlassDeclareRequestDTO.builder()
                    .patientId(probe).hospitalId(hospitalId).reason("Probing.").build();
                assertThatThrownBy(() -> service.declare(req))
                    .isInstanceOf(UnauthorizedAccessException.class);
            }
            verify(patientRepository, never()).findByIdUnscoped(any());
            verify(sessionRepository, never()).save(any());
        }

        @Test
        @DisplayName("QA D624: DOCTOR_B on a patient outside search scope gets exactly the 403 of a random id")
        void declareForPatientOutsideSearchScopeAnswersAsUnknown() {
            stubAuthenticatedDoctor();
            UUID outOfScope = UUID.randomUUID();
            UUID randomId = UUID.randomUUID();
            Patient a1 = new Patient();
            a1.setId(outOfScope);
            lenient().when(patientRepository.findByIdUnscoped(outOfScope)).thenReturn(Optional.of(a1));
            lenient().when(patientRepository.findByIdUnscoped(randomId)).thenReturn(Optional.empty());
            when(patientRepository.isFindableByPatientSearch(outOfScope)).thenReturn(false);
            when(patientRepository.isFindableByPatientSearch(randomId)).thenReturn(false);

            List<Throwable> answers = new java.util.ArrayList<>();
            for (UUID probe : List.of(outOfScope, randomId)) {
                BreakGlassDeclareRequestDTO req = BreakGlassDeclareRequestDTO.builder()
                    .patientId(probe).hospitalId(hospitalId).reason("Unconscious in the ED.").build();
                Throwable t = org.assertj.core.api.Assertions.catchThrowable(() -> service.declare(req));
                assertThat(t).isInstanceOf(UnauthorizedAccessException.class);
                answers.add(t);
            }
            UnauthorizedAccessException known = (UnauthorizedAccessException) answers.get(0);
            UnauthorizedAccessException unknown = (UnauthorizedAccessException) answers.get(1);
            assertThat(known.getMessage()).isEqualTo("breakGlass.patient.outOfScope").isEqualTo(unknown.getMessage());
            assertThat(known.getArgs()).isEmpty();
            assertThat(unknown.getArgs()).isEmpty();
            verify(patientRepository, never()).findByIdUnscoped(any());
            verify(sessionRepository, never()).save(any());
            verify(patientNotifier, never()).notifyIfOptedOut(any(), any());
        }

        @Test
        @DisplayName("a provider facility answers exactly as an unknown hospital, and no session is saved")
        void declareAtAProviderIsRefusedAsUnknown() {
            when(userRepository.findByUsernameIgnoreCase("dr.alice")).thenReturn(Optional.of(caller));
            hospital.setFacilityType(FacilityType.PHARMACY);
            when(hospitalRepository.findById(hospitalId)).thenReturn(Optional.of(hospital));

            BreakGlassDeclareRequestDTO req = BreakGlassDeclareRequestDTO.builder()
                .patientId(patientId)
                .hospitalId(hospitalId)
                .reason("Override needed for trauma chart.")
                .build();

            assertThatThrownBy(() -> service.declare(req))
                .isInstanceOf(ResourceNotFoundException.class);
            verify(sessionRepository, never()).save(any());
            verify(patientRepository, never()).findByIdUnscoped(any());
        }

        @Test
        @DisplayName("404s when hospital is unknown")
        void declareUnknownHospital() {
            when(userRepository.findByUsernameIgnoreCase("dr.alice")).thenReturn(Optional.of(caller));
            when(hospitalRepository.findById(hospitalId)).thenReturn(Optional.empty());

            BreakGlassDeclareRequestDTO req = BreakGlassDeclareRequestDTO.builder()
                .patientId(patientId)
                .hospitalId(hospitalId)
                .reason("Override needed for trauma chart.")
                .build();

            assertThatThrownBy(() -> service.declare(req))
                .isInstanceOf(ResourceNotFoundException.class);
        }
    }

    // -------------------------------------------------------------------- revoke

    @Nested
    @DisplayName("revoke")
    class Revoke {
        @Test
        @DisplayName("declaring user can revoke their own session")
        void ownerRevokes() {
            BreakGlassSession session = liveSession();
            when(sessionRepository.findById(session.getId())).thenReturn(Optional.of(session));
            when(userRepository.findByUsernameIgnoreCase("dr.alice")).thenReturn(Optional.of(caller));
            when(sessionRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

            BreakGlassSessionResponseDTO out = service.revoke(session.getId(),
                BreakGlassRevokeRequestDTO.builder().reason("Patient regained consciousness.").build());

            assertThat(out.getRevokedAt()).isNotNull();
            verify(auditService).logEvent(any());
        }

        @Test
        @DisplayName("non-owner without admin role is rejected")
        void nonOwnerNonAdminRejected() {
            BreakGlassSession session = liveSession();
            // Different declaring user
            User other = new User();
            other.setId(UUID.randomUUID());
            other.setUsername("dr.bob");
            session.setUser(other);

            when(sessionRepository.findById(session.getId())).thenReturn(Optional.of(session));
            when(userRepository.findByUsernameIgnoreCase("dr.alice")).thenReturn(Optional.of(caller));
            when(assignmentRepository.findFirstByUserIdAndRole_CodeIgnoreCaseAndActiveTrue(userId, "ROLE_SUPER_ADMIN"))
                .thenReturn(Optional.empty());
            when(assignmentRepository.existsActiveByUserAndHospitalAndAnyRoleCode(
                eq(userId), eq(hospitalId), any())).thenReturn(false);

            UUID sessionId = session.getId();
            assertThatThrownBy(() -> service.revoke(sessionId, null))
                .isInstanceOf(UnauthorizedAccessException.class);
        }

        @Test
        @DisplayName("re-revoking an already-closed session is a no-op (idempotent)")
        void reRevokeIdempotent() {
            BreakGlassSession session = liveSession();
            session.setRevokedAt(LocalDateTime.now().minusMinutes(5));
            when(sessionRepository.findById(session.getId())).thenReturn(Optional.of(session));
            when(userRepository.findByUsernameIgnoreCase("dr.alice")).thenReturn(Optional.of(caller));

            service.revoke(session.getId(), null);

            verify(sessionRepository, never()).save(any());
        }
    }

    // -------------------------------------------------------------------- consumeIfLive

    @Nested
    @DisplayName("consumeIfLive")
    class Consume {
        @Test
        @DisplayName("uses an atomic UPDATE for the audit counter; emits audit on success")
        void consumesLiveSession() {
            BreakGlassSession session = liveSession();
            when(sessionRepository.findLiveForUserAndPatient(eq(userId), eq(patientId), any()))
                .thenReturn(List.of(session));
            when(sessionRepository.incrementAuditCount(session.getId())).thenReturn(1);

            Optional<BreakGlassSessionResponseDTO> out =
                service.consumeIfLive(patientId, userId, "Reading allergies");

            assertThat(out).isPresent();
            // DTO reflects the atomic +1
            assertThat(out.get().getAuditCount()).isEqualTo(1);
            // Crucially, the service must NOT fall back to save-the-entity (race-prone)
            verify(sessionRepository, never()).save(any());
            verify(sessionRepository).incrementAuditCount(session.getId());
            verify(auditService, times(1)).logEvent(any());
        }

        @Test
        @DisplayName("returns empty without side effects when no live session exists")
        void noSession() {
            when(sessionRepository.findLiveForUserAndPatient(eq(userId), eq(patientId), any()))
                .thenReturn(List.of());

            Optional<BreakGlassSessionResponseDTO> out =
                service.consumeIfLive(patientId, userId, "Reading allergies");

            assertThat(out).isEmpty();
            verify(sessionRepository, never()).incrementAuditCount(any());
            verify(auditService, never()).logEvent(any());
        }

        @Test
        @DisplayName("returns empty when patientId is null (defensive guard)")
        void nullPatientShortCircuits() {
            assertThat(service.consumeIfLive(null, userId, "x")).isEmpty();
            verify(sessionRepository, never()).findLiveForUserAndPatient(any(), any(), any());
        }

        @Test
        @DisplayName("falls back to current security context when sessionUserId is null")
        void nullUserIdResolvesFromSecurityContext() {
            when(userRepository.findByUsernameIgnoreCase("dr.alice")).thenReturn(Optional.of(caller));
            when(sessionRepository.findLiveForUserAndPatient(eq(userId), eq(patientId), any()))
                .thenReturn(List.of(liveSession()));
            when(sessionRepository.incrementAuditCount(any())).thenReturn(1);

            Optional<BreakGlassSessionResponseDTO> out =
                service.consumeIfLive(patientId, null, "fallback");

            assertThat(out).isPresent();
        }

        @Test
        @DisplayName("returns empty when sessionUserId is null AND no security context")
        void nullUserIdNoSecurityContext() {
            SecurityContextHolder.clearContext();
            assertThat(service.consumeIfLive(patientId, null, "x")).isEmpty();
            verify(sessionRepository, never()).findLiveForUserAndPatient(any(), any(), any());
        }

        @Test
        @DisplayName("uses fallback purpose label when caller passes null")
        void nullPurposeUsesFallback() {
            BreakGlassSession session = liveSession();
            when(sessionRepository.findLiveForUserAndPatient(eq(userId), eq(patientId), any()))
                .thenReturn(List.of(session));
            when(sessionRepository.incrementAuditCount(any())).thenReturn(1);

            service.consumeIfLive(patientId, userId, null);

            verify(auditService).logEvent(any());
        }
    }

    // -------------------------------------------------------------------- QA D840 / D839

    @Nested
    @DisplayName("QA D840: consumeReadIfLive (the patient-read path)")
    class RecordRead {
        @Test
        @DisplayName("a read at the session's hospital counts and is audited")
        void countsAReadAtTheSessionsHospital() {
            BreakGlassSession session = liveSession();
            when(sessionRepository.findLiveForUserAndPatient(eq(userId), eq(patientId), any()))
                .thenReturn(List.of(session));
            when(sessionRepository.incrementAuditCount(session.getId())).thenReturn(1);

            Optional<BreakGlassSessionResponseDTO> out =
                service.consumeReadIfLive(patientId, userId, hospitalId, "GET /patients/{id}");

            assertThat(out).isPresent();
            assertThat(out.get().getAuditCount()).isEqualTo(1);
            verify(sessionRepository).incrementAuditCount(session.getId());
            verify(auditService).logEvent(org.mockito.ArgumentMatchers.argThat(e -> e.getEventType() == com.example.hms.enums.AuditEventType.BREAK_GLASS_ACCESS));
        }

        @Test
        @DisplayName("the count moves only in the UPDATE: the loaded row is not changed, so its flush cannot overwrite other reads")
        void leavesTheLoadedRowUntouched() {
            BreakGlassSession session = liveSession();
            session.setAuditCount(4);
            when(sessionRepository.findLiveForUserAndPatient(eq(userId), eq(patientId), any()))
                .thenReturn(List.of(session));
            when(sessionRepository.incrementAuditCount(session.getId())).thenReturn(1);

            BreakGlassSessionResponseDTO out =
                service.consumeReadIfLive(patientId, userId, hospitalId, "GET /encounters").orElseThrow();

            // A changed value here is a dirty entity: Hibernate would write
            // "4 + 1" at commit, whatever the counter had reached meanwhile.
            assertThat(session.getAuditCount()).isEqualTo(4);
            assertThat(out.getAuditCount()).isEqualTo(5);
            verify(sessionRepository, times(1)).incrementAuditCount(session.getId());
            verify(sessionRepository, never()).save(any());
        }

        @Test
        @DisplayName("a session declared at another hospital does not count a read made here")
        void ignoresASessionDeclaredElsewhere() {
            when(sessionRepository.findLiveForUserAndPatient(eq(userId), eq(patientId), any()))
                .thenReturn(List.of(liveSession()));

            assertThat(service.consumeReadIfLive(patientId, userId, UUID.randomUUID(), "GET /patients/{id}")).isEmpty();
            verify(sessionRepository, never()).incrementAuditCount(any());
            verify(auditService, never()).logEvent(any());
        }

        @Test
        @DisplayName("no user, no patient: nothing is looked up")
        void nullsShortCircuit() {
            assertThat(service.consumeReadIfLive(null, userId, hospitalId, "x")).isEmpty();
            assertThat(service.consumeReadIfLive(patientId, null, hospitalId, "x")).isEmpty();
            verify(sessionRepository, never()).findLiveForUserAndPatient(any(), any(), any());
        }
    }

    @Test
    @DisplayName("QA D839: the register names the patient (with the hospital's MRN) and the declarer, not ids")
    void theRegisterCarriesNamesNotIds() {
        caller.setFirstName("Kadi");
        caller.setLastName("Sanogo");
        patient.setFirstName("Salif");
        patient.setLastName("Kaboré");
        com.example.hms.model.PatientHospitalRegistration registration =
            new com.example.hms.model.PatientHospitalRegistration();
        registration.setHospital(hospital);
        registration.setPatient(patient);
        registration.setMrn("CNK4035");
        patient.setHospitalRegistrations(new java.util.HashSet<>(java.util.Set.of(registration)));
        BreakGlassSession session = liveSession();
        when(sessionRepository.findLiveForUserAndPatient(eq(userId), eq(patientId), any()))
            .thenReturn(List.of(session));
        when(sessionRepository.incrementAuditCount(session.getId())).thenReturn(1);

        BreakGlassSessionResponseDTO dto =
            service.consumeReadIfLive(patientId, userId, hospitalId, "GET /patients/{id}").orElseThrow();

        assertThat(dto.getPatientName()).isEqualTo("Salif Kaboré");
        assertThat(dto.getPatientMrn()).isEqualTo("CNK4035");
        assertThat(dto.getUserDisplayName()).isEqualTo("Kadi Sanogo");
    }

    // -------------------------------------------------------------------- list / find

    @Nested
    @DisplayName("listLiveForPatient / listForHospital / findLiveForCurrentUserAndPatient")
    class ListAndFind {
        @Test
        @DisplayName("listLiveForPatient returns only sessions whose hospital the caller works at")
        void listLiveForPatientFiltersByCallerHospital() {
            when(userRepository.findByUsernameIgnoreCase("dr.alice")).thenReturn(Optional.of(caller));
            when(assignmentRepository.findFirstByUserIdAndRole_CodeIgnoreCaseAndActiveTrue(userId, "ROLE_SUPER_ADMIN"))
                .thenReturn(Optional.empty());
            // Caller works at the session's hospital.
            when(assignmentRepository.existsActiveByUserAndHospitalAndAnyRoleCode(
                eq(userId), eq(hospitalId), eq(BreakGlassServiceImpl.DECLARE_ROLES))).thenReturn(true);
            // Build one session at the caller's hospital and one at a different hospital.
            BreakGlassSession s1 = liveSession();
            BreakGlassSession s2 = liveSession();
            Hospital otherHospital = Hospital.builder().name("Other").build();
            otherHospital.setId(UUID.randomUUID());
            s2.setHospital(otherHospital);
            when(sessionRepository.findLiveForPatient(eq(patientId), any()))
                .thenReturn(List.of(s1, s2));

            List<BreakGlassSessionResponseDTO> out = service.listLiveForPatient(patientId);

            assertThat(out)
                .hasSize(1)
                .first()
                .extracting(BreakGlassSessionResponseDTO::getHospitalId)
                .isEqualTo(hospitalId);
        }

        @Test
        @DisplayName("listLiveForPatient: SUPER_ADMIN sees every hospital's sessions")
        void listLiveForPatientSuperAdmin() {
            when(userRepository.findByUsernameIgnoreCase("dr.alice")).thenReturn(Optional.of(caller));
            when(assignmentRepository.findFirstByUserIdAndRole_CodeIgnoreCaseAndActiveTrue(userId, "ROLE_SUPER_ADMIN"))
                .thenReturn(Optional.of(new com.example.hms.model.UserRoleHospitalAssignment()));
            when(sessionRepository.findLiveForPatient(eq(patientId), any()))
                .thenReturn(List.of(liveSession(), liveSession()));

            assertThat(service.listLiveForPatient(patientId)).hasSize(2);
        }

        @Test
        @DisplayName("listForHospital rejects callers who are not admins of that hospital")
        void listForHospitalRejectsCrossHospitalAdmin() {
            when(userRepository.findByUsernameIgnoreCase("dr.alice")).thenReturn(Optional.of(caller));
            when(assignmentRepository.findFirstByUserIdAndRole_CodeIgnoreCaseAndActiveTrue(userId, "ROLE_SUPER_ADMIN"))
                .thenReturn(Optional.empty());
            when(assignmentRepository.existsActiveByUserAndHospitalAndAnyRoleCode(
                eq(userId), eq(hospitalId), eq(BreakGlassServiceImpl.ADMIN_REVOKE_ROLES))).thenReturn(false);

            // Extract the Pageable so the throwing lambda has only one
            // possibly-throwing invocation — keeps the failure attribution clean.
            org.springframework.data.domain.Pageable page =
                org.springframework.data.domain.PageRequest.of(0, 10);
            assertThatThrownBy(() -> service.listForHospital(hospitalId, page))
                .isInstanceOf(UnauthorizedAccessException.class);
            verify(sessionRepository, never())
                .findByHospitalIdOrderByStartedAtDesc(any(), any());
        }

        @Test
        @DisplayName("listForHospital paginates for an admin of the hospital")
        void listForHospital() {
            when(userRepository.findByUsernameIgnoreCase("dr.alice")).thenReturn(Optional.of(caller));
            when(assignmentRepository.findFirstByUserIdAndRole_CodeIgnoreCaseAndActiveTrue(userId, "ROLE_SUPER_ADMIN"))
                .thenReturn(Optional.empty());
            when(assignmentRepository.existsActiveByUserAndHospitalAndAnyRoleCode(
                eq(userId), eq(hospitalId), eq(BreakGlassServiceImpl.ADMIN_REVOKE_ROLES))).thenReturn(true);

            org.springframework.data.domain.Pageable page =
                org.springframework.data.domain.PageRequest.of(0, 10);
            when(sessionRepository.findByHospitalIdOrderByStartedAtDesc(hospitalId, page))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(liveSession())));

            org.springframework.data.domain.Page<BreakGlassSessionResponseDTO> out =
                service.listForHospital(hospitalId, page);

            assertThat(out.getContent()).hasSize(1);
        }

        @Test
        @DisplayName("findLiveForCurrentUserAndPatient returns empty when no security context")
        void findLiveNoAuth() {
            SecurityContextHolder.clearContext();
            assertThat(service.findLiveForCurrentUserAndPatient(patientId)).isEmpty();
            verify(sessionRepository, never()).findLiveForUserAndPatient(any(), any(), any());
        }

        @Test
        @DisplayName("findLiveForCurrentUserAndPatient returns the live session for the calling user")
        void findLiveWithAuth() {
            when(userRepository.findByUsernameIgnoreCase("dr.alice")).thenReturn(Optional.of(caller));
            when(sessionRepository.findLiveForUserAndPatient(eq(userId), eq(patientId), any()))
                .thenReturn(List.of(liveSession()));

            Optional<BreakGlassSessionResponseDTO> out = service.findLiveForCurrentUserAndPatient(patientId);

            assertThat(out).isPresent();
            assertThat(out.get().isLive()).isTrue();
        }

        @Test
        @DisplayName("findLiveForCurrentUserAndPatient returns empty when the user has no live session")
        void findLiveNoActiveSession() {
            when(userRepository.findByUsernameIgnoreCase("dr.alice")).thenReturn(Optional.of(caller));
            when(sessionRepository.findLiveForUserAndPatient(eq(userId), eq(patientId), any()))
                .thenReturn(List.of());

            assertThat(service.findLiveForCurrentUserAndPatient(patientId)).isEmpty();
        }
    }

    // -------------------------------------------------------------------- super admin

    @Nested
    @DisplayName("super-admin shortcut + auth boundaries")
    class SuperAdminAndAuth {
        @Test
        @DisplayName("SUPER_ADMIN can declare even without a hospital-scoped role")
        void superAdminBypassesHospitalRoleCheck() {
            when(userRepository.findByUsernameIgnoreCase("dr.alice")).thenReturn(Optional.of(caller));
            when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
            when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
            when(assignmentRepository.findFirstByUserIdAndRole_CodeIgnoreCaseAndActiveTrue(userId, "ROLE_SUPER_ADMIN"))
                .thenReturn(Optional.of(new com.example.hms.model.UserRoleHospitalAssignment()));
            when(sessionRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

            BreakGlassDeclareRequestDTO req = BreakGlassDeclareRequestDTO.builder()
                .patientId(patientId).hospitalId(hospitalId)
                .reason("Super-admin override.").build();

            assertThat(service.declare(req)).isNotNull();
            // existsActiveByUserAndHospitalAndAnyRoleCode must NOT be consulted
            verify(assignmentRepository, never())
                .existsActiveByUserAndHospitalAndAnyRoleCode(any(), any(), any());
        }

        @Test
        @DisplayName("declare throws Unauthorized when no security context is present")
        void declareWithoutAuth() {
            SecurityContextHolder.clearContext();
            BreakGlassDeclareRequestDTO req = BreakGlassDeclareRequestDTO.builder()
                .patientId(patientId).hospitalId(hospitalId)
                .reason("Trying without auth.").build();
            assertThatThrownBy(() -> service.declare(req))
                .isInstanceOf(UnauthorizedAccessException.class);
        }

        @Test
        @DisplayName("audit emission failure does not bubble out of the service")
        void auditFailureSwallowed() {
            stubAuthenticatedDoctor();
            when(sessionRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
            doThrow(new RuntimeException("audit DB down"))
                .when(auditService).logEvent(any());

            BreakGlassDeclareRequestDTO req = BreakGlassDeclareRequestDTO.builder()
                .patientId(patientId).hospitalId(hospitalId)
                .reason("Audit failure resilience test.").build();

            // Must not throw — declare should still succeed even if audit emission fails.
            assertThat(service.declare(req)).isNotNull();
        }
    }

    // -------------------------------------------------------------------- injected clock

    @Nested
    @DisplayName("injected clock")
    class InjectedClock {
        private final LocalDateTime now = LocalDateTime.of(2026, 3, 1, 10, 0);
        private BreakGlassServiceImpl fixedService;

        @BeforeEach
        void fixClock() {
            Clock fixed = Clock.fixed(now.atZone(ZoneId.systemDefault()).toInstant(), ZoneId.systemDefault());
            fixedService = new BreakGlassServiceImpl(sessionRepository, userRepository, patientRepository,
                hospitalRepository, assignmentRepository, auditService, fixed, null);
        }

        @Test
        @DisplayName("declare stamps startedAt and expiresAt from the injected clock")
        void declareWritesFromInjectedClock() {
            stubAuthenticatedDoctor();
            when(sessionRepository.save(any(BreakGlassSession.class))).thenAnswer(inv -> inv.getArgument(0));

            fixedService.declare(BreakGlassDeclareRequestDTO.builder()
                .patientId(patientId).hospitalId(hospitalId).reason("Unconscious, no family reachable.").build());

            ArgumentCaptor<BreakGlassSession> captor = ArgumentCaptor.forClass(BreakGlassSession.class);
            verify(sessionRepository).save(captor.capture());
            assertThat(captor.getValue().getStartedAt()).isEqualTo(now);
            assertThat(captor.getValue().getExpiresAt()).isEqualTo(now.plusMinutes(240));
        }

        @Test
        @DisplayName("D532: the declared session's stamps carry the server offset, so the browser countdown is exact")
        void declaredSessionStampsCarryOffset() throws Exception {
            ZoneId lagos = ZoneId.of("Africa/Lagos");
            BreakGlassServiceImpl lagosService = new BreakGlassServiceImpl(sessionRepository, userRepository,
                patientRepository, hospitalRepository, assignmentRepository, auditService,
                Clock.fixed(now.atZone(lagos).toInstant(), lagos), null);
            stubAuthenticatedDoctor();
            when(sessionRepository.save(any(BreakGlassSession.class))).thenAnswer(inv -> inv.getArgument(0));

            var out = lagosService.declare(BreakGlassDeclareRequestDTO.builder()
                .patientId(patientId).hospitalId(hospitalId).reason("Unconscious, no family reachable.").build());

            String json = tools.jackson.databind.json.JsonMapper.builder().build()
                .writeValueAsString(out);
            assertThat(json).contains("\"expiresAt\":\"2026-03-01T14:00:00+01:00\"")
                .contains("\"startedAt\":\"2026-03-01T10:00:00+01:00\"");
            assertThat(out.getExpiresAt().toInstant()).isEqualTo(now.plusMinutes(240).atZone(lagos).toInstant());
        }

        @Test
        @DisplayName("the live lookup reads at the injected now, and a session expiring exactly then is not live")
        void liveLookupReadsFromInjectedClock() {
            when(userRepository.findByUsernameIgnoreCase("dr.alice")).thenReturn(Optional.of(caller));
            BreakGlassSession expiringNow = liveSession();
            expiringNow.setExpiresAt(now);
            when(sessionRepository.findLiveForUserAndPatient(userId, patientId, now))
                .thenReturn(List.of(expiringNow));

            Optional<BreakGlassSessionResponseDTO> out = fixedService.findLiveForCurrentUserAndPatient(patientId);

            assertThat(out).isPresent();
            assertThat(out.get().isLive()).isFalse();

            expiringNow.setExpiresAt(now.plusNanos(1));
            assertThat(fixedService.findLiveForCurrentUserAndPatient(patientId).orElseThrow().isLive()).isTrue();
        }
    }

    // -------------------------------------------------------------------- helpers

    private void stubAuthenticatedDoctor() {
        when(userRepository.findByUsernameIgnoreCase("dr.alice")).thenReturn(Optional.of(caller));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        lenient().when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(assignmentRepository.findFirstByUserIdAndRole_CodeIgnoreCaseAndActiveTrue(userId, "ROLE_SUPER_ADMIN"))
            .thenReturn(Optional.empty());
        // Pin the role-code set so a regression that drops the ROLE_ prefix
        // (or a typo'd value) fails this test instead of silently authorising.
        when(assignmentRepository.existsActiveByUserAndHospitalAndAnyRoleCode(
            eq(userId), eq(hospitalId), eq(BreakGlassServiceImpl.DECLARE_ROLES))).thenReturn(true);
    }

    private BreakGlassSession liveSession() {
        BreakGlassSession s = BreakGlassSession.builder()
            .user(caller)
            .patient(patient)
            .hospital(hospital)
            .reason("Trauma override")
            .startedAt(LocalDateTime.now().minusMinutes(10))
            .expiresAt(LocalDateTime.now().plusMinutes(230))
            .auditCount(0)
            .build();
        s.setId(UUID.randomUUID());
        return s;
    }

    // ------------------------------------------------- acting at another hospital

    @Nested
    @DisplayName("an administrator of two hospitals acts on a session at the hospital it was declared at")
    class ActingAtAnotherHospital {

        private final UUID otherHospitalId = UUID.randomUUID();

        @AfterEach
        void clearScope() {
            com.example.hms.security.context.HospitalContextHolder.clear();
        }

        private void actingAt(UUID acting) {
            com.example.hms.security.context.HospitalContextHolder.setContext(
                com.example.hms.security.context.HospitalContext.builder()
                    .principalUserId(userId)
                    .permittedHospitalIds(java.util.Set.of(hospitalId, otherHospitalId))
                    .activeHospitalId(acting)
                    .headerOverridden(true)
                    .build());
        }

        private BreakGlassSession sessionOfAColleague() {
            User colleague = new User();
            colleague.setId(UUID.randomUUID());
            BreakGlassSession session = liveSession();
            session.setUser(colleague);
            return session;
        }

        private void administersTheSessionsHospital() {
            when(userRepository.findByUsernameIgnoreCase("dr.alice")).thenReturn(Optional.of(caller));
            lenient().when(assignmentRepository.findFirstByUserIdAndRole_CodeIgnoreCaseAndActiveTrue(userId, "ROLE_SUPER_ADMIN"))
                .thenReturn(Optional.empty());
            lenient().when(assignmentRepository.existsActiveByUserAndHospitalAndAnyRoleCode(
                eq(userId), eq(hospitalId), eq(BreakGlassServiceImpl.ADMIN_REVOKE_ROLES))).thenReturn(true);
        }

        @Test
        @DisplayName("acting at the other hospital: review, revoke and the register are refused, nothing is saved")
        void refusedWhileActingAtTheOtherHospital() {
            administersTheSessionsHospital();
            BreakGlassSession session = sessionOfAColleague();
            UUID sessionId = session.getId();
            when(sessionRepository.findById(sessionId)).thenReturn(Optional.of(session));
            actingAt(otherHospitalId);
            com.example.hms.payload.dto.BreakGlassReviewRequestDTO review =
                mock(com.example.hms.payload.dto.BreakGlassReviewRequestDTO.class);
            org.springframework.data.domain.Pageable page = org.springframework.data.domain.PageRequest.of(0, 10);

            assertThatThrownBy(() -> service.review(sessionId, review)).isInstanceOf(UnauthorizedAccessException.class);
            assertThatThrownBy(() -> service.revoke(sessionId, null)).isInstanceOf(UnauthorizedAccessException.class);
            assertThatThrownBy(() -> service.listForHospital(hospitalId, page))
                .isInstanceOf(UnauthorizedAccessException.class);
            verify(sessionRepository, never()).save(any());
            assertThat(session.getRevokedAt()).isNull();
        }

        @Test
        @DisplayName("acting at the session's hospital: the administrator revokes it")
        void allowedAtTheSessionsHospital() {
            administersTheSessionsHospital();
            BreakGlassSession session = sessionOfAColleague();
            when(sessionRepository.findById(session.getId())).thenReturn(Optional.of(session));
            actingAt(hospitalId);

            service.revoke(session.getId(), null);

            assertThat(session.getRevokedAt()).isNotNull();
        }
    }
}

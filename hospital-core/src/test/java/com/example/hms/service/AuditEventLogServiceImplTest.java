package com.example.hms.service;

import com.example.hms.enums.ActorType;
import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.mapper.AuditEventLogMapper;
import com.example.hms.model.AuditEventLog;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.payload.dto.AuditEventLogResponseDTO;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.repository.AuditEventLogRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * Tests for {@link AuditEventLogServiceImpl} proving that audit logging is
 * best-effort and non-fatal — exceptions are swallowed, never propagated.
 */
@ExtendWith(MockitoExtension.class)
class AuditEventLogServiceImplTest {

    @Mock private UserRepository userRepository;
    @Mock private AuditEventLogRepository auditRepository;
    @Mock private AuditEventLogMapper auditMapper;
    @Mock private UserRoleHospitalAssignmentRepository assignmentRepository;
    @Mock private ObjectMapper objectMapper;
    @Mock private PatientRepository patientRepository;
    @Mock private StaffRepository staffRepository;
    @Mock private org.springframework.transaction.PlatformTransactionManager transactionManager;

    @InjectMocks
    private AuditEventLogServiceImpl auditService;

    // ─── Helpers ──────────────────────────────────────────────────────

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = AuditEventType.class,
        names = {"LAB_RESULT_ACKNOWLEDGED", "LAB_CRITICAL_READ_BACK"})
    void criticalReadBackBySenderSurvivesStorageAndHistoricalDisplay(AuditEventType type) {
        var json = tools.jackson.databind.json.JsonMapper.builder().build();
        var mapper = new AuditEventLogMapper(
            new com.example.hms.security.audit.AuditSubjectNames(patientRepository, userRepository,
                assignmentRepository, mock(com.example.hms.repository.PatientProxyRepository.class)),
            mock(com.example.hms.repository.EncounterRepository.class));
        var payload = java.util.Map.of("criticalReadBack", true, "selfAcknowledged", true, "resultValue", "hidden");
        when(objectMapper.writeValueAsString(payload)).thenReturn(json.writeValueAsString(payload));
        when(auditRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(auditMapper.toDto(any())).thenAnswer(inv -> mapper.toDto(inv.getArgument(0)));

        var request = buildSystemBootstrapRequest();
        request.setEventType(type);
        request.setEntityType("LabResult");
        request.setDetails(payload);
        var response = auditService.logEvent(request);
        var saved = org.mockito.ArgumentCaptor.forClass(AuditEventLog.class);
        verify(auditRepository).save(saved.capture());
        var expected = json.readTree("{\"criticalReadBack\":true,\"selfAcknowledged\":true}");
        assertThat(json.readTree(saved.getValue().getDetails()).toString()).isEqualTo(expected.toString());
        assertThat(response.getDetails()).isEqualTo(saved.getValue().getDetails());

        saved.getValue().setDetails(json.writeValueAsString(payload));
        assertThat(mapper.toDto(saved.getValue()).getDetails()).isEqualTo(expected.toString());
    }

    private AuditEventRequestDTO buildSystemBootstrapRequest() {
        return AuditEventRequestDTO.builder()
                .userId(null)
                .userName("SYSTEM")
                .assignmentId(null)
                .eventType(AuditEventType.USER_BOOTSTRAP)
                .eventDescription("First system user bootstrap (Super Admin)")
                .details("Bootstrap user created: admin")
                .resourceId(UUID.randomUUID().toString())
                .entityType("USER")
                .status(AuditStatus.SUCCESS)
                .ipAddress(null)
                .build();
    }

    private AuditEventRequestDTO buildNormalRequest(UUID userId) {
        return AuditEventRequestDTO.builder()
                .userId(userId)
                .assignmentId(null)
                .eventType(AuditEventType.ROLE_ASSIGNED)
                .eventDescription("Test event")
                .details("Some details")
                .resourceId(UUID.randomUUID().toString())
                .entityType("USER")
                .status(AuditStatus.SUCCESS)
                .build();
    }

    // ─── QA D521 / D533: anchoring on the actor's assignment at the named hospital ───

    private UserRoleHospitalAssignment assignmentOf(User user, java.util.UUID hospitalId, String hospitalName) {
        com.example.hms.model.Hospital h = new com.example.hms.model.Hospital();
        h.setId(hospitalId);
        h.setName(hospitalName);
        UserRoleHospitalAssignment a = new UserRoleHospitalAssignment();
        a.setId(UUID.randomUUID());
        a.setUser(user);
        a.setHospital(h);
        return a;
    }

    @Test
    @DisplayName("an inherited hospital assignment must not replace the token's acting role")
    void filesExpandedTokenRoleWithExplicitOrResolvedAssignment() {
        User actor = new User();
        actor.setId(UUID.randomUUID());
        actor.setUsername("operator");
        UUID hospitalId = UUID.randomUUID();
        UserRoleHospitalAssignment row = assignmentOf(actor, hospitalId, "Hospital A");
        com.example.hms.model.Role doctor = new com.example.hms.model.Role();
        doctor.setCode("ROLE_DOCTOR");
        row.setRole(doctor);
        when(userRepository.findById(actor.getId())).thenReturn(Optional.of(actor));
        when(assignmentRepository.findById(row.getId())).thenReturn(Optional.of(row));
        when(assignmentRepository.findAllByUser_IdAndHospital_IdAndActiveTrue(actor.getId(), hospitalId))
            .thenReturn(List.of(row));
        when(auditRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(auditMapper.toDto(any())).thenReturn(new AuditEventLogResponseDTO());
        var authorities = com.example.hms.security.RoleExpansion.expand(List.of("ROLE_SUPER_ADMIN")).stream()
            .map(org.springframework.security.core.authority.SimpleGrantedAuthority::new).toList();
        var auth = new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
            new com.example.hms.security.CustomUserDetails(actor.getId(), "different-login-name", "", true, authorities),
            null, authorities);
        try {
            var jwt = org.springframework.security.oauth2.jwt.Jwt.withTokenValue("test")
                .header("alg", "none").subject("external-subject").build();
            var keycloak = new org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken(
                jwt, authorities, "operator@example.test");
            com.example.hms.security.context.HospitalContextHolder.setContext(
                com.example.hms.security.context.HospitalContext.builder().principalUserId(actor.getId())
                    .principalUsername(keycloak.getName()).build());
            for (var authentication : List.of(auth, keycloak)) {
                org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(authentication);
                // Break-glass passes an assignment; labour refusal passes only a hospital.
                for (UUID assignmentId : java.util.Arrays.asList(row.getId(), null)) {
                    auditService.logEvent(AuditEventRequestDTO.builder()
                        .userId(actor.getId()).assignmentId(assignmentId).hospitalId(hospitalId)
                        .eventType(AuditEventType.DATA_ACCESS).status(AuditStatus.SUCCESS).entityType("PATIENT").build());
                }
            }
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
            com.example.hms.security.context.HospitalContextHolder.clear();
        }
        var saved = org.mockito.ArgumentCaptor.forClass(AuditEventLog.class);
        verify(auditRepository, times(4)).save(saved.capture());
        assertThat(saved.getAllValues()).allSatisfy(event -> {
            assertThat(event.getRoleName()).isEqualTo("SUPER_ADMIN");
            assertThat(event.getAssignment()).isSameAs(row);
        });
    }

    @Test
    @DisplayName("D521: a ROLE_ASSIGNED row keyed on the assignee's assignment is re-anchored on the registrar's own")
    void d521_roleAssignedAnchorsOnTheRegistrarsAssignment() {
        User registrar = new User();
        registrar.setId(UUID.randomUUID());
        User assignee = new User();
        assignee.setId(UUID.randomUUID());
        UUID hospitalA = UUID.randomUUID();
        UserRoleHospitalAssignment assigneeRow = assignmentOf(assignee, hospitalA, "Hopital A");
        UserRoleHospitalAssignment registrarRow = assignmentOf(registrar, hospitalA, "Hopital A");
        when(userRepository.findById(registrar.getId())).thenReturn(Optional.of(registrar));
        when(assignmentRepository.findById(assigneeRow.getId())).thenReturn(Optional.of(assigneeRow));
        when(assignmentRepository.findAllByUser_IdAndHospital_IdAndActiveTrue(registrar.getId(), hospitalA))
            .thenReturn(java.util.List.of(registrarRow));
        when(auditRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(auditMapper.toDto(any())).thenReturn(new AuditEventLogResponseDTO());

        auditService.logEvent(AuditEventRequestDTO.builder()
            .userId(registrar.getId()).assignmentId(assigneeRow.getId()).hospitalId(hospitalA)
            .eventType(AuditEventType.ROLE_ASSIGNED).status(AuditStatus.SUCCESS).entityType("ASSIGNMENT").build());

        org.mockito.ArgumentCaptor<AuditEventLog> saved = org.mockito.ArgumentCaptor.forClass(AuditEventLog.class);
        verify(auditRepository).save(saved.capture());
        assertThat(saved.getValue().getAssignment()).isSameAs(registrarRow);
        assertThat(saved.getValue().getHospitalName()).isEqualTo("Hopital A");
    }

    @Test
    @DisplayName("D773: a ROLE_ASSIGNED row with no roleName is filed under the registrar's role, not the granted one")
    void d773_roleAssignedRowCarriesTheRegistrarsRole() {
        User registrar = new User();
        registrar.setId(UUID.randomUUID());
        User assignee = new User();
        assignee.setId(UUID.randomUUID());
        UUID hospitalA = UUID.randomUUID();
        UserRoleHospitalAssignment assigneeRow = assignmentOf(assignee, hospitalA, "Hopital A");
        com.example.hms.model.Role patient = new com.example.hms.model.Role();
        patient.setCode("ROLE_PATIENT");
        assigneeRow.setRole(patient);
        UserRoleHospitalAssignment registrarRow = assignmentOf(registrar, hospitalA, "Hopital A");
        com.example.hms.model.Role admin = new com.example.hms.model.Role();
        admin.setCode("ROLE_HOSPITAL_ADMIN");
        registrarRow.setRole(admin);
        when(userRepository.findById(registrar.getId())).thenReturn(Optional.of(registrar));
        when(assignmentRepository.findById(assigneeRow.getId())).thenReturn(Optional.of(assigneeRow));
        when(assignmentRepository.findAllByUser_IdAndHospital_IdAndActiveTrue(registrar.getId(), hospitalA))
            .thenReturn(java.util.List.of(registrarRow));
        when(auditRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(auditMapper.toDto(any())).thenReturn(new AuditEventLogResponseDTO());

        auditService.logEvent(AuditEventRequestDTO.builder()
            .userId(registrar.getId()).assignmentId(assigneeRow.getId()).hospitalId(hospitalA)
            .eventType(AuditEventType.ROLE_ASSIGNED).status(AuditStatus.SUCCESS).entityType("ASSIGNMENT").build());

        org.mockito.ArgumentCaptor<AuditEventLog> saved = org.mockito.ArgumentCaptor.forClass(AuditEventLog.class);
        verify(auditRepository).save(saved.capture());
        assertThat(saved.getValue().getRoleName()).isEqualTo("HOSPITAL_ADMIN");
    }

    @Test
    @DisplayName("D533: a CONSENT_UPDATE / PATIENT_EXPORT row naming only the hospital gets its anchor and name")
    void d533_hospitalIdAloneAnchorsAndNamesTheRow() {
        User receptionist = new User();
        receptionist.setId(UUID.randomUUID());
        UUID hospitalA = UUID.randomUUID();
        UserRoleHospitalAssignment row = assignmentOf(receptionist, hospitalA, "Hopital A");
        when(userRepository.findById(receptionist.getId())).thenReturn(Optional.of(receptionist));
        when(assignmentRepository.findAllByUser_IdAndHospital_IdAndActiveTrue(receptionist.getId(), hospitalA))
            .thenReturn(java.util.List.of(row));
        when(auditRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(auditMapper.toDto(any())).thenReturn(new AuditEventLogResponseDTO());

        auditService.logEvent(AuditEventRequestDTO.builder()
            .userId(receptionist.getId()).hospitalId(hospitalA)
            .eventType(AuditEventType.CONSENT_UPDATE).status(AuditStatus.SUCCESS)
            .entityType("PATIENT_RECORD_SHARING_OPTOUT").build());

        org.mockito.ArgumentCaptor<AuditEventLog> saved = org.mockito.ArgumentCaptor.forClass(AuditEventLog.class);
        verify(auditRepository).save(saved.capture());
        assertThat(saved.getValue().getAssignment()).isSameAs(row);
        assertThat(saved.getValue().getHospitalName()).isEqualTo("Hopital A");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void selfBookingWithoutAssignmentRequiresMatchingCommittedAppointment(boolean matches) {
        User actor = new User();
        actor.setId(UUID.randomUUID());
        UUID hospital = UUID.randomUUID();
        UUID patient = UUID.randomUUID();
        UUID booking = UUID.randomUUID();
        when(userRepository.findById(actor.getId())).thenReturn(Optional.of(actor));
        when(auditRepository.matchesSelfBooking(booking, hospital, patient, actor.getId())).thenReturn(matches);
        when(auditRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(auditMapper.toDto(any())).thenReturn(new AuditEventLogResponseDTO());

        auditService.logEvent(AuditEventRequestDTO.builder()
            .userId(actor.getId()).hospitalId(hospital).patientId(patient).resourceId(booking.toString())
            .eventType(AuditEventType.APPOINTMENT_CREATED).status(AuditStatus.SUCCESS)
            .entityType("APPOINTMENT").build());

        var saved = org.mockito.ArgumentCaptor.forClass(AuditEventLog.class);
        verify(auditRepository).save(saved.capture());
        assertThat(saved.getValue().getUser()).isSameAs(actor);
        assertThat(saved.getValue().getAssignment()).isNull();
        assertThat(saved.getValue().getHospitalId()).isEqualTo(matches ? hospital : null);
    }

    @Test
    @DisplayName("D533 path re-verified: without a hospital the row is written unanchored, as before")
    void d533_noHospitalStaysUnanchored() {
        User actor = new User();
        actor.setId(UUID.randomUUID());
        when(userRepository.findById(actor.getId())).thenReturn(Optional.of(actor));
        when(auditRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(auditMapper.toDto(any())).thenReturn(new AuditEventLogResponseDTO());

        auditService.logEvent(buildNormalRequest(actor.getId()));

        verify(assignmentRepository, never()).findAllByUser_IdAndHospital_IdAndActiveTrue(any(), any());
    }

    // ─── Non-fatal behaviour ──────────────────────────────────────────

    @Test
    @DisplayName("logEvent swallows repository exception and returns null")
    void logEvent_repositoryThrows_returnsNullAndDoesNotPropagate() {
        when(auditRepository.save(any())).thenThrow(new RuntimeException("DB connection lost"));

        AuditEventLogResponseDTO result = auditService.logEvent(buildSystemBootstrapRequest());

        assertThat(result).isNull();
    }

    @Test
    @DisplayName("logEvent never throws, even on unexpected runtime errors")
    void logEvent_neverThrows() {
        when(auditRepository.save(any())).thenThrow(new RuntimeException("Unexpected failure"));

        assertThatCode(() -> auditService.logEvent(buildSystemBootstrapRequest()))
                .doesNotThrowAnyException();
    }

    // ─── Null / missing user handling ─────────────────────────────────

    @Test
    @DisplayName("logEvent with null userId falls back to userName lookup gracefully")
    void logEvent_nullUserId_fallsBackToUserNameLookup() {
        AuditEventLog savedEntity = AuditEventLog.builder()
                .eventType(AuditEventType.USER_BOOTSTRAP)
                .eventDescription("test")
                .build();
        when(userRepository.findByUsername("SYSTEM")).thenReturn(Optional.empty());
        when(auditRepository.save(any())).thenReturn(savedEntity);
        when(auditMapper.toDto(any())).thenReturn(new AuditEventLogResponseDTO());

        auditService.logEvent(buildSystemBootstrapRequest());

        // userId is null → no findById call; falls through to findByUsername("SYSTEM") which returns empty
        verify(userRepository, never()).findById(any());
        verify(userRepository).findByUsername("SYSTEM");
    }

    @Test
    @DisplayName("logEvent with unknown userId returns null user gracefully (no exception)")
    void logEvent_unknownUserId_returnsNullUser() {
        UUID unknownId = UUID.randomUUID();
        when(userRepository.findById(unknownId)).thenReturn(Optional.empty());

        AuditEventLog savedEntity = AuditEventLog.builder()
                .eventType(AuditEventType.ROLE_ASSIGNED)
                .eventDescription("test")
                .build();
        when(auditRepository.save(any())).thenReturn(savedEntity);
        when(auditMapper.toDto(any())).thenReturn(new AuditEventLogResponseDTO());

        AuditEventLogResponseDTO result = auditService.logEvent(buildNormalRequest(unknownId));

        // Should succeed — user simply resolves to null
        assertThat(result).isNotNull();
        verify(userRepository).findById(unknownId);
    }

    @Test
    @DisplayName("D786: a SYSTEM row written for one hospital's data carries that hospital")
    void d786_aSystemRowNamingItsHospitalCarriesIt() {
        UUID hospitalA = UUID.randomUUID();
        when(auditRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(auditMapper.toDto(any())).thenReturn(new AuditEventLogResponseDTO());

        auditService.logEvent(AuditEventRequestDTO.builder()
            .userName("SYSTEM").hospitalId(hospitalA)
            .eventType(AuditEventType.INVOICE_UPDATED).eventDescription("Zero-total invoice cancelled")
            .status(AuditStatus.SUCCESS).entityType("BillingInvoice").resourceId(UUID.randomUUID().toString())
            .build());

        org.mockito.ArgumentCaptor<AuditEventLog> saved = org.mockito.ArgumentCaptor.forClass(AuditEventLog.class);
        verify(auditRepository).save(saved.capture());
        assertThat(saved.getValue().getUser()).isNull();
        assertThat(saved.getValue().getAssignment()).isNull();
        assertThat(saved.getValue().getHospitalId()).isEqualTo(hospitalA);
    }

    @Test
    @DisplayName("D786 path re-verified: a user's row never takes a hospital it merely names (D521/D533 anchor rule)")
    void d786_aUserRowWithNoSeatThereDoesNotTakeTheNamedHospital() {
        User actor = new User();
        actor.setId(UUID.randomUUID());
        UUID hospitalB = UUID.randomUUID();
        when(userRepository.findById(actor.getId())).thenReturn(Optional.of(actor));
        when(assignmentRepository.findAllByUser_IdAndHospital_IdAndActiveTrue(actor.getId(), hospitalB))
            .thenReturn(java.util.List.of());
        when(auditRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(auditMapper.toDto(any())).thenReturn(new AuditEventLogResponseDTO());

        auditService.logEvent(AuditEventRequestDTO.builder()
            .userId(actor.getId()).hospitalId(hospitalB)
            .eventType(AuditEventType.CONSENT_UPDATE).status(AuditStatus.SUCCESS).entityType("CONSENT").build());

        org.mockito.ArgumentCaptor<AuditEventLog> saved = org.mockito.ArgumentCaptor.forClass(AuditEventLog.class);
        verify(auditRepository).save(saved.capture());
        assertThat(saved.getValue().getAssignment()).isNull();
        assertThat(saved.getValue().getHospitalId()).isNull();
    }

    // ─── Review of #1246: an organisation admin's act is filed at the hospital acted on ───

    private UserRoleHospitalAssignment adminRowOf(User actor, UUID hospitalId) {
        UserRoleHospitalAssignment row = assignmentOf(actor, hospitalId, "Hospital A");
        com.example.hms.model.Role admin = new com.example.hms.model.Role();
        admin.setCode("ROLE_ADMIN");
        admin.setName("ADMIN");
        row.setRole(admin);
        row.setActive(true);
        return row;
    }

    private AuditEventLog savedRowOf(User actor, UUID namedHospital) {
        when(userRepository.findById(actor.getId())).thenReturn(Optional.of(actor));
        when(auditRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(auditMapper.toDto(any())).thenReturn(new AuditEventLogResponseDTO());

        auditService.logEvent(AuditEventRequestDTO.builder()
            .userId(actor.getId()).hospitalId(namedHospital).hospitalName("Hospital B")
            .eventType(AuditEventType.ROLE_ASSIGNED).eventDescription("Assigned role 'ROLE_NURSE' to Test Nurse")
            .status(AuditStatus.SUCCESS).entityType("ASSIGNMENT").resourceId(UUID.randomUUID().toString())
            .build());

        org.mockito.ArgumentCaptor<AuditEventLog> saved = org.mockito.ArgumentCaptor.forClass(AuditEventLog.class);
        verify(auditRepository).save(saved.capture());
        return saved.getValue();
    }

    @Test
    @DisplayName("an organisation admin's grant at a sister hospital is filed at that hospital, where its administrator reads it")
    void organisationAdminActIsFiledAtTheHospitalActedOn() {
        User actor = new User();
        actor.setId(UUID.randomUUID());
        UUID hospitalA = UUID.randomUUID();
        UUID hospitalB = UUID.randomUUID();
        // No assignment at B: only the ADMIN one at A, whose organisation owns B.
        when(assignmentRepository.findAllByUser_IdAndHospital_IdAndActiveTrue(actor.getId(), hospitalB))
            .thenReturn(java.util.List.of());
        when(assignmentRepository.findByUser_IdAndActiveTrue(actor.getId()))
            .thenReturn(java.util.List.of(adminRowOf(actor, hospitalA)));
        when(assignmentRepository.findClinicalHospitalIdsInOrganisationsOf(java.util.Set.of(hospitalA)))
            .thenReturn(java.util.Set.of(hospitalA, hospitalB));

        AuditEventLog row = savedRowOf(actor, hospitalB);

        assertThat(row.getAssignment()).isNull();
        assertThat(row.getHospitalId()).isEqualTo(hospitalB);
        assertThat(row.getHospitalName()).isEqualTo("Hospital B");
        assertThat(row.getUser()).isSameAs(actor);
    }

    @Test
    @DisplayName("a super-admin acting at a hospital they hold no assignment at files the row there, where its admin reads it (M6)")
    void superAdminActingAtAHospitalFilesTheRowThere() {
        User actor = new User();
        actor.setId(UUID.randomUUID());
        UUID target = UUID.randomUUID();
        when(assignmentRepository.findAllByUser_IdAndHospital_IdAndActiveTrue(actor.getId(), target))
            .thenReturn(java.util.List.of());
        when(assignmentRepository.findByUser_IdAndActiveTrue(actor.getId())).thenReturn(java.util.List.of());
        try {
            com.example.hms.security.context.HospitalContextHolder.setContext(
                com.example.hms.security.context.HospitalContext.builder().principalUserId(actor.getId())
                    .superAdmin(true).headerOverridden(true).activeHospitalId(target).build());
            assertThat(savedRowOf(actor, target).getHospitalId()).isEqualTo(target);
        } finally {
            com.example.hms.security.context.HospitalContextHolder.clear();
        }
    }

    @Test
    @DisplayName("...but not for a hospital other than the one the super-admin is pinned to, nor in global view")
    void superAdminNamingAnotherHospitalFilesNothingThere() {
        User actor = new User();
        actor.setId(UUID.randomUUID());
        UUID pinned = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        when(assignmentRepository.findAllByUser_IdAndHospital_IdAndActiveTrue(actor.getId(), other))
            .thenReturn(java.util.List.of());
        when(assignmentRepository.findByUser_IdAndActiveTrue(actor.getId())).thenReturn(java.util.List.of());
        try {
            com.example.hms.security.context.HospitalContextHolder.setContext(
                com.example.hms.security.context.HospitalContext.builder().principalUserId(actor.getId())
                    .superAdmin(true).headerOverridden(true).activeHospitalId(pinned).build());
            assertThat(savedRowOf(actor, other).getHospitalId()).isNull();
        } finally {
            com.example.hms.security.context.HospitalContextHolder.clear();
        }
    }

    @Test
    @DisplayName("...and never at a hospital its organisation does not own, whatever the emitter names")
    void organisationAdminActIsNotFiledOutsideItsOrganisation() {
        User actor = new User();
        actor.setId(UUID.randomUUID());
        UUID hospitalA = UUID.randomUUID();
        UUID hospitalOfAnotherOrganisation = UUID.randomUUID();
        when(assignmentRepository.findAllByUser_IdAndHospital_IdAndActiveTrue(actor.getId(), hospitalOfAnotherOrganisation))
            .thenReturn(java.util.List.of());
        when(assignmentRepository.findByUser_IdAndActiveTrue(actor.getId()))
            .thenReturn(java.util.List.of(adminRowOf(actor, hospitalA)));
        when(assignmentRepository.findClinicalHospitalIdsInOrganisationsOf(java.util.Set.of(hospitalA)))
            .thenReturn(java.util.Set.of(hospitalA));

        assertThat(savedRowOf(actor, hospitalOfAnotherOrganisation).getHospitalId()).isNull();
    }

    @Test
    @DisplayName("...and only for the ADMIN role: a nurse of A naming B files nothing at B (the D521/D533 rule stands)")
    void anotherRoleNamingASisterHospitalFilesNothingThere() {
        User actor = new User();
        actor.setId(UUID.randomUUID());
        UUID hospitalA = UUID.randomUUID();
        UUID hospitalB = UUID.randomUUID();
        UserRoleHospitalAssignment nurseRow = adminRowOf(actor, hospitalA);
        nurseRow.getRole().setCode("ROLE_NURSE");
        when(assignmentRepository.findAllByUser_IdAndHospital_IdAndActiveTrue(actor.getId(), hospitalB))
            .thenReturn(java.util.List.of());
        when(assignmentRepository.findByUser_IdAndActiveTrue(actor.getId())).thenReturn(java.util.List.of(nurseRow));

        assertThat(savedRowOf(actor, hospitalB).getHospitalId()).isNull();
        verify(assignmentRepository, never()).findClinicalHospitalIdsInOrganisationsOf(any());
    }

    // ─── SYSTEM actor ─────────────────────────────────────────────────

    @Test
    @DisplayName("logEvent sets userName to SYSTEM for bootstrap flows")
    void logEvent_systemActor_setsUserNameToSystem() {
        AuditEventLog savedEntity = AuditEventLog.builder()
                .eventType(AuditEventType.USER_BOOTSTRAP)
                .eventDescription("test")
                .userName("SYSTEM")
                .build();
        when(auditRepository.save(any())).thenReturn(savedEntity);
        when(auditMapper.toDto(any())).thenReturn(new AuditEventLogResponseDTO());

        auditService.logEvent(buildSystemBootstrapRequest());

        var captor = org.mockito.ArgumentCaptor.forClass(AuditEventLog.class);
        verify(auditRepository).save(captor.capture());

        AuditEventLog captured = captor.getValue();
        assertThat(captured.getUser()).isNull();
        assertThat(captured.getUserName()).isEqualTo("SYSTEM");
        assertThat(captured.getActorType()).isEqualTo(ActorType.SYSTEM);
        assertThat(captured.getActorLabel()).isEqualTo("SYSTEM");
    }

    // ─── Patient key (V141 / Tier 2 item 39) ──────────────────────────

    @Test
    @DisplayName("QA D165: with no role given, the row takes the ACTIVE role at the event's hospital, bare")
    void logEvent_roleFallback_ignoresAnInactiveRoleElsewhere() {
        com.example.hms.model.Hospital a = com.example.hms.model.Hospital.builder().name("Hospital A").build();
        a.setId(UUID.randomUUID());
        com.example.hms.model.Hospital b = com.example.hms.model.Hospital.builder().name("Hospital B").build();
        b.setId(UUID.randomUUID());
        com.example.hms.model.Role nurse = com.example.hms.model.Role.builder().code("ROLE_NURSE").name("ROLE_NURSE").build();
        com.example.hms.model.Role doctor = com.example.hms.model.Role.builder().code("ROLE_DOCTOR").name("Doctor").build();
        com.example.hms.model.User actor = new com.example.hms.model.User();
        actor.setId(UUID.randomUUID());
        actor.getUserRoles().add(com.example.hms.model.UserRole.builder().role(nurse).build());
        com.example.hms.model.UserRoleHospitalAssignment oldNurse = com.example.hms.model.UserRoleHospitalAssignment.builder()
            .hospital(a).role(nurse).active(false).build();
        com.example.hms.model.UserRoleHospitalAssignment doctorAtB = com.example.hms.model.UserRoleHospitalAssignment.builder()
            .hospital(b).role(doctor).active(true).build();
        when(userRepository.findById(actor.getId())).thenReturn(Optional.of(actor));
        when(assignmentRepository.findAllByUserId(actor.getId())).thenReturn(java.util.List.of(oldNurse, doctorAtB));
        when(auditRepository.save(any())).thenReturn(AuditEventLog.builder().build());
        when(auditMapper.toDto(any())).thenReturn(new AuditEventLogResponseDTO());

        auditService.logEvent(AuditEventRequestDTO.builder()
            .eventType(AuditEventType.BREAK_GLASS_ACCESS)
            .eventDescription("emergency access")
            .entityType("BREAK_GLASS_SESSION")
            .userId(actor.getId())
            .hospitalName("Hospital B")
            .build());

        var captor = org.mockito.ArgumentCaptor.forClass(AuditEventLog.class);
        verify(auditRepository).save(captor.capture());
        assertThat(captor.getValue().getRoleName()).isEqualTo("DOCTOR");
    }

    @Test
    @DisplayName("logEvent takes an explicit patientId over the entityType convention")
    void logEvent_explicitPatientId_wins() {
        // The whole point of the column: an emitter whose entityType is not
        // PATIENT can still put the row on the patient's disclosure list.
        // Break-the-glass and eligibility are exactly this shape, and before
        // V141 neither reached the patient.
        UUID patientId = UUID.randomUUID();
        when(auditRepository.save(any())).thenReturn(AuditEventLog.builder().build());
        when(auditMapper.toDto(any())).thenReturn(new AuditEventLogResponseDTO());

        auditService.logEvent(AuditEventRequestDTO.builder()
            .eventType(AuditEventType.BREAK_GLASS_ACCESS)
            .eventDescription("emergency access")
            .entityType("BREAK_GLASS_SESSION")
            .resourceId(UUID.randomUUID().toString())
            .patientId(patientId)
            .build());

        var captor = org.mockito.ArgumentCaptor.forClass(AuditEventLog.class);
        verify(auditRepository).save(captor.capture());
        assertThat(captor.getValue().getPatientId()).isEqualTo(patientId);
    }

    @Test
    @DisplayName("logEvent derives the patient key from the entityType=PATIENT convention")
    void logEvent_derivesPatientIdFromConvention() {
        // Emitters that already followed the old convention keep working
        // untouched. Requiring every one of them to change would have been a
        // wider diff with more places to get it wrong, and the convention is
        // unambiguous where it is followed.
        UUID patientId = UUID.randomUUID();
        when(auditRepository.save(any())).thenReturn(AuditEventLog.builder().build());
        when(auditMapper.toDto(any())).thenReturn(new AuditEventLogResponseDTO());

        auditService.logEvent(AuditEventRequestDTO.builder()
            .eventType(AuditEventType.PATIENT_ACCESS)
            .eventDescription("chart opened")
            .entityType("PATIENT")
            .resourceId(patientId.toString())
            .build());

        var captor = org.mockito.ArgumentCaptor.forClass(AuditEventLog.class);
        verify(auditRepository).save(captor.capture());
        assertThat(captor.getValue().getPatientId()).isEqualTo(patientId);
    }

    @Test
    @DisplayName("logEvent leaves the patient key null rather than failing on a non-UUID resource id")
    void logEvent_nonUuidResourceId_leavesPatientKeyNull() {
        // doLogEvent substitutes the literal "Unknown Resource" for a blank
        // resource id, so an unguarded UUID.fromString here would throw and
        // lose the audit row entirely. Losing the row is far worse than
        // losing the key.
        when(auditRepository.save(any())).thenReturn(AuditEventLog.builder().build());
        when(auditMapper.toDto(any())).thenReturn(new AuditEventLogResponseDTO());

        auditService.logEvent(AuditEventRequestDTO.builder()
            .eventType(AuditEventType.PATIENT_ACCESS)
            .eventDescription("chart opened")
            .entityType("PATIENT")
            .resourceId("not-a-uuid")
            .build());

        var captor = org.mockito.ArgumentCaptor.forClass(AuditEventLog.class);
        verify(auditRepository).save(captor.capture());
        assertThat(captor.getValue().getPatientId()).isNull();
        // And crucially the row still persists. Before this was guarded, the
        // parse threw inside resolvePatientResourceName, logEvent swallowed
        // it, and the audit event vanished with no trace anywhere.
        assertThat(captor.getValue().getEventType()).isEqualTo(AuditEventType.PATIENT_ACCESS);
        // Labelled by what it is about; the id it was given stays in the resource id.
        assertThat(captor.getValue().getResourceName()).isEqualTo("PATIENT");
        assertThat(captor.getValue().getResourceId()).isEqualTo("not-a-uuid");
    }

    @Test
    @DisplayName("QA D429: a row with no resource name is named after its entity type, not 'Unknown Resource'")
    void logEvent_withoutResourceName_usesTheEntityType_D429() {
        when(auditRepository.save(any())).thenReturn(AuditEventLog.builder().build());
        when(auditMapper.toDto(any())).thenReturn(new AuditEventLogResponseDTO());

        for (String entity : java.util.List.of("CONSENT", "ORGANIZATION")) {
            auditService.logEvent(AuditEventRequestDTO.builder()
                .eventType(AuditEventType.DATA_CREATE)
                .eventDescription("POST /" + entity.toLowerCase())
                .entityType(entity)
                .resourceId(UUID.randomUUID().toString())
                .build());
        }

        var captor = org.mockito.ArgumentCaptor.forClass(AuditEventLog.class);
        verify(auditRepository, times(2)).save(captor.capture());
        assertThat(captor.getAllValues()).extracting(AuditEventLog::getResourceName)
            .containsExactly("CONSENT", "ORGANIZATION");
    }

    @Test
    @DisplayName("logEvent sets no patient key for events that concern no patient")
    void logEvent_nonPatientEvent_hasNoPatientKey() {
        when(auditRepository.save(any())).thenReturn(AuditEventLog.builder().build());
        when(auditMapper.toDto(any())).thenReturn(new AuditEventLogResponseDTO());

        auditService.logEvent(buildSystemBootstrapRequest());

        var captor = org.mockito.ArgumentCaptor.forClass(AuditEventLog.class);
        verify(auditRepository).save(captor.capture());
        assertThat(captor.getValue().getPatientId()).isNull();
    }

    // ─── Successful persistence ───────────────────────────────────────

    @Test
    @DisplayName("logEvent persists and returns DTO on success")
    void logEvent_success_returnsMappedDto() {
        AuditEventLog savedEntity = AuditEventLog.builder()
                .eventType(AuditEventType.USER_BOOTSTRAP)
                .eventDescription("test")
                .build();
        AuditEventLogResponseDTO expectedDto = new AuditEventLogResponseDTO();

        when(auditRepository.save(any())).thenReturn(savedEntity);
        when(auditMapper.toDto(savedEntity)).thenReturn(expectedDto);

        AuditEventLogResponseDTO result = auditService.logEvent(buildSystemBootstrapRequest());

        assertThat(result).isSameAs(expectedDto);
        verify(auditRepository).save(any());
    }

    // --- date-range filter ---

    @Test
    @DisplayName("getAuditLogsByDateRange delegates to repository with correct params")
    void getAuditLogsByDateRange_delegatesToRepository() {
        LocalDateTime from = LocalDateTime.of(2024, 1, 1, 0, 0);
        LocalDateTime to = LocalDateTime.of(2024, 12, 31, 23, 59);
        PageRequest pageable = PageRequest.of(0, 20);
        AuditEventLog log = AuditEventLog.builder()
            .eventType(AuditEventType.ROLE_ASSIGNED).eventDescription("test").build();
        Page<AuditEventLog> page = new PageImpl<>(List.of(log));
        AuditEventLogResponseDTO dto = new AuditEventLogResponseDTO();

        when(auditRepository.findByDateRange(from, to, pageable)).thenReturn(page);
        when(auditMapper.toPage(page)).thenReturn(new PageImpl<>(List.of(dto)));

        Page<AuditEventLogResponseDTO> result = auditService.getAuditLogsByDateRange(from, to, pageable);

        assertThat(result.getContent()).hasSize(1);
        assertThat(result.getContent().get(0)).isSameAs(dto);
        verify(auditRepository).findByDateRange(from, to, pageable);
    }

    @Test
    @DisplayName("getAuditLogsByDateRange accepts null bounds (open-ended)")
    void getAuditLogsByDateRange_nullBounds_returnsAllLogs() {
        PageRequest pageable = PageRequest.of(0, 20);
        Page<AuditEventLog> empty = Page.empty();
        when(auditMapper.toPage(empty)).thenReturn(Page.empty());

        when(auditRepository.findByDateRange(null, null, pageable)).thenReturn(empty);

        Page<AuditEventLogResponseDTO> result = auditService.getAuditLogsByDateRange(null, null, pageable);

        assertThat(result.getContent()).isEmpty();
        verify(auditRepository).findByDateRange(null, null, pageable);
    }

    // --- hospital-scoped audit ---

    @Test
    @DisplayName("getAuditLogsByHospital delegates to repository with hospitalId")
    void getAuditLogsByHospital_delegatesToRepository() {
        UUID hospitalId = UUID.randomUUID();
        PageRequest pageable = PageRequest.of(0, 20);
        Page<AuditEventLog> empty = Page.empty();
        when(auditMapper.toPage(empty)).thenReturn(Page.empty());

        when(auditRepository.findAnchoredAtHospital(hospitalId, pageable))
            .thenReturn(empty);

        Page<AuditEventLogResponseDTO> result = auditService.getAuditLogsByHospital(hospitalId, pageable);

        assertThat(result).isNotNull();
        verify(auditRepository).findAnchoredAtHospital(hospitalId, pageable);
    }

    @Test
    @DisplayName("a batch that fails is replayed one event at a time, so a bad row costs one row")
    void logEventsReplaysIndividuallyWhenTheBatchFails() {
        // The template runs its callback inline against a mocked manager, so
        // the batch attempt and each replay attempt are observable here.
        AuditEventRequestDTO good = AuditEventRequestDTO.builder()
            .eventType(AuditEventType.RECORD_SHARE)
            .entityType("PATIENT")
            .resourceId(UUID.randomUUID().toString())
            .build();
        AuditEventRequestDTO alsoGood = AuditEventRequestDTO.builder()
            .eventType(AuditEventType.RECORD_SHARE)
            .entityType("PATIENT")
            .resourceId(UUID.randomUUID().toString())
            .build();
        // First call is the batch; make its commit fail, then let the replays run.
        doThrow(new IllegalStateException("batch commit failed"))
            .doNothing()
            .when(transactionManager).commit(any());

        auditService.logEvents(List.of(good, alsoGood));

        // One batch attempt plus one attempt per event on the replay.
        verify(transactionManager, times(3)).getTransaction(any());
    }

    // ─── r81 D4263: a staff account's sign-in rows reach its hospital's audit log ───

    private org.mockito.ArgumentCaptor<com.example.hms.model.AuditEventLog> saved() {
        org.mockito.ArgumentCaptor<com.example.hms.model.AuditEventLog> captor =
            org.mockito.ArgumentCaptor.forClass(com.example.hms.model.AuditEventLog.class);
        org.mockito.Mockito.verify(auditRepository).save(captor.capture());
        return captor;
    }

    private AuditEventRequestDTO signInRow(User account, AuditEventType type) {
        return AuditEventRequestDTO.builder()
            .userId(account.getId())
            .eventType(type)
            .eventDescription("Signed in with the password")
            .entityType("USER")
            .resourceId(account.getId().toString())
            .ipAddress("41.203.10.7")
            .status(AuditStatus.SUCCESS)
            .build();
    }

    @org.junit.jupiter.params.ParameterizedTest(name = "{0} of a staff account is filed under its assignment")
    @org.junit.jupiter.params.provider.EnumSource(value = AuditEventType.class,
        names = {"LOGIN", "LOGOUT", "LOGIN_FAILURE", "ACCOUNT_LOCKED", "MFA_FAILURE"})
    void aStaffSignInRowIsFiledAtItsHospital_D4263(AuditEventType type) {
        User nurse = new User();
        nurse.setId(UUID.randomUUID());
        nurse.setUsername("awa.nurse");
        UserRoleHospitalAssignment row = assignmentOf(nurse, UUID.randomUUID(), "Hospital A");
        com.example.hms.model.Role role = new com.example.hms.model.Role();
        role.setCode("ROLE_NURSE");
        row.setRole(role);
        row.setActive(true);
        when(userRepository.findById(nurse.getId())).thenReturn(Optional.of(nurse));
        when(assignmentRepository.findByUser_IdAndActiveTrue(nurse.getId())).thenReturn(List.of(row));
        when(auditRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        auditService.logEvent(signInRow(nurse, type));

        com.example.hms.model.AuditEventLog written = saved().getValue();
        assertThat(written.getAssignment()).isSameAs(row);
        assertThat(written.getIpAddress()).isEqualTo("41.203.10.7");
    }

    @org.junit.jupiter.params.ParameterizedTest(name = "{0} written with no entity is about the account (D4808)")
    @org.junit.jupiter.params.provider.EnumSource(value = AuditEventType.class,
        names = {"LOGIN", "LOGOUT", "LOGIN_FAILURE", "ACCOUNT_LOCKED", "MFA_FAILURE"})
    void aSignInRowWithNoEntityIsAboutTheAccount_D4808(AuditEventType type) {
        User nurse = new User();
        nurse.setId(UUID.randomUUID());
        nurse.setUsername("awa.nurse");
        when(userRepository.findById(nurse.getId())).thenReturn(Optional.of(nurse));
        when(auditRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        AuditEventRequestDTO row = signInRow(nurse, type);
        row.setEntityType(null);
        row.setResourceId(null);

        auditService.logEvent(row);

        com.example.hms.model.AuditEventLog written = saved().getValue();
        assertThat(written.getEntityType()).isEqualTo("USER");
        assertThat(written.getResourceId()).isEqualTo(nurse.getId().toString());
        assertThat(written.getResourceName()).isEqualTo("USER").isNotEqualTo("Unknown Resource");
    }

    @Test
    @DisplayName("D4263: a patient-only account's sign-in row is filed at no hospital")
    void aPatientSignInRowIsFiledAtNoHospital_D4263() {
        User patient = new User();
        patient.setId(UUID.randomUUID());
        patient.setUsername("awa.patient");
        UserRoleHospitalAssignment row = assignmentOf(patient, UUID.randomUUID(), "Hospital A");
        com.example.hms.model.Role role = new com.example.hms.model.Role();
        role.setCode("ROLE_PATIENT");
        row.setRole(role);
        row.setActive(true);
        when(userRepository.findById(patient.getId())).thenReturn(Optional.of(patient));
        when(assignmentRepository.findByUser_IdAndActiveTrue(patient.getId())).thenReturn(List.of(row));
        when(auditRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        auditService.logEvent(signInRow(patient, AuditEventType.LOGIN));

        com.example.hms.model.AuditEventLog written = saved().getValue();
        assertThat(written.getAssignment()).isNull();
        assertThat(written.getHospitalId()).isNull();
    }

    @Test
    @DisplayName("D4273: a person's own activity leaves out the session's housekeeping rows")
    void ownActivityLeavesOutTokenRows_D4273() {
        UUID userId = UUID.randomUUID();
        org.springframework.data.domain.Pageable page = org.springframework.data.domain.PageRequest.of(0, 20);
        when(auditRepository.findOwnActivity(org.mockito.ArgumentMatchers.eq(userId), any(),
            org.mockito.ArgumentMatchers.eq(page))).thenReturn(org.springframework.data.domain.Page.empty());

        auditService.getOwnActivity(userId, page);

        @SuppressWarnings("unchecked")
        org.mockito.ArgumentCaptor<java.util.Collection<AuditEventType>> hidden =
            org.mockito.ArgumentCaptor.forClass(java.util.Collection.class);
        org.mockito.Mockito.verify(auditRepository).findOwnActivity(
            org.mockito.ArgumentMatchers.eq(userId), hidden.capture(), org.mockito.ArgumentMatchers.eq(page));
        assertThat(hidden.getValue())
            .contains(AuditEventType.TOKEN_REFRESH, AuditEventType.TOKEN_REVOKED)
            .doesNotContain(AuditEventType.LOGIN, AuditEventType.LOGOUT, AuditEventType.LOGIN_FAILURE,
                AuditEventType.PASSWORD_CHANGED);
    }
}

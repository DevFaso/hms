package com.example.hms.service;

import com.example.hms.enums.LabTestDefinitionApprovalStatus;
import com.example.hms.mapper.LabTestDefinitionMapper;
import com.example.hms.model.Hospital;
import com.example.hms.model.LabTestDefinition;
import com.example.hms.model.Role;
import com.example.hms.model.User;
import com.example.hms.model.UserRole;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.payload.dto.LabTestDefinitionApprovalRequestDTO;
import com.example.hms.payload.dto.LabTestDefinitionRequestDTO;
import com.example.hms.payload.dto.LabTestDefinitionResponseDTO;
import com.example.hms.payload.dto.LabTestReferenceRangeDTO;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.LabTestDefinitionRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.security.SecurityUtils;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.security.tenant.ActingScope;
import com.example.hms.security.tenant.ActingScopeResolver;
import com.example.hms.exception.ResourceNotFoundException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.AccessDeniedException;

import java.util.List;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@org.junit.jupiter.api.extension.ExtendWith(com.example.hms.i18n.EnglishMessageBundles.class)
@ExtendWith(MockitoExtension.class)
class LabTestDefinitionServiceImplTest {

    @Mock private LabTestDefinitionRepository repository;
    @Mock private LabTestDefinitionMapper mapper;
    @Mock private UserRoleHospitalAssignmentRepository assignmentRepository;
    @Mock private UserRepository userRepository;
    @Mock private HospitalRepository hospitalRepository;
    /** Answers the scope the test's HospitalContext describes, as the real resolver does. */
    @Mock private ActingScopeResolver actingScopeResolver;
    @Mock private AuditEventLogService auditEventLogService;
    @Mock private com.example.hms.repository.LabOrderRepository labOrderRepository;

    @InjectMocks private LabTestDefinitionServiceImpl service;

    private UUID defId, assignmentUUID, hospitalId;
    private LabTestDefinition definition;
    private LabTestDefinitionRequestDTO requestDTO;
    private LabTestDefinitionResponseDTO responseDTO;
    private User currentUser;
    private Hospital hospital;
    private UserRoleHospitalAssignment assignment;

    @BeforeEach
    void setUp() {
        org.mockito.Mockito.lenient().when(actingScopeResolver.current())
            .thenAnswer(inv -> ActingScopeResolver.scopeOf(HospitalContextHolder.getContextOrEmpty()));
        defId = UUID.randomUUID();
        assignmentUUID = UUID.randomUUID();
        hospitalId = UUID.randomUUID();

        hospital = new Hospital();
        hospital.setId(hospitalId);

        assignment = new UserRoleHospitalAssignment();
        assignment.setId(assignmentUUID);
        assignment.setHospital(hospital);

        currentUser = new User();
        currentUser.setId(UUID.randomUUID());
        currentUser.setUsername("admin");

        definition = LabTestDefinition.builder()
                .testCode("CBC")
                .name("Complete Blood Count")
                .category("Hematology")
                .active(true)
                .build();
        definition.setId(defId);
        definition.setHospital(hospital);
        // QA D417: review requires a range; tests that need none clear it.
        definition.setReferenceRanges(new java.util.ArrayList<>(java.util.List.of(
            com.example.hms.model.LabTestReferenceRange.builder().minValue(1.0).maxValue(2.0).build())));

        requestDTO = LabTestDefinitionRequestDTO.builder()
                .testCode("CBC")
                .name("Complete Blood Count")
                .category("Hematology")
                .active(true)
                .assignmentId(assignmentUUID)
                .build();

        responseDTO = LabTestDefinitionResponseDTO.builder()
                .id(defId)
                .testCode("CBC")
                .name("Complete Blood Count")
                .active(true)
                .build();
    }

    @AfterEach
    void clearContext() {
        HospitalContextHolder.clear();
        org.springframework.security.core.context.SecurityContextHolder.clearContext();
    }

    private void actingAt(UUID activeHospitalId) {
        HospitalContextHolder.setContext(HospitalContext.builder().activeHospitalId(activeHospitalId).build());
    }

    /** The caller holds, at {@code hospitalId}, exactly the roles {@code user} carries. */
    private void holdsRolesAtHospital(User user) {
        lenient().when(assignmentRepository.existsActiveByUserAndHospitalAndAnyRoleCode(
                eq(user.getId()), eq(hospitalId), anySet()))
            .thenAnswer(inv -> {
                Set<String> roles = inv.getArgument(2);
                return user.getUserRoles().stream()
                    .anyMatch(ur -> roles.contains(ur.getRole().getCode()));
            });
    }

    private void managesHospital(User user) {
        when(assignmentRepository.existsActiveByUserAndHospitalAndAnyRoleCode(
                eq(user.getId()), eq(hospitalId), anySet())).thenReturn(true);
    }

    // ---- create ----

    @Test
    void create_withAssignment_success() {
        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("admin");
            when(userRepository.findByUsername("admin")).thenReturn(Optional.of(currentUser));
            when(assignmentRepository.findById(assignmentUUID)).thenReturn(Optional.of(assignment));
            assignment.setUser(currentUser);
            managesHospital(currentUser);
            definition.setHospital(null);
            when(mapper.toEntity(requestDTO, assignment)).thenReturn(definition);
            when(repository.save(definition)).thenReturn(definition);
            when(mapper.toDto(definition)).thenReturn(responseDTO);

            LabTestDefinitionResponseDTO result = service.create(requestDTO);

            assertThat(result).isNotNull();
            assertThat(result.getTestCode()).isEqualTo("CBC");
            verify(repository).save(definition);
            // D30: filed under the author's hospital, never saved global.
            assertThat(definition.getHospital()).isSameAs(hospital);
        }
    }

    @Test
    void create_noAssignment_globalAdmin_success() {
        requestDTO.setAssignmentId(null);
        Role superRole = Role.builder().code("ROLE_SUPER_ADMIN").name("Super Admin").build();
        UserRole ur = UserRole.builder().role(superRole).build();
        currentUser.getUserRoles().add(ur);

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("admin");
            when(userRepository.findByUsername("admin")).thenReturn(Optional.of(currentUser));
            when(mapper.toEntity(requestDTO, null)).thenReturn(definition);
            when(repository.save(definition)).thenReturn(definition);
            when(mapper.toDto(definition)).thenReturn(responseDTO);

            LabTestDefinitionResponseDTO result = service.create(requestDTO);
            assertThat(result).isNotNull();
            assertThat(definition.getHospital()).as("only a super-admin creates a global definition").isNull();
        }
    }

    @Test
    void create_noAssignment_labScientistAtActiveHospital_isFiledUnderThatHospital() {
        requestDTO.setAssignmentId(null);
        actingAt(hospitalId);
        definition.setHospital(null);

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("admin");
            when(userRepository.findByUsername("admin")).thenReturn(Optional.of(currentUser));
            managesHospital(currentUser);
            when(hospitalRepository.findById(hospitalId)).thenReturn(Optional.of(hospital));
            when(mapper.toEntity(requestDTO, null)).thenReturn(definition);
            when(repository.save(definition)).thenReturn(definition);
            when(mapper.toDto(definition)).thenReturn(responseDTO);

            service.create(requestDTO);

            assertThat(definition.getHospital()).isSameAs(hospital);
        }
    }

    @Test
    void create_withOwnAssignmentAtAnotherHospitalThanTheActiveOne_isRefused() {
        actingAt(UUID.randomUUID());
        assignment.setUser(currentUser);

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("admin");
            when(userRepository.findByUsername("admin")).thenReturn(Optional.of(currentUser));
            when(assignmentRepository.findById(assignmentUUID)).thenReturn(Optional.of(assignment));

            assertThatThrownBy(() -> service.create(requestDTO))
                    .isInstanceOf(AccessDeniedException.class);
            verify(repository, never()).save(org.mockito.ArgumentMatchers.any());
        }
    }

    @Test
    void create_unauthenticated_throwsAccessDenied() {
        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn(null);

            assertThatThrownBy(() -> service.create(requestDTO))
                    .isInstanceOf(AccessDeniedException.class)
                    .hasMessageContaining("Unauthenticated");
        }
    }

    @Test
    void create_userNotFound_throwsAccessDenied() {
        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("unknown");
            when(userRepository.findByUsername("unknown")).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.create(requestDTO))
                    .isInstanceOf(AccessDeniedException.class)
                    .hasMessageContaining("Unable to resolve");
        }
    }

    @Test
    void create_assignmentNotFound_throws() {
        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("admin");
            when(userRepository.findByUsername("admin")).thenReturn(Optional.of(currentUser));
            when(assignmentRepository.findById(assignmentUUID)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.create(requestDTO))
                    .isInstanceOf(ResourceNotFoundException.class)
                    .satisfies(e -> assertThat(((ResourceNotFoundException) e).getMessageKey())
                        .contains("assignment.notfound"));
        }
    }

    @Test
    void create_noGlobalRole_throwsAccessDenied() {
        requestDTO.setAssignmentId(null);
        // currentUser has no roles
        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("admin");
            when(userRepository.findByUsername("admin")).thenReturn(Optional.of(currentUser));

            assertThatThrownBy(() -> service.create(requestDTO))
                    .isInstanceOf(AccessDeniedException.class)
                    .hasMessageContaining("Super Admins");
        }
    }

    // ---- getById ----

    @Test
    void getById_success() {
        actingAt(hospitalId);
        when(repository.findById(defId)).thenReturn(Optional.of(definition));
        when(mapper.toDto(definition)).thenReturn(responseDTO);

        LabTestDefinitionResponseDTO result = service.getById(defId);

        assertThat(result).isNotNull();
        assertThat(result.getId()).isEqualTo(defId);
    }

    @Test
    void getById_notFound_throws() {
        when(repository.findById(defId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getById(defId))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    // ---- getAll ----

    @Test
    void getAll_success() {
        actingAt(hospitalId);
        when(repository.findVisibleAt(hospitalId)).thenReturn(List.of(definition));
        when(mapper.toDto(definition)).thenReturn(responseDTO);

        List<LabTestDefinitionResponseDTO> result = service.getAll();

        assertThat(result).hasSize(1);
        verify(repository, never()).findAll();
    }

    @Test
    void getAll_superAdminInGlobalView_readsEveryRow() {
        HospitalContextHolder.setContext(HospitalContext.builder().superAdmin(true).build());
        when(repository.findAll()).thenReturn(List.of(definition));
        when(mapper.toDto(definition)).thenReturn(responseDTO);

        assertThat(service.getAll()).hasSize(1);
    }

    @Test
    void getById_anotherHospitalsDefinition_isNotFound() {
        actingAt(UUID.randomUUID());
        when(repository.findById(defId)).thenReturn(Optional.of(definition));

        assertThatThrownBy(() -> service.getById(defId))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void getActiveByHospital_anotherHospital_isRefused() {
        actingAt(UUID.randomUUID());

        assertThatThrownBy(() -> service.getActiveByHospital(hospitalId))
                .isInstanceOf(AccessDeniedException.class);
    }

    // ---- getActiveByHospital ----

    @Test
    void getActiveByHospital_withHospitalId_mergesResults() {
        actingAt(hospitalId);
        LabTestDefinition globalDef = LabTestDefinition.builder()
                .testCode("GLOB")
                .name("Global Test")
                .active(true)
                .approvalStatus(LabTestDefinitionApprovalStatus.ACTIVE)
                .build();
        globalDef.setId(UUID.randomUUID());

        LabTestDefinition hospitalDef = LabTestDefinition.builder()
                .testCode("CBC")
                .name("Hospital CBC")
                .active(true)
                .approvalStatus(LabTestDefinitionApprovalStatus.ACTIVE)
                .build();
        hospitalDef.setId(UUID.randomUUID());

        LabTestDefinitionResponseDTO globalResp = LabTestDefinitionResponseDTO.builder()
                .id(globalDef.getId())
                .testCode("GLOB")
                .build();
        LabTestDefinitionResponseDTO hospitalResp = LabTestDefinitionResponseDTO.builder()
                .id(hospitalDef.getId())
                .testCode("CBC")
                .build();

        when(repository.findByHospitalIsNullAndActiveTrue()).thenReturn(List.of(globalDef));
        when(repository.findByHospital_IdAndActiveTrue(hospitalId)).thenReturn(List.of(hospitalDef));
        when(mapper.toDto(hospitalDef)).thenReturn(hospitalResp);
        when(mapper.toDto(globalDef)).thenReturn(globalResp);

        List<LabTestDefinitionResponseDTO> result = service.getActiveByHospital(hospitalId);

        assertThat(result).hasSize(2);
    }

    @Test
    void getActiveByHospital_nullHospitalId_returnsGlobalOnly() {
        LabTestDefinition globalDef = LabTestDefinition.builder()
                .testCode("GLOB")
                .name("Global Test")
                .active(true)
                .approvalStatus(LabTestDefinitionApprovalStatus.ACTIVE)
                .build();
        globalDef.setId(UUID.randomUUID());
        LabTestDefinitionResponseDTO globalResp = LabTestDefinitionResponseDTO.builder()
                .id(globalDef.getId())
                .testCode("GLOB")
                .build();

        when(repository.findByHospitalIsNullAndActiveTrue()).thenReturn(List.of(globalDef));
        when(mapper.toDto(globalDef)).thenReturn(globalResp);

        List<LabTestDefinitionResponseDTO> result = service.getActiveByHospital(null);

        assertThat(result).hasSize(1);
        assertThat(result.get(0).getTestCode()).isEqualTo("GLOB");
    }

    @Test
    void getActiveByHospital_hospitalOverridesGlobal() {
        actingAt(hospitalId);
        LabTestDefinition globalDef = LabTestDefinition.builder()
                .testCode("CBC")
                .name("Global CBC")
                .active(true)
                .approvalStatus(LabTestDefinitionApprovalStatus.ACTIVE)
                .build();
        globalDef.setId(UUID.randomUUID());

        LabTestDefinition hospitalDef = LabTestDefinition.builder()
                .testCode("CBC")
                .name("Hospital CBC Override")
                .active(true)
                .approvalStatus(LabTestDefinitionApprovalStatus.ACTIVE)
                .build();
        hospitalDef.setId(UUID.randomUUID());

        LabTestDefinitionResponseDTO hospitalResp = LabTestDefinitionResponseDTO.builder()
                .id(hospitalDef.getId())
                .testCode("CBC")
                .name("Hospital CBC Override")
                .build();

        when(repository.findByHospitalIsNullAndActiveTrue()).thenReturn(List.of(globalDef));
        when(repository.findByHospital_IdAndActiveTrue(hospitalId)).thenReturn(List.of(hospitalDef));
        when(mapper.toDto(hospitalDef)).thenReturn(hospitalResp);

        List<LabTestDefinitionResponseDTO> result = service.getActiveByHospital(hospitalId);

        // Hospital definition overrides global with same testCode
        assertThat(result).hasSize(1);
        assertThat(result.get(0).getName()).isEqualTo("Hospital CBC Override");
    }

    /** QA D535: a DRAFT whose active column is still true is not in the active catalog. */
    @Test
    void getActiveByHospital_draftWithActiveColumn_isNotListed() {
        actingAt(hospitalId);
        LabTestDefinition draft = LabTestDefinition.builder()
                .testCode("DRF").name("Draft").active(true).build();
        draft.setId(UUID.randomUUID());
        when(repository.findByHospitalIsNullAndActiveTrue()).thenReturn(List.of());
        when(repository.findByHospital_IdAndActiveTrue(hospitalId)).thenReturn(List.of(draft));

        assertThat(service.getActiveByHospital(hospitalId)).isEmpty();
    }

    // ---- update ----

    @Test
    void update_globalDefinition_superAdmin_success() {
        definition.setHospital(null);
        definition.setAssignment(null);
        Role superRole = Role.builder().code("ROLE_SUPER_ADMIN").name("Super Admin").build();
        UserRole ur = UserRole.builder().role(superRole).build();
        currentUser.getUserRoles().add(ur);
        requestDTO.setAssignmentId(null);

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("admin");
            when(userRepository.findByUsername("admin")).thenReturn(Optional.of(currentUser));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));
            doNothing().when(mapper).updateEntityFromDto(requestDTO, definition);
            when(repository.save(definition)).thenReturn(definition);
            when(mapper.toDto(definition)).thenReturn(responseDTO);

            LabTestDefinitionResponseDTO result = service.update(defId, requestDTO);
            assertThat(result).isNotNull();
        }
    }

    @Test
    void update_notFound_throws() {
        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("admin");
            when(userRepository.findByUsername("admin")).thenReturn(Optional.of(currentUser));
            when(repository.findById(defId)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.update(defId, requestDTO))
                    .isInstanceOf(ResourceNotFoundException.class);
        }
    }

    @Test
    void update_unauthenticated_throws() {
        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn(null);

            assertThatThrownBy(() -> service.update(defId, requestDTO))
                    .isInstanceOf(AccessDeniedException.class);
        }
    }

    // ---- QA D2730: a test's sensitive category ----

    private void updatingAs(User user, MockedStatic<SecurityUtils> sec) {
        holdsRolesAtHospital(user);
        sec.when(SecurityUtils::getCurrentUsername).thenReturn(user.getUsername());
        when(userRepository.findByUsername(user.getUsername())).thenReturn(Optional.of(user));
        when(repository.findById(defId)).thenReturn(Optional.of(definition));
        lenient().when(repository.save(definition)).thenReturn(definition);
        lenient().when(mapper.toDto(definition)).thenReturn(responseDTO);
        requestDTO.setAssignmentId(null);
    }

    @Test
    void d2730_aNewTestIsTaggedByTheDirectorOnly() {
        requestDTO.setSensitivityCategory(com.example.hms.enums.SensitivityCategory.HIV);
        User scientist = userWithRole("ROLE_LAB_SCIENTIST");
        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            holdsRolesAtHospital(scientist);
            sec.when(SecurityUtils::getCurrentUsername).thenReturn(scientist.getUsername());
            when(userRepository.findByUsername(scientist.getUsername())).thenReturn(Optional.of(scientist));
            when(assignmentRepository.findById(assignmentUUID)).thenReturn(Optional.of(assignment));
            assignment.setUser(scientist);

            assertThatThrownBy(() -> service.create(requestDTO)).isInstanceOf(AccessDeniedException.class);
            verify(repository, never()).save(any());
        }
    }

    @Test
    void d2730_onlyTheLabDirectorTagsATest() {
        User scientist = userWithRole("ROLE_LAB_SCIENTIST");
        requestDTO.setSensitivityCategory(com.example.hms.enums.SensitivityCategory.HIV);
        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            updatingAs(scientist, sec);

            assertThatThrownBy(() -> service.update(defId, requestDTO))
                .isInstanceOf(AccessDeniedException.class);
            assertThat(definition.getSensitivityCategory()).isNull();
            verify(repository, never()).save(any());
        }
    }

    @Test
    void d2730_theLabDirectorTagsATest_andTheChangeIsAudited() {
        User director = userWithRole("ROLE_LAB_DIRECTOR");
        requestDTO.setSensitivityCategory(com.example.hms.enums.SensitivityCategory.HIV);
        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            updatingAs(director, sec);

            service.update(defId, requestDTO);

            assertThat(definition.getSensitivityCategory()).isEqualTo(com.example.hms.enums.SensitivityCategory.HIV);
            org.mockito.ArgumentCaptor<com.example.hms.payload.dto.AuditEventRequestDTO> audit =
                org.mockito.ArgumentCaptor.forClass(com.example.hms.payload.dto.AuditEventRequestDTO.class);
            verify(auditEventLogService).logEvent(audit.capture());
            assertThat(audit.getValue().getEventDescription())
                .isEqualTo("Sensitivity category changed from null to HIV");
            assertThat(audit.getValue().getEntityType()).isEqualTo("LAB_TEST_DEFINITION_SENSITIVITY");
        }
    }

    @Test
    void d6501_onlyTheLabDirectorMarksATestPointOfCare() {
        User scientist = userWithRole("ROLE_LAB_SCIENTIST");
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.DRAFT);
        requestDTO.setPointOfCare(true);
        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            updatingAs(scientist, sec);

            assertThatThrownBy(() -> service.update(defId, requestDTO))
                .isInstanceOf(AccessDeniedException.class);
            verify(repository, never()).save(any());
            verify(auditEventLogService, never()).logEvent(any());
        }
    }

    @Test
    void d6501_theLabDirectorMarksATestPointOfCare_andTheChangeIsAudited() {
        User director = userWithRole("ROLE_LAB_DIRECTOR");
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.DRAFT);
        requestDTO.setPointOfCare(true);
        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            updatingAs(director, sec);

            service.update(defId, requestDTO);

            org.mockito.ArgumentCaptor<com.example.hms.payload.dto.AuditEventRequestDTO> audit =
                org.mockito.ArgumentCaptor.forClass(com.example.hms.payload.dto.AuditEventRequestDTO.class);
            verify(auditEventLogService).logEvent(audit.capture());
            assertThat(audit.getValue().getEventDescription())
                .isEqualTo("Lab test marked point-of-care");
            assertThat(audit.getValue().getEntityType()).isEqualTo("LAB_TEST_DEFINITION_POINT_OF_CARE");
            assertThat(audit.getValue().getUserId()).isEqualTo(director.getId());
        }
    }

    @Test
    void d6501_pointOfCareOnALockedDefinitionChangesThroughANewVersion() {
        User director = userWithRole("ROLE_LAB_DIRECTOR");
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.ACTIVE);
        requestDTO.setReferenceRanges(null);
        requestDTO.setPointOfCare(true);
        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            updatingAs(director, sec);

            assertThatThrownBy(() -> service.update(defId, requestDTO))
                .isInstanceOf(IllegalStateException.class);
            verify(repository, never()).save(any());
        }
    }

    @Test
    void d6501_aBodyThatLeavesPointOfCareOutKeepsIt_whoeverSendsIt() {
        User scientist = userWithRole("ROLE_LAB_SCIENTIST");
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.DRAFT);
        definition.setPointOfCare(true);
        requestDTO.setPointOfCare(null);
        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            updatingAs(scientist, sec);

            service.update(defId, requestDTO);

            verify(auditEventLogService, never()).logEvent(any());
        }
    }

    @Test
    void d2730_aBodyThatLeavesTheTagOutKeepsIt_whoeverSendsIt() {
        User scientist = userWithRole("ROLE_LAB_SCIENTIST");
        definition.setSensitivityCategory(com.example.hms.enums.SensitivityCategory.REPRODUCTIVE_HEALTH);
        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            updatingAs(scientist, sec);

            service.update(defId, requestDTO);

            assertThat(definition.getSensitivityCategory()).isEqualTo(com.example.hms.enums.SensitivityCategory.REPRODUCTIVE_HEALTH);
            verify(auditEventLogService, never()).logEvent(any());
        }
    }

    @Test
    void d2730_theTagIsRemovedOnlyByTheExplicitFlag_andOnlyByTheDirector() {
        definition.setSensitivityCategory(com.example.hms.enums.SensitivityCategory.HIV);
        requestDTO.setClearSensitivityCategory(true);
        User scientist = userWithRole("ROLE_LAB_SCIENTIST");
        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            updatingAs(scientist, sec);
            assertThatThrownBy(() -> service.update(defId, requestDTO))
                .isInstanceOf(AccessDeniedException.class);
            assertThat(definition.getSensitivityCategory()).isEqualTo(com.example.hms.enums.SensitivityCategory.HIV);
        }
        User director = userWithRole("ROLE_LAB_DIRECTOR");
        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            updatingAs(director, sec);
            service.update(defId, requestDTO);
            assertThat(definition.getSensitivityCategory()).isNull();
        }
    }

    // ---- delete ----

    @Test
    void delete_globalDefinition_superAdmin_success() {
        definition.setHospital(null);
        definition.setAssignment(null);
        Role superRole = Role.builder().code("ROLE_SUPER_ADMIN").name("Super Admin").build();
        UserRole ur = UserRole.builder().role(superRole).build();
        currentUser.getUserRoles().add(ur);

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("admin");
            when(userRepository.findByUsername("admin")).thenReturn(Optional.of(currentUser));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));

            service.delete(defId);

            verify(repository).delete(definition);
        }
    }

    /** QA D601: the exact report - LAB_DIRECTOR deletes an ACTIVE, ordered definition. */
    @Test
    void delete_activeDefinition_isRefused_andNothingIsDeleted() {
        superAdminCaller();
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.ACTIVE);
        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("admin");
            when(userRepository.findByUsername("admin")).thenReturn(Optional.of(currentUser));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));

            assertThatThrownBy(() -> service.delete(defId))
                    .isInstanceOf(com.example.hms.exception.ConflictException.class);
            verify(repository, never()).delete(definition);
        }
    }

    /** QA D601: every non-draft status (pending, approved, retired) is refused too. */
    @Test
    void delete_everySubmittedStatus_isRefused() {
        superAdminCaller();
        for (LabTestDefinitionApprovalStatus st : LabTestDefinitionApprovalStatus.values()) {
            if (st == LabTestDefinitionApprovalStatus.DRAFT || st == LabTestDefinitionApprovalStatus.REJECTED) {
                continue;
            }
            definition.setApprovalStatus(st);
            try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
                sec.when(SecurityUtils::getCurrentUsername).thenReturn("admin");
                lenient().when(userRepository.findByUsername("admin")).thenReturn(Optional.of(currentUser));
                lenient().when(repository.findById(defId)).thenReturn(Optional.of(definition));
                assertThatThrownBy(() -> service.delete(defId))
                        .as(st.name())
                        .isInstanceOf(com.example.hms.exception.ConflictException.class);
            }
        }
        verify(repository, never()).delete(definition);
    }

    /** QA D601: a draft that was somehow ordered keeps its orders' test name. */
    @Test
    void delete_draftWithOrders_isRefused() {
        superAdminCaller();
        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("admin");
            when(userRepository.findByUsername("admin")).thenReturn(Optional.of(currentUser));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));
            when(labOrderRepository.existsByLabTestDefinition_Id(defId)).thenReturn(true);

            assertThatThrownBy(() -> service.delete(defId))
                    .isInstanceOf(com.example.hms.exception.ConflictException.class);
            verify(repository, never()).delete(definition);
        }
    }

    private void superAdminCaller() {
        definition.setHospital(null);
        definition.setAssignment(null);
        Role superRole = Role.builder().code("ROLE_SUPER_ADMIN").name("Super Admin").build();
        currentUser.getUserRoles().add(UserRole.builder().role(superRole).build());
    }

    @Test
    void delete_notFound_throws() {
        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("admin");
            when(userRepository.findByUsername("admin")).thenReturn(Optional.of(currentUser));
            when(repository.findById(defId)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.delete(defId))
                    .isInstanceOf(ResourceNotFoundException.class);
        }
    }

    @Test
    void delete_unauthenticated_throws() {
        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn(null);

            assertThatThrownBy(() -> service.delete(defId))
                    .isInstanceOf(AccessDeniedException.class);
        }
    }

    @Test
    void delete_noRole_throwsAccessDenied() {
        definition.setHospital(null);
        definition.setAssignment(null);
        // currentUser has no roles

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("admin");
            when(userRepository.findByUsername("admin")).thenReturn(Optional.of(currentUser));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));

            assertThatThrownBy(() -> service.delete(defId))
                    .isInstanceOf(AccessDeniedException.class)
                    .hasMessageContaining("Super Admins");
        }
    }

    // ---- search ----

    @Test
    void search_success() {
        authenticateAs("ROLE_LAB_DIRECTOR");
        Pageable pageable = PageRequest.of(0, 10);
        Page<LabTestDefinition> page = new PageImpl<>(List.of(definition));
        when(repository.search("CBC", null, null, null, null, false, null, pageable)).thenReturn(page);
        when(mapper.toDto(definition)).thenReturn(responseDTO);

        Page<LabTestDefinitionResponseDTO> result = service.search("CBC", null, null, null, null, pageable);

        assertThat(result.getContent()).hasSize(1);
    }

    @Test
    void search_withNullPageable_usesUnpaged() {
        authenticateAs("ROLE_LAB_DIRECTOR");
        when(repository.search(eq("CBC"), isNull(), isNull(), isNull(), isNull(), eq(false), isNull(), eq(Pageable.unpaged())))
                .thenReturn(new PageImpl<>(List.of(definition)));
        when(mapper.toDto(definition)).thenReturn(responseDTO);

        Page<LabTestDefinitionResponseDTO> result = service.search("CBC", null, null, null, null, null);

        assertThat(result.getContent()).hasSize(1);
    }

    /** QA D639: the doctor's order search never returns a DRAFT definition, even when it asks for one. */
    @Test
    void search_asDoctor_isNarrowedToActiveDefinitions() {
        authenticateAs("ROLE_DOCTOR");
        Pageable pageable = PageRequest.of(0, 10);
        when(repository.search(eq("K"), isNull(), isNull(), eq(Boolean.TRUE),
                eq(LabTestDefinitionApprovalStatus.ACTIVE), eq(false), isNull(), eq(pageable)))
                .thenReturn(new PageImpl<>(List.of()));

        service.search("K", null, null, null, LabTestDefinitionApprovalStatus.DRAFT, pageable);

        verify(repository).search(eq("K"), isNull(), isNull(), eq(Boolean.TRUE),
                eq(LabTestDefinitionApprovalStatus.ACTIVE), eq(false), isNull(), eq(pageable));
    }

    /** Path kept: the lab director's configuration screen still lists drafts. */
    @Test
    void search_asLabDirector_keepsRequestedStatus() {
        authenticateAs("ROLE_LAB_DIRECTOR");
        Pageable pageable = PageRequest.of(0, 10);
        when(repository.search(eq("K"), isNull(), isNull(), isNull(),
                eq(LabTestDefinitionApprovalStatus.DRAFT), eq(false), isNull(), eq(pageable)))
                .thenReturn(new PageImpl<>(List.of()));

        service.search("K", null, null, null, LabTestDefinitionApprovalStatus.DRAFT, pageable);

        verify(repository).search(eq("K"), isNull(), isNull(), isNull(),
                eq(LabTestDefinitionApprovalStatus.DRAFT), eq(false), isNull(), eq(pageable));
    }

    private static void authenticateAs(String role) {
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
            new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
                "u", "n/a", List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority(role))));
    }

    // ---- hospital-level auth via assignment ----

    @Test
    void create_hospitalLevel_unauthorizedUser_throws() {
        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("admin");
            when(userRepository.findByUsername("admin")).thenReturn(Optional.of(currentUser));
            when(assignmentRepository.findById(assignmentUUID)).thenReturn(Optional.of(assignment));
            // assignment.user is different from currentUser, and no elevated role
            User otherUser = new User();
            otherUser.setId(UUID.randomUUID());
            assignment.setUser(otherUser);

            assertThatThrownBy(() -> service.create(requestDTO))
                    .isInstanceOf(AccessDeniedException.class)
                    .hasMessageContaining("Unauthorized");
        }
    }

    @Test
    void create_ownAssignmentWithoutAManageRoleThere_isRefused() {
        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("admin");
            when(userRepository.findByUsername("admin")).thenReturn(Optional.of(currentUser));
            when(assignmentRepository.findById(assignmentUUID)).thenReturn(Optional.of(assignment));
            assignment.setUser(currentUser);
            when(assignmentRepository.existsActiveByUserAndHospitalAndAnyRoleCode(
                    eq(currentUser.getId()), eq(hospitalId), anySet()
            )).thenReturn(false);

            assertThatThrownBy(() -> service.create(requestDTO))
                    .isInstanceOf(AccessDeniedException.class);
        }
    }

    @Test
    void create_assignmentNoHospital_throwsIllegalState() {
        assignment.setHospital(null);
        assignment.setUser(currentUser);

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("admin");
            when(userRepository.findByUsername("admin")).thenReturn(Optional.of(currentUser));
            when(assignmentRepository.findById(assignmentUUID)).thenReturn(Optional.of(assignment));

            assertThatThrownBy(() -> service.create(requestDTO))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("not linked to a hospital");
        }
    }

    // ---- update with assignment change ----

    @Test
    void update_changeAssignment_success() {
        UUID newAssignmentId = UUID.randomUUID();
        requestDTO.setAssignmentId(newAssignmentId);
        definition.setHospital(hospital);
        definition.setAssignment(assignment);

        UserRoleHospitalAssignment newAssignment = new UserRoleHospitalAssignment();
        newAssignment.setId(newAssignmentId);
        newAssignment.setHospital(hospital);
        newAssignment.setUser(currentUser);

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("admin");
            when(userRepository.findByUsername("admin")).thenReturn(Optional.of(currentUser));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));
            assignment.setUser(currentUser);
            managesHospital(currentUser);
            when(assignmentRepository.findById(newAssignmentId)).thenReturn(Optional.of(newAssignment));
            doNothing().when(mapper).updateEntityFromDto(requestDTO, definition);
            when(repository.save(definition)).thenReturn(definition);
            when(mapper.toDto(definition)).thenReturn(responseDTO);

            LabTestDefinitionResponseDTO result = service.update(defId, requestDTO);
            assertThat(result).isNotNull();
            // D30: an edit no longer turns the definition global.
            assertThat(definition.getHospital()).isSameAs(hospital);
            assertThat(definition.getAssignment()).isSameAs(newAssignment);
        }
    }

    @Test
    void updateReferenceRanges_authorAtTheDefinitionsHospital_succeeds() {
        // D30: the author of a hospital definition got 403 here, because the
        // definition had been saved global.
        User scientist = userWithRole("ROLE_LAB_SCIENTIST");
        holdsRolesAtHospital(scientist);

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("tester");
            when(userRepository.findByUsername("tester")).thenReturn(Optional.of(scientist));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));
            when(mapper.mapRangeDtosToEntities(List.of())).thenReturn(new java.util.ArrayList<>());
            when(repository.save(definition)).thenReturn(definition);
            when(mapper.toDto(definition)).thenReturn(responseDTO);

            assertThat(service.updateReferenceRanges(defId, List.of())).isNotNull();
        }
    }

    @Test
    void updateReferenceRanges_authorActingAtTheirOtherHospital_isRefusedAndNothingIsSaved() {
        // The author holds the role at the definition's hospital and at another one, and acts at the other.
        User scientist = userWithRole("ROLE_LAB_SCIENTIST");
        holdsRolesAtHospital(scientist);
        UUID otherHospital = UUID.randomUUID();
        HospitalContextHolder.setContext(HospitalContext.builder()
            .principalUserId(scientist.getId())
            .permittedHospitalIds(Set.of(hospitalId, otherHospital))
            .activeHospitalId(otherHospital)
            .headerOverridden(true)
            .build());

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("tester");
            when(userRepository.findByUsername("tester")).thenReturn(Optional.of(scientist));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));

            assertThatThrownBy(() -> service.updateReferenceRanges(defId, List.of()))
                    .isInstanceOf(AccessDeniedException.class);
            assertThatThrownBy(() -> service.delete(defId)).isInstanceOf(AccessDeniedException.class);
            assertThatThrownBy(() -> service.createNewVersion(defId)).isInstanceOf(AccessDeniedException.class);
            verify(repository, never()).save(any());
            verify(repository, never()).delete(any());
        }
    }

    @Test
    void updateReferenceRanges_labScientistOfAnotherHospital_isRefused() {
        User scientist = userWithRole("ROLE_LAB_SCIENTIST");

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("tester");
            when(userRepository.findByUsername("tester")).thenReturn(Optional.of(scientist));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));

            assertThatThrownBy(() -> service.updateReferenceRanges(defId, List.of()))
                    .isInstanceOf(AccessDeniedException.class);
        }
    }

    @Test
    void update_assignmentAtAnotherHospital_cannotMoveTheDefinition() {
        UUID newAssignmentId = UUID.randomUUID();
        requestDTO.setAssignmentId(newAssignmentId);
        Hospital other = new Hospital();
        other.setId(UUID.randomUUID());
        UserRoleHospitalAssignment elsewhere = new UserRoleHospitalAssignment();
        elsewhere.setId(newAssignmentId);
        elsewhere.setHospital(other);
        elsewhere.setUser(currentUser);

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("admin");
            when(userRepository.findByUsername("admin")).thenReturn(Optional.of(currentUser));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));
            managesHospital(currentUser);
            when(assignmentRepository.findById(newAssignmentId)).thenReturn(Optional.of(elsewhere));

            assertThatThrownBy(() -> service.update(defId, requestDTO))
                    .isInstanceOf(AccessDeniedException.class);
        }
    }

    // ═══ processApprovalAction ═══════════════════════════════════════════════

    private User userWithRole(String roleCode) {
        Role role = Role.builder().code(roleCode).name(roleCode).build();
        UserRole ur = UserRole.builder().role(role).build();
        User u = new User();
        u.setId(UUID.randomUUID());
        u.setUsername("tester");
        u.getUserRoles().add(ur);
        return u;
    }

    private LabTestDefinitionApprovalRequestDTO approvalReq(String action) {
        return approvalReq(action, null);
    }

    private LabTestDefinitionApprovalRequestDTO approvalReq(String action, String reason) {
        LabTestDefinitionApprovalRequestDTO dto = new LabTestDefinitionApprovalRequestDTO();
        dto.setAction(action);
        dto.setRejectionReason(reason);
        return dto;
    }

    // ── SUBMIT_FOR_QA ────────────────────────────────────────────────────

    @Test
    void processApproval_submitForQa_fromDraft_success() {
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.DRAFT);
        User scientist = userWithRole("ROLE_LAB_SCIENTIST");
        holdsRolesAtHospital(scientist);

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("tester");
            when(userRepository.findByUsername("tester")).thenReturn(Optional.of(scientist));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));
            when(repository.save(definition)).thenReturn(definition);
            when(mapper.toDto(definition)).thenReturn(responseDTO);

            service.processApprovalAction(defId, approvalReq("SUBMIT_FOR_QA"));

            assertThat(definition.getApprovalStatus()).isEqualTo(LabTestDefinitionApprovalStatus.PENDING_QA_REVIEW);
            verify(repository).save(definition);
        }
    }

    @Test
    void processApproval_submitForQa_fromRejected_success() {
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.REJECTED);
        definition.setRejectionReason("Missing reference range");
        User manager = userWithRole("ROLE_LAB_MANAGER");
        holdsRolesAtHospital(manager);

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("tester");
            when(userRepository.findByUsername("tester")).thenReturn(Optional.of(manager));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));
            when(repository.save(definition)).thenReturn(definition);
            when(mapper.toDto(definition)).thenReturn(responseDTO);

            service.processApprovalAction(defId, approvalReq("SUBMIT_FOR_QA"));

            assertThat(definition.getApprovalStatus()).isEqualTo(LabTestDefinitionApprovalStatus.PENDING_QA_REVIEW);
            assertThat(definition.getRejectionReason()).isNull();
        }
    }

    @Test
    void d3907_approvalOnADraftExplainsTheNextActionNotTheDirectorsQueueStatus() {
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.DRAFT);
        User director = userWithRole("ROLE_LAB_DIRECTOR");
        holdsRolesAtHospital(director);
        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("tester");
            when(userRepository.findByUsername("tester")).thenReturn(Optional.of(director));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));
            assertThatThrownBy(() -> service.processApprovalAction(defId, approvalReq("APPROVE")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Submit for quality review")
                .hasMessageNotContaining("Pending director approval");
            verify(repository, never()).save(any());
        }
    }

    @Test
    void processApproval_submitForQa_wrongStatus_throwsIllegalState() {
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.ACTIVE);
        User scientist = userWithRole("ROLE_LAB_SCIENTIST");
        holdsRolesAtHospital(scientist);

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("tester");
            when(userRepository.findByUsername("tester")).thenReturn(Optional.of(scientist));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));

            var req = approvalReq("SUBMIT_FOR_QA");
        assertThatThrownBy(() -> service.processApprovalAction(defId, req))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("Action not allowed from status");
        }
    }

    @Test
    void processApproval_submitForQa_insufficientRole_throwsAccessDenied() {
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.DRAFT);
        // ROLE_NURSE has no right to submit
        User nurse = userWithRole("ROLE_NURSE");
        holdsRolesAtHospital(nurse);

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("tester");
            when(userRepository.findByUsername("tester")).thenReturn(Optional.of(nurse));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));

            var req = approvalReq("SUBMIT_FOR_QA");
        assertThatThrownBy(() -> service.processApprovalAction(defId, req))
                    .isInstanceOf(AccessDeniedException.class)
                    .hasMessageContaining("Insufficient role");
        }
    }

    // ── COMPLETE_QA_REVIEW ───────────────────────────────────────────────

    @Test
    void processApproval_completeQaReview_success() {
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.PENDING_QA_REVIEW);
        definition.setSubmittedById(UUID.randomUUID());
        User qm = userWithRole("ROLE_QUALITY_MANAGER");
        holdsRolesAtHospital(qm);

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("tester");
            when(userRepository.findByUsername("tester")).thenReturn(Optional.of(qm));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));
            when(repository.save(definition)).thenReturn(definition);
            when(mapper.toDto(definition)).thenReturn(responseDTO);

            service.processApprovalAction(defId, approvalReq("COMPLETE_QA_REVIEW"));

            assertThat(definition.getApprovalStatus()).isEqualTo(LabTestDefinitionApprovalStatus.PENDING_DIRECTOR_APPROVAL);
            assertThat(definition.getReviewedById()).isEqualTo(qm.getId());
            assertThat(definition.getReviewedAt()).isNotNull();
        }
    }

    /** QA D213 (round 5): a pre-V201 submission has no recorded submitter, so four-eyes could not hold. */
    @Test
    void processApproval_completeQaReview_unknownSubmitter_isRefused() {
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.PENDING_QA_REVIEW);
        definition.setSubmittedById(null);
        User qm = userWithRole("ROLE_QUALITY_MANAGER");
        holdsRolesAtHospital(qm);

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("tester");
            when(userRepository.findByUsername("tester")).thenReturn(Optional.of(qm));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));

            assertThatThrownBy(() -> service.processApprovalAction(defId, approvalReq("COMPLETE_QA_REVIEW")))
                .isInstanceOf(com.example.hms.exception.BusinessException.class)
                .hasFieldOrPropertyWithValue("messageKey", "lab.definition.submitterUnknown");
            verify(repository, never()).save(org.mockito.ArgumentMatchers.any());
        }
    }

    @Test
    void processApproval_completeQaReview_wrongStatus_throwsIllegalState() {
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.DRAFT);
        User qm = userWithRole("ROLE_QUALITY_MANAGER");
        holdsRolesAtHospital(qm);

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("tester");
            when(userRepository.findByUsername("tester")).thenReturn(Optional.of(qm));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));

            var req = approvalReq("COMPLETE_QA_REVIEW");
        assertThatThrownBy(() -> service.processApprovalAction(defId, req))
                    .isInstanceOf(IllegalStateException.class);
        }
    }

    // ── APPROVE ──────────────────────────────────────────────────────────

    @Test
    void processApproval_approve_success() {
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.PENDING_DIRECTOR_APPROVAL);
        User director = userWithRole("ROLE_LAB_DIRECTOR");
        holdsRolesAtHospital(director);

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("tester");
            when(userRepository.findByUsername("tester")).thenReturn(Optional.of(director));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));
            when(repository.save(definition)).thenReturn(definition);
            when(mapper.toDto(definition)).thenReturn(responseDTO);

            service.processApprovalAction(defId, approvalReq("APPROVE"));

            assertThat(definition.getApprovalStatus()).isEqualTo(LabTestDefinitionApprovalStatus.APPROVED);
            assertThat(definition.getApprovedById()).isEqualTo(director.getId());
            assertThat(definition.getApprovedAt()).isNotNull();
        }
    }

    @Test
    void processApproval_approve_insufficientRole_throwsAccessDenied() {
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.PENDING_DIRECTOR_APPROVAL);
        // QUALITY_MANAGER cannot APPROVE
        User qm = userWithRole("ROLE_QUALITY_MANAGER");
        holdsRolesAtHospital(qm);

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("tester");
            when(userRepository.findByUsername("tester")).thenReturn(Optional.of(qm));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));

            var req = approvalReq("APPROVE");
        assertThatThrownBy(() -> service.processApprovalAction(defId, req))
                    .isInstanceOf(AccessDeniedException.class);
        }
    }

    // ── QA D707: a small lab brings a test live without the super-admin ──

    /** Director submits, the quality manager reviews, the same director approves: two people. */
    @Test
    void processApproval_directorPlusQualityManager_canApproveOwnSubmissionAfterIndependentReview() {
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.PENDING_DIRECTOR_APPROVAL);
        User director = userWithRole("ROLE_LAB_DIRECTOR");
        definition.setSubmittedById(director.getId());
        definition.setReviewedById(UUID.randomUUID());
        holdsRolesAtHospital(director);

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("tester");
            when(userRepository.findByUsername("tester")).thenReturn(Optional.of(director));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));
            when(repository.save(definition)).thenReturn(definition);
            when(mapper.toDto(definition)).thenReturn(responseDTO);

            service.processApprovalAction(defId, approvalReq("APPROVE"));
            assertThat(definition.getApprovalStatus()).isEqualTo(LabTestDefinitionApprovalStatus.APPROVED);
        }
    }

    /** With no recorded reviewer, the submitter still may not approve alone. */
    @Test
    void processApproval_approve_bySubmitterWithNoRecordedReviewer_isRefused() {
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.PENDING_DIRECTOR_APPROVAL);
        User director = userWithRole("ROLE_LAB_DIRECTOR");
        definition.setSubmittedById(director.getId());
        definition.setReviewedById(null);
        holdsRolesAtHospital(director);

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("tester");
            when(userRepository.findByUsername("tester")).thenReturn(Optional.of(director));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));

            var req = approvalReq("APPROVE");
            assertThatThrownBy(() -> service.processApprovalAction(defId, req))
                .isInstanceOf(com.example.hms.exception.BusinessException.class);
        }
    }

    /** QM_B got 403 on SUBMIT: the quality manager may author a definition. */
    @Test
    void processApproval_submitForQa_byQualityManager_isAllowed() {
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.DRAFT);
        User qm = userWithRole("ROLE_QUALITY_MANAGER");
        holdsRolesAtHospital(qm);

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("tester");
            when(userRepository.findByUsername("tester")).thenReturn(Optional.of(qm));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));
            when(repository.save(definition)).thenReturn(definition);
            when(mapper.toDto(definition)).thenReturn(responseDTO);

            service.processApprovalAction(defId, approvalReq("SUBMIT_FOR_QA"));
            assertThat(definition.getApprovalStatus()).isEqualTo(LabTestDefinitionApprovalStatus.PENDING_QA_REVIEW);
            assertThat(definition.getSubmittedById()).isEqualTo(qm.getId());
        }
    }

    /** D722: the queue's search tells the QA reviewer whether their approval will be accepted. */
    @Test
    void search_pendingApproval_reviewerHint_followsTheSoleDirectorRule() {
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.PENDING_DIRECTOR_APPROVAL);
        User director = userWithRole("ROLE_LAB_DIRECTOR");
        definition.setReviewedById(director.getId());
        definition.setSubmittedById(UUID.randomUUID());
        holdsRolesAtHospital(director);
        LabTestDefinitionResponseDTO dto = LabTestDefinitionResponseDTO.builder().id(defId).build();
        LabTestDefinitionResponseDTO dto2 = LabTestDefinitionResponseDTO.builder().id(defId).build();
        authenticateAs("ROLE_LAB_DIRECTOR");

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("tester");
            when(userRepository.findByUsername("tester")).thenReturn(Optional.of(director));
            when(repository.search(any(), any(), any(), any(), any(), anyBoolean(), any(), any()))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(definition)));
            when(mapper.toDto(definition)).thenReturn(dto, dto2);
            when(assignmentRepository.countActiveUsersWithRoleCodeAtHospital(hospitalId, "ROLE_LAB_DIRECTOR"))
                .thenReturn(2L, 1L);

            var page = org.springframework.data.domain.PageRequest.of(0, 20);
            assertThat(service.search(null, null, null, null, null, page)
                .getContent().get(0).getReviewerMayApprove()).isFalse();
            assertThat(service.search(null, null, null, null, null, page)
                .getContent().get(0).getReviewerMayApprove()).isTrue();
        }
    }

    // ── ACTIVATE ─────────────────────────────────────────────────────────

    @Test
    void processApproval_activate_success() {
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.APPROVED);
        User director = userWithRole("ROLE_LAB_DIRECTOR");
        holdsRolesAtHospital(director);

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("tester");
            when(userRepository.findByUsername("tester")).thenReturn(Optional.of(director));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));
            when(repository.save(definition)).thenReturn(definition);
            when(mapper.toDto(definition)).thenReturn(responseDTO);

            definition.getReferenceRanges().add(com.example.hms.model.LabTestReferenceRange.builder()
                .minValue(3.5).maxValue(5.0).unit("mmol/L").build());

            service.processApprovalAction(defId, approvalReq("ACTIVATE"));

            assertThat(definition.getApprovalStatus()).isEqualTo(LabTestDefinitionApprovalStatus.ACTIVE);
            assertThat(definition.isActive()).isTrue();
            verify(auditEventLogService).logEvent(org.mockito.ArgumentMatchers.argThat(
                // QA D638: the row names the step and the definition and is anchored at its hospital.
                e -> e.getEventDescription().contains("ACTIVATE") && e.getEventDescription().contains("CBC")
                    && hospital.getId().equals(e.getHospitalId())));
        }
    }

    /**
     * QA D894: the row is written in English with the step and the status as
     * codes, whatever the caller's language, so the audit log reads it in its
     * reader's language. It used to be written in the caller's language and
     * stayed French for an English or Spanish reader.
     */
    @Test
    void processApproval_auditDescriptionIsEnglishWithCodesWhateverTheCallersLanguage() {
        com.example.hms.utility.MessageUtil.setMessageSource(com.example.hms.i18n.TestMessageSources.bundles());
        org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.FRENCH);
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.APPROVED);
        User director = userWithRole("ROLE_LAB_DIRECTOR");
        holdsRolesAtHospital(director);

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("tester");
            when(userRepository.findByUsername("tester")).thenReturn(Optional.of(director));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));
            when(repository.save(definition)).thenReturn(definition);
            when(mapper.toDto(definition)).thenReturn(responseDTO);
            definition.getReferenceRanges().add(com.example.hms.model.LabTestReferenceRange.builder()
                .minValue(3.5).maxValue(5.0).unit("mmol/L").build());

            service.processApprovalAction(defId, approvalReq("ACTIVATE"));

            verify(auditEventLogService).logEvent(org.mockito.ArgumentMatchers.argThat(
                e -> "Lab test definition CBC: approval step ACTIVATE, new status ACTIVE."
                    .equals(e.getEventDescription())));
        } finally {
            org.springframework.context.i18n.LocaleContextHolder.resetLocaleContext();
        }
    }

    /** QA D213: a failing audit write never undoes the approval step. */
    @Test
    void processApproval_activate_auditFailure_doesNotUndoTheStep() {
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.APPROVED);
        definition.getReferenceRanges().add(com.example.hms.model.LabTestReferenceRange.builder()
            .minValue(3.5).maxValue(5.0).unit("mmol/L").build());
        User director = userWithRole("ROLE_LAB_DIRECTOR");
        holdsRolesAtHospital(director);

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("tester");
            when(userRepository.findByUsername("tester")).thenReturn(Optional.of(director));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));
            when(repository.save(definition)).thenReturn(definition);
            when(mapper.toDto(definition)).thenReturn(responseDTO);
            org.mockito.Mockito.doThrow(new IllegalStateException("audit down"))
                .when(auditEventLogService).logEvent(org.mockito.ArgumentMatchers.any());

            service.processApprovalAction(defId, approvalReq("ACTIVATE"));

            assertThat(definition.getApprovalStatus()).isEqualTo(LabTestDefinitionApprovalStatus.ACTIVE);
        }
    }

    /** QA D213: a definition with no reference range is not activated. */
    @Test
    void processApproval_activate_withoutReferenceRanges_isRefused() {
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.APPROVED);
        definition.getReferenceRanges().clear();
        User director = userWithRole("ROLE_LAB_DIRECTOR");
        holdsRolesAtHospital(director);

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("tester");
            when(userRepository.findByUsername("tester")).thenReturn(Optional.of(director));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));

            var req = approvalReq("ACTIVATE");
            assertThatThrownBy(() -> service.processApprovalAction(defId, req))
                .isInstanceOf(com.example.hms.exception.BusinessException.class);
            assertThat(definition.getApprovalStatus()).isEqualTo(LabTestDefinitionApprovalStatus.APPROVED);
        }
    }

    /** The round-13 malaria rapid test: no numeric range, a qualitative answer. */
    private void tdrPalu(String expectedResult) {
        definition.setTestCode("TDR-PALU");
        definition.setName("TDR paludisme");
        definition.setCategory("Parasitologie");
        definition.setSampleType("Sang capillaire");
        definition.setUnit(null);
        definition.getReferenceRanges().clear();
        definition.setExpectedResult(expectedResult);
    }

    /**
     * QA D834: POST /lab-test-definitions/{TDR-PALU}/approval SUBMIT_FOR_QA by
     * the lab director answered 400 "doit avoir au moins une valeur de
     * référence"; the only way through was a fake 0-0 range. A qualitative
     * test with its expected answer goes into review, and goes live.
     */
    @Test
    void d834_aQualitativeTestWithItsExpectedResultIsSubmittedAndActivated() {
        tdrPalu("Négatif");
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.DRAFT);
        User director = userWithRole("ROLE_LAB_DIRECTOR");
        holdsRolesAtHospital(director);

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("tester");
            when(userRepository.findByUsername("tester")).thenReturn(Optional.of(director));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));
            when(repository.save(definition)).thenReturn(definition);
            when(mapper.toDto(definition)).thenReturn(responseDTO);

            service.processApprovalAction(defId, approvalReq("SUBMIT_FOR_QA"));
            assertThat(definition.getApprovalStatus()).isEqualTo(LabTestDefinitionApprovalStatus.PENDING_QA_REVIEW);

            definition.setApprovalStatus(LabTestDefinitionApprovalStatus.APPROVED);
            service.processApprovalAction(defId, approvalReq("ACTIVATE"));
            assertThat(definition.getApprovalStatus()).isEqualTo(LabTestDefinitionApprovalStatus.ACTIVE);
            assertThat(definition.getReferenceRanges()).isEmpty();
        }
    }

    /** QA D834: without a range AND without an expected answer it is still refused (D417 kept). */
    @Test
    void d834_aTestWithNeitherRangeNorExpectedResultIsStillRefused() {
        tdrPalu("   ");
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.DRAFT);
        User director = userWithRole("ROLE_LAB_DIRECTOR");
        holdsRolesAtHospital(director);

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("tester");
            when(userRepository.findByUsername("tester")).thenReturn(Optional.of(director));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));

            var req = approvalReq("SUBMIT_FOR_QA");
            assertThatThrownBy(() -> service.processApprovalAction(defId, req))
                .isInstanceOf(com.example.hms.exception.BusinessException.class);
            assertThat(definition.getApprovalStatus()).isEqualTo(LabTestDefinitionApprovalStatus.DRAFT);
        }
    }

    /**
     * QA D314 / D417 / D523: the sole director of the hospital who did the QA
     * review approves, and the audit row records the combined review.
     */
    @Test
    void processApproval_approve_byDirectorWhoReviewed_isAllowedAndAudited() {
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.PENDING_DIRECTOR_APPROVAL);
        User director = userWithRole("ROLE_LAB_DIRECTOR");
        definition.setReviewedById(director.getId());
        definition.setSubmittedById(UUID.randomUUID());
        holdsRolesAtHospital(director);
        when(assignmentRepository.countActiveUsersWithRoleCodeAtHospital(hospitalId, "ROLE_LAB_DIRECTOR")).thenReturn(1L);

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("tester");
            when(userRepository.findByUsername("tester")).thenReturn(Optional.of(director));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));
            when(repository.save(definition)).thenReturn(definition);
            when(mapper.toDto(definition)).thenReturn(responseDTO);

            service.processApprovalAction(defId, approvalReq("APPROVE"));

            assertThat(definition.getApprovalStatus()).isEqualTo(LabTestDefinitionApprovalStatus.APPROVED);
            verify(auditEventLogService).logEvent(org.mockito.ArgumentMatchers.argThat(
                e -> e.getEventDescription().contains("also completed the QA review")));
        }
    }

    /** QA D523: with two directors, the one who did the QA review cannot also approve. */
    @Test
    void processApproval_approve_byReviewerWhenTwoDirectors_isRefused() {
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.PENDING_DIRECTOR_APPROVAL);
        User director = userWithRole("ROLE_LAB_DIRECTOR");
        definition.setReviewedById(director.getId());
        definition.setSubmittedById(UUID.randomUUID());
        holdsRolesAtHospital(director);
        when(assignmentRepository.countActiveUsersWithRoleCodeAtHospital(hospitalId, "ROLE_LAB_DIRECTOR")).thenReturn(2L);

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("tester");
            when(userRepository.findByUsername("tester")).thenReturn(Optional.of(director));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));

            var req = approvalReq("APPROVE");
            assertThatThrownBy(() -> service.processApprovalAction(defId, req))
                .isInstanceOf(com.example.hms.exception.BusinessException.class)
                .hasFieldOrPropertyWithValue("messageKey", "lab.definition.fourEyes.approverNotReviewer");
            verify(repository, never()).save(org.mockito.ArgumentMatchers.any());
        }
    }

    /** QA D523: the super-admin has no exemption from the unknown-submitter refusal either. */
    @Test
    void processApproval_completeQaReview_bySuperAdmin_withUnknownSubmitter_isRefused() {
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.PENDING_QA_REVIEW);
        definition.setSubmittedById(null);
        User admin = userWithRole("ROLE_SUPER_ADMIN");

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("tester");
            when(userRepository.findByUsername("tester")).thenReturn(Optional.of(admin));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));

            var req = approvalReq("COMPLETE_QA_REVIEW");
            assertThatThrownBy(() -> service.processApprovalAction(defId, req))
                .isInstanceOf(com.example.hms.exception.BusinessException.class)
                .hasFieldOrPropertyWithValue("messageKey", "lab.definition.submitterUnknown");
            verify(repository, never()).save(org.mockito.ArgumentMatchers.any());
        }
    }

    /** QA D523: the super-admin who submitted cannot also complete the QA review. */
    @Test
    void processApproval_completeQaReview_bySuperAdminWhoSubmitted_isRefused() {
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.PENDING_QA_REVIEW);
        User admin = userWithRole("ROLE_SUPER_ADMIN");
        definition.setSubmittedById(admin.getId());

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("tester");
            when(userRepository.findByUsername("tester")).thenReturn(Optional.of(admin));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));

            var req = approvalReq("COMPLETE_QA_REVIEW");
            assertThatThrownBy(() -> service.processApprovalAction(defId, req))
                .isInstanceOf(com.example.hms.exception.BusinessException.class)
                .hasFieldOrPropertyWithValue("messageKey", "lab.definition.fourEyes.qaNotSubmitter");
        }
    }

    /** QA D523: the super-admin who did the QA review cannot also approve (not a sole director). */
    @Test
    void processApproval_approve_bySuperAdminWhoReviewed_isRefused() {
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.PENDING_DIRECTOR_APPROVAL);
        User admin = userWithRole("ROLE_SUPER_ADMIN");
        definition.setReviewedById(admin.getId());
        definition.setSubmittedById(UUID.randomUUID());
        lenient().when(assignmentRepository.countActiveUsersWithRoleCodeAtHospital(hospitalId, "ROLE_LAB_DIRECTOR")).thenReturn(0L);

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("tester");
            when(userRepository.findByUsername("tester")).thenReturn(Optional.of(admin));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));

            var req = approvalReq("APPROVE");
            assertThatThrownBy(() -> service.processApprovalAction(defId, req))
                .isInstanceOf(com.example.hms.exception.BusinessException.class)
                .hasFieldOrPropertyWithValue("messageKey", "lab.definition.fourEyes.approverNotReviewer");
        }
    }

    /** QA D523: a one-director hospital does not let the super-admin who reviewed also approve. */
    @Test
    void processApproval_approve_bySuperAdminWhoReviewed_atOneDirectorHospital_isRefused() {
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.PENDING_DIRECTOR_APPROVAL);
        User admin = userWithRole("ROLE_SUPER_ADMIN");
        definition.setReviewedById(admin.getId());
        definition.setSubmittedById(UUID.randomUUID());
        holdsRolesAtHospital(admin);
        lenient().when(assignmentRepository.countActiveUsersWithRoleCodeAtHospital(hospitalId, "ROLE_LAB_DIRECTOR")).thenReturn(1L);

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("tester");
            when(userRepository.findByUsername("tester")).thenReturn(Optional.of(admin));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));

            var req = approvalReq("APPROVE");
            assertThatThrownBy(() -> service.processApprovalAction(defId, req))
                .isInstanceOf(com.example.hms.exception.BusinessException.class)
                .hasFieldOrPropertyWithValue("messageKey", "lab.definition.fourEyes.approverNotReviewer");
        }
    }

    /** QA D314: the single-director exception never lets the submitter approve. */
    @Test
    void processApproval_approve_bySoleDirectorWhoSubmitted_isRefused() {
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.PENDING_DIRECTOR_APPROVAL);
        User director = userWithRole("ROLE_LAB_DIRECTOR");
        definition.setReviewedById(director.getId());
        definition.setSubmittedById(director.getId());
        holdsRolesAtHospital(director);

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("tester");
            when(userRepository.findByUsername("tester")).thenReturn(Optional.of(director));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));

            var req = approvalReq("APPROVE");
            assertThatThrownBy(() -> service.processApprovalAction(defId, req))
                .isInstanceOf(com.example.hms.exception.BusinessException.class);
        }
    }

    /** QA D213: the submitter cannot complete the QA review of their own submission. */
    @Test
    void processApproval_completeQaReview_bySubmitter_isRefused() {
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.PENDING_QA_REVIEW);
        User director = userWithRole("ROLE_LAB_DIRECTOR");
        definition.setSubmittedById(director.getId());
        holdsRolesAtHospital(director);

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("tester");
            when(userRepository.findByUsername("tester")).thenReturn(Optional.of(director));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));

            var req = approvalReq("COMPLETE_QA_REVIEW");
            assertThatThrownBy(() -> service.processApprovalAction(defId, req))
                .isInstanceOf(com.example.hms.exception.BusinessException.class);
        }
    }

    @Test
    void processApproval_activate_wrongStatus_throwsIllegalState() {
        // Must be APPROVED; PENDING_DIRECTOR_APPROVAL is wrong
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.PENDING_DIRECTOR_APPROVAL);
        User director = userWithRole("ROLE_LAB_DIRECTOR");
        holdsRolesAtHospital(director);

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("tester");
            when(userRepository.findByUsername("tester")).thenReturn(Optional.of(director));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));

            var req = approvalReq("ACTIVATE");
        assertThatThrownBy(() -> service.processApprovalAction(defId, req))
                    .isInstanceOf(IllegalStateException.class);
        }
    }

    // ── REJECT ───────────────────────────────────────────────────────────

    @Test
    void processApproval_reject_fromPendingQa_success() {
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.PENDING_QA_REVIEW);
        User director = userWithRole("ROLE_LAB_DIRECTOR");
        holdsRolesAtHospital(director);

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("tester");
            when(userRepository.findByUsername("tester")).thenReturn(Optional.of(director));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));
            when(repository.save(definition)).thenReturn(definition);
            when(mapper.toDto(definition)).thenReturn(responseDTO);

            service.processApprovalAction(defId, approvalReq("REJECT", "Missing CLSI validation"));

            assertThat(definition.getApprovalStatus()).isEqualTo(LabTestDefinitionApprovalStatus.REJECTED);
            assertThat(definition.getRejectionReason()).isEqualTo("Missing CLSI validation");
            assertThat(definition.isActive()).isFalse();
        }
    }

    @Test
    void processApproval_reject_noReason_throwsIllegalArgument() {
        // QA D1299 (round 28; assertion changed): the refusal names its field (FieldBusinessException, still 400).
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.PENDING_QA_REVIEW);
        User director = userWithRole("ROLE_LAB_DIRECTOR");
        holdsRolesAtHospital(director);

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("tester");
            when(userRepository.findByUsername("tester")).thenReturn(Optional.of(director));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));

            var req = approvalReq("REJECT");
        assertThatThrownBy(() -> service.processApprovalAction(defId, req))
                    .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                    .hasMessageContaining("rejection reason");
        }
    }

    @Test
    void processApproval_reject_blankReason_throwsIllegalArgument() {
        // QA D1299 (round 28; assertion changed): the refusal names its field (FieldBusinessException, still 400).
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.PENDING_QA_REVIEW);
        User director = userWithRole("ROLE_LAB_DIRECTOR");
        holdsRolesAtHospital(director);

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("tester");
            when(userRepository.findByUsername("tester")).thenReturn(Optional.of(director));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));

            var req = approvalReq("REJECT", "   ");
        assertThatThrownBy(() -> service.processApprovalAction(defId, req))
                    .isInstanceOf(com.example.hms.exception.FieldBusinessException.class);
        }
    }

    @Test
    void processApproval_reject_fromDraft_throwsIllegalState() {
        // REJECT is only allowed from PENDING_* states
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.DRAFT);
        User director = userWithRole("ROLE_LAB_DIRECTOR");
        holdsRolesAtHospital(director);

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("tester");
            when(userRepository.findByUsername("tester")).thenReturn(Optional.of(director));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));

            var req = approvalReq("REJECT", "reason");
        assertThatThrownBy(() -> service.processApprovalAction(defId, req))
                    .isInstanceOf(IllegalStateException.class);
        }
    }

    // ── RETIRE ───────────────────────────────────────────────────────────

    @Test
    void processApproval_retire_fromActive_success() {
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.ACTIVE);
        definition.setActive(true);
        User director = userWithRole("ROLE_LAB_DIRECTOR");
        holdsRolesAtHospital(director);

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("tester");
            when(userRepository.findByUsername("tester")).thenReturn(Optional.of(director));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));
            when(repository.save(definition)).thenReturn(definition);
            when(mapper.toDto(definition)).thenReturn(responseDTO);

            service.processApprovalAction(defId, approvalReq("RETIRE"));

            assertThat(definition.getApprovalStatus()).isEqualTo(LabTestDefinitionApprovalStatus.RETIRED);
            assertThat(definition.isActive()).isFalse();
        }
    }

    @Test
    void processApproval_retire_wrongStatus_throwsIllegalState() {
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.DRAFT);
        User director = userWithRole("ROLE_LAB_DIRECTOR");
        holdsRolesAtHospital(director);

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("tester");
            when(userRepository.findByUsername("tester")).thenReturn(Optional.of(director));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));

            var req = approvalReq("RETIRE");
        assertThatThrownBy(() -> service.processApprovalAction(defId, req))
                    .isInstanceOf(IllegalStateException.class);
        }
    }

    @Test
    void processApproval_directorOfAnotherHospital_isRefused() {
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.PENDING_DIRECTOR_APPROVAL);
        // A LAB_DIRECTOR role exists, but not at this definition's hospital.
        User director = userWithRole("ROLE_LAB_DIRECTOR");

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("tester");
            when(userRepository.findByUsername("tester")).thenReturn(Optional.of(director));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));

            var req = approvalReq("APPROVE");
            assertThatThrownBy(() -> service.processApprovalAction(defId, req))
                    .isInstanceOf(AccessDeniedException.class);
        }
    }

    @Test
    void processApproval_globalDefinition_isTheSuperAdminsWorkflow() {
        definition.setHospital(null);
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.PENDING_DIRECTOR_APPROVAL);
        User director = userWithRole("ROLE_LAB_DIRECTOR");

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("tester");
            when(userRepository.findByUsername("tester")).thenReturn(Optional.of(director));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));

            var req = approvalReq("APPROVE");
            assertThatThrownBy(() -> service.processApprovalAction(defId, req))
                    .isInstanceOf(AccessDeniedException.class);
        }
    }

    // ── Unknown action / error cases ─────────────────────────────────────

    @Test
    void processApproval_unknownAction_throwsIllegalArgument() {
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.DRAFT);
        User admin = userWithRole("ROLE_SUPER_ADMIN");

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("tester");
            when(userRepository.findByUsername("tester")).thenReturn(Optional.of(admin));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));

            var req = approvalReq("MAGIC_SPELL");
        assertThatThrownBy(() -> service.processApprovalAction(defId, req))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("Unknown approval action");
        }
    }

    @Test
    void processApproval_definitionNotFound_throwsEntityNotFound() {
        User admin = userWithRole("ROLE_SUPER_ADMIN");

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("tester");
            when(userRepository.findByUsername("tester")).thenReturn(Optional.of(admin));
            when(repository.findById(defId)).thenReturn(Optional.empty());

            var req = approvalReq("SUBMIT_FOR_QA");
        assertThatThrownBy(() -> service.processApprovalAction(defId, req))
                    .isInstanceOf(ResourceNotFoundException.class);
        }
    }

    @Test
    void processApproval_unauthenticated_throwsAccessDenied() {
        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn(null);

            var req = approvalReq("SUBMIT_FOR_QA");
        assertThatThrownBy(() -> service.processApprovalAction(defId, req))
                    .isInstanceOf(AccessDeniedException.class)
                    .hasMessageContaining("Unauthenticated");
        }
    }

    // ── QA D705 / D721: unit, sample type, code and LOINC lock with the ranges ──

    /** The exact report: LAB_DIRECTOR_A PUTs GLY-A (ACTIVE, mmol/L) with unit g/L. */
    @Test
    void update_activeDefinition_unitChangedByDirector_isRefusedAndNothingIsSaved() {
        definition.setAssignment(assignment);
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.ACTIVE);
        definition.setUnit("mmol/L");
        definition.setSampleType("Plasma");
        User director = userWithRole("ROLE_LAB_DIRECTOR");
        managesHospital(director);
        requestDTO.setUnit("g/L");
        requestDTO.setSampleType("Plasma");
        requestDTO.setReferenceRanges(null);

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("tester");
            when(userRepository.findByUsername("tester")).thenReturn(Optional.of(director));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));

            assertThatThrownBy(() -> service.update(defId, requestDTO))
                .isInstanceOf(IllegalStateException.class);
            assertThat(definition.getUnit()).isEqualTo("mmol/L");
            verify(repository, never()).save(org.mockito.ArgumentMatchers.any());
            verify(mapper, never()).updateEntityFromDto(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
        }
    }

    /** D721: after QA (pending director approval) the sample type no longer moves. */
    @Test
    void update_lockedStatuses_sampleTypeOrLoincOrCodeChange_isRefused() {
        definition.setAssignment(assignment);
        definition.setUnit("mmol/L");
        definition.setSampleType("Plasma");
        definition.setLoincCode("2345-7");
        User director = userWithRole("ROLE_LAB_DIRECTOR");
        managesHospital(director);
        requestDTO.setReferenceRanges(null);
        requestDTO.setUnit("mmol/L");

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("tester");
            when(userRepository.findByUsername("tester")).thenReturn(Optional.of(director));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));
            for (LabTestDefinitionApprovalStatus status : EnumSet.of(
                    LabTestDefinitionApprovalStatus.PENDING_QA_REVIEW,
                    LabTestDefinitionApprovalStatus.PENDING_DIRECTOR_APPROVAL,
                    LabTestDefinitionApprovalStatus.APPROVED,
                    LabTestDefinitionApprovalStatus.ACTIVE)) {
                definition.setApprovalStatus(status);
                requestDTO.setSampleType("Plasma");
                requestDTO.setTestCode("CBC");
                requestDTO.setLoincCode("2345-7");
                requestDTO.setCulture(true);
                assertThatThrownBy(() -> service.update(defId, requestDTO)).isInstanceOf(IllegalStateException.class);
                requestDTO.setCulture(null);
                requestDTO.setSampleType("Serum");
                requestDTO.setLoincCode("2345-7");
                assertThatThrownBy(() -> service.update(defId, requestDTO)).isInstanceOf(IllegalStateException.class);
                requestDTO.setSampleType("Plasma");
                requestDTO.setTestCode("CBC2");
                assertThatThrownBy(() -> service.update(defId, requestDTO)).isInstanceOf(IllegalStateException.class);
                requestDTO.setTestCode("CBC");
                requestDTO.setLoincCode("2339-0");
                assertThatThrownBy(() -> service.update(defId, requestDTO)).isInstanceOf(IllegalStateException.class);
                requestDTO.setLoincCode("2345-7");
                requestDTO.setQualitativeChoices("Positive\nNegative");
                assertThatThrownBy(() -> service.update(defId, requestDTO)).isInstanceOf(IllegalStateException.class);
                requestDTO.setQualitativeChoices(null);
            }
            verify(repository, never()).save(org.mockito.ArgumentMatchers.any());
        }
    }

    /** Paths that must keep working: a name edit of a live test, and any edit of a draft. */
    @Test
    void update_activeNameOnly_andDraftUnit_areAllowed() {
        definition.setAssignment(assignment);
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.ACTIVE);
        definition.setUnit("mmol/L");
        definition.setSampleType("Plasma");
        User director = userWithRole("ROLE_LAB_DIRECTOR");
        managesHospital(director);
        requestDTO.setReferenceRanges(null);
        requestDTO.setUnit(" mmol/L ");
        requestDTO.setSampleType("Plasma");
        requestDTO.setName("Glycemie a jeun");

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("tester");
            when(userRepository.findByUsername("tester")).thenReturn(Optional.of(director));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));
            when(repository.save(definition)).thenReturn(definition);
            when(mapper.toDto(definition)).thenReturn(responseDTO);

            assertThat(service.update(defId, requestDTO)).isNotNull();
            definition.setApprovalStatus(LabTestDefinitionApprovalStatus.DRAFT);
            requestDTO.setUnit("g/L");
            assertThat(service.update(defId, requestDTO)).isNotNull();
            definition.setApprovalStatus(LabTestDefinitionApprovalStatus.REJECTED);
            assertThat(service.update(defId, requestDTO)).isNotNull();
        }
    }

    /** QA D6501: a culture or a blood grouping is never a bedside test, so it is never marked point-of-care. */
    @Test
    void d6501_aCultureOrAGroupingCannotBeMarkedPointOfCare() {
        definition.setAssignment(assignment);
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.DRAFT);
        User director = userWithRole("ROLE_LAB_DIRECTOR");
        managesHospital(director);
        requestDTO.setReferenceRanges(null);
        requestDTO.setPointOfCare(true);
        // The mapper applies the request, as the real one does: a real false -> true mark.
        org.mockito.Mockito.doAnswer(inv -> {
            LabTestDefinition target = inv.getArgument(1);
            target.setPointOfCare(Boolean.TRUE.equals(requestDTO.getPointOfCare()));
            return null;
        }).when(mapper).updateEntityFromDto(any(), any());

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("tester");
            when(userRepository.findByUsername("tester")).thenReturn(Optional.of(director));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));
            for (boolean culture : new boolean[] {true, false}) {
                definition.setPointOfCare(false);
                definition.setCulture(culture);
                definition.setBloodGrouping(!culture);
                assertThatThrownBy(() -> service.update(defId, requestDTO))
                    .isInstanceOf(com.example.hms.exception.FieldBusinessException.class);
            }
            verify(repository, never()).save(any());
            verify(auditEventLogService, never()).logEvent(any());

            definition.setPointOfCare(false);
            definition.setCulture(false);
            definition.setBloodGrouping(false);
            definition.setName("TDR paludisme");
            when(repository.save(definition)).thenReturn(definition);
            when(mapper.toDto(definition)).thenReturn(responseDTO);
            assertThat(service.update(defId, requestDTO)).isNotNull();
            assertThat(definition.isPointOfCare()).isTrue();
        }
    }

    /** QA D6501: the same refusal on create, before anything is saved. */
    @Test
    void d6501_aNewCultureOrGroupingCannotBeMarkedPointOfCare() {
        User director = userWithRole("ROLE_LAB_DIRECTOR");
        requestDTO.setPointOfCare(true);
        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            holdsRolesAtHospital(director);
            sec.when(SecurityUtils::getCurrentUsername).thenReturn(director.getUsername());
            when(userRepository.findByUsername(director.getUsername())).thenReturn(Optional.of(director));
            when(assignmentRepository.findById(assignmentUUID)).thenReturn(Optional.of(assignment));
            assignment.setUser(director);
            when(mapper.toEntity(requestDTO, assignment)).thenReturn(definition);
            definition.setPointOfCare(true);
            for (boolean culture : new boolean[] {true, false}) {
                definition.setCulture(culture);
                definition.setBloodGrouping(!culture);
                assertThatThrownBy(() -> service.create(requestDTO))
                    .isInstanceOf(com.example.hms.exception.FieldBusinessException.class);
            }
            verify(repository, never()).save(any());
            verify(auditEventLogService, never()).logEvent(any());
        }
    }

    /** QA D6501 review: a director's new point-of-care test is created and audited. */
    @Test
    void d6501_aDirectorCreatesAPointOfCareTest_andItIsAudited() {
        User director = userWithRole("ROLE_LAB_DIRECTOR");
        requestDTO.setPointOfCare(true);
        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            holdsRolesAtHospital(director);
            sec.when(SecurityUtils::getCurrentUsername).thenReturn(director.getUsername());
            when(userRepository.findByUsername(director.getUsername())).thenReturn(Optional.of(director));
            when(assignmentRepository.findById(assignmentUUID)).thenReturn(Optional.of(assignment));
            assignment.setUser(director);
            definition.setHospital(null);
            definition.setPointOfCare(true);
            definition.setName("TDR paludisme");
            when(mapper.toEntity(requestDTO, assignment)).thenReturn(definition);
            when(repository.save(definition)).thenReturn(definition);
            when(mapper.toDto(definition)).thenReturn(responseDTO);

            assertThat(service.create(requestDTO)).isNotNull();

            org.mockito.ArgumentCaptor<com.example.hms.payload.dto.AuditEventRequestDTO> audit =
                org.mockito.ArgumentCaptor.forClass(com.example.hms.payload.dto.AuditEventRequestDTO.class);
            verify(auditEventLogService).logEvent(audit.capture());
            assertThat(audit.getValue().getEventDescription()).isEqualTo("Lab test marked point-of-care");
            assertThat(audit.getValue().getUserId()).isEqualTo(director.getId());
            assertThat(audit.getValue().getHospitalId()).isEqualTo(hospitalId);
        }
    }

    /** QA D6501: a new test is marked point-of-care by the lab director only. */
    @Test
    void d6501_aNonDirectorCannotCreateAPointOfCareTest() {
        User scientist = userWithRole("ROLE_LAB_SCIENTIST");
        requestDTO.setPointOfCare(true);
        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            holdsRolesAtHospital(scientist);
            sec.when(SecurityUtils::getCurrentUsername).thenReturn(scientist.getUsername());
            when(userRepository.findByUsername(scientist.getUsername())).thenReturn(Optional.of(scientist));
            when(assignmentRepository.findById(assignmentUUID)).thenReturn(Optional.of(assignment));
            assignment.setUser(scientist);

            assertThatThrownBy(() -> service.create(requestDTO)).isInstanceOf(AccessDeniedException.class);
            verify(repository, never()).save(any());
        }
    }

    // ── QA D159: reviewed ranges do not move without a new review ─────────

    private LabTestReferenceRangeDTO glucoseRangeDto(double max) {
        LabTestReferenceRangeDTO dto = new LabTestReferenceRangeDTO();
        dto.setMinValue(3.9);
        dto.setMaxValue(max);
        dto.setUnit("mmol/L");
        dto.setGender("ALL");
        return dto;
    }

    private com.example.hms.model.LabTestReferenceRange glucoseRange(double max) {
        return com.example.hms.model.LabTestReferenceRange.builder()
            .minValue(3.9).maxValue(max).unit("mmol/L").gender("ALL").build();
    }

    @Test
    void updateReferenceRanges_ofAnActiveDefinition_isRefusedAndNothingIsSaved() {
        definition.setHospital(null);
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.ACTIVE);
        definition.setReferenceRanges(new java.util.ArrayList<>(List.of(glucoseRange(6.1))));
        User admin = userWithRole("ROLE_SUPER_ADMIN");
        LabTestReferenceRangeDTO widened = glucoseRangeDto(9.0);

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("tester");
            when(userRepository.findByUsername("tester")).thenReturn(Optional.of(admin));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));
            when(mapper.mapRangeDtosToEntities(List.of(widened)))
                .thenReturn(new java.util.ArrayList<>(List.of(glucoseRange(9.0))));

            List<LabTestReferenceRangeDTO> widenedRanges = List.of(widened);
            assertThatThrownBy(() -> service.updateReferenceRanges(defId, widenedRanges))
                .isInstanceOf(IllegalStateException.class)
                .satisfies(e -> assertThat(e.getMessage()).containsAnyOf("ACTIVE", "Active"));
            assertThat(definition.getReferenceRanges()).containsExactly(glucoseRange(6.1));
            verify(repository, never()).save(org.mockito.ArgumentMatchers.any());
        }
    }

    /** QA D742: the ranges lock names the status in the reader's language, like the clinical-fields lock. */
    @Test
    void updateReferenceRanges_lockMessage_namesTheStatusInFrenchNotTheEnum() throws Exception {
        definition.setHospital(null);
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.PENDING_QA_REVIEW);
        definition.setReferenceRanges(new java.util.ArrayList<>(List.of(glucoseRange(6.1))));
        User admin = userWithRole("ROLE_SUPER_ADMIN");
        LabTestReferenceRangeDTO widened = glucoseRangeDto(9.0);
        org.springframework.context.support.ResourceBundleMessageSource bundle =
            new org.springframework.context.support.ResourceBundleMessageSource();
        bundle.setBasenames("i18n/messages-lab");
        bundle.setDefaultEncoding("UTF-8");
        bundle.setFallbackToSystemLocale(false);
        java.lang.reflect.Field field = com.example.hms.utility.MessageUtil.class.getDeclaredField("messageSource");
        field.setAccessible(true);
        org.springframework.context.MessageSource previous = (org.springframework.context.MessageSource) field.get(null);
        com.example.hms.utility.MessageUtil.setMessageSource(bundle);
        org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.FRENCH);

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("tester");
            when(userRepository.findByUsername("tester")).thenReturn(Optional.of(admin));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));
            when(mapper.mapRangeDtosToEntities(List.of(widened)))
                .thenReturn(new java.util.ArrayList<>(List.of(glucoseRange(9.0))));

            List<LabTestReferenceRangeDTO> widenedRanges = List.of(widened);
            assertThatThrownBy(() -> service.updateReferenceRanges(defId, widenedRanges))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("En attente de revue qualité")
                .hasMessageNotContaining("PENDING_QA_REVIEW");
        } finally {
            com.example.hms.utility.MessageUtil.setMessageSource(previous);
            org.springframework.context.i18n.LocaleContextHolder.resetLocaleContext();
        }
    }

    @Test
    void update_ofAnActiveDefinition_withTheSameRanges_isAllowed() {
        definition.setHospital(null);
        definition.setAssignment(null);
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.ACTIVE);
        definition.setReferenceRanges(new java.util.ArrayList<>(List.of(glucoseRange(6.1))));
        User admin = userWithRole("ROLE_SUPER_ADMIN");
        requestDTO.setAssignmentId(null);
        requestDTO.setReferenceRanges(List.of(glucoseRangeDto(6.1)));

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("admin");
            when(userRepository.findByUsername("admin")).thenReturn(Optional.of(admin));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));
            when(mapper.mapRangeDtosToEntities(requestDTO.getReferenceRanges()))
                .thenReturn(new java.util.ArrayList<>(List.of(glucoseRange(6.1))));
            when(repository.save(definition)).thenReturn(definition);
            when(mapper.toDto(definition)).thenReturn(responseDTO);

            assertThat(service.update(defId, requestDTO)).isNotNull();
        }
    }

    @Test
    void update_ofAnActiveDefinition_withNewRanges_isRefused() {
        definition.setHospital(null);
        definition.setAssignment(null);
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.ACTIVE);
        definition.setReferenceRanges(new java.util.ArrayList<>(List.of(glucoseRange(6.1))));
        User admin = userWithRole("ROLE_SUPER_ADMIN");
        requestDTO.setAssignmentId(null);
        requestDTO.setReferenceRanges(List.of(glucoseRangeDto(9.0)));

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("admin");
            when(userRepository.findByUsername("admin")).thenReturn(Optional.of(admin));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));
            when(mapper.mapRangeDtosToEntities(requestDTO.getReferenceRanges()))
                .thenReturn(new java.util.ArrayList<>(List.of(glucoseRange(9.0))));

            assertThatThrownBy(() -> service.update(defId, requestDTO))
                .isInstanceOf(IllegalStateException.class);
            verify(repository, never()).save(org.mockito.ArgumentMatchers.any());
        }
    }

    @Test
    void update_cannotSwitchOnADefinitionTheWorkflowHasNotActivated() {
        definition.setHospital(null);
        definition.setAssignment(null);
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.DRAFT);
        definition.setActive(false);
        User admin = userWithRole("ROLE_SUPER_ADMIN");
        requestDTO.setAssignmentId(null);
        requestDTO.setActive(true);

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("admin");
            when(userRepository.findByUsername("admin")).thenReturn(Optional.of(admin));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));

            assertThatThrownBy(() -> service.update(defId, requestDTO))
                .isInstanceOf(IllegalStateException.class);
            verify(repository, never()).save(org.mockito.ArgumentMatchers.any());
        }
    }

    // ── updateReferenceRanges ────────────────────────────────────────────

    @Test
    void updateReferenceRanges_globalDef_superAdmin_success() {
        definition.setHospital(null);
        User admin = userWithRole("ROLE_SUPER_ADMIN");

        LabTestReferenceRangeDTO rangeDTO = new LabTestReferenceRangeDTO();
        rangeDTO.setMinValue(3.5);
        rangeDTO.setMaxValue(5.5);
        rangeDTO.setUnit("g/dL");
        rangeDTO.setGender("ALL");

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("tester");
            when(userRepository.findByUsername("tester")).thenReturn(Optional.of(admin));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));
            when(mapper.mapRangeDtosToEntities(List.of(rangeDTO))).thenReturn(
                new java.util.ArrayList<>(List.of(
                    com.example.hms.model.LabTestReferenceRange.builder()
                        .minValue(3.5).maxValue(5.5).unit("g/dL").gender("ALL").build()
                ))
            );
            when(repository.save(definition)).thenReturn(definition);
            when(mapper.toDto(definition)).thenReturn(responseDTO);

            LabTestDefinitionResponseDTO result = service.updateReferenceRanges(defId, List.of(rangeDTO));

            assertThat(result).isNotNull();
            assertThat(definition.getReferenceRanges()).hasSize(1);
            assertThat(definition.getReferenceRanges().get(0).getUnit()).isEqualTo("g/dL");
            verify(repository).save(definition);
        }
    }

    @Test
    void updateReferenceRanges_nullRanges_clearsExisting() {
        definition.setHospital(null);
        definition.setReferenceRanges(new java.util.ArrayList<>(
            List.of(com.example.hms.model.LabTestReferenceRange.builder().unit("mg/dL").build())));
        User admin = userWithRole("ROLE_SUPER_ADMIN");

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("tester");
            when(userRepository.findByUsername("tester")).thenReturn(Optional.of(admin));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));
            when(mapper.mapRangeDtosToEntities(null)).thenReturn(new java.util.ArrayList<>());
            when(repository.save(definition)).thenReturn(definition);
            when(mapper.toDto(definition)).thenReturn(responseDTO);

            service.updateReferenceRanges(defId, null);

            assertThat(definition.getReferenceRanges()).isEmpty();
        }
    }

    @Test
    void updateReferenceRanges_unauthenticated_throwsAccessDenied() {
        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn(null);

            assertThatThrownBy(() -> service.updateReferenceRanges(defId, List.of()))
                    .isInstanceOf(AccessDeniedException.class)
                    .hasMessageContaining("Unauthenticated");
        }
    }

    @Test
    void updateReferenceRanges_notFound_throwsEntityNotFound() {
        User admin = userWithRole("ROLE_SUPER_ADMIN");

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("tester");
            when(userRepository.findByUsername("tester")).thenReturn(Optional.of(admin));
            when(repository.findById(defId)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.updateReferenceRanges(defId, List.of()))
                    .isInstanceOf(ResourceNotFoundException.class);
        }
    }

    // ── exportPdf ────────────────────────────────────────────────────────

    @Test
    void exportPdf_noHospitalContext_returnsBytes() {
        HospitalContextHolder.setContext(HospitalContext.builder().superAdmin(true).build());
        when(repository.findAll()).thenReturn(List.of(definition));

        byte[] result = service.exportPdf();

        assertThat(result).isNotNull();
        assertThat(result).hasSizeGreaterThan(0);
        // PDF magic bytes: %PDF
        assertThat(result[0]).isEqualTo((byte) '%');
        assertThat(result[1]).isEqualTo((byte) 'P');
        assertThat(result[2]).isEqualTo((byte) 'D');
        assertThat(result[3]).isEqualTo((byte) 'F');
    }

    @Test
    void exportPdf_isReadableAndKeepsFrenchAccents() throws Exception {
        HospitalContextHolder.setContext(HospitalContext.builder().superAdmin(true).build());
        definition.setName("Numération globulaire à jeun");
        when(repository.findAll()).thenReturn(List.of(definition));

        byte[] result = service.exportPdf();

        try (org.apache.pdfbox.pdmodel.PDDocument doc = org.apache.pdfbox.pdmodel.PDDocument.load(result)) {
            String text = new org.apache.pdfbox.text.PDFTextStripper().getText(doc);
            assertThat(text)
                .contains("Lab Test Definitions Report", "Generated:", "Test Code", "TAT (min)")
                .contains("Numération globulaire à jeun");
        }
    }

    @Test
    void exportPdf_repeatsColumnHeadingsOnEveryPage() throws Exception {
        HospitalContextHolder.setContext(HospitalContext.builder().superAdmin(true).build());
        when(repository.findAll()).thenReturn(java.util.Collections.nCopies(150, definition));

        byte[] result = service.exportPdf();

        try (org.apache.pdfbox.pdmodel.PDDocument doc = org.apache.pdfbox.pdmodel.PDDocument.load(result)) {
            assertThat(doc.getNumberOfPages()).isGreaterThan(1);
            org.apache.pdfbox.text.PDFTextStripper stripper = new org.apache.pdfbox.text.PDFTextStripper();
            for (int page = 1; page <= doc.getNumberOfPages(); page++) {
                stripper.setStartPage(page);
                stripper.setEndPage(page);
                assertThat(stripper.getText(doc)).as("page %d", page).contains("Test Code", "TAT (min)");
            }
        }
    }

    @Test
    void exportPdf_emptyDefinitions_returnsValidPdf() {
        HospitalContextHolder.setContext(HospitalContext.builder().superAdmin(true).build());
        when(repository.findAll()).thenReturn(List.of());

        byte[] result = service.exportPdf();

        assertThat(result).isNotNull();
        assertThat(result).hasSizeGreaterThan(0);
    }

    @Test
    void exportPdf_nonSuperAdminWithoutAHospital_exportsTheGlobalCatalogOnly() {
        when(repository.findVisibleAt(null)).thenReturn(List.of());

        assertThat(service.exportPdf()).isNotEmpty();
        verify(repository, never()).findAll();
    }

    @Test
    void exportPdf_superAdminInGlobalView_ignoresAnUnpinnedActiveHospital() {
        when(actingScopeResolver.current()).thenReturn(new ActingScope.Global(UUID.randomUUID()));
        HospitalContextHolder.setContext(HospitalContext.builder().superAdmin(true).activeHospitalId(hospitalId).build());
        when(repository.findAll()).thenReturn(List.of(definition));

        assertThat(service.exportPdf()).isNotEmpty();
        verify(repository, never()).findByHospital_IdAndActiveTrue(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void exportPdf_usesReaderLanguageAndHospital() throws Exception {
        when(actingScopeResolver.current()).thenReturn(new ActingScope.Pinned(hospitalId, ActingScope.Source.REQUESTED));
        hospital.setName("Example");
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        com.example.hms.utility.MessageUtil.setMessageSource(com.example.hms.i18n.TestMessageSources.bundles());
        org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.FRENCH);
        try (var doc = org.apache.pdfbox.pdmodel.PDDocument.load(service.exportPdf())) {
            assertThat(new org.apache.pdfbox.text.PDFTextStripper().getText(doc))
                .contains("Catalogue des analyses", "Example").doesNotContain("Test Code");
        } finally {
            org.springframework.context.i18n.LocaleContextHolder.resetLocaleContext();
        }
    }

    @Test
    void exportPdf_pinnedScope_exportsThatHospitalOnly() {
        when(actingScopeResolver.current()).thenReturn(new ActingScope.Pinned(hospitalId, ActingScope.Source.REQUESTED));
        when(repository.findByHospital_IdAndActiveTrue(hospitalId)).thenReturn(List.of(definition));
        when(repository.findByHospitalIsNullAndActiveTrue()).thenReturn(List.of());

        assertThat(service.exportPdf()).isNotEmpty();
        verify(repository, never()).findAll();
    }

    /** QA D417: a definition without a range cannot enter review (it would come out stuck). */
    @Test
    void processApproval_submit_withoutReferenceRanges_isRefused() {
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.DRAFT);
        definition.getReferenceRanges().clear();
        User director = userWithRole("ROLE_LAB_DIRECTOR");
        holdsRolesAtHospital(director);

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("tester");
            when(userRepository.findByUsername("tester")).thenReturn(Optional.of(director));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));

            var req = approvalReq("SUBMIT_FOR_QA");
            assertThatThrownBy(() -> service.processApprovalAction(defId, req))
                .isInstanceOf(com.example.hms.exception.BusinessException.class)
                .hasMessageContaining("reference range");
            assertThat(definition.getApprovalStatus()).isEqualTo(LabTestDefinitionApprovalStatus.DRAFT);
        }
    }

    /** QA D417: an APPROVED definition with no range can be sent back, then resubmitted. */
    @Test
    void processApproval_reject_fromApproved_isAllowed() {
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.APPROVED);
        definition.getReferenceRanges().clear();
        User director = userWithRole("ROLE_LAB_DIRECTOR");
        holdsRolesAtHospital(director);

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("tester");
            when(userRepository.findByUsername("tester")).thenReturn(Optional.of(director));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));
            when(repository.save(definition)).thenReturn(definition);
            when(mapper.toDto(definition)).thenReturn(responseDTO);

            service.processApprovalAction(defId, approvalReq("REJECT", "Range missing"));

            assertThat(definition.getApprovalStatus()).isEqualTo(LabTestDefinitionApprovalStatus.REJECTED);
        }
    }

    // ── QA D1120: versions and duplicate codes ───────────────────────────

    /** A second live definition with the same code is refused clearly, not accepted silently. */
    @Test
    void d1120_aDuplicateCodeIsRefused() {
        LabTestDefinition live = LabTestDefinition.builder().testCode("CBC").name("CBC").build();
        live.setId(UUID.randomUUID());
        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("admin");
            when(userRepository.findByUsername("admin")).thenReturn(Optional.of(currentUser));
            when(assignmentRepository.findById(assignmentUUID)).thenReturn(Optional.of(assignment));
            assignment.setUser(currentUser);
            managesHospital(currentUser);
            when(repository.findLiveByCodeAtHospital("CBC", hospitalId)).thenReturn(List.of(live));

            assertThatThrownBy(() -> service.create(requestDTO))
                .isInstanceOf(com.example.hms.exception.ConflictException.class)
                .hasMessageContaining("CBC")
                .hasMessageContaining("new version");
            verify(repository, never()).save(any());
        }
    }

    /** An ACTIVE definition gets a linked DRAFT copy: same code, ranges copied, version + 1. */
    @Test
    void d1120_aNewVersionIsALinkedDraftCopy() {
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.ACTIVE);
        definition.setUnit("g/L");
        definition.setPointOfCare(true);
        definition.setCulture(true);
        definition.setQualitativeChoices("Positive\nNegative");
        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("admin");
            when(userRepository.findByUsername("admin")).thenReturn(Optional.of(currentUser));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));
            lenient().when(assignmentRepository.existsActiveByUserAndHospitalAndAnyRoleCode(
                eq(currentUser.getId()), eq(hospitalId), anySet())).thenReturn(true);
            actingAt(hospitalId);
            when(repository.findBySupersedesDefinitionId(defId)).thenReturn(List.of());
            when(repository.save(any(LabTestDefinition.class))).thenAnswer(inv -> inv.getArgument(0));

            service.createNewVersion(defId);

            org.mockito.ArgumentCaptor<LabTestDefinition> saved =
                org.mockito.ArgumentCaptor.forClass(LabTestDefinition.class);
            verify(repository).save(saved.capture());
            LabTestDefinition next = saved.getValue();
            assertThat(next.getTestCode()).isEqualTo("CBC");
            assertThat(next.getApprovalStatus()).isEqualTo(LabTestDefinitionApprovalStatus.DRAFT);
            assertThat(next.isActive()).isFalse();
            assertThat(next.isCulture()).isTrue();
            assertThat(next.getQualitativeChoices()).isEqualTo("Positive\nNegative");
            assertThat(next.getSupersedesDefinitionId()).isEqualTo(defId);
            assertThat(next.getVersionNumber()).isEqualTo(2);
            assertThat(next.getHospital()).isSameAs(hospital);
            assertThat(next.getUnit()).isEqualTo("g/L");
            assertThat(next.isPointOfCare()).isTrue();
            assertThat(next.getReferenceRanges()).hasSize(1);
            assertThat(next.getReferenceRanges().get(0)).as("a copy, never the live range itself")
                .isNotSameAs(definition.getReferenceRanges().get(0))
                .isEqualTo(definition.getReferenceRanges().get(0));
            assertThat(definition.getApprovalStatus())
                .as("the live version stays live until the new one is activated")
                .isEqualTo(LabTestDefinitionApprovalStatus.ACTIVE);
        }
    }

    @Test
    void d1120_onlyAnActiveDefinitionIsVersioned_andOneAtATime() {
        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("admin");
            when(userRepository.findByUsername("admin")).thenReturn(Optional.of(currentUser));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));
            lenient().when(assignmentRepository.existsActiveByUserAndHospitalAndAnyRoleCode(
                eq(currentUser.getId()), eq(hospitalId), anySet())).thenReturn(true);
            actingAt(hospitalId);

            definition.setApprovalStatus(LabTestDefinitionApprovalStatus.DRAFT);
            assertThatThrownBy(() -> service.createNewVersion(defId))
                .isInstanceOf(com.example.hms.exception.ConflictException.class);

            definition.setApprovalStatus(LabTestDefinitionApprovalStatus.ACTIVE);
            LabTestDefinition inProgress = LabTestDefinition.builder().testCode("CBC").name("CBC")
                .approvalStatus(LabTestDefinitionApprovalStatus.PENDING_QA_REVIEW).build();
            when(repository.findBySupersedesDefinitionId(defId)).thenReturn(List.of(inProgress));
            assertThatThrownBy(() -> service.createNewVersion(defId))
                .isInstanceOf(com.example.hms.exception.ConflictException.class)
                .hasMessageContaining("already in progress");
            verify(repository, never()).save(any());
        }
    }

    /** Activating a version retires the one it replaces, so the code is live once. */
    @Test
    void d1120_activatingAVersionRetiresTheOneItReplaces() {
        LabTestDefinition previous = LabTestDefinition.builder().testCode("CBC").name("CBC")
            .approvalStatus(LabTestDefinitionApprovalStatus.ACTIVE).active(true).build();
        UUID previousId = UUID.randomUUID();
        previous.setId(previousId);
        previous.setHospital(hospital);
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.APPROVED);
        definition.setSupersedesDefinitionId(previousId);
        definition.setVersionNumber(2);
        User director = userWithRole("ROLE_LAB_DIRECTOR");
        holdsRolesAtHospital(director);

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("tester");
            when(userRepository.findByUsername("tester")).thenReturn(Optional.of(director));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));
            when(repository.findById(previousId)).thenReturn(Optional.of(previous));
            when(repository.save(any(LabTestDefinition.class))).thenAnswer(inv -> inv.getArgument(0));
            when(mapper.toDto(definition)).thenReturn(responseDTO);

            service.processApprovalAction(defId, approvalReq("ACTIVATE"));

            assertThat(definition.getApprovalStatus()).isEqualTo(LabTestDefinitionApprovalStatus.ACTIVE);
            assertThat(previous.getApprovalStatus()).isEqualTo(LabTestDefinitionApprovalStatus.RETIRED);
            assertThat(previous.isActive()).isFalse();
        }
    }

    // ── r63 (NFS panels): components carry ranges, so they follow the ranges' rules ──

    private static com.example.hms.payload.dto.LabTestComponentDTO componentDto(String code, String name) {
        return com.example.hms.payload.dto.LabTestComponentDTO.builder().code(code).name(name).unit("g/dL")
            .referenceRanges(new java.util.ArrayList<>()).build();
    }

    @Test
    void r63ComponentRules_aCodeAndANameAreRequiredAndACodeIsUniqueInThePanel() {
        List<com.example.hms.payload.dto.LabTestComponentDTO> noCode = List.of(componentDto(" ", "Hb"));
        assertThatThrownBy(() -> LabTestDefinitionServiceImpl.requireValidComponents(noCode))
            .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class,
                e -> assertThat(e.getField()).isEqualTo("components[0].code"));
        List<com.example.hms.payload.dto.LabTestComponentDTO> noName = List.of(componentDto("HB", ""));
        assertThatThrownBy(() -> LabTestDefinitionServiceImpl.requireValidComponents(noName))
            .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class,
                e -> assertThat(e.getField()).isEqualTo("components[0].name"));
        List<com.example.hms.payload.dto.LabTestComponentDTO> twice =
            List.of(componentDto("HB", "Hb"), componentDto("hb ", "Hb bis"));
        assertThatThrownBy(() -> LabTestDefinitionServiceImpl.requireValidComponents(twice))
            .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class,
                e -> assertThat(e.getField()).isEqualTo("components[1].code"));
        com.example.hms.payload.dto.LabTestComponentDTO inverted = componentDto("WBC", "Leucocytes");
        inverted.setReferenceRanges(new java.util.ArrayList<>(List.of(glucoseRangeDto(1.0))));
        List<com.example.hms.payload.dto.LabTestComponentDTO> invertedRange = List.of(inverted);
        assertThatThrownBy(() -> LabTestDefinitionServiceImpl.requireValidComponents(invertedRange))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class);
        java.util.ArrayList<com.example.hms.payload.dto.LabTestComponentDTO> withGap = new java.util.ArrayList<>();
        withGap.add(null);
        withGap.add(componentDto("PLT", "Plaquettes"));
        LabTestDefinitionServiceImpl.requireValidComponents(withGap);
        LabTestDefinitionServiceImpl.requireValidComponents(null);
    }

    @Test
    void r63ComponentRules_componentsOfADefinitionUnderReviewAreLocked() {
        definition.setHospital(null);
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.ACTIVE);
        definition.setComponents(new java.util.ArrayList<>(List.of(com.example.hms.model.LabTestComponent.builder()
            .code("HB").name("Hb").unit("g/dL").build())));
        User admin = userWithRole("ROLE_SUPER_ADMIN");
        requestDTO.setComponents(List.of(componentDto("HB", "Hb")));
        requestDTO.setReferenceRanges(null);
        requestDTO.setAssignmentId(null);

        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("tester");
            when(userRepository.findByUsername("tester")).thenReturn(Optional.of(admin));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));
            lenient().when(mapper.mapComponentDtosToEntities(any())).thenReturn(new java.util.ArrayList<>(List.of(
                com.example.hms.model.LabTestComponent.builder().code("HB").name("Hb").unit("mmol/L").build())));

            assertThatThrownBy(() -> service.update(defId, requestDTO))
                .isInstanceOf(IllegalStateException.class);
            verify(repository, never()).save(any());
        }
    }

    @Test
    void r63ComponentRules_aNewVersionCopiesThePanelComponents() {
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.ACTIVE);
        com.example.hms.model.LabTestComponent hb = com.example.hms.model.LabTestComponent.builder()
            .code("HB").name("Hb").unit("g/dL")
            .referenceRanges(new java.util.ArrayList<>(List.of(glucoseRange(16.0)))).build();
        definition.setComponents(new java.util.ArrayList<>(List.of(hb)));
        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            sec.when(SecurityUtils::getCurrentUsername).thenReturn("admin");
            when(userRepository.findByUsername("admin")).thenReturn(Optional.of(currentUser));
            when(repository.findById(defId)).thenReturn(Optional.of(definition));
            lenient().when(assignmentRepository.existsActiveByUserAndHospitalAndAnyRoleCode(
                eq(currentUser.getId()), eq(hospitalId), anySet())).thenReturn(true);
            actingAt(hospitalId);
            when(repository.findBySupersedesDefinitionId(defId)).thenReturn(List.of());
            when(repository.save(any(LabTestDefinition.class))).thenAnswer(inv -> inv.getArgument(0));

            service.createNewVersion(defId);

            org.mockito.ArgumentCaptor<LabTestDefinition> saved =
                org.mockito.ArgumentCaptor.forClass(LabTestDefinition.class);
            verify(repository).save(saved.capture());
            com.example.hms.model.LabTestComponent copy = saved.getValue().getComponents().get(0);
            assertThat(copy).isEqualTo(hb).isNotSameAs(hb);
            assertThat(copy.getReferenceRanges().get(0)).isNotSameAs(hb.getReferenceRanges().get(0));
            assertThat(saved.getValue().isPanel()).isTrue();
            assertThat(saved.getValue().hasGradingBasis()).isTrue();
        }
    }

    // ---- Policy 2026-11-20 (provisional): recommended sensitive categories ----

    private LabTestDefinition catalogueTest(String code, String name) {
        LabTestDefinition test = LabTestDefinition.builder().testCode(code).name(name).active(true).build();
        test.setId(UUID.randomUUID());
        test.setHospital(hospital);
        lenient().when(repository.findById(test.getId())).thenReturn(Optional.of(test));
        lenient().when(repository.save(test)).thenReturn(test);
        return test;
    }

    private void classifyingAs(User user, MockedStatic<SecurityUtils> sec, LabTestDefinition... catalogue) {
        actingAt(hospitalId);
        holdsRolesAtHospital(user);
        sec.when(SecurityUtils::getCurrentUsername).thenReturn(user.getUsername());
        when(userRepository.findByUsername(user.getUsername())).thenReturn(Optional.of(user));
        lenient().when(repository.findNotRetiredAtHospital(hospitalId)).thenReturn(java.util.List.of(catalogue));
    }

    private static com.example.hms.payload.dto.ApplyLabSensitivityRecommendationsRequestDTO.Item confirmed(
            LabTestDefinition test, com.example.hms.enums.SensitivityCategory category) {
        return new com.example.hms.payload.dto.ApplyLabSensitivityRecommendationsRequestDTO.Item(test.getId(), category);
    }

    @Test
    void policy_theDirectorIsShownTheRecommendedCategories_andNothingIsTagged() {
        User director = userWithRole("ROLE_LAB_DIRECTOR");
        LabTestDefinition hiv = catalogueTest("SRV", "Sérologie VIH");
        LabTestDefinition tpha = catalogueTest("TPHA", "Sérologie syphilis");
        tpha.setSensitivityCategory(com.example.hms.enums.SensitivityCategory.STI);
        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            classifyingAs(director, sec, hiv, tpha, definition);

            java.util.List<com.example.hms.payload.dto.LabSensitivityRecommendationDTO> shown =
                service.recommendedSensitivity();

            // CBC is outside the list: never proposed.
            assertThat(shown).extracting(com.example.hms.payload.dto.LabSensitivityRecommendationDTO::testCode)
                .containsExactly("SRV", "TPHA");
            assertThat(shown.get(0).recommendedCategory()).isEqualTo(com.example.hms.enums.SensitivityCategory.HIV);
            assertThat(shown.get(0).applied()).isFalse();
            assertThat(shown.get(0).provisional()).isTrue();
            assertThat(shown.get(1).applied()).isTrue();
            assertThat(hiv.getSensitivityCategory()).isNull();
            verify(repository, never()).save(any());
            verify(auditEventLogService, never()).logEvent(any());
        }
    }

    @Test
    void policy_theDirectorConfirms_eachTagIsAppliedAndAudited() {
        User director = userWithRole("ROLE_LAB_DIRECTOR");
        LabTestDefinition hiv = catalogueTest("SRV", "Sérologie VIH");
        LabTestDefinition hcg = catalogueTest("BHCG", "Dosage");
        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            classifyingAs(director, sec, hiv, hcg);

            service.applyRecommendedSensitivity(java.util.List.of(
                confirmed(hiv, com.example.hms.enums.SensitivityCategory.HIV),
                confirmed(hcg, com.example.hms.enums.SensitivityCategory.PREGNANCY)));

            assertThat(hiv.getSensitivityCategory()).isEqualTo(com.example.hms.enums.SensitivityCategory.HIV);
            assertThat(hcg.getSensitivityCategory()).isEqualTo(com.example.hms.enums.SensitivityCategory.PREGNANCY);
            org.mockito.ArgumentCaptor<com.example.hms.payload.dto.AuditEventRequestDTO> audit =
                org.mockito.ArgumentCaptor.forClass(com.example.hms.payload.dto.AuditEventRequestDTO.class);
            verify(auditEventLogService, times(2)).logEvent(audit.capture());
            assertThat(audit.getAllValues()).allSatisfy(event -> {
                assertThat(event.getEventType())
                    .isEqualTo(com.example.hms.enums.AuditEventType.LAB_SENSITIVITY_RECOMMENDATION_APPLIED);
                assertThat(event.getEntityType()).isEqualTo("LAB_TEST_DEFINITION_SENSITIVITY");
                assertThat(event.getUserId()).isEqualTo(director.getId());
                assertThat(event.getDetails()).asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.MAP).containsKey("mapping").containsEntry("from", "null");
            });
        }
    }

    @Test
    void policy_aTestOutsideTheList_orAnotherCategory_refusesTheWholeRequest() {
        User director = userWithRole("ROLE_LAB_DIRECTOR");
        LabTestDefinition hiv = catalogueTest("SRV", "Sérologie VIH");
        LabTestDefinition glucose = catalogueTest("GLY", "Glycémie");
        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            classifyingAs(director, sec, hiv, glucose);

            // Glucose is not on the list: it cannot be tagged through this path.
            var outsideTheList = java.util.List.of(confirmed(glucose, com.example.hms.enums.SensitivityCategory.HIV));
            assertThatThrownBy(() -> service.applyRecommendedSensitivity(outsideTheList))
                .isInstanceOf(com.example.hms.exception.BusinessException.class);
            // Nor may a listed test take another category than the recommended one.
            var anotherCategory =
                java.util.List.of(confirmed(hiv, com.example.hms.enums.SensitivityCategory.SUBSTANCE_USE));
            assertThatThrownBy(() -> service.applyRecommendedSensitivity(anotherCategory))
                .isInstanceOf(com.example.hms.exception.BusinessException.class);

            assertThat(glucose.getSensitivityCategory()).isNull();
            assertThat(hiv.getSensitivityCategory()).isNull();
            verify(repository, never()).save(any());
            verify(auditEventLogService, never()).logEvent(any());
        }
    }

    @Test
    void policy_anotherHospitalsTest_isUnknown() {
        User director = userWithRole("ROLE_LAB_DIRECTOR");
        LabTestDefinition elsewhere = catalogueTest("SRV", "Sérologie VIH");
        Hospital other = new Hospital();
        other.setId(UUID.randomUUID());
        elsewhere.setHospital(other);
        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            classifyingAs(director, sec);

            var anotherHospitals = java.util.List.of(confirmed(elsewhere, com.example.hms.enums.SensitivityCategory.HIV));
            assertThatThrownBy(() -> service.applyRecommendedSensitivity(anotherHospitals))
                .isInstanceOf(ResourceNotFoundException.class);
            assertThat(elsewhere.getSensitivityCategory()).isNull();
        }
    }

    @Test
    void policy_onlyTheLabDirectorSeesAndAppliesTheRecommendations() {
        User scientist = userWithRole("ROLE_LAB_SCIENTIST");
        LabTestDefinition hiv = catalogueTest("SRV", "Sérologie VIH");
        try (MockedStatic<SecurityUtils> sec = mockStatic(SecurityUtils.class)) {
            classifyingAs(scientist, sec, hiv);

            assertThatThrownBy(() -> service.recommendedSensitivity()).isInstanceOf(AccessDeniedException.class);
            var confirmedHiv = java.util.List.of(confirmed(hiv, com.example.hms.enums.SensitivityCategory.HIV));
            assertThatThrownBy(() -> service.applyRecommendedSensitivity(confirmedHiv))
                .isInstanceOf(AccessDeniedException.class);
            assertThat(hiv.getSensitivityCategory()).isNull();
        }
    }
}

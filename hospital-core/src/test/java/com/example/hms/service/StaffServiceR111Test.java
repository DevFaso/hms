package com.example.hms.service;

import com.example.hms.enums.AuditEventType;
import com.example.hms.mapper.StaffMapper;
import com.example.hms.model.Hospital;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.payload.dto.AssignmentAction;
import com.example.hms.payload.dto.StaffResponseDTO;
import com.example.hms.payload.dto.staff.StaffEligibleUserDTO;
import com.example.hms.repository.DepartmentRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.RoleRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.security.audit.WriteAuditDetail;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.security.tenant.ActingScopeResolver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.context.MessageSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** QA r111 pack 3: the staff lifecycle (P3-01, P3-04), the account picker (P3-05) and the audit row (P3-06). */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("QA r111 P3: staff lifecycle, picker and audit")
class StaffServiceR111Test {

    @Mock private StaffRepository staffRepository;
    @Mock private DepartmentRepository departmentRepository;
    @Mock private StaffMapper staffMapper;
    @Mock private MessageSource messageSource;
    @Mock private HospitalRepository hospitalRepository;
    @Mock private UserRepository userRepository;
    @Mock private UserRoleHospitalAssignmentRepository assignmentRepository;
    @Mock private RoleRepository roleRepository;
    @Mock private ActingScopeResolver actingScopeResolver;
    @Mock private UserRoleHospitalAssignmentService assignmentService;
    @Mock private StaffDeactivationEffects deactivationEffects;
    @Mock private com.example.hms.service.support.UserAccountAccess accountAccess;

    private StaffServiceImpl service;
    private MockHttpServletRequest request;

    @BeforeEach
    void setUp() {
        service = new StaffServiceImpl(staffRepository, departmentRepository, staffMapper, messageSource,
            hospitalRepository, userRepository, assignmentRepository, roleRepository, actingScopeResolver,
            assignmentService, deactivationEffects);
        service.setAccountAccess(accountAccess);
        when(accountAccess.assignmentScope())
            .thenReturn(new com.example.hms.service.support.UserAccountAccess.AssignmentScope(true, Set.of()));
        HospitalContextHolder.setContext(HospitalContext.builder().superAdmin(true).build());
        when(actingScopeResolver.isVerifiedSuperAdmin()).thenReturn(true);
        request = new MockHttpServletRequest();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }

    @AfterEach
    void tearDown() {
        RequestContextHolder.resetRequestAttributes();
        HospitalContextHolder.clear();
    }

    private static UserRoleHospitalAssignment assignment(boolean codeEntered) {
        UserRoleHospitalAssignment a = new UserRoleHospitalAssignment();
        a.setId(UUID.randomUUID());
        a.setActive(false);
        a.setConfirmationCode("000000");
        a.setConfirmationVerifiedAt(codeEntered ? LocalDateTime.of(2026, 12, 1, 9, 0) : null);
        return a;
    }

    private static StaffResponseDTO inactiveRow(UserRoleHospitalAssignment a) {
        StaffResponseDTO row = new StaffResponseDTO();
        row.setId(UUID.randomUUID().toString());
        row.setActive(false);
        row.setAssignmentId(a.getId().toString());
        return row;
    }

    @Test
    void p3_04_aMemberWhoNeverEnteredTheirCodeIsPendingAndOffersNoReactivate() {
        UserRoleHospitalAssignment pending = assignment(false);
        UserRoleHospitalAssignment retired = assignment(true);
        StaffResponseDTO pendingRow = inactiveRow(pending);
        StaffResponseDTO retiredRow = inactiveRow(retired);
        when(assignmentRepository.findAllById(any())).thenReturn(List.of(pending, retired));
        Set<AssignmentAction> both = EnumSet.of(AssignmentAction.REACTIVATE, AssignmentAction.REGENERATE_CODE);
        when(assignmentService.availableActionsFor(anyCollection()))
            .thenReturn(Map.of(pending.getId(), both, retired.getId(), both));

        service.withAvailableActions(List.of(pendingRow, retiredRow));

        assertThat(pendingRow.getStatus()).isEqualTo(StaffResponseDTO.STATUS_PENDING_ACTIVATION);
        assertThat(pendingRow.getAvailableActions())
            .contains(AssignmentAction.REGENERATE_CODE).doesNotContain(AssignmentAction.REACTIVATE);
        assertThat(retiredRow.getStatus()).isEqualTo(StaffResponseDTO.STATUS_INACTIVE);
        assertThat(retiredRow.getAvailableActions()).contains(AssignmentAction.REACTIVATE);
    }

    @Test
    void p3_04_reactivateIsOfferedOnlyWhenTheServerTakesIt() {
        UserRoleHospitalAssignment retired = assignment(true);
        StaffResponseDTO row = inactiveRow(retired);
        when(assignmentRepository.findAllById(any())).thenReturn(List.of(retired));
        when(assignmentService.availableActionsFor(anyCollection())).thenReturn(Map.of(retired.getId(), Set.of()));

        service.withAvailableActions(List.of(row));

        assertThat(row.getAvailableActions()).isEmpty();
    }

    private Staff activeStaff() {
        Hospital hospital = new Hospital();
        hospital.setId(UUID.randomUUID());
        User user = new User();
        user.setId(UUID.randomUUID());
        user.setFirstName("Essai");
        user.setLastName("FICTIF");
        Staff staff = new Staff();
        staff.setId(UUID.randomUUID());
        staff.setUser(user);
        staff.setHospital(hospital);
        staff.setActive(true);
        when(staffRepository.findById(staff.getId())).thenReturn(Optional.of(staff));
        return staff;
    }

    @Test
    void p3_01_deactivatingAppliesTheEffectsToTheirFutureWork() {
        Staff staff = activeStaff();

        service.deleteStaff(staff.getId(), Locale.FRENCH);

        verify(deactivationEffects).apply(staff);
        assertThat(staff.isActive()).isFalse();
    }

    @Test
    void p3_06_theDeactivationIsAuditedAsAnUpdateNamingThePerson() {
        Staff staff = activeStaff();

        service.deleteStaff(staff.getId(), Locale.FRENCH);

        WriteAuditDetail.Detail detail = (WriteAuditDetail.Detail) request.getAttribute(WriteAuditDetail.class.getName());
        assertThat(detail).isNotNull();
        assertThat(detail.eventType()).isEqualTo(AuditEventType.DATA_UPDATE);
        assertThat(detail.resourceId()).isEqualTo(staff.getId());
        assertThat(detail.details()).containsEntry("target", "Essai FICTIF");
        assertThat(detail.details().get("changes"))
            .isEqualTo(List.of(Map.of("field", "active", "from", "true", "to", "false")));
    }

    @Test
    void p3_05_privacyTheEligibleAccountsCarryNameAndUsernameOnly() {
        UUID hospitalId = UUID.randomUUID();
        User awa = new User();
        awa.setId(UUID.randomUUID());
        awa.setFirstName("Awa");
        awa.setLastName("FICTIF");
        awa.setUsername("awa.fictif");
        awa.setEmail("awa@example.test");
        User noName = new User();
        noName.setId(UUID.randomUUID());
        noName.setUsername("aaa.sans.nom");
        when(assignmentRepository.findStaffEligibleUsers(hospitalId)).thenReturn(List.of(awa, noName));

        List<StaffEligibleUserDTO> users = service.staffEligibleUsers(hospitalId, Locale.FRENCH);

        verify(assignmentRepository).findStaffEligibleUsers(hospitalId);
        assertThat(users).extracting(StaffEligibleUserDTO::name).containsExactly("aaa.sans.nom", "Awa FICTIF");
        assertThat(users).extracting(StaffEligibleUserDTO::username).containsExactly("aaa.sans.nom", "awa.fictif");
        assertThat(users.toString()).doesNotContain("example.test");
    }

    /** Admin at hospital A, a clinician at B, acting at B: a member of B who does not administer it. */
    private UUID clinicianHereAdminElsewhere() {
        UUID adminAt = UUID.randomUUID();
        UUID clinicianAt = UUID.randomUUID();
        HospitalContextHolder.setContext(HospitalContext.builder().superAdmin(false)
            .permittedHospitalIds(Set.of(adminAt, clinicianAt)).activeHospitalId(clinicianAt).headerOverridden(true)
            .build());
        when(actingScopeResolver.isVerifiedSuperAdmin()).thenReturn(false);
        when(accountAccess.assignmentScope())
            .thenReturn(new com.example.hms.service.support.UserAccountAccess.AssignmentScope(false, Set.of(adminAt)));
        return clinicianAt;
    }

    @Test
    @DisplayName("review of #1732: privacy: an admin elsewhere who only works here gets no account list of this hospital")
    void eligibleAccountsNeedAdminAuthorityAtThatHospital() {
        UUID here = clinicianHereAdminElsewhere();

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.staffEligibleUsers(here, Locale.FRENCH))
            .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        verify(assignmentRepository, org.mockito.Mockito.never()).findStaffEligibleUsers(any());
    }

    @Test
    @DisplayName("review of #1732: the deactivation preview of a hospital the caller does not administer reads as unknown")
    void deactivationPreviewNeedsAdminAuthorityAtThatHospital() {
        UUID here = clinicianHereAdminElsewhere();
        Hospital hospital = new Hospital();
        hospital.setId(here);
        Staff staff = Staff.builder().hospital(hospital).build();
        staff.setId(UUID.randomUUID());
        when(staffRepository.findById(staff.getId())).thenReturn(Optional.of(staff));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.deactivationImpact(staff.getId(), Locale.FRENCH))
            .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
        verify(deactivationEffects, org.mockito.Mockito.never()).preview(any());

        when(accountAccess.assignmentScope())
            .thenReturn(new com.example.hms.service.support.UserAccountAccess.AssignmentScope(false, Set.of(here)));
        service.deactivationImpact(staff.getId(), Locale.FRENCH);
        verify(deactivationEffects).preview(staff);
    }
}

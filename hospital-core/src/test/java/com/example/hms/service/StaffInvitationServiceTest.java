package com.example.hms.service;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.StaffInvitationStatus;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ClientSafeAccessDeniedException;
import com.example.hms.exception.ConflictException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.Hospital;
import com.example.hms.model.Role;
import com.example.hms.model.Staff;
import com.example.hms.model.StaffInvitation;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.payload.dto.MessageResponse;
import com.example.hms.payload.dto.assignment.StaffInvitationRequestDTO;
import com.example.hms.payload.dto.assignment.StaffInvitationSentDTO;
import com.example.hms.repository.DepartmentRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.RoleRepository;
import com.example.hms.repository.StaffInvitationRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.security.LoginAttemptService;
import com.example.hms.security.context.ImpersonationContextHolder;
import com.example.hms.security.provider.FacilityAssignmentGuard;
import com.example.hms.security.tenant.ActingScopeResolver;
import com.example.hms.service.support.AccountIdentifierLookup;
import com.example.hms.service.support.UserAccountAccess;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.access.AccessDeniedException;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * V755: a hospital admin invites a person who already holds a staff account at another hospital. The answer never
 * says whether an account matched; only the person's acceptance creates anything, at the inviting hospital only.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("V755: invitations to a staff member of another hospital")
class StaffInvitationServiceTest {

    @Mock private StaffInvitationRepository invitations;
    @Mock private AccountIdentifierLookup accountLookup;
    @Mock private UserAccountAccess accountAccess;
    @Mock private ActingScopeResolver actingScopeResolver;
    @Mock private UserRoleHospitalAssignmentRepository assignmentRepository;
    @Mock private UserRoleHospitalAssignmentService assignmentService;
    @Mock private FacilityAssignmentGuard facilityAssignmentGuard;
    @Mock private RoleRepository roleRepository;
    @Mock private HospitalRepository hospitalRepository;
    @Mock private DepartmentRepository departmentRepository;
    @Mock private StaffRepository staffRepository;
    @Mock private UserRepository userRepository;
    @Mock private LoginAttemptService loginAttemptService;
    @Mock private AuditEventLogService auditEventLogService;

    private StaffInvitationService service;

    private final UUID hospitalC = UUID.randomUUID();
    private final UUID hospitalB = UUID.randomUUID();
    private final UUID adminId = UUID.randomUUID();
    private final Hospital inviting = new Hospital();
    private final Hospital other = new Hospital();
    private final Role doctor = role("ROLE_DOCTOR");
    private final List<StaffInvitation> saved = new ArrayList<>();
    private User nurseOfB;

    @BeforeEach
    void setUp() {
        service = new StaffInvitationService(invitations, accountLookup, accountAccess, actingScopeResolver,
            assignmentRepository, assignmentService, facilityAssignmentGuard, roleRepository, hospitalRepository,
            departmentRepository, staffRepository,
            mock(com.example.hms.repository.PrescriptionRepository.class), userRepository, loginAttemptService, auditEventLogService,
            mock(org.springframework.transaction.PlatformTransactionManager.class));
        when(invitations.takeTurn(any())).thenReturn(true);
        inviting.setId(hospitalC);
        inviting.setName("Clinique C");
        other.setId(hospitalB);
        when(actingScopeResolver.requirePinned()).thenReturn(hospitalC);
        when(accountAccess.currentUserId()).thenReturn(Optional.of(adminId));
        UserAccountAccess.Grant grant = mock(UserAccountAccess.Grant.class);
        when(accountAccess.requireMayGrant(any())).thenReturn(grant);
        when(roleRepository.findById(doctor.getId())).thenReturn(Optional.of(doctor));
        when(hospitalRepository.findById(hospitalC)).thenReturn(Optional.of(inviting));
        when(invitations.save(any(StaffInvitation.class))).thenAnswer(inv -> {
            StaffInvitation row = inv.getArgument(0);
            if (row.getId() == null) {
                row.setId(UUID.randomUUID());
            }
            saved.add(row);
            return row;
        });

        User sender = account("admin.c");
        when(userRepository.findById(adminId)).thenReturn(Optional.of(sender));
        when(assignmentRepository.existsByUserIdAndHospitalIdAndRole_CodeIgnoreCaseAndActiveTrue(adminId, hospitalC,
            "ROLE_HOSPITAL_ADMIN")).thenReturn(true);

        nurseOfB = account("awa.nurse");
        UserRoleHospitalAssignment staffAtB = row(nurseOfB, other, role("ROLE_NURSE"), true);
        when(assignmentRepository.findByUserId(nurseOfB.getId())).thenReturn(List.of(staffAtB));
        when(accountLookup.find(eq("awa.nurse"), anyString())).thenReturn(Optional.of(nurseOfB));
    }

    @AfterEach
    void clear() {
        ImpersonationContextHolder.clear();
    }

    private static Role role(String code) {
        Role role = new Role();
        role.setId(UUID.randomUUID());
        role.setCode(code);
        role.setName(code);
        return role;
    }

    private static User account(String username) {
        User user = new User();
        user.setId(UUID.randomUUID());
        user.setUsername(username);
        user.setFirstName("Awa");
        user.setLastName("Traoré");
        user.setActive(true);
        return user;
    }

    private static UserRoleHospitalAssignment row(User user, Hospital hospital, Role role, boolean active) {
        UserRoleHospitalAssignment row = new UserRoleHospitalAssignment();
        row.setId(UUID.randomUUID());
        row.setUser(user);
        row.setHospital(hospital);
        row.setRole(role);
        row.setActive(active);
        if (active) {
            row.setConfirmationVerifiedAt(LocalDateTime.now().minusDays(30));
        }
        return row;
    }

    private MessageResponse invite(String identifier) {
        return service.invite(new StaffInvitationRequestDTO(identifier, doctor.getId(), null));
    }

    /** Names an account found by {@code identifier}, shaped by {@code shape}, with {@code rows}. */
    private void accountFor(String identifier, Consumer<User> shape, List<UserRoleHospitalAssignment> rows) {
        User user = account(identifier);
        shape.accept(user);
        when(accountLookup.find(eq(identifier), anyString())).thenReturn(Optional.of(user));
        List<UserRoleHospitalAssignment> held = new ArrayList<>();
        for (UserRoleHospitalAssignment r : rows) {
            r.setUser(user);
            held.add(r);
        }
        when(assignmentRepository.findByUserId(user.getId())).thenReturn(held);
    }

    // ── No enumeration ──────────────────────────────────────────────────────

    @Test
    @DisplayName("unknown, patient-only, switched-off, locked, deleted, own and super-admin accounts answer as a match")
    void everyTargetGetsTheSameAnswer() {
        MessageResponse matched = invite("awa.nurse");
        StaffInvitation matchedRow = saved.get(saved.size() - 1);
        assertThat(matchedRow.getInviteeUserId()).isEqualTo(nurseOfB.getId());

        accountFor("patient.only", u -> { }, List.of(row(null, other, role("ROLE_PATIENT"), true)));
        when(accountAccess.isPatientOnly(any(), any())).thenAnswer(inv ->
            "patient.only".equals(((User) inv.getArgument(0)).getUsername()));
        accountFor("switched.off", u -> u.setActive(false), List.of(row(null, other, role("ROLE_NURSE"), true)));
        accountFor("disabled", u -> u.setDeactivatedByAdminAt(LocalDateTime.now()),
            List.of(row(null, other, role("ROLE_NURSE"), true)));
        accountFor("deleted", u -> u.setDeleted(true), List.of(row(null, other, role("ROLE_NURSE"), true)));
        accountFor("locked", u -> { }, List.of(row(null, other, role("ROLE_NURSE"), true)));
        when(loginAttemptService.remainingAccountLockMs(any())).thenAnswer(inv -> 0L);
        accountFor("root", u -> { }, List.of(row(null, null, role("ROLE_SUPER_ADMIN"), true),
            row(null, other, role("ROLE_NURSE"), true)));
        accountFor("pending.only", u -> { }, List.of(row(null, other, role("ROLE_NURSE"), false)));
        accountFor("myself", u -> u.setId(adminId), List.of(row(null, other, role("ROLE_NURSE"), true)));

        User locked = accountLookup.find("locked", "226").orElseThrow();
        when(loginAttemptService.remainingAccountLockMs(locked.getId())).thenReturn(60_000L);
        User myself = accountLookup.find("myself", "226").orElseThrow();
        when(assignmentRepository.findByUserId(adminId)).thenReturn(List.of(row(myself, other, role("ROLE_NURSE"), true)));

        for (String target : List.of("nobody@example.org", "patient.only", "switched.off", "disabled", "deleted",
                "locked", "root", "pending.only", "myself")) {
            MessageResponse answer = invite(target);
            assertThat(answer.getMessage()).as(target).isEqualTo(matched.getMessage());
            StaffInvitation row = saved.get(saved.size() - 1);
            assertThat(row.getInviteeUserId()).as(target + " gets no invitee").isNull();
            assertThat(row.getStatus()).as(target).isEqualTo(StaffInvitationStatus.PENDING);
            assertThat(row.getHospitalId()).isEqualTo(hospitalC);
        }
    }

    @Test
    @DisplayName("an account already holding the role here, or already invited to it, answers as a match too")
    void alreadyHereOrAlreadyInvitedAnswersAlike() {
        MessageResponse first = invite("awa.nurse");
        List<UserRoleHospitalAssignment> elsewhere = assignmentRepository.findByUserId(nurseOfB.getId());
        Hospital here = new Hospital();
        here.setId(hospitalC);
        when(assignmentRepository.findByUserId(nurseOfB.getId()))
            .thenReturn(List.of(elsewhere.get(0), row(nurseOfB, here, doctor, true)));
        assertThat(invite("awa.nurse").getMessage()).isEqualTo(first.getMessage());
        assertThat(saved.get(saved.size() - 1).getInviteeUserId()).isNull();

        when(assignmentRepository.findByUserId(nurseOfB.getId())).thenReturn(elsewhere);
        when(invitations.existsByInviteeUserIdAndHospitalIdAndRoleIdAndStatusAndExpiresAtAfter(eq(nurseOfB.getId()),
            eq(hospitalC), eq(doctor.getId()), eq(StaffInvitationStatus.PENDING), any())).thenReturn(true);
        assertThat(invite("awa.nurse").getMessage()).isEqualTo(first.getMessage());
        assertThat(saved.get(saved.size() - 1).getInviteeUserId()).isNull();
    }

    @Test
    @DisplayName("the sent audit row never says whether, nor whom, an invitation matched")
    void theSentAuditNamesNobody() {
        invite("awa.nurse");
        invite("nobody@example.org");
        ArgumentCaptor<AuditEventRequestDTO> audit = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(auditEventLogService, org.mockito.Mockito.times(2)).logEvent(audit.capture());
        for (AuditEventRequestDTO row : audit.getAllValues()) {
            assertThat(row.getEventType()).isEqualTo(AuditEventType.STAFF_INVITATION_SENT);
            assertThat(row.getSubjectUserId()).isNull();
            assertThat(String.valueOf(row.getDetails())).doesNotContain(nurseOfB.getId().toString())
                .doesNotContain("awa.nurse").doesNotContain("nobody@example.org");
            assertThat(row.getUserId()).isEqualTo(adminId);
            assertThat(row.getHospitalId()).isEqualTo(hospitalC);
        }
    }

    // ── Role limits and rate limit ──────────────────────────────────────────

    @Test
    @DisplayName("PATIENT is never invited, and a role the admin may not grant is refused before any lookup")
    void roleLimits() {
        Role patient = role("ROLE_PATIENT");
        when(roleRepository.findById(patient.getId())).thenReturn(Optional.of(patient));
        assertThatThrownBy(() -> service.invite(new StaffInvitationRequestDTO("awa.nurse", patient.getId(), null)))
            .isInstanceOf(BusinessException.class).hasMessage(StaffInvitationService.MSG_ROLE_NOT_INVITABLE);

        Role hospitalAdmin = role("ROLE_HOSPITAL_ADMIN");
        when(roleRepository.findById(hospitalAdmin.getId())).thenReturn(Optional.of(hospitalAdmin));
        when(accountAccess.requireMayGrant(Set.of("ROLE_HOSPITAL_ADMIN"))).thenThrow(new AccessDeniedException("no"));
        assertThatThrownBy(() -> service.invite(new StaffInvitationRequestDTO("awa.nurse", hospitalAdmin.getId(), null)))
            .isInstanceOf(AccessDeniedException.class);

        verify(accountLookup, never()).find(anyString(), any());
        verify(invitations, never()).save(any());
    }

    @Test
    @DisplayName("a role the admin may grant, but not at the acting hospital, is refused")
    void grantMustHoldAtTheActingHospital() {
        UserAccountAccess.Grant elsewhere = mock(UserAccountAccess.Grant.class);
        doThrow(new AccessDeniedException("no")).when(elsewhere).requireAt(hospitalC);
        when(accountAccess.requireMayGrant(any())).thenReturn(elsewhere);
        assertThatThrownBy(() -> invite("awa.nurse")).isInstanceOf(AccessDeniedException.class);
        verify(invitations, never()).save(any());
    }

    @Test
    @DisplayName("past the hourly or daily budget every identifier is refused alike, before any lookup")
    void rateLimit() {
        when(invitations.countByInvitedByUserIdAndCreatedAtAfter(eq(adminId), any()))
            .thenReturn((long) StaffInvitationService.MAX_PER_HOUR);
        assertThatThrownBy(() -> invite("awa.nurse")).isInstanceOf(BusinessException.class)
            .hasMessage(StaffInvitationService.MSG_LIMIT_REACHED);
        assertThatThrownBy(() -> invite("nobody@example.org")).isInstanceOf(BusinessException.class)
            .hasMessage(StaffInvitationService.MSG_LIMIT_REACHED);
        verify(accountLookup, never()).find(anyString(), any());
        verify(invitations, never()).save(any());
    }

    // ── Consent ─────────────────────────────────────────────────────────────

    private StaffInvitation openInvitationFor(User invitee) {
        StaffInvitation invitation = StaffInvitation.builder()
            .hospitalId(hospitalC)
            .roleId(doctor.getId())
            .invitedByUserId(adminId)
            .inviteeUserId(invitee.getId())
            .status(StaffInvitationStatus.PENDING)
            .expiresAt(LocalDateTime.now().plusDays(3))
            .build();
        invitation.setId(UUID.randomUUID());
        when(invitations.findForAnswer(invitation.getId(), invitee.getId())).thenReturn(Optional.of(invitation));
        return invitation;
    }

    @Test
    @DisplayName("accepting creates the assignment at the inviting hospital only, and a staff row when there is none")
    void acceptCreatesTheAssignmentHereOnly() {
        StaffInvitation invitation = openInvitationFor(nurseOfB);
        when(accountAccess.currentUserId()).thenReturn(Optional.of(nurseOfB.getId()));
        UUID assignmentId = UUID.randomUUID();
        when(assignmentService.grantAcceptedStaffInvitation(nurseOfB.getId(), doctor.getId(), hospitalC, adminId))
            .thenReturn(assignmentId);
        UserRoleHospitalAssignment created = row(nurseOfB, inviting, doctor, true);
        when(assignmentRepository.findById(assignmentId)).thenReturn(Optional.of(created));

        service.accept(invitation.getId());

        verify(assignmentService).grantAcceptedStaffInvitation(nurseOfB.getId(), doctor.getId(), hospitalC, adminId);
        ArgumentCaptor<Staff> staff = ArgumentCaptor.forClass(Staff.class);
        verify(staffRepository).save(staff.capture());
        assertThat(staff.getValue().getHospital()).isSameAs(inviting);
        assertThat(staff.getValue().getAssignment()).isSameAs(created);
        assertThat(invitation.getStatus()).isEqualTo(StaffInvitationStatus.ACCEPTED);
        assertThat(invitation.getAssignmentId()).isEqualTo(assignmentId);
        ArgumentCaptor<AuditEventRequestDTO> audit = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(auditEventLogService).logEvent(audit.capture());
        assertThat(audit.getValue().getEventType()).isEqualTo(AuditEventType.STAFF_INVITATION_ACCEPTED);
        assertThat(audit.getValue().getUserId()).isEqualTo(nurseOfB.getId());
        assertThat(audit.getValue().getHospitalId()).isEqualTo(hospitalC);
    }

    @Test
    @DisplayName("somebody already active on the hospital's staff keeps their record: no second one is attempted")
    void acceptKeepsTheActiveRecordHere() {
        StaffInvitation invitation = openInvitationFor(nurseOfB);
        when(accountAccess.currentUserId()).thenReturn(Optional.of(nurseOfB.getId()));
        UUID assignmentId = UUID.randomUUID();
        when(assignmentService.grantAcceptedStaffInvitation(any(), any(), any(), any())).thenReturn(assignmentId);
        UserRoleHospitalAssignment created = row(nurseOfB, inviting, doctor, true);
        when(assignmentRepository.findById(assignmentId)).thenReturn(Optional.of(created));
        Staff here = new Staff();
        here.setDepartment(new com.example.hms.model.Department());
        here.setJobTitle(com.example.hms.enums.JobTitle.DOCTOR);
        when(staffRepository.findByUserIdAndHospitalId(nurseOfB.getId(), hospitalC)).thenReturn(Optional.of(here));
        service.accept(invitation.getId());
        verify(staffRepository, never()).save(any());
    }

    @Test
    @DisplayName("declining creates nothing")
    void declineCreatesNothing() {
        StaffInvitation invitation = openInvitationFor(nurseOfB);
        when(accountAccess.currentUserId()).thenReturn(Optional.of(nurseOfB.getId()));
        service.decline(invitation.getId());
        assertThat(invitation.getStatus()).isEqualTo(StaffInvitationStatus.DECLINED);
        verify(assignmentService, never()).grantAcceptedStaffInvitation(any(), any(), any(), any());
        verify(staffRepository, never()).save(any());
    }

    @Test
    @DisplayName("an expired, answered or someone else's invitation is never accepted")
    void onlyTheInviteesOpenInvitation() {
        StaffInvitation invitation = openInvitationFor(nurseOfB);
        User stranger = account("stranger");
        when(accountAccess.currentUserId()).thenReturn(Optional.of(stranger.getId()));
        assertThatThrownBy(() -> service.accept(invitation.getId())).isInstanceOf(ResourceNotFoundException.class);

        when(accountAccess.currentUserId()).thenReturn(Optional.of(nurseOfB.getId()));
        invitation.setExpiresAt(LocalDateTime.now().minusMinutes(1));
        assertThatThrownBy(() -> service.accept(invitation.getId())).isInstanceOf(ConflictException.class);
        invitation.setExpiresAt(LocalDateTime.now().plusDays(1));
        invitation.setStatus(StaffInvitationStatus.DECLINED);
        assertThatThrownBy(() -> service.accept(invitation.getId())).isInstanceOf(ConflictException.class);
        verify(assignmentService, never()).grantAcceptedStaffInvitation(any(), any(), any(), any());
    }

    @Test
    @DisplayName("a support session never answers for the person")
    void noAnswerDuringImpersonation() {
        StaffInvitation invitation = openInvitationFor(nurseOfB);
        when(accountAccess.currentUserId()).thenReturn(Optional.of(nurseOfB.getId()));
        ImpersonationContextHolder.set(
            com.example.hms.security.context.ImpersonationContext.of(UUID.randomUUID(), "support"));
        assertThatThrownBy(() -> service.accept(invitation.getId()))
            .isInstanceOf(ClientSafeAccessDeniedException.class);
        assertThatThrownBy(() -> service.decline(invitation.getId()))
            .isInstanceOf(ClientSafeAccessDeniedException.class);
        verify(assignmentService, never()).grantAcceptedStaffInvitation(any(), any(), any(), any());
    }

    private StaffInvitationRepository.Overdue overdue() {
        StaffInvitationRepository.Overdue row = mock(StaffInvitationRepository.Overdue.class);
        UUID id = UUID.randomUUID();
        when(row.getId()).thenReturn(id);
        when(row.getHospitalId()).thenReturn(hospitalC);
        return row;
    }

    @Test
    @DisplayName("expiry creates nothing and writes the same row for a matched and an unmatched invitation")
    void expiryCreatesNothing() {
        StaffInvitationRepository.Overdue first = overdue();
        StaffInvitationRepository.Overdue second = overdue();
        StaffInvitationRepository.Overdue acceptedMeanwhile = overdue();
        // Two rounds then nothing left: the sweep keeps reading until none is overdue.
        when(invitations.findOverdue(any(), any())).thenReturn(List.of(first, acceptedMeanwhile), List.of(second),
            List.of());
        when(invitations.fileExpiry(eq(first.getId()), any())).thenReturn(1);
        when(invitations.fileExpiry(eq(second.getId()), any())).thenReturn(1);

        assertThat(service.expireOverdue()).isEqualTo(2);

        verify(invitations).expireUnanswered(first.getId());
        verify(invitations).expireUnanswered(second.getId());
        verify(invitations, never()).expireUnanswered(acceptedMeanwhile.getId());
        verify(assignmentService, never()).grantAcceptedStaffInvitation(any(), any(), any(), any());
        ArgumentCaptor<AuditEventRequestDTO> audit = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(auditEventLogService, org.mockito.Mockito.times(2)).logEvent(audit.capture());
        for (AuditEventRequestDTO row : audit.getAllValues()) {
            assertThat(row.getEventType()).isEqualTo(AuditEventType.STAFF_INVITATION_EXPIRED);
            assertThat(row.getUserId()).isNull();
            assertThat(row.getSubjectUserId()).isNull();
        }
    }

    // ── Need to know ────────────────────────────────────────────────────────

    @Test
    @DisplayName("the inviting hospital's list names the person only once they accepted")
    void sentListNamesOnlyAcceptedPeople() {
        when(accountAccess.assignmentScope()).thenReturn(new UserAccountAccess.AssignmentScope(false, Set.of(hospitalC)));
        StaffInvitation pending = openInvitationFor(nurseOfB);
        StaffInvitation accepted = StaffInvitation.builder().hospitalId(hospitalC).roleId(doctor.getId())
            .invitedByUserId(adminId).inviteeUserId(nurseOfB.getId()).status(StaffInvitationStatus.ACCEPTED)
            .expiresAt(LocalDateTime.now().plusDays(1)).build();
        accepted.setId(UUID.randomUUID());
        when(userRepository.findById(nurseOfB.getId())).thenReturn(Optional.of(nurseOfB));
        when(invitations.findByHospitalIdOrderByCreatedAtDesc(eq(hospitalC), any()))
            .thenReturn(new PageImpl<>(List.of(pending, accepted)));

        List<StaffInvitationSentDTO> rows = service.listSent(PageRequest.of(0, 20)).getContent();

        assertThat(rows.get(0).acceptedByName()).isNull();
        assertThat(rows.get(1).acceptedByName()).isEqualTo("Awa Traoré");
        verify(invitations, never()).findByHospitalIdOrderByCreatedAtDesc(eq(hospitalB), any());
    }

    @Test
    @DisplayName("the admin of another hospital cannot read this hospital's invitations")
    void anotherHospitalsAdminIsRefused() {
        when(accountAccess.assignmentScope()).thenReturn(new UserAccountAccess.AssignmentScope(false, Set.of(hospitalB)));
        assertThatThrownBy(() -> service.listSent(PageRequest.of(0, 20))).isInstanceOf(AccessDeniedException.class);
        verify(invitations, never()).findByHospitalIdOrderByCreatedAtDesc(any(), any());
    }
}

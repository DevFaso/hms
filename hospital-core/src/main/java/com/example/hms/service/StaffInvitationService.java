package com.example.hms.service;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.enums.StaffInvitationStatus;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ClientSafeAccessDeniedException;
import com.example.hms.exception.ConflictException;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.Department;
import com.example.hms.model.Hospital;
import com.example.hms.model.Role;
import com.example.hms.model.Staff;
import com.example.hms.model.StaffInvitation;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.payload.dto.MessageResponse;
import com.example.hms.payload.dto.assignment.StaffInvitationReceivedDTO;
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
import com.example.hms.utility.MessageUtil;
import com.example.hms.utility.PhoneNumbers;
import com.example.hms.utility.StaffJobTitles;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * V730 (owner decision 2026-12-22): a hospital admin gives a role at their own hospital to a person who already
 * holds a staff account at another hospital, instead of registering a second account for them.
 *
 * <p>The guarantees of QA D4020 stay whole:
 * <ul>
 *   <li><b>Exact identifier, no search.</b> The admin names one e-mail address, phone number or username exactly
 *       ({@link AccountIdentifierLookup}); nothing lists, suggests or partially matches accounts.</li>
 *   <li><b>No enumeration.</b> {@link #invite} answers the same sentence, with the same status, whether an account
 *       matched or not, and whether or not it could be invited (a patient-only, switched-off, locked, deleted or
 *       super-admin account, the admin's own, one already holding that role here). Every request writes one row
 *       (with no invitee when nothing eligible matched), so the list of sent invitations reads the same too. The
 *       notice goes out from a sweep, never on the request thread, so the answer's timing says nothing either.</li>
 *   <li><b>Consent.</b> Nothing is granted until the invited person accepts, signed in to their own account (never
 *       during a support session). An invitation expires after {@link StaffInvitation#VALIDITY_DAYS} days.</li>
 *   <li><b>Need to know.</b> The inviting hospital learns only the state of the invitations it sent (accepted,
 *       declined, expired) and, once accepted, the person's name; never their other hospitals, roles or data.</li>
 * </ul>
 *
 * <p>The roles are those the admin may grant today ({@link UserAccountAccess#requireMayGrant}): no admin role,
 * and never PATIENT. Each request counts in the admin's budget ({@link #MAX_PER_HOUR}, {@link #MAX_PER_DAY}),
 * matched or not, kept in the database so every instance shares it.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class StaffInvitationService {

    /** The invitations one admin may send in an hour, matched or not. */
    public static final int MAX_PER_HOUR = 10;
    /** The invitations one admin may send in a day, matched or not. */
    public static final int MAX_PER_DAY = 30;

    /** Rows read per round of the expiry sweep; the sweep runs rounds until none is left. */
    static final int EXPIRY_BATCH = 200;
    /** The in-app notification type of an invitation. */
    public static final String NOTIFICATION_TYPE = "STAFF_INVITATION";

    static final String MSG_SENT = "staffInvitation.sent";
    static final String MSG_LIMIT_REACHED = "staffInvitation.limitReached";
    static final String MSG_ROLE_NOT_INVITABLE = "staffInvitation.role.notInvitable";
    static final String MSG_NOT_FOUND = "staffInvitation.notFound";
    static final String MSG_NOT_OPEN = "staffInvitation.notOpen";
    static final String MSG_SUPPORT_SESSION = "staffInvitation.supportSession";
    static final String ENTITY_TYPE = "STAFF_INVITATION";

    private static final String PATIENT = "PATIENT";
    private static final String SUPER_ADMIN = "SUPER_ADMIN";
    private static final String DETAIL_INVITATION_ID = "invitationId";
    private static final String DETAIL_ROLE = "role";

    private final StaffInvitationRepository invitations;
    private final AccountIdentifierLookup accountLookup;
    private final UserAccountAccess accountAccess;
    private final ActingScopeResolver actingScopeResolver;
    private final UserRoleHospitalAssignmentRepository assignmentRepository;
    private final UserRoleHospitalAssignmentService assignmentService;
    private final FacilityAssignmentGuard facilityAssignmentGuard;
    private final RoleRepository roleRepository;
    private final HospitalRepository hospitalRepository;
    private final DepartmentRepository departmentRepository;
    private final StaffRepository staffRepository;
    private final UserRepository userRepository;
    private final LoginAttemptService loginAttemptService;
    private final AuditEventLogService auditEventLogService;

    // ── The inviting hospital ───────────────────────────────────────────────

    /**
     * Invites the account {@code request} names to the role at the acting hospital. Every check that depends only
     * on the admin, the role, the hospital or the department runs first and may refuse; from the account lookup on,
     * the answer is always {@link #MSG_SENT}.
     */
    @Transactional
    public MessageResponse invite(StaffInvitationRequestDTO request) {
        UUID hospitalId = actingScopeResolver.requirePinned();
        UUID adminId = accountAccess.currentUserId()
            .orElseThrow(() -> new BusinessException("assignment.actor.unresolved"));
        Role role = roleRepository.findById(request.roleId())
            .orElseThrow(() -> new ResourceNotFoundException("role.notfound", request.roleId()));
        String roleCode = role.getCode();
        requireInvitable(roleCode, hospitalId);
        Hospital hospital = hospitalRepository.findById(hospitalId)
            .orElseThrow(() -> new ResourceNotFoundException("hospital.notfound", hospitalId));
        facilityAssignmentGuard.requireCompatible(roleCode, hospital);
        FacilityAssignmentGuard.requireOpenForAssignment(hospital);
        UUID departmentId = request.departmentId() == null ? null : requireDepartmentOf(hospitalId,
            request.departmentId()).getId();

        LocalDateTime now = LocalDateTime.now();
        if (invitations.countByInvitedByUserIdAndCreatedAtAfter(adminId, now.minusHours(1)) >= MAX_PER_HOUR
                || invitations.countByInvitedByUserIdAndCreatedAtAfter(adminId, now.minusDays(1)) >= MAX_PER_DAY) {
            audit(AuditEventType.STAFF_INVITATION_SENT, AuditStatus.FAILURE, adminId, hospitalId, null,
                "Staff invitation refused: the sender's invitation limit is reached",
                Map.of(DETAIL_ROLE, roleCode, "reason", "LIMIT_REACHED"));
            throw new BusinessException(MSG_LIMIT_REACHED);
        }

        UUID inviteeId = eligibleInvitee(request.identifier(), hospital, role, adminId, now)
            .map(User::getId)
            .orElse(null);
        StaffInvitation saved = invitations.save(StaffInvitation.builder()
            .hospitalId(hospitalId)
            .roleId(role.getId())
            .departmentId(departmentId)
            .invitedByUserId(adminId)
            .inviteeUserId(inviteeId)
            .status(StaffInvitationStatus.PENDING)
            .expiresAt(now.plusDays(StaffInvitation.VALIDITY_DAYS))
            .build());
        // Never whether an account matched: the hospital's journal reads the same either way.
        Map<String, Object> details = new LinkedHashMap<>();
        details.put(DETAIL_INVITATION_ID, saved.getId().toString());
        details.put(DETAIL_ROLE, roleCode);
        if (departmentId != null) {
            details.put("departmentId", departmentId.toString());
        }
        audit(AuditEventType.STAFF_INVITATION_SENT, AuditStatus.SUCCESS, adminId, hospitalId, saved.getId(),
            "Staff invitation sent to an existing account of another hospital", details);
        return new MessageResponse(MessageUtil.resolve(MSG_SENT));
    }

    /** The invitations the acting hospital sent, newest first. */
    @Transactional(readOnly = true)
    public Page<StaffInvitationSentDTO> listSent(Pageable pageable) {
        UUID hospitalId = actingScopeResolver.requirePinned();
        requireAdministers(hospitalId);
        return invitations.findByHospitalIdOrderByCreatedAtDesc(hospitalId, pageable).map(this::toSentView);
    }

    // ── The invited person ──────────────────────────────────────────────────

    /** The signed-in account's invitations still waiting for an answer. */
    @Transactional(readOnly = true)
    public List<StaffInvitationReceivedDTO> listMine() {
        Optional<UUID> me = accountAccess.currentUserId();
        if (me.isEmpty()) {
            return List.of();
        }
        return invitations.findByInviteeUserIdAndStatusAndExpiresAtAfterOrderByCreatedAtDesc(me.get(),
                StaffInvitationStatus.PENDING, LocalDateTime.now())
            .stream()
            .map(this::toReceivedView)
            .toList();
    }

    /**
     * The invited person accepts: the assignment at the inviting hospital is created live and confirmed, with the
     * staff row there when the account has none yet, and the acceptance is audited at that hospital.
     */
    @Transactional
    public StaffInvitationReceivedDTO accept(UUID invitationId) {
        LocalDateTime now = LocalDateTime.now();
        StaffInvitation invitation = openInvitationOfCaller(invitationId, now);
        UUID inviteeId = invitation.getInviteeUserId();
        UUID assignmentId = assignmentService.grantAcceptedStaffInvitation(inviteeId, invitation.getRoleId(),
            invitation.getHospitalId(), invitation.getInvitedByUserId());
        ensureStaffRow(inviteeId, invitation, assignmentId);
        invitation.setStatus(StaffInvitationStatus.ACCEPTED);
        invitation.setRespondedAt(now);
        invitation.setAssignmentId(assignmentId);
        StaffInvitation saved = invitations.save(invitation);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put(DETAIL_INVITATION_ID, saved.getId().toString());
        details.put("assignmentId", assignmentId.toString());
        audit(AuditEventType.STAFF_INVITATION_ACCEPTED, AuditStatus.SUCCESS, inviteeId, saved.getHospitalId(),
            saved.getId(), "Staff invitation accepted by the invited person", details);
        return toReceivedView(saved);
    }

    /** The invited person declines: nothing is granted, and the inviting hospital sees « declined ». */
    @Transactional
    public StaffInvitationReceivedDTO decline(UUID invitationId) {
        LocalDateTime now = LocalDateTime.now();
        StaffInvitation invitation = openInvitationOfCaller(invitationId, now);
        invitation.setStatus(StaffInvitationStatus.DECLINED);
        invitation.setRespondedAt(now);
        StaffInvitation saved = invitations.save(invitation);
        audit(AuditEventType.STAFF_INVITATION_DECLINED, AuditStatus.SUCCESS, saved.getInviteeUserId(),
            saved.getHospitalId(), saved.getId(), "Staff invitation declined by the invited person",
            Map.of(DETAIL_INVITATION_ID, saved.getId().toString()));
        return toReceivedView(saved);
    }

    // ── The sweeps ──────────────────────────────────────────────────────────

    /**
     * Marks every invitation still pending past its date as expired, one audit row each at its hospital. The same
     * row for an invitation nobody could answer as for one its person ignored. Reads in batches until none is
     * left: an expired row leaves the pending set, so each batch starts again at the first page.
     *
     * @return how many expired (boxed: called from a locked scheduled job)
     */
    @Transactional
    public Integer expireOverdue() {
        LocalDateTime now = LocalDateTime.now();
        int expired = 0;
        List<StaffInvitation> batch = overdueBatch(now);
        while (!batch.isEmpty()) {
            for (StaffInvitation invitation : batch) {
                expire(invitation, now);
            }
            expired += batch.size();
            batch = overdueBatch(now);
        }
        return expired;
    }

    private List<StaffInvitation> overdueBatch(LocalDateTime now) {
        return invitations.findByStatusAndExpiresAtBeforeOrderByExpiresAtAsc(StaffInvitationStatus.PENDING, now,
            PageRequest.of(0, EXPIRY_BATCH));
    }

    // ── The checks ──────────────────────────────────────────────────────────

    /**
     * The role is one the admin may grant at this hospital today (no admin role: 403), and never PATIENT (400):
     * a patient is registered from the patient form, never invited.
     */
    private void requireInvitable(String roleCode, UUID hospitalId) {
        if (PATIENT.equals(bare(roleCode))) {
            throw new BusinessException(MSG_ROLE_NOT_INVITABLE);
        }
        accountAccess.requireMayGrant(Set.of(roleCode == null ? "" : roleCode)).requireAt(hospitalId);
    }

    private void requireAdministers(UUID hospitalId) {
        UserAccountAccess.AssignmentScope scope = accountAccess.assignmentScope();
        if (!scope.everywhere() && !scope.hospitalIds().contains(hospitalId)) {
            throw new AccessDeniedException("Access denied");
        }
    }

    private Department requireDepartmentOf(UUID hospitalId, UUID departmentId) {
        return departmentRepository.findByIdWithHospital(departmentId)
            .filter(department -> department.getHospital() != null
                && hospitalId.equals(department.getHospital().getId()))
            .orElseThrow(() -> new FieldBusinessException("departmentId", "department.notFound", departmentId));
    }

    /**
     * The account the identifier names exactly, when it may be invited to this role here: a live account (not
     * deleted, not switched off, not locked out), not the admin's own, not a super-admin's, holding a staff role
     * its holder accepted somewhere (so never a patient-only account), with no row of this role at this hospital,
     * no open invitation to it, and no conflict with the kind of facility it works at. Otherwise empty, and the
     * caller answers exactly as for an unknown identifier.
     */
    private Optional<User> eligibleInvitee(String identifier, Hospital hospital, Role role, UUID adminId,
                                           LocalDateTime now) {
        Optional<User> found = accountLookup.find(identifier, PhoneNumbers.callingCodeForCountry(hospital.getCountry()));
        if (found.isEmpty()) {
            return Optional.empty();
        }
        User account = found.get();
        if (!account.isActive() || account.isDeleted() || account.getDeactivatedByAdminAt() != null
                || account.getId().equals(adminId)
                || loginAttemptService.remainingAccountLockMs(account.getId()) > 0) {
            return Optional.empty();
        }
        List<UserRoleHospitalAssignment> rows = assignmentRepository.findByUserId(account.getId());
        boolean superAdmin = rows.stream().anyMatch(row -> SUPER_ADMIN.equals(bare(roleCodeOf(row))));
        boolean acceptedStaff = rows.stream().anyMatch(row -> {
            String code = bare(roleCodeOf(row));
            return !code.isEmpty() && !PATIENT.equals(code)
                && (row.getConfirmationVerifiedAt() != null || Boolean.TRUE.equals(row.getActive()));
        });
        if (superAdmin || !acceptedStaff || accountAccess.isPatientOnly(account, rows)) {
            return Optional.empty();
        }
        if (assignmentRepository.existsByUserIdAndHospitalIdAndRoleId(account.getId(), hospital.getId(), role.getId())
                || invitations.existsByInviteeUserIdAndHospitalIdAndRoleIdAndStatusAndExpiresAtAfter(account.getId(),
                    hospital.getId(), role.getId(), StaffInvitationStatus.PENDING, now)) {
            return Optional.empty();
        }
        try {
            facilityAssignmentGuard.requireSingleFacilityKind(account, role.getCode(), hospital, null);
        } catch (RuntimeException conflict) {
            return Optional.empty();
        }
        return Optional.of(account);
    }

    /**
     * The caller's own invitation, still open, locked for the answer. Another account's invitation, an unknown id
     * and one with no invitee answer alike (404). A support session never answers for the person.
     */
    private StaffInvitation openInvitationOfCaller(UUID invitationId, LocalDateTime now) {
        if (ImpersonationContextHolder.isImpersonating()) {
            throw new ClientSafeAccessDeniedException(MessageUtil.resolveOrRaw(MSG_SUPPORT_SESSION));
        }
        UUID me = accountAccess.currentUserId().orElseThrow(() -> new ResourceNotFoundException(MSG_NOT_FOUND));
        StaffInvitation invitation = invitations.findForAnswer(invitationId, me)
            .orElseThrow(() -> new ResourceNotFoundException(MSG_NOT_FOUND));
        if (!invitation.isOpenAt(now)) {
            throw new ConflictException(MSG_NOT_OPEN);
        }
        return invitation;
    }

    /**
     * The staff row at the inviting hospital, as a registration creates one, when the account has no staff row
     * yet. An account holds one staff row in all (unique {@code staff.user_id}): the person's existing row, at the
     * hospital where they already work, stays as it is, and the new assignment alone carries the role here.
     */
    private void ensureStaffRow(UUID userId, StaffInvitation invitation, UUID assignmentId) {
        if (!staffRepository.findByUserId(userId).isEmpty()) {
            return;
        }
        User user = userRepository.findById(userId).orElseThrow(() -> new ResourceNotFoundException(MSG_NOT_FOUND));
        Hospital hospital = hospitalRepository.findById(invitation.getHospitalId())
            .orElseThrow(() -> new ResourceNotFoundException("hospital.notfound", invitation.getHospitalId()));
        UserRoleHospitalAssignment assignment = assignmentRepository.findById(assignmentId)
            .orElseThrow(() -> new ResourceNotFoundException(MSG_NOT_FOUND));
        Staff staff = new Staff();
        staff.setUser(user);
        staff.setHospital(hospital);
        staff.setAssignment(assignment);
        staff.setJobTitle(StaffJobTitles.forRoleCode(roleCodeOf(assignment)));
        staff.setStartDate(LocalDate.now());
        if (invitation.getDepartmentId() != null) {
            departmentRepository.findByIdWithHospital(invitation.getDepartmentId())
                .filter(department -> department.getHospital() != null
                    && hospital.getId().equals(department.getHospital().getId()))
                .ifPresent(staff::setDepartment);
        }
        String name = ((user.getFirstName() == null ? "" : user.getFirstName().trim()) + " "
            + (user.getLastName() == null ? "" : user.getLastName().trim())).trim();
        if (!name.isEmpty()) {
            staff.setName(name);
        }
        staffRepository.save(staff);
    }

    private void expire(StaffInvitation invitation, LocalDateTime now) {
        invitation.setStatus(StaffInvitationStatus.EXPIRED);
        invitation.setRespondedAt(now);
        invitations.save(invitation);
        audit(AuditEventType.STAFF_INVITATION_EXPIRED, AuditStatus.SUCCESS, null, invitation.getHospitalId(),
            invitation.getId(), "Staff invitation expired without an answer",
            Map.of(DETAIL_INVITATION_ID, invitation.getId().toString()));
    }

    // ── The views ───────────────────────────────────────────────────────────

    private StaffInvitationSentDTO toSentView(StaffInvitation invitation) {
        Role role = roleRepository.findById(invitation.getRoleId()).orElse(null);
        String departmentName = departmentNameOf(invitation);
        // The person is named only once they accepted: they are then staff of this hospital.
        String acceptedBy = invitation.getStatus() == StaffInvitationStatus.ACCEPTED
            && invitation.getInviteeUserId() != null
            ? userRepository.findById(invitation.getInviteeUserId()).map(StaffInvitationService::displayName)
                .orElse(null)
            : null;
        return new StaffInvitationSentDTO(invitation.getId(), role == null ? null : role.getCode(),
            role == null ? null : role.getName(), invitation.getDepartmentId(), departmentName,
            invitation.getStatus(), invitation.getCreatedAt(), invitation.getExpiresAt(),
            invitation.getRespondedAt(), acceptedBy);
    }

    private StaffInvitationReceivedDTO toReceivedView(StaffInvitation invitation) {
        Role role = roleRepository.findById(invitation.getRoleId()).orElse(null);
        String hospitalName = hospitalRepository.findById(invitation.getHospitalId()).map(Hospital::getName)
            .orElse(null);
        return new StaffInvitationReceivedDTO(invitation.getId(), invitation.getHospitalId(), hospitalName,
            role == null ? null : role.getCode(), role == null ? null : role.getName(),
            departmentNameOf(invitation), invitation.getStatus(), invitation.getCreatedAt(),
            invitation.getExpiresAt());
    }

    private String departmentNameOf(StaffInvitation invitation) {
        if (invitation.getDepartmentId() == null) {
            return null;
        }
        return departmentRepository.findByIdWithHospital(invitation.getDepartmentId())
            .filter(department -> department.getHospital() != null
                && invitation.getHospitalId().equals(department.getHospital().getId()))
            .map(Department::getName)
            .orElse(null);
    }

    private static String displayName(User user) {
        String name = ((user.getFirstName() == null ? "" : user.getFirstName().trim()) + " "
            + (user.getLastName() == null ? "" : user.getLastName().trim())).trim();
        return name.isEmpty() ? null : name;
    }

    private static String roleCodeOf(UserRoleHospitalAssignment row) {
        return row.getRole() == null || row.getRole().getCode() == null ? "" : row.getRole().getCode();
    }

    private static String bare(String roleCode) {
        String upper = roleCode == null ? "" : roleCode.trim().toUpperCase(Locale.ROOT);
        return upper.startsWith("ROLE_") ? upper.substring("ROLE_".length()) : upper;
    }

    private void audit(AuditEventType type, AuditStatus status, UUID actorId, UUID hospitalId, UUID invitationId,
                       String description, Map<String, Object> details) {
        try {
            auditEventLogService.logEvent(AuditEventRequestDTO.builder()
                .eventType(type)
                .status(status)
                .userId(actorId)
                .hospitalId(hospitalId)
                .entityType(ENTITY_TYPE)
                .resourceId(invitationId == null ? null : invitationId.toString())
                .eventDescription(description)
                .details(details)
                .build());
        } catch (RuntimeException ex) {
            log.warn("[staff-invitation] {} not audited: {}", type, ex.getClass().getSimpleName());
        }
    }
}

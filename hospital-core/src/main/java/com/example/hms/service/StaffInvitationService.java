package com.example.hms.service;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.enums.JobTitle;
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
import com.example.hms.repository.PrescriptionRepository;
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
import com.example.hms.utility.TransactionCallbacks;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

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
 * V755 (owner decision 2026-12-22): a hospital admin gives a role at their own hospital to a person who already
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
 *       expired, withdrawn) and, once accepted, the person's name; never their other hospitals, roles or data. A
 *       refusal is not told either, it reads as an invitation nobody answered: only an account can refuse.</li>
 *   <li><b>Authority.</b> It is accepted on the authority of the admin who sent it, who must still be one there; any
 *       admin of the hospital may withdraw it until then.</li>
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

    static final String MSG_SENT = "staffInvitation.sent";
    static final String MSG_LIMIT_REACHED = "staffInvitation.limitReached";
    static final String MSG_BUSY = "staffInvitation.busy";
    static final String MSG_ANSWER_BUSY = "staffInvitation.answerBusy";
    static final String MSG_OTHER_PROFESSION = "staffInvitation.otherProfession";
    static final String MSG_ROLE_NOT_INVITABLE = "staffInvitation.role.notInvitable";
    static final String MSG_NOT_FOUND = "staffInvitation.notFound";
    static final String MSG_SENT_NOT_FOUND = "staffInvitation.sent.notFound";
    static final String MSG_NOT_OPEN = "staffInvitation.notOpen";
    static final String MSG_SENDER_GONE = "staffInvitation.senderGone";
    static final String MSG_NOT_WITHDRAWABLE = "staffInvitation.notWithdrawable";
    static final String MSG_SUPPORT_SESSION = "staffInvitation.supportSession";
    static final String ENTITY_TYPE = "STAFF_INVITATION";

    private static final String HOSPITAL_ADMIN = "ROLE_HOSPITAL_ADMIN";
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
    private final PrescriptionRepository prescriptionRepository;
    private final UserRepository userRepository;
    private final LoginAttemptService loginAttemptService;
    private final AuditEventLogService auditEventLogService;
    private final PlatformTransactionManager transactionManager;

    // ── The inviting hospital ───────────────────────────────────────────────

    /**
     * Invites the account {@code request} names to the role at the acting hospital. Every check that depends only
     * on the admin, the role, the hospital or the department runs first and may refuse; from the account lookup on,
     * the answer is always {@link #MSG_SENT}.
     */
    public MessageResponse invite(StaffInvitationRequestDTO request) {
        // The journal is written once the invitation's own transaction is over, on a connection of its own.
        Attempt attempt = java.util.Objects.requireNonNull(
            new TransactionTemplate(transactionManager).execute(status -> attempt(request)));
        if (attempt.invitationId() == null) {
            audit(AuditEventType.STAFF_INVITATION_SENT, AuditStatus.FAILURE, attempt.adminId(), attempt.hospitalId(),
                null, "Staff invitation refused: the sender's invitation limit is reached", attempt.details());
            throw new BusinessException(MSG_LIMIT_REACHED);
        }
        audit(AuditEventType.STAFF_INVITATION_SENT, AuditStatus.SUCCESS, attempt.adminId(), attempt.hospitalId(),
            attempt.invitationId(), "Staff invitation sent to an existing account of another hospital", attempt.details());
        return new MessageResponse(MessageUtil.resolve(MSG_SENT));
    }

    /** What an invitation came to; no {@code invitationId} when the sender's limit is reached. */
    private record Attempt(UUID adminId, UUID hospitalId, UUID invitationId, Map<String, Object> details) { }

    private Attempt attempt(StaffInvitationRequestDTO request) {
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

        // The admin's turn, for the limit; the hospital's, for the invitations two of its admins send at once.
        if (!invitations.takeTurn(adminId) || !invitations.takeTurn(hospitalId)) {
            throw new ConflictException(MSG_BUSY);
        }
        LocalDateTime now = LocalDateTime.now();
        if (invitations.countByInvitedByUserIdAndCreatedAtAfter(adminId, now.minusHours(1)) >= MAX_PER_HOUR
                || invitations.countByInvitedByUserIdAndCreatedAtAfter(adminId, now.minusDays(1)) >= MAX_PER_DAY) {
            return new Attempt(adminId, hospitalId, null, Map.of(DETAIL_ROLE, roleCode, "reason", "LIMIT_REACHED"));
        }

        UUID inviteeId = eligibleInvitee(request.identifier(), hospital, role, adminId, now)
            .map(User::getId)
            .orElse(null);
        LocalDateTime sentAt = LocalDateTime.now();
        StaffInvitation saved = invitations.save(StaffInvitation.builder()
            .hospitalId(hospitalId)
            .roleId(role.getId())
            .departmentId(departmentId)
            .invitedByUserId(adminId)
            .inviteeUserId(inviteeId)
            .status(StaffInvitationStatus.PENDING)
            .expiresAt(sentAt.plusDays(StaffInvitation.VALIDITY_DAYS))
            .build());
        if (saved.getCreatedAt() != null) {
            // One instant for both dates: exactly seven days after the one the list shows.
            saved.setExpiresAt(saved.getCreatedAt().plusDays(StaffInvitation.VALIDITY_DAYS));
        }
        // Never whether an account matched: the hospital's journal reads the same either way.
        Map<String, Object> details = new LinkedHashMap<>();
        details.put(DETAIL_INVITATION_ID, saved.getId().toString());
        details.put(DETAIL_ROLE, roleCode);
        if (departmentId != null) {
            details.put("departmentId", departmentId.toString());
        }
        return new Attempt(adminId, hospitalId, saved.getId(), details);
    }

    /** The invitations the acting hospital sent, newest first. */
    @Transactional(readOnly = true)
    public Page<StaffInvitationSentDTO> listSent(Pageable pageable) {
        UUID hospitalId = actingScopeResolver.requirePinned();
        requireAdministers(hospitalId);
        return invitations.findByHospitalIdOrderByCreatedAtDesc(hospitalId, pageable).map(this::toSentView);
    }

    /**
     * An admin of the inviting hospital takes an invitation back before it is accepted. One its person declined, or
     * nobody could answer, is withdrawn alike: the answer says nothing about the account.
     */
    @Transactional
    public StaffInvitationSentDTO withdraw(UUID invitationId) {
        UUID hospitalId = actingScopeResolver.requirePinned();
        requireAdministers(hospitalId);
        UUID adminId = accountAccess.currentUserId()
            .orElseThrow(() -> new BusinessException("assignment.actor.unresolved"));
        StaffInvitation invitation = invitations.findForWithdrawal(invitationId, hospitalId)
            .orElseThrow(() -> new ResourceNotFoundException(MSG_SENT_NOT_FOUND));
        if (shownStatusOf(invitation) != StaffInvitationStatus.PENDING) {
            throw new ConflictException(MSG_NOT_WITHDRAWABLE);
        }
        invitation.setStatus(StaffInvitationStatus.WITHDRAWN);
        invitation.setWithdrawnByUserId(adminId);
        StaffInvitation saved = invitations.save(invitation);
        TransactionCallbacks.afterCommit(() -> audit(AuditEventType.STAFF_INVITATION_WITHDRAWN, AuditStatus.SUCCESS,
            adminId, hospitalId, invitationId, "Staff invitation withdrawn by the inviting hospital",
            Map.of(DETAIL_INVITATION_ID, invitationId.toString())));
        return toSentView(saved);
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
     * The invited person accepts: the assignment at the inviting hospital is created live and confirmed, with their
     * staff record there (one per hospital, V743), and the acceptance is audited at that hospital.
     */
    @Transactional
    public StaffInvitationReceivedDTO accept(UUID invitationId) {
        LocalDateTime now = LocalDateTime.now();
        StaffInvitation invitation = openInvitationOfCaller(invitationId, now);
        UUID inviteeId = invitation.getInviteeUserId();
        requireSenderStillAdmin(invitation);
        // One acceptance of a person at a time, before anything of theirs is read: two roles accepted together would
        // each find them free.
        if (!invitations.takeTurn(inviteeId)) {
            throw new ConflictException(MSG_ANSWER_BUSY);
        }
        // Asked again: they may have joined the hospital in another profession since the invitation.
        String roleCode = roleRepository.findById(invitation.getRoleId()).map(Role::getCode).orElse(null);
        if (activeInAnotherProfession(inviteeId, invitation.getHospitalId(), roleCode)) {
            throw new ConflictException(MSG_OTHER_PROFESSION);
        }
        // Read before the grant, which may switch back on the very role their record here hangs on.
        boolean onStaffAlready = staffRepository.findByUserIdAndHospitalId(inviteeId, invitation.getHospitalId())
            .filter(staff -> staff.isActive() && holdsRoleNow(staff))
            .isPresent();
        UUID assignmentId = assignmentService.grantAcceptedStaffInvitation(inviteeId, invitation.getRoleId(),
            invitation.getHospitalId(), invitation.getInvitedByUserId());
        ensureStaffRecordHere(inviteeId, invitation, assignmentId, onStaffAlready);
        invitation.setStatus(StaffInvitationStatus.ACCEPTED);
        invitation.setRespondedAt(now);
        invitation.setAssignmentId(assignmentId);
        StaffInvitation saved = invitations.save(invitation);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put(DETAIL_INVITATION_ID, saved.getId().toString());
        details.put("assignmentId", assignmentId.toString());
        // After the commit: the audit writes on its own connection, which files the row at the hospital only once it
        // can see the new assignment there.
        TransactionCallbacks.afterCommit(() -> audit(AuditEventType.STAFF_INVITATION_ACCEPTED, AuditStatus.SUCCESS,
            inviteeId, saved.getHospitalId(), saved.getId(), "Staff invitation accepted by the invited person", details));
        return toReceivedView(saved);
    }

    /**
     * The invited person declines: nothing is granted, and the inviting hospital is not told (see the class). The row
     * is filed at no hospital: at the person's own it would show that another one invited them.
     */
    @Transactional
    public StaffInvitationReceivedDTO decline(UUID invitationId) {
        LocalDateTime now = LocalDateTime.now();
        StaffInvitation invitation = openInvitationOfCaller(invitationId, now);
        invitation.setStatus(StaffInvitationStatus.DECLINED);
        invitation.setRespondedAt(now);
        StaffInvitation saved = invitations.save(invitation);
        TransactionCallbacks.afterCommit(() -> audit(AuditEventType.STAFF_INVITATION_DECLINED, AuditStatus.SUCCESS,
            saved.getInviteeUserId(), null, saved.getId(), "Staff invitation declined by the invited person",
            Map.of(DETAIL_INVITATION_ID, saved.getId().toString())));
        return toReceivedView(saved);
    }

    // ── The sweeps ──────────────────────────────────────────────────────────

    /**
     * Marks every invitation still pending past its date as expired, one audit row each at its hospital. The same
     * row, on the same day, for one nobody could answer, one its person ignored and one its person declined. Each
     * is claimed as it is now, so one accepted at the last moment stays accepted. Reads in batches until none is
     * left: a filed row leaves the set, so each batch starts again at the first page.
     *
     * @return how many expired (boxed: called from a locked scheduled job)
     */
    @Transactional
    public Integer expireOverdue() {
        LocalDateTime now = LocalDateTime.now();
        int expired = 0;
        List<StaffInvitationRepository.Overdue> batch = overdueBatch(now);
        while (!batch.isEmpty()) {
            for (StaffInvitationRepository.Overdue overdue : batch) {
                if (invitations.fileExpiry(overdue.getId(), now) == 1) {
                    invitations.expireUnanswered(overdue.getId());
                    auditExpiry(overdue.getId(), overdue.getHospitalId());
                    expired++;
                }
            }
            batch = overdueBatch(now);
        }
        return expired;
    }

    private List<StaffInvitationRepository.Overdue> overdueBatch(LocalDateTime now) {
        return invitations.findOverdue(now, PageRequest.of(0, EXPIRY_BATCH));
    }

    private void auditExpiry(UUID invitationId, UUID hospitalId) {
        TransactionCallbacks.afterCommit(() -> audit(AuditEventType.STAFF_INVITATION_EXPIRED, AuditStatus.SUCCESS, null,
            hospitalId, invitationId, "Staff invitation expired without an answer",
            Map.of(DETAIL_INVITATION_ID, invitationId.toString())));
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
     * its holder accepted somewhere (so never a patient-only account), not holding this role at this hospital now
     * (a deactivated one is taken up again on acceptance), with no open invitation to it, and no conflict with the kind of facility it works at. Otherwise empty, and the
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
                && (row.everVerified() || Boolean.TRUE.equals(row.getActive()));
        });
        if (superAdmin || !acceptedStaff || accountAccess.isPatientOnly(account, rows)) {
            return Optional.empty();
        }
        // Only a role they hold now: one deactivated here is what the invitation gives back.
        if (rows.stream().anyMatch(row -> !Boolean.FALSE.equals(row.getActive()) && isAt(row, hospital.getId(), role.getId()))
                || invitations.existsByInviteeUserIdAndHospitalIdAndRoleIdAndStatusAndExpiresAtAfter(account.getId(),
                    hospital.getId(), role.getId(), StaffInvitationStatus.PENDING, now)) {
            return Optional.empty();
        }
        if (activeInAnotherProfession(account.getId(), hospital.getId(), role.getCode())) {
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
     * The person's staff record at the inviting hospital: their prescriptions, visits and notes there are signed with
     * it. Created as a registration creates one; the one they already hold there, from an earlier time, is taken up
     * again. Their records at other hospitals are neither read nor changed: the licence and the specialization are
     * for this hospital to record.
     */
    private void ensureStaffRecordHere(UUID userId, StaffInvitation invitation, UUID assignmentId,
                                       boolean onStaffAlready) {
        UserRoleHospitalAssignment assignment = assignmentRepository.findById(assignmentId)
            .orElseThrow(() -> new ResourceNotFoundException(MSG_NOT_FOUND));
        Staff staff = staffRepository.findByUserIdAndHospitalId(userId, invitation.getHospitalId()).orElse(null);
        if (staff != null && onStaffAlready) {
            // Already staff here, now with one more role: the record keeps its title, and takes a department if it has none.
            if (staff.getDepartment() == null) {
                departmentOf(invitation).ifPresent(staff::setDepartment);
                staffRepository.save(staff);
            }
            return;
        }
        if (staff == null) {
            staff = new Staff();
            staff.setUser(assignment.getUser());
            staff.setHospital(assignment.getHospital());
        }
        staff.setActive(true);
        String roleCode = roleCodeOf(assignment);
        if (!sameProfession(staff, roleCode)) {
            forgetProfession(staff);
            staff.setJobTitle(StaffJobTitles.forRoleCode(roleCode));
        }
        staff.setAssignment(assignment);
        staff.setStartDate(LocalDate.now());
        staff.setEndDate(null);
        staff.setDepartment(departmentOf(invitation).orElse(null));
        String name = displayName(assignment.getUser());
        if (name != null) {
            staff.setName(name);
        }
        staffRepository.save(staff);
    }

    /**
     * Whether the person is on this hospital's staff now, in another profession. One record carries one licence and one
     * specialization, printed on what they sign: a second profession is not added to it by an invitation.
     */
    private boolean activeInAnotherProfession(UUID userId, UUID hospitalId, String roleCode) {
        boolean byRecord = staffRepository.findByUserIdAndHospitalId(userId, hospitalId)
            .filter(staff -> staff.isActive() && holdsRoleNow(staff))
            .filter(staff -> !sameProfession(staff, roleCode))
            .isPresent();
        // A role held here that the record is not made for counts as well.
        return byRecord || assignmentRepository.findByUserId(userId).stream()
            .filter(row -> Boolean.TRUE.equals(row.getActive()) && row.getHospital() != null
                && hospitalId.equals(row.getHospital().getId()))
            .map(row -> bare(roleCodeOf(row)))
            .filter(held -> !held.isEmpty() && !PATIENT.equals(held) && !held.equals(bare(roleCode)))
            .map(held -> StaffJobTitles.forRoleCode("ROLE_" + held))
            .anyMatch(title -> title == null || title != StaffJobTitles.forRoleCode(roleCode));
    }

    private static boolean isAt(UserRoleHospitalAssignment row, UUID hospitalId, UUID roleId) {
        return row.getHospital() != null && hospitalId.equals(row.getHospital().getId())
            && row.getRole() != null && roleId.equals(row.getRole().getId());
    }

    /**
     * The record's title, or the role it was made for: a surgeon registered as a doctor comes back as one. The role
     * counts only while the title fits it: an edit changes the role of a nurse's row, not the licence on their record.
     */
    private static boolean sameProfession(Staff staff, String roleCode) {
        JobTitle title = StaffJobTitles.forRoleCode(roleCode);
        return (title != null && title == staff.getJobTitle())
            || (staff.getAssignment() != null && bare(roleCodeOf(staff.getAssignment())).equals(bare(roleCode))
                && StaffJobTitles.fits(staff.getJobTitle(), roleCode));
    }

    /** The record of somebody whose role here has ended stays active, on that role: it is taken up again, not kept. */
    private static boolean holdsRoleNow(Staff staff) {
        return staff.getAssignment() == null || !Boolean.FALSE.equals(staff.getAssignment().getActive());
    }

    /**
     * Review of #1834: somebody back in another profession. The licence and the specialization of the former one would
     * be printed on their prescriptions and price their consultations: the hospital records the new ones.
     */
    private void forgetProfession(Staff staff) {
        if (staff.getId() != null) {
            // What they signed in the former profession goes on being printed with its licence.
            prescriptionRepository.keepSigningCredentials(staff.getId(), staff.getLicenseNumber(),
                staff.getSpecialization(), LocalDateTime.now());
        }
        staff.setSpecialization(null);
        staff.setLicenseNumber(null);
        staff.setLicenseExpiryDate(null);
        staff.setLicenseIssuingAuthority(null);
        staff.setLicenseVerifiedAt(null);
        staff.setLicenseVerifiedBy(null);
        staff.setLicenseAlertStage(null);
    }

    /** The department chosen in the invitation, while it is one of the inviting hospital. */
    private Optional<Department> departmentOf(StaffInvitation invitation) {
        return invitation.getDepartmentId() == null ? Optional.empty()
            : departmentRepository.findByIdWithHospital(invitation.getDepartmentId())
                .filter(department -> department.getHospital() != null
                    && invitation.getHospitalId().equals(department.getHospital().getId()));
    }

    /** The role was offered on the authority of the admin who sent it: still a live account, and an admin there. */
    private void requireSenderStillAdmin(StaffInvitation invitation) {
        UUID senderId = invitation.getInvitedByUserId();
        boolean live = userRepository.findById(senderId)
            .filter(sender -> sender.isActive() && !sender.isDeleted()).isPresent();
        if (!live || !assignmentRepository.existsByUserIdAndHospitalIdAndRole_CodeIgnoreCaseAndActiveTrue(senderId,
                invitation.getHospitalId(), HOSPITAL_ADMIN)) {
            throw new ConflictException(MSG_SENDER_GONE);
        }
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
            shownStatusOf(invitation), invitation.getCreatedAt(), invitation.getExpiresAt(),
            invitation.getStatus() == StaffInvitationStatus.ACCEPTED ? invitation.getRespondedAt() : null, acceptedBy);
    }

    /** The state as the inviting hospital reads it: one its person declined waits, then expires, like any other. */
    private static StaffInvitationStatus shownStatusOf(StaffInvitation invitation) {
        if (invitation.getStatus() != StaffInvitationStatus.DECLINED) {
            return invitation.getStatus();
        }
        return invitation.getExpiryFiledAt() == null ? StaffInvitationStatus.PENDING : StaffInvitationStatus.EXPIRED;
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
        return departmentOf(invitation).map(Department::getName).orElse(null);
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

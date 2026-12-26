package com.example.hms.service;

import com.example.hms.payload.dto.PortalActivationSmsStatusDTO;

import com.example.hms.security.audit.AuditSubjectRef;
import com.example.hms.service.integration.SmsRecipientAllowlist;
import com.example.hms.service.integration.SmsFailureKeys;
import com.example.hms.config.SecurityConstants;
import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ConflictException;
import com.example.hms.exception.NotificationTransportUnavailableException;
import com.example.hms.security.LoginAttemptService;
import com.example.hms.utility.TransactionCallbacks;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.event.AssignmentCreatedEvent;
import com.example.hms.service.i18n.PatientLocaleResolver;
import com.example.hms.mapper.UserRoleHospitalAssignmentMapper;
import com.example.hms.model.Hospital;
import com.example.hms.model.Organization;
import com.example.hms.model.Patient;
import com.example.hms.model.Role;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.model.UserRole;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.model.UserRoleId;
import com.example.hms.payload.dto.AssignmentAction;
import com.example.hms.payload.dto.AssignmentMinimalDTO;
import com.example.hms.payload.dto.NotificationDeliveryStatusDTO;
import com.example.hms.model.ActivationDeliveryState;
import com.example.hms.service.activation.ActivationDeliveryLedger;
import com.example.hms.utility.ActivationDeliveryTracker;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.payload.dto.UserRoleHospitalAssignmentRequestDTO;
import com.example.hms.payload.dto.UserRoleHospitalAssignmentResponseDTO;
import com.example.hms.payload.dto.assignment.AssignmentSearchCriteria;
import com.example.hms.payload.dto.assignment.UserRoleAssignmentBatchResponseDTO;
import com.example.hms.payload.dto.assignment.UserRoleAssignmentBulkImportRequestDTO;
import com.example.hms.payload.dto.assignment.UserRoleAssignmentBulkImportResponseDTO;
import com.example.hms.payload.dto.assignment.UserRoleAssignmentBulkImportResultDTO;
import com.example.hms.payload.dto.assignment.UserRoleAssignmentFailureDTO;
import com.example.hms.payload.dto.assignment.UserRoleAssignmentMultiRequestDTO;
import com.example.hms.payload.dto.assignment.UserRoleAssignmentPublicViewDTO;
import com.example.hms.specification.UserRoleHospitalAssignmentSpecification;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.OrganizationRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.RoleRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.repository.UserRoleRepository;
import com.example.hms.service.support.AssignmentReferences;
import com.example.hms.service.support.UserAccountAccess;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.MessageSource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.security.SecureRandom;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.i18n.LocaleContextHolder;
import com.example.hms.security.provider.ClinicalHospitals;
import com.example.hms.security.provider.FacilityAssignmentGuard;

@Service
@RequiredArgsConstructor
@Slf4j
@Transactional
public class UserRoleHospitalAssignmentServiceImpl implements UserRoleHospitalAssignmentService {
    /** Request properties a refusal names (QA D1352 class, round 30). */
    private static final String FIELD_ACTIVE = "active";

    private static final String UNKNOWN_ROLE = "UNKNOWN_ROLE";
    private static final String UNKNOWN_USER = "unknown user";
    private static final String AUDIT_ENTITY_ASSIGNMENT = "USER_ROLE_ASSIGNMENT";


    private static final String ROLE_SUPER_ADMIN = "ROLE_SUPER_ADMIN";
    private static final String MSG_REMOVE_OWN = "users.assignment.removeOwn";
    private static final String MSG_GRANT_OWN = "users.assignment.grantOwn";
    private static final String MSG_STAFF_ACCESS_OUT_OF_REACH = "staff.deactivate.accessOutOfReach";
    /** QA D902: the codes the super-admin role is stored under. */
    private static final Set<String> SUPER_ADMIN_CODES = Set.of(ROLE_SUPER_ADMIN, "SUPER_ADMIN");
    private static final String ROLE_DOCTOR = "ROLE_DOCTOR";
    private static final String ROLE_PATIENT = "ROLE_PATIENT";
    private static final String MSG_PATIENT_FROM_PATIENT_FORM = "assignments.roles.patientFromPatientForm";
    private static final String ROLE_PREFIX = "ROLE_";
    private static final String GLOBAL_SCOPE = "GLOBAL";
    private static final String MSG_ASSIGNMENT_NOT_FOUND = "roleAssignment.notFound";
    private static final String MSG_ASSIGNMENT_CONFLICT = "assignment.conflict";
    private static final String MSG_ASSIGNMENT_CONFLICT_INACTIVE = "assignment.conflict.inactive";
    private static final String MSG_ASSIGNMENT_DOCTOR_CONFLICT = "assignment.doctor.conflict";
    private static final String MSG_ROLE_DELETE_CONFLICT = "role.delete.conflict";
    private static final String MSG_ROLE_NOT_FOUND = "role.notfound";
    private static final String MSG_ROLE_NOT_FOUND_BY_NAME = "role.notfound.byname";
    private static final String MSG_ROLE_REQUIRED = "role.required";
    private static final String MSG_USER_NOT_FOUND = "user.notfound";
    /** QA D4020: unknown, out of reach or patient-only holder: one answer. */
    private static final String MSG_HOLDER_UNAVAILABLE = "assignment.holder.unavailable";
    private static final String MSG_PATIENT_ROW_STAYS_PATIENT = "assignment.patientRow.staysPatient";
    private static final String MSG_HOSPITAL_NOT_FOUND = "hospital.notfound";
    private static final String MSG_ORGANIZATION_NOT_FOUND = "organization.notfound";
    private static final String DEFAULT_ROLE_ALREADY_ASSIGNED = "Role already assigned to this user for this hospital.";
    private static final String DEFAULT_ROLE_ASSIGNED_INACTIVE =
        "This role was assigned to this user at this hospital before and is now inactive. Reactivate that assignment instead.";
    private static final String DEFAULT_ROLE_DELETE_CONFLICT = "Cannot delete role. It is assigned to one or more users.";
    private static final String DEFAULT_DOCTOR_CONFLICT_MESSAGE = "An active DOCTOR assignment already exists for this user in the given hospital.";
    private static final String DEFAULT_SUPER_ADMIN_SCOPE_MESSAGE = "assignment.superAdmin.noHospital";
    private static final String DEFAULT_INVALID_UUID_MESSAGE = "Invalid UUID value: ";
    private static final String DEFAULT_INVALID_BOOLEAN_MESSAGE = "Invalid boolean value: ";
    private static final String DEFAULT_INVALID_DATE_MESSAGE = "Invalid date value: ";
    private static final String DEFAULT_ROW_MISSING_USER = "assignment.csv.rowMissingUser";
    private static final String DEFAULT_ROW_MISSING_ROLE = "assignment.csv.rowMissingRole";
    private static final String DEFAULT_PROCESSING_ERROR = "assignment.csv.unprocessable";
    private static final String MSG_ASSIGNMENT_INVALID_CODE = "assignment.confirmation.invalid";
    private static final String MSG_ASSIGNMENT_ALREADY_CONFIRMED = "assignment.confirmation.already";
    private static final String MSG_ASSIGNMENT_ACTOR_MISMATCH = "assignment.confirmation.actor-mismatch";
    private static final String MSG_ASSIGNMENT_CODE_REGISTRAR_ONLY = "assignment.activationCode.registrarOnly";
    private static final String MSG_ASSIGNMENT_CODE_EXPIRED = "assignment.activationCode.expired";
    private static final String MSG_PATIENT_INVITATION_NOT_FOUND = "assignment.patientInvitation.notFound";
    /** The audit detail that names the assignment: its human-facing code, never the confirmation code. */
    private static final String DETAIL_ASSIGNMENT_CODE = "assignmentCode";
    private static final String MSG_ASSIGNMENT_NOT_FOUND_BY_CODE = "assignment.notfound.bycode";
    private static final String MSG_ACCOUNT_DISABLED_BY_ADMIN = "assignment.confirmation.accountDisabled";
    private static final String DEFAULT_HOLDER_CHANGE = "assignment.holderChange.superAdminOnly";
    /** QA D915: a key, so the refusal reads in the caller's language. */
    private static final String DEFAULT_ACTIVATION_THROUGH_CODE = "assignment.activation.throughCode";
    /** How long a confirmation code works. Public: the watch data check on dead invitations reads it too. */
    public static final long CONFIRMATION_CODE_EXPIRY_HOURS = 48;
    /** The checklist of a role with no checklist of its own (its bundle key segment). */
    private static final String DEFAULT_CHECKLIST_KEY = "DEFAULT";
    private static final List<String> DEFAULT_PROFILE_CHECKLIST = List.of(
        "Review and confirm your personal information",
        "Add at least one emergency contact",
        "Verify your preferred communication details"
    );
    private static final Map<String, List<String>> ROLE_PROFILE_CHECKLISTS = Map.ofEntries(
        Map.entry(ROLE_DOCTOR, List.of(
            "Upload your medical license and credentials",
            "Set your primary specialties and departments",
            "Publish your consultation availability"
        )),
        Map.entry("ROLE_NURSE", List.of(
            "Provide nursing license details",
            "Confirm shift preferences and availability",
            "Review assigned wards or units"
        )),
        Map.entry("ROLE_RECEPTIONIST", List.of(
            "Verify front-desk contact information",
            "Review visitor intake checklist",
            "Confirm escalation procedures"
        )),
        Map.entry("ROLE_HOSPITAL_ADMIN", List.of(
            "Classify the sensitive departments (psychiatry, addiction, HIV, family planning) so their records stay behind break-the-glass across hospitals",
            "Review the hospital's record-access posture and opt-out register",
            "Verify critical incident escalation contacts"
        )),
        Map.entry(ROLE_SUPER_ADMIN, List.of(
            "Enable multi-factor authentication",
            "Review organization level notification settings",
            "Verify critical incident escalation contacts"
        ))
    );
    private static final DateTimeFormatter DATE_FORMAT_DD_MM_YYYY = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final DateTimeFormatter DATE_FORMAT_MM_DD_YYYY = DateTimeFormatter.ofPattern("MM/dd/yyyy");
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final List<DateTimeFormatter> SUPPORTED_DATE_FORMATS = List.of(
        DateTimeFormatter.ISO_LOCAL_DATE,
        DATE_FORMAT_DD_MM_YYYY,
        DATE_FORMAT_MM_DD_YYYY
    );

    private final SmsService smsService;
    private final EmailService emailService;
    private final AuditEventLogService auditEventLogService;
    private final AssignmentLinkService assignmentLinkService;

    private final UserRepository userRepository;
    private final LoginAttemptService loginAttemptService;
    private final RoleRepository roleRepository;
    private final HospitalRepository hospitalRepository;
    private final UserRoleRepository userRoleRepository;
    private final UserRoleHospitalAssignmentRepository assignmentRepository;
    private final OrganizationRepository organizationRepository;
    private final StaffRepository staffRepository;
    private final com.example.hms.repository.EncounterRepository encounterRepository;
    private final PatientRepository patientRepository;
    private final UserRoleHospitalAssignmentMapper mapper;
    private final MessageSource messageSource;
    private final com.example.hms.utility.RoleValidator roleValidator;
    private final ApplicationEventPublisher eventPublisher;
    private final UserAccountAccess accountAccess;
    /** QA r70 review of #1281: burns an invitation code in its own transaction. */
    private final com.example.hms.service.support.ActivationCodeBurner activationCodeBurner;
    /** QA r70 D3201: lazily, so this service never waits on the security configuration that defines it. */
    private final org.springframework.beans.factory.ObjectProvider<org.springframework.security.crypto.password.PasswordEncoder>
        passwordEncoderProvider;
    /** Role/facility compatibility and one kind of facility per user (provider plan §3.2, §3.2a). */
    private final FacilityAssignmentGuard facilityAssignmentGuard;
    /** Every other kind of record that still points at an assignment (QA round 14). */
    private final AssignmentReferences assignmentReferences;
    /**
     * QA D1123: the language a patient stated (medical-history tab) for their
     * activation SMS. Setter-injected and optional: unit tests that build this
     * service with mocks fall back to the request's language.
     */
    private PatientLocaleResolver patientLocaleResolver;

    /**
     * QA r111 P3-01 (review): a retired assignment leaves its staff record unable to take new work, so that
     * record's future work is handed over like any deactivation (slots closed, templates stopped, visits to
     * reassign). Setter-injected and optional, so the unit tests that build this service with mocks keep their
     * constructor.
     */
    private com.example.hms.service.StaffDeactivationEffects deactivationEffects;

    @Autowired(required = false)
    void setDeactivationEffects(com.example.hms.service.StaffDeactivationEffects deactivationEffects) {
        this.deactivationEffects = deactivationEffects;
    }

    /**
     * Review of #1842. Required in the application context; setter-injected so the unit tests that build this service
     * with mocks keep their constructor.
     */
    private com.example.hms.service.support.OpenStaffInvitations openInvitations;

    @Autowired
    void setOpenInvitations(com.example.hms.service.support.OpenStaffInvitations openInvitations) {
        this.openInvitations = openInvitations;
    }

    /**
     * A role taken away here is not given back by an invitation sent before. Called before the rows change; they are
     * read again, locked, so what follows decides on them as they are now.
     */
    private void closeInvitationsTo(Collection<UserRoleHospitalAssignment> rows) {
        if (openInvitations != null) {
            openInvitations.closeFor(rows, accountAccess.currentUserId().orElse(null));
        }
    }

    /** The staff records of these retired assignments hand over their future work. */
    private void handOverStaffWork(Collection<UserRoleHospitalAssignment> retired) {
        if (deactivationEffects == null || retired == null) {
            return;
        }
        // Review of #1732: every staff row of the batch in one call, so they are locked in one order (by id).
        List<com.example.hms.model.Staff> affected = new java.util.ArrayList<>();
        for (UserRoleHospitalAssignment assignment : retired) {
            if (assignment.getId() != null) {
                affected.addAll(staffRepository.findByAssignment_Id(assignment.getId()));
            }
        }
        deactivationEffects.applyToNoLongerActive(affected);
    }

    @Autowired(required = false)
    void setPatientLocaleResolver(PatientLocaleResolver patientLocaleResolver) {
        this.patientLocaleResolver = patientLocaleResolver;
    }

    /**
     * Review of #1711: a patient this hospital does not hold (no registration here) is not the desk's: the activation
     * state answers exactly as an unknown patient (404), and the reveal, the re-send and the SMS status as a missing
     * invitation, whatever PATIENT assignment remains ({@link #deskPatientInvitation}). Required in the application
     * context; setter-injected so the unit tests that build this service with mocks keep their constructor.
     */
    private com.example.hms.repository.PatientHospitalRegistrationRepository registrations;

    @Autowired
    void setRegistrations(com.example.hms.repository.PatientHospitalRegistrationRepository registrations) {
        this.registrations = registrations;
    }

    /**
     * QA D4712: the activation SMS's delivery state. Setter-injected and
     * optional: unit tests that build this service with mocks keep their
     * constructor, and then nothing is tracked.
     */
    private com.example.hms.service.sms.SmsDeliveryReceiptService smsDeliveryReceipts;

    /**
     * V716 (R112-K3-02): the last activation outcome per invitation and channel, kept for the
     * administrator. Setter-injected and optional for the same reason as {@link #smsDeliveryReceipts}.
     */
    private ActivationDeliveryLedger activationDeliveryLedger;

    @Autowired(required = false)
    void setActivationDeliveryLedger(ActivationDeliveryLedger activationDeliveryLedger) {
        this.activationDeliveryLedger = activationDeliveryLedger;
    }

    /**
     * QA r117: the boundary of the one best-effort read of the invitation's SMS step
     * ({@link #welcomeMailQueued}). Setter-injected and optional like the ledger it reads.
     */
    private com.example.hms.service.support.IsolatedReads isolatedReads;

    @Autowired(required = false)
    void setIsolatedReads(com.example.hms.service.support.IsolatedReads isolatedReads) {
        this.isolatedReads = isolatedReads;
    }

    @Autowired(required = false)
    void setSmsDeliveryReceipts(com.example.hms.service.sms.SmsDeliveryReceiptService smsDeliveryReceipts) {
        this.smsDeliveryReceipts = smsDeliveryReceipts;
    }

    /**
     * Sends a set-password link to the holder of an account activated by its
     * registrar (no activation page, so no first password shown to them).
     * Setter-injected so the unit tests that build this service with mocks
     * keep their constructor.
     */
    private PasswordResetService passwordResetService;

    @Autowired
    void setPasswordResetService(PasswordResetService passwordResetService) {
        this.passwordResetService = passwordResetService;
    }

    /** After commit: a failed send never undoes the activation; the holder can still ask for a reset. */
    private void sendSetPasswordLink(UUID holderId) {
        if (passwordResetService == null) {
            log.warn("🔑 No set-password link sent for user {}: no reset service", holderId);
            return;
        }
        try {
            passwordResetService.sendSetPasswordLink(holderId, EmailService.DEFAULT_RECIPIENT_LOCALE);
        } catch (RuntimeException ex) {
            log.warn("🔑 Set-password link for user {} failed: {}", holderId, ex.getClass().getSimpleName());
        }
    }

    /* ===================== Create ===================== */

    private UserRoleHospitalAssignmentResponseDTO toDtoWithLinks(UserRoleHospitalAssignment assignment) {
        UserRoleHospitalAssignmentResponseDTO dto = mapper.toResponseDTO(assignment);
        if (dto == null || assignment == null) {
            return dto;
        }
        String assignmentCode = assignment.getAssignmentCode();
        if (assignmentCode != null && !assignmentCode.isBlank()) {
            dto.setProfileCompletionUrl(profileCompletionUrl(assignment));
            dto.setAssignerConfirmationUrl(assignerConfirmationUrl(assignment));
        }
        dto.setProfileChecklist(localizedProfileChecklist(assignment.getRole()));
        dto.setConfirmationVerified(assignment.getConfirmationVerifiedAt() != null);
        return dto;
    }

    @Override
    public UserRoleHospitalAssignmentResponseDTO assignRole(UserRoleHospitalAssignmentRequestDTO dto) {
        Locale locale = LocaleContextHolder.getLocale();
        UserRoleHospitalAssignment assignment = createAssignment(dto, locale, true, true);
        // The assignments page puts this row straight into its list: it carries the caller's actions (QA R107-07).
        return toCallerView(assignment);
    }

    @Override
    public UserRoleHospitalAssignmentResponseDTO assignRoleOnAccountCreation(UserRoleHospitalAssignmentRequestDTO dto) {
        Locale locale = LocaleContextHolder.getLocale();
        // #1136 follow-up (QA r46): an account nobody can activate (a newborn) sends no invitation and no FYI.
        UserRoleHospitalAssignment assignment = createAssignment(dto, locale, !dto.isNoInvitation(), false);
        return toDtoWithLinks(assignment);
    }

    @Override
    public UUID grantAcceptedStaffInvitation(UUID userId, UUID roleId, UUID hospitalId, UUID invitedByUserId) {
        Locale locale = LocaleContextHolder.getLocale();
        User user = userRepository.findById(userId).orElseThrow(UserRoleHospitalAssignmentServiceImpl::holderNotFound);
        Role role = roleRepository.findById(roleId)
            .orElseThrow(() -> new ResourceNotFoundException(MSG_ROLE_NOT_FOUND, roleId));
        Hospital hospital = hospitalRepository.findById(hospitalId)
            .orElseThrow(() -> new ResourceNotFoundException(MSG_HOSPITAL_NOT_FOUND, hospitalId));
        String roleCode = getRoleCode(role);
        // Decided when the invitation was sent, asked again: an invitation never carries an admin or patient role.
        requireNotPatientGrant(roleCode);
        if (UserAccountAccess.ADMIN_ROLES.contains(stripRolePrefix(roleCode))) {
            throw new AccessDeniedException("Access denied");
        }
        facilityAssignmentGuard.requireCompatible(roleCode, hospital);
        FacilityAssignmentGuard.requireOpenForAssignment(hospital);
        facilityAssignmentGuard.requireSingleFacilityKind(user, roleCode, hospital, null);
        // One row per person, hospital and role: the one deactivated here earlier is taken up again.
        UserRoleHospitalAssignment assignment = assignmentRepository
            .findByUserIdAndHospitalIdAndRoleId(userId, hospitalId, roleId)
            .filter(row -> Boolean.FALSE.equals(row.getActive()))
            .orElse(null);
        if (assignment == null) {
            checkExistingAssignment(user, role, hospital, locale);
            assignment = UserRoleHospitalAssignment.builder().user(user).hospital(hospital).role(role).build();
            assignment.setAssignmentCode(generateAssignCode(user, hospital));
        }

        requireOwnAccountAge(assignment);
        LocalDateTime now = LocalDateTime.now();
        assignment.setStartDate(LocalDate.now());
        assignment.setActive(true);
        // No code: the person accepted from their own signed-in account, which is what a confirmed code proves.
        assignment.setConfirmationCode(null);
        assignment.setConfirmationVerifiedAt(now);
        assignment.setRegisteredBy(invitedByUserId == null ? null : userRepository.findById(invitedByUserId).orElse(null));
        UserRoleHospitalAssignment saved = assignmentRepository.save(assignment);
        resolveActivationDeliveries(saved.getId(), ActivationDeliveryState.RESOLUTION_ACTIVATED);
        syncLegacyRole(user, role);
        // After the commit: the audit's own transaction cannot see the row before, and would file it at no hospital.
        com.example.hms.utility.TransactionCallbacks.afterCommit(() -> recordAssignmentConfirmationAudit(saved, user));
        log.info("✅ Assignment '{}' granted from an accepted staff invitation (role '{}', hospital {})",
            saved.getId(), roleCode, hospital.getId());
        return saved.getId();
    }

    /**
     * @param adminRequest true for the {@code /assignments} writes (single,
     *                     multi-scope, bulk): the caller may grant only what
     *                     {@link UserAccountAccess#requireMayGrant} allows, at
     *                     a hospital it allows, checked before anything is
     *                     saved. False only for {@link #assignRoleOnAccountCreation},
     *                     whose caller has already decided the grant.
     */
    private UserRoleHospitalAssignment createAssignment(UserRoleHospitalAssignmentRequestDTO dto,
                                                        Locale locale,
                                                        boolean sendNotifications,
                                                        boolean adminRequest) {
        Role role = resolveRole(dto, locale);
        String roleCode = getRoleCode(role);
        // The role first, before anything about the assignee is looked up, so
        // a refused caller learns nothing from the user lookup either; then
        // the hospital once it is resolved. The same two steps as admin-register.
        UserAccountAccess.Grant grant = adminRequest ? requireMayGrant(roleCode) : null;
        if (adminRequest) {
            requireNotPatientGrant(roleCode);
        }

        enforceRoleScopeConstraints(dto, roleCode, adminRequest);

        Hospital hospital = resolveHospitalHumanAware(dto, role);
        if (grant != null) {
            requireGrantAt(grant, hospital, roleCode);
        }
        facilityAssignmentGuard.requireCompatible(roleCode, hospital);
        // QA D789: an archived hospital takes no new role (a 409 before anything is saved).
        FacilityAssignmentGuard.requireOpenForAssignment(hospital);
        User user = resolveUser(dto);
        if (adminRequest) {
            requireHolderInCallersReach(user);
            requireNotSelfGrant(user);
        }
        facilityAssignmentGuard.requireSingleFacilityKind(user, roleCode, hospital, null);
        checkActiveDoctorConflict(dto, user, role, hospital, locale);
        checkExistingAssignment(user, role, hospital, locale);

        UserRoleHospitalAssignment assignment = mapper.toEntity(dto, user, hospital, role);
        assignment.setStartDate(dto.getStartDate() != null ? dto.getStartDate() : LocalDate.now());
        assignment.setAssignmentCode(generateAssignCode(user, hospital));
        assignment.setConfirmationCode(generateConfirmationCode());
        assignment.setConfirmationSentAt(LocalDateTime.now());
        assignment.setConfirmationVerifiedAt(null);

        // The registrar is the caller, by id, never a request field: it is the
        // one person /confirm accepts. An /assignments write needs one; account
        // creation has one only when an admin registers (none on
        // self-registration or bootstrap).
        assignment.setRegisteredBy(adminRequest
            ? requireCallerAccount()
            : accountAccess.currentUserId().flatMap(userRepository::findById).orElse(null));

        UserRoleHospitalAssignment saved = assignmentRepository.save(assignment);

        log.info("✅ Assigned role '{}' to user {}{}",
            roleCode,
            user.getId(),
            hospital != null ? (" in hospital " + hospital.getId()) : " (global)");

        syncLegacyRole(user, role);
        if (sendNotifications) {
            // Publish an after-commit event so that email + SMS are only dispatched
            // once the transaction has committed and the assignment row is visible.
            // This prevents ghost links where the email is sent for a rolled-back assignment.
            eventPublisher.publishEvent(new AssignmentCreatedEvent(saved.getId(),
                !adminRequest && dto.isWelcomeMailCarriesCode()));
        }
        recordAssignmentAudit(saved);

        return saved;
    }

    private User resolveUser(UserRoleHospitalAssignmentRequestDTO dto) {
        if (dto.getUserId() != null) {
            return userRepository.findById(dto.getUserId()).orElseThrow(UserRoleHospitalAssignmentServiceImpl::holderNotFound);
        }

        String identifier = dto.getUserIdentifier();
        if (identifier != null && !identifier.isBlank()) {
            String trimmed = identifier.trim();
            return userRepository.findByUsername(trimmed)
                .or(() -> userRepository.findByEmail(trimmed))
                .or(() -> userRepository.findByPhoneNumber(trimmed))
                .orElseThrow(UserRoleHospitalAssignmentServiceImpl::holderNotFound);
        }

        throw new BusinessException(MSG_USER_NOT_FOUND, (Object) null);
    }

    /**
     * QA D4020: the one answer for a holder that does not exist, for one the
     * caller may not name, and for a patient's account: the same 404, the same
     * localized sentence, and nothing typed echoed back, so the answer
     * confirms nothing about any account.
     */
    private static ResourceNotFoundException holderNotFound() {
        return new ResourceNotFoundException(MSG_HOLDER_UNAVAILABLE);
    }

    /**
     * QA D4020: an {@code /assignments} write (single, multi-scope, bulk)
     * names an EXISTING account only when the caller could already see it as
     * staff ({@link UserAccountAccess#holderReach}): an account that holds a
     * staff assignment at a hospital where the caller registers staff, or (a
     * hospital admin only) a patient of a hospital it administers. Never an
     * account known only to another hospital or organisation, never any other
     * patient-only account, and never a deleted one (but for the super-admin). Decided
     * from the caller's own assignments, whatever {@code X-Hospital-Id} says,
     * and before anything is saved or sent: a refused holder gets no
     * invitation. A brand-new person is registered through admin-register,
     * which creates the account.
     */
    private void requireHolderInCallersReach(User holder) {
        List<UserRoleHospitalAssignment> holderRows = assignmentRepository.findByUserId(holder.getId());
        UserAccountAccess.HolderReach reach = accountAccess.holderReach();
        boolean refused = !reach.mayName(holderRows)
            || (accountAccess.isPatientOnly(holder, holderRows) && !reach.isOwnPatient(holderRows))
            || (holder.isDeleted() && !accountAccess.callerSeesDeletedAccounts());
        if (refused) {
            throw holderNotFound();
        }
    }

    /**
     * QA D626/D664: no {@code /assignments} write (single, multi-scope, bulk,
     * or an update that changes the role) grants PATIENT, whoever asks. A
     * patient is registered from the patient form, which creates the patient
     * record with the grant; a bare PATIENT row here left an account with a
     * patient role and no patient. The same 400 as admin-register. An update
     * that keeps an existing PATIENT row a PATIENT row is not a grant.
     */
    private void requireNotPatientGrant(String roleCode) {
        if (isRoleCode(roleCode, ROLE_PATIENT)) {
            throw new BusinessException(MSG_PATIENT_FROM_PATIENT_FORM);
        }
    }

    private void enforceRoleScopeConstraints(UserRoleHospitalAssignmentRequestDTO dto, String roleCode,
                                             boolean adminRequest) {
        if (isRoleCode(roleCode, ROLE_SUPER_ADMIN)) {
            enforceSuperAdminScope(dto, adminRequest);
            return;
        }

        if (isRoleCode(roleCode, ROLE_PATIENT)) {
            // Patient assignments start inactive — activated after email verification
            if (Boolean.TRUE.equals(dto.getActive())) {
                throw new com.example.hms.exception.FieldBusinessException(FIELD_ACTIVE, "assignment.patient.mustStartInactive");
            }
            if (dto.getActive() == null) {
                dto.setActive(Boolean.FALSE);
            }
            return;
        }

        // All other roles (staff / admin): assignments start INACTIVE until the
        // assignee verifies the confirmation code sent by email.  The assignment
        // is activated in verifyAssignmentByCode() after successful verification.
        dto.setActive(Boolean.FALSE);
    }

    /**
     * A SUPER_ADMIN row is global, and active at once only when a verified
     * super-admin grants it, or when account creation asks for it explicitly
     * (the first-user bootstrap). Never by default: an admin request from
     * anyone else starts inactive whatever it asks for, and the grant check
     * has already refused it before this point.
     */
    private void enforceSuperAdminScope(UserRoleHospitalAssignmentRequestDTO dto, boolean adminRequest) {
        if (dto.getHospitalId() != null
            || (dto.getHospitalCode() != null && !dto.getHospitalCode().isBlank())
            || (dto.getHospitalName() != null && !dto.getHospitalName().isBlank())) {
            throw new com.example.hms.exception.FieldBusinessException("hospitalId", DEFAULT_SUPER_ADMIN_SCOPE_MESSAGE);
        }
        boolean verifiedSuperAdmin = adminRequest && roleValidator.isSuperAdminFromJwtClaim();
        if (dto.getActive() == null || (adminRequest && !verifiedSuperAdmin)) {
            dto.setActive(verifiedSuperAdmin);
        }
    }

    /* ===================== Update ===================== */

    @Override
    public UserRoleHospitalAssignmentResponseDTO updateAssignment(UUID id, UserRoleHospitalAssignmentRequestDTO dto) {
        final Locale locale = LocaleContextHolder.getLocale();

        // The row as it stands must be one the caller may change, and the row
        // after the change one the caller could have granted (the create rule,
        // on the new role at the new hospital). QA D4020: an update can
        // restart the invitation, so the holder must be one the caller knows.
        UserRoleHospitalAssignment target = findReinvitable(id);
        boolean verifiedSuperAdmin = roleValidator.isSuperAdminFromJwtClaim();
        // Before any user lookup: a 404 for an unknown id against a 400 for a
        // known one would tell the caller which user ids exist platform-wide.
        requireSameHolder(dto.getUserId(), target, verifiedSuperAdmin);

        User newUser = resolveUserForUpdate(dto, target);
        Role newRole = resolveRoleForUpdate(dto, target, locale);
        Hospital newHospital = resolveHospitalForUpdate(dto, target, newRole, locale);

        String newRoleCode = getRoleCode(newRole);
        requireGrantAt(requireMayGrant(newRoleCode), newHospital, newRoleCode);
        if (!isRoleCode(getRoleCode(target.getRole()), ROLE_PATIENT)) {
            requireNotPatientGrant(newRoleCode);
        }
        requireNoStaffRoleForPatient(target, newUser, newRoleCode);
        facilityAssignmentGuard.requireCompatible(newRoleCode, newHospital);
        requireActivationThroughCode(dto, target);
        // Decided before the mapper overwrites the row's current role and hospital.
        boolean reinvite = !verifiedSuperAdmin && isNewGrant(target, newRole, newHospital);
        // QA D789: a row that stays or comes on, or is re-invited, at an archived
        // hospital is refused; switching one off there is still allowed.
        boolean activeAfter = dto.getActive() != null ? dto.getActive() : Boolean.TRUE.equals(target.getActive());
        if (activeAfter || reinvite) {
            FacilityAssignmentGuard.requireOpenForAssignment(newHospital);
        }

        enforcePatientInactiveConstraint(dto, newRole, target);
        checkTupleDuplicateOnUpdate(id, target, newUser, newRole, newHospital, locale);
        // QA D902: a new role, a new holder or a switch-off takes the grant
        // away from whoever held it - never the caller's own, never the last
        // live super-admin's. Decided before the mapper overwrites the row.
        if (takesGrantAway(target, newUser, newRole, activeAfter)) {
            requireNotCallersOwn(target);
            requireSuperAdminRemains(List.of(target));
        }
        requireNoSelfGrantThroughEdit(target, newUser, newHospital, activeAfter);

        if (Boolean.TRUE.equals(dto.getActive())) {
            checkActiveDoctorConflict(dto, newUser, newRole, newHospital, locale);
        }
        // Resolved before anything on the row changes: a re-invite with no
        // registrar would leave a row nobody can confirm.
        User newRegistrar = reinvite ? requireCallerAccount() : null;

        boolean switchedOff = Boolean.TRUE.equals(target.getActive()) && !activeAfter;
        if (!samePerson(target, newUser) || isNewGrant(target, newRole, newHospital) || switchedOff) {
            closeInvitationsTo(List.of(target));
        }
        boolean wasActive = Boolean.TRUE.equals(target.getActive());
        boolean samePersonAndHospital = samePerson(target, newUser)
            && !hasDifferentHospital(target.getHospital(), newHospital);
        mapper.updateEntity(target, dto, newHospital, newRole);
        target.setUser(newUser);
        if (reinvite) {
            restartInvitation(target, newUser, newHospital, newRegistrar);
        }
        if (!samePersonAndHospital) {
            // Accepted by somebody else, or at another hospital: it says nothing about this one.
            target.setPreviouslyVerifiedAt(null);
        }

        if (Boolean.TRUE.equals(target.getActive())) {
            facilityAssignmentGuard.requireSingleFacilityKind(newUser, newRoleCode, newHospital, target.getId());
        }
        UserRoleHospitalAssignment saved = assignmentRepository.save(target);
        if (!wasActive && Boolean.TRUE.equals(saved.getActive())) {
            restoreLinkedStaff(saved);
        }
        if (wasActive && !Boolean.TRUE.equals(saved.getActive())) {
            // QA r111 P3-01 (review): switched off by the edit or a re-invite: their future work is handed over.
            handOverStaffWork(List.of(saved));
        }
        if (reinvite) {
            eventPublisher.publishEvent(new AssignmentCreatedEvent(saved.getId()));
            recordAssignmentAudit(saved);
        }
        log.info("🔄 Updated assignment ID '{}' for user '{}'", id, newUser.getId());
        return toCallerView(saved);
    }

    /**
     * QA D4020: an edit gives no staff role to a patient either. A PATIENT row
     * stays a PATIENT row (a staff member is registered from the staff form),
     * and a row moved to another holder (the super-admin's edit) never lands a
     * staff role on a patient-only account. Same answers as the create path.
     */
    private void requireNoStaffRoleForPatient(UserRoleHospitalAssignment target, User newUser, String newRoleCode) {
        if (isRoleCode(newRoleCode, ROLE_PATIENT)) {
            return;
        }
        if (isRoleCode(getRoleCode(target.getRole()), ROLE_PATIENT)) {
            throw new BusinessException(MSG_PATIENT_ROW_STAYS_PATIENT);
        }
        boolean newHolder = target.getUser() == null || !Objects.equals(target.getUser().getId(), newUser.getId());
        if (newHolder && accountAccess.isPatientOnly(newUser, assignmentRepository.findByUserId(newUser.getId()))) {
            throw holderNotFound();
        }
    }

    private static boolean samePerson(UserRoleHospitalAssignment target, User newUser) {
        return target.getUser() != null && newUser.getId().equals(target.getUser().getId());
    }

    /**
     * A new role or hospital is a new grant: for anyone but a verified
     * super-admin it starts over as a fresh POST would (see {@link #restartInvitation}).
     */
    private boolean isNewGrant(UserRoleHospitalAssignment target, Role newRole, Hospital newHospital) {
        return !newRole.getId().equals(target.getRole().getId())
            || hasDifferentHospital(target.getHospital(), newHospital);
    }

    /**
     * The row starts over as a fresh POST: inactive, new codes, verification
     * cleared, and the caller as its registrar. The registrar receives the new
     * code and is the one {@link #confirmAssignment} accepts; keeping the
     * original one would hand the new grant to someone the caller chose
     * nothing about, who may hold no rights at the new hospital.
     */
    private void restartInvitation(UserRoleHospitalAssignment target, User holder, Hospital hospital,
                                   User registrar) {
        target.setRegisteredBy(registrar);
        target.setActive(false);
        target.setAssignmentCode(generateAssignCode(holder, hospital));
        target.setConfirmationCode(generateConfirmationCode());
        target.setConfirmationSentAt(LocalDateTime.now(ZoneId.systemDefault()));
        target.setConfirmationVerifiedAt(null);
    }

    /**
     * The caller's own account, by the same id {@link UserAccountAccess#assignmentScope}
     * decided the caller's scope with, not by the principal's name (an OIDC
     * token without a username, or a phone-keyed account, would not resolve).
     *
     * @throws BusinessException when the caller has no resolvable account
     */
    private User requireCallerAccount() {
        return accountAccess.currentUserId()
            .flatMap(userRepository::findById)
            .orElseThrow(() -> new BusinessException("assignment.actor.unresolved"));
    }

    /**
     * Only a super-admin hands an existing row to another person. For anyone
     * else that is a new grant to someone who never confirmed a code, so it
     * goes through a new assignment and its own verification.
     */
    private static void requireSameHolder(UUID requestedUserId, UserRoleHospitalAssignment target,
                                          boolean verifiedSuperAdmin) {
        User current = target.getUser();
        boolean holderChanged = requestedUserId != null
            && (current == null || !requestedUserId.equals(current.getId()));
        if (holderChanged && !verifiedSuperAdmin) {
            throw new BusinessException(DEFAULT_HOLDER_CHANGE);
        }
    }

    /**
     * Only a super-admin switches an assignment on by hand. Anyone else's
     * inactive row is activated by its holder's confirmation code (or the
     * registrar's confirm): the verification that ticking "active" would
     * otherwise skip. A fresh code is the regenerate path.
     */
    private void requireActivationThroughCode(UserRoleHospitalAssignmentRequestDTO dto,
                                              UserRoleHospitalAssignment target) {
        if (Boolean.TRUE.equals(dto.getActive()) && !Boolean.TRUE.equals(target.getActive())
                && !roleValidator.isSuperAdminFromJwtClaim()) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_ACTIVE, DEFAULT_ACTIVATION_THROUGH_CODE);
        }
    }

    private User resolveUserForUpdate(UserRoleHospitalAssignmentRequestDTO dto,
                                      UserRoleHospitalAssignment target) {
        if (dto.getUserId() == null) {
            return target.getUser();
        }
        return userRepository.findById(dto.getUserId()).orElseThrow(() ->
            new ResourceNotFoundException(MSG_USER_NOT_FOUND, dto.getUserId()));
    }

    private Role resolveRoleForUpdate(UserRoleHospitalAssignmentRequestDTO dto,
                                      UserRoleHospitalAssignment target, Locale locale) {
        if (dto.getRoleId() != null || (dto.getRoleName() != null && !dto.getRoleName().isBlank())) {
            return resolveRole(dto, locale);
        }
        return target.getRole();
    }

    private Hospital resolveHospitalForUpdate(UserRoleHospitalAssignmentRequestDTO dto,
                                              UserRoleHospitalAssignment target, Role newRole, Locale locale) {
        if (dto.getHospitalId() != null) {
            return resolveHospital(dto, newRole);
        }
        return target.getHospital();
    }

    private void enforcePatientInactiveConstraint(UserRoleHospitalAssignmentRequestDTO dto,
                                                  Role newRole, UserRoleHospitalAssignment target) {
        final String newRoleCode = getRoleCode(newRole);
        if (!isRoleCode(newRoleCode, ROLE_PATIENT)) {
            return;
        }
        // Patient assignments must remain inactive until email verification activates them
        if (Boolean.TRUE.equals(dto.getActive())) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_ACTIVE, "assignment.patient.cannotActivate");
        }
        if (dto.getActive() == null) {
            dto.setActive(target.getActive());
        }
    }

    private void checkTupleDuplicateOnUpdate(UUID id, UserRoleHospitalAssignment target,
                                             User newUser, Role newRole, Hospital newHospital, Locale locale) {
        boolean tupleChanged =
            !newUser.getId().equals(target.getUser().getId())
            || !newRole.getId().equals(target.getRole().getId())
            || hasDifferentHospital(target.getHospital(), newHospital);

        if (!tupleChanged) {
            return;
        }

        if (newHospital == null) {
            assignmentRepository.findByUserIdAndRoleIdAndHospitalIsNull(newUser.getId(), newRole.getId())
                .ifPresent(existing -> throwIfDifferentId(existing, id, locale));
        } else {
            assignmentRepository.findByUserIdAndHospitalIdAndRoleId(newUser.getId(), newHospital.getId(), newRole.getId())
                .ifPresent(existing -> throwIfDifferentId(existing, id, locale));
        }
    }

    private boolean hasDifferentHospital(Hospital current, Hospital proposed) {
        if (proposed == null) {
            return current != null;
        }
        return current == null || !proposed.getId().equals(current.getId());
    }

    private void throwIfDifferentId(UserRoleHospitalAssignment existing, UUID expectedId, Locale locale) {
        if (!existing.getId().equals(expectedId)) {
            throw new ConflictException(
                messageSource.getMessage(MSG_ASSIGNMENT_CONFLICT, null,
                    DEFAULT_ROLE_ALREADY_ASSIGNED, locale));
        }
    }

    /* ===================== Read ===================== */

    @Override
    @Transactional(readOnly = true)
    public UserRoleHospitalAssignmentResponseDTO getAssignmentById(UUID id) {
        UserRoleHospitalAssignment assignment = assignmentRepository.findById(id)
            .filter(found -> accountAccess.assignmentScope().covers(found))
            .orElseThrow(() -> assignmentNotFound(id));
        return toCallerView(assignment);
    }

    /**
     * The row as the caller sees it: the holder masked when unknown (QA D4020)
     * and the actions the caller may take on it (QA R107-07). Every response
     * the assignments page puts back into its list goes through here, so a
     * row's buttons never outlive a change.
     */
    private UserRoleHospitalAssignmentResponseDTO toCallerView(UserRoleHospitalAssignment assignment) {
        UserAccountAccess.HolderReach reach = accountAccess.holderReach();
        UserAccountAccess.AssignmentScope scope = accountAccess.assignmentScope();
        List<UserRoleHospitalAssignment> holderRows = scopeHolderRows(scope, reach, assignment);
        UserRoleHospitalAssignmentResponseDTO dto =
            showHolderOnlyIfKnown(toDtoWithLinks(assignment), assignment, reach, holderRows);
        if (dto != null) {
            dto.setAvailableActions(availableActions(assignment, actionCaller(), scope, reach, holderRows));
            // R112-K3-02: the row the page puts back into its list keeps the last delivery outcome.
            if (activationDeliveryLedger != null && assignment.getId() != null && !invitationComplete(assignment)) {
                dto.setLastActivationDelivery(deliveriesShownWith(dto,
                    activationDeliveryLedger.latestFor(Set.of(assignment.getId())).get(assignment.getId())));
            }
        }
        return dto;
    }

    /**
     * Every row of the holder when either rule needs them (the shield of a
     * scoped caller, the reach of one who does not reach everywhere); none
     * for a super-admin, whom neither rule depends on.
     */
    private List<UserRoleHospitalAssignment> scopeHolderRows(UserAccountAccess.AssignmentScope scope,
                                                             UserAccountAccess.HolderReach reach,
                                                             UserRoleHospitalAssignment row) {
        User holder = row.getUser();
        if ((scope.everywhere() && reach.everywhere()) || holder == null || holder.getId() == null) {
            return List.of();
        }
        return assignmentRepository.findByUserId(holder.getId());
    }

    /** Who asks, read once per response (QA R107-07). */
    /**
     * {@code fullAdmin}: the caller holds HOSPITAL_ADMIN or SUPER_ADMIN, the role the edit and delete endpoints
     * require ({@code UserRoleHospitalAssignmentController} PUT and DELETE /{id}); the list itself also admits
     * ROLE_ADMIN (an organisation administrator), who may not edit or delete.
     */
    record ActionCaller(UUID userId, boolean verifiedSuperAdmin, boolean fullAdmin) { }

    private ActionCaller actionCaller() {
        return new ActionCaller(accountAccess.currentUserId().orElse(null), roleValidator.isSuperAdminFromJwtClaim(),
            roleValidator.hasAnyAuthority(FULL_ADMIN_ROLES));
    }

    /** The roles of {@code @PreAuthorize("hasAnyRole('HOSPITAL_ADMIN','SUPER_ADMIN')")} on edit and delete. */
    private static final String[] FULL_ADMIN_ROLES = {"HOSPITAL_ADMIN", "SUPER_ADMIN"};

    /**
     * QA R107-07: « Renvoyer l'activation », « Nouveau code » and the other row
     * buttons were shown from the row's own flags and answered 404 when the
     * row was one the caller may read but not change (another administrator's
     * row, a super-admin's account, a pending row whose holder the caller
     * could not have named). This is the one answer to "may the caller do this
     * to this row?", built from the very predicates the endpoints refuse with
     * ({@link #isChangeable}, {@link UserAccountAccess.HolderReach#knowsHolderOf}, {@link #isCallersOwn},
     * {@link #superAdminRemainsWithout}, {@link #atClosedHospital},
     * {@link #ownAccountActivatable}, {@link #isRegistrar}); an action listed
     * here is one its endpoint takes. What depends on the submitted values (a
     * new role, a duplicate, the re-send cooldown, records still pointing at a
     * row) is still answered on submit, in words.
     */
    Set<AssignmentAction> availableActions(UserRoleHospitalAssignment row, ActionCaller caller,
                                           UserAccountAccess.AssignmentScope scope,
                                           UserAccountAccess.HolderReach reach,
                                           List<UserRoleHospitalAssignment> holderRows) {
        Set<AssignmentAction> actions = java.util.EnumSet.noneOf(AssignmentAction.class);
        // findChangeable: every action by id answers 404 on a row out of reach.
        if (row == null || !isChangeable(scope, row, holderRows)) {
            return actions;
        }
        boolean own = isCallersOwn(row);
        // deleteAssignment / deactivateAssignment: never one's own row, never the last super-admin's.
        if (!own && superAdminRemainsWithout(List.of(row))) {
            if (caller.fullAdmin()) {
                actions.add(AssignmentAction.DELETE);
            }
            if (stillGrantsAccess(row)) {
                actions.add(AssignmentAction.DEACTIVATE);
            }
        }
        // findReinvitable: nothing more is sent to a holder the caller could not have named.
        if (!reach.knowsHolderOf(row, holderRows)) {
            return actions;
        }
        if (caller.fullAdmin()) {
            actions.add(AssignmentAction.EDIT);
        }
        boolean open = !atClosedHospital(row);
        boolean pending = !invitationComplete(row);
        boolean active = Boolean.TRUE.equals(row.getActive());
        // Read only when an action still hangs on it (a patient's rows read the patient records).
        java.util.function.BooleanSupplier activatable = () -> ownAccountActivatable(row);
        // regenerateAssignmentCode: requireNotSelfGrant, then reissueCode's hospital and age checks.
        if (!own && open && activatable.getAsBoolean()) {
            actions.add(AssignmentAction.REGENERATE_CODE);
        }
        // resendNotifications: open, not verified, the age check, and the claim's "not active".
        if (open && pending && activatable.getAsBoolean()) {
            actions.add(AssignmentAction.RESEND_ACTIVATION);
        }
        // revealActivationCode: not complete, the age check, the open hospital, the registrar only, and a live code
        // (a revoked invitation has none; an expired one is refused rather than handed over).
        if (pending && open && isRegistrar(row, caller.userId()) && codeShowable(row) && activatable.getAsBoolean()) {
            actions.add(AssignmentAction.REVEAL_CODE);
        }
        // updateAssignment(active=true): requireActivationThroughCode (a verified super-admin),
        // enforcePatientInactiveConstraint, requireNoSelfGrantThroughEdit, the open hospital.
        if (!active && caller.verifiedSuperAdmin() && !own && open && !isPatientRole(row)) {
            actions.add(AssignmentAction.REACTIVATE);
        }
        return actions;
    }

    /**
     * QA R107-07: {@link #availableActions} for rows read elsewhere (the user
     * directory's "reactivate access" options), for the current caller.
     */
    @Override
    @Transactional(readOnly = true)
    public Map<UUID, Set<AssignmentAction>> availableActionsFor(Collection<UserRoleHospitalAssignment> rows) {
        if (rows == null || rows.isEmpty()) {
            return Map.of();
        }
        UserAccountAccess.AssignmentScope scope = accountAccess.assignmentScope();
        UserAccountAccess.HolderReach reach = accountAccess.holderReach();
        ActionCaller caller = actionCaller();
        Set<UUID> holderIds = scope.everywhere() && reach.everywhere() ? Set.of() : rows.stream()
            .filter(Objects::nonNull)
            .map(UserRoleHospitalAssignment::getUser)
            .filter(Objects::nonNull)
            .map(User::getId)
            .filter(Objects::nonNull)
            .collect(java.util.stream.Collectors.toSet());
        Map<UUID, List<UserRoleHospitalAssignment>> rowsByHolder = holderIds.isEmpty() ? Map.of()
            : assignmentRepository.findByUserIdIn(holderIds).stream()
                .filter(row -> row.getUser() != null && row.getUser().getId() != null)
                .collect(java.util.stream.Collectors.groupingBy(row -> row.getUser().getId()));
        Map<UUID, Set<AssignmentAction>> result = new HashMap<>();
        for (UserRoleHospitalAssignment row : rows) {
            if (row == null || row.getId() == null) {
                continue;
            }
            List<UserRoleHospitalAssignment> holderRows = row.getUser() == null || row.getUser().getId() == null
                ? List.of()
                : rowsByHolder.getOrDefault(row.getUser().getId(), List.of());
            result.put(row.getId(), availableActions(row, caller, scope, reach, holderRows));
        }
        return result;
    }

    /**
     * QA D4020: {@link #findChangeable}, for a change that invites the holder
     * again or activates the row (update, regenerate the code, resend, reveal
     * the code, the registrar's confirm). A pending staff row whose holder the
     * caller could not have named ({@link UserAccountAccess.HolderReach#knowsHolderOf})
     * answers exactly as a missing id: nothing more is sent to that account
     * from here. Switching such a row off or deleting it stays open.
     */
    private UserRoleHospitalAssignment findReinvitable(UUID id) {
        UserRoleHospitalAssignment row = findChangeable(id);
        UserAccountAccess.HolderReach reach = accountAccess.holderReach();
        // The same test availableActions makes (QA R107-07).
        if (!reach.knowsHolderOf(row, holderRowsOf(reach, row))) {
            throw assignmentNotFound(id);
        }
        return row;
    }

    /** Every row of this row's holder; none read for a super-admin, whom the answer never depends on. */
    private List<UserRoleHospitalAssignment> holderRowsOf(UserAccountAccess.HolderReach reach,
                                                          UserRoleHospitalAssignment row) {
        User holder = row.getUser();
        if (reach.everywhere() || holder == null || holder.getId() == null) {
            return List.of();
        }
        return assignmentRepository.findByUserId(holder.getId());
    }

    /**
     * QA D4020: no name or e-mail of a holder the caller could not have named
     * is shown before that person accepts the row.
     */
    private static UserRoleHospitalAssignmentResponseDTO showHolderOnlyIfKnown(
            UserRoleHospitalAssignmentResponseDTO dto, UserRoleHospitalAssignment row,
            UserAccountAccess.HolderReach reach, List<UserRoleHospitalAssignment> holderRows) {
        if (dto != null && !reach.knowsHolderOf(row, holderRows)) {
            dto.setUserName(null);
            dto.setUserEmail(null);
        }
        return dto;
    }

    /**
     * {@link #listedRows} with each pending invitation's last activation-message outcome per channel
     * (R112-K3-02). The rows are the caller's scoped page, so the outcomes read are of invitations it already
     * sees; one query for the whole page.
     */
    private Page<UserRoleHospitalAssignmentResponseDTO> toListingPage(Page<UserRoleHospitalAssignment> rows,
                                                                    UserAccountAccess.HolderReach reach) {
        Page<UserRoleHospitalAssignmentResponseDTO> page = listedRows(rows, reach);
        if (activationDeliveryLedger == null || rows.isEmpty()) {
            return page;
        }
        Set<UUID> pending = rows.getContent().stream()
            .filter(row -> !invitationComplete(row))
            .map(UserRoleHospitalAssignment::getId)
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());
        Map<UUID, List<com.example.hms.payload.dto.ActivationDeliveryStateDTO>> deliveries =
            activationDeliveryLedger.latestFor(pending);
        if (!deliveries.isEmpty()) {
            page.getContent().forEach(dto -> {
                if (dto != null && dto.getId() != null) {
                    dto.setLastActivationDelivery(deliveriesShownWith(dto, deliveries.get(dto.getId())));
                }
            });
        }
        return page;
    }

    /**
     * R112-K3-02: a row whose holder the caller may not name ({@link #showHolderOnlyIfKnown} took the name
     * and e-mail away) shows the outcome without even the masked contact.
     */
    private static List<com.example.hms.payload.dto.ActivationDeliveryStateDTO> deliveriesShownWith(
            UserRoleHospitalAssignmentResponseDTO dto, List<com.example.hms.payload.dto.ActivationDeliveryStateDTO> rows) {
        if (rows == null || dto.getUserName() != null || dto.getUserEmail() != null) {
            return rows;
        }
        rows.forEach(row -> row.setTarget(null));
        return rows;
    }

    /** {@link #showHolderOnlyIfKnown} for a page of rows, every holder's rows read at once. */
    private Page<UserRoleHospitalAssignmentResponseDTO> listedRows(Page<UserRoleHospitalAssignment> rows,
                                                                 UserAccountAccess.HolderReach reach) {
        UserAccountAccess.AssignmentScope scope = accountAccess.assignmentScope();
        ActionCaller caller = actionCaller();
        if (reach.everywhere() && scope.everywhere()) {
            return rows.map(row -> withActions(toDtoWithLinks(row),
                availableActions(row, caller, scope, reach, List.of())));
        }
        Set<UUID> holderIds = rows.getContent().stream()
            .map(UserRoleHospitalAssignment::getUser)
            .filter(Objects::nonNull)
            .map(User::getId)
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());
        Map<UUID, List<UserRoleHospitalAssignment>> rowsByHolder = holderIds.isEmpty()
            ? Map.of()
            : assignmentRepository.findByUserIdIn(holderIds).stream()
                .filter(row -> row.getUser() != null && row.getUser().getId() != null)
                .collect(Collectors.groupingBy(row -> row.getUser().getId()));
        return rows.map(row -> {
            List<UserRoleHospitalAssignment> holderRows =
                row.getUser() == null ? List.of() : rowsByHolder.getOrDefault(row.getUser().getId(), List.of());
            return withActions(showHolderOnlyIfKnown(toDtoWithLinks(row), row, reach, holderRows),
                availableActions(row, caller, scope, reach, holderRows));
        });
    }

    private static UserRoleHospitalAssignmentResponseDTO withActions(UserRoleHospitalAssignmentResponseDTO dto,
                                                                     Set<AssignmentAction> actions) {
        if (dto != null) {
            dto.setAvailableActions(actions);
        }
        return dto;
    }

    /**
     * The row, when the caller may change it ({@link UserAccountAccess#assignmentScope}).
     * A row outside the caller's scope answers exactly as a missing id does,
     * so the refusal is not an existence oracle.
     */
    private UserRoleHospitalAssignment findChangeable(UUID id) {
        UserAccountAccess.AssignmentScope scope = accountAccess.assignmentScope();
        return assignmentRepository.findById(id)
            .filter(scope::mayChange)
            .filter(found -> isChangeable(scope, found, scope.everywhere() || found.getUser() == null
                ? List.of() : assignmentRepository.findByUserId(found.getUser().getId())))
            .orElseThrow(() -> assignmentNotFound(id));
    }

    /**
     * May the caller change this row at all? In its scope, and its holder not
     * shielded. {@link #findChangeable} and {@link #availableActions} both ask
     * this (QA R107-07).
     *
     * @param holderRows every row of the holder (unused for a super-admin's scope)
     */
    private static boolean isChangeable(UserAccountAccess.AssignmentScope scope, UserRoleHospitalAssignment row,
                                        List<UserRoleHospitalAssignment> holderRows) {
        return scope.mayChange(row)
            && (scope.everywhere() || row.getUser() == null || !scope.shields(row.getUser(), holderRows));
    }

    /**
     * {@link #findChangeable} for several rows under the given scope, each
     * holder's shield decided once. Every row is checked before the caller
     * changes any: one out of scope (or missing) answers exactly as a missing id.
     */
    private List<UserRoleHospitalAssignment> findAllChangeable(Collection<UUID> ids,
                                                               UserAccountAccess.AssignmentScope scope) {
        Map<UUID, Boolean> shieldedByHolder = new HashMap<>();
        // toList() is terminal: every row is checked (or the first refusal
        // thrown) before the caller changes anything.
        return new LinkedHashSet<>(ids).stream()
            .map(id -> assignmentRepository.findById(id)
                .filter(scope::mayChange)
                .filter(found -> !shieldedByHolder.computeIfAbsent(
                    found.getUser() == null ? null : found.getUser().getId(),
                    holderId -> holderShielded(scope, found)))
                .orElseThrow(() -> assignmentNotFound(id)))
            .toList();
    }

    /**
     * A super-admin's account is out of a hospital admin's reach row by row
     * too, not only through {@code DELETE /user}: any trace of the role,
     * active or not, by assignment or global role ({@link UserAccountAccess.AssignmentScope#shields}).
     */
    private boolean holderShielded(UserAccountAccess.AssignmentScope scope, UserRoleHospitalAssignment row) {
        User holder = row.getUser();
        return !scope.everywhere() && holder != null
            && scope.shields(holder, assignmentRepository.findByUserId(holder.getId()));
    }

    private static ResourceNotFoundException assignmentNotFound(UUID id) {
        return new ResourceNotFoundException(MSG_ASSIGNMENT_NOT_FOUND, id);
    }

    private UserAccountAccess.Grant requireMayGrant(String roleCode) {
        try {
            return accountAccess.requireMayGrant(Set.of(Objects.toString(roleCode, UNKNOWN_ROLE)));
        } catch (AccessDeniedException denied) {
            throw refusedGrant(roleCode, denied);
        }
    }

    /** A {@code null} hospital is a global row: the super-admin's only. */
    private void requireGrantAt(UserAccountAccess.Grant grant, Hospital hospital, String roleCode) {
        try {
            grant.requireAt(hospital == null ? null : hospital.getId());
        } catch (AccessDeniedException denied) {
            throw refusedGrant(roleCode, denied);
        }
    }

    /**
     * A grant the caller may not make, recorded: one FAILURE row with the
     * actor id and the requested role code only. Returned for the caller to
     * throw, a 403: what may be granted is not an existence question.
     */
    private AccessDeniedException refusedGrant(String roleCode, AccessDeniedException denied) {
        auditEventLogService.logEvent(AuditEventRequestDTO.builder()
            .userId(accountAccess.currentUserId().orElse(null))
            // QA D521: anchored at the hospital the caller acts at, so the
            // refusal reaches that hospital admin's audit log.
            .hospitalId(com.example.hms.security.tenant.ActingScopeResolver.pinnedHospitalIdOrNull())
            .eventType(AuditEventType.ROLE_ASSIGNED)
            .eventDescription("Role assignment refused: the caller may not grant this role there")
            .details(Map.of("requestedRole", Objects.toString(roleCode, UNKNOWN_ROLE)))
            .entityType(AUDIT_ENTITY_ASSIGNMENT)
            .status(AuditStatus.FAILURE)
            .build());
        return denied;
    }

    @Override
    @Transactional(readOnly = true)
    public Page<UserRoleHospitalAssignmentResponseDTO> getAllAssignments(Pageable pageable) {
        return getAllAssignments(pageable, null);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<UserRoleHospitalAssignmentResponseDTO> getAllAssignments(Pageable pageable,
                                                                         AssignmentSearchCriteria criteria) {
        // ── Tenant isolation: non-super-admin callers only see their own hospital's
        //    assignments; the caller-supplied hospitalId filter is honoured only for
        //    super-admin (requireActiveHospitalId() == null) ──
        UUID activeHospitalId = roleValidator.requireActiveHospitalId();
        UUID requestedHospitalId = criteria != null ? parseUuid(criteria.getHospitalId()) : null;
        UUID hospitalId = activeHospitalId != null ? activeHospitalId : requestedHospitalId;
        Boolean active = criteria != null ? criteria.getActive() : null;
        String search = criteria != null ? criteria.getSearch() : null;
        String assignmentCode = criteria != null ? criteria.getAssignmentCode() : null;
        // R112-K3-02: only the invitations whose activation message did not reach the person.
        Specification<UserRoleHospitalAssignment> deliveryProblem =
            UserRoleHospitalAssignmentSpecification.hasActivationDeliveryProblem(
                criteria != null ? criteria.getDeliveryProblem() : null);

        Specification<UserRoleHospitalAssignment> specification = combineSpec(buildAssignmentSpec(
            hospitalId, active, search, assignmentCode, null), deliveryProblem);

        // Review of #1246: anyone but a super-admin lists what their assignment
        // scope reaches and nothing else. The acting hospital alone used to
        // decide, so a caller the endpoint admits but who administers nothing
        // there (a hospital admin of A acting at B as a nurse; an ADMIN whose
        // organisation scope is empty) read every row of that hospital, the
        // patients' included.
        UserAccountAccess.AssignmentScope scope = accountAccess.assignmentScope();
        UserAccountAccess.HolderReach reach = accountAccess.holderReach();
        if (!scope.everywhere()) {
            Specification<UserRoleHospitalAssignment> within =
                scopedListing(scope, activeHospitalId, requestedHospitalId);
            if (within == null) {
                return Page.empty(pageable);
            }
            // QA D4020: the typed term matches a holder's identity only where the caller may see it.
            specification = combineSpec(combineSpec(buildAssignmentSpec(null, active, search, assignmentCode, reach),
                deliveryProblem), within);
            // QA D3062 (review of #1264): the platform's own accounts are not a hospital's to list.
            specification = combineSpec(specification, UserRoleHospitalAssignmentSpecification.notAPlatformAccount());
        }

        if (specification == null) {
            log.info("📄 Fetching assignments without filters (page {}, size {})", pageable.getPageNumber(),
                pageable.getPageSize());
            return toListingPage(assignmentRepository.findAll(pageable), reach);
        }

        // The typed term and the code are not logged: the term often names a person.
        log.info("📄 Fetching assignments with filters hospitalId={}, active={}, term={}, assignmentCode={} (page {}, size {})",
            hospitalId, active, StringUtils.hasText(search) ? "given" : "none",
            StringUtils.hasText(assignmentCode) ? "given" : "none", pageable.getPageNumber(), pageable.getPageSize());
        return toListingPage(assignmentRepository.findAll(specification, pageable), reach);
    }

    /**
     * The rows a scoped caller's listing may hold, or {@code null} when it
     * reaches nothing (an empty page, never an unfiltered one).
     *
     * <p>The hospitals reached are those the caller administers
     * ({@code hospitalIds}) and those it reaches through its organisation
     * alone ({@code staffOnlyHospitalIds}; rules 1a and 1b); at each, staff
     * rows only. A hospital the request names
     * narrows the listing to it when it is in reach; otherwise a hospital
     * administrator lists the hospital it is acting at, and an organisation
     * admin its whole organisation.
     *
     * <p>QA r112 R112-05: never a PATIENT row, whatever the reach. A hospital
     * administrator's Assignments page listed every patient of the hospital,
     * as its Users page did; patients are found on the patient pages. Only the
     * platform's unscoped listing still holds them.
     */
    public static Specification<UserRoleHospitalAssignment> scopedListing(
            UserAccountAccess.AssignmentScope scope, UUID activeHospitalId, UUID requestedHospitalId) {
        Specification<UserRoleHospitalAssignment> reached = reachedRows(scope, activeHospitalId, requestedHospitalId);
        return reached == null ? null : reached.and(UserRoleHospitalAssignmentSpecification.staffRowsOnly());
    }

    private static Specification<UserRoleHospitalAssignment> reachedRows(
            UserAccountAccess.AssignmentScope scope, UUID activeHospitalId, UUID requestedHospitalId) {
        Set<UUID> full = scope.hospitalIds();
        Set<UUID> staffOnly = new java.util.HashSet<>(scope.staffOnlyHospitalIds());
        staffOnly.removeAll(full);
        if (full.isEmpty() && staffOnly.isEmpty()) {
            return null;
        }
        boolean requestedInReach = requestedHospitalId != null
            && (full.contains(requestedHospitalId) || staffOnly.contains(requestedHospitalId));
        if (requestedInReach) {
            return listingOfOne(requestedHospitalId, full, staffOnly);
        }
        if (staffOnly.isEmpty() && activeHospitalId != null) {
            // A hospital administrator's default is the hospital it is acting at.
            return listingOfOne(activeHospitalId, full, staffOnly);
        }
        Set<UUID> reached = new java.util.HashSet<>(full);
        reached.addAll(staffOnly);
        return UserRoleHospitalAssignmentSpecification.belongsToAnyHospital(reached);
    }

    /** One hospital's rows, where the caller administers or reaches it; the staff-only filter is added by the caller. */
    private static Specification<UserRoleHospitalAssignment> listingOfOne(UUID hospitalId, Set<UUID> full,
                                                                          Set<UUID> staffOnly) {
        return full.contains(hospitalId) || staffOnly.contains(hospitalId)
            ? UserRoleHospitalAssignmentSpecification.belongsToAnyHospital(Set.of(hospitalId))
            : null;
    }

    /** @param reach whose holders the search may match by identity; {@code null} for every holder */
    private Specification<UserRoleHospitalAssignment> buildAssignmentSpec(
            UUID hospitalId, Boolean active, String search, String assignmentCode,
            UserAccountAccess.HolderReach reach) {
        Specification<UserRoleHospitalAssignment> spec = null;
        spec = combineSpec(spec, UserRoleHospitalAssignmentSpecification.belongsToHospital(hospitalId));
        spec = combineSpec(spec, UserRoleHospitalAssignmentSpecification.hasActive(active));

        String trimmedSearch = search == null ? null : search.trim();
        if (StringUtils.hasText(trimmedSearch)) {
            spec = combineSpec(spec, reach == null || reach.everywhere()
                ? UserRoleHospitalAssignmentSpecification.matchesSearch(trimmedSearch)
                : UserRoleHospitalAssignmentSpecification.matchesSearch(trimmedSearch,
                    reach.hospitals(), reach.patientHospitals()));
        }

        String trimmedCode = assignmentCode == null ? null : assignmentCode.trim();
        if (StringUtils.hasText(trimmedCode)) {
            spec = combineSpec(spec, UserRoleHospitalAssignmentSpecification.hasAssignmentCode(trimmedCode));
        }
        return spec;
    }

    private Specification<UserRoleHospitalAssignment> combineSpec(
            Specification<UserRoleHospitalAssignment> existing,
            Specification<UserRoleHospitalAssignment> addition) {
        if (addition == null) {
            return existing;
        }
        return existing == null ? addition : existing.and(addition);
    }

    @Override
    public UserRoleAssignmentBatchResponseDTO assignRoleToMultipleScopes(UserRoleAssignmentMultiRequestDTO requestDTO) {
        Objects.requireNonNull(requestDTO, "Request must not be null");

        Locale locale = LocaleContextHolder.getLocale();
        Set<UUID> hospitalIds = collectTargetHospitalIds(requestDTO);
        List<UserRoleHospitalAssignmentResponseDTO> successes = new ArrayList<>();
        List<UserRoleAssignmentFailureDTO> failures = new ArrayList<>();

        if (hospitalIds.isEmpty()) {
            UserRoleHospitalAssignment assignment = createAssignment(
                buildSingleAssignmentRequest(requestDTO, null),
                locale,
                requestDTO.isSendNotifications(),
                true);
            successes.add(toDtoWithLinks(assignment));
            return UserRoleAssignmentBatchResponseDTO.builder()
                .requestedAssignments(1)
                .createdAssignments(1)
                .assignments(successes)
                .failures(failures)
                .build();
        }

        requireMayGrantAtEveryScope(requestDTO, hospitalIds, locale);

        for (UUID hospitalId : hospitalIds) {
            UserRoleHospitalAssignmentRequestDTO singleRequest = buildSingleAssignmentRequest(requestDTO, hospitalId);
            try {
                UserRoleHospitalAssignment assignment = createAssignment(singleRequest, locale, requestDTO.isSendNotifications(), true);
                successes.add(toDtoWithLinks(assignment));
            } catch (ConflictException conflict) {
                if (!requestDTO.isSkipConflicts()) {
                    throw conflict;
                }
                failures.add(UserRoleAssignmentFailureDTO.builder()
                    .hospitalId(hospitalId)
                    .scopeLabel("hospital:" + hospitalId)
                    .message(conflict.getMessage())
                    .build());
            } catch (BusinessException | ResourceNotFoundException | AccessDeniedException ex) {
                // A scope the caller may not grant at is reported like any
                // other refused scope: nothing was saved for it (the grant is
                // checked before the save), and the scopes the caller does
                // administer still go through.
                failures.add(UserRoleAssignmentFailureDTO.builder()
                    .hospitalId(hospitalId)
                    .scopeLabel("hospital:" + hospitalId)
                    .message(ex.getMessage())
                    .build());
            }
        }

        return UserRoleAssignmentBatchResponseDTO.builder()
            .requestedAssignments(hospitalIds.size())
            .createdAssignments(successes.size())
            .skippedAssignments(failures.size())
            .assignments(successes)
            .failures(failures)
            .build();
    }

    /**
     * QA D541 — a scope the caller may not grant at is refused like the single
     * POST /assignments refuses it: a 403 for the whole request, audited, before
     * anything is saved. It used to come back 200 with hospital B quietly moved
     * to {@code failures} while hospital A's row was created. Scopes that fail
     * for any other reason (unknown hospital, conflict) are still reported per
     * scope by the loop.
     */
    private void requireMayGrantAtEveryScope(UserRoleAssignmentMultiRequestDTO requestDTO,
                                             Set<UUID> hospitalIds, Locale locale) {
        UserRoleHospitalAssignmentRequestDTO first =
            buildSingleAssignmentRequest(requestDTO, hospitalIds.iterator().next());
        Role role = resolveRole(first, locale);
        String roleCode = getRoleCode(role);
        UserAccountAccess.Grant grant = requireMayGrant(roleCode);
        for (UUID hospitalId : hospitalIds) {
            Hospital hospital;
            try {
                hospital = resolveHospitalHumanAware(buildSingleAssignmentRequest(requestDTO, hospitalId), role);
            } catch (BusinessException | ResourceNotFoundException unresolved) {
                continue;
            }
            requireGrantAt(grant, hospital, roleCode);
        }
    }

    @Override
    public UserRoleHospitalAssignmentResponseDTO regenerateAssignmentCode(UUID assignmentId, boolean resendNotifications) {
        UserRoleHospitalAssignment target = findReinvitable(assignmentId);
        // Rule 1c: a fresh code is how a switched-off row comes back on, so
        // nobody sends one to their own account.
        requireNotSelfGrant(target.getUser());
        // As for a re-invite (restartInvitation): whoever issues the code is the one who may read it and hand it over.
        target.setRegisteredBy(requireCallerAccount());
        return toCallerView(reissueCode(target, resendNotifications));
    }

    @Override
    public void regenerateProviderStaffAssignmentCodes(Collection<UUID> ids, boolean resendNotifications) {
        for (UserRoleHospitalAssignment assignment : findAllChangeable(ids, accountAccess.providerStaffScope())) {
            reissueCode(assignment, resendNotifications);
        }
    }

    /** A new assignment code and confirmation code for a row already found changeable. */
    private UserRoleHospitalAssignment reissueCode(UserRoleHospitalAssignment assignment, boolean resendNotifications) {
        // QA D789: no fresh invitation into an archived hospital.
        FacilityAssignmentGuard.requireOpenForAssignment(assignment.getHospital());
        // QA D4804: no fresh code, sent or not, for a child under 13.
        requireOwnAccountAge(assignment);
        assignment.setAssignmentCode(generateAssignCode(assignment.getUser(), assignment.getHospital()));
        assignment.setConfirmationCode(generateConfirmationCode());
        assignment.setConfirmationSentAt(LocalDateTime.now());
        assignment.setConfirmationVerifiedAt(null);

        UserRoleHospitalAssignment saved = assignmentRepository.save(assignment);
        if (resendNotifications) {
            eventPublisher.publishEvent(new AssignmentCreatedEvent(saved.getId()));
        }
        recordAssignmentAudit(saved);
        log.info("🔁 Regenerated assignment code for assignment '{}'", saved.getId());
        return saved;
    }

    @Override
    public UserRoleHospitalAssignmentResponseDTO confirmAssignment(UUID assignmentId, String confirmationCode) {
        String sanitizedCode = confirmationCode != null ? confirmationCode.trim() : null;
        if (sanitizedCode == null || sanitizedCode.isBlank()) {
            throw new BusinessException(MSG_ASSIGNMENT_INVALID_CODE);
        }

        // Confirming activates the row, so it takes the scope every other
        // change by id takes: a row the caller may not change answers exactly
        // as a missing id, before anything else about the row is checked.
        UserRoleHospitalAssignment assignment = findReinvitable(assignmentId);

        if (assignment.getConfirmationVerifiedAt() != null) {
            throw new BusinessException(MSG_ASSIGNMENT_ALREADY_CONFIRMED);
        }

        // Only the registrar confirms, and that is decided BEFORE the code is
        // compared: anyone else gets the same refusal whatever code they send,
        // so the endpoint is no oracle for guessing the holder's code.
        // By id, as a re-invite records the registrar (requireCallerAccount):
        // a phone-login registrar's principal name resolves no account.
        User actor = requireCallerAccount();

        if (!isRegistrar(assignment, actor.getId())) {
            throw new BusinessException(MSG_ASSIGNMENT_ACTOR_MISMATCH);
        }

        String expectedCode = assignment.getConfirmationCode();
        if (expectedCode == null || !expectedCode.equalsIgnoreCase(sanitizedCode)) {
            throw new BusinessException(MSG_ASSIGNMENT_INVALID_CODE);
        }

        // The holder of a never-used account sees no activation page here, so
        // no first password: read before the activation switches it on.
        User holder = assignment.getUser();
        boolean firstPasswordOwed = com.example.hms.utility.TemporaryPasswords.owedAtActivation(holder);
        boolean holderReachable = firstPasswordOwed && reachableForSetPasswordLink(holder);
        if (firstPasswordOwed && !holderReachable && !claimFirstPassword(holder)) {
            // A second confirm of the same account at the same time: the first one issues the password.
            throw new BusinessException(MSG_ASSIGNMENT_ALREADY_CONFIRMED);
        }

        // Registrar confirmation presents the SAME confirmation code the
        // assignee received, so it completes verification outright. Since
        // option A every account starts inactive; a confirm that only stamped
        // confirmationVerifiedAt would trip verifyAssignmentByCode's
        // already-verified branch and the assignee could never activate
        // through the advertised path.
        activateVerifiedAssignment(assignment, "registrar confirmation");

        // The holder gets their way to a password of their own: a set-password
        // link by e-mail or SMS (after commit, so a rollback sends nothing), or,
        // when nothing reaches them, a first password in this response only, for
        // the registrar to hand over (as a registration with no channel does).
        String handedOver = null;
        if (holderReachable) {
            final UUID holderId = holder.getId();
            TransactionCallbacks.afterCommit(() -> sendSetPasswordLink(holderId));
        } else if (firstPasswordOwed) {
            handedOver = issueFirstPasswordAtActivation(holder);
        }

        recordAssignmentConfirmationAudit(assignment, actor);
        log.info("✅ Assignment '{}' confirmed by actor '{}'", assignment.getId(), actor.getId());
        UserRoleHospitalAssignmentResponseDTO dto = toDtoWithLinks(assignment);
        if (handedOver != null) {
            dto.setTemporaryUsername(holder.getUsername());
            dto.setTemporaryPassword(handedOver);
        }
        return dto;
    }

    /** Whether a set-password link can reach the holder: an address, or a phone and a real SMS transport. */
    private boolean reachableForSetPasswordLink(User holder) {
        boolean hasEmail = holder.getEmail() != null && !holder.getEmail().isBlank();
        boolean hasPhone = holder.getPhoneNumber() != null && !holder.getPhoneNumber().isBlank();
        return hasEmail || (hasPhone && smsService != null && smsService.deliversRealSms());
    }

    /**
     * Claims the issuing of the holder's first password: of two activations of
     * the same account at once, only one gets true (a conditional update keyed
     * on the password-change time read), so no page shows a password that the
     * other one replaced.
     */
    private boolean claimFirstPassword(User holder) {
        LocalDateTime readAt = holder.getPasswordChangedAt();
        LocalDateTime claimedAt = LocalDateTime.now(ZoneId.systemDefault());
        int claimed = readAt == null
            ? userRepository.claimFirstPasswordNeverChanged(holder.getId(), claimedAt)
            : userRepository.claimFirstPassword(holder.getId(), readAt, claimedAt);
        return claimed == 1;
    }

    /**
     * QA r65 D2764: "Remettez le code en main propre" was a dead end, since
     * the code was shown nowhere. The registrar already receives this code (it
     * is the one {@link #confirmAssignment} asks them for), so showing it to
     * that same person widens nothing: the checks are the ones the confirm
     * makes, in the same order, before the code is read.
     */
    @Override
    public com.example.hms.payload.dto.AssignmentActivationCodeDTO revealActivationCode(UUID assignmentId) {
        // A row the caller may not change answers exactly as a missing id.
        UserRoleHospitalAssignment assignment = findReinvitable(assignmentId);

        if (invitationComplete(assignment)) {
            throw new BusinessException(MSG_ASSIGNMENT_ALREADY_CONFIRMED);
        }
        // QA D4804: the generic path shows no code for a child under 13 either.
        requireOwnAccountAge(assignment);
        // Review of #1711: activateVerifiedAssignment refuses a row at a closed hospital (QA D789), so its code is
        // a dead one: not handed over, the same refusal as the re-send.
        FacilityAssignmentGuard.requireOpenForAssignment(assignment.getHospital());
        User actor = requireCallerAccount();
        if (!isRegistrar(assignment, actor.getId())) {
            throw new BusinessException(MSG_ASSIGNMENT_CODE_REGISTRAR_ONLY);
        }
        String code = assignment.getConfirmationCode();
        LocalDateTime expiresAt = confirmationExpiry(assignment);
        if (!codeShowable(assignment)) {
            // A dead code handed over in person fails at the holder's first try: say so here.
            throw new BusinessException(MSG_ASSIGNMENT_CODE_EXPIRED);
        }
        recordActivationCodeShownAudit(assignment, actor);
        resolveActivationDeliveries(assignment.getId(), ActivationDeliveryState.RESOLUTION_CODE_SHOWN);
        return new com.example.hms.payload.dto.AssignmentActivationCodeDTO(assignment.getId(), code, expiresAt);
    }

    /** QA r70 D3206: the desk of the patient's hospital, not only the registrar (see the interface). */
    @Override
    @Transactional
    public com.example.hms.payload.dto.AssignmentActivationCodeDTO revealPatientActivationCode(UUID patientId,
                                                                                            UUID hospitalId) {
        UserRoleHospitalAssignment assignment = pendingPatientInvitation(patientId, hospitalId);
        // Review of #1711: a closed hospital takes no activation (activateVerifiedAssignment, QA D789), so the code
        // is not handed over there: the same refusal as the re-send, and patientActivationState lists neither.
        FacilityAssignmentGuard.requireOpenForAssignment(assignment.getHospital());
        String code = assignment.getConfirmationCode();
        LocalDateTime expiresAt = confirmationExpiry(assignment);
        // QA R108-01: the same test patientActivationState lists REVEAL_CODE by.
        if (!codeShowable(assignment)) {
            // A dead code handed over fails at the patient's first try; « Renvoyer » issues a new one.
            throw new BusinessException(MSG_ASSIGNMENT_CODE_EXPIRED);
        }
        User actor = requireCallerAccount();
        recordPatientActivationAudit(assignment, actor, "Patient portal activation code shown to the desk");
        resolveActivationDeliveries(assignment.getId(), ActivationDeliveryState.RESOLUTION_CODE_SHOWN);
        return new com.example.hms.payload.dto.AssignmentActivationCodeDTO(assignment.getId(), code, expiresAt);
    }

    @Override
    @Transactional(noRollbackFor = UnconfirmedSmsDelivery.class)
    public void resendPatientActivation(UUID patientId, UUID hospitalId) {
        UserRoleHospitalAssignment assignment = pendingPatientInvitation(patientId, hospitalId);
        // QA R108-01: patientActivationState lists RESEND_ACTIVATION only at an open hospital (atClosedHospital).
        FacilityAssignmentGuard.requireOpenForAssignment(assignment.getHospital());
        // QA r22 class: never re-send an activation that is already done (checked here, at the send).
        if (assignment.getConfirmationVerifiedAt() != null) {
            throw new com.example.hms.exception.ConflictException("assignment.resend.alreadyVerified");
        }
        // QA r70 review: a code burned by wrong tries has none to rotate; it is issued afresh first.
        if (assignment.getConfirmationCode() == null || assignment.getConfirmationCode().isBlank()) {
            assignment.setConfirmationCode(generateConfirmationCode());
            assignment.setConfirmationSentAt(null);
            assignment = assignmentRepository.saveAndFlush(assignment);
        }
        // QA r70 review: the public re-send's claim (QA D418): a fresh code, at most once per
        // DESK_RESEND_COOLDOWN per invitation, in the database so it holds across instances and clicks.
        LocalDateTime now = LocalDateTime.now(ZoneId.systemDefault());
        int claimed = assignmentRepository.claimDeskActivationResend(assignment.getId(), generateConfirmationCode(), now,
            now.minus(DESK_RESEND_COOLDOWN), FacilityAssignmentGuard.CLOSED_STATES);
        if (claimed == 0) {
            throw new BusinessException("assignment.patientInvitation.resendTooSoon", DESK_RESEND_COOLDOWN.toMinutes());
        }
        // The claim cleared the persistence context: the row (and its new code) is read again, by the same
        // hospital-scoped lookup that found it.
        UserRoleHospitalAssignment fresh = pendingPatientInvitation(patientId, hospitalId);
        User actor = requireCallerAccount();
        recordPatientActivationAudit(fresh, actor, "Patient portal activation re-sent by the desk");
        // The patient only: no registrar or hospital FYI on a re-send (they were told at registration).
        deliverActivationResend(fresh, false);
    }

    /**
     * QA D4712: what became of the latest activation SMS of the patient's invitation at the acting
     * hospital. The status remains readable after confirmation; empty when none was tracked.
     */
    @Override
    @Transactional(readOnly = true)
    public java.util.Optional<com.example.hms.payload.dto.PortalActivationSmsStatusDTO> patientActivationSmsStatus(
            UUID patientId, UUID hospitalId) {
        UserRoleHospitalAssignment assignment = pendingPatientInvitation(patientId, hospitalId, false);
        var receipt = smsDeliveryReceipts == null
            ? java.util.Optional.<PortalActivationSmsStatusDTO>empty()
            : smsDeliveryReceipts.latestActivationSms(assignment.getId(), hospitalId);
        if (!invitationComplete(assignment)) {
            return receipt;
        }
        return java.util.Optional.of(receipt.map(PortalActivationSmsStatusDTO::confirmed)
            .orElseGet(() -> new PortalActivationSmsStatusDTO(null, null, null, false, false, false, true)));
    }

    /** Did this account register the row? Only the registrar confirms it or is shown its code. */
    private static boolean isRegistrar(UserRoleHospitalAssignment assignment, UUID callerId) {
        User registrar = assignment.getRegisteredBy();
        return callerId != null && registrar != null && callerId.equals(registrar.getId());
    }

    private static boolean invitationComplete(UserRoleHospitalAssignment assignment) {
        return assignment.getConfirmationVerifiedAt() != null || Boolean.TRUE.equals(assignment.getActive());
    }

    /** QA r70 review: the desk's re-send waits as long as the public one (AuthController.RESEND_COOLDOWN). */
    static final java.time.Duration DESK_RESEND_COOLDOWN = java.time.Duration.ofMinutes(5);

    /**
     * The patient's PATIENT assignment at the acting hospital, still waiting for its code. The caller holds the
     * receptionist or hospital-administrator role AT that hospital (the request's own roles, not one held
     * elsewhere). A patient of another hospital, one with no portal invitation here, and a caller without the
     * role here all answer as a missing invitation, so the endpoint names no patient it does not serve.
     */
    private UserRoleHospitalAssignment pendingPatientInvitation(UUID patientId, UUID hospitalId) {
        return pendingPatientInvitation(patientId, hospitalId, true);
    }

    private UserRoleHospitalAssignment pendingPatientInvitation(UUID patientId, UUID hospitalId, boolean requirePending) {
        DeskPatientInvitation found = deskPatientInvitation(patientId, hospitalId)
            .orElseThrow(() -> new ResourceNotFoundException(MSG_PATIENT_INVITATION_NOT_FOUND));
        com.example.hms.model.Patient patient = found.patient();
        // QA r70 review: no portal account is opened, and no code sent, for a patient recorded as deceased.
        // QA R108-01: asked after the invitation was found here, so a patient the desk does not serve answers
        // as missing whatever their record says (DeceasedPatientGuard: after the caller's own scope check).
        com.example.hms.service.support.DeceasedPatientGuard.refuseNewCare(patient);
        // QA D4269: the desk hands over or re-sends no code for a child under 13 (a parent or the guardian acts).
        if (minorPortalRights != null) {
            minorPortalRights.requireActivatable(patient);
        }
        UserRoleHospitalAssignment assignment = found.assignment();
        if (requirePending && invitationComplete(assignment)) {
            throw new BusinessException(MSG_ASSIGNMENT_ALREADY_CONFIRMED);
        }
        return assignment;
    }

    /** The patient record and its PATIENT invitation at the acting hospital, as the desk finds them. */
    private record DeskPatientInvitation(com.example.hms.model.Patient patient, UserRoleHospitalAssignment assignment) {
    }

    /**
     * The desk's lookup, shared by the reveal, the re-send, the SMS status and {@link #patientActivationState}:
     * the caller holds the receptionist or hospital-administrator role AT that hospital (the request's own roles),
     * the patient is registered there (review of #1711: the multi-tenancy skill's patient ownership, the same test
     * {@link #patientActivationState} answers 404 by; a PATIENT assignment left behind is not enough), the patient
     * has an account, and that account has a PATIENT assignment at the hospital. Empty otherwise, with nothing read
     * about the patient past the role and registration checks.
     */
    private Optional<DeskPatientInvitation> deskPatientInvitation(UUID patientId, UUID hospitalId) {
        if (patientId == null || hospitalId == null) {
            return Optional.empty();
        }
        if (!com.example.hms.security.ClinicalActor.holdsOwnRoleQuietly(
                org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication(),
                "RECEPTIONIST", "HOSPITAL_ADMIN")) {
            return Optional.empty();
        }
        if (!registeredHere(patientId, hospitalId)) {
            return Optional.empty();
        }
        Optional<com.example.hms.model.Patient> patient = patientRepository.findByIdUnscoped(patientId)
            .filter(p -> p.getUser() != null && p.getUser().getId() != null);
        if (patient.isEmpty()) {
            return Optional.empty();
        }
        UUID userId = patient.get().getUser().getId();
        return assignmentRepository.findByUserId(userId).stream()
            .filter(this::isPatientRole)
            .filter(a -> a.getHospital() != null && hospitalId.equals(a.getHospital().getId()))
            .findFirst()
            .map(a -> new DeskPatientInvitation(patient.get(), a));
    }

    /**
     * Whether the patient holds an ACTIVE registration at the hospital: a deactivated registration keeps its row, and a
     * desk the patient has left must not reveal or re-send their code (review of #1729). Without the repository (a unit test that builds this service
     * with mocks and never sets it) every patient counts as registered, as before review of #1711; the application
     * context always injects it ({@link #setRegistrations} is required).
     */
    private boolean registeredHere(UUID patientId, UUID hospitalId) {
        return registrations == null
            || registrations.findByPatientIdAndHospitalIdAndActiveTrue(patientId, hospitalId).isPresent();
    }

    /**
     * QA R108-01: the « Compte portail » card offered « Afficher le code d'activation » and « Renvoyer
     * l'activation » whatever the endpoints would answer, and read the SMS status on load, which answered 404
     * for every patient without an invitation here. This is the one answer to "what may the desk do with this
     * patient's activation now?", built from the predicates {@link #revealPatientActivationCode} and
     * {@link #resendPatientActivation} refuse with ({@link #pendingPatientInvitation}: the lookup, the death and
     * the age rule, the completed invitation; {@link #codeShowable}; {@link #atClosedHospital}). The re-send
     * cooldown is still answered on submit, in words (the card counts it down). Refuses nothing and audits
     * nothing: the minors' rule is asked without its refusal ({@code MinorPortalRightsGuard#mayHaveOwnAccount}).
     */
    @Override
    @Transactional(readOnly = true)
    public com.example.hms.payload.dto.PatientPortalActivationStateDTO patientActivationState(UUID patientId,
                                                                                            UUID hospitalId) {
        // A patient not registered here (another hospital's, or none) answers the unknown patient's 404, the
        // same status and text: never a "no invitation" that tells the caller the id exists (multi-tenancy skill).
        if (patientId == null || hospitalId == null || !registeredHere(patientId, hospitalId)) {
            throw new ResourceNotFoundException("patient.notFound", patientId);
        }
        Optional<DeskPatientInvitation> found = deskPatientInvitation(patientId, hospitalId);
        if (found.isEmpty()) {
            return com.example.hms.payload.dto.PatientPortalActivationStateDTO.none();
        }
        UserRoleHospitalAssignment assignment = found.get().assignment();
        com.example.hms.model.Patient patient = found.get().patient();
        Optional<PortalActivationSmsStatusDTO> sms = smsDeliveryReceipts == null
            ? Optional.empty()
            : smsDeliveryReceipts.latestActivationSms(assignment.getId(), hospitalId);
        if (invitationComplete(assignment)) {
            return new com.example.hms.payload.dto.PatientPortalActivationStateDTO(
                com.example.hms.payload.dto.PatientPortalActivationStateDTO.Invitation.CONFIRMED, Set.of(),
                sms.map(PortalActivationSmsStatusDTO::confirmed).orElse(null));
        }
        Set<AssignmentAction> actions = java.util.EnumSet.noneOf(AssignmentAction.class);
        // Review of #1711: a closed hospital takes no activation, so it offers neither the code nor a re-send.
        boolean actionable = !com.example.hms.service.support.DeceasedPatientGuard.careBlocked(patient)
            && (minorPortalRights == null || minorPortalRights.mayHaveOwnAccount(patient))
            && !atClosedHospital(assignment);
        if (actionable && codeShowable(assignment)) {
            actions.add(AssignmentAction.REVEAL_CODE);
        }
        if (actionable) {
            actions.add(AssignmentAction.RESEND_ACTIVATION);
        }
        return new com.example.hms.payload.dto.PatientPortalActivationStateDTO(
            com.example.hms.payload.dto.PatientPortalActivationStateDTO.Invitation.PENDING, actions, sms.orElse(null));
    }

    /** When the row's code stops working, on the clock it was stamped on (restartInvitation: the server's zone). */
    /**
     * A code that can still be handed over: present and not expired, on the clock it was stamped on
     * (restartInvitation: the server's zone). Shared by revealActivationCode and availableActions (QA R107-07).
     */
    private static boolean codeShowable(UserRoleHospitalAssignment assignment) {
        String code = assignment.getConfirmationCode();
        return code != null && !code.isBlank() && !codeExpired(confirmationExpiry(assignment));
    }

    private static LocalDateTime confirmationExpiry(UserRoleHospitalAssignment assignment) {
        LocalDateTime sentAt = assignment.getConfirmationSentAt();
        return sentAt != null ? sentAt.plusHours(CONFIRMATION_CODE_EXPIRY_HOURS) : null;
    }

    private static boolean codeExpired(LocalDateTime expiresAt) {
        return expiresAt != null && expiresAt.isBefore(LocalDateTime.now(ZoneId.systemDefault()));
    }

    /** QA r70 D3206: who showed or re-sent a patient's code is on the trail; the code never is. */
    private void recordPatientActivationAudit(UserRoleHospitalAssignment assignment, User actor, String what) {
        try {
            Map<String, Object> details = new HashMap<>();
            details.put(DETAIL_ASSIGNMENT_CODE, assignment.getAssignmentCode());
            auditEventLogService.logEvent(AuditEventRequestDTO.builder()
                .userId(actor.getId())
                .assignmentId(assignment.getId())
                .userName(resolveDisplayName(actor, null))
                .hospitalName(resolveHospitalName(assignment.getHospital()))
                .hospitalId(assignment.getHospital() != null ? assignment.getHospital().getId() : null)
                .subjectUserId(assignment.getUser() != null ? assignment.getUser().getId() : null)
                .resourceName(assignment.getUser() != null ? AuditSubjectRef.USER : UNKNOWN_USER)
                .resourceId(assignment.getId() != null ? assignment.getId().toString() : null)
                .entityType(AUDIT_ENTITY_ASSIGNMENT)
                .eventType(AuditEventType.DATA_ACCESS)
                .eventDescription(what)
                .status(AuditStatus.SUCCESS)
                .details(details)
                .build());
        } catch (RuntimeException ex) {
            log.warn("⚠️ Failed to record the patient activation audit for assignment '{}': {}",
                assignment.getId(), ex.getMessage());
        }
    }

    /** The reveal is on the trail; the code is not (QA r65 D2772: a credential value has no place there). */
    private void recordActivationCodeShownAudit(UserRoleHospitalAssignment assignment, User actor) {
        try {
            Map<String, Object> details = new HashMap<>();
            details.put(DETAIL_ASSIGNMENT_CODE, assignment.getAssignmentCode());
            auditEventLogService.logEvent(AuditEventRequestDTO.builder()
                .userId(actor.getId())
                .assignmentId(assignment.getId())
                .userName(resolveDisplayName(actor, null))
                .hospitalName(resolveHospitalName(assignment.getHospital()))
                .hospitalId(assignment.getHospital() != null ? assignment.getHospital().getId() : null)
                .subjectUserId(assignment.getUser() != null ? assignment.getUser().getId() : null)
                .resourceName(assignment.getUser() != null ? AuditSubjectRef.USER : UNKNOWN_USER)
                .resourceId(assignment.getId() != null ? assignment.getId().toString() : null)
                .entityType(AUDIT_ENTITY_ASSIGNMENT)
                .eventType(AuditEventType.DATA_ACCESS)
                .eventDescription("Activation code shown to the registrar")
                .status(AuditStatus.SUCCESS)
                .details(details)
                .build());
        } catch (RuntimeException ex) {
            log.warn("⚠️ Failed to record the activation-code audit for assignment '{}': {}",
                assignment.getId(), ex.getMessage());
        }
    }

    @Override
    public UserRoleAssignmentPublicViewDTO getAssignmentPublicView(String assignmentCode) {
        String sanitized = assignmentCode != null ? assignmentCode.trim() : null;
        if (sanitized == null || sanitized.isBlank()) {
            throw new ResourceNotFoundException(MSG_ASSIGNMENT_NOT_FOUND_BY_CODE, assignmentCode);
        }
        // QA r70 review: this read is public, and it answered 404 for an unknown code and the assignee's name,
        // role and hospital for a real one, so invitation codes could be enumerated and a person named. It now
        // answers the same neutral page for every code, and nothing is read: who, what and where come back
        // from the code check (verifyAssignmentByCode), once the 6-digit code is proven.
        return UserRoleAssignmentPublicViewDTO.builder()
            .assignmentCode(sanitized)
            .confirmationVerified(false)
            .build();
    }

    @Override
    public UserRoleAssignmentPublicViewDTO verifyAssignmentByCode(String assignmentCode, String confirmationCode) {
        String sanitizedCode = sanitizeRequiredInput(assignmentCode, MSG_ASSIGNMENT_NOT_FOUND_BY_CODE);
        String sanitizedConfirmation = sanitizeConfirmationInput(confirmationCode);
        // QA r70 review: a 6-digit code now also hands out a first password (D3201), so each invitation takes
        // CODE_ACTIVATION_MAX_FAILURES wrong codes per window, as each number does on the phone path. Keyed by the
        // code typed, so an unknown code is limited exactly like a real one.
        requireUnderCodeActivationLimit(sanitizedCode);

        // An unknown invitation answers exactly as a wrong code (it used to answer 404: an existence oracle).
        java.util.Optional<UserRoleHospitalAssignment> found = assignmentRepository.findByAssignmentCode(sanitizedCode);
        if (found.isEmpty()) {
            if (recordCodeActivationFailure(sanitizedCode) >= CODE_ACTIVATION_MAX_FAILURES) {
                throw new BusinessException(MSG_CODE_ACTIVATION_TOO_MANY, CODE_ACTIVATION_WINDOW_MS / 60_000);
            }
            throw invalidConfirmationCode();
        }
        UserRoleHospitalAssignment assignment = found.get();

        // Idempotent: already verified AND active → existing state (no save).
        // A verified-but-INACTIVE row is the wedged state a pre-fix registrar
        // confirm left behind (timestamp stamped, nothing activated); it falls
        // through so the code check below still gates and the activation
        // finishes what that confirm intended.
        if (assignment.getConfirmationVerifiedAt() != null
                && Boolean.TRUE.equals(assignment.getActive())) {
            log.info("⏭️ Assignment '{}' is already verified — returning current public view.", sanitizedCode);
            return buildPublicViewDTO(assignment, null, null);
        }

        String expected = assignment.getConfirmationCode();
        if (expected == null || !expected.equalsIgnoreCase(sanitizedConfirmation)) {
            if (recordCodeActivationFailure(sanitizedCode) >= CODE_ACTIVATION_MAX_FAILURES) {
                // Burned: this invitation's code works no more; the registrar or the desk issues a new one.
                // In a transaction of its own (ActivationCodeBurner), so the refusal below cannot roll it back.
                activationCodeBurner.burn(assignment.getId());
                log.warn("🔒 Activation code of assignment '{}' burned after {} wrong codes",
                    assignment.getId(), CODE_ACTIVATION_MAX_FAILURES);
                throw new BusinessException(MSG_CODE_ACTIVATION_TOO_MANY, CODE_ACTIVATION_WINDOW_MS / 60_000);
            }
            throw invalidConfirmationCode();
        }
        verifyCodeNotExpiredAndMatches(assignment, sanitizedConfirmation);
        codeActivationFailures.remove(sanitizedCode);

        String tempUsername = assignment.getUser() != null ? assignment.getUser().getUsername() : null;
        // QA r70 D3201: read before the activation switches the account on.
        boolean firstPasswordOwed = owesFirstPassword(assignment.getUser());
        if (firstPasswordOwed && !claimFirstPassword(assignment.getUser())) {
            // The same code sent twice at once: the other request activates the
            // account and shows its first password; this one shows none.
            log.info("⏭️ Assignment '{}' is being activated by a simultaneous request.", sanitizedCode);
            return buildPublicViewDTO(assignment, null, null);
        }

        activateVerifiedAssignment(assignment, "assignee code entry");

        // A never-used account gets its first password here, from the holder
        // who just proved the code: no password is e-mailed or kept in clear,
        // so this page is where it is shown, once. It replaces any password
        // the account was created with.
        String tempPassword = null;
        boolean reissued = false;
        if (firstPasswordOwed) {
            tempPassword = issueFirstPasswordAtActivation(assignment.getUser());
            reissued = true;
        }

        // Include credentials only when a first password was issued just now
        String exposedUsername = tempPassword != null ? tempUsername : null;
        UserRoleAssignmentPublicViewDTO view = buildPublicViewDTO(assignment, exposedUsername, tempPassword);
        view.setCredentialsReissued(reissued);
        return view;
    }

    /**
     * QA r70 D3201: a staff member registered with an e-mail address had their temporary password in that e-mail
     * only. When it never arrived (a typo, a spam filter, every {@code .test} mailbox on dev), activating with the
     * code ended on « Identifiants existants » and nobody could see or re-issue the password. An account that has
     * never been used (switched on by THIS code, never signed in, still on the password it was created with, not
     * switched off by an administrator) is owed one: the holder has just proved the code, as strong a proof as
     * the e-mail. An account in use keeps its password.
     */
    private static boolean owesFirstPassword(User holder) {
        return com.example.hms.utility.TemporaryPasswords.owedAtActivation(holder);
    }

    /**
     * A fresh one-time password, shown once on the activation page and replaced at first sign-in. It supersedes
     * any password the account was created with, which the page says. Stored as a hash only, expires after
     * {@link com.example.hms.utility.TemporaryPasswords#LIFETIME}, never logged.
     */
    private String issueFirstPasswordAtActivation(User holder) {
        String password = com.example.hms.utility.TemporaryPasswords.generate();
        LocalDateTime now = LocalDateTime.now(ZoneId.systemDefault());
        userRepository.purgeMobileDevices(holder.getId());
        com.example.hms.utility.TemporaryPasswords.assign(
            holder, passwordEncoderProvider.getObject().encode(password), now);
        userRepository.save(holder);
        log.info("🔑 First password issued at code activation for user '{}'", holder.getId());
        return password;
    }

    /**
     * QA D1123: "I have a code" — a phone-only holder activates with the
     * number the desk registered and the one-time code from the SMS, no e-mail
     * and no link needed. The code decides which pending assignment it is (a
     * number never picks one alone); a wrong pair answers exactly as a wrong
     * code does, so the endpoint tells nobody whether a number has an account.
     *
     * <p>Brute force: the public path is per-IP rate-limited (RateLimitFilter),
     * and each number takes {@link #PHONE_ACTIVATION_MAX_FAILURES} wrong codes
     * per {@link #PHONE_ACTIVATION_WINDOW_MS} window; the code itself expires
     * after {@link #CONFIRMATION_CODE_EXPIRY_HOURS} hours.
     */
    @Override
    public UserRoleAssignmentPublicViewDTO verifyAssignmentByPhone(String phone, String confirmationCode) {
        String code = sanitizeConfirmationInput(confirmationCode);
        String typed = phone != null ? phone.trim() : "";
        if (typed.isEmpty()) {
            throw invalidConfirmationCode();
        }
        String e164 = com.example.hms.utility.PhoneNumbers.toE164(
            typed, com.example.hms.utility.PhoneNumbers.DEFAULT_CALLING_CODE);
        String attemptsKey = e164 != null ? e164 : typed;
        requireUnderPhoneActivationLimit(attemptsKey);

        Optional<User> holder = (e164 == null ? Optional.<User>empty() : userRepository.findByPhoneNumber(e164))
            .or(() -> userRepository.findByPhoneNumber(typed));
        List<UserRoleHospitalAssignment> pending = new ArrayList<>();
        holder.ifPresent(user -> pending.addAll(assignmentRepository.findByUserId(user.getId())));
        // QA D1275 (round 27): a patient registered under a number another
        // person already logs in with (a child on a parent's phone, D1061) has
        // no login phone; the number is the contact on the patient record, and
        // the code was sent to it. The code identifies the patient, not the
        // phone: the pending PATIENT assignments of every patient record whose
        // number is this one are candidates too. It used to look at the login
        // holder only, so the right code was refused.
        Set<UUID> seenUsers = new HashSet<>();
        holder.ifPresent(user -> seenUsers.add(user.getId()));
        for (UUID userId : patientUsersAtPhone(typed)) {
            if (seenUsers.add(userId)) {
                assignmentRepository.findByUserId(userId).stream()
                    .filter(this::isPatientRole)
                    .forEach(pending::add);
            }
        }
        List<UserRoleHospitalAssignment> matching = pending.stream()
            .filter(a -> !(a.getConfirmationVerifiedAt() != null && Boolean.TRUE.equals(a.getActive())))
            .filter(a -> a.getConfirmationCode() != null && a.getConfirmationCode().equalsIgnoreCase(code))
            .toList();
        if (matching.size() != 1) {
            recordPhoneActivationFailure(attemptsKey);
            throw invalidConfirmationCode();
        }
        UserRoleAssignmentPublicViewDTO view = verifyAssignmentByCode(matching.get(0).getAssignmentCode(), code);
        phoneActivationFailures.remove(attemptsKey);
        return view;
    }

    /**
     * QA D1275: the login accounts of the patient records whose contact number
     * is the typed one (folded like every phone match: the eight subscriber
     * digits narrow, the full number decides). Empty for a number too short
     * to name a subscriber.
     */
    private List<UUID> patientUsersAtPhone(String typed) {
        String key = com.example.hms.utility.PatientMatchKeys.phoneKey(typed);
        if (!com.example.hms.utility.PatientMatchKeys.isSubscriberKey(key)) {
            return List.of();
        }
        return patientRepository.findAllByPhoneSubscriber("%" + key,
                org.springframework.data.domain.PageRequest.of(0, PatientRepository.PHONE_SUBSCRIBER_CAP)).stream()
            .filter(p -> p.getUser() != null && p.getUser().getId() != null)
            .filter(p -> com.example.hms.utility.PatientMatchKeys.samePhone(p.getPhoneNumberPrimary(), typed,
                com.example.hms.utility.PhoneNumbers.DEFAULT_CALLING_CODE))
            .map(p -> p.getUser().getId())
            .distinct()
            .toList();
    }

    private static final int PHONE_ACTIVATION_MAX_FAILURES = 5;
    private static final long PHONE_ACTIVATION_WINDOW_MS = 15L * 60 * 1000;
    private static final int PHONE_ACTIVATION_TRACKED_MAX = 10_000;

    private static boolean isStale(java.util.Deque<Long> failures, long cutoff) {
        Long last = failures.peekLast();
        return last == null || last < cutoff;
    }
    /** Wrong-code times per number, oldest first, thread-safe deques (in memory: per instance, reset on restart). */
    private final Map<String, java.util.Deque<Long>> phoneActivationFailures =
        new java.util.concurrent.ConcurrentHashMap<>();

    private void requireUnderPhoneActivationLimit(String key) {
        java.util.Deque<Long> failures = phoneActivationFailures.get(key);
        if (failures == null) {
            return;
        }
        long cutoff = System.currentTimeMillis() - PHONE_ACTIVATION_WINDOW_MS;
        Long oldest = failures.peekFirst();
        while (oldest != null && oldest < cutoff) {
            failures.pollFirst();
            oldest = failures.peekFirst();
        }
        if (failures.size() >= PHONE_ACTIVATION_MAX_FAILURES) {
            // QA D1152: the lock ends by itself after the window; the old text
            // told the patient to request a new code this page does not offer.
            throw new BusinessException("assignment.phoneActivation.tooManyAttempts",
                PHONE_ACTIVATION_WINDOW_MS / 60_000);
        }
    }

    private void recordPhoneActivationFailure(String key) {
        // Bounded: numbers whose wrong codes are all older than the window are
        // forgotten once the map grows (a caller typing random numbers cannot
        // grow it without limit; the per-IP rate limit slows it first).
        if (phoneActivationFailures.size() > PHONE_ACTIVATION_TRACKED_MAX) {
            long cutoff = System.currentTimeMillis() - PHONE_ACTIVATION_WINDOW_MS;
            phoneActivationFailures.values().removeIf(d -> isStale(d, cutoff));
        }
        phoneActivationFailures
            .computeIfAbsent(key, k -> new java.util.concurrent.ConcurrentLinkedDeque<>())
            .addLast(System.currentTimeMillis());
    }

    private static final int CODE_ACTIVATION_MAX_FAILURES = 5;
    private static final long CODE_ACTIVATION_WINDOW_MS = 15L * 60 * 1000;
    private static final String MSG_CODE_ACTIVATION_TOO_MANY = "assignment.codeActivation.tooManyAttempts";

    /** Wrong-code times per invitation code, as {@link #phoneActivationFailures} per number (per instance). */
    private final Map<String, java.util.Deque<Long>> codeActivationFailures =
        new java.util.concurrent.ConcurrentHashMap<>();

    private void requireUnderCodeActivationLimit(String key) {
        java.util.Deque<Long> failures = codeActivationFailures.get(key);
        if (failures == null) {
            return;
        }
        long cutoff = System.currentTimeMillis() - CODE_ACTIVATION_WINDOW_MS;
        Long oldest = failures.peekFirst();
        while (oldest != null && oldest < cutoff) {
            failures.pollFirst();
            oldest = failures.peekFirst();
        }
        if (failures.size() >= CODE_ACTIVATION_MAX_FAILURES) {
            throw new BusinessException(MSG_CODE_ACTIVATION_TOO_MANY, CODE_ACTIVATION_WINDOW_MS / 60_000);
        }
    }

    /** Records one wrong code and answers how many this invitation code has in the window. */
    private int recordCodeActivationFailure(String key) {
        if (codeActivationFailures.size() > PHONE_ACTIVATION_TRACKED_MAX) {
            long cutoff = System.currentTimeMillis() - CODE_ACTIVATION_WINDOW_MS;
            codeActivationFailures.values().removeIf(d -> isStale(d, cutoff));
        }
        java.util.Deque<Long> failures = codeActivationFailures
            .computeIfAbsent(key, k -> new java.util.concurrent.ConcurrentLinkedDeque<>());
        failures.addLast(System.currentTimeMillis());
        return failures.size();
    }

    private BusinessException invalidConfirmationCode() {
        return new BusinessException(MSG_ASSIGNMENT_INVALID_CODE);
    }

    private String sanitizeRequiredInput(String value, String messageKey) {
        String sanitized = value != null ? value.trim() : null;
        if (sanitized == null || sanitized.isBlank()) {
            throw new ResourceNotFoundException(messageKey, value);
        }
        return sanitized;
    }

    private String sanitizeConfirmationInput(String confirmationCode) {
        String sanitized = confirmationCode != null ? confirmationCode.trim() : null;
        if (sanitized == null || sanitized.isBlank()) {
            throw new BusinessException(MSG_ASSIGNMENT_INVALID_CODE);
        }
        return sanitized;
    }

    private void verifyCodeNotExpiredAndMatches(UserRoleHospitalAssignment assignment, String sanitizedConfirmation) {
        if (assignment.getConfirmationSentAt() != null
                && assignment.getConfirmationSentAt().plusHours(CONFIRMATION_CODE_EXPIRY_HOURS)
                    .isBefore(LocalDateTime.now())) {
            throw new BusinessException(
                "users.verification.expiredContactAdmin");
        }
        String expectedCode = assignment.getConfirmationCode();
        if (expectedCode == null || !expectedCode.equalsIgnoreCase(sanitizedConfirmation)) {
            throw new BusinessException(MSG_ASSIGNMENT_INVALID_CODE);
        }
    }

    /** QA D4269: no portal account of their own for a child under 13; null only in a hand-built test. */
    private com.example.hms.service.recordaccess.MinorPortalRightsGuard minorPortalRights;

    @org.springframework.beans.factory.annotation.Autowired
    public void setMinorPortalRights(com.example.hms.service.recordaccess.MinorPortalRightsGuard minorPortalRights) {
        this.minorPortalRights = minorPortalRights;
    }

    /**
     * {@link #requireOwnAccountAge}, asked without a refusal (and so without its
     * audit): the same patients, the same age rule ({@code MinorPortalRightsGuard#mayHaveOwnAccount}).
     */
    private boolean ownAccountActivatable(UserRoleHospitalAssignment assignment) {
        User holder = assignment.getUser();
        if (minorPortalRights == null || holder == null || holder.getId() == null || !isPatientRole(assignment)) {
            return true;
        }
        for (java.util.UUID patientId : patientRepository.findIdsByUserId(holder.getId())) {
            Optional<Patient> patient = patientRepository.findByIdUnscoped(patientId);
            if (patient.isPresent() && !minorPortalRights.mayHaveOwnAccount(patient.get())) {
                return false;
            }
        }
        return true;
    }

    /** QA D4269: a PATIENT invitation is not switched on, shown or re-sent when the patient is under 13. */
    private void requireOwnAccountAge(UserRoleHospitalAssignment assignment) {
        User holder = assignment.getUser();
        if (minorPortalRights == null || holder == null || holder.getId() == null || !isPatientRole(assignment)) {
            return;
        }
        // QA D4269 review: every linked row is read; a tenant carrying duplicate rows (V113) is not skipped.
        for (java.util.UUID patientId : patientRepository.findIdsByUserId(holder.getId())) {
            patientRepository.findByIdUnscoped(patientId).ifPresent(minorPortalRights::requireActivatable);
        }
    }

    private void activateVerifiedAssignment(UserRoleHospitalAssignment assignment, String source) {
        requireOwnAccountAge(assignment);
        // An account an administrator switched off (V184) is not turned on
        // from below, and neither is its assignment: the code is refused
        // outright, with nothing confirmed and no credentials handed out.
        if (assignment.getUser() != null && assignment.getUser().getDeactivatedByAdminAt() != null) {
            throw new BusinessException(MSG_ACCOUNT_DISABLED_BY_ADMIN);
        }
        // QA D789: an invitation to a hospital archived since is not switched on.
        FacilityAssignmentGuard.requireOpenForAssignment(assignment.getHospital());
        // One kind of facility per user: two pending rows, one at a hospital
        // and one at a provider, cannot both come on.
        facilityAssignmentGuard.requireSingleFacilityKind(assignment.getUser(), getRoleCode(assignment.getRole()),
            assignment.getHospital(), assignment.getId());
        // Mark the assignment as verified AND activate it. An existing
        // timestamp is preserved: the healing path re-runs activation for
        // rows an older registrar confirm stamped without activating.
        if (assignment.getConfirmationVerifiedAt() == null) {
            assignment.setConfirmationVerifiedAt(LocalDateTime.now());
        }
        assignment.setActive(true);
        assignmentRepository.save(assignment);
        resolveActivationDeliveries(assignment.getId(), ActivationDeliveryState.RESOLUTION_ACTIVATED);
        restoreLinkedStaff(assignment);
        log.info("✅ Assignment '{}' verified and activated via {}.", assignment.getId(), source);

        // Activate the user account if it was pending assignment verification
        User user = assignment.getUser();
        if (user != null && !Boolean.TRUE.equals(user.isActive())) {
            user.setActive(true);
            userRepository.save(user);
            // Clear any login lockout accumulated while the account was
            // inactive. The welcome mail hands out temp credentials, so trying
            // them before confirming the code is the expected mistake, and
            // those refusals count toward the lockout; without this reset the
            // holder is locked out at the exact moment activation succeeds.
            // After commit: confirmAssignment is @Transactional and records an
            // audit event after this point, so a rollback would otherwise
            // leave the user inactive with the counter already cleared.
            final UUID activatedId = user.getId();
            TransactionCallbacks.afterCommit(
                () -> loginAttemptService.resetAttempts(activatedId));
            log.info("✅ User '{}' activated after first assignment verification.", user.getUsername());
        }

        // Activate the Patient entity if this was a PATIENT role assignment
        if (user != null && assignment.getRole() != null
                && ROLE_PATIENT.equalsIgnoreCase(assignment.getRole().getCode())) {
            patientRepository.findByUserId(user.getId()).ifPresent(patient -> {
                if (!patient.isActive()) {
                    patient.setActive(true);
                    patientRepository.save(patient);
                    log.info("✅ Patient record activated for user '{}'.", user.getUsername());
                }
            });
        }
    }

    /**
     * Builds a {@link UserRoleAssignmentPublicViewDTO} directly from the given assignment entity,
     * optionally injecting one-time temp credentials.
     */
    private UserRoleAssignmentPublicViewDTO buildPublicViewDTO(
            UserRoleHospitalAssignment assignment, String tempUsername, String tempPassword) {
        Role role = assignment.getRole();
        Hospital hospital = assignment.getHospital();
        User assignee = assignment.getUser();
        return UserRoleAssignmentPublicViewDTO.builder()
            .assignmentId(assignment.getId())
            .assignmentCode(assignment.getAssignmentCode())
            .roleName(role != null ? role.getName() : null)
            .roleCode(role != null ? getRoleCode(role) : null)
            .roleDescription(localizedRoleDescription(role))
            .hospitalName(hospital != null ? hospital.getName() : null)
            .hospitalCode(hospital != null ? hospital.getCode() : null)
            .hospitalAddress(hospital != null ? hospital.getAddress() : null)
            .assigneeName(resolveDisplayName(assignee, null))
            .confirmationVerified(assignment.getConfirmationVerifiedAt() != null)
            .confirmationVerifiedAt(assignment.getConfirmationVerifiedAt())
            .profileCompletionUrl(profileCompletionUrl(assignment))
            .profileChecklist(localizedProfileChecklist(role))
            .tempUsername(tempUsername)
            .tempPassword(tempPassword)
            .build();
    }

    @Override
    public UserRoleAssignmentBulkImportResponseDTO bulkImportAssignments(UserRoleAssignmentBulkImportRequestDTO requestDTO) {
        Objects.requireNonNull(requestDTO, "Request must not be null");
        String csvContent = requestDTO.getCsvContent();
        if (csvContent == null || csvContent.isBlank()) {
            throw new com.example.hms.exception.FieldBusinessException("csvContent", DEFAULT_PROCESSING_ERROR);
        }

        String delimiter = (requestDTO.getDelimiter() != null && !requestDTO.getDelimiter().isBlank())
            ? requestDTO.getDelimiter()
            : ",";

        List<UserRoleAssignmentBulkImportResultDTO> results = new ArrayList<>();
        BulkImportAccumulator accumulator = new BulkImportAccumulator();

        try (BufferedReader reader = new BufferedReader(new StringReader(csvContent))) {
            String headerLine = reader.readLine();
            if (headerLine == null) {
                throw new BusinessException(DEFAULT_PROCESSING_ERROR);
            }

            Map<String, Integer> headerIndex = buildHeaderIndex(splitCsvLine(headerLine, delimiter));
            String line;
            int rowNumber = 1;
            while ((line = reader.readLine()) != null) {
                rowNumber++;
                if (line.isBlank()) {
                    continue;
                }
                accumulator.incrementProcessed();

                String[] tokens = splitCsvLine(line, delimiter);
                BulkImportOutcome outcome = handleBulkImportRow(rowNumber, tokens, headerIndex, requestDTO);
                accumulator.applyOutcome(outcome.status());
                results.add(outcome.result());
            }
        } catch (IOException ex) {
            throw new BusinessException(DEFAULT_PROCESSING_ERROR, ex);
        }

        return accumulator.toResponse(results);
    }

    /* ===================== Delete ===================== */

    @Override
    public void deleteAssignment(UUID id) {
        UserRoleHospitalAssignment doomed = findChangeable(id);
        // QA D902: a super-admin deleted their own global assignment, the
        // platform's only one, and lost the role. Never your own row, and
        // never the last live super-admin's.
        requireNotCallersOwn(doomed);
        requireSuperAdminRemains(List.of(doomed));
        // Prevent deletion if a Staff record still references this assignment.
        // Deleting it would leave the staff row with a dangling FK and cause a 500
        // on every /api/staff call that touches that row.
        if (staffRepository.existsByAssignment_Id(id)) {
            throw new ConflictException(com.example.hms.utility.MessageUtil.resolveOrRaw("users.assignment.deleteStaffLinked"));
        }
        // The same for the encounters it attended: they are clinical history,
        // and an encounter pointing at a deleted assignment could not be edited
        // by anyone (dev, 2026-09-13). V175 makes the database refuse it too;
        // this says why in words. Deactivate instead - it keeps the history.
        if (encounterRepository.existsByAssignment_Id(id)) {
            throw new ConflictException(com.example.hms.utility.MessageUtil.resolveOrRaw("users.assignment.deleteHasEncounters"));
        }
        // QA round 14: a department (and twenty-odd other records) can name
        // the assignment too, and the delete reached the foreign key and came
        // back as a 500. Every kind of record that still points at it is named.
        List<String> stillUsedBy = assignmentReferences.referencingEntities(id);
        if (!stillUsedBy.isEmpty()) {
            throw new ConflictException(com.example.hms.utility.MessageUtil.resolve(
                "users.assignment.deleteStillReferenced", referenceLabels(stillUsedBy)));
        }
        closeInvitationsTo(List.of(doomed));
        try {
            if (activationDeliveryLedger != null) {
                activationDeliveryLedger.forget(id);
            }
            assignmentRepository.deleteById(id);
            // Flushed here so a key the metamodel cannot see (a row hidden by a
            // soft-delete restriction, a column only the database knows) is
            // refused in words too, not at commit as a 500.
            assignmentRepository.flush();
        } catch (DataIntegrityViolationException ex) {
            log.warn("Assignment {} is still referenced by a database key the pre-check did not see", id);
            throw new ConflictException(com.example.hms.utility.MessageUtil.resolve(
                "users.assignment.deleteStillReferenced",
                com.example.hms.utility.MessageUtil.resolve("users.assignment.reference.other")));
        }
        dropUserRoleWhenLastAssignment(doomed);
        log.info("🗑️ Deleted assignment ID '{}'", id);
    }

    /** The referencing entities in the caller's language, e.g. "departments, prescriptions". */
    private static String referenceLabels(List<String> entities) {
        return entities.stream()
            .map(entity -> com.example.hms.utility.MessageUtil.resolve("users.assignment.reference." + entity))
            .distinct()
            .collect(java.util.stream.Collectors.joining(", "));
    }

    /**
     * Deleting the last assignment of a role also drops the user-level
     * {@code user_roles} link that {@code assignRole} created with it. Left
     * behind, that link had no assignment to govern it and was honoured as a
     * legacy global role: deleting a stray patient assignment on a
     * receptionist brought ROLE_PATIENT back at sign-in (QA D74, D132).
     */
    private void dropUserRoleWhenLastAssignment(UserRoleHospitalAssignment doomed) {
        User user = doomed.getUser();
        Role role = doomed.getRole();
        if (user == null || role == null || user.getId() == null || role.getId() == null) {
            return;
        }
        boolean roleStillAssigned = assignmentRepository.findAllByUserId(user.getId()).stream()
            .filter(other -> !doomed.getId().equals(other.getId()))
            .map(UserRoleHospitalAssignment::getRole)
            .filter(Objects::nonNull)
            .anyMatch(other -> role.getId().equals(other.getId()));
        if (roleStillAssigned) {
            return;
        }
        user.removeRole(role);
        userRepository.save(user);
    }

    @Override
    public void deactivateProviderStaffAssignments(Collection<UUID> ids) {
        List<UserRoleHospitalAssignment> rows = findAllChangeable(ids, accountAccess.providerStaffScope());
        // QA D902: checked on every row before any is switched off.
        rows.forEach(this::requireNotCallersOwn);
        requireSuperAdminRemains(rows);
        closeInvitationsTo(rows);
        List<UserRoleHospitalAssignment> retired = rows.stream()
            .filter(UserRoleHospitalAssignmentServiceImpl::retire)
            .toList();
        if (!retired.isEmpty()) {
            assignmentRepository.saveAll(retired);
        }
        handOverStaffWork(retired);
        log.info("🔒 Deactivated {} of {} assignment(s) (soft — history preserved).", retired.size(), ids.size());
    }

    @Override
    public void deactivateAssignment(UUID id) {
        UserRoleHospitalAssignment assignment = findChangeable(id);
        requireNotCallersOwn(assignment);
        requireSuperAdminRemains(List.of(assignment));
        closeInvitationsTo(List.of(assignment));
        if (!retire(assignment)) {
            log.info("⏭️ Assignment ID '{}' is already inactive with no live invitation — no change.", id);
            return;
        }
        assignmentRepository.save(assignment);
        handOverStaffWork(List.of(assignment));
        log.info("🔒 Deactivated assignment ID '{}' (soft — history preserved).", id);
    }

    /**
     * Takes an assignment out of use for good: inactive, and its invitation
     * revoked. Returns whether anything changed.
     *
     * <p>Inactive alone is not enough. The public code-entry endpoint
     * ({@link #verifyAssignmentByCode}) goes on to check the code for ANY row
     * that is not both verified and active, and a matching code runs
     * {@code activateVerifiedAssignment}, which switches the assignment AND the
     * user account back on. A row that is only flagged inactive therefore came
     * back on its old invitation code for as long as that code was valid - a
     * deactivated invitation, or a removed user's assignment, re-enabled by
     * whoever held the code. Clearing the code makes the refusal final (no
     * code, no first password at activation); re-inviting goes through the
     * resend path, which issues a new code.
     */
    private static boolean retire(UserRoleHospitalAssignment assignment) {
        boolean changed = stillGrantsAccess(assignment);
        assignment.setActive(false);
        assignment.setConfirmationCode(null);
        return changed;
    }

    /** Active, or still able to come on through its code: what {@link #retire} takes away. */
    private static boolean stillGrantsAccess(UserRoleHospitalAssignment assignment) {
        return !Boolean.FALSE.equals(assignment.getActive())
            || assignment.getConfirmationCode() != null;
    }

    /**
     * Retires every assignment a user holds - by deactivating it, not by
     * deleting the row.
     *
     * <p>Removing a user is a soft delete, and this used to hard-delete their
     * assignments underneath it. Encounters, staff rows and a dozen other
     * clinical tables keep the assignment id they were recorded under, so a
     * departed clinician's history was left pointing at nothing: on dev four
     * encounters could no longer be edited by anyone (2026-09-13). Deactivated,
     * the row still says who acted in which role at which hospital, the user's
     * restore finds it, and V175's foreign keys can hold. Each row's invitation
     * is revoked with it, so no old code can switch it (or the account) back on.
     */
    @Override
    public void deleteAllAssignmentsForUser(UUID userId) {
        requireNotCallersOwnAccount(userId);
        List<UserRoleHospitalAssignment> assignments = assignmentRepository.findByUserId(userId);
        requireSuperAdminRemains(assignments);
        closeInvitationsTo(assignments);
        // Every row, including a pending invitation that was never active:
        // its code must stop working too (see retire).
        List<UserRoleHospitalAssignment> deactivated = assignments.stream()
            .filter(UserRoleHospitalAssignmentServiceImpl::retire)
            .toList();
        assignmentRepository.saveAll(deactivated);
        handOverStaffWork(deactivated);
        log.info("🔒 Deactivated {} of {} assignment(s) for user ID '{}' (soft — history preserved).",
            deactivated.size(), assignments.size(), userId);
    }

    @Override
    public int reissuePendingInvitationsForRestoredUser(UUID userId) {
        List<UserRoleHospitalAssignment> pending = assignmentRepository.findByUserId(userId).stream()
            .filter(a -> a.getConfirmationVerifiedAt() == null)
            // Only invitations that went out as a code: a patient row activated
            // by the e-mail link never had one and must not get staff mail.
            .filter(a -> a.getConfirmationSentAt() != null)
            // QA D789: an invitation to a hospital closed since is not
            // re-issued. Skipped, not refused: restoring the account must not
            // fail because one of its old invitations can no longer be used.
            .filter(a -> !atClosedHospital(a))
            .toList();
        for (UserRoleHospitalAssignment assignment : pending) {
            reissueCode(assignment, true);
        }
        log.info("🔁 Reissued {} pending invitation(s) for restored user ID '{}'.", pending.size(), userId);
        return pending.size();
    }

    /**
     * {@code DELETE /assignments/user/{userId}}: retires the user's rows the
     * caller may change ({@link UserAccountAccess#assignmentScope}). A
     * super-admin retires every row, as {@link #deleteAllAssignmentsForUser}
     * does; a hospital admin only the rows at hospitals they administer, never
     * an admin role's row, and none at all of a super-admin's account. Rows
     * outside the scope are left untouched and unreported, the same answer as
     * for a user with none.
     */
    @Override
    public void retireAssignmentsForUserWithinCallerScope(UUID userId) {
        // QA D902: never the caller's own account, whatever their scope.
        requireNotCallersOwnAccount(userId);
        UserAccountAccess.AssignmentScope scope = accountAccess.assignmentScope();
        if (scope.everywhere()) {
            deleteAllAssignmentsForUser(userId);
            return;
        }
        List<UserRoleHospitalAssignment> assignments = assignmentRepository.findByUserId(userId);
        boolean shielded = userRepository.findById(userId)
            .map(user -> scope.shields(user, assignments))
            .orElse(false);
        List<UserRoleHospitalAssignment> candidates = shielded
            ? List.of()
            : assignments.stream().filter(scope::mayChange).toList();
        // QA D902: checked on the rows as they are now - once retire() has
        // switched them off, none reads as a live super-admin and the check
        // could never refuse. scope.shields already keeps a super-admin's
        // account out of a hospital admin's reach; this holds even if it
        // did not.
        requireSuperAdminRemains(candidates);
        closeInvitationsTo(candidates);
        List<UserRoleHospitalAssignment> deactivated = candidates.stream()
            .filter(UserRoleHospitalAssignmentServiceImpl::retire)
            .toList();
        if (!deactivated.isEmpty()) {
            assignmentRepository.saveAll(deactivated);
        }
        handOverStaffWork(deactivated);
        log.info("🔒 Deactivated {} assignment(s) for user ID '{}' within the caller's scope.",
            deactivated.size(), userId);
    }

    @Override
    public int retireStaffAccessAtHospital(UUID userId, UUID hospitalId, UUID staffAssignmentId) {
        if (userId == null) {
            return 0;
        }
        UserAccountAccess.AssignmentScope scope = accountAccess.assignmentScope();
        List<UserRoleHospitalAssignment> held = assignmentRepository.findByUserId(userId);
        List<UserRoleHospitalAssignment> doomed = staffAccessAt(held, hospitalId, staffAssignmentId);
        RuntimeException refusal = staffAccessRefusal(scope, userId, hospitalId, held, doomed);
        if (refusal != null) {
            throw refusal;
        }
        // Every staff role of theirs here, one switched off earlier too.
        closeInvitationsTo(held.stream().filter(row -> isStaffAccessAt(row, hospitalId, staffAssignmentId)).toList());
        // Decided again on the rows as they are now: an acceptance may have ended meanwhile.
        doomed = staffAccessAt(held, hospitalId, staffAssignmentId);
        refusal = staffAccessRefusal(scope, userId, hospitalId, held, doomed);
        if (refusal != null) {
            throw refusal;
        }
        if (doomed.isEmpty()) {
            return 0;
        }
        // QA D902: on the rows as they are now, before retire() switches them off
        // (staffAccessRefusal asked the same without the lock).
        requireSuperAdminRemains(doomed);
        User actor = accountAccess.currentUserId().flatMap(userRepository::findById).orElse(null);
        // Built while the rows are still attached; written only once the
        // switch-off has committed, so a rollback leaves no revocation behind.
        List<AuditEventRequestDTO> events = doomed.stream()
            .map(row -> staffAccessRevokedEvent(row, actor))
            .toList();
        doomed.forEach(UserRoleHospitalAssignmentServiceImpl::retire);
        assignmentRepository.saveAll(doomed);
        handOverStaffWork(doomed);
        // logEvents never throws: a failed audit must not turn a committed
        // deactivation into a 500.
        TransactionCallbacks.afterCommit(() -> auditEventLogService.logEvents(events));
        log.info("🔒 Staff record deactivated: retired {} assignment(s) for user ID '{}' at hospital '{}'.",
            doomed.size(), userId, hospitalId);
        return doomed.size();
    }

    /** The rows {@link #retireStaffAccessAtHospital} switches off: staff access here that still grants access. */
    private List<UserRoleHospitalAssignment> staffAccessAt(List<UserRoleHospitalAssignment> held, UUID hospitalId,
                                                           UUID staffAssignmentId) {
        return held.stream()
            .filter(row -> isStaffAccessAt(row, hospitalId, staffAssignmentId))
            .filter(UserRoleHospitalAssignmentServiceImpl::stillGrantsAccess)
            .toList();
    }

    /**
     * Why {@link #retireStaffAccessAtHospital} would refuse, or null when it
     * takes the change: the one rule for the staff page's « Désactiver »
     * endpoint and its button (QA R107-07). The last-super-admin check is
     * asked here without its lock; the endpoint asks it again under the lock.
     */
    private RuntimeException staffAccessRefusal(UserAccountAccess.AssignmentScope scope, UUID userId, UUID hospitalId,
                                                List<UserRoleHospitalAssignment> held,
                                                List<UserRoleHospitalAssignment> doomed) {
        // QA D902: never the caller's own access, whatever their scope.
        if (accountAccess.currentUserId().map(userId::equals).orElse(false)) {
            return new ConflictException(com.example.hms.utility.MessageUtil.resolve(MSG_REMOVE_OWN));
        }
        // Only an administrator of that hospital switches its staff off: holding
        // any other role there (a nurse at B who administers A) is not enough.
        if (!scope.everywhere() && (hospitalId == null || !scope.hospitalIds().contains(hospitalId))) {
            return new AccessDeniedException("Access denied");
        }
        if (doomed.isEmpty()) {
            return null;
        }
        // Every row or none: a staff record switched off while an
        // administrator role at the same hospital stays on would again say
        // "no longer has access" about someone who still has it.
        boolean outOfReach = !scope.everywhere()
            && (scope.shields(doomed.get(0).getUser(), held) || !doomed.stream().allMatch(scope::mayChange));
        if (outOfReach) {
            return new ConflictException(com.example.hms.utility.MessageUtil.resolve(MSG_STAFF_ACCESS_OUT_OF_REACH));
        }
        if (!superAdminRemainsWithout(doomed)) {
            return new ConflictException(com.example.hms.utility.MessageUtil.resolve("users.assignment.lastSuperAdmin"));
        }
        return null;
    }

    @Override
    @Transactional(readOnly = true)
    public Set<UUID> staffAccessRetirable(Collection<StaffAccessRef> refs) {
        if (refs == null || refs.isEmpty()) {
            return Set.of();
        }
        UserAccountAccess.AssignmentScope scope = accountAccess.assignmentScope();
        Set<UUID> holderIds = refs.stream().map(StaffAccessRef::userId).filter(Objects::nonNull)
            .collect(java.util.stream.Collectors.toSet());
        Map<UUID, List<UserRoleHospitalAssignment>> rowsByHolder = holderIds.isEmpty() ? Map.of()
            : assignmentRepository.findByUserIdIn(holderIds).stream()
                .filter(row -> row.getUser() != null && row.getUser().getId() != null)
                .collect(java.util.stream.Collectors.groupingBy(row -> row.getUser().getId()));
        Set<UUID> retirable = new HashSet<>();
        for (StaffAccessRef ref : refs) {
            if (ref.userId() == null) {
                retirable.add(ref.staffId());
                continue;
            }
            List<UserRoleHospitalAssignment> held = rowsByHolder.getOrDefault(ref.userId(), List.of());
            if (staffAccessRefusal(scope, ref.userId(), ref.hospitalId(), held,
                    staffAccessAt(held, ref.hospitalId(), ref.assignmentId())) == null) {
                retirable.add(ref.staffId());
            }
        }
        return retirable;
    }

    /**
     * QA D907: a staff role row at this hospital, or the staff record's own
     * row when it is a platform-wide one. A patient row is the holder's own
     * care, never staff access; a row at another hospital is that hospital's.
     */
    private boolean isStaffAccessAt(UserRoleHospitalAssignment row, UUID hospitalId, UUID staffAssignmentId) {
        if (row.getRole() == null || isRoleCode(getRoleCode(row.getRole()), ROLE_PATIENT)) {
            return false;
        }
        if (row.getHospital() == null) {
            return staffAssignmentId != null && staffAssignmentId.equals(row.getId());
        }
        return hospitalId != null && hospitalId.equals(row.getHospital().getId());
    }

    private AuditEventRequestDTO staffAccessRevokedEvent(UserRoleHospitalAssignment row, User actor) {
        User assignee = row.getUser();
        String roleCode = getRoleCode(row.getRole());
        // The row refers to the account; the reader's screen shows the name.
        String assigneeRef = assignee != null ? AuditSubjectRef.USER : UNKNOWN_USER;
        Map<String, Object> details = new HashMap<>();
        details.put("revokedRole", roleCode);
        details.put("reason", "STAFF_DEACTIVATED");
        if (assignee != null) {
            details.put("assigneeId", assignee.getId());
        }
        return AuditEventRequestDTO.builder()
            .userId(actor != null ? actor.getId() : null)
            .userName(resolveDisplayName(actor, null))
            .assignmentId(row.getId())
            .hospitalName(resolveHospitalName(row.getHospital()))
            .hospitalId(row.getHospital() != null ? row.getHospital().getId() : null)
            .subjectUserId(assignee != null ? assignee.getId() : null)
            .resourceName(assigneeRef)
            .resourceId(row.getId() != null ? row.getId().toString() : null)
            .entityType(AUDIT_ENTITY_ASSIGNMENT)
            .eventType(AuditEventType.ROLE_REVOKED)
            .eventDescription(String.format("Revoked role '%s' from %s: staff record deactivated",
                roleCode, assigneeRef))
            .status(AuditStatus.SUCCESS)
            .details(details)
            .build();
    }

    /**
     * QA D907: the staff record a staff deactivation switched off with this
     * assignment comes back with it, so /staff does not go on reading
     * "inactive" for someone who works here again.
     */
    private void restoreLinkedStaff(UserRoleHospitalAssignment assignment) {
        if (assignment.getId() == null) {
            return;
        }
        UUID hospitalId = assignment.getHospital() != null ? assignment.getHospital().getId() : null;
        // Only a record at the assignment's own hospital: a row a super-admin
        // moved to another hospital must not revive the old hospital's staff
        // record when the new hospital's admin re-invites it (#968 review).
        List<Staff> retired = staffRepository.findByAssignment_Id(assignment.getId()).stream()
            .filter(staff -> !staff.isActive())
            .filter(staff -> hospitalId != null && staff.getHospital() != null
                && hospitalId.equals(staff.getHospital().getId()))
            .toList();
        retired.forEach(staff -> staff.setActive(true));
        if (!retired.isEmpty()) {
            staffRepository.saveAll(retired);
            log.info("✅ Restored {} staff record(s) with assignment '{}'.", retired.size(), assignment.getId());
        }
    }

    /* ===================== Platform continuity (QA D902) ===================== */


    /** Whether this update leaves the row's current holder without its current grant. */
    private static boolean takesGrantAway(UserRoleHospitalAssignment target, User newUser, Role newRole,
                                          boolean activeAfter) {
        boolean switchedOff = Boolean.TRUE.equals(target.getActive()) && !activeAfter;
        boolean roleChanges = target.getRole() == null || !Objects.equals(newRole.getId(), target.getRole().getId());
        boolean holderChanges = target.getUser() == null || newUser == null
            || !Objects.equals(newUser.getId(), target.getUser().getId());
        return switchedOff || roleChanges || holderChanges;
    }

    /**
     * QA D902: nobody removes, deactivates or re-roles their own assignment,
     * whatever the role. A hospital admin's own admin row is already out of
     * their reach ({@link #findChangeable} answers 404); a super-admin's was
     * not, and deleting it took the platform's only super-admin away. Another
     * administrator does it.
     */
    private void requireNotCallersOwn(UserRoleHospitalAssignment row) {
        if (isCallersOwn(row)) {
            throw new ConflictException(com.example.hms.utility.MessageUtil.resolve(MSG_REMOVE_OWN));
        }
    }

    /**
     * Platform admin rules 2026-11-20, rule 1c (separation of duties): no
     * administrator grants a role to their own account, whatever their own
     * role is, a super-admin included. {@link #requireNotCallersOwn} already
     * stops them removing or re-roling their own row; this stops the grant.
     * Another administrator does it, and the grant is audited under that
     * person's name.
     */
    /** The caller's own row ({@link #requireNotCallersOwn}, {@link #requireNotSelfGrant}). */
    private boolean isCallersOwn(UserRoleHospitalAssignment row) {
        return row.getUser() != null && accountAccess.isSelf(row.getUser());
    }

    private void requireNotSelfGrant(User holder) {
        if (holder != null && accountAccess.isSelf(holder)) {
            throw new ConflictException(com.example.hms.utility.MessageUtil.resolve(MSG_GRANT_OWN));
        }
    }

    /**
     * Rule 1c, for an edit: it never hands a row to the caller, switches the
     * caller's own row back on, or moves it to another hospital. Each of
     * those is a grant to the caller's own account.
     */
    private void requireNoSelfGrantThroughEdit(UserRoleHospitalAssignment target, User newUser,
                                               Hospital newHospital, boolean activeAfter) {
        boolean handedOver = target.getUser() == null || newUser == null
            || !Objects.equals(newUser.getId(), target.getUser().getId());
        boolean switchedOn = !Boolean.TRUE.equals(target.getActive()) && activeAfter;
        boolean movedElsewhere = !Objects.equals(idOf(newHospital), idOf(target.getHospital()));
        if (handedOver || switchedOn || movedElsewhere) {
            requireNotSelfGrant(newUser);
        }
    }

    private static UUID idOf(Hospital hospital) {
        return hospital != null ? hospital.getId() : null;
    }

    /** {@link #requireNotCallersOwn} for every row of an account at once. */
    private void requireNotCallersOwnAccount(UUID userId) {
        if (userId != null && accountAccess.currentUserId().map(userId::equals).orElse(false)) {
            throw new ConflictException(com.example.hms.utility.MessageUtil.resolve(MSG_REMOVE_OWN));
        }
    }

    /** A super-admin row that signs someone in today: active, on an active, undeleted account. */
    private boolean isLiveSuperAdmin(UserRoleHospitalAssignment row) {
        User holder = row.getUser();
        return Boolean.TRUE.equals(row.getActive())
            && row.getRole() != null && isRoleCode(getRoleCode(row.getRole()), ROLE_SUPER_ADMIN)
            && holder != null && holder.isActive() && !holder.isDeleted();
    }

    /**
     * QA D902: refuses a change that would take away the last live super-admin
     * assignment. Before counting the others it locks the super-admin role
     * rows ({@link RoleRepository#lockRolesWithCodes}), the one lock every
     * such removal takes - an assignment's, or its account's switch-off or
     * deletion. Two removals racing each other therefore run one after the
     * other: the second waits, and its count (a new statement, so a new
     * READ COMMITTED snapshot) sees what the first committed.
     *
     * <p>{@code losing} must be read before the change marks those rows or
     * their account as no longer live: a row that already reads inactive is
     * not counted as lost.
     */
    private void requireSuperAdminRemains(Collection<UserRoleHospitalAssignment> losing) {
        Set<UUID> lost = liveSuperAdminRowIds(losing);
        if (lost.isEmpty()) {
            return;
        }
        roleRepository.lockRolesWithCodes(SUPER_ADMIN_CODES);
        if (!anotherLiveSuperAdminBesides(lost)) {
            throw new ConflictException(com.example.hms.utility.MessageUtil.resolve("users.assignment.lastSuperAdmin"));
        }
    }

    private Set<UUID> liveSuperAdminRowIds(Collection<UserRoleHospitalAssignment> rows) {
        return rows.stream()
            .filter(this::isLiveSuperAdmin)
            .map(UserRoleHospitalAssignment::getId)
            .filter(Objects::nonNull)
            .collect(java.util.stream.Collectors.toSet());
    }

    private boolean anotherLiveSuperAdminBesides(Set<UUID> lost) {
        return assignmentRepository.findLiveAssignmentsWithRoleCodes(SUPER_ADMIN_CODES).stream()
            .anyMatch(row -> !lost.contains(row.getId()));
    }

    /**
     * {@link #requireSuperAdminRemains} asked without the lock, for the row's
     * buttons (QA R107-07): the endpoint still decides under the lock.
     */
    private boolean superAdminRemainsWithout(Collection<UserRoleHospitalAssignment> losing) {
        Set<UUID> lost = liveSuperAdminRowIds(losing);
        return lost.isEmpty() || anotherLiveSuperAdminBesides(lost);
    }

    @Override
    public void requireSuperAdminRemainsWithoutUser(UUID userId) {
        requireSuperAdminRemains(assignmentRepository.findByUserId(userId));
    }

    /** Roles are platform-wide: deleting one is the super-admin's alone. */
    @Override
    public void deleteRole(UUID roleId) {
        if (!roleValidator.isSuperAdminFromJwtClaim()) {
            throw new AccessDeniedException("Access denied");
        }
        final Locale locale = LocaleContextHolder.getLocale();
        // QA D902 (#968 review): the same rule as DELETE /roles/{id} - a
        // built-in role is never deleted, assigned or not.
        boolean builtIn = roleRepository.findById(roleId)
            .map(Role::getCode)
            .filter(SecurityConstants::isBuiltInRoleCode)
            .isPresent();
        if (builtIn) {
            throw new ConflictException(com.example.hms.utility.MessageUtil.resolve("role.delete.builtIn"));
        }
        if (assignmentRepository.existsByRoleId(roleId)) {
            throw new ConflictException(
                messageSource.getMessage(MSG_ROLE_DELETE_CONFLICT,
                    null,
                    DEFAULT_ROLE_DELETE_CONFLICT,
                    locale));
        }
        roleRepository.deleteById(roleId);
        log.info("🗑️ Deleted role ID '{}'", roleId);
    }

    /* ===================== Utility ===================== */

    @Override
    @Transactional(readOnly = true)
    public boolean isRoleAlreadyAssigned(UUID userId, UUID hospitalId, UUID roleId) {
        return (hospitalId == null)
            ? assignmentRepository.existsByUserIdAndRoleIdAndHospitalIsNull(userId, roleId)
            : assignmentRepository.existsByUserIdAndHospitalIdAndRoleId(userId, hospitalId, roleId);
    }

    /**
     * Resolve role by ID first, otherwise by name (case-insensitive). All comparisons elsewhere use role CODE.
     */
    public Role resolveRole(UserRoleHospitalAssignmentRequestDTO dto, Locale locale) {
        if (dto.getRoleId() != null) {
            return roleRepository.findById(dto.getRoleId()).orElseThrow(() ->
                new ResourceNotFoundException(MSG_ROLE_NOT_FOUND, dto.getRoleId()));
        }
        if (dto.getRoleName() != null && !dto.getRoleName().isBlank()) {
            return roleRepository.findByNameIgnoreCase(dto.getRoleName()).orElseThrow(() ->
                new ResourceNotFoundException(MSG_ROLE_NOT_FOUND_BY_NAME, dto.getRoleName()));
        }
        throw new BusinessException(MSG_ROLE_REQUIRED);
    }

    /**
     * Hospital is required unless role is global (ROLE_SUPER_ADMIN).
     */
    private Hospital resolveHospital(UserRoleHospitalAssignmentRequestDTO dto, Role role) {
        return resolveHospitalHumanAware(dto, role);
    }

    private Hospital resolveHospitalHumanAware(UserRoleHospitalAssignmentRequestDTO dto, Role role) {
        if (dto.getHospitalId() != null) {
            return hospitalRepository.findById(dto.getHospitalId()).orElseThrow(() ->
                new ResourceNotFoundException(MSG_HOSPITAL_NOT_FOUND, dto.getHospitalId()));
        }
        // Try code then name
        if (dto.getHospitalCode() != null && !dto.getHospitalCode().isBlank()) {
            return hospitalRepository.findByCodeIgnoreCase(dto.getHospitalCode().trim())
                .orElseThrow(() -> new ResourceNotFoundException(MSG_HOSPITAL_NOT_FOUND, dto.getHospitalCode()));
        }
        if (dto.getHospitalName() != null && !dto.getHospitalName().isBlank()) {
            return hospitalRepository.findByNameIgnoreCase(dto.getHospitalName().trim())
                .orElseThrow(() -> new ResourceNotFoundException(MSG_HOSPITAL_NOT_FOUND, dto.getHospitalName()));
        }
        final String roleCode = getRoleCode(role);
        // Super Admin and Patient can have global (null-hospital) assignments
        if (isRoleCode(roleCode, ROLE_SUPER_ADMIN) || isRoleCode(roleCode, ROLE_PATIENT)) {
            return null; // global assignment — patients can exist system-wide
        }

        // All other staff/admin roles require a hospital
        throw new BusinessException("hospital.required");
    }

    private void checkActiveDoctorConflict(UserRoleHospitalAssignmentRequestDTO dto,
                                           User user, Role role, Hospital hospital, Locale locale) {
        final boolean requestedActive = Boolean.TRUE.equals(dto.getActive());
        final String roleCode = getRoleCode(role);

        if (requestedActive && isRoleCode(roleCode, ROLE_DOCTOR) && hospital != null) {
            boolean exists = assignmentRepository.existsByUserIdAndHospitalIdAndRoleIdAndActiveTrue(
                user.getId(), hospital.getId(), role.getId());
            if (exists) {
                throw new ConflictException(
                    messageSource.getMessage(MSG_ASSIGNMENT_DOCTOR_CONFLICT,
                        null,
                        DEFAULT_DOCTOR_CONFLICT_MESSAGE,
                        locale));
            }
        }
    }

    private void checkExistingAssignment(User user, Role role, Hospital hospital, Locale locale) {
        boolean alreadyAssigned = (hospital == null)
            ? assignmentRepository.existsByUserIdAndRoleIdAndHospitalIsNull(user.getId(), role.getId())
            : assignmentRepository.existsByUserIdAndHospitalIdAndRoleId(user.getId(), hospital.getId(), role.getId());

        if (alreadyAssigned) {
            // Assignments are retired, not deleted, so the tuple can be taken by
            // an inactive row (a removed user's, or one deactivated). Say so:
            // the answer is to reactivate that row, not to create a second one.
            if (existingIsInactive(user, role, hospital)) {
                throw new ConflictException(
                    messageSource.getMessage(MSG_ASSIGNMENT_CONFLICT_INACTIVE, null,
                        DEFAULT_ROLE_ASSIGNED_INACTIVE, locale));
            }
            log.info("⚠️ Role '{}' already assigned to user '{}' for hospital '{}'.",
                getRoleCode(role),
                user.getId(),
                hospital != null ? hospital.getName() : GLOBAL_SCOPE);
            throw new ConflictException(
                messageSource.getMessage(MSG_ASSIGNMENT_CONFLICT, null,
                    DEFAULT_ROLE_ALREADY_ASSIGNED, locale));
        }
    }

    private boolean existingIsInactive(User user, Role role, Hospital hospital) {
        Optional<UserRoleHospitalAssignment> existing = (hospital == null)
            ? assignmentRepository.findByUserIdAndRoleIdAndHospitalIsNull(user.getId(), role.getId())
            : assignmentRepository.findByUserIdAndHospitalIdAndRoleId(user.getId(), hospital.getId(), role.getId());
        return existing.map(a -> Boolean.FALSE.equals(a.getActive())).orElse(false);
    }

    private Set<UUID> collectTargetHospitalIds(UserRoleAssignmentMultiRequestDTO request) {
        Set<UUID> hospitalIds = new LinkedHashSet<>();
        if (request.getHospitalIds() != null) {
            hospitalIds.addAll(request.getHospitalIds());
        }
        if (request.getOrganizationIds() != null) {
            for (UUID organizationId : request.getOrganizationIds()) {
                Organization organization = organizationRepository.findByIdWithHospitals(organizationId)
                    .orElseThrow(() -> new ResourceNotFoundException(MSG_ORGANIZATION_NOT_FOUND, organizationId));
                organization.getHospitals().stream()
                    // A role assigned "to an organisation" lands at its
                    // hospitals only, never at a provider facility (AC-11).
                    .filter(ClinicalHospitals::isClinical)
                    .map(Hospital::getId)
                    .filter(Objects::nonNull)
                    .forEach(hospitalIds::add);
            }
        }
        return hospitalIds;
    }

    private UserRoleHospitalAssignmentRequestDTO buildSingleAssignmentRequest(UserRoleAssignmentMultiRequestDTO request,
                                                                             UUID hospitalId) {
        return UserRoleHospitalAssignmentRequestDTO.builder()
            .userId(request.getUserId())
            .userIdentifier(request.getUserIdentifier())
            .roleId(request.getRoleId())
            .roleName(request.getRoleName())
            .hospitalId(hospitalId)
            .active(request.getActive())
            .startDate(request.getStartDate())
            .build();
    }

    private BulkImportOutcome handleBulkImportRow(int rowNumber,
                                                  String[] tokens,
                                                  Map<String, Integer> headerIndex,
                                                  UserRoleAssignmentBulkImportRequestDTO options) {
        try {
            UserRoleHospitalAssignmentRequestDTO request = buildRequestFromCsvRow(tokens, headerIndex, options);
            UserRoleHospitalAssignment assignment = createAssignment(request, LocaleContextHolder.getLocale(), options.isSendNotifications(), true);

            UserRoleAssignmentBulkImportResultDTO result = UserRoleAssignmentBulkImportResultDTO.builder()
                .rowNumber(rowNumber)
                .identifier(resolveRowIdentifier(request))
                .success(true)
                .message(messageSource.getMessage("assignment.import.created", null, LocaleContextHolder.getLocale()))
                .assignmentId(assignment.getId())
                .assignmentCode(assignment.getAssignmentCode())
                .hospitalId(assignment.getHospital() != null ? assignment.getHospital().getId() : null)
                .roleCode(assignment.getRole() != null ? getRoleCode(assignment.getRole()) : null)
                .profileCompletionUrl(profileCompletionUrl(assignment))
                .build();

            return BulkImportOutcome.created(result);
        } catch (ConflictException conflict) {
            if (!options.isSkipConflicts()) {
                throw conflict;
            }
            return BulkImportOutcome.skipped(buildFailureResult(rowNumber, tokens, headerIndex, conflict.getMessage()));
        } catch (AccessDeniedException denied) {
            // A row the caller may not grant fails on its own, nothing saved
            // for it; the rest of the file still imports. Only a
            // ClientSafeAccessDeniedException carries a sentence written for
            // the caller; any other refusal (UserAccountAccess's internal
            // "Access denied") is answered in the request's language, as
            // GlobalExceptionHandler does for a whole request (QA D671).
            String message = denied instanceof com.example.hms.exception.ClientSafeAccessDeniedException
                ? denied.getMessage()
                : messageSource.getMessage("error.access.denied", null, "Access denied", LocaleContextHolder.getLocale());
            return BulkImportOutcome.failed(buildFailureResult(rowNumber, tokens, headerIndex, message));
        } catch (BusinessException | ResourceNotFoundException ex) {
            return BulkImportOutcome.failed(buildFailureResult(rowNumber, tokens, headerIndex, ex.getMessage()));
        }
    }

    private UserRoleAssignmentBulkImportResultDTO buildFailureResult(int rowNumber,
                                                                     String[] tokens,
                                                                     Map<String, Integer> headerIndex,
                                                                     String message) {
        return UserRoleAssignmentBulkImportResultDTO.builder()
            .rowNumber(rowNumber)
            .identifier(extractIdentifier(tokens, headerIndex))
            .success(false)
            .message(message)
            .build();
    }

    private UserRoleHospitalAssignmentRequestDTO buildRequestFromCsvRow(String[] tokens,
                                                                        Map<String, Integer> headerIndex,
                                                                        UserRoleAssignmentBulkImportRequestDTO options) {
        UserRoleHospitalAssignmentRequestDTO.UserRoleHospitalAssignmentRequestDTOBuilder builder = UserRoleHospitalAssignmentRequestDTO.builder();
    applyUserColumns(builder, tokens, headerIndex);
        applyRoleColumns(builder, tokens, headerIndex, options);
        applyHospitalColumns(builder, tokens, headerIndex, options);
        applyOptionalColumns(builder, tokens, headerIndex, options);
        return builder.build();
    }

    private void applyUserColumns(UserRoleHospitalAssignmentRequestDTO.UserRoleHospitalAssignmentRequestDTOBuilder builder,
                                  String[] tokens,
                                  Map<String, Integer> headerIndex) {
        UUID userId = parseUuid(getColumnValue(tokens, headerIndex, "user_id", "userid"));
        String userIdentifier = getColumnValue(tokens, headerIndex, "user_identifier", "username", "email", "phone", "identifier");
        if (userId != null) {
            builder.userId(userId);
            return;
        }
        if (userIdentifier != null && !userIdentifier.isBlank()) {
            builder.userIdentifier(userIdentifier);
            return;
        }
        throw new BusinessException(DEFAULT_ROW_MISSING_USER);
    }

    private void applyRoleColumns(UserRoleHospitalAssignmentRequestDTO.UserRoleHospitalAssignmentRequestDTOBuilder builder,
                                  String[] tokens,
                                  Map<String, Integer> headerIndex,
                                  UserRoleAssignmentBulkImportRequestDTO options) {
        UUID roleId = parseUuid(getColumnValue(tokens, headerIndex, "role_id", "roleid"));
        String roleName = getColumnValue(tokens, headerIndex, "role_name", "rolename", "role_code");
        if (roleId == null && (roleName == null || roleName.isBlank())) {
            if (options.getDefaultRoleId() != null) {
                roleId = options.getDefaultRoleId();
            } else if (options.getDefaultRoleName() != null && !options.getDefaultRoleName().isBlank()) {
                roleName = options.getDefaultRoleName();
            }
        }
        if (roleId != null) {
            builder.roleId(roleId);
            return;
        }
        if (roleName != null && !roleName.isBlank()) {
            builder.roleName(roleName);
            return;
        }
        throw new BusinessException(DEFAULT_ROW_MISSING_ROLE);
    }

    private void applyHospitalColumns(UserRoleHospitalAssignmentRequestDTO.UserRoleHospitalAssignmentRequestDTOBuilder builder,
                                      String[] tokens,
                                      Map<String, Integer> headerIndex,
                                      UserRoleAssignmentBulkImportRequestDTO options) {
        UUID hospitalId = parseUuid(getColumnValue(tokens, headerIndex, "hospital_id", "hospitalid"));
        if (hospitalId == null) {
            hospitalId = options.getDefaultHospitalId();
        }
        if (hospitalId != null) {
            builder.hospitalId(hospitalId);
        }

        String hospitalCode = getColumnValue(tokens, headerIndex, "hospital_code", "hospitalcode", "facility_code");
        if (hospitalCode != null) {
            builder.hospitalCode(hospitalCode);
        }

        String hospitalName = getColumnValue(tokens, headerIndex, "hospital_name", "hospitalname", "facility_name");
        if (hospitalName != null) {
            builder.hospitalName(hospitalName);
        }
    }

    private void applyOptionalColumns(UserRoleHospitalAssignmentRequestDTO.UserRoleHospitalAssignmentRequestDTOBuilder builder,
                                      String[] tokens,
                                      Map<String, Integer> headerIndex,
                                      UserRoleAssignmentBulkImportRequestDTO options) {
        Boolean active = parseBoolean(getColumnValue(tokens, headerIndex, FIELD_ACTIVE, "is_active"), options.getDefaultActive());
        if (active != null) {
            builder.active(active);
        }

        LocalDate startDate = parseStartDate(getColumnValue(tokens, headerIndex, "start_date", "startdate", "effective_date"));
        if (startDate != null) {
            builder.startDate(startDate);
        }

    }

    private Map<String, Integer> buildHeaderIndex(String[] headers) {
        Map<String, Integer> index = new HashMap<>();
        for (int i = 0; i < headers.length; i++) {
            String header = headers[i];
            if (header != null) {
                index.put(header.trim().toLowerCase(Locale.ROOT), i);
            }
        }
        return index;
    }

    private String[] splitCsvLine(String line, String delimiter) {
        return line.split(Pattern.quote(delimiter), -1);
    }

    private String getColumnValue(String[] tokens, Map<String, Integer> headerIndex, String... keys) {
        for (String key : keys) {
            String value = extractColumnValue(tokens, headerIndex, key);
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    private String extractColumnValue(String[] tokens, Map<String, Integer> headerIndex, String key) {
        if (key == null) {
            return null;
        }
        Integer columnIndex = headerIndex.get(key.toLowerCase(Locale.ROOT));
        if (columnIndex == null || columnIndex >= tokens.length) {
            return null;
        }
        String value = tokens[columnIndex];
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isBlank() ? null : trimmed;
    }

    private UUID parseUuid(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(DEFAULT_INVALID_UUID_MESSAGE + raw);
        }
    }

    private Boolean parseBoolean(String raw, Boolean defaultValue) {
        if (raw == null || raw.isBlank()) {
            return defaultValue;
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        if (List.of("true", "1", "yes", "y").contains(normalized)) {
            return Boolean.TRUE;
        }
        if (List.of("false", "0", "no", "n").contains(normalized)) {
            return Boolean.FALSE;
        }
        throw new BusinessException(DEFAULT_INVALID_BOOLEAN_MESSAGE + raw);
    }

    private LocalDate parseStartDate(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String candidate = raw.trim();
        for (DateTimeFormatter formatter : SUPPORTED_DATE_FORMATS) {
            try {
                return LocalDate.parse(candidate, formatter);
            } catch (DateTimeParseException ignored) {
                // try next
            }
        }
        throw new BusinessException(DEFAULT_INVALID_DATE_MESSAGE + raw);
    }

    private String resolveRowIdentifier(UserRoleHospitalAssignmentRequestDTO request) {
        if (request.getUserIdentifier() != null && !request.getUserIdentifier().isBlank()) {
            return request.getUserIdentifier();
        }
        if (request.getUserId() != null) {
            return request.getUserId().toString();
        }
        return "unknown";
    }

    private String extractIdentifier(String[] tokens, Map<String, Integer> headerIndex) {
        String identifier = getColumnValue(tokens, headerIndex,
            "user_identifier", "username", "email", "phone", "identifier", "user_id", "userid");
        return identifier != null ? identifier : "unknown";
    }

    private static final class BulkImportAccumulator {
        private int processed;
        private int created;
        private int skipped;
        private int failed;

        void incrementProcessed() {
            processed++;
        }

        void applyOutcome(BulkRowStatus status) {
            if (status == null) {
                return;
            }
            switch (status) {
                case CREATED -> created++;
                case SKIPPED -> skipped++;
                case FAILED -> failed++;
            }
        }

        UserRoleAssignmentBulkImportResponseDTO toResponse(List<UserRoleAssignmentBulkImportResultDTO> results) {
            return UserRoleAssignmentBulkImportResponseDTO.builder()
                .processed(processed)
                .created(created)
                .skipped(skipped)
                .failed(failed)
                .results(results)
                .build();
        }
    }

    private enum BulkRowStatus {
        CREATED,
        SKIPPED,
        FAILED
    }

    private record BulkImportOutcome(BulkRowStatus status, UserRoleAssignmentBulkImportResultDTO result) {
        static BulkImportOutcome created(UserRoleAssignmentBulkImportResultDTO result) {
            return new BulkImportOutcome(BulkRowStatus.CREATED, result);
        }

        static BulkImportOutcome skipped(UserRoleAssignmentBulkImportResultDTO result) {
            return new BulkImportOutcome(BulkRowStatus.SKIPPED, result);
        }

        static BulkImportOutcome failed(UserRoleAssignmentBulkImportResultDTO result) {
            return new BulkImportOutcome(BulkRowStatus.FAILED, result);
        }
    }

    private void syncLegacyRole(User user, Role role) {
        try {
            if (!userRoleRepository.existsByUserIdAndRoleId(user.getId(), role.getId())) {
                UserRole userRole = new UserRole();
                userRole.setId(new UserRoleId(user.getId(), role.getId()));
                userRole.setUser(user);
                userRole.setRole(role);
                userRoleRepository.save(userRole);
                log.info("🔄 Synced legacy user_roles entry for user '{}' and role '{}'",
                    user.getId(), getRoleCode(role));
            }
        } catch (RuntimeException e) {
            // Best-effort: do not fail primary flow
            log.warn("⚠️ Legacy role sync failed for user '{}' and role '{}': {}",
                user.getId(), getRoleCode(role), e.getMessage());
        }
    }

    private String generateAssignCode(User user, Hospital hospital) {
        // The minute and a small random part reduce the collision probability. D-SMS-5: digits and
        // capitals only (AssignmentCodes), because the activation SMS carries this reference in its link.
        String rand = UUID.randomUUID().toString().replace("-", "").substring(0, 4);
        return com.example.hms.utility.AssignmentCodes.generate(hospital != null ? hospital.getCode() : null,
            GLOBAL_SCOPE, user.getFirstName(), user.getLastName(), java.time.LocalDateTime.now(), rand);
    }

    private String generateConfirmationCode() {
        return String.format("%06d", RANDOM.nextInt(1_000_000));
    }

    private String resolveDisplayName(User user, String fallback) {
        if (user == null) {
            return fallback;
        }

        String first = user.getFirstName();
        String last = user.getLastName();
        String full = ((first != null ? first.trim() : "") + " " + (last != null ? last.trim() : "")).trim();
        if (!full.isEmpty()) {
            return full;
        }

        String username = user.getUsername();
        if (username != null && !username.isBlank()) {
            return username;
        }

        String email = user.getEmail();
        if (email != null && !email.isBlank()) {
            return email;
        }

        return fallback;
    }

    private String resolveHospitalName(Hospital hospital) {
        if (hospital == null) {
            return GLOBAL_SCOPE;
        }

        if (hospital.getName() != null && !hospital.getName().isBlank()) {
            return hospital.getName();
        }

        if (hospital.getCode() != null && !hospital.getCode().isBlank()) {
            return hospital.getCode();
        }

    return GLOBAL_SCOPE;
    }

    /**
     * QA D1840: the hospital as a notification names it — its name, or null for a
     * platform-wide assignment (a super-admin's), which the templates word as
     * "across the whole platform". Never {@link #GLOBAL_SCOPE}: that is a scope
     * code, and a mail or an SMS read "assigned … at GLOBAL".
     */
    static String messageHospitalName(Hospital hospital) {
        if (hospital == null) {
            return null;
        }
        if (hospital.getName() != null && !hospital.getName().isBlank()) {
            return hospital.getName();
        }
        return hospital.getCode() != null && !hospital.getCode().isBlank() ? hospital.getCode() : null;
    }

    private String getRoleCode(Role role) {
        return role.getCode() != null && !role.getCode().isBlank()
            ? role.getCode()
            : role.getName(); // fallback
    }

    private boolean isRoleCode(String actual, String expected) {
        if (actual == null || expected == null) {
            return false;
        }

        if (expected.equalsIgnoreCase(actual)) {
            return true;
        }

        String normalizedExpected = expected;
        String normalizedActual = actual;

        if (expected.startsWith(ROLE_PREFIX)) {
            normalizedExpected = expected.substring(ROLE_PREFIX.length());
        }
        if (actual.startsWith(ROLE_PREFIX)) {
            normalizedActual = actual.substring(ROLE_PREFIX.length());
        }

        return normalizedExpected.equalsIgnoreCase(normalizedActual);
    }

    /**
     * @param withFyi     also tell the registrar and the hospital what became of the person's message
     * @param emailQueued whether the person's activation e-mail is on its way (the copies say so
     *                    when the SMS is not)
     */
    private String sendAssignmentSmsNotifications(UserRoleHospitalAssignment assignment, boolean withFyi,
                                                  boolean emailQueued) {
        try {
            Role role = assignment.getRole();
            Hospital hospital = assignment.getHospital();
            User user = assignment.getUser();

            // QA D1123: every SMS is written in the reader's language (the
            // request's: the desk's at registration, the holder's own on a
            // re-send), names the role by its label, never its code.
            Locale locale = smsLocaleFor(assignment, user);
            String confirmationCode = assignment.getConfirmationCode();
            String roleLabel = smsRoleLabel(role, locale);
            String hospitalDisplay = messageHospitalName(hospital);

            // The assignee's activation SMS goes FIRST and each FYI send is
            // isolated: a throwing registrar/hospital notification used to
            // abort the whole method before the one SMS that matters was even
            // attempted — and before any SMS outcome could be recorded.
            String failure = notifyAssigneeBySms(assignment, user, locale, roleLabel, hospitalDisplay, confirmationCode);
            if (withFyi) {
                sendActivationCopies(assignment, locale, failure, emailQueued);
            }
            return failure;
        } catch (RuntimeException e) {
            log.warn("⚠️ Failed to send SMS notifications for assignment '{}': {}", assignment.getId(), e.getClass().getSimpleName());
            return SMS_PROVIDER_REFUSED;
        }
    }

    /** The copy states that the person's message went out (the provider took the SMS, or the mail is queued). */
    private static final String COPY_SENT = "";
    /** The provider gave no answer: the SMS may or may not have left. */
    private static final String COPY_UNCONFIRMED = ".unconfirmed";
    /** Nothing went out: the registrar hands the activation over in person. */
    private static final String COPY_NOT_SENT = ".notSent";
    /** No SMS (refused, or no number), and the activation e-mail is queued: not yet sent, on its way. */
    private static final String COPY_BY_EMAIL = ".byEmail";

    /**
     * QA r117 (RT-J): the registrar's and the hospital's copies say what REALLY became of the person's
     * activation message. They used to read « sent to +226*****02 » whatever the gateway had answered, so a
     * registrar was told a message had gone that the person never received.
     *
     * @param smsFailure  what {@link #notifyAssigneeBySms} answered: null when the provider took the SMS,
     *                    on the mock channel (transport switched off: nothing leaves, the copies neither)
     *                    and when the person has no number; else why it did not go out
     * @param emailQueued whether the person's activation e-mail is on its way
     */
    private void sendActivationCopies(UserRoleHospitalAssignment assignment, Locale locale, String smsFailure,
                                      boolean emailQueued) {
        User user = assignment.getUser();
        // The secret is the assignee's alone: the copies say where it was sent (masked), never what it
        // is. The desk reads it through the audited « show » action.
        if (user == null || !hasText(assignment.getConfirmationCode())) {
            return;
        }
        String phone = ActivationDeliveryTracker.maskPhone(user.getPhoneNumber());
        String email = ActivationDeliveryTracker.maskEmail(user.getEmail());
        String outcome;
        String target;
        if (phone != null && smsFailure == null) {
            outcome = COPY_SENT;
            target = phone;
        } else if (phone != null && SmsFailureKeys.UNKNOWN_OUTCOME.equals(smsFailure)) {
            outcome = COPY_UNCONFIRMED;
            target = phone;
        } else if (emailQueued && email != null) {
            outcome = COPY_BY_EMAIL;
            target = email;
        } else {
            outcome = COPY_NOT_SENT;
            target = phone != null ? phone : email;
        }
        if (target == null) {
            return;
        }
        Hospital hospital = assignment.getHospital();
        String roleLabel = smsRoleLabel(assignment.getRole(), locale);
        String hospitalDisplay = messageHospitalName(hospital);
        // K4: the registrar's and the hospital's copies are SMS too: a patient is named by first name and
        // initial, never the full name (the role label already says « Patient(e) » and the hospital).
        String assigneeDisplay = isPatientRole(assignment)
            ? com.example.hms.utility.SmsPatientLabel.firstNameAndInitial(user.getFirstName(), user.getLastName())
            : resolveDisplayName(user, user.getEmail());
        sendFyiSmsQuietly(assignment.getId(), "Registrar", () ->
            notifyRegistrarBySms(assignment.getRegisteredBy(), locale, roleLabel, assigneeDisplay, hospitalDisplay,
                outcome, target));
        sendFyiSmsQuietly(assignment.getId(), "Hospital", () ->
            notifyHospitalBySms(hospital, locale, assigneeDisplay, roleLabel, outcome, target));
    }

    private static final String SMS_PROVIDER_REFUSED = "phoneVerification.providerRefused";

    /** The SMS languages the bundles carry; anything else reads French, the house default. */
    private static final Set<String> SMS_LANGUAGES = Set.of("fr", "en", "es");

    static Locale smsLocale() {
        // LocaleContextHolder never answers null (it falls back to the JVM default).
        String language = LocaleContextHolder.getLocale().getLanguage();
        return SMS_LANGUAGES.contains(language) ? Locale.forLanguageTag(language) : Locale.FRENCH;
    }

    /**
     * A patient's activation SMS is in the language they stated, else the
     * request's; a staff member's in the request's (staff state none).
     */
    private Locale smsLocaleFor(UserRoleHospitalAssignment assignment, User user) {
        Locale fallback = smsLocale();
        if (patientLocaleResolver == null || user == null || user.getId() == null || !isPatientRole(assignment)) {
            return fallback;
        }
        return patientLocaleResolver.resolve(patientRepository.findByUserId(user.getId()).orElse(null), fallback);
    }

    private boolean isPatientRole(UserRoleHospitalAssignment assignment) {
        return assignment.getRole() != null
            && stripRolePrefix(ROLE_PATIENT).equalsIgnoreCase(stripRolePrefix(getRoleCode(assignment.getRole())));
    }

    /**
     * The role as its reader names it ({@code email.role.label.NURSE} =
     * "Infirmier(ère)"), the same labels as the activation e-mail. An unknown
     * role reads as a humanised code ("Lab Manager"), never {@code ROLE_X}.
     */
    private String smsRoleLabel(Role role, Locale locale) {
        String code = role != null ? getRoleCode(role) : null;
        if (code == null || code.isBlank()) {
            return "";
        }
        String bare = stripRolePrefix(code);
        String humanised = Arrays.stream(bare.split("_"))
            .filter(word -> !word.isEmpty())
            .map(word -> word.charAt(0) + word.substring(1).toLowerCase(Locale.ROOT))
            .collect(Collectors.joining(" "));
        return messageSource.getMessage("email.role.label." + bare, null, humanised, locale);
    }

    /** One SMS sentence from the notification bundle; a missing key reads as the key, never null. */
    private String smsText(String key, Locale locale, Object... args) {
        String text = messageSource.getMessage(key, args, key, locale);
        return text == null ? key : text.strip();
    }

    /**
     * FYI messages are couriers of convenience: a failure is logged, never
     * propagated, so it can neither abort the assignee's activation SMS nor
     * pollute the delivery report.
     */
    private void sendFyiSmsQuietly(UUID assignmentId, String audience, Runnable send) {
        try {
            send.run();
        } catch (RuntimeException e) {
            log.warn("⚠️ {} FYI SMS failed for assignment '{}': {}", audience, assignmentId, e.getClass().getSimpleName());
        }
    }

    /**
     * The registrar's copy: who was registered, and whether the activation went out ({@code outcome}, one of
     * the COPY_* suffixes) and where ({@code sentTo}, masked). Never the activation secret itself.
     */
    private void notifyRegistrarBySms(User registrar,
                                      Locale locale,
                                      String roleLabel,
                                      String assigneeDisplay,
                                      String hospitalDisplay,
                                      String outcome,
                                      String sentTo) {
        if (registrar == null) {
            return;
        }
        String phone = registrar.getPhoneNumber();
        if (phone == null || phone.isBlank()) {
            return;
        }
        sendSmsSilently(phone, hospitalDisplay == null
            ? smsText("sms.activation.registrar.platform" + outcome, locale, assigneeDisplay, roleLabel, sentTo)
            : smsText("sms.activation.registrar" + outcome, locale, assigneeDisplay, roleLabel, hospitalDisplay, sentTo));
    }

    /** The hospital's copy, on its main number: as the registrar's, the same outcome, nothing secret. */
    private void notifyHospitalBySms(Hospital hospital,
                                     Locale locale,
                                     String assigneeDisplay,
                                     String roleLabel,
                                     String outcome,
                                     String sentTo) {
        if (hospital == null) {
            return;
        }
        String phone = hospital.getPhoneNumber();
        if (phone == null || phone.isBlank()) {
            return;
        }
        sendSmsSilently(phone, smsText("sms.activation.hospital" + outcome, locale,
            assigneeDisplay, roleLabel, sentTo));
    }

    /**
     * The person's own activation SMS, the only one that carries the code.
     *
     * @return null when the provider accepted the SMS, and also when there was nothing to refuse: the
     *         person has no number, or SMS is on the mock channel (the message is only logged). Else
     *         the key of the reason it did not go out ({@code SmsFailureKeys.UNKNOWN_OUTCOME} when the
     *         provider gave no usable answer and the SMS may have left).
     */
    private String notifyAssigneeBySms(UserRoleHospitalAssignment assignment,
                                     User user,
                                     Locale locale,
                                     String roleLabel,
                                     String hospitalDisplay,
                                     String confirmationCode) {
        if (user == null) {
            return null;
        }
        String phone = user.getPhoneNumber();
        if (phone == null || phone.isBlank()) {
            recordActivationDelivery(assignment, NotificationDeliveryStatusDTO.CHANNEL_SMS,
                NotificationDeliveryStatusDTO.OUTCOME_NO_CONTACT, null, null);
            return null;
        }
        if (confirmationCode == null || confirmationCode.isBlank()) {
            log.warn("⚠️ Confirmation code missing for assignment '{}'; skipping SMS confirmation message to user", assignment.getId());
            recordActivationDelivery(assignment, NotificationDeliveryStatusDTO.CHANNEL_SMS,
                NotificationDeliveryStatusDTO.OUTCOME_FAILED,
                ActivationDeliveryTracker.maskPhone(phone), "confirmation code missing",
                ActivationDeliveryLedger.REASON_CODE_MISSING);
            return SMS_PROVIDER_REFUSED;
        }
        String message = activationSmsText(assignment, locale, roleLabel, hospitalDisplay, confirmationCode);
        // Own try/catch: this is the one SMS the ACTIVATION depends on, so
        // its outcome must not be lumped in with the registrar/hospital FYI
        // messages the outer catch covers.
        try {
            SmsService.SmsSendReceipt accepted = smsService.sendTracked(phone, message);
            boolean real = smsService.deliversRealSms() && accepted != null;
            recordActivationDelivery(assignment, NotificationDeliveryStatusDTO.CHANNEL_SMS,
                real ? NotificationDeliveryStatusDTO.OUTCOME_SENT
                     : NotificationDeliveryStatusDTO.OUTCOME_MOCKED,
                ActivationDeliveryTracker.maskPhone(phone),
                real ? null : "SMS transport disabled — mock channel only logs");
            if (real) {
                assignment.setActivationSmsAcceptedAt(LocalDateTime.now(ZoneId.systemDefault()));
                trackActivationSms(assignment, phone, accepted);
                return null;
            }
            return smsService.deliversRealSms() ? "users.recovery.smsUnavailable" : null;
        } catch (com.example.hms.service.integration.SmsRecipientNotAllowedException ex) {
            // QA D1842: a dev/uat allowlist refusal is not a transport failure —
            // nothing is broken and a retry would be refused again. The number
            // must be put on SMS_RECIPIENT_ALLOWLIST, or the code given in person.
            log.info("ℹ️ Activation SMS for assignment '{}' not sent: recipient not on this environment's SMS allowlist",
                assignment.getId());
            recordActivationDelivery(assignment, NotificationDeliveryStatusDTO.CHANNEL_SMS,
                NotificationDeliveryStatusDTO.OUTCOME_RECIPIENT_NOT_ALLOWED,
                ActivationDeliveryTracker.maskPhone(phone), DETAIL_SMS_RECIPIENT_NOT_ALLOWED);
            return SmsRecipientAllowlist.KEY_NOT_ALLOWLISTED;
        } catch (NotificationTransportUnavailableException ex) {
            // "No transport" is not "the send failed" — the registrar's next
            // move is to have an operator finish the SMS configuration, not
            // to retry the same registration.
            log.warn("⚠️ SMS transport unavailable for assignment '{}': {}", assignment.getId(), ex.getClass().getSimpleName());
            recordActivationDelivery(assignment, NotificationDeliveryStatusDTO.CHANNEL_SMS,
                NotificationDeliveryStatusDTO.OUTCOME_NOT_CONFIGURED,
                ActivationDeliveryTracker.maskPhone(phone), DETAIL_SEE_SERVER_LOGS,
                SmsFailureKeys.reason(ex, null));
            return SmsFailureKeys.reason(ex, "users.recovery.smsUnavailable");
        } catch (RuntimeException ex) {
            log.warn("⚠️ Failed to send confirmation SMS for assignment '{}': {}", assignment.getId(), ex.getClass().getSimpleName());
            String reason = SmsFailureKeys.reason(ex, SMS_PROVIDER_REFUSED);
            if (SmsFailureKeys.UNKNOWN_OUTCOME.equals(reason)) {
                assignment.setActivationSmsAcceptedAt(LocalDateTime.now(ZoneId.systemDefault()));
                recordActivationDelivery(assignment, NotificationDeliveryStatusDTO.CHANNEL_SMS,
                NotificationDeliveryStatusDTO.OUTCOME_UNKNOWN,
                    ActivationDeliveryTracker.maskPhone(phone),
                    com.example.hms.utility.MessageUtil.resolve(SmsFailureKeys.UNKNOWN_OUTCOME));
                return reason;
            }
            // detail is a FIXED string: exception messages can embed the raw
            // recipient (validateAddresses does exactly that for email) and
            // this DTO leaves the server. The transport error stays in logs.
            recordActivationDelivery(assignment, NotificationDeliveryStatusDTO.CHANNEL_SMS,
                NotificationDeliveryStatusDTO.OUTCOME_FAILED,
                ActivationDeliveryTracker.maskPhone(phone), DETAIL_SEE_SERVER_LOGS, reason);
            return reason;
        }
    }

    /**
     * QA D4712: « SENT » means the provider accepted the message, not that it
     * arrived. The accepted message is tracked so its delivery receipts reach
     * the desk's « Compte portail » card. Ids only (this may run after commit,
     * with no persistence context), and never at the expense of the send.
     */
    private void trackActivationSms(UserRoleHospitalAssignment assignment, String phone,
                                    SmsService.SmsSendReceipt accepted) {
        if (smsDeliveryReceipts == null) {
            return;
        }
        try {
            Hospital hospital = assignment.getHospital();
            smsDeliveryReceipts.recordAccepted(accepted.provider(), accepted.messageId(),
                com.example.hms.model.platform.SmsDeliveryReceipt.PURPOSE_ACTIVATION,
                hospital != null ? hospital.getId() : null, assignment.getId(),
                ActivationDeliveryTracker.maskPhone(phone));
        } catch (RuntimeException ex) {
            log.warn("⚠️ Activation SMS for assignment '{}' sent but not tracked: {}", assignment.getId(),
                ex.getClass().getSimpleName());
        }
    }

    /**
     * QA D1123: the activation SMS a phone-only holder can act on — the
     * one-time code and the link to the page that takes it, in their language.
     * The link carries only the assignment reference; the code is the one
     * secret in the message (no temporary password, ever).
     */
    String activationSmsText(UserRoleHospitalAssignment assignment, Locale locale,
                             String roleLabel, String hospitalDisplay, String confirmationCode) {
        String link = profileCompletionUrl(assignment);
        String linkText = link != null ? link : "";
        if (isPatientRole(assignment)) {
            String where = hospitalDisplay != null
                ? hospitalDisplay : smsText("email.role.assignment.fallback.hospital", locale);
            return smsText("sms.activation.patient", locale, where, confirmationCode, linkText);
        }
        // QA D1840: a platform-wide assignment has no hospital to name.
        return hospitalDisplay == null
            ? smsText("sms.activation.staff.platform", locale, roleLabel, confirmationCode, linkText)
            : smsText("sms.activation.staff", locale, roleLabel, hospitalDisplay, confirmationCode, linkText);
    }

    private static String stripRolePrefix(String code) {
        if (code == null) {
            return "";
        }
        String upper = code.trim().toUpperCase(Locale.ROOT);
        return upper.startsWith(ROLE_PREFIX) ? upper.substring(ROLE_PREFIX.length()) : upper;
    }

    private void sendSmsSilently(String phoneNumber, String message) {
        if (phoneNumber == null || phoneNumber.isBlank() || message == null || message.isBlank()) {
            return;
        }
        smsService.send(phoneNumber, message);
    }

    /**
     * One-time credentials of an email-less (phone-first) account. QA D1123:
     * they are NEVER sent by SMS (a temporary password in an SMS sits on the
     * handset and in carrier logs). The activation SMS carries the one-time
     * code and the link; the page that takes the code shows the sign-in
     * details once (verifyAssignmentByCode). Only the no-phone case is
     * reported: QA D1061, a dependant registered under a guardian's number,
     * whose registration response carries the credentials instead.
     */
    private void reportCredentialsRoute(User user) {
        // Only a never-used account is owed sign-in details at all.
        if (!owesFirstPassword(user)) {
            return;
        }
        if (user.getPhoneNumber() == null || user.getPhoneNumber().isBlank()) {
            recordDelivery(NotificationDeliveryStatusDTO.CHANNEL_SMS,
                NotificationDeliveryStatusDTO.PURPOSE_CREDENTIALS,
                NotificationDeliveryStatusDTO.OUTCOME_NO_CONTACT, null, null);
        }
    }

    /** @return true when the activation e-mail was queued for sending, false when none is on its way */
    private boolean sendAssignmentEmailNotification(UserRoleHospitalAssignment assignment) {
        try {
            User user = assignment.getUser();
            if (user == null) {
                return false;
            }

            String email = user.getEmail();
            if (email == null || email.isBlank()) {
                // Phone-first patients have no email: the activation SMS
                // (sendAssignmentSmsNotifications) carries the code and the
                // link; the sign-in details are shown once the code is typed.
                // NO_CONTACT is informational, not a warning — the portal
                // only alerts on FAILED / NOT_CONFIGURED / MOCKED.
                recordActivationDelivery(assignment, NotificationDeliveryStatusDTO.CHANNEL_EMAIL,
                NotificationDeliveryStatusDTO.OUTCOME_NO_CONTACT, null, null);
                reportCredentialsRoute(user);
                return false;
            }

            String confirmationCode = assignment.getConfirmationCode();
            if (confirmationCode == null || confirmationCode.isBlank()) {
                log.warn("⚠️ Confirmation code missing for assignment '{}'; skipping email notification", assignment.getId());
                recordActivationDelivery(assignment, NotificationDeliveryStatusDTO.CHANNEL_EMAIL,
                NotificationDeliveryStatusDTO.OUTCOME_FAILED,
                    ActivationDeliveryTracker.maskEmail(email), "confirmation code missing",
                    ActivationDeliveryLedger.REASON_CODE_MISSING);
                return false;
            }

            String userDisplayName = resolveDisplayName(user, email);
            String roleDisplay = assignment.getRole() != null ? getRoleCode(assignment.getRole()) : null;
            String hospitalDisplay = messageHospitalName(assignment.getHospital());
            String completionUrl = profileCompletionUrl(assignment);

            emailService.sendRoleAssignmentConfirmationEmail(
                email,
                userDisplayName,
                roleDisplay,
                hospitalDisplay,
                confirmationCode,
                assignment.getAssignmentCode(),
                completionUrl,
                owesFirstPassword(user)
            );
            // QUEUED: the mail is in the outbox, not yet at the SMTP server.
            recordActivationDelivery(assignment, NotificationDeliveryStatusDTO.CHANNEL_EMAIL,
                NotificationDeliveryStatusDTO.OUTCOME_QUEUED,
                ActivationDeliveryTracker.maskEmail(email), null);
            return true;
        } catch (RuntimeException ex) {
            // The class only: a mail exception's message can carry the recipient's address.
            log.warn("⚠️ Failed to send assignment confirmation email for assignment '{}': {}", assignment.getId(),
                ex.getClass().getSimpleName());
            User assignee = assignment.getUser();
            // Fixed detail — see the SMS catch above for why getMessage() is
            // banned from this DTO.
            boolean configured = emailService.deliversRealEmail();
            recordActivationDelivery(assignment, NotificationDeliveryStatusDTO.CHANNEL_EMAIL,
                configured
                    ? NotificationDeliveryStatusDTO.OUTCOME_FAILED
                    : NotificationDeliveryStatusDTO.OUTCOME_NOT_CONFIGURED,
                ActivationDeliveryTracker.maskEmail(assignee != null ? assignee.getEmail() : null),
                configured ? DETAIL_SEE_SERVER_LOGS : DETAIL_MAIL_NOT_CONFIGURED);
            return false;
        }
    }

    private static final String DETAIL_SEE_SERVER_LOGS =
        "send failed — transport error in server logs";
    private static final String DETAIL_SMS_RECIPIENT_NOT_ALLOWED =
        "recipient not on this environment's SMS allowlist (SMS_RECIPIENT_ALLOWLIST)";
    private static final String DETAIL_MAIL_NOT_CONFIGURED =
        "mail transport not configured on this deployment";

    /**
     * An ACTIVATION outcome: reported to the registrar ({@link #recordDelivery}) AND kept for the
     * administrator (V716, R112-K3-02), so the assignments list shows it later.
     */
    private void recordActivationDelivery(UserRoleHospitalAssignment assignment, String channel, String outcome,
                                          String target, String detail) {
        recordActivationDelivery(assignment, channel, outcome, target, detail, null);
    }

    /** @param failureKey the SMS failure key or ledger reason when known, else null */
    private void recordActivationDelivery(UserRoleHospitalAssignment assignment, String channel, String outcome,
                                          String target, String detail, String failureKey) {
        recordDelivery(channel, NotificationDeliveryStatusDTO.PURPOSE_ACTIVATION, outcome, target, detail);
        if (activationDeliveryLedger == null || assignment == null || assignment.getId() == null) {
            return;
        }
        try {
            Hospital hospital = assignment.getHospital();
            User holder = assignment.getUser();
            activationDeliveryLedger.record(assignment.getId(), hospital != null ? hospital.getId() : null,
                holder != null ? holder.getId() : null, channel, outcome, failureKey, target);
        } catch (RuntimeException ex) {
            // Never at the expense of the send, and never the contact in a log.
            log.warn("⚠️ Activation delivery for assignment '{}' not recorded: {}", assignment.getId(),
                ex.getClass().getSimpleName());
        }
    }

    /**
     * The code reached the person another way (shown in person) or was entered: the invitation's
     * delivery problems no longer need the administrator (R112-K3-02). Joins the caller's transaction.
     */
    private void resolveActivationDeliveries(UUID assignmentId, String resolution) {
        if (activationDeliveryLedger != null) {
            activationDeliveryLedger.resolve(assignmentId, resolution);
        }
    }

    /** Shorthand for {@link ActivationDeliveryTracker#report} — no-op unless a controller armed collection. */
    private void recordDelivery(String channel, String purpose, String outcome, String target, String detail) {
        ActivationDeliveryTracker.report(NotificationDeliveryStatusDTO.builder()
            .channel(channel)
            .purpose(purpose)
            .outcome(outcome)
            .target(target)
            .detail(detail)
            .build());
    }

    private void recordAssignmentAudit(UserRoleHospitalAssignment assignment) {
        try {
            User registrar = assignment.getRegisteredBy();
            if (registrar == null) {
                log.debug("Skipping audit log for assignment '{}' because registrar is null", assignment.getId());
                return;
            }

            User assignee = assignment.getUser();
            Role role = assignment.getRole();
            Hospital hospital = assignment.getHospital();

            Map<String, Object> details = new HashMap<>();
            details.put(DETAIL_ASSIGNMENT_CODE, assignment.getAssignmentCode());
            if (assignment.getConfirmationSentAt() != null) {
                details.put("confirmationSentAt", assignment.getConfirmationSentAt());
            }
            details.put("confirmationChannels", List.of("SMS", "EMAIL"));
            details.put("assignedRole", role != null ? getRoleCode(role) : UNKNOWN_ROLE);
            if (assignee != null) {
                details.put("assigneeId", assignee.getId());
            }

            String roleDisplay = role != null ? getRoleCode(role) : UNKNOWN_ROLE;
            // The row refers to the account; the reader's screen shows the name.
            String assigneeRef = assignee != null ? AuditSubjectRef.USER : UNKNOWN_USER;

            AuditEventRequestDTO auditEvent = AuditEventRequestDTO.builder()
                .userId(registrar.getId())
                .assignmentId(assignment.getId())
                .userName(resolveDisplayName(registrar, null))
                // QA D773: no roleName. It is the ACTOR's role column; the
                // granted role used to land there, so a hospital admin's grant
                // read as done "as Patient(e)". The audit service files the
                // row under the registrar's own role at this hospital; the
                // granted role is in the details and the description.
                .hospitalName(resolveHospitalName(hospital))
                // QA D521: assignmentId is the ASSIGNEE's row, which the audit
                // service drops for the registrar; anchor on the registrar's
                // own assignment at this hospital instead.
                .hospitalId(hospital != null ? hospital.getId() : null)
                .subjectUserId(assignee != null ? assignee.getId() : null)
                .resourceName(assigneeRef)
                .resourceId(assignment.getId() != null ? assignment.getId().toString() : null)
                .entityType(AUDIT_ENTITY_ASSIGNMENT)
                .eventType(AuditEventType.ROLE_ASSIGNED)
                .eventDescription(String.format("Assigned role '%s' to %s", roleDisplay, assigneeRef))
                .status(AuditStatus.SUCCESS)
                .details(details)
                .build();

            auditEventLogService.logEvent(auditEvent);
        } catch (RuntimeException ex) {
            log.warn("⚠️ Failed to record audit log for assignment '{}': {}", assignment.getId(), ex.getMessage());
        }
    }

    private void recordAssignmentConfirmationAudit(UserRoleHospitalAssignment assignment, User actor) {
        try {
            Map<String, Object> details = new HashMap<>();
            details.put(DETAIL_ASSIGNMENT_CODE, assignment.getAssignmentCode());
            // QA r65 D2772: never the confirmation code. Spent or not, it is a
            // credential value, and the audit search returned it.
            details.put("confirmedAt", assignment.getConfirmationVerifiedAt());
            details.put("confirmationChannel", "PORTAL");
            if (assignment.getRole() != null) {
                details.put("assignedRole", getRoleCode(assignment.getRole()));
            }

            User assignee = assignment.getUser();
            Role role = assignment.getRole();

            // The row refers to the account; the reader's screen shows the name.
            String assigneeRef = assignee != null ? AuditSubjectRef.USER : UNKNOWN_USER;
            String roleDisplay = role != null ? getRoleCode(role) : UNKNOWN_ROLE;

            AuditEventRequestDTO auditEvent = AuditEventRequestDTO.builder()
                .userId(actor != null ? actor.getId() : null)
                .assignmentId(assignment.getId())
                .userName(resolveDisplayName(actor, null))
                // QA D773: the actor's role is resolved by the audit service,
                // never the confirmed role (which is in the details).
                .hospitalName(resolveHospitalName(assignment.getHospital()))
                .hospitalId(assignment.getHospital() != null ? assignment.getHospital().getId() : null)
                .subjectUserId(assignee != null ? assignee.getId() : null)
                .resourceName(assigneeRef)
                .resourceId(assignment.getId() != null ? assignment.getId().toString() : null)
                .entityType(AUDIT_ENTITY_ASSIGNMENT)
                .eventType(AuditEventType.ASSIGNMENT_CONFIRMED)
                .eventDescription(String.format("Confirmed assignment '%s' for %s", roleDisplay, assigneeRef))
                .status(AuditStatus.SUCCESS)
                .details(details)
                .build();

            auditEventLogService.logEvent(auditEvent);
        } catch (RuntimeException ex) {
            log.warn("⚠️ Failed to record assignment confirmation audit for assignment '{}': {}", assignment.getId(), ex.getMessage());
        }
    }

    /**
     * QA D941: the welcome page read the seeded English role description in a
     * French session. A seeded role reads {@code role.description.<CODE>} in
     * the caller's language; a role an administrator created keeps its own text.
     */
    private String localizedRoleDescription(Role role) {
        if (role == null) {
            return null;
        }
        String code = getRoleCode(role);
        if (code == null || code.isBlank()) {
            return role.getDescription();
        }
        String normalized = code.trim().toUpperCase(Locale.ROOT);
        String key = "role.description." + (normalized.startsWith(ROLE_PREFIX) ? normalized : ROLE_PREFIX + normalized);
        // A description an administrator rewrote is theirs; only the seeded text is translated.
        String seeded = messageSource.getMessage(key, null, null, Locale.ENGLISH);
        if (seeded == null || (role.getDescription() != null && !role.getDescription().trim().equals(seeded.trim()))) {
            return role.getDescription();
        }
        return messageSource.getMessage(key, null, role.getDescription(), LocaleContextHolder.getLocale());
    }

    /** QA D941: each checklist line in the caller's language, the English line when a key is missing. */
    private List<String> localizedProfileChecklist(Role role) {
        String owner = checklistKey(role);
        List<String> english = buildRoleProfileChecklist(role);
        Locale locale = LocaleContextHolder.getLocale();
        List<String> out = new java.util.ArrayList<>(english.size());
        for (int i = 0; i < english.size(); i++) {
            out.add(messageSource.getMessage("onboarding.checklist." + owner + "." + (i + 1), null, english.get(i), locale));
        }
        return out;
    }

    /** The checklist's key: the role code it is listed under (with or without ROLE_), else DEFAULT. */
    private String checklistKey(Role role) {
        String code = role != null ? getRoleCode(role) : null;
        if (code == null || code.isBlank()) {
            return DEFAULT_CHECKLIST_KEY;
        }
        String normalized = code.trim().toUpperCase(Locale.ROOT);
        if (ROLE_PROFILE_CHECKLISTS.containsKey(normalized)) {
            return normalized;
        }
        String prefixed = normalized.startsWith(ROLE_PREFIX) ? normalized : ROLE_PREFIX + normalized;
        return ROLE_PROFILE_CHECKLISTS.containsKey(prefixed) ? prefixed : DEFAULT_CHECKLIST_KEY;
    }

    private List<String> buildRoleProfileChecklist(Role role) {
        String key = checklistKey(role);
        return DEFAULT_CHECKLIST_KEY.equals(key) ? DEFAULT_PROFILE_CHECKLIST : ROLE_PROFILE_CHECKLISTS.get(key);
    }

    @Override
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public void sendNotifications(UUID assignmentId) {
        deliverPendingInvitation(assignmentId, false);
    }

    @Override
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public void sendNotifications(UUID assignmentId, boolean emailCoveredByWelcome) {
        deliverPendingInvitation(assignmentId, emailCoveredByWelcome);
    }

    private void deliverPendingInvitation(UUID assignmentId, boolean emailCoveredByWelcome) {
        assignmentRepository.lockActivationDelivery(assignmentId);
        UserRoleHospitalAssignment assignment = assignmentRepository.findById(assignmentId)
            .orElseThrow(() -> assignmentNotFound(assignmentId));
        // QA D789: the AFTER_COMMIT send and the public re-send land here. A
        // hospital closed in between gets no invitation: nothing is sent, and
        // there is no caller to answer, so no throw either.
        if (atClosedHospital(assignment)) {
            log.info("📭 Assignment '{}' is at a closed hospital; no invitation sent", assignment.getId());
            return;
        }
        // A concurrent resend can finish before the original after-commit listener acquires the lock.
        LocalDateTime accepted = assignment.getActivationSmsAcceptedAt();
        if (accepted != null && assignment.getConfirmationSentAt() != null
                && !accepted.isBefore(assignment.getConfirmationSentAt())) {
            return;
        }
        // The welcome mail carries the code only when this assignment has both
        // the confirmation code and the assignment code it reads
        // (UserServiceImpl.welcomeRoles lists it); without
        // them it points at this mail, so this mail must still go out.
        boolean welcomeHasTheCode = hasText(assignment.getConfirmationCode())
            && hasText(assignment.getAssignmentCode());
        if (emailCoveredByWelcome && welcomeHasTheCode) {
            // A brand-new staff account gets ONE mail: the welcome mail
            // (UserServiceImpl) already carries this code, link and sign-in
            // details and records its own delivery outcome.
            log.info("📧 Assignment '{}' e-mail covered by the welcome mail; SMS only", assignment.getId());
            // QA r117: by now the welcome mail's own after-commit step has run. It is a transaction
            // synchronization's afterCommit(); this method is reached from an AFTER_COMMIT event
            // listener, which Spring runs in afterCompletion(), after every afterCommit(). What became
            // of the mail is therefore already in the delivery ledger (written in its own, committed
            // transaction), and the copies say « by e-mail » only when it was really queued.
            sendAssignmentSmsNotifications(assignment, true, welcomeMailQueued(assignment.getId()));
            return;
        }
        notifyAssignee(assignment);
    }

    /**
     * Whether the welcome mail that carries this invitation's code was accepted into the outbox,
     * as the registration recorded it (UserServiceImpl.recordWelcomeActivationDelivery). No row,
     * or no ledger, is « not queued »: a copy never promises a mail nobody recorded. Ids and stored
     * outcomes only. The read is best effort, in its own read-only transaction (IsolatedReads): when
     * it fails, the copies say « not sent » and the person's SMS still goes out, instead of the whole
     * step failing with the read. Without the helper (hand-built tests) it is read directly.
     */
    private boolean welcomeMailQueued(UUID assignmentId) {
        if (activationDeliveryLedger == null || assignmentId == null) {
            return false;
        }
        List<com.example.hms.payload.dto.ActivationDeliveryStateDTO> rows = new ArrayList<>();
        if (isolatedReads != null) {
            isolatedReads.attempt("welcome mail outcome", () -> rows.addAll(
                activationDeliveryLedger.latestFor(Set.of(assignmentId)).getOrDefault(assignmentId, List.of())));
        } else {
            rows.addAll(activationDeliveryLedger.latestFor(Set.of(assignmentId)).getOrDefault(assignmentId, List.of()));
        }
        for (com.example.hms.payload.dto.ActivationDeliveryStateDTO row : rows) {
            if (NotificationDeliveryStatusDTO.CHANNEL_EMAIL.equals(row.getChannel())) {
                return ActivationDeliveryState.OUTCOME_QUEUED.equals(row.getOutcome())
                    || ActivationDeliveryState.OUTCOME_SENT.equals(row.getOutcome());
            }
        }
        return false;
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    @Override
    public boolean resendPendingActivationCode(UUID assignmentId, java.time.Duration cooldown) {
        LocalDateTime now = LocalDateTime.now(ZoneId.systemDefault());
        // QA D789: the public re-send (/auth/resend-verification) neither
        // rotates nor sends the code of an invitation to a closed hospital:
        // the claim refuses the row in the database, and sendNotifications
        // refuses it again. The endpoint answers the same neutral text either way.
        int claimed = assignmentRepository.claimActivationResend(
            assignmentId, generateConfirmationCode(), now, now.minus(cooldown),
            FacilityAssignmentGuard.CLOSED_STATES);
        if (claimed == 0) {
            return false;
        }
        // The claim stands even when the delivery fails: the cooldown is what
        // keeps this public endpoint from flooding a number.
        try {
            // The public claim already holds the row lock in this transaction.
            deliverPendingInvitation(assignmentId, false);
        } catch (RuntimeException e) {
            log.warn("Activation re-send failed for assignment {}: {}", assignmentId, e.getClass().getSimpleName());
        }
        return true;
    }

    /** Once a send may have reached the provider, its code remains valid even when the desk receives a warning. */
    private static final class UnconfirmedSmsDelivery extends BusinessException {
        private static final long serialVersionUID = 1L;

        private UnconfirmedSmsDelivery() {
            super(SmsFailureKeys.UNKNOWN_OUTCOME);
        }
    }

    private void deliverActivationResend(UserRoleHospitalAssignment assignment, boolean withFyi) {
        // The copies wait for both outcomes. A refused re-send sends none: it is rolled back, and the
        // caller reads the reason on screen.
        String reason = sendAssignmentSmsNotifications(assignment, false, false);
        boolean uncertain = SmsFailureKeys.UNKNOWN_OUTCOME.equals(reason);
        if (reason != null && !uncertain) {
            throw new BusinessException(reason);
        }
        boolean emailQueued = sendAssignmentEmailNotification(assignment);
        if (withFyi) {
            try {
                sendActivationCopies(assignment, smsLocaleFor(assignment, assignment.getUser()), reason, emailQueued);
            } catch (RuntimeException e) {
                log.warn("⚠️ Activation copies failed for assignment '{}': {}", assignment.getId(),
                    e.getClass().getSimpleName());
            }
        }
        if (uncertain) {
            throw new UnconfirmedSmsDelivery();
        }
    }

    @Override
    @Transactional(noRollbackFor = UnconfirmedSmsDelivery.class)
    public void resendNotifications(UUID assignmentId) {
        UserRoleHospitalAssignment assignment = findReinvitable(assignmentId);
        // QA D789 re-test: POST /assignments/{id}/resend-notification for a row
        // at an archived hospital queued an EMAIL and an SMS activation (200).
        // It is the same re-invitation as regenerate-code: the same 409.
        FacilityAssignmentGuard.requireOpenForAssignment(assignment.getHospital());
        // QA r22 (setup observation): an assignment already verified has no
        // activation left to send; re-sending it mailed and texted a live
        // account its activation code again (200). Same answer as the public
        // re-send, whose claim skips an active row: refused, 409, localized.
        if (assignment.getConfirmationVerifiedAt() != null) {
            throw new com.example.hms.exception.ConflictException("assignment.resend.alreadyVerified");
        }
        // QA D4804: and no code re-sent for a child under 13.
        requireOwnAccountAge(assignment);
        LocalDateTime now = LocalDateTime.now(ZoneId.systemDefault());
        if (assignmentRepository.claimDeskActivationResend(assignmentId, generateConfirmationCode(), now,
                now.minus(DESK_RESEND_COOLDOWN), FacilityAssignmentGuard.CLOSED_STATES) == 0) {
            if (Boolean.TRUE.equals(assignment.getActive())) {
                throw new com.example.hms.exception.ConflictException("assignment.resend.alreadyActive");
            }
            throw new BusinessException("assignment.patientInvitation.resendTooSoon", DESK_RESEND_COOLDOWN.toMinutes());
        }
        deliverActivationResend(findReinvitable(assignmentId), true);
    }

    /**
     * QA D789: the row's hospital is closed ({@link FacilityAssignmentGuard#isClosed}),
     * so it takes no invitation, re-invitation or activation. A global row
     * (no hospital) is never at a closed one.
     */
    private static boolean atClosedHospital(UserRoleHospitalAssignment assignment) {
        Hospital hospital = assignment.getHospital();
        return hospital != null && FacilityAssignmentGuard.isClosed(hospital.getLifecycleState());
    }

    /**
     * The assignee's invitation link, the one place it is built. QA D789: a
     * row at a closed hospital has none; the link leads to an activation the
     * hospital no longer takes.
     */
    private String profileCompletionUrl(UserRoleHospitalAssignment assignment) {
        return atClosedHospital(assignment) ? null
            : assignmentLinkService.buildProfileCompletionUrl(assignment.getAssignmentCode());
    }

    /** The registrar's confirmation link, held to the same rule. */
    private String assignerConfirmationUrl(UserRoleHospitalAssignment assignment) {
        return atClosedHospital(assignment) ? null
            : assignmentLinkService.buildAssignerConfirmationUrl(assignment.getAssignmentCode());
    }

    private void notifyAssignee(UserRoleHospitalAssignment assignment) {
        log.info("📧 Sending notifications for assignment '{}'", assignment.getId());
        boolean emailQueued = sendAssignmentEmailNotification(assignment);
        sendAssignmentSmsNotifications(assignment, true, emailQueued);
    }

    @Override
    public List<AssignmentMinimalDTO> getMinimalAssignments() {
        return assignmentRepository.findAll()
            .stream()
            .map(assignment -> {
                User user = assignment.getUser();
                Role role = assignment.getRole();
                Hospital hospital = assignment.getHospital();

                String displayName = resolveUserDisplayName(user) + " - " + resolveRoleDisplayName(role);
                String description = (hospital != null && StringUtils.hasText(hospital.getName()))
                    ? hospital.getName()
                    : messageSource.getMessage("assignment.scope.global", null, LocaleContextHolder.getLocale());
                
                return AssignmentMinimalDTO.builder()
                    .id(assignment.getId())
                    .displayName(displayName)
                    .description(description)
                    .build();
            })
            .toList();
    }

    private String resolveUserDisplayName(User user) {
        if (user == null) {
            return "Unknown User";
        }

        String firstName = user.getFirstName() != null ? user.getFirstName().strip() : "";
        String lastName = user.getLastName() != null ? user.getLastName().strip() : "";

        if (StringUtils.hasText(firstName) && StringUtils.hasText(lastName)) {
            return firstName + " " + lastName;
        }

        if (StringUtils.hasText(firstName)) {
            return firstName;
        }

        if (StringUtils.hasText(lastName)) {
            return lastName;
        }

        if (StringUtils.hasText(user.getEmail())) {
            return user.getEmail();
        }

        return "Unknown User";
    }

    private String resolveRoleDisplayName(Role role) {
        if (role == null || !StringUtils.hasText(role.getName())) {
            return "Unassigned Role";
        }
        return role.getName();
    }
}

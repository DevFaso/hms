package com.example.hms.service;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.enums.PhoneOtpPurpose;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ConflictException;
import com.example.hms.exception.NotificationTransportUnavailableException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.Hospital;
import com.example.hms.model.Role;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.payload.dto.ExistingAccountChallengeResponseDTO;
import com.example.hms.payload.dto.ExistingAccountPatientRequestDTO;
import com.example.hms.payload.dto.PatientRequestDTO;
import com.example.hms.payload.dto.PatientResponseDTO;
import com.example.hms.payload.dto.UserRoleHospitalAssignmentRequestDTO;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.RoleRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.security.tenant.TenantOwnership;
import com.example.hms.service.support.AccountIdentifierLookup;
import com.example.hms.service.support.DeskAccountLookupThrottle;
import com.example.hms.utility.MessageUtil;
import com.example.hms.utility.PhoneNumbers;
import com.example.hms.utility.TransactionCallbacks;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Validator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import com.example.hms.exception.ClientSafeAccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * QA D4806 (r82): one person who is staff at hospital B and a patient at hospital A, with one account. The desk at A
 * registers the patient record on the person's existing account, in an explicit "link an existing account" step:
 * <ol>
 *   <li>the desk names the account (username, e-mail or phone number) and a code is sent to the account's own
 *       phone ({@link #sendCode});</li>
 *   <li>the person reads the code back ({@code POST /patients/phone-verification/confirm});</li>
 *   <li>the desk checks the identity document in person and registers the record ({@link #register}): the account
 *       gets a PATIENT role at A, the record is created at A on that account, and the link is audited.</li>
 * </ol>
 * The account-link rules stay those of {@link PatientAccountLinkGuard} (#1392), with the one exception it names for
 * this path. The separation #1387 and #1392 enforce then holds: at A the person acts only as a patient, at B only as
 * staff.
 *
 * <p>Every account that cannot be linked this way (unknown, switched off, the desk's own, a patient-only account,
 * staff here, a super-admin, already a patient record's login, no phone, a phone no code can be sent to) answers
 * with the one {@link PatientAccountLinkGuard#EXISTING_NOT_LINKABLE_KEY} refusal, and no code is sent for it. The
 * code is bound to this step: sent for {@link PhoneOtpPurpose#EXISTING_ACCOUNT_LINK} by this desk user at this
 * hospital, usable once and only for {@link PhoneVerificationService#BOUND_CHALLENGE_MAX_AGE_MINUTES} minutes.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ExistingAccountPatientRegistrationService {

    static final String FIELD_CODE = "phoneVerificationId";
    static final String MSG_LIMIT_REACHED = "phoneVerification.limitReached";
    private static final String STEP_CODE = "EXISTING_ACCOUNT_CODE";
    private static final String STEP_LINK = "EXISTING_ACCOUNT_LINK";
    private static final String ROLE_PATIENT = "ROLE_PATIENT";

    private final AccountIdentifierLookup accountLookup;
    private final PatientAccountLinkGuard accountLinkGuard;
    private final PhoneVerificationService phoneVerificationService;
    private final DeskAccountLookupThrottle lookupThrottle;
    private final PatientService patientService;
    private final UserRoleHospitalAssignmentService assignmentService;
    private final UserRoleHospitalAssignmentRepository assignmentRepository;
    private final RoleRepository roleRepository;
    private final HospitalRepository hospitalRepository;
    private final AuditEventLogService auditEventLogService;
    private final Validator validator;

    /** Sends a confirmation code to the phone of the account {@code identifier} names. */
    @Transactional
    public ExistingAccountChallengeResponseDTO sendCode(String identifier, UUID actorUserId) {
        UUID hospitalId = requireActingHospital();
        // Before any account is looked up: a desk that used up its codes or its refusals gets one answer, whatever
        // it names.
        if (lookupThrottle.blocked(actorUserId) || phoneVerificationService.sendCapReached(actorUserId)) {
            lookupThrottle.auditLimited(actorUserId, hospitalId, STEP_CODE);
            throw new BusinessException(MSG_LIMIT_REACHED);
        }
        User account = findLinkableAccount(identifier, hospitalId, actorUserId).orElse(null);
        if (account == null) {
            lookupThrottle.recordRefusal(actorUserId, hospitalId, STEP_CODE,
                DeskAccountLookupThrottle.REASON_NO_ELIGIBLE_ACCOUNT);
            throw notLinkable();
        }
        PhoneVerificationService.ChallengeView view;
        try {
            view = phoneVerificationService.requestVerification(account.getPhoneNumber(), actorUserId, hospitalId,
                PhoneOtpPurpose.EXISTING_ACCOUNT_LINK, null);
        } catch (BusinessException | NotificationTransportUnavailableException notSent) {
            // No code could go out (the phone's shape or country, a code just sent to it, the gateway): answered as
            // any other account.
            lookupThrottle.recordRefusal(actorUserId, hospitalId, STEP_CODE,
                DeskAccountLookupThrottle.REASON_CODE_NOT_SENT);
            throw notLinkable();
        }
        return new ExistingAccountChallengeResponseDTO(view.challengeId(), view.maskedPhone(), view.expiresAt(), view.deliveryMessage());
    }

    /** Registers the patient record at the acting hospital on the confirmed existing account. */
    @Transactional
    public PatientResponseDTO register(ExistingAccountPatientRequestDTO request, UUID actorUserId, Locale locale) {
        UUID hospitalId = requireActingHospital();
        if (lookupThrottle.blocked(actorUserId)) {
            lookupThrottle.auditLimited(actorUserId, hospitalId, STEP_LINK);
            throw new BusinessException(MSG_LIMIT_REACHED);
        }
        // The code went to the account's own phone: reading it back shows the person holds the account. An account
        // no code could be sent to answers as a code not read back.
        User account = findLinkableAccount(request.getIdentifier(), hospitalId, actorUserId)
            .filter(found -> phoneVerificationService.consumeBoundChallenge(request.getPhoneVerificationId(),
                found.getPhoneNumber(), PhoneOtpPurpose.EXISTING_ACCOUNT_LINK, actorUserId, hospitalId, null))
            .orElse(null);
        if (account == null) {
            lookupThrottle.recordRefusal(actorUserId, hospitalId, STEP_LINK,
                DeskAccountLookupThrottle.REASON_CODE_NOT_CONFIRMED);
            // A state of the step, not a value of the form: answered 409 on the code field.
            throw new ConflictException(FIELD_CODE + ":linkedAccount.codeNotConfirmed");
        }

        PatientRequestDTO patient = request.getPatient();
        patient.setUserId(account.getId());
        patient.setHospitalId(hospitalId);
        Set<ConstraintViolation<PatientRequestDTO>> violations = validator.validate(patient,
            jakarta.validation.groups.Default.class, PatientRequestDTO.HomeContacts.class);
        if (!violations.isEmpty()) {
            throw new ConstraintViolationException(violations);
        }
        UUID assignmentId = givePatientRoleHere(account, hospitalId);
        PatientResponseDTO created = patientService.createPatientOnConfirmedStaffAccount(patient, locale);

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("patientId", String.valueOf(created.getId()));
        details.put("accountUserId", account.getId().toString());
        details.put("patientAssignmentId", String.valueOf(assignmentId));
        details.put("documentType", request.getDocumentType().name());
        details.put("codeConfirmed", true);
        AuditEventRequestDTO event = AuditEventRequestDTO.builder()
            .eventType(AuditEventType.EXISTING_ACCOUNT_LINKED_TO_PATIENT)
            .status(AuditStatus.SUCCESS)
            .userId(actorUserId)
            .patientId(created.getId())
            .hospitalId(hospitalId)
            .entityType("PATIENT")
            .resourceId(String.valueOf(created.getId()))
            .eventDescription("Patient record registered on an existing staff account of another hospital")
            .details(details)
            .build();
        TransactionCallbacks.afterCommit(() -> {
            try {
                auditEventLogService.logEvent(event);
            } catch (RuntimeException ex) {
                log.warn("[existing-account] audit not written for patient {}: {}", created.getId(),
                    ex.getClass().getSimpleName());
            }
        });
        log.info("[existing-account] patient {} registered on an existing account at hospital {}", created.getId(),
            hospitalId);
        return created;
    }

    // ── The checks ──────────────────────────────────────────────────────────

    private static UUID requireActingHospital() {
        UUID hospitalId = TenantOwnership.actingHospitalIdOrNullForGlobal();
        if (hospitalId == null) {
            throw new ClientSafeAccessDeniedException(MessageUtil.resolveOrRaw("linkedAccount.hospitalRequired"));
        }
        return hospitalId;
    }

    /**
     * The account the desk names, if this path may link it: active, not the desk's own, with a phone to send the
     * code to, and a staff account of another hospital only with no patient record yet. Every other answers with the
     * one refusal.
     */
    private Optional<User> findLinkableAccount(String identifier, UUID hospitalId, UUID actorUserId) {
        return accountLookup.find(identifier, callingCodeOf(hospitalId))
            .filter(user -> user.isActive() && !user.isDeleted())
            .filter(user -> !user.getId().equals(actorUserId))
            .filter(user -> user.getPhoneNumber() != null && !user.getPhoneNumber().isBlank())
            .filter(user -> isLinkableHere(user, hospitalId));
    }

    private boolean isLinkableHere(User account, UUID hospitalId) {
        try {
            accountLinkGuard.requireLinkableExistingStaffAccount(account, hospitalId);
            return true;
        } catch (ConflictException notLinkable) {
            return false;
        }
    }

    private static ConflictException notLinkable() {
        return new ConflictException(PatientAccountLinkGuard.EXISTING_NOT_LINKABLE_KEY);
    }

    /**
     * The account's PATIENT role at this hospital, switched on at once: the account is active and the code the
     * person read back proves they hold it, which is what an activation proves.
     */
    private UUID givePatientRoleHere(User account, UUID hospitalId) {
        Role patientRole = roleRepository.findByCode(ROLE_PATIENT)
            .orElseThrow(() -> new ResourceNotFoundException("role.notFound"));
        Optional<UserRoleHospitalAssignment> existing = assignmentRepository
            .findByUserIdAndHospitalIdAndRoleId(account.getId(), hospitalId, patientRole.getId());
        if (existing.isEmpty()) {
            assignmentService.assignRoleOnAccountCreation(UserRoleHospitalAssignmentRequestDTO.builder()
                .userId(account.getId())
                .roleId(patientRole.getId())
                .hospitalId(hospitalId)
                .noInvitation(true)
                .build());
        }
        // Read back by its owner, its hospital and its role: the row is this account's PATIENT role here.
        UserRoleHospitalAssignment assignment = existing
            .or(() -> assignmentRepository.findByUserIdAndHospitalIdAndRoleId(account.getId(), hospitalId,
                patientRole.getId()))
            .orElseThrow(() -> new ResourceNotFoundException("assignment.notFound"));
        if (!Boolean.TRUE.equals(assignment.getActive())) {
            assignment.setActive(true);
            assignmentRepository.save(assignment);
        }
        return assignment.getId();
    }

    private String callingCodeOf(UUID hospitalId) {
        String country = hospitalRepository.findById(hospitalId).map(Hospital::getCountry).orElse(null);
        return PhoneNumbers.callingCodeForCountry(country);
    }
}

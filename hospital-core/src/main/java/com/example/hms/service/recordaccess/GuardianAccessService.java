package com.example.hms.service.recordaccess;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.enums.GuardianRelationship;
import com.example.hms.enums.PhoneOtpPurpose;
import com.example.hms.enums.ProxyStatus;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ConflictException;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientProxy;
import com.example.hms.model.PatientRecordSharingOptOut;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.payload.dto.recordaccess.GuardianAccessGrantRequestDTO;
import com.example.hms.payload.dto.recordaccess.GuardianAccessOverviewDTO;
import com.example.hms.payload.dto.recordaccess.GuardianAccessRefusalRequestDTO;
import com.example.hms.payload.dto.recordaccess.GuardianAccessWithdrawalDTO;
import com.example.hms.payload.dto.recordaccess.GuardianHolderCodeRequestDTO;
import com.example.hms.payload.dto.recordaccess.GuardianHolderCodeResponseDTO;
import com.example.hms.payload.dto.recordaccess.GuardianSharingReopenRequestDTO;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.PatientHospitalRegistrationRepository;
import com.example.hms.repository.PatientProxyRepository;
import com.example.hms.repository.PatientRecordSharingOptOutRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.security.EffectiveRoles;
import com.example.hms.security.tenant.TenantOwnership;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.service.PhoneVerificationService;
import com.example.hms.service.clinicalrules.ClinicalRuleSetKey;
import com.example.hms.service.clinicalrules.ProvisionalRule;
import com.example.hms.exception.NotificationTransportUnavailableException;
import com.example.hms.service.support.AccountIdentifierLookup;
import com.example.hms.service.support.DeskAccountLookupThrottle;
import com.example.hms.utility.ActivationDeliveryTracker;
import com.example.hms.utility.MessageUtil;
import com.example.hms.utility.PhoneNumbers;
import com.example.hms.utility.TransactionCallbacks;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import com.example.hms.exception.ClientSafeAccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * QA D4803 (r82), PROVISIONAL rule {@link ClinicalRuleSetKey#MINOR_PORTAL_RIGHTS} (2026-11-28.2): the desk path the
 * minors' refusal messages point to. A hospital admin or the desk (receptionist), at the hospital the minor is
 * registered at, after an in-person check:
 * <ul>
 *   <li>gives a parent or the legal guardian who holds an adult patient-portal account family access to the
 *       minor's record: a code goes to that account's own phone ({@link #sendHolderCode}, the desk sees only the
 *       masked number), the person reads it back, and only then is the grant written ({@link #grant}) with the
 *       relationship (father, mother, legal guardian), the document checked (type and reference, no image) and who
 *       checked it: the grant is a verified parent's or guardian's;</li>
 *   <li>records a refusal when the check fails (audited, nothing granted);</li>
 *   <li>withdraws a family access to the minor's record, with a reason;</li>
 *   <li>switches the minor's cross-hospital sharing back on with the parent or guardian present, and from 15 the
 *       patient present and agreeing; an opt-out an administrator recorded is ended by an administrator only.</li>
 * </ul>
 *
 * <p>Giving an access, and re-opening sharing, are acts of the minor's home organisation: a hospital of another
 * organisation the minor is also registered at reads the overview and may withdraw an access, nothing more
 * ({@code PatientOrganisationBoundary}).
 *
 * <p>The desk cannot use this to identify people: an account that cannot receive access (unknown, switched off, no
 * patient role, no phone, under 18 or of no known age, the patient's own, the desk user's own) answers with the one
 * {@code guardianAccess.holderNotEligible} refusal and no code is sent; the holder of an access is shown by a masked
 * phone, never a name or a username. A staff colleague who is also a parent receives access through the same code.
 *
 * <p>Access management only: nothing here reads or returns clinical content, so the desk (which reads no clinical
 * notes) can use it. What the parent then reads is decided by {@link ProxyRecordFilter} as for every family access:
 * the restricted categories are never shown to a parent automatically, and the grant lapses at 18
 * ({@link MinorPortalRights#lapsedAtMajority}). An adult's access stays the adult's own decision: this path is for
 * a patient under 18 only.
 */
@Service
@RequiredArgsConstructor
@Slf4j
@ProvisionalRule(ClinicalRuleSetKey.MINOR_PORTAL_RIGHTS)
public class GuardianAccessService {

    /** A desk grant opens what a patient's own « ALL » grant opens; restricted categories stay with the filter. */
    static final String DESK_GRANT_PERMISSIONS = "ALL";
    static final String ENTITY_PROXY = "PATIENT_PROXY";
    static final String MSG_HOLDER_NOT_ELIGIBLE = "guardianAccess.holderNotEligible";
    private static final String MSG_PATIENT_NOT_FOUND = "patient.notFound";
    private static final String MSG_GRANT_NOT_FOUND = "proxyGrant.notFound";
    private static final String MSG_ALREADY_GRANTED = "guardianAccess.alreadyGranted";
    private static final String HOLDER_FIELD = "holderIdentifier";
    private static final String CODE_FIELD = "phoneVerificationId";
    private static final String CO_APPROVAL_FIELD = "minorCoApproved";
    private static final String ROLE_PREFIX = "ROLE_";
    static final String MSG_LIMIT_REACHED = "phoneVerification.limitReached";
    private static final String MSG_CODE_NOT_CONFIRMED = "guardianAccess.codeNotConfirmed";
    private static final String STEP_CODE = "GUARDIAN_ACCESS_CODE";
    private static final String STEP_GRANT = "GUARDIAN_ACCESS_GRANT";
    /** The roles whose opt-out only an administrator ends (codes read with or without the ROLE_ prefix). */
    private static final Set<String> ADMINISTRATOR_ROLES = Set.of("HOSPITAL_ADMIN", "SUPER_ADMIN");
    /** The characters of a document reference the overview shows. */
    private static final int REFERENCE_ENDING = 4;

    private final PatientRepository patientRepository;
    private final PatientHospitalRegistrationRepository registrationRepository;
    private final PatientProxyRepository patientProxyRepository;
    private final PatientRecordSharingOptOutRepository optOutRepository;
    private final UserRoleHospitalAssignmentRepository assignmentRepository;
    private final HospitalRepository hospitalRepository;
    private final AccountIdentifierLookup accountLookup;
    private final PhoneVerificationService phoneVerificationService;
    private final DeskAccountLookupThrottle lookupThrottle;
    private final RecordSharingOptOutService optOutService;
    private final MinorPortalRightsGuard minorPortalRights;
    private final AuditEventLogService auditEventLogService;
    private final Clock clock;
    /** Whose record it is; set by the application, and by the tests that build the service by hand. */
    private com.example.hms.service.support.PatientOrganisationBoundary organisationBoundary;

    @org.springframework.beans.factory.annotation.Autowired
    void setOrganisationBoundary(com.example.hms.service.support.PatientOrganisationBoundary organisationBoundary) {
        this.organisationBoundary = organisationBoundary;
    }

    /** The minor's family accesses and sharing state, as the desk manages them. */
    @Transactional(readOnly = true)
    public GuardianAccessOverviewDTO overview(UUID patientId) {
        UUID hospitalId = requireActingHospital();
        return overviewOf(requirePatientInTenant(patientId, hospitalId), hospitalId);
    }

    /**
     * Sends a code to the phone of the parent's or guardian's own account, before access is given. The desk sees the
     * masked number and the relationship it recorded, never who holds the account.
     *
     * @param actorIsHospitalAdmin a hospital admin may act on a restricted chart; the desk may not
     */
    @Transactional
    public GuardianHolderCodeResponseDTO sendHolderCode(UUID patientId, GuardianHolderCodeRequestDTO request,
                                                        UUID actorUserId, boolean actorIsHospitalAdmin) {
        UUID hospitalId = requireActingHospital();
        Patient patient = requirePatientOfThisOrganisation(patientId, hospitalId);
        requireMinor(patient);
        if (restrictedForTheDesk(patient, actorIsHospitalAdmin)) {
            throw new ClientSafeAccessDeniedException(MessageUtil.resolveOrRaw("guardianAccess.restrictedChart"));
        }
        // Before any account is looked up: a desk that used up its codes or its refusals gets one answer, whatever
        // it names.
        if (lookupThrottle.blocked(actorUserId) || phoneVerificationService.sendCapReached(actorUserId)) {
            lookupThrottle.auditLimited(actorUserId, hospitalId, STEP_CODE);
            throw new BusinessException(MSG_LIMIT_REACHED);
        }
        User holder = findEligibleHolder(request.holderIdentifier(), patient, hospitalId, actorUserId)
            .orElse(null);
        if (holder == null) {
            lookupThrottle.recordRefusal(actorUserId, hospitalId, STEP_CODE,
                DeskAccountLookupThrottle.REASON_NO_ELIGIBLE_ACCOUNT);
            throw holderNotEligible();
        }
        if (holdsVerifiedGrant(patient, holder)) {
            // Answered as any account that cannot receive this access: the overview already lists the grant.
            throw holderNotEligible();
        }
        PhoneVerificationService.ChallengeView view;
        try {
            view = phoneVerificationService.requestVerification(holder.getPhoneNumber(), actorUserId, hospitalId,
                PhoneOtpPurpose.GUARDIAN_ACCESS_GRANT, patient.getId());
        } catch (BusinessException | NotificationTransportUnavailableException notSent) {
            // No code could go out (the phone's shape or country, a code just sent to it, the gateway): answered as
            // any account that cannot receive this access.
            lookupThrottle.recordRefusal(actorUserId, hospitalId, STEP_CODE,
                DeskAccountLookupThrottle.REASON_CODE_NOT_SENT);
            throw holderNotEligible();
        }
        return new GuardianHolderCodeResponseDTO(view.challengeId(), view.maskedPhone(), request.relationship(),
            view.expiresAt());
    }

    /**
     * Gives the parent or guardian named by {@code request.holderIdentifier()} access to the minor's record, once the
     * code {@link #sendHolderCode} sent to that account's phone was read back, for this step, from this desk.
     *
     * @param actorIsHospitalAdmin a hospital admin may act on a restricted chart; the desk may not
     */
    @Transactional
    public GuardianAccessOverviewDTO grant(UUID patientId, GuardianAccessGrantRequestDTO request, UUID actorUserId,
                                           boolean actorIsHospitalAdmin) {
        UUID hospitalId = requireActingHospital();
        Patient patient = requirePatientOfThisOrganisation(patientId, hospitalId);
        requireMinor(patient);
        if (restrictedForTheDesk(patient, actorIsHospitalAdmin)) {
            throw new ClientSafeAccessDeniedException(MessageUtil.resolveOrRaw("guardianAccess.restrictedChart"));
        }
        if (lookupThrottle.blocked(actorUserId)) {
            lookupThrottle.auditLimited(actorUserId, hospitalId, STEP_GRANT);
            throw new BusinessException(MSG_LIMIT_REACHED);
        }
        // One desk grant of this minor at a time: two desks giving the same access leave one row.
        patientRepository.lockByIdUnscoped(patient.getId());
        // The code went to the account's own phone, about this minor: reading it back shows the person at the desk
        // holds the account. An account no code could be sent to answers as a code not read back.
        User holder = findEligibleHolder(request.holderIdentifier(), patient, hospitalId, actorUserId)
            .filter(found -> phoneVerificationService.consumeBoundChallenge(request.phoneVerificationId(),
                found.getPhoneNumber(), PhoneOtpPurpose.GUARDIAN_ACCESS_GRANT, actorUserId, hospitalId,
                patient.getId()))
            .orElse(null);
        if (holder == null) {
            lookupThrottle.recordRefusal(actorUserId, hospitalId, STEP_GRANT,
                DeskAccountLookupThrottle.REASON_CODE_NOT_CONFIRMED);
            throw new FieldBusinessException(CODE_FIELD, MSG_CODE_NOT_CONFIRMED);
        }

        LocalDateTime now = LocalDateTime.now(clock);
        PatientProxy grant = patientProxyRepository
            .findByGrantorPatient_IdAndProxyUser_IdAndStatus(patient.getId(), holder.getId(), ProxyStatus.ACTIVE)
            .orElse(null);
        boolean upgraded = false;
        if (grant != null && isEnded(grant, now)) {
            // An ended grant opens nothing and does not block a new one (as on the portal).
            grant.setStatus(ProxyStatus.EXPIRED);
            patientProxyRepository.saveAndFlush(grant);
            grant = null;
        }
        if (grant != null && grant.isVerifiedParentOrGuardian()) {
            throw new ConflictException(HOLDER_FIELD + ":" + MSG_ALREADY_GRANTED);
        }
        if (grant == null) {
            grant = PatientProxy.builder()
                .grantorPatient(patient)
                .proxyUser(holder)
                .status(ProxyStatus.ACTIVE)
                .permissions(DESK_GRANT_PERMISSIONS)
                .build();
        } else {
            // A grant the holder already had (given on the portal before the minors' rule): the desk verifies it.
            upgraded = true;
        }
        GuardianRelationship relationship = request.relationship();
        grant.setRelationship(relationship.asProxyRelationship());
        grant.setGuardianRelationship(relationship);
        grant.setVerificationDocumentType(request.documentType());
        grant.setVerificationDocumentReference(request.documentReference().trim());
        grant.setRelationshipVerifiedAt(now);
        grant.setRelationshipVerifiedByUserId(actorUserId);
        grant.setGrantedByStaffUserId(actorUserId);
        grant.setGrantedAtHospitalId(hospitalId);
        PatientProxy saved = patientProxyRepository.save(grant);

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("grantId", String.valueOf(saved.getId()));
        details.put("proxyUserId", holder.getId().toString());
        details.put("guardianRelationship", relationship.name());
        details.put("documentType", request.documentType().name());
        details.put("ageBand", minorPortalRights.rightsOf(patient).band().name());
        details.put("verifiedExistingGrant", upgraded);
        details.put("holderCodeConfirmed", true);
        auditAfterCommit(AuditEventType.GUARDIAN_ACCESS_GRANTED, saved.getId(), patient.getId(), hospitalId,
            actorUserId, "Family access to a minor's record given at the desk to a verified parent or guardian",
            details);
        log.info("[guardian-access] grant {} given at the desk for patient {}", saved.getId(), patient.getId());
        return overviewOf(patient, hospitalId);
    }

    /** Records that staff refused the request after the in-person check. Nothing is granted; the refusal is audited. */
    @Transactional(readOnly = true)
    public void refuse(UUID patientId, GuardianAccessRefusalRequestDTO request, UUID actorUserId) {
        UUID hospitalId = requireActingHospital();
        Patient patient = requirePatientInTenant(patientId, hospitalId);
        requireMinor(patient);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("guardianRelationship", request.relationship().name());
        details.put("reason", request.reason().name());
        // Written now, in the audit service's own transaction: a refusal changes nothing else.
        try {
            auditEventLogService.logEvent(event(AuditEventType.GUARDIAN_ACCESS_REFUSED, AuditStatus.FAILURE,
                patient.getId(), patient.getId(), hospitalId, actorUserId,
                "Family access to a minor's record refused at the desk after the in-person check", details));
        } catch (RuntimeException ex) {
            log.warn("[guardian-access] refusal not audited for patient {}: {}", patient.getId(),
                ex.getClass().getSimpleName());
            throw ex;
        }
    }

    /**
     * Withdraws a family access to the minor's record, with the reason staff give.
     *
     * @param actorIsHospitalAdmin a hospital admin may act on a restricted chart; the desk may not
     */
    @Transactional
    public GuardianAccessOverviewDTO revoke(UUID patientId, UUID grantId, String reason, UUID actorUserId,
                                            boolean actorIsHospitalAdmin) {
        UUID hospitalId = requireActingHospital();
        Patient patient = requirePatientInTenant(patientId, hospitalId);
        requireMinor(patient);
        if (restrictedForTheDesk(patient, actorIsHospitalAdmin)) {
            throw new ClientSafeAccessDeniedException(MessageUtil.resolveOrRaw("guardianAccess.restrictedChartWithdraw"));
        }
        PatientProxy grant = patientProxyRepository.findById(grantId)
            .filter(found -> found.getGrantorPatient() != null && patientId.equals(found.getGrantorPatient().getId()))
            .orElseThrow(() -> new ResourceNotFoundException(MSG_GRANT_NOT_FOUND, grantId));
        if (grant.getStatus() == ProxyStatus.REVOKED) {
            throw new BusinessException("proxyGrant.alreadyRevoked");
        }
        LocalDateTime now = LocalDateTime.now(clock);
        grant.setStatus(ProxyStatus.REVOKED);
        grant.setRevokedAt(now);
        grant.setRevokedByUserId(actorUserId);
        grant.setRevocationReason(reason.trim());
        patientProxyRepository.save(grant);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("grantId", grantId.toString());
        details.put("proxyUserId", grant.getProxyUser() == null ? null : String.valueOf(grant.getProxyUser().getId()));
        details.put("relationship", String.valueOf(grant.getRelationship()));
        details.put("verifiedParentOrGuardian", grant.isVerifiedParentOrGuardian());
        auditAfterCommit(AuditEventType.GUARDIAN_ACCESS_REVOKED, grantId, patient.getId(), hospitalId, actorUserId,
            "Family access to a minor's record withdrawn at the desk", details);
        return overviewOf(patient, hospitalId);
    }

    /**
     * Switches the minor's cross-hospital sharing back on, the parent or guardian present. From 15 the patient's own
     * decision counts too: the patient is present and agrees ({@code minorCoApproved}), recorded with the parent's
     * check. An opt-out an administrator recorded (a safeguarding decision) is ended by an administrator only.
     *
     * @param actorIsHospitalAdmin a hospital admin may act on a restricted chart and end an administrator's opt-out
     */
    @Transactional
    public GuardianAccessOverviewDTO reopenSharing(UUID patientId, GuardianSharingReopenRequestDTO request,
                                                   UUID actorUserId, boolean actorIsHospitalAdmin, Locale locale) {
        UUID hospitalId = requireActingHospital();
        Patient patient = requirePatientInTenant(patientId, hospitalId);
        requireMinor(patient);
        if (restrictedForTheDesk(patient, actorIsHospitalAdmin)) {
            throw new ClientSafeAccessDeniedException(MessageUtil.resolveOrRaw("guardianAccess.restrictedChartReopen"));
        }
        PatientRecordSharingOptOut open = optOutRepository
            .findFirstByPatient_IdAndRevokedAtIsNullOrderByOptedOutAtDesc(patient.getId())
            .orElse(null);
        if (open != null && !actorIsHospitalAdmin && recordedByAdministrator(open.getRecordedByUserId())) {
            throw new ClientSafeAccessDeniedException(MessageUtil.resolveOrRaw("guardianAccess.optOutByAdmin"));
        }
        boolean coApprovalNeeded = minorPortalRights.rightsOf(patient).band() == MinorPortalRights.Band.AGE_15_17;
        if (coApprovalNeeded && !Boolean.TRUE.equals(request.minorCoApproved())) {
            throw new FieldBusinessException(CO_APPROVAL_FIELD, "guardianAccess.minorCoApproval.required");
        }
        optOutService.revokeWithGuardian(patient.getId(), actorUserId, request.relationship(), request.documentType(),
            request.documentReference(), coApprovalNeeded ? Boolean.TRUE : null, locale);
        return overviewOf(patient, hospitalId);
    }

    // ── The checks ──────────────────────────────────────────────────────────

    /** The desk acts at one hospital: a super-admin's global view has none. */
    private static UUID requireActingHospital() {
        UUID hospitalId = TenantOwnership.actingHospitalIdOrNullForGlobal();
        if (hospitalId == null) {
            throw new ClientSafeAccessDeniedException(MessageUtil.resolveOrRaw("guardianAccess.hospitalRequired"));
        }
        return hospitalId;
    }

    /**
     * A patient registered (actively) at the acting hospital; any other answers as an unknown one. The registration
     * is checked before the patient is read.
     */
    private Patient requirePatientInTenant(UUID patientId, UUID hospitalId) {
        if (patientId == null || !registrationRepository.existsByPatientIdAndHospitalId(patientId, hospitalId)
            || registrationRepository.findByPatientIdAndHospitalIdAndActiveTrue(patientId, hospitalId).isEmpty()) {
            throw new ResourceNotFoundException(MSG_PATIENT_NOT_FOUND, patientId);
        }
        return patientRepository.findByIdUnscoped(patientId)
            .orElseThrow(() -> new ResourceNotFoundException(MSG_PATIENT_NOT_FOUND, patientId));
    }

    /**
     * {@link #requirePatientInTenant}, and the acting hospital is of the patient's home organisation: giving a
     * parent or guardian access to a record is its home organisation's act. A hospital of another organisation the
     * minor is also registered at reads who holds an access and may withdraw one (which only narrows who reads the
     * record); asked to give one, it is answered as for a patient it does not know, before any account is looked
     * up and before any code is sent. Fails closed: a home the boundary does not confirm is not this hospital's.
     */
    private Patient requirePatientOfThisOrganisation(UUID patientId, UUID hospitalId) {
        Patient patient = requirePatientInTenant(patientId, hospitalId);
        if (!ofThisOrganisation(patientId, hospitalId)) {
            throw new ResourceNotFoundException(MSG_PATIENT_NOT_FOUND, patientId);
        }
        return patient;
    }

    private boolean ofThisOrganisation(UUID patientId, UUID hospitalId) {
        return organisationBoundary != null
            && !organisationBoundary.foreignAmong(Set.of(patientId), hospitalId).contains(patientId);
    }

    /** An adult gives and withdraws their own family access; this path is for a minor's. */
    private void requireMinor(Patient patient) {
        if (minorPortalRights.rightsOf(patient).band() == MinorPortalRights.Band.ADULT) {
            throw new BusinessException("guardianAccess.notMinor");
        }
    }

    /** A restricted chart is the hospital admin's: the desk neither opens it to a parent nor changes its access. */
    private static boolean restrictedForTheDesk(Patient patient, boolean actorIsHospitalAdmin) {
        return patient.isChartRestricted() && !actorIsHospitalAdmin;
    }

    /**
     * The account a minor's access may be given to, or the one refusal: an active patient-portal account with a phone
     * the code can go to, held by an adult, and neither the minor's own account nor the desk user's.
     */
    private Optional<User> findEligibleHolder(String identifier, Patient patient, UUID hospitalId,
                                              UUID actorUserId) {
        UUID minorAccountId = patient.getUser() == null ? null : patient.getUser().getId();
        return accountLookup.find(identifier, callingCodeOf(hospitalId))
            .filter(account -> !account.getId().equals(minorAccountId))
            // As the clinician's release (#1242): nobody verifies their own relationship.
            .filter(account -> !account.getId().equals(actorUserId))
            .filter(account -> account.getPhoneNumber() != null && !account.getPhoneNumber().isBlank())
            .filter(this::isPatientPortalAccount)
            .filter(this::isHeldByAnAdult);
    }

    private static FieldBusinessException holderNotEligible() {
        return new FieldBusinessException(HOLDER_FIELD, MSG_HOLDER_NOT_ELIGIBLE);
    }

    /** Active, not removed, and holding the patient role: the account opens « Accès reçus ». */
    private boolean isPatientPortalAccount(User account) {
        if (!account.isActive() || account.isDeleted()) {
            return false;
        }
        return EffectiveRoles.codes(account, assignmentRepository.findByUser(account))
            .contains(EffectiveRoles.ROLE_PATIENT);
    }

    /**
     * The account holds a patient record and none of its records is under 18. The age comes from the record (a
     * required birth date), so an account with no record, whose age nobody knows, is not taken for an adult's.
     */
    private boolean isHeldByAnAdult(User account) {
        LocalDate eighteenYearsAgo = LocalDate.now(clock).minusYears(MinorPortalRights.AGE_OF_MAJORITY);
        return !patientRepository.findIdsByUserId(account.getId()).isEmpty()
            && !patientRepository.existsByUserIdBornAfter(account.getId(), eighteenYearsAgo);
    }

    /** A holder who already has a verified access to this record is not sent a code for a second one. */
    private boolean holdsVerifiedGrant(Patient patient, User holder) {
        LocalDateTime now = LocalDateTime.now(clock);
        return patientProxyRepository
            .findByGrantorPatient_IdAndProxyUser_IdAndStatus(patient.getId(), holder.getId(), ProxyStatus.ACTIVE)
            .filter(grant -> !isEnded(grant, now))
            .filter(PatientProxy::isVerifiedParentOrGuardian)
            .isPresent();
    }

    /** The user who recorded an opt-out holds a hospital-admin or super-admin role. */
    private boolean recordedByAdministrator(UUID recordedByUserId) {
        if (recordedByUserId == null) {
            return false;
        }
        return assignmentRepository.findByUserId(recordedByUserId).stream()
            .map(UserRoleHospitalAssignment::getRole)
            .filter(Objects::nonNull)
            .map(role -> role.getCode() != null ? role.getCode() : role.getName())
            .filter(Objects::nonNull)
            .map(code -> code.trim().toUpperCase(Locale.ROOT))
            .map(code -> code.startsWith(ROLE_PREFIX) ? code.substring(ROLE_PREFIX.length()) : code)
            .anyMatch(ADMINISTRATOR_ROLES::contains);
    }

    private boolean isEnded(PatientProxy grant, LocalDateTime now) {
        return (grant.getExpiresAt() != null && grant.getExpiresAt().isBefore(now))
            || minorPortalRights.lapsedAtMajority(grant.getGrantorPatient(), grant.getCreatedAt());
    }

    private String callingCodeOf(UUID hospitalId) {
        String country = hospitalRepository.findById(hospitalId).map(Hospital::getCountry).orElse(null);
        return PhoneNumbers.callingCodeForCountry(country);
    }

    // ── The overview ────────────────────────────────────────────────────────

    private GuardianAccessOverviewDTO overviewOf(Patient patient, UUID hospitalId) {
        UUID patientId = patient.getId();
        MinorPortalRights.Band band = minorPortalRights.rightsOf(patient).band();
        LocalDateTime now = LocalDateTime.now(clock);
        List<GuardianAccessOverviewDTO.GrantResponse> grants = patientProxyRepository
            .findByGrantorPatient_IdAndStatus(patientId, ProxyStatus.ACTIVE).stream()
            .sorted(Comparator.comparing(PatientProxy::getCreatedAt, Comparator.nullsLast(Comparator.naturalOrder())))
            .map(grant -> toGrant(grant, now))
            .toList();
        List<GuardianAccessWithdrawalDTO> withdrawals = patientProxyRepository
            .findByGrantorPatient_IdAndStatus(patientId, ProxyStatus.REVOKED).stream()
            .filter(grant -> grant.getRevokedByUserId() != null && grant.getRevokedAt() != null)
            .sorted(Comparator.comparing(PatientProxy::getRevokedAt).reversed())
            .map(GuardianAccessService::toWithdrawal)
            .toList();
        boolean sharingClosed = optOutRepository.existsByPatient_IdAndRevokedAtIsNull(patientId);
        return new GuardianAccessOverviewDTO(patientId, band != MinorPortalRights.Band.ADULT, band.name(),
            sharingClosed, grants, withdrawals, ofThisOrganisation(patientId, hospitalId));
    }

    /** The holder of an access, as the desk sees it: a masked phone, never a name or a username. */
    private static String maskedPhoneOf(User holder) {
        return holder == null ? null : ActivationDeliveryTracker.maskPhone(holder.getPhoneNumber());
    }

    private GuardianAccessOverviewDTO.GrantResponse toGrant(PatientProxy grant, LocalDateTime now) {
        return new GuardianAccessOverviewDTO.GrantResponse(
            grant.getId(),
            maskedPhoneOf(grant.getProxyUser()),
            grant.getRelationship(),
            grant.getGuardianRelationship(),
            isEnded(grant, now) ? ProxyStatus.EXPIRED : grant.getStatus(),
            grant.isVerifiedParentOrGuardian(),
            grant.getRelationshipVerifiedAt(),
            grant.getGrantedByStaffUserId() != null,
            grant.getVerificationDocumentType(),
            endingOf(grant.getVerificationDocumentReference()),
            grant.getCreatedAt());
    }

    private static GuardianAccessWithdrawalDTO toWithdrawal(PatientProxy grant) {
        return new GuardianAccessWithdrawalDTO(grant.getId(), maskedPhoneOf(grant.getProxyUser()),
            grant.getRelationship(), grant.getRevokedAt(), grant.getRevocationReason());
    }

    /** The last characters of a reference, so the desk can tell which document was seen without re-reading it. */
    static String endingOf(String reference) {
        if (reference == null || reference.isBlank()) {
            return null;
        }
        String trimmed = reference.trim();
        return trimmed.length() <= REFERENCE_ENDING ? "…" : "…" + trimmed.substring(trimmed.length() - REFERENCE_ENDING);
    }

    // ── The audit ───────────────────────────────────────────────────────────

    /** After commit, ids and codes only: never a document reference or a reason in staff's words. */
    private void auditAfterCommit(AuditEventType type, UUID resourceId, UUID patientId, UUID hospitalId,
                                  UUID actorUserId, String description, Map<String, Object> details) {
        AuditEventRequestDTO event = event(type, AuditStatus.SUCCESS, resourceId, patientId, hospitalId, actorUserId,
            description, details);
        TransactionCallbacks.afterCommit(() -> {
            try {
                auditEventLogService.logEvent(event);
            } catch (RuntimeException ex) {
                log.warn("[guardian-access] audit not written for {} {}: {}", type, resourceId,
                    ex.getClass().getSimpleName());
            }
        });
    }

    private static AuditEventRequestDTO event(AuditEventType type, AuditStatus status, UUID resourceId,
                                              UUID patientId, UUID hospitalId, UUID actorUserId, String description,
                                              Map<String, Object> details) {
        return AuditEventRequestDTO.builder()
            .eventType(type)
            .status(status)
            .userId(actorUserId)
            .patientId(patientId)
            .hospitalId(hospitalId)
            .entityType(ENTITY_PROXY)
            .resourceId(String.valueOf(resourceId))
            .eventDescription(description)
            .details(details)
            .build();
    }
}

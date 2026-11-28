package com.example.hms.service.recordaccess;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.enums.GuardianRelationship;
import com.example.hms.enums.ProxyStatus;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ConflictException;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientProxy;
import com.example.hms.model.User;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.payload.dto.recordaccess.GuardianAccessGrantRequestDTO;
import com.example.hms.payload.dto.recordaccess.GuardianAccessOverviewDTO;
import com.example.hms.payload.dto.recordaccess.GuardianAccessRefusalRequestDTO;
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
import com.example.hms.service.clinicalrules.ClinicalRuleSetKey;
import com.example.hms.service.clinicalrules.ProvisionalRule;
import com.example.hms.service.support.AccountIdentifierLookup;
import com.example.hms.utility.MessageUtil;
import com.example.hms.utility.PhoneNumbers;
import com.example.hms.utility.TransactionCallbacks;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * QA D4803 (r82), PROVISIONAL rule {@link ClinicalRuleSetKey#MINOR_PORTAL_RIGHTS} (2026-11-28.1): the desk path the
 * minors' refusal messages point to. A hospital admin or the desk (receptionist), at the hospital the minor is
 * registered at, after an in-person check:
 * <ul>
 *   <li>gives a parent or the legal guardian who holds a patient-portal account family access to the minor's
 *       record: the relationship (father, mother, legal guardian), the document checked (type and reference, no
 *       image) and who checked it are recorded, and the grant is a verified parent's or guardian's;</li>
 *   <li>records a refusal when the check fails (audited, nothing granted);</li>
 *   <li>withdraws a family access to the minor's record, with a reason;</li>
 *   <li>switches the minor's cross-hospital sharing back on with the parent or guardian present.</li>
 * </ul>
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
    private static final String MSG_PATIENT_NOT_FOUND = "patient.notFound";
    private static final String MSG_GRANT_NOT_FOUND = "proxyGrant.notFound";
    private static final String MSG_HOLDER_NOT_FOUND = "guardianAccess.holderNotFound";
    private static final String HOLDER_FIELD = "holderIdentifier";
    /** The characters of a document reference the overview shows. */
    private static final int REFERENCE_ENDING = 4;

    private final PatientRepository patientRepository;
    private final PatientHospitalRegistrationRepository registrationRepository;
    private final PatientProxyRepository patientProxyRepository;
    private final PatientRecordSharingOptOutRepository optOutRepository;
    private final UserRoleHospitalAssignmentRepository assignmentRepository;
    private final HospitalRepository hospitalRepository;
    private final AccountIdentifierLookup accountLookup;
    private final RecordSharingOptOutService optOutService;
    private final MinorPortalRightsGuard minorPortalRights;
    private final AuditEventLogService auditEventLogService;
    private final Clock clock;

    /** The minor's family accesses and sharing state, as the desk manages them. */
    @Transactional(readOnly = true)
    public GuardianAccessOverviewDTO overview(UUID patientId) {
        UUID hospitalId = requireActingHospital();
        return overviewOf(requirePatientHere(patientId, hospitalId));
    }

    /**
     * Gives the parent or guardian named by {@code request.holderIdentifier()} access to the minor's record.
     *
     * @param actorIsHospitalAdmin a hospital admin may act on a restricted chart; the desk may not
     */
    @Transactional
    public GuardianAccessOverviewDTO grant(UUID patientId, GuardianAccessGrantRequestDTO request, UUID actorUserId,
                                           boolean actorIsHospitalAdmin) {
        UUID hospitalId = requireActingHospital();
        Patient patient = requirePatientHere(patientId, hospitalId);
        requireMinor(patient);
        requireUnrestrictedOrAdmin(patient, actorIsHospitalAdmin);
        User holder = accountLookup.find(request.holderIdentifier(), callingCodeOf(hospitalId))
            .filter(this::isPatientPortalAccount)
            .orElseThrow(() -> new FieldBusinessException(HOLDER_FIELD, MSG_HOLDER_NOT_FOUND));
        if (patient.getUser() != null && holder.getId().equals(patient.getUser().getId())) {
            throw new FieldBusinessException(HOLDER_FIELD, "guardianAccess.holderIsPatient");
        }
        // As the clinician's release (#1242): nobody verifies their own relationship.
        if (holder.getId().equals(actorUserId)) {
            throw new AccessDeniedException(MessageUtil.resolveOrRaw("guardianAccess.ownGrant"));
        }

        LocalDateTime now = LocalDateTime.now(clock);
        PatientProxy grant = patientProxyRepository
            .findByGrantorPatient_IdAndProxyUser_IdAndStatus(patient.getId(), holder.getId(), ProxyStatus.ACTIVE)
            .orElse(null);
        boolean upgraded = false;
        if (grant != null && isEnded(grant, now)) {
            // An ended grant opens nothing and does not block a new one (as on the portal).
            grant.setStatus(ProxyStatus.EXPIRED);
            patientProxyRepository.save(grant);
            grant = null;
        }
        if (grant != null && grant.isVerifiedParentOrGuardian()) {
            throw new ConflictException(HOLDER_FIELD + ":guardianAccess.alreadyGranted");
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
        auditAfterCommit(AuditEventType.GUARDIAN_ACCESS_GRANTED, saved.getId(), patient.getId(), hospitalId,
            actorUserId, "Family access to a minor's record given at the desk to a verified parent or guardian",
            details);
        log.info("[guardian-access] grant {} given at the desk for patient {}", saved.getId(), patient.getId());
        return overviewOf(patient);
    }

    /** Records that staff refused the request after the in-person check. Nothing is granted; the refusal is audited. */
    @Transactional(readOnly = true)
    public void refuse(UUID patientId, GuardianAccessRefusalRequestDTO request, UUID actorUserId) {
        UUID hospitalId = requireActingHospital();
        Patient patient = requirePatientHere(patientId, hospitalId);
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

    /** Withdraws a family access to the minor's record, with the reason staff give. */
    @Transactional
    public GuardianAccessOverviewDTO revoke(UUID patientId, UUID grantId, String reason, UUID actorUserId) {
        UUID hospitalId = requireActingHospital();
        Patient patient = requirePatientHere(patientId, hospitalId);
        requireMinor(patient);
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
        return overviewOf(patient);
    }

    /** Switches the minor's cross-hospital sharing back on, the parent or guardian present. */
    @Transactional
    public GuardianAccessOverviewDTO reopenSharing(UUID patientId, GuardianSharingReopenRequestDTO request,
                                                   UUID actorUserId, Locale locale) {
        UUID hospitalId = requireActingHospital();
        Patient patient = requirePatientHere(patientId, hospitalId);
        requireMinor(patient);
        optOutService.revokeWithGuardian(patient.getId(), actorUserId, request.relationship(), request.documentType(),
            request.documentReference(), locale);
        return overviewOf(patient);
    }

    // ── The checks ──────────────────────────────────────────────────────────

    /** The desk acts at one hospital: a super-admin's global view has none. */
    private static UUID requireActingHospital() {
        UUID hospitalId = TenantOwnership.actingHospitalIdOrNullForGlobal();
        if (hospitalId == null) {
            throw new AccessDeniedException(MessageUtil.resolveOrRaw("guardianAccess.hospitalRequired"));
        }
        return hospitalId;
    }

    /** A patient registered (actively) at the acting hospital; any other answers as an unknown one. */
    private Patient requirePatientHere(UUID patientId, UUID hospitalId) {
        Patient patient = patientId == null ? null : patientRepository.findByIdUnscoped(patientId).orElse(null);
        if (patient == null
            || registrationRepository.findByPatientIdAndHospitalIdAndActiveTrue(patientId, hospitalId).isEmpty()) {
            throw new ResourceNotFoundException(MSG_PATIENT_NOT_FOUND, patientId);
        }
        return patient;
    }

    /** An adult gives and withdraws their own family access; this path is for a minor's. */
    private void requireMinor(Patient patient) {
        if (minorPortalRights.rightsOf(patient).band() == MinorPortalRights.Band.ADULT) {
            throw new BusinessException("guardianAccess.notMinor");
        }
    }

    /** A restricted chart is the hospital admin's: the desk does not open it to a parent. */
    private static void requireUnrestrictedOrAdmin(Patient patient, boolean actorIsHospitalAdmin) {
        if (patient.isChartRestricted() && !actorIsHospitalAdmin) {
            throw new AccessDeniedException(MessageUtil.resolveOrRaw("guardianAccess.restrictedChart"));
        }
    }

    /** Active, not removed, and holding the patient role: the account opens « Accès reçus ». */
    private boolean isPatientPortalAccount(User account) {
        if (!account.isActive() || account.isDeleted()) {
            return false;
        }
        return EffectiveRoles.codes(account, assignmentRepository.findByUser(account))
            .contains(EffectiveRoles.ROLE_PATIENT);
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

    private GuardianAccessOverviewDTO overviewOf(Patient patient) {
        MinorPortalRights.Band band = minorPortalRights.rightsOf(patient).band();
        LocalDateTime now = LocalDateTime.now(clock);
        List<GuardianAccessOverviewDTO.Grant> grants = patientProxyRepository
            .findByGrantorPatient_IdAndStatus(patient.getId(), ProxyStatus.ACTIVE).stream()
            .sorted(Comparator.comparing(PatientProxy::getCreatedAt, Comparator.nullsLast(Comparator.naturalOrder())))
            .map(grant -> toGrant(grant, now))
            .toList();
        boolean sharingClosed = optOutRepository.existsByPatient_IdAndRevokedAtIsNull(patient.getId());
        return new GuardianAccessOverviewDTO(patient.getId(), band != MinorPortalRights.Band.ADULT, band.name(),
            sharingClosed, grants);
    }

    private GuardianAccessOverviewDTO.Grant toGrant(PatientProxy grant, LocalDateTime now) {
        User holder = grant.getProxyUser();
        String name = holder == null ? null
            : ((holder.getFirstName() == null ? "" : holder.getFirstName()) + " "
                + (holder.getLastName() == null ? "" : holder.getLastName())).trim();
        return new GuardianAccessOverviewDTO.Grant(
            grant.getId(),
            name,
            holder == null ? null : holder.getUsername(),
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

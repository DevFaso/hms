package com.example.hms.service.impl;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.FacilityType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.enums.HospitalLifecycleState;
import com.example.hms.enums.ProviderVerificationStatus;
import com.example.hms.exception.BusinessRuleException;
import com.example.hms.exception.ConflictException;
import com.example.hms.repository.provider.ProviderVerificationRepository;
import com.example.hms.service.provider.ProviderOnboardingService;
import com.example.hms.utility.MessageUtil;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.Hospital;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.payload.dto.superadmin.HospitalLifecycleResponseDTO;
import com.example.hms.payload.dto.superadmin.TenantLifecycleActionRequestDTO;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.service.HospitalLifecycleService;
import com.example.hms.service.HospitalLifecycleStatusService;
import com.example.hms.service.MfaService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;

/**
 * Hospital-level lifecycle state-machine impl (MVP-c batch).
 *
 * <p>Closely mirrors {@code OrganizationLifecycleServiceImpl} — same
 * transition rules, same MFA step-up posture, same audit / fail-closed
 * semantics. Differences are scoped to the entity (Hospital vs.
 * Organization) and the audit event names (HOSPITAL_* vs. TENANT_*).
 *
 * <p>Properties {@code hms.hospital-lifecycle.require-mfa} and
 * {@code …require-mfa-strict} mirror the org-level counterparts; both
 * default to the same values so a super admin enrolment posture
 * applies uniformly.
 */
@Service
@RequiredArgsConstructor
@Slf4j
@Transactional
public class HospitalLifecycleServiceImpl implements HospitalLifecycleService {

    private static final String ENTITY_TYPE_HOSPITAL = "HOSPITAL";
    private static final long DEFAULT_PURGE_GRACE_DAYS = 30;

    private static final String ACTION_SUSPEND = "suspend";
    private static final String ACTION_RESTORE = "restore";
    private static final String ACTION_ARCHIVE = "archive";
    private static final String ACTION_SCHEDULE_PURGE = "schedule purge";
    private static final String ACTION_CANCEL_PURGE = "cancel purge";

    private static final Set<HospitalLifecycleState> SUSPENDABLE = EnumSet.of(
        HospitalLifecycleState.ACTIVE);
    private static final Set<HospitalLifecycleState> RESTORABLE = EnumSet.of(
        HospitalLifecycleState.SUSPENDED, HospitalLifecycleState.ARCHIVED);
    private static final Set<HospitalLifecycleState> ARCHIVABLE = EnumSet.of(
        HospitalLifecycleState.ACTIVE, HospitalLifecycleState.SUSPENDED);
    private static final Set<HospitalLifecycleState> PURGE_SCHEDULABLE = EnumSet.of(
        HospitalLifecycleState.ARCHIVED);
    private static final Set<HospitalLifecycleState> PURGE_CANCELLABLE = EnumSet.of(
        HospitalLifecycleState.PENDING_PURGE);

    private final HospitalRepository hospitalRepository;
    private final AuditEventLogService auditEventLogService;
    private final HospitalLifecycleStatusService lifecycleStatusService;
    private final MfaService mfaService;
    /** Same tenant-lifecycle clock as {@code OrganizationLifecycleServiceImpl} (TimeConfig). */
    private final Clock clock;
    /** A provider facility comes back ACTIVE only on a VERIFIED verification (provider plan AC-4). */
    private final ProviderVerificationRepository providerVerificationRepository;
    /** Resolves the actor ids on the panel to names (D246). */
    private final com.example.hms.repository.UserRepository userRepository;

    @Value("${hms.hospital-lifecycle.require-mfa:true}")
    private boolean requireMfa;

    @Value("${hms.hospital-lifecycle.require-mfa-strict:false}")
    private boolean requireMfaStrict;

    /**
     * Owner decision 2026-12-26: scheduling a purge is refused for now. A scheduled purge
     * deletes nothing (no job erases a facility's data yet), so the action is not offered: it
     * would promise a deletion that does not happen. Off by default; switch on only once the
     * purge really deletes (one switch for organisations and hospitals). Cancelling a purge
     * that is already scheduled is never refused.
     */
    @Value("${hms.purge-scheduling.enabled:false}")
    private boolean purgeSchedulingEnabled;

    @Override
    @Transactional(readOnly = true)
    public HospitalLifecycleResponseDTO getLifecycle(UUID hospitalId) {
        return toResponse(loadOrThrow(hospitalId));
    }

    @Override
    public HospitalLifecycleResponseDTO suspend(UUID hospitalId, TenantLifecycleActionRequestDTO request, String mfaToken) {
        // QA round 29: the body before the state, so a missing reason is always named.
        String reason = requireReason(request, ACTION_SUSPEND);
        Hospital hospital = lockOrThrow(hospitalId);
        requireTransition(hospital, SUSPENDABLE, ACTION_SUSPEND);
        requireStepUp(ACTION_SUSPEND, mfaToken);

        hospital.setLifecycleState(HospitalLifecycleState.SUSPENDED);
        // Mirror onto legacy `active` so default-visibility queries hide
        // suspended hospitals immediately, not only via JWT login block.
        hospital.setActive(false);
        hospital.setSuspendedAt(Instant.now(clock));
        hospital.setSuspendedBy(currentActorId());
        hospital.setSuspensionReason(reason);
        hospitalRepository.save(hospital);
        invalidateStatusCache();

        if (FacilityType.orHospital(hospital.getFacilityType()) == FacilityType.HOSPITAL) {
            recordAudit(hospital, AuditEventType.HOSPITAL_SUSPENDED, "Hospital suspended: " + reason);
        } else {
            recordAudit(hospital, AuditEventType.PROVIDER_SUSPENDED, "Platform target: " + hospital.getName() + " — " + reason);
        }
        return toResponse(hospital);
    }

    @Override
    public HospitalLifecycleResponseDTO restore(UUID hospitalId, TenantLifecycleActionRequestDTO request) {
        // Locked, like every provider transition: a restore racing a revoke
        // must see the verification the revoke committed.
        Hospital hospital = lockOrThrow(hospitalId);
        requireTransition(hospital, RESTORABLE, ACTION_RESTORE);
        boolean awaitsVerification = awaitsVerification(hospital);
        if (!isRestorable(hospital, awaitsVerification)) {
            throw new ConflictException(MessageUtil.resolveOrRaw("provider.not-verified"));
        }

        HospitalLifecycleState previous = hospital.getLifecycleState();
        // An unverified provider comes back to SUSPENDED, never ACTIVE: VERIFY
        // is the only way a provider becomes ACTIVE (provider plan AC-4 / T22).
        HospitalLifecycleState target = awaitsVerification
            ? HospitalLifecycleState.SUSPENDED
            : HospitalLifecycleState.ACTIVE;
        hospital.setLifecycleState(target);
        if (target == HospitalLifecycleState.ACTIVE) {
            hospital.setActive(true);
            // Back in service: the suspension/archive block described the
            // state just left, and the panel kept showing it (D246). The
            // audit trail keeps the history.
            hospital.setSuspendedAt(null);
            hospital.setSuspendedBy(null);
            hospital.setSuspensionReason(null);
            hospital.setArchivedAt(null);
            hospital.setArchivedBy(null);
            hospital.setArchiveReason(null);
        } else {
            // An unverified provider comes back to where onboarding left it:
            // SUSPENDED and inactive, waiting for VERIFY.
            hospital.setActive(false);
            hospital.setSuspendedAt(Instant.now(clock));
            hospital.setSuspendedBy(currentActorId());
            hospital.setSuspensionReason(ProviderOnboardingService.PENDING_VERIFICATION_REASON);
        }
        hospitalRepository.save(hospital);
        invalidateStatusCache();

        String description = "Hospital restored from " + previous + " to " + target
            + (request != null && request.getReason() != null ? ": " + request.getReason() : "");
        if (FacilityType.orHospital(hospital.getFacilityType()) == FacilityType.HOSPITAL) {
            recordAudit(hospital, AuditEventType.HOSPITAL_RESTORED, description);
        } else {
            recordAudit(hospital, AuditEventType.PROVIDER_RESTORED, "Platform target: " + hospital.getName()
                + (request != null && request.getReason() != null ? " — " + request.getReason() : ""));
        }
        return toResponse(hospital);
    }

    @Override
    public HospitalLifecycleResponseDTO archive(UUID hospitalId, TenantLifecycleActionRequestDTO request, String mfaToken) {
        // QA round 29: the body before the state, so a missing reason is always named.
        String reason = requireReason(request, ACTION_ARCHIVE);
        Hospital hospital = lockOrThrow(hospitalId);
        requireTransition(hospital, ARCHIVABLE, ACTION_ARCHIVE);
        requireStepUp(ACTION_ARCHIVE, mfaToken);

        hospital.setLifecycleState(HospitalLifecycleState.ARCHIVED);
        hospital.setActive(false);
        hospital.setArchivedAt(Instant.now(clock));
        hospital.setArchivedBy(currentActorId());
        hospital.setArchiveReason(reason);
        hospitalRepository.save(hospital);
        invalidateStatusCache();

        recordAudit(hospital, AuditEventType.HOSPITAL_ARCHIVED, "Hospital archived: " + reason);
        return toResponse(hospital);
    }

    @Override
    public HospitalLifecycleResponseDTO schedulePurge(UUID hospitalId, TenantLifecycleActionRequestDTO request, String mfaToken) {
        // Refused before anything else: no reason, state or second factor is asked for an
        // action that is not offered.
        if (!purgeSchedulingEnabled) {
            throw BusinessRuleException.ofKey("hospital.lifecycle.purgeSchedulingUnavailable");
        }
        // QA round 29: the body before the state, so a missing reason is always named.
        String reason = requireReason(request, ACTION_SCHEDULE_PURGE);
        Hospital hospital = lockOrThrow(hospitalId);
        requireTransition(hospital, PURGE_SCHEDULABLE, ACTION_SCHEDULE_PURGE);

        Instant scheduledFor = request.getPurgeScheduledFor() != null
            ? request.getPurgeScheduledFor()
            : Instant.now(clock).plus(DEFAULT_PURGE_GRACE_DAYS, ChronoUnit.DAYS);

        if (scheduledFor.isBefore(Instant.now(clock))) {
            throw BusinessRuleException.ofKey("hospital.lifecycle.purgeInPast");
        }
        // Checked before the step-up, which would otherwise spend a backup code
        // on a request that cannot run.
        requireStepUp(ACTION_SCHEDULE_PURGE, mfaToken);

        hospital.setLifecycleState(HospitalLifecycleState.PENDING_PURGE);
        hospital.setPurgeScheduledFor(scheduledFor);
        hospital.setPurgeScheduledBy(currentActorId());
        hospital.setPurgeReason(reason);
        hospitalRepository.save(hospital);
        invalidateStatusCache();

        recordAudit(hospital, AuditEventType.HOSPITAL_PURGE_SCHEDULED,
            "Purge scheduled for " + scheduledFor + ": " + reason);
        return toResponse(hospital);
    }

    @Override
    public HospitalLifecycleResponseDTO cancelPurge(UUID hospitalId, TenantLifecycleActionRequestDTO request) {
        Hospital hospital = lockOrThrow(hospitalId);
        requireTransition(hospital, PURGE_CANCELLABLE, ACTION_CANCEL_PURGE);

        hospital.setLifecycleState(HospitalLifecycleState.ARCHIVED);
        hospital.setPurgeScheduledFor(null);
        hospital.setPurgeScheduledBy(null);
        hospital.setPurgeReason(null);
        hospitalRepository.save(hospital);
        invalidateStatusCache();

        String description = "Purge cancelled"
            + (request != null && request.getReason() != null ? ": " + request.getReason() : "");
        recordAudit(hospital, AuditEventType.HOSPITAL_PURGE_CANCELLED, description);
        return toResponse(hospital);
    }

    // ── helpers ────────────────────────────────────────────────────────

    /**
     * The facility row for a lifecycle transition, locked (PESSIMISTIC_WRITE)
     * before it is read. Hospital has no version column, so an unlocked
     * transition racing a provider VERIFY would write its stale copy (old
     * name, address, licence) over the verified one. Every lifecycle
     * transition and every provider onboarding transition takes this one
     * lock, the facility row, and nothing else.
     */
    private Hospital lockOrThrow(UUID hospitalId) {
        return hospitalRepository.findByIdForUpdate(hospitalId)
            .orElseThrow(() -> new ResourceNotFoundException("hospital.notFound", hospitalId));
    }

    private Hospital loadOrThrow(UUID hospitalId) {
        return hospitalRepository.findById(hospitalId)
            .orElseThrow(() -> new ResourceNotFoundException("hospital.notFound", hospitalId));
    }

    /**
     * Is this facility a provider whose current verification is not VERIFIED
     * (submitted, rejected, revoked, or none)? A hospital never is.
     */
    private boolean awaitsVerification(Hospital hospital) {
        if (!hospital.isProvider()) {
            return false;
        }
        return providerVerificationRepository
            .findFirstByHospital_IdOrderByCreatedAtDescIdDesc(hospital.getId())
            .map(v -> v.getStatus() != ProviderVerificationStatus.VERIFIED)
            .orElse(true);
    }

    /**
     * The one rule for "may this be restored", read by {@link #restore} and by
     * the snapshot's {@code canRestore}, so the button and the endpoint never
     * disagree: a SUSPENDED or ARCHIVED facility, except an unverified provider
     * that is already SUSPENDED (there is nothing to restore it to; VERIFY is
     * the way on). An unverified provider that is ARCHIVED may be restored, and
     * lands on SUSPENDED.
     */
    private boolean isRestorable(Hospital hospital, boolean awaitsVerification) {
        HospitalLifecycleState state = hospital.getLifecycleState();
        return RESTORABLE.contains(state)
            && !(awaitsVerification && state == HospitalLifecycleState.SUSPENDED);
    }

    private void requireTransition(Hospital hospital, Set<HospitalLifecycleState> allowed, String action) {
        if (!allowed.contains(hospital.getLifecycleState())) {
            throw new BusinessRuleException(com.example.hms.utility.MessageUtil.resolveOrRaw("hospital.lifecycle.notAllowed",
                actionLabel(action), String.valueOf(hospital.getLifecycleState()), String.valueOf(allowed)));
        }
    }

    /** QA D317: the action named in a refusal, in the caller's language (e.g. "schedule purge"). */
    private static String actionLabel(String action) {
        return com.example.hms.utility.MessageUtil.resolveOrRaw(
            "hospital.lifecycle.action." + action.replace(' ', '-'));
    }

    private String requireReason(TenantLifecycleActionRequestDTO request, String action) {
        String reason = request != null ? request.getReason() : null;
        if (reason == null || reason.trim().isEmpty()) {
            throw new com.example.hms.exception.FieldBusinessException("reason", "hospital.lifecycle.reasonRequired",
                actionLabel(action));
        }
        return reason.trim();
    }

    private void requireStepUp(String action, String mfaToken) {
        if (!requireMfa) {
            return;
        }
        UUID actorId = currentActorId();
        // The shared step-up (MfaService#requireStepUp): a current TOTP code or an
        // unused backup code. A refusal answers 403 with a reason code and is
        // audited there; only the non-strict bypass of an unenrolled actor
        // comes back here, to be audited below.
        if (mfaService.requireStepUp(actorId, mfaToken, "hospital " + action, requireMfaStrict)) {
            return;
        }
        try {
            auditEventLogService.logEvent(AuditEventRequestDTO.builder()
                .userId(actorId)
                .userName(currentActorUsername())
                .eventType(AuditEventType.SECURITY_ALERT_TRIGGERED)
                .eventDescription("Destructive hospital-lifecycle action '" + action
                    + "' performed without MFA step-up (actor not enrolled, non-strict mode).")
                .entityType(ENTITY_TYPE_HOSPITAL)
                .status(AuditStatus.SUCCESS)
                .build());
        } catch (RuntimeException ex) {
            log.error("[HOSPITAL-LIFECYCLE] Failed to audit MFA-bypass event", ex);
        }
    }

    private UUID currentActorId() {
        HospitalContext context = HospitalContextHolder.getContextOrEmpty();
        return context.getPrincipalUserId();
    }

    private void invalidateStatusCache() {
        try {
            lifecycleStatusService.invalidate();
        } catch (RuntimeException ex) {
            // Cache invalidation is best-effort — a stale cache only delays
            // the new state taking effect by the cache TTL (30s).
            log.warn("[HOSPITAL-LIFECYCLE] Failed to invalidate hospital-lifecycle-status cache: {}",
                ex.getMessage());
        }
    }

    private String currentActorUsername() {
        HospitalContext context = HospitalContextHolder.getContextOrEmpty();
        return context.getPrincipalUsername();
    }

    private void recordAudit(Hospital hospital, AuditEventType eventType, String description) {
        try {
            auditEventLogService.logEvent(AuditEventRequestDTO.builder()
                .userId(currentActorId())
                .userName(currentActorUsername())
                .eventType(eventType)
                .eventDescription(description)
                .resourceId(hospital.getId().toString())
                .resourceName(hospital.getName())
                .entityType(ENTITY_TYPE_HOSPITAL)
                .status(AuditStatus.SUCCESS)
                .build());
        } catch (RuntimeException ex) {
            log.error("[HOSPITAL-LIFECYCLE] Failed to record audit event {} for hospital {}",
                eventType, hospital.getId(), ex);
        }
    }

    private HospitalLifecycleResponseDTO toResponse(Hospital hospital) {
        HospitalLifecycleState state = hospital.getLifecycleState();
        return HospitalLifecycleResponseDTO.builder()
            .hospitalId(hospital.getId())
            .hospitalName(hospital.getName())
            .hospitalCode(hospital.getCode())
            .organizationId(hospital.getOrganization() != null ? hospital.getOrganization().getId() : null)
            .lifecycleState(state)
            .suspendedAt(hospital.getSuspendedAt())
            .suspendedBy(hospital.getSuspendedBy())
            .suspendedByName(actorName(hospital.getSuspendedBy()))
            .suspensionReason(hospital.getSuspensionReason())
            .archivedAt(hospital.getArchivedAt())
            .archivedBy(hospital.getArchivedBy())
            .archivedByName(actorName(hospital.getArchivedBy()))
            .archiveReason(hospital.getArchiveReason())
            .purgeScheduledFor(hospital.getPurgeScheduledFor())
            .purgeScheduledBy(hospital.getPurgeScheduledBy())
            .purgeReason(hospital.getPurgeReason())
            .purgedAt(hospital.getPurgedAt())
            .canSuspend(SUSPENDABLE.contains(state))
            .canRestore(isRestorable(hospital, awaitsVerification(hospital)))
            .canArchive(ARCHIVABLE.contains(state))
            .canSchedulePurge(purgeSchedulingEnabled && PURGE_SCHEDULABLE.contains(state))
            .canCancelPurge(PURGE_CANCELLABLE.contains(state))
            .build();
    }

    /** The actor's display name, or {@code null} when unknown (the panel then shows nothing). */
    private String actorName(UUID actorId) {
        if (actorId == null) {
            return null;
        }
        return userRepository.findById(actorId)
            .map(u -> {
                String full = ((u.getFirstName() == null ? "" : u.getFirstName()) + " "
                    + (u.getLastName() == null ? "" : u.getLastName())).trim();
                return full.isEmpty() ? u.getUsername() : full;
            })
            .orElse(null);
    }
}

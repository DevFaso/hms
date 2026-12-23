package com.example.hms.service.impl;

import com.example.hms.security.audit.AuditSubjectRef;
import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.exception.SupportSessionNotEndedException;
import com.example.hms.exception.UnauthorizedException;
import com.example.hms.model.User;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.payload.dto.superadmin.ImpersonationActiveResponseDTO;
import com.example.hms.payload.dto.superadmin.ImpersonationStartRequestDTO;
import com.example.hms.payload.dto.superadmin.ImpersonationStartResponseDTO;
import com.example.hms.repository.UserRepository;
import com.example.hms.security.ImpersonationSessionTracker;
import com.example.hms.security.JwtTokenProvider;
import com.example.hms.security.RoleExpansion;
import com.example.hms.security.SecurityUtils;
import com.example.hms.security.TokenBlacklistService;
import com.example.hms.security.TokenUserDescriptor;
import com.example.hms.security.auth.TenantRoleAssignment;
import com.example.hms.security.auth.TenantRoleAssignmentAccessor;
import com.example.hms.security.context.ImpersonationContext;
import com.example.hms.security.context.ImpersonationContextHolder;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.service.MfaService;
import com.example.hms.service.SupportImpersonationService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Slf4j
@Service
public class SupportImpersonationServiceImpl implements SupportImpersonationService {

    private static final String ROLE_SUPER_ADMIN = "ROLE_SUPER_ADMIN";
    private static final String ENTITY_TYPE_USER = "User";
    /** How every end of a support session opens its audit description (the portal reads it as a pattern). */
    private static final String ENDED_IMPERSONATION_OF = "Ended impersonation of " + AuditSubjectRef.USERNAME;

    private final UserRepository userRepository;
    private final TenantRoleAssignmentAccessor tenantRoleAssignmentAccessor;
    private final JwtTokenProvider tokenProvider;
    private final MfaService mfaService;
    private final AuditEventLogService auditEventLogService;
    private final TokenBlacklistService tokenBlacklistService;
    private final ImpersonationSessionTracker sessionTracker;

    /** Duration of the impersonation token in milliseconds. Default 30 minutes. */
    @Value("${hms.support-impersonation.ttl-ms:1800000}")
    private long impersonationTtlMs;

    /**
     * When true, an actor without MFA enrolled is rejected outright. Off by
     * default so an unenrolled super admin who needs to take an emergency
     * support session is not locked out — the bypass is audited so ops sees
     * which session ran without MFA.
     */
    @Value("${hms.support-impersonation.require-mfa-strict:false}")
    private boolean requireMfaStrict;

    public SupportImpersonationServiceImpl(UserRepository userRepository,
                                           TenantRoleAssignmentAccessor tenantRoleAssignmentAccessor,
                                           JwtTokenProvider tokenProvider,
                                           MfaService mfaService,
                                           AuditEventLogService auditEventLogService,
                                           TokenBlacklistService tokenBlacklistService,
                                           ImpersonationSessionTracker sessionTracker) {
        this.userRepository = userRepository;
        this.tenantRoleAssignmentAccessor = tenantRoleAssignmentAccessor;
        this.tokenProvider = tokenProvider;
        this.mfaService = mfaService;
        this.auditEventLogService = auditEventLogService;
        this.tokenBlacklistService = tokenBlacklistService;
        this.sessionTracker = sessionTracker;
    }

    @Override
    @Transactional
    public ImpersonationStartResponseDTO start(ImpersonationStartRequestDTO request,
                                               String mfaToken,
                                               String bearerJwt) {
        if (request == null || request.getTargetUserId() == null) {
            throw new com.example.hms.exception.FieldBusinessException("targetUserId", "impersonation.targetRequired");
        }
        if (request.getReason() == null || request.getReason().isBlank()) {
            throw new com.example.hms.exception.FieldBusinessException("reason", "impersonation.reasonRequired");
        }
        if (ImpersonationContextHolder.isImpersonating()) {
            // Belt-and-braces: the controller is gated on ROLE_SUPER_ADMIN
            // and an impersonation token does not carry that role, so this
            // path should be unreachable. Block explicitly anyway so a
            // future role-claim regression cannot enable nested sessions.
            throw new BusinessException("support.session.nested");
        }

        User actor = resolveCurrentSuperAdmin();
        User target = userRepository.findById(request.getTargetUserId())
            .orElseThrow(() -> new ResourceNotFoundException(
                "user.notFound", request.getTargetUserId().toString()));

        if (actor.getId().equals(target.getId())) {
            throw new com.example.hms.exception.FieldBusinessException("targetUserId", "impersonation.notYourself");
        }

        // Defence in depth — also block if the actor already has an active
        // session registered in the cross-process tracker (a second tab or a
        // duplicate browser would otherwise win this race).
        if (sessionTracker.hasActive(actor.getId())) {
            throw new BusinessException("support.session.active");
        }

        // As at sign-in: the session acts through ONE role of the target, the one chosen.
        String sessionRole = chooseRole(selectableRolesOf(target), request.getRole());

        // Last, once the request is known to be runnable: the step-up may
        // spend a backup code. Whether a code was verified decides the
        // impersonation token's second factor (AC-13).
        boolean steppedUp = verifyMfaStepUp(actor.getId(), mfaToken);

        TokenUserDescriptor descriptor = new TokenUserDescriptor(
            target.getId(), target.getUsername(), List.of(sessionRole));
        // A verified TOTP step-up is the super admin's second factor: the token
        // carries it, so impersonating a provider user passes the provider MFA
        // gate (AC-13); the non-strict bypass of an unenrolled actor does not.
        String accessToken = tokenProvider.generateImpersonationAccessToken(
            descriptor, actor.getId(), actor.getUsername(), impersonationTtlMs, steppedUp ? Instant.now() : null);
        Instant expiresAt = Instant.now().plusMillis(impersonationTtlMs);

        // Closes Copilot review #4: register the active session so
        // /auth/token/refresh refuses to mint a new super-admin access
        // token from the original refresh cookie until the impersonation
        // explicitly ends. Registered with the sign-in session it starts
        // from, so that session ending ends this one.
        String originSessionId = tokenProvider.getSessionId(bearerJwt);
        String impersonationJti = tokenProvider.getJtiFromToken(accessToken);
        // Refused on the super admin's own state (a session of theirs was registered meanwhile),
        // whoever the target is: it is not a refusal of a value of the request.
        boolean registered = sessionTracker.register(
            actor.getId(), target.getId(), impersonationJti, expiresAt, originSessionId);
        if (!registered) {
            throw new BusinessException("support.session.active");
        }
        // The super admin signed out while this start was on its way: no
        // support session outlives the session it was started from. Checked
        // AFTER registering, and the sign-out looks the registration up AFTER
        // revoking, so whichever of the two runs last sees the other.
        if (originSessionEnded(bearerJwt, originSessionId)) {
            sessionTracker.get(actor.getId())
                .filter(info -> java.util.Objects.equals(info.impersonationTokenJti(), impersonationJti))
                .ifPresent(info -> sessionTracker.unregister(actor.getId(), info));
            log.info("[IMPERSONATION] Start refused: the super admin's session ended while it was starting");
            throw new UnauthorizedException("auth.session.notAuthenticated");
        }

        // Closes Copilot review #2 (PR #224): the original super-admin access
        // token may still be sitting in the client's localStorage from a
        // remember-me login; blacklist it now so a stale getToken() reading
        // it cannot keep authenticating as super admin alongside the new
        // impersonation token.
        revokeOriginalToken(bearerJwt);

        emitBoundaryAudit(
            actor, target, AuditEventType.IMPERSONATION_STARTED,
            "Started impersonating " + AuditSubjectRef.USERNAME + ". Reason: " + request.getReason());

        log.info("[IMPERSONATION] {} (super-admin {}) started impersonating {} ({}); ttl={}ms",
            actor.getUsername(), actor.getId(), target.getUsername(), target.getId(), impersonationTtlMs);

        return ImpersonationStartResponseDTO.builder()
            .accessToken(accessToken)
            .expiresAt(expiresAt)
            .impersonatorUserId(actor.getId())
            .impersonatorUsername(actor.getUsername())
            .targetUserId(target.getId())
            .targetUsername(target.getUsername())
            .role(sessionRole)
            .build();
    }

    @Override
    @Transactional(readOnly = true)
    public List<String> selectableRoles(UUID targetUserId) {
        if (targetUserId == null) {
            throw new com.example.hms.exception.FieldBusinessException("targetUserId", "impersonation.targetRequired");
        }
        User target = userRepository.findById(targetUserId)
            .orElseThrow(() -> new ResourceNotFoundException("user.notFound", targetUserId.toString()));
        return selectableRolesOf(target);
    }

    /**
     * The roles the target may sign in with ({@link RoleExpansion#selectableAtLogin} over their
     * active role codes, {@code ROLE_}-prefixed): a super admin is refused, and so is an account
     * with no active role.
     */
    private List<String> selectableRolesOf(User target) {
        List<String> held = tenantRoleAssignmentAccessor.findAssignmentsForUser(target.getId()).stream()
            .filter(TenantRoleAssignment::active)
            .map(TenantRoleAssignment::roleCode)
            .filter(code -> code != null && !code.isBlank())
            .map(SupportImpersonationServiceImpl::roleCode)
            .distinct()
            .toList();
        if (held.contains(ROLE_SUPER_ADMIN)) {
            throw new BusinessException("support.target.superAdmin");
        }
        if (held.isEmpty()) {
            throw new BusinessException("support.target.noActiveRole");
        }
        return RoleExpansion.selectableAtLogin(held);
    }

    /**
     * The one role the session acts through: the one asked for, when the target may sign in with
     * it; the only one, when they hold a single role and none was asked for. Several roles and no
     * choice, or a role they do not hold, is refused: a support session never carries every role.
     */
    private static String chooseRole(List<String> selectable, String requested) {
        if (requested == null || requested.isBlank()) {
            if (selectable.size() == 1) {
                return selectable.get(0);
            }
            throw new com.example.hms.exception.FieldBusinessException("role", "impersonation.roleRequired");
        }
        String asked = roleCode(requested);
        return selectable.stream()
            .filter(asked::equals)
            .findFirst()
            .orElseThrow(() -> new com.example.hms.exception.FieldBusinessException("role",
                "impersonation.roleNotHeld"));
    }

    /** A role code as a session carries it: trimmed, upper case, {@code ROLE_}-prefixed. */
    private static String roleCode(String code) {
        String upper = code.trim().toUpperCase(java.util.Locale.ROOT);
        return upper.startsWith("ROLE_") ? upper : "ROLE_" + upper;
    }

    @Override
    @Transactional
    public ImpersonationActiveResponseDTO stop(String bearerJwt) {
        ImpersonationContext ctx = ImpersonationContextHolder.get().orElse(null);
        if (ctx == null) {
            throw new BusinessException("support.session.missing");
        }
        // Resolve impersonator + target without trusting the JWT claims for
        // anything that ends up in the audit row beyond the username.
        User actor = userRepository.findById(ctx.impersonatorUserId()).orElse(null);
        User target = SecurityUtils.getCurrentUsername() != null
            ? userRepository.findByUsername(SecurityUtils.getCurrentUsername()).orElse(null)
            : null;

        // Closes Copilot review #6 (PR #224): blacklist the impersonation
        // token so a copy of it (curl, devtools, browser plugin) cannot
        // continue to authenticate after the super admin clicks Exit.
        // Before the session is recorded as ended or withdrawn: a session
        // whose token could not be revoked has not ended.
        revokePresentedSupportToken(bearerJwt);

        String jti = jtiOrNull(bearerJwt);
        boolean recorded = true;
        if (actor != null && target != null) {
            recorded = recordEnd(actor, target, ENDED_IMPERSONATION_OF, jti);
        } else {
            log.warn("[IMPERSONATION] stop() called but actor or target could not be resolved (actor={}, target={})",
                ctx.impersonatorUserId(), SecurityUtils.getCurrentUsername());
        }

        // Unblock /auth/token/refresh for the original super admin so they
        // can mint a fresh super-admin access token from the surviving
        // refresh cookie. Only the session of the token presented: a session
        // started since under the same super admin is another one, left alone.
        if (recorded || !isTriedAgain(jti)) {
            releaseSessionOf(ctx.impersonatorUserId(), jti);
        }

        return ImpersonationActiveResponseDTO.builder()
            .impersonating(false)
            .impersonatorUserId(ctx.impersonatorUserId())
            .impersonatorUsername(ctx.impersonatorUsername())
            .targetUserId(target == null ? null : target.getId())
            .targetUsername(target == null ? null : target.getUsername())
            .build();
    }

    @Override
    @Transactional
    public boolean endForImpersonator(UUID impersonatorUserId, String reason) {
        ImpersonationSessionTracker.ImpersonationSessionInfo info =
            sessionTracker.get(impersonatorUserId).orElse(null);
        return info != null && endTracked(info, reason);
    }

    @Override
    @Transactional
    public boolean endForImpersonatorToken(UUID impersonatorUserId, String impersonationTokenJti, String reason) {
        if (impersonatorUserId == null || impersonationTokenJti == null || impersonationTokenJti.isBlank()) {
            return false;
        }
        ImpersonationSessionTracker.ImpersonationSessionInfo info = sessionTracker.get(impersonatorUserId)
            .filter(tracked -> impersonationTokenJti.equals(tracked.impersonationTokenJti()))
            .orElse(null);
        return info != null && endTracked(info, reason);
    }

    /**
     * Ends exactly {@code info}, the session record the caller matched, and nothing else. Its token
     * is revoked first (the token of {@code info}, never of a session registered since), and a session
     * whose token cannot be revoked is not ended: the record stays registered and the caller is told
     * ({@link SupportSessionNotEndedException}). Its end is recorded next, and only then is it
     * withdrawn, if it is still the registered one: a session registered since for the same super
     * admin (this one ended elsewhere, a new one started) is never the one removed here. An end that
     * could not be recorded leaves the session registered when the scheduled writer is to try it again
     * ({@link #endOnceItsRevocationIsWritten}); otherwise it is withdrawn all the same.
     *
     * @return false when the record was no longer the registered one: somebody else ended it
     * @throws SupportSessionNotEndedException when the session's token could not be revoked
     */
    private boolean endTracked(ImpersonationSessionTracker.ImpersonationSessionInfo info, String reason) {
        return endTracked(info, reason, false);
    }

    /** As {@link #endTracked(ImpersonationSessionTracker.ImpersonationSessionInfo, String)}; its token is not revoked again when the caller already has. */
    private boolean endTracked(ImpersonationSessionTracker.ImpersonationSessionInfo info, String reason,
                               boolean tokenAlreadyRevoked) {
        // The impersonation token is in no one's hands to present here: blacklist
        // it by the JTI recorded at start, so a copy cannot outlive the session.
        String jti = info.impersonationTokenJti();
        if (!tokenAlreadyRevoked && jti != null && !jti.isBlank()) {
            revokeOrFail(jti, info.expiresAt().toEpochMilli());
        }
        if (!sessionTracker.isRegistered(info)) {
            return false;
        }
        if (recordEndOf(info, reason) || !isTriedAgain(jti)) {
            sessionTracker.unregister(info.impersonatorUserId(), info);
        }
        return true;
    }

    /** Whether the scheduled writer still has this support token's session to finish. */
    private boolean isTriedAgain(String jti) {
        return tokenBlacklistService.isRevocationHeld(jti);
    }

    /**
     * The IMPERSONATION_ENDED row of a tracked session ({@link #recordEnd}).
     *
     * @return false when the row could not be written and is worth another try
     */
    private boolean recordEndOf(ImpersonationSessionTracker.ImpersonationSessionInfo info, String reason) {
        User actor = userRepository.findById(info.impersonatorUserId()).orElse(null);
        User target = userRepository.findById(info.targetUserId()).orElse(null);
        if (actor == null || target == null) {
            log.warn("[IMPERSONATION] Ending a tracked session whose actor or target could not be resolved (actor={}, target={})",
                info.impersonatorUserId(), info.targetUserId());
            return true;
        }
        return recordEnd(actor, target, ENDED_IMPERSONATION_OF + " (" + reason + ")", info.impersonationTokenJti());
    }

    /** The store key of a support session whose end is recorded: never a jti, never a session's own key. */
    private static final String END_RECORDED_PREFIX = "support-ended:";

    /** One end at a time is recorded in this instance, so two that cross see each other's row. */
    private final java.util.concurrent.locks.ReentrantLock recordingEnd = new java.util.concurrent.locks.ReentrantLock();

    /**
     * Writes the IMPERSONATION_ENDED row of the support session whose token is {@code jti}, unless
     * it is written already. The session counts as recorded only once its row is written: a mark
     * the store cannot read or take costs a second row, never a missing one. The registry is of
     * this instance, and so is the lock; two instances at the same moment may each write a row.
     *
     * @return whether the row is written, by this call or an earlier one
     */
    private boolean recordEnd(User actor, User target, String description, String jti) {
        recordingEnd.lock();
        try {
            if (isEndRecorded(jti)) {
                return true;
            }
            if (!emitBoundaryAudit(actor, target, AuditEventType.IMPERSONATION_ENDED, description)) {
                return false;
            }
            markEndRecorded(jti);
            return true;
        } finally {
            recordingEnd.unlock();
        }
    }

    private boolean isEndRecorded(String jti) {
        if (jti == null || jti.isBlank()) {
            return false;
        }
        try {
            return tokenBlacklistService.isBlacklisted(END_RECORDED_PREFIX + jti);
        } catch (RuntimeException storeDown) {
            log.warn("[IMPERSONATION] Could not tell whether this end is recorded: {}",
                storeDown.getClass().getSimpleName());
            return false;
        }
    }

    /** Kept for as long as a token of the session can live. */
    private void markEndRecorded(String jti) {
        if (jti == null || jti.isBlank()) {
            return;
        }
        try {
            tokenBlacklistService.claim(END_RECORDED_PREFIX + jti, System.currentTimeMillis() + impersonationTtlMs);
        } catch (RuntimeException storeDown) {
            log.warn("[IMPERSONATION] Could not mark this end as recorded: {}", storeDown.getClass().getSimpleName());
        }
    }

    /**
     * A support session that could not be ended because the token store was away: its token's
     * revocation was held, and is in the store now, so the session ends here with its
     * IMPERSONATION_ENDED row. Nothing when it has ended meanwhile. The registry and the held
     * revocations are both of this instance. The row comes first: when it cannot be written the
     * session stays registered and this throws, so the event is published again.
     */
    @org.springframework.context.event.EventListener
    @Transactional
    public void endOnceItsRevocationIsWritten(TokenBlacklistService.HeldRevocationWritten written) {
        sessionTracker.findByTokenJti(written.jti()).ifPresent(info -> {
            if (!recordEndOf(info, REASON_INTERRUPTED)) {
                throw new IllegalStateException(); // the writer logs its class and publishes again
            }
            sessionTracker.unregister(info.impersonatorUserId(), info);
        });
    }

    /** Withdraws the super admin's registered session when it is the one {@code jti} belongs to. */
    private void releaseSessionOf(UUID impersonatorUserId, String jti) {
        sessionTracker.get(impersonatorUserId)
            .filter(info -> info.impersonationTokenJti() == null || info.impersonationTokenJti().isBlank()
                || info.impersonationTokenJti().equals(jti))
            .ifPresent(info -> sessionTracker.unregister(impersonatorUserId, info));
    }

    private String jtiOrNull(String bearerJwt) {
        if (bearerJwt == null || bearerJwt.isBlank()) {
            return null;
        }
        try {
            return tokenProvider.getJtiFromToken(bearerJwt);
        } catch (RuntimeException unreadable) {
            return null;
        }
    }

    @Override
    @Transactional
    public boolean endForOriginSession(String originSessionId, String reason) {
        ImpersonationSessionTracker.ImpersonationSessionInfo info =
            sessionTracker.findByOriginSession(originSessionId).orElse(null);
        return info != null && endTracked(info, reason);
    }

    @Override
    @Transactional
    public void endSignedOut(ImpersonationContext verified, String targetUsername,
                             String impersonationTokenJti, String reason) {
        if (verified == null || verified.impersonatorUserId() == null) {
            return;
        }
        ImpersonationSessionTracker.ImpersonationSessionInfo info =
            sessionTracker.get(verified.impersonatorUserId()).orElse(null);
        if (info != null && java.util.Objects.equals(info.impersonationTokenJti(), impersonationTokenJti)) {
            // Its own registered session: ended here, or already ended by whoever withdrew it first.
            // The caller revoked the token it was handed (this session's) before calling.
            endTracked(info, reason, true);
            return;
        }
        // Not the tracked session (the registry is per process and was lost on
        // a restart, or a newer session replaced it): the newer one is left
        // alone, and this one still gets its end in the audit trail. The
        // caller revokes the token it was handed.
        User actor = userRepository.findById(verified.impersonatorUserId()).orElse(null);
        User target = targetUsername == null ? null : userRepository.findByUsername(targetUsername).orElse(null);
        if (actor != null && target != null) {
            recordEnd(actor, target, ENDED_IMPERSONATION_OF + " (" + reason + ")", impersonationTokenJti);
        }
    }

    /**
     * Whether the sign-in session a start was sent from has ended since the
     * request was admitted: its session was revoked, or its token was (a
     * sign-out revokes both).
     */
    private boolean originSessionEnded(String bearerJwt, String originSessionId) {
        if (originSessionId != null && tokenBlacklistService.isSessionRevoked(originSessionId)) {
            return true;
        }
        if (bearerJwt == null || bearerJwt.isBlank()) {
            return false;
        }
        try {
            String jti = tokenProvider.getJtiFromToken(bearerJwt);
            return jti != null && tokenBlacklistService.isBlacklisted(jti);
        } catch (RuntimeException unreadable) {
            return false;
        }
    }

    @Override
    @Transactional(readOnly = true)
    public ImpersonationActiveResponseDTO getActive() {
        ImpersonationContext ctx = ImpersonationContextHolder.get().orElse(null);
        if (ctx == null) {
            return ImpersonationActiveResponseDTO.builder().impersonating(false).build();
        }
        String username = SecurityUtils.getCurrentUsername();
        UUID targetId = username != null
            ? userRepository.findByUsername(username).map(User::getId).orElse(null)
            : null;
        // MVP-4b — surface the session expiry so the frontend can re-arm
        // its countdown on a page refresh. Tracker is the source of truth
        // (it stored the expiry at start time); the JWT also carries an
        // exp claim but going through the tracker keeps the DTO aligned
        // with what /auth/refresh checks against.
        Instant expiresAt = sessionTracker.get(ctx.impersonatorUserId())
            .map(ImpersonationSessionTracker.ImpersonationSessionInfo::expiresAt)
            .orElse(null);
        return ImpersonationActiveResponseDTO.builder()
            .impersonating(true)
            .impersonatorUserId(ctx.impersonatorUserId())
            .impersonatorUsername(ctx.impersonatorUsername())
            .targetUserId(targetId)
            .targetUsername(username)
            .expiresAt(expiresAt)
            .build();
    }

    /** Revokes the support-session token presented at stop, or the stop fails: see {@link #revokeOrFail}. */
    private void revokePresentedSupportToken(String bearerJwt) {
        if (bearerJwt == null || bearerJwt.isBlank()) {
            return;
        }
        String jti = tokenProvider.getJtiFromToken(bearerJwt);
        if (jti == null || jti.isBlank()) {
            return;
        }
        revokeOrFail(jti, tokenProvider.getExpiration(bearerJwt).getTime());
    }

    /**
     * Revokes the token of a support session that is ending. A write that fails is tried once
     * more. When it fails again the session has not ended: the caller keeps it registered and
     * gets a {@link SupportSessionNotEndedException}. The token is refused all the same: the
     * revocation is held by this instance until the store takes it
     * ({@link TokenBlacklistService#holdRevocation}).
     */
    private void revokeOrFail(String jti, long expirationMs) {
        com.example.hms.security.SupportTokenRevocation.revokeOrHold(tokenBlacklistService, jti, expirationMs);
    }

    /**
     * The super admin's own token at start: revoked, tried once more when the write fails, and
     * held by this instance until the store takes it when it fails again
     * ({@link TokenBlacklistService#holdRevocation}), so it is refused either way. The start goes
     * on: the support token is the session from now on. An unreadable token is left alone.
     */
    private void revokeOriginalToken(String bearerJwt) {
        if (bearerJwt == null || bearerJwt.isBlank()) {
            return;
        }
        String jti;
        long expirationMs;
        try {
            jti = tokenProvider.getJtiFromToken(bearerJwt);
            if (jti == null || jti.isBlank()) {
                return;
            }
            expirationMs = tokenProvider.getExpiration(bearerJwt).getTime();
        } catch (RuntimeException unreadable) {
            log.warn("[IMPERSONATION] The super admin's token at start could not be read — {}",
                unreadable.getClass().getSimpleName());
            return;
        }
        try {
            revokeOrFail(jti, expirationMs);
        } catch (SupportSessionNotEndedException held) {
            // Held by this instance until the store takes it: refused either way, and the start goes on.
            log.warn("[IMPERSONATION] The super admin's token at start is held until the store takes it");
        }
    }

    private User resolveCurrentSuperAdmin() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated()) {
            throw new UnauthorizedException("Not authenticated");
        }
        boolean hasSuperAdmin = auth.getAuthorities().stream()
            .map(GrantedAuthority::getAuthority)
            .anyMatch(ROLE_SUPER_ADMIN::equalsIgnoreCase);
        if (!hasSuperAdmin) {
            throw new UnauthorizedException("Caller is not a super admin");
        }
        String username = auth.getName();
        return userRepository.findByUsername(username)
            .orElseThrow(() -> new UnauthorizedException(
                "Super-admin actor user record not found for " + username));
    }

    /**
     * The actor's MFA step-up through the shared one (MfaService#requireStepUp):
     * a current TOTP code or an unused backup code; a refusal is 403 with a
     * reason code, audited there. {@code true} when a code was verified,
     * {@code false} for the audited non-strict bypass of an unenrolled actor.
     */
    private boolean verifyMfaStepUp(UUID actorId, String mfaToken) {
        if (mfaService.requireStepUp(actorId, mfaToken, "impersonation start", requireMfaStrict)) {
            return true;
        }
        // Unenrolled actor — let it through but audit the bypass.
        try {
            auditEventLogService.logEvent(AuditEventRequestDTO.builder()
                .userId(actorId)
                .eventType(AuditEventType.SECURITY_ALERT_TRIGGERED)
                .eventDescription("Impersonation start performed without MFA step-up "
                    + "(actor not enrolled, non-strict mode).")
                .entityType(ENTITY_TYPE_USER)
                .status(AuditStatus.SUCCESS)
                .build());
        } catch (RuntimeException ex) {
            log.error("[IMPERSONATION] Failed to audit MFA-bypass event", ex);
        }
        return false;
    }

    /** Best effort. Returns whether the row was written. */
    private boolean emitBoundaryAudit(User actor, User target, AuditEventType type, String description) {
        try {
            return auditEventLogService.logEvent(AuditEventRequestDTO.builder()
                .userId(actor.getId())
                .userName(actor.getUsername())
                .eventType(type)
                .eventDescription(description)
                .entityType(ENTITY_TYPE_USER)
                .resourceId(target.getId().toString())
                .subjectUserId(target.getId())
                .resourceName(AuditSubjectRef.USERNAME)
                .status(AuditStatus.SUCCESS)
                .impersonatorUserId(actor.getId())
                .impersonatorUsername(actor.getUsername())
                .build()) != null;
        } catch (RuntimeException ex) {
            log.error("[IMPERSONATION] Failed to emit boundary audit event {}", type, ex);
            return false;
        }
    }
}

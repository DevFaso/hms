package com.example.hms.security;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory registry of currently-active support-impersonation sessions
 * (MVP-4 — see docs/super-admin-gaps.md, Copilot review fix #4).
 *
 * <p>A super admin can hold at most one session at a time, so the map is
 * keyed on {@code impersonatorUserId}. Three call sites consult the
 * tracker:
 *
 * <ul>
 *   <li>{@code SupportImpersonationServiceImpl.start} — rejects a new
 *       session when one is already active for the caller, then registers
 *       the new one after the original access token's JTI has been
 *       blacklisted.</li>
 *   <li>{@code SupportImpersonationServiceImpl.stop} — unregisters the
 *       session and blacklists the impersonation token's JTI.</li>
 *   <li>{@code AuthController.refreshToken} — refuses to mint a new
 *       super-admin access token from the original refresh cookie while
 *       the user has an active impersonation session, closing the
 *       privilege-escalation hole where a 401 on the impersonation
 *       token would otherwise auto-refresh into a fresh super-admin
 *       token without an {@code IMPERSONATION_ENDED} audit boundary.</li>
 * </ul>
 *
 * <p>Entries are evicted lazily on read once their {@code expiresAt} has
 * passed. This keeps the implementation lock-free and avoids a scheduled
 * sweep — the worst case is one stale entry sitting in memory until the
 * next read for that user, which is fine because every consumer
 * re-checks {@code expiresAt} before treating the session as active.
 */
@Slf4j
@Component
public class ImpersonationSessionTracker {

    private final Map<UUID, ImpersonationSessionInfo> active = new ConcurrentHashMap<>();

    /**
     * Register a new impersonation session. Returns {@code false} if the
     * caller already has an active (non-expired) session — the caller
     * should reject the start request rather than overwriting.
     */
    public boolean register(UUID impersonatorUserId,
                            UUID targetUserId,
                            String impersonationTokenJti,
                            Instant expiresAt) {
        return register(impersonatorUserId, targetUserId, impersonationTokenJti, expiresAt, null);
    }

    /**
     * As {@link #register(UUID, UUID, String, Instant)}, remembering the
     * sign-in session ({@code sid}) of the super admin the support session
     * was started from, so that session ending ends the support session too
     * ({@link #findByOriginSession}).
     */
    public boolean register(UUID impersonatorUserId,
                            UUID targetUserId,
                            String impersonationTokenJti,
                            Instant expiresAt,
                            String originSessionId) {
        Objects.requireNonNull(impersonatorUserId, "impersonatorUserId is required");
        Objects.requireNonNull(targetUserId, "targetUserId is required");
        Objects.requireNonNull(expiresAt, "expiresAt is required");
        cleanupIfExpired(impersonatorUserId);
        ImpersonationSessionInfo created = new ImpersonationSessionInfo(
            impersonatorUserId, targetUserId, impersonationTokenJti, expiresAt, originSessionId);
        ImpersonationSessionInfo prior = active.putIfAbsent(impersonatorUserId, created);
        if (prior != null) {
            log.warn("[IMPERSONATION] Refused to register a second session for impersonator {} — existing session targets {} (expires {})",
                impersonatorUserId, prior.targetUserId(), prior.expiresAt());
            return false;
        }
        return true;
    }

    /** Whether {@code userId} has a non-expired impersonation session. */
    public boolean hasActive(UUID userId) {
        if (userId == null) return false;
        cleanupIfExpired(userId);
        return active.containsKey(userId);
    }

    public Optional<ImpersonationSessionInfo> get(UUID userId) {
        if (userId == null) return Optional.empty();
        cleanupIfExpired(userId);
        return Optional.ofNullable(active.get(userId));
    }

    /** Whether {@code info} is still the registered session of its super admin, and not one registered since. */
    public boolean isRegistered(ImpersonationSessionInfo info) {
        return info != null && info.equals(active.get(info.impersonatorUserId()));
    }

    /**
     * Remove the impersonator's session only if it is still {@code expected}:
     * whoever ends or withdraws a session removes that session, never a newer
     * one registered since. The only way out of the registry besides expiry:
     * there is no removal by user id alone.
     *
     * @return whether {@code expected} was the registered session and is now removed
     */
    public boolean unregister(UUID impersonatorUserId, ImpersonationSessionInfo expected) {
        if (impersonatorUserId == null || expected == null) return false;
        return active.remove(impersonatorUserId, expected);
    }

    /**
     * The non-expired support session started from the sign-in session
     * {@code originSessionId}, if any. A handful of entries at most (one per
     * super admin), so the scan is cheap.
     */
    public Optional<ImpersonationSessionInfo> findByOriginSession(String originSessionId) {
        if (originSessionId == null || originSessionId.isBlank()) return Optional.empty();
        Instant now = Instant.now();
        return active.values().stream()
            .filter(info -> originSessionId.equals(info.originSessionId()))
            .filter(info -> !now.isAfter(info.expiresAt()))
            .findFirst();
    }

    /** The non-expired support session whose token is {@code jti}, if any. */
    public Optional<ImpersonationSessionInfo> findByTokenJti(String jti) {
        if (jti == null || jti.isBlank()) return Optional.empty();
        Instant now = Instant.now();
        return active.values().stream()
            .filter(info -> jti.equals(info.impersonationTokenJti()))
            .filter(info -> !now.isAfter(info.expiresAt()))
            .findFirst();
    }

    private void cleanupIfExpired(UUID userId) {
        ImpersonationSessionInfo info = active.get(userId);
        if (info != null && Instant.now().isAfter(info.expiresAt())) {
            active.remove(userId, info);
        }
    }

    public record ImpersonationSessionInfo(
        UUID impersonatorUserId,
        UUID targetUserId,
        String impersonationTokenJti,
        Instant expiresAt,
        String originSessionId
    ) {}
}

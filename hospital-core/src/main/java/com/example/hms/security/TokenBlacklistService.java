package com.example.hms.security;

/**
 * Service for blacklisting revoked JWT token IDs (jti).
 * Tokens are stored until their natural expiration, after which they
 * are automatically evicted since they would fail signature validation anyway.
 */
public interface TokenBlacklistService {

    /**
     * Blacklist a token by its jti claim.
     *
     * @param jti           the JWT ID
     * @param expirationMs  the token's expiration timestamp in epoch millis;
     *                      used to auto-evict the entry once the token would
     *                      have expired naturally
     */
    void blacklist(String jti, long expirationMs);

    /**
     * For a revocation the store would not take ({@link #blacklist} failed, also when tried
     * again): {@code jti} is refused by this instance from now on ({@link #isBlacklisted}
     * answers {@code true}, whatever the store says), and it is written to the store as soon
     * as the store takes it, until {@code expirationMs}. Never throws. An in-memory store
     * cannot refuse a write, so by default this is {@link #blacklist}.
     */
    default void holdRevocation(String jti, long expirationMs) {
        blacklist(jti, expirationMs);
    }

    /**
     * Whether this instance still has a held revocation of {@code jti} to finish
     * ({@link #holdRevocation}): the store has not taken it yet, or what waited for it
     * ({@link HeldRevocationWritten}) is to be tried again. {@code false} for a store that cannot
     * refuse a write.
     */
    default boolean isRevocationHeld(String jti) {
        return false;
    }

    /**
     * A held revocation ({@link #holdRevocation}) is in the store now: what waited for it can be
     * finished. A listener that throws has not finished: the event is published again on the next
     * run, until the revocation expires.
     */
    record HeldRevocationWritten(String jti) {
    }

    /**
     * Check whether a token has been blacklisted.
     */
    boolean isBlacklisted(String jti);

    /**
     * Spend a single-use token: blacklist {@code jti} only if it is not
     * already, atomically. {@code true} for the one caller that spent it,
     * {@code false} for every other (and for a blank jti or an expired token).
     * The Redis store is atomic across instances; the in-memory one only
     * within its JVM, so a multi-instance deployment needs Redis.
     */
    boolean claim(String jti, long expirationMs);

    /**
     * Records that the refresh token {@code jti} was just rotated, for
     * {@code graceMs}. Another tab of the same browser that refreshed with the
     * same cookie a moment later is then told "superseded, retry" (409)
     * instead of "replayed, sign in again" (401), which would sign out every
     * tab: the browser already holds the rotated cookie.
     */
    void markRotated(String jti, long graceMs);

    /** {@code jti} was rotated within its grace period ({@link #markRotated}). */
    boolean wasRecentlyRotated(String jti);

    /**
     * Undoes {@link #claim} and {@link #markRotated} for {@code jti}: the
     * caller claimed a refresh token but failed before issuing its successor,
     * so the old token must stay usable rather than strand the session. Only
     * the claim's own entry is removed: if {@link #blacklist} revoked the jti
     * meanwhile (a logout), that revocation stands.
     */
    void release(String jti);

    /**
     * The store key of a revoked sign-in session: never a jti (jtis are bare
     * UUIDs), so a session and a token cannot collide.
     */
    String SESSION_KEY_PREFIX = "sid:";

    /**
     * QA D2184: revokes the whole sign-in session {@code sessionId}
     * ({@link JwtTokenProvider#SESSION_ID_CLAIM}): every access and refresh
     * token of it, including ones a refresh superseded and the logout never
     * saw, is refused from now on. Kept until {@code expirationMs}, by which
     * time no token of the session can still be alive. A blank id is ignored.
     */
    default void revokeSession(String sessionId, long expirationMs) {
        if (sessionId == null || sessionId.isBlank()) {
            return;
        }
        blacklist(SESSION_KEY_PREFIX + sessionId, expirationMs);
    }

    /** Whether the sign-in session {@code sessionId} was revoked ({@link #revokeSession}); {@code false} for a blank id. */
    default boolean isSessionRevoked(String sessionId) {
        return sessionId != null && !sessionId.isBlank() && isBlacklisted(SESSION_KEY_PREFIX + sessionId);
    }

    /**
     * Marks the sign-in session {@code sessionId} as locked (the idle lock
     * screen is up) since {@code lockedAtMs}, until {@link #unlockSession} or
     * {@code expirationMs}. While it is locked the filters admit only the
     * requests of {@link SessionLockGate}. A blank id is ignored.
     */
    void lockSession(String sessionId, long lockedAtMs, long expirationMs);

    /** Whether the session's screen is locked ({@link #lockSession}); {@code false} for a blank id. */
    boolean isSessionLocked(String sessionId);

    /** When the session was locked, in epoch milliseconds, or {@code null} when it is not locked. */
    Long sessionLockedAt(String sessionId);

    /**
     * Lifts the lock of {@code sessionId}: its holder authenticated again. The
     * time of the unlock is kept ({@link #sessionUnlockedAt}) for as long as a
     * token of the session can live, so another tab of the session that still
     * remembers the lock can tell it was lifted after it (QA D4805).
     */
    void unlockSession(String sessionId);

    /** How long an unlock is remembered: the refresh token's longest life. */
    long UNLOCK_REMEMBERED_MS = 7L * 24 * 60 * 60 * 1000;

    /** When the session's lock was last lifted, in epoch milliseconds, or {@code null}. */
    default Long sessionUnlockedAt(String sessionId) {
        return null;
    }
}

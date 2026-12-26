package com.example.hms.security;

import com.example.hms.exception.SupportSessionNotEndedException;
import lombok.extern.slf4j.Slf4j;

/**
 * Revokes a token of a support session (or the super admin's token at its start): a write that
 * fails is tried once more, and when it fails again the revocation is held by this instance until
 * the store takes it ({@link TokenBlacklistService#holdRevocation}), so the token is refused
 * either way. The one place that sequence lives.
 */
@Slf4j
public final class SupportTokenRevocation {

    private SupportTokenRevocation() {
    }

    /**
     * Revokes {@code jti}, tried twice; held when both writes fail.
     *
     * @throws SupportSessionNotEndedException when both writes failed (the revocation is held):
     *     a support session whose token is not known revoked has not ended
     */
    public static void revokeOrHold(TokenBlacklistService store, String jti, long expirationMs) {
        writeOrHold(store, () -> store.blacklist(jti, expirationMs), jti, expirationMs);
    }

    /**
     * As {@link #revokeOrHold}, for the whole sign-in session {@code sessionId}
     * ({@link TokenBlacklistService#revokeSession}).
     *
     * @throws SupportSessionNotEndedException when both writes failed (the revocation is held)
     */
    public static void revokeSessionOrHold(TokenBlacklistService store, String sessionId, long expirationMs) {
        writeOrHold(store, () -> store.revokeSession(sessionId, expirationMs),
                TokenBlacklistService.SESSION_KEY_PREFIX + sessionId, expirationMs);
    }

    private static void writeOrHold(TokenBlacklistService store, Runnable write, String key, long expirationMs) {
        try {
            write.run();
            return;
        } catch (RuntimeException first) {
            log.warn("[SUPPORT-TOKEN] Could not revoke a support-session token, trying once more: {}",
                    first.getClass().getSimpleName());
        }
        try {
            write.run();
        } catch (RuntimeException second) {
            log.warn("[SUPPORT-TOKEN] Could not revoke a support-session token: held until the store takes it: {}",
                    second.getClass().getSimpleName());
            store.holdRevocation(key, expirationMs);
            throw new SupportSessionNotEndedException(second);
        }
    }
}

package com.example.hms.security;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;

/**
 * Redis-backed token blacklist. Replaces {@link InMemoryTokenBlacklistService}
 * when {@code app.redis.token-blacklist.enabled=true}.
 *
 * <p>Entries use Redis TTL so no scheduled eviction is required. Blacklist
 * state is shared across application instances, which is mandatory for
 * horizontal scaling.
 *
 * <p>Key schema: {@code hms:blacklist:jti:<jti>} → expiration epoch-millis
 * (as a string). TTL is derived from the supplied expiration timestamp.
 */
@Slf4j
@Service
@ConditionalOnProperty(name = "app.redis.token-blacklist.enabled", havingValue = "true")
@Primary
public class RedisTokenBlacklistService implements TokenBlacklistService {

    private static final String KEY_PREFIX = "hms:blacklist:jti:";
    private static final String ROTATED_PREFIX = "hms:rotated:jti:";
    /** A claim's value carries this prefix, a revocation's does not: release removes only the former. */
    private static final String CLAIM_VALUE_PREFIX = "claim:";
    /** Delete the key only if it still holds a claim's value, not a revocation's (atomic). */
    private static final org.springframework.data.redis.core.script.RedisScript<Long> RELEASE_CLAIM =
        new org.springframework.data.redis.core.script.DefaultRedisScript<>(
            "local v = redis.call('get', KEYS[1]) "
                + "if v and string.sub(v, 1, string.len(ARGV[1])) == ARGV[1] then return redis.call('del', KEYS[1]) "
                + "else return 0 end",
            Long.class);

    private final StringRedisTemplate redisTemplate;

    /**
     * Revocations Redis would not take (jti to expiration, epoch-millis): refused by this
     * instance whatever Redis says, and written to Redis as soon as it takes them
     * ({@link #writeHeldRevocations}). Per instance and lost on a restart, as the tokens
     * they name are short-lived; the write to Redis is what reaches the other instances.
     */
    private final java.util.Map<String, Long> heldRevocations = new java.util.concurrent.ConcurrentHashMap<>();

    public RedisTokenBlacklistService(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    @Override
    public void holdRevocation(String jti, long expirationMs) {
        if (jti == null || jti.isBlank() || expirationMs <= System.currentTimeMillis()) {
            return;
        }
        heldRevocations.merge(jti, expirationMs, Math::max);
        log.warn("[BLACKLIST-REDIS] A revocation Redis did not take is held by this instance until Redis takes it");
    }

    /** Writes the held revocations to Redis; stops at the first failure and tries again on the next run. */
    @org.springframework.scheduling.annotation.Scheduled(fixedDelayString = "${app.redis.token-blacklist.held-retry-ms:5000}")
    public void writeHeldRevocations() {
        long now = System.currentTimeMillis();
        for (var held : heldRevocations.entrySet()) {
            String jti = held.getKey();
            long expirationMs = held.getValue();
            if (expirationMs <= now) {
                heldRevocations.remove(jti, expirationMs);
                continue;
            }
            try {
                blacklist(jti, expirationMs);
            } catch (RuntimeException storeDown) {
                log.warn("[BLACKLIST-REDIS] {} held revocation(s) still not written: {}",
                    heldRevocations.size(), storeDown.getClass().getSimpleName());
                return;
            }
            heldRevocations.remove(jti, expirationMs);
        }
    }

    /** Held by this instance and not yet expired: refused without asking Redis. */
    private boolean isHeld(String jti) {
        Long expirationMs = heldRevocations.get(jti);
        if (expirationMs == null) {
            return false;
        }
        if (expirationMs > System.currentTimeMillis()) {
            return true;
        }
        heldRevocations.remove(jti, expirationMs);
        return false;
    }

    @Override
    public void blacklist(String jti, long expirationMs) {
        if (jti == null || jti.isBlank()) {
            return;
        }
        long ttlMs = expirationMs - System.currentTimeMillis();
        if (ttlMs <= 0) {
            // Token already expired — no need to store.
            return;
        }
        String key = KEY_PREFIX + jti;
        redisTemplate.opsForValue().set(key, Long.toString(expirationMs), Duration.ofMillis(ttlMs));
        log.debug("[BLACKLIST-REDIS] Token jti={} blacklisted ttlMs={}", jti, ttlMs);
    }

    /** SET NX with the token's remaining lifetime: one winner across every instance. */
    @Override
    public boolean claim(String jti, long expirationMs) {
        if (jti == null || jti.isBlank()) {
            return false;
        }
        long ttlMs = expirationMs - System.currentTimeMillis();
        if (ttlMs <= 0) {
            return false;
        }
        return Boolean.TRUE.equals(redisTemplate.opsForValue()
            .setIfAbsent(KEY_PREFIX + jti, CLAIM_VALUE_PREFIX + expirationMs, Duration.ofMillis(ttlMs)));
    }

    @Override
    public void markRotated(String jti, long graceMs) {
        if (jti == null || jti.isBlank() || graceMs <= 0) {
            return;
        }
        redisTemplate.opsForValue().set(ROTATED_PREFIX + jti, "1", Duration.ofMillis(graceMs));
    }

    @Override
    public void release(String jti) {
        if (jti == null || jti.isBlank()) {
            return;
        }
        // One atomic call: delete only if the value is still a claim's.
        redisTemplate.execute(RELEASE_CLAIM, java.util.List.of(KEY_PREFIX + jti), CLAIM_VALUE_PREFIX);
        redisTemplate.delete(ROTATED_PREFIX + jti);
    }

    @Override
    public boolean wasRecentlyRotated(String jti) {
        if (jti == null || jti.isBlank()) {
            return false;
        }
        return Boolean.TRUE.equals(redisTemplate.hasKey(ROTATED_PREFIX + jti));
    }

    @Override
    public boolean isBlacklisted(String jti) {
        if (jti == null || jti.isBlank()) {
            return false;
        }
        if (isHeld(jti)) {
            return true;
        }
        return Boolean.TRUE.equals(redisTemplate.hasKey(KEY_PREFIX + jti));
    }

    private static final String LOCK_PREFIX = "hms:session-lock:";

    @Override
    public void lockSession(String sessionId, long lockedAtMs, long expirationMs) {
        long ttlMs = expirationMs - System.currentTimeMillis();
        if (sessionId == null || sessionId.isBlank() || ttlMs <= 0) {
            return;
        }
        redisTemplate.opsForValue().set(LOCK_PREFIX + sessionId, Long.toString(lockedAtMs), Duration.ofMillis(ttlMs));
    }

    @Override
    public boolean isSessionLocked(String sessionId) {
        return sessionLockedAt(sessionId) != null;
    }

    @Override
    public Long sessionLockedAt(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return null;
        }
        String value = redisTemplate.opsForValue().get(LOCK_PREFIX + sessionId);
        if (value == null) {
            return null;
        }
        try {
            return Long.valueOf(value);
        } catch (NumberFormatException unreadable) {
            return 0L; // locked, at an unknown time: stays locked
        }
    }

    @Override
    public void unlockSession(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return;
        }
        redisTemplate.delete(LOCK_PREFIX + sessionId);
        redisTemplate.opsForValue().set(UNLOCK_PREFIX + sessionId, Long.toString(System.currentTimeMillis()),
            Duration.ofMillis(UNLOCK_REMEMBERED_MS));
    }

    private static final String UNLOCK_PREFIX = "hms:session-unlock:";

    @Override
    public Long sessionUnlockedAt(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return null;
        }
        String value = redisTemplate.opsForValue().get(UNLOCK_PREFIX + sessionId);
        if (value == null) {
            return null;
        }
        try {
            return Long.valueOf(value);
        } catch (NumberFormatException unreadable) {
            return null; // an unlock at an unknown time proves nothing
        }
    }
}

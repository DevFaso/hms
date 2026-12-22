package com.example.hms.security;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RedisTokenBlacklistServiceTest {

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private ValueOperations<String, String> valueOps;

    @InjectMocks
    private RedisTokenBlacklistService service;

    @BeforeEach
    void setUp() {
        // Lenient stubbing via lenient() isn't needed because tests that touch
        // opsForValue call this in their own setup.
    }

    @Test
    void blacklistShouldStoreWithPositiveTtl() {
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        long expiration = System.currentTimeMillis() + 60_000;

        service.blacklist("jti-1", expiration);

        verify(valueOps)
                .set(org.mockito.ArgumentMatchers.eq("hms:blacklist:jti:jti-1"),
                        org.mockito.ArgumentMatchers.eq(Long.toString(expiration)),
                        any(Duration.class));
    }

    @Test
    void blacklistShouldSkipAlreadyExpiredToken() {
        long expiration = System.currentTimeMillis() - 1000;

        service.blacklist("jti-expired", expiration);

        verify(redisTemplate, never()).opsForValue();
    }

    @Test
    void blacklistShouldIgnoreNullOrBlankJti() {
        service.blacklist(null, System.currentTimeMillis() + 60_000);
        service.blacklist("", System.currentTimeMillis() + 60_000);
        service.blacklist("   ", System.currentTimeMillis() + 60_000);

        verify(redisTemplate, never()).opsForValue();
    }

    @Test
    void isBlacklistedShouldReturnTrueWhenKeyExists() {
        when(redisTemplate.hasKey("hms:blacklist:jti:jti-1")).thenReturn(true);

        assertThat(service.isBlacklisted("jti-1")).isTrue();
    }

    @Test
    void isBlacklistedShouldReturnFalseWhenKeyMissing() {
        when(redisTemplate.hasKey(anyString())).thenReturn(false);

        assertThat(service.isBlacklisted("jti-missing")).isFalse();
    }

    @Test
    void isBlacklistedShouldReturnFalseWhenRedisReturnsNull() {
        when(redisTemplate.hasKey(anyString())).thenReturn(null);

        assertThat(service.isBlacklisted("jti-null")).isFalse();
    }

    @Test
    void isBlacklistedShouldReturnFalseForNullOrBlankJti() {
        assertThat(service.isBlacklisted(null)).isFalse();
        assertThat(service.isBlacklisted("")).isFalse();
        assertThat(service.isBlacklisted("   ")).isFalse();

        verify(redisTemplate, never()).hasKey(anyString());
    }

    @Test
    void claimIsASetIfAbsent_soOnlyOneCallerWinsAcrossInstances() {
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        long expiration = System.currentTimeMillis() + 60_000;
        when(valueOps.setIfAbsent(org.mockito.ArgumentMatchers.eq("hms:blacklist:jti:jti-1"),
                org.mockito.ArgumentMatchers.eq("claim:" + expiration), any(Duration.class)))
                .thenReturn(true, false);

        assertThat(service.claim("jti-1", expiration)).isTrue();
        assertThat(service.claim("jti-1", expiration)).isFalse();
    }

    @Test
    void claimNeverStoresAnExpiredToken() {
        assertThat(service.claim("jti-expired", System.currentTimeMillis() - 1000)).isFalse();

        verify(redisTemplate, never()).opsForValue();
    }

    @Test
    void releaseIsOneAtomicCompareAndDelete_onTheClaimPrefix() {
        service.release("jti-c");

        // The script deletes only a value that starts with the claim prefix,
        // so a logout's revocation (a bare expiry) is never removed.
        verify(redisTemplate).execute(
            org.mockito.ArgumentMatchers.<org.springframework.data.redis.core.script.RedisScript<Long>>any(),
            org.mockito.ArgumentMatchers.eq(java.util.List.of("hms:blacklist:jti:jti-c")),
            org.mockito.ArgumentMatchers.<Object>eq("claim:"));
        verify(redisTemplate, never()).opsForValue();
        verify(redisTemplate).delete("hms:rotated:jti:jti-c");
    }

    @Test
    void aHeldRevocationIsRefusedWhileRedisIsDownAndWrittenOnceRedisIsBack() {
        long expiration = System.currentTimeMillis() + 60_000;
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        doThrow(new org.springframework.data.redis.RedisConnectionFailureException("down"))
                .doNothing()
                .when(valueOps).set(org.mockito.ArgumentMatchers.eq("hms:blacklist:jti:held-jti"),
                        anyString(), any(Duration.class));

        service.holdRevocation("held-jti", expiration);

        // Refused without asking Redis, which cannot answer.
        assertThat(service.isBlacklisted("held-jti")).isTrue();
        verify(redisTemplate, never()).hasKey(anyString());

        // Redis still down: kept and still refused.
        service.writeHeldRevocations();
        assertThat(service.isBlacklisted("held-jti")).isTrue();

        // Redis back: written, and no longer held here (Redis answers for it, on every instance).
        service.writeHeldRevocations();
        verify(valueOps, times(2)).set(
                org.mockito.ArgumentMatchers.eq("hms:blacklist:jti:held-jti"),
                org.mockito.ArgumentMatchers.eq(Long.toString(expiration)), any(Duration.class));
        when(redisTemplate.hasKey("hms:blacklist:jti:held-jti")).thenReturn(true);
        assertThat(service.isBlacklisted("held-jti")).isTrue();
        verify(redisTemplate).hasKey("hms:blacklist:jti:held-jti");
        service.writeHeldRevocations();
        verify(valueOps, times(2)).set(
                org.mockito.ArgumentMatchers.eq("hms:blacklist:jti:held-jti"), anyString(), any(Duration.class));
    }

    @Test
    void aHeldRevocationIsDroppedOnceItsTokenHasExpired() {
        service.holdRevocation("expired-jti", System.currentTimeMillis() - 1);
        when(redisTemplate.hasKey(anyString())).thenReturn(false);

        assertThat(service.isBlacklisted("expired-jti")).isFalse();
        service.writeHeldRevocations();
        verify(redisTemplate, never()).opsForValue();
    }
}

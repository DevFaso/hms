package com.example.hms.security;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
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

    /** The meters of the service under test: a gauge belongs to the first that registers it. */
    private io.micrometer.core.instrument.simple.SimpleMeterRegistry meters;
    private final java.util.List<Object> published = new java.util.ArrayList<>();
    private RedisTokenBlacklistService service;

    private RedisTokenBlacklistService holdingAtMost(int maxHeld) {
        meters = new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
        org.springframework.beans.factory.support.StaticListableBeanFactory beans =
            new org.springframework.beans.factory.support.StaticListableBeanFactory();
        beans.addBean("meters", meters);
        return new RedisTokenBlacklistService(redisTemplate,
            beans.getBeanProvider(io.micrometer.core.instrument.MeterRegistry.class), published::add, maxHeld);
    }

    @BeforeEach
    void setUp() {
        service = holdingAtMost(10);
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
    void aHeldRevocationSaysWhenItIsWrittenAndNotBefore() {
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        doThrow(new org.springframework.data.redis.RedisConnectionFailureException("down"))
                .doNothing()
                .when(valueOps).set(anyString(), anyString(), any(Duration.class));
        service.holdRevocation("held-jti", System.currentTimeMillis() + 60_000);
        assertThat(service.isRevocationHeld("held-jti")).isTrue();
        assertThat(meters.get(RedisTokenBlacklistService.HELD_METRIC).gauge().value()).isEqualTo(1);

        service.writeHeldRevocations();
        assertThat(published).isEmpty();
        assertThat(service.isRevocationHeld("held-jti")).isTrue();

        service.writeHeldRevocations();
        assertThat(published).containsExactly(new TokenBlacklistService.HeldRevocationWritten("held-jti"));
        assertThat(service.isRevocationHeld("held-jti")).isFalse();
        assertThat(meters.get(RedisTokenBlacklistService.HELD_METRIC).gauge().value()).isZero();
    }

    /** A service whose follow-ups fail while {@code databaseDown} says so. */
    private RedisTokenBlacklistService withFollowUpsThatFailWhile(java.util.function.BooleanSupplier databaseDown) {
        return new RedisTokenBlacklistService(redisTemplate,
            new org.springframework.beans.factory.support.StaticListableBeanFactory()
                .getBeanProvider(io.micrometer.core.instrument.MeterRegistry.class),
            event -> {
                published.add(event);
                if (databaseDown.getAsBoolean()) {
                    throw new IllegalStateException("database down");
                }
            }, 10);
    }

    @Test
    void aFollowUpThatFailsIsPublishedAgainUntilItIsDone() {
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        service = withFollowUpsThatFailWhile(() -> published.size() == 1);
        service.holdRevocation("jti-a", System.currentTimeMillis() + 60_000);

        service.writeHeldRevocations();
        assertThat(service.isRevocationHeld("jti-a")).isTrue();

        service.writeHeldRevocations();
        assertThat(service.isRevocationHeld("jti-a")).isFalse();
        service.writeHeldRevocations();
        assertThat(published).hasSize(2)
            .containsOnly(new TokenBlacklistService.HeldRevocationWritten("jti-a"));
    }

    @Test
    void failingFollowUpsLeaveNoHeldRevocationUnwrittenAndWaitForTheNextRun() {
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        service = withFollowUpsThatFailWhile(() -> true);
        for (int i = 0; i < 6; i++) {
            service.holdRevocation("jti-" + i, System.currentTimeMillis() + 60_000);
        }

        service.writeHeldRevocations();

        // Every one is in Redis, once; the follow-ups stopped after three failures in a row.
        for (int i = 0; i < 6; i++) {
            verify(valueOps).set(org.mockito.ArgumentMatchers.eq("hms:blacklist:jti:jti-" + i),
                anyString(), any(Duration.class));
        }
        assertThat(published).hasSize(3);

        // The next run starts with those not tried yet.
        service.writeHeldRevocations();
        assertThat(published).hasSize(6).doesNotHaveDuplicates();
        verify(valueOps, times(6)).set(anyString(), anyString(), any(Duration.class));
    }

    @Test
    void aWrittenRevocationWaitingForItsFollowUpTakesNoPlaceAmongTheHeld() {
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        meters = new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
        org.springframework.beans.factory.support.StaticListableBeanFactory beans =
            new org.springframework.beans.factory.support.StaticListableBeanFactory();
        beans.addBean("meters", meters);
        service = new RedisTokenBlacklistService(redisTemplate,
            beans.getBeanProvider(io.micrometer.core.instrument.MeterRegistry.class),
            event -> {
                throw new IllegalStateException("database down");
            }, 1);
        service.holdRevocation("jti-written", System.currentTimeMillis() + 60_000);
        service.writeHeldRevocations();
        assertThat(service.isRevocationHeld("jti-written")).isTrue();

        service.holdRevocation("jti-new", System.currentTimeMillis() + 30_000);
        assertThat(service.isRevocationHeld("jti-new")).isTrue();
        assertThat(meters.get(RedisTokenBlacklistService.HELD_REFUSED_METRIC).functionCounter().count()).isZero();

        // Written too, though no more follow-ups are kept than the cap.
        service.writeHeldRevocations();
        verify(valueOps).set(org.mockito.ArgumentMatchers.eq("hms:blacklist:jti:jti-new"), anyString(), any(Duration.class));
        assertThat(service.isRevocationHeld("jti-new")).isFalse();
        assertThat(service.isRevocationHeld("jti-written")).isTrue();
    }

    @Test
    void whenFullTheOneThatExpiresSoonestGivesItsPlace() {
        service = holdingAtMost(2);
        long now = System.currentTimeMillis();
        service.holdRevocation("jti-soon", now + 60_000);
        service.holdRevocation("jti-later", now + 120_000);

        service.holdRevocation("jti-last", now + 180_000);
        // Expires before both that are held: this one is let go.
        service.holdRevocation("jti-short", now + 30_000);

        assertThat(service.isRevocationHeld("jti-soon")).isFalse();
        assertThat(service.isRevocationHeld("jti-later")).isTrue();
        assertThat(service.isRevocationHeld("jti-last")).isTrue();
        assertThat(service.isRevocationHeld("jti-short")).isFalse();
        assertThat(meters.get(RedisTokenBlacklistService.HELD_METRIC).gauge().value()).isEqualTo(2);
        assertThat(meters.get(RedisTokenBlacklistService.HELD_REFUSED_METRIC).functionCounter().count()).isEqualTo(2);
    }

    @Test
    void theHeldRevocationsNeverExceedTheirCap() {
        service = holdingAtMost(2);
        long later = System.currentTimeMillis() + 60_000;
        service.holdRevocation("jti-a", later);
        service.holdRevocation("jti-b", later);

        service.holdRevocation("jti-c", later);
        // One already held is still extended when full.
        service.holdRevocation("jti-a", later + 1);

        assertThat(service.isRevocationHeld("jti-c")).isFalse();
        assertThat(service.isRevocationHeld("jti-a")).isTrue();
        assertThat(service.isRevocationHeld("jti-b")).isTrue();
        assertThat(meters.get(RedisTokenBlacklistService.HELD_METRIC).gauge().value()).isEqualTo(2);
        assertThat(meters.get(RedisTokenBlacklistService.HELD_REFUSED_METRIC).functionCounter().count()).isEqualTo(1);
    }

    @Test
    void anExpiredHeldRevocationGivesItsPlaceUp() throws InterruptedException {
        service = holdingAtMost(1);
        service.holdRevocation("jti-short", System.currentTimeMillis() + 20);
        Thread.sleep(40);

        service.holdRevocation("jti-new", System.currentTimeMillis() + 60_000);

        assertThat(service.isRevocationHeld("jti-new")).isTrue();
        assertThat(meters.get(RedisTokenBlacklistService.HELD_REFUSED_METRIC).functionCounter().count()).isZero();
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

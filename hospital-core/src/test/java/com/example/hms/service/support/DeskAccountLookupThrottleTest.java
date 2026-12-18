package com.example.hms.service.support;

import com.example.hms.service.AuditEventLogService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

@DisplayName("The desk's link and duplicate-check budgets: taken atomically, apart, never without a desk user")
class DeskAccountLookupThrottleTest {

    private final DeskAccountLookupThrottle throttle = new DeskAccountLookupThrottle(
        Clock.fixed(Instant.parse("2026-12-17T08:00:00Z"), ZoneOffset.UTC), mock(AuditEventLogService.class));

    @Test
    @DisplayName("checks running at once never pass the duplicate-check budget together")
    void concurrentMatchChecksTakeAtMostTheBudget() throws Exception {
        assertThat(takenAtOnce(throttle::reserveMatchCheck, DeskAccountLookupThrottle.MAX_MATCH_CHECKS * 4))
            .isEqualTo(DeskAccountLookupThrottle.MAX_MATCH_CHECKS);
    }

    @Test
    @DisplayName("links running at once never pass the link budget together")
    void concurrentLinksTakeAtMostTheBudget() throws Exception {
        assertThat(takenAtOnce(throttle::reserveLinkAttempt, DeskAccountLookupThrottle.MAX_REFUSALS * 4))
            .isEqualTo(DeskAccountLookupThrottle.MAX_REFUSALS);
    }

    @Test
    @DisplayName("the two budgets are apart, and the link budget is the code steps' one")
    void theBudgetsAreApart() {
        UUID desk = UUID.randomUUID();
        for (int i = 0; i < DeskAccountLookupThrottle.MAX_MATCH_CHECKS; i++) {
            assertThat(throttle.reserveMatchCheck(desk)).isTrue();
        }
        assertThat(throttle.reserveMatchCheck(desk)).isFalse();
        assertThat(throttle.blocked(desk)).isFalse();
        for (int i = 0; i < DeskAccountLookupThrottle.MAX_REFUSALS; i++) {
            assertThat(throttle.reserveLinkAttempt(desk)).isTrue();
        }
        assertThat(throttle.reserveLinkAttempt(desk)).isFalse();
        assertThat(throttle.blocked(desk)).isTrue();
    }

    @Test
    @DisplayName("without a desk user nothing is taken, and nothing passes")
    void noDeskUserIsRefused() {
        assertThat(throttle.reserveMatchCheck(null)).isFalse();
        assertThat(throttle.reserveLinkAttempt(null)).isFalse();
    }

    private static int takenAtOnce(java.util.function.Predicate<UUID> reserve, int attempts) throws Exception {
        UUID desk = UUID.randomUUID();
        ExecutorService pool = Executors.newFixedThreadPool(16);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<Boolean>> results = new ArrayList<>();
            for (int i = 0; i < attempts; i++) {
                results.add(pool.submit(() -> {
                    start.await();
                    return reserve.test(desk);
                }));
            }
            start.countDown();
            int taken = 0;
            for (Future<Boolean> result : results) {
                if (Boolean.TRUE.equals(result.get(30, TimeUnit.SECONDS))) {
                    taken++;
                }
            }
            return taken;
        } finally {
            pool.shutdownNow();
        }
    }
}

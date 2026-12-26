package com.example.hms.security;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** A released failure leaves the counter where it was before that attempt, and earlier failures stand. */
class InMemoryLoginAttemptStoreReleaseTest {

    private static final int MAX = 5;
    private static final long WINDOW_MS = 60_000L;

    @Test
    void releasingTheLastAttempt_leavesTheEarlierFailuresCounted() {
        InMemoryLoginAttemptStore store = new InMemoryLoginAttemptStore();
        store.recordFailure("k", MAX, WINDOW_MS, WINDOW_MS);
        store.recordFailure("k", MAX, WINDOW_MS, WINDOW_MS);

        store.recordFailure("k", MAX, WINDOW_MS, WINDOW_MS);
        store.releaseFailure("k", MAX);

        assertThat(store.recordFailure("k", MAX, WINDOW_MS, WINDOW_MS)).isEqualTo(3);
    }

    @Test
    void releasingTheAttemptThatLocked_liftsTheLock() {
        InMemoryLoginAttemptStore store = new InMemoryLoginAttemptStore();
        for (int i = 0; i < MAX; i++) {
            store.recordFailure("k", MAX, WINDOW_MS, WINDOW_MS);
        }
        assertThat(store.remainingLockMs("k")).isPositive();

        store.releaseFailure("k", MAX);

        assertThat(store.remainingLockMs("k")).isZero();
    }
}

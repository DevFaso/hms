package com.example.hms.service.impl;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Collection;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

class LifecycleBlockedIdCacheConcurrencyTest {

    private final UUID suspended = UUID.randomUUID();
    private final AtomicLong clock = new AtomicLong(1_000_000L);
    private final CountDownLatch inLoader = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);
    private final AtomicInteger calls = new AtomicInteger();

    private void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(ex);
        }
    }

    @Test
    void aSecondReaderWaitsForTheRunningReload_andNeverPutsBackAnOlderList() throws Exception {
        Supplier<Collection<UUID>> loader = () -> {
            if (calls.incrementAndGet() == 1) {
                inLoader.countDown();
                await(release);
                return Set.of(suspended);
            }
            throw new IllegalStateException("database unavailable");
        };
        LifecycleBlockedIdCache cache = new LifecycleBlockedIdCache("hospital", loader, null, clock::get);

        CompletableFuture<Set<UUID>> first = CompletableFuture.supplyAsync(cache::get);
        await(inLoader);
        CompletableFuture<Set<UUID>> second = CompletableFuture.supplyAsync(cache::get);
        Thread.sleep(100);
        release.countDown();

        assertThat(first.get(10, TimeUnit.SECONDS)).containsExactly(suspended);
        assertThat(second.get(10, TimeUnit.SECONDS)).containsExactly(suspended);
        assertThat(cache.get()).containsExactly(suspended);
        assertThat(calls.get()).isEqualTo(1);
    }

    @Test
    void anInvalidationDuringAReload_leavesTheResultDue_soTheNextReadSeesTheChange() throws Exception {
        Supplier<Collection<UUID>> loader = () -> {
            if (calls.incrementAndGet() == 1) {
                inLoader.countDown();
                await(release);
                return Set.of();
            }
            return Set.of(suspended);
        };
        LifecycleBlockedIdCache cache = new LifecycleBlockedIdCache("hospital", loader, null, clock::get);

        CompletableFuture<Set<UUID>> first = CompletableFuture.supplyAsync(cache::get);
        await(inLoader);
        cache.invalidate();
        release.countDown();
        assertThat(first.get(10, TimeUnit.SECONDS)).isEmpty();

        assertThat(cache.get()).containsExactly(suspended);
        assertThat(calls.get()).isEqualTo(2);
    }
}

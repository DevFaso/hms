package com.example.hms.service.impl;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;

import java.util.Collection;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * The cached set of tenant ids (hospitals or organisations) in a blocked
 * lifecycle state, shared by {@link HospitalLifecycleStatusServiceImpl} and
 * {@link OrganizationLifecycleStatusServiceImpl}.
 *
 * <p>Refresh is lazy: a read after {@link #TTL_MILLIS} reloads from the
 * database. When a reload fails:
 * <ul>
 *   <li><b>after a good load</b> — the last good set is kept and served (a
 *       suspended tenant stays refused), and the reload is retried after
 *       {@link #RETRY_AFTER_FAILURE_MILLIS};</li>
 *   <li><b>before any good load</b> — the set is unknown. It is served as
 *       empty (nobody refused) and retried after
 *       {@link #RETRY_AFTER_FAILURE_MILLIS}, logged at ERROR. Refusing
 *       everyone instead would answer 423 to every user of every tenant on a
 *       database blip at start-up; and with the database down the request
 *       cannot authenticate anyway, so the open window is the length of the
 *       outage plus one retry.</li>
 * </ul>
 * Every failure increments {@value #FAILURE_METRIC} (tag {@code level}).
 *
 * <p>{@link #invalidate()} forces the next read to reload, but keeps the
 * current set as the fallback should that reload fail.
 */
@Slf4j
final class LifecycleBlockedIdCache {

    static final String FAILURE_METRIC = "hms.tenant.lifecycle.reload.failures";
    static final long TTL_MILLIS = 30_000L;
    static final long RETRY_AFTER_FAILURE_MILLIS = 5_000L;

    private final String level;
    private final Supplier<Collection<UUID>> loader;
    private final LongSupplier clock;
    private final Counter failures;
    private final AtomicReference<State> state = new AtomicReference<>(State.NEVER_LOADED);

    LifecycleBlockedIdCache(String level, Supplier<Collection<UUID>> loader,
                            MeterRegistry registry, LongSupplier clock) {
        this.level = level;
        this.loader = loader;
        this.clock = clock;
        this.failures = registry == null ? null
            : Counter.builder(FAILURE_METRIC)
                .description("Failed reloads of the blocked-tenant lifecycle list")
                .tag("level", level)
                .register(registry);
    }

    Set<UUID> get() {
        State current = state.get();
        if (clock.getAsLong() >= current.nextReloadAtMillis) {
            current = reload(current);
        }
        return current.ids;
    }

    void invalidate() {
        state.updateAndGet(s -> new State(s.ids, s.loaded, s.loadedAtMillis, Long.MIN_VALUE));
    }

    private State reload(State previous) {
        try {
            Set<UUID> ids = Set.copyOf(loader.get());
            long now = clock.getAsLong();
            State fresh = new State(ids, true, now, now + TTL_MILLIS);
            state.set(fresh);
            return fresh;
        } catch (RuntimeException ex) {
            if (failures != null) {
                failures.increment();
            }
            long now = clock.getAsLong();
            State kept = new State(previous.ids, previous.loaded, previous.loadedAtMillis,
                now + RETRY_AFTER_FAILURE_MILLIS);
            state.set(kept);
            if (previous.loaded) {
                log.warn("[TENANT-LIFECYCLE-STATUS] {} list reload failed; keeping the last good list "
                        + "({} blocked, loaded {} ms ago), retrying in {} ms: {}",
                    level, previous.ids.size(), now - previous.loadedAtMillis,
                    RETRY_AFTER_FAILURE_MILLIS, ex.getMessage());
            } else {
                log.error("[TENANT-LIFECYCLE-STATUS] {} list has never loaded and the reload failed; "
                        + "no {} is treated as suspended until it loads, retrying in {} ms: {}",
                    level, level, RETRY_AFTER_FAILURE_MILLIS, ex.getMessage());
            }
            return kept;
        }
    }

    private record State(Set<UUID> ids, boolean loaded, long loadedAtMillis, long nextReloadAtMillis) {
        static final State NEVER_LOADED = new State(Set.of(), false, 0L, Long.MIN_VALUE);
    }
}

package com.example.hms.service.watch;

import com.example.hms.enums.WatchFunction;
import com.example.hms.enums.WatchRule;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * The recent requests on watched routes, in this instance's memory, and the successes a round has not added to the
 * day's count yet ({@code platform.watch_uses}, which every instance shares). Bounded, so a busy day cannot grow it.
 * Failures and account locks wait apart until this instance has saved them to the tables every instance shares
 * ({@code platform.watch_failures_waiting}, {@code platform.watch_account_locks}), where the round reads them: requests
 * that work never push one out, and a server that stops loses none it had time to save.
 */
@Component
@ConditionalOnProperty(name = "app.watch.enabled", havingValue = "true")
public class WatchActivityLog {

    static final int CAPACITY = 5000;
    /** The unsaved failures kept of each rule, method and route, the first and the latest; the routes are a fixed list. */
    static final int FAILURES_PER_ROUTE = 100;
    /** Where a request has its method, a medicine check has this. */
    static final String CHECK = "CHECK";
    /** And an account lock has this. */
    static final String LOCK = "LOCK";
    /** The unsaved account locks kept: their times only. */
    static final int LOCKS_KEPT = 500;

    /** Held while the unsaved counts move to the saved ones, and while both are read: nothing is counted twice. */
    private final Object usesMoving = new Object();
    private final Clock clock;
    private final LocalDateTime startedAt;
    private final Deque<WatchActivity> recent = new ArrayDeque<>();
    private final Map<String, Deque<WatchActivity>> unsavedFailures = new HashMap<>();
    private final Map<Use, Integer> unsavedUses = new HashMap<>();
    private final Deque<LocalDateTime> unsavedLocks = new ArrayDeque<>();

    public WatchActivityLog(Clock clock) {
        this.clock = clock;
        this.startedAt = now(clock);
    }

    public void note(WatchFunction function, String method, boolean readsOnly, String route, int status, long durationMs) {
        note(function, method, readsOnly, route, status, status >= 500 ? WatchRule.SERVER_ERROR : null, durationMs);
    }

    /** An account was locked after wrong passwords: the time only, never whose. */
    synchronized void noteLock() {
        if (unsavedLocks.size() == LOCKS_KEPT) {
            unsavedLocks.removeFirst();
        }
        unsavedLocks.addLast(now(clock));
    }

    /** The account locks this instance has not saved yet, oldest first. */
    synchronized List<LocalDateTime> unsavedLocks() {
        return List.copyOf(unsavedLocks);
    }

    /** These are committed; a lock that came meanwhile waits for the next save. */
    synchronized void locksSaved(List<LocalDateTime> saved) {
        saved.forEach(unsavedLocks::removeFirstOccurrence);
    }

    /** A medicine check that broke inside a request: {@code check} is its fixed code, never what was prescribed. */
    void noteCheckFailed(String check) {
        note(WatchFunction.MEDICINE_CHECKS, CHECK, false, check, WatchActivity.NO_ANSWER, WatchRule.CHECK_FAILED, 0);
    }

    synchronized void note(WatchFunction function, String method, boolean readsOnly, String route, int status,
                           WatchRule fault, long durationMs) {
        LocalDateTime now = now(clock);
        WatchActivity activity = new WatchActivity(function, method, readsOnly, route, status, fault, durationMs, now);
        if (activity.failed()) {
            keepFailure(unsavedFailures.computeIfAbsent(fault + " " + method + " " + route, key -> new ArrayDeque<>()), activity);
        } else {
            if (recent.size() == CAPACITY) {
                recent.removeFirst();
            }
            recent.addLast(activity);
        }
        if (activity.succeeded()) {
            unsavedUses.merge(new Use(now.toLocalDate(), function), 1, Integer::sum);
        }
    }

    /** The first one stays: with the latest, it shows whether the problem came back or was one moment. */
    private static void keepFailure(Deque<WatchActivity> unread, WatchActivity failure) {
        if (unread.size() == FAILURES_PER_ROUTE) {
            WatchActivity first = unread.removeFirst();
            unread.removeFirst();
            unread.addFirst(first);
        }
        unread.addLast(failure);
    }

    /** The failures this instance has not saved yet, oldest first. */
    synchronized List<WatchActivity> unsavedFailures() {
        return unsavedFailures.values().stream().flatMap(Deque::stream)
            .sorted(Comparator.comparing(WatchActivity::at)).toList();
    }

    /** These are committed: the round reads them from the table. What failed meanwhile waits for the next save. */
    synchronized void failuresSaved(List<WatchActivity> saved) {
        Set<WatchActivity> gone = Collections.newSetFromMap(new IdentityHashMap<>());
        gone.addAll(saved);
        unsavedFailures.values().forEach(waiting -> waiting.removeIf(gone::contains));
        unsavedFailures.values().removeIf(Deque::isEmpty);
    }

    /** The time as the database keeps it, so a finding read back is never earlier than the request it came from. */
    static LocalDateTime now(Clock clock) {
        return LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
    }

    /**
     * The requests that did not fail, finished after {@code after} and no later than {@code until}, oldest first. The
     * failures are not here: they go through the table.
     */
    public synchronized List<WatchActivity> between(LocalDateTime after, LocalDateTime until) {
        return recent.stream()
            .filter(activity -> activity.at().isAfter(after) && !activity.at().isAfter(until)).toList();
    }

    /**
     * Runs {@code work} while no count moves from unsaved to saved. Apart from the lock of the requests: a request being
     * noted never waits for the database.
     */
    public <T> T whileUsesStand(Supplier<T> work) {
        synchronized (usesMoving) {
            return work.get();
        }
    }

    /** The successes no round has added to their day's count yet. */
    public synchronized Map<Use, Integer> unsavedUses() {
        return Map.copyOf(unsavedUses);
    }

    /** These are committed; what succeeded meanwhile waits for the next round. */
    synchronized void usesSaved(Map<Use, Integer> saved) {
        saved.forEach((use, count) -> unsavedUses.computeIfPresent(use, (key, now) -> now > count ? now - count : null));
    }

    /** One function on one day. */
    public record Use(LocalDate day, WatchFunction function) {
    }

    public LocalDateTime startedAt() {
        return startedAt;
    }
}

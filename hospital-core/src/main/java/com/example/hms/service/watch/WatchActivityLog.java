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
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * The recent requests on watched routes, in this instance's memory, and the successes a round has not added to the
 * day's count yet ({@code platform.watch_uses}, which every instance shares). Bounded, so a busy day cannot grow it.
 * Failures are kept apart until a round has read them, so requests that work never push one out. Empty after a restart:
 * each instance reports the failures it answered itself, and a finding remembers them.
 */
@Component
@ConditionalOnProperty(name = "app.watch.enabled", havingValue = "true")
public class WatchActivityLog {

    static final int CAPACITY = 5000;
    /** The unread failures kept of each rule, method and route, the first and the latest; the routes are a fixed list. */
    static final int FAILURES_PER_ROUTE = 100;
    /** Where a request has its method, a medicine check has this. */
    static final String CHECK = "CHECK";
    /** And an account lock has this. */
    static final String LOCK = "LOCK";
    /** The account locks remembered: their times only. */
    static final int LOCKS_KEPT = 500;

    /** Held while the unsaved counts move to the saved ones, and while both are read: nothing is counted twice. */
    private final Object usesMoving = new Object();
    private final Clock clock;
    private final LocalDateTime startedAt;
    private final Deque<WatchActivity> recent = new ArrayDeque<>();
    private final Map<String, Deque<WatchActivity>> unreadFailures = new HashMap<>();
    private final Map<Use, Integer> unsavedUses = new HashMap<>();
    private final Deque<LocalDateTime> locks = new ArrayDeque<>();

    public WatchActivityLog(Clock clock) {
        this.clock = clock;
        this.startedAt = now(clock);
    }

    public void note(WatchFunction function, String method, boolean readsOnly, String route, int status, long durationMs) {
        note(function, method, readsOnly, route, status, status >= 500 ? WatchRule.SERVER_ERROR : null, durationMs);
    }

    /** An account was locked after wrong passwords: the time only, never whose. */
    synchronized void noteLock() {
        if (locks.size() == LOCKS_KEPT) {
            locks.removeFirst();
        }
        locks.addLast(now(clock));
    }

    /** When accounts were locked after {@code after} and no later than {@code until}, oldest first. */
    synchronized List<LocalDateTime> locksBetween(LocalDateTime after, LocalDateTime until) {
        return locks.stream().filter(at -> at.isAfter(after) && !at.isAfter(until)).toList();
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
            keepFailure(unreadFailures.computeIfAbsent(fault + " " + method + " " + route, key -> new ArrayDeque<>()), activity);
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

    /** A round that read the failures up to {@code until} is committed: the findings remember them from here. */
    synchronized void failuresRead(LocalDateTime until) {
        unreadFailures.values().forEach(unread -> unread.removeIf(failure -> !failure.at().isAfter(until)));
    }

    /** The time as the database keeps it, so a finding read back is never earlier than the request it came from. */
    static LocalDateTime now(Clock clock) {
        return LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
    }

    /** The requests finished after {@code after} and no later than {@code until}, oldest first; failures only unread. */
    public synchronized List<WatchActivity> between(LocalDateTime after, LocalDateTime until) {
        return Stream.concat(recent.stream(), unreadFailures.values().stream().flatMap(Deque::stream))
            .filter(activity -> activity.at().isAfter(after) && !activity.at().isAfter(until))
            .sorted(Comparator.comparing(WatchActivity::at)).toList();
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

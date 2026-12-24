package com.example.hms.service.watch;

import com.example.hms.enums.WatchFunction;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.Deque;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * The recent requests on watched routes, in this instance's memory, and how often each function worked today. Bounded,
 * so a busy day cannot grow it. Failures are kept apart until a round has read them, so requests that work never push
 * one out. Empty after a restart. A second instance would keep its own: a shared store comes before the agents run on
 * more than one.
 */
@Component
@ConditionalOnProperty(name = "app.watch.enabled", havingValue = "true")
public class WatchActivityLog {

    static final int CAPACITY = 5000;
    /** The unread failures kept of each method and route, the first and the latest; the routes are a fixed list. */
    static final int FAILURES_PER_ROUTE = 100;

    private final Clock clock;
    private final LocalDateTime startedAt;
    private final Deque<WatchActivity> recent = new ArrayDeque<>();
    private final Map<String, Deque<WatchActivity>> unreadFailures = new HashMap<>();
    private final Map<WatchFunction, Integer> usesToday = new EnumMap<>(WatchFunction.class);
    private LocalDate day;

    public WatchActivityLog(Clock clock) {
        this.clock = clock;
        this.startedAt = now(clock);
        this.day = startedAt.toLocalDate();
    }

    public void note(WatchFunction function, String method, boolean readsOnly, String route, int status, long durationMs) {
        note(function, method, readsOnly, route, status, status >= 500, durationMs);
    }

    synchronized void note(WatchFunction function, String method, boolean readsOnly, String route, int status,
                           boolean failed, long durationMs) {
        LocalDateTime now = now(clock);
        rollDay(now.toLocalDate());
        WatchActivity activity = new WatchActivity(function, method, readsOnly, route, status, failed, durationMs, now);
        if (activity.failed()) {
            keepFailure(unreadFailures.computeIfAbsent(method + " " + route, key -> new ArrayDeque<>()), activity);
        } else {
            if (recent.size() == CAPACITY) {
                recent.removeFirst();
            }
            recent.addLast(activity);
        }
        if (activity.succeeded()) {
            usesToday.merge(function, 1, Integer::sum);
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

    /** The requests that succeeded today. */
    public synchronized int usesToday(WatchFunction function) {
        rollDay(LocalDate.now(clock));
        return usesToday.getOrDefault(function, 0);
    }

    public LocalDateTime startedAt() {
        return startedAt;
    }

    private void rollDay(LocalDate today) {
        if (!today.equals(day)) {
            day = today;
            usesToday.clear();
        }
    }
}

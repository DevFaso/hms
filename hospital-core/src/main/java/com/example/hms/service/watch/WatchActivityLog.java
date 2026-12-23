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
 * so a busy day cannot grow it. Failures are kept apart, so requests that work never push one out before a round has
 * read it. Empty after a restart. A second instance would keep its own: a shared store comes before the agents run on
 * more than one.
 */
@Component
@ConditionalOnProperty(name = "app.watch.enabled", havingValue = "true")
public class WatchActivityLog {

    static final int CAPACITY = 5000;
    /** The latest failures kept of each method and route; the routes themselves are a fixed list. */
    static final int FAILURES_PER_ROUTE = 100;

    private final Clock clock;
    private final LocalDateTime startedAt;
    private final Deque<WatchActivity> recent = new ArrayDeque<>();
    private final Map<String, Deque<WatchActivity>> failures = new HashMap<>();
    private final Map<WatchFunction, Integer> usesToday = new EnumMap<>(WatchFunction.class);
    private LocalDate day;

    public WatchActivityLog(Clock clock) {
        this.clock = clock;
        this.startedAt = now(clock);
        this.day = startedAt.toLocalDate();
    }

    public synchronized void note(WatchFunction function, String method, boolean readsOnly, String route, int status,
                                  long durationMs) {
        LocalDateTime now = now(clock);
        rollDay(now.toLocalDate());
        WatchActivity activity = new WatchActivity(function, method, readsOnly, route, status, durationMs, now);
        if (activity.failed()) {
            keep(failures.computeIfAbsent(method + " " + route, key -> new ArrayDeque<>()), activity, FAILURES_PER_ROUTE);
        } else {
            keep(recent, activity, CAPACITY);
        }
        if (activity.succeeded()) {
            usesToday.merge(function, 1, Integer::sum);
        }
    }

    private static void keep(Deque<WatchActivity> latest, WatchActivity activity, int capacity) {
        if (latest.size() == capacity) {
            latest.removeFirst();
        }
        latest.addLast(activity);
    }

    /** The time as the database keeps it, so a finding read back is never earlier than the request it came from. */
    static LocalDateTime now(Clock clock) {
        return LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
    }

    /** The requests finished after {@code after} and no later than {@code until}, oldest first. */
    public synchronized List<WatchActivity> between(LocalDateTime after, LocalDateTime until) {
        return Stream.concat(recent.stream(), failures.values().stream().flatMap(Deque::stream))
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

package com.example.hms.service.watch;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Runs the data checks beside the agents' rounds, less often: they read days of records, not the last minutes. Exists
 * only where {@code app.watch.enabled} is true. No request of a person ever runs a check.
 */
@Component
@ConditionalOnProperty(name = "app.watch.enabled", havingValue = "true")
@RequiredArgsConstructor
@Slf4j
public class WatchDataCheckScheduler {

    private final WatchDataCheckRunner runner;

    @SchedulerLock(name = "WatchDataCheckScheduler.run", lockAtMostFor = "PT5M", lockAtLeastFor = "PT1S")
    @Scheduled(initialDelayString = "${app.watch.data-checks.first:PT30S}",
        fixedDelayString = "${app.watch.data-checks.every:PT5M}")
    public void run() {
        try {
            runner.round();
        } catch (RuntimeException ex) {
            // The checks watch the hospital's work; a round that fails must never get in its way.
            log.warn("[WATCH] Data checks failed: {}", ex.getClass().getSimpleName());
        }
    }
}

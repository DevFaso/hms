package com.example.hms.service.watch;

import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Runs the agents' rounds. Exists only where {@code app.watch.enabled} is true. */
@Component
@ConditionalOnProperty(name = "app.watch.enabled", havingValue = "true")
@RequiredArgsConstructor
@Slf4j
public class WatchAgentScheduler {

    private final MainWatchAgent mainAgent;

    @SchedulerLock(name = "WatchAgentScheduler.run", lockAtMostFor = "PT2M", lockAtLeastFor = "PT1S")
    @Scheduled(initialDelayString = "${app.watch.round:PT15S}", fixedDelayString = "${app.watch.round:PT15S}")
    public void run() {
        try {
            mainAgent.round();
        } catch (RuntimeException ex) {
            // The agents watch the hospital's work; a round that fails must never get in its way.
            log.warn("[WATCH] Round failed: {}", ex.getMessage(), ex);
        }
    }

    /**
     * Saves what this instance holds in memory: the failures and account locks it noted, for the round whichever
     * instance runs it, and what succeeded, added to the day's counts. On every instance and under no lock: the
     * instance that does not run the round must save its own, whatever the round did. Also when a deployment stops the
     * server between two saves: what happened since the last one is not lost.
     */
    @Scheduled(initialDelayString = "${app.watch.round:PT15S}", fixedDelayString = "${app.watch.round:PT15S}")
    @PreDestroy
    public void saveMemory() {
        try {
            mainAgent.saveFailures();
        } catch (RuntimeException ex) {
            log.warn("[WATCH] The failures were not saved: {}", ex.getMessage());
        }
        try {
            mainAgent.saveUses();
        } catch (RuntimeException ex) {
            log.warn("[WATCH] The counts were not saved: {}", ex.getMessage());
        }
    }
}

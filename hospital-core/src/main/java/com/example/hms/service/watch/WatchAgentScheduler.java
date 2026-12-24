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
        // Whatever the round did: its failure must not cost the day's counts.
        saveLastUses();
    }

    /** Also when a deployment stops the server between two rounds: what succeeded since the last one still counts. */
    @PreDestroy
    void saveLastUses() {
        try {
            mainAgent.saveUses();
        } catch (RuntimeException ex) {
            log.warn("[WATCH] The counts were not saved: {}", ex.getMessage());
        }
    }
}

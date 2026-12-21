package com.example.hms.service.scheduled;

import com.example.hms.repository.StaffRepository;
import com.example.hms.service.StaffDeactivationEffects;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * QA r112 R112-02: staff deactivated before #1732 (and anyone switched off by a path that skipped the hand-over)
 * still had free slots on sale, weekly templates generating more, shifts on the rota and visits nobody had flagged.
 * This hands that work over exactly as a deactivation does now ({@link StaffDeactivationEffects}): free slots closed,
 * templates stopped, shifts cancelled, visits flagged « à réaffecter », never cancelled.
 *
 * <p>Why a job and not a migration: the hand-over is the service's own conditional updates at each hospital's
 * clock, which pure SQL would have to copy. It is idempotent: a row handed over has nothing left to find, so a
 * second run finds nobody. It runs shortly after start, then every few hours, under a ShedLock so two instances never
 * run it together. One staff row at a time, each in its own transaction; a failure is logged by staff id only and
 * the others go on.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.staff.deactivation-catch-up.enabled", havingValue = "true", matchIfMissing = true)
public class StaffDeactivationCatchUpScheduler {

    private final StaffRepository staffRepository;
    private final StaffDeactivationEffects deactivationEffects;
    private final Clock clock;

    /** What one pass did, in staff rows. */
    public record Summary(int candidates, int handedOver, int failed) {
    }

    @SchedulerLock(name = "StaffDeactivationCatchUpScheduler.catchUp", lockAtMostFor = "PT30M", lockAtLeastFor = "PT5S")
    @Scheduled(initialDelayString = "${app.staff.deactivation-catch-up.initial-delay-ms:120000}",
        fixedDelayString = "${app.staff.deactivation-catch-up.interval-ms:21600000}")
    public void catchUp() {
        try {
            Summary summary = pass();
            if (summary.candidates() > 0) {
                log.info("Staff deactivation catch-up: {} staff row(s) with work left, {} handed over, {} failed",
                    summary.candidates(), summary.handedOver(), summary.failed());
            }
        } catch (RuntimeException ex) {
            // Never propagate: an escaped exception cancels the whole fixed-delay schedule in Spring.
            // Review of #1739 (privacy): the exception's type only. A database message can quote the values of the
            // row it refused, and the stack trace would carry it too.
            log.error("Staff deactivation catch-up failed: {}", ex.getClass().getName());
        }
    }

    /** One pass, synchronously. */
    public Summary pass() {
        LocalDateTime since = LocalDateTime.now(clock).minusDays(1);
        List<UUID> candidates = staffRepository.findNoLongerActiveWithWorkLeft(since, since.toLocalDate(),
            StaffDeactivationEffects.FREE, StaffDeactivationEffects.HANDED_OVER);
        int handedOver = 0;
        int failed = 0;
        for (UUID staffId : candidates) {
            try {
                // Review of #1739: loaded, locked, rechecked and handed over in one transaction, never from a
                // copy read here (its lazy account, assignment and hospital could not be read there).
                if (deactivationEffects.catchUp(staffId)) {
                    handedOver++;
                }
            } catch (RuntimeException ex) {
                failed++;
                log.warn("Staff deactivation catch-up failed for staff {}: {}", staffId, ex.getClass().getName());
            }
        }
        return new Summary(candidates.size(), handedOver, failed);
    }
}

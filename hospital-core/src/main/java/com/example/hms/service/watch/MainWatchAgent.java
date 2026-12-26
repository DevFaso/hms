package com.example.hms.service.watch;

import com.example.hms.config.WatchAgentsProperties;
import com.example.hms.enums.WatchAgentName;
import com.example.hms.enums.WatchFindingStatus;
import com.example.hms.enums.WatchFunction;
import com.example.hms.enums.WatchRule;
import com.example.hms.model.platform.WatchFailureWaiting;
import com.example.hms.model.platform.WatchFinding;
import com.example.hms.repository.watch.WatchFindingRepository;
import com.example.hms.utility.ElapsedTime;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.ConcurrentModificationException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The main agent. It takes the watch agents' reports, asks the agent that made each one to check it again after a
 * pause, and only then decides: found again is confirmed, numbered and in the workbook; not found again is dismissed;
 * too little use since is asked again later.
 */
@Service
@Slf4j
@ConditionalOnProperty(name = "app.watch.enabled", havingValue = "true")
public class MainWatchAgent {

    private static final List<WatchFindingStatus> UNDECIDED =
        List.of(WatchFindingStatus.REPORTED, WatchFindingStatus.CHECKING);
    private static final List<WatchFindingStatus> STANDING =
        List.of(WatchFindingStatus.REPORTED, WatchFindingStatus.CHECKING, WatchFindingStatus.CONFIRMED);

    /** The failures one round reads; the rest wait for the next, oldest first. */
    static final int FAILURES_PER_ROUND = 1000;
    /** Above this many rows, a server keeps what it noted in its bounded memory: a round that cannot run fills no table. */
    static final long MOST_WAITING = 20_000;
    /** How long past the lookback a lock's time is kept: as far back as the burst rule reads, and no further. */
    static final Duration LOCKS_KEPT_PAST_LOOKBACK = SignInWatchAgent.BURST_WINDOW;

    private final Map<WatchAgentName, WatchAgent> agents;
    private final WatchFindingRepository findings;
    private final WatchActivityLog activityLog;
    private final WatchAgentsProperties properties;
    private final Clock clock;
    private final TransactionTemplate transaction;
    private LocalDateTime requestsReadUntil;

    public MainWatchAgent(List<WatchAgent> agents, WatchFindingRepository findings, WatchActivityLog activityLog,
                          WatchAgentsProperties properties, Clock clock, PlatformTransactionManager transactions) {
        this.agents = agents.stream().collect(Collectors.toMap(WatchAgent::name, Function.identity()));
        this.findings = findings;
        this.activityLog = activityLog;
        this.properties = properties;
        this.clock = clock;
        this.transaction = new TransactionTemplate(transactions);
        this.requestsReadUntil = activityLog.startedAt().minusNanos(1);
    }

    /** One round: take the new reports, then have the reports that are due checked again. */
    public void round() {
        // The time first: every failure this server met up to it is saved before the round decides anything at that time.
        LocalDateTime now = WatchActivityLog.now(clock);
        // What this server met itself is read in this very round, with what the others saved.
        saveFailures();
        transaction.executeWithoutResult(status -> readAndDecide(now));
        // Only once committed: after a round that failed, the next one reads the same requests again.
        requestsReadUntil = now;
    }

    /**
     * Saves the failures and account locks this instance noted, for the round whichever instance runs it. On every
     * instance, and once more while the server stops; one at a time. Until committed they stay in memory.
     */
    public synchronized void saveFailures() {
        List<WatchActivity> failures = activityLog.unsavedFailures();
        List<LocalDateTime> locks = activityLog.unsavedLocks();
        if (failures.isEmpty() && locks.isEmpty()) {
            return;
        }
        // Only what the table has room for, oldest first; the rest stays in memory, and only what was written leaves it.
        List<WatchActivity> failuresKept = new ArrayList<>();
        List<LocalDateTime> locksKept = new ArrayList<>();
        transaction.executeWithoutResult(status -> {
            failuresKept.clear();
            locksKept.clear();
            if (!failures.isEmpty()) {
                failuresKept.addAll(failures.subList(0, room(failures.size(), findings.countFailuresWaiting())));
                failuresKept.forEach(failure -> findings.keepFailure(failure.fault().name(),
                    failure.function().name(), failure.method(), failure.route(), failure.status(), failure.readsOnly(),
                    failure.at()));
            }
            if (!locks.isEmpty()) {
                // The old ones first, whether or not a round runs: only the locks a rule can still read count to the limit.
                findings.forgetLocksBefore(oldestLockRead(WatchActivityLog.now(clock)));
                locksKept.addAll(locks.subList(0, room(locks.size(), findings.countLocks())));
                locksKept.forEach(findings::keepLock);
            }
        });
        activityLog.failuresSaved(failuresKept);
        activityLog.locksSaved(locksKept);
    }

    /** How many of {@code wanted} still fit under the limit. Two servers saving at once can pass it by one batch each. */
    private static int room(int wanted, long waiting) {
        return Math.clamp(MOST_WAITING - waiting, 0, wanted);
    }

    /**
     * Adds this instance's successes to the day's count. Apart from the round, whose failure must not lose them; one at a
     * time, as the last call comes while the server stops.
     */
    public synchronized void saveUses() {
        activityLog.whileUsesStand(() -> {
            Map<WatchActivityLog.Use, Integer> unsaved = activityLog.unsavedUses();
            if (!unsaved.isEmpty()) {
                transaction.executeWithoutResult(status ->
                    unsaved.forEach((use, count) -> findings.addUses(use.day(), use.function().name(), count)));
                activityLog.usesSaved(unsaved);
            }
            return null;
        });
    }

    private void readAndDecide(LocalDateTime now) {
        // Deleted with the findings they made, in one transaction: read once, whichever server reads them.
        List<WatchFailureWaiting> waiting = findings.failuresWaiting(Limit.of(FAILURES_PER_ROUND));
        waiting.forEach(failure -> signalOf(failure).ifPresent(signal -> take(signal, now)));
        if (!waiting.isEmpty()
            && findings.forgetFailures(waiting.stream().map(WatchFailureWaiting::getId).toList()) != waiting.size()) {
            // Another round, on a server whose turn outlasted its lock, read them too and committed first: this one is
            // undone whole, and the next reads what is left.
            throw new ConcurrentModificationException();
        }
        findings.forgetLocksBefore(oldestLockRead(now));
        for (WatchAgent agent : agents.values()) {
            agent.observe(requestsReadUntil, now).forEach(signal -> take(signal, now));
        }
        for (WatchFinding finding : findings.findByStatusInOrderByFirstSeenAtAsc(UNDECIDED)) {
            if (!finding.getNextCheckAt().isAfter(now)) {
                decide(finding, now);
            }
        }
    }

    private LocalDateTime oldestLockRead(LocalDateTime now) {
        return now.minus(properties.lookback()).minus(LOCKS_KEPT_PAST_LOOKBACK);
    }

    /** Nothing, for a code this version does not know: a row another version wrote is dropped, not a round stopped. */
    private static Optional<WatchSignal> signalOf(WatchFailureWaiting failure) {
        try {
            return Optional.of(new WatchSignal(WatchRule.valueOf(failure.getRuleCode()),
                WatchFunction.valueOf(failure.getFunctionCode()), failure.getHttpMethod(), failure.isReadsOnly(),
                failure.getRoute(), failure.getResponseCode() == WatchActivity.NO_ANSWER ? null : failure.getResponseCode(),
                null, null, failure.getSeenAt()));
        } catch (IllegalArgumentException unknown) {
            log.warn("[WATCH] A waiting failure names a code this version does not know; it is dropped.");
            return Optional.empty();
        }
    }

    private void take(WatchSignal signal, LocalDateTime now) {
        if (signal.referenceId() != null) {
            // One record is one finding. Dismissed, it is looked at again only if it now repeats another payment.
            if (findings.findByRuleAndReferenceId(signal.rule(), signal.referenceId()).stream()
                .allMatch(known -> known.getStatus() == WatchFindingStatus.DISMISSED
                    && !Objects.equals(known.getPairedWithId(), signal.pairedWithId()))) {
                open(signal, now);
            }
            return;
        }
        if (findings.existsByRuleAndHttpMethodAndRouteAndResolvedAtGreaterThanEqual(signal.rule(), signal.method(),
            signal.route(), signal.at())) {
            // What happened before « Mark as fixed » and is only read now belongs to the issue that was fixed: it opens
            // none, brings back none, and adds nothing to one that came back since.
            return;
        }
        Optional<WatchFinding> standing = findings.findFirstByRuleAndHttpMethodAndRouteAndStatusInOrderByFirstSeenAtDesc(
            signal.rule(), signal.method(), signal.route(), STANDING);
        Optional<WatchFinding> dismissedSince =
            findings.findFirstByRuleAndHttpMethodAndRouteAndStatusAndDecidedAtGreaterThanEqualOrderByDecidedAtAsc(
                signal.rule(), signal.method(), signal.route(), WatchFindingStatus.DISMISSED, signal.at());
        if (dismissedSince.isPresent()) {
            // Read only after its issue was dismissed: the issue was dismissed without it. Where the problem is not
            // being followed again already, the failure is counted; and if with it the problem lasted longer than one
            // moment, the issue is checked again in this round. Within the same moment, the dismissal stands.
            if (standing.isEmpty()) {
                WatchFinding dismissed = dismissedSince.get();
                count(dismissed, signal);
                if (ElapsedTime.between(dismissed.getFirstSeenAt(), dismissed.getLastSeenAt())
                    .compareTo(WatchAgent.SAME_MOMENT) > 0) {
                    dismissed.setStatus(WatchFindingStatus.CHECKING);
                    dismissed.setDecidedAt(null);
                    dismissed.setNextCheckAt(now);
                }
                findings.saveAndFlush(dismissed);
            }
        } else if (standing.isPresent()) {
            count(standing.get(), signal);
            findings.save(standing.get());
        } else {
            open(signal, now);
        }
    }

    /**
     * Another server may save an earlier failure later: the first stays the first and the latest the latest, so how long
     * the problem lasted does not depend on the order the servers saved in.
     */
    private static void count(WatchFinding finding, WatchSignal signal) {
        finding.setOccurrences(finding.getOccurrences() + 1);
        if (signal.at().isAfter(finding.getLastSeenAt())) {
            finding.setLastSeenAt(signal.at());
        } else if (signal.at().isBefore(finding.getFirstSeenAt())) {
            finding.setFirstSeenAt(signal.at());
        }
    }

    private void open(WatchSignal signal, LocalDateTime now) {
        findings.save(WatchFinding.builder()
            .function(signal.function()).rule(signal.rule()).severity(signal.rule().severity(signal.readsOnly()))
            .status(WatchFindingStatus.REPORTED)
            .httpMethod(signal.method()).route(signal.route()).responseCode(signal.responseCode())
            .referenceId(signal.referenceId()).pairedWithId(signal.pairedWithId()).occurrences(1).checks(0)
            .firstSeenAt(signal.at()).lastSeenAt(signal.at()).nextCheckAt(now.plus(properties.recheckDelay()))
            .build());
    }

    private void decide(WatchFinding finding, LocalDateTime now) {
        WatchAgent agent = agents.get(finding.getFunction().agent());
        WatchSignal recordNow = agent.readAgain(finding).orElse(null);
        WatchVerdict verdict = agent.checkAgain(finding, recordNow, now);
        finding.setChecks(finding.getChecks() + 1);
        switch (verdict) {
            case REPEATED -> {
                finding.setStatus(WatchFindingStatus.CONFIRMED);
                finding.setFindingNumber(findings.highestNumber() + 1);
                close(finding, now);
                log.warn("[WATCH] Confirmed finding {}: {} on {}", finding.getFindingNumber(), finding.getRule(),
                    finding.getFunction());
            }
            case GONE -> {
                finding.setStatus(WatchFindingStatus.DISMISSED);
                close(finding, now);
            }
            case UNDECIDED -> {
                finding.setStatus(WatchFindingStatus.CHECKING);
                finding.setNextCheckAt(now.plus(properties.recheckDelay()));
            }
        }
        findings.saveAndFlush(finding);
        if (verdict == WatchVerdict.GONE && recordNow != null) {
            // The payment may repeat another one by now; the next round may no longer read that far back.
            take(recordNow, now);
        }
    }

    private static void close(WatchFinding finding, LocalDateTime now) {
        finding.setDecidedAt(now);
        finding.setNextCheckAt(null);
    }
}

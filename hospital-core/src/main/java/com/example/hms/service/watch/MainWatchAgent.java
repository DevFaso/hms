package com.example.hms.service.watch;

import com.example.hms.config.WatchAgentsProperties;
import com.example.hms.enums.WatchAgentName;
import com.example.hms.enums.WatchFindingStatus;
import com.example.hms.model.platform.WatchFinding;
import com.example.hms.repository.watch.WatchFindingRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.LocalDateTime;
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
        LocalDateTime now = WatchActivityLog.now(clock);
        transaction.executeWithoutResult(status -> readAndDecide(now));
        // Only once committed: after a round that failed, the next one reads the same requests again.
        requestsReadUntil = now;
        activityLog.failuresRead(now);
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
        for (WatchAgent agent : agents.values()) {
            agent.observe(requestsReadUntil, now).forEach(signal -> take(signal, now));
        }
        for (WatchFinding finding : findings.findByStatusInOrderByFirstSeenAtAsc(UNDECIDED)) {
            if (!finding.getNextCheckAt().isAfter(now)) {
                decide(finding, now);
            }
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
        Optional<WatchFinding> standing = findings.findFirstByRuleAndHttpMethodAndRouteAndStatusInOrderByFirstSeenAtDesc(
            signal.rule(), signal.method(), signal.route(), STANDING);
        if (standing.isPresent()) {
            WatchFinding finding = standing.get();
            finding.setOccurrences(finding.getOccurrences() + 1);
            finding.setLastSeenAt(signal.at());
            findings.save(finding);
        } else if (!findings.existsByRuleAndHttpMethodAndRouteAndResolvedAtGreaterThanEqual(signal.rule(),
            signal.method(), signal.route(), signal.at())) {
            // What happened before « Mark as fixed » and is only read now belongs to the issue that was fixed.
            open(signal, now);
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

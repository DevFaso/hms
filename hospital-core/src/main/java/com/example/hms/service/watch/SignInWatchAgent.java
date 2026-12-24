package com.example.hms.service.watch;

import com.example.hms.config.WatchAgentsProperties;
import com.example.hms.enums.WatchAgentName;
import com.example.hms.enums.WatchFindingStatus;
import com.example.hms.enums.WatchFunction;
import com.example.hms.enums.WatchRule;
import com.example.hms.model.platform.WatchFinding;
import com.example.hms.repository.watch.WatchFindingRepository;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Watches signing in, the second step and password help. It counts account locks, and never reads a name, an
 * account or an address.
 */
@Component
@ConditionalOnProperty(name = "app.watch.enabled", havingValue = "true")
public class SignInWatchAgent extends WatchAgent {

    /** This many accounts locked within {@link #BURST_WINDOW} is no longer one person who forgot a password. */
    static final int BURST = 5;
    static final Duration BURST_WINDOW = Duration.ofMinutes(10);
    /** Where a request has its route. */
    static final String LOCKS = "account-locks";
    private static final List<WatchFindingStatus> STANDING =
        List.of(WatchFindingStatus.REPORTED, WatchFindingStatus.CHECKING, WatchFindingStatus.CONFIRMED);

    private final WatchActivityLog activityLog;

    public SignInWatchAgent(WatchFindingRepository findings, WatchActivityLog activityLog, WatchAgentsProperties properties) {
        super(findings, activityLog, properties);
        this.activityLog = activityLog;
    }

    @Override
    WatchAgentName name() {
        return WatchAgentName.SIGN_IN;
    }

    @Override
    List<WatchSignal> readRecords(LocalDateTime from, LocalDateTime to) {
        // A lock is noted once it happened: unlike a record, it has no transaction still finishing to wait for.
        LocalDateTime now = to.plus(SETTLE);
        List<LocalDateTime> locks = activityLog.locksBetween(from.minus(BURST_WINDOW), now);
        // The same locks read at the next round add nothing: only a lock later than the last one reported counts.
        LocalDateTime reported = findings.findFirstByRuleAndHttpMethodAndRouteAndStatusInOrderByFirstSeenAtDesc(
                WatchRule.LOCKOUT_BURST, WatchActivityLog.LOCK, LOCKS, STANDING)
            .map(WatchFinding::getLastSeenAt).orElse(null);
        List<WatchSignal> signals = new ArrayList<>();
        for (int last = BURST - 1; last < locks.size(); last++) {
            LocalDateTime lock = locks.get(last);
            // The window that ends at this lock, not at the round: a burst that was over before the round still counts.
            boolean burst = locks.get(last - BURST + 1).isAfter(lock.minus(BURST_WINDOW));
            if (burst && lock.isAfter(from) && (reported == null || lock.isAfter(reported))) {
                signals.add(new WatchSignal(WatchRule.LOCKOUT_BURST, WatchFunction.SIGNING_IN, WatchActivityLog.LOCK, false,
                    LOCKS, null, null, null, lock));
            }
        }
        return signals;
    }
}

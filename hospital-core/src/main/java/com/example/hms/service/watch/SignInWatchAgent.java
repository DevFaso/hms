package com.example.hms.service.watch;

import com.example.hms.config.WatchAgentsProperties;
import com.example.hms.enums.WatchAgentName;
import com.example.hms.enums.WatchFindingStatus;
import com.example.hms.enums.WatchFunction;
import com.example.hms.enums.WatchRule;
import com.example.hms.repository.watch.WatchFindingRepository;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;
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
        List<LocalDateTime> locks = activityLog.locksBetween(now.minus(BURST_WINDOW), now);
        if (locks.size() < BURST) {
            return List.of();
        }
        LocalDateTime latest = locks.get(locks.size() - 1);
        // One burst is one report: the same locks read at the next round add nothing to it.
        boolean known = findings.findFirstByRuleAndHttpMethodAndRouteAndStatusInOrderByFirstSeenAtDesc(
                WatchRule.LOCKOUT_BURST, WatchActivityLog.LOCK, LOCKS, STANDING)
            .filter(standing -> !latest.isAfter(standing.getLastSeenAt())).isPresent();
        return known ? List.of() : List.of(new WatchSignal(WatchRule.LOCKOUT_BURST, WatchFunction.SIGNING_IN,
            WatchActivityLog.LOCK, false, LOCKS, null, null, null, latest));
    }
}

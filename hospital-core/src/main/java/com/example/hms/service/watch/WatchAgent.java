package com.example.hms.service.watch;

import com.example.hms.config.WatchAgentsProperties;
import com.example.hms.enums.WatchAgentName;
import com.example.hms.enums.WatchFunction;
import com.example.hms.enums.WatchRule;
import com.example.hms.model.platform.WatchFinding;
import com.example.hms.repository.watch.WatchFindingRepository;
import com.example.hms.repository.watch.WatchFindingRepository.PaymentRow;
import com.example.hms.utility.ElapsedTime;
import lombok.RequiredArgsConstructor;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * A watch agent: reports what looks wrong in its area and, when the main agent asks, checks it again. It only ever
 * READS. A second check never repeats a person's action: it looks at what other requests did since, or reads the record
 * again, so checking can never create a second payment or a second fill.
 */
@RequiredArgsConstructor
public abstract class WatchAgent {

    /** Rows this fresh may belong to a transaction still finishing. */
    static final Duration SETTLE = Duration.ofSeconds(10);
    /** Two identical payments closer than this look like one action recorded twice. */
    static final Duration DOUBLE_CLICK = Duration.ofSeconds(15);
    /** Successes needed since the report before a problem that did not come back is closed. */
    static final int CLEAN_REQUESTS = 3;
    /** A closed read error that returns within this time is confirmed at its second check. */
    static final Duration RETURNS_WITHIN = Duration.ofHours(24);
    /** Failures this close together are one moment, not a problem that came back. */
    static final Duration SAME_MOMENT = Duration.ofSeconds(10);
    /** A problem nobody met again for this long is closed, however little the function was used. */
    static final Duration GIVE_UP = Duration.ofHours(24);

    protected final WatchFindingRepository findings;
    private final WatchActivityLog activityLog;
    private final WatchAgentsProperties properties;

    abstract WatchAgentName name();

    /** The record rules of the area, read over a period. */
    abstract List<WatchSignal> readRecords(LocalDateTime from, LocalDateTime to);

    /** Everything that looks wrong: requests finished after {@code requestsAfter}, records of the lookback period. */
    List<WatchSignal> observe(LocalDateTime requestsAfter, LocalDateTime now) {
        List<WatchSignal> signals = new ArrayList<>();
        for (WatchActivity activity : activityLog.between(requestsAfter, now)) {
            if (activity.function().agent() != name()) {
                continue;
            }
            if (activity.failed()) {
                signals.add(ofRequest(activity.fault(), activity));
            } else if (activity.succeeded() && slow(activity)) {
                signals.add(ofRequest(WatchRule.SLOW_RESPONSE, activity));
            }
        }
        signals.addAll(readRecords(now.minus(properties.lookback()), now.minus(SETTLE)));
        return signals;
    }

    /** {@code recordNow}: what {@link #readAgain} found for this finding, null when nothing. */
    WatchVerdict checkAgain(WatchFinding finding, WatchSignal recordNow, LocalDateTime now) {
        return switch (finding.getRule()) {
            case SERVER_ERROR, DATABASE_REFUSAL, CHECK_FAILED, LOCKOUT_BURST -> checkErrorAgain(finding, now);
            case SLOW_RESPONSE -> checkSlowAgain(finding, now);
            // Every other rule is about one record: read again, it is still so or it is not.
            default -> recordNow != null && repeatsTheSame(finding, recordNow) ? WatchVerdict.REPEATED : WatchVerdict.GONE;
        };
    }

    private WatchVerdict checkErrorAgain(WatchFinding finding, LocalDateTime now) {
        // A failed action is confirmed even if nobody tries it again.
        // When it was last seen is on the finding, so it outlives the request log: a restart or a busy day forgets no repeat.
        if (finding.getSeverity() == WatchRule.FAILED_ACTION
            || ElapsedTime.between(finding.getFirstSeenAt(), finding.getLastSeenAt()).compareTo(SAME_MOMENT) > 0
            || findings.closedAfter(finding.getRule(), finding.getHttpMethod(), finding.getRoute(),
                finding.getFirstSeenAt().minus(RETURNS_WITHIN))) {
            return WatchVerdict.REPEATED;
        }
        return successesSince(finding, now).size() >= CLEAN_REQUESTS ? WatchVerdict.GONE : notUsedEnough(finding, now);
    }

    private static WatchVerdict notUsedEnough(WatchFinding finding, LocalDateTime now) {
        return finding.getLastSeenAt().isBefore(now.minus(GIVE_UP)) ? WatchVerdict.GONE : WatchVerdict.UNDECIDED;
    }

    private WatchVerdict checkSlowAgain(WatchFinding finding, LocalDateTime now) {
        List<WatchActivity> since = successesSince(finding, now);
        if (since.size() < CLEAN_REQUESTS) {
            return notUsedEnough(finding, now);
        }
        long slow = since.stream().filter(this::slow).count();
        return slow * 2 > since.size() ? WatchVerdict.REPEATED : WatchVerdict.GONE;
    }

    /** What is wrong with the record of this finding now, if anything, whichever payment it repeats. */
    Optional<WatchSignal> readAgain(WatchFinding finding) {
        if (finding.getReferenceId() == null) {
            return Optional.empty();
        }
        LocalDateTime at = finding.getFirstSeenAt();
        return readRecords(at.minus(DOUBLE_CLICK), at.plus(DOUBLE_CLICK)).stream()
            .filter(signal -> signal.rule() == finding.getRule() && signal.referenceId().equals(finding.getReferenceId()))
            .findFirst();
    }

    /** Another pair is another report. One made before V754 did not store its pair. */
    private static boolean repeatsTheSame(WatchFinding finding, WatchSignal signal) {
        return finding.getPairedWithId() == null || finding.getPairedWithId().equals(signal.pairedWithId());
    }

    private List<WatchActivity> successesSince(WatchFinding finding, LocalDateTime now) {
        return activityLog.between(finding.getFirstSeenAt(), now).stream()
            .filter(activity -> activity.succeeded()
                && activity.sameRoute(finding.getHttpMethod(), finding.getRoute())).toList();
    }

    private boolean slow(WatchActivity activity) {
        return activity.durationMs() > properties.slowThreshold().toMillis();
    }

    private static WatchSignal ofRequest(WatchRule rule, WatchActivity activity) {
        return new WatchSignal(rule, activity.function(), activity.method(), activity.readsOnly(), activity.route(),
            activity.status() == WatchActivity.NO_ANSWER ? null : activity.status(), null, null, activity.at());
    }

    /**
     * The later payment of each identical pair within {@code window}: same invoice, fill or buyer, amount, method,
     * reference and person. Two references are two payments. Ordered to the id, so a second check names the same one.
     */
    static List<WatchSignal> duplicatePayments(WatchFunction function, List<PaymentRow> payments, Duration window) {
        record Same(UUID owner, BigDecimal amount, String method, String reference, UUID by) {
        }
        List<WatchSignal> signals = new ArrayList<>();
        Map<Same, PaymentRow> last = new HashMap<>();
        for (PaymentRow payment : payments.stream()
            .sorted(Comparator.comparing(PaymentRow::createdAt).thenComparing(PaymentRow::id)).toList()) {
            if (payment.recordedBy() == null) {
                continue;
            }
            PaymentRow previous = last.put(new Same(payment.ownerId(), payment.amount().stripTrailingZeros(),
                payment.method(), asTheTillReadsIt(payment.reference()), payment.recordedBy()), payment);
            if (previous != null && ElapsedTime.between(previous.createdAt(), payment.createdAt()).compareTo(window) <= 0) {
                signals.add(new WatchSignal(WatchRule.DUPLICATE_PAYMENT, function, null, false, null, null, payment.id(),
                    previous.id(), payment.createdAt()));
            }
        }
        return signals;
    }

    /** Spaces and case do not make another reference, and a blank one is none. */
    private static String asTheTillReadsIt(String reference) {
        return reference == null ? "" : StringUtils.trimAllWhitespace(reference).toUpperCase(Locale.ROOT);
    }
}

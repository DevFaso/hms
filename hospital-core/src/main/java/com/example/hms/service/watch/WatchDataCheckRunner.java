package com.example.hms.service.watch;

import com.example.hms.config.WatchDataCheckProperties;
import com.example.hms.enums.WatchDataCheck;
import com.example.hms.service.UserRoleHospitalAssignmentServiceImpl;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.TypedQuery;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Reads the data checks ({@link WatchDataCheck}) and keeps what the last round found, in this server's memory. Each
 * round reads every check whole again, so a record that breaks a rule is one finding for as long as it does, and is
 * gone once it no longer does. It only ever reads: each check runs in its own read-only transaction, and a check that
 * fails says so without stopping the others. Only ids and counts are read, kept and logged.
 */
@Service
@Slf4j
@ConditionalOnProperty(name = "app.watch.enabled", havingValue = "true")
public class WatchDataCheckRunner {

    /** A check that takes longer than this is given up for the round: it must never weigh on the hospital's work. */
    static final int TIMEOUT_SECONDS = 10;

    @PersistenceContext
    private EntityManager entityManager;
    private final WatchDataCheckProperties properties;
    private final Clock clock;
    private final Environment environment;
    private final TransactionTemplate readOnly;
    private final Map<WatchDataCheck, WatchDataCheckResult> results = new EnumMap<>(WatchDataCheck.class);

    public WatchDataCheckRunner(WatchDataCheckProperties properties, Clock clock, Environment environment,
                                PlatformTransactionManager transactions) {
        this.properties = properties;
        this.clock = clock;
        this.environment = environment;
        this.readOnly = new TransactionTemplate(transactions);
        this.readOnly.setReadOnly(true);
        this.readOnly.setTimeout(TIMEOUT_SECONDS);
    }

    /** One round: every check, one after the other. */
    public void round() {
        for (WatchDataCheck check : WatchDataCheck.values()) {
            keep(read(check));
        }
    }

    /** What the last round found, in the order of the checks; a check never read yet is absent. */
    public synchronized List<WatchDataCheckResult> results() {
        return List.copyOf(results.values());
    }

    /** A result older than this was not read lately: the page says « not run », never « nothing found ». */
    public LocalDateTime staleBefore() {
        return WatchActivityLog.now(clock).minus(properties.every().multipliedBy(3));
    }

    WatchDataCheckResult read(WatchDataCheck check) {
        LocalDateTime now = WatchActivityLog.now(clock);
        if (check.onlyWhere() != null && !environment.getProperty(check.onlyWhere(), Boolean.class, Boolean.TRUE)) {
            return new WatchDataCheckResult(check, now, false, true, List.of(), false);
        }
        try {
            List<WatchDataCheckRow> rows = readOnly.execute(status -> rows(check, now));
            boolean more = rows.size() > check.cap();
            return new WatchDataCheckResult(check, now, false, false, more ? rows.subList(0, check.cap()) : rows, more);
        } catch (RuntimeException ex) {
            // The exception's class only: a database message can quote a row.
            log.warn("[WATCH] Data check {} could not be read: {}", check, ex.getClass().getSimpleName());
            return new WatchDataCheckResult(check, now, true, false, List.of(), false);
        }
    }

    private List<WatchDataCheckRow> rows(WatchDataCheck check, LocalDateTime now) {
        TypedQuery<WatchDataCheckRow> query = entityManager.createQuery(check.query(), WatchDataCheckRow.class)
            .setMaxResults(check.cap() + 1);
        if (check.query().contains(":since")) {
            query.setParameter("since", now.minus(properties.lookback()));
        }
        if (check.query().contains(":overdue")) {
            query.setParameter("overdue", now.minus(properties.overdue()));
        }
        if (check.query().contains(":reviewDue")) {
            query.setParameter("reviewDue", now.minus(properties.reviewDue()));
        }
        if (check.query().contains(":dayAhead")) {
            query.setParameter("dayAhead", now.plusDays(1));
        }
        if (check.query().contains(":tomorrow")) {
            query.setParameter("tomorrow", now.plusDays(1).toLocalDate());
        }
        if (check.query().contains(":codeExpired")) {
            // The product's own constant, not a setting of the checks: the two cannot disagree.
            query.setParameter("codeExpired",
                now.minusHours(UserRoleHospitalAssignmentServiceImpl.CONFIRMATION_CODE_EXPIRY_HOURS));
        }
        return List.copyOf(query.getResultList());
    }

    private synchronized void keep(WatchDataCheckResult result) {
        WatchDataCheckResult before = results.put(result.check(), result);
        Set<UUID> known = new HashSet<>();
        if (before != null) {
            before.rows().forEach(row -> known.add(row.recordId()));
        }
        long fresh = result.rows().stream().filter(row -> !known.contains(row.recordId())).count();
        if (fresh > 0) {
            // Said once per record, not once per round.
            log.warn("[WATCH] Data check {} found {} new record(s), {} in all", result.check(), fresh, result.rows().size());
        }
    }
}

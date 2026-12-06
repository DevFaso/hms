package com.example.hms.security.rotation;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.security.crypto.EncryptionKeyRing;
import com.example.hms.security.crypto.EncryptionKeyRingException;
import com.example.hms.security.crypto.KeyRingCipher;
import com.example.hms.service.AuditEventLogService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Statement;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Moves stored values from older keys to the active key of their ring.
 *
 * <ul>
 *   <li><b>Bounded</b>: a run moves at most {@code maxRows} values, in pages of {@value #BATCH_SIZE},
 *       one transaction per page. Values that cannot be moved do not use that allowance; they are bounded
 *       by a separate scan cap of {@value #HARD_MAX_ROWS} values per column, so a run always gets past them
 *       to the movable values behind and to the columns after.</li>
 *   <li><b>Resumable</b>: there is no cursor to lose. A value is selected only while it is on a key other
 *       than the active one, so the next run starts where this one stopped, on any instance, after any
 *       restart.</li>
 *   <li><b>Idempotent</b>: a value already on the active key is never selected, and the write replaces
 *       the old ciphertext only where it is still there. A row the application rewrote in between is left
 *       alone (it is already on the active key).</li>
 *   <li><b>Audited</b>: each run writes one audit event with its counts and key ids.</li>
 * </ul>
 *
 * <p>A value whose key is not configured, or that does not decrypt, is counted and left exactly as it
 * was; the pass moves on (pages advance by id, so it is not selected again in the same run).
 *
 * <p>Nothing here logs or returns a stored value, a decrypted value, a row id or key material.
 */
@Service
@Slf4j
public class KeyRingReEncryptionService {

    /** Values per transaction. */
    static final int BATCH_SIZE = 200;

    /** The row limit of a run when the caller gives none. */
    public static final int DEFAULT_MAX_ROWS = 5_000;

    /** The most a single run may be asked to examine. */
    public static final int HARD_MAX_ROWS = 100_000;

    /** The most values one column's pass looks at in a run, moved or not. */
    static final int SCAN_CAP_PER_COLUMN = HARD_MAX_ROWS;

    static final String AUDIT_ENTITY = "ENCRYPTION_KEY_RING";

    /** How many columns the audit event names; the audit details column is 2048 characters. */
    static final int AUDIT_COLUMNS_NAMED = 10;

    private final JdbcTemplate jdbcTemplate;
    private final PlatformTransactionManager transactionManager;
    private final EncryptedColumnRegistry registry;
    private final KeyRings keyRings;
    private final AuditEventLogService auditEventLogService;

    private final AtomicBoolean running = new AtomicBoolean();

    public KeyRingReEncryptionService(JdbcTemplate jdbcTemplate, PlatformTransactionManager transactionManager,
                                      EncryptedColumnRegistry registry, KeyRings keyRings,
                                      AuditEventLogService auditEventLogService) {
        this.jdbcTemplate = jdbcTemplate;
        this.transactionManager = transactionManager;
        this.registry = registry;
        this.keyRings = keyRings;
        this.auditEventLogService = auditEventLogService;
    }

    /**
     * One run.
     *
     * @param maxRows the most values to examine; held to 1..{@value #HARD_MAX_ROWS}
     * @param actorId the administrator who asked, for the audit event; {@code null} for a system run
     */
    public ReEncryptionReport run(int maxRows, UUID actorId) {
        if (!running.compareAndSet(false, true)) {
            return ReEncryptionReport.alreadyRunning();
        }
        try {
            ReEncryptionReport report = runOnce(Math.clamp(maxRows, 1, HARD_MAX_ROWS));
            log.info("Re-encryption run: outcome={}, examined={}, reEncrypted={}, changedMeanwhile={}, "
                    + "missingKey={}, unreadable={}", report.outcome(), report.examined(), report.reEncrypted(),
                report.changedMeanwhile(), report.missingKey(), report.unreadable());
            for (ReEncryptionReport.ColumnResult column : report.columns()) {
                log.info("Re-encryption run: {} examined={}, reEncrypted={}, changedMeanwhile={}, missingKey={}, "
                        + "unreadable={}, failed={}", column.column(), column.examined(), column.reEncrypted(),
                    column.changedMeanwhile(), column.missingKey(), column.unreadable(), column.failed());
            }
            audit(report, actorId);
            return report;
        } finally {
            running.set(false);
        }
    }

    private ReEncryptionReport runOnce(int maxRows) {
        boolean postgres = onPostgres();
        Map<EncryptedColumn.Family, String> activeIds = new EnumMap<>(EncryptedColumn.Family.class);
        for (EncryptedColumn.Family family : EncryptedColumn.Family.values()) {
            // The index family encrypts nothing: it is not part of a re-encryption run or of its report.
            String active = family.encrypts() ? keyRings.ring(family).activeKeyId() : null;
            if (active != null) {
                activeIds.put(family, active);
            }
        }
        List<EncryptedColumn> columns = registry.columns().stream()
            .filter(column -> runsOn(column, postgres)).toList();
        List<ReEncryptionReport.ColumnResult> results = new ArrayList<>();
        int budget = maxRows;
        boolean moreRemaining = false;
        boolean anyFailed = false;
        for (EncryptedColumn column : columns) {
            if (budget <= 0) {
                moreRemaining = true;
                break;
            }
            ColumnPass pass = new ColumnPass(column, budget);
            try {
                pass.run();
            } catch (RuntimeException ex) {
                pass.failed = true;
                log.error("Re-encryption of {} stopped ({})", column.label(), ex.getClass().getSimpleName());
            }
            budget -= (int) (pass.moved + pass.changed);
            moreRemaining |= pass.cutShort;
            anyFailed |= pass.failed;
            if (pass.examined > 0 || pass.failed) {
                results.add(pass.result());
            }
        }
        return report(activeIds, results, moreRemaining, anyFailed);
    }

    /** A column with no key to work with, or a shape this database cannot express, is not part of the run. */
    private boolean runsOn(EncryptedColumn column, boolean postgres) {
        return !keyRings.ring(column.family()).isEmpty()
            && (column.shape() != EncryptedColumn.Shape.SEALED_JSON || postgres);
    }

    private static ReEncryptionReport report(Map<EncryptedColumn.Family, String> activeIds,
                                             List<ReEncryptionReport.ColumnResult> results,
                                             boolean moreRemaining, boolean anyFailed) {
        long examined = 0;
        long moved = 0;
        long changed = 0;
        long missing = 0;
        long unreadable = 0;
        for (ReEncryptionReport.ColumnResult result : results) {
            examined += result.examined();
            moved += result.reEncrypted();
            changed += result.changedMeanwhile();
            missing += result.missingKey();
            unreadable += result.unreadable();
        }
        ReEncryptionReport.Outcome outcome;
        if (anyFailed) {
            outcome = ReEncryptionReport.Outcome.INCOMPLETE;
        } else if (moreRemaining) {
            // More values can still be moved: run again. Any that cannot be moved are in the counts.
            outcome = ReEncryptionReport.Outcome.PARTIAL;
        } else if (missing > 0 || unreadable > 0) {
            outcome = ReEncryptionReport.Outcome.INCOMPLETE;
        } else {
            outcome = ReEncryptionReport.Outcome.COMPLETE;
        }
        return new ReEncryptionReport(outcome, activeIds, examined, moved, changed, missing, unreadable,
            moreRemaining, List.copyOf(results));
    }

    /** One stored value awaiting re-encryption: its row id and its ciphertext. */
    private record Stale(Object id, String stored) {
    }

    /** The pass over one column, page by page, within a row budget. */
    private final class ColumnPass {
        private final EncryptedColumn column;
        private final EncryptedColumnSql sql;
        private final EncryptionKeyRing ring;
        private final KeyRingCipher cipher;
        private final int budget;
        private long examined;
        private long moved;
        private long changed;
        private long missing;
        private long unreadable;
        private boolean cutShort;
        private boolean failed;
        private Object lastId;

        private ColumnPass(EncryptedColumn column, int budget) {
            this.column = column;
            this.sql = new EncryptedColumnSql(column);
            this.ring = keyRings.ring(column.family());
            this.cipher = keyRings.cipher(column.family());
            this.budget = budget;
        }

        private void run() {
            TransactionTemplate tx = new TransactionTemplate(transactionManager);
            while (true) {
                // Only values actually moved use the run's allowance; the scan cap bounds the rest.
                long allowance = budget - moved - changed;
                int limit = (int) Math.min(BATCH_SIZE, Math.min(allowance, SCAN_CAP_PER_COLUMN - examined));
                if (limit <= 0) {
                    // The allowance or the scan cap ran out with a full last page: there may be more.
                    cutShort = true;
                    return;
                }
                int size = Objects.requireNonNullElse(tx.execute(status -> page(limit)), 0);
                if (size < limit) {
                    return;
                }
            }
        }

        /** One page in one transaction; the number of values it examined. */
        private int page(int limit) {
            List<Stale> rows = select(limit);
            if (rows.isEmpty()) {
                return 0;
            }
            List<Object[]> swaps = new ArrayList<>(rows.size());
            for (Stale row : rows) {
                try {
                    swaps.add(new Object[] {cipher.encrypt(ring, cipher.decrypt(ring, row.stored())), row.id(),
                        row.stored()});
                } catch (EncryptionKeyRingException ex) {
                    if (ex.isKeyMissing()) {
                        missing++;
                    } else {
                        unreadable++;
                    }
                }
            }
            int written = 0;
            if (!swaps.isEmpty()) {
                for (int count : jdbcTemplate.batchUpdate(sql.swap(), swaps)) {
                    // A driver may report SUCCESS_NO_INFO (-2) for a batched row.
                    written += count == Statement.SUCCESS_NO_INFO ? 1 : Math.max(count, 0);
                }
            }
            moved += written;
            changed += swaps.size() - written;
            examined += rows.size();
            lastId = rows.get(rows.size() - 1).id();
            return rows.size();
        }

        private List<Stale> select(int limit) {
            boolean activeIsLegacy = EncryptionKeyRing.LEGACY_KEY_ID.equals(ring.activeKeyId());
            List<Object> args = new ArrayList<>();
            if (!activeIsLegacy) {
                args.add(cipher.legacyPrefix() + "%");
            }
            args.add(cipher.versionedPrefix() + "%");
            if (!activeIsLegacy) {
                args.add(cipher.versionedPrefix() + ring.activeKeyId() + ":%");
            }
            if (lastId != null) {
                args.add(lastId);
            }
            args.add(limit);
            return jdbcTemplate.query(sql.selectStale(activeIsLegacy, lastId != null),
                (rs, rowNum) -> new Stale(rs.getObject("id"), rs.getString("val")), args.toArray());
        }

        private ReEncryptionReport.ColumnResult result() {
            return new ReEncryptionReport.ColumnResult(column.label(), examined, moved, changed, missing,
                unreadable, failed);
        }
    }

    private boolean onPostgres() {
        try {
            return Boolean.TRUE.equals(jdbcTemplate.execute((ConnectionCallback<Boolean>) connection ->
                "PostgreSQL".equalsIgnoreCase(connection.getMetaData().getDatabaseProductName())));
        } catch (RuntimeException ex) {
            return false;
        }
    }

    /** One event per run. An audit failure is logged, never thrown: the values are already moved. */
    private void audit(ReEncryptionReport report, UUID actorId) {
        try {
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("outcome", report.outcome().name());
            Map<String, String> active = new LinkedHashMap<>();
            report.activeKeyIds().forEach((family, id) -> active.put(family.name(), id));
            details.put("activeKeyIds", active);
            details.put("examined", report.examined());
            details.put("reEncrypted", report.reEncrypted());
            details.put("changedMeanwhile", report.changedMeanwhile());
            details.put("missingKey", report.missingKey());
            details.put("unreadable", report.unreadable());
            details.put("moreRemaining", report.moreRemaining());
            // The audit row's details are a bounded text column: name the first columns, count the rest.
            // Every column's counts are in the run's report and in the log.
            List<String> named = new ArrayList<>();
            for (ReEncryptionReport.ColumnResult column : report.columns()) {
                if (named.size() == AUDIT_COLUMNS_NAMED) {
                    break;
                }
                named.add(column.column() + "=" + column.reEncrypted());
            }
            details.put("columnsTouched", report.columns().size());
            details.put("reEncryptedByColumn", named);
            if (report.columns().size() > named.size()) {
                details.put("columnsNotListed", report.columns().size() - named.size());
            }
            auditEventLogService.logEvent(AuditEventRequestDTO.builder()
                .eventType(AuditEventType.CONFIGURATION_CHANGED)
                .status(report.outcome() == ReEncryptionReport.Outcome.INCOMPLETE
                    || report.missingKey() > 0 || report.unreadable() > 0
                    ? AuditStatus.FAILURE : AuditStatus.SUCCESS)
                .entityType(AUDIT_ENTITY)
                .userId(actorId)
                .eventDescription("Stored values re-encrypted under the active key: " + report.reEncrypted()
                    + " moved")
                .details(details)
                .build());
        } catch (RuntimeException ex) {
            log.warn("Audit event for the re-encryption run was not written ({})", ex.getClass().getSimpleName());
        }
    }
}

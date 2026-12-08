package com.example.hms.security.rotation;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.security.BlindIndex;
import com.example.hms.security.crypto.EncryptionKeyRingException;
import com.example.hms.service.AuditEventLogService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Builds the identifier indexes of the rows that do not carry them, up to date, under the active index
 * key. One run for three cases:
 * <ul>
 *   <li>rows written before an index key was configured (the backfill);</li>
 *   <li>rows indexed under a key that is no longer the active one (the rebuild of an index-key
 *       rotation);</li>
 *   <li>rows whose entries no longer match their values, because a name, a phone number or an e-mail
 *       address was changed by something that does not index: a build from before this code (after a
 *       revert), or a statement written by hand.</li>
 * </ul>
 * It goes over the patients, then over the accounts ({@code security.users}), within one row limit.
 * The run reads every row, makes its entries again from its values, and writes the rows that do not
 * hold exactly those entries.
 *
 * <ul>
 *   <li><b>Bounded</b>: a run writes at most {@code maxRows} rows, read in pages of
 *       {@value #BATCH_SIZE}, one transaction per row written, a short pause between pages. Rows that
 *       cannot be indexed do not use that allowance; a cap of {@value #HARD_MAX_ROWS} rows to index
 *       per run bounds them.</li>
 *   <li><b>Resumable</b>: there is no cursor to lose. Whether a row is up to date is read from the row
 *       itself, so the next run continues where this one stopped, on any instance, after any
 *       restart.</li>
 *   <li><b>Idempotent</b>: a row that is up to date is not written, and the write happens only where
 *       the row still holds the values the entries were made from. A row the application wrote in
 *       between is left as the application wrote it.</li>
 *   <li><b>Atomic per row</b>: a row's entries and its name search tokens are written in one
 *       transaction.</li>
 *   <li><b>Conflicts are left alone</b>: where an entry must be unique (an account's e-mail address,
 *       its phone number) and another row already holds it, the row stays unindexed and is counted
 *       under {@code conflicts}. Two accounts whose addresses differ only by case, or whose numbers are
 *       one number written two ways, are for a person to resolve; the run never chooses between
 *       them.</li>
 *   <li><b>Audited</b>: a run that found something writes one audit event with its counts.</li>
 * </ul>
 *
 * <p>The entries are made from the plain values: a value stored encrypted is decrypted first, so the
 * run stays the same once the identifier columns are encrypted.
 *
 * <p>Nothing here logs or returns a value, an index entry, a token or a row id.
 */
@Service
@Slf4j
public class IdentifierIndexRebuildService {

    /** Rows per page. */
    static final int BATCH_SIZE = 200;

    /** The row limit of a run when the caller gives none. */
    public static final int DEFAULT_MAX_ROWS = 5_000;

    /** The most a single run may be asked to index, and the most it examines. */
    public static final int HARD_MAX_ROWS = 100_000;

    /** How many runs the startup pass chains before it leaves the rest to the next start or to a request. */
    static final int STARTUP_RUNS = 50;

    static final String AUDIT_ENTITY = "IDENTIFIER_INDEX";

    private final JdbcTemplate jdbcTemplate;
    private final PlatformTransactionManager transactionManager;
    private final KeyRings keyRings;
    private final AuditEventLogService auditEventLogService;
    private final long pagePauseMillis;
    private final boolean onStartup;
    private final int scanCap;

    private final AtomicBoolean running = new AtomicBoolean();

    /** The only table a run goes over, by name; every indexed table when {@code null}. Set by tests only. */
    private String onlyTable;

    @Autowired
    public IdentifierIndexRebuildService(
            JdbcTemplate jdbcTemplate, PlatformTransactionManager transactionManager, KeyRings keyRings,
            AuditEventLogService auditEventLogService,
            @Value("${app.encryption.identifier-index.page-pause-ms:25}") long pagePauseMillis,
            @Value("${app.encryption.identifier-index.rebuild-on-startup:true}") boolean onStartup) {
        this(jdbcTemplate, transactionManager, keyRings, auditEventLogService, pagePauseMillis, onStartup,
            HARD_MAX_ROWS);
    }

    /** With the most rows to index a run looks at, written or not: lower than the real one in a test. */
    IdentifierIndexRebuildService(JdbcTemplate jdbcTemplate, PlatformTransactionManager transactionManager,
                                  KeyRings keyRings, AuditEventLogService auditEventLogService,
                                  long pagePauseMillis, boolean onStartup, int scanCap) {
        this.jdbcTemplate = jdbcTemplate;
        this.transactionManager = transactionManager;
        this.keyRings = keyRings;
        this.auditEventLogService = auditEventLogService;
        this.pagePauseMillis = Math.max(0, pagePauseMillis);
        this.onStartup = onStartup;
        this.scanCap = scanCap;
    }

    /** Test-only: restricts the runs of this instance to one of the indexed tables. */
    IdentifierIndexRebuildService limitedTo(String tableName) {
        this.onlyTable = tableName;
        return this;
    }

    /**
     * After startup, on a thread of its own and never on the readiness path: indexes what is not, until
     * nothing is left. Does nothing when no index key is configured.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void startAfterReady() {
        if (!onStartup || !BlindIndex.isConfigured()) {
            return;
        }
        Thread worker = new Thread(this::runUntilDone, "identifier-index-rebuild");
        worker.setDaemon(true);
        worker.start();
    }

    /** Chains runs while each one says more rows remain. */
    void runUntilDone() {
        try {
            for (int i = 0; i < STARTUP_RUNS; i++) {
                if (run(HARD_MAX_ROWS, null).outcome() != IdentifierIndexReport.Outcome.PARTIAL) {
                    return;
                }
            }
        } catch (RuntimeException ex) {
            log.error("Identifier index rebuild stopped ({})", ex.getClass().getSimpleName());
        }
    }

    /**
     * One run.
     *
     * @param maxRows the most rows to index; held to 1..{@value #HARD_MAX_ROWS}
     * @param actorId the administrator who asked, for the audit event; {@code null} for a system run
     */
    public IdentifierIndexReport run(int maxRows, UUID actorId) {
        if (!BlindIndex.isConfigured()) {
            return IdentifierIndexReport.nothingDone(IdentifierIndexReport.Outcome.NOT_CONFIGURED);
        }
        if (!running.compareAndSet(false, true)) {
            return IdentifierIndexReport.nothingDone(IdentifierIndexReport.Outcome.ALREADY_RUNNING);
        }
        try {
            Pass pass = new Pass(BlindIndex.activeKeyId(), Math.clamp(maxRows, 1, HARD_MAX_ROWS));
            pass.run();
            IdentifierIndexReport report = pass.report();
            log.info("Identifier index rebuild: outcome={}, keyId={}, examined={}, indexed={}, changedMeanwhile={},"
                    + " unreadable={}, failed={}, conflicts={}", report.outcome(), report.activeKeyId(), report.examined(),
                report.indexed(), report.changedMeanwhile(), report.unreadable(), report.failed(),
                report.conflicts());
            if (report.examined() > 0 || pass.stopped() || actorId != null) {
                audit(report, actorId);
            }
            return report;
        } finally {
            running.set(false);
        }
    }

    /** One table's counts within a run. */
    private static final class Counts {
        private final String table;
        private long examined;
        private long indexed;
        private long changed;
        private long unreadable;
        private long failed;
        private long conflicts;
        private boolean stopped;

        private Counts(String table) {
            this.table = table;
        }

        private IdentifierIndexReport.TableResult result() {
            return new IdentifierIndexReport.TableResult(table, examined, indexed, changed, unreadable, failed,
                conflicts, stopped);
        }
    }

    /** The pass over the indexed tables, one after the other, page by page, within one row budget. */
    private final class Pass {
        private final String activeKeyId;
        private final int budget;
        private final List<IndexedTable> tables;
        private final TransactionTemplate tx = new TransactionTemplate(transactionManager);
        private final List<Counts> done = new ArrayList<>();
        private Counts counts;
        private long examined;
        private long written;
        private boolean cutShort;

        private Pass(String activeKeyId, int budget) {
            this.activeKeyId = activeKeyId;
            this.budget = budget;
            this.tables = List.of(new PatientIndexRows(jdbcTemplate, keyRings),
                new UserIndexRows(jdbcTemplate, keyRings));
        }

        /** A table whose pass stops on an error does not keep the next one from being indexed. */
        private void run() {
            for (IndexedTable table : tables) {
                if (onlyTable != null && !onlyTable.equals(table.name())) {
                    continue;
                }
                counts = new Counts(table.name());
                done.add(counts);
                try {
                    run(table);
                } catch (RuntimeException ex) {
                    counts.stopped = true;
                    log.error("Identifier index rebuild of {} stopped ({})", table.name(),
                        ex.getClass().getSimpleName());
                }
                if (cutShort) {
                    return;
                }
            }
        }

        private void run(IndexedTable table) {
            Object lastId = null;
            while (true) {
                List<IndexedTable.IndexedRow> page = table.rows(lastId, BATCH_SIZE);
                for (IndexedTable.IndexedRow row : page) {
                    if (!handle(row)) {
                        cutShort = true;
                        return;
                    }
                }
                if (page.size() < BATCH_SIZE) {
                    return;
                }
                lastId = page.get(page.size() - 1).id();
                pause();
            }
        }

        /**
         * One row: left alone when it is up to date, indexed when it is not.
         *
         * @return {@code false} when the row is to index and the run has no allowance left for it
         */
        private boolean handle(IndexedTable.IndexedRow row) {
            IndexedTable.IndexWrite write;
            try {
                write = row.pending();
            } catch (EncryptionKeyRingException ex) {
                // Counted against the scan cap only: a row that cannot be read uses no allowance.
                if (examined >= scanCap) {
                    return false;
                }
                examined++;
                counts.examined++;
                counts.unreadable++;
                return true;
            }
            if (write == null) {
                return true;
            }
            // Only rows actually handled use the run's allowance; the scan cap bounds the rest.
            if (written >= budget || examined >= scanCap) {
                return false;
            }
            examined++;
            counts.examined++;
            index(write);
            return true;
        }

        /** One row, in one transaction: its entries where it is still as read, then its tokens. */
        private void index(IndexedTable.IndexWrite write) {
            try {
                boolean swapped = Boolean.TRUE.equals(tx.execute(status -> write.apply(jdbcTemplate)));
                written++;
                if (swapped) {
                    counts.indexed++;
                } else {
                    counts.changed++;
                }
            } catch (DataIntegrityViolationException ex) {
                // Another row already holds an entry that is unique (the same e-mail address or phone
                // number once normalised). The row stays as it was, not indexed: to resolve by hand.
                counts.conflicts++;
            } catch (RuntimeException ex) {
                // The first failure names its cause; the count is in the report.
                if (counts.failed++ == 0) {
                    log.warn("Identifier index rebuild: a row of {} was not written ({})", counts.table,
                        ex.getClass().getSimpleName());
                }
            }
        }

        private void pause() {
            if (pagePauseMillis == 0) {
                return;
            }
            try {
                Thread.sleep(pagePauseMillis);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted");
            }
        }

        private boolean stopped() {
            return done.stream().anyMatch(table -> table.stopped);
        }

        private IdentifierIndexReport report() {
            long indexed = 0;
            long changed = 0;
            long unreadable = 0;
            long failed = 0;
            long conflicts = 0;
            List<IdentifierIndexReport.TableResult> results = new ArrayList<>();
            for (Counts table : done) {
                indexed += table.indexed;
                changed += table.changed;
                unreadable += table.unreadable;
                failed += table.failed;
                conflicts += table.conflicts;
                if (table.examined > 0 || table.stopped) {
                    results.add(table.result());
                }
            }
            IdentifierIndexReport.Outcome outcome;
            if (stopped()) {
                outcome = IdentifierIndexReport.Outcome.INCOMPLETE;
            } else if (cutShort && indexed + changed > 0) {
                outcome = IdentifierIndexReport.Outcome.PARTIAL;
            } else if (cutShort) {
                // Stopped on rows that cannot be indexed, with nothing done: another run would stop on the
                // same rows. Not PARTIAL, so nobody runs it again expecting progress.
                outcome = IdentifierIndexReport.Outcome.INCOMPLETE;
            } else if (unreadable > 0 || failed > 0 || conflicts > 0) {
                outcome = IdentifierIndexReport.Outcome.INCOMPLETE;
            } else {
                outcome = IdentifierIndexReport.Outcome.COMPLETE;
            }
            return new IdentifierIndexReport(outcome, activeKeyId, examined, indexed, changed, unreadable, failed,
                conflicts, cutShort, List.copyOf(results));
        }
    }

    /** One event per run. An audit failure is logged, never thrown: the rows are already written. */
    private void audit(IdentifierIndexReport report, UUID actorId) {
        try {
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("outcome", report.outcome().name());
            details.put("activeKeyId", report.activeKeyId());
            details.put("examined", report.examined());
            details.put("indexed", report.indexed());
            details.put("changedMeanwhile", report.changedMeanwhile());
            details.put("unreadable", report.unreadable());
            details.put("failed", report.failed());
            details.put("conflicts", report.conflicts());
            details.put("moreRemaining", report.moreRemaining());
            auditEventLogService.logEvent(AuditEventRequestDTO.builder()
                .eventType(AuditEventType.CONFIGURATION_CHANGED)
                .status(report.outcome() == IdentifierIndexReport.Outcome.INCOMPLETE
                    ? AuditStatus.FAILURE : AuditStatus.SUCCESS)
                .entityType(AUDIT_ENTITY)
                .userId(actorId)
                .eventDescription("Identifier indexes rebuilt under the active index key: " + report.indexed()
                    + " rows indexed")
                .details(details)
                .build());
        } catch (RuntimeException ex) {
            log.warn("Audit event for the identifier index rebuild was not written ({})",
                ex.getClass().getSimpleName());
        }
    }
}

package com.example.hms.security.rotation;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.security.BlindIndex;
import com.example.hms.security.crypto.EncryptionKeyRingException;
import com.example.hms.security.index.PatientSearchIndex;
import com.example.hms.security.index.PatientSearchTokenWriter;
import com.example.hms.service.AuditEventLogService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Builds the identifier indexes of the rows that do not carry them, up to date, under the active index
 * key: the patients, then the coverage rows (the policy number), then the accounts ({@link UserIndexPass},
 * which also counts the rows it must leave unindexed as conflicts). One run for three cases:
 * <ul>
 *   <li>rows written before an index key was configured (the backfill);</li>
 *   <li>rows indexed under a key that is no longer the active one (the rebuild of an index-key
 *       rotation);</li>
 *   <li>rows whose entries no longer match their values, because a name, a phone number or an e-mail
 *       address was changed by something that does not index: a build from before this code (after a
 *       revert), or a statement written by hand.</li>
 * </ul>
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

    private static final String PATIENTS = IdentifierIndexUsageScanner.PATIENTS;

    /** Compare-and-swap: only where the row still holds the values that were read. */
    private static final String UPDATE =
        "UPDATE clinical.patients SET email_bidx = ?, phone_primary_e164_bidx = ?, phone_primary_sub8_bidx = ?,"
            + " phone_secondary_e164_bidx = ?, phone_secondary_sub8_bidx = ?, family_key_bidx = ?, name_bidx = ?,"
            + " search_index_key_id = ?"
            + " WHERE id = ?"
            + " AND first_name IS NOT DISTINCT FROM ? AND middle_name IS NOT DISTINCT FROM ?"
            + " AND last_name IS NOT DISTINCT FROM ? AND phone_number_primary IS NOT DISTINCT FROM ?"
            + " AND phone_number_secondary IS NOT DISTINCT FROM ? AND email IS NOT DISTINCT FROM ?";

    private final JdbcTemplate jdbcTemplate;
    private final PlatformTransactionManager transactionManager;
    private final KeyRings keyRings;
    private final AuditEventLogService auditEventLogService;
    private final long pagePauseMillis;
    private final boolean onStartup;
    private final int scanCap;

    private final AtomicBoolean running = new AtomicBoolean();

    /** Set by a test only: the one table its runs go through. */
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

    private boolean runs(String tableName) {
        return onlyTable == null || onlyTable.equals(tableName);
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
            PatientPass pass = new PatientPass(BlindIndex.activeKeyId(), Math.clamp(maxRows, 1, HARD_MAX_ROWS));
            try {
                if (runs(PATIENTS)) {
                    pass.run();
                }
            } catch (RuntimeException ex) {
                pass.stopped = true;
                log.error("Identifier index rebuild of {} stopped ({})", PATIENTS, ex.getClass().getSimpleName());
            }
            // The coverage rows next, with what is left of the allowance. With none left the pass
            // only finds out whether a row remains, so that a run never says COMPLETE over rows it
            // did not look at.
            InsurancePolicyIndexPass insurance = new InsurancePolicyIndexPass(
                new InsurancePolicyIndexRows(jdbcTemplate, keyRings), pass.allowanceLeft(), scanCap, pass::pause);
            if (runs(InsurancePolicyIndexRows.TABLE)) {
                insurance.run();
            }
            // Then the accounts, the same way.
            IdentifierIndexReport.TableResult coverage = insurance.result();
            UserIndexPass users = new UserIndexPass(new UserIndexRows(jdbcTemplate, keyRings),
                new TransactionTemplate(transactionManager),
                (int) Math.max(0, pass.allowanceLeft() - coverage.indexed() - coverage.changedMeanwhile()), scanCap,
                pass::pause);
            if (runs(IdentifierIndexUsageScanner.USERS)) {
                users.run();
            }
            IdentifierIndexReport report = IdentifierIndexReport.of(pass.activeKeyId,
                pass.cutShort || insurance.cutShort() || users.cutShort(),
                List.of(pass.result(), coverage, users.result()));
            log.info("Identifier index rebuild: outcome={}, keyId={}, examined={}, indexed={}, changedMeanwhile={},"
                    + " unreadable={}, failed={}, conflicts={}", report.outcome(), report.activeKeyId(),
                report.examined(), report.indexed(), report.changedMeanwhile(), report.unreadable(), report.failed(),
                report.conflicts());
            if (!report.tables().isEmpty() || actorId != null) {
                audit(report, actorId);
            }
            return report;
        } finally {
            running.set(false);
        }
    }

    /** The pass over the patients, page by page, within a row budget. */
    private final class PatientPass {
        private final String activeKeyId;
        private final int budget;
        private final PatientIndexRows rows = new PatientIndexRows(jdbcTemplate, keyRings);
        private final TransactionTemplate tx = new TransactionTemplate(transactionManager);
        private long examined;
        private long indexed;
        private long changed;
        private long unreadable;
        private long failed;
        private boolean cutShort;
        private boolean stopped;

        private PatientPass(String activeKeyId, int budget) {
            this.activeKeyId = activeKeyId;
            this.budget = budget;
        }

        private void run() {
            Object lastId = null;
            while (true) {
                List<PatientIndexRows.Row> page = rows.page(lastId, BATCH_SIZE);
                for (PatientIndexRows.Row row : page) {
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
        private boolean handle(PatientIndexRows.Row row) {
            PatientSearchIndex.Entries entries;
            try {
                entries = rows.entriesOf(row);
            } catch (EncryptionKeyRingException ex) {
                // Counted against the scan cap only: a row that cannot be read uses no allowance.
                if (examined >= scanCap) {
                    return false;
                }
                examined++;
                unreadable++;
                return true;
            }
            if (row.holds(entries)) {
                return true;
            }
            // Only rows actually handled use the run's allowance; the scan cap bounds the rest.
            if (indexed + changed >= budget || examined >= scanCap) {
                return false;
            }
            examined++;
            index(row, entries);
            return true;
        }

        /** One row, in one transaction: its entries where it is still as read, then its tokens. */
        private void index(PatientIndexRows.Row row, PatientSearchIndex.Entries entries) {
            try {
                boolean written = Boolean.TRUE.equals(tx.execute(status -> swap(row, entries)));
                if (written) {
                    indexed++;
                } else {
                    changed++;
                }
            } catch (RuntimeException ex) {
                // The first failure names its cause; the count is in the report.
                if (failed++ == 0) {
                    log.warn("Identifier index rebuild: a row of {} was not written ({})", PATIENTS,
                        ex.getClass().getSimpleName());
                }
            }
        }

        private boolean swap(PatientIndexRows.Row row, PatientSearchIndex.Entries entries) {
            int updated = jdbcTemplate.update(UPDATE, entries.emailBidx(), entries.phonePrimaryE164Bidx(),
                entries.phonePrimarySub8Bidx(), entries.phoneSecondaryE164Bidx(),
                entries.phoneSecondarySub8Bidx(), entries.familyKeyBidx(), entries.nameBidx(), entries.keyId(),
                row.id(), row.firstName(), row.middleName(), row.lastName(), row.phonePrimary(),
                row.phoneSecondary(), row.email());
            if (updated == 0) {
                return false;
            }
            jdbcTemplate.execute((ConnectionCallback<Void>) connection -> {
                PatientSearchTokenWriter.replace(connection, (UUID) row.id(), entries.keyId(), entries.tokens());
                return null;
            });
            return true;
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

        /** How many rows the run may still write after this pass. */
        private int allowanceLeft() {
            return (int) Math.max(0, budget - indexed - changed);
        }

        /** This table's share of the run. */
        private IdentifierIndexReport.TableResult result() {
            return new IdentifierIndexReport.TableResult(PATIENTS, examined, indexed, changed, unreadable, failed,
                stopped);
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

package com.example.hms.security.rotation;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.security.BlindIndex;
import com.example.hms.security.crypto.EncryptionKeyRing;
import com.example.hms.security.crypto.EncryptionKeyRingException;
import com.example.hms.security.crypto.KeyRingCipher;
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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Builds the identifier indexes of the rows that do not carry them under the active index key: the rows
 * written before an index key was configured (the backfill), and the rows indexed under a key that is
 * no longer the active one (the rebuild of an index-key rotation). One run for both: a row is selected
 * while the key id it names is not the active one.
 *
 * <ul>
 *   <li><b>Bounded</b>: a run indexes at most {@code maxRows} rows, read in pages of
 *       {@value #BATCH_SIZE}, one transaction per row, a short pause between pages. Rows that cannot
 *       be indexed do not use that allowance; a scan cap of {@value #HARD_MAX_ROWS} rows per run
 *       bounds them, so a run always gets past them.</li>
 *   <li><b>Resumable</b>: there is no cursor to lose. The selection condition is the progress, so the
 *       next run continues where this one stopped, on any instance, after any restart.</li>
 *   <li><b>Idempotent</b>: a row on the active key is never selected, and the write happens only where
 *       the row still names another key and still holds the values the entries were made from. A row
 *       the application wrote in between is left as the application wrote it.</li>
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

    private static final String STALE =
        "(search_index_key_id IS NULL OR search_index_key_id <> ?)";

    private static final String SELECT =
        "SELECT id, first_name, middle_name, last_name, phone_number_primary, phone_number_secondary, email"
            + " FROM clinical.patients WHERE " + STALE;

    private static final String SELECT_FIRST = SELECT + " ORDER BY id LIMIT ?";
    private static final String SELECT_NEXT = SELECT + " AND id > ? ORDER BY id LIMIT ?";

    /** Compare-and-swap: only where the row still names another key and still holds what was read. */
    private static final String UPDATE =
        "UPDATE clinical.patients SET email_bidx = ?, phone_primary_e164_bidx = ?, phone_primary_sub8_bidx = ?,"
            + " phone_secondary_e164_bidx = ?, phone_secondary_sub8_bidx = ?, family_key_bidx = ?,"
            + " search_index_key_id = ?"
            + " WHERE id = ? AND " + STALE
            + " AND first_name IS NOT DISTINCT FROM ? AND middle_name IS NOT DISTINCT FROM ?"
            + " AND last_name IS NOT DISTINCT FROM ? AND phone_number_primary IS NOT DISTINCT FROM ?"
            + " AND phone_number_secondary IS NOT DISTINCT FROM ? AND email IS NOT DISTINCT FROM ?";

    private final JdbcTemplate jdbcTemplate;
    private final PlatformTransactionManager transactionManager;
    private final KeyRings keyRings;
    private final AuditEventLogService auditEventLogService;
    private final long pagePauseMillis;
    private final boolean onStartup;

    private final AtomicBoolean running = new AtomicBoolean();

    @Autowired
    public IdentifierIndexRebuildService(
            JdbcTemplate jdbcTemplate, PlatformTransactionManager transactionManager, KeyRings keyRings,
            AuditEventLogService auditEventLogService,
            @Value("${app.encryption.identifier-index.page-pause-ms:25}") long pagePauseMillis,
            @Value("${app.encryption.identifier-index.rebuild-on-startup:true}") boolean onStartup) {
        this.jdbcTemplate = jdbcTemplate;
        this.transactionManager = transactionManager;
        this.keyRings = keyRings;
        this.auditEventLogService = auditEventLogService;
        this.pagePauseMillis = Math.max(0, pagePauseMillis);
        this.onStartup = onStartup;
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
                pass.run();
            } catch (RuntimeException ex) {
                pass.stopped = true;
                log.error("Identifier index rebuild of {} stopped ({})", PATIENTS, ex.getClass().getSimpleName());
            }
            IdentifierIndexReport report = pass.report();
            log.info("Identifier index rebuild: outcome={}, keyId={}, examined={}, indexed={}, changedMeanwhile={},"
                    + " unreadable={}, failed={}", report.outcome(), report.activeKeyId(), report.examined(),
                report.indexed(), report.changedMeanwhile(), report.unreadable(), report.failed());
            if (report.examined() > 0 || pass.stopped || actorId != null) {
                audit(report, actorId);
            }
            return report;
        } finally {
            running.set(false);
        }
    }

    /** One row to index: its id and its identifiers exactly as stored. */
    private record Stored(Object id, String firstName, String middleName, String lastName, String phonePrimary,
                          String phoneSecondary, String email) {

        /** Identifiers are never printed. */
        @Override
        public String toString() {
            return "Stored[]";
        }
    }

    /** The pass over the patients, page by page, within a row budget. */
    private final class PatientPass {
        private final String activeKeyId;
        private final int budget;
        private final EncryptionKeyRing fieldRing = keyRings.ring(EncryptedColumn.Family.FIELD);
        private final KeyRingCipher fieldCipher = keyRings.cipher(EncryptedColumn.Family.FIELD);
        private final TransactionTemplate tx = new TransactionTemplate(transactionManager);
        private long examined;
        private long indexed;
        private long changed;
        private long unreadable;
        private long failed;
        private boolean cutShort;
        private boolean stopped;
        private Object lastId;

        private PatientPass(String activeKeyId, int budget) {
            this.activeKeyId = activeKeyId;
            this.budget = budget;
        }

        private void run() {
            while (true) {
                // Only rows actually handled use the run's allowance; the scan cap bounds the rest.
                long allowance = budget - indexed - changed;
                int limit = (int) Math.min(BATCH_SIZE, Math.min(allowance, HARD_MAX_ROWS - examined));
                if (limit <= 0) {
                    // The allowance or the scan cap ran out with a full last page: there may be more.
                    cutShort = true;
                    return;
                }
                List<Stored> rows = select(limit);
                for (Stored row : rows) {
                    index(row);
                }
                examined += rows.size();
                if (rows.size() < limit) {
                    return;
                }
                lastId = rows.get(rows.size() - 1).id();
                pause();
            }
        }

        private List<Stored> select(int limit) {
            return lastId == null
                ? jdbcTemplate.query(SELECT_FIRST, (rs, n) -> stored(rs), activeKeyId, limit)
                : jdbcTemplate.query(SELECT_NEXT, (rs, n) -> stored(rs), activeKeyId, lastId, limit);
        }

        private Stored stored(java.sql.ResultSet rs) throws java.sql.SQLException {
            return new Stored(rs.getObject("id"), rs.getString("first_name"), rs.getString("middle_name"),
                rs.getString("last_name"), rs.getString("phone_number_primary"),
                rs.getString("phone_number_secondary"), rs.getString("email"));
        }

        /** One row, in one transaction: its entries where it is still as read, then its tokens. */
        private void index(Stored row) {
            PatientSearchIndex.Entries entries;
            try {
                entries = PatientSearchIndex.of(plain(row.firstName()), plain(row.middleName()),
                    plain(row.lastName()), plain(row.phonePrimary()), plain(row.phoneSecondary()),
                    plain(row.email()));
            } catch (EncryptionKeyRingException ex) {
                unreadable++;
                return;
            }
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

        private boolean swap(Stored row, PatientSearchIndex.Entries entries) {
            int updated = jdbcTemplate.update(UPDATE, entries.emailBidx(), entries.phonePrimaryE164Bidx(),
                entries.phonePrimarySub8Bidx(), entries.phoneSecondaryE164Bidx(),
                entries.phoneSecondarySub8Bidx(), entries.familyKeyBidx(), entries.keyId(), row.id(),
                entries.keyId(), row.firstName(), row.middleName(), row.lastName(), row.phonePrimary(),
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

        /** The value as the application reads it: decrypted when it is stored encrypted. */
        private String plain(String stored) {
            return stored != null && fieldCipher.isCiphertext(stored) ? fieldCipher.decrypt(fieldRing, stored) : stored;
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

        private IdentifierIndexReport report() {
            IdentifierIndexReport.Outcome outcome;
            if (stopped) {
                outcome = IdentifierIndexReport.Outcome.INCOMPLETE;
            } else if (cutShort) {
                outcome = IdentifierIndexReport.Outcome.PARTIAL;
            } else if (unreadable > 0 || failed > 0) {
                outcome = IdentifierIndexReport.Outcome.INCOMPLETE;
            } else {
                outcome = IdentifierIndexReport.Outcome.COMPLETE;
            }
            List<IdentifierIndexReport.TableResult> tables = new ArrayList<>();
            if (examined > 0 || stopped) {
                tables.add(new IdentifierIndexReport.TableResult(PATIENTS, examined, indexed, changed, unreadable,
                    failed, stopped));
            }
            return new IdentifierIndexReport(outcome, activeKeyId, examined, indexed, changed, unreadable, failed,
                cutShort, List.copyOf(tables));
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

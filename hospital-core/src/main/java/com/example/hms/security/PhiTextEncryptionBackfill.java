package com.example.hms.security;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;

/**
 * Encrypts, at startup, the legacy plaintext values of text columns that
 * gained {@code @Convert(converter = EncryptedStringConverter.class)} after
 * rows were already written to them.
 *
 * <p>WHY: the converter encrypts FUTURE writes only - it deliberately returns
 * a value without a {@code gcm1:} or {@code gcm2:} prefix verbatim, so rows written before the
 * annotation existed would stay plaintext at rest for as long as nobody
 * rewrote them (the item-45 lesson; see
 * {@code CredentialReferenceEncryptionBackfill}, the first of these). This
 * finds every legacy value, encrypts it with the configured key and writes the
 * ciphertext back.
 *
 * <p>Idempotent and safe to run on every start and on several instances at
 * once: a row is selected only while it has no {@code gcm1:} or {@code gcm2:} prefix, and the
 * UPDATE repeats that condition, so an instance that loses a race writes
 * nothing, and a row the application re-wrote in between (already through the
 * converter) is never overwritten with an older value.
 *
 * <p><b>Off the readiness path.</b> The listener only starts a background
 * thread and returns, so a large {@code integration_message_event} backlog on
 * prod never holds the application's readiness: Spring Boot publishes
 * ACCEPTING_TRAFFIC after the ApplicationReadyEvent listeners return, and this
 * one returns at once.
 *
 * <p>Batched: up to {@value #BATCH_SIZE} rows per transaction (one SELECT page,
 * one JDBC batch of conditional UPDATEs, one commit), so progress survives a
 * restart, {@code payload}'s up-to-64-KB rows are never loaded all at once, and
 * a batch in which nothing could be updated ends that column's pass rather
 * than looping on the same rows. Progress is logged as counts only - never a
 * value, an id or anything read from a row.
 *
 * <p>Every SQL statement is a full constant literal - known tables, no dynamic
 * identifiers, values bound as parameters.
 *
 * <p>Skips quietly when no key is configured; logs loudly on a failure but
 * never blocks startup - a boot that fails on a backfill would take the whole
 * system down over rows that are no worse off than they were yesterday.
 *
 * <p>Known edge, shared with every converted column: a legacy plaintext value
 * that itself begins with {@code gcm1:} or {@code gcm2:} is taken for ciphertext, skipped here
 * and fails to decrypt on read.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class PhiTextEncryptionBackfill {

    private record Target(String label, String selectSql, String updateSql) {
    }

    /** One entry per converted column. Each SELECT pages by its literal LIMIT. */
    private static final List<Target> TARGETS = List.of(
        new Target("empi.merge_events.notes",
            "SELECT id, notes AS val FROM empi.merge_events"
                + " WHERE notes IS NOT NULL AND notes <> '' AND notes NOT LIKE 'gcm1:%' AND notes NOT LIKE 'gcm2:%' LIMIT 500",
            "UPDATE empi.merge_events SET notes = ?"
                + " WHERE id = ? AND notes NOT LIKE 'gcm1:%' AND notes NOT LIKE 'gcm2:%'"),
        new Target("clinical.integration_message_event.payload",
            "SELECT id, payload AS val FROM clinical.integration_message_event"
                + " WHERE payload IS NOT NULL AND payload <> '' AND payload NOT LIKE 'gcm1:%' AND payload NOT LIKE 'gcm2:%' LIMIT 500",
            "UPDATE clinical.integration_message_event SET payload = ?"
                + " WHERE id = ? AND payload NOT LIKE 'gcm1:%' AND payload NOT LIKE 'gcm2:%'"),
        // V300: the death family's narratives (death disputes, death records, fetal-death events).
        new Target("clinical.death_disputes.reason",
            "SELECT id, reason AS val FROM clinical.death_disputes"
                + " WHERE reason IS NOT NULL AND reason <> '' AND reason NOT LIKE 'gcm1:%' AND reason NOT LIKE 'gcm2:%' LIMIT 500",
            "UPDATE clinical.death_disputes SET reason = ?"
                + " WHERE id = ? AND reason NOT LIKE 'gcm1:%' AND reason NOT LIKE 'gcm2:%'"),
        new Target("clinical.death_disputes.resolution_reason",
            "SELECT id, resolution_reason AS val FROM clinical.death_disputes"
                + " WHERE resolution_reason IS NOT NULL AND resolution_reason <> '' AND resolution_reason NOT LIKE 'gcm1:%' AND resolution_reason NOT LIKE 'gcm2:%' LIMIT 500",
            "UPDATE clinical.death_disputes SET resolution_reason = ?"
                + " WHERE id = ? AND resolution_reason NOT LIKE 'gcm1:%' AND resolution_reason NOT LIKE 'gcm2:%'"),
        new Target("clinical.death_records.immediate_cause",
            "SELECT id, immediate_cause AS val FROM clinical.death_records"
                + " WHERE immediate_cause IS NOT NULL AND immediate_cause <> '' AND immediate_cause NOT LIKE 'gcm1:%' AND immediate_cause NOT LIKE 'gcm2:%' LIMIT 500",
            "UPDATE clinical.death_records SET immediate_cause = ?"
                + " WHERE id = ? AND immediate_cause NOT LIKE 'gcm1:%' AND immediate_cause NOT LIKE 'gcm2:%'"),
        new Target("clinical.death_records.underlying_cause",
            "SELECT id, underlying_cause AS val FROM clinical.death_records"
                + " WHERE underlying_cause IS NOT NULL AND underlying_cause <> '' AND underlying_cause NOT LIKE 'gcm1:%' AND underlying_cause NOT LIKE 'gcm2:%' LIMIT 500",
            "UPDATE clinical.death_records SET underlying_cause = ?"
                + " WHERE id = ? AND underlying_cause NOT LIKE 'gcm1:%' AND underlying_cause NOT LIKE 'gcm2:%'"),
        new Target("clinical.death_records.contributing_causes",
            "SELECT id, contributing_causes AS val FROM clinical.death_records"
                + " WHERE contributing_causes IS NOT NULL AND contributing_causes <> '' AND contributing_causes NOT LIKE 'gcm1:%' AND contributing_causes NOT LIKE 'gcm2:%' LIMIT 500",
            "UPDATE clinical.death_records SET contributing_causes = ?"
                + " WHERE id = ? AND contributing_causes NOT LIKE 'gcm1:%' AND contributing_causes NOT LIKE 'gcm2:%'"),
        new Target("clinical.death_records.amendment_reason",
            "SELECT id, amendment_reason AS val FROM clinical.death_records"
                + " WHERE amendment_reason IS NOT NULL AND amendment_reason <> '' AND amendment_reason NOT LIKE 'gcm1:%' AND amendment_reason NOT LIKE 'gcm2:%' LIMIT 500",
            "UPDATE clinical.death_records SET amendment_reason = ?"
                + " WHERE id = ? AND amendment_reason NOT LIKE 'gcm1:%' AND amendment_reason NOT LIKE 'gcm2:%'"),
        new Target("clinical.death_records.notes",
            "SELECT id, notes AS val FROM clinical.death_records"
                + " WHERE notes IS NOT NULL AND notes <> '' AND notes NOT LIKE 'gcm1:%' AND notes NOT LIKE 'gcm2:%' LIMIT 500",
            "UPDATE clinical.death_records SET notes = ?"
                + " WHERE id = ? AND notes NOT LIKE 'gcm1:%' AND notes NOT LIKE 'gcm2:%'"),
        new Target("clinical.death_records.entered_in_error_reason",
            "SELECT id, entered_in_error_reason AS val FROM clinical.death_records"
                + " WHERE entered_in_error_reason IS NOT NULL AND entered_in_error_reason <> '' AND entered_in_error_reason NOT LIKE 'gcm1:%' AND entered_in_error_reason NOT LIKE 'gcm2:%' LIMIT 500",
            "UPDATE clinical.death_records SET entered_in_error_reason = ?"
                + " WHERE id = ? AND entered_in_error_reason NOT LIKE 'gcm1:%' AND entered_in_error_reason NOT LIKE 'gcm2:%'"),
        new Target("clinical.fetal_death_events.creation_reason",
            "SELECT id, creation_reason AS val FROM clinical.fetal_death_events"
                + " WHERE creation_reason IS NOT NULL AND creation_reason <> '' AND creation_reason NOT LIKE 'gcm1:%' AND creation_reason NOT LIKE 'gcm2:%' LIMIT 500",
            "UPDATE clinical.fetal_death_events SET creation_reason = ?"
                + " WHERE id = ? AND creation_reason NOT LIKE 'gcm1:%' AND creation_reason NOT LIKE 'gcm2:%'"),
        new Target("clinical.fetal_death_events.supersede_reason",
            "SELECT id, supersede_reason AS val FROM clinical.fetal_death_events"
                + " WHERE supersede_reason IS NOT NULL AND supersede_reason <> '' AND supersede_reason NOT LIKE 'gcm1:%' AND supersede_reason NOT LIKE 'gcm2:%' LIMIT 500",
            "UPDATE clinical.fetal_death_events SET supersede_reason = ?"
                + " WHERE id = ? AND supersede_reason NOT LIKE 'gcm1:%' AND supersede_reason NOT LIKE 'gcm2:%'"),
        // V387 (scorecard K4): the in-app notification body.
        new Target("security.notifications.message",
            "SELECT id, message AS val FROM security.notifications"
                + " WHERE message IS NOT NULL AND message <> '' AND message NOT LIKE 'gcm1:%' AND message NOT LIKE 'gcm2:%' LIMIT 500",
            "UPDATE security.notifications SET message = ?"
                + " WHERE id = ? AND message NOT LIKE 'gcm1:%' AND message NOT LIKE 'gcm2:%'"));

    /**
     * V387: the notification's arguments, a JSON array before and the sealed document of
     * {@code SealedJsonListConverter} after. Its statements use PostgreSQL's jsonb functions, so it runs on
     * PostgreSQL only (a local H2 database holds no rows from before).
     */
    private static final Target JSONB_TARGET = new Target("security.notifications.message_args",
        "SELECT id, CAST(message_args AS TEXT) AS val FROM security.notifications"
            + " WHERE message_args IS NOT NULL AND jsonb_typeof(message_args) = 'array' LIMIT 500",
        "UPDATE security.notifications SET message_args = jsonb_build_object('sealed', CAST(? AS TEXT))"
            + " WHERE id = ? AND jsonb_typeof(message_args) = 'array'");

    /** Rows per transaction; the SELECTs' literal LIMIT says the same. */
    static final int BATCH_SIZE = 500;

    private final JdbcTemplate jdbcTemplate;
    private final PlatformTransactionManager transactionManager;

    private final EncryptedStringConverter converter = new EncryptedStringConverter();

    /** Starts the backfill on its own thread and returns: never on the readiness path. */
    @EventListener(ApplicationReadyEvent.class)
    public void startAfterReady() {
        Thread worker = new Thread(this::backfill, "phi-text-encryption-backfill");
        worker.setDaemon(true);
        worker.start();
    }

    /** The whole pass, synchronously, on the calling thread. */
    public void backfill() {
        if (!EncryptionKeyHolder.isConfigured()) {
            log.info("PHI text encryption backfill skipped: no encryption key configured");
            return;
        }
        List<Target> targets = new java.util.ArrayList<>(TARGETS);
        if (onPostgres()) {
            targets.add(JSONB_TARGET);
        }
        for (Target target : targets) {
            try {
                int updated = backfillTarget(target);
                if (updated > 0) {
                    log.info("Encrypted {} legacy {} value(s) at rest", updated, target.label());
                }
            } catch (RuntimeException ex) {
                log.error("PHI text encryption backfill failed for {}: {}",
                    target.label(), ex.getMessage(), ex);
            }
        }
    }

    private boolean onPostgres() {
        try {
            return Boolean.TRUE.equals(jdbcTemplate.execute(
                (org.springframework.jdbc.core.ConnectionCallback<Boolean>) connection ->
                    "PostgreSQL".equalsIgnoreCase(connection.getMetaData().getDatabaseProductName())));
        } catch (RuntimeException ex) {
            log.warn("PHI text encryption backfill: database product not read ({})", ex.getClass().getSimpleName());
            return false;
        }
    }

    /** One legacy row: its id and its plaintext, read as a String (a TEXT column may be a CLOB). */
    record LegacyValue(Object id, String value) {
    }

    private int backfillTarget(Target target) {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        int total = 0;
        int batches = 0;
        while (true) {
            Integer updated = tx.execute(status -> encryptOneBatch(target));
            int done = updated == null ? 0 : updated;
            if (done == 0) {
                return total;
            }
            total += done;
            batches++;
            log.info("PHI text encryption backfill: {} batch {} done, {} value(s) encrypted so far",
                target.label(), batches, total);
        }
    }

    /** One page, encrypted and written back in one transaction; the number of rows actually updated. */
    private int encryptOneBatch(Target target) {
        List<LegacyValue> rows = jdbcTemplate.query(target.selectSql(),
            (rs, rowNum) -> new LegacyValue(rs.getObject("id"), rs.getString("val")));
        if (rows.isEmpty()) {
            return 0;
        }
        List<Object[]> args = rows.stream()
            .map(row -> new Object[] {converter.convertToDatabaseColumn(row.value()), row.id()})
            .toList();
        int updated = 0;
        for (int count : jdbcTemplate.batchUpdate(target.updateSql(), args)) {
            // A driver may report SUCCESS_NO_INFO (-2) for a batched row.
            updated += count == java.sql.Statement.SUCCESS_NO_INFO ? 1 : Math.max(count, 0);
        }
        return updated;
    }
}

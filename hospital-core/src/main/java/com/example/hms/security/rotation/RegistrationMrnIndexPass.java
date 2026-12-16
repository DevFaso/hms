package com.example.hms.security.rotation;

import com.example.hms.security.BlindIndex;
import com.example.hms.security.crypto.EncryptionKeyRingException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Set;

/**
 * One rebuild run's pass over the registrations: every row whose record-number entry is not the one
 * its number gives within its hospital under the active index key is written, within what is left of
 * the run's allowance.
 *
 * <p>The entry is made from the two columns it stands for, and written only where they still hold what
 * was read: the row is always left with an entry of the number it holds.
 *
 * <p>Two active registrations at one hospital whose numbers differ only by the blanks around them
 * would be given the same entry, which the database refuses (one active registration per record number
 * and hospital). Such a row is left without the entry and counted as a conflict: the run then ends
 * {@code INCOMPLETE}, and the two rows are to be told apart by hand.
 *
 * <p>Nothing here logs or returns a number, an entry or a row id.
 */
@Slf4j
final class RegistrationMrnIndexPass {

    /** Rows per page of the usage pass. */
    private static final int PAGE = 200;

    private final RegistrationMrnIndexRows rows;
    private final int allowance;
    private final int scanCap;
    private final Runnable betweenPages;

    private long examined;
    private long indexed;
    private long changed;
    private long unreadable;
    private long failed;
    private long conflicts;
    private boolean cutShort;
    private boolean stopped;

    /**
     * @param allowance    how many rows this pass may still write (zero: it only finds out whether one
     *                     is left to write)
     * @param scanCap      the most rows to index it looks at, written or not
     * @param betweenPages the run's pause between two pages
     */
    RegistrationMrnIndexPass(RegistrationMrnIndexRows rows, int allowance, int scanCap, Runnable betweenPages) {
        this.rows = rows;
        this.allowance = Math.max(0, allowance);
        this.scanCap = scanCap;
        this.betweenPages = betweenPages;
    }

    /** Runs the pass. An error that ends it is counted, never thrown: the other tables' counts stand. */
    void run() {
        try {
            Object after = null;
            List<RegistrationMrnIndexRows.Row> page;
            do {
                page = rows.page(after, IdentifierIndexRebuildService.BATCH_SIZE);
                for (RegistrationMrnIndexRows.Row row : page) {
                    if (!handle(row)) {
                        cutShort = true;
                        return;
                    }
                }
                if (page.size() == IdentifierIndexRebuildService.BATCH_SIZE) {
                    after = page.get(page.size() - 1).id();
                    betweenPages.run();
                }
            } while (page.size() == IdentifierIndexRebuildService.BATCH_SIZE);
        } catch (RuntimeException ex) {
            stopped = true;
            log.error("Identifier index rebuild of {} stopped ({})", RegistrationMrnIndexRows.TABLE,
                ex.getClass().getSimpleName());
        }
    }

    /** @return {@code false} when the row is to index and the pass has no allowance left for it */
    private boolean handle(RegistrationMrnIndexRows.Row row) {
        String entry;
        try {
            entry = rows.entryOf(row);
        } catch (EncryptionKeyRingException ex) {
            // A row that cannot be read uses no allowance: the scan cap bounds how many are looked at.
            if (examined >= scanCap) {
                return false;
            }
            examined++;
            unreadable++;
            return true;
        }
        if (RegistrationMrnIndexRows.holds(row, entry)) {
            return true;
        }
        if (used() >= allowance || examined >= scanCap) {
            return false;
        }
        examined++;
        write(row, entry);
        return true;
    }

    private void write(RegistrationMrnIndexRows.Row row, String entry) {
        try {
            if (rows.write(row, entry)) {
                indexed++;
            } else {
                changed++;
            }
        } catch (DuplicateKeyException ex) {
            conflicts++;
        } catch (RuntimeException ex) {
            // The first failure names its cause; the count is in the report.
            if (failed++ == 0) {
                log.warn("Identifier index rebuild: a row of {} was not written ({})", RegistrationMrnIndexRows.TABLE,
                    ex.getClass().getSimpleName());
            }
        }
    }

    /** How many rows of the run's allowance this pass used. */
    long used() {
        return indexed + changed;
    }

    /** Whether rows to index were left because the allowance or the scan cap was reached. */
    boolean cutShort() {
        return cutShort;
    }

    /** This table's share of the run. */
    IdentifierIndexReport.TableResult result() {
        return new IdentifierIndexReport.TableResult(RegistrationMrnIndexRows.TABLE, examined, indexed, changed,
            unreadable, failed, conflicts, stopped);
    }

    /**
     * The registrations' usage: one entry per row, which names its own key. The key ids the entries
     * name are added to {@code keyIds}.
     *
     * <p>With an index key each row's entry is made again, as the run does: a row whose entry is not
     * the one its number gives is {@code notIndexed} when it holds none, {@code outOfDate} when it holds
     * one under the active key. A row that cannot be read is not counted as to index: the run reports
     * it as unreadable.
     *
     * @param activeKeyId the active index key's id, {@code null} when no index key is configured
     */
    static IdentifierIndexUsage usage(JdbcTemplate jdbcTemplate, KeyRings keyRings, String activeKeyId,
                                      Set<String> keyIds) {
        RegistrationMrnIndexRows rows = new RegistrationMrnIndexRows(jdbcTemplate, keyRings);
        long total = 0;
        long values = 0;
        long entries = 0;
        long onActive = 0;
        long onAnother = 0;
        long notIndexed = 0;
        long outOfDate = 0;
        Object lastId = null;
        List<RegistrationMrnIndexRows.Row> page;
        do {
            page = rows.page(lastId, PAGE);
            for (RegistrationMrnIndexRows.Row row : page) {
                total++;
                values += row.mrn() == null || row.mrn().isEmpty() ? 0 : 1;
                String keyId = BlindIndex.keyIdOf(row.entry());
                boolean toIndex = activeKeyId != null && isToIndex(rows, row);
                if (row.entry() == null) {
                    notIndexed += toIndex || (activeKeyId == null && row.mrn() != null) ? 1 : 0;
                } else {
                    entries++;
                    keyIds.add(keyId == null ? "" : keyId);
                    if (activeKeyId != null && activeKeyId.equals(keyId)) {
                        onActive++;
                        outOfDate += toIndex ? 1 : 0;
                    } else {
                        onAnother++;
                    }
                }
            }
            lastId = page.isEmpty() ? lastId : page.get(page.size() - 1).id();
        } while (page.size() == PAGE);
        return new IdentifierIndexUsage(RegistrationMrnIndexRows.TABLE, total, onActive, onAnother, notIndexed,
            outOfDate, List.of(new IdentifierIndexUsage.ColumnUsage("mrn", values, entries)), null, 0, 0);
    }

    /** Whether the row's entry is not the one its number gives; a row that cannot be read is left out. */
    private static boolean isToIndex(RegistrationMrnIndexRows rows, RegistrationMrnIndexRows.Row row) {
        try {
            return !RegistrationMrnIndexRows.holds(row, rows.entryOf(row));
        } catch (EncryptionKeyRingException ex) {
            return false;
        }
    }
}

package com.example.hms.security.rotation;

import com.example.hms.security.crypto.EncryptionKeyRingException;
import com.example.hms.security.index.UserSearchIndex;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;

/**
 * One rebuild run's pass over the accounts: every row whose index is not the one its values give under
 * the active index key is written, with its name search tokens, within what is left of the run's
 * allowance.
 *
 * <p>Each row is checked against its current values, not only against the key it names. A row is
 * written in one transaction, and only where it still holds the values that were read. A row whose
 * e-mail address or phone number entry another row already holds is left as it was and counted as a
 * conflict: to resolve by hand.
 *
 * <p>Nothing here logs or returns a value, an entry, a token or a row id.
 */
@Slf4j
final class UserIndexPass {

    private final UserIndexRows rows;
    private final TransactionTemplate tx;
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
    UserIndexPass(UserIndexRows rows, TransactionTemplate tx, int allowance, int scanCap, Runnable betweenPages) {
        this.rows = rows;
        this.tx = tx;
        this.allowance = Math.max(0, allowance);
        this.scanCap = scanCap;
        this.betweenPages = betweenPages;
    }

    /** Runs the pass. An error that ends it is counted, never thrown: the other tables' counts stand. */
    void run() {
        try {
            Object after = null;
            List<UserIndexRows.Row> page;
            do {
                page = rows.page(after, IdentifierIndexRebuildService.BATCH_SIZE);
                for (UserIndexRows.Row row : page) {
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
            log.error("Identifier index rebuild of {} stopped ({})", IdentifierIndexUsageScanner.USERS,
                ex.getClass().getSimpleName());
        }
    }

    /** @return {@code false} when the row is to index and the pass has no allowance left for it */
    private boolean handle(UserIndexRows.Row row) {
        UserSearchIndex.Entries entries;
        try {
            entries = rows.entriesOf(row);
        } catch (EncryptionKeyRingException ex) {
            // A row that cannot be read uses no allowance: the scan cap bounds how many are looked at.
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
        if (indexed + changed >= allowance || examined >= scanCap) {
            return false;
        }
        examined++;
        write(row, entries);
        return true;
    }

    /** One row, in one transaction: its entries where it is still as read, then its tokens. */
    private void write(UserIndexRows.Row row, UserSearchIndex.Entries entries) {
        try {
            if (Boolean.TRUE.equals(tx.execute(status -> rows.write(row, entries)))) {
                indexed++;
            } else {
                changed++;
            }
        } catch (DataIntegrityViolationException ex) {
            // Another row already holds an entry that is unique (the same e-mail address or phone
            // number once normalised). The row stays as it was, not indexed: to resolve by hand.
            conflicts++;
        } catch (RuntimeException ex) {
            // The first failure names its cause; the count is in the report.
            if (failed++ == 0) {
                log.warn("Identifier index rebuild: a row of {} was not written ({})", IdentifierIndexUsageScanner.USERS,
                    ex.getClass().getSimpleName());
            }
        }
    }

    /** Whether rows to index were left because the allowance or the scan cap was reached. */
    boolean cutShort() {
        return cutShort;
    }

    /** This table's share of the run. */
    IdentifierIndexReport.TableResult result() {
        return new IdentifierIndexReport.TableResult(IdentifierIndexUsageScanner.USERS, examined, indexed, changed,
            unreadable, failed, conflicts, stopped);
    }
}

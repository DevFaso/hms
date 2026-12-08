package com.example.hms.security.rotation;

import com.example.hms.security.crypto.EncryptionKeyRingException;
import lombok.extern.slf4j.Slf4j;

import java.util.List;

/**
 * One rebuild run's pass over the coverage rows: every row whose policy-number entry is not the one its
 * number gives under the active index key is written, within what is left of the run's allowance.
 *
 * <p>The entry is made from the one column it stands for, and written only where that column still
 * holds what was read: the row is always left with an entry of the number it holds.
 *
 * <p>Nothing here logs or returns a number, an entry or a row id.
 */
@Slf4j
final class InsurancePolicyIndexPass {

    private final InsurancePolicyIndexRows rows;
    private final int allowance;
    private final int scanCap;
    private final Runnable betweenPages;

    private long examined;
    private long indexed;
    private long changed;
    private long unreadable;
    private long failed;
    private boolean cutShort;
    private boolean stopped;

    /**
     * @param allowance    how many rows this pass may still write (zero: it only finds out whether one
     *                     is left to write)
     * @param scanCap      the most rows to index it looks at, written or not
     * @param betweenPages the run's pause between two pages
     */
    InsurancePolicyIndexPass(InsurancePolicyIndexRows rows, int allowance, int scanCap, Runnable betweenPages) {
        this.rows = rows;
        this.allowance = Math.max(0, allowance);
        this.scanCap = scanCap;
        this.betweenPages = betweenPages;
    }

    /** Runs the pass. An error that ends it is counted, never thrown: the other tables' counts stand. */
    void run() {
        try {
            Object after = null;
            List<InsurancePolicyIndexRows.Row> page;
            do {
                page = rows.page(after, IdentifierIndexRebuildService.BATCH_SIZE);
                for (InsurancePolicyIndexRows.Row row : page) {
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
            log.error("Identifier index rebuild of {} stopped ({})", InsurancePolicyIndexRows.TABLE,
                ex.getClass().getSimpleName());
        }
    }

    /** @return {@code false} when the row is to index and the pass has no allowance left for it */
    private boolean handle(InsurancePolicyIndexRows.Row row) {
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
        if (InsurancePolicyIndexRows.holds(row, entry)) {
            return true;
        }
        if (indexed + changed >= allowance || examined >= scanCap) {
            return false;
        }
        examined++;
        write(row, entry);
        return true;
    }

    private void write(InsurancePolicyIndexRows.Row row, String entry) {
        try {
            if (rows.write(row, entry)) {
                indexed++;
            } else {
                changed++;
            }
        } catch (RuntimeException ex) {
            // The first failure names its cause; the count is in the report.
            if (failed++ == 0) {
                log.warn("Identifier index rebuild: a row of {} was not written ({})", InsurancePolicyIndexRows.TABLE,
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
        return new IdentifierIndexReport.TableResult(InsurancePolicyIndexRows.TABLE, examined, indexed, changed,
            unreadable, failed, stopped);
    }
}

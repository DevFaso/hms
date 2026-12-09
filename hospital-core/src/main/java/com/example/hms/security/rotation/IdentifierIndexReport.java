package com.example.hms.security.rotation;

import java.util.ArrayList;
import java.util.List;

/**
 * What one identifier-index rebuild run did. Counts, the key id and table names only: never a value, an
 * index entry or a row id.
 *
 * @param outcome          how the run ended
 * @param activeKeyId      the index key the entries were made under; {@code null} when none is configured
 * @param examined         rows found not indexed, indexed under another key, or holding entries that no
 *                         longer match their values (indexed by the run or not)
 * @param indexed          rows whose entries and name search tokens the run wrote under the active key
 * @param changedMeanwhile rows the application wrote during the run (left as the application wrote them,
 *                         then looked at again by the same run; a row counts each time)
 * @param unreadable       rows with an identifier that could not be read (left as they were)
 * @param failed           rows whose write failed (left as they were)
 * @param conflicts        rows left unindexed because another row already holds an entry that must be
 *                         unique (the same e-mail address or phone number once normalised): to resolve by
 *                         hand
 * @param moreRemaining    the row limit ended the run early, or rows changed under the run and are
 *                         still to index: run it again
 * @param tables           the tables in which something was found
 */
public record IdentifierIndexReport(Outcome outcome, String activeKeyId, long examined, long indexed,
                                    long changedMeanwhile, long unreadable, long failed, long conflicts,
                                    boolean moreRemaining,
                                    List<TableResult> tables) {

    public enum Outcome {
        /** Every row is indexed under the active key. */
        COMPLETE,
        /**
         * More rows remain: the row limit was reached, or rows kept changing under the run and were
         * not indexed by it. Run again to continue.
         */
        PARTIAL,
        /**
         * Nothing more can be indexed, yet some rows could not be (see {@code unreadable},
         * {@code failed} and {@code conflicts}), or a table's pass stopped on an error, or the run stopped on rows it could
         * not index without indexing any ({@code moreRemaining} is then set, but running again would
         * stop on the same rows).
         */
        INCOMPLETE,
        /** Another run was in progress on this instance; nothing was done. */
        ALREADY_RUNNING,
        /** No index key is configured: there is nothing to index with. Nothing was done. */
        NOT_CONFIGURED
    }

    /** One table's share of the run. {@code stopped} is set when the table's pass stopped on an error. */
    public record TableResult(String table, long examined, long indexed, long changedMeanwhile, long unreadable,
                              long failed, long conflicts, boolean stopped) {

        /** A table none of whose entries is unique: no conflict can be found in it. */
        TableResult(String table, long examined, long indexed, long changedMeanwhile, long unreadable, long failed,
                    boolean stopped) {
            this(table, examined, indexed, changedMeanwhile, unreadable, failed, 0, stopped);
        }
    }

    static IdentifierIndexReport nothingDone(Outcome outcome) {
        return new IdentifierIndexReport(outcome, null, 0, 0, 0, 0, 0, 0, false, List.of());
    }

    /**
     * The report of a run over several tables: their counts added up, and one outcome for the run.
     *
     * @param cutShort  whether any table's pass left rows to index because the row limit was reached
     * @param unsettled whether rows were still changing under the run the last time it went over them,
     *                  and so are still to index
     * @param passes   every table's share, in the order the run went through them; a table in which
     *                 nothing was found is left out of {@link #tables}
     */
    static IdentifierIndexReport of(String activeKeyId, boolean cutShort, boolean unsettled,
                                    List<TableResult> passes) {
        long examined = 0;
        long indexed = 0;
        long changed = 0;
        long unreadable = 0;
        long failed = 0;
        long conflicts = 0;
        boolean stopped = false;
        List<TableResult> found = new ArrayList<>();
        for (TableResult pass : passes) {
            examined += pass.examined();
            indexed += pass.indexed();
            changed += pass.changedMeanwhile();
            unreadable += pass.unreadable();
            failed += pass.failed();
            conflicts += pass.conflicts();
            stopped |= pass.stopped();
            if (pass.examined() > 0 || pass.stopped()) {
                found.add(pass);
            }
        }
        Outcome outcome;
        if (stopped) {
            outcome = Outcome.INCOMPLETE;
        } else if (cutShort && indexed + changed > 0) {
            outcome = Outcome.PARTIAL;
        } else if (cutShort || unreadable > 0 || failed > 0 || conflicts > 0) {
            // Cut short with nothing done: the run stopped on rows it cannot index, and another run
            // would stop on the same rows. Not PARTIAL, so nobody runs it again expecting progress.
            outcome = Outcome.INCOMPLETE;
        } else if (unsettled) {
            // Rows were still changing the last time over: they are the next run's.
            outcome = Outcome.PARTIAL;
        } else {
            outcome = Outcome.COMPLETE;
        }
        return new IdentifierIndexReport(outcome, activeKeyId, examined, indexed, changed, unreadable, failed,
            conflicts, cutShort || unsettled, List.copyOf(found));
    }
}

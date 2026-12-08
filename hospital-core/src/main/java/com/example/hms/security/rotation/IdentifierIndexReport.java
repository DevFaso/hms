package com.example.hms.security.rotation;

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
 * @param changedMeanwhile rows the application wrote during the run (left as the application wrote them)
 * @param unreadable       rows with an identifier that could not be read (left as they were)
 * @param failed           rows whose write failed (left as they were)
 * @param conflicts        rows left unindexed because another row already holds an entry that must be
 *                         unique (the same e-mail address or phone number once normalised): to resolve by
 *                         hand
 * @param moreRemaining    the row limit ended the run early: run it again
 * @param tables           the tables in which something was found
 */
public record IdentifierIndexReport(Outcome outcome, String activeKeyId, long examined, long indexed,
                                    long changedMeanwhile, long unreadable, long failed, long conflicts,
                                    boolean moreRemaining,
                                    List<TableResult> tables) {

    public enum Outcome {
        /** Every row is indexed under the active key. */
        COMPLETE,
        /** The row limit was reached and more rows remain: run again to continue. */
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
    }

    static IdentifierIndexReport nothingDone(Outcome outcome) {
        return new IdentifierIndexReport(outcome, null, 0, 0, 0, 0, 0, 0, false, List.of());
    }
}

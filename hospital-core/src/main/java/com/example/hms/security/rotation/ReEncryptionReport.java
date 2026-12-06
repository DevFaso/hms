package com.example.hms.security.rotation;

import java.util.List;
import java.util.Map;

/**
 * What one re-encryption run did. Counts, key ids and table and column names only.
 *
 * @param outcome        how the run ended
 * @param activeKeyIds   the key id each ring encrypted under during the run
 * @param examined       values found on a key other than the active one (moved or not)
 * @param reEncrypted    values moved to the active key
 * @param changedMeanwhile values the application rewrote during the run (left as they were; already current)
 * @param missingKey     values whose key id is not configured (left as they were)
 * @param unreadable     values that could not be decrypted with their key (left as they were)
 * @param moreRemaining  the row limit (or a column's scan cap) ended the run early: run it again
 * @param columns        the columns in which something was found
 */
public record ReEncryptionReport(Outcome outcome, Map<EncryptedColumn.Family, String> activeKeyIds, long examined,
                                 long reEncrypted, long changedMeanwhile, long missingKey, long unreadable,
                                 boolean moreRemaining, List<ColumnResult> columns) {

    public enum Outcome {
        /** Every value is on the active key. */
        COMPLETE,
        /** The row limit was reached and more values remain to move: run again to continue. */
        PARTIAL,
        /**
         * Nothing more can be moved, yet some values could not be (see {@code missingKey} and
         * {@code unreadable}), or a column's pass stopped on an error. Running again will not help until
         * the key is restored or the value is repaired.
         */
        INCOMPLETE,
        /** Another run was in progress on this instance; nothing was done. */
        ALREADY_RUNNING
    }

    /** One column's share of the run. {@code failed} is set when the column's pass stopped on an error. */
    public record ColumnResult(String column, long examined, long reEncrypted, long changedMeanwhile,
                               long missingKey, long unreadable, boolean failed) {
    }

    static ReEncryptionReport alreadyRunning() {
        return new ReEncryptionReport(Outcome.ALREADY_RUNNING, Map.of(), 0, 0, 0, 0, 0, false, List.of());
    }
}

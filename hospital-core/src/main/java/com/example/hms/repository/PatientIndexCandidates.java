package com.example.hms.repository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * The candidate lookup of the indexed patient search ({@link PatientIndexSearch}): the one patient
 * query whose text depends on what was asked.
 *
 * <p>It is not a {@code @Query} with a switch per criterion ({@code :x IS NULL OR …}) because the
 * database plans a prepared statement once for every value: with the criteria that are off still in
 * its text, it expected next to no patient and read all of them before looking at an index. Here a
 * criterion that was not asked is not in the statement, and the statement starts from the row that is
 * looked up: the name token, the registration (record number), or the patient (phone entry, e-mail
 * entry, birth date). Measured by {@code PatientSearchPerformanceIT}.
 */
public interface PatientIndexCandidates {

    /**
     * What a candidate lookup asks. Every part that is {@code null} (or empty, for the words) is not
     * asked.
     *
     * @param words      for each typed word, the tokens it is looked up by; a patient must hold one of
     *                   each
     * @param mrn        the record number, exact: compared with the column while the column can still
     *                   be compared
     * @param mrnEntries the blind-index entries of {@code mrn}; asked with it
     * @param mrnPattern the lower-cased text a record number must hold, as a LIKE pattern: compared
     *                   with the column while the column can still be compared
     * @param mrnTypedEntries the blind-index entries of the text {@code mrnPattern} was made from, read
     *                   as a whole record number; asked with it
     * @param dob        the birth date as {@code yyyy-mm-dd}
     * @param phones     the phone entries, one of which the patient must have
     * @param emails     the e-mail entries, one of which the patient must have
     * @param hospitalId the hospital the patient must be registered at
     * @param active     the status asked for
     */
    @SuppressWarnings("java:S107")
    record Lookup(List<? extends Collection<String>> words, String mrn, Collection<String> mrnEntries,
                  String mrnPattern, Collection<String> mrnTypedEntries, String dob,
                  Collection<String> phones, Collection<String> emails, UUID hospitalId, Boolean active) {

        /** A typed text, an entry and a token are never printed. */
        @Override
        public String toString() {
            return "Lookup[]";
        }
    }

    /**
     * The ids of the patients the caller may read that pass the lookup, at most {@code limit} of them.
     * Which ones are given when there are more is of no meaning (the search then asks to be refined),
     * and an id may come twice.
     */
    List<UUID> indexedCandidateIds(Lookup lookup, int limit);
}

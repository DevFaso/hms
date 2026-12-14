package com.example.hms.security.index;

import com.example.hms.security.BlindIndex;
import com.example.hms.security.BlindIndex.Label;
import com.example.hms.utility.PatientMatchKeys;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * What a search of another record (an appointment, an invoice, a prescription) binds to find it by its
 * patient once patients are read through their indexes ({@link PatientIndexReads#on()}): the tokens of
 * the typed name's words, and the entries the text is looked up by as an e-mail address and as a phone
 * number. It also carries what the same text is looked up by as the name of a staff member's account
 * ({@link UserSearchIndex}), for the searches that read a prescriber's name too. A query reads it
 * through its getters.
 *
 * <h2>How a patient is matched through it</h2>
 * <ul>
 *   <li><b>Name:</b> every typed word (at most {@value #MAX_WORDS}, the longest ones) must be a word of
 *       the patient's first, middle or last name, or the start of one, in any order. A word of one or
 *       two letters, or longer than the longest indexed start, only as a whole word. Letters from the
 *       middle of a name no longer find it.</li>
 *   <li><b>E-mail address:</b> typed whole.</li>
 *   <li><b>Phone number:</b> the whole number or its national digits; the entry only narrows the rows,
 *       and a caller that decides whose number it is still compares the numbers themselves.</li>
 * </ul>
 * The match is made in the statement that reads the other record, inside that record's own hospital
 * condition: no list of patients is drawn first, so nothing is cut before the hospital is applied.
 *
 * <p>With no index key configured every list is {@link UserSearchIndex#NO_ENTRY} and there is no word:
 * a statement that reads this then matches nobody through an index.
 *
 * <p>It holds entries and tokens, stable pseudonyms of what was typed: never printed.
 */
public final class PatientSearchTerms {

    /** How many words of a typed name a search requires: the longest ones. */
    public static final int MAX_WORDS = 3;

    private static final String OPEN = "(:#{#terms.words} > 0"
        + " AND EXISTS (SELECT 1 FROM PatientSearchToken pst1 WHERE pst1.patientId = ";
    private static final String SECOND = " AND pst1.token IN :#{#terms.word1})"
        + " AND (:#{#terms.words} < 2 OR EXISTS (SELECT 1 FROM PatientSearchToken pst2 WHERE pst2.patientId = ";
    private static final String THIRD = " AND pst2.token IN :#{#terms.word2}))"
        + " AND (:#{#terms.words} < 3 OR EXISTS (SELECT 1 FROM PatientSearchToken pst3 WHERE pst3.patientId = ";
    private static final String CLOSE = " AND pst3.token IN :#{#terms.word3})))";

    /** JPQL: the patient {@code p} holds every typed word ({@code :terms}). */
    public static final String NAME_HELD_BY_P = OPEN + "p.id" + SECOND + "p.id" + THIRD + "p.id" + CLOSE;

    /** JPQL: the patient {@code pt} holds every typed word ({@code :terms}). */
    public static final String NAME_HELD_BY_PT = OPEN + "pt.id" + SECOND + "pt.id" + THIRD + "pt.id" + CLOSE;

    /** JPQL: the account {@code u} is not indexed, so its name is compared as it always was. */
    public static final String STAFF_ROW_PLAIN = "(:#{#terms.staffIndexed} = false OR u.searchIndexKeyId IS NULL)";

    /**
     * JPQL: the account {@code u} is indexed and holds every typed word. Its name columns may be stored
     * encrypted, so they are not compared; the same rule as the staff directory search.
     */
    public static final String STAFF_NAME_HELD_BY_U = "(:#{#terms.staffIndexed} = true AND u.searchIndexKeyId IS NOT NULL"
        + " AND :#{#terms.staffWords} > 0"
        + " AND EXISTS (SELECT 1 FROM UserSearchToken ust1 WHERE ust1.userId = u.id"
        + " AND ust1.token IN :#{#terms.staffWord1})"
        + " AND (:#{#terms.staffWords} < 2 OR EXISTS (SELECT 1 FROM UserSearchToken ust2 WHERE ust2.userId = u.id"
        + " AND ust2.token IN :#{#terms.staffWord2}))"
        + " AND (:#{#terms.staffWords} < 3 OR EXISTS (SELECT 1 FROM UserSearchToken ust3 WHERE ust3.userId = u.id"
        + " AND ust3.token IN :#{#terms.staffWord3})))";

    private final List<List<String>> words;
    private final List<String> emails;
    private final List<String> phones;
    private final boolean staffIndexed;
    private final List<List<String>> staffWords;
    private final List<String> mrns;

    private PatientSearchTerms(List<List<String>> words, List<String> emails, List<String> phones,
                               boolean staffIndexed, List<List<String>> staffWords) {
        this(words, emails, phones, staffIndexed, staffWords, UserSearchIndex.NO_ENTRY);
    }

    @SuppressWarnings("java:S107")
    private PatientSearchTerms(List<List<String>> words, List<String> emails, List<String> phones,
                               boolean staffIndexed, List<List<String>> staffWords, List<String> mrns) {
        this.words = words;
        this.emails = emails;
        this.phones = phones;
        this.staffIndexed = staffIndexed;
        this.staffWords = staffWords;
        this.mrns = mrns;
    }

    /**
     * These terms, with the typed text also read as a record number (MRN).
     *
     * @param entries the blind-index entries of the text as a record number, at the hospitals it may be
     *                held at ({@code RegistrationMrnIndex.candidates}); never empty
     */
    public PatientSearchTerms withRecordNumber(List<String> entries) {
        return new PatientSearchTerms(words, emails, phones, staffIndexed, staffWords,
            entries == null || entries.isEmpty() ? UserSearchIndex.NO_ENTRY : entries);
    }

    /**
     * @param name  the typed name; {@code null} or blank for none
     * @param email the typed e-mail address, whole; {@code null} or blank for none
     * @param phone the typed phone number; {@code null} or blank for none
     */
    public static PatientSearchTerms of(String name, String email, String phone) {
        return new PatientSearchTerms(nameWordTokens(name), emailEntries(email), phoneEntries(phone),
            UserSearchIndex.indexed(), UserSearchIndex.nameWordTokens(name));
    }

    /** The terms of a search by name alone. */
    public static PatientSearchTerms ofName(String name) {
        return of(name, null, null);
    }

    /**
     * What a typed patient name is looked up by: for each of its words (folded, at most
     * {@value #MAX_WORDS}, the longest first), the tokens of that word, one per index key.
     *
     * @return one list per word, none of them empty; no list at all when no index key is configured or
     *         the text has no word
     */
    public static List<List<String>> nameWordTokens(String typedName) {
        if (!BlindIndex.isConfigured()) {
            return List.of();
        }
        List<String> typed = new ArrayList<>(new LinkedHashSet<>(PatientMatchKeys.nameWords(typedName)));
        typed.sort(Comparator.comparingInt(String::length).reversed());
        List<List<String>> tokens = new ArrayList<>();
        for (String word : typed.subList(0, Math.min(MAX_WORDS, typed.size()))) {
            tokens.add(BlindIndex.tokenCandidates(Label.PATIENT_NAME_PART, word));
        }
        return List.copyOf(tokens);
    }

    /**
     * The entries a patient's e-mail address is looked up by: one per index key,
     * {@link UserSearchIndex#NO_ENTRY} when there is nothing to look up. Never empty.
     */
    public static List<String> emailEntries(String email) {
        return entries(Label.PATIENT_EMAIL, email);
    }

    /**
     * The entries a patient's phone number is narrowed by: those of its national digits (or of all its
     * digits, for a short number), one per index key; {@link UserSearchIndex#NO_ENTRY} when the text
     * holds no number. Never empty.
     *
     * <p>The entry is made from the digits as typed and says nothing of the country: it narrows the
     * rows, and the full numbers are compared wherever one patient is decided on.
     */
    public static List<String> phoneEntries(String phone) {
        return entries(Label.PATIENT_PHONE_SUB8, phone);
    }

    private static List<String> entries(Label label, String value) {
        if (!BlindIndex.isConfigured()) {
            return UserSearchIndex.NO_ENTRY;
        }
        List<String> entries = BlindIndex.candidates(label, value);
        return entries.isEmpty() ? UserSearchIndex.NO_ENTRY : entries;
    }

    /** How many words of the typed name a patient must hold (0 to {@value #MAX_WORDS}). */
    public int getWords() {
        return words.size();
    }

    public List<String> getWord1() {
        return word(words, 0);
    }

    public List<String> getWord2() {
        return word(words, 1);
    }

    public List<String> getWord3() {
        return word(words, 2);
    }

    /** The typed e-mail address as a patient's whole e-mail address. */
    public List<String> getEmails() {
        return emails;
    }

    /** The typed phone number as a patient's national digits. */
    public List<String> getPhones() {
        return phones;
    }

    /** The entries a record number is looked up by; a text no entry can be when none was given. */
    public List<String> getMrns() {
        return mrns;
    }

    /**
     * Whether the record number column can still be compared by the database: a query that reads these
     * terms compares it only then.
     */
    public boolean isMrnColumnReadable() {
        return RegistrationMrnIndex.columnReadable();
    }

    /** Whether accounts are indexed: an indexed account is then matched through its index. */
    public boolean isStaffIndexed() {
        return staffIndexed;
    }

    /** How many words of the typed name an indexed account must hold. */
    public int getStaffWords() {
        return staffWords.size();
    }

    public List<String> getStaffWord1() {
        return word(staffWords, 0);
    }

    public List<String> getStaffWord2() {
        return word(staffWords, 1);
    }

    public List<String> getStaffWord3() {
        return word(staffWords, 2);
    }

    private static List<String> word(List<List<String>> words, int index) {
        return index < words.size() ? words.get(index) : UserSearchIndex.NO_ENTRY;
    }

    @Override
    public String toString() {
        return "PatientSearchTerms[words=" + words.size() + ", staffWords=" + staffWords.size() + "]";
    }
}

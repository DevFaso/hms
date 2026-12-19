package com.example.hms.repository;

import com.example.hms.model.Patient;
import com.example.hms.security.BlindIndex;
import com.example.hms.security.BlindIndex.Label;
import com.example.hms.security.index.PatientSearchIndex;
import com.example.hms.security.index.RegistrationMrnIndex;
import com.example.hms.utility.PatientMatchKeys;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The patient search as it is read through the blind indexes and the name search tokens.
 *
 * <h2>How a search is answered</h2>
 * <ol>
 *   <li>The typed name is folded and split into words ({@link PatientMatchKeys#nameWords}). Every word
 *       must be the start of a word of the patient's name, in any order; a word of one or two letters
 *       must be a whole word of it. A phone number is looked up by its eight national digits, an
 *       e-mail address whole.</li>
 *   <li>The database gives at most {@value #CANDIDATE_CAP} candidate ids, in the caller's scope
 *       ({@link PatientIndexCandidates}): once by the name tokens, and once by the record number
 *       and the other criteria.</li>
 *   <li>The candidates are read, each one is checked against what was typed (a token is a shortened
 *       hash, and only the first {@value PatientSearchIndex#MAX_PREFIX} letters of a word have one),
 *       ranked, put in name order and paged here.</li>
 * </ol>
 * When there were more candidates than are read, the page says so ({@link PatientSearchPage#refine()}).
 *
 * <h2>What it does not do</h2>
 * It does not find a name by letters from its middle, a phone number by a part of it, or an e-mail
 * address by a part of it; and a list with no criterion is in order of registration, newest first,
 * not in name order. The record number typed into the name box is matched as before (any part of it)
 * while its column can still be compared, and typed whole, in any letter case, once the record numbers
 * are stored encrypted.
 *
 * <p>Nothing here logs: a typed text and a token are never printed.
 */
public final class PatientIndexSearch {

    /** The most candidates a search reads. */
    public static final int CANDIDATE_CAP = 200;

    /** The most patients a matcher's name block holds. */
    public static final int BLOCK_CAP = 200;

    /** How many typed words the database is asked for; any further word is checked on the candidates. */
    private static final int WORD_SLOTS = 3;

    /**
     * What is searched for.
     *
     * @param mrn    the record number, exact
     * @param name   the typed name (or record number), folded or not
     * @param dob    the birth date as {@code yyyy-mm-dd}
     * @param phone  the typed phone number
     * @param email  the typed e-mail address
     */
    public record Terms(String mrn, String name, String dob, String phone, String email, UUID hospitalId,
                        Boolean active) {

        /** A typed text is never printed. */
        @Override
        public String toString() {
            return "Terms[]";
        }
    }

    private PatientIndexSearch() {
    }

    /** The page of the search for these terms. */
    public static Page<Patient> search(PatientRepository patients, Terms terms, Pageable pageable) {
        String name = PatientMatchKeys.foldName(terms.name());
        boolean byPhone = terms.phone() != null;
        boolean byEmail = terms.email() != null;
        if (name == null && terms.mrn() == null && terms.dob() == null && !byPhone && !byEmail) {
            return patients.indexedListNewestFirst(terms.hospitalId(), terms.active(),
                PageRequest.of(pageable.getPageNumber(), pageable.getPageSize()));
        }
        List<String> phones = byPhone
            ? BlindIndex.candidatesOfKey(Label.PATIENT_PHONE_SUB8, PatientMatchKeys.phoneKey(terms.phone())) : null;
        List<String> emails = byEmail ? BlindIndex.candidates(Label.PATIENT_EMAIL, terms.email()) : null;
        if ((byPhone && phones.isEmpty()) || (byEmail && emails.isEmpty())) {
            // A phone filter with no digit, or a blank address: it names nobody, never everybody.
            return new PatientSearchPage(List.of(), pageable, 0, false);
        }
        // The record number asked for, and the typed name read as a whole record number: their entries
        // at the hospital asked for, or at every hospital when none is.
        List<String> mrnEntries = terms.mrn() == null ? null : mrnEntries(patients, terms.hospitalId(), terms.mrn());
        List<String> typedEntries = name == null ? null : mrnEntries(patients, terms.hospitalId(), terms.name());
        List<String> words = PatientMatchKeys.nameWords(name);
        // Kept apart: a candidate the tokens gave is checked against the typed words, one the record
        // number (or the other criteria alone) gave is kept as it is.
        Set<UUID> byToken = new LinkedHashSet<>();
        Set<UUID> byOther = new LinkedHashSet<>();
        boolean more = false;
        if (!words.isEmpty()) {
            more = take(byToken, patients.indexedCandidateIds(new PatientIndexCandidates.Lookup(slots(words),
                terms.mrn(), mrnEntries, null, null, terms.dob(), phones, emails, terms.hospitalId(),
                terms.active()), CANDIDATE_CAP + 1));
        }
        // With a typed name, the one search box also takes a record number: matched as it always was.
        more |= take(byOther, patients.indexedCandidateIds(new PatientIndexCandidates.Lookup(List.of(),
            terms.mrn(), mrnEntries, PatientMatchKeys.nameContainsPattern(name), typedEntries, terms.dob(),
            phones, emails, terms.hospitalId(), terms.active()), CANDIDATE_CAP + 1));
        Set<UUID> ids = new LinkedHashSet<>(byToken);
        ids.addAll(byOther);
        if (ids.isEmpty()) {
            return new PatientSearchPage(List.of(), pageable, 0, false);
        }
        List<Patient> found = new ArrayList<>(patients.findCandidatesByIdIn(ids));
        found.removeIf(p -> !byOther.contains(p.getId()) && !holdsEveryWord(p, words));
        if (terms.mrn() != null) {
            // An entry names a number in any letter case; the record number asked for is exact, as the
            // column comparison was.
            Set<UUID> holders = patients.patientIdsHoldingRecordNumber(terms.mrn(), terms.hospitalId(), true);
            found.removeIf(p -> !holders.contains(p.getId()));
        }
        found.sort(order(name));
        int from = (int) Math.min(pageable.getOffset(), found.size());
        int to = Math.min(from + pageable.getPageSize(), found.size());
        return new PatientSearchPage(List.copyOf(found.subList(from, to)), pageable, found.size(), more);
    }

    private static List<String> mrnEntries(PatientRepository patients, UUID hospitalId, String mrn) {
        return hospitalId != null ? RegistrationMrnIndex.candidates(hospitalId, mrn)
            : patients.mrnEntriesAtEveryHospital(mrn);
    }

    /** Adds a capped page of ids; says whether the page was cut. */
    private static boolean take(Set<UUID> ids, List<UUID> page) {
        boolean more = page.size() > CANDIDATE_CAP;
        ids.addAll(more ? page.subList(0, CANDIDATE_CAP) : page);
        return more;
    }

    /** The tokens of the typed words the database is asked for: the longest words, which name the fewest. */
    private static List<List<String>> slots(List<String> words) {
        List<String> longestFirst = new ArrayList<>(new LinkedHashSet<>(words));
        longestFirst.sort(Comparator.comparingInt(String::length).reversed());
        List<List<String>> slots = new ArrayList<>();
        for (String word : longestFirst.subList(0, Math.min(WORD_SLOTS, longestFirst.size()))) {
            slots.add(wordTokens(word));
        }
        return slots;
    }

    /**
     * The tokens a typed word is looked up by: its own (a whole word, or a start of
     * {@value PatientSearchIndex#MIN_PREFIX} to {@value PatientSearchIndex#MAX_PREFIX} letters), and
     * for a longer word the token of its first {@value PatientSearchIndex#MAX_PREFIX} letters, since a
     * longer start has no token. Under every index key.
     */
    static List<String> wordTokens(String word) {
        List<String> tokens = new ArrayList<>(BlindIndex.tokenCandidates(Label.PATIENT_NAME_PART, word));
        if (word.codePointCount(0, word.length()) > PatientSearchIndex.MAX_PREFIX) {
            tokens.addAll(BlindIndex.tokenCandidates(Label.PATIENT_NAME_PART, start(word, PatientSearchIndex.MAX_PREFIX)));
        }
        return tokens;
    }

    /**
     * The tokens a matcher draws its name candidates by: for each word of the text, the word's own
     * tokens and the token of its first {@value PatientSearchIndex#MIN_PREFIX} letters, so a name
     * spelt differently after them is still a candidate.
     */
    static Collection<String> blockTokens(String text) {
        Set<String> tokens = new LinkedHashSet<>();
        for (String word : PatientMatchKeys.nameWords(text)) {
            tokens.addAll(wordTokens(word));
            if (word.codePointCount(0, word.length()) > PatientSearchIndex.MIN_PREFIX) {
                tokens.addAll(BlindIndex.tokenCandidates(Label.PATIENT_NAME_PART,
                    start(word, PatientSearchIndex.MIN_PREFIX)));
            }
        }
        return tokens;
    }

    /** The tokens of the words of a name as they are written: no shorter start. */
    private static Set<String> wholeTokens(String text) {
        Set<String> tokens = new LinkedHashSet<>();
        for (String word : PatientMatchKeys.nameWords(text)) {
            tokens.addAll(wordTokens(word));
        }
        return tokens;
    }

    /**
     * A matcher's name block: the patients to score against a first and a last name, the closest by
     * name first, at most {@value #BLOCK_CAP}.
     *
     * <p>With both names: the patients that hold a word of each as written, then those that hold a
     * word starting like each (the first {@value PatientSearchIndex#MIN_PREFIX} letters, so a name
     * spelt differently after them is still scored), then, while there is room, those that hold a word
     * of either as written. With one name: its words as written, then the words that start like them.
     * Within a step the order is the patients' ids: no step prefers the newest records.
     *
     * <p>The block says when a step had more patients than it could take.
     *
     * <p>With a hospital, every step is taken among the patients with an active registration at that
     * hospital: a caller that keeps only its hospital's patients is not given a block filled with
     * another's.
     */
    static PatientNameBlock nameBlock(PatientRepository patients, String firstName, String lastName,
                                      UUID hospitalId) {
        Set<String> firstWhole = wholeTokens(firstName);
        Set<String> lastWhole = wholeTokens(lastName);
        Set<String> either = new LinkedHashSet<>(firstWhole);
        either.addAll(lastWhole);
        if (either.isEmpty()) {
            return new PatientNameBlock(List.of(), false);
        }
        Map<UUID, Patient> block = new LinkedHashMap<>();
        Pageable oneMore = PageRequest.of(0, BLOCK_CAP + 1);
        boolean capped;
        if (!firstWhole.isEmpty() && !lastWhole.isEmpty()) {
            capped = take(block, holdingBoth(patients, firstWhole, lastWhole, hospitalId, oneMore));
            capped |= take(block, holdingBoth(patients, blockTokens(firstName), blockTokens(lastName), hospitalId,
                oneMore));
            capped |= take(block, holding(patients, either, hospitalId, oneMore));
        } else {
            Set<String> near = new LinkedHashSet<>(blockTokens(firstName));
            near.addAll(blockTokens(lastName));
            capped = take(block, holding(patients, either, hospitalId, oneMore));
            capped |= take(block, holding(patients, near, hospitalId, oneMore));
        }
        return new PatientNameBlock(List.copyOf(block.values()), capped);
    }

    /** The holders of one of the tokens: at the hospital when one is given, anywhere otherwise. */
    private static List<Patient> holding(PatientRepository patients, Collection<String> tokens, UUID hospitalId,
                                         Pageable page) {
        return hospitalId == null ? patients.findAllHoldingToken(tokens, page)
            : patients.findAllHoldingTokenAt(tokens, hospitalId, page);
    }

    /** The holders of one of these tokens and one of those: at the hospital when one is given. */
    private static List<Patient> holdingBoth(PatientRepository patients, Collection<String> tokens,
                                             Collection<String> others, UUID hospitalId, Pageable page) {
        return hospitalId == null ? patients.findAllHoldingBothTokens(tokens, others, page)
            : patients.findAllHoldingBothTokensAt(tokens, others, hospitalId, page);
    }

    /**
     * Adds what was found to the block while it has room.
     *
     * @return {@code true} when there was more than the block could take
     */
    private static boolean take(Map<UUID, Patient> block, List<Patient> found) {
        boolean more = found.size() > BLOCK_CAP;
        for (Patient patient : found) {
            if (!block.containsKey(patient.getId())) {
                if (block.size() >= BLOCK_CAP) {
                    return true;
                }
                block.put(patient.getId(), patient);
            }
        }
        return more;
    }

    private static String start(String word, int letters) {
        return word.substring(0, word.offsetByCodePoints(0, letters));
    }

    /**
     * Whether the patient's name holds every typed word: each is the start of a word of the first,
     * middle or last name, and a word shorter than {@value PatientSearchIndex#MIN_PREFIX} letters is a
     * whole word of it.
     */
    static boolean holdsEveryWord(Patient patient, List<String> typedWords) {
        List<String> nameWords = new ArrayList<>(PatientMatchKeys.nameWords(patient.getFirstName()));
        nameWords.addAll(PatientMatchKeys.nameWords(patient.getMiddleName()));
        nameWords.addAll(PatientMatchKeys.nameWords(patient.getLastName()));
        for (String typed : typedWords) {
            boolean whole = typed.codePointCount(0, typed.length()) < PatientSearchIndex.MIN_PREFIX;
            boolean held = nameWords.stream().anyMatch(word -> whole ? word.equals(typed) : word.startsWith(typed));
            if (!held) {
                return false;
            }
        }
        return true;
    }

    /**
     * The order of a search's results, as the column search ranks them: a name equal to the typed text,
     * then a name that starts with it, then a word of the full name that starts with it, then any
     * other match; then by last name, first name and id.
     */
    static Comparator<Patient> order(String foldedName) {
        return Comparator.<Patient>comparingInt(p -> rank(p, foldedName))
            .thenComparing(p -> folded(p.getLastName()))
            .thenComparing(p -> folded(p.getFirstName()))
            .thenComparing(p -> String.valueOf(p.getId()));
    }

    private static int rank(Patient patient, String term) {
        if (term == null) {
            return 0;
        }
        String first = folded(patient.getFirstName());
        String middle = folded(patient.getMiddleName());
        String last = folded(patient.getLastName());
        if (first.equals(term) || last.equals(term) || (first + ' ' + last).equals(term)
                || (last + ' ' + first).equals(term)) {
            return 0;
        }
        if (first.startsWith(term) || last.startsWith(term) || (!middle.isEmpty() && middle.startsWith(term))) {
            return 1;
        }
        if ((' ' + first + ' ' + middle + ' ' + last).contains(' ' + term)) {
            return 2;
        }
        return 3;
    }

    private static String folded(String value) {
        String folded = PatientMatchKeys.foldName(value);
        return folded == null ? "" : folded.toLowerCase(Locale.ROOT);
    }
}

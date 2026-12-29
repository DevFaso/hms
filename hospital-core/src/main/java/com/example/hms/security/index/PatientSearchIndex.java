package com.example.hms.security.index;

import com.example.hms.model.Patient;
import com.example.hms.security.BlindIndex;
import com.example.hms.security.BlindIndex.Label;
import com.example.hms.utility.PatientMatchKeys;

import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/**
 * What is indexed of a patient: the blind-index entries of the e-mail address, of both phone numbers, of
 * the family name and of the national health code, and the name search tokens. One definition, used by the write path
 * ({@link PatientIdentifierIndexListener}, {@link PatientSearchTokenListener}) and by the rebuild run,
 * so a row indexed on save and a row indexed by the run carry the same entries.
 *
 * <h2>Name search tokens</h2>
 * For each word of the folded first, middle and last name ({@link PatientMatchKeys#nameWords}):
 * <ul>
 *   <li>one <b>whole-word</b> token ({@link #WHOLE_WORD}), whatever the word's length, so a name of
 *       two letters is found by typing it;</li>
 *   <li>one <b>prefix</b> token ({@link #PREFIX}) for each start of the word of
 *       {@value #MIN_PREFIX} to {@value #MAX_PREFIX} characters, the whole word included when it is
 *       that short.</li>
 * </ul>
 * A token is the same text whatever its kind: the kind says what it is the token of.
 *
 * <h2>Telling a row that is out of date</h2>
 * Every entry is made from a value of the row, and the entry of the whole name stands for the tokens.
 * So a row is up to date exactly when making its entries again gives the ones it holds
 * ({@link Entries#matches}). A row whose name, phone number or e-mail address was changed by something
 * that does not index (an older build, a statement written by hand) fails that test, and the rebuild
 * run indexes it again.
 *
 * <p>Nothing here logs, and no message carries a value or an entry.
 */
public final class PatientSearchIndex {

    /** Token kind: a whole word of the name. */
    public static final short WHOLE_WORD = 0;

    /** Token kind: the start of a word of the name. */
    public static final short PREFIX = 1;

    /** The shortest start of a word that gets a token. */
    public static final int MIN_PREFIX = 3;

    /** The longest start of a word that gets a token. */
    public static final int MAX_PREFIX = 10;

    /** One name search token and its kind. */
    public record Token(String token, short kind) {
    }

    /**
     * The entries of one patient, all made under one index key.
     *
     * @param keyId the id of that key
     */
    public record Entries(String keyId, String emailBidx, String phonePrimaryE164Bidx,
                          String phonePrimarySub8Bidx, String phoneSecondaryE164Bidx,
                          String phoneSecondarySub8Bidx, String familyKeyBidx, String nameBidx,
                          String nationalHealthCodeBidx, Set<Token> tokens) {

        /**
         * Whether a row that holds these index columns is up to date with these entries: it names
         * their key and holds every one of them. A row that is not carries entries made from values
         * it no longer has (or from another key), and is to index again.
         */
        public boolean matches(String storedKeyId, String storedEmailBidx, String storedPhonePrimaryE164Bidx,
                               String storedPhonePrimarySub8Bidx, String storedPhoneSecondaryE164Bidx,
                               String storedPhoneSecondarySub8Bidx, String storedFamilyKeyBidx,
                               String storedNameBidx) {
            return matches(storedKeyId, storedEmailBidx, storedPhonePrimaryE164Bidx, storedPhonePrimarySub8Bidx,
                storedPhoneSecondaryE164Bidx, storedPhoneSecondarySub8Bidx, storedFamilyKeyBidx, storedNameBidx, null);
        }

        /** As above, for a row that also holds an entry of its national health code (null: it holds none). */
        public boolean matches(String storedKeyId, String storedEmailBidx, String storedPhonePrimaryE164Bidx,
                               String storedPhonePrimarySub8Bidx, String storedPhoneSecondaryE164Bidx,
                               String storedPhoneSecondarySub8Bidx, String storedFamilyKeyBidx,
                               String storedNameBidx, String storedNationalHealthCodeBidx) {
            return Objects.equals(keyId, storedKeyId)
                && Objects.equals(nationalHealthCodeBidx, storedNationalHealthCodeBidx)
                && Objects.equals(emailBidx, storedEmailBidx)
                && Objects.equals(phonePrimaryE164Bidx, storedPhonePrimaryE164Bidx)
                && Objects.equals(phonePrimarySub8Bidx, storedPhonePrimarySub8Bidx)
                && Objects.equals(phoneSecondaryE164Bidx, storedPhoneSecondaryE164Bidx)
                && Objects.equals(phoneSecondarySub8Bidx, storedPhoneSecondarySub8Bidx)
                && Objects.equals(familyKeyBidx, storedFamilyKeyBidx)
                && Objects.equals(nameBidx, storedNameBidx);
        }

        /** An entry is a stable pseudonym of its value: never printed. */
        @Override
        public String toString() {
            return "Entries[keyId=" + keyId + ", tokens=" + tokens.size() + "]";
        }
    }

    private PatientSearchIndex() {
    }

    /**
     * The entries of a patient with these plain values, under the active index key.
     *
     * @throws com.example.hms.security.crypto.EncryptionKeyRingException when no index key is configured
     */
    public static Entries of(String firstName, String middleName, String lastName, String phonePrimary,
                             String phoneSecondary, String email) {
        return of(firstName, middleName, lastName, phonePrimary, phoneSecondary, email, null);
    }

    /** As above, for a patient who also carries a national health code (null or blank: none). */
    public static Entries of(String firstName, String middleName, String lastName, String phonePrimary,
                             String phoneSecondary, String email, String nationalHealthCode) {
        return new Entries(BlindIndex.activeKeyId(),
            BlindIndex.of(Label.PATIENT_EMAIL, email),
            BlindIndex.of(Label.PATIENT_PHONE_E164, phonePrimary),
            BlindIndex.of(Label.PATIENT_PHONE_SUB8, phonePrimary),
            BlindIndex.of(Label.PATIENT_PHONE_E164, phoneSecondary),
            BlindIndex.of(Label.PATIENT_PHONE_SUB8, phoneSecondary),
            familyEntry(lastName),
            nameEntry(firstName, middleName, lastName),
            BlindIndex.of(Label.PATIENT_HEALTH_CODE, nationalHealthCode),
            tokens(firstName, middleName, lastName));
    }

    /** The entry of the whole name: it stands for the name search tokens of the row. */
    public static String nameEntry(String firstName, String middleName, String lastName) {
        return BlindIndex.of(Label.PATIENT_NAME, wholeName(firstName, middleName, lastName));
    }

    /** The entry of the family name, as the duplicate check blocks on it. */
    public static String familyEntry(String lastName) {
        return BlindIndex.of(Label.PATIENT_FAMILY_KEY, lastName);
    }

    /** First, middle and last name in one text; the words are what counts, the blanks are folded away. */
    private static String wholeName(String firstName, String middleName, String lastName) {
        StringBuilder name = new StringBuilder();
        for (String part : new String[] {firstName, middleName, lastName}) {
            if (part != null) {
                name.append(part).append(' ');
            }
        }
        return name.toString();
    }

    /** The name search tokens of a patient with these names, under the active index key. */
    public static Set<Token> tokens(String firstName, String middleName, String lastName) {
        Set<String> words = new LinkedHashSet<>();
        words.addAll(PatientMatchKeys.nameWords(firstName));
        words.addAll(PatientMatchKeys.nameWords(middleName));
        words.addAll(PatientMatchKeys.nameWords(lastName));
        Set<Token> tokens = new LinkedHashSet<>();
        for (String word : words) {
            tokens.add(new Token(BlindIndex.token(Label.PATIENT_NAME_PART, word), WHOLE_WORD));
            int length = word.codePointCount(0, word.length());
            for (int size = MIN_PREFIX; size <= Math.min(MAX_PREFIX, length); size++) {
                String start = word.substring(0, word.offsetByCodePoints(0, size));
                tokens.add(new Token(BlindIndex.token(Label.PATIENT_NAME_PART, start), PREFIX));
            }
        }
        return Set.copyOf(tokens);
    }

    /**
     * Brings a patient's index columns in line with its values, before it is written.
     *
     * <ul>
     *   <li>An index key is configured: every entry is made again under the active key, and the row
     *       names that key.</li>
     *   <li>No index key: nothing is indexed. A row that was indexed before loses its entries (they
     *       could no longer follow its values), so it is plainly a row to index again.</li>
     * </ul>
     */
    public static void stamp(Patient patient) {
        if (!BlindIndex.isConfigured()) {
            if (patient.getSearchIndexKeyId() != null) {
                apply(patient, new Entries(null, null, null, null, null, null, null, null, null, Set.of()));
            }
            return;
        }
        apply(patient, of(patient.getFirstName(), patient.getMiddleName(), patient.getLastName(),
            patient.getPhoneNumberPrimary(), patient.getPhoneNumberSecondary(), patient.getEmail(),
            patient.getNationalHealthCode()));
    }

    private static void apply(Patient patient, Entries entries) {
        patient.setEmailBidx(entries.emailBidx());
        patient.setPhonePrimaryE164Bidx(entries.phonePrimaryE164Bidx());
        patient.setPhonePrimarySub8Bidx(entries.phonePrimarySub8Bidx());
        patient.setPhoneSecondaryE164Bidx(entries.phoneSecondaryE164Bidx());
        patient.setPhoneSecondarySub8Bidx(entries.phoneSecondarySub8Bidx());
        patient.setFamilyKeyBidx(entries.familyKeyBidx());
        patient.setNameBidx(entries.nameBidx());
        patient.setNationalHealthCodeBidx(entries.nationalHealthCodeBidx());
        patient.setSearchIndexKeyId(entries.keyId());
    }
}

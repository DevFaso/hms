package com.example.hms.security.index;

import com.example.hms.model.User;
import com.example.hms.security.BlindIndex;
import com.example.hms.security.BlindIndex.Label;
import com.example.hms.security.index.PatientSearchIndex.Token;
import com.example.hms.utility.PatientMatchKeys;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * What is indexed of an account: the blind-index entries of its e-mail address, of its phone number and
 * of the holder's whole name, and the name search tokens. One definition, used by the write path
 * ({@link UserIdentifierIndexListener}, {@link UserSearchTokenListener}), by the lookups
 * ({@link #emailEntries}, {@link #phoneEntries}, {@link #nameWordTokens}) and by the rebuild run, so a row
 * indexed on save and a row indexed by the run carry the same entries, and a lookup computes what a
 * write stored.
 *
 * <p>The tokens follow the rules of the patients' ({@link PatientSearchIndex}): for each word of the
 * folded first and last name, one whole-word token and one token per start of the word of
 * {@value PatientSearchIndex#MIN_PREFIX} to {@value PatientSearchIndex#MAX_PREFIX} characters. They are
 * made under a label of their own, so an account's tokens and a patient's are unrelated texts.
 *
 * <h2>Telling a row that is out of date</h2>
 * Every entry is made from a value of the row, and the entry of the whole name stands for the tokens.
 * So a row is up to date exactly when making its entries again gives the ones it holds
 * ({@link Entries#matches}).
 *
 * <p>Nothing here logs, and no message carries a value or an entry.
 */
public final class UserSearchIndex {

    /**
     * What a lookup binds when there is nothing to look up (no index key, a blank value): a text no
     * entry and no token can be, because an empty {@code IN} list is not portable SQL.
     */
    public static final List<String> NO_ENTRY = List.of("-");

    /** How many words of a typed name a search requires: the longest ones. */
    public static final int MAX_WORDS = 3;

    /**
     * The entries of one account, all made under one index key.
     *
     * @param keyId the id of that key
     */
    public record Entries(String keyId, String emailBidx, String phoneE164Bidx, String nameBidx,
                          Set<Token> tokens) {

        /** Whether a row that holds these index columns is up to date with these entries. */
        public boolean matches(String storedKeyId, String storedEmailBidx, String storedPhoneE164Bidx,
                               String storedNameBidx) {
            return Objects.equals(keyId, storedKeyId)
                && Objects.equals(emailBidx, storedEmailBidx)
                && Objects.equals(phoneE164Bidx, storedPhoneE164Bidx)
                && Objects.equals(nameBidx, storedNameBidx);
        }

        /** An entry is a stable pseudonym of its value: never printed. */
        @Override
        public String toString() {
            return "Entries[keyId=" + keyId + ", tokens=" + tokens.size() + "]";
        }
    }

    private UserSearchIndex() {
    }

    /**
     * The entries of an account with these plain values, under the active index key.
     *
     * @throws com.example.hms.security.crypto.EncryptionKeyRingException when no index key is configured
     */
    public static Entries of(String firstName, String lastName, String phoneNumber, String email) {
        return new Entries(BlindIndex.activeKeyId(),
            BlindIndex.of(Label.USER_EMAIL, email),
            BlindIndex.of(Label.USER_PHONE_E164, phoneNumber),
            nameEntry(firstName, lastName),
            tokens(firstName, lastName));
    }

    /** The entry of the whole name, under the active index key; {@code null} for a nameless account. */
    public static String nameEntry(String firstName, String lastName) {
        StringBuilder name = new StringBuilder();
        for (String part : new String[] {firstName, lastName}) {
            if (part != null) {
                name.append(part).append(' ');
            }
        }
        return BlindIndex.of(Label.USER_NAME, name.toString());
    }

    /** The name search tokens of an account with these names, under the active index key. */
    public static Set<Token> tokens(String firstName, String lastName) {
        Set<String> words = new LinkedHashSet<>();
        words.addAll(PatientMatchKeys.nameWords(firstName));
        words.addAll(PatientMatchKeys.nameWords(lastName));
        Set<Token> tokens = new LinkedHashSet<>();
        for (String word : words) {
            tokens.add(new Token(BlindIndex.token(Label.USER_NAME_PART, word), PatientSearchIndex.WHOLE_WORD));
            int length = word.codePointCount(0, word.length());
            for (int size = PatientSearchIndex.MIN_PREFIX; size <= Math.min(PatientSearchIndex.MAX_PREFIX, length);
                 size++) {
                String start = word.substring(0, word.offsetByCodePoints(0, size));
                tokens.add(new Token(BlindIndex.token(Label.USER_NAME_PART, start), PatientSearchIndex.PREFIX));
            }
        }
        return Set.copyOf(tokens);
    }

    /**
     * Brings an account's index columns in line with its values, before it is written.
     *
     * <ul>
     *   <li>An index key is configured: every entry is made again under the active key, and the row
     *       names that key.</li>
     *   <li>No index key: nothing is indexed. A row that was indexed before loses its entries (they
     *       could no longer follow its values), so it is plainly a row to index again.</li>
     * </ul>
     */
    public static void stamp(User user) {
        if (!BlindIndex.isConfigured()) {
            if (user.getSearchIndexKeyId() != null) {
                apply(user, new Entries(null, null, null, null, Set.of()));
            }
            return;
        }
        apply(user, of(user.getFirstName(), user.getLastName(), user.getPhoneNumber(), user.getEmail()));
    }

    private static void apply(User user, Entries entries) {
        user.setEmailBidx(entries.emailBidx());
        user.setPhoneE164Bidx(entries.phoneE164Bidx());
        user.setNameBidx(entries.nameBidx());
        user.setSearchIndexKeyId(entries.keyId());
    }

    /* ---------- lookups ---------- */

    /** Whether lookups go through the index: an index key is configured. */
    public static boolean indexed() {
        return BlindIndex.isConfigured();
    }

    /**
     * The entries an e-mail address is looked up by: one per index key, {@link #NO_ENTRY} when no index
     * key is configured or the address is blank. Never empty.
     */
    public static List<String> emailEntries(String email) {
        return entries(Label.USER_EMAIL, email);
    }

    /**
     * The entries the holder of a phone number is looked up by: one per index key, {@link #NO_ENTRY}
     * when there is nothing to look up.
     *
     * <p>Only a number written with its country (a leading + or 00, or the deployment's calling code in
     * front) has entries here, with or without separators. A national number does not say which
     * country it is of, and the answer decides whose account it is: the caller resolves it to its
     * international form first (as the hospital's country says), and the national form itself is
     * compared with the rows that are not indexed, as it always was.
     */
    public static List<String> phoneEntries(String phoneNumber) {
        return PatientMatchKeys.namesItsCountry(phoneNumber) ? entries(Label.USER_PHONE_E164, phoneNumber) : NO_ENTRY;
    }

    /** {@link #phoneEntries(String)} for a text that is a phone number only when it is written like one. */
    public static List<String> phoneEntriesOfIdentifier(String identifier) {
        return PatientMatchKeys.looksLikePhone(identifier) ? phoneEntries(identifier) : NO_ENTRY;
    }

    /**
     * The entries a directory search looks a typed phone number up by. A search lists accounts and
     * decides nothing about whose a number is, so a national number is read as one of the deployment's
     * country, the way it is typed at most desks.
     */
    public static List<String> phoneEntriesOfSearch(String typed) {
        return PatientMatchKeys.looksLikePhone(typed) ? entries(Label.USER_PHONE_E164, typed) : NO_ENTRY;
    }

    private static List<String> entries(Label label, String value) {
        if (!BlindIndex.isConfigured()) {
            return NO_ENTRY;
        }
        List<String> entries = BlindIndex.candidates(label, value);
        return entries.isEmpty() ? NO_ENTRY : entries;
    }

    /**
     * What a typed name is looked up by: for each of its words (folded, at most {@value #MAX_WORDS}, the
     * longest first), the tokens of that word, one per index key. A word matches an account that has
     * it as a whole word of its name or as the start of one; a word of one or two letters, or longer
     * than the longest indexed start, only as a whole word.
     *
     * @return one list per word, none of them empty; no list at all when no index key is configured
     *         or the text has no word
     */
    public static List<List<String>> nameWordTokens(String typedName) {
        if (!BlindIndex.isConfigured()) {
            return List.of();
        }
        List<String> words = new ArrayList<>(new LinkedHashSet<>(PatientMatchKeys.nameWords(typedName)));
        words.sort(Comparator.comparingInt(String::length).reversed());
        List<List<String>> tokens = new ArrayList<>();
        for (String word : words.subList(0, Math.min(MAX_WORDS, words.size()))) {
            tokens.add(BlindIndex.tokenCandidates(Label.USER_NAME_PART, word));
        }
        return List.copyOf(tokens);
    }
}

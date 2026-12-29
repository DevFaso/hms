package com.example.hms.security;

import com.example.hms.security.crypto.EncryptionKeyRing;
import com.example.hms.security.crypto.EncryptionKeyRingException;
import com.example.hms.utility.PatientMatchKeys;

import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * The blind index of an identifier: a keyed, one-way hash that is stored next to the encrypted value
 * and stands in for it wherever the value is looked up, compared or made unique.
 *
 * <p>An encrypted value carries a random IV, so {@code =}, {@code LIKE}, {@code ORDER BY} and a unique constraint
 * mean nothing on an encrypted column. The index is
 * {@code HMAC-SHA256(indexKey, label ‖ 0x00 [‖ scope ‖ 0x00] ‖ normalised value)}:
 * <ul>
 *   <li>the <b>key</b> comes from the index key ring ({@link BlindIndexKeyHolder}), a key of its own,
 *       never the encryption key;</li>
 *   <li>the <b>label</b> ({@link Label}) says which identifier it is, so the same text indexed as an
 *       e-mail address and as a record number gives unrelated entries;</li>
 *   <li>the <b>scope</b>, for the labels that have one, is what the value is unique within (a record
 *       number within a hospital);</li>
 *   <li>the value is <b>normalised</b> first, with the one definition of how that identifier is
 *       compared ({@link PatientMatchKeys} for names and phone numbers).</li>
 * </ul>
 *
 * <h2>Stored form</h2>
 * {@code <keyId>.<base64url of the 32 bytes, no padding>}, at most {@value #MAX_STORED_LENGTH}
 * characters. The key id says which index key made the entry, so an index-key rotation can tell the
 * entries still to rebuild.
 *
 * <h2>Writing and looking up</h2>
 * {@link #of} makes the entry to store, under the active key. {@link #candidates} makes the entries to
 * look up: one per key in the ring, the active one first, so a lookup keeps working while an index-key
 * rotation is rebuilding the entries.
 *
 * <p>An entry is a stable pseudonym of its value: never log one. Nothing here logs, and no message
 * carries a value.
 */
public final class BlindIndex {

    /** Longest stored form: a 32-character key id, the separator, 43 characters of hash. */
    public static final int MAX_STORED_LENGTH = 76;

    /** How many bytes of the hash a search token keeps. */
    public static final int TOKEN_BYTES = 16;

    /** The length of a search token: {@value #TOKEN_BYTES} bytes in base64url, no padding. */
    public static final int TOKEN_LENGTH = 22;

    private static final String HMAC = "HmacSHA256";
    private static final char SEPARATOR = '.';
    private static final byte DELIMITER = 0x00;

    /** How a value is brought to the form it is compared in. */
    private enum Form {
        /** Trimmed, lower-cased. */
        EMAIL,
        /** Full international digits ({@link PatientMatchKeys#internationalDigits}). */
        PHONE_INTERNATIONAL,
        /**
         * The national subscriber digits ({@link PatientMatchKeys#phoneKey}): narrows candidates only. A key a caller
         * already computed is looked up with {@link #candidatesOfKey}, never normalised again.
         */
        PHONE_SUBSCRIBER,
        /** Trimmed, upper-cased. */
        CODE,
        /** Upper-cased letters and digits only: spaces and separators removed. */
        COMPACT_CODE,
        /** The folded family name without spaces, hyphens or apostrophes ({@link PatientMatchKeys#compactName}). */
        FAMILY_NAME,
        /** One word of a name, or the start of one, folded ({@link PatientMatchKeys#foldName}). */
        NAME_PART
    }

    /**
     * Which identifier an entry indexes. The text of a label is part of every hash made with it:
     * <b>it never changes</b>, and a removed label's text is never reused ({@code BlindIndexTest} pins
     * them).
     */
    public enum Label {
        PATIENT_EMAIL("patient.email", Form.EMAIL, false),
        PATIENT_NATIONAL_ID("patient.national-id", Form.CODE, false),
        /** The code a national health system knows the patient by, as {@code NationalHealthCode} normalises it. */
        PATIENT_HEALTH_CODE("patient.health-code", Form.CODE, false),
        /** A patient's phone number, primary or secondary: the whole number. */
        PATIENT_PHONE_E164("patient.phone.e164", Form.PHONE_INTERNATIONAL, false),
        /** A patient's phone number, primary or secondary: its eight national digits. */
        PATIENT_PHONE_SUB8("patient.phone.sub8", Form.PHONE_SUBSCRIBER, false),
        /** The family name as the duplicate check blocks on it. */
        PATIENT_FAMILY_KEY("patient.family-key", Form.FAMILY_NAME, false),
        /**
         * A patient's whole name (first, middle and last, in that order) as the name search reads it.
         * Kept on the row so that a name changed without its search tokens being rewritten can be told.
         */
        PATIENT_NAME("patient.name", Form.NAME_PART, false),
        /**
         * One word of a patient's name, or the start of one: made with {@link #token}, the short form
         * the name search table holds.
         */
        PATIENT_NAME_PART("patient.name.part", Form.NAME_PART, false),
        /** A medical record number. Scope: the hospital id. */
        REGISTRATION_MRN("registration.mrn", Form.CODE, true),
        INSURANCE_POLICY_NUMBER("insurance.policy-number", Form.COMPACT_CODE, false),
        /** An identifier another system knows the patient by. Scope: the alias type. */
        EMPI_ALIAS("empi.alias", Form.CODE, true),
        USER_EMAIL("user.email", Form.EMAIL, false),
        USER_PHONE_E164("user.phone.e164", Form.PHONE_INTERNATIONAL, false),
        /**
         * An account holder's whole name (first and last, in that order) as the name search reads it.
         * Kept on the row so that a name changed without its search tokens being rewritten can be told.
         */
        USER_NAME("user.name", Form.NAME_PART, false),
        /** One word of an account holder's name, or the start of one: made with {@link #token}. */
        USER_NAME_PART("user.name.part", Form.NAME_PART, false),
        RECOVERY_CONTACT_EMAIL("recovery-contact.email", Form.EMAIL, false),
        RECOVERY_CONTACT_PHONE("recovery-contact.phone", Form.PHONE_INTERNATIONAL, false),
        OTP_PHONE("otp.phone", Form.PHONE_INTERNATIONAL, false),
        OTP_PHONE_NATIONAL("otp.phone-national", Form.CODE, false);

        private final String text;
        private final Form form;
        private final boolean scoped;

        Label(String text, Form form, boolean scoped) {
            this.text = text;
            this.form = form;
            this.scoped = scoped;
        }

        /** The text hashed with every value of this label. */
        public String text() {
            return text;
        }

        /** Whether an entry of this label is made within a scope. */
        public boolean scoped() {
            return scoped;
        }
    }

    private BlindIndex() {
    }

    /**
     * The value as it is indexed, or {@code null} when there is nothing to index (a blank value, a phone
     * number with no digit). Two values are the same identifier exactly when this gives the same text.
     */
    public static String normalise(Label label, String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return switch (label.form) {
            case EMAIL -> value.trim().toLowerCase(Locale.ROOT);
            case PHONE_INTERNATIONAL -> PatientMatchKeys.internationalDigits(value);
            case PHONE_SUBSCRIBER -> PatientMatchKeys.phoneKey(value);
            case CODE -> value.trim().toUpperCase(Locale.ROOT);
            case COMPACT_CODE -> compactCode(value);
            case FAMILY_NAME -> PatientMatchKeys.compactName(value);
            case NAME_PART -> PatientMatchKeys.foldName(value);
        };
    }

    private static String compactCode(String value) {
        StringBuilder out = new StringBuilder(value.length());
        value.codePoints().filter(Character::isLetterOrDigit).forEach(out::appendCodePoint);
        return out.isEmpty() ? null : out.toString().toUpperCase(Locale.ROOT);
    }

    /**
     * The entry to store for a value of a label without scope, under the active index key.
     *
     * @return the stored form, or {@code null} when there is nothing to index
     * @throws EncryptionKeyRingException when no index key is configured, or when the label is one that
     *                                    is indexed within a scope (a caller's mistake, never a user's)
     */
    public static String of(Label label, String value) {
        requireScope(label, false);
        return activeEntry(label, null, value);
    }

    /**
     * The entry to store for a value of a scoped label, under the active index key.
     *
     * @param scope what the value is unique within, as the label says (a hospital id, an alias type);
     *              compared exactly as given, apart from surrounding blanks
     */
    public static String of(Label label, String scope, String value) {
        requireScope(label, true);
        return activeEntry(label, cleanScope(scope), value);
    }

    /**
     * The entries a lookup compares against, for a label without scope: one per key in the ring, the
     * active key's first. Empty when there is nothing to look up.
     */
    public static List<String> candidates(Label label, String value) {
        requireScope(label, false);
        return everyEntry(label, null, value);
    }

    /**
     * QA R109-01 / R107-06 (review of #1720): the entries of a key a caller has already computed with the label's own
     * normalisation (the subscriber key of a typed number, {@code PatientMatchKeys.phoneKey}), hashed as it is. One
     * rule, two steps: a raw value is keyed once ({@link #normalise}, at write and in {@link #candidates}), and a key
     * is hashed without being keyed again. Keying a key again is what lost the duplicate check: {@code phoneKey} reads
     * a leading {@code 00} as an international prefix, so the key of « +226 00 12 34 56 », {@code 00123456}, keyed
     * again named nobody. For a label without scope; empty for a blank key.
     */
    public static List<String> candidatesOfKey(Label label, String key) {
        requireScope(label, false);
        if (key == null || key.isBlank()) {
            return List.of();
        }
        String stripped = key.strip();
        List<String> entries = everyEntryOf(label, null, stripped);
        String written1720 = label.form == Form.PHONE_SUBSCRIBER ? keyWrittenBy1720ForKey(stripped) : null;
        return written1720 == null ? entries : withEntriesOf(entries, label, null, written1720);
    }

    /** {@link #candidates(Label, String)} for a scoped label. */
    public static List<String> candidates(Label label, String scope, String value) {
        requireScope(label, true);
        return everyEntry(label, cleanScope(scope), value);
    }

    /**
     * A search token: the first {@value #TOKEN_BYTES} bytes of the entry's hash, under the active index
     * key, as {@value #TOKEN_LENGTH} characters of base64url. It carries no key id: the table that holds
     * tokens keeps the id ({@link #activeKeyId()}) in a column of its own.
     *
     * @return the token, or {@code null} when there is nothing to index
     */
    public static String token(Label label, String value) {
        requireScope(label, false);
        String normalised = normalise(label, value);
        if (normalised == null) {
            return null;
        }
        return shortToken(activeKeyOf(requireRing()), label, normalised);
    }

    /**
     * The search tokens a lookup compares against: {@link #token} under every key in the ring, the
     * active key's first, so a name search keeps working while an index-key rotation is rebuilding the
     * tokens. Empty when there is nothing to look up.
     */
    public static List<String> tokenCandidates(Label label, String value) {
        requireScope(label, false);
        String normalised = normalise(label, value);
        if (normalised == null) {
            return List.of();
        }
        EncryptionKeyRing ring = requireRing();
        List<String> tokens = new ArrayList<>();
        tokens.add(shortToken(activeKeyOf(ring), label, normalised));
        for (String id : ring.keyIds()) {
            if (!id.equals(ring.activeKeyId())) {
                tokens.add(shortToken(ring.key(id).orElseThrow(), label, normalised));
            }
        }
        return List.copyOf(tokens);
    }

    private static String shortToken(SecretKey key, Label label, String normalised) {
        byte[] head = Arrays.copyOf(hash(key, label, null, normalised), TOKEN_BYTES);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(head);
    }

    /** Whether an index key is configured: {@code false} means nothing is indexed. */
    public static boolean isConfigured() {
        return !BlindIndexKeyHolder.getRing().isEmpty();
    }

    /** The id of the key new entries are made under, or {@code null} when no index key is configured. */
    public static String activeKeyId() {
        return BlindIndexKeyHolder.getRing().activeKeyId();
    }

    /** The key id a stored entry names, or {@code null} when the text is not a stored entry. */
    public static String keyIdOf(String stored) {
        if (stored == null) {
            return null;
        }
        int at = stored.indexOf(SEPARATOR);
        if (at <= 0 || at == stored.length() - 1) {
            return null;
        }
        String id = stored.substring(0, at);
        return EncryptionKeyRing.isWellFormedId(id) ? id : null;
    }

    /** Whether a stored entry was made under the active index key: {@code false} means it is to rebuild. */
    public static boolean isCurrent(String stored) {
        String id = keyIdOf(stored);
        return id != null && id.equals(BlindIndexKeyHolder.getRing().activeKeyId());
    }

    private static String activeEntry(Label label, String scope, String value) {
        String normalised = normalise(label, value);
        if (normalised == null) {
            return null;
        }
        EncryptionKeyRing ring = requireRing();
        return entry(ring.activeKeyId(), activeKeyOf(ring), label, scope, normalised);
    }

    private static List<String> everyEntry(Label label, String scope, String value) {
        String normalised = normalise(label, value);
        if (normalised == null) {
            return List.of();
        }
        List<String> entries = everyEntryOf(label, scope, normalised);
        // Review of #1743: a raw value that is already today's six-digit key (billing's search passes the digits of
        // « 00123456 » as « 123456 ») also names #1720's « 00 » entry, as a key a caller computed does.
        String written1720 = label.form == Form.PHONE_SUBSCRIBER ? writtenBy1720(value, normalised) : null;
        return written1720 == null || written1720.equals(normalised) ? entries
            : withEntriesOf(entries, label, scope, written1720);
    }

    /**
     * Review of #1729 (gpt-6.2-astra): the subscriber key #1720 wrote for a raw number, where today's rule writes
     * another. #1720 kept a value of exactly eight digits as it was typed; {@link PatientMatchKeys#phoneKey}, the rule
     * again since #1729, reads a leading {@code 00} as an international prefix. A number stored as {@code 00123456}
     * while #1720 was live kept the entry of {@code 00123456}, and today's lookup of that number makes the entry of
     * {@code 123456}: a search and the duplicate check would not find it. Lookups ask for both, so no stored entry has
     * to be rewritten. {@code null} where the two rules agree.
     */
    static String keyWrittenBy1720(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.strip();
        boolean eightDigits = PatientMatchKeys.isSubscriberKey(trimmed)
            && trimmed.chars().allMatch(c -> c >= '0' && c <= '9');
        return eightDigits && trimmed.startsWith("00") ? trimmed : null;
    }

    /** The entry #1720 wrote for a raw lookup: by the raw value where #1720 kept it, else by today's key of it. */
    private static String writtenBy1720(String raw, String normalised) {
        String byRaw = keyWrittenBy1720(raw);
        return byRaw != null ? byRaw : keyWrittenBy1720ForKey(normalised);
    }

    /**
     * {@link #keyWrittenBy1720} for a lookup that holds only today's key of what was typed: today's rule drops the
     * {@code 00} of {@code 00123456} and keeps {@code 123456}, so a key that is six digits names, in #1720's entries,
     * {@code 00} and those six. It only narrows: wherever one patient is decided on, the full numbers are compared.
     */
    static String keyWrittenBy1720ForKey(String key) {
        if (key.length() != PatientMatchKeys.SUBSCRIBER_DIGITS - 2
            || !key.chars().allMatch(c -> c >= '0' && c <= '9')) {
            return null;
        }
        return "00" + key;
    }

    private static List<String> withEntriesOf(List<String> entries, Label label, String scope, String normalised) {
        List<String> all = new ArrayList<>(entries);
        all.addAll(everyEntryOf(label, scope, normalised));
        return List.copyOf(all);
    }

    /** One entry per key in the ring, the active key's first, for a value already in its compared form. */
    private static List<String> everyEntryOf(Label label, String scope, String normalised) {
        EncryptionKeyRing ring = requireRing();
        List<String> entries = new ArrayList<>();
        entries.add(entry(ring.activeKeyId(), activeKeyOf(ring), label, scope, normalised));
        for (String id : ring.keyIds()) {
            if (!id.equals(ring.activeKeyId())) {
                entries.add(entry(id, ring.key(id).orElseThrow(), label, scope, normalised));
            }
        }
        return List.copyOf(entries);
    }

    /**
     * The ring's active key. {@link #requireRing} refuses the empty ring, the only ring without one, so this never
     * throws in practice; it says so to the reader and to static analysis (Sonar quality gate on #1729).
     */
    private static SecretKey activeKeyOf(EncryptionKeyRing ring) {
        return Objects.requireNonNull(ring.activeKey(), "the blind index key ring has no active key");
    }

    private static String entry(String keyId, SecretKey key, Label label, String scope, String normalised) {
        byte[] hash = hash(Objects.requireNonNull(key), label, scope, Objects.requireNonNull(normalised));
        return keyId + SEPARATOR + Base64.getUrlEncoder().withoutPadding().encodeToString(hash);
    }

    private static byte[] hash(SecretKey key, Label label, String scope, String normalised) {
        try {
            Mac mac = Mac.getInstance(HMAC);
            mac.init(new SecretKeySpec(key.getEncoded(), HMAC));
            mac.update(label.text.getBytes(StandardCharsets.UTF_8));
            mac.update(DELIMITER);
            if (scope != null) {
                mac.update(scope.getBytes(StandardCharsets.UTF_8));
                mac.update(DELIMITER);
            }
            return mac.doFinal(normalised.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException ex) {
            // The cause is dropped on purpose; nothing about the value goes into the message.
            throw new EncryptionKeyRingException("The blind index could not be computed");
        }
    }

    private static EncryptionKeyRing requireRing() {
        EncryptionKeyRing ring = BlindIndexKeyHolder.getRing();
        if (ring.isEmpty()) {
            throw new EncryptionKeyRingException(BlindIndexKeyHolder.KEY_PROPERTY
                + " is not configured: no blind index can be computed");
        }
        return ring;
    }

    private static void requireScope(Label label, boolean given) {
        if (label.scoped != given) {
            throw new EncryptionKeyRingException(label.scoped
                ? "Label " + label.name() + " is indexed within a scope: pass it"
                : "Label " + label.name() + " has no scope");
        }
    }

    private static String cleanScope(String scope) {
        if (scope == null || scope.isBlank() || scope.indexOf(DELIMITER) >= 0) {
            throw new EncryptionKeyRingException("A blind-index scope is a non-blank text with no NUL character");
        }
        return scope.trim();
    }
}

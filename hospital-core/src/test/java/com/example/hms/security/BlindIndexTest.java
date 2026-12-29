package com.example.hms.security;

import com.example.hms.security.BlindIndex.Label;
import com.example.hms.security.crypto.EncryptionKeyRing;
import com.example.hms.security.crypto.EncryptionKeyRingException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The blind index: stable, different per label, scope and key, and blind to how a value was typed. */
@DisplayName("Blind index: stored form, labels, normalisation and key handling")
class BlindIndexTest {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String HOSPITAL_A = "5f1c2b9e-0d3a-4c56-8e7f-112233445566";
    private static final String HOSPITAL_B = "9a8b7c6d-5e4f-4a3b-9c2d-665544332211";

    private EncryptionKeyRing before;
    private byte[] key;

    @BeforeEach
    void installAGeneratedKey() {
        before = BlindIndexKeyHolder.getRing();
        key = newKey();
        BlindIndexKeyHolder.setRingForTesting(ring(b64(key), "", ""));
    }

    @AfterEach
    void restore() {
        BlindIndexKeyHolder.setRingForTesting(before);
    }

    private static byte[] newKey() {
        byte[] raw = new byte[32];
        RANDOM.nextBytes(raw);
        return raw;
    }

    private static String b64(byte[] raw) {
        return Base64.getEncoder().encodeToString(raw);
    }

    private static EncryptionKeyRing ring(String first, String listed, String active) {
        return EncryptionKeyRing.parse("key", first, "keys", listed, "active", active,
            EncryptionKeyRing.Encoding.BASE64);
    }

    /** The definition, written out independently: HMAC-SHA256(key, label 0x00 [scope 0x00] value). */
    private static String expected(String keyId, byte[] key, String label, String scope, String normalised)
            throws Exception {
        ByteArrayOutputStream message = new ByteArrayOutputStream();
        message.write(label.getBytes(StandardCharsets.UTF_8));
        message.write(0);
        if (scope != null) {
            message.write(scope.getBytes(StandardCharsets.UTF_8));
            message.write(0);
        }
        message.write(normalised.getBytes(StandardCharsets.UTF_8));
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return keyId + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(message.toByteArray()));
    }

    // ---- stability ---------------------------------------------------------------------------------

    @Test
    @DisplayName("the same value gives the same entry after a restart with the same configuration")
    void stableAcrossRestarts() {
        String configured = b64(key);
        String first = BlindIndex.of(Label.PATIENT_EMAIL, "awa.test@example.org");

        // A restart: the ring is built again from the same configuration text, by the startup path.
        BlindIndexKeyHolder.setRingForTesting(null);
        new BlindIndexKeyHolder(configured, "", "", false, EncryptionKeyRing.empty()).init();
        String afterRestart = BlindIndex.of(Label.PATIENT_EMAIL, "awa.test@example.org");

        assertThat(afterRestart).isEqualTo(first);
        assertThat(BlindIndex.of(Label.PATIENT_EMAIL, "awa.test@example.org")).as("and on every call").isEqualTo(first);
    }

    @Test
    @DisplayName("the entry is HMAC-SHA256 of label, 0x00, normalised value, under the index key")
    void matchesTheDefinition() throws Exception {
        assertThat(BlindIndex.of(Label.PATIENT_EMAIL, "  Awa.Test@Example.ORG "))
            .isEqualTo(expected("legacy", key, "patient.email", null, "awa.test@example.org"));
        assertThat(BlindIndex.of(Label.REGISTRATION_MRN, HOSPITAL_A, " mrn-000123 "))
            .isEqualTo(expected("legacy", key, "registration.mrn", HOSPITAL_A, "MRN-000123"));
    }

    @Test
    @DisplayName("the stored form is <keyId>.<43 base64url characters>, within the documented length")
    void storedForm() {
        String entry = BlindIndex.of(Label.USER_EMAIL, "staff.test@example.org");
        assertThat(entry).matches("legacy\\.[A-Za-z0-9_-]{43}");
        assertThat(BlindIndex.keyIdOf(entry)).isEqualTo("legacy");
        assertThat(BlindIndex.isCurrent(entry)).isTrue();

        String longestId = "k".repeat(32);
        BlindIndexKeyHolder.setRingForTesting(ring("", longestId + ":" + b64(newKey()), longestId));
        assertThat(BlindIndex.of(Label.USER_EMAIL, "staff.test@example.org"))
            .hasSize(BlindIndex.MAX_STORED_LENGTH).startsWith(longestId + ".");
    }

    // ---- search tokens -----------------------------------------------------------------------------

    @Test
    @DisplayName("a search token is the first 16 bytes of the entry's hash, with no key id in it")
    void aTokenIsTheStartOfTheHash() throws Exception {
        String token = BlindIndex.token(Label.PATIENT_NAME_PART, "Kaboré");

        String entry = expected("legacy", key, "patient.name.part", null, "kabore");
        byte[] hash = Base64.getUrlDecoder().decode(entry.substring(entry.indexOf('.') + 1));
        assertThat(token).hasSize(BlindIndex.TOKEN_LENGTH)
            .isEqualTo(Base64.getUrlEncoder().withoutPadding().encodeToString(Arrays.copyOf(hash, BlindIndex.TOKEN_BYTES)));
        assertThat(BlindIndex.token(Label.PATIENT_NAME_PART, " KABORE ")).as("folded as a name is").isEqualTo(token);
        assertThat(BlindIndex.token(Label.PATIENT_NAME_PART, "kabor")).isNotEqualTo(token);
        assertThat(BlindIndex.token(Label.PATIENT_NAME_PART, "  ")).isNull();
    }

    @Test
    @DisplayName("a search token follows the active key, and none is made without a key")
    void aTokenFollowsTheActiveKey() {
        String first = BlindIndex.token(Label.PATIENT_NAME_PART, "awa");
        assertThat(BlindIndex.isConfigured()).isTrue();
        assertThat(BlindIndex.activeKeyId()).isEqualTo("legacy");

        BlindIndexKeyHolder.setRingForTesting(ring(b64(key), "k2:" + b64(newKey()), "k2"));
        assertThat(BlindIndex.activeKeyId()).isEqualTo("k2");
        assertThat(BlindIndex.token(Label.PATIENT_NAME_PART, "awa")).isNotEqualTo(first);

        BlindIndexKeyHolder.setRingForTesting(null);
        assertThat(BlindIndex.isConfigured()).isFalse();
        assertThat(BlindIndex.activeKeyId()).isNull();
        assertThatThrownBy(() -> BlindIndex.token(Label.PATIENT_NAME_PART, "awa"))
            .isInstanceOf(EncryptionKeyRingException.class).hasMessageNotContaining("awa");
    }

    // ---- separation --------------------------------------------------------------------------------

    @Test
    @DisplayName("the same text under two labels gives two unrelated entries, for every pair of labels")
    void differsPerLabel() {
        String sameText = "70001002";
        Set<String> entries = new HashSet<>();
        for (Label label : Label.values()) {
            String entry = label.scoped() ? BlindIndex.of(label, HOSPITAL_A, sameText) : BlindIndex.of(label, sameText);
            assertThat(entry).as(label.name()).isNotNull();
            entries.add(entry);
        }
        // The two national forms of a phone number normalise differently, so each label is its own entry.
        assertThat(entries).hasSize(Label.values().length);
        assertThat(BlindIndex.of(Label.PATIENT_EMAIL, "same@example.org"))
            .isNotEqualTo(BlindIndex.of(Label.USER_EMAIL, "same@example.org"));
    }

    @Test
    @DisplayName("a record number is indexed within its hospital: the same number elsewhere is another entry")
    void differsPerScope() {
        assertThat(BlindIndex.of(Label.REGISTRATION_MRN, HOSPITAL_A, "MRN-1"))
            .isNotEqualTo(BlindIndex.of(Label.REGISTRATION_MRN, HOSPITAL_B, "MRN-1"))
            .isEqualTo(BlindIndex.of(Label.REGISTRATION_MRN, " " + HOSPITAL_A + " ", "mrn-1"));
    }

    @Test
    @DisplayName("the scope and the value cannot be shifted into one another")
    void scopeAndValueAreDelimited() {
        assertThat(BlindIndex.of(Label.EMPI_ALIAS, "AB", "C")).isNotEqualTo(BlindIndex.of(Label.EMPI_ALIAS, "A", "BC"));
    }

    @Test
    @DisplayName("another index key gives another entry")
    void differsPerKey() {
        String first = BlindIndex.of(Label.PATIENT_EMAIL, "awa.test@example.org");
        BlindIndexKeyHolder.setRingForTesting(ring(b64(newKey()), "", ""));
        assertThat(BlindIndex.of(Label.PATIENT_EMAIL, "awa.test@example.org")).isNotEqualTo(first);
    }

    @Test
    @DisplayName("the label texts are pinned: changing one orphans every entry stored under it")
    void labelTextsArePinned() {
        Map<Label, String> pinned = new LinkedHashMap<>();
        pinned.put(Label.PATIENT_EMAIL, "patient.email");
        pinned.put(Label.PATIENT_PHONE_E164, "patient.phone.e164");
        pinned.put(Label.PATIENT_PHONE_SUB8, "patient.phone.sub8");
        pinned.put(Label.PATIENT_FAMILY_KEY, "patient.family-key");
        pinned.put(Label.PATIENT_NAME, "patient.name");
        pinned.put(Label.PATIENT_NAME_PART, "patient.name.part");
        pinned.put(Label.REGISTRATION_MRN, "registration.mrn");
        pinned.put(Label.INSURANCE_POLICY_NUMBER, "insurance.policy-number");
        pinned.put(Label.EMPI_ALIAS, "empi.alias");
        pinned.put(Label.PATIENT_NATIONAL_ID, "patient.national-id");
        pinned.put(Label.PATIENT_HEALTH_CODE, "patient.health-code");
        pinned.put(Label.USER_EMAIL, "user.email");
        pinned.put(Label.USER_PHONE_E164, "user.phone.e164");
        pinned.put(Label.USER_NAME, "user.name");
        pinned.put(Label.USER_NAME_PART, "user.name.part");
        pinned.put(Label.RECOVERY_CONTACT_EMAIL, "recovery-contact.email");
        pinned.put(Label.RECOVERY_CONTACT_PHONE, "recovery-contact.phone");
        pinned.put(Label.OTP_PHONE, "otp.phone");
        pinned.put(Label.OTP_PHONE_NATIONAL, "otp.phone-national");
        assertThat(pinned).as("a new label is pinned here too").containsOnlyKeys(Label.values());
        pinned.forEach((label, text) -> assertThat(label.text()).as(label.name()).isEqualTo(text));
        assertThat(new HashSet<>(pinned.values())).as("no two labels share a text").hasSize(pinned.size());
        assertThat(pinned.values()).as("a label text never holds the delimiter").noneMatch(t -> t.indexOf(0) >= 0);
    }

    // ---- normalisation -----------------------------------------------------------------------------

    @Test
    @DisplayName("an e-mail address is indexed without regard to case or surrounding blanks")
    void emailNormalisation() {
        assertThat(BlindIndex.of(Label.USER_EMAIL, " Staff.Test@Example.ORG "))
            .isEqualTo(BlindIndex.of(Label.USER_EMAIL, "staff.test@example.org"));
        assertThat(BlindIndex.of(Label.USER_EMAIL, "staff.test@example.org"))
            .isNotEqualTo(BlindIndex.of(Label.USER_EMAIL, "staff.test2@example.org"));
    }

    @Test
    @DisplayName("a phone number typed three ways is one entry; another country's same last digits is not")
    void phoneNormalisation() {
        String international = BlindIndex.of(Label.PATIENT_PHONE_E164, "+226 70 00 10 02");
        assertThat(BlindIndex.of(Label.PATIENT_PHONE_E164, "0022670001002")).isEqualTo(international);
        assertThat(BlindIndex.of(Label.PATIENT_PHONE_E164, "70-00-10-02")).isEqualTo(international);
        assertThat(BlindIndex.of(Label.PATIENT_PHONE_E164, "226 70 00 10 02")).isEqualTo(international);
        assertThat(BlindIndex.of(Label.PATIENT_PHONE_E164, "+225 70 00 10 02")).isNotEqualTo(international);

        // The eight national digits only narrow candidates: both countries' numbers share that entry.
        assertThat(BlindIndex.of(Label.PATIENT_PHONE_SUB8, "+225 70 00 10 02"))
            .isEqualTo(BlindIndex.of(Label.PATIENT_PHONE_SUB8, "70 00 10 02"));
        assertThat(BlindIndex.normalise(Label.PATIENT_PHONE_E164, "70 00 10 02")).isEqualTo("22670001002");
        assertThat(BlindIndex.normalise(Label.PATIENT_PHONE_SUB8, "+226 70 00 10 02")).isEqualTo("70001002");
    }

    @Test
    @DisplayName("QA R109-01: a subscriber number starting 00 is one entry, from the whole number or from its key")
    void subscriberStartingWithZeroZero() {
        // Fictional numbers: the national part starts with 00.
        String stored = BlindIndex.of(Label.PATIENT_PHONE_SUB8, "+22600123456");
        assertThat(BlindIndex.normalise(Label.PATIENT_PHONE_SUB8, "+226 00 12 34 56")).isEqualTo("00123456");
        assertThat(BlindIndex.of(Label.PATIENT_PHONE_SUB8, "0022600123456")).isEqualTo(stored);
        // What the repositories look up: the key the caller narrowed on, hashed as it is.
        assertThat(BlindIndex.candidatesOfKey(Label.PATIENT_PHONE_SUB8, "00123456")).containsExactly(stored);
        assertThat(BlindIndex.candidatesOfKey(Label.PATIENT_PHONE_SUB8,
            com.example.hms.utility.PatientMatchKeys.phoneKey("+226 00 12 34 56"))).containsExactly(stored);
    }

    /**
     * Review of #1720: a raw value is keyed by one rule, however it is spaced, and the entries stored before the
     * change keep their digest. A national number typed « 00 12 34 56 » or « 00123456 » is one entry (its leading 00
     * read as an international prefix, as always), the same digest the index holds for a row stored with either
     * spelling, so no stored entry changes and nothing needs rebuilding.
     */
    @Test
    @DisplayName("review of #1720: both local spellings are one entry, and a pre-change entry keeps its digest")
    void rawSpellingsAgreeAndStoredDigestsAreUnchanged() throws Exception {
        String spaced = BlindIndex.of(Label.PATIENT_PHONE_SUB8, "00 12 34 56");
        assertThat(BlindIndex.of(Label.PATIENT_PHONE_SUB8, "00123456")).isEqualTo(spaced);
        // Review of #1729: the lookup of a raw « 00123456 » also asks for the entry #1720 wrote for it (below).
        String keyId = BlindIndex.activeKeyId();
        assertThat(BlindIndex.candidates(Label.PATIENT_PHONE_SUB8, "00123456"))
            .containsExactly(spaced, expected(keyId, key, "patient.phone.sub8", null, "00123456"));
        // The digest written before the review: HMAC of the phoneKey of the raw value ("123456").
        assertThat(spaced).isEqualTo(expected(keyId, key, "patient.phone.sub8", null, "123456"));
        assertThat(BlindIndex.of(Label.PATIENT_PHONE_SUB8, "+22600123456"))
            .isEqualTo(expected(keyId, key, "patient.phone.sub8", null, "00123456"));
    }

    /**
     * Review of #1729 (gpt-6.2-astra): #1720 kept a raw number of exactly eight digits as it was typed, so a patient
     * stored as « 00123456 » while #1720 was live holds the entry of {@code 00123456}; today's rule keys that number
     * {@code 123456}. The entry is seeded as #1720 wrote it (the HMAC of {@code 00123456}), not made with today's
     * writer, and both lookups (a raw value, and a key a caller computed) still reach it. No entry is rewritten.
     */
    @Test
    @DisplayName("review of #1729: a number #1720 indexed as 00123456 is still found by a raw lookup and by its key")
    void anEntryWrittenBy1720IsStillFound() throws Exception {
        String keyId = BlindIndex.activeKeyId();
        // Fictional number. The entry #1720's writer stored for the raw value « 00123456 ».
        String writtenBy1720 = expected(keyId, key, "patient.phone.sub8", null, "00123456");
        assertThat(BlindIndex.of(Label.PATIENT_PHONE_SUB8, "00123456")).isNotEqualTo(writtenBy1720);

        // A search or the duplicate check typed with the same spelling.
        assertThat(BlindIndex.candidates(Label.PATIENT_PHONE_SUB8, "00123456")).contains(writtenBy1720);
        // The repositories' path: today's key of what was typed ("123456"), hashed as it is.
        String typedKey = com.example.hms.utility.PatientMatchKeys.phoneKey("00123456");
        assertThat(typedKey).isEqualTo("123456");
        assertThat(BlindIndex.candidatesOfKey(Label.PATIENT_PHONE_SUB8, typedKey)).contains(writtenBy1720);
        assertThat(BlindIndex.candidatesOfKey(Label.PATIENT_PHONE_SUB8, "00 12 34 56".replace(" ", "")))
            .contains(writtenBy1720);

        // Review of #1743: billing's search passes the digits it kept (« 123456 ») as a raw value; the spaced
        // spelling keys to the same « 123456 ». Both also name #1720's entry, as the key path does.
        assertThat(BlindIndex.candidates(Label.PATIENT_PHONE_SUB8, "123456")).contains(writtenBy1720);
        assertThat(com.example.hms.security.index.PatientSearchTerms.phoneEntries("123456")).contains(writtenBy1720);
        assertThat(BlindIndex.candidates(Label.PATIENT_PHONE_SUB8, "00 12 34 56")).contains(writtenBy1720);

        // Where the two rules agree, nothing is added: one entry per key.
        assertThat(BlindIndex.candidates(Label.PATIENT_PHONE_SUB8, "70001002")).hasSize(1);
        assertThat(BlindIndex.candidatesOfKey(Label.PATIENT_PHONE_SUB8, "70001002")).hasSize(1);
        // Another label of the same digits is never widened.
        assertThat(BlindIndex.candidates(Label.PATIENT_PHONE_E164, "00123456")).hasSize(1);
    }

    /**
     * QA R109-01, the class: a subscriber key a caller computed is hashed as it is ({@code candidatesOfKey}), never
     * keyed again. Every use of the label in the application is a raw value written or searched
     * ({@code PatientSearchIndex}, {@code PatientSearchTerms}) or a key hashed with {@code candidatesOfKey}.
     */
    @Test
    @DisplayName("every subscriber-key lookup hashes the caller's key as it is; only raw values are keyed")
    void subscriberKeysAreNeverKeyedAgain() throws java.io.IOException {
        java.nio.file.Path main = java.nio.file.Path.of("src/main/java");
        Set<String> rawValues = Set.of("com/example/hms/security/index/PatientSearchIndex.java",
            "com/example/hms/security/index/PatientSearchTerms.java", "com/example/hms/security/BlindIndex.java");
        List<String> keyedAgain = new java.util.ArrayList<>();
        try (var files = java.nio.file.Files.walk(main)) {
            for (java.nio.file.Path f : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String rel = main.relativize(f).toString().replace('\\', '/');
                List<String> lines = java.nio.file.Files.readAllLines(f);
                for (int i = 0; i < lines.size(); i++) {
                    if (lines.get(i).contains("PATIENT_PHONE_SUB8") && !lines.get(i).contains("candidatesOfKey(")
                        && !rawValues.contains(rel)) {
                        keyedAgain.add(rel + ":" + (i + 1));
                    }
                }
            }
        }
        assertThat(keyedAgain).as("look a computed key up with BlindIndex.candidatesOfKey").isEmpty();
    }

    /** The phone labels whose form is the whole international number, without its '+'. */
    private static final Set<Label> WHOLE_NUMBER = Set.of(Label.PATIENT_PHONE_E164, Label.USER_PHONE_E164,
        Label.RECOVERY_CONTACT_PHONE, Label.OTP_PHONE);

    /**
     * QA R109-01: the exception to the rule below. A whole-number entry is made from the number as stored or typed,
     * never from its normalised digits, which no code but the blind index computes.
     */
    @Test
    @DisplayName("a whole-number phone entry is made from the number as typed, never from its normalised digits")
    void wholeNumberEntriesAreMadeFromTheNumberAsTyped() throws java.io.IOException {
        java.nio.file.Path main = java.nio.file.Path.of("src/main/java");
        List<String> callers;
        try (var files = java.nio.file.Files.walk(main)) {
            callers = files.filter(f -> f.toString().endsWith(".java")).filter(f -> {
                try {
                    return java.nio.file.Files.readString(f).contains("PatientMatchKeys.internationalDigits(");
                } catch (java.io.IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            }).map(f -> main.relativize(f).toString().replace('\\', '/')).toList();
        }
        assertThat(callers).containsExactly("com/example/hms/security/BlindIndex.java");
    }

    /**
     * QA R109-01 / R107-06, the class: the repositories look an identifier up by the entry of a value a caller has
     * already normalised (a phone's subscriber key, a folded name), so for every label normalising twice must give
     * what normalising once gave. A label whose form is not idempotent finds nobody for the values it changes the
     * second time, as the subscriber key of a number starting 00 did.
     */
    @Test
    @DisplayName("every label: normalising a normalised value changes nothing")
    void normalisationIsIdempotentForEveryLabel() {
        List<String> typed = List.of("+226 70 00 10 02", "70001002", "0022670001002", "226 70 00 10 02",
            "+226 00 12 34 56", "0022600123456", "00 12 34 56", "00123456", "+225 07 01 23 45 67", "7000",
            "(00) 70-00.10/02", " Awa.Kabore@Exemple.TEST ", "mrn-000123", "ab 12-34/56", "Kaboré  Awa",
            "N'Diaye-Ki Zerbo", "Ouédraogo", "x-77");
        // Not the whole-number phone labels: their form drops the '+', so the digits of another country's number
        // (+225 07 01 23 45 67 gives 2250701234567) read back as a national number. No caller looks one up by an
        // already-normalised value: see wholeNumberEntriesAreMadeFromTheNumberAsTyped.
        for (Label label : Label.values()) {
            // Nor the subscriber key: a key is hashed as it is (candidatesOfKey), never keyed again.
            if (WHOLE_NUMBER.contains(label) || label == Label.PATIENT_PHONE_SUB8) {
                continue;
            }
            for (String value : typed) {
                String once = BlindIndex.normalise(label, value);
                if (once != null) {
                    assertThat(BlindIndex.normalise(label, once)).as(label + " of «" + value + "»").isEqualTo(once);
                }
            }
        }
    }

    @Test
    @DisplayName("record numbers, policy numbers and aliases ignore case; a policy number ignores separators")
    void codeNormalisation() {
        assertThat(BlindIndex.of(Label.REGISTRATION_MRN, HOSPITAL_A, " mrn-000123 "))
            .isEqualTo(BlindIndex.of(Label.REGISTRATION_MRN, HOSPITAL_A, "MRN-000123"));
        assertThat(BlindIndex.normalise(Label.REGISTRATION_MRN, "mrn-000123")).as("an MRN keeps its separators")
            .isEqualTo("MRN-000123");
        assertThat(BlindIndex.of(Label.INSURANCE_POLICY_NUMBER, "ab 12-34/56"))
            .isEqualTo(BlindIndex.of(Label.INSURANCE_POLICY_NUMBER, "AB123456"));
        assertThat(BlindIndex.of(Label.EMPI_ALIAS, "PAYER", "x-77")).isEqualTo(BlindIndex.of(Label.EMPI_ALIAS, "PAYER", "X-77"));
    }

    @Test
    @DisplayName("the family key ignores accents, case, spaces, hyphens and apostrophes")
    void familyKeyNormalisation() {
        assertThat(BlindIndex.of(Label.PATIENT_FAMILY_KEY, "Kaboré"))
            .isEqualTo(BlindIndex.of(Label.PATIENT_FAMILY_KEY, " KABORE "));
        assertThat(BlindIndex.of(Label.PATIENT_FAMILY_KEY, "Test-Diallo"))
            .isEqualTo(BlindIndex.of(Label.PATIENT_FAMILY_KEY, "test diallo"));
        assertThat(BlindIndex.of(Label.PATIENT_FAMILY_KEY, "Kaboré"))
            .isNotEqualTo(BlindIndex.of(Label.PATIENT_FAMILY_KEY, "Kabor"));
    }

    @Test
    @DisplayName("nothing to index gives no entry: null, blank, a phone number with no digit")
    void nothingToIndex() {
        assertThat(BlindIndex.of(Label.PATIENT_EMAIL, null)).isNull();
        assertThat(BlindIndex.of(Label.PATIENT_EMAIL, "   ")).isNull();
        assertThat(BlindIndex.of(Label.PATIENT_PHONE_E164, "n/a")).isNull();
        assertThat(BlindIndex.of(Label.INSURANCE_POLICY_NUMBER, " -/- ")).isNull();
        assertThat(BlindIndex.candidates(Label.PATIENT_EMAIL, "  ")).isEmpty();
    }

    // ---- keys --------------------------------------------------------------------------------------

    @Test
    @DisplayName("a lookup gets one entry per key in the ring, the active key's first")
    void candidatesCoverEveryKey() throws Exception {
        byte[] next = newKey();
        BlindIndexKeyHolder.setRingForTesting(ring(b64(key), "i2:" + b64(next), "i2"));

        List<String> candidates = BlindIndex.candidates(Label.PATIENT_EMAIL, "awa.test@example.org");

        assertThat(candidates).containsExactly(
            expected("i2", next, "patient.email", null, "awa.test@example.org"),
            expected("legacy", key, "patient.email", null, "awa.test@example.org"));
        assertThat(BlindIndex.of(Label.PATIENT_EMAIL, "awa.test@example.org")).as("writes use the active key")
            .isEqualTo(candidates.get(0));
        assertThat(BlindIndex.isCurrent(candidates.get(1))).as("an entry under the previous key is to rebuild").isFalse();
        assertThat(BlindIndex.candidates(Label.REGISTRATION_MRN, HOSPITAL_A, "MRN-1")).hasSize(2);
    }

    @Test
    @DisplayName("with no index key nothing is computed, and the refusal names the variable")
    void noKeyConfigured() {
        BlindIndexKeyHolder.setRingForTesting(null);
        assertThatThrownBy(() -> BlindIndex.of(Label.PATIENT_EMAIL, "awa.test@example.org"))
            .isInstanceOf(EncryptionKeyRingException.class)
            .hasMessageContaining("APP_INDEX_KEY")
            .hasMessageNotContaining("awa.test");
        assertThat(BlindIndex.of(Label.PATIENT_EMAIL, null)).as("nothing to index needs no key").isNull();
    }

    @Test
    @DisplayName("a scoped label refuses a missing scope, and a label without scope refuses one")
    void scopeIsRequiredExactlyWhereTheLabelSaysSo() {
        assertThatThrownBy(() -> BlindIndex.of(Label.REGISTRATION_MRN, "MRN-1"))
            .isInstanceOf(EncryptionKeyRingException.class).hasMessageNotContaining("MRN-1");
        assertThatThrownBy(() -> BlindIndex.of(Label.PATIENT_EMAIL, HOSPITAL_A, "awa.test@example.org"))
            .isInstanceOf(EncryptionKeyRingException.class).hasMessageNotContaining("awa.test");
        assertThatThrownBy(() -> BlindIndex.of(Label.REGISTRATION_MRN, " ", "MRN-1"))
            .isInstanceOf(EncryptionKeyRingException.class);
        assertThatThrownBy(() -> BlindIndex.of(Label.EMPI_ALIAS, "A\u0000B", "X"))
            .isInstanceOf(EncryptionKeyRingException.class);
    }

    @Test
    @DisplayName("text that is not a stored entry names no key")
    void keyIdOfMalformedText() {
        assertThat(BlindIndex.keyIdOf(null)).isNull();
        assertThat(BlindIndex.keyIdOf("no-separator")).isNull();
        assertThat(BlindIndex.keyIdOf(".abc")).isNull();
        assertThat(BlindIndex.keyIdOf("legacy.")).isNull();
        assertThat(BlindIndex.keyIdOf("bad id.abc")).isNull();
        assertThat(BlindIndex.isCurrent("no-separator")).isFalse();
    }

    @Test
    @DisplayName("token candidates: one per key in the ring, the active key's first, none for a blank value")
    void tokenCandidatesCoverEveryKey() {
        EncryptionKeyRing before = BlindIndexKeyHolder.getRing();
        try {
            BlindIndexKeyHolder.setRingForTesting(com.example.hms.security.index.IndexTestKeys.single());
            String underTheFirstKey = BlindIndex.token(Label.PATIENT_NAME_PART, "Kaboré");
            assertThat(BlindIndex.tokenCandidates(Label.PATIENT_NAME_PART, "kabore")).containsExactly(underTheFirstKey);

            BlindIndexKeyHolder.setRingForTesting(com.example.hms.security.index.IndexTestKeys.rotated());
            String underTheActiveKey = BlindIndex.token(Label.PATIENT_NAME_PART, "Kaboré");
            assertThat(underTheActiveKey).isNotEqualTo(underTheFirstKey);
            assertThat(BlindIndex.tokenCandidates(Label.PATIENT_NAME_PART, "KABORE"))
                .containsExactly(underTheActiveKey, underTheFirstKey);
            assertThat(BlindIndex.tokenCandidates(Label.PATIENT_NAME_PART, "  ")).isEmpty();
        } finally {
            BlindIndexKeyHolder.setRingForTesting(before);
        }
    }
}

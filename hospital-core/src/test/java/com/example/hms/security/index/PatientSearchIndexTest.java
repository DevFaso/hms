package com.example.hms.security.index;

import com.example.hms.model.Patient;
import com.example.hms.security.BlindIndex;
import com.example.hms.security.BlindIndex.Label;
import com.example.hms.security.BlindIndexKeyHolder;
import com.example.hms.security.crypto.EncryptionKeyRing;
import com.example.hms.security.crypto.EncryptionKeyRingException;
import com.example.hms.security.index.PatientSearchIndex.Entries;
import com.example.hms.security.index.PatientSearchIndex.Token;
import com.fasterxml.jackson.annotation.JsonIgnore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("What is indexed of a patient: entries, name search tokens, and what an entity carries of them")
class PatientSearchIndexTest {

    private EncryptionKeyRing before;

    @BeforeEach
    void installAKey() {
        before = BlindIndexKeyHolder.getRing();
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.single());
    }

    @AfterEach
    void restore() {
        BlindIndexKeyHolder.setRingForTesting(before);
    }

    private static Token whole(String word) {
        return new Token(BlindIndex.token(Label.PATIENT_NAME_PART, word), PatientSearchIndex.WHOLE_WORD);
    }

    private static Token prefix(String start) {
        return new Token(BlindIndex.token(Label.PATIENT_NAME_PART, start), PatientSearchIndex.PREFIX);
    }

    @Test
    @DisplayName("each word gets a whole-word token and one token per start of 3 to 10 characters")
    void tokensOfAName() {
        Set<Token> tokens = PatientSearchIndex.tokens("Awa", null, "Kaboré");

        assertThat(tokens).containsExactlyInAnyOrder(
            whole("awa"), prefix("awa"),
            whole("kabore"), prefix("kab"), prefix("kabo"), prefix("kabor"), prefix("kabore"));
    }

    @Test
    @DisplayName("a word of one or two letters is found whole, and has no prefix token")
    void aShortWordIsAWholeWordOnly() {
        assertThat(PatientSearchIndex.tokens("Ba", null, "Ki")).containsExactlyInAnyOrder(whole("ba"), whole("ki"));
    }

    @Test
    @DisplayName("a long word has prefix tokens up to 10 characters, and its whole-word token")
    void aLongWordStopsAtTenCharacters() {
        Set<Token> tokens = PatientSearchIndex.tokens(null, null, "Ouedraogossou");

        assertThat(tokens).hasSize(1 + 8).contains(whole("ouedraogossou"), prefix("oue"), prefix("ouedraogos"))
            .doesNotContain(prefix("ouedraogoss"), prefix("ouedraogossou"));
    }

    @Test
    @DisplayName("hyphens, apostrophes and spaces separate words; accents and case fold; a repeated word counts once")
    void wordsAreSplitFoldedAndCountedOnce() {
        Set<Token> tokens = PatientSearchIndex.tokens("Aïcha-Mariam", "N'Diaye", "AICHA  Sawadogo");

        assertThat(tokens).contains(whole("aicha"), whole("mariam"), whole("n"), whole("diaye"), whole("sawadogo"),
            prefix("aic"), prefix("mar"), prefix("dia"), prefix("sawadogo"));
        assertThat(tokens).filteredOn(t -> t.kind() == PatientSearchIndex.WHOLE_WORD).hasSize(5);
        assertThat(PatientSearchIndex.tokens("aicha mariam", "n diaye", "sawadogo")).isEqualTo(tokens);
    }

    @Test
    @DisplayName("no name, no token")
    void noNameNoToken() {
        assertThat(PatientSearchIndex.tokens(null, " ", "-")).isEmpty();
    }

    @Test
    @DisplayName("the entries are those of the blind index, under the active key, for what each value is")
    void entriesOfAPatient() {
        Entries entries = PatientSearchIndex.of("Awa", null, "Ki-Zerbo", "+226 70 00 10 02", null,
            " Awa.Test@Example.org ");

        assertThat(entries.keyId()).isEqualTo("legacy");
        assertThat(entries.emailBidx()).isEqualTo(BlindIndex.of(Label.PATIENT_EMAIL, "awa.test@example.org"));
        assertThat(entries.phonePrimaryE164Bidx()).isEqualTo(BlindIndex.of(Label.PATIENT_PHONE_E164, "70001002"));
        assertThat(entries.phonePrimarySub8Bidx()).isEqualTo(BlindIndex.of(Label.PATIENT_PHONE_SUB8, "0022670001002"));
        assertThat(entries.phoneSecondaryE164Bidx()).isNull();
        assertThat(entries.phoneSecondarySub8Bidx()).isNull();
        assertThat(entries.familyKeyBidx()).isEqualTo(BlindIndex.of(Label.PATIENT_FAMILY_KEY, "kizerbo"));
        assertThat(entries.tokens()).contains(whole("awa"), whole("ki"), whole("zerbo"), prefix("zer"));
        assertThat(List.of(entries.emailBidx(), entries.phonePrimaryE164Bidx(), entries.phonePrimarySub8Bidx(),
            entries.familyKeyBidx())).hasSize(4).allMatch(entry -> entry.length() <= BlindIndex.MAX_STORED_LENGTH);
    }

    @Test
    @DisplayName("entries are never printed")
    void entriesAreNotPrinted() {
        Entries entries = PatientSearchIndex.of("Awa", null, "Kabore", "70001002", null, "awa@example.org");

        assertThat(entries.toString()).doesNotContain(entries.emailBidx(), entries.familyKeyBidx())
            .doesNotContain(entries.tokens().iterator().next().token());
    }

    private static Patient patient() {
        return Patient.builder().firstName("Awa").lastName("Kabore").dateOfBirth(LocalDate.of(1990, 5, 2))
            .phoneNumberPrimary("+22670001002").phoneNumberSecondary("+22676000000").email("awa@example.org").build();
    }

    @Test
    @DisplayName("stamping fills every index column of the entity and names the key")
    void stampFillsTheEntity() {
        Patient patient = patient();

        PatientSearchIndex.stamp(patient);

        Entries expected = PatientSearchIndex.of("Awa", null, "Kabore", "+22670001002", "+22676000000",
            "awa@example.org");
        assertThat(patient.getSearchIndexKeyId()).isEqualTo("legacy");
        assertThat(patient.getEmailBidx()).isEqualTo(expected.emailBidx());
        assertThat(patient.getPhonePrimaryE164Bidx()).isEqualTo(expected.phonePrimaryE164Bidx());
        assertThat(patient.getPhonePrimarySub8Bidx()).isEqualTo(expected.phonePrimarySub8Bidx());
        assertThat(patient.getPhoneSecondaryE164Bidx()).isEqualTo(expected.phoneSecondaryE164Bidx());
        assertThat(patient.getPhoneSecondarySub8Bidx()).isEqualTo(expected.phoneSecondarySub8Bidx());
        assertThat(patient.getFamilyKeyBidx()).isEqualTo(expected.familyKeyBidx());
        assertThat(patient.getNameBidx()).isEqualTo(expected.nameBidx())
            .isEqualTo(BlindIndex.of(Label.PATIENT_NAME, "awa kabore"));
    }

    @Test
    @DisplayName("the national health code has an entry of its own label, and a row without it is out of date")
    void theNationalHealthCodeIsIndexed() {
        Entries entries = PatientSearchIndex.of("Awa", null, "Kabore", "70001002", null, null, " ab-12345 ");
        assertThat(entries.nationalHealthCodeBidx()).isEqualTo(BlindIndex.of(Label.PATIENT_HEALTH_CODE, "AB-12345"));
        assertThat(PatientSearchIndex.of("Awa", null, "Kabore", "70001002", null, null).nationalHealthCodeBidx()).isNull();
        assertThat(entries.matches(entries.keyId(), entries.emailBidx(), entries.phonePrimaryE164Bidx(),
            entries.phonePrimarySub8Bidx(), entries.phoneSecondaryE164Bidx(), entries.phoneSecondarySub8Bidx(),
            entries.familyKeyBidx(), entries.nameBidx(), entries.nationalHealthCodeBidx())).isTrue();
        assertThat(entries.matches(entries.keyId(), entries.emailBidx(), entries.phonePrimaryE164Bidx(),
            entries.phonePrimarySub8Bidx(), entries.phoneSecondaryE164Bidx(), entries.phoneSecondarySub8Bidx(),
            entries.familyKeyBidx(), entries.nameBidx(), null)).isFalse();

        Patient patient = new Patient();
        patient.setFirstName("Awa");
        patient.setLastName("Kabore");
        patient.setNationalHealthCode("AB-12345");
        PatientSearchIndex.stamp(patient);
        assertThat(patient.getNationalHealthCodeBidx()).isEqualTo(entries.nationalHealthCodeBidx());
        patient.setNationalHealthCode(null);
        PatientSearchIndex.stamp(patient);
        assertThat(patient.getNationalHealthCodeBidx()).isNull();
    }

    @Test
    @DisplayName("a row is up to date exactly when it holds the entries its values give, under their key")
    void matchesTellsARowThatIsOutOfDate() {
        Entries entries = PatientSearchIndex.of("Awa", "Mariam", "Kabore", "70001002", "76000000", "awa@example.org");

        assertThat(entries.matches(entries.keyId(), entries.emailBidx(), entries.phonePrimaryE164Bidx(),
            entries.phonePrimarySub8Bidx(), entries.phoneSecondaryE164Bidx(), entries.phoneSecondarySub8Bidx(),
            entries.familyKeyBidx(), entries.nameBidx())).isTrue();
        // The same values typed another way give the same entries: nothing to redo.
        assertThat(held(PatientSearchIndex.of(" AWA ", "mariam", "Kaboré", "+226 70 00 10 02", "76 00 00 00",
            "Awa@Example.org"), entries)).isTrue();
        // One value changed, whichever it is, and the row is out of date.
        assertThat(held(PatientSearchIndex.of("Awa", "Mariam", "Kabore", "70001002", "76000000", "autre@example.org"), entries)).isFalse();
        assertThat(held(PatientSearchIndex.of("Awa", "Mariam", "Kabore", "70001003", "76000000", "awa@example.org"), entries)).isFalse();
        assertThat(held(PatientSearchIndex.of("Awa", "Mariam", "Kabore", "70001002", null, "awa@example.org"), entries)).isFalse();
        assertThat(held(PatientSearchIndex.of("Awa", "Mariam", "Sawadogo", "70001002", "76000000", "awa@example.org"), entries)).isFalse();
        assertThat(held(PatientSearchIndex.of("Aoua", "Mariam", "Kabore", "70001002", "76000000", "awa@example.org"), entries)).isFalse();
        assertThat(held(PatientSearchIndex.of("Awa", null, "Kabore", "70001002", "76000000", "awa@example.org"), entries)).isFalse();
        assertThat(entries.matches("k2", entries.emailBidx(), entries.phonePrimaryE164Bidx(),
            entries.phonePrimarySub8Bidx(), entries.phoneSecondaryE164Bidx(), entries.phoneSecondarySub8Bidx(),
            entries.familyKeyBidx(), entries.nameBidx())).as("another key").isFalse();
    }

    /** Whether a row holding {@code stored} is up to date for values that give {@code current}. */
    private static boolean held(Entries current, Entries stored) {
        return current.matches(stored.keyId(), stored.emailBidx(), stored.phonePrimaryE164Bidx(),
            stored.phonePrimarySub8Bidx(), stored.phoneSecondaryE164Bidx(), stored.phoneSecondarySub8Bidx(),
            stored.familyKeyBidx(), stored.nameBidx());
    }

    @Test
    @DisplayName("with no index key a patient that was never indexed is left as it is")
    void noKeyNoStamp() {
        BlindIndexKeyHolder.setRingForTesting(null);
        Patient patient = patient();

        PatientSearchIndex.stamp(patient);

        assertThat(patient.getSearchIndexKeyId()).isNull();
        assertThat(patient.getEmailBidx()).isNull();
        assertThat(patient.getFamilyKeyBidx()).isNull();
        assertThatThrownBy(() -> PatientSearchIndex.of("Awa", null, "Kabore", "70001002", null, null))
            .isInstanceOf(EncryptionKeyRingException.class).hasMessageNotContaining("Kabore");
    }

    @Test
    @DisplayName("with the index key gone, an indexed patient loses its entries: they could not follow its values")
    void keyRemovedClearsTheEntries() {
        Patient patient = patient();
        PatientSearchIndex.stamp(patient);
        BlindIndexKeyHolder.setRingForTesting(null);

        PatientSearchIndex.stamp(patient);

        assertThat(patient.getSearchIndexKeyId()).isNull();
        assertThat(patient.getEmailBidx()).isNull();
        assertThat(patient.getPhonePrimaryE164Bidx()).isNull();
        assertThat(patient.getPhonePrimarySub8Bidx()).isNull();
        assertThat(patient.getPhoneSecondaryE164Bidx()).isNull();
        assertThat(patient.getPhoneSecondarySub8Bidx()).isNull();
        assertThat(patient.getFamilyKeyBidx()).isNull();
        assertThat(patient.getNameBidx()).isNull();
    }

    @Test
    @DisplayName("the index columns are never serialised and never in the entity's text")
    void theIndexColumnsStayInside() throws Exception {
        Patient patient = patient();
        PatientSearchIndex.stamp(patient);
        Set<String> columns = new HashSet<>();
        for (Field field : Patient.class.getDeclaredFields()) {
            if (field.getName().endsWith("Bidx") || field.getName().equals("searchIndexKeyId")) {
                columns.add(field.getName());
                assertThat(field.isAnnotationPresent(JsonIgnore.class)).as(field.getName()).isTrue();
            }
        }
        // The seven of V530, the national health code's (V810), and the key id.
        assertThat(columns).hasSize(9);
        assertThat(patient.toString()).doesNotContain(patient.getEmailBidx(), patient.getFamilyKeyBidx(),
            patient.getPhonePrimaryE164Bidx(), "Bidx", "searchIndexKeyId");
    }
}

package com.example.hms.utility;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** QA D924, D942, D943: the folds every patient search and match path shares. */
class PatientMatchKeysTest {

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource(value = {
        "Aïcha Kaboré|Kabore|true",
        "Kaboré Aïcha|Kaboré|true",
        "Aïcha Kaboré Sawadogo|Kaboré-Sawadogo|true",
        "Kaboré-Sawadogo Aïcha|Kabore Sawadogo|true",
        "Aïcha Traoré-N’Guessan|Traore-N'Guessan|true",
        "Awa Ki|Ki|true",
        "Kinda Ouedraogo|Ki|false",
        "Awa Kinda|Ki|false",
        "Kaboré|Kaboré|false",
        "NULL|Kabore|false",
        "Aicha Kabore|NULL|false"
    }, delimiter = '|', nullValues = "NULL")
    void familyNamesAreFoldedAtWordBoundariesInEitherOrder(String typed, String family, boolean expected) {
        assertThat(PatientMatchKeys.sharedFamilyName(typed, family)).isEqualTo(expected);
    }

    @Test
    void oversizedFamilyQueriesAreNotExpandedIntoUnboundedSqlKeys() {
        assertThat(PatientMatchKeys.familyNameKeys("a ".repeat(200))).isEmpty();
    }

    @Test
    @DisplayName("the SQL fold maps each accented letter to the letter the Java fold produces")
    void theSqlAndJavaFoldsAgree() {
        assertThat(PatientMatchKeys.NAME_FOLD_FROM).hasSameSizeAs(PatientMatchKeys.NAME_FOLD_TO);
        for (int i = 0; i < PatientMatchKeys.NAME_FOLD_FROM.length(); i++) {
            String accented = String.valueOf(PatientMatchKeys.NAME_FOLD_FROM.charAt(i));
            String plain = String.valueOf(PatientMatchKeys.NAME_FOLD_TO.charAt(i));
            assertThat(PatientMatchKeys.foldName(accented)).as(accented).isEqualTo(plain);
        }
    }

    @Test
    @DisplayName("D943: names fold accents, case and inner spaces")
    void namesFold() {
        assertThat(PatientMatchKeys.foldName("  Aïcha   KABORÉ ")).isEqualTo("aicha kabore");
        assertThat(PatientMatchKeys.nameContainsPattern("Kaboré")).isEqualTo("%kabore%");
        assertThat(PatientMatchKeys.nameContainsPattern("50%_")).isEqualTo("%50\\%\\_%");
        assertThat(PatientMatchKeys.nameContainsPattern("  ")).isNull();
        assertThat(PatientMatchKeys.nameContains("Aïcha Kaboré", "aicha kabore")).isTrue();
    }

    @Test
    @DisplayName("D942: every spelling of one number has the same eight-digit key")
    void phonesFold() {
        for (String spelling : new String[] {"+22670001002", "70 00 10 02", "0022670001002",
            "70001002", "+226 70-00.10/02", "(226) 70001002"}) {
            assertThat(PatientMatchKeys.phoneKey(spelling)).as(spelling).isEqualTo("70001002");
        }
        assertThat(PatientMatchKeys.samePhone("70001002", "+22670001002")).isTrue();
        assertThat(PatientMatchKeys.samePhone("70001002", "70001003")).isFalse();
        assertThat(PatientMatchKeys.phoneKey("7000")).isEqualTo("7000");
        assertThat(PatientMatchKeys.isSubscriberKey("7000")).isFalse();
        assertThat(PatientMatchKeys.phoneKey("abc")).isNull();
        assertThat(PatientMatchKeys.phoneContainsPattern("70 00")).isEqualTo("%7000%");
    }

    @Test
    @DisplayName("review: the full number decides, whatever country, national or international")
    void theFullNumberDecides() {
        // Two Ivorian numbers that end alike are two subscribers.
        assertThat(PatientMatchKeys.samePhone("+2250701234567", "+2250501234567")).isFalse();
        // A national form typed at an Ivorian hospital matches its stored E.164 only with
        // that hospital's code (round 5: nationalNumbersTakeTheHospitalsCode); with the
        // deployment default (Burkina) it is a different subscriber.
        assertThat(PatientMatchKeys.samePhone("+225701234567", "07 01 23 45 67")).isFalse();
        assertThat(PatientMatchKeys.samePhone("0022670001002", "70 00 10 02")).isTrue();
        assertThat(PatientMatchKeys.samePhone("+22670001002", "70001003")).isFalse();
    }

    @Test
    @DisplayName("review: only phone-shaped identifiers are looked up as phones")
    void phoneShaped() {
        assertThat(PatientMatchKeys.looksLikePhone("+226 70 00 10 02")).isTrue();
        assertThat(PatientMatchKeys.looksLikePhone("awa.70001002@gmail.com")).isFalse();
        assertThat(PatientMatchKeys.looksLikePhone("CHW70001002")).isFalse();
        assertThat(PatientMatchKeys.phoneContainsPattern("unknown")).isEqualTo("%unknown%");
    }

    @Test
    @DisplayName("QA D1274: a birth date in any accepted format is a date, never a phone number")
    void birthDates() {
        java.time.LocalDate born = java.time.LocalDate.of(1993, 11, 3);
        for (String typed : java.util.List.of("1993-11-03", "03/11/1993", "03-11-1993", "3/11/1993", "03.11.1993",
                " 03/11/1993 ")) {
            assertThat(PatientMatchKeys.birthDate(typed)).as(typed).isEqualTo(born);
            assertThat(PatientMatchKeys.looksLikePhone(typed)).as(typed).isFalse();
            assertThat(PatientMatchKeys.birthDateKey(typed)).as(typed).isEqualTo("1993-11-03");
        }
        // not a real date, or not written as one: never read as a date
        for (String typed : java.util.List.of("31/02/1993", "70-26-01-22", "70260122", "+226 70 26 01 22",
                "1993/11/03", "Awa", "")) {
            assertThat(PatientMatchKeys.birthDate(typed)).as(typed).isNull();
        }
        assertThat(PatientMatchKeys.looksLikePhone("70-26-01-22")).isTrue();
        assertThat(PatientMatchKeys.birthDateKey("not a date")).isEqualTo("not a date");
        assertThat(PatientMatchKeys.birthDateKey("  ")).isNull();
        assertThat(PatientMatchKeys.looksLikeEmail("awa@x.bf")).isTrue();
        assertThat(PatientMatchKeys.looksLikeEmail("awa.kabore")).isFalse();
    }

    @Test
    @DisplayName("review: a letter outside the fold stays as typed on both sides")
    void lettersOutsideTheFoldStay() {
        assertThat(PatientMatchKeys.foldName("Şahin")).isEqualTo("şahin");
        assertThat(PatientMatchKeys.nameContainsPattern("ŞAHIN")).isEqualTo("%şahin%");
    }

    @Test
    @DisplayName("review: a national number takes the hospital's calling code before the full digits compare")
    void nationalNumbersTakeTheHospitalsCode() {
        // A Burkina 70001002 is never an Ivorian number that merely ends alike.
        assertThat(PatientMatchKeys.samePhone("+225770001002", "70001002", "226")).isFalse();
        // At an Ivorian hospital, the national form matches its stored E.164 (trunk zero dropped).
        assertThat(PatientMatchKeys.samePhone("+225701234567", "07 01 23 45 67", "225")).isTrue();
        assertThat(PatientMatchKeys.samePhone("+22670001002", "70 00 10 02", "226")).isTrue();
    }

    @Test
    @DisplayName("review round 14: a number written with its country code but no '+' is not prefixed twice")
    void aCountryCodeWithoutPlusIsInternational() {
        assertThat(PatientMatchKeys.samePhone("22670001002", "+22670001002", "226")).isTrue();
        assertThat(PatientMatchKeys.samePhone("226 70 00 10 02", "70001002", "226")).isTrue();
        assertThat(PatientMatchKeys.samePhone("225701234567", "07 01 23 45 67", "225")).isTrue();
        // Another country's code is still another subscriber.
        assertThat(PatientMatchKeys.samePhone("22570001002", "+22670001002", "226")).isFalse();
    }

    @Test
    @DisplayName("QA D2520 (r65): one space or one or two letters off is a near spelling, in either order")
    void nearSpellingsAreSimilar() {
        assertThat(PatientMatchKeys.similarName("Awa Test Diallo", "Awa", null, "TestDiallo")).isTrue();
        assertThat(PatientMatchKeys.similarName("Awa TestDyallo", "Awa", null, "TestDiallo")).isTrue();
        assertThat(PatientMatchKeys.similarName("Awa TestDialo", "Awa", null, "TestDiallo")).isTrue();
        assertThat(PatientMatchKeys.similarName("Aoua TestDiallo", "Awa", null, "TestDiallo")).isTrue();
        assertThat(PatientMatchKeys.similarName("TestDiallo Awa", "Awa", null, "TestDiallo")).isTrue();
        assertThat(PatientMatchKeys.similarName("Aïcha Kabore", "Aicha", "Mariam", "Kaboré")).isTrue();
        assertThat(PatientMatchKeys.similarName("Aicha Mariam Kabore", "Aicha", "Mariam", "Kaboré")).isTrue();
    }

    @Test
    @DisplayName("QA D2520: another name, or a short name two letters off, is not a near spelling")
    void otherNamesAreNotSimilar() {
        assertThat(PatientMatchKeys.similarName("Awa Ki", "Ama", null, "Ki")).isFalse();
        assertThat(PatientMatchKeys.similarName("Issa Ouedraogo", "Awa", null, "TestDiallo")).isFalse();
        assertThat(PatientMatchKeys.similarName("Fatimata Zongo", "Fatimata", null, "Sawadogo")).isFalse();
        assertThat(PatientMatchKeys.similarName(null, "Awa", null, "TestDiallo")).isFalse();
        assertThat(PatientMatchKeys.similarName("  ", "Awa", null, "TestDiallo")).isFalse();
    }

    @Test
    @DisplayName("the words of a name: folded, split on spaces, hyphens and apostrophes")
    void nameWords() {
        assertThat(PatientMatchKeys.nameWords("Kaboré-Sawadogo  N'Diaye")).containsExactly("kabore", "sawadogo", "n", "diaye");
        assertThat(PatientMatchKeys.nameWords(" Aïcha ")).containsExactly("aicha");
        assertThat(PatientMatchKeys.nameWords("Ki")).containsExactly("ki");
        assertThat(PatientMatchKeys.nameWords("-'- ")).isEmpty();
        assertThat(PatientMatchKeys.nameWords(null)).isEmpty();
        assertThat(PatientMatchKeys.nameWords("  ")).isEmpty();
    }

    /** QA R101-01: the hospital typeahead's prefix: folded, its wildcards escaped, open at the end only. */
    @Test
    void aPrefixPatternFoldsAndEscapes() {
        assertThat(PatientMatchKeys.textStartsWithPattern(" Hôpital Ré ")).isEqualTo("hopital re%");
        assertThat(PatientMatchKeys.textStartsWithPattern("100%_x\\")).isEqualTo("100\\%\\_x\\\\%");
        assertThat(PatientMatchKeys.textStartsWithPattern("  ")).isNull();
        assertThat(PatientMatchKeys.textStartsWithPattern(null)).isNull();
    }
}

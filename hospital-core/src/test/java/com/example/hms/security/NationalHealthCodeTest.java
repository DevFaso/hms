package com.example.hms.security;

import com.example.hms.exception.FieldBusinessException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class NationalHealthCodeTest {

    @Test
    void aCodeIsFreeTextComparedWithoutBlanksOrCase() {
        assertThat(NationalHealthCode.normalize("  ab-12 345/x ")).isEqualTo("AB-12345/X");
        assertThat(NationalHealthCode.normalize("AB-12345/X")).isEqualTo("AB-12345/X");
        // No format is checked: digits only, letters only and punctuation are all codes.
        assertThat(NationalHealthCode.normalize("0001")).isEqualTo("0001");
        assertThat(NationalHealthCode.normalize("santé.2026")).isEqualTo("SANTÉ.2026");
        // Compatibility forms are folded: full-width digits are the digits.
        assertThat(NationalHealthCode.normalize("ＡＢ１２")).isEqualTo("AB12");
    }

    @Test
    void nullKeepsAndBlankClears() {
        assertThat(NationalHealthCode.normalize(null)).isNull();
        assertThat(NationalHealthCode.normalize("")).isNull();
        assertThat(NationalHealthCode.normalize(" \t ")).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"abc", "a b c", "ab\u0000cd", "ab\u200Bcd12"})
    void aTextThatCannotBeACodeIsRefusedWithoutEchoingIt(String input) {
        assertThatThrownBy(() -> NationalHealthCode.normalize(input))
            .isInstanceOf(FieldBusinessException.class)
            .hasMessageNotContaining(input.trim());
        assertThat(NationalHealthCode.isCandidate(input)).isFalse();
    }

    @Test
    void theLengthIsBoundedAfterNormalisation() {
        assertThat(NationalHealthCode.normalize("a".repeat(64))).hasSize(64);
        assertThat(NationalHealthCode.normalize("ab ".repeat(32))).hasSize(64);
        assertThatThrownBy(() -> NationalHealthCode.normalize("a".repeat(65))).isInstanceOf(FieldBusinessException.class);
    }

    @Test
    void aStoredValueMatchesOnlyTheSameCode() {
        assertThat(NationalHealthCode.matches("AB-12345", "ab-12 345")).isTrue();
        assertThat(NationalHealthCode.matches("AB-12345", "AB-12346")).isFalse();
        assertThat(NationalHealthCode.matches("AB-12345", null)).isFalse();
        assertThat(NationalHealthCode.matches(null, "AB-12345")).isFalse();
        assertThat(NationalHealthCode.matches("AB-12345", "x")).isFalse();
    }

    @Test
    void anOrdinaryAnswerCarriesOnlyTheEndOfTheCode() {
        assertThat(NationalHealthCode.masked("AB-12345/X")).isEqualTo("•••• 45/X");
        // Never more than half of a short code.
        assertThat(NationalHealthCode.masked("AB12")).isEqualTo("•••• 12");
        assertThat(NationalHealthCode.masked("AB123")).isEqualTo("•••• 23");
        assertThat(NationalHealthCode.masked(null)).isNull();
        assertThat(NationalHealthCode.masked(" ")).isNull();
    }

    @Test
    void theAuditReasonNeverCarriesTheCode() {
        assertThat(NationalHealthCode.auditReason("Twins share card ab-12345, checked", "AB-12345"))
            .isEqualTo("Twins share card [redacted], checked");
        assertThat(NationalHealthCode.auditReason(null, "AB-12345")).isNull();
    }
    @Test
    void theReasonLosesTheCodeInEveryWritingThatReadsAsIt() {
        for (String written : java.util.List.of("AB-12 345/X", "ab - 12345 / x", "A B-1 2 3 4 5/X", "AB-12\u00A0345/X",
                "AB-12\u200B345/X", "\uFF21\uFF22-12345/X", "AB-12\n345/X")) {
            assertThat(NationalHealthCode.auditReason("Same card " + written + " seen twice", "AB-12345/X"))
                .as(written).isEqualTo("Same card [redacted] seen twice");
        }
        assertThat(NationalHealthCode.auditReason("AB-12345/XAB-12 345/X and ab-12345/x", "AB-12345/X"))
            .isEqualTo("[redacted] and [redacted]");
        assertThat(NationalHealthCode.auditReason("Stra\u00DFe 12 card", "STRASSE12")).isEqualTo("[redacted] card");
        assertThat(NationalHealthCode.auditReason("Twins, seen with both parents", "AB-12345/X"))
            .isEqualTo("Twins, seen with both parents");
    }


    @Test
    void lookupEntriesNeedAnIndexKey() {
        var prior = BlindIndexKeyHolder.getRing();
        try {
            BlindIndexKeyHolder.setRingForTesting(null);
            assertThat(NationalHealthCode.candidates("AB-12345")).isEmpty();
            BlindIndexKeyHolder.setRingForTesting(com.example.hms.security.index.IndexTestKeys.single());
            assertThat(NationalHealthCode.candidates("AB-12345"))
                .containsExactly(BlindIndex.of(BlindIndex.Label.PATIENT_HEALTH_CODE, "ab-12345"));
            assertThat(NationalHealthCode.candidates(null)).isEmpty();
            // A label of its own: the same text indexed as another identifier gives an unrelated entry.
            assertThat(BlindIndex.of(BlindIndex.Label.PATIENT_HEALTH_CODE, "000123456789"))
                .isNotEqualTo(BlindIndex.of(BlindIndex.Label.PATIENT_NATIONAL_ID, "000123456789"));
        } finally {
            BlindIndexKeyHolder.setRingForTesting(prior);
        }
    }
}

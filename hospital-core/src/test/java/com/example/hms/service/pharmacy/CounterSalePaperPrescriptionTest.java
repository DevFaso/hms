package com.example.hms.service.pharmacy;

import com.example.hms.exception.FieldBusinessException;
import com.example.hms.payload.dto.pharmacy.PharmacySaleRequestDTO;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** QA r117: what a counter sale may state as its paper prescription, and what is refused on which field. */
@DisplayName("CounterSalePaperPrescription")
class CounterSalePaperPrescriptionTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 24);

    private static PharmacySaleRequestDTO request(String name, LocalDate date, String reference) {
        PharmacySaleRequestDTO dto = new PharmacySaleRequestDTO();
        dto.setPaperPrescriberName(name);
        dto.setPaperPrescriptionDate(date);
        dto.setPaperPrescriberReference(reference);
        return dto;
    }

    @Test
    @DisplayName("a sale that states nothing, or only blanks, carries no paper prescription")
    void nothingStatedIsNoPrescription() {
        assertThat(CounterSalePaperPrescription.of(request(null, null, null), TODAY)).isNull();
        assertThat(CounterSalePaperPrescription.of(request("  ", null, " "), TODAY)).isNull();
    }

    @Test
    @DisplayName("Review of #1812: a prescriber made only of non-breaking or narrow spaces is no prescriber")
    void unicodeSpacesAreNotAPrescriber() {
        String spaces = "\u00A0\u202F\u2007\u3000 ";
        assertThat(CounterSalePaperPrescription.of(request(spaces, null, spaces), TODAY)).isNull();
        assertThatThrownBy(() -> CounterSalePaperPrescription.of(request(spaces, TODAY, null), TODAY))
            .isInstanceOfSatisfying(FieldBusinessException.class, refused -> {
                assertThat(refused.getField()).isEqualTo("paperPrescriberName");
                assertThat(refused.getMessageKey())
                    .isEqualTo("pharmacy.sale.paperPrescription.prescriberRequired");
            });
        // Around real text they are trimmed away, and a reference made of them is no reference.
        assertThat(CounterSalePaperPrescription.of(request("\u00A0Dr Exemple\u202F", TODAY, spaces), TODAY))
            .isEqualTo(new CounterSalePaperPrescription("Dr Exemple", TODAY, null));
    }

    @Test
    @DisplayName("Review of #1812: a prescriber made only of zero-width or other invisible characters is no prescriber")
    void invisibleCharactersAreNotAPrescriber() {
        String invisible = "\u200B\u200C\u200D\u2060\uFEFF";
        assertThat(CounterSalePaperPrescription.of(request(invisible, null, invisible), TODAY)).isNull();
        assertThatThrownBy(() -> CounterSalePaperPrescription.of(request(invisible, TODAY, null), TODAY))
            .isInstanceOfSatisfying(FieldBusinessException.class, refused -> {
                assertThat(refused.getField()).isEqualTo("paperPrescriberName");
                assertThat(refused.getMessageKey())
                    .isEqualTo("pharmacy.sale.paperPrescription.prescriberRequired");
            });
        assertThatThrownBy(() -> CounterSalePaperPrescription.of(request("\u200B - \u200B", TODAY, null), TODAY))
            .isInstanceOf(FieldBusinessException.class);

        // A real name that holds such a character is still a name; a reference made of them is no reference.
        assertThat(CounterSalePaperPrescription.of(request("Dr Exem\u200Bple", TODAY, invisible), TODAY))
            .isEqualTo(new CounterSalePaperPrescription("Dr Exem\u200Bple", TODAY, null));
        assertThat(CounterSalePaperPrescription.of(request("Dr Exemple", TODAY, "12"), TODAY))
            .isEqualTo(new CounterSalePaperPrescription("Dr Exemple", TODAY, "12"));
    }

    @Test
    @DisplayName("Review of #1812: a blank character Unicode calls a letter (the Hangul fillers) is no prescriber")
    void blankLettersAreNotAPrescriber() {
        for (String blank : new String[] {"\u3164", "\uFFA0", "\u115F", "\u1160", "\u17B4\u17B5", "\u2800",
            "\u3164\u200B\u3164"}) {
            assertThatThrownBy(() -> CounterSalePaperPrescription.of(request(blank, TODAY, null), TODAY))
                .as("prescriber made of %s", blank.codePoints().mapToObj(Integer::toHexString).toList())
                .isInstanceOfSatisfying(FieldBusinessException.class, refused -> {
                    assertThat(refused.getField()).isEqualTo("paperPrescriberName");
                    assertThat(refused.getMessageKey())
                        .isEqualTo("pharmacy.sale.paperPrescription.prescriberRequired");
                });
        }
        // A reference made of them is no reference; a real Hangul name, or a name holding a filler, is a name.
        assertThat(CounterSalePaperPrescription.of(request("\uAE40 \uBBFC\uC900", TODAY, "\u3164"), TODAY))
            .isEqualTo(new CounterSalePaperPrescription("\uAE40 \uBBFC\uC900", TODAY, null));
        assertThat(CounterSalePaperPrescription.of(request("Dr\u3164Exemple", TODAY, null), TODAY))
            .isEqualTo(new CounterSalePaperPrescription("Dr\u3164Exemple", TODAY, null));
    }

    @Test
    @DisplayName("the prescriber and the reference are kept trimmed; the reference is optional; today's date is accepted")
    void statedPrescriptionIsKeptTrimmed() {
        assertThat(CounterSalePaperPrescription.of(request("  Dr Exemple ", TODAY, " CSPS 12 "), TODAY))
            .isEqualTo(new CounterSalePaperPrescription("Dr Exemple", TODAY, "CSPS 12"));
        assertThat(CounterSalePaperPrescription.of(request("Dr Exemple", TODAY.minusYears(1), "  "), TODAY))
            .isEqualTo(new CounterSalePaperPrescription("Dr Exemple", TODAY.minusYears(1), null));
    }

    @Test
    @DisplayName("a prescriber with no date is refused on the date, a date with no prescriber on the prescriber")
    void halfStatedIsRefusedOnTheMissingField() {
        assertThatThrownBy(() -> CounterSalePaperPrescription.of(request("Dr Exemple", null, null), TODAY))
            .isInstanceOfSatisfying(FieldBusinessException.class, refused -> {
                assertThat(refused.getField()).isEqualTo("paperPrescriptionDate");
                assertThat(refused.getMessageKey()).isEqualTo("pharmacy.sale.paperPrescription.dateRequired");
            });
        assertThatThrownBy(() -> CounterSalePaperPrescription.of(request(null, TODAY, null), TODAY))
            .isInstanceOfSatisfying(FieldBusinessException.class, refused -> {
                assertThat(refused.getField()).isEqualTo("paperPrescriberName");
                assertThat(refused.getMessageKey())
                    .isEqualTo("pharmacy.sale.paperPrescription.prescriberRequired");
            });
    }

    @Test
    @DisplayName("a reference alone names both missing fields in one refusal, so the form marks them together")
    void aReferenceAloneNamesBothFields() {
        assertThatThrownBy(() -> CounterSalePaperPrescription.of(request(null, null, "CSPS 12"), TODAY))
            .isInstanceOfSatisfying(FieldBusinessException.class, refused ->
                assertThat(refused.getFieldErrors().keySet())
                    .containsExactly("paperPrescriberName", "paperPrescriptionDate"));
    }

    @Test
    @DisplayName("a prescription dated after today is refused on its date")
    void aFutureDateIsRefused() {
        assertThatThrownBy(() -> CounterSalePaperPrescription.of(request("Dr Exemple", TODAY.plusDays(1), null), TODAY))
            .isInstanceOfSatisfying(FieldBusinessException.class, refused -> {
                assertThat(refused.getField()).isEqualTo("paperPrescriptionDate");
                assertThat(refused.getMessageKey()).isEqualTo("pharmacy.sale.paperPrescription.dateInFuture");
            });
    }

    @Test
    @DisplayName("a prescriber or a reference longer than its column is refused on its own field, at the limit accepted")
    void tooLongIsRefusedOnItsField() {
        String name = "n".repeat(CounterSalePaperPrescription.NAME_MAX);
        String reference = "r".repeat(CounterSalePaperPrescription.REFERENCE_MAX);
        assertThat(CounterSalePaperPrescription.of(request(name, TODAY, reference), TODAY))
            .isEqualTo(new CounterSalePaperPrescription(name, TODAY, reference));

        assertThatThrownBy(() -> CounterSalePaperPrescription.of(request(name + "n", TODAY, null), TODAY))
            .isInstanceOfSatisfying(FieldBusinessException.class, refused -> {
                assertThat(refused.getField()).isEqualTo("paperPrescriberName");
                assertThat(refused.getMessageKey()).isEqualTo("pharmacy.sale.paperPrescription.tooLong");
                assertThat(refused.getArgs()).containsExactly("200");
            });
        assertThatThrownBy(() -> CounterSalePaperPrescription.of(request("Dr Exemple", TODAY, reference + "r"), TODAY))
            .isInstanceOfSatisfying(FieldBusinessException.class, refused -> {
                assertThat(refused.getField()).isEqualTo("paperPrescriberReference");
                assertThat(refused.getArgs()).containsExactly("120");
            });
    }
}

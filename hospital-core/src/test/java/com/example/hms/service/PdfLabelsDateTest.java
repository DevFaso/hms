package com.example.hms.service;

import com.example.hms.i18n.TestMessageSources;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.FormatStyle;
import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA r129 B-02: the invoice, the receipt, the insurer batch and the patient record print their
 * dates through {@link PdfLabels}; on the first of a month the French ones read "1 janv. 2027".
 */
@DisplayName("A PDF writes the French first of a month \"1er\" (QA r129 B-02)")
class PdfLabelsDateTest {

    @Test
    @DisplayName("French: 1er on the first only, with or without a time")
    void frenchFirstOfTheMonth() {
        PdfLabels fr = PdfLabels.of(TestMessageSources.bundles(), Locale.FRENCH);
        assertThat(fr.fmt(LocalDate.of(2027, 1, 1))).isEqualTo("1er janv. 2027");
        assertThat(fr.fmt(LocalDateTime.of(2027, 1, 1, 9, 5))).isEqualTo("1er janv. 2027 09:05");
        assertThat(fr.fmt(LocalDate.of(2027, 1, 21))).isEqualTo("21 janv. 2027");
        assertThat(fr.fmt(LocalDateTime.of(2027, 1, 31, 18, 40))).isEqualTo("31 janv. 2027 18:40");
        assertThat(fr.fmt((LocalDate) null)).isEmpty();
        assertThat(fr.fmt((LocalDateTime) null)).isEmpty();
    }

    @Test
    @DisplayName("English and Spanish print exactly what they printed before")
    void otherLanguagesAreUnchanged() {
        LocalDateTime at = LocalDateTime.of(2027, 1, 1, 9, 5);
        for (Locale locale : List.of(Locale.ENGLISH, Locale.forLanguageTag("es"))) {
            PdfLabels labels = PdfLabels.of(TestMessageSources.bundles(), locale);
            DateTimeFormatter before = new DateTimeFormatterBuilder()
                .appendLocalized(FormatStyle.MEDIUM, null)
                .appendLiteral(' ')
                .appendPattern("HH:mm")
                .toFormatter(locale);
            assertThat(labels.fmt(at)).isEqualTo(before.format(at));
            assertThat(labels.fmt(at.toLocalDate()))
                .isEqualTo(at.toLocalDate().format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)));
        }
    }
}

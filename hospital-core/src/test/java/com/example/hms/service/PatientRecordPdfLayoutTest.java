package com.example.hms.service;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

/** The record copy wraps text at the printable width, where the section rules end. */
class PatientRecordPdfLayoutTest {

    private static byte[] render(String row) throws Exception {
        PdfLabels labels = PdfLabels.of(com.example.hms.i18n.TestMessageSources.bundles(), Locale.FRENCH);
        try (PatientRecordPdfService.Pages pages = new PatientRecordPdfService.Pages(labels, false)) {
            pages.heading("Médicaments");
            pages.rows(List.of(row), r -> r);
            return pages.finish();
        }
    }

    private static String[] lines(byte[] pdf) throws Exception {
        try (PDDocument doc = PDDocument.load(pdf)) {
            return new PDFTextStripper().getText(doc).split("\\R");
        }
    }

    @Test
    void aRowNarrowerThanThePageStaysOnOneLine() throws Exception {
        // 105 characters: the old 100-character cut broke this at three quarters of the page.
        String row = "aaaa ".repeat(21).trim();
        assertThat(lines(render(row))).anySatisfy(l -> assertThat(l.trim()).endsWith(row));
    }

    @Test
    void aLongRowBreaksBetweenWordsAndKeepsEveryWord() throws Exception {
        String row = "mot ".repeat(80).trim();
        String[] out = lines(render(row));
        long wrapped = java.util.Arrays.stream(out).filter(l -> l.contains("mot")).count();
        assertThat(wrapped).isBetween(2L, 3L);
        assertThat(String.join(" ", out).split("mot", -1)).hasSize(81);
    }

    @Test
    void aWordLongerThanTheLineIsCutRatherThanLost() throws Exception {
        String word = "x".repeat(200);
        String joined = String.join("", lines(render(word))).replaceAll("[^x]", "");
        assertThat(joined).isEqualTo(word);
    }
}

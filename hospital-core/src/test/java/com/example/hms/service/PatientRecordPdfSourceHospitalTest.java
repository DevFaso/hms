package com.example.hms.service;

import com.example.hms.payload.dto.chartreview.ChartReviewDTO;
import com.example.hms.payload.dto.storyboard.PatientStoryboardDTO;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** QA J125-03: the printed record says which hospital recorded a row that is not the printing hospital's. */
class PatientRecordPdfSourceHospitalTest {

    private static final UUID HERE = UUID.randomUUID();
    private static final UUID ELSEWHERE = UUID.randomUUID();
    private static final LocalDateTime WHEN = LocalDateTime.of(2026, 3, 4, 10, 0);

    private static ChartReviewDTO.MedicationEntryDTO medication(UUID hospitalId, String hospitalName, String name) {
        return ChartReviewDTO.MedicationEntryDTO.builder().hospitalId(hospitalId).hospitalName(hospitalName)
            .createdAt(WHEN).medicationName(name).status("SIGNED").build();
    }

    private static String[] lines(ChartReviewDTO chart, PatientStoryboardDTO storyboard, Locale locale) throws Exception {
        PdfLabels labels = PdfLabels.of(com.example.hms.i18n.TestMessageSources.bundles(), locale);
        try (PDDocument doc = PDDocument.load(PatientRecordPdfService.write(storyboard, chart, null, labels))) {
            return new PDFTextStripper().getText(doc).split("\\R");
        }
    }

    private static String lineOf(String[] lines, String marker) {
        return Arrays.stream(lines).filter(l -> l.contains(marker)).findFirst().orElseThrow();
    }

    private static PatientStoryboardDTO printedAt(UUID hospitalId) {
        return PatientStoryboardDTO.builder().hospitalId(hospitalId).hospitalName("Clinique Ici").build();
    }

    @Test
    @DisplayName("in a section that mixes hospitals every row starts with its hospital, the printing one included")
    void aSectionThatMixesHospitalsLabelsEveryRow() throws Exception {
        ChartReviewDTO chart = ChartReviewDTO.builder().hospitalId(HERE).medications(List.of(
            medication(HERE, "Clinique Ici", "Medicine-A"),
            medication(ELSEWHERE, "Clinique Ailleurs", "Medicine-B"))).build();

        String[] out = lines(chart, printedAt(HERE), Locale.FRENCH);

        assertThat(lineOf(out, "Medicine-B")).startsWith("• Enregistré à Clinique Ailleurs · ");
        assertThat(lineOf(out, "Medicine-A")).startsWith("• Enregistré à Clinique Ici · ");
    }

    @Test
    @DisplayName("a section of the printing hospital alone is printed as before, with no hospital on the rows")
    void aSectionOfThePrintingHospitalAloneIsUnchanged() throws Exception {
        ChartReviewDTO chart = ChartReviewDTO.builder().hospitalId(HERE).medications(List.of(
            medication(HERE, "Clinique Ici", "Medicine-A"), medication(HERE, "Clinique Ici", "Medicine-C"))).build();

        String[] out = lines(chart, printedAt(HERE), Locale.FRENCH);

        assertThat(lineOf(out, "Medicine-A")).doesNotContain("Enregistré à");
        assertThat(lineOf(out, "Medicine-C")).doesNotContain("Enregistré à");
    }

    @Test
    @DisplayName("a section wholly of another hospital is labelled on every row")
    void aSectionOfAnotherHospitalAloneIsLabelled() throws Exception {
        ChartReviewDTO chart = ChartReviewDTO.builder().hospitalId(HERE).medications(List.of(
            medication(ELSEWHERE, "Clinique Ailleurs", "Medicine-B"))).build();

        assertThat(lineOf(lines(chart, printedAt(HERE), Locale.FRENCH), "Medicine-B"))
            .startsWith("• Enregistré à Clinique Ailleurs · ");
    }

    @Test
    @DisplayName("the label follows the reader's language")
    void theLabelIsTranslated() throws Exception {
        ChartReviewDTO chart = ChartReviewDTO.builder().hospitalId(HERE)
            .medications(List.of(medication(ELSEWHERE, "Clinique Ailleurs", "Medicine-B"))).build();

        assertThat(lineOf(lines(chart, printedAt(HERE), Locale.ENGLISH), "Medicine-B"))
            .startsWith("• Recorded at Clinique Ailleurs · ");
        assertThat(lineOf(lines(chart, printedAt(HERE), Locale.forLanguageTag("es")), "Medicine-B"))
            .startsWith("• Registrado en Clinique Ailleurs · ");
    }

    @Test
    @DisplayName("another hospital whose name is not on file is still said to be another hospital")
    void aForeignRowWithoutANameIsNotPrintedAsLocal() throws Exception {
        ChartReviewDTO chart = ChartReviewDTO.builder().hospitalId(HERE)
            .medications(List.of(medication(ELSEWHERE, null, "Medicine-B"))).build();

        assertThat(lineOf(lines(chart, printedAt(HERE), Locale.FRENCH), "Medicine-B"))
            .startsWith("• Enregistré dans un autre hôpital · ");
    }

    @Test
    @DisplayName("allergies, problems and directives recorded elsewhere are labelled too")
    void theSummarySectionsAreLabelled() throws Exception {
        PatientStoryboardDTO storyboard = printedAt(HERE);
        storyboard.setAllergies(List.of(PatientStoryboardDTO.AllergySummaryDTO.builder()
            .hospitalId(ELSEWHERE).hospitalName("Clinique Ailleurs").allergenDisplay("Allergen-X").build()));
        storyboard.setProblems(List.of(PatientStoryboardDTO.ProblemSummaryDTO.builder()
            .hospitalId(HERE).hospitalName("Clinique Ici").problemDisplay("Problem-Y").build()));
        storyboard.setCodeStatus(PatientStoryboardDTO.CodeStatusDTO.builder().directives(List.of(
            PatientStoryboardDTO.DirectiveSummaryDTO.builder().hospitalId(ELSEWHERE).hospitalName("Clinique Ailleurs")
                .description("Directive-Z").build())).build());

        String[] out = lines(ChartReviewDTO.builder().hospitalId(HERE).build(), storyboard, Locale.FRENCH);

        assertThat(lineOf(out, "Allergen-X")).startsWith("• Enregistré à Clinique Ailleurs · ");
        assertThat(lineOf(out, "Directive-Z")).startsWith("• Enregistré à Clinique Ailleurs · ");
        assertThat(lineOf(out, "Problem-Y")).doesNotContain("Enregistré à");
    }
}

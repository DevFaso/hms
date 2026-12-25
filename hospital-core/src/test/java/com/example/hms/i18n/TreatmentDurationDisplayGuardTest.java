package com.example.hms.i18n;

import com.example.hms.service.support.TreatmentDurations;
import com.example.hms.validation.TreatmentDurationUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.RegexPatternTypeFilter;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA R108-03 guard, server half: a prescription's treatment duration reaches a reader with its unit, in the
 * reader's language ({@link TreatmentDurations#label}), and a new order cannot be written as a bare count.
 *
 * <ul>
 *   <li>Every read of {@code getDuration()} in production code goes through {@code TreatmentDurations.label(} or
 *       is in {@link #RAW_TEXT_ALLOWED}, with why the stored text is right there (a digest, a parser, a field the
 *       portal formats itself). A new PDF line, summary or message that prints the raw text fails here.</li>
 *   <li>Every request DTO field named {@code duration} carries {@link TreatmentDurationUnit}.</li>
 * </ul>
 * The portal half is {@code hospital-portal/scripts/check-treatment-duration.mjs}.
 */
@ExtendWith(EnglishMessageBundles.class)
class TreatmentDurationDisplayGuardTest {

    private static final Pattern READ = Pattern.compile("\\bgetDuration\\(\\)");

    /** file name -> (a snippet of the line -> why the raw text is right). */
    private static final Map<String, Map<String, String>> RAW_TEXT_ALLOWED = Map.ofEntries(
        Map.entry("ParacetamolFactsReader.java", Map.of(
            "rx.getDuration()", "parses the course's end for the CDS rule; nothing is shown")),
        Map.entry("MedicationRequestFhirMapper.java", Map.of(
            "src.getDuration()", "the FHIR Dosage narrative carries the order's own wording to other systems")),
        Map.entry("CurrentAllergyRecheck.java", Map.of(
            "rx.getDuration());", "an input of the review token's digest, never text a reader sees")),
        Map.entry("PatientServiceImpl.java", Map.of(
            "putIfNotNull(metadata, \"duration\"", "a data field of the timeline entry; the portal shows none")),
        Map.entry("ChartReviewServiceImpl.java", Map.of(
            ".duration(p.getDuration())", "the chart review DTO's data: the portal parses it (active medications) "
                + "and shows it through its treatmentDuration pipe")),
        Map.entry("MedicationHistoryServiceImpl.java", Map.of(
            "calculateEndDate(startDate, rx.getDuration())", "parses the course's end date",
            ".duration(rx.getDuration())", "the timeline entry keeps the order's authored text (pinned by "
                + "MedicationHistoryServiceImplTest); no portal screen shows it")),
        Map.entry("PrescriptionServiceImpl.java", Map.of(
            "String.valueOf(prescription.getDuration())", "an input of the signature digest",
            "textDiffers(request.getDuration(), existing.getDuration())", "compares the edit with the order",
            "isUnitless(request.getDuration())", "the edit's unit check (QA R108-03)")),
        Map.entry("PrescribedQuantityEstimate.java", Map.of(
            "days(prescription.getDuration())", "parses the course length for the quantity estimate")),
        Map.entry("PharmacyRefillReminderScheduler.java", Map.of(
            "parseDurationDays(d.getPrescription().getDuration())", "parses the course length for the reminder")),
        Map.entry("MedicationCourseStatus.java", Map.of(
            "String duration = prescription.getDuration();", "parses the course's end date")),
        Map.entry("RenewalSafetyChecks.java", Map.of(
            ".duration(order.getDuration())", "the renewal card DTO's data (QA R117 RT-K): the portal shows it "
                + "through its treatmentDuration pipe")),
        Map.entry("PatientSafeView.java", Map.of(
            ".duration(source.getDuration())", "the prescription DTO's data, copied onto the patient's copy: the portal "
                + "and the apps show it through their own duration labels")),
        Map.entry("PrescriptionMapper.java", Map.of(
            ".duration(p.getDuration())", "the prescription DTO's data: the portal shows it through its pipe",
            "e.setDuration(dto.getDuration())", "request to entity",
            "target.setDuration(dto.getDuration())", "request to entity")));

    @Test
    void everyReadOfAPrescriptionDurationIsLabelledOrAllowed() throws IOException {
        Path root = Path.of("src/main/java");
        List<String> violations = new ArrayList<>();
        List<String> used = new ArrayList<>();
        try (var files = Files.walk(root)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String name = file.getFileName().toString();
                List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
                for (int i = 0; i < lines.size(); i++) {
                    String line = lines.get(i);
                    Matcher m = READ.matcher(line);
                    while (m.find()) {
                        String before = line.substring(0, m.start());
                        if (before.contains("TreatmentDurations.label(")) {
                            continue;
                        }
                        String allowed = RAW_TEXT_ALLOWED.getOrDefault(name, Map.of()).keySet().stream()
                            .filter(line::contains).findFirst().orElse(null);
                        if (allowed != null) {
                            used.add(name + "|" + allowed);
                            continue;
                        }
                        violations.add(root.relativize(file) + ":" + (i + 1) + ": " + line.strip());
                    }
                }
            }
        }
        assertThat(violations)
            .as("QA R108-03: show a treatment duration through TreatmentDurations.label(text, locale), "
                + "or add the read to RAW_TEXT_ALLOWED with why the raw text is right there")
            .isEmpty();
        List<String> stale = new ArrayList<>();
        RAW_TEXT_ALLOWED.forEach((file, entries) -> entries.keySet().stream()
            .filter(snippet -> !used.contains(file + "|" + snippet))
            .forEach(snippet -> stale.add(file + "|" + snippet)));
        assertThat(stale).as("RAW_TEXT_ALLOWED entries no read uses any more").isEmpty();
    }

    @Test
    void everyRequestDurationFieldStatesItsUnit() throws ClassNotFoundException {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new RegexPatternTypeFilter(Pattern.compile(".*Request(DTO)?$")));
        List<String> missing = new ArrayList<>();
        int checked = 0;
        for (var bean : scanner.findCandidateComponents("com.example.hms.payload")) {
            for (Field field : Class.forName(bean.getBeanClassName()).getDeclaredFields()) {
                if (field.getName().equals("duration") && field.getType() == String.class) {
                    checked++;
                    if (!field.isAnnotationPresent(TreatmentDurationUnit.class)) {
                        missing.add(bean.getBeanClassName() + "#duration");
                    }
                }
            }
        }
        assertThat(checked).as("the scan reaches PrescriptionRequestDTO").isPositive();
        assertThat(missing).as("QA R108-03: a request's treatment duration carries @TreatmentDurationUnit").isEmpty();
    }

    @Test
    void theLabelShowsTheUnitInTheReadersLanguage() {
        assertThat(TreatmentDurations.label("3 days", Locale.FRENCH)).isEqualTo("3 jours");
        assertThat(TreatmentDurations.label("1 day", Locale.FRENCH)).isEqualTo("1 jour");
        assertThat(TreatmentDurations.label("2 semaines", Locale.ENGLISH)).isEqualTo("2 weeks");
        assertThat(TreatmentDurations.label("1 mes", Locale.ENGLISH)).isEqualTo("1 month");
        assertThat(TreatmentDurations.label("10 j", Locale.forLanguageTag("es"))).isEqualTo("10 días");
        assertThat(TreatmentDurations.label("6 Mois", Locale.forLanguageTag("es"))).isEqualTo("6 meses");
        assertThat(TreatmentDurations.label("48 h", Locale.FRENCH)).isEqualTo("48 heures");
        assertThat(TreatmentDurations.label("1 año", Locale.FRENCH)).isEqualTo("1 an");
        // The defect: a bare count is never shown alone, and its unit is never guessed.
        assertThat(TreatmentDurations.label("3", Locale.FRENCH)).isEqualTo("3 (unité non précisée)");
        assertThat(TreatmentDurations.label("3", Locale.ENGLISH)).isEqualTo("3 (unit not specified)");
        // The prescriber's own wording is shown as written.
        assertThat(TreatmentDurations.label("en continu", Locale.ENGLISH)).isEqualTo("en continu");
        assertThat(TreatmentDurations.label("  ", Locale.ENGLISH)).isNull();
        assertThat(TreatmentDurations.label(null, Locale.ENGLISH)).isNull();
    }

    @Test
    void onlyABareCountLacksItsUnit() {
        assertThat(TreatmentDurations.isUnitless("3")).isTrue();
        assertThat(TreatmentDurations.isUnitless(" 2.5 ")).isTrue();
        assertThat(TreatmentDurations.isUnitless("3 jours")).isFalse();
        assertThat(TreatmentDurations.isUnitless("en continu")).isFalse();
        assertThat(TreatmentDurations.isUnitless("")).isFalse();
        assertThat(TreatmentDurations.isUnitless(null)).isFalse();
        assertThat(TreatmentDurations.isUnitless(7)).as("a JSON number in an order-set item").isTrue();
    }

    @Test
    void aNewOrderWithABareCountIsRefusedOnItsDurationField() {
        try (var factory = jakarta.validation.Validation.buildDefaultValidatorFactory()) {
            var validator = factory.getValidator();
            var request = new com.example.hms.payload.dto.PrescriptionRequestDTO();
            request.setDuration("3");
            assertThat(validator.validate(request, com.example.hms.validation.OnCreate.class))
                .extracting(v -> v.getPropertyPath().toString()).contains("duration");
            request.setDuration("3 jours");
            assertThat(validator.validate(request, com.example.hms.validation.OnCreate.class))
                .extracting(v -> v.getPropertyPath().toString()).doesNotContain("duration");
        }
    }
}

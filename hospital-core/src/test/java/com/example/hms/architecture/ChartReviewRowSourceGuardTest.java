package com.example.hms.architecture;

import com.example.hms.payload.dto.chartreview.ChartReviewDTO;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA R116-P5-02 (class): at hospital B the chart review listed hospital A's visits, notes,
 * medications and imaging with no hospital, so a TKG visit and a TNM visit read the same. Every
 * row of the chart review names the hospital it was recorded at, and every place that builds a
 * row fills it in.
 */
class ChartReviewRowSourceGuardTest {

    /** The containers and the sub-rows that inherit their parent's hospital. */
    private static final Set<String> NOT_ROWS = Set.of("Totals", "TimelineRefs", "NoteAddendumEntryDTO",
        "ImagingReportEntryDTO");

    private static final Path MAIN = Path.of("src/main/java/com/example/hms");

    @Test
    void everyChartReviewRowCarriesItsSourceHospital() throws Exception {
        List<String> missing = new ArrayList<>();
        int rows = 0;
        for (Class<?> nested : ChartReviewDTO.class.getDeclaredClasses()) {
            if (nested.isEnum() || NOT_ROWS.contains(nested.getSimpleName())) {
                continue;
            }
            rows++;
            if (!declares(nested, "hospitalId", UUID.class) || !declares(nested, "hospitalName", String.class)) {
                missing.add(nested.getSimpleName());
            }
        }
        assertThat(rows).as("the row classes were found").isGreaterThanOrEqualTo(7);
        assertThat(missing).as("chart-review rows without hospitalId/hospitalName").isEmpty();
    }

    @Test
    void everyRowBuilderFillsTheHospitalName() throws Exception {
        List<String> offenders = new ArrayList<>();
        int builders = 0;
        try (var files = Files.walk(MAIN)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String text = com.example.hms.testsupport.SourceScan.stripComments(Files.readString(file));
                for (String block : rowBuilderBlocks(text)) {
                    builders++;
                    if (!block.contains(".hospitalName(")) {
                        offenders.add(file.getFileName() + ": " + block.substring(0, Math.min(80, block.length())));
                    }
                }
            }
        }
        assertThat(builders).as("the row builders were found").isGreaterThanOrEqualTo(13);
        assertThat(offenders).as("chart-review row builders that never set hospitalName").isEmpty();
    }

    @Test
    void theScannerSeesAMissingHospital() {
        assertThat(rowBuilderBlocks("EncounterEntryDTO.builder().id(x).build();")).hasSize(1)
            .allSatisfy(b -> assertThat(b).doesNotContain(".hospitalName("));
        assertThat(rowBuilderBlocks("TimelineEventDTO.builder().id(x).hospitalName(n).build();")).hasSize(1)
            .allSatisfy(b -> assertThat(b).contains(".hospitalName("));
    }

    private static final Pattern ROW_BUILDER = Pattern.compile(
        "\\b(?:EncounterEntryDTO|NoteEntryDTO|ResultEntryDTO|MedicationEntryDTO|ImagingEntryDTO|ProcedureEntryDTO"
            + "|TimelineEventDTO)\\.builder\\(\\)");

    private static List<String> rowBuilderBlocks(String source) {
        List<String> blocks = new ArrayList<>();
        Matcher m = ROW_BUILDER.matcher(source);
        while (m.find()) {
            int end = source.indexOf(".build()", m.end());
            blocks.add(source.substring(m.start(), end < 0 ? source.length() : end));
        }
        return blocks;
    }

    private static boolean declares(Class<?> type, String name, Class<?> fieldType) {
        try {
            Field field = type.getDeclaredField(name);
            return field.getType() == fieldType;
        } catch (NoSuchFieldException e) {
            return false;
        }
    }
}

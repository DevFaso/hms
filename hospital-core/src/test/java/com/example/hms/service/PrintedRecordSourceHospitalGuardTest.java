package com.example.hms.service;

import com.example.hms.payload.dto.SourceHospitalRow;
import com.example.hms.payload.dto.chartreview.ChartReviewDTO;
import com.example.hms.payload.dto.storyboard.PatientStoryboardDTO;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA J125-03 (class): the printed record listed another hospital's visits, notes, results, medicines
 * and imaging under the printing hospital's header, with no hospital on the row. The guard fills every
 * list of rows that follow the patient, in the two answers the document is written from, with one row
 * of another hospital, prints the document and looks for that hospital's name.
 *
 * <p>It fails when a row type that carries a hospital is not a {@link SourceHospitalRow}, when a list
 * of such rows is printed without the label, and when a new list of such rows is added to either
 * answer without deciding here whether the document prints it.
 */
class PrintedRecordSourceHospitalGuardTest {

    /** Lists the document does not print: the timeline repeats the six sections, row for row. */
    private static final Set<String> NOT_PRINTED = Set.of(
        "chart.timeline", "chart.timelineRefs.encounters", "chart.timelineRefs.notes", "chart.timelineRefs.imaging");

    private static final UUID READER = UUID.randomUUID();
    private static final UUID OTHER = UUID.randomUUID();

    @Test
    void everyRowTypeThatCarriesAHospitalIsASourceHospitalRow() {
        List<String> offenders = new ArrayList<>();
        int rows = 0;
        for (Class<?> root : List.of(ChartReviewDTO.class, PatientStoryboardDTO.class)) {
            for (Class<?> nested : root.getDeclaredClasses()) {
                // Lombok's builder of the answer itself repeats its fields: it is not a row.
                if (nested.getSimpleName().endsWith("Builder") || !declares(nested, "hospitalId")) continue;
                rows++;
                if (!SourceHospitalRow.class.isAssignableFrom(nested)) offenders.add(nested.getSimpleName());
            }
        }
        assertThat(rows).as("the row types were found").isGreaterThanOrEqualTo(10);
        assertThat(offenders).as("row types with a hospital that the printed record cannot label").isEmpty();
    }

    @Test
    void everyPrintedListOfRowsFromAnotherHospitalNamesThatHospital() throws Exception {
        Filled filled = fill();
        assertThat(filled.lists).as("the lists of rows that follow the patient were found")
            .contains("chart.encounters", "chart.notes", "chart.results", "chart.medications", "chart.imaging",
                "chart.procedures", "storyboard.allergies", "storyboard.problems", "storyboard.codeStatus.directives");

        assertThat(unlabelled(filled, READER))
            .as("lists the record prints without the hospital of a row recorded elsewhere, or new lists this "
                + "guard has not been told about (label them in the document, or add them to NOT_PRINTED)")
            .isEmpty();
    }

    @Test
    void theGuardSeesAListPrintedWithoutItsHospital() throws Exception {
        Filled filled = fill();
        // Printed "at" the rows' own hospital, no row is labelled: every printed list is reported.
        Set<String> printed = new TreeSet<>(filled.lists);
        printed.removeAll(NOT_PRINTED);
        assertThat(unlabelled(filled, OTHER)).containsExactlyElementsOf(printed);
    }

    @Test
    void theDocumentIsWrittenFromTheTwoAnswersThisGuardFills() {
        // A new source of rows for the document is a new parameter here: extend the guard with it.
        Method widest = Arrays.stream(PatientRecordPdfService.class.getDeclaredMethods())
            .filter(m -> m.getName().equals("write") && Modifier.isStatic(m.getModifiers()))
            .max(Comparator.comparingInt(Method::getParameterCount)).orElseThrow();
        assertThat(widest.getParameterTypes()).containsExactly(PatientStoryboardDTO.class, ChartReviewDTO.class,
            String.class, PdfLabels.class, boolean.class, String.class);
    }

    // ------------------------------------------------------------------ support

    private record Filled(PatientStoryboardDTO storyboard, ChartReviewDTO chart, Set<String> lists) {
    }

    private static Filled fill() throws Exception {
        Set<String> lists = new TreeSet<>();
        PatientStoryboardDTO storyboard = new PatientStoryboardDTO();
        ChartReviewDTO chart = new ChartReviewDTO();
        fillLists(storyboard, "storyboard", lists);
        fillLists(chart, "chart", lists);
        return new Filled(storyboard, chart, lists);
    }

    /** The lists whose other-hospital row the printed document does not name, printed at {@code reader}. */
    private static Set<String> unlabelled(Filled filled, UUID reader) throws Exception {
        filled.storyboard.setHospitalId(reader);
        filled.chart.setHospitalId(reader);
        PdfLabels labels = PdfLabels.of(com.example.hms.i18n.TestMessageSources.bundles(), Locale.FRENCH);
        String text;
        try (PDDocument doc = PDDocument.load(
                PatientRecordPdfService.write(filled.storyboard, filled.chart, null, labels))) {
            text = new PDFTextStripper().getText(doc);
        }
        Set<String> missing = new TreeSet<>();
        for (String list : filled.lists) {
            boolean named = text.contains("Enregistré à " + hospitalNameOf(list));
            if (!named && !NOT_PRINTED.contains(list)) missing.add(list);
        }
        return missing;
    }

    private static String hospitalNameOf(String list) {
        return "H_" + list.replace('.', '_');
    }

    /**
     * Puts one row of another hospital in every {@code List} of {@link SourceHospitalRow} reachable from
     * {@code holder}, going down into the holder's own nested answer types.
     */
    private static void fillLists(Object holder, String path, Set<String> lists) throws Exception {
        Class<?> root = holder.getClass().getEnclosingClass() != null ? holder.getClass().getEnclosingClass()
            : holder.getClass();
        for (Field field : holder.getClass().getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers())) continue;
            field.setAccessible(true);
            String name = path + "." + field.getName();
            if (List.class.isAssignableFrom(field.getType())) {
                Class<?> element = (Class<?>) ((ParameterizedType) field.getGenericType()).getActualTypeArguments()[0];
                if (SourceHospitalRow.class.isAssignableFrom(element)) {
                    field.set(holder, List.of(rowOf(element, hospitalNameOf(name))));
                    lists.add(name);
                }
            } else if (field.getType().getEnclosingClass() == root && !field.getType().isEnum()) {
                Object child = field.getType().getDeclaredConstructor().newInstance();
                fillLists(child, name, lists);
                fillStrings(child);
                field.set(holder, child);
            }
        }
    }

    private static Object rowOf(Class<?> type, String hospitalName) throws Exception {
        Object row = type.getDeclaredConstructor().newInstance();
        fillStrings(row);
        setField(row, "hospitalId", OTHER);
        setField(row, "hospitalName", hospitalName);
        return row;
    }

    /** Some text in every text field, so the row is never printed as nothing. */
    private static void fillStrings(Object target) throws Exception {
        for (Field field : target.getClass().getDeclaredFields()) {
            if (field.getType() == String.class && !Modifier.isStatic(field.getModifiers())) {
                field.setAccessible(true);
                field.set(target, "x");
            }
        }
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static boolean declares(Class<?> type, String name) {
        try {
            type.getDeclaredField(name);
            return true;
        } catch (NoSuchFieldException e) {
            return false;
        }
    }
}

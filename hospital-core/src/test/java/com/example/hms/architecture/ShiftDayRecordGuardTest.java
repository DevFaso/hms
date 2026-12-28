package com.example.hms.architecture;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.hms.repository.StaffShiftRepository;
import com.example.hms.testsupport.SourceScan;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.Modifying;

/**
 * Planning a shift on a day its hospital has not entered writes that day's working hours. That record belongs to
 * the day's shifts: cancelling the shift left it behind, and the day stayed held to the hours of a shift no
 * longer on the rota (a cancelled night still refused daytime bookings), with nothing able to remove it.
 *
 * <p>Kept true for the whole class: every method that writes a shift (saves one, cancels some in one statement,
 * sets a status) brings the day record in line in the same method, and only the rota's own record is ever
 * marked as written for a shift, so a day the hospital entered is never changed by one.
 */
@DisplayName("Every write that ends or changes a shift brings the day record the rota wrote in line")
class ShiftDayRecordGuardTest {

    private static final Path MAIN = Paths.get("src/main/java/com/example/hms");
    private static final Path MIGRATIONS = Paths.get("src/main/resources/db/migration");

    private static final Pattern SHIFT_REPOSITORY_FIELD = Pattern.compile("StaffShiftRepository\\s+(\\w+)\\s*[;,)=]");
    private static final Pattern SETS_A_SHIFT_STATUS = Pattern.compile("\\.setStatus\\(\\s*(?:[\\w.]+\\.)?StaffShiftStatus\\.");
    private static final Pattern METHOD = Pattern.compile("\\b(\\w+)\\s*\\(");
    private static final Set<String> NOT_A_METHOD =
        Set.of("if", "for", "while", "switch", "catch", "synchronized", "try", "return", "new");
    private static final List<String> RECONCILES = List.of("reconcileDayRecord(", "ShiftDayRecord.reconcile(");

    @Test
    void everyMethodThatWritesAShiftReconcilesTheDayRecord() throws IOException {
        // Every statement of the shift repository that changes rows by itself is a write too.
        List<String> bulk = new ArrayList<>();
        for (Method method : StaffShiftRepository.class.getDeclaredMethods()) {
            if (method.isAnnotationPresent(Modifying.class)) {
                bulk.add(method.getName());
            }
        }
        assertThat(bulk).contains("cancelUpcomingScheduled");

        List<String> silent = new ArrayList<>();
        Set<String> writers = new TreeSet<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                String code = SourceScan.stripComments(read(file));
                List<Pattern> sinks = new ArrayList<>();
                sinks.add(SETS_A_SHIFT_STATUS);
                sinks.add(Pattern.compile("\\.(?:" + String.join("|", bulk) + ")\\("));
                Matcher field = SHIFT_REPOSITORY_FIELD.matcher(code);
                while (field.find()) {
                    sinks.add(Pattern.compile("\\b" + Pattern.quote(field.group(1))
                        + "\\.(?:save\\w*|delete\\w*)\\("));
                }
                for (Pattern sink : sinks) {
                    Matcher write = sink.matcher(code);
                    while (write.find()) {
                        String[] method = enclosingMethod(code, write.start());
                        String where = file.getFileName() + "#" + method[0];
                        writers.add(where);
                        if (RECONCILES.stream().noneMatch(method[1]::contains)) {
                            silent.add(where + " (line " + SourceScan.lineOf(code, write.start()) + ")");
                        }
                    }
                }
            }
        }
        assertThat(silent)
            .as("a method that saves, cancels or changes a shift calls ShiftDayRecord.reconcile for the days it "
                + "touched, so the hours the rota wrote for a day follow the shifts left on it" + SourceScan.MANDATE)
            .isEmpty();
        // The scan sees the writes it exists for: creation, edit, status change, a leave's and a deactivation's.
        assertThat(writers).contains(
            "StaffSchedulingServiceImpl.java#persistShift",
            "StaffSchedulingServiceImpl.java#updateShift",
            "StaffSchedulingServiceImpl.java#updateShiftStatus",
            "StaffSchedulingServiceImpl.java#cancelOverlappingShiftsForLeave",
            "StaffDeactivationEffects.java#handOverLocked");
    }

    @Test
    void anEditReconcilesTheDayTheShiftLeavesAndTheDayItJoins() {
        String scheduling = SourceScan.stripComments(read(MAIN.resolve("service/StaffSchedulingServiceImpl.java")));
        assertThat(SourceScan.methodBody(scheduling, "updateShift")).contains(
            "reconcileDayRecord(staffBefore, hospital.getId(), dateBefore)",
            "reconcileDayRecord(staff.getId(), hospital.getId(), dto.shiftDate())");
    }

    @Test
    void onlyTheRecordTheRotaWritesIsMarkedAndOnlyAMarkedRecordIsChanged() throws IOException {
        List<String> marking = new ArrayList<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                String code = SourceScan.stripComments(read(file));
                Matcher mark = Pattern.compile("(?i)\\bwrittenForShift\\(").matcher(code);
                while (mark.find()) {
                    marking.add(file.getFileName() + "#" + enclosingMethod(code, mark.start())[0]);
                }
                assertThat(code).as(file + ": the marker is never set after the record is written")
                    .doesNotContain("setWrittenForShift(");
            }
        }
        assertThat(marking)
            .as("a day the hospital enters (StaffAvailabilityMapper) is never marked as written for a shift")
            .containsExactly("StaffSchedulingServiceImpl.java#provisionAvailabilityForShift");

        String reconciler = SourceScan.stripComments(read(MAIN.resolve("service/support/ShiftDayRecord.java")));
        String body = SourceScan.methodBody(reconciler, "reconcile");
        assertThat(body).contains("isWrittenForShift()");
        assertThat(body.indexOf("isWrittenForShift()"))
            .as("a day the hospital entered is left before anything is removed or changed")
            .isLessThan(body.indexOf("days.delete("))
            .isLessThan(body.indexOf("days.save("));
        // The morning after a night is answered from the shifts when the rota wrote the day before.
        String availability = SourceScan.stripComments(read(MAIN.resolve("service/StaffAvailabilityServiceImpl.java")));
        assertThat(SourceScan.methodBody(availability, "insideTheNightBefore"))
            .contains("before.isWrittenForShift()", "ShiftDayRecord.nightReaches(");
        // A shift is not held to the hours the rota wrote for another shift of the day.
        String scheduling = SourceScan.stripComments(read(MAIN.resolve("service/StaffSchedulingServiceImpl.java")));
        assertThat(SourceScan.methodBody(scheduling, "ensureAvailabilityCoversShift"))
            .contains("entered.isPresent() && !entered.get().isWrittenForShift()");
    }

    @Test
    void theMarkerIsInTheDatabaseAndNoExistingRowIsMarkedOrRemoved() {
        String sql = read(MIGRATIONS.resolve("V792__staff_availability_written_for_shift.sql"));
        assertThat(sql).contains("ADD COLUMN IF NOT EXISTS written_for_shift BOOLEAN NOT NULL DEFAULT FALSE");
        // Review of #1872 (Rex): no existing row is marked and none removed. Nothing stored tells a record the
        // rota wrote from hours the hospital entered and then planned a shift on; one wrongly marked would be
        // removed with its shift. The statements of the file (comments apart) only add the column.
        String statements = sql.replaceAll("(?m)^\\s*--.*$", "").toUpperCase(Locale.ROOT);
        assertThat(statements).doesNotContain("UPDATE ", "DELETE ", "INSERT ", "TRUE");
        // And registered as a changeSet of the changelog itself, not as text inside one of its comments.
        org.w3c.dom.NodeList files;
        try {
            javax.xml.parsers.DocumentBuilderFactory factory = javax.xml.parsers.DocumentBuilderFactory.newInstance();
            factory.setAttribute(javax.xml.XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(javax.xml.XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            files = factory.newDocumentBuilder()
                .parse(MIGRATIONS.resolve("changelog.xml").toFile()).getElementsByTagName("sqlFile");
        } catch (Exception e) {
            throw new IllegalStateException("changelog.xml does not parse", e);
        }
        List<String> registered = new ArrayList<>();
        for (int i = 0; i < files.getLength(); i++) {
            registered.add(((org.w3c.dom.Element) files.item(i)).getAttribute("path"));
        }
        assertThat(registered).contains("V792__staff_availability_written_for_shift.sql");
    }

    /** The name and body of the innermost method whose body holds {@code index}. */
    private static String[] enclosingMethod(String code, int index) {
        String[] innermost = {"(no method)", ""};
        Matcher declared = METHOD.matcher(code);
        while (declared.find() && declared.start() < index) {
            if (NOT_A_METHOD.contains(declared.group(1))) {
                continue;
            }
            int close = SourceScan.closingParen(code, declared.end() - 1);
            int brace = SourceScan.indexOfOutsideLiterals(code, '{', close);
            int semicolon = SourceScan.indexOfOutsideLiterals(code, ';', close);
            if (brace < 0 || (semicolon >= 0 && semicolon < brace) || !code.substring(close + 1, brace).isBlank()
                && !code.substring(close + 1, brace).trim().startsWith("throws")) {
                continue;
            }
            int end = SourceScan.closingBrace(code, brace);
            if (brace < index && index < end) {
                innermost = new String[] {declared.group(1), code.substring(brace, end + 1)};
            }
        }
        return innermost;
    }

    private static String read(Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}

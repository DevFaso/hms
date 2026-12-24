package com.example.hms.architecture;

import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Review of #1807. The class this guards: an entity that asks, on every update, whether the staff record on it is still
 * of its hospital. A record can be moved to another one, and each later update of what it did was a 500. Such an entity
 * extends {@code WorkOfStaff}, which accepts the record the row was read with.
 */
@DisplayName("Work of a staff record since moved can still be updated (#1807)")
class WorkOfStaffGuardTest {

    private static final Path MODEL = Path.of("src/main/java/com/example/hms/model");
    private static final Pattern STAFF_HOSPITAL = Pattern.compile("(?i)\\b\\w*staff\\.getHospital\\(\\)\\.getId\\(\\)");

    /** The record's own planning, not care given: a follow-up decides what a move does to it. Shrink only. */
    private static final Set<String> PLANNING = Set.of("StaffAvailability.java", "StaffLeaveRequest.java",
        "StaffShift.java");

    @Test
    @DisplayName("an entity that compares a staff record's hospital with its own does it through WorkOfStaff")
    void theComparisonIsMadeInOnePlace() throws IOException {
        Set<String> found = new TreeSet<>();
        int through = 0;
        try (Stream<Path> files = Files.walk(MODEL)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                String code = SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8));
                if (code.contains("extends WorkOfStaff")) {
                    through++;
                    assertThat(code).as("%s", file.getFileName()).contains("doneByStaffOf(");
                }
                if (code.contains("@PreUpdate") && STAFF_HOSPITAL.matcher(code).find()) {
                    found.add(file.getFileName().toString());
                }
            }
        }
        assertThat(found).as("extend WorkOfStaff and ask doneByStaffOf(hospital)" + SourceScan.MANDATE)
            .isEqualTo(new TreeSet<>(PLANNING));
        assertThat(through).isEqualTo(5);
    }
}

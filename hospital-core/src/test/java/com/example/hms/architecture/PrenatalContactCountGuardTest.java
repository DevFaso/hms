package com.example.hms.architecture;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA r125 I-02: the prenatal calendar read « 0 contact, next: 1 » for a woman seen the same week as a walk-in,
 * because the count read completed appointments only. The count is made in one place
 * ({@code PrenatalContacts}), from the appointments AND the visits held; whoever fills the calendar's count goes
 * through it, so a second count from appointments alone cannot come back.
 */
@DisplayName("QA r125 I-02: the antenatal contacts held are counted in one place, visits included")
class PrenatalContactCountGuardTest {

    private static final Path MAIN = Paths.get("src/main/java/com/example/hms");

    private static String read(Path file) throws IOException {
        return Files.readString(file, StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    @Test
    @DisplayName("every answer that states the contacts held takes the count from PrenatalContacts")
    void theCountComesFromOnePlace() throws IOException {
        Set<String> fillers = new TreeSet<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String source = read(file);
                if (source.contains(".completedContacts(") || source.contains("setCompletedContacts(")) {
                    fillers.add(file.getFileName().toString());
                    assertThat(source).as(file.getFileName() + " states the antenatal contacts held without "
                        + "PrenatalContacts.held: a walk-in visit would be missed again").contains("PrenatalContacts.held(");
                }
            }
        }
        assertThat(fillers).containsExactly("PrenatalSchedulingServiceImpl.java");
    }

    @Test
    @DisplayName("the count reads the appointments and the visits held, and the calendar hands it both")
    void theCountReadsVisitsToo() throws IOException {
        String counter = read(MAIN.resolve("service/PrenatalContacts.java"));
        assertThat(counter).contains("List<Appointment> appointments, List<Encounter> visits");
        assertThat(counter).contains("EncounterStatus.COMPLETED").contains("AppointmentStatus.COMPLETED");

        String calendar = read(MAIN.resolve("service/PrenatalSchedulingServiceImpl.java"));
        assertThat(calendar).contains("encounterRepository.findHeldVisitsSince(");
        assertThat(calendar).as("no second count from the appointments' status")
            .doesNotContain("appt.getStatus() == AppointmentStatus.COMPLETED");
    }
}

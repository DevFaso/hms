package com.example.hms.architecture;

import com.example.hms.enums.EncounterStatus;
import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA r117 guard: who is waiting is read from {@link EncounterStatus#WAITING_FOR_CARE}, one set for every screen.
 *
 * <p>The doctor's « waiting &gt; 30 min » tile counted the visits IN_PROGRESS, the patients already being seen, and
 * read 0 above three rows waiting for hours; the reception board counted the wait of a booked visit on ARRIVED alone,
 * so the same visit in triage read 0 while a walk-in in triage did not. Each site had picked its own statuses.
 *
 * <ul>
 *   <li>The set is exactly the statuses the reception board shows as arrived and not yet seen.</li>
 *   <li>In a class that measures a wait ({@code EncounterWait}), a status compared by hand against one of the waiting
 *   statuses fails: ask {@code isWaitingForCare()}.</li>
 *   <li>A wait threshold applied to the visits read as IN_PROGRESS fails.</li>
 * </ul>
 *
 * <p><b>What this scan does not see.</b> It reads only the classes that call {@code EncounterWait.minutes(}, and in
 * them only a status compared with {@code ==}, {@code !=} or {@code .equals(} to a qualified
 * {@code EncounterStatus.X}. A hand-made {@code EnumSet.of(ARRIVED, …)} or {@code List.of(…)}, a {@code switch} on
 * the status, a statically imported constant, and a wait gated in another class than the one that measures it all
 * pass. Those are for review; the behaviour tests of the tile and of the reception board are the proof.
 */
@DisplayName("Who is waiting is one set: arrived, in triage, waiting for the doctor")
class WaitingStatusGuardTest {

    private static final Path MAIN = Paths.get("src/main/java/com/example/hms");

    /** {@code == EncounterStatus.ARRIVED}, {@code != EncounterStatus.TRIAGE}, {@code EncounterStatus.X.equals(}. */
    private static final Pattern HAND_PICKED = Pattern.compile(
        "(?:[=!]=\\s*EncounterStatus\\.(?:ARRIVED|TRIAGE|WAITING_FOR_PHYSICIAN)\\b)"
            + "|(?:EncounterStatus\\.(?:ARRIVED|TRIAGE|WAITING_FOR_PHYSICIAN)\\s*(?:[=!]=|\\.equals\\())");

    /** A statement that reads the IN_PROGRESS visits. */
    private static final Pattern IN_PROGRESS_READ = Pattern.compile(
        "=\\s*[^;]*?\\bfindBy\\w*Status\\w*\\([^;]*?EncounterStatus\\.IN_PROGRESS[^;]*;");

    @Test
    @DisplayName("the waiting set is the three statuses before the consultation starts")
    void theSetIsArrivedTriageWaitingForTheDoctor() {
        assertThat(EncounterStatus.WAITING_FOR_CARE).containsExactlyInAnyOrder(
            EncounterStatus.ARRIVED, EncounterStatus.TRIAGE, EncounterStatus.WAITING_FOR_PHYSICIAN);
        for (EncounterStatus status : EnumSet.allOf(EncounterStatus.class)) {
            assertThat(status.isWaitingForCare() && status.isClosed())
                .as("%s cannot be both waiting and closed", status).isFalse();
        }
    }

    @Test
    @DisplayName("no class that measures a wait picks the waiting statuses by hand or thresholds the IN_PROGRESS visits")
    void noHandPickedWaitingStatus() throws IOException {
        List<String> offenders = new ArrayList<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String source = SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8));
                offenders.addAll(offenders(MAIN.relativize(file).toString().replace('\\', '/'), source));
            }
        }
        assertThat(offenders)
            .as("a wait gated on hand-picked statuses, or a long-wait figure over the visits IN_PROGRESS (QA r117: "
                + "read EncounterStatus.WAITING_FOR_CARE / isWaitingForCare())" + SourceScan.MANDATE)
            .isEmpty();
    }

    @Test
    @DisplayName("the scan catches the r117 shapes and accepts the fixed ones")
    void catchesTheOldShapes() {
        String tile = """
            class X {
                long a() {
                    List<Encounter> active = repo.findByStaff_IdAndStatus(staffId, EncounterStatus.IN_PROGRESS);
                    return active.stream()
                        .filter(e -> EncounterWait.minutes(e, now) > LONG_WAIT_THRESHOLD_MINUTES).count();
                }
            }
            """;
        assertThat(offenders("X.java", tile)).hasSize(1);
        String board = """
            class X {
                int a(Encounter e) {
                    if (e != null && e.getStatus() == EncounterStatus.ARRIVED) {
                        return (int) EncounterWait.minutes(e, now);
                    }
                    return 0;
                }
            }
            """;
        assertThat(offenders("X.java", board)).hasSize(1);
        String fixed = """
            class X {
                long a() {
                    return repo.findByStaff_IdAndStatusIn(staffId, hospitalId, EncounterStatus.WAITING_FOR_CARE).stream()
                        .filter(e -> EncounterWait.minutes(e, now) > LONG_WAIT_THRESHOLD_MINUTES).count();
                }
                int b(Encounter e) {
                    return e.getStatus().isWaitingForCare() ? (int) EncounterWait.minutes(e, now) : 0;
                }
                List<Encounter> roomed() {
                    List<Encounter> active = repo.findByStaff_IdAndStatus(staffId, EncounterStatus.IN_PROGRESS);
                    for (Encounter e : active) { dto.waitTimeMinutes(EncounterWait.minutes(e, now)); }
                    return active;
                }
            }
            """;
        assertThat(offenders("X.java", fixed)).isEmpty();
        assertThat(offenders("Y.java", "class Y { boolean a(Encounter e) { return e.getStatus() == EncounterStatus.ARRIVED; } }"))
            .as("a class that measures no wait is not this guard's business").isEmpty();
    }

    static List<String> offenders(String file, String source) {
        List<String> out = new ArrayList<>();
        if (!source.contains("EncounterWait.minutes(")) {
            return out;
        }
        Matcher picked = HAND_PICKED.matcher(source);
        while (picked.find()) {
            out.add(file + ":" + SourceScan.lineOf(source, picked.start()) + " waiting status picked by hand");
        }
        // The IN_PROGRESS visits put through a wait threshold: the read, then `EncounterWait.minutes(…) >` in the
        // statement that follows it.
        Matcher read = IN_PROGRESS_READ.matcher(source);
        while (read.find()) {
            int nextEnd = source.indexOf(';', read.end());
            String next = nextEnd < 0 ? source.substring(read.end()) : source.substring(read.end(), nextEnd);
            if (Pattern.compile("EncounterWait\\.minutes\\([^;]*?\\)\\s*>").matcher(next).find()) {
                out.add(file + ":" + SourceScan.lineOf(source, read.start()) + " long wait counted over IN_PROGRESS");
            }
        }
        return out;
    }
}

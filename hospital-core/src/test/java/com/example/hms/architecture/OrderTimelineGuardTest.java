package com.example.hms.architecture;

import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * R116 RT2-L5 guard. The specimen API took a collection time a minute before
 * the order (« Demandée 09:10 … Prélevée 09:09 »). Every production write of
 * a collected-at, received-at or performed-at time taken from a request is
 * either checked against its order through {@code OrderTimeline}, or listed
 * here with the reason it belongs to no order.
 */
@DisplayName("A request-supplied collected / received / performed time is checked against its order")
class OrderTimelineGuardTest {

    private static final Path MAIN = Paths.get("src/main/java/com/example/hms");

    /** A step time copied from the request onto an entity or builder. */
    private static final Pattern STEP_TIME_FROM_REQUEST = Pattern.compile(
        "(?:\\.|\\bset)(?:\\w*CollectedAt|collectedAt|\\w*ReceivedAt|receivedAt|\\w*PerformedAt|performedAt)"
            + "\\s*\\(\\s*(?:request|req|dto)\\.get");

    /** Writers whose step time is checked by a caller: the file that must call OrderTimeline. */
    private static final Map<String, String> CHECKED_BY_CALLER = Map.of(
        "mapper/ImagingReportMapper.java", "service/impl/ImagingReportServiceImpl.java");

    /**
     * Owner decision: the writers of a SAMPLE's collection time, which accept one before the order with a reason
     * they store. Everything else that happens to an order (an imaging study) is refused before it, whatever is said.
     */
    private static final Set<String> SAMPLE_WRITERS = Set.of(
        "service/LabSpecimenServiceImpl.java", "service/impl/MicroCultureServiceImpl.java");
    private static final String REFUSES = "OrderTimeline.refuseBeforeOrder(";
    private static final String ASKS_WHY = "OrderTimeline.reasonBeforeOrder(";

    /** Writers whose time belongs to no order, with the reason. */
    private static final Map<String, String> NOT_ORDER_BOUND = Map.of(
        "mapper/EncounterTreatmentMapper.java", "a treatment given in an encounter; no order precedes it",
        "service/impl/TransfusionServiceImpl.java",
        "a blood-group or crossmatch sample is often drawn before the transfusion request it serves");

    @Test
    @DisplayName("every request-supplied step time of an order goes through OrderTimeline")
    void everyOrderStepTimeIsCheckedAgainstTheOrder() throws IOException {
        List<String> unchecked = new ArrayList<>();
        int writers = 0;
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String source = SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8));
                Matcher m = STEP_TIME_FROM_REQUEST.matcher(source);
                if (!m.find()) {
                    continue;
                }
                writers++;
                String relative = MAIN.relativize(file).toString().replace('\\', '/');
                if (NOT_ORDER_BOUND.containsKey(relative)) {
                    continue;
                }
                Path checker = MAIN.resolve(CHECKED_BY_CALLER.getOrDefault(relative, relative));
                String checkerSource = SourceScan.stripComments(Files.readString(checker, StandardCharsets.UTF_8));
                if (!checkerSource.contains(SAMPLE_WRITERS.contains(relative) ? ASKS_WHY : REFUSES)) {
                    unchecked.add(relative + ":" + SourceScan.lineOf(source, m.start()));
                }
            }
        }
        assertThat(writers).as("the scan still finds the step-time writers").isGreaterThanOrEqualTo(3);
        assertThat(unchecked)
            .as("a step time taken from a request is checked with OrderTimeline.refuseBeforeOrder (a sample: "
                + "reasonBeforeOrder), or listed in NOT_ORDER_BOUND with the reason it belongs to no order")
            .isEmpty();
    }

    @Test
    @DisplayName("only a sample may precede its order, and its writers store the reason they were given")
    void onlyTheSampleWritersAcceptAReason() throws IOException {
        List<String> accepting = new ArrayList<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String source = SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8));
                if (source.contains(ASKS_WHY)) {
                    String relative = MAIN.relativize(file).toString().replace('\\', '/');
                    accepting.add(relative);
                    assertThat(source).as(relative + " checks the same time both ways").doesNotContain(REFUSES);
                    // Each accepted time is written with its reason: as many reasons stored as times asked about.
                    assertThat(count(source, "ollectedBeforeOrderReason\\((?:beforeOrderReason|kept)\\)"))
                        .as(relative + " stores the reason of every early collection")
                        .isEqualTo(count(source, "OrderTimeline\\.reasonBeforeOrder\\("));
                }
            }
        }
        assertThat(accepting).containsExactlyInAnyOrderElementsOf(SAMPLE_WRITERS);
    }

    private static long count(String source, String regex) {
        return Pattern.compile(regex).matcher(source).results().count();
    }
}

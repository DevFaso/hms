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
                if (!checkerSource.contains("OrderTimeline.refuseBeforeOrder(")) {
                    unchecked.add(relative + ":" + SourceScan.lineOf(source, m.start()));
                }
            }
        }
        assertThat(writers).as("the scan still finds the step-time writers").isGreaterThanOrEqualTo(3);
        assertThat(unchecked)
            .as("a step time taken from a request is checked with OrderTimeline.refuseBeforeOrder, or listed in "
                + "NOT_ORDER_BOUND with the reason it belongs to no order")
            .isEmpty();
    }
}

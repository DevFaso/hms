package com.example.hms.service.support;

import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA R117 RT-K: a discharge summary edited to a day before the stay's admission was saved. The class: every
 * place that writes the end of a stay somebody TYPED (the discharge day and time of a summary, the expected
 * discharge of an admission). Each one refuses an end before the start through {@link StayTimeRule}. A writer
 * that reads the end from this server's clock, or copies one already stored, is listed as such; a new writer
 * fails here until it is classified.
 *
 * <p>The actual discharge of a stay is not here: it is the entity's ({@code Admission.endNotBeforeAdmission},
 * held by {@code AdmissionCreationGuardTest} and {@code AdmissionStayTimeRuleTest}).</p>
 */
@DisplayName("A stay's typed end is never before its start (QA R117 RT-K)")
class StayEndWriterGuardTest {

    private static final Path MAIN = Path.of("src/main/java/com/example/hms");

    /** A setter or a builder call given a value (an accessor, {@code .dischargeDate()}, is not a write). */
    private static final Pattern WRITES_AN_END = Pattern.compile(
        "setDischargeDate\\(|setDischargeTime\\(|setExpectedDischargeDateTime\\("
            + "|\\.dischargeDate\\((?!\\))|\\.dischargeTime\\((?!\\))|\\.expectedDischargeDateTime\\((?!\\))");

    private enum Source {
        /** The value comes from a request: refused through the rule when it precedes the start. */
        TYPED,
        /** The value is this server's clock, or the stay's own recorded end. */
        CLOCK,
        /** The value is copied from a row that already holds it (a response, a claim line). */
        COPY
    }

    private static final Map<String, Source> WRITERS = Map.of(
        "service/DischargeSummaryServiceImpl.java", Source.TYPED,
        "service/impl/AdmissionServiceImpl.java", Source.TYPED,
        "service/AdmissionStayEncounterService.java", Source.CLOCK,
        "service/EncounterServiceImpl.java", Source.CLOCK,
        "service/billing/claim/InsurerClaimBatchService.java", Source.COPY,
        "service/support/PatientSafeView.java", Source.COPY);

    @Test
    @DisplayName("every writer of a stay's end is known, and one that takes a typed value asks the rule")
    void everyTypedEndGoesThroughTheRule() throws IOException {
        Map<String, Boolean> found = new TreeMap<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                String relative = MAIN.relativize(file).toString().replace('\\', '/');
                // The carriers of the value (entities, DTOs, mappers to a response) decide nothing.
                if (relative.startsWith("model/") || relative.startsWith("payload/") || relative.startsWith("mapper/")) {
                    continue;
                }
                String code = SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8));
                if (WRITES_AN_END.matcher(code).find()) {
                    found.put(relative, code.contains("StayTimeRule.requireEndNotBeforeStart("));
                }
            }
        }
        assertThat(found.keySet())
            .as("a class writes the end of a stay: say here where its value comes from" + SourceScan.MANDATE)
            .containsExactlyInAnyOrderElementsOf(WRITERS.keySet());
        WRITERS.forEach((file, source) -> {
            if (source == Source.TYPED) {
                assertThat(found.get(file)).as(file + " takes a typed end, so it refuses one before the start").isTrue();
            }
        });
    }

    @Test
    @DisplayName("the summary service asks the rule on creation, on edit and before the signature")
    void theSummaryIsCheckedOnEveryWrite() throws IOException {
        String service = SourceScan.stripComments(Files.readString(
            MAIN.resolve("service/DischargeSummaryServiceImpl.java"), StandardCharsets.UTF_8));
        assertThat(between(service, "public DischargeSummaryResponseDTO createDischargeSummary(",
            "public DischargeSummaryResponseDTO updateDischargeSummary("))
            .as("creation").contains("requireDischargeNotBeforeStart(encounter, request, null)");
        assertThat(between(service, "public DischargeSummaryResponseDTO updateDischargeSummary(",
            "public DischargeSummaryResponseDTO finalizeDischargeSummary("))
            .as("edit: checked before the day is written")
            .matches(body -> body.indexOf("requireDischargeNotBeforeStart(") >= 0
                && body.indexOf("requireDischargeNotBeforeStart(") < body.indexOf("existing.setDischargeDate("));
        assertThat(between(service, "public DischargeSummaryResponseDTO finalizeDischargeSummary(",
            "public DischargeSummaryResponseDTO getDischargeSummaryById("))
            .as("signature: checked before it is signed")
            .matches(body -> body.indexOf("requireSignableDischargeDay(") >= 0
                && body.indexOf("requireSignableDischargeDay(") < body.indexOf("finalizeSummary("));
    }

    private static String between(String source, String from, String to) {
        int start = source.indexOf(from);
        int end = source.indexOf(to, start + 1);
        assertThat(start).as(from).isNotNegative();
        assertThat(end).as(to).isGreaterThan(start);
        return source.substring(start, end);
    }
}

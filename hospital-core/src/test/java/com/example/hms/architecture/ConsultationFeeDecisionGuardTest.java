package com.example.hms.architecture;

import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA R97-31 (owner decision 2026-12-12): one consultation fee per episode. The class this guards: a second path that
 * puts an automatic consultation line on an invoice without asking whether the episode already has one (the stay
 * invoice of a patient admitted from a walk-in carried the consultation again).
 *
 * <p>Whether a visit gets the automatic consultation is decided in ONE place,
 * {@code service.billing.ConsultationFeeDecision#defaultConsultationDue}. Every file that creates a consultation
 * line (it marks a line as a consultation for coverage, uses the consultation's wording, or registers as the
 * consultation charge source) is listed here, and each one asks the decision before every such line.
 */
@DisplayName("Every automatic consultation fee goes through the one decision (R97-31)")
class ConsultationFeeDecisionGuardTest {

    private static final Path MAIN = Path.of("src/main/java/com/example/hms");
    private static final String DECISION_CALL = "defaultConsultationDue(";

    /** Code that makes an invoice line a consultation fee. */
    private static final Pattern CREATES_A_CONSULTATION_LINE = Pattern.compile(
        "(?:coveredAs|[.]coverageCategory|setCoverageCategory)\\(\\s*(?:[\\w.]+[.])?PriceListCategory[.]CONSULTATION\\s*\\)"
            + "|\"billing[.]checkout[.]consultation\""
            + "|BillableOrderType[.]CONSULTATION\\b"
            + "|CONSULTATION_CODE\\s*\\)");

    /** The files that create one, and why each is in order. A new file fails until it asks the decision. */
    private static final Map<String, String> PATHS = Map.of(
        "service/billing/ConsultationChargeSource.java",
        "the visit invoice's consultation source: asks the decision before the default line",
        "service/billing/VisitAlreadyBilled.java",
        "QA r126 A-01: creates no line; it takes a consultation already on a live invoice of the visit off the "
            + "checkout's lines, which the source above built after asking the decision",
        "bootstrap/DevSyntheticDataSeeder.java",
        "seed data for local development only; never runs for a real visit");

    private static final List<String> ASKS_THE_DECISION = List.of("service/billing/ConsultationChargeSource.java");

    @Test
    @DisplayName("no new path creates a consultation fee")
    void everyConsultationLineCreatorIsKnown() throws IOException {
        TreeSet<String> found = new TreeSet<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                String code = SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8));
                if (CREATES_A_CONSULTATION_LINE.matcher(code).find()) {
                    found.add(MAIN.relativize(file).toString().replace('\\', '/'));
                }
            }
        }
        assertThat(found)
            .as("files that create a consultation fee line: a new one must ask ConsultationFeeDecision"
                + ".defaultConsultationDue before the line, then be listed here with its reason")
            .containsExactlyInAnyOrderElementsOf(PATHS.keySet());
    }

    @Test
    @DisplayName("the paths that create the fee ask the decision before every consultation line")
    void everyCreatorAsksTheDecisionFirst() throws IOException {
        for (String rel : ASKS_THE_DECISION) {
            String code = SourceScan.stripComments(Files.readString(MAIN.resolve(rel), StandardCharsets.UTF_8));
            int asked = code.indexOf(DECISION_CALL);
            assertThat(asked).as(rel + " asks ConsultationFeeDecision." + DECISION_CALL + "…)").isNotNegative();
            int blockOpen = code.indexOf('{', asked);
            int blockClose = SourceScan.closingBrace(code, blockOpen);
            Matcher line = Pattern.compile(
                "coveredAs\\(\\s*(?:[\\w.]+[.])?PriceListCategory[.]CONSULTATION\\s*\\)|CONSULTATION_CODE\\s*\\)")
                .matcher(code);
            int lines = 0;
            while (line.find()) {
                lines++;
                assertThat(line.start())
                    .as(rel + ": the consultation line at line " + SourceScan.lineOf(code, line.start())
                        + " is created inside the block the decision opens")
                    .isBetween(blockOpen, blockClose);
            }
            assertThat(lines).as(rel + " creates the consultation line").isPositive();
            assertThat(code)
                .as(rel + " prices the line; it never decides on the admission itself")
                .doesNotContain("AdmissionRepository").doesNotContain("AdmissionType");
        }
    }

    @Test
    @DisplayName("the decision is the application's one bean for it, and the source is wired to it")
    void theDecisionIsWired() throws IOException {
        String decision = Files.readString(MAIN.resolve("service/billing/ConsultationFeeDecision.java"),
            StandardCharsets.UTF_8);
        assertThat(decision).contains("@Component").contains("public boolean " + DECISION_CALL)
            // The V675 link, read through the episode's one member set (#1683).
            .contains("originatingEncounterId()").contains("findByIdAndHospital_Id(");
        String source = Files.readString(MAIN.resolve("service/billing/ConsultationChargeSource.java"),
            StandardCharsets.UTF_8);
        assertThat(source).contains("private final ConsultationFeeDecision consultationFee;");
    }
}

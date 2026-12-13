package com.example.hms.architecture;

import com.example.hms.service.billing.BillableOrderType;
import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA R97-14, the class: a pharmacy fill asked the coverage for its insurer share with no category, so no plan rule
 * could read it and the plan's default rate was billed to an insurer whose plan excludes medicines, while the same
 * medicine on an invoice line was excluded. Every billable line source takes one coverage decision:
 * <ul>
 *   <li>every {@link BillableOrderType} but the visit's mixed services declares the category a plan sees it as;</li>
 *   <li>the plan arithmetic ({@code CoverageCalculator.compute}) is called from {@code InvoiceCoverageService} only,
 *       and both of its callers there fail closed on a charge with no category ({@code coveredNet});</li>
 *   <li>the pharmacy's quotes name the medicine's category, never {@code null};</li>
 *   <li>nothing outside the billing package reads a plan's rate to work a share out by itself.</li>
 * </ul>
 */
@DisplayName("QA R97-14: one coverage decision path for every billable line source")
class CoverageDecisionPathGuardTest {

    private static final Path MAIN = Path.of("src/main/java/com/example/hms");
    private static final String COVERAGE = "service/billing/InvoiceCoverageService.java";
    private static final Pattern COMPUTE = Pattern.compile("CoverageCalculator\\s*+\\.\\s*+compute\\(");
    private static final Pattern PLAN_RATE = Pattern.compile("getDefaultCoveragePercent\\(\\)|getCoveragePercent\\(\\)");

    /** Files outside the billing package that read a plan's rate, and why none of them works a share out. */
    private static final Map<String, String> RATE_READERS = Map.of();

    @Test
    @DisplayName("every billable order type declares the category a payer plan sees it as")
    void everyBillableSourceDeclaresItsCategory() {
        for (BillableOrderType type : BillableOrderType.values()) {
            if (type == BillableOrderType.CONSULTATION) {
                continue; // a mix of services: each of its lines names its own category
            }
            assertThat(type.coverageCategory()).as(type.name()).isNotNull();
        }
    }

    @Test
    @DisplayName("the plan arithmetic has one caller, and it fails closed with no category")
    void thePlanArithmeticIsReachedThroughTheCoverageServiceOnly() throws IOException {
        List<String> callers = new ArrayList<>();
        List<String> rateReaders = new ArrayList<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).sorted().toList()) {
                String relative = MAIN.relativize(file).toString().replace('\\', '/');
                String code = SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8));
                Matcher compute = COMPUTE.matcher(code);
                while (compute.find()) {
                    callers.add(relative);
                }
                boolean plansOwnCode = relative.startsWith("service/billing/") || relative.startsWith("model/")
                    || relative.startsWith("payload/") || relative.startsWith("mapper/");
                if (!plansOwnCode && PLAN_RATE.matcher(code).find()
                    && !RATE_READERS.containsKey(file.getFileName().toString())) {
                    rateReaders.add(relative);
                }
            }
        }
        assertThat(callers).as("callers of CoverageCalculator.compute").isNotEmpty().containsOnly(COVERAGE);
        assertThat(rateReaders).as("a plan's rate read outside the billing package").isEmpty();

        String coverage = SourceScan.stripComments(Files.readString(MAIN.resolve(COVERAGE), StandardCharsets.UTF_8));
        long guarded = Stream.of("compute", "quoteExcluding")
            .map(method -> SourceScan.methodBody(coverage, method))
            .filter(body -> body != null && body.contains("coveredNet(")).count();
        assertThat(callers).as("each caller of the plan arithmetic fails closed (coveredNet)").hasSize((int) guarded);
    }

    @Test
    @DisplayName("the pharmacy's quotes are asked under the medicine's category")
    void thePharmacyQuotesNameTheMedicineCategory() throws IOException {
        String coverage = SourceScan.stripComments(Files.readString(MAIN.resolve(COVERAGE), StandardCharsets.UTF_8));
        for (String method : List.of("quoteForPrescription", "quoteForRecordedPrescription")) {
            String body = SourceScan.methodBody(coverage, method);
            assertThat(body).as(method).isNotNull()
                .contains("BillableOrderType.PHARMACY_DISPENSE.coverageCategory()")
                .doesNotContain("amount, null");
        }
    }
}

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
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA R115: a DRAFT imaging report is the working copy of who interprets at its hospital. The rule
 * lives in one place, {@code ImagingRoleScope.careTeamReads}; a preliminary read stays the care
 * team's.
 *
 * <ul>
 *   <li>Every main class that loads imaging reports (it names {@code ImagingReportRepository}, or
 *       queries {@code ImagingReport}) either asks the rule or is listed here with the reason no
 *       draft's text leaves through it. A new reader fails until it does one or the other.</li>
 *   <li>Each staff read of the report service asks the rule.</li>
 * </ul>
 * The behaviour itself: {@code ImagingReportServiceImplTest} (r115_*), {@code ImagingRoleScopeTest}
 * and {@code DiagnosticReportFhirResourceProviderScopingTest}.
 */
@DisplayName("Every reader of an imaging report keeps a draft with who interprets it")
class ImagingDraftReaderGuardTest {

    private static final Path MAIN = Path.of("src/main/java/com/example/hms");
    private static final String RULE = "careTeamReads(";
    private static final Pattern LOADS_REPORTS =
        Pattern.compile("\\bImagingReportRepository\\b|\\b(?:FROM|JOIN)\\s+ImagingReport\\b");

    /** The store itself and the rule's own class. */
    private static final Set<String> NOT_READERS = Set.of("ImagingReportRepository.java", "ImagingRoleScope.java");

    /** The readers that hand a report's text to a caller: each asks the rule. */
    private static final Set<String> ASK_THE_RULE =
        Set.of("ImagingReportServiceImpl.java", "DiagnosticReportFhirResourceProvider.java");

    /** The classes that load reports and never hand a draft's text to a caller, each with its reason. */
    private static final Map<String, String> NO_DRAFT_TEXT_LEAVES = Map.ofEntries(
        Map.entry("AfterVisitSummarySections.java", "released reports only (isReleasedToPatient)"),
        Map.entry("ImagingReadingContextService.java", "released conclusions only (isReleasedToPatient)"),
        Map.entry("PatientImagingPortalService.java", "the patient's copy: released reports only"),
        Map.entry("PatientNotificationRenderer.java", "asks only whether a released report exists"),
        Map.entry("ChartReviewServiceImpl.java", "the chart never shows a draft to anybody (UNSHOWN_IMAGING_REPORTS)"),
        Map.entry("ImagingStudyImageService.java",
            "images and their locks, a report's id at most; never a report's text"),
        Map.entry("ImagingStudyViewerService.java", "the study's pixels through the PACS; never a report's text"),
        Map.entry("DicomProxyService.java", "whether a study UID belongs to the acting hospital"),
        Map.entry("SignableReportLocator.java", "the hospital that owns a record, an id"),
        Map.entry("SignableReportFinder.java", "the caller's own reports to sign: the interpreting provider's"),
        Map.entry("UrgentIncidentOrigins.java", "an incident's patient and times; never a report's text"),
        Map.entry("ImagingCriticalNotificationService.java",
            "sends the critical-finding alert to the ordering provider and the doctors on the ladder; the"
                + " ordering provider then reads that draft (ImagingRoleScope.careTeamReads)"),
        // QA R117-D-03: the critical mark of a worklist row, and the item that waits for the acknowledgement.
        Map.entry("ImagingOrderServiceImpl.java",
            "whether an order's report carries a critical finding and whether it is acknowledged: two flags"),
        Map.entry("InBasketServiceImpl.java", "whether a critical finding is acknowledged; never a report's text"),
        Map.entry("FhirTenantBoundary.java", "ids, to hold a bundle to its hospital"),
        Map.entry("RestrictedChartGate.java", "the patient a report belongs to, an id"),
        Map.entry("DepartmentRepository.java", "whether a department is still referenced"));

    @Test
    void everyClassThatLoadsImagingReportsAsksTheRuleOrSaysWhyNoDraftLeaves() throws IOException {
        Set<String> askTheRule = new TreeSet<>();
        Set<String> doNot = new TreeSet<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).sorted().toList()) {
                String name = file.getFileName().toString();
                if (NOT_READERS.contains(name)) {
                    continue;
                }
                String code = SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8));
                if (!LOADS_REPORTS.matcher(code).find()) {
                    continue;
                }
                (code.contains(RULE) ? askTheRule : doNot).add(name);
            }
        }
        assertThat(askTheRule)
            .as("the readers that hand a report to a caller ask ImagingRoleScope.careTeamReads" + SourceScan.MANDATE)
            .containsExactlyInAnyOrderElementsOf(ASK_THE_RULE);
        assertThat(doNot)
            .as("a class loads imaging reports without asking ImagingRoleScope.careTeamReads: ask it wherever a"
                + " report reaches a caller, or list the class here with the reason no draft's text leaves through it"
                + SourceScan.MANDATE)
            .containsExactlyInAnyOrderElementsOf(NO_DRAFT_TEXT_LEAVES.keySet());
    }

    @Test
    void everyStaffReadOfTheReportServiceAsksTheRule() throws IOException {
        String code = SourceScan.stripComments(Files.readString(
            MAIN.resolve("service/impl/ImagingReportServiceImpl.java"), StandardCharsets.UTF_8));
        for (String read : List.of("getReport", "getLatestReportForOrder", "getReportsForOrder", "releasedFilter")) {
            assertThat(SourceScan.methodBody(code, read)).as(read).contains("careTeamReads");
        }
        // The two hospital lists read through the one filter.
        for (String list : List.of("getReportsByHospitalAndStatus", "getReportsByHospitalAndModality")) {
            assertThat(SourceScan.methodBody(code, list)).as(list).contains("releasedFilter(");
        }
        String fhir = SourceScan.stripComments(Files.readString(
            MAIN.resolve("fhir/provider/DiagnosticReportFhirResourceProvider.java"), StandardCharsets.UTF_8));
        assertThat(SourceScan.methodBody(fhir, "read")).contains("careTeamReads");
        assertThat(SourceScan.methodBody(fhir, "search")).contains("readableVersion(");
        assertThat(SourceScan.methodBody(fhir, "readableVersion")).contains("careTeamReads");
    }
}

package com.example.hms.architecture;

import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA R117-D-14, seen again in R125: a signed imaging report, or a signed addendum, was told to nobody; then it
 * was told unless the report carried a critical finding, whose earlier alert was taken for the news of the
 * signature.
 *
 * <ul>
 *   <li>A report is signed in one method, and that method hands the signed report to the notice of the
 *       clinician who ordered the study. A second place that signs a report fails here until it does too.</li>
 *   <li>The notice is not skipped for a critical finding alone: only for the critical alert raised by the same
 *       signature.</li>
 *   <li>The clinician is told while they hold a clinical role at the hospital of the order, read at that
 *       moment: a role that ended, or a person who moved, is not told.</li>
 * </ul>
 */
@DisplayName("Every signature of an imaging report tells the clinician who ordered the study")
class ImagingSignedReportNoticeGuardTest {

    private static final Path MAIN = Path.of("src/main/java/com/example/hms");
    private static final Pattern SIGNS = Pattern.compile("\\.setSignedAt\\(");
    private static final String TELLS = "criticalNotificationService.tellOrdererOfSignedReport(";

    @Test
    void whereverAReportIsSignedTheOrdererIsTold() throws IOException {
        List<String> signing = new ArrayList<>();
        List<Path> files;
        try (Stream<Path> walk = Files.walk(MAIN)) {
            files = walk.filter(path -> path.toString().endsWith(".java")).toList();
        }
        for (Path file : files) {
            String code = SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8));
            if (!code.contains("ImagingReport ") || !SIGNS.matcher(code).find()) {
                continue;
            }
            // A file that signs something else (a note, a prescription) and only reads reports is not a signer.
            Matcher signs = Pattern.compile("\\b(\\w++)\\.setSignedAt\\(").matcher(code);
            while (signs.find()) {
                if (Pattern.compile("\\bImagingReport\\s++" + signs.group(1) + "\\b").matcher(code).find()) {
                    signing.add(MAIN.relativize(file).toString().replace('\\', '/'));
                    break;
                }
            }
        }
        assertThat(signing).as("the files that sign an imaging report: a new one tells the ordering clinician too "
                + "(ImagingCriticalNotificationService.tellOrdererOfSignedReport), then is listed here (QA R117-D-14)"
                + SourceScan.MANDATE)
            .containsExactly("service/impl/ImagingReportServiceImpl.java");

        String service = SourceScan.stripComments(Files.readString(
            MAIN.resolve("service/impl/ImagingReportServiceImpl.java"), StandardCharsets.UTF_8));
        String signReport = SourceScan.methodBody(service, "signReport");
        assertThat(signReport).contains("report.setSignedAt(", TELLS);
        assertThat(count(service, ".setSignedAt(")).as("places that sign a report").isEqualTo(1);
        // The alert says itself whether it told the ordering clinician; the notice comes after and is handed that
        // answer. The stamp is never read as it: it is written when nobody was told too.
        assertThat(signReport.indexOf("boolean ordererToldByAlert = criticalNotificationService.notifyIfCritical(saved)"))
            .isGreaterThanOrEqualTo(0)
            .isLessThan(signReport.indexOf(TELLS));
        assertThat(signReport).containsPattern("getCurrentUserId\\(\\),\\s+ordererToldByAlert\\)")
            .doesNotContain("getCriticalNotifiedAt()");
    }

    @Test
    void theNoticeIsNotSkippedForACriticalFindingAloneAndReadsTheOrderersRoleAtTheOrdersHospital()
            throws IOException {
        String notices = SourceScan.stripComments(Files.readString(
            MAIN.resolve("service/ImagingCriticalNotificationService.java"), StandardCharsets.UTF_8));
        String tell = SourceScan.methodBody(notices, "tellOrdererOfSignedReport");
        assertThat(tell).contains("report.isCriticalFlagged() && criticalAlertRaisedNow")
            .contains("UUID hospitalId = hospitalOfOrder(report)")
            .contains("assignmentRepository.existsActiveWitness(user.getId(), hospitalId, IN_BASKET_ROLE_CODES)")
            .contains("ordererId.equals(signedByUserId)")
            .doesNotContain("smsService", "getImpression", "getFindings");
        assertThat(count(tell, "isCriticalFlagged()")).isEqualTo(1);
    }

    private static int count(String text, String needle) {
        int n = 0;
        for (int at = text.indexOf(needle); at >= 0; at = text.indexOf(needle, at + needle.length())) {
            n++;
        }
        return n;
    }
}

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
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA r126 A-04 guard: a discharge left the patient "in isolation" on the chart, because nothing that closes a
 * stay knew of the precautions.
 *
 * <p>Every service that closes a stay (a discharge, a cancellation, a death, an ADT discharge) hands the stay to
 * {@code BedAssignmentService.releaseBed}, which ends the precautions through {@code IsolationAtStayEnd}, or
 * calls {@code IsolationAtStayEnd} itself ({@code IsolationAtStayEnd} says which rows end: a death ends none).
 * A new way of closing a stay that does neither fails here.
 */
@DisplayName("Whatever closes a stay ends its isolation precautions")
class StayEndIsolationGuardTest {

    private static final Path MAIN = Path.of("src/main/java/com/example/hms");
    private static final Pattern CLOSES_A_STAY = Pattern.compile(
        "setStatus\\((?:com\\.example\\.hms\\.enums\\.)?AdmissionStatus\\.(?:DISCHARGED|DECEASED|CANCELLED|TRANSFERRED)\\)"
            + "|\\b(?:admission|stay|row)\\.(?:discharge|cancel)\\(");
    private static final Pattern ENDS_ISOLATION = Pattern.compile("\\breleaseBed(?:sForPatient)?\\(|isolationAtStayEnd\\b");

    @Test
    void everyServiceThatClosesAStayEndsItsIsolation() throws IOException {
        List<String> closers = new ArrayList<>();
        List<String> offenders = new ArrayList<>();
        try (Stream<Path> files = Files.walk(MAIN.resolve("service"))) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String source = SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8));
                if (!CLOSES_A_STAY.matcher(source).find()) {
                    continue;
                }
                String name = file.getFileName().toString();
                closers.add(name);
                if (!ENDS_ISOLATION.matcher(source).find()) {
                    offenders.add(name);
                }
            }
        }
        assertThat(closers).as("the services found closing a stay").contains(
            "AdmissionServiceImpl.java", "DischargeApprovalServiceImpl.java", "MortalityServiceImpl.java",
            "MllpInboundAdtVisitProjectionServiceImpl.java");
        assertThat(offenders)
            .as("a service closes a stay without ending its isolation precautions (QA r126 A-04)" + SourceScan.MANDATE)
            .isEmpty();
    }

    @Test
    void theBedReleaseOfAClosingStayAndTheApprovedDischargeCallIsolationAtStayEnd() throws IOException {
        String bed = SourceScan.stripComments(Files.readString(
            MAIN.resolve("service/BedAssignmentService.java"), StandardCharsets.UTF_8));
        int release = bed.indexOf("public void releaseBed(Admission admission)");
        assertThat(release).isPositive();
        String body = bed.substring(release, SourceScan.closingBrace(bed, bed.indexOf('{', release)));
        assertThat(body).contains("isolation.end(admission)");
        // QA r127 A-03: and the discharge requests the closing stay leaves without an object are closed there too.
        assertThat(body).contains("requests.closeOvertaken(admission)");
        String approval = SourceScan.stripComments(Files.readString(
            MAIN.resolve("service/DischargeApprovalServiceImpl.java"), StandardCharsets.UTF_8));
        assertThat(approval).contains("isolationAtStayEnd.endForPatientLeaving(");
        // QA r127: the approval takes every stay's lock in one pass (the order a precaution being ordered takes
        // them in) before it reads the open stays and before it ends the precautions, never one set after the other.
        int approve = approval.indexOf("public DischargeApprovalResponseDTO approve(");
        int locks = approval.indexOf("lockStaysOfDischarge(admissionRepository", approve);
        assertThat(locks).as("the approval's single locking pass").isGreaterThan(approve);
        assertThat(locks).isLessThan(approval.indexOf("findByPatient_IdAndHospital_IdAndStatusIn(", approve))
            .isLessThan(approval.indexOf("isolationAtStayEnd.endForPatientLeaving("));
    }
}

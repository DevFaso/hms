package com.example.hms.architecture;

import com.example.hms.enums.AuditEventType;
import com.example.hms.observability.ChargebackReportService;
import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * R115: the cost estimate counts audit events, so an event nothing in the
 * application writes is a care transaction that is never counted. Discharges
 * were: only the HL7 ADT path wrote {@code ADMISSION_DISCHARGED}.
 */
class ChargebackEventWritersGuardTest {

    private static final Path ROOT = Path.of("src/main/java/com/example/hms");

    /** Where an event is only declared, counted or labelled: not where the act happens. */
    private static boolean declaresOnly(Path path) {
        String file = path.toString().replace('\\', '/');
        return file.endsWith("/enums/AuditEventType.java") || file.contains("/observability/");
    }

    private static boolean isInterface(Path path) {
        return path.toString().replace('\\', '/').contains("/service/integration/");
    }

    @Test
    void everyCountedEventIsWrittenByTheApplicationItself_notOnlyByAnInterface() throws Exception {
        List<Path> sources;
        try (var paths = Files.walk(ROOT)) {
            sources = paths.filter(p -> p.toString().endsWith(".java")).toList();
        }
        for (AuditEventType counted : ChargebackReportService.BILLABLE) {
            Pattern written = Pattern.compile("AuditEventType\\." + counted.name() + "\\b");
            List<String> writers = new ArrayList<>();
            for (Path source : sources) {
                if (declaresOnly(source) || isInterface(source)) {
                    continue;
                }
                if (written.matcher(SourceScan.stripComments(Files.readString(source))).find()) {
                    writers.add(source.getFileName().toString());
                }
            }
            assertThat(writers)
                .as("%s is counted in the cost estimate but no application path writes it "
                    + "(an HL7 or other interface path alone does not count the acts made on screen)", counted)
                .isNotEmpty();
        }
    }

    @Test
    void everyPlaceThatDischargesAStayAuditsTheDischarge() throws Exception {
        // Admission.discharge(disposition, summary, instructions, provider): four arguments.
        Pattern discharges = Pattern.compile("\\.discharge\\(\\s*[^;]*?,[^;]*?,[^;]*?,[^;]*?\\)\\s*;", Pattern.DOTALL);
        List<String> callers = new ArrayList<>();
        try (var paths = Files.walk(ROOT)) {
            for (Path path : paths.filter(p -> p.toString().endsWith(".java")).toList()) {
                String source = SourceScan.stripComments(Files.readString(path));
                if (!discharges.matcher(source).find()) {
                    continue;
                }
                callers.add(path.getFileName().toString());
                assertThat(source)
                    .as("%s discharges a stay: it must record it with CommittedActivityAudit.discharged", path)
                    .contains("CommittedActivityAudit.discharged(");
            }
        }
        assertThat(callers)
            .as("the two discharge paths of the application (direct and by approval)")
            .contains("AdmissionServiceImpl.java", "DischargeApprovalServiceImpl.java");
    }

    @Test
    void onlyTheDischargeMethodAndTheAdtProjectionCloseAStayAsDischarged() throws Exception {
        Pattern setsDischarged = Pattern.compile("setStatus\\(\\s*(?:[\\w.]+\\.)?AdmissionStatus\\.DISCHARGED\\s*\\)"
            + "|\\bstatus\\s*=\\s*AdmissionStatus\\.DISCHARGED\\b");
        List<String> writers = new ArrayList<>();
        try (var paths = Files.walk(ROOT)) {
            for (Path path : paths.filter(p -> p.toString().endsWith(".java")).toList()) {
                if (setsDischarged.matcher(SourceScan.stripComments(Files.readString(path))).find()) {
                    writers.add(path.getFileName().toString());
                }
            }
        }
        // A new writer is a new way to end a stay: it must audit the discharge, then be listed here.
        assertThat(writers).containsExactlyInAnyOrder(
            "Admission.java", "MllpInboundAdtVisitProjectionServiceImpl.java");
    }
}

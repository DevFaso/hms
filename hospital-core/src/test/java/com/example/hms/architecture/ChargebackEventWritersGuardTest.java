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
        List<String> callers = new ArrayList<>();
        try (var paths = Files.walk(ROOT)) {
            for (Path path : paths.filter(p -> p.toString().endsWith(".java")).toList()) {
                String source = SourceScan.stripComments(Files.readString(path));
                if (!callsDischargeWithFourArguments(source)) {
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

    /**
     * S1753-6: money received at a till is one of these. A method that records one posts the payment event, after
     * the commit; a counter sale did not, and was never counted.
     */
    private static final Pattern RECORDS_MONEY = Pattern.compile(
        "(?:\\bPaymentTransaction|\\bPharmacyPayment|\\bPharmacySale)\\.builder\\(\\)"
            + "|\\bnew (?:PaymentTransaction|PharmacyPayment|PharmacySale)\\(");
    /** What builds the row for its callers: each caller owes the event. */
    private static final Pattern CALLS_A_ROW_FACTORY = Pattern.compile(
        "(?<!private PaymentTransaction )\\bsavePaymentRow\\(|\\bpaymentMapper\\.toEntity\\(");
    private static final List<String> ROW_FACTORIES = List.of(
        "BillingInvoiceServiceImpl.savePaymentRow", "PharmacyPaymentMapper.toEntity");
    /**
     * A payment the patient declares is not money received: its row is PENDING, and the event is posted when the
     * desk confirms it.
     */
    private static final Pattern DECLARED_ONLY = Pattern.compile("savePaymentRow\\([^;]*PaymentStatus\\.PENDING\\b");
    private static final Pattern POSTS_AFTER_COMMIT = Pattern.compile(
        "auditPaymentAfterCommit\\(\\s*AuditEventType\\.PAYMENT_POSTED|logPaymentPostedAfterCommit\\(");

    @Test
    void everyMethodThatRecordsAPaymentPostsItsEventAfterTheCommit() throws Exception {
        List<String> recorders = new ArrayList<>();
        List<String> silent = new ArrayList<>();
        for (Path path : javaSources()) {
            String source = SourceScan.stripComments(Files.readString(path)).replace("\r\n", "\n");
            for (Pattern records : List.of(RECORDS_MONEY, CALLS_A_ROW_FACTORY)) {
                var at = records.matcher(source);
                while (at.find()) {
                    String body = enclosingMethod(source, at.start());
                    String name = path.getFileName().toString().replace(".java", "") + "." + methodName(body);
                    if (ROW_FACTORIES.contains(name)) {
                        continue;
                    }
                    recorders.add(name);
                    if (DECLARED_ONLY.matcher(body).find()) {
                        continue;
                    }
                    if (!POSTS_AFTER_COMMIT.matcher(body).find()) {
                        silent.add(name);
                    }
                }
            }
        }
        assertThat(recorders).as("the till paths the scan must see").contains(
            "PharmacyPaymentServiceImpl.createPayment", "PharmacySaleServiceImpl.createSale",
            "BillingInvoiceServiceImpl.doRecordCheckInCopay");
        String billing = SourceScan.stripComments(Files.readString(ROOT.resolve("service/BillingInvoiceServiceImpl.java")))
            .replace("\r\n", "\n");
        assertThat(enclosingMethod(billing, billing.indexOf("row.setStatus(PaymentStatus.CONFIRMED)")))
            .as("the confirmation of a declared payment posts it")
            .containsPattern(POSTS_AFTER_COMMIT);
        assertThat(silent)
            .as("methods that record money received without posting PAYMENT_POSTED after the commit" + SourceScan.MANDATE)
            .isEmpty();
    }

    @Test
    void aPaymentIsNeverPostedBeforeItsCommit() throws Exception {
        Pattern posted = Pattern.compile("AuditEventType\\.PAYMENT_POSTED\\b");
        Pattern deferred = Pattern.compile("auditPaymentAfterCommit\\(\\s*AuditEventType\\.PAYMENT_POSTED\\b");
        for (Path path : javaSources()) {
            if (declaresOnly(path)) {
                continue;
            }
            String source = SourceScan.stripComments(Files.readString(path)).replace("\r\n", "\n");
            long writes = posted.matcher(source).results().count();
            if (path.getFileName().toString().equals("PharmacyServiceSupport.java")) {
                // logPaymentPostedAfterCommit, whose deferral PharmacyServiceSupportTest proves.
                assertThat(writes).as("PAYMENT_POSTED in %s", path).isEqualTo(1);
                var use = posted.matcher(source);
                assertThat(use.find()).isTrue();
                assertThat(methodName(enclosingMethod(source, use.start())))
                    .as("the method that writes PAYMENT_POSTED in %s", path).isEqualTo("logPaymentPostedAfterCommit");
                continue;
            }
            assertThat(deferred.matcher(source).results().count())
                .as("%s writes PAYMENT_POSTED other than through an after-commit helper", path).isEqualTo(writes);
        }
    }

    @Test
    void onlyTheKnownPathsReleaseALabResult() throws Exception {
        Pattern releases = Pattern.compile("\\.setReleased\\(\\s*true\\s*\\)|LabResult\\.builder\\(\\)[^;]*\\.released\\(");
        List<String> writers = new ArrayList<>();
        for (Path path : javaSources()) {
            String source = SourceScan.stripComments(Files.readString(path)).replace("\r\n", "\n");
            var at = releases.matcher(source);
            while (at.find()) {
                writers.add(path.getFileName().toString().replace(".java", "") + "."
                    + methodName(enclosingMethod(source, at.start())));
            }
        }
        // A new writer is a new way to release a result: it must leave LAB_RESULT_RELEASED once, then be listed here.
        assertThat(writers).containsExactlyInAnyOrder(
            "LabResultServiceImpl.doReleaseLabResult", "LabResultServiceImpl.performAutoVerification",
            "MllpInboundLabServiceImpl.autoReleaseIfExplicitlyNormal");
    }

    private static List<Path> javaSources() throws java.io.IOException {
        try (var paths = Files.walk(ROOT)) {
            return paths.filter(p -> p.toString().endsWith(".java")).toList();
        }
    }

    /** The top-level method around {@code at}: members close with a brace indented by four spaces. */
    private static String enclosingMethod(String source, int at) {
        int start = source.lastIndexOf("\n    }", at);
        int end = source.indexOf("\n    }", at);
        return source.substring(start < 0 ? 0 : start + 6, end < 0 ? source.length() : end);
    }

    private static final Pattern DECLARATION = Pattern.compile(
        "(?m)^    (?![\\s@}])[^=;(]*?\\b(\\w+)\\(");

    private static String methodName(String member) {
        var declaration = DECLARATION.matcher(member);
        return declaration.find() ? declaration.group(1) : "?";
    }

    /** Whether the source calls {@code .discharge(a, b, c, d)}: three commas at the call's own level. */
    private static boolean callsDischargeWithFourArguments(String source) {
        String call = ".discharge(";
        int at = source.indexOf(call);
        while (at >= 0) {
            int depth = 1;
            int commas = 0;
            int i = at + call.length();
            while (i < source.length() && depth > 0) {
                char c = source.charAt(i);
                if (c == '(') {
                    depth++;
                } else if (c == ')') {
                    depth--;
                } else if (c == ',' && depth == 1) {
                    commas++;
                }
                i++;
            }
            if (commas == 3) {
                return true;
            }
            at = source.indexOf(call, i);
        }
        return false;
    }
}

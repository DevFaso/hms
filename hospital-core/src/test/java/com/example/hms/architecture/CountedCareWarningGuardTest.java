package com.example.hms.architecture;

import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA r128. The class this guards: care a checkout counted as already billed on an invoice that names no visit
 * ({@code InvoiceItem.countedForEncounterId}) and that the invoice then stops billing. A counted line stops
 * billing when its invoice is cancelled or when a credit note takes acts off it; every place that does either is
 * counted here and asks {@code CountedCareWarning}, so the cashier is told to check. The warning only reads the
 * counted lines and the visits' codes: it bills nothing and decides nothing about other invoices.
 */
@DisplayName("The cashier is warned when care counted on an invoice naming no visit stops being billed (r128)")
class CountedCareWarningGuardTest {

    private static final Path MAIN = Path.of("src/main/java/com/example/hms");
    private static final Pattern STOPS_BILLING = Pattern.compile(
        "setStatus\\((?:[\\w.]+[.])?InvoiceStatus[.]CANCELLED\\)"
            + "|invoice[.]setStatus\\(nextStatus\\)"
            + "|InvoiceAdjustment[.]builder\\(\\)");
    /** Anything that writes, locks, claims a line or defers work: none of it belongs in a warning. */
    private static final Pattern WRITES = Pattern.compile(
        "[.]save\\w*\\(|[.]delete\\w*\\(|[.]persist\\(|[.]merge\\(|[.]remove\\(|[.]flush\\(|findLocked|[.]lock\\w*\\("
            + "|countForEncounter|releaseFromEncounter|TransactionCallbacks|@Modifying"
            + "|@Transactional|@Scheduled|[.]set[A-Z]\\w*\\(");
    /** Nor does it replay a checkout to decide whether the care is billed elsewhere: it says what it read. */
    private static final Pattern DECIDES = Pattern.compile(
        "VisitAlreadyBilled|VisitChargeSource|TariffResolver|BillingInvoiceRepository|findIssuedLinesNamingNoVisit"
            + "|unitsLeft");

    /** Where an invoice is cancelled or an adjustment built, how many times, and why each is in order. */
    private static final Map<String, Integer> KNOWN = Map.of(
        // The folded check-in copay (never counted: the query leaves copays out), the staff cancellation (asks),
        // the adjustment written (asks) and a copy of one for the PDF (not saved).
        "service/BillingInvoiceServiceImpl.java", 4,
        // The unpaid copay of a visit nobody saw.
        "service/EncounterServiceImpl.java", 1,
        // A copy of an adjustment for the e-mailed PDF (not saved).
        "service/InvoiceEmailService.java", 1);

    private static String read(String file) throws IOException {
        return SourceScan.stripComments(Files.readString(MAIN.resolve(file), StandardCharsets.UTF_8));
    }

    @Test
    @DisplayName("no other code cancels an invoice or writes a credit note")
    void everyPathIsKnown() throws IOException {
        Map<String, Integer> found = new TreeMap<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                Matcher match = STOPS_BILLING.matcher(SourceScan.stripComments(
                    Files.readString(file, StandardCharsets.UTF_8)));
                int count = 0;
                while (match.find()) {
                    count++;
                }
                if (count > 0) {
                    found.put(MAIN.relativize(file).toString().replace('\\', '/'), count);
                }
            }
        }
        assertThat(found).as("a new place that cancels an invoice or writes a credit note asks CountedCareWarning "
            + "and gives the cashier its answer, then is counted here" + SourceScan.MANDATE)
            .isEqualTo(new TreeMap<>(KNOWN));
    }

    @Test
    @DisplayName("the cancellation and the credit note ask, after they are written, and answer the cashier")
    void thePathsAsk() throws IOException {
        String invoices = read("service/BillingInvoiceServiceImpl.java");
        assertThat(SourceScan.methodBody(invoices, "updateInvoice")).containsSubsequence(
            "invoice.setStatus(nextStatus)", "invoiceRepository.save(invoice)",
            "setCountedCareVisits(", "countedCareWarning.afterCancelled(saved)");
        assertThat(SourceScan.methodBody(invoices, "addAdjustment")).containsSubsequence(
            "countedCareWarning.actsCounted(line)", "adjustmentRepository.save(", "invoiceRepository.save(invoice)",
            "setCountedCareVisits(", "countedCareWarning.afterCredited(saved, line, actsCountedBefore, amount)");
    }

    @Test
    @DisplayName("the warning writes nothing, locks nothing and bills nothing")
    void theWarningOnlyReads() throws IOException {
        String whole = read("service/billing/CountedCareWarning.java");
        // Its reads run in a read-only transaction of their own, so a read that fails cannot fail the
        // cancellation or the credit note, nor mark their transaction for rollback.
        assertThat(whole).contains("template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);",
            "template.setReadOnly(true);", "catch (RuntimeException failure)");
        String warning = whole.replace("template.setPropagationBehavior(", "").replace("template.setReadOnly(", "");
        assertThat(DECIDES.matcher(warning).find())
            .as("CountedCareWarning does not decide whether other invoices bill the care" + SourceScan.MANDATE)
            .isFalse();
        Matcher match = WRITES.matcher(warning);
        assertThat(match.find() ? match.group() : null)
            .as("CountedCareWarning only reads: the care is not billed again by the system" + SourceScan.MANDATE)
            .isNull();
        // What it reads of a line's claim is the query below, which selects.
        String lines = read("repository/InvoiceItemRepository.java");
        int at = lines.indexOf("findCountedLinesOfInvoice");
        assertThat(at).isPositive();
        assertThat(lines.substring(lines.lastIndexOf("@Query", at), at)).contains("SELECT i FROM InvoiceItem i")
            .doesNotContain("UPDATE").doesNotContain("DELETE");
    }

    @Test
    @DisplayName("nothing bills the care again by itself: the checkout listener is asked by a checkout only")
    void nothingBillsAgainByItself() throws IOException {
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                String source = SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8));
                String name = MAIN.relativize(file).toString().replace('\\', '/');
                if (!name.equals("service/billing/CountedCareWarning.java")
                        && !name.equals("service/BillingInvoiceServiceImpl.java")) {
                    assertThat(source).as(name).doesNotContain("CountedCareWarning");
                }
                assertThat(source).as(name).doesNotContain("CountedCareRecharge");
            }
        }
    }
}

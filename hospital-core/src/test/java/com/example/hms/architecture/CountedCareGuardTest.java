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
 * ({@code InvoiceItem.countedForEncounterId}) and that the invoice then stops billing, so nobody is billed for it.
 * A counted line stops counting when its invoice is cancelled or when a credit note takes acts off it; every place
 * that does either is counted here and asks {@code CountedCare}, which charges the visit for the difference.
 */
@DisplayName("Care counted on an invoice naming no visit is charged to its visit when that invoice stops billing it (r128)")
class CountedCareGuardTest {

    private static final Path MAIN = Path.of("src/main/java/com/example/hms");
    private static final Pattern STOPS_BILLING = Pattern.compile(
        "setStatus\\((?:[\\w.]+[.])?InvoiceStatus[.]CANCELLED\\)"
            + "|invoice[.]setStatus\\(nextStatus\\)"
            + "|InvoiceAdjustment[.]builder\\(\\)");

    /** Where an invoice is cancelled or an adjustment built, how many times, and why each is in order. */
    private static final Map<String, Integer> KNOWN = Map.of(
        // The folded check-in copay (never counted: the query leaves copays out), the staff cancellation (asks),
        // the adjustment written (asks) and a copy of one for the PDF (not saved).
        "service/BillingInvoiceServiceImpl.java", 4,
        // The unpaid copay of a visit nobody saw.
        "service/EncounterServiceImpl.java", 1,
        // A copy of an adjustment for the e-mailed PDF (not saved).
        "service/InvoiceEmailService.java", 1);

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
        assertThat(found).as("a new place that cancels an invoice or writes a credit note asks CountedCare, then is "
            + "counted here" + SourceScan.MANDATE).isEqualTo(new TreeMap<>(KNOWN));
    }

    @Test
    @DisplayName("the cancellation and the credit note ask")
    void thePathsAsk() throws IOException {
        String invoices = SourceScan.stripComments(Files.readString(
            MAIN.resolve("service/BillingInvoiceServiceImpl.java"), StandardCharsets.UTF_8));
        assertThat(SourceScan.methodBody(invoices, "updateInvoice")).containsSubsequence(
            "recordCancellation(", "invoice.setStatus(nextStatus)", "invoiceRepository.save(invoice)",
            "countedCare.afterCancelled(");
        assertThat(SourceScan.methodBody(invoices, "addAdjustment")).containsSubsequence(
            "countedCare.actsCounted(line)", "adjustmentRepository.save(", "invoiceRepository.save(invoice)",
            "countedCare.afterCredited(");
    }

    @Test
    @DisplayName("the charge runs once the cancellation or the credit note has committed, in the order of a checkout's locks")
    void theChargeRunsAfterTheCommit() throws IOException {
        String countedCare = SourceScan.stripComments(Files.readString(
            MAIN.resolve("service/billing/CountedCare.java"), StandardCharsets.UTF_8));
        assertThat(countedCare).contains("TransactionCallbacks.afterCommit(")
            .contains("chargeNoLongerCountedAfterCommit(");
    }
}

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
            "countedCare.afterCancelled(", "countedCare.afterIssued(saved)");
        assertThat(SourceScan.methodBody(invoices, "addAdjustment")).containsSubsequence(
            "countedCare.actsCounted(line)", "adjustmentRepository.save(", "invoiceRepository.save(invoice)",
            "countedCare.afterCredited(");
    }

    @Test
    @DisplayName("the charge owed is written with the cancellation or the credit note, and stamped with the charge")
    void theChargeOwedIsWrittenBeforeTheCommit() throws IOException {
        String countedCare = SourceScan.stripComments(Files.readString(
            MAIN.resolve("service/billing/CountedCare.java"), StandardCharsets.UTF_8));
        // Written in the caller's transaction, then charged once it commits: a charge that fails stays owed.
        assertThat(SourceScan.methodBody(countedCare, "chargeOnceCommitted")).containsSubsequence(
            "recharges.save(", "recharges.flush()", "TransactionCallbacks.afterCommit(", "chargeOwed(");
        // The owed rows locked first, then the charge, then the stamp, in one transaction.
        assertThat(SourceScan.methodBody(countedCare, "chargeOwed")).containsSubsequence(
            "chargeTx.executeWithoutResult(", "recharges.lockOwed(", "checkoutCharge.chargeNoLongerCounted(",
            "setChargedAt(", "catch (RuntimeException", "recharges.noteFailedAttempt(");
        String sweep = SourceScan.stripComments(Files.readString(
            MAIN.resolve("service/billing/CountedCareRechargeScheduler.java"), StandardCharsets.UTF_8));
        assertThat(sweep).contains("@Scheduled(").contains("@SchedulerLock(").contains("countedCare.chargeAllOwed(");
    }

    /** Anything stamped reversed: an adjustment (a credit note is one) or a payment. */
    private static final Pattern REVERSES = Pattern.compile("[.]setReversedAt\\(");

    /** Where a row is stamped reversed, how many times, and what each reverses. */
    private static final Map<String, Integer> KNOWN_REVERSALS = Map.of(
        // The adjustment reversed (asks first) and a pending payment rejected (not an adjustment).
        "service/BillingInvoiceServiceImpl.java", 2,
        // A payment reversed by a refund (not an adjustment).
        "service/billing/InvoiceRefundService.java", 1,
        // An insurer's payment reversed (not an adjustment).
        "service/billing/claim/InsurerClaimSettlementService.java", 1);

    @Test
    @DisplayName("a credit note is reversed in one place, which asks first: a line that stopped counting does not start again")
    void aCreditNoteIsReversedInOnePlaceWhichAsks() throws IOException {
        Map<String, Integer> found = new TreeMap<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                Matcher match = REVERSES.matcher(SourceScan.stripComments(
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
        assertThat(found).as("a new place that reverses a credit note asks CountedCare first, then is counted here"
            + SourceScan.MANDATE).isEqualTo(new TreeMap<>(KNOWN_REVERSALS));
        String invoices = SourceScan.stripComments(Files.readString(
            MAIN.resolve("service/BillingInvoiceServiceImpl.java"), StandardCharsets.UTF_8));
        assertThat(SourceScan.methodBody(invoices, "reverseAdjustment")).containsSubsequence(
            "loadInScopeForUpdate(", "countedCare.requireReversalBillsNothingTwice(adjustment)",
            "adjustment.setReversedAt(");
        // No statement reverses adjustments in bulk past it.
        String adjustments = SourceScan.stripComments(Files.readString(
            MAIN.resolve("repository/InvoiceAdjustmentRepository.java"), StandardCharsets.UTF_8));
        assertThat(adjustments).doesNotContain("@Modifying");
    }

    /**
     * Running-app check of #1949: the refusal told the cashier to bill the care on a new invoice while the visit's
     * draft already held it, and said the care had been billed again when it may not have been.
     */
    @Test
    @DisplayName("the refusal to reverse a credit note sends the cashier to the visit's invoices, and asserts nothing was billed")
    void theRefusalDoesNotLeadToASecondBill() throws IOException {
        Map<String, java.util.List<String>> never = Map.of(
            "", java.util.List.of("new invoice", "billed again"),
            "_en", java.util.List.of("new invoice", "billed again"),
            "_fr", java.util.List.of("nouvelle facture", "refactur"),
            "_es", java.util.List.of("factura nueva", "nueva factura", "se volvi"));
        Map<String, String> visit = Map.of("", "visit", "_en", "visit", "_fr", "consultation", "_es", "consulta");
        for (Map.Entry<String, java.util.List<String>> bundle : never.entrySet()) {
            String text = Files.readAllLines(Path.of("src/main/resources/i18n/messages-billing" + bundle.getKey()
                + ".properties"), StandardCharsets.UTF_8).stream()
                .filter(line -> line.startsWith("billing.adjustment.reversalCareRebilled=")).findFirst().orElseThrow()
                .toLowerCase(java.util.Locale.ROOT);
            assertThat(text).as("bundle '" + bundle.getKey() + "'").contains(visit.get(bundle.getKey()))
                .doesNotContain(bundle.getValue());
        }
    }
}

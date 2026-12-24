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
 * Review of #1775. The class this guards: an invoice cancelled, or a line taken off it, while the consultation on it is
 * the one fee of an episode another visit was billed without, so nobody pays it. Every place that does either is
 * counted here; those that can touch a consultation ask {@code EpisodeFeeGuard} first.
 */
@DisplayName("An invoice another visit's fee relies on is not cancelled or emptied unasked (#1775)")
class EpisodeFeeGuardCoverageTest {

    private static final Path MAIN = Path.of("src/main/java/com/example/hms");
    private static final Pattern TAKES_AWAY = Pattern.compile(
        "setStatus\\((?:[\\w.]+[.])?InvoiceStatus[.]CANCELLED\\)"
            + "|\\b(?:item|invoiceItem)Repository[.]delete\\w*\\(\\s*(?:item|line)\\b"
            + "|\\w*[iI]nvoiceRepository[.]delete\\w*\\("
            + "|setCoverageCategory\\(\\s*null\\s*\\)");

    /** Where an invoice or a line goes, how many times, and why each is in order. */
    private static final Map<String, Integer> KNOWN = Map.of(
        // The check-in copay folded into the visit's invoice: never the consultation fee. The deletion asks.
        "service/BillingInvoiceServiceImpl.java", 2,
        // The unpaid copay of a visit nobody saw.
        "service/EncounterServiceImpl.java", 1,
        // A line removed, and a line rewritten as something else: both ask.
        "service/InvoiceItemServiceImpl.java", 2,
        // The line of a cancelled order: a consultation line names no order (CancelledOrderBilling.NEVER_WITHDRAWN).
        "service/billing/CancelledOrderBilling.java", 1);

    @Test
    @DisplayName("no other code cancels an invoice or takes a line off one")
    void everyPathIsKnown() throws IOException {
        Map<String, Integer> found = new TreeMap<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                Matcher match = TAKES_AWAY.matcher(SourceScan.stripComments(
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
        assertThat(found).as("a new place that cancels an invoice or takes a line off one asks EpisodeFeeGuard, then is "
            + "counted here" + SourceScan.MANDATE).isEqualTo(new TreeMap<>(KNOWN));
    }

    @Test
    @DisplayName("the cancellation, the deletion, the move to another visit, and both line edits ask first")
    void thePathsAsk() throws IOException {
        String invoices = code("service/BillingInvoiceServiceImpl.java");
        assertThat(SourceScan.methodBody(invoices, "updateInvoice")).containsSubsequence(
            "lockedAfterItsVisit(", "episodeFee.requireInvoiceNotReliedOn(",
            "invoice.setEncounter(", "episodeFee.requireInvoiceNotReliedOn(", "recordCancellation(");
        assertThat(SourceScan.methodBody(invoices, "deleteInvoice")).containsSubsequence(
            "lockedAfterItsVisit(", "episodeFee.requireInvoiceNotReliedOn(", "invoiceRepository.deleteById(");
        assertThat(SourceScan.methodBody(invoices, "lockedAfterItsVisit")).containsSubsequence(
            "episodeFee.lockVisitOf(", "findLockedForStaff(", "episodeFee.requireSameVisit(");
        String lines = code("service/InvoiceItemServiceImpl.java");
        assertThat(SourceScan.methodBody(lines, "updateInvoiceItem")).containsSubsequence(
            "invoiceToWrite(", "episodeFee.requireLineNotReliedOn(", "invoiceItemRepository.save(");
        assertThat(SourceScan.methodBody(lines, "createInvoiceItem")).containsSubsequence(
            "invoiceToWrite(", "invoiceItemRepository.save(");
        assertThat(SourceScan.methodBody(lines, "invoiceToWrite")).as("locked, then read").containsSubsequence(
            "episodeFee.lockVisitOf(", "findLockedAtHospital(", "episodeFee.requireSameVisit(");
        String removal = lines.substring(lines.indexOf("deleteInvoiceItem(UUID id, String"));
        for (String write : java.util.List.of(SourceScan.methodBody(lines, "updateInvoiceItem"),
                removal.substring(0, removal.indexOf("recordRemoval(item")))) {
            assertThat(write).as("a line is read once its invoice is locked")
                .containsSubsequence("invoiceOf(id)", "invoiceToWrite(", "lineOnceLocked(id)");
        }
        assertThat(lines.split("invoiceItemRepository[.]findById\\(", -1)).as("a line is read for a write in one place")
            .hasSize(3);
        assertThat(lines.split("billingInvoiceRepository[.]findById\\(", -1)).as("every line write goes through it: only "
            + "the reads (the lines, the grid price) load an invoice without its lock").hasSize(3);
        assertThat(lines).containsSubsequence("invoiceToWrite(invoiceId, INVOICE_ITEM_NOT_FOUND_KEY, id)", "episodeFee.requireLineNotReliedOn(", "recordRemoval(item, invoice, reason)",
            "invoiceItemRepository.delete(item)");
    }

    @Test
    @DisplayName("every question locks the visit before it reads an invoice of it")
    void theLockComesFirst() throws IOException {
        String guard = code("service/billing/EpisodeFeeGuard.java");
        assertThat(SourceScan.methodBody(guard, "requireInvoiceNotReliedOn")).containsSubsequence(
            "lockJudgedVisit(", "isConsultationOn(", "anotherInvoiceStands(", "requireNotReliedOn(");
        assertThat(SourceScan.methodBody(guard, "requireLineNotReliedOn")).containsSubsequence(
            "lockJudgedVisit(", "requireNotReliedOn(");
        assertThat(guard.substring(guard.indexOf("lockVisitOf(UUID invoiceId, UUID actingHospitalId, UUID movedTo)"))).containsSubsequence(
            "admissionRepository::lockById", "encounterRepository::lockById", "findConsultationFeeVisitIdOf");
    }

    private static String code(String file) throws IOException {
        return SourceScan.stripComments(Files.readString(MAIN.resolve(file), StandardCharsets.UTF_8));
    }
}

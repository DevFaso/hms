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
 * Dev re-test RT-H (Medium, money). The class this guards: a write made from an older screen of an invoice, saved over
 * what another tab changed since. Every write endpoint on an invoice either asks for the state its screen showed
 * ({@code InvoiceState}, compared under the invoice's lock) or is listed here with why it needs none.
 */
@DisplayName("Every write on an invoice says what its screen showed (RT-H)")
class InvoiceSeenStateGuardTest {

    private static final Path MAIN = Path.of("src/main/java/com/example/hms");
    private static final String ASKED = "asked";
    private static final Pattern WRITE = Pattern.compile("@(Post|Put|Patch|Delete)Mapping(?:\\(\\s*\"([^\"]*)\"\\s*\\))?");

    private static final Map<String, String> WRITES = Map.ofEntries(
        Map.entry("BillingInvoiceController PUT /{id}", ASKED),
        Map.entry("BillingInvoiceController DELETE /{id}", ASKED),
        Map.entry("BillingInvoiceController POST /{invoiceId}/adjustments", ASKED),
        Map.entry("InvoiceItemController POST ", ASKED),
        Map.entry("InvoiceItemController PUT /{id}", ASKED),
        Map.entry("InvoiceItemController DELETE /{id}", ASKED),
        Map.entry("BillingInvoiceController POST ", "opens a new invoice"),
        Map.entry("BillingInvoiceController POST /search", "a read"),
        Map.entry("BillingInvoiceController POST /{invoiceId}/payments", "an amount typed, bounded by what is due under the lock; a draft takes none"),
        Map.entry("BillingInvoiceController POST /{invoiceId}/adjustments/{adjustmentId}/reverse", "undoes one row, once"),
        Map.entry("BillingInvoiceController POST /{invoiceId}/payments/{paymentId}/confirm", "one row, one transition"),
        Map.entry("BillingInvoiceController POST /{invoiceId}/payments/{paymentId}/reject", "one row, one transition"),
        Map.entry("BillingInvoiceController POST /{invoiceId}/payments/{paymentId}/reverse", "one row, one transition"),
        Map.entry("BillingInvoiceController POST /{id}/email", "changes nothing"),
        Map.entry("InvoicePayerShareController PUT /{invoiceId}/items/{itemId}/pre-authorisation",
            "writes the number typed and no other field; the amounts are untouched"),
        Map.entry("InvoicePayerShareController PUT /imaging-orders/{orderId}/pre-authorisation",
            "writes the number typed and no other field; the amounts are untouched"),
        Map.entry("InvoicePayerShareController POST /{invoiceId}/payer-shares/{shareId}/reject",
            "one share of an issued invoice, one transition"));

    private static Map<String, String> bodies() throws IOException {
        Map<String, String> found = new TreeMap<>();
        for (String controller : new String[] {"BillingInvoiceController", "InvoiceItemController",
            "InvoicePayerShareController"}) {
            String code = SourceScan.stripComments(Files.readString(MAIN.resolve("controller/" + controller + ".java"),
                StandardCharsets.UTF_8));
            Matcher write = WRITE.matcher(code);
            while (write.find()) {
                int next = code.indexOf("Mapping", write.end());
                String path = write.group(2) == null ? "" : write.group(2);
                found.put(controller + " " + write.group(1).toUpperCase(java.util.Locale.ROOT) + " " + path,
                    code.substring(write.end(), next < 0 ? code.length() : next));
            }
        }
        return found;
    }

    @Test
    @DisplayName("each endpoint asks for the state, or is listed with why not")
    void everyEndpointIsKnown() throws IOException {
        Map<String, String> bodies = bodies();
        assertThat(bodies.keySet()).as("a new write on an invoice calls InvoiceState.requireSent, then is listed here"
            + SourceScan.MANDATE).containsExactlyInAnyOrderElementsOf(WRITES.keySet());
        bodies.forEach((endpoint, body) -> assertThat(body.contains("InvoiceState.requireSent(")).as(endpoint)
            .isEqualTo(ASKED.equals(WRITES.get(endpoint))));
    }

    @Test
    @DisplayName("the service compares it once the invoice is locked, before anything is written")
    void comparedUnderTheLock() throws IOException {
        String invoices = service("BillingInvoiceServiceImpl");
        assertThat(SourceScan.methodBody(invoices, "updateInvoice"))
            .containsSubsequence("lockedAfterItsVisit(", "InvoiceState.requireSeen(", "invoice.set");
        assertThat(SourceScan.methodBody(invoices, "deleteInvoice"))
            .containsSubsequence("lockedAfterItsVisit(", "InvoiceState.requireSeen(", "invoiceRepository.deleteById(");
        assertThat(SourceScan.methodBody(invoices, "addAdjustment"))
            .containsSubsequence("loadInScopeForUpdate(", "InvoiceState.requireSeen(", "Repository.save(");
        String lines = service("InvoiceItemServiceImpl");
        assertThat(SourceScan.methodBody(lines, "createInvoiceItem"))
            .containsSubsequence("invoiceToWrite(", "InvoiceState.requireSeen(", "invoiceItemRepository.save(");
        assertThat(SourceScan.methodBody(lines, "updateInvoiceItem")).containsSubsequence("invoiceToWrite(",
            "lineOnceLocked(id)", "InvoiceState.requireSeen(", "item.set", "invoiceItemRepository.save(");
        assertThat(lines.substring(lines.indexOf("deleteInvoiceItem(UUID id, String"))).containsSubsequence(
            "invoiceToWrite(", "lineOnceLocked(id)", "InvoiceState.requireSeen(", "invoiceItemRepository.delete(item)");
    }

    @Test
    @DisplayName("no other controller writes a line or a draft")
    void noOtherWayIn() throws IOException {
        try (Stream<Path> files = Files.walk(MAIN.resolve("controller"))) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                String name = file.getFileName().toString();
                if (name.equals("BillingInvoiceController.java") || name.equals("InvoiceItemController.java")) {
                    continue;
                }
                assertThat(SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8))).as(name)
                    .doesNotContainPattern("\\.(updateInvoice|deleteInvoice|addAdjustment|createInvoiceItem"
                        + "|updateInvoiceItem|deleteInvoiceItem)\\(");
            }
        }
    }

    private static String service(String name) throws IOException {
        return SourceScan.stripComments(Files.readString(MAIN.resolve("service/" + name + ".java"),
            StandardCharsets.UTF_8));
    }
}

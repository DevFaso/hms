package com.example.hms.architecture;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeSet;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Scorecard M6, the class: e-Keneya is not homologated, so no invoice, receipt or bordereau it renders may present
 * itself as the certified invoice (FEC) of a hospital attached to the DGE or a DME. Every renderer of such a document
 * carries the notice logic ({@code FiscalNotice}); a PDF writer added for a billing document fails this test until it
 * does, or until it is listed as not a billing document, with its reason.
 */
@DisplayName("Every invoice, receipt and bordereau renderer carries the fiscal notice")
class FiscalNoticeCoverageTest {

    private static final Path MAIN = Path.of("src/main/java");

    /** Every file that opens a PDF, with whether it renders a patient invoice, receipt or bordereau. */
    private static final Map<String, String> PDF_WRITERS = Map.ofEntries(
        Map.entry("PdfInvoiceService.java", "BILLING"),
        Map.entry("PdfClaimBordereauService.java", "BILLING"),
        Map.entry("PatientRecordPdfService.java", "clinical record"),
        Map.entry("WristbandPdfService.java", "wristband"),
        Map.entry("MedicalCertificateServiceImpl.java", "medical certificate"),
        Map.entry("LabTestDefinitionServiceImpl.java", "lab catalogue sheet"),
        Map.entry("RuleSignoffPackPdfService.java", "clinical-rule sign-off pack"),
        Map.entry("ControlledDrugRegisterService.java", "controlled-drug register"),
        Map.entry("OrdonnancePdfService.java", "prescription"),
        Map.entry("PrescriptionCopyPdfService.java", "prescription copy"),
        Map.entry("PharmacyPdfWriter.java", "pharmacy documents (prescription, register)"));

    private static String source(String name) throws IOException {
        try (Stream<Path> files = Files.walk(MAIN)) {
            Path path = files.filter(p -> p.getFileName().toString().equals(name)).findFirst().orElseThrow();
            return Files.readString(path, StandardCharsets.UTF_8).replace("\r\n", "\n");
        }
    }

    /** The text of the method that starts at {@code signature}, up to the next method of the same indentation. */
    private static String methodBody(String source, String signature) {
        int start = source.indexOf(signature);
        assertThat(start).as("method %s exists", signature).isGreaterThanOrEqualTo(0);
        int end = source.indexOf("\n    }\n", start);
        return source.substring(start, end);
    }

    @Test
    @DisplayName("every class that opens a PDF is classified, so a new billing PDF cannot slip in unnoticed")
    void everyPdfWriterIsClassified() throws IOException {
        TreeSet<String> unclassified = new TreeSet<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String text = Files.readString(file, StandardCharsets.UTF_8);
                if (text.contains("new PDDocument(") && !PDF_WRITERS.containsKey(file.getFileName().toString())) {
                    unclassified.add(file.getFileName().toString());
                }
            }
        }
        assertThat(unclassified)
            .as("a class that writes a PDF must be listed in PDF_WRITERS (BILLING = invoice, receipt or bordereau)")
            .isEmpty();
    }

    @Test
    @DisplayName("every BILLING PDF writer carries the notice")
    void billingPdfWritersCarryTheNotice() throws IOException {
        for (Map.Entry<String, String> writer : PDF_WRITERS.entrySet()) {
            if ("BILLING".equals(writer.getValue())) {
                String text = source(writer.getKey());
                assertThat(text).as(writer.getKey()).contains("FiscalNotice.text(");
            }
        }
    }

    @Test
    @DisplayName("each invoice, receipt and refund-receipt method of PdfInvoiceService prints the notice")
    void everyDocumentMethodOfTheInvoiceServicePrintsIt() throws IOException {
        String text = source("PdfInvoiceService.java");
        // the three documents the patient is handed; the cash report is the till's own sheet, not a patient document
        assertThat(methodBody(text, "private byte[] renderInvoice(")).contains("fiscalNotice(w, t, invoice)");
        assertThat(methodBody(text, "public byte[] generateReceiptPdf(BillingInvoice invoice, PaymentTransaction payment, String receiptNumber,\n"
            + "                                     BigDecimal paidAsOfPayment, BigDecimal totalOverride, BigDecimal payerShareThen,\n"
            + "                                     boolean carriedOver, String receivedByName, List<InvoiceItem> paidFor,\n"
            + "                                     List<com.example.hms.payload.dto.billing.InvoicePayerShareDTO> sharesThen,"))
            .contains("fiscalNotice(w, t, invoice)");
        assertThat(methodBody(text, "String receiptNumber, String paidByName, ReversalDetails reversal,\n"
            + "                                           String approvedByName, Locale locale) {"))
            .contains("fiscalNotice(w, t, invoice)");
        // no document is opened anywhere else in the class except the cash report
        int opened = text.split("new PDDocument\\(\\)", -1).length - 1;
        int printed = text.split("fiscalNotice\\(w, t, invoice\\);", -1).length - 1;
        assertThat(opened).as("documents opened (invoice, receipt, refund receipt, cash report)").isEqualTo(printed + 1);
        assertThat(methodBody(text, "public byte[] generateCashReportPdf(")).doesNotContain("fiscalNotice(");
    }

    @Test
    @DisplayName("the bordereau CSV and the invoice e-mail body carry the notice too")
    void theNonPdfRenderersCarryIt() throws IOException {
        assertThat(source("InsurerClaimReportService.java")).contains("FiscalNotice.text(locale, batch.getTaxAttachment())");
        assertThat(source("InvoiceEmailService.java")).contains("FiscalNotice.text(messageSource, locale,");
    }

    @Test
    @DisplayName("QA D6204 (r94): every pharmacy receipt the server answers carries the hospital's tax office")
    void thePharmacyReceiptsCarryTheAttachment() throws IOException {
        // The checkout and its reprint: one receipt builder, which sets the attachment.
        String payments = source("PharmacyPaymentServiceImpl.java");
        assertThat(methodBody(payments, "private PharmacyPaymentResponseDTO toReceiptResponse(PharmacyPayment payment, "
            + "boolean withPrices,\n")).contains("dto.setTaxAttachment(PharmacyReceiptDetails.taxAttachmentOf(");
        // The counter sale: every sale the service answers (recorded, read, the day list it is reprinted from).
        String sales = source("PharmacySaleServiceImpl.java");
        int mapped = sales.split("mapper\\.toResponseDTO\\(", -1).length - 1;
        int noticed = sales.split("withNotice\\(mapper\\.toResponseDTO\\(", -1).length - 1;
        assertThat(mapped).as("sales mapped").isPositive();
        assertThat(noticed).as("every sale answered carries the attachment (withNotice)").isEqualTo(mapped);
    }

    @Test
    @DisplayName("an invoice, a bordereau and the screens that show them hand the attachment to the client")
    void theScreensAreFed() throws IOException {
        assertThat(source("BillingInvoiceMapper.java")).contains("dto.setTaxAttachment(");
        assertThat(source("InsurerClaimBatchService.java")).contains(".taxAttachment(");
    }
}

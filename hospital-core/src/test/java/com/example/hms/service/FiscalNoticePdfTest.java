package com.example.hms.service;

import com.example.hms.enums.InvoiceRefundStatus;
import com.example.hms.enums.PaymentMethod;
import com.example.hms.enums.PaymentStatus;
import com.example.hms.enums.TaxAttachment;
import com.example.hms.i18n.TestMessageSources;
import com.example.hms.model.BillingInvoice;
import com.example.hms.model.Hospital;
import com.example.hms.model.InvoiceRefund;
import com.example.hms.model.PaymentTransaction;
import com.example.hms.model.Patient;
import com.example.hms.payload.dto.billing.InsurerClaimBatchDTO;
import com.example.hms.payload.dto.billing.InsurerClaimLineDTO;
import com.example.hms.service.billing.HospitalBillingPolicyService;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mockito;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Scorecard M6: every invoice, receipt, refund receipt and bordereau e-Keneya renders says it is not the certified
 * invoice (FEC) of a hospital attached to the DGE or a DME. The softer « Document de gestion » when the attachment is
 * unknown; nothing for the RSI and the CME. In French, English and Spanish.
 */
@DisplayName("Fiscal notice: management document, not a certified invoice")
class FiscalNoticePdfTest {

    private static final String FR_FEC = "ne vaut pas facture certifiée (FEC)";
    private static final String FR_CAISSE = "délivrée par la caisse de l’établissement";

    private final HospitalBillingPolicyService policy = Mockito.mock(HospitalBillingPolicyService.class);
    private final PdfInvoiceService invoices = new PdfInvoiceService(TestMessageSources.bundles());
    private final PdfClaimBordereauService bordereaux = new PdfClaimBordereauService(TestMessageSources.bundles());
    private final BillingInvoice invoice = invoice();

    FiscalNoticePdfTest() {
        invoices.setBillingPolicy(policy);
    }

    private static String textOf(byte[] pdf) throws Exception {
        try (PDDocument doc = PDDocument.load(pdf)) {
            return new PDFTextStripper().getText(doc).replaceAll("\\s+", " ");
        }
    }

    private static BillingInvoice invoice() {
        Hospital hospital = new Hospital();
        hospital.setId(UUID.randomUUID());
        hospital.setName("Clinique Test");
        Patient patient = Patient.builder().firstName("Boureima").lastName("Demo-Caisse").build();
        patient.setId(UUID.randomUUID());
        BillingInvoice invoice = BillingInvoice.builder().hospital(hospital).patient(patient)
            .invoiceNumber("CHWF-2026-000013").invoiceDate(LocalDate.of(2026, 11, 14))
            .dueDate(LocalDate.of(2026, 11, 14)).totalAmount(new BigDecimal("1500")).amountPaid(new BigDecimal("1500"))
            .build();
        invoice.setId(UUID.randomUUID());
        return invoice;
    }

    private void attachment(TaxAttachment value) {
        Mockito.when(policy.taxAttachment(invoice.getHospital().getId())).thenReturn(value);
    }

    private PaymentTransaction payment() {
        PaymentTransaction payment = PaymentTransaction.builder().amount(new BigDecimal("1500.00"))
            .paymentDate(LocalDate.of(2026, 11, 14)).paymentMethod(PaymentMethod.CASH)
            .status(PaymentStatus.CONFIRMED).build();
        payment.setId(UUID.randomUUID());
        return payment;
    }

    private InvoiceRefund refund() {
        return InvoiceRefund.builder().invoice(invoice).amount(new BigDecimal("500.00"))
            .method(PaymentMethod.CASH).status(InvoiceRefundStatus.PAID).receiptSeq(1)
            .receiptNumber("CHWF-2026-000013-RB1").paidAt(LocalDateTime.of(2026, 11, 17, 15, 30)).build();
    }

    private String bordereau(TaxAttachment value, Locale locale) throws Exception {
        InsurerClaimBatchDTO batch = InsurerClaimBatchDTO.builder().taxAttachment(value).payerName("Mutuelle Test")
            .periodFrom(LocalDate.of(2026, 11, 1)).periodTo(LocalDate.of(2026, 11, 30))
            .lines(List.of(InsurerClaimLineDTO.builder().patientName("Awa").invoiceNumber("F-1").build())).build();
        return textOf(bordereaux.render(batch, "Clinique Test", locale));
    }

    private List<String> everyRenderedDocument(Locale locale) throws Exception {
        return List.of(
            textOf(invoices.generateInvoicePdf(invoice, List.of(), locale)),
            textOf(invoices.generateMailedInvoicePdf(invoice, List.of(), List.of(), List.of(), locale)),
            textOf(invoices.generateReceiptPdf(invoice, payment(), locale)),
            textOf(invoices.generateRefundReceiptPdf(invoice, refund(), "CHWF-2026-000013-RB1", "Awa", locale)));
    }

    @ParameterizedTest
    @EnumSource(value = TaxAttachment.class, names = {"DGE", "DME"})
    @DisplayName("DGE and DME: the invoice, the mailed copy, the receipt, the refund receipt and the bordereau say not FEC")
    void certifiedInvoiceHospitalsGetTheFullNotice(TaxAttachment value) throws Exception {
        attachment(value);
        for (String text : everyRenderedDocument(Locale.FRENCH)) {
            assertThat(text).contains("Document de gestion", FR_FEC, FR_CAISSE);
        }
        assertThat(bordereau(value, Locale.FRENCH)).contains("Document de gestion", FR_FEC, FR_CAISSE);
    }

    @Test
    @DisplayName("unknown: the softer « Document de gestion » only, on every document")
    void unknownGetsTheSoftNotice() throws Exception {
        attachment(TaxAttachment.UNKNOWN);
        for (String text : everyRenderedDocument(Locale.FRENCH)) {
            assertThat(text).contains("Document de gestion").doesNotContain(FR_FEC);
        }
        assertThat(bordereau(TaxAttachment.UNKNOWN, Locale.FRENCH)).contains("Document de gestion")
            .doesNotContain(FR_FEC);
    }

    @ParameterizedTest
    @EnumSource(value = TaxAttachment.class, names = {"RSI", "CME"})
    @DisplayName("RSI and CME: no notice at all")
    void smallTaxpayersGetNone(TaxAttachment value) throws Exception {
        attachment(value);
        for (String text : everyRenderedDocument(Locale.FRENCH)) {
            assertThat(text).doesNotContain("Document de gestion").doesNotContain(FR_FEC);
        }
        assertThat(bordereau(value, Locale.FRENCH)).doesNotContain("Document de gestion");
    }

    @Test
    @DisplayName("a renderer with no policy source and a bordereau with no attachment print the unknown notice")
    void missingAttachmentIsUnknownNotNothing() throws Exception {
        PdfInvoiceService byHand = new PdfInvoiceService(TestMessageSources.bundles());
        assertThat(textOf(byHand.generateInvoicePdf(invoice, List.of(), Locale.FRENCH)))
            .contains("Document de gestion");
        assertThat(bordereau(null, Locale.FRENCH)).contains("Document de gestion");
    }

    @Test
    @DisplayName("English and Spanish carry the same notice")
    void englishAndSpanish() throws Exception {
        attachment(TaxAttachment.DGE);
        assertThat(textOf(invoices.generateInvoicePdf(invoice, List.of(), Locale.ENGLISH)))
            .contains("Management document", "not a certified invoice (FEC)");
        assertThat(textOf(invoices.generateInvoicePdf(invoice, List.of(), Locale.forLanguageTag("es"))))
            .contains("Documento de gestión", "factura certificada (FEC)");
        assertThat(bordereau(TaxAttachment.DME, Locale.ENGLISH)).contains("not a certified invoice (FEC)");
    }
}

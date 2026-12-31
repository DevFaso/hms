package com.example.hms.service;

import com.example.hms.enums.InvoiceAdjustmentType;
import com.example.hms.enums.InvoiceStatus;
import com.example.hms.enums.ItemCategory;
import com.example.hms.enums.PaymentMethod;
import com.example.hms.enums.PaymentStatus;
import com.example.hms.i18n.TestMessageSources;
import com.example.hms.model.BillingInvoice;
import com.example.hms.model.Hospital;
import com.example.hms.model.InvoiceAdjustment;
import com.example.hms.model.InvoiceItem;
import com.example.hms.model.Patient;
import com.example.hms.model.PaymentTransaction;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA r127 (B-01, B-12) guard: on every paper that prints a line's amounts after a credit note, what is PRINTED adds
 * up. The figures are read back from the PDF's own text, never from the code that wrote them:
 * <ul>
 *   <li>a line's total less its credit note is what it still bills, and that is its insurer part plus its patient
 *       part;</li>
 *   <li>the lines, less the adjustments printed, are the total printed;</li>
 *   <li>the insurer parts are the insurer's share printed, and the patient parts (less the discounts) the
 *       patient's share printed;</li>
 *   <li>a credit note is named on the line it lowers.</li>
 * </ul>
 * The receipt used to print « line total less the insurer's part » as the patient's part of a credited act (18 000
 * for 5 500) and never named the credit note; the invoice named it only under the lines.
 */
class BillingDocumentAmountsGuardTest {

    private static final String M = "([\\d,]+) F CFA";
    private static final LocalDateTime ISSUED = LocalDateTime.of(2026, 12, 31, 8, 0);

    private PdfInvoiceService service;
    private BillingInvoice invoice;
    private final List<InvoiceItem> lines = new ArrayList<>();
    private final List<InvoiceAdjustment> adjustments = new ArrayList<>();
    private final Map<UUID, BigDecimal> payerByLine = new HashMap<>();

    @BeforeEach
    void setUp() {
        service = new PdfInvoiceService(TestMessageSources.bundles());
        Hospital hospital = new Hospital();
        hospital.setId(UUID.randomUUID());
        hospital.setName("Clinique fictive");
        Patient patient = Patient.builder().firstName("Patient").lastName("Fictif").build();
        patient.setId(UUID.randomUUID());
        invoice = BillingInvoice.builder().patient(patient).hospital(hospital).invoiceNumber("TNM-2026-000196")
            .invoiceDate(LocalDate.of(2026, 12, 31)).dueDate(LocalDate.of(2027, 1, 30))
            .status(InvoiceStatus.SENT).amountPaid(BigDecimal.ZERO).build();
        invoice.setId(UUID.randomUUID());
    }

    /* ------------------------------------------------------------ fixture */

    private InvoiceItem line(String words, int quantity, String unit, String payer) {
        InvoiceItem line = InvoiceItem.builder().itemDescription(words).itemCategory(ItemCategory.SERVICE)
            .quantity(quantity).unitPrice(new BigDecimal(unit))
            .totalPrice(new BigDecimal(unit).multiply(BigDecimal.valueOf(quantity)))
            .payerShareAmount(new BigDecimal(payer)).build();
        line.setId(UUID.randomUUID());
        line.setCreatedAt(ISSUED.plusSeconds(lines.size()));
        lines.add(line);
        if (line.getPayerShareAmount().signum() > 0) {
            payerByLine.put(line.getId(), line.getPayerShareAmount());
        }
        return line;
    }

    private InvoiceAdjustment adjustment(InvoiceAdjustmentType type, InvoiceItem on, String amount, String number) {
        InvoiceAdjustment adjustment = InvoiceAdjustment.builder().invoice(invoice).invoiceItem(on).type(type)
            .amount(new BigDecimal(amount)).reason("Motif saisi au guichet").creditNoteNumber(number).build();
        adjustment.setId(UUID.randomUUID());
        adjustment.setCreatedAt(ISSUED.plusHours(1));
        adjustments.add(adjustment);
        return adjustment;
    }

    /** The invoice's own totals, as the service keeps them: lines less adjustments; the payers' share as given. */
    private void totals() {
        BigDecimal total = lines.stream().map(InvoiceItem::getTotalPrice).reduce(BigDecimal.ZERO, BigDecimal::add)
            .subtract(adjustments.stream().map(InvoiceAdjustment::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add));
        invoice.setTotalAmount(total);
        invoice.setPayerShareTotal(payerByLine.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add));
    }

    private PaymentTransaction payment(String amount) {
        PaymentTransaction payment = PaymentTransaction.builder().amount(new BigDecimal(amount))
            .paymentDate(LocalDate.of(2026, 12, 31)).paymentMethod(PaymentMethod.CASH)
            .status(PaymentStatus.CONFIRMED).confirmedAt(ISSUED.plusHours(2))
            .invoiceTotalAtReceipt(invoice.getTotalAmount()).build();
        payment.setId(UUID.randomUUID());
        return payment;
    }

    private String receipt(Map<UUID, BigDecimal> payerByLineThen, Locale locale) throws Exception {
        PaymentTransaction payment = payment("1000");
        return textOf(service.generateReceiptPdf(invoice, payment, invoice.getInvoiceNumber() + "-R1",
            payment.getAmount(), null, invoice.getPayerShareTotal(), false, "Caissier Fictif",
            new PdfInvoiceService.ReceiptLines(lines, adjustments, payerByLineThen), List.of(), locale));
    }

    private String invoicePdf(Locale locale) throws Exception {
        return textOf(service.generateInvoicePdf(invoice, lines, List.of(), adjustments, List.of(), locale));
    }

    /** The PDF's text on one line, single spaces: a wrapped paragraph reads as it was written. */
    private static String textOf(byte[] pdf) throws Exception {
        try (PDDocument doc = PDDocument.load(pdf)) {
            return new PDFTextStripper().getText(doc).replaceAll("[\\s\\u00a0\\u202f]+", " ");
        }
    }

    /* ------------------------------------------------- reading the paper */

    private static long money(String printed) {
        return Long.parseLong(printed.replace(",", ""));
    }

    private static long printed(String text, String label) {
        Matcher m = Pattern.compile(Pattern.quote(label) + " " + M).matcher(text);
        assertThat(m.find()).as("« %s » is printed", label).isTrue();
        return money(m.group(1));
    }

    /** What a receipt prints under « Paid for », read back from its text (English). */
    private record ReceiptRead(long billed, long insurer, long patient, long listedAdjustments, long discounts,
                               int linesWithParts, int linesCredited, int linesPrinted) {
    }

    private static ReceiptRead readReceipt(String whole) {
        int from = whole.indexOf("Paid for:");
        int to = whole.indexOf("Amount received");
        assertThat(from).isNotNegative();
        assertThat(to).isGreaterThan(from);
        String text = whole.substring(from, to);
        long billed = 0;
        long insurer = 0;
        long patient = 0;
        int withParts = 0;
        int credited = 0;
        int printed = 0;
        // The most specific wording first; what is read is taken out, so nothing is read twice.
        Matcher creditedShared = Pattern.compile("\\(x\\d+\\): " + M + ", Credit note[^:]*: -" + M
            + ", still billed " + M + ", insurer share " + M + ", patient share " + M).matcher(text);
        StringBuilder rest = new StringBuilder();
        while (creditedShared.find()) {
            long gross = money(creditedShared.group(1));
            long credit = money(creditedShared.group(2));
            long still = money(creditedShared.group(3));
            long payer = money(creditedShared.group(4));
            long own = money(creditedShared.group(5));
            assertThat(gross - credit).as("a line's total less its credit note is what it still bills")
                .isEqualTo(still);
            assertThat(payer + own).as("the two parts of a credited line are what it still bills").isEqualTo(still);
            billed += still;
            insurer += payer;
            patient += own;
            withParts++;
            credited++;
            printed++;
            creditedShared.appendReplacement(rest, "#");
        }
        creditedShared.appendTail(rest);
        text = rest.toString();

        Matcher creditedOnly = Pattern.compile("\\(x\\d+\\): " + M + ", Credit note[^:]*: -" + M
            + ", still billed " + M).matcher(text);
        rest = new StringBuilder();
        while (creditedOnly.find()) {
            long still = money(creditedOnly.group(3));
            assertThat(money(creditedOnly.group(1)) - money(creditedOnly.group(2))).isEqualTo(still);
            billed += still;
            patient += still;
            credited++;
            printed++;
            creditedOnly.appendReplacement(rest, "#");
        }
        creditedOnly.appendTail(rest);
        text = rest.toString();

        Matcher shared = Pattern.compile("\\(x\\d+\\): " + M + ", insurer share " + M + ", patient share " + M)
            .matcher(text);
        rest = new StringBuilder();
        while (shared.find()) {
            long gross = money(shared.group(1));
            assertThat(money(shared.group(2)) + money(shared.group(3)))
                .as("the two parts of a line are its total").isEqualTo(gross);
            billed += gross;
            insurer += money(shared.group(2));
            patient += money(shared.group(3));
            withParts++;
            printed++;
            shared.appendReplacement(rest, "#");
        }
        shared.appendTail(rest);
        text = rest.toString();

        Matcher more = Pattern.compile("more line\\(s\\), listed on the invoice: " + M
            + "(?:, Credit note[^:]*: -" + M + ", still billed " + M + ")?"
            + "(?:, insurer share " + M + ", patient share " + M + ")?").matcher(text);
        rest = new StringBuilder();
        while (more.find()) {
            long still = money(more.group(1));
            if (more.group(2) != null) {
                still = money(more.group(3));
                assertThat(money(more.group(1)) - money(more.group(2)))
                    .as("the summed lines' total less their credit notes is what they still bill").isEqualTo(still);
            }
            billed += still;
            if (more.group(4) != null) {
                assertThat(money(more.group(4)) + money(more.group(5)))
                    .as("the two parts of the summed lines are what they still bill").isEqualTo(still);
                insurer += money(more.group(4));
                patient += money(more.group(5));
            } else {
                patient += still;
            }
            more.appendReplacement(rest, "#");
        }
        more.appendTail(rest);
        text = rest.toString();

        Matcher plain = Pattern.compile("\\(x\\d+\\): " + M).matcher(text);
        rest = new StringBuilder();
        while (plain.find()) {
            billed += money(plain.group(1));
            patient += money(plain.group(1));
            printed++;
            plain.appendReplacement(rest, "#");
        }
        plain.appendTail(rest);
        text = rest.toString();

        long listed = 0;
        long discounts = 0;
        Matcher adjustment = Pattern.compile("(Discount|Waiver|Credit note)[^:#]*: -" + M).matcher(text);
        while (adjustment.find()) {
            listed += money(adjustment.group(2));
            if (!"Credit note".equals(adjustment.group(1))) {
                discounts += money(adjustment.group(2));
            }
        }
        return new ReceiptRead(billed, insurer, patient, listed, discounts, withParts, credited, printed);
    }

    private static void assertReceiptAddsUp(String text, ReceiptRead read) {
        long total = printed(text, "Grand Total:");
        assertThat(read.billed() - read.listedAdjustments())
            .as("the lines printed, less the adjustments printed, are the total printed").isEqualTo(total);
        if (read.linesWithParts() > 0) {
            long insurerShare = printed(text, "Insurer's share:");
            long patientShare = printed(text, "Patient's share:");
            assertThat(read.insurer()).as("the insurer parts printed are the insurer's share printed")
                .isEqualTo(insurerShare);
            assertThat(read.patient() - read.listedAdjustments())
                .as("the patient parts printed, less the adjustments printed, are the patient's share printed")
                .isEqualTo(patientShare);
            assertThat(insurerShare + patientShare).isEqualTo(total);
        }
    }

    /* ----------------------------------------------------------- receipts */

    /** R127-B-01, the first invoice of the report: 2 ultrasounds, one credited, 7 000 left to the insurer. */
    @Test
    void aReceiptAfterACreditNoteOnAnInsuredActAddsUpAndNamesTheCreditNote() throws Exception {
        InvoiceItem ultrasound = line("Echographie", 2, "12500", "7000");
        line("Créatinine", 1, "2500", "2250");
        line("Consultation spécialiste", 1, "5000", "4500");
        adjustment(InvoiceAdjustmentType.CREDIT_NOTE, ultrasound, "12500", "TNM-AV-2026-000012");
        totals();

        String text = receipt(payerByLine, Locale.ENGLISH);
        ReceiptRead read = readReceipt(text);

        assertThat(text).contains("Echographie (x2): 25,000 F CFA, Credit note no. TNM-AV-2026-000012: "
            + "-12,500 F CFA, still billed 12,500 F CFA, insurer share 7,000 F CFA, patient share 5,500 F CFA")
            // What the receipt used to print as the patient's part of that act: its total less the insurer's part.
            .doesNotContain("18,000")
            // The typed reason stays off the paper the patient keeps.
            .doesNotContain("Motif saisi au guichet");
        assertThat(read.linesCredited()).isEqualTo(1);
        assertThat(read.linesWithParts()).isEqualTo(3);
        assertReceiptAddsUp(text, read);
        assertThat(printed(text, "Grand Total:")).isEqualTo(20_000);
        assertThat(printed(text, "Patient's share:")).isEqualTo(6_250);
    }

    /** R127-B-01: with no insurer the acts added up to 27 000 beside a total of 14 500, with no word of why. */
    @Test
    void aReceiptAfterACreditNoteWithNoInsurerAddsUpAndNamesTheCreditNote() throws Exception {
        InvoiceItem ultrasound = line("Echographie", 2, "12500", "0");
        line("Consultation", 1, "2000", "0");
        adjustment(InvoiceAdjustmentType.CREDIT_NOTE, ultrasound, "12500", "TNM-AV-2026-000013");
        totals();

        String text = receipt(payerByLine, Locale.ENGLISH);
        ReceiptRead read = readReceipt(text);

        assertThat(text).contains("Credit note no. TNM-AV-2026-000013: -12,500 F CFA, still billed 12,500 F CFA");
        assertThat(read.linesCredited()).isEqualTo(1);
        assertReceiptAddsUp(text, read);
        assertThat(printed(text, "Grand Total:")).isEqualTo(14_500);
    }

    /** R127-B-01: an act cancelled and credited in full was printed at its full price, as something paid for. */
    @Test
    void anActCreditedInFullIsPrintedAsNoLongerBilled() throws Exception {
        InvoiceItem crp = line("CRP", 1, "4000", "0");
        line("Echographie", 1, "12500", "10000");
        adjustment(InvoiceAdjustmentType.CREDIT_NOTE, crp, "4000", "TNM-AV-2026-000014");
        totals();

        String text = receipt(payerByLine, Locale.ENGLISH);

        assertThat(text).contains("CRP (x1): 4,000 F CFA, Credit note no. TNM-AV-2026-000014: -4,000 F CFA, "
            + "still billed 0 F CFA");
        assertReceiptAddsUp(text, readReceipt(text));
    }

    /** A discount lowers the patient's share only and names no line: it is listed under the lines. */
    @Test
    void aDiscountAndTwoCreditNotesOnOneLineStillAddUp() throws Exception {
        InvoiceItem dressing = line("Pansement", 3, "2000", "2000");
        line("Analyse", 2, "3000", "4800");
        adjustment(InvoiceAdjustmentType.CREDIT_NOTE, dressing, "2000", "TNM-AV-2026-000020");
        adjustment(InvoiceAdjustmentType.CREDIT_NOTE, dressing, "1000", "TNM-AV-2026-000021");
        adjustment(InvoiceAdjustmentType.DISCOUNT, null, "500", null);
        totals();

        String text = receipt(payerByLine, Locale.ENGLISH);
        ReceiptRead read = readReceipt(text);

        assertThat(text).contains("Credit note no. TNM-AV-2026-000020, TNM-AV-2026-000021: -3,000 F CFA",
            "Discount: -500 F CFA");
        assertThat(read.discounts()).isEqualTo(500);
        assertReceiptAddsUp(text, read);
    }

    /**
     * Past the lines a receipt names, the rest is summed on what those lines still bill. Review of #1947: the
     * summed patient part was counted before their credit notes (3 000 billed, 1 000 credited, 1 600 insured
     * printed « patient 1 400 » for 400).
     */
    @Test
    void aLongReceiptSumsTheLinesItDoesNotNameOnWhatTheyStillBill() throws Exception {
        for (int i = 1; i <= 11; i++) {
            line("Acte " + i, 1, "1000", "800");
        }
        adjustment(InvoiceAdjustmentType.CREDIT_NOTE, lines.get(1), "1000", "TNM-AV-2026-000030");
        payerByLine.remove(lines.get(1).getId());
        adjustment(InvoiceAdjustmentType.CREDIT_NOTE, lines.get(10), "1000", "TNM-AV-2026-000031");
        payerByLine.remove(lines.get(10).getId());
        totals();

        String text = receipt(payerByLine, Locale.ENGLISH);
        ReceiptRead read = readReceipt(text);

        assertThat(text).contains("and 3 more line(s), listed on the invoice: 3,000 F CFA, Credit note no. TNM-AV-2026-000031: "
            + "-1,000 F CFA, still billed 2,000 F CFA, insurer share 1,600 F CFA, patient share 400 F CFA")
            .doesNotContain("patient share 1,400");
        // Summed with its lines, the credit note is not taken off a second time under them.
        assertThat(read.listedAdjustments()).isZero();
        assertThat(read.linesPrinted()).isEqualTo(8);
        assertReceiptAddsUp(text, read);
        assertThat(receipt(payerByLine, Locale.FRENCH)).contains("et 3 autre(s) ligne(s), détaillée(s) sur la "
            + "facture : 3 000 F CFA, Avoir n° TNM-AV-2026-000031 : -1 000 F CFA, reste facturé 2 000 F CFA, part assureur 1 600 F CFA, "
            + "part patient 400 F CFA");
        assertThat(receipt(payerByLine, Locale.forLanguageTag("es"))).contains("Nota de crédito n.º TNM-AV-2026-000031: -1.000 F CFA, "
            + "queda facturado 2.000 F CFA, parte del seguro 1.600 F CFA, parte del paciente 400 F CFA");
    }

    /** The same with no insurer, and with no credit note among the summed lines, plus a discount. */
    @Test
    void aLongReceiptAddsUpWithNoInsurerAndWithADiscount() throws Exception {
        for (int i = 1; i <= 10; i++) {
            line("Acte " + i, 2, "500", "0");
        }
        adjustment(InvoiceAdjustmentType.CREDIT_NOTE, lines.get(9), "500", "TNM-AV-2026-000032");
        adjustment(InvoiceAdjustmentType.DISCOUNT, null, "300", null);
        totals();

        String text = receipt(payerByLine, Locale.ENGLISH);
        ReceiptRead read = readReceipt(text);

        assertThat(text).contains("and 2 more line(s), listed on the invoice: 2,000 F CFA, Credit note no. TNM-AV-2026-000032: "
            + "-500 F CFA, still billed 1,500 F CFA", "Discount: -300 F CFA");
        assertThat(read.listedAdjustments()).isEqualTo(300);
        assertReceiptAddsUp(text, read);
        assertThat(printed(text, "Grand Total:")).isEqualTo(9_200);

        adjustments.remove(0);
        totals();
        String plain = receipt(payerByLine, Locale.ENGLISH);
        assertThat(plain).contains("and 2 more line(s), listed on the invoice: 2,000 F CFA")
            .doesNotContain("Credit note");
        assertReceiptAddsUp(plain, readReceipt(plain));
    }

    /**
     * When the split of the receipt's moment is not known, or is not the split of the share printed, no per-line
     * part is printed: the totals give both shares, and nothing on the paper contradicts them.
     */
    @Test
    void partsThatAreNotTheSplitOfTheSharePrintedAreNotPrinted() throws Exception {
        InvoiceItem ultrasound = line("Echographie", 2, "12500", "7000");
        line("Créatinine", 1, "2500", "2250");
        adjustment(InvoiceAdjustmentType.CREDIT_NOTE, ultrasound, "12500", "TNM-AV-2026-000040");
        totals();
        Map<UUID, BigDecimal> stale = new HashMap<>(payerByLine);
        stale.put(ultrasound.getId(), new BigDecimal("20000"));

        for (Map<UUID, BigDecimal> split : java.util.Arrays.asList(null, stale)) {
            String text = receipt(split, Locale.ENGLISH);
            ReceiptRead read = readReceipt(text);

            assertThat(text).doesNotContain("insurer share", "patient share");
            assertThat(read.linesWithParts()).isZero();
            assertThat(printed(text, "Insurer's share:")).isEqualTo(9_250);
            assertReceiptAddsUp(text, read);
        }
    }

    /** With no credit note the receipt reads as before, and adds up. */
    @Test
    void aReceiptWithNoCreditNoteNamesNoneAndAddsUp() throws Exception {
        line("Echographie", 2, "12500", "20000");
        line("Consultation", 1, "2000", "0");
        totals();

        String text = receipt(payerByLine, Locale.ENGLISH);

        assertThat(text).contains("Echographie (x2): 25,000 F CFA, insurer share 20,000 F CFA, patient share "
            + "5,000 F CFA", "Consultation (x1): 2,000 F CFA").doesNotContain("Credit note", "still billed");
        assertReceiptAddsUp(text, readReceipt(text));
    }

    @Test
    void theReceiptNamesTheCreditNoteInFrenchAndSpanishToo() throws Exception {
        InvoiceItem ultrasound = line("Echographie", 2, "12500", "7000");
        adjustment(InvoiceAdjustmentType.CREDIT_NOTE, ultrasound, "12500", "TNM-AV-2026-000012");
        totals();

        assertThat(receipt(payerByLine, Locale.FRENCH)).contains("Echographie (x2) : 25 000 F CFA, Avoir n° "
            + "TNM-AV-2026-000012 : -12 500 F CFA, reste facturé 12 500 F CFA, part assureur 7 000 F CFA, "
            + "part patient 5 500 F CFA");
        assertThat(receipt(payerByLine, Locale.forLanguageTag("es"))).contains("queda facturado 12.500 F CFA, "
            + "parte del seguro 7.000 F CFA, parte del paciente 5.500 F CFA");
    }

    /* ------------------------------------------------------------ invoice */

    /** The invoice's lines: each credited line says so on the line, and the parts printed add up to the totals. */
    @Test
    void theInvoiceNamesTheCreditNoteOnItsLineAndItsPartsAddUp() throws Exception {
        InvoiceItem ultrasound = line("Echographie", 2, "12500", "10000");
        line("Analyse", 1, "4000", "3600");
        adjustment(InvoiceAdjustmentType.CREDIT_NOTE, ultrasound, "12500", "TNM-AV-2026-000050");
        adjustment(InvoiceAdjustmentType.DISCOUNT, null, "400", null);
        totals();

        String text = invoicePdf(Locale.ENGLISH);

        Matcher onLine = Pattern.compile("Credit note no\\. TNM-AV-2026-000050: -" + M + " · Still billed: " + M
            + " Insurer: " + M + " · Patient: " + M).matcher(text);
        assertThat(onLine.find()).as("the credit note, then the two parts, under the credited line").isTrue();
        assertThat(25_000 - money(onLine.group(1))).isEqualTo(money(onLine.group(2)));
        assertThat(money(onLine.group(3)) + money(onLine.group(4))).isEqualTo(money(onLine.group(2)));

        long insurer = 0;
        long patient = 0;
        Matcher parts = Pattern.compile("Insurer: " + M + " · Patient: " + M).matcher(text);
        while (parts.find()) {
            insurer += money(parts.group(1));
            patient += money(parts.group(2));
        }
        long listed = 0;
        long discounts = 0;
        Matcher listedBelow = Pattern.compile("(Discount|Waiver|Credit note)[^:(]*\\([^)]*\\): -" + M).matcher(text);
        while (listedBelow.find()) {
            listed += money(listedBelow.group(2));
            discounts += "Credit note".equals(listedBelow.group(1)) ? 0 : money(listedBelow.group(2));
        }
        long total = printed(text, "Grand Total:");
        assertThat(25_000 + 4_000 - listed).as("the lines less the adjustments listed are the total").isEqualTo(total);
        assertThat(insurer).isEqualTo(printed(text, "Insurer's share:"));
        assertThat(patient - discounts).isEqualTo(printed(text, "Patient's share:"));
        assertThat(insurer + patient - discounts).isEqualTo(total);
    }

    /** With no insurer the invoice printed nothing under a credited line; it now names the credit note there. */
    @Test
    void theInvoiceOfAnUninsuredPatientNamesTheCreditNoteOnItsLineToo() throws Exception {
        InvoiceItem ultrasound = line("Echographie", 2, "12500", "0");
        line("Consultation", 1, "2000", "0");
        adjustment(InvoiceAdjustmentType.CREDIT_NOTE, ultrasound, "5000", "TNM-AV-2026-000051");
        totals();

        String english = invoicePdf(Locale.ENGLISH);
        assertThat(english).contains("Credit note no. TNM-AV-2026-000051: -5,000 F CFA · Still billed: 20,000 F CFA")
            .doesNotContain("Insurer:");
        assertThat(printed(english, "Grand Total:")).isEqualTo(25_000 + 2_000 - 5_000);
        assertThat(invoicePdf(Locale.FRENCH))
            .contains("Avoir n° TNM-AV-2026-000051 : -5 000 F CFA · Reste facturé : 20 000 F CFA");
        assertThat(invoicePdf(Locale.forLanguageTag("es")))
            .contains("Nota de crédito n.º TNM-AV-2026-000051: -5.000 F CFA · Queda facturado: 20.000 F CFA");
    }

    /** A credit note reversed since no longer lowers the line, on the line as under it. */
    @Test
    void aReversedCreditNoteIsNotPrintedOnTheInvoiceLine() throws Exception {
        InvoiceItem ultrasound = line("Echographie", 2, "12500", "0");
        InvoiceAdjustment reversed = adjustment(InvoiceAdjustmentType.CREDIT_NOTE, ultrasound, "5000",
            "TNM-AV-2026-000052");
        reversed.setReversedAt(ISSUED.plusHours(3));
        invoice.setTotalAmount(new BigDecimal("25000"));

        assertThat(invoicePdf(Locale.ENGLISH)).doesNotContain("Still billed");
    }
}

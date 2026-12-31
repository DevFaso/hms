package com.example.hms.service.billing;

import com.example.hms.enums.InvoiceStatus;
import com.example.hms.enums.ItemCategory;
import com.example.hms.enums.PriceListCategory;
import com.example.hms.model.BillingInvoice;
import com.example.hms.model.InvoiceItem;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA r127: care billed and paid on an invoice that names no visit was billed again on the visit's draft. Such a line
 * is counted, under narrower rules than a line of the visit's own invoices, and the checkout is told which lines it
 * counted so that each is recorded as that visit's and never counted for another.
 */
class VisitAlreadyBilledNamingNoVisitTest {

    private static final String TEST = "Numération formule sanguine";

    private static InvoiceItem besideLine(String words, UUID itemId, int quantity) {
        InvoiceItem line = InvoiceItem.builder().itemDescription(words).itemCategory(ItemCategory.LAB_TEST)
            .quantity(quantity).unitPrice(new BigDecimal("3850"))
            .totalPrice(new BigDecimal("3850").multiply(BigDecimal.valueOf(quantity)))
            .priceListItemId(itemId).build();
        line.setId(UUID.randomUUID());
        return line;
    }

    private static VisitAlreadyBilled.Pending ordered(String words, UUID itemId, int quantity) {
        TariffResolver.Tariff tariff = itemId == null ? null
            : new TariffResolver.Tariff(itemId, UUID.randomUUID(), words, new BigDecimal("3850"));
        return new VisitAlreadyBilled.Pending(new VisitChargeSource.VisitCharge(words, null, ItemCategory.LAB_TEST,
            quantity, new BigDecimal("3850"), null, tariff, null, UUID.randomUUID(), null),
            BillableOrderType.LAB_ORDER);
    }

    private static VisitAlreadyBilled visitWithNothingInvoiced() {
        return new VisitAlreadyBilled(List.of(), null, id -> PriceListCategory.LAB_TEST);
    }

    /** The defect: the test paid at the till, on an invoice that names no visit, was billed again at checkout. */
    @Test
    void aTestPaidOnAnInvoiceNamingNoVisitIsNotBilledAgain() {
        UUID item = UUID.randomUUID();
        InvoiceItem paid = besideLine(TEST, item, 1);
        VisitAlreadyBilled visit = visitWithNothingInvoiced().alsoCountNamingNoVisit(List.of(paid), Map.of());

        int[] left = visit.unitsLeft(List.of(ordered(TEST, item, 1)));

        assertThat(left).containsExactly(0);
        assertThat(visit.usedNamingNoVisit()).containsExactly(paid);
    }

    /** Typed at the till with the same words: counted too, and reported. */
    @Test
    void aTypedLineWithTheSameWordsIsCounted() {
        InvoiceItem paid = besideLine("numeration  FORMULE sanguine", null, 1);
        VisitAlreadyBilled visit = visitWithNothingInvoiced().alsoCountNamingNoVisit(List.of(paid), Map.of());

        assertThat(visit.unitsLeft(List.of(ordered(TEST, UUID.randomUUID(), 1)))).containsExactly(0);
        assertThat(visit.usedNamingNoVisit()).containsExactly(paid);
    }

    /** Never a charge lost: one unit paid covers one unit, the second test ordered is billed. */
    @Test
    void oneUnitPaidCoversOneUnitOnly() {
        UUID item = UUID.randomUUID();
        VisitAlreadyBilled visit = visitWithNothingInvoiced()
            .alsoCountNamingNoVisit(List.of(besideLine(TEST, item, 1)), Map.of());

        int[] left = visit.unitsLeft(List.of(ordered(TEST, item, 1), ordered(TEST, item, 1)));

        assertThat(left[0] + left[1]).isEqualTo(1);
    }

    /** Never a charge lost: a line that bills something else covers nothing and is not reported as counted. */
    @Test
    void anotherItemIsNotCountedAndNotReported() {
        InvoiceItem paid = besideLine(TEST, UUID.randomUUID(), 1);
        VisitAlreadyBilled visit = visitWithNothingInvoiced().alsoCountNamingNoVisit(List.of(paid), Map.of());

        assertThat(visit.unitsLeft(List.of(ordered(TEST, UUID.randomUUID(), 1)))).containsExactly(1);
        assertThat(visit.usedNamingNoVisit()).isEmpty();
    }

    /** Never a charge lost: a line its credit note emptied bills nothing any more, so the care is billed. */
    @Test
    void aLineCreditedInFullCoversNothing() {
        UUID item = UUID.randomUUID();
        InvoiceItem paid = besideLine(TEST, item, 1);
        VisitAlreadyBilled visit = visitWithNothingInvoiced()
            .alsoCountNamingNoVisit(List.of(paid), Map.of(paid.getId(), new BigDecimal("3850")));

        assertThat(visit.unitsLeft(List.of(ordered(TEST, item, 1)))).containsExactly(1);
        assertThat(visit.usedNamingNoVisit()).isEmpty();
    }

    /** A credit note that took one of two acts off leaves one act to count. */
    @Test
    void aLineCreditedInPartCoversTheActsItStillBills() {
        UUID item = UUID.randomUUID();
        InvoiceItem paid = besideLine(TEST, item, 2);
        VisitAlreadyBilled visit = visitWithNothingInvoiced()
            .alsoCountNamingNoVisit(List.of(paid), Map.of(paid.getId(), new BigDecimal("3850")));

        assertThat(visit.unitsLeft(List.of(ordered(TEST, item, 2)))).containsExactly(1);
    }

    /**
     * « One consultation fee per episode » speaks of the visit's own invoices: a consultation paid on an invoice
     * naming no visit, in other words and on another item, does not cover the visit's consultation.
     */
    @Test
    void theOneFeeRuleIsNotAppliedToAnInvoiceNamingNoVisit() {
        UUID paidItem = UUID.randomUUID();
        UUID visitItem = UUID.randomUUID();
        InvoiceItem paid = InvoiceItem.builder().itemDescription("Consultation spécialiste")
            .itemCategory(ItemCategory.SERVICE).coverageCategory(PriceListCategory.CONSULTATION).quantity(1)
            .unitPrice(new BigDecimal("5000")).totalPrice(new BigDecimal("5000")).priceListItemId(paidItem).build();
        paid.setId(UUID.randomUUID());
        VisitAlreadyBilled.Pending consultation = new VisitAlreadyBilled.Pending(
            new VisitChargeSource.VisitCharge("Consultation générale", null, ItemCategory.SERVICE, 1,
                new BigDecimal("2000"), null,
                new TariffResolver.Tariff(visitItem, UUID.randomUUID(), "Consultation générale",
                    new BigDecimal("2000")),
                PriceListCategory.CONSULTATION, null, null),
            BillableOrderType.CONSULTATION);
        java.util.function.Function<UUID, PriceListCategory> consultations = id -> PriceListCategory.CONSULTATION;

        // On the visit's own invoice the paid consultation is the visit's (owner decision 2026-12-12) ...
        BillingInvoice own = BillingInvoice.builder().invoiceNumber("CHW-1").status(InvoiceStatus.PAID)
            .amountPaid(BigDecimal.ZERO).totalAmount(BigDecimal.ZERO).build();
        own.addItem(paid);
        assertThat(new VisitAlreadyBilled(List.of(own), null, consultations).unitsLeft(List.of(consultation)))
            .containsExactly(0);
        // ... on an invoice naming no visit it is not.
        VisitAlreadyBilled visit = new VisitAlreadyBilled(List.of(), null, consultations)
            .alsoCountNamingNoVisit(List.of(paid), Map.of());
        assertThat(visit.unitsLeft(List.of(consultation))).containsExactly(1);
        assertThat(visit.usedNamingNoVisit()).isEmpty();
    }

    /** A line that names an order is counted through its order, never a second time through its words. */
    @Test
    void aLineNamingAnOrderIsNotACandidate() {
        UUID item = UUID.randomUUID();
        InvoiceItem asPosted = InvoiceItem.builder().itemDescription(TEST).itemCategory(ItemCategory.LAB_TEST)
            .quantity(1).unitPrice(new BigDecimal("3850")).totalPrice(new BigDecimal("3850")).priceListItemId(item)
            .sourceOrderType(BillableOrderType.LAB_ORDER.name()).sourceOrderId(UUID.randomUUID()).build();
        asPosted.setId(UUID.randomUUID());
        VisitAlreadyBilled visit = visitWithNothingInvoiced().alsoCountNamingNoVisit(List.of(asPosted), Map.of());

        assertThat(visit.unitsLeft(List.of(ordered(TEST, item, 1)))).containsExactly(1);
    }
}

package com.example.hms.service.billing;

import com.example.hms.enums.InvoiceStatus;
import com.example.hms.enums.ItemCategory;
import com.example.hms.model.BillingInvoice;
import com.example.hms.model.InvoiceItem;
import com.example.hms.model.Treatment;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Review of #1943 (QA r126 A-01): which live line of a visit covers a line of its checkout. Two items of the price
 * list, or two services, may share a label; an identifier both sides carry decides alone, and words are compared
 * only when one side has none.
 */
class VisitAlreadyBilledTest {

    private static final String LABEL = "TDR paludisme";

    private static Treatment service(String name) {
        Treatment service = new Treatment();
        service.setId(UUID.randomUUID());
        service.setName(name);
        return service;
    }

    private static TariffResolver.Tariff tariffOf(UUID itemId) {
        return new TariffResolver.Tariff(itemId, UUID.randomUUID(), LABEL, new BigDecimal("1500"));
    }

    /** A live line of the visit that names no order. */
    private static InvoiceItem billedLine(String words, UUID itemId, Treatment service) {
        return InvoiceItem.builder().itemDescription(words).itemCategory(ItemCategory.SERVICE).quantity(1)
            .unitPrice(new BigDecimal("1500")).totalPrice(new BigDecimal("1500"))
            .priceListItemId(itemId).relatedService(service).build();
    }

    private static VisitChargeSource.VisitCharge charge(String words, UUID itemId, Treatment service, UUID orderId) {
        return new VisitChargeSource.VisitCharge(words, null, ItemCategory.SERVICE, 1, new BigDecimal("1500"),
            service, itemId != null ? tariffOf(itemId) : null, null, orderId, null);
    }

    private static VisitAlreadyBilled visitWith(InvoiceItem... lines) {
        BillingInvoice invoice = BillingInvoice.builder().invoiceNumber("CHW-2026-000030")
            .status(InvoiceStatus.SENT).amountPaid(BigDecimal.ZERO).totalAmount(BigDecimal.ZERO).build();
        for (InvoiceItem line : lines) {
            invoice.addItem(line);
        }
        return new VisitAlreadyBilled(List.of(invoice), null, null);
    }

    /**
     * The defect: the cashier billed item A before the checkout; a test ordered afterwards is priced from item B,
     * which has the same label. The words matched, the test was read as paid and reached no invoice.
     */
    @Test
    void aLineOfAnotherPriceListItemWithTheSameLabelDoesNotCoverAnOrder() {
        VisitAlreadyBilled visit = visitWith(billedLine(LABEL, UUID.randomUUID(), null));

        assertThat(visit.unitsLeft(charge(LABEL, UUID.randomUUID(), null, UUID.randomUUID()),
            BillableOrderType.LAB_ORDER)).isEqualTo(1);
    }

    /** The same for a line that names no order (a recorded service priced from another item of the same label). */
    @Test
    void aLineOfAnotherPriceListItemWithTheSameLabelDoesNotCoverAnOrderlessCharge() {
        VisitAlreadyBilled visit = visitWith(billedLine(LABEL, UUID.randomUUID(), null));

        assertThat(visit.unitsLeft(charge(LABEL, UUID.randomUUID(), null, null), BillableOrderType.CONSULTATION))
            .isEqualTo(1);
    }

    /** Two services of the hospital with the same name: the one billed does not cover the other. */
    @Test
    void aLineOfAnotherServiceWithTheSameNameDoesNotCoverTheCharge() {
        VisitAlreadyBilled visit = visitWith(billedLine("Pansement simple", null, service("Pansement simple")));

        assertThat(visit.unitsLeft(charge("Pansement simple", null, service("Pansement simple"), null),
            BillableOrderType.CONSULTATION)).isEqualTo(1);
    }

    /** The price-list item decides before the service: two items priced for one service are two things to bill. */
    @Test
    void anotherPriceListItemIsNotCoveredByTheSameService() {
        Treatment shared = service(LABEL);
        VisitAlreadyBilled visit = visitWith(billedLine(LABEL, UUID.randomUUID(), shared));

        assertThat(visit.unitsLeft(charge(LABEL, UUID.randomUUID(), shared, null), BillableOrderType.CONSULTATION))
            .isEqualTo(1);
    }

    /** The other way round: the same item is billed once, whatever the cashier wrote on the line. */
    @Test
    void theSamePriceListItemCoversTheChargeWhateverTheWords() {
        UUID item = UUID.randomUUID();
        VisitAlreadyBilled visit = visitWith(billedLine("Test rapide palu (payé d'avance)", item, null));

        assertThat(visit.unitsLeft(charge(LABEL, item, null, UUID.randomUUID()), BillableOrderType.LAB_ORDER))
            .isZero();
    }

    /** The same service is billed once, whatever the words, when one side names no price-list item. */
    @Test
    void theSameServiceCoversTheChargeWhenOneSideNamesNoItem() {
        Treatment dressing = service("Pansement simple");
        VisitAlreadyBilled visit = visitWith(billedLine("Pansement (avance)", null, dressing));

        assertThat(visit.unitsLeft(charge("Pansement simple", UUID.randomUUID(), dressing, null),
            BillableOrderType.CONSULTATION)).isZero();
    }

    /** A line typed at the till names neither: the words still cover the charge, so it is not billed twice. */
    @Test
    void aTypedLineWithTheSameWordsStillCoversAChargeThatNamesItsItemAndService() {
        VisitAlreadyBilled visit = visitWith(billedLine("tdr  PALUDISME", null, null));

        assertThat(visit.unitsLeft(charge(LABEL, UUID.randomUUID(), service(LABEL), UUID.randomUUID()),
            BillableOrderType.LAB_ORDER)).isZero();
    }

    /** A line that names its item covers a charge that has none (not priced from the list) by its words. */
    @Test
    void aLineThatNamesItsItemStillCoversAChargeWithNoIdentifierByItsWords() {
        VisitAlreadyBilled visit = visitWith(billedLine(LABEL, UUID.randomUUID(), null));

        assertThat(visit.unitsLeft(charge(LABEL, null, null, null), BillableOrderType.CONSULTATION)).isZero();
    }
}

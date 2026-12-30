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
            // As a saved line has: two lines with no id are one line to the invoice.
            line.setId(UUID.randomUUID());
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

        assertThat(left(visit, charge(LABEL, UUID.randomUUID(), null, UUID.randomUUID()), BillableOrderType.LAB_ORDER)).isEqualTo(1);
    }

    /** The same for a line that names no order (a recorded service priced from another item of the same label). */
    @Test
    void aLineOfAnotherPriceListItemWithTheSameLabelDoesNotCoverAnOrderlessCharge() {
        VisitAlreadyBilled visit = visitWith(billedLine(LABEL, UUID.randomUUID(), null));

        assertThat(left(visit, charge(LABEL, UUID.randomUUID(), null, null), BillableOrderType.CONSULTATION))
            .isEqualTo(1);
    }

    /** Two services of the hospital with the same name: the one billed does not cover the other. */
    @Test
    void aLineOfAnotherServiceWithTheSameNameDoesNotCoverTheCharge() {
        VisitAlreadyBilled visit = visitWith(billedLine("Pansement simple", null, service("Pansement simple")));

        assertThat(left(visit, charge("Pansement simple", null, service("Pansement simple"), null), BillableOrderType.CONSULTATION)).isEqualTo(1);
    }

    /** The price-list item decides before the service: two items priced for one service are two things to bill. */
    @Test
    void anotherPriceListItemIsNotCoveredByTheSameService() {
        Treatment shared = service(LABEL);
        VisitAlreadyBilled visit = visitWith(billedLine(LABEL, UUID.randomUUID(), shared));

        assertThat(left(visit, charge(LABEL, UUID.randomUUID(), shared, null), BillableOrderType.CONSULTATION))
            .isEqualTo(1);
    }

    /** The other way round: the same item is billed once, whatever the cashier wrote on the line. */
    @Test
    void theSamePriceListItemCoversTheChargeWhateverTheWords() {
        UUID item = UUID.randomUUID();
        VisitAlreadyBilled visit = visitWith(billedLine("Test rapide palu (payé d'avance)", item, null));

        assertThat(left(visit, charge(LABEL, item, null, UUID.randomUUID()), BillableOrderType.LAB_ORDER))
            .isZero();
    }

    /** The same service is billed once, whatever the words, when one side names no price-list item. */
    @Test
    void theSameServiceCoversTheChargeWhenOneSideNamesNoItem() {
        Treatment dressing = service("Pansement simple");
        VisitAlreadyBilled visit = visitWith(billedLine("Pansement (avance)", null, dressing));

        assertThat(left(visit, charge("Pansement simple", UUID.randomUUID(), dressing, null), BillableOrderType.CONSULTATION)).isZero();
    }

    /** A line typed at the till names neither: the words still cover the charge, so it is not billed twice. */
    @Test
    void aTypedLineWithTheSameWordsStillCoversAChargeThatNamesItsItemAndService() {
        VisitAlreadyBilled visit = visitWith(billedLine("tdr  PALUDISME", null, null));

        assertThat(left(visit, charge(LABEL, UUID.randomUUID(), service(LABEL), UUID.randomUUID()), BillableOrderType.LAB_ORDER)).isZero();
    }

    /** A line that names its item covers a charge that has none (not priced from the list) by its words. */
    @Test
    void aLineThatNamesItsItemStillCoversAChargeWithNoIdentifierByItsWords() {
        VisitAlreadyBilled visit = visitWith(billedLine(LABEL, UUID.randomUUID(), null));

        assertThat(left(visit, charge(LABEL, null, null, null), BillableOrderType.CONSULTATION)).isZero();
    }

    private static int left(VisitAlreadyBilled visit, VisitChargeSource.VisitCharge charge, BillableOrderType type) {
        return visit.unitsLeft(List.of(new VisitAlreadyBilled.Pending(charge, type)))[0];
    }

    /** The units left of the two charges, summed, for both orders of the live lines and both orders of the charges. */
    private static List<Integer> inEveryOrder(InvoiceItemSpec first, InvoiceItemSpec second,
                                              VisitChargeSource.VisitCharge one, VisitChargeSource.VisitCharge other) {
        List<Integer> totals = new java.util.ArrayList<>();
        for (boolean linesSwapped : new boolean[] {false, true}) {
            for (boolean chargesSwapped : new boolean[] {false, true}) {
                VisitAlreadyBilled visit = linesSwapped
                    ? visitWith(second.build(), first.build()) : visitWith(first.build(), second.build());
                List<VisitAlreadyBilled.Pending> checkout = chargesSwapped
                    ? List.of(new VisitAlreadyBilled.Pending(other, BillableOrderType.LAB_ORDER),
                        new VisitAlreadyBilled.Pending(one, BillableOrderType.LAB_ORDER))
                    : List.of(new VisitAlreadyBilled.Pending(one, BillableOrderType.LAB_ORDER),
                        new VisitAlreadyBilled.Pending(other, BillableOrderType.LAB_ORDER));
                int[] left = visit.unitsLeft(checkout);
                totals.add(left[0] + left[1]);
            }
        }
        return totals;
    }

    /** What a live line is built from: a fresh line for each order tried (a line belongs to one invoice). */
    private record InvoiceItemSpec(String words, UUID itemId, Treatment service) {
        InvoiceItem build() {
            return billedLine(words, itemId, service);
        }
    }

    /**
     * Review of #1943, second round: two tests ordered, A and B, with the same label. The till billed A from the
     * price list and B by typing the label. Read line by line, A took the typed line when it came first, B was
     * refused A's line (another item) and was billed a second time. Both are billed already, whatever the order.
     */
    @Test
    void twoOrdersOfTheSameLabelBilledByItemAndByTypingAreNotBilledAgainInAnyOrder() {
        UUID itemA = UUID.randomUUID();
        UUID itemB = UUID.randomUUID();

        assertThat(inEveryOrder(new InvoiceItemSpec(LABEL, null, null), new InvoiceItemSpec(LABEL, itemA, null),
            charge(LABEL, itemA, null, UUID.randomUUID()), charge(LABEL, itemB, null, UUID.randomUUID())))
            .containsExactly(0, 0, 0, 0);
    }

    /** The same with services: one billed as the hospital's service, the other typed. */
    @Test
    void twoServicesOfTheSameNameBilledByServiceAndByTypingAreNotBilledAgainInAnyOrder() {
        Treatment serviceA = service(LABEL);
        Treatment serviceB = service(LABEL);

        assertThat(inEveryOrder(new InvoiceItemSpec(LABEL, null, null), new InvoiceItemSpec(LABEL, null, serviceA),
            charge(LABEL, null, serviceA, null), charge(LABEL, null, serviceB, null)))
            .containsExactly(0, 0, 0, 0);
    }

    /** The item decides before the service: a line of the same service and no item is not taken from the charge whose item is billed. */
    @Test
    void aLineBilledByItemIsMatchedBeforeALineBilledByService() {
        UUID itemA = UUID.randomUUID();
        Treatment shared = service(LABEL);

        assertThat(inEveryOrder(new InvoiceItemSpec(LABEL, null, shared), new InvoiceItemSpec("Autre libellé", itemA, null),
            charge(LABEL, itemA, shared, null), charge(LABEL, UUID.randomUUID(), shared, null)))
            .containsExactly(0, 0, 0, 0);
    }

    /**
     * Matched by words only: a charge that names its item can be covered by the typed line alone, a charge with no
     * identifier by either line. The typed line is kept for the charge that has no other match.
     */
    @Test
    void amongWordMatchesTheTypedLineIsKeptForTheChargeThatHasNoOtherMatch() {
        assertThat(inEveryOrder(new InvoiceItemSpec(LABEL, null, null), new InvoiceItemSpec(LABEL, UUID.randomUUID(), null),
            charge(LABEL, UUID.randomUUID(), null, null), charge(LABEL, null, null, null)))
            .containsExactly(0, 0, 0, 0);
    }

    /** One live line covers one of two charges of the same label, never both, in any order. */
    @Test
    void oneLineCoversOneOfTwoChargesOfTheSameLabelInAnyOrder() {
        UUID itemA = UUID.randomUUID();

        assertThat(inEveryOrder(new InvoiceItemSpec(LABEL, itemA, null), new InvoiceItemSpec("Radio thorax", null, null),
            charge(LABEL, itemA, null, UUID.randomUUID()), charge(LABEL, null, null, UUID.randomUUID())))
            .containsExactly(1, 1, 1, 1);
    }
}

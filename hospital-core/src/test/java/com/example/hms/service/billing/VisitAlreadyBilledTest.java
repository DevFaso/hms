package com.example.hms.service.billing;

import com.example.hms.enums.InvoiceStatus;
import com.example.hms.enums.ItemCategory;
import com.example.hms.enums.PriceListCategory;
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
        return new VisitAlreadyBilled(List.of(invoice), null, CATEGORIES::get);
    }

    /** The price-list items whose category is known, as the hospital's price list answers. */
    private static final java.util.Map<UUID, PriceListCategory> CATEGORIES = new java.util.concurrent.ConcurrentHashMap<>();

    private static UUID itemOfCategory(PriceListCategory category) {
        UUID item = UUID.randomUUID();
        CATEGORIES.put(item, category);
        return item;
    }

    /** A live line typed at the till: its words, the till's category, and no identifier. */
    private static InvoiceItem typed(String words, ItemCategory tillCategory, int quantity) {
        InvoiceItem line = billedLine(words, null, null);
        line.setItemCategory(tillCategory);
        line.setQuantity(quantity);
        return line;
    }

    /** A checkout line with no identifier (no price-list item, no service), for the order given. */
    private static VisitChargeSource.VisitCharge unpriced(String words, int quantity) {
        return new VisitChargeSource.VisitCharge(words, null, ItemCategory.SERVICE, quantity, null, null, null, null,
            UUID.randomUUID(), null);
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

    // ---- Review of #1943, third round: what the same words may cover (kind of care, units, length) ----

    /**
     * The defect: a procedure picked from the price list at the till, and a laboratory test of the same label ordered
     * afterwards, priced by no item and no service. The words matched and the test reached no invoice.
     */
    @Test
    void aProcedureBilledAtTheTillDoesNotCoverALabOrderOfTheSameLabel() {
        VisitAlreadyBilled visit = visitWith(billedLine(LABEL, itemOfCategory(PriceListCategory.PROCEDURE), null));

        assertThat(left(visit, unpriced(LABEL, 1), BillableOrderType.LAB_ORDER)).isEqualTo(1);
    }

    /** The same for a line posted for a procedure that names no item (its price-list item was never linked). */
    @Test
    void aLinePostedForAProcedureDoesNotCoverALabOrderOfTheSameLabel() {
        InvoiceItem posted = billedLine(LABEL, null, null);
        posted.setCoverageCategory(PriceListCategory.PROCEDURE);
        VisitAlreadyBilled visit = visitWith(posted);

        assertThat(left(visit, unpriced(LABEL, 1), BillableOrderType.LAB_ORDER)).isEqualTo(1);
    }

    /** And the other way: a laboratory line, typed as one at the till, does not cover a procedure or an examination. */
    @Test
    void aLaboratoryLineTypedAtTheTillDoesNotCoverAnotherKindOfOrder() {
        assertThat(left(visitWith(typed(LABEL, ItemCategory.LAB_TEST, 1)), unpriced(LABEL, 1),
            BillableOrderType.PROCEDURE_ORDER)).isEqualTo(1);
        assertThat(left(visitWith(typed(LABEL, ItemCategory.LAB_TEST, 1)), unpriced(LABEL, 1),
            BillableOrderType.IMAGING_ORDER)).isEqualTo(1);
    }

    /** A medicine is never on the visit's checkout: a medicine line covers none of its lines by its words. */
    @Test
    void aMedicineLineCoversNoLineOfTheCheckout() {
        VisitAlreadyBilled visit = visitWith(typed(LABEL, ItemCategory.MEDICATION, 1));

        assertThat(left(visit, unpriced(LABEL, 1), BillableOrderType.LAB_ORDER)).isEqualTo(1);
    }

    /** Not billed twice: the same kind on both sides is covered by the words. */
    @Test
    void theSameKindOfCareIsCoveredByItsWords() {
        assertThat(left(visitWith(billedLine(LABEL, itemOfCategory(PriceListCategory.LAB_TEST), null)),
            unpriced(LABEL, 1), BillableOrderType.LAB_ORDER)).isZero();
        assertThat(left(visitWith(typed(LABEL, ItemCategory.LAB_TEST, 1)), unpriced(LABEL, 1),
            BillableOrderType.LAB_ORDER)).isZero();
    }

    /** Not billed twice: a line typed at the till as a plain service says nothing of its kind, and covers the order. */
    @Test
    void aTypedLineOfNoKnownKindStillCoversAnOrderOfTheSameLabel() {
        for (BillableOrderType type : List.of(BillableOrderType.LAB_ORDER, BillableOrderType.PROCEDURE_ORDER,
            BillableOrderType.IMAGING_ORDER)) {
            assertThat(left(visitWith(typed(LABEL, ItemCategory.SERVICE, 1)), unpriced(LABEL, 1), type))
                .as(type.name()).isZero();
            assertThat(left(visitWith(typed(LABEL, ItemCategory.GENERAL, 1)), unpriced(LABEL, 1), type))
                .as(type.name()).isZero();
        }
    }

    /**
     * Not billed twice: OTHER_SERVICE is no kind. A recorded service gets it from its name alone, so it is still
     * covered by a line of the same label picked as a laboratory item; and a line picked from an item the hospital
     * filed under OTHER_SERVICE still covers an order of the same label.
     */
    @Test
    void theCatchAllCategoryIsNoKindOnEitherSide() {
        VisitChargeSource.VisitCharge recorded = new VisitChargeSource.VisitCharge(LABEL, null, ItemCategory.SERVICE,
            1, null, null, null, PriceListCategory.OTHER_SERVICE);
        assertThat(left(visitWith(billedLine(LABEL, itemOfCategory(PriceListCategory.LAB_TEST), null)), recorded,
            BillableOrderType.CONSULTATION)).isZero();
        assertThat(left(visitWith(billedLine(LABEL, itemOfCategory(PriceListCategory.OTHER_SERVICE), null)),
            unpriced(LABEL, 1), BillableOrderType.LAB_ORDER)).isZero();
    }

    /** The kind is asked of words only: the same price-list item covers the charge whatever category each side shows. */
    @Test
    void theSameItemCoversTheChargeWhateverTheCategories() {
        UUID item = itemOfCategory(PriceListCategory.PROCEDURE);
        InvoiceItem line = billedLine(LABEL, item, null);
        line.setItemCategory(ItemCategory.MEDICATION);

        assertThat(left(visitWith(line), charge(LABEL, item, null, UUID.randomUUID()), BillableOrderType.LAB_ORDER))
            .isZero();
    }

    /** Units: one typed line of three covers three orders of the same label, and not a fourth. */
    @Test
    void aTypedLineCoversAsManyOrdersAsItHasUnits() {
        VisitAlreadyBilled visit = visitWith(typed(LABEL, ItemCategory.SERVICE, 3));
        List<VisitAlreadyBilled.Pending> checkout = new java.util.ArrayList<>();
        for (int i = 0; i < 4; i++) {
            checkout.add(new VisitAlreadyBilled.Pending(unpriced(LABEL, 1), BillableOrderType.LAB_ORDER));
        }

        assertThat(visit.unitsLeft(checkout)).containsExactly(0, 0, 0, 1);
    }

    /** Units: a line of three units is covered by typed lines of one and two; with one of them, two are left. */
    @Test
    void aChargeOfSeveralUnitsIsCoveredUnitByUnit() {
        assertThat(left(visitWith(typed(LABEL, ItemCategory.SERVICE, 1), typed(LABEL, ItemCategory.SERVICE, 2)),
            unpriced(LABEL, 3), BillableOrderType.LAB_ORDER)).isZero();
        assertThat(left(visitWith(typed(LABEL, ItemCategory.SERVICE, 1)), unpriced(LABEL, 3),
            BillableOrderType.LAB_ORDER)).isEqualTo(2);
        assertThat(left(visitWith(typed(LABEL, ItemCategory.SERVICE, 5)), unpriced(LABEL, 3),
            BillableOrderType.LAB_ORDER)).isZero();
    }

    /** Units: a line of no unit bills nothing, so it covers nothing. */
    @Test
    void aLineOfNoUnitCoversNothing() {
        assertThat(left(visitWith(typed(LABEL, ItemCategory.SERVICE, 0)), unpriced(LABEL, 1),
            BillableOrderType.LAB_ORDER)).isEqualTo(1);
    }

    /** A label longer than a line holds is posted cut; delivered again, the charge still finds its own line. */
    @Test
    void aLongLabelStillMatchesTheLineItWasPostedOn() {
        String longLabel = "Pansement ".repeat(30);
        VisitChargeSource.VisitCharge recorded = new VisitChargeSource.VisitCharge(longLabel, null,
            ItemCategory.SERVICE, 1, null, null, null, null);
        InvoiceItem posted = EncounterCheckoutChargeListener.line(recorded, BillableOrderType.CONSULTATION, null);
        assertThat(posted.getItemDescription()).hasSize(255);

        assertThat(left(visitWith(posted), recorded, BillableOrderType.CONSULTATION)).isZero();
    }
}

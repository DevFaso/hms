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

    /* ---------------------------------------------------------------- review of #1947: the visit's own lines first */

    /**
     * The defect: the visit has its own line for the test and the patient also paid one on an invoice naming no
     * visit. Both weighed the same, so the line naming no visit could be the one taken and recorded as this visit's;
     * another visit that needed it was then billed again.
     */
    @Test
    void theVisitsOwnLineIsTakenBeforeALineNamingNoVisit() {
        UUID item = UUID.randomUUID();
        for (boolean ownFirstInOrder : new boolean[] {true, false}) {
            InvoiceItem own = besideLine(TEST, item, 1);
            InvoiceItem beside = besideLine(TEST, item, 1);
            // The sharing sorts the lines by what they are, their id last: both orders of the two ids are tried.
            UUID low = new UUID(0, 1);
            UUID high = new UUID(0, 2);
            own.setId(ownFirstInOrder ? low : high);
            beside.setId(ownFirstInOrder ? high : low);
            BillingInvoice ofTheVisit = BillingInvoice.builder().invoiceNumber("CHW-1").status(InvoiceStatus.PAID)
                .amountPaid(BigDecimal.ZERO).totalAmount(BigDecimal.ZERO).build();
            ofTheVisit.addItem(own);
            VisitAlreadyBilled visit = new VisitAlreadyBilled(List.of(ofTheVisit), null,
                id -> PriceListCategory.LAB_TEST).alsoCountNamingNoVisit(List.of(beside), Map.of());

            assertThat(visit.unitsLeft(List.of(ordered(TEST, item, 1)))).containsExactly(0);
            assertThat(visit.usedNamingNoVisit()).as("own line first in order: %s", ownFirstInOrder).isEmpty();
        }
    }

    /** A made-up live line of the exhaustive table: its item (null: typed), its units, whose invoice it is on. */
    private record Live(UUID item, int units, boolean namesNoVisit) {
    }

    private static final UUID ITEM_A = new UUID(7, 1);
    private static final UUID ITEM_B = new UUID(7, 2);
    private static final int BY_WORDS = 0;
    private static final int BY_ITEM = 1;
    private static final int FROM_NO_VISIT = 2;

    /** The rule, written a second time: the same item when both name one, else the same words (all share them). */
    private static int reasonOf(UUID asked, Live live) {
        if (asked != null && live.item() != null) {
            return asked.equals(live.item()) ? BY_ITEM : -1;
        }
        return BY_WORDS;
    }

    /** Whether {@code one} is the better sharing: more by item, then more by words, then fewer units naming no visit. */
    private static boolean better(int[] one, int[] other) {
        if (one[BY_ITEM] != other[BY_ITEM]) {
            return one[BY_ITEM] > other[BY_ITEM];
        }
        if (one[BY_WORDS] != other[BY_WORDS]) {
            return one[BY_WORDS] > other[BY_WORDS];
        }
        return one[FROM_NO_VISIT] < other[FROM_NO_VISIT];
    }

    /** Every sharing is tried, one unit at a time. */
    private static int[] best(int next, List<UUID> asked, List<Live> units, boolean[] taken, int[] sofar) {
        if (next == asked.size()) {
            return sofar.clone();
        }
        int[] best = best(next + 1, asked, units, taken, sofar);
        for (int unit = 0; unit < units.size(); unit++) {
            int reason = taken[unit] ? -1 : reasonOf(asked.get(next), units.get(unit));
            if (reason >= 0) {
                taken[unit] = true;
                sofar[reason]++;
                sofar[FROM_NO_VISIT] += units.get(unit).namesNoVisit() ? 1 : 0;
                int[] found = best(next + 1, asked, units, taken, sofar);
                if (better(found, best)) {
                    best = found;
                }
                sofar[FROM_NO_VISIT] -= units.get(unit).namesNoVisit() ? 1 : 0;
                sofar[reason]--;
                taken[unit] = false;
            }
        }
        return best;
    }

    /**
     * Review of #1947, the whole table: every one, two or three live lines (typed or of one of two items, of one or
     * two units, on the visit's invoice or on one naming no visit) against every one, two or three orders, the live
     * lines in every order of their ids. What is left to bill is what the best sharing leaves, and no unit is taken
     * from a line naming no visit that the best sharing does not need.
     */
    @Test
    void noUnitIsTakenFromALineNamingNoVisitThatTheVisitsOwnLinesCover() {
        List<Live> everyLive = new java.util.ArrayList<>();
        for (UUID item : java.util.Arrays.asList(null, ITEM_A, ITEM_B)) {
            for (int units : new int[] {1, 2}) {
                everyLive.add(new Live(item, units, false));
                everyLive.add(new Live(item, units, true));
            }
        }
        List<UUID> everyAsked = java.util.Arrays.asList(null, ITEM_A, ITEM_B);
        int tried = 0;
        for (List<Live> live : upTo3(everyLive)) {
            for (List<UUID> asked : upTo3(everyAsked)) {
                List<Live> units = new java.util.ArrayList<>();
                live.forEach(line -> units.addAll(java.util.Collections.nCopies(line.units(), line)));
                int[] best = best(0, asked, units, new boolean[units.size()], new int[3]);
                for (int rotation = 0; rotation < live.size(); rotation++) {
                    List<BillingInvoice> own = new java.util.ArrayList<>();
                    List<InvoiceItem> beside = new java.util.ArrayList<>();
                    for (int at = 0; at < live.size(); at++) {
                        Live made = live.get(at);
                        InvoiceItem line = besideLine(TEST, made.item(), made.units());
                        // The order the sharing sees equal lines in is the order of their ids.
                        line.setId(new UUID(1, (at + rotation) % live.size()));
                        if (made.namesNoVisit()) {
                            beside.add(line);
                        } else {
                            BillingInvoice invoice = BillingInvoice.builder().invoiceNumber("CHW-" + at)
                                .status(InvoiceStatus.PAID).amountPaid(BigDecimal.ZERO)
                                .totalAmount(BigDecimal.ZERO).build();
                            invoice.addItem(line);
                            own.add(invoice);
                        }
                    }
                    VisitAlreadyBilled visit = new VisitAlreadyBilled(own, null, id -> PriceListCategory.LAB_TEST)
                        .alsoCountNamingNoVisit(beside, Map.of());
                    int[] left = visit.unitsLeft(asked.stream().map(item -> ordered(TEST, item, 1)).toList());

                    String what = asked + " against " + live + ", rotation " + rotation;
                    assertThat(java.util.Arrays.stream(left).sum()).as("left to bill: %s", what)
                        .isEqualTo(asked.size() - best[BY_ITEM] - best[BY_WORDS]);
                    assertThat(visit.unitsUsedNamingNoVisit()).as("units naming no visit taken: %s", what)
                        .isEqualTo(best[FROM_NO_VISIT]);
                    tried++;
                }
            }
        }
        assertThat(tried).isGreaterThan(20_000);
    }

    /** Every list of one, two or three of {@code all}, with repeats, in one order each. */
    private static <T> List<List<T>> upTo3(List<T> all) {
        List<List<T>> lists = new java.util.ArrayList<>();
        for (int a = 0; a < all.size(); a++) {
            lists.add(java.util.Collections.singletonList(all.get(a)));
            for (int b = a; b < all.size(); b++) {
                lists.add(java.util.Arrays.asList(all.get(a), all.get(b)));
                for (int c = b; c < all.size(); c++) {
                    lists.add(java.util.Arrays.asList(all.get(a), all.get(b), all.get(c)));
                }
            }
        }
        return lists;
    }
}

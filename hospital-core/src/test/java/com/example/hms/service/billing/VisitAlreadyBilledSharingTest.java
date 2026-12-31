package com.example.hms.service.billing;

import com.example.hms.enums.InvoiceStatus;
import com.example.hms.enums.ItemCategory;
import com.example.hms.enums.PriceListCategory;
import com.example.hms.model.BillingInvoice;
import com.example.hms.model.InvoiceItem;
import com.example.hms.model.Treatment;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

/**
 * Review of #1943: the two properties of {@link VisitAlreadyBilled} that case-by-case tests kept missing, checked
 * over every small combination of lines already billed and lines of a checkout.
 * <ol>
 *   <li><b>The order does not matter.</b> Whatever order the live lines and the checkout's lines come in, each line
 *       of the checkout is left the same units to bill.</li>
 *   <li><b>Nothing is stranded, and nothing is covered by another kind of care.</b> The units left are those of the
 *       best sharing there is, found here by trying every sharing against the rule written out below
 *       ({@link #reasonOf}): the most units covered by the same item, then by the same service, then by the same
 *       words, then by one consultation; never between two kinds of care known to differ, at any of those steps.</li>
 * </ol>
 * The rule is written a second time here, on purpose, from what each made-up line is said to be, not from how the
 * class reads it.
 */
class VisitAlreadyBilledSharingTest {

    private static final String LABEL = "Ponction";
    private static final UUID LAB_ITEM = UUID.randomUUID();
    private static final UUID UNFILED_ITEM = UUID.randomUUID();
    /** The price list answers for the laboratory item only. */
    private static final Map<UUID, PriceListCategory> PRICE_LIST = Map.of(LAB_ITEM, PriceListCategory.LAB_TEST);
    private static final Treatment SERVICE = service();

    private static final int NO_REASON = -1;
    private static final int ONE_CONSULTATION = 0;
    private static final int SAME_WORDS = 1;
    private static final int SAME_SERVICE = 2;
    private static final int SAME_ITEM = 3;

    private static Treatment service() {
        Treatment service = new Treatment();
        service.setId(UUID.randomUUID());
        service.setName(LABEL);
        return service;
    }

    /**
     * A made-up live line. {@code kind} is what it is known to bill (null: not known), {@code medicine} a medicine
     * line, {@code consultation} a line the consultation fee reads as a consultation.
     */
    private record Billed(String name, String words, UUID item, Treatment service, ItemCategory till,
                          PriceListCategory posted, int units, PriceListCategory kind, boolean medicine,
                          boolean consultation) {

        static Billed of(String name, UUID item, Treatment service, ItemCategory till, PriceListCategory posted,
                         PriceListCategory kind) {
            return new Billed(name, LABEL, item, service, till, posted, 1, kind, till == ItemCategory.MEDICATION,
                false);
        }

        Billed ofUnits(int howMany) {
            return new Billed(name + " x" + howMany, words, item, service, till, posted, howMany, kind, medicine,
                consultation);
        }

        InvoiceItem line() {
            InvoiceItem line = InvoiceItem.builder().itemDescription(words).itemCategory(till).quantity(units)
                .unitPrice(new BigDecimal("1500")).totalPrice(new BigDecimal("1500").multiply(BigDecimal.valueOf(units)))
                .priceListItemId(item).relatedService(service).coverageCategory(posted).build();
            line.setId(UUID.randomUUID());
            return line;
        }

        @Override
        public String toString() {
            return name;
        }
    }

    /** A made-up line of the checkout; {@code kind} and {@code consultation} as for a live line. */
    private record Asked(String name, BillableOrderType type, String words, UUID item, Treatment service,
                         PriceListCategory coveredAs, PriceListCategory kind, boolean consultation) {

        VisitAlreadyBilled.Pending pending() {
            TariffResolver.Tariff tariff = item == null ? null
                : new TariffResolver.Tariff(item, UUID.randomUUID(), words, new BigDecimal("1500"));
            return new VisitAlreadyBilled.Pending(new VisitChargeSource.VisitCharge(words, null, ItemCategory.SERVICE,
                1, new BigDecimal("1500"), service, tariff, coveredAs, UUID.randomUUID(), null), type);
        }

        @Override
        public String toString() {
            return name;
        }
    }

    // What the cashier can have left on the visit: typed (a plain service, a laboratory line, a medicine), posted for
    // a procedure or under the catch-all category, each with or without a service and a price-list item.
    private static final Billed TYPED = Billed.of("typed", null, null, ItemCategory.SERVICE, null, null);
    private static final Billed TYPED_LAB =
        Billed.of("typed lab", null, null, ItemCategory.LAB_TEST, null, PriceListCategory.LAB_TEST);
    private static final Billed PROCEDURE = Billed.of("procedure", null, null, ItemCategory.SERVICE,
        PriceListCategory.PROCEDURE, PriceListCategory.PROCEDURE);
    private static final Billed CATCH_ALL =
        Billed.of("catch-all", null, null, ItemCategory.SERVICE, PriceListCategory.OTHER_SERVICE, null);
    private static final Billed MEDICINE = Billed.of("medicine", null, null, ItemCategory.MEDICATION, null, null);
    private static final Billed CONSULTATION_LINE = new Billed("consultation line", "Consultation générale", null,
        null, ItemCategory.SERVICE, null, 1, null, false, true);

    private static Billed with(Billed plain, UUID item, Treatment service) {
        PriceListCategory kind = LAB_ITEM.equals(item) ? PriceListCategory.LAB_TEST : plain.kind();
        String name = plain.name() + (item == null ? "" : LAB_ITEM.equals(item) ? "+lab item" : "+unfiled item")
            + (service == null ? "" : "+service");
        return new Billed(name, plain.words(), item, service, plain.till(), plain.posted(), 1, kind, plain.medicine(),
            false);
    }

    private static List<Billed> everyBilled() {
        List<Billed> all = new ArrayList<>();
        for (Billed plain : List.of(TYPED, TYPED_LAB, PROCEDURE, CATCH_ALL, MEDICINE)) {
            for (UUID item : Arrays.asList(null, LAB_ITEM, UNFILED_ITEM)) {
                for (Treatment service : Arrays.asList(null, SERVICE)) {
                    all.add(with(plain, item, service));
                }
            }
        }
        all.add(CONSULTATION_LINE);
        return all;
    }

    private static Asked asked(String name, BillableOrderType type, PriceListCategory coveredAs,
                               PriceListCategory kind, UUID item, Treatment service) {
        PriceListCategory known = LAB_ITEM.equals(item) ? PriceListCategory.LAB_TEST : kind;
        String full = name + (item == null ? "" : LAB_ITEM.equals(item) ? "+lab item" : "+unfiled item")
            + (service == null ? "" : "+service");
        return new Asked(full, type, LABEL, item, service, coveredAs, known, false);
    }

    private static final Asked DEFAULT_CONSULTATION = new Asked("consultation", BillableOrderType.CONSULTATION,
        "Consultation", null, null, PriceListCategory.CONSULTATION, PriceListCategory.CONSULTATION, true);

    private static List<Asked> everyAsked() {
        List<Asked> all = new ArrayList<>();
        for (UUID item : Arrays.asList(null, LAB_ITEM, UNFILED_ITEM)) {
            for (Treatment service : Arrays.asList(null, SERVICE)) {
                all.add(asked("lab order", BillableOrderType.LAB_ORDER, null, PriceListCategory.LAB_TEST, item,
                    service));
                all.add(asked("procedure order", BillableOrderType.PROCEDURE_ORDER, null,
                    PriceListCategory.PROCEDURE, item, service));
                // A recorded service gets the catch-all category from its name alone: no kind is known.
                all.add(asked("recorded service", BillableOrderType.CONSULTATION, PriceListCategory.OTHER_SERVICE,
                    null, item, service));
            }
        }
        all.add(DEFAULT_CONSULTATION);
        return all;
    }

    /**
     * The rule, written out: the one reason this live line covers this line of the checkout, or none.
     */
    private static int reasonOf(Asked asked, Billed billed) {
        boolean anotherKind = billed.kind() != null && asked.kind() != null && billed.kind() != asked.kind();
        if (!billed.medicine() && !anotherKind) {
            if (asked.item() != null && billed.item() != null) {
                if (asked.item().equals(billed.item())) {
                    return SAME_ITEM;
                }
            } else if (asked.service() != null && billed.service() != null) {
                if (asked.service() == billed.service()) {
                    return SAME_SERVICE;
                }
            } else if (asked.words().equals(billed.words())) {
                return SAME_WORDS;
            }
        }
        return asked.consultation() && billed.consultation() ? ONE_CONSULTATION : NO_REASON;
    }

    /** The units left to bill by the best sharing there is: every sharing is tried, one unit at a time. */
    private static int leftByTheBestSharing(List<Asked> checkout, List<Billed> live) {
        List<Billed> units = new ArrayList<>();
        for (Billed billed : live) {
            for (int unit = 0; unit < billed.units(); unit++) {
                units.add(billed);
            }
        }
        int[] best = bestFrom(0, checkout, units, new boolean[units.size()], new int[4]);
        return checkout.size() - (best[SAME_ITEM] + best[SAME_SERVICE] + best[SAME_WORDS] + best[ONE_CONSULTATION]);
    }

    /** The best count of units covered for each reason, the surest reason compared first. */
    private static int[] bestFrom(int next, List<Asked> checkout, List<Billed> units, boolean[] taken, int[] sofar) {
        if (next == checkout.size()) {
            return sofar.clone();
        }
        int[] best = bestFrom(next + 1, checkout, units, taken, sofar);
        for (int unit = 0; unit < units.size(); unit++) {
            int reason = taken[unit] ? NO_REASON : reasonOf(checkout.get(next), units.get(unit));
            if (reason != NO_REASON) {
                taken[unit] = true;
                sofar[reason]++;
                int[] found = bestFrom(next + 1, checkout, units, taken, sofar);
                if (surer(found, best)) {
                    best = found;
                }
                sofar[reason]--;
                taken[unit] = false;
            }
        }
        return best;
    }

    private static boolean surer(int[] one, int[] other) {
        for (int reason = SAME_ITEM; reason >= ONE_CONSULTATION; reason--) {
            if (one[reason] != other[reason]) {
                return one[reason] > other[reason];
            }
        }
        return false;
    }

    private static List<int[]> ordersOf(int size) {
        if (size == 1) {
            return List.of(new int[] {0});
        }
        if (size == 2) {
            return List.of(new int[] {0, 1}, new int[] {1, 0});
        }
        return List.of(new int[] {0, 1, 2}, new int[] {0, 2, 1}, new int[] {1, 0, 2}, new int[] {1, 2, 0},
            new int[] {2, 0, 1}, new int[] {2, 1, 0});
    }

    /** What the class leaves each line of the checkout to bill, the lines given in these orders. */
    private static int[] leftByTheClass(List<VisitAlreadyBilled.Pending> checkout, int[] checkoutOrder,
                                        List<InvoiceItem> live, int[] liveOrder) {
        // One invoice a line: an invoice keeps its lines in a hash set, which would undo the order tried here.
        List<BillingInvoice> invoices = new ArrayList<>();
        for (int at : liveOrder) {
            BillingInvoice invoice = BillingInvoice.builder().invoiceNumber("CHW-2026-0000" + at)
                .status(InvoiceStatus.SENT).amountPaid(BigDecimal.ZERO).totalAmount(BigDecimal.ZERO).build();
            invoice.addItem(live.get(at));
            invoices.add(invoice);
        }
        List<VisitAlreadyBilled.Pending> ordered = new ArrayList<>();
        for (int at : checkoutOrder) {
            ordered.add(checkout.get(at));
        }
        int[] inThatOrder = new VisitAlreadyBilled(invoices, null, PRICE_LIST::get).unitsLeft(ordered);
        int[] left = new int[inThatOrder.length];
        for (int position = 0; position < checkoutOrder.length; position++) {
            left[checkoutOrder[position]] = inThatOrder[position];
        }
        return left;
    }

    /** Both properties for one combination; the number of orders tried. */
    private static int check(List<Asked> checkout, List<Billed> live) {
        List<VisitAlreadyBilled.Pending> pending = checkout.stream().map(Asked::pending).toList();
        List<InvoiceItem> lines = live.stream().map(Billed::line).toList();
        int[] first = null;
        int tried = 0;
        for (int[] liveOrder : ordersOf(live.size())) {
            for (int[] checkoutOrder : ordersOf(checkout.size())) {
                int[] left = leftByTheClass(pending, checkoutOrder, lines, liveOrder);
                if (first == null) {
                    first = left;
                    int best = leftByTheBestSharing(checkout, live);
                    if (Arrays.stream(left).sum() != best) {
                        fail("units left to bill of " + checkout + ", already billed: " + live + ": "
                            + Arrays.toString(left) + ", the best sharing leaves " + best);
                    }
                } else if (!Arrays.equals(left, first)) {
                    fail(checkout + ", already billed: " + live + ", live lines in order "
                        + Arrays.toString(liveOrder) + " and checkout in order " + Arrays.toString(checkoutOrder)
                        + ": " + Arrays.toString(left) + ", in the first order " + Arrays.toString(first));
                }
                tried++;
            }
        }
        return tried;
    }

    /** Every one or two live lines against every one or two lines of the checkout, the whole table of both. */
    @Test
    void anyTwoLinesAgainstAnyTwoChargesInEveryOrder() {
        List<Billed> billed = everyBilled();
        List<Asked> asked = everyAsked();
        int tried = 0;
        for (int a = 0; a < billed.size(); a++) {
            for (int b = a; b < billed.size(); b++) {
                for (int c = 0; c < asked.size(); c++) {
                    tried += check(List.of(asked.get(c)), List.of(billed.get(a)));
                    for (int d = c; d < asked.size(); d++) {
                        tried += check(List.of(asked.get(c), asked.get(d)), List.of(billed.get(a), billed.get(b)));
                    }
                }
            }
        }
        assertThat(tried).isGreaterThan(300_000);
    }

    /**
     * Three against three, where a line must be given back twice for the best sharing to be found, over the lines
     * that can be told apart only by their kind, their service or their item, and a line of two units.
     */
    @Test
    void anyThreeLinesAgainstAnyThreeChargesInEveryOrder() {
        List<Billed> billed = List.of(TYPED, TYPED_LAB, PROCEDURE, with(TYPED, null, SERVICE),
            with(TYPED_LAB, null, SERVICE), with(TYPED, LAB_ITEM, null), with(TYPED, UNFILED_ITEM, null),
            TYPED.ofUnits(2), CONSULTATION_LINE);
        List<Asked> asked = List.of(
            asked("lab order", BillableOrderType.LAB_ORDER, null, PriceListCategory.LAB_TEST, null, null),
            asked("lab order", BillableOrderType.LAB_ORDER, null, PriceListCategory.LAB_TEST, LAB_ITEM, null),
            asked("lab order", BillableOrderType.LAB_ORDER, null, PriceListCategory.LAB_TEST, null, SERVICE),
            asked("procedure order", BillableOrderType.PROCEDURE_ORDER, null, PriceListCategory.PROCEDURE, null, null),
            asked("procedure order", BillableOrderType.PROCEDURE_ORDER, null, PriceListCategory.PROCEDURE, null,
                SERVICE),
            asked("procedure order", BillableOrderType.PROCEDURE_ORDER, null, PriceListCategory.PROCEDURE,
                UNFILED_ITEM, null),
            asked("recorded service", BillableOrderType.CONSULTATION, PriceListCategory.OTHER_SERVICE, null, null,
                null),
            asked("recorded service", BillableOrderType.CONSULTATION, PriceListCategory.OTHER_SERVICE, null, null,
                SERVICE),
            DEFAULT_CONSULTATION);
        int tried = 0;
        for (int a = 0; a < billed.size(); a++) {
            for (int b = a; b < billed.size(); b++) {
                for (int c = b; c < billed.size(); c++) {
                    List<Billed> live = List.of(billed.get(a), billed.get(b), billed.get(c));
                    for (int d = 0; d < asked.size(); d++) {
                        for (int e = d; e < asked.size(); e++) {
                            for (int f = e; f < asked.size(); f++) {
                                tried += check(List.of(asked.get(d), asked.get(e), asked.get(f)), live);
                            }
                        }
                    }
                }
            }
        }
        assertThat(tried).isGreaterThan(900_000);
    }

    /**
     * Review finding F3 (billed twice): a plain typed line and a laboratory line of the same label; a laboratory
     * order priced from the list and a procedure priced by nothing. The laboratory order took the plain line when it
     * came first, and the procedure, refused the laboratory line, was billed again. The laboratory line covers the
     * laboratory order and the plain line the procedure, in every order.
     */
    @Test
    void aPlainLineIsKeptForTheChargeTheLaboratoryLineMayNotCover_F3() {
        List<Asked> checkout = List.of(
            asked("lab order", BillableOrderType.LAB_ORDER, null, PriceListCategory.LAB_TEST, LAB_ITEM, null),
            asked("procedure order", BillableOrderType.PROCEDURE_ORDER, null, PriceListCategory.PROCEDURE, null, null));
        List<Billed> live = List.of(TYPED, TYPED_LAB);

        assertThat(leftByTheBestSharing(checkout, live)).isZero();
        assertThat(check(checkout, live)).isEqualTo(4);
    }

    /**
     * Review finding F4 (not billed): a laboratory line billed by hand that names the service a procedure of the
     * same name is priced by. The same service covered the procedure without the kind being asked, and the procedure
     * reached no invoice. It is billed; a laboratory order priced by that service is covered.
     */
    @Test
    void theSameServiceDoesNotCoverAnotherKindOfCare_F4() {
        List<Billed> live = List.of(with(TYPED_LAB, null, SERVICE));
        Asked procedure =
            asked("procedure order", BillableOrderType.PROCEDURE_ORDER, null, PriceListCategory.PROCEDURE, null, SERVICE);
        Asked labOrder = asked("lab order", BillableOrderType.LAB_ORDER, null, PriceListCategory.LAB_TEST, null, SERVICE);

        assertThat(leftByTheBestSharing(List.of(procedure), live)).isEqualTo(1);
        assertThat(check(List.of(procedure), live)).isEqualTo(1);
        assertThat(leftByTheBestSharing(List.of(labOrder), live)).isZero();
        assertThat(check(List.of(labOrder), live)).isEqualTo(1);
    }

    /**
     * The same price-list item is asked the same question. When the price list answers for the item, both sides
     * take its category and the item covers; when it no longer does, a line posted for a procedure does not cover a
     * laboratory order, and a medicine line covers nothing.
     */
    @Test
    void theSameItemDoesNotCoverAnotherKindOfCareEither() {
        Asked labOnFiledItem =
            asked("lab order", BillableOrderType.LAB_ORDER, null, PriceListCategory.LAB_TEST, LAB_ITEM, null);
        Asked labOnUnfiledItem =
            asked("lab order", BillableOrderType.LAB_ORDER, null, PriceListCategory.LAB_TEST, UNFILED_ITEM, null);

        assertThat(leftByTheBestSharing(List.of(labOnFiledItem), List.of(with(PROCEDURE, LAB_ITEM, null)))).isZero();
        assertThat(check(List.of(labOnFiledItem), List.of(with(PROCEDURE, LAB_ITEM, null)))).isEqualTo(1);
        assertThat(leftByTheBestSharing(List.of(labOnUnfiledItem), List.of(with(PROCEDURE, UNFILED_ITEM, null))))
            .isEqualTo(1);
        assertThat(check(List.of(labOnUnfiledItem), List.of(with(PROCEDURE, UNFILED_ITEM, null)))).isEqualTo(1);
        assertThat(leftByTheBestSharing(List.of(labOnFiledItem), List.of(with(MEDICINE, LAB_ITEM, null))))
            .isEqualTo(1);
        assertThat(check(List.of(labOnFiledItem), List.of(with(MEDICINE, LAB_ITEM, null)))).isEqualTo(1);
    }
}

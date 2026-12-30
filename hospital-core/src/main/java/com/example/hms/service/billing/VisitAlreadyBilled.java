package com.example.hms.service.billing;

import com.example.hms.enums.ItemCategory;
import com.example.hms.enums.PriceListCategory;
import com.example.hms.model.BillingInvoice;
import com.example.hms.model.InvoiceItem;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.ToLongBiFunction;

/**
 * QA r126 A-01: what a visit's live invoices already bill, so a checkout charges only the rest. A visit whose
 * consultation was paid before the doctor saw the patient had an issued invoice; the checkout then left the whole
 * visit alone, and the tests, the imaging and the acts ordered afterwards reached no invoice and no list.
 *
 * <p>Read once, under the visit's lock, from every live invoice of the visit except its check-in copay (a payment on
 * account, folded into the visit invoice when that is issued). Each line of the checkout is then reduced by what is
 * already billed, in this order:
 * <ol>
 *   <li>a line that names its order (a test, an examination, an act, blood, the days of a stay): the units of that
 *       order on a live line, wherever that line is (the rule {@code OrderChargeService} bills a late order by);</li>
 *   <li>a line that names no order, against the visit's lines that name none either (typed or picked at the till,
 *       or posted before lines named their order): the same price-list item, else the same service, else the same
 *       words. An identifier both sides carry decides alone: words are compared only when one side has none, and
 *       never between two kinds of care known to differ (a procedure and a laboratory test of the same label);</li>
 *   <li>a consultation, against a consultation line of the visit (owner decision 2026-12-12: one consultation fee,
 *       so the one paid in advance is the visit's).</li>
 * </ol>
 * Each step is taken for every line of the checkout before the next one, so a sure match (the same item) is never
 * lost to a weaker one (the same words) because of the order the lines came in.
 * A unit already billed is counted once: the line that covered it covers nothing else. What no line covers is
 * billed, on a draft the cashier checks before issuing: a doubt shows as a line to check, never as care left out.
 */
final class VisitAlreadyBilled {

    /** A live line of the visit that names no order, and the units of it nothing has been matched to yet. */
    private static final class Unlinked {
        private final InvoiceItem line;
        private int unitsFree;

        private Unlinked(InvoiceItem line) {
            this.line = line;
            this.unitsFree = unitsOf(line);
        }
    }

    private final List<Unlinked> unlinked = new ArrayList<>();
    private final List<InvoiceItem> linked = new ArrayList<>();
    private final ToLongBiFunction<String, UUID> unitsOfOrder;
    private final Function<UUID, PriceListCategory> itemCategory;

    /**
     * @param liveInvoices the visit's invoices that are not cancelled
     * @param unitsOfOrder the units of an order (its type, its id) on live lines at the hospital; null reads them
     *                     from the visit's own invoices (a hand-built unit test)
     * @param itemCategory the category of a price-list item of the hospital, null when unknown
     */
    VisitAlreadyBilled(List<BillingInvoice> liveInvoices, ToLongBiFunction<String, UUID> unitsOfOrder,
                       Function<UUID, PriceListCategory> itemCategory) {
        this.unitsOfOrder = unitsOfOrder;
        this.itemCategory = itemCategory != null ? itemCategory : id -> null;
        for (BillingInvoice invoice : liveInvoices) {
            if (invoice == null || invoice.isCheckInCopay() || invoice.getInvoiceItems() == null) {
                continue;
            }
            for (InvoiceItem line : invoice.getInvoiceItems()) {
                if (line.getSourceOrderId() != null) {
                    linked.add(line);
                } else {
                    unlinked.add(new Unlinked(line));
                }
            }
        }
    }

    /** A line of the checkout, and the billable type whose source supplied it. */
    record Pending(VisitChargeSource.VisitCharge charge, BillableOrderType type) {
    }

    /**
     * The units of each line of the checkout no live invoice bills yet, in the order given; zero when a line is
     * billed in full.
     *
     * <p>The whole checkout is read at once, the surest matches first (review of #1943): every line's order, then
     * the same price-list item for every line, then the same service, then the same words, then one consultation. A
     * line typed at the till with only a label is therefore never taken by a charge whose own item is billed on
     * another line, which left a second charge of the same label billed twice when the typed line came first. Among
     * the lines matched by words, the charges and the live lines that name the most identifiers go first: they have
     * the fewest other matches. What is left does not depend on the order of the live lines or of the charges.
     */
    int[] unitsLeft(List<Pending> checkout) {
        int count = checkout.size();
        long[] left = new long[count];
        for (int i = 0; i < count; i++) {
            VisitChargeSource.VisitCharge charge = checkout.get(i).charge();
            long units = charge.quantity();
            if (charge.sourceOrderId() != null) {
                units -= unitsOnLiveLines(checkout.get(i).type().name(), charge.sourceOrderId());
            }
            left[i] = Math.max(units, 0);
        }
        for (int i = 0; i < count; i++) {
            VisitChargeSource.VisitCharge charge = checkout.get(i).charge();
            left[i] -= claim(unlinked, left[i], line -> samePriceListItem(line, charge));
        }
        for (int i = 0; i < count; i++) {
            VisitChargeSource.VisitCharge charge = checkout.get(i).charge();
            left[i] -= claim(unlinked, left[i], line -> sameService(line, charge));
        }
        List<Unlinked> mostNamedFirst = new ArrayList<>(unlinked);
        mostNamedFirst.sort(Comparator.comparingInt((Unlinked candidate) -> identifiersOf(candidate.line)).reversed());
        List<Integer> chargesMostNamedFirst = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            chargesMostNamedFirst.add(i);
        }
        chargesMostNamedFirst.sort(
            Comparator.comparingInt((Integer i) -> identifiersOf(checkout.get(i).charge())).reversed());
        for (int i : chargesMostNamedFirst) {
            Pending pending = checkout.get(i);
            left[i] -= claim(mostNamedFirst, left[i], line -> sameWords(line, pending));
        }
        int[] rest = new int[count];
        for (int i = 0; i < count; i++) {
            if (checkout.get(i).type() == BillableOrderType.CONSULTATION && isConsultation(checkout.get(i).charge())) {
                left[i] -= claim(unlinked, left[i], line -> BillingLineCategory.isConsultation(line, itemCategory));
            }
            rest[i] = (int) Math.max(left[i], 0);
        }
        return rest;
    }

    private long unitsOnLiveLines(String type, UUID orderId) {
        if (unitsOfOrder != null) {
            return unitsOfOrder.applyAsLong(type, orderId);
        }
        return linked.stream()
            .filter(line -> type.equals(line.getSourceOrderType()) && orderId.equals(line.getSourceOrderId()))
            .mapToLong(VisitAlreadyBilled::unitsOf).sum();
    }

    /** Takes up to {@code wanted} units from the candidates that match, in their order; what it took. */
    private static long claim(List<Unlinked> candidates, long wanted, Predicate<InvoiceItem> matches) {
        long taken = 0;
        for (Unlinked candidate : candidates) {
            if (taken >= wanted) {
                break;
            }
            if (candidate.unitsFree > 0 && matches.test(candidate.line)) {
                long units = Math.min(candidate.unitsFree, wanted - taken);
                candidate.unitsFree -= (int) units;
                taken += units;
            }
        }
        return taken;
    }

    private static UUID itemOf(VisitChargeSource.VisitCharge charge) {
        return charge.tariff() != null ? charge.tariff().itemId() : null;
    }

    private static UUID serviceOf(VisitChargeSource.VisitCharge charge) {
        return charge.service() != null ? charge.service().getId() : null;
    }

    private static UUID serviceOf(InvoiceItem line) {
        return line.getRelatedService() != null ? line.getRelatedService().getId() : null;
    }

    /** How many of the two identifiers (price-list item, service) the charge names. */
    private static int identifiersOf(VisitChargeSource.VisitCharge charge) {
        return (itemOf(charge) != null ? 1 : 0) + (serviceOf(charge) != null ? 1 : 0);
    }

    /** How many of the two identifiers (price-list item, service) the live line names. */
    private static int identifiersOf(InvoiceItem line) {
        return (line.getPriceListItemId() != null ? 1 : 0) + (serviceOf(line) != null ? 1 : 0);
    }

    /**
     * Whether both name a price-list item. An identifier both sides carry decides alone (review of #1943): two
     * items of the price list may share a label, so a line that names another item, or another service, never
     * covers this charge, whatever its words.
     */
    private static boolean bothNameAnItem(InvoiceItem line, VisitChargeSource.VisitCharge charge) {
        return itemOf(charge) != null && line.getPriceListItemId() != null;
    }

    private static boolean bothNameAService(InvoiceItem line, VisitChargeSource.VisitCharge charge) {
        return serviceOf(charge) != null && serviceOf(line) != null;
    }

    /** Both name a price-list item, and it is the same one. */
    private static boolean samePriceListItem(InvoiceItem line, VisitChargeSource.VisitCharge charge) {
        return bothNameAnItem(line, charge) && itemOf(charge).equals(line.getPriceListItemId());
    }

    /** The price-list items do not decide (one side names none), both name a service, and it is the same one. */
    private static boolean sameService(InvoiceItem line, VisitChargeSource.VisitCharge charge) {
        return !bothNameAnItem(line, charge) && bothNameAService(line, charge)
            && serviceOf(charge).equals(serviceOf(line));
    }

    /**
     * No identifier decides (one side names neither, e.g. a line typed at the till), the two are not known to be of
     * different kinds, and the words are the same. The charge's words are cut as a line's are when it is posted, so
     * a long label still matches its own line when the event is delivered again.
     */
    private boolean sameWords(InvoiceItem line, Pending pending) {
        VisitChargeSource.VisitCharge charge = pending.charge();
        if (bothNameAnItem(line, charge) || bothNameAService(line, charge)
                || line.getItemCategory() == ItemCategory.MEDICATION
                || differentKinds(kindOf(line), kindOf(pending))) {
            return false;
        }
        String words = folded(asPosted(charge.description()));
        return !words.isEmpty() && Objects.equals(words, folded(line.getItemDescription()));
    }

    /**
     * Review of #1943: the same words do not make a procedure billed at the till the laboratory test ordered
     * afterwards. Two kinds differ only when both are known and say what the care is: a line or a charge with no
     * category, or the catch-all OTHER_SERVICE (what a recorded service gets from its name alone), may be anything,
     * and is still matched by its words. A medicine is never a line of the visit's checkout (it is paid at the
     * pharmacy), so a medicine line covers none by its words.
     */
    private static boolean differentKinds(PriceListCategory one, PriceListCategory other) {
        return one != null && other != null && one != PriceListCategory.OTHER_SERVICE
            && other != PriceListCategory.OTHER_SERVICE && one != other;
    }

    /** What the live line bills, as coverage reads it ({@link BillingLineCategory}); a laboratory line says so. */
    private PriceListCategory kindOf(InvoiceItem line) {
        ItemCategory tillCategory = line.getItemCategory();
        PriceListCategory category = BillingLineCategory.of(line, itemCategory);
        if (category != null) {
            return category;
        }
        return tillCategory == ItemCategory.LAB_TEST ? PriceListCategory.LAB_TEST : null;
    }

    /** What the checkout's line bills, read as its own line will be: its item, else what it is posted for. */
    private PriceListCategory kindOf(Pending pending) {
        VisitChargeSource.VisitCharge charge = pending.charge();
        PriceListCategory fromItem = itemOf(charge) != null ? itemCategory.apply(itemOf(charge)) : null;
        if (fromItem != null) {
            return fromItem;
        }
        if (charge.coverageCategory() != null) {
            return charge.coverageCategory();
        }
        if (pending.type().coverageCategory() != null) {
            return pending.type().coverageCategory();
        }
        return charge.category() == ItemCategory.LAB_TEST ? PriceListCategory.LAB_TEST : null;
    }

    /** A description as the checkout posts it on a line: its first 255 characters. */
    private static String asPosted(String description) {
        return description != null && description.length() > 255 ? description.substring(0, 255) : description;
    }

    /** Whether the checkout's line is a consultation: posted as one, or priced from a consultation item. */
    private boolean isConsultation(VisitChargeSource.VisitCharge charge) {
        if (charge.coverageCategory() != null) {
            return charge.coverageCategory() == PriceListCategory.CONSULTATION;
        }
        return charge.tariff() != null && charge.tariff().itemId() != null
            && itemCategory.apply(charge.tariff().itemId()) == PriceListCategory.CONSULTATION;
    }

    private static int unitsOf(InvoiceItem line) {
        return line.getQuantity() != null ? Math.max(line.getQuantity(), 0) : 1;
    }

    /** Words compared without case, accents or extra spaces. */
    private static String folded(String words) {
        if (words == null) {
            return "";
        }
        return Normalizer.normalize(words, Normalizer.Form.NFD).replaceAll("\\p{M}+", "")
            .toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").strip();
    }
}

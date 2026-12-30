package com.example.hms.service.billing;

import com.example.hms.enums.PriceListCategory;
import com.example.hms.model.BillingInvoice;
import com.example.hms.model.InvoiceItem;

import java.text.Normalizer;
import java.util.ArrayList;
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
 *       words. An identifier both sides carry decides alone: words are compared only when one side has none;</li>
 *   <li>a consultation, against a consultation line of the visit (owner decision 2026-12-12: one consultation fee,
 *       so the one paid in advance is the visit's).</li>
 * </ol>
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

    /** The units of this line no live invoice bills yet; zero when it is billed in full. */
    int unitsLeft(VisitChargeSource.VisitCharge charge, BillableOrderType type) {
        long left = charge.quantity();
        if (charge.sourceOrderId() != null) {
            left -= unitsOnLiveLines(type.name(), charge.sourceOrderId());
        }
        left -= claim(left, line -> sameItem(line, charge));
        if (type == BillableOrderType.CONSULTATION && isConsultation(charge)) {
            left -= claim(left, line -> BillingLineCategory.isConsultation(line, itemCategory));
        }
        return (int) Math.max(left, 0);
    }

    private long unitsOnLiveLines(String type, UUID orderId) {
        if (unitsOfOrder != null) {
            return unitsOfOrder.applyAsLong(type, orderId);
        }
        return linked.stream()
            .filter(line -> type.equals(line.getSourceOrderType()) && orderId.equals(line.getSourceOrderId()))
            .mapToLong(VisitAlreadyBilled::unitsOf).sum();
    }

    /** Takes up to {@code wanted} units from the unlinked lines that match; what it took. */
    private long claim(long wanted, Predicate<InvoiceItem> matches) {
        long taken = 0;
        for (Unlinked candidate : unlinked) {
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

    /**
     * The same price-list item, else the same service of the hospital, else the same words. An identifier both sides
     * carry decides alone (review of #1943): two items of the price list may share a label, so a line that names
     * another item, or another service, never covers this charge, whatever its words. Words are compared only when
     * one side names neither (a line typed at the till).
     */
    private static boolean sameItem(InvoiceItem line, VisitChargeSource.VisitCharge charge) {
        UUID chargeItem = charge.tariff() != null ? charge.tariff().itemId() : null;
        if (chargeItem != null && line.getPriceListItemId() != null) {
            return chargeItem.equals(line.getPriceListItemId());
        }
        UUID chargeService = charge.service() != null ? charge.service().getId() : null;
        UUID lineService = line.getRelatedService() != null ? line.getRelatedService().getId() : null;
        if (chargeService != null && lineService != null) {
            return chargeService.equals(lineService);
        }
        String words = folded(charge.description());
        return !words.isEmpty() && Objects.equals(words, folded(line.getItemDescription()));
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

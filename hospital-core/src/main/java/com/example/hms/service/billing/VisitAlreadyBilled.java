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
import java.util.UUID;
import java.util.function.Function;
import java.util.function.ToLongBiFunction;

/**
 * QA r126 A-01: what a visit's live invoices already bill, so a checkout charges only the rest. A visit whose
 * consultation was paid before the doctor saw the patient had an issued invoice; the checkout then left the whole
 * visit alone, and the tests, the imaging and the acts ordered afterwards reached no invoice and no list.
 *
 * <p>Read once, under the visit's lock, from every live invoice of the visit except its check-in copay (a payment on
 * account, folded into the visit invoice when that is issued). Each line of the checkout is then reduced by what is
 * already billed:
 * <ol>
 *   <li>a line that names its order (a test, an examination, an act, blood, the days of a stay): the units of that
 *       order on a live line, wherever that line is (the rule {@code OrderChargeService} bills a late order by);</li>
 *   <li>then every line, against the visit's lines that name no order (typed or picked at the till, or posted
 *       before lines named their order): the same price-list item, else the same service, else the same words. An
 *       identifier both sides carry decides alone, and none of the three covers a kind of care known to be another
 *       (a procedure and a laboratory test of the same label);</li>
 *   <li>a consultation, against a consultation line of the visit (owner decision 2026-12-12: one consultation fee,
 *       so the one paid in advance is the visit's).</li>
 * </ol>
 * The lines that name no order are shared out among the whole checkout at once, the surest reasons first
 * ({@link HeaviestCover}), so what is left to bill depends neither on the order the lines came in nor on which
 * line was looked at first.
 * A unit already billed is counted once: the line that covered it covers nothing else. What no line covers is
 * billed, on a draft the cashier checks before issuing: a doubt shows as a line to check, never as care left out.
 *
 * <p>QA r127: care billed and paid on an invoice that names no visit was billed again on the visit's draft. The
 * lines of such invoices the caller hands in ({@link #alsoCountNamingNoVisit}) are shared out with the visit's own,
 * under narrower rules, because nothing says they are the visit's: only the same item, the same service or the same
 * words cover (never « one consultation fee »), only the units the line still bills after its credit notes, and
 * the caller records each line used ({@link #usedNamingNoVisit}) so that it is never counted for another visit.
 * Because a line so recorded is lost to every other visit, a line of the visit's own invoices that covers for the
 * same reason is always taken first (review of #1947).
 */
final class VisitAlreadyBilled {

    /** A live line of the visit that names no order, and the units of it nothing has been matched to yet. */
    private static final class Unlinked {
        private final InvoiceItem line;
        /** QA r127: the line stands on an invoice that names no visit. */
        private final boolean namesNoVisit;
        private int unitsFree;
        private int unitsUsed;

        private Unlinked(InvoiceItem line) {
            this.line = line;
            this.namesNoVisit = false;
            this.unitsFree = unitsOf(line);
        }

        private Unlinked(InvoiceItem line, int unitsStillBilled) {
            this.line = line;
            this.namesNoVisit = true;
            this.unitsFree = Math.max(unitsStillBilled, 0);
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

    /**
     * QA r127: also counts these lines, which stand on issued invoices of the same patient that name no visit. To be
     * called before {@link #unitsLeft}. A line that names an order, a medicine line and a line its credit notes
     * emptied bring nothing.
     *
     * @param lines    the candidate lines (the caller chose the patient, the hospital, the window and the status)
     * @param credited what the credit notes in force took off a line, by line id; null or a missing id reads as none
     */
    VisitAlreadyBilled alsoCountNamingNoVisit(java.util.Collection<InvoiceItem> lines,
                                              java.util.Map<UUID, java.math.BigDecimal> credited) {
        for (InvoiceItem line : lines == null ? List.<InvoiceItem>of() : lines) {
            if (line == null || line.getSourceOrderId() != null) {
                continue;
            }
            java.math.BigDecimal off = credited != null && line.getId() != null ? credited.get(line.getId()) : null;
            Integer still = LineAfterCredits.of(line, off).acts();
            unlinked.add(new Unlinked(line, still != null ? still : unitsOf(line)));
        }
        return this;
    }

    /**
     * QA r128: the same lines, each with the units it billed at a moment the caller names (before its invoice
     * was cancelled, or before a credit note took acts off it): what the visit would still have to bill had the
     * line not stopped billing. Read by {@code CountedCareWarning} only, which writes nothing. To be called
     * before {@link #unitsLeft}.
     */
    VisitAlreadyBilled alsoCountNamingNoVisitBilling(java.util.Map<InvoiceItem, Integer> unitsByLine) {
        if (unitsByLine != null) {
            unitsByLine.forEach((line, units) -> {
                if (line != null && line.getSourceOrderId() == null) {
                    unlinked.add(new Unlinked(line, units != null ? units : unitsOf(line)));
                }
            });
        }
        return this;
    }

    /** QA r127: the lines naming no visit that {@link #unitsLeft} counted at least one unit of. */
    List<InvoiceItem> usedNamingNoVisit() {
        return unlinked.stream().filter(candidate -> candidate.namesNoVisit && candidate.unitsUsed > 0)
            .map(candidate -> candidate.line).toList();
    }

    /** QA r127: the units of lines naming no visit that {@link #unitsLeft} counted, in all. */
    int unitsUsedNamingNoVisit() {
        return unlinked.stream().filter(candidate -> candidate.namesNoVisit).mapToInt(candidate -> candidate.unitsUsed)
            .sum();
    }

    /** A line of the checkout, and the billable type whose source supplied it. */
    record Pending(VisitChargeSource.VisitCharge charge, BillableOrderType type) {
    }

    /** How a live line covers a line of the checkout, from the weakest reason to the surest; NONE when it does not. */
    private enum Cover {
        NONE, CONSULTATION, WORDS, SERVICE, ITEM
    }

    /** Above this many units to cover, the surest reasons are still preferred, but no longer strictly. */
    private static final long MOST_UNITS_RANKED = 100_000;

    /**
     * Review of #1947: up to this many units to cover, a line of the visit's own invoices is preferred to a line
     * naming no visit that would cover for the same reason. Above it (no visit comes near), the two weigh the same:
     * the worths, and their sums along a path of {@link HeaviestCover}, must stay well within a long (here a unit
     * is worth at most 1 001 to the power 4).
     */
    private static final long MOST_UNITS_OWN_PREFERRED = 1_000;

    /**
     * The units of each line of the checkout no live invoice bills yet, in the order given; zero when a line is
     * billed in full.
     *
     * <p>First the units of each line's own order on live lines. Then the whole checkout is set against the live
     * lines that name no order, at once (review of #1943): each pair of a checkout line and a live line is covered
     * for one reason at most ({@link #coverOf}), and the units are shared out so that the most units are covered for
     * the surest reason (the same item), then the most for the next (the same service, the same words, one
     * consultation) - {@link HeaviestCover}. No line of the checkout is left to bill while another sharing would
     * have covered it for a reason as sure, and what is left does not depend on the order the live lines or the
     * checkout's lines come in: both are sorted by what they are before they are shared out.
     */
    int[] unitsLeft(List<Pending> checkout) {
        int count = checkout.size();
        List<Integer> charges = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            charges.add(i);
        }
        charges.sort(Comparator.comparing((Integer i) -> keyOf(checkout.get(i))));
        List<Unlinked> lines = new ArrayList<>(unlinked);
        lines.sort(Comparator.comparing((Unlinked candidate) -> keyOf(candidate.line)));

        long[] wanted = new long[count];
        long wantedInAll = 0;
        for (int k = 0; k < count; k++) {
            wanted[k] = unitsNoOrderLineBills(checkout.get(charges.get(k)));
            wantedInAll += wanted[k];
        }
        long[] free = new long[lines.size()];
        for (int j = 0; j < free.length; j++) {
            free[j] = lines.get(j).unitsFree;
        }
        long step = Math.min(wantedInAll, MOST_UNITS_RANKED) + 1;
        long[][] worth = new long[count][free.length];
        for (int k = 0; k < count; k++) {
            for (int j = 0; j < free.length; j++) {
                worth[k][j] = worthOf(lines.get(j), checkout.get(charges.get(k)), step, wantedInAll);
            }
        }
        long[][] covered = HeaviestCover.of(wanted, free, worth);

        int[] rest = new int[count];
        for (int k = 0; k < count; k++) {
            long left = wanted[k];
            for (int j = 0; j < free.length; j++) {
                left -= covered[k][j];
                lines.get(j).unitsFree -= (int) covered[k][j];
                lines.get(j).unitsUsed += (int) covered[k][j];
            }
            rest[charges.get(k)] = (int) Math.max(left, 0);
        }
        return rest;
    }

    /**
     * The units of the checkout's line that no live line naming its order bills. The kind of care is not asked
     * here, on purpose: the live line names the very order (its type and its id), so it bills that order whatever
     * category it shows.
     */
    private long unitsNoOrderLineBills(Pending pending) {
        VisitChargeSource.VisitCharge charge = pending.charge();
        long units = charge.quantity();
        if (charge.sourceOrderId() != null) {
            units -= unitsOnLiveLines(pending.type().name(), charge.sourceOrderId());
        }
        return Math.max(units, 0);
    }

    private long unitsOnLiveLines(String type, UUID orderId) {
        if (unitsOfOrder != null) {
            return unitsOfOrder.applyAsLong(type, orderId);
        }
        return linked.stream()
            .filter(line -> type.equals(line.getSourceOrderType()) && orderId.equals(line.getSourceOrderId()))
            .mapToLong(VisitAlreadyBilled::unitsOf).sum();
    }

    /**
     * What a unit of {@code line} is worth to {@code asked}; zero when it does not cover it.
     *
     * <p>Review of #1947: among sharings worth the same by their reasons, the one that takes the fewest units from
     * lines naming no visit. Such a line taken is recorded as this visit's and is lost to every other visit, so it
     * is taken only when no line of the visit's own invoices covers as surely; a second visit that needed it was
     * otherwise billed again. Every worth is scaled by more than all the units there are, and a unit of the
     * visit's own line adds one: the reasons still decide first, and alone.
     */
    private long worthOf(Unlinked line, Pending asked, long step, long wantedInAll) {
        long byReason = worthOf(coverOf(line, asked), step);
        if (byReason == 0 || wantedInAll > MOST_UNITS_OWN_PREFERRED) {
            return byReason;
        }
        return byReason * (wantedInAll + 1) + (line.namesNoVisit ? 0 : 1);
    }

    /** What a unit covered for this reason is worth: one of a surer reason outweighs every unit of a weaker one. */
    private static long worthOf(Cover cover, long step) {
        long worth = cover == Cover.NONE ? 0 : 1;
        for (int rank = Cover.CONSULTATION.ordinal(); rank < cover.ordinal(); rank++) {
            worth *= step;
        }
        return worth;
    }

    /**
     * The one reason a live line covers a line of the checkout, or NONE (review of #1943).
     * <ul>
     *   <li>An identifier both sides carry decides alone: when both name a price-list item, only the same item
     *       covers; else when both name a service, only the same service; the words are compared only when one side
     *       names neither (a line typed at the till). Two items, or two services, may share a label.</li>
     *   <li>The same rule on the kind of care applies to all three ({@link #sameCareAsFarAsKnown}): a laboratory
     *       line never covers a procedure, be it by the same words, by the same service (a service prices whatever
     *       bears its name) or by the same item (whose category then gives both sides the same kind, unless the
     *       price list no longer answers for it).</li>
     *   <li>Failing those, a consultation line covers a consultation (owner decision 2026-12-12: one fee per
     *       episode). The kind of care is not asked a second time there, on purpose: that step is itself a match on
     *       the category, each side read as the consultation fee reads it ({@link BillingLineCategory}), and the
     *       line need not be the same consultation.</li>
     * </ul>
     */
    private Cover coverOf(Unlinked candidate, Pending pending) {
        InvoiceItem line = candidate.line;
        Cover same = sameCareAsFarAsKnown(line, pending) ? sameThing(line, pending.charge()) : Cover.NONE;
        // QA r127: a line on an invoice that names no visit covers only the very same thing; « one consultation
        // fee per episode » speaks of the visit's own invoices.
        if (same != Cover.NONE || candidate.namesNoVisit) {
            return same;
        }
        boolean oneFee = pending.type() == BillableOrderType.CONSULTATION && isConsultation(pending.charge())
            && BillingLineCategory.isConsultation(line, itemCategory);
        return oneFee ? Cover.CONSULTATION : Cover.NONE;
    }

    /** The same item, else the same service, else the same words; an identifier both sides carry decides alone. */
    private static Cover sameThing(InvoiceItem line, VisitChargeSource.VisitCharge charge) {
        if (itemOf(charge) != null && line.getPriceListItemId() != null) {
            return itemOf(charge).equals(line.getPriceListItemId()) ? Cover.ITEM : Cover.NONE;
        }
        if (serviceOf(charge) != null && serviceOf(line) != null) {
            return serviceOf(charge).equals(serviceOf(line)) ? Cover.SERVICE : Cover.NONE;
        }
        // The charge's words are cut as a line's are when it is posted, so a long label still matches its own line
        // when the event is delivered again.
        String words = folded(asPosted(charge.description()));
        return !words.isEmpty() && words.equals(folded(line.getItemDescription())) ? Cover.WORDS : Cover.NONE;
    }

    /**
     * Whether the live line may bill the same care as the checkout's line, as far as their kinds are known. Two
     * kinds differ only when both are known and say what the care is: a line or a charge with no category, or the
     * catch-all OTHER_SERVICE (what a recorded service gets from its name alone), may be anything. A medicine is
     * never a line of the visit's checkout (it is paid at the pharmacy), so a medicine line bills none of its care.
     */
    private boolean sameCareAsFarAsKnown(InvoiceItem line, Pending pending) {
        if (line.getItemCategory() == ItemCategory.MEDICATION) {
            return false;
        }
        PriceListCategory one = kindOf(line);
        PriceListCategory other = kindOf(pending);
        return one == null || other == null || one == PriceListCategory.OTHER_SERVICE
            || other == PriceListCategory.OTHER_SERVICE || one == other;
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

    /**
     * Everything the sharing reads of a line of the checkout, as one sort key: two lines with the same key are the
     * same to it, so sorting by it makes the result the same whatever order the sources gave their lines in.
     */
    private static String keyOf(Pending pending) {
        VisitChargeSource.VisitCharge charge = pending.charge();
        return String.join("|", pending.type().name(), folded(asPosted(charge.description())),
            String.valueOf(itemOf(charge)), String.valueOf(serviceOf(charge)),
            String.valueOf(charge.coverageCategory()), String.valueOf(charge.category()),
            String.valueOf(charge.quantity()), String.valueOf(charge.sourceOrderId()));
    }

    /** The same for a live line; its id last, so the lines of an invoice (a hash set) always come in one order. */
    private static String keyOf(InvoiceItem line) {
        return String.join("|", folded(line.getItemDescription()), String.valueOf(line.getPriceListItemId()),
            String.valueOf(serviceOf(line)), String.valueOf(line.getCoverageCategory()),
            String.valueOf(line.getItemCategory()), String.valueOf(unitsOf(line)), String.valueOf(line.getId()));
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

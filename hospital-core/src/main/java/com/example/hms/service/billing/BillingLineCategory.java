package com.example.hms.service.billing;

import com.example.hms.enums.PriceListCategory;
import com.example.hms.model.InvoiceItem;
import com.example.hms.model.Treatment;

import java.util.UUID;
import java.util.function.Function;

/**
 * The ONE classification of what a visit's line bills, read by coverage ({@link InvoiceCoverageService}) and by the
 * one-consultation-per-episode rule ({@link ConsultationFeeDecision}).
 *
 * <p>A line priced from (or picked from) the hospital's price list bills its item's category: a recorded service
 * priced from a CONSULTATION item is a consultation, though the checkout posts it with no category of its own
 * (a tariffed line takes its category from the item). Any other line bills what it was posted for (QA D3603). A
 * recorded service not billed yet is classified the same way before its invoice exists: its tariff item's category
 * when the price list prices it, else the words of its name (QA D3980, {@link ConsultationChargeSource}).
 */
public final class BillingLineCategory {

    /** A line's words that name a consultation, in the languages of the till (EN/FR/ES). */
    private static final java.util.regex.Pattern TYPED_CONSULTATION = java.util.regex.Pattern.compile(
        "^\\s*(?:consultations?|consultas?)(?![\\p{L}-])",
        java.util.regex.Pattern.CASE_INSENSITIVE | java.util.regex.Pattern.UNICODE_CASE);

    private static final java.util.Set<com.example.hms.enums.ItemCategory> NOT_A_SERVICE =
        java.util.Collections.unmodifiableSet(java.util.EnumSet.of(com.example.hms.enums.ItemCategory.LAB_TEST,
            com.example.hms.enums.ItemCategory.MEDICATION));

    private BillingLineCategory() {
    }

    /**
     * The line's category: its item's ({@code itemCategory} answers null for an item that is unknown or not this
     * hospital's), else what the line was posted for. Null for a line that names neither.
     */
    public static PriceListCategory of(InvoiceItem line, Function<UUID, PriceListCategory> itemCategory) {
        if (line == null) {
            return null;
        }
        PriceListCategory fromItem = line.getPriceListItemId() != null && itemCategory != null
            ? itemCategory.apply(line.getPriceListItemId()) : null;
        return fromItem != null ? fromItem : line.getCoverageCategory();
    }

    /**
     * Whether the line bills a consultation: the one reading of it, for the episode's fee and for the refusal to take
     * that fee away. A line typed at the till with no price-list act names no category; a service line whose words
     * begin with « consultation » then bills one (review of #1775: it was not seen, and the stay billed another). A
     * laboratory or medicine line, or one that only mentions a consultation (« Bilan pré-consultation »), does not.
     */
    public static boolean isConsultation(InvoiceItem line, Function<UUID, PriceListCategory> itemCategory) {
        PriceListCategory category = of(line, itemCategory);
        if (category != null || line == null || line.getPriceListItemId() != null
            || line.getItemDescription() == null) {
            return category == PriceListCategory.CONSULTATION;
        }
        return !NOT_A_SERVICE.contains(line.getItemCategory())
            && TYPED_CONSULTATION.matcher(line.getItemDescription()).find();
    }

    /**
     * A recorded service before it is billed: the category of the price-list item that will price it, when there is
     * one ({@code tariffItemCategory}, null otherwise), else by the words of its name.
     */
    public static PriceListCategory ofRecordedService(Treatment service, PriceListCategory tariffItemCategory) {
        if (tariffItemCategory != null) {
            return tariffItemCategory;
        }
        return service == null || service.getName() == null ? null : ConsultationChargeSource.serviceCategoryOf(service);
    }
}

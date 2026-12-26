package com.example.hms.payload.dto.billing;

import com.example.hms.enums.PriceListLinkType;

/**
 * QA r117 M-02: something the hospital did lately that its price list does not price on its own.
 *
 * @param linkType what the missing link would be, as the price-list form offers it
 * @param linkKey  the key to link: a {@code PriceListSystemKey} for a stay or a consultation; null for an act,
 *                 which is named by {@code name}
 * @param name     the act as it was ordered; null for a stay or a consultation, named by its key
 * @param uses     how many times in the period
 * @param billedAs the {@code PriceListSystemKey} whose price is taken instead (a wrong amount, silently); null when
 *                 there is none, and the line is posted at zero for the cashier to price
 */
public record PriceLinkGapDTO(PriceListLinkType linkType, String linkKey, String name, long uses, String billedAs) {
}

package com.example.hms.enums;

public enum StockTransactionType {
    RECEIPT,
    DISPENSE,
    ADJUSTMENT,
    TRANSFER,
    RETURN,
    /**
     * QA D2670 (r65): stock taken off a lot by a counter sale ({@code referenceId} is the sale). Written only by
     * the sale itself, never through the manual movement form.
     */
    SALE,
    /**
     * QA D3403 / D3415 (r70): units set aside, not for sale: a cancelled fill that is damaged, expired or
     * contaminated, or a controlled drug a patient brought back. Counted OUT of the saleable stock and INTO the
     * quarantine. Written right after the RETURN that brought the units back (the two rows leave the lot as it was),
     * never through the manual movement form.
     */
    QUARANTINE,
    /**
     * QA D3415 (r70): quarantined units destroyed, witnessed for a controlled drug. Out of the quarantine; the
     * saleable stock does not move. Written only by the quarantine destruction.
     */
    DESTRUCTION,
    /**
     * QA D2681 (r82): units a nurse took off a ward store for the ward's care (the store's own consumption, no
     * prescription fill). Written only by the ward draw, never through the manual movement form.
     */
    WARD_DRAW,
    /**
     * QA R97-35: a pack conversion (packs restated as the units they hold). No stock moves: the quantity is what
     * the conversion added to the count, so the ledger's balance stays the stock, and it is never an adjustment,
     * a receipt or a consumption. Written only by the pack-size conversion, never through the manual movement
     * form. Rows written before this type are ADJUSTMENT rows {@code PackConversionMovement} recognises.
     */
    CONVERSION,
    /**
     * QA R97-28: the part of a controlled dose's draw that was discarded at the bedside (half an ampoule
     * given, the other half discarded), witnessed. No stock moves: the units left the pharmacy when they
     * were handed over, so the ledger's balance stays the stock. {@code referenceId} is the administration.
     * Written only by the dose itself ({@code ControlledAdministrationWaste}), never through the manual
     * movement form.
     */
    ADMINISTRATION_WASTE
}

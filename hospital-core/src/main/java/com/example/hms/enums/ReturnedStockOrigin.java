package com.example.hms.enums;

/**
 * Where medicine that comes back to a pharmacy comes back from. The origin, with the state of the units
 * ({@link ReturnedStockCondition}), decides whether they may be sold again
 * ({@code StockQuarantine.quarantines}).
 *
 * <p>Owner decision 2026-12-05 (WHO TRS 908 annex 9 § 6.3, TRS 1025 annex 7 § 9): medicine that was handed to a
 * patient or a customer is never taken back as stock. It is quarantined, then destroyed, with a record. The one
 * exception is a dose of the establishment's own pharmacy that never left the establishment, with the pharmacist's
 * sign-off ({@link #CLOSED_CIRCUIT}).
 */
public enum ReturnedStockOrigin {
    /** A prepared fill that was never handed over: it never left the counter. */
    PREPARED_FILL(false, false),
    /** Stock issued to another store of the same hospital and sent back: it was never dispensed. */
    OWN_STORE(false, true),
    /** Units that were handed to a patient or a counter customer. Never back on sale, whatever their state. */
    PATIENT(true, true),
    /**
     * A dose filled for an inpatient order that was not given and never left the establishment, attested by a
     * pharmacist. Treated as stock that stayed in the hospital's own circuit.
     */
    CLOSED_CIRCUIT(false, true);

    private final boolean neverBackOnSale;
    private final boolean leftThePharmacy;

    ReturnedStockOrigin(boolean neverBackOnSale, boolean leftThePharmacy) {
        this.neverBackOnSale = neverBackOnSale;
        this.leftThePharmacy = leftThePharmacy;
    }

    /** True when units of this origin are quarantined whatever their state. */
    public boolean isNeverBackOnSale() {
        return neverBackOnSale;
    }

    /** True when the units left the pharmacy's own custody (a controlled drug is then always quarantined). */
    public boolean hasLeftThePharmacy() {
        return leftThePharmacy;
    }
}

package com.example.hms.enums;

/**
 * QA r117 (V779): how a medicine may leave the pharmacy counter.
 *
 * <p>Nothing is seeded: every entry starts {@link #UNCLASSIFIED} and a pharmacist classifies it through the
 * catalogue's approval circuit, as the controlled flag is set. A controlled substance is never sold over the
 * counter whatever its class.
 */
public enum MedicationDispensingClass {

    /** Sold at the counter with no prescription. */
    OVER_THE_COUNTER,

    /** Sold at the counter only against a paper prescription the seller records on the sale. */
    PRESCRIPTION_ONLY,

    /** Nobody classified it yet: sold as before, and the counter says so. */
    UNCLASSIFIED;

    /** No value is the unclassified entry (a version written before V779 carries none). */
    public static MedicationDispensingClass orUnclassified(MedicationDispensingClass value) {
        return value == null ? UNCLASSIFIED : value;
    }
}

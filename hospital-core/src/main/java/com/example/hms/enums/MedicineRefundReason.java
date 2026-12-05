package com.example.hms.enums;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;

/**
 * Owner decision 2026-12-05 (refunds and returns): why a medicine is refunded. A sale of medicine is final
 * (« vente ferme »): a refund is asked only for one of these reasons, from the list the hospital allows.
 *
 * <p>Legal basis (research notes of 2026-12-05): a dispensing error and a defective product fall under the general
 * law of obligations and the 2017 competition law (art. 56, 61); a recalled batch under the Code de la santé
 * publique art. 217; an overcharge under its art. 184 (no price above the regulated one). A recalled batch and an
 * overcharge can never be switched off. {@link #GOODWILL} (the patient changed their mind) is no legal right: it is
 * off unless the hospital turns it on.
 */
public enum MedicineRefundReason {
    /** The wrong product, strength or quantity was dispensed. */
    DISPENSING_ERROR(true, false),
    /** The product was defective or not as it should be (altered, expired when dispensed). */
    DEFECTIVE_PRODUCT(true, false),
    /** The batch was withdrawn or recalled by the authority. */
    RECALLED_BATCH(true, true),
    /** The price charged was above the right one (regulated price, double charge, till error). */
    OVERCHARGE(true, true),
    /** A commercial gesture: the patient no longer wants the medicine. Off by default. */
    GOODWILL(false, false);

    private final boolean allowedByDefault;
    private final boolean alwaysAllowed;

    MedicineRefundReason(boolean allowedByDefault, boolean alwaysAllowed) {
        this.allowedByDefault = allowedByDefault;
        this.alwaysAllowed = alwaysAllowed;
    }

    /** Whether a hospital that never chose allows this reason. */
    public boolean isAllowedByDefault() {
        return allowedByDefault;
    }

    /** Whether no hospital may switch this reason off. */
    public boolean isAlwaysAllowed() {
        return alwaysAllowed;
    }

    /** The reasons a hospital that never chose allows. */
    public static Set<MedicineRefundReason> defaults() {
        EnumSet<MedicineRefundReason> reasons = EnumSet.noneOf(MedicineRefundReason.class);
        for (MedicineRefundReason reason : values()) {
            if (reason.allowedByDefault) {
                reasons.add(reason);
            }
        }
        return Collections.unmodifiableSet(reasons);
    }
}

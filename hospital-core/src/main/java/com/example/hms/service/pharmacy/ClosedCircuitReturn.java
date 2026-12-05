package com.example.hms.service.pharmacy;

import com.example.hms.exception.FieldBusinessException;
import com.example.hms.model.pharmacy.Dispense;
import com.example.hms.model.pharmacy.Pharmacy;
import com.example.hms.utility.RoleValidator;

import java.util.UUID;

/**
 * Owner decision 2026-12-05 (Code de la santé publique art. 166; WHO TRS 1025 annex 7 § 9.3 to 9.5 by analogy): the
 * one case where a filled medicine may go back on the shelf. All of these hold:
 *
 * <ul>
 *   <li>the fill is of an <b>inpatient order</b>: the dose went to a ward of the establishment, not to a patient
 *       who left with it;</li>
 *   <li>the store is one of the <b>hospital's own</b> (its in-house pharmacy), never a partner;</li>
 *   <li>a <b>pharmacist</b> of the hospital records the return and says the units never left the establishment.</li>
 * </ul>
 *
 * <p>The state of the units and the controlled-drug rule still apply afterwards
 * ({@link StockQuarantine#quarantines}): units that are not intact, and a controlled drug, are quarantined all the
 * same. Any other return of a filled medicine is quarantined, then destroyed.
 */
public final class ClosedCircuitReturn {

    /** The request property a refusal names. */
    public static final String FIELD = "closedCircuit";
    public static final String INPATIENT_ONLY_KEY = "stockTransaction.return.closedCircuit.inpatientOnly";
    public static final String PHARMACIST_ONLY_KEY = "stockTransaction.return.closedCircuit.pharmacistOnly";

    private ClosedCircuitReturn() {
    }

    /** Whether the fill is one the exception can apply to: an inpatient order filled by the hospital's own store. */
    public static boolean eligible(Dispense dispense, Pharmacy store) {
        return dispense != null && dispense.getPrescription() != null
                && dispense.getPrescription().isInpatientOrder()
                && PharmacyStores.isOwnStore(store);
    }

    /** Refuses the sign-off on a fill it does not apply to, or from someone who is not a pharmacist there. */
    public static void require(Dispense dispense, Pharmacy store, RoleValidator roleValidator) {
        if (!eligible(dispense, store)) {
            throw new FieldBusinessException(FIELD, INPATIENT_ONLY_KEY);
        }
        UUID userId = roleValidator.getCurrentUserId();
        UUID hospitalId = store.getHospital() != null ? store.getHospital().getId() : null;
        if (userId == null || hospitalId == null || !roleValidator.canSignOffClosedCircuitReturn(userId, hospitalId)) {
            throw new FieldBusinessException(FIELD, PHARMACIST_ONLY_KEY);
        }
    }
}

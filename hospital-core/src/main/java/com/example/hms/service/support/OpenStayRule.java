package com.example.hms.service.support;

import com.example.hms.repository.AdmissionRepository;
import com.example.hms.repository.PatientRepository;

import java.util.Optional;
import java.util.UUID;

/**
 * QA D304 / R117-I-01: the one-open-stay rule, the same for every path that opens a stay.
 *
 * <p>The database states only what it can state exactly: never two open stays of one patient at one hospital
 * (V771). Whether another hospital's open stay refuses the admission is decided here: it does, unless it is the
 * stay she left in labour for the admitting hospital ({@link AdmissionRepository#existsOpenAdmissionBlocking}).
 * That check reads other rows, so it is only true for as long as nobody else writes one: the patient row lock is
 * taken first and held to the end of the caller's transaction, which makes two admissions of one patient, at one
 * hospital or at two, run one after the other. The second one then reads the first one's stay and gets the plain
 * refusal, never the database's duplicate error.
 */
public final class OpenStayRule {

    /** Whose open stay refuses the admission. */
    public enum Refusal {
        /** The admitting hospital has an open stay of its own for the patient: it can close it itself. */
        OPEN_HERE,
        /** Another hospital's open stay refuses the admission: this hospital has nothing to close. */
        OPEN_ELSEWHERE
    }

    private OpenStayRule() {
    }

    /**
     * Locks the patient row, then answers the refusal, or nothing when a stay may be opened at
     * {@code hospitalId}. Call inside the transaction that inserts the stay.
     */
    public static Optional<Refusal> refusalUnderPatientLock(PatientRepository patients, AdmissionRepository admissions,
                                                            UUID patientId, UUID hospitalId) {
        patients.lockByIdUnscoped(patientId);
        if (!admissions.existsOpenAdmissionBlocking(patientId, hospitalId)) {
            return Optional.empty();
        }
        return Optional.of(admissions.existsOpenAdmissionAt(patientId, hospitalId)
            ? Refusal.OPEN_HERE : Refusal.OPEN_ELSEWHERE);
    }
}

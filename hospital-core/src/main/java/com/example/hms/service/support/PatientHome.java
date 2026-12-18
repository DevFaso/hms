package com.example.hms.service.support;

import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;

/**
 * Which hospital and organisation own a patient's record, and the one place a record takes a home after it was
 * created.
 *
 * <p>The home resolves, in this order (as {@link PatientOrganisationBoundary} reads it):</p>
 * <ol>
 *   <li>the hospital in {@link Patient#getHospitalId()}, with that hospital's organisation;</li>
 *   <li>else the organisation stamped on the record ({@link Patient#getOrganizationId()}).</li>
 * </ol>
 * <p>It is read from the record only, never from its registrations. A record for which neither resolves takes, under
 * its row lock ({@link PatientOrganisationBoundary#lockHome}), the hospital of its earliest registration if it has
 * one, else the hospital that registers it, as a record created there would. A record that has a home keeps it: no
 * update, no later registration and no removed one moves it.</p>
 */
public final class PatientHome {

    private PatientHome() {
    }

    /** Whether a home resolves for the record. */
    public static boolean resolves(Patient patient) {
        return patient.getHospitalId() != null || patient.getOrganizationId() != null;
    }

    /**
     * Makes {@code hospital} the record's home when none resolves. Called with the record's row lock held.
     *
     * @return whether the record took {@code hospital} as its home
     */
    public static boolean claimIfNone(Patient patient, Hospital hospital) {
        if (patient == null || hospital == null || resolves(patient)) {
            return false;
        }
        patient.setHospitalId(hospital.getId());
        if (hospital.getOrganization() != null) {
            patient.setOrganizationId(hospital.getOrganization().getId());
        }
        return true;
    }
}

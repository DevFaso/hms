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
 *   <li>else the organisation stamped on the record ({@link Patient#getOrganizationId()});</li>
 *   <li>else the hospital of the patient's earliest registration.</li>
 * </ol>
 * <p>A record for which none of them resolves takes the hospital that registers it as its home, as a record created
 * there would. A record that has a home keeps it: no update and no later registration moves it.</p>
 */
public final class PatientHome {

    private PatientHome() {
    }

    /**
     * Whether a home resolves for the record.
     *
     * @param hasRegistration whether the patient already holds a registration (any hospital, active or not),
     *                        read before the new one is saved
     */
    public static boolean resolves(Patient patient, boolean hasRegistration) {
        return patient.getHospitalId() != null || patient.getOrganizationId() != null || hasRegistration;
    }

    /**
     * Makes {@code hospital} the record's home when none resolves.
     *
     * @param hasRegistration whether the patient already holds a registration, read before the new one is saved
     * @return whether the record took {@code hospital} as its home
     */
    public static boolean claimIfNone(Patient patient, Hospital hospital, boolean hasRegistration) {
        if (patient == null || hospital == null || resolves(patient, hasRegistration)) {
            return false;
        }
        patient.setHospitalId(hospital.getId());
        if (hospital.getOrganization() != null) {
            patient.setOrganizationId(hospital.getOrganization().getId());
        }
        return true;
    }
}

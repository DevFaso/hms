package com.example.hms.repository;

import com.example.hms.model.Patient;
import com.example.hms.model.PatientHospitalRegistration;
import com.example.hms.model.User;

/**
 * Whether a registration found through the patient's indexes really carries the identifier: its record
 * number, the patient's e-mail address, the account name, the registration name, or the patient's name
 * (first and last, or first, middle and last), compared whole and in any letter case on the values the
 * entity reads. The indexes only narrow the rows (a name token matches the start of a word), so the
 * caller keeps a candidate only when this says yes; it is the comparison the plain query makes.
 */
final class RegistrationIdentifierMatch {

    private RegistrationIdentifierMatch() {
    }

    static boolean matches(PatientHospitalRegistration registration, String identifier) {
        if (registration == null || identifier == null) {
            return false;
        }
        String typed = identifier.trim();
        if (typed.isEmpty()) {
            return false;
        }
        if (typed.equalsIgnoreCase(nonNull(registration.getMrn()))
                || typed.equalsIgnoreCase(nonNull(registration.getPatientFullName()))) {
            return true;
        }
        Patient patient = registration.getPatient();
        if (patient == null) {
            return false;
        }
        User user = patient.getUser();
        if (typed.equalsIgnoreCase(nonNull(patient.getEmail()))
                || (user != null && typed.equalsIgnoreCase(nonNull(user.getUsername())))) {
            return true;
        }
        String first = nonNull(patient.getFirstName());
        String last = nonNull(patient.getLastName());
        if (typed.equalsIgnoreCase(first + " " + last)) {
            return true;
        }
        return patient.getMiddleName() != null
            && typed.equalsIgnoreCase(first + " " + patient.getMiddleName() + " " + last);
    }

    private static String nonNull(String value) {
        return value == null ? "" : value;
    }
}

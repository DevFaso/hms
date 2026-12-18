package com.example.hms.service.support;

import com.example.hms.exception.FieldBusinessException;
import com.example.hms.model.Patient;
import com.example.hms.security.PatientNationalUniqueId;
import com.example.hms.utility.PatientMatchKeys;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.function.Supplier;

/**
 * The identity a desk must type before it may see or link a record whose home is another organisation: the first
 * and last name and the date of birth of the record, and at least one strong identifier (phone, national ID or
 * record number), every one typed matching the record.
 *
 * <p>One rule for both places that reach a record of another organisation: the link of an existing patient
 * ({@code POST /registrations}) and the registration form's duplicate check ({@code POST
 * /patients/registration-match}).</p>
 */
public final class CrossOrganisationIdentity {

    public static final String PHONE = "PHONE";
    public static final String NATIONAL_UNIQUE_ID = "NATIONAL_UNIQUE_ID";
    public static final String RECORD_NUMBER = "RECORD_NUMBER";

    private CrossOrganisationIdentity() {
    }

    /**
     * What of the typed identity matches the stored record, by name ({@link #PHONE}, {@link #NATIONAL_UNIQUE_ID},
     * {@link #RECORD_NUMBER}): empty unless the names and the date of birth match, at least one strong identifier
     * was typed, and every one typed matches.
     *
     * @param recordNumbers the record numbers the patient holds, read only when one was typed
     */
    public static List<String> matchedOn(Patient patient, String firstName, String lastName, LocalDate dateOfBirth,
                                         String phone, String nationalUniqueId, String recordNumber,
                                         String callingCode, Supplier<Collection<String>> recordNumbers) {
        if (patient == null || dateOfBirth == null || patient.getDateOfBirth() == null
            || !patient.getDateOfBirth().equals(dateOfBirth)
            || !PatientMatchKeys.sameIdentity(patient, firstName, lastName, dateOfBirth)) {
            return List.of();
        }
        List<String> matched = new ArrayList<>();
        if (!isBlank(phone)) {
            if (!PatientMatchKeys.samePhone(patient.getPhoneNumberPrimary(), phone, callingCode)
                && !PatientMatchKeys.samePhone(patient.getPhoneNumberSecondary(), phone, callingCode)) {
                return List.of();
            }
            matched.add(PHONE);
        }
        if (!isBlank(nationalUniqueId)) {
            if (!sameNationalUniqueId(nationalUniqueId, patient.getNationalUniqueId())) {
                return List.of();
            }
            matched.add(NATIONAL_UNIQUE_ID);
        }
        if (!isBlank(recordNumber)) {
            String typed = recordNumber.trim();
            Collection<String> held = recordNumbers == null ? List.of() : recordNumbers.get();
            if (held == null || held.stream().noneMatch(stored -> stored != null && stored.trim().equalsIgnoreCase(typed))) {
                return List.of();
            }
            matched.add(RECORD_NUMBER);
        }
        return List.copyOf(matched);
    }

    private static boolean sameNationalUniqueId(String typed, String stored) {
        try {
            return PatientNationalUniqueId.matches(PatientNationalUniqueId.normalize(typed), stored);
        } catch (FieldBusinessException notAnIu) {
            return false;
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}

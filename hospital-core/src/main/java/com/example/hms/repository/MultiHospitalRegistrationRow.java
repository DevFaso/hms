package com.example.hms.repository;

import com.example.hms.payload.dto.PatientMultiHospitalSummaryDTO;

import java.util.Comparator;
import java.util.Locale;
import java.util.UUID;

/**
 * One registration of a patient registered at more than one hospital, with the patient's name parts as
 * the entity reads them (decrypted when they are stored encrypted). The display name and the order are
 * made here, in Java: the database cannot join or order encrypted columns.
 */
public record MultiHospitalRegistrationRow(UUID patientId, String firstName, String middleName, String lastName,
                                           UUID hospitalId, String hospitalName) {

    /** By last name, then first name, then hospital name, in any letter case. */
    static final Comparator<MultiHospitalRegistrationRow> ORDER = Comparator
        .comparing((MultiHospitalRegistrationRow row) -> folded(row.lastName()))
        .thenComparing(row -> folded(row.firstName()))
        .thenComparing(row -> folded(row.hospitalName()));

    /** The first name, the middle name when there is one, and the last name, each trimmed. */
    String displayName() {
        String middle = trimmed(middleName());
        return trimmed(firstName()) + (middle.isEmpty() ? "" : " " + middle) + " " + trimmed(lastName());
    }

    PatientMultiHospitalSummaryDTO toSummary() {
        return PatientMultiHospitalSummaryDTO.builder()
            .patientId(patientId())
            .patientName(displayName())
            .hospitalId(hospitalId())
            .hospitalName(hospitalName())
            .build();
    }

    private static String trimmed(String value) {
        return value == null ? "" : value.trim();
    }

    private static String folded(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT);
    }
}

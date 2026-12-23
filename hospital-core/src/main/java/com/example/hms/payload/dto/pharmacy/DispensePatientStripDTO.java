package com.example.hms.payload.dto.pharmacy;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * R116-RT1-M1: what the person filling a prescription reads about the patient before handing the medicine over:
 * the age, the sex, the latest weight and the current allergies. Nothing else of the record is here, so a role
 * that dispenses without reading the chart (the pharmacy verifier) gets it whole.
 */
@Schema(description = "The patient's age, sex, latest weight and current allergies, for the dispense form.")
public record DispensePatientStripDTO(
    UUID patientId,
    LocalDate dateOfBirth,
    Integer ageYears,
    String gender,
    Double latestWeightKg,
    LocalDateTime latestWeightRecordedAt,
    @Schema(description = "The hospital the latest weight was taken at, when it is not the dispensing one; else null.")
    String latestWeightHospitalName,
    List<Allergy> allergies,
    @Schema(description = "The patient's sharing opt-out holds back allergies recorded at other hospitals.")
    boolean allergiesWithheld) {

    /** One active allergy: the substance and how severe it is. */
    public record Allergy(UUID id, String allergenDisplay, String severity) {
    }
}

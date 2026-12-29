package com.example.hms.payload.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.List;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PatientProfileUpdateRequestDTO {

    /** Optional; null/omitted retains, explicit empty clears. */
    @com.fasterxml.jackson.annotation.JsonProperty(access = com.fasterxml.jackson.annotation.JsonProperty.Access.WRITE_ONLY)
    private String nationalUniqueId;

    @com.fasterxml.jackson.annotation.JsonProperty(access = com.fasterxml.jackson.annotation.JsonProperty.Access.WRITE_ONLY)
    private boolean allowNationalUniqueIdDuplicate;

    @com.fasterxml.jackson.annotation.JsonProperty(access = com.fasterxml.jackson.annotation.JsonProperty.Access.WRITE_ONLY)
    private String nationalUniqueIdDuplicateReason;

    /**
     * Optional national health code (free text, no format check); null/omitted retains, explicit empty clears.
     * See {@code NationalHealthCode}.
     */
    @com.fasterxml.jackson.annotation.JsonProperty(access = com.fasterxml.jackson.annotation.JsonProperty.Access.WRITE_ONLY)
    private String nationalHealthCode;

    /** The staff's decision to save a code another record of this hospital already holds. */
    @com.fasterxml.jackson.annotation.JsonProperty(access = com.fasterxml.jackson.annotation.JsonProperty.Access.WRITE_ONLY)
    private boolean allowNationalHealthCodeDuplicate;

    @com.fasterxml.jackson.annotation.JsonProperty(access = com.fasterxml.jackson.annotation.JsonProperty.Access.WRITE_ONLY)
    private String nationalHealthCodeDuplicateReason;

    // QA D926: the front desk corrects the identity a patient was registered
    // with. Each field is optional (null = unchanged); a required one sent
    // blank is refused, never cleared.

    @Size(max = 100)
    private String firstName;

    @Size(max = 100)
    private String middleName;

    @Size(max = 100)
    private String lastName;

    /** Same rule as the entity ({@code @Past}), so a refusal is a field 400, never a 500 at flush. */
    @jakarta.validation.constraints.Past
    private java.time.LocalDate dateOfBirth;

    /** QA D1373: one of {@link com.example.hms.enums.PatientGender}, refused by name otherwise. */
    @Size(max = 10)
    @jakarta.validation.constraints.Pattern(regexp = com.example.hms.enums.PatientGender.CODES,
        flags = jakarta.validation.constraints.Pattern.Flag.CASE_INSENSITIVE, message = "{patient.gender.invalid}")
    private String gender;

    @Size(max = 100)
    @com.example.hms.validation.PhoneNumber(groups = PatientRequestDTO.HomeContacts.class)
    private String phoneNumberPrimary;

    @Size(max = 100)
    @com.example.hms.validation.PhoneNumber(groups = PatientRequestDTO.HomeContacts.class)
    private String phoneNumberSecondary;

    @Email(message = "{validation.email.invalid}", groups = PatientRequestDTO.HomeContacts.class)
    @Size(max = 150)
    private String email;

    @Size(max = 255)
    private String addressLine1;

    @Size(max = 255)
    private String addressLine2;

    @Size(max = 100)
    private String city;

    @Size(max = 100)
    private String state;

    @Size(max = 100)
    private String postalCode;

    @Size(max = 100)
    private String country;

    /**
     * QA D1036: the blood group captured at registration, correctable like the
     * rest of the demographics: A, B, AB or O with its Rhesus sign. Blank
     * clears it. QA D1383: the same pattern as PUT and POST (AboGroup).
     */
    @jakarta.validation.constraints.Pattern(regexp = com.example.hms.enums.AboGroup.BLOOD_TYPE_CODES,
        flags = jakarta.validation.constraints.Pattern.Flag.CASE_INSENSITIVE, message = "{patient.bloodType.invalid}")
    private String bloodType;

    /** Self-reported free text — optional (Tier 2 item 38). */
    @Size(max = 100, message = "{patientProfile.ethnicity.size}")
    private String ethnicity;

    @Size(max = 100)
    private String emergencyContactName;

    @Size(max = 20)
    @com.example.hms.validation.PhoneNumber
    private String emergencyContactPhone;

    /** QA D926: who the emergency contact or guardian is to the patient ("Mère"). */
    @Size(max = 50)
    private String emergencyContactRelationship;

    @Size(max = 255)
    private String preferredPharmacy;

    @Size(max = 2000)
    private String careTeamNotes;

    /**
     * QA r70 D3223: the patient's personal past medical history, as a clinician records it on the chart (the
     * Synthèse's « Antécédents médicaux »). Written by a doctor, nurse or midwife of the acting hospital only;
     * refused for the desk. Blank clears it.
     */
    @Size(max = 500, message = "{patient.medicalHistorySummary.size}")
    private String medicalHistorySummary;

    private List<String> chronicConditions;
}

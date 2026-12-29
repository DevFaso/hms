package com.example.hms.payload.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PatientRequestDTO {

    /**
     * The checks of the contact fields, which only the patient's home organisation writes: another organisation
     * reads them masked, and a full replace it sends keeps them as stored, unchecked. Every other path validates
     * this group with {@link jakarta.validation.groups.Default}.
     */
    public interface HomeContacts {
    }
    /** The staff's reason for keeping a possible duplicate as a separate person. */
    @com.fasterxml.jackson.annotation.JsonProperty(access = com.fasterxml.jackson.annotation.JsonProperty.Access.WRITE_ONLY)
    @Size(max = 2000, message = "{patient.duplicateReview.reasonTooLong}")
    private String duplicateReviewReason;
    /** Optional; null/omitted retains an existing IU, explicit empty clears it. */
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

    // Optional: Insurance info for patient intake
    private PatientInsuranceRequestDTO insurance;

    private UUID id;

    @NotBlank(message = "{patient.firstName.required}")
    private String firstName;

    @NotBlank(message = "{patient.lastName.required}")
    private String lastName;

    @Size(max = 50, message = "{patient.middleName.size}")
    private String middleName;

    @NotNull(message = "{patient.dateOfBirth.required}")
    private LocalDate dateOfBirth;

    /** QA D1373: one of {@link com.example.hms.enums.PatientGender}, refused by name otherwise. */
    @NotBlank(message = "{patient.gender.required}")
    @Size(max = 10, message = "{patient.gender.size}")
    @jakarta.validation.constraints.Pattern(regexp = com.example.hms.enums.PatientGender.CODES,
        flags = jakarta.validation.constraints.Pattern.Flag.CASE_INSENSITIVE, message = "{patient.gender.invalid}")
    private String gender;

    @Size(max = 255, message = "{patient.address.size}", groups = HomeContacts.class)
    private String address;

    private String addressLine1;
    private String addressLine2;

    private String city;
    private String state;
    private String zipCode;
    private String country;

    /** Self-reported free text — optional (Tier 2 item 38). */
    @Size(max = 100, message = "{patient.ethnicity.size}")
    private String ethnicity;

    @NotBlank(message = "{patient.phoneNumberPrimary.required}", groups = HomeContacts.class)
    // QA D1019: the number as the desk writes it ("+226 65 11 22 33", 16
    // characters) is stored in E.164 after this check; 15 refused a normal
    // written form. 30 leaves room for separators, the column holds 100.
    @Size(max = 30, message = "{patient.phoneNumberPrimary.size}", groups = HomeContacts.class)
    @com.example.hms.validation.PhoneNumber(groups = HomeContacts.class)
    private String phoneNumberPrimary;

    @com.example.hms.validation.PhoneNumber(groups = HomeContacts.class)
    private String phoneNumberSecondary;

    // Optional since V107 — phone-first: most patients have no email address.
    @Email(message = "{patient.email.invalid}", groups = HomeContacts.class)
    private String email;

    /**
     * Optional id of a confirmed SMS OTP challenge for phoneNumberPrimary
     * (POST /patients/phone-verification/confirm). When it checks out the
     * patient is stamped phoneVerifiedAt.
     */
    private UUID phoneVerificationId;

    // Guardian/emergency contact info - optional here, validated manually if under 18
    private String emergencyContactName;
    @com.example.hms.validation.PhoneNumber(groups = HomeContacts.class)
    private String emergencyContactPhone;
    private String emergencyContactRelationship;

    /** QA D1383: A, B, AB or O with its Rhesus sign, as PATCH requires (one vocabulary: AboGroup). */
    @Size(max = 5, message = "{patient.bloodType.size}")
    @jakarta.validation.constraints.Pattern(regexp = com.example.hms.enums.AboGroup.BLOOD_TYPE_CODES,
        flags = jakarta.validation.constraints.Pattern.Flag.CASE_INSENSITIVE, message = "{patient.bloodType.invalid}")
    private String bloodType;

    @Size(max = 255, message = "{patient.allergies.size}")
    private String allergies;

    @Size(max = 500, message = "{patient.medicalHistorySummary.size}")
    private String medicalHistorySummary;

    private String preferredPharmacy;
    private String careTeamNotes;
    private List<String> chronicConditions;

    // Another organisation's writer does not read the account, so it does not send it.
    @NotNull(message = "{patient.userId.required}", groups = HomeContacts.class)
    private UUID userId;

    private UUID organizationId;
    private UUID hospitalId;
    private UUID departmentId;
    @Builder.Default
    private boolean isActive = true;

    public boolean isMinor() {
        return dateOfBirth != null && java.time.Period.between(dateOfBirth, LocalDate.now()).getYears() < 18;
    }
}

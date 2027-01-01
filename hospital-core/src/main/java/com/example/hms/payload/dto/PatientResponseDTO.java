package com.example.hms.payload.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PatientResponseDTO {

    /**
     * D-SMS-1: set only on the answer to a staff edit that changed the primary phone. True when the linked
     * sign-in account now carries the number; false when the record was saved and the account kept its own
     * ({@link #accountPhoneSyncIssue} says why, never which account).
     */
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private Boolean accountPhoneSynced;

    /**
     * PHONE_ON_ANOTHER_ACCOUNT, STAFF_ACCOUNT, ACCOUNT_ACTIVE_VERIFY_REQUIRED, ACCOUNT_HAS_ITS_OWN_NUMBER or
     * NOT_A_SIGN_IN_NUMBER when
     * {@link #accountPhoneSynced} is false.
     */
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private String accountPhoneSyncIssue;

    public static final UUID ZERO = UUID.fromString("00000000-0000-0000-0000-000000000000");

    private UUID id;
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private String nationalUniqueIdMasked;
    /** The end of the national health code only; the whole code is read through its audited reveal. */
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private String nationalHealthCodeMasked;
    private String firstName;
    private String lastName;
    private String middleName;
    private LocalDate dateOfBirth;
    private String gender;
    private String address;
    private String addressLine1;
    private String addressLine2;
    private String city;
    private String state;
    private String zipCode;
    private String postalCode;
    private String country;

    /** Self-reported free text — optional (Tier 2 item 38). */
    private String ethnicity;
    private String phoneNumberPrimary;
    private String phoneNumberSecondary;
    private String email;
    private String emergencyContactName;
    private String emergencyContactPhone;
    private String emergencyContactRelationship;
    /** The group typed on the chart: declared, never verified. Shown through {@link #bloodGroup}. */
    private String bloodType;
    /** QA D3901: the declared group beside the laboratory's confirmed one, and the antibody flag on a chart read. */
    private BloodGroupStatusDTO bloodGroup;
    private String allergies;
    /** QA D504: the patient opted out of sharing and other hospitals' allergy rows are withheld here. */
    private boolean allergiesWithheld;

    /**
     * QA D504: the patient opted out of record sharing and nothing here
     * overrides it, so every clinical list on this read (problems, medications,
     * labs, vitals, notes, encounters, imaging) holds this hospital's rows
     * only. Says nothing about whether other rows exist.
     */
    private boolean recordsWithheld;
    private String medicalHistorySummary;
    private String preferredPharmacy;
    private String careTeamNotes;
    private String mrn;

    private String displayName;
    private String username;
    private String room;
    private String bed;
    private Integer hr;
    private String bp;
    private Integer spo2;

    @Builder.Default
    private List<String> flags = new ArrayList<>();

    @Builder.Default
    private List<String> risks = new ArrayList<>();

    @Builder.Default
    private List<String> chronicConditions = new ArrayList<>();

    private VitalSnapshot lastVitals;

    @Builder.Default
    private UUID organizationId        = ZERO;

    // ✅ Field initializers (work with MapStruct/Jackson)
    @Builder.Default
    private UUID   hospitalId            = ZERO;
    @Builder.Default
    private String hospitalName          = "";
    @Builder.Default
    private UUID   departmentId          = ZERO;
    private String departmentName;

    @Builder.Default
    private UUID   patientId             = ZERO;
    @Builder.Default
    private String patientName           = "";
    @Builder.Default
    private String patientEmail          = "";
    @Builder.Default
    private String patientPhoneNumber    = "";

    @Builder.Default
    private UUID   primaryHospitalId     = ZERO;
    @Builder.Default
    private String primaryHospitalName   = "";
    @Builder.Default
    private String primaryHospitalAddress= "";
    @Builder.Default
    private String primaryHospitalCode   = "";
    @Builder.Default
    private LocalDate registrationDate   = LocalDate.of(1970, 1, 1);

    private boolean active;
    /** QA D1488: set when a death is on record. {@code active} is the administrative flag, not this. */
    private boolean deceased;
    private LocalDateTime deceasedAt;
    /** A doctor has disputed the death at the acting hospital: care is permitted here pending review. */
    private boolean deathDisputed;
    /** The one rule ({@code DeceasedPatientGuard.careBlocked}), for the screens. */
    private boolean careBlockedByDeath;
    /**
     * Whether the caller may change the record's identity, contact details and other fields outside the shared
     * clinical data (ForeignPatientWrite). False when the record reaches the caller from another organisation
     * (ForeignOrganisationDemographics), whose such changes the server refuses.
     */
    @Builder.Default
    private boolean demographicsEditable = true;
    /**
     * QA R109-03: the emergency contact and the street address were left out of this answer because the record
     * reaches the caller from another organisation (ForeignOrganisationDemographics), not because none is recorded.
     * The screens say « visible only to the patient's home facility » instead of « none recorded ».
     */
    private boolean contactsWithheld;
    /** E8 #54 — every read of this chart needs a live break-the-glass session. */
    private boolean chartRestricted;
    private String chartRestrictionReason;
    private LocalDateTime chartRestrictedAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    /** Non-null iff the patient has a photo; the binary comes from the
     *  authenticated GET /patients/{id}/photo endpoint (V126). */
    private LocalDateTime photoUpdatedAt;

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class VitalSnapshot {
        private Integer heartRate;
        private String bloodPressure;
        private Integer systolicBp;
        private Integer diastolicBp;
        private Integer respiratoryRate;
        private Integer spo2;
        private Integer bloodGlucose;
        private Double temperature;
        private Double weightKg;
        private String bodyPosition;
        private String notes;
        private Boolean clinicallySignificant;
        private LocalDateTime recordedAt;
    }
}

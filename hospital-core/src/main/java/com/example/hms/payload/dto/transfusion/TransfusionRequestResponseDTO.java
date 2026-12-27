package com.example.hms.payload.dto.transfusion;

import com.example.hms.enums.AboGroup;
import com.example.hms.enums.BloodProductType;
import com.example.hms.enums.RhFactor;
import com.example.hms.enums.TransfusionRequestStatus;
import com.example.hms.enums.TransfusionUrgency;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TransfusionRequestResponseDTO {

    /** Existing when a recorded death was disputed: a prescriber's review comes first. */
    private boolean heldForReview;

    private UUID id;
    private UUID patientId;
    private String patientName;
    private String patientMrn;
    /** QA r117: shown beside the unit at the bedside check, with the name and the record number. */
    private java.time.LocalDate patientDateOfBirth;
    private UUID hospitalId;
    private UUID encounterId;
    private BloodProductType productType;
    private Integer unitsRequested;
    private String indication;
    private TransfusionUrgency urgency;
    private TransfusionRequestStatus status;
    private String requestedByName;
    /**
     * QA D1081 (D995 class): the user the server's author check compares the caller with, so a
     * list offers the author-only actions (cancel, edit, sign) on this row only to its author.
     */
    private java.util.UUID authorUserId;
    private LocalDateTime requestedAt;
    private LocalDateTime requiredBy;
    private String cancelReason;
    private String notes;

    /** The type and screen this request was raised against; null on emergency release. */
    private UUID bloodGroupId;
    private AboGroup patientAboGroup;
    private RhFactor patientRhFactor;
    /**
     * QA r70 D3221: the blood group a clinician recorded on the chart (A+ … O-). Declared, not typed: it is
     * shown as such and compared with the lab-typed group, and never stands in for it.
     */
    private String patientDeclaredBloodType;
    /** False when the screen has lapsed — the crossmatch path refuses on this. */
    private Boolean screenCurrent;

    /**
     * QA D3351: the patient is allo-immunised here (a positive antibody screen on record, never cleared), the
     * antibody is identified or this request has a referral decision, and the emergency declaration it carries.
     */
    private boolean alloImmunised;
    /**
     * The patient received O RhD positive red cells in an emergency while at risk (V380): a permanent flag that
     * follows the patient to every hospital, as the antibody flag does.
     */
    private boolean rhdPositiveExposed;
    /** When the newest such exposure happened. */
    private java.time.LocalDateTime rhdPositiveExposedAt;
    /** The hospital that recorded it. */
    private String rhdPositiveExposedHospitalName;
    /** The bag was given (true), or is out with no administration on record (false). Null with no exposure. */
    private Boolean rhdPositiveExposureConfirmed;
    private boolean antibodyWorkupServes;
    private com.example.hms.enums.VitalUrgencyLevel vitalUrgencyLevel;
    private String vitalUrgencyReason;
    private Boolean preTransfusionSampleDrawn;
    /** QA R117: the patient's earlier transfusion reactions, the newest first; null on a list row. */
    private List<PreviousReactionDTO> previousReactions;
    /**
     * QA r125 I-01: the group another hospital typed, for a patient this hospital has not typed. To read only:
     * no release, crossmatch or compatibility rule takes it. Null when typed here or when nothing is shared.
     */
    private GroupKnownElsewhereDTO groupKnownElsewhere;

    private List<BloodUnitResponseDTO> units;
    private List<CrossmatchResponseDTO> crossmatches;
    /** Every emergency release on this request, newest first, one per bag; empty on a list row. */
    private List<EmergencyBloodReleaseResponseDTO> emergencyReleases;
    private LocalDateTime createdAt;
}

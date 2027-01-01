package com.example.hms.payload.dto.storyboard;

import com.example.hms.payload.dto.RestrictedRowsDTO;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * Aggregated patient summary used by the persistent Storyboard banner that sits
 * above every chart route. Captures the four high-impact safety items:
 * allergies, active problems, the active encounter, and code status / advance
 * directives. Designed to be small enough to fit in the patient header on
 * a low-bandwidth mobile connection.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@JsonInclude(JsonInclude.Include.NON_NULL)
@Schema(description = "Persistent patient banner summary (allergies / problems / active encounter / code status).")
public class PatientStoryboardDTO {

    private PatientHeaderDTO patient;
    private List<AllergySummaryDTO> allergies;
    private List<com.example.hms.enums.IsolationPrecautionType> isolationPrecautions;
    /** QA D504: the patient opted out of sharing and other hospitals' allergy rows are withheld here. */
    private boolean allergiesWithheld;

    /**
     * QA D504: the patient opted out of record sharing and nothing here
     * overrides it, so every clinical list on this read (problems, medications,
     * labs, vitals, notes, encounters, imaging) holds this hospital's rows
     * only. Says nothing about whether other rows exist.
     */
    private boolean recordsWithheld;
    private List<ProblemSummaryDTO> problems;
    private ActiveEncounterDTO activeEncounter;
    /** QA D252: the most recent finished visit, filled only when none is open. */
    private ActiveEncounterDTO lastEncounter;
    private CodeStatusDTO codeStatus;
    /**
     * E9 #64 — problems this read withheld under decision D3, per recording
     * hospital; the banner renders them as restricted and offers
     * break-the-glass. Empty in-hospital.
     */
    private List<RestrictedRowsDTO> restrictedRows;

    /** Convenience flags so the UI can render badges without re-deriving them. */
    private boolean hasHighSeverityAllergy;
    private boolean hasChronicProblem;

    /** Hospital that scoped the response (echo of the request). */
    private UUID hospitalId;
    private String hospitalName;

    private LocalDateTime generatedAt;

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(description = "Demographics surfaced in the banner header.")
    public static class PatientHeaderDTO {
        private UUID id;
        private String mrn;
        private String firstName;
        private String lastName;
        private String fullName;
        private LocalDate dateOfBirth;
        private Integer ageYears;
        private String gender;
        private String bloodType;
        /** QA D3901: the declared group beside the laboratory's confirmed one, with the antibody flag. */
        private com.example.hms.payload.dto.BloodGroupStatusDTO bloodGroup;
        /** QA r70 D3220: the latest recorded weight (kg) and when it was taken; null when none is on file. */
        private Double latestWeightKg;
        private LocalDateTime latestWeightRecordedAt;
        /**
         * QA R116-P5-07: the hospital that weighed the patient, set when it is not the acting one (the weight
         * follows the patient on the same sharing rules as the vitals tab).
         */
        private String latestWeightHospitalName;
        /** The hospital whose registration {@link #mrn} is, for the answer shaping; never sent. */
        @com.fasterxml.jackson.annotation.JsonIgnore
        private UUID mrnHospitalId;
    }

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(description = "Active allergy entry rendered as a chip.")
    public static class AllergySummaryDTO implements com.example.hms.payload.dto.SourceHospitalRow {
        private UUID id;
        /** Hospital that recorded the allergy (E9 #56 provenance); null only for legacy rows without one. */
        private UUID hospitalId;
        private String hospitalName;
        private String allergenDisplay;
        private String allergenCode;
        private String severity;
        private String verificationStatus;
        private String reaction;
    }

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(description = "Active problem-list entry rendered as a chip.")
    public static class ProblemSummaryDTO implements com.example.hms.payload.dto.SourceHospitalRow {
        private UUID id;
        /** Hospital that recorded the row (E9 #59 provenance). */
        private UUID hospitalId;
        private String hospitalName;
        private String problemDisplay;
        private String problemCode;
        private String icdVersion;
        private String status;
        private String severity;
        private boolean chronic;
        private LocalDate onsetDate;
    }

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(description = "Most recent non-terminal encounter, if any.")
    public static class ActiveEncounterDTO {
        private UUID id;
        private String code;
        private String encounterType;
        private String status;
        private LocalDateTime encounterDate;
        private String departmentName;
        private String staffFullName;
        private String roomAssignment;
        private String chiefComplaint;
    }

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(description = "Resuscitation status and supporting advance directives.")
    public static class CodeStatusDTO {
        /** Free-text resuscitation status from {@code Patient.codeStatus} (e.g. FULL_CODE, DNR). */
        private String status;
        /** Active advance directives that justify or constrain the status. */
        private List<DirectiveSummaryDTO> directives;
    }

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(description = "Advance directive surfaced alongside the code status.")
    public static class DirectiveSummaryDTO implements com.example.hms.payload.dto.SourceHospitalRow {
        private UUID id;
        /** Hospital that recorded the row (E9 #59 provenance). */
        private UUID hospitalId;
        private String hospitalName;
        private String directiveType;
        private String status;
        private LocalDate effectiveDate;
        private LocalDate expirationDate;
        private String description;
    }
}

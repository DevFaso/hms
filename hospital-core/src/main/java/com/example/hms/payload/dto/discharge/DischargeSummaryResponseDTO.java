package com.example.hms.payload.dto.discharge;

import com.example.hms.enums.DischargeDisposition;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * Response DTO for discharge summaries
 * Part of Story #14: Discharge Summary Assembly
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class DischargeSummaryResponseDTO {

    private UUID id;
    
    private UUID patientId;
    private String patientName;
    private String patientMrn;

    private UUID encounterId;
    /**
     * Provisional platform rule: a note of the visit still waits for its author's signature, so the patient's
     * summary is shown "not finalised" until every note is signed.
     */
    private boolean pendingSignature;
    private String encounterType;

    private UUID hospitalId;
    private String hospitalName;

    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private UUID dischargingProviderId;
    private String dischargingProviderName;

    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private UUID assignmentId;
    
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private UUID approvalRecordId;

    @JsonFormat(pattern = "yyyy-MM-dd")
    private LocalDate dischargeDate;

    /**
     * QA r127 A-18: the day the visit began. A visit left open for days is listed under that day in the
     * patient's visit history and under its closing day here: the summary says both.
     */
    @JsonFormat(pattern = "yyyy-MM-dd")
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private LocalDate visitStartDate;

    @JsonFormat(pattern = "yyyy-MM-dd'T'HH:mm:ss")
    private LocalDateTime dischargeTime;

    private DischargeDisposition disposition;

    private String dischargeDiagnosis;
    private String hospitalCourse;
    private String dischargeCondition;

    // Structured instructions
    private String activityRestrictions;
    private String dietInstructions;
    private String woundCareInstructions;
    private String followUpInstructions;
    private String warningSigns;
    private String patientEducationProvided;

    // Collections
    private List<MedicationReconciliationDTO> medicationReconciliation;
    private List<PendingTestResultDTO> pendingTestResults;
    private List<FollowUpAppointmentDTO> followUpAppointments;
    private List<String> equipmentAndSupplies;

    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private String patientOrCaregiverSignature;
    
    @JsonFormat(pattern = "yyyy-MM-dd'T'HH:mm:ss")
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private LocalDateTime signatureDateTime;

    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private String providerSignature;
    
    @JsonFormat(pattern = "yyyy-MM-dd'T'HH:mm:ss")
    private LocalDateTime providerSignatureDateTime;

    private Boolean isFinalized;
    /** Review of #971 (D930): whether the signed-in user may update or delete this draft; the portal shows the buttons the server accepts. */
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private Boolean editableByCaller;
    /**
     * Review of #1788: the signed-in user is its discharging provider, under whichever of their staff records: the only
     * one who finalizes it. Decided here, since a session does not list a record of a hospital it no longer reaches.
     */
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private Boolean writtenByCaller;
    
    @JsonFormat(pattern = "yyyy-MM-dd'T'HH:mm:ss")
    private LocalDateTime finalizedAt;

    private String additionalNotes;

    @JsonFormat(pattern = "yyyy-MM-dd'T'HH:mm:ss")
    private LocalDateTime createdAt;

    @JsonFormat(pattern = "yyyy-MM-dd'T'HH:mm:ss")
    private LocalDateTime updatedAt;

    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private Long version;
}

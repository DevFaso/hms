package com.example.hms.payload.dto;

import com.example.hms.enums.AcuityLevel;
import com.example.hms.enums.AdmissionStatus;
import com.example.hms.enums.AdmissionType;
import com.example.hms.enums.DischargeDisposition;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Response DTO for admission details
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class AdmissionResponseDTO {

    private UUID id;
    
    // Patient info
    private UUID patientId;
    private String patientName;
    private String patientMrn;

    // Hospital info
    private UUID hospitalId;
    private String hospitalName;

    // Provider info
    private UUID admittingProviderId;
    private String admittingProviderName;

    /**
     * Most-recent non-terminal encounter for this admission's patient at the
     * admission's hospital, when one exists. Populated by the mapper so the
     * frontend (CPOE order-set picker, etc.) can attach orders to the right
     * clinical context without an extra round-trip. Null when no open
     * encounter exists at this hospital.
     */
    private UUID currentEncounterId;

    /** The stay's own INPATIENT encounter, open or closed (QA D135, V193). */
    private UUID encounterId;

    /** QA D219: that encounter's code, which an invoice is linked by. */
    private String encounterCode;

    /**
     * QA R97-31 (V675): the visit the admission came from (the open walk-in, consultation or emergency visit it
     * ended), so the chart and billing read the stay and that visit as one episode. Null for a direct admission.
     */
    private UUID originatingEncounterId;

    private UUID departmentId;
    private String departmentName;

    private String roomBed;

    /** Structured bed reference (P0 #4); null when only free-text roomBed is set. */
    private UUID bedId;

    /** The ward type of the structured bed (MATERNITY, NICU, ...): a screen narrows bed actions on it. */
    private String bedWardType;

    private AdmissionType admissionType;
    private AdmissionStatus status;
    private AcuityLevel acuityLevel;

    private LocalDateTime admissionDateTime;
    private LocalDateTime expectedDischargeDateTime;
    private LocalDateTime actualDischargeDateTime;

    /** QA D1381 (round 32): why the stay was cancelled, and when; null unless cancelled. */
    private String cancellationReason;
    private LocalDateTime cancelledAt;

    private String chiefComplaint;
    private String primaryDiagnosisCode;
    private String primaryDiagnosisDescription;
    private List<Map<String, String>> secondaryDiagnoses;

    private String admissionSource;

    // Order sets applied
    private List<AdmissionOrderSetResponseDTO> appliedOrderSets;

    private List<Map<String, Object>> customOrders;
    private String admissionNotes;

    // Attending physician
    private UUID attendingPhysicianId;
    private String attendingPhysicianName;

    private List<Map<String, String>> consultingPhysicians;

    // Discharge info
    private DischargeDisposition dischargeDisposition;
    /**
     * QA D803: the diagnosis at discharge. The discharge stores it on the
     * stay's encounter (QA D218), which the after-visit summary reads; the
     * admission response never carried it. Diagnoses joined with "; ".
     */
    private String dischargeDiagnosis;
    private String dischargeSummary;
    private String dischargeInstructions;
    
    private UUID dischargingProviderId;
    private String dischargingProviderName;

    private List<Map<String, Object>> followUpAppointments;

    private String insuranceAuthNumber;
    private Integer lengthOfStayDays;

    private Map<String, Object> metadata;

    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}

package com.example.hms.payload.dto.clinical;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.UUID;
import java.time.LocalDateTime;

/**
 * DTO for a patient card in the patient-flow kanban board.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PatientFlowItemDTO {

    private UUID patientId;
    private UUID encounterId;
    private UUID admissionId;
    private String patientName;
    private String room;
    private long elapsedMinutes;
    /** Recorded encounter/admission start; absent on legacy records. */
    private LocalDateTime startedAt;
    private String nurseAssigned;
    private String blockerTag;
    private String urgency;      // LOW, ROUTINE, URGENT, EMERGENT
    private String state;        // encounter/flow state label
    private String flowSource;   // "ENCOUNTER" or "ADMISSION"
    /** QA D994: the visit's type (EMERGENCY, OUTPATIENT, …), so the board can say "Urgences". */
    private String encounterType;
}

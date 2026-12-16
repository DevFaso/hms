package com.example.hms.payload.dto.discharge;

import com.example.hms.enums.MedicationReconciliationAction;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.UUID;

/**
 * DTO for medication reconciliation entries in discharge summaries
 * Part of Story #14: Discharge Summary Assembly
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class MedicationReconciliationDTO {

    @NotBlank(message = "{medicationReconciliation.medicationName.required}")
    @Size(max = 255)
    private String medicationName;

    @Size(max = 64)
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private String medicationCode;

    @Size(max = 100)
    private String dosage;

    @Size(max = 50)
    private String route;

    @Size(max = 100)
    private String frequency;

    @NotNull(message = "{medicationReconciliation.reconciliationAction.required}")
    private MedicationReconciliationAction reconciliationAction;

    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private Boolean wasOnAdmission;
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private Boolean givenDuringHospitalization;
    private Boolean continueAtDischarge;

    @Size(max = 1000)
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private String reasonForChange;

    @Size(max = 1000)
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private String prescriberNotes;

    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private UUID prescriptionId;

    @Size(max = 1000)
    private String patientInstructions;
}

package com.example.hms.payload.dto.portal;

import com.example.hms.payload.dto.procedure.ProcedureOrderResponseDTO;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.springframework.beans.BeanUtils;

/**
 * A procedure order as its patient receives it: the staff type, without the keys of the care team's
 * workflow flags. They are primitives, and {@code PatientSafeView.procedureOrder} does not copy them:
 * left in the JSON they would read as a wrong {@code false}. Absent, they say nothing.
 */
@JsonIgnoreProperties({"checklistConfirmed", "consentRequiredToStart"})
public class PatientProcedureOrderDTO extends ProcedureOrderResponseDTO {

    /** The patient's copy of an order already reduced to the patient's values. */
    public static PatientProcedureOrderDTO of(ProcedureOrderResponseDTO patientValues) {
        PatientProcedureOrderDTO copy = new PatientProcedureOrderDTO();
        BeanUtils.copyProperties(patientValues, copy);
        return copy;
    }
}

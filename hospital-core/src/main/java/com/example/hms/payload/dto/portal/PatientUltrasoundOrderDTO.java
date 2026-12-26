package com.example.hms.payload.dto.portal;

import com.example.hms.payload.dto.ultrasound.UltrasoundOrderResponseDTO;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.springframework.beans.BeanUtils;

/**
 * An ultrasound order as its patient receives it: the staff type, without the key of the care team's
 * review flag. It is a primitive, and {@code PatientSafeView.ultrasoundOrder} does not copy it: left
 * in the JSON it would read as a wrong {@code false}. Absent, it says nothing.
 */
@JsonIgnoreProperties({"obstetricRuleSkipped"})
public class PatientUltrasoundOrderDTO extends UltrasoundOrderResponseDTO {

    /** The patient's copy of an order already reduced to the patient's values. */
    public static PatientUltrasoundOrderDTO of(UltrasoundOrderResponseDTO patientValues) {
        PatientUltrasoundOrderDTO copy = new PatientUltrasoundOrderDTO();
        BeanUtils.copyProperties(patientValues, copy);
        return copy;
    }
}

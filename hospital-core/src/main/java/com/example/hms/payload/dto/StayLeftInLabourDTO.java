package com.example.hms.payload.dto;

import com.example.hms.enums.LaborStatus;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Re-test of QA R117-I-01: an open stay of this hospital whose patient has left in labour for another hospital since
 * the stay began. Her labour continues there; this hospital's stay, and its bed, stay open until a physician here
 * discharges her, and nothing else told the ward so.
 *
 * @param admissionId             the open stay, at the hospital that reads this
 * @param patientId               its patient
 * @param destinationHospitalName where her labour went, as the labour tab already names it
 * @param leftAt                  when her episode here closed
 * @param handedOver              true for a transfer with a handover, false when she arrived there without one
 */
public record StayLeftInLabourDTO(UUID admissionId, UUID patientId, String destinationHospitalName,
                                  LocalDateTime leftAt, boolean handedOver) {

    /** For the repository's projection. */
    public StayLeftInLabourDTO(UUID admissionId, UUID patientId, String destinationHospitalName,
                               LocalDateTime leftAt, LaborStatus status) {
        this(admissionId, patientId, destinationHospitalName, leftAt, status == LaborStatus.TRANSFERRED_OUT);
    }
}

package com.example.hms.payload.dto;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * An open stay, as the one-open-stay rule and the "left in labour" read need it: whose, where, since when, and
 * whether it holds a bed (a bed of the bed board, or a room typed at admission).
 */
public record OpenStayRow(UUID admissionId, UUID patientId, UUID hospitalId, LocalDateTime admittedAt, boolean bedHeld) {

    /** For the repository's projection. */
    public OpenStayRow(UUID admissionId, UUID patientId, UUID hospitalId, LocalDateTime admittedAt,
                       String roomBed, UUID bedId) {
        this(admissionId, patientId, hospitalId, admittedAt, bedId != null || (roomBed != null && !roomBed.isBlank()));
    }
}

package com.example.hms.payload.dto.clinical.labor;

import java.util.UUID;

/** A baby the desk registered from a delivery: who it is here, and nothing clinical of the birth. */
public record RegisteredNewbornDTO(UUID patientId, String displayName, String mrn, int birthOrder) {
}

package com.example.hms.payload.dto;

import java.time.LocalDateTime;

/** Minimal visit information needed by the desk before a walk-in. */
public record ReceptionOpenVisitDTO(LocalDateTime encounterDate, String departmentName) {
}

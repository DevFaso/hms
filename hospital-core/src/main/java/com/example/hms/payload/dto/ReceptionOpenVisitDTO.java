package com.example.hms.payload.dto;

import java.time.LocalDateTime;

/**
 * Minimal visit information needed by the desk before a walk-in. QA R103-02: the type, department and status let the
 * desk say whether the same walk-in would be refused as a duplicate, and whether the open visit is an admission.
 */
public record ReceptionOpenVisitDTO(LocalDateTime encounterDate, String departmentName,
                                    java.util.UUID departmentId, String encounterType, String status) {
}

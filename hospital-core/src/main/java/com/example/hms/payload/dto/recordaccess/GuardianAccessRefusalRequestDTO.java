package com.example.hms.payload.dto.recordaccess;

import com.example.hms.enums.GuardianRelationship;
import jakarta.validation.constraints.NotNull;

/**
 * QA D4803 (r82): staff refuse, after the in-person check, to give access to the person who asked. Only the
 * claimed relationship and a reason code are recorded (in the audit trail); nothing is granted.
 */
public record GuardianAccessRefusalRequestDTO(
    @NotNull(message = "{guardianAccess.relationship.required}") GuardianRelationship relationship,
    @NotNull(message = "{guardianAccess.refusalReason.required}") Reason reason
) {
    /** Why the request was refused. */
    public enum Reason {
        NO_DOCUMENT,
        DOCUMENT_DOES_NOT_MATCH,
        RELATIONSHIP_NOT_SHOWN,
        PATIENT_OBJECTS,
        OTHER
    }
}

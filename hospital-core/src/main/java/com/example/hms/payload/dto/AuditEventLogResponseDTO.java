package com.example.hms.payload.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;
import java.util.UUID;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AuditEventLogResponseDTO {

    /** AuditEventLog primary key. Exposed so the cross-tenant audit search
     * UI (MVP-8) can track table rows by a guaranteed-unique value rather
     * than a fingerprint composed of nullable fields (PR #228 review). */
    private UUID id;

    private String userName;
    private String hospitalName;
    private String roleName;
    private String eventType;
    private String eventDescription;
    private String details;
    private LocalDateTime eventTimestamp;
    private String ipAddress;
    private String status;
    private String resourceId;
    private String resourceName;
    private String entityType;
    /**
     * The name of the record the row is about (which hospital, which organisation), as the row
     * itself keeps it; null for an entity whose rows keep no business name, and for every row
     * about a person (a patient or an account is named only by the row's own text).
     */
    private String entityName;
    private String actorType;
    private String actorLabel;
    private UUID impersonatorUserId;
    private String impersonatorUsername;
}

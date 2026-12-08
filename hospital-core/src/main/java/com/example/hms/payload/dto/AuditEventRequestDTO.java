package com.example.hms.payload.dto;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.UUID;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
@Schema(description = "Request payload for logging an audit event.")
public class AuditEventRequestDTO {
    @Schema(description = "Human-readable name of the user performing the action.", example = "Sandra Off Admin")
    private String userName;

    @Schema(description = "Human-readable name of the role in the hospital context.", example = "Hospital Admin")
    private String roleName;

    @Schema(description = "Human-readable name of the hospital.", example = "General Hospital")
    private String hospitalName;

    @Schema(description = "Label of the target resource. Never a person's name, phone, e-mail or MRN: use "
        + "patientId or subjectUserId with a placeholder.", example = "Cardiology")
    private String resourceName;

    @Schema(description = "ID of the user performing the action. Null for SYSTEM/bootstrap flows.", example = "3fa85f64-5717-4562-b3fc-2c963f66afa6")
    private UUID userId;

    @Schema(description = "Assignment ID of the user in the hospital context. Null for SYSTEM/bootstrap flows.", example = "512a9d3b-051f-4139-bfbf-f61c1b8ad2e3")
    private UUID assignmentId;

    /**
     * QA D521/D533 — the hospital the action happened at, when the emitter
     * knows it but not the actor's assignment there. The audit service anchors
     * the row on the ACTOR's own active assignment at that hospital (never
     * anyone else's), which is what a hospital admin's audit log filters on;
     * a row with no anchor is invisible to them and shows no hospital name.
     */
    @Schema(description = "Hospital the action happened at; anchors the row on the actor's own assignment there.")
    private UUID hospitalId;

    @NotNull
    @Schema(description = "Type of event being logged.", requiredMode = Schema.RequiredMode.REQUIRED, example = "RECORD_SHARE")
    private AuditEventType eventType;

    @Schema(description = "Description of the event.", example = "Patient record shared with another hospital.")
    private String eventDescription;

    @Schema(description = "IP address of the user performing the action.", example = "198.51.100.1")
    private String ipAddress;

    @Schema(description = "Status of the event.", example = "SUCCESS")
    private AuditStatus status;

    @Schema(description = "Detailed payload or message associated with the event.")
    private Object details;

    @Schema(description = "Target resource UUID involved in the event.", example = "123e4567-e89b-12d3-a456-426614174000")
    private String resourceId;

    @Schema(description = "Entity type of the target resource (e.g., PATIENT, APPOINTMENT).", example = "PATIENT")
    private String entityType;

    /**
     * Patient this event concerns. Set it whenever the event touches one,
     * <b>especially</b> when {@code entityType} is something other than
     * {@code PATIENT} — those are exactly the rows that used to fall out
     * of "who viewed my records" (Tier 2 item 39). Left null, the service
     * falls back to the {@code entityType=PATIENT} convention, so an
     * emitter that already follows that needs no change.
     */
    @Schema(description = "Patient this event concerns. Set explicitly when entityType is not PATIENT "
        + "(e.g. BREAK_GLASS_SESSION, EligibilityCheck) so the event still reaches the patient's "
        + "disclosure list.", example = "123e4567-e89b-12d3-a456-426614174000")
    private UUID patientId;

    /**
     * The account this event is about, when it is about one (the user created,
     * the person a role was given to, the account a support session opened).
     * Never the actor: that is {@code userId}. The free-text fields name this
     * account with {@code AuditSubjectRef.USER} or {@code USERNAME}; the row
     * stores the reference and the reader's screen shows the name.
     */
    @Schema(description = "Account this event is about (not the actor). The free-text fields refer to it by "
        + "placeholder; the stored row keeps the id and the name is read when the row is shown.")
    private UUID subjectUserId;

    @Schema(description = "Real super-admin user id when this event was performed under a support-impersonation token (MVP-4). Null for normal sessions.")
    private UUID impersonatorUserId;

    @Schema(description = "Real super-admin username at the time the action was taken under impersonation.")
    private String impersonatorUsername;

}

package com.example.hms.model;

import org.hibernate.annotations.Immutable;
import com.example.hms.enums.ActorType;
import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;
import lombok.EqualsAndHashCode;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.NotFound;
import org.hibernate.annotations.NotFoundAction;

import java.time.LocalDateTime;
import java.util.Objects;
import java.util.UUID;

@Entity
@Immutable
@Table(
    name = "audit_event_logs",
    schema = "support",
    indexes = {
        @Index(name = "idx_audit_user_time", columnList = "user_id, event_timestamp"),
        @Index(name = "idx_audit_assignment", columnList = "assignment_id"),
        @Index(name = "idx_audit_type_time", columnList = "event_type, event_timestamp"),
        @Index(name = "idx_audit_entity", columnList = "target_entity_type, target_resource_id"),
        @Index(name = "idx_audit_patient_time", columnList = "patient_id, event_timestamp"),
        @Index(name = "idx_audit_hospital_time", columnList = "hospital_id, event_timestamp")
    }
)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@ToString(exclude = {"user", "assignment"})
@EqualsAndHashCode(callSuper = true, onlyExplicitlyIncluded = true)
public class AuditEventLog extends BaseEntity {
    @Size(max = 255)
    @Column(name = "role_name", length = 255)
    private String roleName;

    @ManyToOne(fetch = FetchType.EAGER, optional = true)
    @JoinColumn(name = "user_id", nullable = true,
        foreignKey = @ForeignKey(name = "fk_audit_user"))
    private User user;

    /**
     * Assignments are hard-deleted (user removal, {@code DELETE /assignments/..})
     * and on Postgres {@code assignment_id} has no foreign key (V33 only indexes
     * it), so audit rows outlive their assignment. Without {@code @NotFound} that
     * dangling id makes every audit view that loads the row throw
     * {@code FetchNotFoundException}; the snapshot columns keep the facts.
     */
    @ManyToOne(fetch = FetchType.EAGER)
    @NotFound(action = NotFoundAction.IGNORE)
    @JoinColumn(name = "assignment_id",
        foreignKey = @ForeignKey(name = "fk_audit_assignment"))
    private UserRoleHospitalAssignment assignment;

    @NotNull
    @Enumerated(EnumType.STRING)
    @Column(name = "event_type", nullable = false, length = 50)
    private AuditEventType eventType;

    /** R106-01: classify earlier fee notices for display, filters and counts without editing the audit trail. */
    @org.hibernate.annotations.Formula("""
        case when event_type = 'ENCOUNTER_UPDATE' and target_entity_type = 'ENCOUNTER'
          and (event_description like 'Consultation fee not repeated on admission %: billing pending on visit %'
            or event_description like 'Consultation fee not repeated on admission %: already billed on visit %')
        then 'CONSULTATION_FEE_NOT_REPEATED' else event_type end
        """)
    @Enumerated(EnumType.STRING)
    @com.fasterxml.jackson.annotation.JsonIgnore
    private AuditEventType displayEventType;

    public AuditEventType getDisplayEventType() {
        return displayEventType == null ? eventType : displayEventType;
    }

    @NotBlank
    @Size(max = 2048)
    @Column(name = "event_description", nullable = false, length = 2048)
    private String eventDescription;

    /** When the event happened (separate from BaseEntity.createdAt if you ever ingest past events). */
    @CreationTimestamp
    @Column(name = "event_timestamp", nullable = false, updatable = false)
    private LocalDateTime eventTimestamp;

    @Size(max = 45)
    @Column(name = "ip_address", length = 45)
    private String ipAddress;

    @Enumerated(EnumType.STRING)
    @Column(length = 20)
    private AuditStatus status;

    /** Denormalized snapshot fields for quick reads (optional). */
    @Size(max = 255)
    @Column(name = "user_name", length = 255)
    private String userName;

    @Size(max = 255)
    @Column(name = "hospital_name", length = 255)
    private String hospitalName;

    /** Use regular text column for details to avoid LOB stream errors. */
    @Column(name = "details", columnDefinition = "text")
    private String details;

    /** External/resource identifier (UUID-as-text or other). */
    @Size(max = 100)
    @Column(name = "target_resource_id", length = 100)
    private String resourceId;

    @Size(max = 50)
    @Column(name = "target_entity_type", length = 50)
    private String entityType;
    
        @Size(max = 255)
        @Column(name = "resource_name", length = 255)
        private String resourceName;

    /** USER when a real user triggered the event; SYSTEM for bootstrap / scheduled jobs. */
    @Enumerated(EnumType.STRING)
    @Column(name = "actor_type", nullable = false, length = 20)
    private ActorType actorType;

    /** Human-readable label for the actor (e.g. "Jane Doe" or "SYSTEM"). */
    @Size(max = 255)
    @Column(name = "actor_label", length = 255)
    private String actorLabel;

    /**
     * Real super-admin user id when this event was performed under an
     * impersonation token (MVP-4). Null for normal sessions. The {@link #user}
     * column still points at the impersonated target so downstream RBAC /
     * tenant-scope queries continue to work; this column preserves the
     * forensic trail back to the human who started the session.
     */
    @Column(name = "impersonator_user_id")
    private UUID impersonatorUserId;

    /** Real super-admin username at the time the action was taken. */
    @Size(max = 255)
    @Column(name = "impersonator_username", length = 255)
    private String impersonatorUsername;

    /**
     * Patient this event concerns, or null when it concerns none (logins,
     * role grants, stock receipts). Added by V141 for Tier 2 item 39.
     *
     * <p>Deliberately a bare UUID and <b>not</b> a {@code @ManyToOne}: an
     * audit row has to outlive the patient row it describes. Tenant purge
     * deletes patients, and a trail that gets cascaded away with its
     * subject — or that blocks the purge — is not a trail. Same call
     * {@link #resourceId} already makes.
     *
     * <p>Before this column the only patient linkage was the convention
     * {@code entityType = "PATIENT"} + {@code resourceId = patientId},
     * which three of the six patient-related emitters did not follow —
     * break-the-glass keyed on the session id, eligibility on the check
     * id. Anything querying by that convention silently missed them.
     * {@code AuditEventLogServiceImpl} still derives this from the old
     * convention when an emitter does not set it, so following either is
     * correct; not following one is what was broken.
     */
    @Column(name = "patient_id")
    private UUID patientId;

    /**
     * The hospital this row belongs to (QA D786, V235). Stamped from the
     * assignment's hospital when the row has one, and set by the server for a
     * SYSTEM row that acted on one hospital's data (a migration, a scheduled
     * job) and so has no assignment. A hospital-scoped audit reader sees a row
     * whose assignment is at one of its hospitals OR whose {@code hospitalId}
     * is; a row with neither (a platform-wide event) stays in the platform log.
     * Never taken from a client.
     *
     * <p>A bare UUID, not a {@code @ManyToOne}, for the reason {@link #patientId}
     * gives: an audit row outlives what it describes.
     */
    @Column(name = "hospital_id")
    private UUID hospitalId;

    @PrePersist
    @PreUpdate
    private void validateAndSnapshot() {
        snapshotFromAssignment();
        snapshotUserName();
    }

    private void snapshotFromAssignment() {
        if (assignment == null || assignment.getHospital() == null) {
            return;
        }
        if (assignment.getUser() != null && user != null
                && !Objects.equals(assignment.getUser().getId(), user.getId())) {
            throw new IllegalStateException("Audit assignment.user must match audit user");
        }
        if (hospitalName == null) {
            hospitalName = assignment.getHospital().getName();
        }
        if (hospitalId == null) {
            hospitalId = assignment.getHospital().getId();
        }
    }

    private void snapshotUserName() {
        if (user != null && userName == null) {
            userName = deriveUserNameFromUser();
        }
        // SYSTEM / bootstrap flows — no actor user entity
        if (user == null && (userName == null || userName.isBlank())) {
            userName = "SYSTEM";
        }
        deriveActorFields();
    }

    private String deriveUserNameFromUser() {
        String f = user.getFirstName() != null ? user.getFirstName().trim() : "";
        String l = user.getLastName() != null ? user.getLastName().trim() : "";
        String full = (f + " " + l).trim();
        return full.isEmpty() ? user.getEmail() : full;
    }

    private void deriveActorFields() {
        if (actorType == null) {
            actorType = (user == null) ? ActorType.SYSTEM : ActorType.USER;
        }
        if (actorLabel == null || actorLabel.isBlank()) {
            actorLabel = userName;
        }
    }
}

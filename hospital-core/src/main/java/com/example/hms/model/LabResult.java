package com.example.hms.model;

import com.example.hms.enums.AbnormalFlag;
import com.example.hms.enums.ActorType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.ForeignKey;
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
import org.hibernate.annotations.SQLRestriction;

import java.time.LocalDateTime;
import java.util.Objects;
import java.util.UUID;

@Entity
@Table(
    name = "lab_results",
    schema = "lab",
    indexes = {
        @Index(name = "idx_lab_result_order", columnList = "lab_order_id"),
        @Index(name = "idx_lab_result_date", columnList = "result_date"),
        @Index(name = "idx_lab_result_assignment", columnList = "assignment_id")
    }
)
/*
 * QA D820: a result whose order was voided as entered in error no longer loads,
 * anywhere: every repository query, findById, the order's collection, the
 * patient portal, the chart, the critical-value sweeps, FHIR. One restriction
 * on the entity rather than a clause on each of the dozens of reads, so a new
 * read cannot forget it. The row is kept (never deleted); the order still
 * reads ENTERED_IN_ERROR with its reason. No alias in the subquery: Hibernate
 * prefixes every bare identifier with the result's own alias, which is what
 * lab_order_id needs and an alias would break; the schema-qualified names are
 * left as written.
 */
@SQLRestriction("NOT EXISTS (SELECT 1 FROM lab.lab_orders WHERE lab.lab_orders.id = lab_order_id"
    + " AND lab.lab_orders.status = 'ENTERED_IN_ERROR')")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
@ToString(exclude = {"labOrder", "assignment"})
@EqualsAndHashCode(callSuper = true, onlyExplicitlyIncluded = true)
public class LabResult extends BaseEntity {

    // A reason exists exactly while the original author owns the correction.
    @Column(name = "return_reason", length = 500)
    private String returnReason;

    @jakarta.persistence.Version
    @org.hibernate.annotations.ColumnDefault("0")
    @Column(name = "workflow_version", nullable = false)
    private long workflowVersion;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "lab_order_id", nullable = false,
        foreignKey = @ForeignKey(name = "fk_labresult_order"))
    private LabOrder labOrder;

    @NotBlank
    @Column(name = "result_value", nullable = false, length = 2048)
    private String resultValue;

    @Column(name = "result_unit", length = 50)
    private String resultUnit;

    @NotNull
    @Column(name = "result_date", nullable = false)
    private LocalDateTime resultDate;

    @Column(name = "notes", length = 2048)
    private String notes;

    @Enumerated(EnumType.STRING)
    @Column(name = "abnormal_flag", length = 20)
    private AbnormalFlag abnormalFlag;

    /**
     * Context (role@hospital) of the user posting the result. Required
     * for USER-actor writes (the existing clinical path); always
     * {@code null} for SYSTEM-actor writes coming through the MLLP /
     * external-LIS ingestion path. The DB-level CHECK constraint
     * (chk_labresult_user_or_system, V61) enforces the same invariant.
     */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "assignment_id",
        foreignKey = @ForeignKey(name = "fk_labresult_assignment"))
    private UserRoleHospitalAssignment assignment;

    /**
     * Identifies whether this result was posted by a real user or by a
     * system/integration process. Drives the @PrePersist guards and the
     * CHECK constraint introduced in V61. Defaults to USER on legacy
     * rows so the existing clinical write path remains identical.
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "actor_type", nullable = false, length = 20)
    @Builder.Default
    private ActorType actorType = ActorType.USER;

    /**
     * Human-readable origin label for SYSTEM-actor writes (e.g.
     * {@code "MLLP:ROCHE_COBAS/LAB_A"}). Optional for USER writes.
     */
    @Size(max = 255)
    @Column(name = "actor_label", length = 255)
    private String actorLabel;

    /**
     * MSH-3 (sending application) of the inbound HL7 v2 ORU^R01 that
     * produced this row. Stored alongside {@link #sourceMessageControlId}
     * because HL7 v2 only guarantees MSH-10 uniqueness within a single
     * sending system — two different analyzers can legitimately emit
     * the same control id, so the dedup key must be the composite
     * (sending app, sending facility, MSH-10), not MSH-10 alone.
     */
    @Column(name = "source_sending_application", length = 255)
    private String sourceSendingApplication;

    /** MSH-4 (sending facility). Pairs with {@link #sourceSendingApplication}. */
    @Column(name = "source_sending_facility", length = 255)
    private String sourceSendingFacility;

    /**
     * MSH-10 (message control id) of the inbound HL7 v2 ORU^R01 that
     * produced this row. Used by {@code MllpInboundLabService} to make
     * ingestion idempotent — analyzers retransmit on lost ACK and we
     * must not duplicate the result row on every retry. {@code null}
     * for USER-actor writes (the clinical UI path) and for any
     * SYSTEM-actor writes whose source does not advertise a control id.
     * Uniqueness is enforced via the composite partial index from V98
     * over ({@link #sourceSendingApplication},
     * {@link #sourceSendingFacility}, this column).
     */
    @Column(name = "source_message_control_id", length = 255)
    private String sourceMessageControlId;

    /**
     * OBX-1 (set id) of the segment that produced this row. Every OBX
     * of one ORU^R01 shares the sender/control-id triple, so this is
     * the discriminator that lets sibling observations of one message
     * coexist under the V131 unique index. The ingestion service
     * guarantees a non-null, per-message-unique value (OBX-1, falling
     * back to the 1-based segment position). {@code null} for USER
     * writes and pre-V131 rows are backfilled to {@code "1"}.
     */
    @Size(max = 16)
    @Column(name = "source_observation_set_id", length = 16)
    private String sourceObservationSetId;

    /**
     * OBX-11, the observation result status the analyzer sent: {@code F}
     * final, {@code P} preliminary, {@code C} corrected, and the rest of HL7
     * table 0085. Stamped by the MLLP ingest and by nothing else — a row a
     * person entered has no analyzer status and never gets one.
     *
     * <p>This is what makes a preliminary knowable rather than inferred. Null
     * means the analyzer did not say (or the row predates V164), and a row
     * that did not say it is preliminary is never hidden behind another.
     */
    @Size(max = 16)
    @Column(name = "observation_result_status", length = 16)
    private String observationResultStatus;

    /**
     * OBX-3.1 (observation identifier code, e.g. LOINC or vendor code).
     * With many rows per order this is the only way to tell which
     * analyte a row is. Optional — the clinical-UI path doesn't set it.
     */
    @Size(max = 255)
    @Column(name = "test_code", length = 255)
    private String testCode;

    /** OBX-7 (reference range) as transmitted, e.g. {@code "13.0-17.0"}. */
    @Size(max = 255)
    @Column(name = "reference_range", length = 255)
    private String referenceRange;

    @Builder.Default
    @Column(name = "acknowledged", nullable = false)
    private boolean acknowledged = false;

    @Column(name = "acknowledged_at")
    private LocalDateTime acknowledgedAt;

    @Column(name = "acknowledged_by_user_id")
    private UUID acknowledgedByUserId;

    @Column(name = "acknowledged_by_display", length = 255)
    private String acknowledgedByDisplay;

    /**
     * When the ordering provider was notified that this result is critical
     * (P0 #5). Null for non-critical results; guards against re-notifying.
     */
    @Column(name = "critical_notified_at")
    private LocalDateTime criticalNotifiedAt;

    /**
     * When the unacknowledged critical result was escalated by the sweep.
     * Null until escalation; set exactly once.
     */
    @Column(name = "critical_escalated_at")
    private LocalDateTime criticalEscalatedAt;

    /**
     * How many escalation rounds have fired for this result.
     *
     * <p>Replaces the one-shot semantics {@code criticalEscalatedAt} used to
     * carry. The sweep previously treated a non-null stamp as "done", so a
     * critical result nobody ever acknowledged produced two notifications — both
     * to the ordering provider who had already ignored the first — and then went
     * quiet permanently. The level lets the sweep repeat while widening who it
     * tells.
     */
    @Column(name = "critical_escalation_level", nullable = false)
    @Builder.Default
    private short criticalEscalationLevel = 0;

    /**
     * The value the receiving clinician repeated back, stored verbatim.
     *
     * <p>Kept even when it does not match, so a mismatch is auditable rather
     * than merely rejected — a clinician reading back the wrong number is the
     * exact event a read-back exists to catch.
     */
    @Column(name = "critical_readback_value", length = 255)
    private String criticalReadBackValue;

    @Column(name = "critical_readback_at")
    private LocalDateTime criticalReadBackAt;

    @Column(name = "critical_readback_by_user_id")
    private UUID criticalReadBackByUserId;

    @Column(name = "critical_readback_by_display", length = 255)
    private String criticalReadBackByDisplay;

    /**
     * V363, rule CRITICAL_RESULT_ESCALATION: the clinical role the acknowledging clinician acted under and the
     * channel the result reached them by. With the name and the time above: who ended the escalation.
     */
    @Column(name = "critical_ack_role", length = 40)
    private String criticalAckRole;

    @Column(name = "critical_ack_channel", length = 20)
    private String criticalAckChannel;

    /**
     * V364, rule CRITICAL_RESULT_ESCALATION: this result was already waiting, unacknowledged, when the ladder
     * was switched on (set once, by the migration). It stays on the ladder, but the ladder never sends an SMS
     * about it: the first sweeps after a deploy must not text whole chains about old results. An amendment that
     * pages afresh clears it.
     */
    @Builder.Default
    @Column(name = "critical_backlog", nullable = false)
    private boolean escalationBacklog = false;

    @Builder.Default
    @Column(name = "released", nullable = false)
    private boolean released = false;

    @Column(name = "released_at")
    private LocalDateTime releasedAt;

    @Column(name = "released_by_user_id")
    private UUID releasedByUserId;

    @Column(name = "released_by_display", length = 255)
    private String releasedByDisplay;

    /** D81: the released result this one corrects (null for an original). */
    @Column(name = "supersedes_result_id")
    private UUID supersedesResultId;

    /** D81: the correction that replaced this released result, once entered. */
    @Column(name = "superseded_by_result_id")
    private UUID supersededByResultId;

    /** QA D4143 (V467): why this result corrects the one it supersedes. Null on a result that corrects nothing. */
    @Column(name = "correction_reason", length = 500)
    private String correctionReason;

    @Column(name = "signed_at")
    private LocalDateTime signedAt;

    @Column(name = "signed_by_user_id")
    private UUID signedByUserId;

    @Column(name = "signed_by_display", length = 255)
    private String signedByDisplay;

    @Column(name = "signature_value", length = 2048)
    private String signatureValue;

    @Column(name = "signature_notes", length = 2048)
    private String signatureNotes;

    /**
     * r63 (NFS panels): one value per component of a panel test, entered and
     * released together. Null/empty for a single-value result, whose value is
     * {@link #resultValue}; for a panel {@link #resultValue} is a summary line.
     */
    @jakarta.persistence.Convert(converter = com.example.hms.model.converter.LabResultComponentConverter.class)
    @Column(name = "components", columnDefinition = "TEXT")
    @Builder.Default
    private java.util.List<LabResultComponent> components = new java.util.ArrayList<>();

    /**
     * r63 D2304: the documented reason this result was released while the
     * test's latest QC run was rejected, with who, when and which run.
     */
    @Column(name = "qc_override_reason", length = 2048)
    private String qcOverrideReason;

    @Column(name = "qc_override_event_id")
    private UUID qcOverrideEventId;

    @Column(name = "qc_override_by_user_id")
    private UUID qcOverrideByUserId;

    @Column(name = "qc_override_at")
    private LocalDateTime qcOverrideAt;

    /**
     * r63 D2305: the laboratory's communication of a critical result at
     * release: who was told, when, and the value they read back. Separate
     * from the clinician's own read-back ({@link #criticalReadBackValue}),
     * which drives acknowledgement and escalation and is not changed by this.
     */
    @Column(name = "critical_communicated_to", length = 255)
    private String criticalCommunicatedTo;

    @Column(name = "critical_communicated_at")
    private LocalDateTime criticalCommunicatedAt;

    @Column(name = "critical_communication_read_back", length = 255)
    private String criticalCommunicationReadBack;

    @Column(name = "critical_communicated_by_user_id")
    private UUID criticalCommunicatedByUserId;

    @Column(name = "critical_communicated_by_display", length = 255)
    private String criticalCommunicatedByDisplay;

    /** r63: true when this result carries panel component values. */
    public boolean hasComponents() {
        return components != null && !components.isEmpty();
    }

    @PrePersist
    @PreUpdate
    private void validate() {
        if (resultDate == null) resultDate = LocalDateTime.now();
        if (actorType == null) {
            actorType = (assignment == null) ? ActorType.SYSTEM : ActorType.USER;
        }

        if (labOrder == null || labOrder.getHospital() == null) {
            throw new IllegalStateException("LabResult.labOrder.hospital must be present");
        }

        if (actorType == ActorType.USER) {
            // B1: the author works at the ordering hospital or at the
            // laboratory the order was sent to (LabOrder.performingHospital).
            if (assignment == null || assignment.getHospital() == null
                || !(Objects.equals(labOrder.getHospital().getId(), assignment.getHospital().getId())
                    || labOrder.isPerformedAt(assignment.getHospital().getId()))) {
                throw new IllegalStateException(
                    "LabResult.assignment.hospital must match LabResult.labOrder.hospital "
                        + "or its performing hospital for USER writes");
            }
        } else {
            // SYSTEM writes (MLLP / external LIS): no human assignment is
            // available. The CHECK constraint in V61 enforces the same
            // shape at the DB level.
            if (assignment != null) {
                throw new IllegalStateException(
                    "LabResult.assignment must be null for SYSTEM writes; use actorLabel for traceability");
            }
        }
    }
}

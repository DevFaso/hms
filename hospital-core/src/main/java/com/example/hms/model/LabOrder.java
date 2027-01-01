package com.example.hms.model;

import com.example.hms.enums.LabOrderChannel;
import com.example.hms.enums.LabOrderStatus;
import com.example.hms.model.converter.DiagnosisCodesConverter;
import com.example.hms.utility.DiagnosisCodeValidator;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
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
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

@Entity
@Table(
    name = "lab_orders",
    schema = "lab",
    indexes = {
        @Index(name = "idx_lab_order_patient", columnList = "patient_id"),
        @Index(name = "idx_lab_order_staff", columnList = "ordering_staff_id"),
        @Index(name = "idx_lab_order_hospital", columnList = "hospital_id"),
        @Index(name = "idx_lab_order_performing_hospital", columnList = "performing_hospital_id"),
        @Index(name = "idx_lab_order_status", columnList = "status"),
        @Index(name = "idx_lab_order_reflex_parent", columnList = "reflex_parent_order_id"),
        @Index(name = "idx_lab_order_datetime", columnList = "order_datetime")
    }
)
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
@ToString(exclude = {"patient", "orderingStaff", "encounter", "labTestDefinition", "assignment", "hospital", "performingHospital"})
@EqualsAndHashCode(callSuper = true, onlyExplicitlyIncluded = true)
public class LabOrder extends WorkOfStaff {

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "patient_id", nullable = false,
        foreignKey = @ForeignKey(name = "fk_laborder_patient"))
    private Patient patient;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "ordering_staff_id", nullable = false,
        foreignKey = @ForeignKey(name = "fk_laborder_staff"))
    private Staff orderingStaff;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "encounter_id",
        foreignKey = @ForeignKey(name = "fk_laborder_encounter"))
    private Encounter encounter;

    /**
     * QA D648: before D601 a definition could be hard-deleted under its
     * orders (there is no FK on Postgres), and every read of such an order or
     * of its results died on the dangling id with a 404 - a released critical
     * value vanished from the chart. The missing row now reads as null and the
     * mappers show a "deleted test" label; the column itself stays NOT NULL
     * and keeps the old id. A NEW order still needs a definition (validate()).
     */
    @ManyToOne(fetch = FetchType.EAGER)
    @org.hibernate.annotations.NotFound(action = org.hibernate.annotations.NotFoundAction.IGNORE)
    @JoinColumn(name = "lab_test_definition_id", insertable = false, updatable = false,
        foreignKey = @ForeignKey(name = "fk_laborder_testdef"))
    private LabTestDefinition labTestDefinition;

    /**
     * QA D648: the column the association above reads. It is written from
     * here, so an order whose definition was deleted keeps the id it was
     * placed with when it is cancelled or corrected - writing the association
     * would have nulled a NOT NULL column. Kept in step by
     * {@link #setLabTestDefinition} and on every persist and update.
     */
    @Column(name = "lab_test_definition_id", nullable = false)
    private UUID labTestDefinitionId;

    @NotNull
    @Column(name = "order_datetime", nullable = false)
    private LocalDateTime orderDatetime;

    @NotNull
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 50)
    private LabOrderStatus status;

    /**
     * QA D291: the readable order code (LAB-000123), assigned by the
     * database from lab.lab_order_number_seq on insert (V205). Null on a
     * schema without that default, where readers fall back to the id.
     */
    @Column(name = "order_number", length = 20, insertable = false, updatable = false)
    @org.hibernate.annotations.Generated
    private String orderNumber;

    /** Clinical priority: ROUTINE, URGENT, STAT. Defaults to ROUTINE. */
    @Column(name = "priority", nullable = false, length = 20)
    @Builder.Default
    private String priority = "ROUTINE";

    @NotBlank
    @Column(name = "clinical_indication", nullable = false, length = 2048)
    private String clinicalIndication;

    @Column(name = "medical_necessity_note", length = 2048)
    private String medicalNecessityNote;

    @Column(length = 2048)
    private String notes;

    @Column(name = "primary_diagnosis_code", length = 20)
    private String primaryDiagnosisCode;

    @Convert(converter = DiagnosisCodesConverter.class)
    @Column(name = "additional_diagnosis_codes", columnDefinition = "TEXT")
    @Builder.Default
    private List<String> additionalDiagnosisCodes = new ArrayList<>();

    @Enumerated(EnumType.STRING)
    @Column(name = "order_channel", nullable = false, length = 32)
    private LabOrderChannel orderChannel;

    @Column(name = "order_channel_other", length = 120)
    private String orderChannelOther;

    @Builder.Default
    @Column(name = "documentation_shared_with_lab", nullable = false)
    private boolean documentationSharedWithLab = false;

    @Column(name = "documentation_reference", length = 255)
    private String documentationReference;

    @Column(name = "ordering_provider_npi", length = 20)
    private String orderingProviderNpi;

    @Column(name = "provider_signature_digest", length = 512)
    private String providerSignatureDigest;

    @Column(name = "signed_at")
    private LocalDateTime signedAt;

    @Column(name = "signed_by_user_id")
    private UUID signedByUserId;

    @Builder.Default
    @Column(name = "standing_order", nullable = false)
    private boolean standingOrder = false;

    @Column(name = "standing_order_expires_at")
    private LocalDateTime standingOrderExpiresAt;

    @Column(name = "standing_order_last_reviewed_at")
    private LocalDateTime standingOrderLastReviewedAt;

    @Column(name = "standing_order_review_due_at")
    private LocalDateTime standingOrderReviewDueAt;

    @Column(name = "standing_order_review_interval_days")
    private Integer standingOrderReviewIntervalDays;

    @Column(name = "standing_order_review_notes", length = 2048)
    private String standingOrderReviewNotes;

    /** QA D673: why the order was cancelled; required on every cancel. */
    @Column(name = "cancellation_reason", length = 1000)
    private String cancellationReason;

    @Column(name = "cancelled_at")
    private LocalDateTime cancelledAt;

    /**
     * R116-P2-02: set only on an order a reflex rule added. The order whose validated result fired the rule
     * (a plain id; V725), its readable number (LAB-000037) so the portal names it without a second lookup,
     * and the rule. The ordering clinician stays the responsible prescriber; the portal labels the order
     * « Ajout automatique (règle réflexe) » from these.
     */
    @Column(name = "reflex_parent_order_id")
    private UUID reflexParentOrderId;

    @Column(name = "reflex_parent_order_number", length = 20)
    private String reflexParentOrderNumber;

    @Column(name = "reflex_rule_id")
    private UUID reflexRuleId;

    /**
     * QA R116 RT2-L1 (V746): TRUE on a reflex order added on a VALIDATED result, the only way one is added since
     * R116-P2-02. NULL on a reflex order from before (backfilled by V725), which fired on a result only typed:
     * the portal then names its parent without saying « validé ».
     */
    @Column(name = "reflex_after_validation")
    private Boolean reflexAfterValidation;

    /** Context (role@hospital) of the ordering user. */
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "assignment_id", nullable = false,
        foreignKey = @ForeignKey(name = "fk_laborder_assignment"))
    private UserRoleHospitalAssignment assignment;

    /** Redundant but useful for querying and uniqueness. Must match assignment.hospital. */
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "hospital_id", nullable = false,
        foreignKey = @ForeignKey(name = "fk_laborder_hospital"))
    private Hospital hospital;

    /**
     * The laboratory that performs the test when it is not the ordering
     * hospital's own (audit gap B1). NULL = the ordering hospital performs it.
     * The performing hospital is always a different hospital: "performed by
     * ourselves" is normalised to NULL so the two states never diverge.
     */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "performing_hospital_id",
        foreignKey = @ForeignKey(name = "fk_laborder_performing_hospital"))
    private Hospital performingHospital;

    /** The hospital whose laboratory performs the test: the performing hospital, else the ordering one. */
    public UUID resolvePerformingHospitalId() {
        UUID performingId = com.example.hms.persistence.JpaProxyUtils.idOf(performingHospital);
        if (performingId != null) {
            return performingId;
        }
        return com.example.hms.persistence.JpaProxyUtils.idOf(hospital);
    }

    /**
     * True when the order was sent to a laboratory at another hospital.
     *
     * Compared by identifier, never by loading the row: these run once per
     * order on every list read and every scope check, and going through
     * {@code getId()} on a lazy association would cost a query each.
     */
    public boolean isPerformedExternally() {
        UUID performingId = com.example.hms.persistence.JpaProxyUtils.idOf(performingHospital);
        return performingId != null
            && !Objects.equals(performingId, com.example.hms.persistence.JpaProxyUtils.idOf(hospital));
    }

    /** True when {@code hospitalId} is the performing hospital (only ever true for an external order). */
    public boolean isPerformedAt(UUID hospitalId) {
        return hospitalId != null && isPerformedExternally()
            && Objects.equals(com.example.hms.persistence.JpaProxyUtils.idOf(performingHospital), hospitalId);
    }

    /**
     * The tenant predicate for every read of the order and every lab-side write
     * on it: the ordering hospital and the performing hospital both handle the
     * order; any third hospital gets 404. A null scope (super-admin in global
     * view) handles everything.
     */
    public boolean isHandledBy(UUID hospitalId) {
        if (hospitalId == null) {
            return true;
        }
        return Objects.equals(com.example.hms.persistence.JpaProxyUtils.idOf(hospital), hospitalId)
            || isPerformedAt(hospitalId);
    }

    /** The association and the column it reads move together (QA D648). */
    public void setLabTestDefinition(LabTestDefinition labTestDefinition) {
        this.labTestDefinition = labTestDefinition;
        if (labTestDefinition != null) {
            this.labTestDefinitionId = labTestDefinition.getId();
        }
    }

    @PrePersist
    private void validateNew() {
        if (labTestDefinition == null) {
            throw new IllegalStateException("Lab test definition must be provided");
        }
        validate();
    }

    @PreUpdate
    private void validate() {
        // A builder sets the association directly, not through the setter.
        if (labTestDefinition != null && labTestDefinition.getId() != null) {
            labTestDefinitionId = labTestDefinition.getId();
        }
        ensureOrderDefaults();
        validateHospitalScope();
        validateEncounterConsistency();
        validateComplianceMetadata();
    }

    private void ensureOrderDefaults() {
        if (orderDatetime == null) {
            orderDatetime = LocalDateTime.now();
        }
        if (status == null) {
            status = LabOrderStatus.ORDERED;
        }
        if (orderChannel == null) {
            orderChannel = LabOrderChannel.ELECTRONIC;
        }
        normalizeClinicalDetails();
        if (additionalDiagnosisCodes == null) {
            additionalDiagnosisCodes = new ArrayList<>();
        }
    }

    private void validateHospitalScope() {
        if (assignment == null || assignment.getHospital() == null || hospital == null
            || !Objects.equals(assignment.getHospital().getId(), hospital.getId())) {
            throw new IllegalStateException("LabOrder.assignment.hospital must match LabOrder.hospital");
        }
        if (!doneByStaffOf(hospital)) {
            throw new IllegalStateException("Ordering staff must belong to LabOrder.hospital");
        }
        if (performingHospital != null && Objects.equals(performingHospital.getId(), hospital.getId())) {
            performingHospital = null;
        }
        // A hospital-owned definition must belong to the ordering hospital or,
        // for an order sent out, to the laboratory that performs it.
        // QA D648: an order whose definition was deleted (null here) can still
        // be cancelled or corrected; a new order is refused in validateNew().
        if (labTestDefinition != null && labTestDefinition.getHospital() != null
            && !Objects.equals(labTestDefinition.getHospital().getId(), hospital.getId())
            && !Objects.equals(labTestDefinition.getHospital().getId(), resolvePerformingHospitalId())) {
            throw new IllegalStateException("Lab test definition must belong to LabOrder.hospital or its performing hospital");
        }
    }

    private void validateEncounterConsistency() {
        if (encounter == null) {
            return;
        }
        if (!Objects.equals(encounter.getHospital().getId(), hospital.getId())) {
            throw new IllegalStateException("Encounter.hospital must match LabOrder.hospital");
        }
        if (!Objects.equals(encounter.getPatient().getId(), patient.getId())) {
            throw new IllegalStateException("Encounter.patient must match LabOrder.patient");
        }
        // QA D736 / D1094: a visit or a stay is ordered on by any treating
        // clinician of its hospital, not only the clinician of record, as in a
        // real hospital (a colleague covering a consultation orders the
        // glucose). Hospital and patient stay pinned above; who may order at
        // the hospital is the service's role check. This invariant answered a
        // colleague's visit with a 500.
    }

    private void normalizeClinicalDetails() {
        if (clinicalIndication != null) {
            clinicalIndication = clinicalIndication.trim();
        }
        if (clinicalIndication == null || clinicalIndication.isBlank()) {
            throw new IllegalStateException("Clinical indication must be provided");
        }
        if (medicalNecessityNote != null) {
            medicalNecessityNote = medicalNecessityNote.trim();
            if (medicalNecessityNote.isBlank()) {
                medicalNecessityNote = null;
            }
        }
        if (primaryDiagnosisCode != null) {
            primaryDiagnosisCode = DiagnosisCodeValidator.normalize(primaryDiagnosisCode);
        }
        if (additionalDiagnosisCodes == null) {
            additionalDiagnosisCodes = new ArrayList<>();
        }
    }

    private void validateComplianceMetadata() {
        validateOrderChannelDetails();
        validateStandingOrderPolicies();
    }

    private void validateOrderChannelDetails() {
        if (orderChannel == LabOrderChannel.OTHER) {
            if (orderChannelOther == null || orderChannelOther.isBlank()) {
                throw new IllegalStateException("orderChannelOther must be provided when orderChannel is OTHER");
            }
            orderChannelOther = orderChannelOther.trim();
        } else {
            orderChannelOther = orderChannelOther != null && !orderChannelOther.isBlank() ? orderChannelOther.trim() : null;
        }
        if (!documentationSharedWithLab) {
            documentationReference = null;
        } else if (documentationReference != null) {
            documentationReference = documentationReference.trim();
            if (documentationReference.isBlank()) {
                documentationReference = null;
            }
        }
    }

    private void validateStandingOrderPolicies() {
        if (!standingOrder) {
            standingOrderExpiresAt = null;
            standingOrderLastReviewedAt = null;
            standingOrderReviewDueAt = null;
            standingOrderReviewIntervalDays = null;
            standingOrderReviewNotes = null;
            return;
        }
        if (standingOrderExpiresAt == null) {
            throw new IllegalStateException("Standing orders must define an expiration timestamp");
        }
        if (standingOrderLastReviewedAt == null || standingOrderReviewIntervalDays == null) {
            throw new IllegalStateException("Standing orders require lastReviewedAt and review interval");
        }
        if (standingOrderReviewIntervalDays <= 0) {
            throw new IllegalStateException("Standing order review interval must be positive");
        }
        if (standingOrderReviewDueAt == null) {
            standingOrderReviewDueAt = standingOrderLastReviewedAt.plusDays(standingOrderReviewIntervalDays);
        }
    }

    @Override
    protected Staff whoDidIt() {
        return orderingStaff;
    }

    @Override
    protected BaseEntity whereItWasDone() {
        return hospital;
    }
}

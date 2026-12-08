package com.example.hms.model;

import com.example.hms.security.BlindIndex;
import com.example.hms.security.EncryptedIdentifierConverter;
import com.example.hms.security.index.InsurancePolicyIndex;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.FetchType;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

import java.time.LocalDate;
import java.util.UUID;

@Entity
@Table(
    name = "patient_insurances",
    schema = "clinical",
    // No unique constraint on the policy number: the production schema never had one (V1 created
    // none), and one on a column that can hold an encrypted value would hold nothing. The services
    // look a policy up before they write one (PatientInsuranceRepository's policy lookups).
    indexes = {
        @Index(name = "idx_pi_patient", columnList = "patient_id"),
        @Index(name = "idx_pi_assignment", columnList = "assignment_id"),
        @Index(name = "idx_pi_effective", columnList = "effective_date"),
        @Index(name = "idx_pi_expiration", columnList = "expiration_date")
    }
)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@ToString(exclude = {"patient", "assignment", "policyNumberBidx"})
@EqualsAndHashCode(callSuper = true, onlyExplicitlyIncluded = true)
public class PatientInsurance extends BaseEntity {
    @Size(max = 50)
    @Column(name = "payer_code", length = 50)
    private String payerCode;

    /** Patient who owns this insurance (nullable for delayed linking). */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "patient_id",
        foreignKey = @ForeignKey(name = "fk_pi_patient"))
    private Patient patient;

    /** Hospital/role assignment context (nullable; for RBAC/auditing). */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "assignment_id",
        foreignKey = @ForeignKey(name = "fk_pi_assignment"))
    private UserRoleHospitalAssignment assignment;

    /**
     * QA D1651: whether a reader acting at {@code hospitalId} may see this row.
     * Coverage is hospital-scoped through its assignment: the acting
     * hospital's rows and legacy rows tagged to no hospital are visible;
     * another hospital's row is not. A {@code null} hospital (a verified
     * super-admin in global view, or a patient bounded by ownership instead)
     * has nothing to measure against.
     */
    public boolean isVisibleAt(java.util.UUID hospitalId) {
        if (hospitalId == null || assignment == null || assignment.getHospital() == null) {
            return true;
        }
        return hospitalId.equals(assignment.getHospital().getId());
    }

    @Column(name = "is_primary", nullable = false)
    private boolean primary;

    @NotBlank
    @Size(max = 150)
    @Column(name = "provider_name", nullable = false, length = 150)
    private String providerName;

    @NotBlank
    @Size(max = 100)
    @Convert(converter = EncryptedIdentifierConverter.class)
    @Column(name = "policy_number", nullable = false, columnDefinition = "TEXT")
    private String policyNumber;

    /**
     * Blind-index entry of {@link #policyNumber} ({@code BlindIndex.Label.INSURANCE_POLICY_NUMBER},
     * V533): a keyed, one-way hash the policy lookups read, written on every insert and update while
     * an index key is configured. Never set by hand, never serialised, never logged. Null when
     * nothing is indexed.
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    @Column(name = "policy_number_bidx", length = BlindIndex.MAX_STORED_LENGTH)
    private String policyNumberBidx;

    @Size(max = 100)
    @Convert(converter = EncryptedIdentifierConverter.class)
    @Column(name = "group_number", columnDefinition = "TEXT")
    private String groupNumber;

    @Size(max = 150)
    @Convert(converter = EncryptedIdentifierConverter.class)
    @Column(name = "subscriber_name", columnDefinition = "TEXT")
    private String subscriberName;

    @Size(max = 50)
    @Column(name = "subscriber_relationship", length = 50)
    private String subscriberRelationship;

    @Column(name = "effective_date")
    private LocalDate effectiveDate;

    @Column(name = "expiration_date")
    private LocalDate expirationDate;

    /** Who linked this insurance to the patient (optional auditing). */
    @Column(name = "linked_by_user_id")
    private UUID linkedByUserId;

    /** How it was linked (e.g., SELF, STAFF, IMPORT). */
    @Size(max = 10)
    @Column(name = "linked_as", length = 10)
    private String linkedAs;

    // ── MVP 11: Eligibility attestation ──────────────────────────────────────
    @Column(name = "verified_at")
    private java.time.LocalDateTime verifiedAt;

    @Size(max = 255)
    @Column(name = "verified_by", length = 255)
    private String verifiedBy;

    @Column(name = "eligibility_notes", columnDefinition = "TEXT")
    private String eligibilityNotes;

    /**
     * Billing-money plan PR 6 (V305): the payer plan ("formule") this coverage is billed under; null for free-text
     * coverage, which gets no payer share (plan A-9). Always a plan of the hospital this row belongs to: set only by
     * {@code PatientInsuranceServiceImpl.applyPayerPlan}, after {@code PayerCatalogueService.requireLinkablePlan}.
     */
    @Column(name = "payer_plan_id")
    private UUID payerPlanId;

    @PrePersist
    @PreUpdate
    private void validateAndNormalize() {
        if (providerName != null) providerName = providerName.trim();
        if (policyNumber != null) policyNumber = policyNumber.trim();
        if (groupNumber != null) groupNumber = groupNumber.trim();
        if (subscriberName != null) subscriberName = subscriberName.trim();
        if (linkedAs != null) linkedAs = linkedAs.trim().toUpperCase();

        if (effectiveDate != null && expirationDate != null && expirationDate.isBefore(effectiveDate)) {
            throw new IllegalStateException("expirationDate cannot be before effectiveDate");
        }
        // After the trim above: the entry is made from the number as it is stored.
        InsurancePolicyIndex.stamp(this);
    }
}

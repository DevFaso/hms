package com.example.hms.model.pharmacy;

import com.example.hms.enums.PharmacyClaimStatus;
import com.example.hms.model.BaseEntity;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.User;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * Insurance claim linked to a dispense event.
 * Tracks AMU / insurer claim lifecycle from draft to payment.
 */
@Entity
@Table(
    name = "pharmacy_claims",
    schema = "billing",
    indexes = {
        @Index(name = "idx_pc_dispense", columnList = "dispense_id"),
        @Index(name = "idx_pc_patient", columnList = "patient_id"),
        @Index(name = "idx_pc_hospital", columnList = "hospital_id"),
        @Index(name = "idx_pc_status", columnList = "claim_status")
    }
)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@ToString(exclude = {"dispense", "patient", "hospital", "submittedByUser"})
@EqualsAndHashCode(callSuper = true, onlyExplicitlyIncluded = true)
public class PharmacyClaim extends BaseEntity {

    @NotNull
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "dispense_id", nullable = false,
        foreignKey = @ForeignKey(name = "fk_pc_dispense"))
    private Dispense dispense;

    @NotNull
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "patient_id", nullable = false,
        foreignKey = @ForeignKey(name = "fk_pc_patient"))
    private Patient patient;

    @NotNull
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "hospital_id", nullable = false,
        foreignKey = @ForeignKey(name = "fk_pc_hospital"))
    private Hospital hospital;

    @Size(max = 255)
    @Column(name = "coverage_reference", length = 255)
    private String coverageReference;

    @NotNull
    @Enumerated(EnumType.STRING)
    @Column(name = "claim_status", nullable = false, length = 30)
    @Builder.Default
    private PharmacyClaimStatus claimStatus = PharmacyClaimStatus.DRAFT;

    @NotNull
    @Column(name = "amount", nullable = false, precision = 12, scale = 2)
    private BigDecimal amount;

    /**
     * QA D5041 (r83, V491): what patient returns of the fill took off this claim since it was made. {@link #amount}
     * stays the figure first asked of the payer; {@link #netAmount()} is the claim less the returns, and
     * {@link #outstandingAmount()} what the payer still owes of it. Each change is a
     * {@link PharmacyClaimAdjustment} row: a claim already sent, accepted or paid is adjusted, never edited.
     */
    @NotNull
    @Column(name = "returned_amount", nullable = false, precision = 12, scale = 2)
    @Builder.Default
    private BigDecimal returnedAmount = BigDecimal.ZERO;

    /**
     * QA D5041 (r83, V491): what the hospital has settled with the payer of what patient returns took off this claim
     * after the payer paid it ({@link #creditDue()}), recorded by a money desk.
     */
    @NotNull
    @Column(name = "credit_cleared_amount", nullable = false, precision = 12, scale = 2)
    @Builder.Default
    private BigDecimal creditClearedAmount = BigDecimal.ZERO;

    @Column(name = "credit_cleared_at")
    private LocalDateTime creditClearedAt;

    @Column(name = "credit_cleared_by")
    private java.util.UUID creditClearedBy;

    /**
     * Review of #1482: a return and a payer decision recorded at the same moment both rewrite the row (every column
     * is written); the second one fails instead of putting back what the first one changed. Every writer also takes
     * the fill's row lock first.
     */
    @jakarta.persistence.Version
    @Column(name = "version", nullable = false)
    private Long version;

    @Size(max = 10)
    @Column(name = "currency", nullable = false, length = 10)
    @Builder.Default
    private String currency = "XOF";

    @Column(name = "submitted_at")
    private LocalDateTime submittedAt;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "submitted_by",
        foreignKey = @ForeignKey(name = "fk_pc_submitted"))
    private User submittedByUser;

    @Size(max = 1000)
    @Column(name = "rejection_reason", length = 1000)
    private String rejectionReason;

    @Size(max = 1000)
    @Column(name = "notes", length = 1000)
    private String notes;

    /**
     * Policy rule 6 (V345): who stands behind this claim as cover for its fill, recorded WHEN it happened. The
     * first person who sent the claim or recorded the payer's acceptance or payment while holding a money desk
     * (billing, claims, accounting) or the hospital admin role at the claim's hospital at that moment. Written
     * once by {@code ClaimVouching}, never erased: what they do or hold afterwards changes nothing.
     */
    @Column(name = "vouched_by")
    private java.util.UUID vouchedBy;

    @Column(name = "vouched_at")
    private LocalDateTime vouchedAt;

    /**
     * The first OTHER person who did the same. With two different people behind a claim, whoever hands the fill
     * over, somebody else stands behind it. Written once, never erased.
     */
    @Column(name = "second_vouched_by")
    private java.util.UUID secondVouchedBy;

    @Column(name = "second_vouched_at")
    private LocalDateTime secondVouchedAt;

    /**
     * QA D5041: the claim as it stands: its amount less what patient returns took off it. Whatever its status: what
     * the payer still owes of it is {@link #outstandingAmount()}.
     */
    public BigDecimal netAmount() {
        BigDecimal asked = amount != null ? amount : BigDecimal.ZERO;
        BigDecimal returned = returnedAmount != null ? returnedAmount : BigDecimal.ZERO;
        return asked.subtract(returned).max(BigDecimal.ZERO);
    }

    /**
     * QA r125 (M-04): what the payer still owes on this claim: {@link #netAmount()} until the payer answers, nothing
     * once it paid the claim or refused it. What a return took off a claim already paid is {@link #creditDue()}.
     */
    public BigDecimal outstandingAmount() {
        if (claimStatus == com.example.hms.enums.PharmacyClaimStatus.PAID
                || claimStatus == com.example.hms.enums.PharmacyClaimStatus.REJECTED) {
            return BigDecimal.ZERO;
        }
        return netAmount();
    }

    /**
     * QA D5041 (review of #1482): what the hospital owes the payer back on a PAID claim: what patient returns took
     * off it, less what a money desk recorded as settled. Zero on a claim the payer has not paid.
     */
    public BigDecimal creditDue() {
        if (claimStatus != com.example.hms.enums.PharmacyClaimStatus.PAID) {
            return BigDecimal.ZERO;
        }
        BigDecimal returned = returnedAmount != null ? returnedAmount : BigDecimal.ZERO;
        BigDecimal cleared = creditClearedAmount != null ? creditClearedAmount : BigDecimal.ZERO;
        return returned.subtract(cleared).max(BigDecimal.ZERO);
    }
}

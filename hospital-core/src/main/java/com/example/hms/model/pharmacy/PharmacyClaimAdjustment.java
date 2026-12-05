package com.example.hms.model.pharmacy;

import com.example.hms.enums.PharmacyClaimStatus;
import com.example.hms.model.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Index;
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
import java.util.UUID;

/**
 * QA D5041 (r83, V491): one change a patient return made to a pharmacy claim. The claim's amount is the figure first
 * asked of the payer and is never edited; a return of part of the fill takes the insurer's share of the returned units
 * off it here ({@code amount} is negative), whatever the claim's status (a claim already sent, accepted or paid is
 * adjusted, so the payer's statement and the hospital's books can be matched). The claim's
 * {@code returnedAmount} is the sum of its adjustments, negated.
 */
@Entity
@Table(
    name = "pharmacy_claim_adjustments",
    schema = "billing",
    indexes = {
        @Index(name = "idx_pca_claim", columnList = "claim_id"),
        @Index(name = "idx_pca_dispense", columnList = "dispense_id")
    },
    uniqueConstraints = {
        @jakarta.persistence.UniqueConstraint(name = "uq_pca_claim_return",
            columnNames = {"claim_id", "return_transaction_id"})
    }
)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@ToString
@EqualsAndHashCode(callSuper = true, onlyExplicitlyIncluded = true)
public class PharmacyClaimAdjustment extends BaseEntity {

    @NotNull
    @Column(name = "claim_id", nullable = false)
    private UUID claimId;

    @NotNull
    @Column(name = "dispense_id", nullable = false)
    private UUID dispenseId;

    @NotNull
    @Column(name = "hospital_id", nullable = false)
    private UUID hospitalId;

    /** The RETURN stock movement that caused it; null for a claim made after the returns (counted at creation). */
    @Column(name = "return_transaction_id")
    private UUID returnTransactionId;

    /** Negative: what the return took off the claim (positive only if a return is undone). */
    @NotNull
    @Column(name = "amount", nullable = false, precision = 12, scale = 2)
    private BigDecimal amount;

    /** The claim's status when the return was recorded. */
    @NotNull
    @Enumerated(EnumType.STRING)
    @Column(name = "claim_status", nullable = false, length = 30)
    private PharmacyClaimStatus claimStatus;

    @NotNull
    @Size(max = 255)
    @Column(name = "reason", nullable = false, length = 255)
    private String reason;

    @Column(name = "recorded_by")
    private UUID recordedBy;
}

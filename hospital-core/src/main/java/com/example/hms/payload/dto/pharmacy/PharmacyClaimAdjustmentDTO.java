package com.example.hms.payload.dto.pharmacy;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * QA D5041 (r83): one change a patient return made to a pharmacy claim, as the claim's single read shows it. The
 * {@code reason} is a code: PATIENT_RETURN, FILL_CANCELLED or RETURNS_BEFORE_CLAIM.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@JsonInclude(JsonInclude.Include.NON_NULL)
public class PharmacyClaimAdjustmentDTO {
    private UUID id;
    private UUID returnTransactionId;
    /** Negative: what the return took off the claim. */
    private BigDecimal amount;
    /** The claim's status when the return was recorded. */
    private String claimStatus;
    private String reason;
    private LocalDateTime createdAt;
}

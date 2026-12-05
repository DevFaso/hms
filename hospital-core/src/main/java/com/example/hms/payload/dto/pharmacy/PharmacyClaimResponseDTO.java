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

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@JsonInclude(JsonInclude.Include.NON_NULL)
public class PharmacyClaimResponseDTO {

    private UUID id;
    private UUID dispenseId;
    private UUID patientId;
    /** QA D992 class: the claims list names the patient instead of a slice of the id. */
    private String patientName;
    /** QA D4185 (r81): the record number at the claim's hospital, and the date of birth, beside the name. */
    private String patientMrn;
    private java.time.LocalDate patientDateOfBirth;
    private UUID hospitalId;
    private String coverageReference;
    private String claimStatus;
    private BigDecimal amount;
    /** QA D5041 (r83): what the patient's returns took off the claim since it was made (zero when none). */
    private BigDecimal returnedAmount;
    /** QA D5041 (r83): what the payer still owes: {@link #amount} less {@link #returnedAmount}. */
    private BigDecimal netAmount;
    /** Review of #1482: what the hospital owes the payer back on a PAID claim after returns, until settled. */
    private BigDecimal creditDue;
    /** Review of #1482: when a money desk recorded that credit as settled with the payer. */
    private LocalDateTime creditClearedAt;
    /** QA D5041 (r83): the changes patient returns made to the claim, oldest first; on the claim's single read. */
    private java.util.List<PharmacyClaimAdjustmentDTO> adjustments;
    private String currency;
    private LocalDateTime submittedAt;
    private UUID submittedBy;
    private String rejectionReason;
    private String notes;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    /**
     * QA D2925 (r66): the reader may record the payer's answer (accepted, rejected, paid): a money desk or a
     * hospital admin of the claim's hospital. The pharmacy creates and sends; it reads false here.
     */
    private boolean canRecordPayerDecision;
    /** Owner's decision of 2026-11-26: the reader may record the insurer's payment (hospital admin or accountant). */
    private boolean canRecordPayment;
    /**
     * QA D2925 (r66): the claim is ACCEPTED but nobody of a money desk stands behind it (the pharmacy recorded
     * the acceptance itself, before that was refused): it covers no fill until a money desk confirms it.
     */
    private boolean acceptanceUnconfirmed;
}

package com.example.hms.payload.dto.prescription;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * QA R117 RT-K: what the prescriber reads before deciding a renewal request, beside the medicine, the patient
 * and the date the card already showed: the order as it was written, when it was prescribed and last dispensed,
 * and how many other orders of the same medicine the patient still has at this hospital. Only the order's own
 * fields and counts, which its prescriber already reads on the order; sent to a prescriber's queue only, never to
 * the pharmacy's view of the queue and never to the patient.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Schema(description = "The original order of a renewal request, for the prescriber who decides it")
public class RenewalOrderContextDTO {

    private String dosage;
    private String doseUnit;
    private String route;
    private String frequency;
    private String duration;
    private BigDecimal quantity;
    private String quantityUnit;
    private String instructions;

    @Schema(description = "When the order was signed (when it was written, for an order with no signature time)")
    private LocalDateTime prescribedAt;

    @Schema(description = "The last fill handed over for this order; null when none is known")
    private LocalDateTime lastDispensedAt;

    private Integer refillsAllowed;
    private Integer refillsUsed;

    @Schema(description = "Other orders of the same medicine the patient still has at this hospital (in force or proposed)")
    private int otherActiveOrders;
}

package com.example.hms.payload.dto.billing;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * QA R116-P2-01: a line taken off a draft invoice because its order was cancelled, as the invoice shows it to whoever
 * reads its lines (the front desk included): the line as it read, its price, when, and the kind of order. No free text.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CancelledOrderRemovalDTO {
    private UUID id;
    private String line;
    private int quantity;
    private BigDecimal unitPrice;
    private LocalDateTime removedAt;
    /** LAB_ORDER, IMAGING_ORDER, PROCEDURE_ORDER or TRANSFUSION. */
    private String cancelledOrderType;
}

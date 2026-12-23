package com.example.hms.payload.dto;

import com.example.hms.service.billing.BillableOrderType;

import java.time.LocalDateTime;
import java.util.UUID;

/** QA r115: an order carried out that no invoice names, on the cashier's list. {@code label} is in the reader's language. */
public record UnbilledOrderDTO(BillableOrderType type, UUID orderId, UUID patientId, String patientName, String label,
                               LocalDateTime servedAt) {
}

package com.example.hms.payload.dto;

import com.example.hms.model.InvoiceAdjustment;

import java.math.BigDecimal;

/** QA D974: one discount, waiver or credit note of an invoice. */
public record InvoiceAdjustmentResponseDTO(
    String id,
    String type,
    BigDecimal amount,
    String reason,
    String invoiceItemId,
    String invoiceItemDescription,
    String createdAt,
    /** QA D1105: when the adjustment was reversed (ISO, server time); null while it stands. */
    String reversedAt,
    /** QA D1105: why it was reversed (billing staff only; null for the patient). */
    String reversalReason,
    /** Owner decision 2026-12-05: a credit note's own sequential number; null for a discount or a waiver. */
    String creditNoteNumber
) {
    public static InvoiceAdjustmentResponseDTO from(InvoiceAdjustment row) {
        return new InvoiceAdjustmentResponseDTO(
            row.getId() != null ? row.getId().toString() : null,
            row.getType() != null ? row.getType().name() : null,
            row.getAmount(),
            row.getReason(),
            row.getInvoiceItem() != null && row.getInvoiceItem().getId() != null
                ? row.getInvoiceItem().getId().toString() : null,
            // QA D1901: the line as its reader reads it on the invoice.
            row.getInvoiceItem() != null ? com.example.hms.service.billing.BillingTextRenderer.render(row.getInvoiceItem().getTextCode(),
                row.getInvoiceItem().getTextArgs(), row.getInvoiceItem().getItemDescription()) : null,
            row.getCreatedAt() != null ? row.getCreatedAt().toString() : null,
            row.getReversedAt() != null ? row.getReversedAt().toString() : null,
            row.getReversalReason(),
            row.getCreditNoteNumber());
    }
}

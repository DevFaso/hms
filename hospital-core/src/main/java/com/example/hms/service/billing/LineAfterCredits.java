package com.example.hms.service.billing;

import com.example.hms.model.InvoiceItem;

import java.math.BigDecimal;

/**
 * QA r125 (M-02, RT-B-03): an invoice line as it stands once its live credit notes are taken off: what it still
 * bills and how many acts that is. The one reading every per-line split uses (the invoice's lines, « Parts
 * assureurs », the insurer's statement on screen, CSV and PDF), so the patient's part of a line is always what the
 * line still bills less the payer's part, and an act credited in full is not listed as done.
 *
 * @param billed   the line total less its live credit notes, never below zero
 * @param credited what the live credit notes took off the line
 * @param acts     the acts the line still bills ({@link CoverageCalculator#actsStillBilled}); null when the line
 *                 carries no quantity
 */
public record LineAfterCredits(BigDecimal billed, BigDecimal credited, Integer acts) {

    /** The line once {@code credited} (the sum of its live credit notes; null reads as none) is taken off. */
    public static LineAfterCredits of(InvoiceItem line, BigDecimal credited) {
        BigDecimal total = line.getTotalPrice() != null ? line.getTotalPrice() : BigDecimal.ZERO;
        BigDecimal off = credited != null ? credited.max(BigDecimal.ZERO).min(total.max(BigDecimal.ZERO))
            : BigDecimal.ZERO;
        BigDecimal billed = total.subtract(off).max(BigDecimal.ZERO);
        Integer acts = line.getQuantity();
        if (acts != null && off.signum() > 0) {
            acts = CoverageCalculator.actsStillBilled(billed, total, acts);
        }
        return new LineAfterCredits(billed, off, acts);
    }

    /**
     * Review of #1942: what the credit notes in force at {@code at} took off a line: made by then, and not reversed
     * by then. A share the payer refused is a closed row: it keeps the amount it claimed, so its lines are read as
     * they stood when it was refused, and a credit note made since (on a line that is the patient's again) is not
     * taken off what the share was billed on. Null (the line as billed) when {@code at} is unknown.
     *
     * @param adjustments the adjustments of the line, of any type, reversed or not
     * @param at          the moment the share was decided
     */
    public static BigDecimal creditedAt(java.util.Collection<com.example.hms.model.InvoiceAdjustment> adjustments,
                                        java.time.LocalDateTime at) {
        if (at == null) {
            return null;
        }
        BigDecimal credited = BigDecimal.ZERO;
        if (adjustments == null) {
            return credited;
        }
        for (com.example.hms.model.InvoiceAdjustment adjustment : adjustments) {
            if (adjustment == null || adjustment.getAmount() == null
                    || adjustment.getType() != com.example.hms.enums.InvoiceAdjustmentType.CREDIT_NOTE
                    || adjustment.getCreatedAt() == null || adjustment.getCreatedAt().isAfter(at)
                    || (adjustment.getReversedAt() != null && !adjustment.getReversedAt().isAfter(at))) {
                continue;
            }
            credited = credited.add(adjustment.getAmount());
        }
        return credited;
    }

    /** The patient's part of the line: what it still bills less the payer's part, never below zero. */
    public BigDecimal patientPart(BigDecimal payerPart) {
        return billed.subtract(payerPart != null ? payerPart : BigDecimal.ZERO).max(BigDecimal.ZERO);
    }
}

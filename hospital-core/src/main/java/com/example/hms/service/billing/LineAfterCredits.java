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

    /** The patient's part of the line: what it still bills less the payer's part, never below zero. */
    public BigDecimal patientPart(BigDecimal payerPart) {
        return billed.subtract(payerPart != null ? payerPart : BigDecimal.ZERO).max(BigDecimal.ZERO);
    }
}

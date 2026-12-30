package com.example.hms.repository;

import com.example.hms.model.InvoiceAdjustment;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/** QA D974: the discounts, waivers and credit notes of an invoice. */
public interface InvoiceAdjustmentRepository extends JpaRepository<InvoiceAdjustment, UUID> {

    List<InvoiceAdjustment> findByInvoice_IdOrderByCreatedAtAsc(UUID invoiceId);

    /**
     * QA D1105: the adjustments that still lower the invoice (not reversed),
     * the ones printed on the PDF, mailed and shown to the patient.
     */
    List<InvoiceAdjustment> findByInvoice_IdAndReversedAtIsNullOrderByCreatedAtAsc(UUID invoiceId);

    /** QA D1105: a reversed adjustment no longer counts. */
    @Query("SELECT COALESCE(SUM(a.amount), 0) FROM InvoiceAdjustment a WHERE a.invoice.id = :invoiceId"
        + " AND a.reversedAt IS NULL")
    BigDecimal sumByInvoiceId(@Param("invoiceId") UUID invoiceId);

    /** QA D1105: a reversed credit note gives the line back. */
    @Query("SELECT COALESCE(SUM(a.amount), 0) FROM InvoiceAdjustment a WHERE a.invoiceItem.id = :itemId"
        + " AND a.reversedAt IS NULL")
    BigDecimal sumByInvoiceItemId(@Param("itemId") UUID itemId);

    /**
     * Billing-money plan PR 7: the credit notes still in force on a line. The payer's share is computed on the line
     * less these; a discount or a waiver lowers only the patient's share (owner default D-6).
     */
    @Query("SELECT COALESCE(SUM(a.amount), 0) FROM InvoiceAdjustment a WHERE a.invoiceItem.id = :itemId"
        + " AND a.reversedAt IS NULL AND a.type = com.example.hms.enums.InvoiceAdjustmentType.CREDIT_NOTE")
    BigDecimal sumCreditNotesByInvoiceItemId(@Param("itemId") UUID itemId);

    /**
     * QA r125 (M-02): {@link #sumCreditNotesByInvoiceItemId} for many lines at once: one row per line that has a
     * credit note in force, {@code [line id, sum]}. A line with none has no row.
     */
    @Query("SELECT a.invoiceItem.id, SUM(a.amount) FROM InvoiceAdjustment a WHERE a.invoiceItem.id IN :itemIds"
        + " AND a.reversedAt IS NULL AND a.type = com.example.hms.enums.InvoiceAdjustmentType.CREDIT_NOTE"
        + " GROUP BY a.invoiceItem.id")
    List<Object[]> sumCreditNotesByInvoiceItemIds(@Param("itemIds") java.util.Collection<UUID> itemIds);

    /**
     * Review of #1942: every adjustment of one type on these lines, reversed ones included, each with when it was
     * made and reversed. A share the payer refused reads its lines as they stood the day it was refused, so it needs
     * the dates, not the sum in force today.
     */
    List<InvoiceAdjustment> findByInvoiceItem_IdInAndType(java.util.Collection<UUID> itemIds,
                                                         com.example.hms.enums.InvoiceAdjustmentType type);

    /** {@link #sumCreditNotesByInvoiceItemIds} keyed by line id; empty when no line is given. */
    default java.util.Map<UUID, BigDecimal> creditNotesByInvoiceItem(java.util.Collection<UUID> itemIds) {
        java.util.Map<UUID, BigDecimal> out = new java.util.HashMap<>();
        if (itemIds == null || itemIds.isEmpty()) {
            return out;
        }
        List<Object[]> rows = sumCreditNotesByInvoiceItemIds(itemIds);
        if (rows == null) {
            return out;
        }
        for (Object[] row : rows) {
            if (row != null && row.length == 2 && row[0] instanceof UUID id && row[1] instanceof BigDecimal sum) {
                out.put(id, sum);
            }
        }
        return out;
    }
}

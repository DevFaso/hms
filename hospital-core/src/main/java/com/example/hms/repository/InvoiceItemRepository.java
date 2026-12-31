package com.example.hms.repository;

import com.example.hms.model.InvoiceItem;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

public interface InvoiceItemRepository extends JpaRepository<InvoiceItem, UUID> {

    /**
     * QA D2709: an invoice's lines in the order they were posted (created, then id), the order the coverage
     * calculation and the PDF already use. The query had no order, so the list came back in the table's physical
     * order, which changes when a row is updated: the lines of a draft were shuffled once the invoice was issued.
     */
    @Query("""
           SELECT ii FROM InvoiceItem ii
            WHERE ii.billingInvoice.id = :invoiceId
            ORDER BY ii.createdAt ASC, ii.id ASC
           """)
    List<InvoiceItem> findByBillingInvoice_Id(UUID invoiceId);

    @Query("""
           SELECT COALESCE(SUM(ii.totalPrice), 0)
             FROM InvoiceItem ii
            WHERE ii.billingInvoice.id = :invoiceId
           """)
    BigDecimal sumByInvoiceId(UUID invoiceId);

    void deleteByBillingInvoice_Id(UUID invoiceId);

    /** QA D2709: in posting order, as {@link #findByBillingInvoice_Id}. */
    @Query("""
           SELECT ii FROM InvoiceItem ii
            WHERE ii.billingInvoice.id = :invoiceId
            ORDER BY ii.createdAt ASC, ii.id ASC
           """)
    List<InvoiceItem> findByBillingInvoiceId(UUID invoiceId);

    /**
     * Billing-money plan PR 3: whether an invoice line copied one of these price versions. Such a version has priced
     * a bill and is never replaced, not even by a same-day correction.
     */
    boolean existsByPriceListPriceIdIn(java.util.Collection<UUID> priceListPriceIds);

    /**
     * Billing plan PR 10 (QA D2326, D2703): the hospital's draft lines priced by hand with a reason (a price-list
     * price overridden, or a line with no price-list price priced or set to 0), last changed in [start, end). QA r117
     * M-05: not a line added by hand at the price list's own price, whose reason says why it was added.
     */
    @org.springframework.data.jpa.repository.Query("""
           SELECT i FROM InvoiceItem i
            WHERE i.billingInvoice.hospital.id = :hospitalId
              AND i.overrideReason IS NOT NULL
              AND (i.priceSource IS NULL OR i.priceSource <> com.example.hms.enums.InvoiceLinePriceSource.TARIFF)
              AND i.updatedAt >= :start AND i.updatedAt < :end
            ORDER BY i.updatedAt ASC
           """)
    List<InvoiceItem> findPricedByHandBetween(
        @org.springframework.data.repository.query.Param("hospitalId") UUID hospitalId,
        @org.springframework.data.repository.query.Param("start") java.time.LocalDateTime start,
        @org.springframework.data.repository.query.Param("end") java.time.LocalDateTime end);

    /* ---------------------------------------------- insurer claims plan PR 1 (V383) */

    /** The invoice of a line, without loading either: the invoice is locked before its line is read. */
    @org.springframework.data.jpa.repository.Query("SELECT i.billingInvoice.id FROM InvoiceItem i WHERE i.id = :id")
    java.util.Optional<UUID> findInvoiceIdOf(@org.springframework.data.repository.query.Param("id") UUID id);

    /** One line of one invoice at one hospital (another hospital's line answers as a missing one). */
    java.util.Optional<InvoiceItem> findByIdAndBillingInvoice_IdAndBillingInvoice_Hospital_Id(UUID id, UUID invoiceId,
                                                                                            UUID hospitalId);

    /** The lines of these invoices at one hospital (the « Parts assureurs » page reads its invoices' acts at once). */
    List<InvoiceItem> findByBillingInvoice_IdInAndBillingInvoice_Hospital_Id(java.util.Collection<UUID> invoiceIds,
                                                                             UUID hospitalId);

    /** The lines one order was billed on at one hospital, on invoices not cancelled. */
    @Query("""
           SELECT i.id FROM InvoiceItem i
            WHERE i.sourceOrderType = :type
              AND i.sourceOrderId = :orderId
              AND i.billingInvoice.hospital.id = :hospitalId
              AND i.billingInvoice.status <> com.example.hms.enums.InvoiceStatus.CANCELLED
           """)
    List<UUID> findLiveLineIdsOfOrder(@org.springframework.data.repository.query.Param("type") String type,
                                      @org.springframework.data.repository.query.Param("orderId") UUID orderId,
                                      @org.springframework.data.repository.query.Param("hospitalId") UUID hospitalId);

    /**
     * QA R116-P2-01: the lines of one hospital's issued invoices whose order was cancelled after issue, newest first,
     * until a credit note still in force names the line (or the invoice is cancelled).
     */
    @Query("""
           SELECT i FROM InvoiceItem i
            WHERE i.billingInvoice.hospital.id = :hospitalId
              AND i.sourceOrderCancelledAt IS NOT NULL
              AND i.billingInvoice.status <> com.example.hms.enums.InvoiceStatus.CANCELLED
              AND NOT EXISTS (SELECT a.id FROM InvoiceAdjustment a
                               WHERE a.invoiceItem = i
                                 AND a.type = com.example.hms.enums.InvoiceAdjustmentType.CREDIT_NOTE
                                 AND a.reversedAt IS NULL)
            ORDER BY i.sourceOrderCancelledAt DESC
           """)
    List<InvoiceItem> findCancelledOrderLinesToCredit(
        @org.springframework.data.repository.query.Param("hospitalId") UUID hospitalId);

    /**
     * Records the insurer's pre-authorisation number on these lines of one hospital, with who and when. A plain
     * UPDATE: the line's amounts and its lifecycle checks are not touched. Returns the number of lines written.
     */
    @org.springframework.data.jpa.repository.Modifying(flushAutomatically = true)
    @Query("""
           UPDATE InvoiceItem i
              SET i.preAuthorisationNumber = :number,
                  i.preAuthorisationRecordedBy = :recordedBy,
                  i.preAuthorisationRecordedAt = :recordedAt
            WHERE i.id IN :ids
              AND i.billingInvoice.id IN (SELECT b.id FROM BillingInvoice b WHERE b.hospital.id = :hospitalId)
           """)
    int recordPreAuthorisation(@org.springframework.data.repository.query.Param("ids") java.util.Collection<UUID> ids,
                               @org.springframework.data.repository.query.Param("hospitalId") UUID hospitalId,
                               @org.springframework.data.repository.query.Param("number") String number,
                               @org.springframework.data.repository.query.Param("recordedBy") UUID recordedBy,
                               @org.springframework.data.repository.query.Param("recordedAt")
                               java.time.LocalDateTime recordedAt);

    /** QA r115: how many units of one order are on live invoice lines at one hospital. */
    @Query("""
           SELECT COALESCE(SUM(i.quantity), 0) FROM InvoiceItem i
            WHERE i.sourceOrderType = :type
              AND i.sourceOrderId = :orderId
              AND i.billingInvoice.hospital.id = :hospitalId
              AND i.billingInvoice.status <> com.example.hms.enums.InvoiceStatus.CANCELLED
           """)
    long sumLiveQuantityOfOrder(@org.springframework.data.repository.query.Param("type") String type,
                                @org.springframework.data.repository.query.Param("orderId") UUID orderId,
                                @org.springframework.data.repository.query.Param("hospitalId") UUID hospitalId);

    /** The lines of {@link #findIssuedLinesNamingNoVisit}, for it and for the lock taken before it. */
    String ISSUED_NAMING_NO_VISIT = """

            WHERE b.patient.id = :patientId
              AND b.hospital.id = :hospitalId
              AND b.encounter IS NULL
              AND b.status IN (com.example.hms.enums.InvoiceStatus.SENT,
                               com.example.hms.enums.InvoiceStatus.PARTIALLY_PAID,
                               com.example.hms.enums.InvoiceStatus.PAID)
              AND b.checkInCopay = false
              AND (b.deliveryCharge IS NULL OR b.deliveryCharge = false)
              AND i.sourceOrderId IS NULL
              AND i.createdAt >= :from
              AND i.createdAt <= :until
              AND (i.countedForEncounterId IS NULL OR i.countedForEncounterId = :encounterId)
           """;

    /**
     * Review of #1947: the invoices of {@link #findIssuedLinesNamingNoVisit}, by id, in the order they are locked
     * in. Only the ids: the lines are read once their invoices are locked.
     */
    @Query("SELECT DISTINCT b.id FROM InvoiceItem i JOIN i.billingInvoice b" + ISSUED_NAMING_NO_VISIT
        + " ORDER BY b.id")
    List<UUID> findInvoiceIdsOfIssuedLinesNamingNoVisit(
        @org.springframework.data.repository.query.Param("patientId") UUID patientId,
        @org.springframework.data.repository.query.Param("hospitalId") UUID hospitalId,
        @org.springframework.data.repository.query.Param("encounterId") UUID encounterId,
        @org.springframework.data.repository.query.Param("from") java.time.LocalDateTime from,
        @org.springframework.data.repository.query.Param("until") java.time.LocalDateTime until);

    /**
     * QA r127: the lines a checkout may count as already billing a visit's care although their invoice names no
     * visit: lines of the same patient at the same hospital, on an invoice already issued (never a draft, whose
     * lines can still be removed, nor a cancelled one), that is neither a check-in copay nor a birth charge, that
     * name no order, written in the visit's own window, and not yet counted for another visit.
     */
    @Query("SELECT i FROM InvoiceItem i JOIN FETCH i.billingInvoice b" + ISSUED_NAMING_NO_VISIT)
    List<InvoiceItem> findIssuedLinesNamingNoVisit(
        @org.springframework.data.repository.query.Param("patientId") UUID patientId,
        @org.springframework.data.repository.query.Param("hospitalId") UUID hospitalId,
        @org.springframework.data.repository.query.Param("encounterId") UUID encounterId,
        @org.springframework.data.repository.query.Param("from") java.time.LocalDateTime from,
        @org.springframework.data.repository.query.Param("until") java.time.LocalDateTime until);

    /** The lines of {@link #findIssuedLinesCountedFor}, for it and for the lock taken before it. */
    String ISSUED_COUNTED_FOR = """

            WHERE b.hospital.id = :hospitalId
              AND b.encounter IS NULL
              AND b.status IN (com.example.hms.enums.InvoiceStatus.SENT,
                               com.example.hms.enums.InvoiceStatus.PARTIALLY_PAID,
                               com.example.hms.enums.InvoiceStatus.PAID)
              AND i.sourceOrderId IS NULL
              AND i.countedForEncounterId = :encounterId
           """;

    /** QA r128: the invoices of {@link #findIssuedLinesCountedFor}, by id: they are locked before their lines are read. */
    @Query("SELECT DISTINCT b.id FROM InvoiceItem i JOIN i.billingInvoice b" + ISSUED_COUNTED_FOR + " ORDER BY b.id")
    List<UUID> findInvoiceIdsOfIssuedLinesCountedFor(
        @org.springframework.data.repository.query.Param("hospitalId") UUID hospitalId,
        @org.springframework.data.repository.query.Param("encounterId") UUID encounterId);

    /**
     * QA r128: the lines already recorded as counted for one visit, on invoices naming no visit that are still
     * issued, whenever they were written. When a counted line stops counting (its invoice cancelled, a credit
     * note), what the visit's other counted lines still bill is read from here.
     */
    @Query("SELECT i FROM InvoiceItem i JOIN FETCH i.billingInvoice b" + ISSUED_COUNTED_FOR)
    List<InvoiceItem> findIssuedLinesCountedFor(
        @org.springframework.data.repository.query.Param("hospitalId") UUID hospitalId,
        @org.springframework.data.repository.query.Param("encounterId") UUID encounterId);

    /**
     * QA r128: the lines of one invoice recorded as counted for a visit: the ones whose care a cancellation of
     * the invoice leaves on no invoice.
     */
    @Query("SELECT i FROM InvoiceItem i WHERE i.billingInvoice.id = :invoiceId AND i.countedForEncounterId IS NOT NULL")
    List<InvoiceItem> findCountedLinesOfInvoice(
        @org.springframework.data.repository.query.Param("invoiceId") UUID invoiceId);

    /**
     * QA r127: records that one line of one hospital was counted for a visit, unless another visit already took it.
     * A plain UPDATE: the line's amounts and its lifecycle checks are not touched. Returns 1 when the line is this
     * visit's (now or already), 0 when another visit's checkout took it first.
     */
    @org.springframework.data.jpa.repository.Modifying(flushAutomatically = true)
    @Query("""
           UPDATE InvoiceItem i
              SET i.countedForEncounterId = :encounterId
            WHERE i.id = :id
              AND (i.countedForEncounterId IS NULL OR i.countedForEncounterId = :encounterId)
              AND i.billingInvoice.id IN (SELECT b.id FROM BillingInvoice b WHERE b.hospital.id = :hospitalId)
           """)
    int countForEncounter(@org.springframework.data.repository.query.Param("id") UUID id,
                          @org.springframework.data.repository.query.Param("hospitalId") UUID hospitalId,
                          @org.springframework.data.repository.query.Param("encounterId") UUID encounterId);

    /**
     * Review of #1947: takes back {@link #countForEncounter} for one line of one hospital, only while it is still
     * recorded for that visit. Returns the number of lines released.
     */
    @org.springframework.data.jpa.repository.Modifying(flushAutomatically = true)
    @Query("""
           UPDATE InvoiceItem i
              SET i.countedForEncounterId = NULL
            WHERE i.id = :id
              AND i.countedForEncounterId = :encounterId
              AND i.billingInvoice.id IN (SELECT b.id FROM BillingInvoice b WHERE b.hospital.id = :hospitalId)
           """)
    int releaseFromEncounter(@org.springframework.data.repository.query.Param("id") UUID id,
                             @org.springframework.data.repository.query.Param("hospitalId") UUID hospitalId,
                             @org.springframework.data.repository.query.Param("encounterId") UUID encounterId);
}

package com.example.hms.repository.watch;

import com.example.hms.enums.WatchFindingStatus;
import com.example.hms.enums.WatchRule;
import com.example.hms.model.platform.WatchFailureWaiting;
import com.example.hms.model.platform.WatchFinding;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface WatchFindingRepository extends JpaRepository<WatchFinding, UUID> {

    /** A fill taken from a lot: what the stock rule compares with the ledger. */
    record FillRow(UUID id, UUID lotId, LocalDateTime createdAt) {
    }

    /** A stock movement of a lot. */
    record MovementRow(UUID lotId, LocalDateTime createdAt) {
    }

    /**
     * A payment, with what it settles: an invoice, a fill, or for a counter sale its patient, else its pharmacy.
     * {@code method} is only ever compared: it carries the currency, whatever its
     * case and spaces, and for a counter sale the pharmacy.
     */
    record PaymentRow(UUID id, UUID ownerId, BigDecimal amount, String method, String reference, UUID recordedBy,
                      LocalDateTime createdAt) {
    }

    /** A record and when it was written: all a rule about one record needs. */
    record RecordRow(UUID id, LocalDateTime at) {
    }

    List<WatchFinding> findByStatusInOrderByFirstSeenAtAsc(Collection<WatchFindingStatus> statuses);

    List<WatchFinding> findByLastSeenAtAfterOrderByLastSeenAtDescIdAsc(LocalDateTime after);

    Optional<WatchFinding> findFirstByRuleAndHttpMethodAndRouteAndStatusInOrderByFirstSeenAtDesc(
        WatchRule rule, String httpMethod, String route, Collection<WatchFindingStatus> statuses);

    /** Whether the same problem was dismissed, or marked as fixed, after {@code after}. */
    @Query("SELECT COUNT(f) > 0 FROM WatchFinding f "
        + "WHERE f.rule = :rule AND f.httpMethod = :httpMethod AND f.route = :route "
        + "AND ((f.status = com.example.hms.enums.WatchFindingStatus.DISMISSED AND f.decidedAt > :after) "
        + "OR (f.status = com.example.hms.enums.WatchFindingStatus.RESOLVED AND f.resolvedAt > :after))")
    boolean closedAfter(@Param("rule") WatchRule rule, @Param("httpMethod") String httpMethod,
                        @Param("route") String route, @Param("after") LocalDateTime after);

    /** Whether the same problem was dismissed, or marked as fixed, at {@code at} or later: what happened at {@code at} is its. */
    @Query("SELECT COUNT(f) > 0 FROM WatchFinding f "
        + "WHERE f.rule = :rule AND f.httpMethod = :httpMethod AND f.route = :route "
        + "AND ((f.status = com.example.hms.enums.WatchFindingStatus.DISMISSED AND f.decidedAt >= :at) "
        + "OR (f.status = com.example.hms.enums.WatchFindingStatus.RESOLVED AND f.resolvedAt >= :at))")
    boolean closedSince(@Param("rule") WatchRule rule, @Param("httpMethod") String httpMethod,
                        @Param("route") String route, @Param("at") LocalDateTime at);

    /** The issue of this problem that was in the given state at {@code at} and left it first after. */
    Optional<WatchFinding> findFirstByRuleAndHttpMethodAndRouteAndStatusAndDecidedAtGreaterThanEqualOrderByDecidedAtAsc(
        WatchRule rule, String httpMethod, String route, WatchFindingStatus status, LocalDateTime at);

    List<WatchFinding> findByRuleAndReferenceId(WatchRule rule, UUID referenceId);

    /** How many requests of a function succeeded on a day. */
    interface UseRow {
        String getFunctionCode();

        long getUses();
    }

    @Query("SELECT COALESCE(MAX(f.findingNumber), 0) FROM WatchFinding f")
    int highestNumber();

    /** Added to the day's count, whichever instance wrote it first. */
    @Modifying
    @Query(value = "INSERT INTO platform.watch_uses (use_day, function_code, uses) VALUES (:day, :function, :uses) "
        + "ON CONFLICT (use_day, function_code) DO UPDATE SET uses = watch_uses.uses + excluded.uses", nativeQuery = true)
    int addUses(@Param("day") LocalDate day, @Param("function") String function, @Param("uses") int uses);

    @Query(value = "SELECT function_code AS \"functionCode\", uses AS \"uses\" FROM platform.watch_uses "
        + "WHERE use_day = :day", nativeQuery = true)
    List<UseRow> usesOn(@Param("day") LocalDate day);

    /** A failure this server met, kept for the round whichever server runs it. {@code status}: 0 when nothing was answered. */
    @Modifying
    @Query(value = "INSERT INTO platform.watch_failures_waiting "
        + "(id, rule_code, function_code, http_method, route, response_code, reads_only, seen_at) "
        + "VALUES (gen_random_uuid(), :rule, :function, :method, :route, :status, :readsOnly, :at)", nativeQuery = true)
    int keepFailure(@Param("rule") String rule, @Param("function") String function, @Param("method") String method,
                    @Param("route") String route, @Param("status") int status, @Param("readsOnly") boolean readsOnly,
                    @Param("at") LocalDateTime at);

    /** The failures no round has read yet, oldest first. */
    @Query("SELECT w FROM WatchFailureWaiting w ORDER BY w.seenAt, w.id")
    List<WatchFailureWaiting> failuresWaiting(Limit most);

    @Query("SELECT COUNT(w) FROM WatchFailureWaiting w")
    long countFailuresWaiting();

    /** The round has read these. Fewer deleted than asked: another round read them too. */
    @Modifying
    @Query("DELETE FROM WatchFailureWaiting w WHERE w.id IN :ids")
    int forgetFailures(@Param("ids") Collection<UUID> ids);

    /** An account was locked on this server: the time only. */
    @Modifying
    @Query(value = "INSERT INTO platform.watch_account_locks (id, locked_at) VALUES (gen_random_uuid(), :at)",
        nativeQuery = true)
    int keepLock(@Param("at") LocalDateTime at);

    /** When accounts were locked, on every server, after {@code after} and no later than {@code until}, oldest first. */
    @Query("SELECT l.lockedAt FROM WatchAccountLock l WHERE l.lockedAt > :after AND l.lockedAt <= :until "
        + "ORDER BY l.lockedAt")
    List<LocalDateTime> locksBetween(@Param("after") LocalDateTime after, @Param("until") LocalDateTime until);

    @Query("SELECT COUNT(l) FROM WatchAccountLock l")
    long countLocks();

    @Modifying
    @Query("DELETE FROM WatchAccountLock l WHERE l.lockedAt < :before")
    int forgetLocksBefore(@Param("before") LocalDateTime before);

    @Query("SELECT new com.example.hms.repository.watch.WatchFindingRepository$FillRow(d.id, l.id, d.createdAt) "
        + "FROM Dispense d JOIN d.stockLot l WHERE d.createdAt >= :from AND d.createdAt < :to "
        + "AND d.status <> com.example.hms.enums.DispenseStatus.CANCELLED")
    List<FillRow> fillsFromStock(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    @Query("SELECT new com.example.hms.repository.watch.WatchFindingRepository$MovementRow(l.id, t.createdAt) "
        + "FROM StockTransaction t JOIN t.stockLot l WHERE l.id IN :lotIds AND t.createdAt >= :from AND t.createdAt < :to "
        + "AND t.transactionType = com.example.hms.enums.StockTransactionType.DISPENSE")
    List<MovementRow> dispenseMovements(@Param("lotIds") Collection<UUID> lotIds, @Param("from") LocalDateTime from,
                                        @Param("to") LocalDateTime to);

    /** Confirmed payments made in the period, or declared earlier and confirmed in it. */
    @Query("SELECT new com.example.hms.repository.watch.WatchFindingRepository$PaymentRow("
        + "p.id, p.invoice.id, p.amount, CAST(p.paymentMethod AS string), p.referenceNumber, p.recordedBy, p.createdAt) "
        + "FROM PaymentTransaction p WHERE p.status = com.example.hms.enums.PaymentStatus.CONFIRMED "
        + "AND ((p.createdAt >= :from AND p.createdAt < :to) OR (p.confirmedAt >= :from AND p.confirmedAt < :to))")
    List<PaymentRow> invoicePayments(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    /** Every confirmed payment of these invoices, whenever it was made. */
    @Query("SELECT new com.example.hms.repository.watch.WatchFindingRepository$PaymentRow("
        + "p.id, p.invoice.id, p.amount, CAST(p.paymentMethod AS string), p.referenceNumber, p.recordedBy, p.createdAt) "
        + "FROM PaymentTransaction p WHERE p.status = com.example.hms.enums.PaymentStatus.CONFIRMED "
        + "AND p.invoice.id IN :invoiceIds")
    List<PaymentRow> paymentsOfInvoices(@Param("invoiceIds") Collection<UUID> invoiceIds);

    @Query("SELECT new com.example.hms.repository.watch.WatchFindingRepository$PaymentRow("
        + "p.id, p.dispense.id, p.amount, CONCAT(CAST(p.paymentMethod AS string), ' ', UPPER(TRIM(p.currency))), "
        + "p.referenceNumber, p.receivedByUser.id, p.createdAt) "
        + "FROM PharmacyPayment p WHERE p.createdAt >= :from AND p.createdAt < :to "
        + "AND p.status = com.example.hms.enums.PharmacyPaymentStatus.POSTED")
    List<PaymentRow> pharmacyPayments(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    @Query("SELECT new com.example.hms.repository.watch.WatchFindingRepository$PaymentRow("
        + "s.id, COALESCE(s.patient.id, s.pharmacy.id), s.totalAmount, "
        + "CONCAT(CAST(s.paymentMethod AS string), ' ', UPPER(TRIM(s.currency)), ' ', CAST(s.pharmacy.id AS string)), "
        + "s.referenceNumber, s.soldByUser.id, s.createdAt) "
        + "FROM PharmacySale s WHERE s.createdAt >= :from AND s.createdAt < :to "
        + "AND s.status = com.example.hms.enums.PharmacySaleStatus.COMPLETED")
    List<PaymentRow> counterSales(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    /** Prescriptions signed in the period that lack the signer or the digest the signature writes with its time. */
    @Query("SELECT new com.example.hms.repository.watch.WatchFindingRepository$RecordRow(p.id, p.signedAt) "
        + "FROM Prescription p WHERE p.signedAt >= :from AND p.signedAt < :to "
        + "AND (p.signedBy IS NULL OR p.signatureValue IS NULL)")
    List<RecordRow> signedWithoutSignature(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    /**
     * Results released in the period and flagged critical that carry no alert stamp: the release writes the alert and its
     * stamp with the result, so one without it reached the chart and nobody was told.
     */
    @Query("SELECT new com.example.hms.repository.watch.WatchFindingRepository$RecordRow(r.id, r.releasedAt) "
        + "FROM LabResult r WHERE r.released = true AND r.releasedAt >= :from AND r.releasedAt < :to "
        + "AND r.abnormalFlag = com.example.hms.enums.AbnormalFlag.CRITICAL AND r.criticalNotifiedAt IS NULL")
    List<RecordRow> criticalResultsWithoutAlert(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    /**
     * Closed stays that still hold a bed, with when the stay was last written. Closing a stay ends its bed stay in the same
     * transaction; one left open keeps the bed from the next patient. A transferred stay is not read.
     */
    @Query("SELECT new com.example.hms.repository.watch.WatchFindingRepository$RecordRow(a.id, a.updatedAt) "
        + "FROM AdmissionBedStay s, Admission a WHERE a.id = s.admissionId AND s.endedAt IS NULL "
        + "AND a.status IN (com.example.hms.enums.AdmissionStatus.DISCHARGED, com.example.hms.enums.AdmissionStatus.CANCELLED, "
        + "com.example.hms.enums.AdmissionStatus.DECEASED, com.example.hms.enums.AdmissionStatus.CLOSED_IN_ERROR)")
    List<RecordRow> closedStaysHoldingABed();

    /**
     * Transfusions started in the period that the bedside checks refuse: hung and checked by the same staff member, or
     * with no name for either, a bag issued for another request, or a patient who is not the request's. Compared by id.
     */
    @Query("SELECT new com.example.hms.repository.watch.WatchFindingRepository$RecordRow(a.id, a.startedAt) "
        + "FROM TransfusionAdministration a WHERE a.startedAt >= :from AND a.startedAt < :to "
        + "AND (a.administeredBy IS NULL OR a.verifiedBy IS NULL OR a.administeredBy.id = a.verifiedBy.id "
        + "OR a.bloodUnit.request.id <> a.request.id "
        + "OR a.patient.id <> a.request.patient.id)")
    List<RecordRow> transfusionsWithoutTheirSafeguards(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to);
}

package com.example.hms.repository.watch;

import com.example.hms.enums.WatchFindingStatus;
import com.example.hms.enums.WatchRule;
import com.example.hms.model.platform.WatchFinding;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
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

    /** A payment, with the invoice or the fill it settles. */
    record PaymentRow(UUID id, UUID ownerId, BigDecimal amount, String method, UUID recordedBy, LocalDateTime createdAt) {
    }

    List<WatchFinding> findByStatusInOrderByFirstSeenAtAsc(Collection<WatchFindingStatus> statuses);

    List<WatchFinding> findByLastSeenAtAfterOrderByLastSeenAtDescIdAsc(LocalDateTime after);

    Optional<WatchFinding> findFirstByRuleAndHttpMethodAndRouteAndStatusInOrderByFirstSeenAtDesc(
        WatchRule rule, String httpMethod, String route, Collection<WatchFindingStatus> statuses);

    boolean existsByRuleAndHttpMethodAndRouteAndStatusAndDecidedAtAfter(
        WatchRule rule, String httpMethod, String route, WatchFindingStatus status, LocalDateTime after);

    boolean existsByRuleAndReferenceId(WatchRule rule, UUID referenceId);

    @Query("SELECT COALESCE(MAX(f.findingNumber), 0) FROM WatchFinding f")
    int highestNumber();

    @Query("SELECT new com.example.hms.repository.watch.WatchFindingRepository$FillRow(d.id, l.id, d.createdAt) "
        + "FROM Dispense d JOIN d.stockLot l WHERE d.createdAt >= :from AND d.createdAt < :to "
        + "AND d.status <> com.example.hms.enums.DispenseStatus.CANCELLED")
    List<FillRow> fillsFromStock(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    @Query("SELECT new com.example.hms.repository.watch.WatchFindingRepository$MovementRow(l.id, t.createdAt) "
        + "FROM StockTransaction t JOIN t.stockLot l WHERE l.id IN :lotIds AND t.createdAt >= :from AND t.createdAt < :to "
        + "AND t.transactionType = com.example.hms.enums.StockTransactionType.DISPENSE")
    List<MovementRow> dispenseMovements(@Param("lotIds") Collection<UUID> lotIds, @Param("from") LocalDateTime from,
                                        @Param("to") LocalDateTime to);

    @Query("SELECT new com.example.hms.repository.watch.WatchFindingRepository$PaymentRow("
        + "p.id, p.invoice.id, p.amount, CAST(p.paymentMethod AS string), p.recordedBy, p.createdAt) "
        + "FROM PaymentTransaction p WHERE p.createdAt >= :from AND p.createdAt < :to "
        + "AND p.status = com.example.hms.enums.PaymentStatus.CONFIRMED")
    List<PaymentRow> invoicePayments(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    @Query("SELECT new com.example.hms.repository.watch.WatchFindingRepository$PaymentRow("
        + "p.id, p.dispense.id, p.amount, CAST(p.paymentMethod AS string), p.receivedByUser.id, p.createdAt) "
        + "FROM PharmacyPayment p WHERE p.createdAt >= :from AND p.createdAt < :to "
        + "AND p.status = com.example.hms.enums.PharmacyPaymentStatus.POSTED")
    List<PaymentRow> pharmacyPayments(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to);
}

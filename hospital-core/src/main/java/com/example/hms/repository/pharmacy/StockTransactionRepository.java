package com.example.hms.repository.pharmacy;

import com.example.hms.enums.StockTransactionType;
import com.example.hms.model.pharmacy.StockTransaction;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.UUID;

@Repository
public interface StockTransactionRepository extends JpaRepository<StockTransaction, UUID> {
    /**
     * S1777-1: one movement's quantity in the unit its item is counted in TODAY. A movement recorded before the
     * item's pack size was set counts packs, so it is multiplied by the units per pack; any other is as recorded.
     * The same test as {@code PackCountedQuantity#countsPacks} (service layer), for the sums computed here: a fill
     * of 3 blisters and a return of 10 tablets are 30 and 10, never 3 and 10. For the alias {@code t}.
     */
    String IN_TODAYS_UNIT = "(CASE WHEN t.inventoryItem.unitsPerPack > 1 "
         + "AND t.createdAt < t.inventoryItem.packSizeSetAt "
         + "THEN t.quantity * t.inventoryItem.unitsPerPack ELSE t.quantity END)";

    /** {@link #IN_TODAYS_UNIT} for the alias {@code back} (the returns of a transfer). */
    String BACK_IN_TODAYS_UNIT = "(CASE WHEN back.inventoryItem.unitsPerPack > 1 "
         + "AND back.createdAt < back.inventoryItem.packSizeSetAt "
         + "THEN back.quantity * back.inventoryItem.unitsPerPack ELSE back.quantity END)";

    /** Stock issues and recorded returns, grouped by the actual recorded unit; internal transfer returns are excluded. */
    @Query("""
        SELECT i.id, i.medicationCatalogItem.id, t.unitSnapshot,
            SUM(CASE WHEN t.transactionType IN :outTypes THEN t.quantity ELSE 0 END),
            SUM(CASE WHEN t.transactionType = :returnType THEN t.quantity ELSE 0 END), COUNT(t.id)
        FROM StockTransaction t JOIN t.inventoryItem i
        WHERE i.pharmacy.id = :pharmacyId AND t.createdAt >= :from AND t.createdAt < :to
          AND (t.transactionType IN :outTypes OR (t.transactionType = :returnType
              AND (t.referenceId IS NOT NULL OR t.reason LIKE 'Dispense cancelled%stock returned for prescription %'
                   OR t.reason LIKE 'Prepared fill cancelled%stock returned for prescription %')
              AND NOT EXISTS (SELECT origin.id FROM StockTransaction origin
                  WHERE origin.id = t.referenceId AND origin.transactionType = :transferType)))
        GROUP BY i.id, i.medicationCatalogItem.id, t.unitSnapshot
        ORDER BY i.id, t.unitSnapshot
        """)
    java.util.List<Object[]> consumptionByRecordedUnit(@Param("pharmacyId") UUID pharmacyId,
        @Param("from") LocalDateTime from, @Param("to") LocalDateTime to,
        @Param("outTypes") Collection<StockTransactionType> outTypes,
        @Param("returnType") StockTransactionType returnType, @Param("transferType") StockTransactionType transferType);

    /** An unreferenced return cannot reverse a paired transfer without debiting its receiving store. */
    @Query("SELECT CASE WHEN COUNT(t) > 0 THEN true ELSE false END FROM StockTransaction t "
         + "WHERE t.inventoryItem.id = :itemId AND (:withLot = false OR t.stockLot.id = :lotId) "
         + "AND t.transactionType = com.example.hms.enums.StockTransactionType.TRANSFER "
         + "AND EXISTS (SELECT r.id FROM StockTransaction r WHERE r.transferOriginId = t.id "
         + "AND r.transactionType = com.example.hms.enums.StockTransactionType.RECEIPT)")
    boolean hasPairedTransfer(@Param("itemId") UUID itemId, @Param("withLot") boolean withLot,
                              @Param("lotId") UUID lotId);

    interface ReturnableTransferRow {
        UUID getTransferId();
        UUID getStockLotId();
        String getDestinationName();
        LocalDateTime getTransferredAt();
        BigDecimal getOutstandingQuantity();
        BigDecimal getDestinationQuantity();
        BigDecimal getLotQuantity();
    }

    @Query("""
        SELECT t.id AS transferId, sourceLot.id AS stockLotId, d.pharmacy.name AS destinationName, t.createdAt AS transferredAt,
            """ + IN_TODAYS_UNIT + " - COALESCE((SELECT SUM(" + BACK_IN_TODAYS_UNIT + """
                ) FROM StockTransaction back
                WHERE back.referenceId = t.id AND back.transactionType = com.example.hms.enums.StockTransactionType.RETURN), 0)
                AS outstandingQuantity,
            d.quantityOnHand AS destinationQuantity, destinationLot.remainingQuantity AS lotQuantity
        FROM StockTransaction t JOIN StockTransaction receipt ON receipt.transferOriginId = t.id
        JOIN t.inventoryItem i JOIN receipt.inventoryItem d LEFT JOIN t.stockLot sourceLot LEFT JOIN receipt.stockLot destinationLot
        WHERE i.id = :itemId AND (:withLot = false OR t.stockLot.id = :lotId)
            AND t.transactionType = com.example.hms.enums.StockTransactionType.TRANSFER
            AND receipt.transactionType = com.example.hms.enums.StockTransactionType.RECEIPT
            AND d.pharmacy.id = t.referenceId AND d.pharmacy.hospital.id = i.pharmacy.hospital.id
            AND d.medicationCatalogItem.id = i.medicationCatalogItem.id
            AND d.active = true AND d.pharmacy.active = true AND d.pharmacy.hospital.active = true
            AND (d.unit = i.unit OR (d.unit IS NULL AND i.unit IS NULL))
            AND (d.unitsPerPack = i.unitsPerPack OR (d.unitsPerPack IS NULL AND i.unitsPerPack IS NULL))
            AND (receipt.stockLot IS NOT NULL OR NOT EXISTS
                (SELECT tracked.id FROM StockLot tracked WHERE tracked.inventoryItem.id = d.id))
        ORDER BY t.createdAt DESC, t.id
        """)
    java.util.List<ReturnableTransferRow> findReturnablePairedTransfers(@Param("itemId") UUID itemId,
        @Param("withLot") boolean withLot, @Param("lotId") UUID lotId);

    /** QA D4184: {@code [transferId, destination store name]} for the transfers among these movements. */
    @Query("SELECT t.id, p.name FROM StockTransaction t, com.example.hms.model.pharmacy.Pharmacy p "
         + "WHERE t.id IN :ids AND t.transactionType = com.example.hms.enums.StockTransactionType.TRANSFER "
         + "AND p.id = t.referenceId AND p.hospital.id = t.inventoryItem.pharmacy.hospital.id")
    java.util.List<Object[]> transferDestinationNames(@Param("ids") Collection<UUID> ids);

    /** QA D4184: {@code [receiptId, source store name]} for the receipts among these movements that a transfer made. */
    @Query("SELECT r.id, o.inventoryItem.pharmacy.name FROM StockTransaction r, StockTransaction o "
         + "WHERE r.id IN :ids AND o.id = r.transferOriginId")
    java.util.List<Object[]> transferSourceNames(@Param("ids") Collection<UUID> ids);

    /** The counterpart receipt of one atomic inter-store transfer. */
    java.util.Optional<StockTransaction> findByTransferOriginId(UUID transferOriginId);

    /**
     * QA D5041 (r83): every movement of one type naming {@code referenceId}, oldest first: the returns of a fill, read
     * to split what they give back between the patient and the insurer.
     */
    java.util.List<StockTransaction> findByReferenceIdAndTransactionTypeOrderByCreatedAtAscIdAsc(UUID referenceId,
            StockTransactionType transactionType);

    java.util.Optional<StockTransaction> findByReferenceIdAndTransactionType(UUID referenceId,
                                                                            StockTransactionType transactionType);

    Page<StockTransaction> findByInventoryItemId(UUID inventoryItemId, Pageable pageable);

    Page<StockTransaction> findByStockLotId(UUID stockLotId, Pageable pageable);

    /**
     * QA D3415 (r70): what each item and lot of a pharmacy moved by the given types, as
     * {@code [itemId, lotId (null for no lot), type, total]} rows: the quarantine read.
     */
    @Query("SELECT t.inventoryItem.id, l.id, t.transactionType, COALESCE(SUM(" + IN_TODAYS_UNIT + "), 0) FROM StockTransaction t "
         + "LEFT JOIN t.stockLot l "
         + "WHERE t.inventoryItem.pharmacy.id = :pharmacyId AND t.transactionType IN :types "
         + "GROUP BY t.inventoryItem.id, l.id, t.transactionType")
    java.util.List<Object[]> sumByItemLotAndTypeForPharmacy(@Param("pharmacyId") UUID pharmacyId,
                                                            @Param("types") Collection<StockTransactionType> types);

    /** QA D3415: what one item moved by the given types with no lot. */
    @Query("SELECT COALESCE(SUM(" + IN_TODAYS_UNIT + "), 0) FROM StockTransaction t "
         + "WHERE t.inventoryItem.id = :itemId AND t.stockLot IS NULL AND t.transactionType IN :types")
    BigDecimal sumQuantityForItemWithoutLot(@Param("itemId") UUID itemId,
                                            @Param("types") Collection<StockTransactionType> types);

    /** QA D270: the total moved through one lot by the given movement types. */
    @Query("SELECT COALESCE(SUM(" + IN_TODAYS_UNIT + "), 0) FROM StockTransaction t "
         + "WHERE t.stockLot.id = :lotId AND t.transactionType IN :types")
    BigDecimal sumQuantityForLot(@Param("lotId") UUID lotId,
                                 @Param("types") Collection<StockTransactionType> types);

    /** QA D270: the total moved for one item by the given movement types. */
    @Query("SELECT COALESCE(SUM(" + IN_TODAYS_UNIT + "), 0) FROM StockTransaction t "
         + "WHERE t.inventoryItem.id = :itemId AND t.transactionType IN :types")
    BigDecimal sumQuantityForItem(@Param("itemId") UUID itemId,
                                  @Param("types") Collection<StockTransactionType> types);

    /** QA D668: what unreferenced movements of the given types moved for one lot. */
    @Query("SELECT COALESCE(SUM(" + IN_TODAYS_UNIT + "), 0) FROM StockTransaction t "
         + "WHERE t.stockLot.id = :lotId AND t.referenceId IS NULL AND t.transactionType IN :types")
    BigDecimal sumUnreferencedQuantityForLot(@Param("lotId") UUID lotId,
                                             @Param("types") Collection<StockTransactionType> types);

    /** QA D668: what unreferenced movements of the given types moved for one item. */
    @Query("SELECT COALESCE(SUM(" + IN_TODAYS_UNIT + "), 0) FROM StockTransaction t "
         + "WHERE t.inventoryItem.id = :itemId AND t.referenceId IS NULL AND t.transactionType IN :types")
    BigDecimal sumUnreferencedQuantityForItem(@Param("itemId") UUID itemId,
                                              @Param("types") Collection<StockTransactionType> types);

    /** QA D604: the total moved against one reference (a dispense) by the given types. */
    @Query("SELECT COALESCE(SUM(" + IN_TODAYS_UNIT + "), 0) FROM StockTransaction t "
         + "WHERE t.referenceId = :referenceId AND t.transactionType IN :types")
    BigDecimal sumQuantityForReference(@Param("referenceId") UUID referenceId,
                                       @Param("types") Collection<StockTransactionType> types);

    /** QA D2676 (r65): the total moved against one reference (a sale) on one lot by the given types. */
    @Query("SELECT COALESCE(SUM(" + IN_TODAYS_UNIT + "), 0) FROM StockTransaction t "
         + "WHERE t.referenceId = :referenceId AND t.stockLot.id = :lotId AND t.transactionType IN :types")
    BigDecimal sumQuantityForReferenceAndLot(@Param("referenceId") UUID referenceId, @Param("lotId") UUID lotId,
                                             @Param("types") Collection<StockTransactionType> types);

    /** QA D2676 (r65): the total moved against one reference (a sale) on one item by the given types. */
    @Query("SELECT COALESCE(SUM(" + IN_TODAYS_UNIT + "), 0) FROM StockTransaction t "
         + "WHERE t.referenceId = :referenceId AND t.inventoryItem.id = :itemId AND t.transactionType IN :types")
    BigDecimal sumQuantityForReferenceAndItem(@Param("referenceId") UUID referenceId, @Param("itemId") UUID itemId,
                                              @Param("types") Collection<StockTransactionType> types);

    /** The first subsequent conversion supplies the unit in use at the close of a historical day. */
    @Query("""
        SELECT t FROM StockTransaction t JOIN FETCH t.inventoryItem i
        WHERE i.pharmacy.id = :pharmacyId AND t.createdAt >= :end
          AND (t.transactionType = com.example.hms.enums.StockTransactionType.CONVERSION OR
            (t.transactionType = com.example.hms.enums.StockTransactionType.ADJUSTMENT AND t.reason LIKE 'Conversion: 1 %'))
        ORDER BY t.createdAt, t.id
        """)
    java.util.List<StockTransaction> findLaterConversions(@Param("pharmacyId") UUID pharmacyId,
                                                        @Param("end") java.time.LocalDateTime end);

    /** QA D2673 (r65): every movement of one pharmacy in [from, to), oldest first, with its lot and item. */
    @Query("SELECT t FROM StockTransaction t JOIN FETCH t.inventoryItem i LEFT JOIN FETCH t.stockLot "
         + "WHERE i.pharmacy.id = :pharmacyId AND t.createdAt >= :from AND t.createdAt < :to ORDER BY t.createdAt")
    java.util.List<StockTransaction> findForDay(@Param("pharmacyId") UUID pharmacyId,
                                                @Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    /**
     * QA D932: {@link #sumQuantityForReference} for several references in one
     * query, as {@code [referenceId, total]} rows; a reference with nothing
     * moved has no row.
     */
    @Query("SELECT t.referenceId, COALESCE(SUM(" + IN_TODAYS_UNIT + "), 0) FROM StockTransaction t "
         + "WHERE t.referenceId IN :referenceIds AND t.transactionType IN :types GROUP BY t.referenceId")
    java.util.List<Object[]> sumQuantityByReferences(@Param("referenceIds") Collection<UUID> referenceIds,
                                           @Param("types") Collection<StockTransactionType> types);

    /** Historic bedside waste remains attributable after reclassification. */
    @Query("""
        SELECT DISTINCT i.id FROM StockTransaction t JOIN t.inventoryItem i
        LEFT JOIN MedicationAdministrationRecord m ON m.id = t.referenceId
        WHERE i.pharmacy.id = :pharmacyId
          AND t.transactionType = com.example.hms.enums.StockTransactionType.ADMINISTRATION_WASTE
          AND coalesce(m.administeredAt, t.createdAt) >= :from AND coalesce(m.administeredAt, t.createdAt) < :to
        """)
    java.util.Set<UUID> wasteItemIds(@Param("pharmacyId") UUID pharmacyId,
        @Param("from") java.time.LocalDateTime from, @Param("to") java.time.LocalDateTime to);

    /**
     * QA D967: the controlled-drug register's movements - the given items'
     * ledger rows in [from, to), oldest first, with who recorded and who
     * witnessed each and the lot.
     */
    @Query("SELECT t FROM StockTransaction t LEFT JOIN FETCH t.performedByUser LEFT JOIN FETCH t.witnessedByUser "
         + "LEFT JOIN FETCH t.stockLot LEFT JOIN MedicationAdministrationRecord m ON m.id = t.referenceId "
         + "AND t.transactionType = com.example.hms.enums.StockTransactionType.ADMINISTRATION_WASTE "
         + "LEFT JOIN t.inventoryItem.medicationCatalogItem catalog "
         + "WHERE t.inventoryItem.id IN :itemIds AND (catalog.controlled = true OR "
         + "t.transactionType = com.example.hms.enums.StockTransactionType.ADMINISTRATION_WASTE) "
         + "AND coalesce(m.administeredAt, t.createdAt) >= :from "
         + "AND coalesce(m.administeredAt, t.createdAt) < :to ORDER BY coalesce(m.administeredAt, t.createdAt), t.id")
    java.util.List<StockTransaction> findRegisterRows(@Param("itemIds") Collection<UUID> itemIds,
                                                     @Param("from") LocalDateTime from,
                                                     @Param("to") LocalDateTime to,
                                                     Pageable pageable);

    /**
     * QA D967: what the ledger moved for each item and type before a moment,
     * as {@code [itemId, type, total]} rows - the register's opening balance.
     */
    @Query("SELECT t.inventoryItem.id, t.transactionType, COALESCE(SUM(t.quantity), 0) FROM StockTransaction t "
         + "WHERE t.inventoryItem.id IN :itemIds AND t.createdAt < :before "
         + "GROUP BY t.inventoryItem.id, t.transactionType")
    java.util.List<Object[]> sumByItemAndTypeBefore(@Param("itemIds") Collection<UUID> itemIds,
                                                    @Param("before") LocalDateTime before);

    /**
     * Review of #1239 (per-lot balance): what the ledger moved on each lot of one pharmacy before a moment, as
     * {@code [lotId, type, total]} rows. Signed and summed, it is the lot's balance by the ledger at that moment.
     */
    @Query("SELECT l.id, t.transactionType, COALESCE(SUM(t.quantity), 0) FROM StockTransaction t "
         + "JOIN t.stockLot l JOIN t.inventoryItem i WHERE i.pharmacy.id = :pharmacyId AND t.createdAt < :before "
         + "GROUP BY l.id, t.transactionType")
    java.util.List<Object[]> sumByLotAndTypeBefore(@Param("pharmacyId") UUID pharmacyId,
                                                   @Param("before") LocalDateTime before);

    /** Review of #1239: the same, for the movements made at or after a moment (what happened since a day closed). */
    @Query("SELECT l.id, t.transactionType, COALESCE(SUM(t.quantity), 0) FROM StockTransaction t "
         + "JOIN t.stockLot l JOIN t.inventoryItem i WHERE i.pharmacy.id = :pharmacyId AND t.createdAt >= :from "
         + "GROUP BY l.id, t.transactionType")
    java.util.List<Object[]> sumByLotAndTypeFrom(@Param("pharmacyId") UUID pharmacyId,
                                                 @Param("from") LocalDateTime from);

    Page<StockTransaction> findByInventoryItemPharmacyId(UUID pharmacyId, Pageable pageable);

    @Query("SELECT t FROM StockTransaction t WHERE t.inventoryItem.pharmacy.id = :pharmacyId " +
           "AND t.createdAt BETWEEN :from AND :to ORDER BY t.createdAt DESC")
    Page<StockTransaction> findByPharmacyAndDateRange(@Param("pharmacyId") UUID pharmacyId,
                                                     @Param("from") LocalDateTime from,
                                                     @Param("to") LocalDateTime to,
                                                     Pageable pageable);

    Page<StockTransaction> findByTransactionType(StockTransactionType type, Pageable pageable);

    Page<StockTransaction> findByInventoryItemPharmacyIdAndTransactionType(
            UUID pharmacyId, StockTransactionType type, Pageable pageable);
}

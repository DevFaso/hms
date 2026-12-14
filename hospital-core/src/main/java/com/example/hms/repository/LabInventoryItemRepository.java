package com.example.hms.repository;

import com.example.hms.model.LabInventoryItem;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface LabInventoryItemRepository extends JpaRepository<LabInventoryItem, UUID> {

    Page<LabInventoryItem> findByHospitalIdAndActiveTrue(UUID hospitalId, Pageable pageable);

    /**
     * Active items whose name or code contains the term, whatever its case or accents.
     * A {@code %} or {@code _} typed by the user is matched literally.
     */
    default Page<LabInventoryItem> searchActive(UUID hospitalId, String term, Pageable pageable) {
        // QA R101-01: folded like a patient name (lower case, accents removed), on both sides.
        String pattern = com.example.hms.utility.PatientMatchKeys.nameContainsPattern(term);
        return searchActiveByPattern(hospitalId, pattern == null ? "%" : pattern, pageable);
    }

    @Query("SELECT i FROM LabInventoryItem i WHERE i.hospital.id = :hospitalId AND i.active = true "
         + "AND (" + PatientRepository.FOLD_OPEN + "i.name" + PatientRepository.FOLD_CLOSE + " LIKE :pattern ESCAPE '\\' "
         + "OR " + PatientRepository.FOLD_OPEN + "i.itemCode" + PatientRepository.FOLD_CLOSE + " LIKE :pattern ESCAPE '\\')")
    Page<LabInventoryItem> searchActiveByPattern(@Param("hospitalId") UUID hospitalId, @Param("pattern") String pattern,
            Pageable pageable);

    Optional<LabInventoryItem> findByIdAndActiveTrue(UUID id);

    /**
     * QA D4146 (review of #1416): the item row, locked for the write that follows. Every write to an item's lots,
     * and every edit of the item, takes it first, so the item's quantity stays the sum of its lots when two
     * people change the stock at once. Taken before the item is read.
     */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT i FROM LabInventoryItem i WHERE i.id = :id")
    Optional<LabInventoryItem> lockById(@Param("id") UUID id);

    boolean existsByHospitalIdAndItemCode(UUID hospitalId, String itemCode);

    @Query("SELECT i FROM LabInventoryItem i WHERE i.hospital.id = :hospitalId "
         + "AND i.active = true AND i.quantity <= i.reorderThreshold")
    List<LabInventoryItem> findLowStockItems(@Param("hospitalId") UUID hospitalId);

    long countByHospitalIdAndActiveTrue(UUID hospitalId);

    @Query("SELECT COUNT(i) FROM LabInventoryItem i WHERE i.hospital.id = :hospitalId "
         + "AND i.active = true AND i.quantity <= i.reorderThreshold")
    long countLowStockItems(@Param("hospitalId") UUID hospitalId);
}

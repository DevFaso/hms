package com.example.hms.repository;

import com.example.hms.model.LabInventoryLot;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** QA D4146: the lots of lab inventory items. Always read through the item, which carries the hospital. */
@Repository
public interface LabInventoryLotRepository extends JpaRepository<LabInventoryLot, UUID> {

    @Query("SELECT l FROM LabInventoryLot l WHERE l.item.id = :itemId AND l.active = true "
         + "ORDER BY CASE WHEN l.expirationDate IS NULL THEN 1 ELSE 0 END, l.expirationDate, l.lotNumber")
    List<LabInventoryLot> findActiveForItem(@Param("itemId") UUID itemId);

    @Query("SELECT l FROM LabInventoryLot l WHERE l.item.id IN :itemIds AND l.active = true "
         + "ORDER BY CASE WHEN l.expirationDate IS NULL THEN 1 ELSE 0 END, l.expirationDate, l.lotNumber")
    List<LabInventoryLot> findActiveForItems(@Param("itemIds") Collection<UUID> itemIds);

    Optional<LabInventoryLot> findByItem_IdAndLotNumberIgnoreCase(UUID itemId, String lotNumber);

    Optional<LabInventoryLot> findByIdAndItem_Id(UUID id, UUID itemId);
}

package com.example.hms.service.pharmacy;

import com.example.hms.model.pharmacy.Dispense;
import com.example.hms.model.pharmacy.InventoryItem;
import com.example.hms.repository.pharmacy.InventoryItemRepository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Optional;

/**
 * QA D264: what a dispense costs. The price per unit is the one set on the
 * dispensing pharmacy's inventory item for the medication; the charge is the
 * quantity dispensed times that price, in whole francs (the franc CFA has no
 * minor unit). Empty when the dispense names no catalog medication or the
 * pharmacy has not priced it, in which case the checkout cannot take money
 * for it.
 *
 * <p>QA R117-D-10: a fill recorded before the item's stock was converted from packs to units counts packs, and the
 * price is per unit from the conversion on. Its quantity is converted first (packs × units per pack), as a refund
 * converts ({@link PharmacyRefundAmount}); 1 box of 12 handed over and not yet paid was charged the price of 1
 * capsule.
 */
public final class DispenseCharge {

    private DispenseCharge() {
    }

    public static Optional<BigDecimal> of(Dispense dispense, InventoryItemRepository inventoryItemRepository) {
        if (dispense == null || dispense.getPharmacy() == null || dispense.getMedicationCatalogItem() == null
                || dispense.getQuantityDispensed() == null) {
            return Optional.empty();
        }
        return inventoryItemRepository.findByPharmacyIdAndMedicationCatalogItemId(dispense.getPharmacy().getId(),
                        dispense.getMedicationCatalogItem().getId())
                .flatMap(item -> PharmacyListPrice.of(item)
                        .map(price -> PharmacyListPrice.amount(price, inUnitsOfToday(dispense, item))));
    }

    /** The quantity of the fill in the unit the item is priced in today. */
    static BigDecimal inUnitsOfToday(Dispense dispense, InventoryItem item) {
        BigDecimal quantity = dispense.getQuantityDispensed();
        LocalDateTime setAt = item.getPackSizeSetAt();
        Integer perPack = item.getUnitsPerPack();
        if (setAt == null || perPack == null || perPack < 2 || dispense.getCreatedAt() == null
                || !dispense.getCreatedAt().isBefore(setAt)) {
            return quantity;
        }
        return quantity.multiply(BigDecimal.valueOf(perPack.longValue()));
    }
}

package com.example.hms.service.pharmacy;

import com.example.hms.model.pharmacy.InventoryItem;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * S1777-1: a quantity recorded before an item's pack size was set counts packs; the stock counts units since. Every
 * place that gives stock back, or caps what may come back, reads a recorded quantity through here, so 3 blisters of
 * 10 come back as 30 tablets and never as 3. The one rule, shared with the money of a refund
 * ({@link PharmacyRefundAmount#inSourceUnits}) and with the sums the ledger computes in the database
 * ({@code StockTransactionRepository.IN_TODAYS_UNIT}, the same test written in JPQL).
 */
final class PackCountedQuantity {

    private PackCountedQuantity() {
    }

    /** True when what was recorded at {@code recordedAt} for this item counts packs and the item counts units now. */
    static boolean countsPacks(InventoryItem item, LocalDateTime recordedAt) {
        if (item == null || recordedAt == null) {
            return false;
        }
        LocalDateTime setAt = item.getPackSizeSetAt();
        Integer perPack = item.getUnitsPerPack();
        return setAt != null && perPack != null && perPack >= 2 && recordedAt.isBefore(setAt);
    }

    /** The recorded quantity in the unit the item is counted in today: as recorded, or packs × units per pack. */
    static BigDecimal inTodaysUnit(BigDecimal quantity, InventoryItem item, LocalDateTime recordedAt) {
        if (quantity == null) {
            return BigDecimal.ZERO;
        }
        return countsPacks(item, recordedAt)
                ? quantity.multiply(BigDecimal.valueOf(item.getUnitsPerPack().longValue())) : quantity;
    }
}

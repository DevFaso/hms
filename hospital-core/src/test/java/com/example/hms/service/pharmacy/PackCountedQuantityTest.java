package com.example.hms.service.pharmacy;

import com.example.hms.model.pharmacy.InventoryItem;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

/** S1777-1: a quantity recorded before an item's pack size was set counts packs; the stock counts units since. */
class PackCountedQuantityTest {

    private static final LocalDateTime SET_AT = LocalDateTime.of(2026, 12, 20, 10, 0);

    private static InventoryItem converted(Integer perPack, LocalDateTime setAt) {
        InventoryItem item = new InventoryItem();
        item.setUnitsPerPack(perPack);
        item.setPackSizeSetAt(setAt);
        return item;
    }

    @Test
    @DisplayName("3 blisters of 10 recorded before the conversion are 30 tablets today")
    void aQuantityRecordedBeforeTheConversionIsMultiplied() {
        InventoryItem item = converted(10, SET_AT);
        assertThat(PackCountedQuantity.inTodaysUnit(new BigDecimal("3"), item, SET_AT.minusDays(1)))
                .isEqualByComparingTo("30");
        assertThat(PackCountedQuantity.countsPacks(item, SET_AT.minusNanos(1))).isTrue();
    }

    @Test
    @DisplayName("what was recorded at or after the conversion is as recorded")
    void aQuantityRecordedSinceIsKept() {
        InventoryItem item = converted(10, SET_AT);
        assertThat(PackCountedQuantity.inTodaysUnit(new BigDecimal("3"), item, SET_AT)).isEqualByComparingTo("3");
        assertThat(PackCountedQuantity.inTodaysUnit(new BigDecimal("3"), item, SET_AT.plusDays(1)))
                .isEqualByComparingTo("3");
    }

    @Test
    @DisplayName("an item never converted, a pack only declared, a pack of one, or an unknown moment convert nothing")
    void nothingIsConvertedWithoutAConversion() {
        BigDecimal three = new BigDecimal("3");
        LocalDateTime before = SET_AT.minusDays(1);
        assertThat(PackCountedQuantity.inTodaysUnit(three, converted(null, null), before)).isEqualByComparingTo("3");
        // Stock already in units: the pack is declared and no conversion moment is kept.
        assertThat(PackCountedQuantity.inTodaysUnit(three, converted(10, null), before)).isEqualByComparingTo("3");
        assertThat(PackCountedQuantity.inTodaysUnit(three, converted(1, SET_AT), before)).isEqualByComparingTo("3");
        assertThat(PackCountedQuantity.inTodaysUnit(three, converted(10, SET_AT), null)).isEqualByComparingTo("3");
        assertThat(PackCountedQuantity.inTodaysUnit(three, null, before)).isEqualByComparingTo("3");
        assertThat(PackCountedQuantity.inTodaysUnit(null, converted(10, SET_AT), before)).isEqualByComparingTo("0");
    }
}

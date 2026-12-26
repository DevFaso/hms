package com.example.hms.service.pharmacy;

import com.example.hms.model.pharmacy.Dispense;
import com.example.hms.model.pharmacy.InventoryItem;
import com.example.hms.model.medication.MedicationCatalogItem;
import com.example.hms.model.pharmacy.Pharmacy;
import com.example.hms.repository.pharmacy.InventoryItemRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** QA R117-D-10: a fill keeps its price when the item's stock is later counted in units. */
class DispenseChargeTest {

    private static final LocalDateTime CONVERTED_AT = LocalDateTime.of(2026, 12, 23, 22, 59);

    private final InventoryItemRepository repository = mock(InventoryItemRepository.class);
    private final Pharmacy pharmacy = new Pharmacy();
    private final MedicationCatalogItem medication = new MedicationCatalogItem();

    private Dispense fill(String quantity, LocalDateTime recordedAt) {
        pharmacy.setId(UUID.randomUUID());
        medication.setId(UUID.randomUUID());
        Dispense fill = new Dispense();
        fill.setPharmacy(pharmacy);
        fill.setMedicationCatalogItem(medication);
        fill.setQuantityDispensed(new BigDecimal(quantity));
        fill.setCreatedAt(recordedAt);
        return fill;
    }

    private void priced(InventoryItem item) {
        when(repository.findByPharmacyIdAndMedicationCatalogItemId(pharmacy.getId(), medication.getId()))
                .thenReturn(Optional.of(item));
    }

    private static InventoryItem countedInCapsules() {
        return InventoryItem.builder().unit("gélule").packUnit("boîte de 12").unitsPerPack(12)
                .packSizeSetAt(CONVERTED_AT).unitPrice(new BigDecimal("141.6667")).build();
    }

    @Test
    @DisplayName("a box handed over before the conversion is still charged the price of the box")
    void aFillRecordedInPacksKeepsThePackPrice() {
        Dispense fill = fill("1", CONVERTED_AT.minusMinutes(2));
        priced(countedInCapsules());

        assertThat(DispenseCharge.of(fill, repository)).hasValueSatisfying(
                charge -> assertThat(charge).isEqualByComparingTo("1700"));
    }

    @Test
    @DisplayName("a fill recorded after the conversion counts units")
    void aFillRecordedInUnitsIsPricedPerUnit() {
        Dispense fill = fill("12", CONVERTED_AT.plusMinutes(1));
        priced(countedInCapsules());

        assertThat(DispenseCharge.of(fill, repository)).hasValueSatisfying(
                charge -> assertThat(charge).isEqualByComparingTo("1700"));
    }

    @Test
    @DisplayName("an item never converted prices the quantity as recorded")
    void anItemNeverConvertedIsUnchanged() {
        Dispense fill = fill("2", CONVERTED_AT.minusDays(7));
        priced(InventoryItem.builder().unit("boîte de 12").unitPrice(new BigDecimal("1700")).build());

        assertThat(DispenseCharge.of(fill, repository)).hasValueSatisfying(
                charge -> assertThat(charge).isEqualByComparingTo("3400"));
    }
}

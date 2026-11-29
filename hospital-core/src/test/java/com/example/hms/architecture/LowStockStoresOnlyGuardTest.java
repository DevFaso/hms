package com.example.hms.architecture;

import com.example.hms.repository.pharmacy.InventoryItemRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.Query;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA D4182 (r81) / D4750 (r82): low stock is a matter of the hospital's own stores. The manual and list paths kept a
 * partner pharmacy out, but the scheduled sweep's query did not, and a partner's item reached the hospital's
 * pharmacist and store manager every morning. Every inventory query that reads the reorder threshold names the
 * hospital's own store type.
 */
class LowStockStoresOnlyGuardTest {

    @Test
    @DisplayName("every low-stock query of the inventory reads the hospital's own stores only")
    void everyLowStockQueryIsStoresOnly() {
        List<String> found = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        for (Method method : InventoryItemRepository.class.getDeclaredMethods()) {
            Query query = method.getAnnotation(Query.class);
            if (query == null || !query.value().contains("reorderThreshold")
                    || query.value().trim().toUpperCase(java.util.Locale.ROOT).startsWith("UPDATE")) {
                continue;
            }
            found.add(method.getName());
            if (!query.value().contains("PharmacyType.HOSPITAL_DISPENSARY")) {
                missing.add(method.getName());
            }
        }
        assertThat(found).as("the low-stock queries this guard reads")
                .contains("findLowStockIdsAcrossActiveFacilities", "findBelowReorderThreshold");
        assertThat(missing).as("low-stock queries that also read partner pharmacies").isEmpty();
    }
}

package com.example.hms.payload.dto.pharmacy;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * QA D2681 (r65 to r82): the ward store a nurse draws from. A ward store is one of the hospital's own stores kept for
 * the wards (« Pharmacie d'hospitalisation », {@code PharmacyFulfillmentMode.INPATIENT_DISPENSARY}).
 */
public final class WardStockDTO {

    private WardStockDTO() {
    }

    /** A ward store of the nurse's hospital. */
    public record WardStore(UUID id, String name) {
    }

    /** One medicine on the ward store's shelf. */
    public record WardShelfItem(UUID inventoryItemId, String medicationName, String strength, String form, String unit,
                       BigDecimal quantityOnHand, boolean controlled) {
    }

    /** What the nurse takes off the ward store, and why (for the ward, a patient, a round). */
    public record WardDrawRequest(
            @NotNull(message = "{wardStock.draw.itemRequired}") UUID inventoryItemId,
            @NotNull(message = "{wardStock.draw.quantityRequired}")
            @Positive(message = "{wardStock.draw.quantityRequired}")
            @DecimalMax(value = "10000", message = "{wardStock.draw.quantityTooLarge}") BigDecimal quantity,
            @NotBlank(message = "{wardStock.draw.reasonRequired}")
            @Size(max = 300, message = "{wardStock.draw.reasonTooLong}") String reason) {
    }

    /** One lot a draw took units from (shortest-dated first). */
    public record WardDrawnLot(String lotNumber, java.time.LocalDate expiryDate, BigDecimal quantity) {
    }

    /** The draw recorded: what was taken, from which lots, and what is left. */
    public record WardDrawResult(UUID inventoryItemId, String medicationName, String unit, BigDecimal quantity,
                             BigDecimal quantityOnHand, List<WardDrawnLot> lots) {
    }
}

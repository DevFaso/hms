package com.example.hms.payload.dto.pharmacy;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@JsonInclude(JsonInclude.Include.NON_NULL)
public class StockLotResponseDTO {

    private UUID id;
    private UUID inventoryItemId;
    private String lotNumber;
    /** QA D1163: the stock item's unit, so the fill form offers only lots of the prescribed form. */
    private String unit;
    private LocalDate expiryDate;
    private BigDecimal initialQuantity;
    private BigDecimal remainingQuantity;
    private Long stockRevision;
    private String supplier;
    private BigDecimal unitCost;
    private LocalDate receivedDate;
    private UUID receivedBy;
    private String notes;

    /**
     * Scannable identifier printed on the lot label (V138). Null on lots
     * received before the migration — printing a label backfills it.
     */
    private String barcodeValue;

    /*
     * QA D3940 (r77): what the dispensing lot picker shows of each lot's product. The picker showed the lot number
     * and the expiry, never the product or its strength, and preselected a 250 mg lot for a 500 mg order.
     * QA D4184 (r81): filled on EVERY read of a lot ({@code StockLotMapper}): the expiry report listed lots with
     * no medicine, and lot numbers repeat across medicines. Only {@code productMatch} is the dispensing read's.
     */
    /** The lot's product in the reader's language, with its strength. */
    private String productName;
    /** The product's strength as written ("500 mg"), when the catalogue states one. */
    private String strength;
    /** The product's dosage form as the catalogue records it. */
    private String form;
    /** PRESCRIBED, EQUIVALENT or SUBSTITUTE ({@code DispensedProductMatch}); a substitute needs a recorded reason. */
    private String productMatch;
    /**
     * QA D3949 (r77): whether a fill in the order's unit may come from this lot, by the fill's own rule
     * ({@code DispenseUnitForms#fits}). The dispensable-lots read's only; the panel does not compare units itself.
     */
    private Boolean unitFits;
    /**
     * R116-P5-03: the lot is counted in packs of the order's unit: SIZE_NEEDED (its pack size is set once, then it
     * is dispensed in units) or CONTROLLED (kept as received). Null for any other lot; the same read only.
     */
    private String packStanding;
    /** R116-P5-03: how many units the stock's unit says one pack holds (« plaquette de 10 comprimés »), or null. */
    private Integer unitsInPack;
    /** R116-P5-03: the fewest units a pack of this lot may be said to hold: 1 for a box of a single vial, else 2. */
    private Integer smallestPack;
    /**
     * R116-P5-03: the order is written in the pack this stock was converted from: how many units leave the shelf for
     * each pack ordered. Null for any other order; the same read only.
     */
    private Integer unitsPerOrderedPack;
    /**
     * R117-D-11: the order is written in a measured amount (« mL ») and this stock is counted in containers that
     * state it (« flacon de 100 mL »): how much of the order's measure one container holds. The fill is typed in the
     * order's measure and leaves in whole containers. Null for any other order; the same read only.
     */
    private java.math.BigDecimal orderMeasurePerContainer;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}

package com.example.hms.payload.dto.transfusion;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * The stock of one product and blood group at the acting hospital, with the state the stock alert uses: low when
 * the usable units are at or below {@link #minimumUnits}, near expiry when one of them expires within
 * {@link #expiryWarningDays} days.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class BloodStockLevelDTO {
    /** BloodProductType name. */
    private String product;
    /** AboGroup name. */
    private String abo;
    /** RhFactor name. */
    private String rh;
    /** Usable units: on hand or returned fit for use, in date, never hung. */
    private long available;
    /** Of those, the units that expire within the warning window. */
    private long expiring;
    private boolean lowStock;
    private boolean nearExpiry;
    private int minimumUnits;
    private int expiryWarningDays;
}

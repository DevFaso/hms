package com.example.hms.service.transfusion;

import com.example.hms.repository.BloodUnitRepository.StockLevel;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * The blood stock thresholds, read in one place: the hourly stock alert and the blood bank screen say « low » and
 * « expiring » for the same groups, by the same rule. A group is low when its usable units are at or below the
 * minimum, and near expiry when any usable unit expires within the warning window.
 */
@Component
public class BloodStockThresholds {

    private final int minimumUnits;
    private final int expiryWarningDays;

    public BloodStockThresholds(@Value("${hms.transfusion.stock.minimum-units:2}") int minimumUnits,
                                @Value("${hms.transfusion.stock.expiry-warning-days:7}") int expiryWarningDays) {
        this.minimumUnits = minimumUnits;
        this.expiryWarningDays = expiryWarningDays;
    }

    public int minimumUnits() {
        return minimumUnits;
    }

    public int expiryWarningDays() {
        return expiryWarningDays;
    }

    public boolean low(StockLevel level) {
        return level.getAvailable() <= minimumUnits;
    }

    public boolean nearExpiry(StockLevel level) {
        return level.getExpiring() > 0;
    }

    /** Low, near expiry, or both: the group has an alert open. */
    public boolean atRisk(StockLevel level) {
        return low(level) || nearExpiry(level);
    }
}

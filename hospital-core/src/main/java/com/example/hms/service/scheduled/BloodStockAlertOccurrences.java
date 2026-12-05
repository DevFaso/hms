package com.example.hms.service.scheduled;

import com.example.hms.repository.BloodUnitRepository.StockLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class BloodStockAlertOccurrences {
    private final JdbcTemplate jdbc;

    /** The occurrence now filed for the cohort, or {@code null}; read before {@link #observe} can rotate it. */
    public UUID current(StockLevel group) {
        var found = jdbc.queryForList("""
            SELECT occurrence_id FROM clinical.blood_stock_alert_occurrences
            WHERE hospital_id = ? AND product = ? AND abo = ? AND rh = ?
            """, UUID.class, group.getHospitalId(), group.getProduct(), group.getAbo(), group.getRh());
        return found.isEmpty() ? null : found.get(0);
    }

    /**
     * Clear the occurrence of a cohort that has recovered and return its id, so the open alerts it filed can be
     * withdrawn; {@code null} when the cohort is still at risk or never had one.
     */
    public UUID recover(StockLevel group, int minimum) {
        if (group.getAvailable() <= minimum || group.getExpiring() > 0) {
            return null;
        }
        var cleared = jdbc.queryForList("""
            DELETE FROM clinical.blood_stock_alert_occurrences
            WHERE hospital_id = ? AND product = ? AND abo = ? AND rh = ?
            RETURNING occurrence_id
            """, UUID.class, group.getHospitalId(), group.getProduct(), group.getAbo(), group.getRh());
        return cleared.isEmpty() ? null : cleared.get(0);
    }

    /** Return the active occurrence, or {@code null} when the cohort is not at risk (see {@link #recover}). */
    public UUID observe(StockLevel group, int minimum) {
        boolean low = group.getAvailable() <= minimum;
        boolean expiring = group.getExpiring() > 0;
        if (!low && !expiring) {
            return null;
        }
        // A newly active risk needs a fresh notice even if the other risk never cleared.
        return jdbc.queryForObject("""
            INSERT INTO clinical.blood_stock_alert_occurrences AS current
                (hospital_id, product, abo, rh, low_stock, near_expiry)
            VALUES (?, ?, ?, ?, ?, ?)
            ON CONFLICT (hospital_id, product, abo, rh) DO UPDATE SET
                occurrence_id = CASE WHEN (excluded.low_stock AND NOT current.low_stock)
                                       OR (excluded.near_expiry AND NOT current.near_expiry)
                                     THEN excluded.occurrence_id ELSE current.occurrence_id END,
                low_stock = excluded.low_stock, near_expiry = excluded.near_expiry
            RETURNING occurrence_id
            """, UUID.class, group.getHospitalId(), group.getProduct(), group.getAbo(), group.getRh(), low, expiring);
    }
}

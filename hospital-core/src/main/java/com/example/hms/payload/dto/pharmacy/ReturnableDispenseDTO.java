package com.example.hms.payload.dto.pharmacy;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * QA D932: a fill that stock can be returned against - completed or partial,
 * taken from the chosen lot (or, for an item not kept in lots, from the
 * item's pharmacy), with something left that has not come back yet. The
 * return form books the return against {@code dispenseId}.
 */
public record ReturnableDispenseDTO(
        UUID dispenseId,
        UUID prescriptionId,
        String patientName,
        String medicationName,
        LocalDateTime dispensedAt,
        BigDecimal quantityDispensed,
        BigDecimal returnableQuantity,
        String unit,
        String lotNumber,
        /** QA D3409 (r70): the fill's lot, so the form takes it when the fill is chosen first. */
        UUID stockLotId,
        /**
         * Owner decision 2026-12-05: true when the fill is of an inpatient order from the hospital's own store, so a
         * pharmacist may sign off that it never left the establishment. Any other return is quarantined.
         */
        boolean closedCircuitEligible) {
}

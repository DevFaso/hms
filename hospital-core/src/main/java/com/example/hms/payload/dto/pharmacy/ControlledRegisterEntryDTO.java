package com.example.hms.payload.dto.pharmacy;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * QA D967: one line of the controlled-drug register - a movement of a
 * controlled item's stock as the ledger recorded it, with the running balance
 * of that drug after it. Patient and prescriber are filled for a dispense and
 * for a return booked against one; the witness wherever one was recorded.
 */
public record ControlledRegisterEntryDTO(
        UUID transactionId,
        LocalDateTime occurredAt,
        String movementType,
        /** Signed: what came in is positive, what went out negative. */
        BigDecimal quantity,
        String lotNumber,
        String unitSnapshot,
        BigDecimal balanceAfter,
        String patientName,
        String prescriberName,
        String recordedBy,
        String witnessedBy,
        /** In the reader language; times on the hospital wall clock (QA D1084). */
        String reason,
        /** QA D1084: for a return booked against a fill, its lot, so the screen words it itself. */
        String reasonFillLot,
        /** QA D1084: and the minute the fill was given (server time), shown on the reader clock. */
        LocalDateTime reasonFillAt,
        /** QA D3415 (r70): what the row did to the quarantine (signed), null when nothing. */
        BigDecimal quarantineQuantity,
        /** QA D3415: the drug's quarantine after the row, null when the row did not move it. */
        BigDecimal quarantineAfter) {
}

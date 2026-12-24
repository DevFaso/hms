package com.example.hms.payload.dto.discharge;

import java.time.LocalDateTime;

/**
 * QA R117: an urgent alert of the patient that nobody has acknowledged, as the discharge screen lists it.
 *
 * @param key      names the alert as it reads now: sent back to confirm it, and another one once a worse reading
 *                 replaces what the alert says
 * @param label    the kind of alert, in the reader's language
 * @param message  the alert's own sentence, in the reader's language
 * @param raisedAt when it was raised
 */
public record DischargeOpenAlertDTO(String key, String label, String message, LocalDateTime raisedAt) {
}

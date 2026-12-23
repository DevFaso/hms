package com.example.hms.payload.dto.discharge;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * QA R117: an urgent alert of the patient that nobody has acknowledged, as the discharge screen lists it.
 *
 * @param label    the kind of alert, in the reader's language
 * @param message  the alert's own sentence, in the reader's language
 * @param raisedAt when it was raised
 */
public record DischargeOpenAlertDTO(UUID id, String label, String message, LocalDateTime raisedAt) {
}

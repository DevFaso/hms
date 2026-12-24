package com.example.hms.payload.dto.transfusion;

import com.example.hms.enums.TransfusionReactionSeverity;
import com.example.hms.enums.TransfusionReactionType;

import java.time.LocalDateTime;

/**
 * QA R117: an earlier transfusion reaction of the patient, as the blood request, the issue and the bedside show it.
 *
 * @param hospitalName the other hospital that holds the record; null for a reaction of the acting hospital
 */
public record PreviousReactionDTO(TransfusionReactionType type, TransfusionReactionSeverity severity,
                                  LocalDateTime onsetAt, String hospitalName) {
}

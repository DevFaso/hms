package com.example.hms.payload.dto;

import com.example.hms.enums.EncounterStatus;
import com.example.hms.enums.EncounterType;
import java.time.LocalDateTime;
import java.util.UUID;

/** Administrative visit metadata only; never a clinical chart or note. */
public record FrontDeskVisitDTO(UUID id, LocalDateTime occurredAt, EncounterType encounterType,
                                EncounterStatus status, String departmentName) { }

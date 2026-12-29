package com.example.hms.payload.dto.clinical.labor;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/** One alert of the labour board: a partograph alert that still stands, with the observation that raised it. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class LabourBoardAlertResponse {

    private String type;
    private String severity;
    private String code;
    /** The alert's sentence, rendered as the partograph renders it. */
    private String message;
    /** The observation time of the partograph entry that raised it. */
    private LocalDateTime observedAt;
}

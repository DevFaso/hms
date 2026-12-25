package com.example.hms.payload.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class LabQcEventResponseDTO {

    private UUID id;
    private UUID hospitalId;
    private String analyzerId;
    private UUID testDefinitionId;
    private String testDefinitionName;
    private String qcLevel;
    private BigDecimal measuredValue;
    private BigDecimal expectedValue;
    private boolean passed;
    private LocalDateTime recordedAt;
    private UUID recordedById;
    private String notes;
    private LocalDateTime createdAt;
    /** r63 D2304: the control lot, the operator's name and the target the run was judged against. */
    private String lotNumber;
    private String recordedByDisplay;
    private BigDecimal targetMean;
    private BigDecimal targetSd;
    /** WITHIN_2SD, OUTSIDE_2SD, OUTSIDE_3SD; null when no target was set. */
    private String sdFlag;
    /** (measured - target mean) / target SD, null when no target was set. */
    private Double zScore;
    /**
     * The Westgard rule the control broke: 1_3S, 2_2S, R_4S, 4_1S (the run is rejected by rule) or 1_2S (a
     * warning); null when it broke none.
     */
    private String westgardRule;
    /** True when {@link #westgardRule} is a rejection rule, false for the warning and for no rule. */
    private boolean rejectedByRule;
    /**
     * QA r117: false when no target was set for the test and level: the run could not be judged, it is neither
     * accepted nor rejected ({@link #passed} is false) and it is not a conforming control for result release.
     */
    private boolean evaluable;
    /** QA r117: the lot the target was set for, and whether the control's lot differs from it (a warning). */
    private String targetLotNumber;
    private boolean lotMismatch;
}

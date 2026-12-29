package com.example.hms.payload.dto.clinical.labor;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * One woman in labour on the labour board: who she is, since when, what was last charted on her partograph (each
 * value with the time it was observed, because one entry rarely charts everything) and the alerts that still stand.
 *
 * <p>A row whose chart is restricted for the caller carries who and since when only, and {@link #chartRestricted}.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class LabourBoardRowResponse {

    private UUID episodeId;
    private UUID patientId;
    /** The name the maternity labour list shows. */
    private String patientName;
    private UUID hospitalId;
    /** The safeguarding age (years) when she was under it at admission, as on her labour card; null otherwise. */
    private Integer minorSafeguardingUnderYears;

    private LocalDateTime admittedAt;
    private Integer gestationalAgeWeeks;
    private Integer gravida;
    private Integer para;

    private long entryCount;
    /** The newest partograph observation, whatever it charted; null while nothing was charted. */
    private LocalDateTime latestObservationAt;

    private Integer fetalHeartRateBpm;
    private LocalDateTime fetalHeartRateAt;
    private Integer cervicalDilationCm;
    private LocalDateTime cervicalDilationAt;
    private Integer contractionsPerTenMinutes;
    private LocalDateTime contractionsAt;
    /** The pair as one entry charted it: a pressure of the pair it did not measure stays null. */
    private Integer systolicBpMmHg;
    private Integer diastolicBpMmHg;
    private LocalDateTime bloodPressureAt;
    private Integer pulseBpm;
    private LocalDateTime pulseAt;
    private Double temperatureCelsius;
    private LocalDateTime temperatureAt;

    /** The alerts that still stand, most severe first. */
    private List<LabourBoardAlertResponse> alerts;
    /** The most severe standing alert's level (URGENT, CAUTION, INFO); null with none. */
    private String highestSeverity;

    /** Her chart is restricted for this caller: nothing clinical is on the row. */
    private boolean chartRestricted;
}

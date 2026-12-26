package com.example.hms.payload.dto.transfusion;

import com.example.hms.enums.TransfusionAdministrationStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TransfusionAdministrationResponseDTO {

    private UUID id;
    /** Running when a recorded death was disputed: not stopped, waiting for the treating clinician's assessment. */
    private boolean assessmentDue;
    private UUID requestId;
    private UUID bloodUnitId;
    private String unitNumber;
    private UUID patientId;
    private String patientName;
    private TransfusionAdministrationStatus status;
    private LocalDateTime startedAt;
    private LocalDateTime completedAt;
    private Integer volumeTransfusedMl;
    private String administeredByName;
    private String verifiedByName;
    private String verificationMethod;
    /** QA D4141: when the second checker confirmed with their own factor, and which one (TOTP, PASSWORD). */
    private java.time.LocalDateTime verifierConfirmedAt;
    private String verifierConfirmationMethod;
    /** QA r117: the unit's recorded volume, the most « volume transfusé » can be; null when none was recorded. */
    private Integer unitVolumeMl;
    /** QA r117: the vital signs taken before the start; {@link #baselineVitalsMissing} when there is none. */
    private java.math.BigDecimal baselineTemperatureCelsius;
    private Integer baselineHeartRateBpm;
    private Integer baselineSystolicBpMmHg;
    private Integer baselineDiastolicBpMmHg;
    private Integer baselineRespiratoryRateBpm;
    private Integer baselineSpo2Percent;
    private boolean baselineVitalsMissing;
    private String stopReason;
    private String notes;
    private List<TransfusionReactionResponseDTO> reactions;
    /**
     * The crossmatch result on file for this bag, null when none: an emergency bag goes out with
     * none, and the result can come back while it is running. Nothing here stops the bag.
     */
    private CrossmatchResponseDTO crossmatch;
}

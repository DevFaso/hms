package com.example.hms.payload.dto.transfusion;

import com.example.hms.payload.dto.VitalSignLimits;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.UUID;

/**
 * Hanging a unit at the bedside.
 *
 * <p>The administering staff member is the authenticated caller. The VERIFIER
 * is named explicitly because a transfusion requires an independent second
 * bedside check, and the service refuses the two being the same person.
 *
 * <p>QA D4141: naming the verifier is not the check. The verifier is of the bedside team of the
 * hospital and confirms with their own factor ({@link #verifierSecret}).
 */
@com.example.hms.payload.dto.OneOf(fields = {"verifiedByStaffId", "verifiedByUserId"},
    message = "{transfusion.administration.verifierRequired}")
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TransfusionAdministrationRequestDTO {

    @NotNull
    private UUID requestId;

    @NotNull
    private UUID bloodUnitId;

    /** The second checker by staff record, or by user: one of the two is required (the service refuses neither). */
    private UUID verifiedByStaffId;

    /** QA CX-008: the portal's picker lists colleagues by user; nobody knows a staff id by heart. */
    private UUID verifiedByUserId;

    /**
     * QA D4141: typed by the second checker themselves: the current code of their authenticator (or a backup
     * code) when they have one, else their password. Checked on this call and dropped: never stored, never
     * logged ({@code toString} leaves it out).
     */
    @lombok.ToString.Exclude
    @Size(max = 256)
    private String verifierSecret;

    /**
     * QA r117: how the patient's identity was checked at the bedside, chosen by the person hanging the unit
     * (never prefilled): one of {@link #IDENTITY_METHODS}. Required, with {@link #identityConfirmed}.
     */
    @NotBlank
    @Size(max = 60)
    private String verificationMethod;

    /** QA r117: the person hanging the unit states that patient and unit were compared at the bedside. */
    private Boolean identityConfirmed;

    /**
     * QA r117: the vital signs taken before the unit is started. Optional: a missing set is recorded as missing
     * and shown on the transfusion, it never refuses the start (warned and escalated, never blocking). A value
     * typed is held to the plausibility bounds every vitals form uses ({@link VitalSignLimits}).
     */
    @DecimalMin(value = VitalSignLimits.TEMPERATURE_MIN_C, message = "{vitals.temperature.range}")
    @DecimalMax(value = VitalSignLimits.TEMPERATURE_MAX_C, message = "{vitals.temperature.range}")
    @jakarta.validation.constraints.Digits(integer = 3, fraction = 1, message = "{vitals.temperature.precision}")
    private java.math.BigDecimal baselineTemperatureCelsius;

    @Min(VitalSignLimits.HEART_RATE_MIN)
    @Max(VitalSignLimits.HEART_RATE_MAX)
    private Integer baselineHeartRateBpm;

    @Min(VitalSignLimits.SYSTOLIC_MIN)
    @Max(VitalSignLimits.SYSTOLIC_MAX)
    private Integer baselineSystolicBpMmHg;

    @Min(VitalSignLimits.DIASTOLIC_MIN)
    @Max(VitalSignLimits.DIASTOLIC_MAX)
    private Integer baselineDiastolicBpMmHg;

    @Min(VitalSignLimits.RESPIRATORY_RATE_MIN)
    @Max(VitalSignLimits.RESPIRATORY_RATE_MAX)
    private Integer baselineRespiratoryRateBpm;

    @Min(VitalSignLimits.SPO2_MIN)
    @Max(VitalSignLimits.SPO2_MAX)
    private Integer baselineSpo2Percent;

    @com.example.hms.validation.ReportedOn("baselineDiastolicBpMmHg")
    @jakarta.validation.constraints.AssertTrue(message = "{vitals.bloodPressure.invalid}")
    @com.fasterxml.jackson.annotation.JsonIgnore
    public boolean isBloodPressureOrdered() {
        return VitalSignLimits.bloodPressureOrdered(baselineSystolicBpMmHg, baselineDiastolicBpMmHg);
    }

    /** The bedside identity checks a hang can declare. */
    public static final java.util.Set<String> IDENTITY_METHODS =
        java.util.Set.of("WRISTBAND_SCAN", "WRISTBAND_READ", "STATED_IDENTITY");

    @Size(max = 1000)
    private String notes;
}

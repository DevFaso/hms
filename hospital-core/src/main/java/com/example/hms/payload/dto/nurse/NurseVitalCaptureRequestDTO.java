package com.example.hms.payload.dto.nurse;

import jakarta.validation.constraints.AssertTrue;
import com.fasterxml.jackson.annotation.JsonIgnore;

import com.example.hms.payload.dto.VitalSignLimits;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * Request body for POST /nurse/patients/{patientId}/vitals — inline vital sign capture.
 * Every reading is bounded by {@link VitalSignLimits}: an impossible value is a
 * 400, never a row in the chart.
 */
@Getter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class NurseVitalCaptureRequestDTO {

    @DecimalMin(value = VitalSignLimits.TEMPERATURE_MIN_C, message = "{vitals.temperature.range}")
    @DecimalMax(value = VitalSignLimits.TEMPERATURE_MAX_C, message = "{vitals.temperature.range}")
    private Double temperatureCelsius;

    @Min(value = VitalSignLimits.HEART_RATE_MIN, message = "{vitals.heartRate.range}")
    @Max(value = VitalSignLimits.HEART_RATE_MAX, message = "{vitals.heartRate.range}")
    private Integer heartRateBpm;

    @Min(value = VitalSignLimits.RESPIRATORY_RATE_MIN, message = "{vitals.respiratoryRate.range}")
    @Max(value = VitalSignLimits.RESPIRATORY_RATE_MAX, message = "{vitals.respiratoryRate.range}")
    private Integer respiratoryRateBpm;

    @Min(value = VitalSignLimits.SYSTOLIC_MIN, message = "{vitals.systolic.range}")
    @Max(value = VitalSignLimits.SYSTOLIC_MAX, message = "{vitals.systolic.range}")
    private Integer systolicBpMmHg;

    @Min(value = VitalSignLimits.DIASTOLIC_MIN, message = "{vitals.diastolic.range}")
    @Max(value = VitalSignLimits.DIASTOLIC_MAX, message = "{vitals.diastolic.range}")
    private Integer diastolicBpMmHg;

    @Min(value = VitalSignLimits.SPO2_MIN, message = "{vitals.spo2.range}")
    @Max(value = VitalSignLimits.SPO2_MAX, message = "{vitals.spo2.range}")
    private Integer spo2Percent;

    @Min(value = VitalSignLimits.GLUCOSE_MIN, message = "{vitals.glucose.range}")
    @Max(value = VitalSignLimits.GLUCOSE_MAX, message = "{vitals.glucose.range}")
    private Integer bloodGlucoseMgDl;

    @DecimalMin(value = VitalSignLimits.WEIGHT_MIN_KG, message = "{vitals.weight.range}")
    @DecimalMax(value = VitalSignLimits.WEIGHT_MAX_KG, message = "{vitals.weight.range}")
    private Double weightKg;

    @DecimalMin(value = VitalSignLimits.HEIGHT_MIN_CM, message = "{vitals.height.range}")
    @DecimalMax(value = VitalSignLimits.HEIGHT_MAX_CM, message = "{vitals.height.range}")
    private Double heightCm;

    @DecimalMin(value = VitalSignLimits.HEAD_CIRCUMFERENCE_MIN_CM, message = "{vitals.headCircumference.range}")
    @DecimalMax(value = VitalSignLimits.HEAD_CIRCUMFERENCE_MAX_CM, message = "{vitals.headCircumference.range}")
    private Double headCircumferenceCm;

    /** Supplemental oxygen at measurement time — NEWS2 parameter (P3 #25b). */
    private Boolean onOxygen;

    /** ACVPU consciousness assessment — NEWS2 parameter (P3 #25b). */
    private com.example.hms.enums.ConsciousnessLevel consciousnessLevel;

    @Size(max = 1000)
    private String notes;

    /** QA D1045: the 0-10 pain score of a ward reassessment, charted like the triage one. */
    @Min(value = 0, message = "{vitals.painScale.range}")
    @Max(value = 10, message = "{vitals.painScale.range}")
    private Integer painScale;

    /**
     * r54 (provisional): the signs of acute organ damage the recorder ticked next to the blood pressure.
     * Optional; one sign turns an adult's severe-range warning URGENT. Never required to save.
     */
    private java.util.List<com.example.hms.enums.OrganDamageSymptom> organDamageSymptoms;

    /**
     * Policy 2026-11-20 (provisional): the additional concerns of the maternal early warning score
     * (staff or family concern, added therapy, more pain, bleeding, less urine, less responsive).
     * Optional; read only for a pregnant or postpartum woman, where they raise the level of concern.
     */
    private java.util.List<com.example.hms.enums.MaternalConcern> maternalConcerns;

    /**
     * Offline capture: the identifier the device gave this set. Sending the same set again (a lost
     * answer, a retry after the connection returned) answers with the stored set and writes nothing.
     */
    private java.util.UUID clientRequestId;

    /**
     * Offline capture: how long ago the set was measured, in seconds, by the device's own count at
     * the moment it sends. An age, not a time of day, so a device whose clock is wrong still dates
     * the set correctly. Absent or zero: measured now.
     */
    @Min(value = 0, message = "{nurse.vitals.capturedAge.range}")
    private Long capturedSecondsAgo;

    /**
     * The oldest set a device may still send as a new one: seven days. Checked by the service after
     * it has looked for a set already stored under the same identifier, so a set that was stored in
     * time and whose answer was lost is still answered, however late the device asks again.
     */
    public static final long MAX_CAPTURED_SECONDS_AGO = 7L * 24 * 60 * 60;

    /**
     * Offline capture: the device saw its clock change between the measure and the sending, so the
     * age above cannot be trusted. The set is stored with that mark and moves no visit forward.
     */
    private Boolean timeUncertain;

    /**
     * Offline capture: the account that entered a set a device kept. Sent with the set so that it
     * is only ever stored in that account's name: a device whose session changed while the set
     * waited is refused, and the set stays where it is for the account that entered it.
     */
    private java.util.UUID capturedByUserId;

    @com.example.hms.validation.ReportedOn("diastolicBpMmHg")
    @AssertTrue(message = "{vitals.bloodPressure.invalid}")
    @JsonIgnore
    public boolean isBloodPressureOrdered() {
        return VitalSignLimits.bloodPressureOrdered(systolicBpMmHg, diastolicBpMmHg);
    }

    /** D111: a submission with no measurement at all is not a reading. */
    @com.example.hms.validation.ReportedOn("temperatureCelsius")
    @AssertTrue(message = "{vitals.empty}")
    @JsonIgnore
    public boolean isAnyMeasurementPresent() {
        return temperatureCelsius != null
            || heartRateBpm != null
            || respiratoryRateBpm != null
            || systolicBpMmHg != null
            || diastolicBpMmHg != null
            || spo2Percent != null
            || bloodGlucoseMgDl != null
            || weightKg != null
            || heightCm != null
            || headCircumferenceCm != null;
    }
}

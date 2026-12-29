package com.example.hms.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.FetchType;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

import java.time.LocalDateTime;

/**
 * Persists individual vital sign capture events for a patient. Each record represents a single
 * measurement bundle (heart rate, blood pressure, etc.) entered by clinical staff or an automated source.
 */
@Entity
@Table(
    name = "patient_vital_signs",
    schema = "clinical",
    indexes = {
        @Index(name = "idx_patient_vitals_patient", columnList = "patient_id"),
        @Index(name = "idx_patient_vitals_recorded_at", columnList = "recorded_at"),
        @Index(name = "idx_patient_vitals_registration", columnList = "registration_id")
    }
)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@EqualsAndHashCode(callSuper = true, onlyExplicitlyIncluded = true)
@ToString(exclude = {"patient", "registration", "hospital", "recordedByStaff", "recordedByAssignment"})
public class PatientVitalSign extends BaseEntity {

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "patient_id", nullable = false,
        foreignKey = @ForeignKey(name = "fk_patient_vitals_patient"))
    private Patient patient;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "registration_id",
        foreignKey = @ForeignKey(name = "fk_patient_vitals_registration"))
    private PatientHospitalRegistration registration;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "hospital_id",
        foreignKey = @ForeignKey(name = "fk_patient_vitals_hospital"))
    private Hospital hospital;

    @Column(name = "recorded_at", nullable = false)
    private LocalDateTime recordedAt;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "recorded_by_staff_id",
        foreignKey = @ForeignKey(name = "fk_patient_vitals_staff"))
    private Staff recordedByStaff;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "recorded_by_assignment_id",
        foreignKey = @ForeignKey(name = "fk_patient_vitals_assignment"))
    private UserRoleHospitalAssignment recordedByAssignment;

    @Size(max = 40)
    @Column(name = "source", length = 40)
    private String source;

    /**
     * The identifier the capturing device gave this set (offline capture, V819); null for a set sent
     * without one. Unique when present, so a set sent twice is stored once.
     */
    @Column(name = "client_request_id")
    private java.util.UUID clientRequestId;

    /**
     * Offline capture: the device could not vouch for the time of the measure (its clock changed
     * between the measure and the sending). {@code recordedAt} is then the best estimate; the set
     * moved no visit forward, and whoever is told of it is told that its time is uncertain.
     */
    @Builder.Default
    @Column(name = "time_uncertain", nullable = false)
    private boolean timeUncertain = false;

    @Column(name = "temperature_celsius")
    private Double temperatureCelsius;

    @Column(name = "heart_rate_bpm")
    private Integer heartRateBpm;

    @Column(name = "respiratory_rate_bpm")
    private Integer respiratoryRateBpm;

    @Column(name = "systolic_bp_mm_hg")
    private Integer systolicBpMmHg;

    @Column(name = "diastolic_bp_mm_hg")
    private Integer diastolicBpMmHg;

    @Column(name = "spo2_percent")
    private Integer spo2Percent;

    @Column(name = "blood_glucose_mg_dl")
    private Integer bloodGlucoseMgDl;

    @Column(name = "weight_kg")
    private Double weightKg;

    @Column(name = "height_cm")
    private Double heightCm;

    @Column(name = "head_circumference_cm")
    private Double headCircumferenceCm;

    /** Supplemental oxygen at measurement time — a NEWS2 parameter (P3 #25b). */
    @Column(name = "on_oxygen")
    private Boolean onOxygen;

    /** ACVPU consciousness assessment — a NEWS2 parameter (P3 #25b). */
    @jakarta.persistence.Enumerated(jakarta.persistence.EnumType.STRING)
    @Column(name = "consciousness_level", length = 20)
    private com.example.hms.enums.ConsciousnessLevel consciousnessLevel;

    @Size(max = 40)
    @Column(name = "body_position", length = 40)
    private String bodyPosition;

    @Size(max = 1000)
    @Column(name = "notes", length = 1000)
    private String notes;

    /** QA D1169 (V257): the 0-10 pain score, a number rendered in the reader's language when read. */
    @Column(name = "pain_score")
    private Integer painScore;

    /** QA D1169 (V257): the antenatal fundal height in cm, charted with the triage vitals. */
    @Column(name = "fundal_height_cm")
    private Integer fundalHeightCm;

    /**
     * r54 (V299, provisional): the signs of acute organ damage ticked with this blood pressure, as
     * {@link com.example.hms.enums.OrganDamageSymptom} names, comma-separated; null for none.
     */
    @Column(name = "organ_damage_symptoms", length = 200)
    private String organDamageSymptoms;

    /**
     * Policy 2026-11-20 (V348, provisional): the additional concerns of the national maternal early
     * warning score ticked with this set, as {@link com.example.hms.enums.MaternalConcern} names,
     * comma-separated; null for none. They raise the level of concern; they are never points.
     */
    @Column(name = "maternal_concerns", length = 200)
    private String maternalConcerns;

    /**
     * Policy 2026-11-20 (V348, provisional): the maternal early-warning level this reading paged at
     * (LOW_MEDIUM, MEDIUM, HIGH) and when; null when it paged nobody. Read only for the page cool-down:
     * one page per woman and per level in 30 minutes. Never shown, never a score (the score is computed).
     */
    @Column(name = "mews_paged_tier", length = 20)
    private String mewsPagedTier;

    @Column(name = "mews_paged_at")
    private LocalDateTime mewsPagedAt;

    @Builder.Default
    @Column(name = "clinically_significant", nullable = false)
    private boolean clinicallySignificant = false;

    @PrePersist
    @PreUpdate
    private void normalize() {
        if (recordedAt == null) {
            recordedAt = LocalDateTime.now();
        }
        if (source != null) {
            source = source.trim();
        }
        if (bodyPosition != null) {
            bodyPosition = bodyPosition.trim();
        }
        if (notes != null) {
            notes = notes.trim();
        }
    }
}

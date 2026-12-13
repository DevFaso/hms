package com.example.hms.model;

import com.example.hms.enums.FiveRightsStatus;
import com.example.hms.enums.MedicationAdministrationStatus;
import io.hypersistence.utils.hibernate.type.json.JsonBinaryType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;
import org.hibernate.annotations.Type;

import java.time.LocalDateTime;

/**
 * Tracks a single medication administration event linked to a {@link Prescription}.
 * Created when a nurse administers, holds, refuses, or misses a scheduled medication dose.
 */
@Entity
@Table(
    name = "medication_administration_records",
    schema = "clinical",
    indexes = {
        @Index(name = "idx_mar_prescription", columnList = "prescription_id"),
        @Index(name = "idx_mar_patient", columnList = "patient_id"),
        @Index(name = "idx_mar_hospital", columnList = "hospital_id"),
        @Index(name = "idx_mar_nurse", columnList = "administered_by_staff_id"),
        @Index(name = "idx_mar_scheduled", columnList = "scheduled_time"),
        @Index(name = "idx_mar_status", columnList = "status")
    }
)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@EqualsAndHashCode(callSuper = true, onlyExplicitlyIncluded = true)
@ToString(exclude = {"prescription", "patient", "hospital", "administeredByStaff", "witnessUser"})
public class MedicationAdministrationRecord extends BaseEntity {

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "prescription_id", nullable = false,
        foreignKey = @ForeignKey(name = "fk_mar_prescription"))
    private Prescription prescription;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "patient_id", nullable = false,
        foreignKey = @ForeignKey(name = "fk_mar_patient"))
    private Patient patient;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "hospital_id", nullable = false,
        foreignKey = @ForeignKey(name = "fk_mar_hospital"))
    private Hospital hospital;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "administered_by_staff_id",
        foreignKey = @ForeignKey(name = "fk_mar_staff"))
    private Staff administeredByStaff;

    /** Denormalized medication name for quick display without joining Prescription. */
    @NotBlank
    @Size(max = 255)
    @Column(name = "medication_name", nullable = false, length = 255)
    private String medicationName;

    @Size(max = 100)
    @Column(name = "dose", length = 100)
    private String dose;

    @Size(max = 80)
    @Column(name = "route", length = 80)
    private String route;

    /** When this dose was originally scheduled. */
    @NotNull
    @Column(name = "scheduled_time", nullable = false)
    private LocalDateTime scheduledTime;

    /** When the action actually occurred (null if still PENDING). */
    @Column(name = "administered_at")
    private LocalDateTime administeredAt;

    @NotNull
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    @Builder.Default
    private MedicationAdministrationStatus status = MedicationAdministrationStatus.PENDING;

    /** Reason required when status is HELD or REFUSED. */
    @Size(max = 1024)
    @Column(name = "reason", length = 1024)
    private String reason;

    /** Free-text note from the nurse. */
    @Size(max = 2000)
    @Column(name = "notes", length = 2000)
    private String notes;

    /* ── Bedside five-rights barcode-scan loop (P1 #8) ──────────────────── */

    /** Raw value scanned from the patient's wristband (typically the patient UUID). */
    @Size(max = 255)
    @Column(name = "patient_scan_value", length = 255)
    private String patientScanValue;

    /** Raw value scanned from the medication label (formulary code, RxNorm, or name). */
    @Size(max = 255)
    @Column(name = "medication_scan_value", length = 255)
    private String medicationScanValue;

    /** Dose entered or scanned at the bedside (e.g. "500 mg"). */
    @Size(max = 100)
    @Column(name = "dose_scan_value", length = 100)
    private String doseScanValue;

    /**
     * Route entered or scanned at the bedside. Persisted separately from the
     * order's prescribed route on this record so the ROUTE right can be
     * re-evaluated honestly at administer time and a route mismatch is
     * captured in audit even when the nurse later overrides.
     */
    @Size(max = 80)
    @Column(name = "route_scan_value", length = 80)
    private String routeScanValue;

    /** When the bedside verification finished (verified or overridden). */
    @Column(name = "scan_verified_at")
    private LocalDateTime scanVerifiedAt;

    /** Outcome of the bedside five-rights check; null until first verification. */
    @Enumerated(EnumType.STRING)
    @Column(name = "five_rights_status", length = 20)
    private FiveRightsStatus fiveRightsStatus;

    /**
     * JSON array of {@link com.example.hms.enums.FiveRightsCheck} names that the
     * nurse overrode (i.e. proceeded despite a failed match). Null when the
     * status is {@link FiveRightsStatus#VERIFIED} or before any scan.
     */
    @Type(JsonBinaryType.class)
    @Column(name = "five_rights_overrides", columnDefinition = "JSONB")
    private String fiveRightsOverrides;

    /** Reason supplied by the nurse when overriding any failed right. */
    @Size(max = 1024)
    @Column(name = "override_reason", length = 1024)
    private String overrideReason;

    /**
     * QA D922 (decision 2026-10-28): the second clinician of the same
     * hospital who witnessed a controlled drug being given (V245). Null for
     * any other dose.
     */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "witness_user_id",
        foreignKey = @ForeignKey(name = "fk_mar_witness"))
    private User witnessUser;

    /**
     * QA R97-28 (V652): for a controlled dose, the quantity drawn for it, in the unit the pharmacy handed
     * over (ampoules, tablets). Null when the nurse stated none, and for any other dose.
     */
    @Column(name = "quantity_drawn", precision = 12, scale = 2)
    private java.math.BigDecimal quantityDrawn;

    /**
     * QA R97-28 (V652): the part of {@link #quantityDrawn} that was discarded, in the same unit. The dose
     * is the difference, so given + discarded = drawn. Null when nothing was stated.
     */
    @Column(name = "waste_quantity", precision = 12, scale = 2)
    private java.math.BigDecimal wasteQuantity;
}

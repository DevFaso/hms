package com.example.hms.model;

import com.example.hms.enums.SensitivityCategory;
import com.example.hms.enums.AcuityLevel;
import com.example.hms.enums.AdmissionStatus;
import com.example.hms.enums.AdmissionType;
import com.example.hms.exception.ConflictException;
import com.example.hms.enums.DischargeDisposition;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.JoinTable;
import jakarta.persistence.ManyToMany;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.Type;
import org.hibernate.annotations.UpdateTimestamp;
import io.hypersistence.utils.hibernate.type.json.JsonBinaryType;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Hospital Admission entity tracking inpatient admissions
 */
@Entity
@org.hibernate.annotations.DynamicUpdate
@Table(name = "admissions", indexes = {
    @Index(name = "idx_admission_patient", columnList = "patient_id"),
    @Index(name = "idx_admission_hospital", columnList = "hospital_id"),
    @Index(name = "idx_admission_status", columnList = "status"),
    @Index(name = "idx_admission_date", columnList = "admission_date_time"),
    @Index(name = "idx_admission_provider", columnList = "admitting_provider_id")
})
@Data
@NoArgsConstructor
@AllArgsConstructor
public class Admission {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    /**
     * Patient being admitted
     */
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "patient_id", nullable = false)
    private Patient patient;

    /**
     * Hospital where patient is admitted
     */
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "hospital_id", nullable = false)
    private Hospital hospital;

    /**
     * Primary admitting provider (doctor)
     */
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "admitting_provider_id", nullable = false)
    private Staff admittingProvider;

    /**
     * Department/ward where patient is admitted
     */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "department_id")
    private Department department;

    /**
     * Room/bed assignment (optional)
     */
    @Column(length = 50)
    private String roomBed;

    /**
     * Structured bed reference (optional, links to hospital.beds)
     */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "bed_id")
    private Bed bed;

    /**
     * Type of admission
     */
    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private AdmissionType admissionType;

    /**
     * Current status of admission
     */
    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private AdmissionStatus status = AdmissionStatus.PENDING;

    /**
     * Patient acuity level (severity)
     */
    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private AcuityLevel acuityLevel;

    /**
     * Date and time of admission
     */
    @Column(nullable = false)
    private LocalDateTime admissionDateTime;

    /**
     * Expected discharge date (if known)
     */
    private LocalDateTime expectedDischargeDateTime;

    /**
     * Actual discharge date and time
     */
    private LocalDateTime actualDischargeDateTime;

    /** QA D1381 (round 32): why the admission was cancelled (V260); required by the cancel. */
    @Column(name = "cancellation_reason", length = 1000)
    private String cancellationReason;

    /** QA D1381: when the admission was cancelled (server time). */
    @Column(name = "cancelled_at")
    private LocalDateTime cancelledAt;

    /** QA D1381: the user who cancelled the admission. */
    @Column(name = "cancelled_by_user_id")
    private UUID cancelledByUserId;

    /**
     * Chief complaint/reason for admission
     */
    @Column(nullable = false, length = 500)
    private String chiefComplaint;

    /**
     * Primary diagnosis (ICD-10 code)
     */
    @Column(length = 20)
    private String primaryDiagnosisCode;

    /**
     * Primary diagnosis description
     */
    @Column(length = 500)
    private String primaryDiagnosisDescription;

    /**
     * Secondary diagnoses as JSON array
     * Example: [{"code": "I10", "description": "Essential hypertension"}, ...]
     */
    @Type(JsonBinaryType.class)
    @Column(columnDefinition = "jsonb")
    private List<Map<String, String>> secondaryDiagnoses = new ArrayList<>();

    /**
     * Admission source (e.g., "Emergency Department", "Direct from clinic", "Transfer from SNF")
     */
    @Column(length = 200)
    private String admissionSource;

    /**
     * Order sets applied during admission
     */
    @ManyToMany(fetch = FetchType.LAZY)
    @JoinTable(
        name = "admission_applied_order_sets",
        joinColumns = @JoinColumn(name = "admission_id"),
        inverseJoinColumns = @JoinColumn(name = "order_set_id")
    )
    private List<AdmissionOrderSet> appliedOrderSets = new ArrayList<>();

    /**
     * Custom orders/instructions not part of an order set
     */
    @Type(JsonBinaryType.class)
    @Column(columnDefinition = "jsonb")
    private List<Map<String, Object>> customOrders = new ArrayList<>();

    /**
     * Clinical notes on admission
     */
    @Column(length = 2000)
    private String admissionNotes;

    /**
     * Attending physician (may differ from admitting provider)
     */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "attending_physician_id")
    private Staff attendingPhysician;

    /**
     * Consulting physicians (stored as JSON array of staff IDs and names)
     */
    @Type(JsonBinaryType.class)
    @Column(columnDefinition = "jsonb")
    private List<Map<String, String>> consultingPhysicians = new ArrayList<>();

    /**
     * Discharge disposition (where patient goes after discharge)
     */
    @Enumerated(EnumType.STRING)
    private DischargeDisposition dischargeDisposition;

    /**
     * Discharge summary
     */
    @Column(length = 5000)
    private String dischargeSummary;

    /**
     * Discharge instructions
     */
    @Column(length = 2000)
    private String dischargeInstructions;

    /**
     * Discharging provider
     */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "discharging_provider_id")
    private Staff dischargingProvider;

    /**
     * Follow-up appointments scheduled (as JSON)
     */
    @Type(JsonBinaryType.class)
    @Column(columnDefinition = "jsonb")
    private List<Map<String, Object>> followUpAppointments = new ArrayList<>();

    /**
     * Insurance authorization number
     */
    @Column(length = 100)
    private String insuranceAuthNumber;

    /**
     * Length of stay in days (calculated)
     */
    private Integer lengthOfStayDays;

    /**
     * Additional metadata (e.g., isolation precautions, fall risk, etc.)
     */
    @Type(JsonBinaryType.class)
    @Column(columnDefinition = "jsonb")
    private Map<String, Object> metadata;

    /**
     * HL7 v2 PV1-19 (first component) of the ADT message that created
     * or last updated this admission. Opaque external identifier used
     * to reconcile subsequent A08 updates to the same visit. Null for
     * admissions created via the in-app workflow.
     */
    @Column(name = "external_visit_number", length = 255)
    private String externalVisitNumber;

    /**
     * HL7 v2 MSH-3 (sending application) — captured alongside
     * {@link #externalVisitNumber} so the reconciliation key is
     * scoped per sender. HL7 v2 only guarantees visit-number
     * uniqueness within a sending system; two different ADT
     * sources can legitimately reuse the same value.
     */
    @Column(name = "external_sending_application", length = 255)
    private String externalSendingApplication;

    /** HL7 v2 MSH-4 (sending facility). Part of the per-sender scope. */
    @Column(name = "external_sending_facility", length = 255)
    private String externalSendingFacility;

    /**
     * HL7 v2 MSH-10 of the message that LAST touched this admission.
     * Newest wins — overwritten on each accepted update. Useful for
     * tracing a row back to the inbound integration_messages entry.
     */
    @Column(name = "external_message_control_id", length = 255)
    private String externalMessageControlId;

    /**
     * QA R97-31 (V675, owner decision 2026-12-12): the visit this admission came from, i.e. the open walk-in,
     * consultation or emergency visit the admission ended. The stay keeps its own encounter; this is the link that
     * makes the two one episode (one consultation fee, {@code service.billing.ConsultationFeeDecision}). Null for a
     * direct admission and for every row from before the column. Always a visit of this admission's own patient
     * and hospital.
     */
    @Column(name = "originating_encounter_id")
    private UUID originatingEncounterId;

    @CreationTimestamp
    @Column(nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @UpdateTimestamp
    @Column(nullable = false)
    private LocalDateTime updatedAt;

    // Business methods

    /**
     * Calculate length of stay
     */
    public void calculateLengthOfStay() {
        if (admissionDateTime != null && actualDischargeDateTime != null) {
            long days = com.example.hms.utility.ElapsedTime.daysBetween(admissionDateTime, actualDischargeDateTime);
            this.lengthOfStayDays = (int) days;
        }
    }

    /**
     * Mark admission as active
     */
    public void activate() {
        this.status = AdmissionStatus.ACTIVE;
    }


    /**
     * QA D1428 (round 34): a closed stay's record is protected. Every write to
     * an admission goes through here; only the acts that close a stay and the
     * record of what happened afterwards (a note addendum, the discharge
     * summary, the invoice) live elsewhere and do not write this row.
     *
     * @throws ConflictException when the stay is discharged, cancelled, transferred or the patient died
     */
    public void requireOpen() {
        if (status != null && !AdmissionStatus.OPEN.contains(status)) {
            throw new ConflictException(status == AdmissionStatus.CANCELLED
                ? "admission.cancelled.readOnly" : "admission.closed.readOnly");
        }
    }

    /**
     * QA R117 RT-F-02: a stay never ends before it began. The time a stay may end at, given the time
     * proposed: that time itself; the admission time when the proposed one precedes it by no more than the
     * clock lead an admission time is allowed
     * ({@link com.example.hms.validation.NotInClinicalFutureValidator#CLOCK_SKEW}: the stay was admitted from
     * a device whose clock ran ahead, and ended at once); empty when it is earlier than that, which the
     * caller refuses. A stay with no admission time has nothing to compare.
     */
    public java.util.Optional<LocalDateTime> endNotBeforeAdmission(LocalDateTime proposed) {
        if (proposed == null || admissionDateTime == null || !proposed.isBefore(admissionDateTime)) {
            return java.util.Optional.ofNullable(proposed);
        }
        return proposed.plus(com.example.hms.validation.NotInClinicalFutureValidator.CLOCK_SKEW).isBefore(admissionDateTime)
            ? java.util.Optional.empty() : java.util.Optional.of(admissionDateTime);
    }

    /**
     * Review of #1802: true when {@code at} is earlier than this stay's admission, by any margin. A time a
     * sender states (an HL7 discharge time) is taken as stated or refused: it is never moved to the admission
     * time, which {@link #endNotBeforeAdmission} does only for a time this server read from its own clock.
     */
    public boolean beganAfter(LocalDateTime at) {
        return at != null && admissionDateTime != null && at.isBefore(admissionDateTime);
    }

    /**
     * Review of #1944: true when this stay was recorded after {@code at}. Read off the row's creation time,
     * which this server stamps, and not the admission time, which a clinician or a sender states and may
     * backdate. A discharge request acts on the stays that existed when it was made, never on a later one.
     */
    public boolean recordedAfter(LocalDateTime at) {
        LocalDateTime recorded = createdAt != null ? createdAt : admissionDateTime;
        return at != null && recorded != null && recorded.isAfter(at);
    }

    /**
     * Discharge the patient
     */
    public void discharge(DischargeDisposition disposition, String summary, String instructions, Staff provider) {
        // QA R117 RT-F-02: refused before anything is written, so a refused discharge leaves the stay as it was.
        LocalDateTime endedAt = endNotBeforeAdmission(LocalDateTime.now())
            .orElseThrow(() -> new ConflictException("admission.discharge.beforeAdmission"));
        this.status = AdmissionStatus.DISCHARGED;
        this.actualDischargeDateTime = endedAt;
        this.dischargeDisposition = disposition;
        this.dischargeSummary = summary;
        this.dischargeInstructions = instructions;
        this.dischargingProvider = provider;
        calculateLengthOfStay();
    }

    /**
     * QA D1381 (round 32): cancel the admission with its reason, who and when,
     * as real hospitals require of any void (the reason is kept on the row,
     * V260; the write is audited by the WriteAuditInterceptor's DATA_DELETE row).
     */
    public void cancel(String reason, UUID byUserId, LocalDateTime at) {
        this.status = AdmissionStatus.CANCELLED;
        this.cancellationReason = reason;
        this.cancelledByUserId = byUserId;
        this.cancelledAt = at;
    }

    /**
     * Check if admission is active
     */
    public boolean isActive() {
        return status == AdmissionStatus.ACTIVE || status == AdmissionStatus.ON_LEAVE;
    }

    /**
     * Apply an order set to this admission
     */
    public void applyOrderSet(AdmissionOrderSet orderSet) {
        if (this.appliedOrderSets == null) {
            this.appliedOrderSets = new ArrayList<>();
        }
        if (!this.appliedOrderSets.contains(orderSet)) {
            this.appliedOrderSets.add(orderSet);
        }
    }

    /**
     * Add a consulting physician
     */
    public void addConsultingPhysician(UUID staffId, String staffName, String specialty) {
        if (this.consultingPhysicians == null) {
            this.consultingPhysicians = new ArrayList<>();
        }
        this.consultingPhysicians.add(Map.of(
            "staffId", staffId.toString(),
            "staffName", staffName,
            "specialty", specialty
        ));
    }

    /**
     * Add a secondary diagnosis
     */
    public void addSecondaryDiagnosis(String code, String description) {
        if (this.secondaryDiagnoses == null) {
            this.secondaryDiagnoses = new ArrayList<>();
        }
        this.secondaryDiagnoses.add(Map.of(
            "code", code,
            "description", description
        ));
    }

    /**
     * E8 #51 — explicit sensitive-category override for this row. NULL means
     * ordinary clinical information; the effective category is resolved by
     * {@code SensitivityClassifier}, which falls back to the department's
     * default where the row has one.
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "sensitivity_category", length = 32)
    private SensitivityCategory sensitivityCategory;

    /**
     * QA D1537 review (round 40): a detached, read-only copy of a discharged stay carrying only what the
     * course status reads (id, admission and discharge times, hospital id, status), built from a lean
     * row ({@code ClosedStayRow}). It is never persisted and opens no stay (QA D800).
     */
    public static Admission detachedClosedStay(java.util.UUID id, LocalDateTime admittedAt, LocalDateTime dischargedAt,
                                               java.util.UUID hospitalId, AdmissionStatus status) {
        Admission stay = new Admission();
        stay.setId(id);
        stay.setAdmissionDateTime(admittedAt);
        stay.setActualDischargeDateTime(dischargedAt);
        stay.setStatus(status);
        if (hospitalId != null) {
            Hospital hospital = new Hospital();
            hospital.setId(hospitalId);
            stay.setHospital(hospital);
        }
        return stay;
    }
}

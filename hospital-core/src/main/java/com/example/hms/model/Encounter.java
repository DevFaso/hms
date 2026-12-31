package com.example.hms.model;

import com.example.hms.enums.SensitivityCategory;
import com.example.hms.enums.EncounterStatus;
import com.example.hms.enums.EncounterType;
import com.example.hms.enums.EncounterUrgency;
import com.example.hms.model.encounter.EncounterNote;
import com.fasterxml.jackson.annotation.JsonFormat;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import jakarta.persistence.Version;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;
import lombok.EqualsAndHashCode;
import org.hibernate.Hibernate;

import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;

@Entity
@Table(
    name = "encounters",
    schema = "clinical",
    indexes = {
        @Index(name = "idx_encounter_patient", columnList = "patient_id"),
        @Index(name = "idx_encounter_staff", columnList = "staff_id"),
        @Index(name = "idx_encounter_hospital", columnList = "hospital_id"),
        @Index(name = "idx_encounter_date", columnList = "encounter_date"),
        @Index(name = "idx_encounter_status", columnList = "status")
    }
)
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
@ToString(exclude = {"patient", "staff", "hospital", "appointment", "department", "originDepartment", "assignment", "encounterTreatments", "encounterNotes"})
@EqualsAndHashCode(callSuper = true, onlyExplicitlyIncluded = true)
public class Encounter extends WorkOfStaff {

    /**
     * Marks the completed consultation a prescription creates when it has no
     * visit to hang on (QA D41/D85). It is bookkeeping, not documentation, so
     * the chart review and record PDF keep its notes out of "Notes".
     */
    public static final String PRESCRIPTION_ANCHOR_NOTE = "Auto-generated for prescription entry";

    /**
     * QA D759: the encounter only anchors a prescription written outside a
     * visit. It is not a visit the patient made, so the patient's visit
     * history leaves it out (its untranslated bookkeeping note with it).
     */
    public boolean isPrescriptionAnchor() {
        return PRESCRIPTION_ANCHOR_NOTE.equals(notes);
    }

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "patient_id", nullable = false,
        foreignKey = @ForeignKey(name = "fk_encounter_patient"))
    private Patient patient;

    @Builder.Default
    @OneToMany(mappedBy = "encounter", cascade = CascadeType.ALL, orphanRemoval = true)
    private Set<EncounterTreatment> encounterTreatments = new HashSet<>();

    /**
     * QA D831: the encounter's note entries, oldest first. An outpatient visit
     * has one; an inpatient stay has one per progress note, each with its own
     * author, signature and addenda. {@link #getEncounterNote()} is the
     * current (latest) entry.
     */
    @Builder.Default
    @OneToMany(mappedBy = "encounter", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.LAZY)
    @OrderBy("createdAt ASC")
    private java.util.List<EncounterNote> encounterNotes = new java.util.ArrayList<>();

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "staff_id", nullable = false,
        foreignKey = @ForeignKey(name = "fk_encounter_staff"))
    private Staff staff;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "hospital_id", nullable = false,
        foreignKey = @ForeignKey(name = "fk_encounter_hospital"))
    private Hospital hospital;

    @JsonFormat(shape = JsonFormat.Shape.STRING)
    @NotNull
    @Enumerated(EnumType.STRING)
    @Column(name = "encounter_type", nullable = false, length = 50)
    private EncounterType encounterType;

    /** Clinical triage urgency set at encounter creation/triage. */
    @Enumerated(EnumType.STRING)
    @Column(name = "urgency", length = 20)
    private EncounterUrgency urgency;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "appointment_id", foreignKey = @ForeignKey(name = "fk_encounter_appointment"))
    private Appointment appointment;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "department_id", foreignKey = @ForeignKey(name = "fk_encounter_department"))
    private Department department;

    /**
     * QA R127-A-01 (V822): the department the visit was held in, kept the first time a transfer moves the visit
     * ({@code AdmissionStayEncounterService#followStayDepartment}); null while the visit never moved.
     * {@link #department} is where the patient is now, for the worklists and the summaries;
     * {@link #consultationDepartment()} is where the consultation took place, for its price.
     */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "origin_department_id", foreignKey = @ForeignKey(name = "fk_encounter_origin_department"))
    private Department originDepartment;

    /**
     * Where the consultation took place: what its tariff, and through it its cover and its copay, are read from.
     * A later bed move or transfer never changes it, in either direction.
     */
    public Department consultationDepartment() {
        return originDepartment != null ? originDepartment : department;
    }

    /**
     * A transfer: the visit follows the patient to {@code destination}, and keeps the department it was held in.
     * A visit opened with no department is held in the first one it is given.
     * The one way a move reaches a visit ({@code TransferKeepsConsultationPriceGuardTest}).
     *
     * @return whether the visit moved
     */
    public boolean transferredTo(Department destination) {
        if (destination == null
            || (department != null && Objects.equals(department.getId(), destination.getId()))) {
            return false;
        }
        if (originDepartment == null) {
            originDepartment = department;
        }
        department = destination;
        return true;
    }

    @NotNull
    @Column(name = "encounter_date", nullable = false)
    private LocalDateTime encounterDate;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 40)
    @Builder.Default
    private EncounterStatus status = EncounterStatus.IN_PROGRESS;

    @Column(name = "notes", length = 2048)
    private String notes;

    /** Timestamp when the patient physically arrived / was checked in (MVP 1). */
    @Column(name = "arrival_timestamp")
    private LocalDateTime arrivalTimestamp;

    /** Chief complaint captured at check-in or triage (MVP 1). */
    @Column(name = "chief_complaint", length = 2048)
    private String chiefComplaint;

    /**
     * RCPT-CLIN (user decision 2026-11-06): what the desk itself typed as the complaint.
     * {@link #chiefComplaint} is overwritten by triage and the nursing intake, and a receptionist
     * reads only this one, so a new writer of the clinical column cannot reach the desk by accident.
     */
    @Column(name = "desk_chief_complaint", columnDefinition = "TEXT")
    @jakarta.persistence.Convert(converter = com.example.hms.security.EncryptedStringConverter.class)
    private String deskChiefComplaint;

    /** ESI acuity score (1-5) assigned at triage (MVP 2). */
    @Column(name = "esi_score")
    private Integer esiScore;

    /** Exam room assignment recorded at triage/rooming (MVP 2). */
    @Column(name = "room_assignment", length = 100)
    private String roomAssignment;

    /** Timestamp when triage was completed (MVP 2). */
    @Column(name = "triage_timestamp")
    private LocalDateTime triageTimestamp;

    /** Timestamp when patient was roomed (MVP 2). */
    @Column(name = "roomed_timestamp")
    private LocalDateTime roomedTimestamp;

    /** Timestamp when nursing intake was completed (MVP 3). */
    @Column(name = "nursing_intake_timestamp")
    private LocalDateTime nursingIntakeTimestamp;

    /** Timestamp when the patient was formally checked out (MVP 6). */
    @Column(name = "checkout_timestamp")
    private LocalDateTime checkoutTimestamp;

    /** Follow-up / discharge instructions given at checkout (MVP 6). */
    @Column(name = "follow_up_instructions", columnDefinition = "TEXT")
    private String followUpInstructions;

    /** Discharge diagnoses stored as JSON array text (MVP 6). */
    @Column(name = "discharge_diagnoses", columnDefinition = "TEXT")
    private String dischargeDiagnoses;

    /**
     * The admission this INPATIENT encounter belongs to (QA D134/D135, V193).
     * Null for every outpatient row. A discharge completes the encounters
     * carrying its admission id and no others.
     */
    @Column(name = "admission_id")
    private java.util.UUID admissionId;

    /**
     * Owner decision 2026-12-12 (V690): the admission this visit led to. Set on every open visit an admission ended
     * when the stay began (the walk-in, the consultation, the emergency visit), never on a visit entered after the
     * admission was recorded. Null for every other visit. One consultation fee per episode reads all of them
     * ({@code service.billing.ConsultationFeeDecision}).
     */
    @Column(name = "led_to_admission_id")
    private java.util.UUID ledToAdmissionId;

    /**
     * V742 (review of #1775): the visit whose invoice carries the consultation fee this one was billed without. Written
     * only by {@code EncounterRepository#recordConsultationFeeVisit} when the fee is decided, read by
     * {@code service.billing.EpisodeFeeGuard}. Null when this visit billed its own fee, or none was due.
     */
    @Column(name = "consultation_fee_visit_id", insertable = false, updatable = false)
    private java.util.UUID consultationFeeVisitId;

    @Column(name = "code", nullable = false, unique = true, length = 50)
    private String code;

    /**
     * HL7 v2 PV1-19 (first component) of the ADT message that created
     * or last updated this encounter. Opaque external identifier used
     * to reconcile subsequent A08 updates to the same visit. Null for
     * encounters created via the in-app workflow.
     */
    @Column(name = "external_visit_number", length = 255)
    private String externalVisitNumber;

    /** HL7 v2 MSH-3 (sending application). Part of the per-sender scope. */
    @Column(name = "external_sending_application", length = 255)
    private String externalSendingApplication;

    /** HL7 v2 MSH-4 (sending facility). Part of the per-sender scope. */
    @Column(name = "external_sending_facility", length = 255)
    private String externalSendingFacility;

    /** HL7 v2 MSH-10 of the message that LAST touched this encounter. */
    @Column(name = "external_message_control_id", length = 255)
    private String externalMessageControlId;

        // Audit fields
        @Column(name = "created_by", length = 100)
        private String createdBy;
    
        @Column(name = "updated_by", length = 100)
        private String updatedBy;
    
        // Extensibility: custom fields for future-proofing
        @Convert(converter = com.example.hms.utility.JsonMapConverter.class)
        @Column(name = "extra_fields", columnDefinition = "TEXT")
        private java.util.Map<String, Object> extraFields;


    public String generateEncounterCode() {
        // Example: ENC-<YYYYMMDD>-<6 chars>
        String date = java.time.LocalDate.now().toString().replace("-", "");
        String suffix = java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 6).toUpperCase();
        return "ENC-" + date + "-" + suffix;
    }

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "assignment_id", nullable = false,
        foreignKey = @ForeignKey(name = "fk_encounter_assignment"))
    private UserRoleHospitalAssignment assignment;

    @Version
    private Long version;

    /* ---------- Helpers ---------- */
    @Transient
    public String getDescription() { return this.getNotes(); }

    @Transient
    public EncounterType getType() {
        return this.getEncounterType();
    }

    @Transient
    public java.time.LocalTime getEncounterTime() {
        return this.encounterDate != null ? this.encounterDate.toLocalTime() : null;
    }

    /**
     * QA D831: the current note entry, the one created last (an entry not yet
     * persisted is the newest). Null when the encounter has no note.
     */
    public EncounterNote getEncounterNote() {
        if (encounterNotes == null || encounterNotes.isEmpty()) {
            return null;
        }
        EncounterNote latest = null;
        for (EncounterNote entry : encounterNotes) {
            if (entry != null && (latest == null || !createdBefore(entry, latest))) {
                latest = entry;
            }
        }
        return latest;
    }

    /**
     * The latest entry that carries a signature, or null. What a patient-facing
     * summary may draw on: an unsigned draft is never shown to the patient.
     */
    public EncounterNote getLatestSignedEncounterNote() {
        if (encounterNotes == null) {
            return null;
        }
        EncounterNote latest = null;
        for (EncounterNote entry : encounterNotes) {
            if (entry != null && entry.getSignedAt() != null
                    && (latest == null || !createdBefore(entry, latest))) {
                latest = entry;
            }
        }
        return latest;
    }

    /**
     * Provisional platform rule (unsigned-note workflow): while any note entry of the visit waits for
     * its author's signature, the visit's summary is shown as not finalised.
     */
    public boolean hasNoteAwaitingSignature() {
        return encounterNotes != null && encounterNotes.stream()
            .anyMatch(entry -> entry != null && entry.awaitsSignature());
    }

    /** True when {@code a} was created strictly before {@code b}; an unsaved entry is the newest. */
    private static boolean createdBefore(EncounterNote a, EncounterNote b) {
        if (a.getCreatedAt() == null) {
            return false;
        }
        return b.getCreatedAt() == null || a.getCreatedAt().isBefore(b.getCreatedAt());
    }

    /**
     * Adds {@code note} as an entry of this encounter (once), binding it to the
     * encounter's patient and hospital. A null clears the entries.
     */
    public void setEncounterNote(EncounterNote note) {
        if (encounterNotes == null) {
            encounterNotes = new java.util.ArrayList<>();
        }
        if (note == null) {
            encounterNotes.clear();
            return;
        }
        note.setEncounter(this);
        if (this.patient != null) {
            note.setPatient(this.patient);
        }
        if (this.hospital != null) {
            note.setHospital(this.hospital);
        }
        boolean present = encounterNotes.stream().anyMatch(entry -> entry == note);
        if (!present) {
            encounterNotes.add(note);
        }
    }

    /* ---------- Integrity ---------- */
    /**
     * The assignment must be hospital-scoped and match the encounter hospital. An
     * uninitialized proxy is the persisted reference an update carries over unchanged: it
     * was checked when it was set, and it is not loaded here because the row behind it may
     * be gone (assignments are hard-deleted and clinical.encounters.assignment_id has no FK).
     */
    private void assertAssignmentMatchesHospital() {
        boolean matches = assignment != null
            && (!Hibernate.isInitialized(assignment)
                || (assignment.getHospital() != null
                    && Objects.equals(assignment.getHospital().getId(), hospital.getId())));
        if (!matches) {
            throw new IllegalStateException("Encounter.assignment.hospital must match encounter.hospital");
        }
    }

    @PrePersist
    @PreUpdate
    private void validate() {
        if (encounterDate == null) encounterDate = LocalDateTime.now();

        // Staff must belong to the encounter hospital
        if (!doneByStaffOf(hospital)) {
            throw new IllegalStateException("Encounter.staff must belong to encounter.hospital");
        }

        assertAssignmentMatchesHospital();

        // If department set, it must belong to the same hospital
        if (department != null && department.getHospital() != null
            && !Objects.equals(department.getHospital().getId(), hospital.getId())) {
            throw new IllegalStateException("Encounter.department must belong to encounter.hospital");
        }

        // If appointment linked, it must match patient/staff/hospital
        if (appointment != null) {
            if (!Objects.equals(appointment.getHospital().getId(), hospital.getId())) {
                throw new IllegalStateException("Encounter.appointment.hospital must match encounter.hospital");
            }
            if (!Objects.equals(appointment.getPatient().getId(), patient.getId())) {
                throw new IllegalStateException("Encounter.appointment.patient must match encounter.patient");
            }
            if (!Objects.equals(appointment.getStaff().getId(), staff.getId())) {
                throw new IllegalStateException("Encounter.appointment.staff must match encounter.staff");
            }
        }

        if (status == null) status = EncounterStatus.IN_PROGRESS;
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

    @Override
    protected Staff whoDidIt() {
        return staff;
    }

    @Override
    protected BaseEntity whereItWasDone() {
        return hospital;
    }
}

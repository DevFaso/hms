package com.example.hms.model;

import com.example.hms.enums.PatientStayStatus;
import com.example.hms.security.BlindIndex;
import com.example.hms.security.EncryptedIdentifierConverter;
import com.example.hms.security.index.RegistrationMrnIndex;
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
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.PostUpdate;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import jakarta.persistence.UniqueConstraint;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.Objects;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

@Entity
@Table(
    name = "patient_hospital_registrations",
    schema = "clinical",
    uniqueConstraints = {
        // One record number per hospital is the database's rule for the active rows (V101, V531: a
        // partial unique index, which an entity cannot declare) and the service's check before a
        // write. A unique constraint on the mrn column itself existed only in the schema the tests
        // build from the entities, and means nothing on a column that may be stored encrypted.
        @UniqueConstraint(name = "uq_phr_patient_hospital", columnNames = {"patient_id", "hospital_id"})
    },
    indexes = {
        @Index(name = "idx_phr_patient", columnList = "patient_id"),
        @Index(name = "idx_phr_hospital", columnList = "hospital_id"),
        @Index(name = "idx_phr_active", columnList = "is_active"),
        @Index(name = "idx_phr_hospital_mrn_bidx", columnList = "hospital_id, mrn_bidx")
    }
)
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
@EqualsAndHashCode(callSuper = true, onlyExplicitlyIncluded = true)
@ToString(exclude = {"patient", "hospital", "loaded", "mrnBidx"})
public class PatientHospitalRegistration extends BaseEntity {

    @NotBlank @Size(max = 50)
    @Convert(converter = EncryptedIdentifierConverter.class)
    @Column(name = "mrn", nullable = false, columnDefinition = "TEXT")
    private String mrn;

    /**
     * Blind-index entry of {@link #mrn} within its hospital ({@code BlindIndex.Label.REGISTRATION_MRN},
     * V531): a keyed, one-way hash the lookups by record number read, written on every insert and
     * update while an index key is configured. Never set by hand, never serialised, never logged. Null
     * when nothing is indexed.
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    @Column(name = "mrn_bidx", length = BlindIndex.MAX_STORED_LENGTH)
    private String mrnBidx;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "patient_id", nullable = false,
        foreignKey = @ForeignKey(name = "fk_phr_patient"))
    private Patient patient;

    @Column(name = "registration_date", nullable = false)
    private LocalDate registrationDate;

    @Size(max = 255)
    @Convert(converter = EncryptedIdentifierConverter.class)
    @Column(name = "patient_name", columnDefinition = "TEXT")
    private String patientFullName;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "hospital_id", nullable = false,
        foreignKey = @ForeignKey(name = "fk_phr_hospital"))
    private Hospital hospital;

    @Column(name = "is_active", nullable = false)
    @Builder.Default
    private boolean active = true;

    /** QA D1430 (V270): why this registration was deactivated; null while it is active. */
    @Column(name = "deactivation_reason", length = 500)
    private String deactivationReason;

    /**
     * QA R97-01 (V650): the patient declared at the desk that they have no insurance and pay for their own care
     * here; null while not declared. It counts only while no coverage is in force ({@code SelfPayStanding}).
     */
    @Column(name = "self_pay_declared_at")
    private LocalDateTime selfPayDeclaredAt;

    /** QA R97-01 (V650): the user who recorded the declaration. */
    @Column(name = "self_pay_declared_by")
    private UUID selfPayDeclaredBy;

    @Enumerated(EnumType.STRING)
    @Column(name = "stay_status", nullable = false, length = 40)
    // QA D764: a registration is not a stay. It is REGISTERED until an
    // admission opens; the admission service moves it to ADMITTED and back.
    @Builder.Default
    private PatientStayStatus stayStatus = PatientStayStatus.REGISTERED;

    @Column(name = "stay_status_updated_at")
    private LocalDateTime stayStatusUpdatedAt;

    @Size(max = 30)
    @Column(name = "current_room", length = 30)
    private String currentRoom;

    @Size(max = 30)
    @Column(name = "current_bed", length = 30)
    private String currentBed;

    @Size(max = 150)
    @Column(name = "attending_physician_name", length = 150)
    private String attendingPhysicianName;

    @Column(name = "ready_by_staff_id")
    private UUID readyByStaffId;

    @Size(max = 1000)
    @Column(name = "ready_for_discharge_note", length = 1000)
    private String readyForDischargeNote;

    public synchronized void setStayStatus(PatientStayStatus stayStatus) {
        if (stayStatus != null && stayStatus != this.stayStatus) {
            this.stayStatusUpdatedAt = LocalDateTime.now();
        }
        this.stayStatus = stayStatus;
    }

    public void markReadyForDischarge(UUID staffId, String note) {
        this.readyByStaffId = staffId;
        this.readyForDischargeNote = safeTrim(note);
        setStayStatus(PatientStayStatus.READY_FOR_DISCHARGE);
    }

    /**
     * A discharge request is rejected or withdrawn: the patient is no longer ready for discharge. Review of
     * #1944: the stay status goes back to ADMITTED only from READY_FOR_DISCHARGE. A request can outlive its
     * stay, and the status is then what the stay made it since (DISCHARGED after a direct discharge, ADMITTED
     * after a readmission, REGISTERED after a cancelled stay): rejecting the old request does not readmit.
     */
    public void clearReadyForDischarge() {
        this.readyByStaffId = null;
        this.readyForDischargeNote = null;
        if (this.stayStatus == PatientStayStatus.READY_FOR_DISCHARGE) {
            setStayStatus(PatientStayStatus.ADMITTED);
        }
    }

    /**
     * The discharge request that marked the patient ready was closed with its stay (review of #1948): the
     * nurse who asked and her note go with it, so the next stay does not show them as its own. The stay
     * status is left to whatever closed the stay.
     */
    public void forgetDischargeReadiness() {
        this.readyByStaffId = null;
        this.readyForDischargeNote = null;
    }

    /**
     * Ends the stay, never the registration. QA D1014: this used to clear
     * {@code active} too, and every patient list, search and picker reads
     * active registrations only, so an approved discharge made the patient
     * vanish and impossible to readmit, book or see again (V244 restores the
     * rows it ended). A discharged patient stays registered here.
     */
    public void markDischarged() {
        this.readyByStaffId = null;
        this.readyForDischargeNote = null;
        setStayStatus(PatientStayStatus.DISCHARGED);
    }

    public PatientHospitalRegistration(Patient patient, Hospital hospital) {
        this.patient = patient;
        this.hospital = hospital;
        this.active  = true;
        this.stayStatus = PatientStayStatus.REGISTERED;
        this.stayStatusUpdatedAt = LocalDateTime.now();
    }

    @PrePersist
    private void normalizeOnPersist() {
        requireClinicalHospital();
        normalize();
    }

    /**
     * The hospital and the active flag this row was last loaded or written
     * with. Only the entity's own lifecycle callbacks set it: a final field
     * with an initializer is outside the builder and the all-args
     * constructor, and it has no getter, no setter and no toString.
     */
    @Transient
    @Getter(AccessLevel.NONE)
    @Setter(AccessLevel.NONE)
    private final LoadedState loaded = new LoadedState();

    /** What the row held when it was last loaded or written. */
    private static final class LoadedState {
        private UUID hospitalId;
        private boolean active;
    }

    @PostLoad
    @PostPersist
    @PostUpdate
    private void rememberLoadedHospital() {
        loaded.hospitalId = hospital == null ? null : hospital.getId();
        loaded.active = active;
    }

    /**
     * An update may deactivate or discharge a registration that a provider
     * facility should never have held (a legacy or planted row, left where it
     * was loaded), but it may not move any row, active or not, to a provider,
     * nor re-activate one there. The facility type is read only when the
     * hospital id changed or the row is re-activated: an ordinary update
     * compares ids (a proxy's id needs no load) and never loads the hospital.
     */
    @PreUpdate
    private void normalizeOnUpdate() {
        UUID hospitalId = hospital == null ? null : hospital.getId();
        boolean moved = !Objects.equals(hospitalId, loaded.hospitalId);
        boolean reactivated = active && !loaded.active;
        if (moved || reactivated) {
            requireClinicalHospital();
        }
        normalize();
    }

    private void normalize() {
        ensureTemporalDefaults();
        ensurePatientFullName();
        normalizeTextualFields();
        // After the trim above: the entry is made from the number as it is stored.
        RegistrationMrnIndex.stamp(this);
    }

    /**
     * A patient registers at a hospital only. A registration is the treatment
     * relationship (E9 #58), so one at a pharmacy or laboratory would open the
     * chart to it (provider plan §3.3, AC-10). The backstop; the registration
     * service refuses a provider first, with the not-found answer.
     */
    private void requireClinicalHospital() {
        if (hospital != null && hospital.isProvider()) {
            throw new IllegalStateException("registration.hospital.notClinical");
        }
    }

    private void ensureTemporalDefaults() {
        if (registrationDate == null) registrationDate = LocalDate.now();
        if (stayStatus == null) stayStatus = PatientStayStatus.REGISTERED;
        if (stayStatusUpdatedAt == null) stayStatusUpdatedAt = LocalDateTime.now();
    }

    private void ensurePatientFullName() {
        if (patientFullName != null || patient == null) {
            return;
        }
        // QA D1036: a blank part adds nothing (a blank middle name used to
        // leave two spaces between the first and the last name).
        String full = java.util.stream.Stream.of(patient.getFirstName(), patient.getMiddleName(), patient.getLastName())
            .map(this::safeTrim)
            .filter(part -> part != null && !part.isEmpty())
            .collect(java.util.stream.Collectors.joining(" "));
        patientFullName = full.isEmpty() ? null : full;
    }

    private void normalizeTextualFields() {
        mrn = safeTrim(mrn);
        currentRoom = safeTrim(currentRoom);
        currentBed = safeTrim(currentBed);
        attendingPhysicianName = safeTrim(attendingPhysicianName);
        readyForDischargeNote = safeTrim(readyForDischargeNote);
    }

    private String safeTrim(String value) {
        return value == null ? null : value.trim();
    }
}

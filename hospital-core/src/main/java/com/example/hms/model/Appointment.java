package com.example.hms.model;

import com.example.hms.enums.AppointmentStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.Objects;

@Entity
@Table(
    name = "appointments",
    schema = "clinical",
    // QA D937: no unique (staff, date, start, end) constraint. The database
    // never had one (V1), and a cancelled booking must not keep its slot: the
    // overlap checks filter on AppointmentStatus#holdsSlot instead.
    indexes = {
        @Index(name = "idx_appt_patient", columnList = "patient_id"),
        @Index(name = "idx_appt_staff", columnList = "staff_id"),
        @Index(name = "idx_appt_hospital", columnList = "hospital_id"),
        @Index(name = "idx_appt_date", columnList = "appointment_date"),
        @Index(name = "idx_appt_status", columnList = "status")
    }
)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@ToString(exclude = {"patient", "staff", "hospital", "createdBy", "assignment"})
@EqualsAndHashCode(callSuper = true, onlyExplicitlyIncluded = true)
public class Appointment extends WorkOfStaff {
    public Department getDepartment() {
        return department;
    }

    public void setDepartment(Department department) {
        if (!Objects.equals(entityId(this.department), entityId(department))) releaseLegacyBookingIdentity();
        this.department = department;
    }

    public void setStaff(Staff staff) {
        if (!Objects.equals(entityId(this.staff), entityId(staff))) releaseLegacyBookingIdentity();
        this.staff = staff;
    }

    public void setAppointmentDate(LocalDate appointmentDate) {
        if (!Objects.equals(this.appointmentDate, appointmentDate)) releaseLegacyBookingIdentity();
        this.appointmentDate = appointmentDate;
    }

    public void setStartTime(LocalTime startTime) {
        if (!Objects.equals(this.startTime, startTime)) releaseLegacyBookingIdentity();
        this.startTime = startTime;
    }

    /**
     * QA r111 P3-01: the visits still to come that a deactivated practitioner hands over, and the only ones the
     * « à réaffecter » list shows.
     */
    public static final java.util.Set<AppointmentStatus> REASSIGNABLE = java.util.Collections.unmodifiableSet(
        java.util.EnumSet.of(AppointmentStatus.SCHEDULED, AppointmentStatus.CONFIRMED, AppointmentStatus.PENDING,
            AppointmentStatus.RESCHEDULED));

    public void setStatus(AppointmentStatus status) {
        // Closing a legacy booking releases its intent permanently, including if
        // the visit is later reinstated after a replacement has been booked.
        if (AppointmentStatus.holdsSlot(this.status) != AppointmentStatus.holdsSlot(status)) {
            releaseLegacyBookingIdentity();
        }
        // QA r111 P3-01 (review): a visit cancelled, missed, started or completed has nobody left to reassign,
        // whichever service closed it (desk, patient portal, a death record, the encounter).
        if (status != null && !REASSIGNABLE.contains(status)) {
            this.needsReassignment = false;
            this.reassignmentFlaggedAt = null;
        }
        this.status = status;
    }

    /**
     * The time a booking takes on {@code day} and nothing else of it: no patient, place, clinician or id. For a caller
     * who may know the time is taken but not by whom (review of #1788). Never saved: it has no row of its own.
     */
    public static Appointment timeTaken(LocalDate day, LocalTime start, LocalTime end, AppointmentStatus status) {
        Appointment time = new Appointment();
        time.appointmentDate = day;
        time.startTime = start;
        time.endTime = end;
        time.status = status;
        return time;
    }

    private static java.util.UUID entityId(BaseEntity entity) {
        return entity == null ? null : entity.getId();
    }

    private void releaseLegacyBookingIdentity() {
        // Explicit request IDs (and requests initially creating closed visits)
        // identify one operation forever. Legacy identities describe the slot.
        if (!bookingRequestDurable) {
            bookingRequestKey = null;
            bookingRequestFingerprint = null;
        }
    }

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "patient_id", nullable = false,
        foreignKey = @ForeignKey(name = "fk_appointment_patient"))
    private Patient patient;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "staff_id", nullable = false,
        foreignKey = @ForeignKey(name = "fk_appointment_staff"))
    private Staff staff;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "hospital_id", nullable = false,
        foreignKey = @ForeignKey(name = "fk_appointment_hospital"))
    private Hospital hospital;


    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "department_id", nullable = false,
        foreignKey = @ForeignKey(name = "fk_appointment_department"))
    private Department department;

    @NotNull
    @Column(name = "appointment_date", nullable = false)
    private LocalDate appointmentDate;

    @NotNull
    @Column(name = "start_time", nullable = false)
    private LocalTime startTime;

    @NotNull
    @Column(name = "end_time", nullable = false)
    private LocalTime endTime;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 50)
    private AppointmentStatus status;

    @Column(name = "reason", length = 2048)
    private String reason;

    @Column(name = "notes", length = 2048)
    private String notes;

    @Column(name = "booking_request_key", length = 64)
    private String bookingRequestKey;

    @Column(name = "booking_request_fingerprint", length = 64)
    private String bookingRequestFingerprint;

    @Column(name = "booking_request_durable", nullable = false)
    @org.hibernate.annotations.ColumnDefault("false")
    private boolean bookingRequestDurable;

    /**
     * QA D1126 / D1132 (V255): why the visit was cancelled or marked a
     * no-show. Required on every staff move to CANCELLED or NO_SHOW; the
     * close-unseen and death-record cancellations carry their own reason, a
     * patient's self-cancellation the patient's when one was given.
     */
    @Column(name = "status_reason", length = 500)
    private String statusReason;

    /**
     * QA D1429 (V270): why the desk booked this visit outside any published free
     * slot. Null for a booking on a slot. Required by
     * {@code AppointmentSlotPolicy#overbookReasonOffSlot} on every staff booking or move.
     */
    @Column(name = "overbook_reason", length = 500)
    private String overbookReason;

    /**
     * QA r111 P3-01 (V710): the practitioner was deactivated after this visit was booked. The visit keeps its
     * status; reception reassigns or cancels it from the "to reassign" list, which clears the flag.
     */
    @Builder.Default
    @Column(name = "needs_reassignment", nullable = false)
    private boolean needsReassignment = false;

    @Column(name = "reassignment_flagged_at")
    private java.time.LocalDateTime reassignmentFlaggedAt;

    /**
     * Optimistic lock (V711, review of #1732): a deactivation flags the visit with a conditional statement that
     * bumps this. An edit that read the visit before (a confirmation, a reschedule, any save of the whole row)
     * then fails with 409 instead of writing the old flag back and taking the visit off reception's list.
     * The {@code AppointmentSlot} @Version precedent.
     */
    @jakarta.persistence.Version
    @Column(name = "version", nullable = false)
    @Builder.Default
    private long version = 0L;

    /** Timestamp when the patient was checked in by the receptionist (MVP 1). */
    @Column(name = "checked_in_at")
    private LocalDateTime checkedInAt;

    /** Whether the patient completed pre-check-in via the patient portal (MVP 4). */
    @Column(name = "pre_checked_in", nullable = false)
    @Builder.Default
    private Boolean preCheckedIn = false;

    /** Timestamp when the patient submitted pre-check-in (MVP 4). */
    @Column(name = "pre_checkin_timestamp")
    private LocalDateTime preCheckinTimestamp;

    /**
     * When the upcoming-appointment reminder was dispatched (V112, P1 #7).
     * Null until the reminder sweep processes the appointment; stamped
     * exactly once so a restarted sweep never double-texts a patient.
     */
    @Column(name = "reminder_sent_at")
    private LocalDateTime reminderSentAt;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "created_by",
        foreignKey = @ForeignKey(name = "fk_appointment_created_by"))
    private User createdBy;

    /** Context (role@hospital) used to create/own this appointment. */
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "assignment_id", nullable = false,
        foreignKey = @ForeignKey(name = "fk_appointment_assignment"))
    private UserRoleHospitalAssignment assignment;

    @PrePersist
    @PreUpdate
    private void validate() {
        if (startTime == null || endTime == null || !endTime.isAfter(startTime)) {
            throw new IllegalStateException("Appointment end_time must be after start_time");
        }
        // Staff must belong to the selected hospital
        if (!doneByStaffOf(hospital)) {
            throw new IllegalStateException("Staff does not belong to selected hospital");
        }
        // Assignment must be hospital-scoped and match appointment hospital
        if (assignment == null || assignment.getHospital() == null
            || !Objects.equals(assignment.getHospital().getId(), hospital.getId())) {
            throw new IllegalStateException("Appointment assignment.hospital must match hospital");
        }
        if (status == null) status = AppointmentStatus.SCHEDULED;
    }

    @Override
    protected Staff whoDidIt() {
        return staff;
    }

    @Override
    protected BaseEntity whereItWasDone() {
        return hospital;
    }
}

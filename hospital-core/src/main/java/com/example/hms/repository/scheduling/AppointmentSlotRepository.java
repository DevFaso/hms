package com.example.hms.repository.scheduling;

import com.example.hms.enums.SlotStatus;
import com.example.hms.model.scheduling.AppointmentSlot;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

@Repository
public interface AppointmentSlotRepository extends JpaRepository<AppointmentSlot, UUID> {

    boolean existsByStaff_IdAndStartAt(UUID staffId, LocalDateTime startAt);

    /** QA D1060: the generated slot a visit starting then takes, whose end the slot rules give. */
    java.util.Optional<AppointmentSlot> findFirstByStaff_IdAndStartAt(UUID staffId, LocalDateTime startAt);

    /** QA D1093: the slots of a department starting at one moment, for a patient booking "any clinician". */
    List<AppointmentSlot> findByDepartment_IdAndStartAt(UUID departmentId, LocalDateTime startAt);

    /** QA D1063: one clinician's slots on one day, to refuse a booking over a live hold. */
    List<AppointmentSlot> findByStaff_IdAndSlotDate(UUID staffId, LocalDate slotDate);

    /** QA r111 P3-01: the practitioner's slots after {@code from} in the given statuses (free ones, on deactivation). */
    /**
     * QA r111 P3-01 (review of #1732): closes the practitioner's free future slots in one statement, on the rows
     * as they are when it runs: a slot booked meanwhile is no longer free and stays booked. Bumps the optimistic
     * version, so a hold or booking that read the slot before still fails instead of overwriting the block.
     */
    @org.springframework.data.jpa.repository.Modifying(flushAutomatically = true)
    @org.springframework.data.jpa.repository.Query("UPDATE AppointmentSlot s SET s.status = :blocked,"
        + " s.heldUntil = null, s.heldByUserId = null, s.blockedReason = :reason, s.version = s.version + 1"
        + " WHERE s.staff.id = :staffId AND s.hospital.id = :hospitalId AND s.startAt > :after AND s.status IN :free")
    int blockFreeSlots(@org.springframework.data.repository.query.Param("staffId") UUID staffId,
                       @org.springframework.data.repository.query.Param("hospitalId") UUID hospitalId,
                       @org.springframework.data.repository.query.Param("after") java.time.LocalDateTime after,
                       @org.springframework.data.repository.query.Param("free") java.util.Collection<com.example.hms.enums.SlotStatus> free,
                       @org.springframework.data.repository.query.Param("blocked") com.example.hms.enums.SlotStatus blocked,
                       @org.springframework.data.repository.query.Param("reason") String reason);

    List<AppointmentSlot> findByStaff_IdAndStartAtAfterAndStatusInOrderByStartAtAsc(
        UUID staffId, LocalDateTime from, java.util.Collection<com.example.hms.enums.SlotStatus> statuses);

    /** QA r111 P3-01 (review of #1732): the practitioner's free future slots at one hospital (the deactivation's). */
    List<AppointmentSlot> findByStaff_IdAndHospital_IdAndStartAtAfterAndStatusInOrderByStartAtAsc(
        UUID staffId, UUID hospitalId, java.time.LocalDateTime after,
        java.util.Collection<com.example.hms.enums.SlotStatus> statuses);

    List<AppointmentSlot> findBySessionTemplate_IdAndSlotDateBetween(
        UUID sessionTemplateId, LocalDate from, LocalDate to);

    /**
     * Review of #1734: a slot is offered only while its practitioner is active and belongs to the slot's hospital.
     * A staff record moved to another hospital keeps its id and stays active there; the slots it left behind at
     * the old one are never offered (a released booking there must not reopen one for sale).
     */
    String SERVED_HERE = "AND s.staff.active = true AND s.staff.hospital.id = s.hospital.id ";

    /**
     * The visit type (joined as {@code vt}) lets patients book online, or the slot has none. The database side of
     * {@code AppointmentSlotPolicy.patientMayBook}.
     */
    String PATIENT_MAY_BOOK = "AND (vt.id IS NULL OR vt.patientBookable = true) ";

    /**
     * The open-slot search — the question this whole model exists to answer:
     * "who is free, in this department, for this kind of visit, over this
     * window?"
     *
     * <p>An expired HELD row counts as available without waiting for the reclaim
     * sweep. A patient who abandoned a booking twenty minutes ago must not keep
     * a slot out of circulation until a scheduler happens to run.
     */
    @Query("SELECT s FROM AppointmentSlot s "
        + "WHERE s.hospital.id = :hospitalId "
        + "AND (:departmentId IS NULL OR s.department.id = :departmentId) "
        + "AND (:staffId IS NULL OR s.staff.id = :staffId) "
        + "AND (:visitTypeId IS NULL OR s.visitType.id = :visitTypeId) "
        + "AND s.slotDate BETWEEN :from AND :to "
        + "AND s.startAt > :notBefore "
        + SERVED_HERE
        + "AND (s.status = com.example.hms.enums.SlotStatus.OPEN "
        + "     OR (s.status = com.example.hms.enums.SlotStatus.HELD AND s.heldUntil < :now)) "
        + "ORDER BY s.startAt ASC")
    List<AppointmentSlot> searchOpen(@Param("hospitalId") UUID hospitalId,
                                     @Param("departmentId") UUID departmentId,
                                     @Param("staffId") UUID staffId,
                                     @Param("visitTypeId") UUID visitTypeId,
                                     @Param("from") LocalDate from,
                                     @Param("to") LocalDate to,
                                     @Param("notBefore") LocalDateTime notBefore,
                                     @Param("now") LocalDateTime now,
                                     org.springframework.data.domain.Pageable pageable);

    /**
     * QA r65 D2731: per department and practitioner of ONE hospital, the span of the published slots a patient
     * can still take, by the predicate of {@link #searchOpen}: a slot starts after {@code notBefore} (the
     * hospital's wall clock) and is open, or held past its hold on {@code now} (the server's clock).
     *
     * <p>A patient's own read, unlike {@link #searchOpen} (shared with the desk and the waitlist): a slot of a
     * visit type the hospital does not let patients book online is not counted; a slot of no visit type is.
     * Each row is {@code [departmentId, staffId, earliest start, latest end]}; approved leave is not a column,
     * so {@code AppointmentSlotPolicy.departmentsWithOpenSlots} reads it over that span. The patient booking
     * form and the onboarding checklist both read it there, so "nothing to book here" means the same in both.
     */
    @Query("SELECT s.department.id, s.staff.id, MIN(s.startAt), MAX(s.endAt) FROM AppointmentSlot s "
        + "LEFT JOIN s.visitType vt "
        + "WHERE s.hospital.id = :hospitalId "
        + "AND s.startAt > :notBefore "
        + SERVED_HERE
        + "AND (s.status = com.example.hms.enums.SlotStatus.OPEN "
        + "     OR (s.status = com.example.hms.enums.SlotStatus.HELD AND s.heldUntil < :now)) "
        + PATIENT_MAY_BOOK
        + "GROUP BY s.department.id, s.staff.id")
    List<Object[]> findPatientOpenSlotSpans(@Param("hospitalId") UUID hospitalId,
                                            @Param("notBefore") LocalDateTime notBefore,
                                            @Param("now") LocalDateTime now);

    /** Holds whose window has passed, for the reclaim sweep. */
    List<AppointmentSlot> findByStatusAndHeldUntilBefore(SlotStatus status, LocalDateTime cutoff);

    /**
     * FHIR Slot search (Tier 2 item 43): the inventory over a date window,
     * tenant-scoped. Graph pre-fetches the mapper's associations (schedule
     * display + service type) for the same reason as the Appointment query.
     */
    @org.springframework.data.jpa.repository.EntityGraph(
        attributePaths = {"staff", "staff.user", "department", "visitType", "hospital"})
    org.springframework.data.domain.Page<AppointmentSlot>
        findByHospital_IdAndSlotDateBetweenOrderByStartAtAsc(
            UUID hospitalId, java.time.LocalDate from, java.time.LocalDate to,
            org.springframework.data.domain.Pageable pageable);

    /** The slot an appointment was booked from, for free-on-cancel (P3 #22). */
    java.util.Optional<AppointmentSlot> findByAppointment_Id(UUID appointmentId);
}

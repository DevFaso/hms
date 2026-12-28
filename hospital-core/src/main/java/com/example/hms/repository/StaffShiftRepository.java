package com.example.hms.repository;

import com.example.hms.enums.StaffShiftStatus;
import com.example.hms.model.StaffShift;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface StaffShiftRepository extends JpaRepository<StaffShift, UUID> {

    @Query("SELECT s FROM StaffShift s WHERE s.staff.id = :staffId"
        + " AND s.shiftDate BETWEEN :fromDate AND :toDate"
        + " AND s.status <> com.example.hms.enums.StaffShiftStatus.CANCELLED"
        + " AND (:excludeId IS NULL OR s.id <> :excludeId)")
    List<StaffShift> findLiveShiftsBetween(@Param("staffId") UUID staffId,
                                           @Param("fromDate") LocalDate fromDate,
                                           @Param("toDate") LocalDate toDate,
                                           @Param("excludeId") UUID excludeId);

    /**
     * The shifts of one hospital, staff record and date that are not cancelled: the ones the day record the rota
     * wrote for that date follows ({@link com.example.hms.service.support.ShiftDayRecord}). The status is asked
     * of the database, so a shift cancelled by a bulk statement in this transaction is not among them.
     */
    @Query("SELECT s FROM StaffShift s WHERE s.staff.id = :staffId AND s.hospital.id = :hospitalId"
        + " AND s.shiftDate = :date AND s.status <> com.example.hms.enums.StaffShiftStatus.CANCELLED")
    List<StaffShift> findLiveShiftsOfDay(@Param("staffId") UUID staffId, @Param("hospitalId") UUID hospitalId,
                                         @Param("date") LocalDate date);

    /**
     * Review of #1739 (Rex): overlap on the full date-time intervals, across the day before and the day after. The
     * former query compared shifts of the same start date only, so a Monday 22:00-06:00 night and a Tuesday
     * 02:00-08:00 shift for the same person were both let in. Every shift write goes through here: creation, bulk
     * creation, edits and a shift put back on the rota.
     */
    default boolean existsOverlappingShift(UUID staffId, LocalDate shiftDate, LocalTime startTime,
                                           LocalTime endTime, UUID excludeId) {
        java.time.LocalDateTime start = shiftDate.atTime(startTime);
        java.time.LocalDateTime end = shiftEnd(shiftDate, startTime, endTime);
        return findLiveShiftsBetween(staffId, shiftDate.minusDays(1), shiftDate.plusDays(1), excludeId).stream()
            .anyMatch(other -> other.getShiftDate().atTime(other.getStartTime()).isBefore(end)
                && start.isBefore(shiftEnd(other.getShiftDate(), other.getStartTime(), other.getEndTime())));
    }

    /** Where a shift ends: the next day when it crosses midnight (an end at or before its start). */
    static java.time.LocalDateTime shiftEnd(LocalDate shiftDate, LocalTime startTime, LocalTime endTime) {
        return endTime.isAfter(startTime) ? shiftDate.atTime(endTime) : shiftDate.plusDays(1).atTime(endTime);
    }

    @EntityGraph(attributePaths = {"staff", "staff.user", "hospital", "department", "scheduledBy", "lastModifiedBy"})
    Optional<StaffShift> findDetailedById(UUID id);

    List<StaffShift> findByHospital_IdAndShiftDateBetweenOrderByShiftDateAscStartTimeAsc(
        UUID hospitalId,
        LocalDate startDate,
        LocalDate endDate
    );

    List<StaffShift> findByDepartment_IdAndShiftDateBetweenOrderByShiftDateAscStartTimeAsc(
        UUID departmentId,
        LocalDate startDate,
        LocalDate endDate
    );

    List<StaffShift> findByStaff_IdAndShiftDateBetweenOrderByShiftDateAscStartTimeAsc(
        UUID staffId,
        LocalDate startDate,
        LocalDate endDate
    );

    /**
     * Review of #1820: at one hospital: a leave of the hospital a record has left never touches its shifts elsewhere.
     * Only those still planned: a shift worked is kept as it was.
     */
    @Query("SELECT s FROM StaffShift s " +
           "WHERE s.staff.id = :staffId AND s.hospital.id = :hospitalId " +
           "AND s.shiftDate BETWEEN :startDate AND :endDate " +
           "AND s.status = com.example.hms.enums.StaffShiftStatus.SCHEDULED")
    List<StaffShift> findActiveShiftsBetween(@Param("staffId") UUID staffId,
                                             @Param("hospitalId") UUID hospitalId,
                                             @Param("startDate") LocalDate startDate,
                                             @Param("endDate") LocalDate endDate);

    List<StaffShift> findByStaff_IdAndShiftDateInAndStatusIn(
        UUID staffId,
        Collection<LocalDate> dates,
        Collection<StaffShiftStatus> statuses
    );

    List<StaffShift> findByShiftDateBetweenOrderByShiftDateAscStartTimeAsc(
        LocalDate startDate,
        LocalDate endDate
    );

    /**
     * QA r112 R112-03: the shifts still to come that a deactivation cancels: scheduled, at this hospital, starting
     * after {@code time} on {@code today} or on a later day (the hospital's clock).
     */
    @Query("SELECT s FROM StaffShift s WHERE s.staff.id = :staffId AND s.hospital.id = :hospitalId"
        + " AND s.status = com.example.hms.enums.StaffShiftStatus.SCHEDULED"
        + " AND (s.shiftDate > :today OR (s.shiftDate = :today AND s.startTime > :time))"
        + " ORDER BY s.shiftDate ASC, s.startTime ASC")
    List<StaffShift> findUpcomingScheduled(@Param("staffId") UUID staffId, @Param("hospitalId") UUID hospitalId,
                                           @Param("today") LocalDate today, @Param("time") LocalTime time);

    /**
     * QA r112 R112-03: cancels those shifts in one conditional statement on the rows as they are now, writing only
     * the columns a cancellation owns; a shift completed or cancelled meanwhile is left as it is. Repeating it
     * changes nothing.
     */
    @org.springframework.data.jpa.repository.Modifying(flushAutomatically = true)
    @Query("UPDATE StaffShift s SET s.status = com.example.hms.enums.StaffShiftStatus.CANCELLED,"
        + " s.cancellationReason = :reason, s.statusChangedAt = :now, s.updatedAt = :now"
        + " WHERE s.staff.id = :staffId AND s.hospital.id = :hospitalId"
        + " AND s.status = com.example.hms.enums.StaffShiftStatus.SCHEDULED"
        + " AND (s.shiftDate > :today OR (s.shiftDate = :today AND s.startTime > :time))")
    int cancelUpcomingScheduled(@Param("staffId") UUID staffId, @Param("hospitalId") UUID hospitalId,
                                @Param("today") LocalDate today, @Param("time") LocalTime time,
                                @Param("reason") String reason, @Param("now") java.time.LocalDateTime now);

    /** Hospital-scoped shifts for a specific date (includes all statuses). */
    List<StaffShift> findByHospital_IdAndShiftDate(UUID hospitalId, LocalDate shiftDate);

    /**
     * Review of #1739 (Rex): whose shift it is, read before anything else of it, so a write locks that staff row
     * first and then reads the shift as it is under the lock (never a copy read before a deactivation committed).
     */
    @Query("SELECT s.staff.id FROM StaffShift s WHERE s.id = :id")
    java.util.Optional<java.util.UUID> findStaffIdById(@Param("id") java.util.UUID id);

    /**
     * Review of #1739: {@link #findStaffIdById} at one hospital only. A shift of another hospital names no staff row,
     * so a write acting at this hospital takes no lock on another hospital's staff.
     */
    @Query("SELECT s.staff.id FROM StaffShift s WHERE s.id = :id AND s.hospital.id = :hospitalId")
    java.util.Optional<java.util.UUID> findStaffIdByIdAndHospitalId(@Param("id") java.util.UUID id,
                                                                     @Param("hospitalId") java.util.UUID hospitalId);
}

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

    /**
     * Detects overlapping shifts on the same date for the same staff member.
     *
     * <p>Handles cross-midnight shifts (endTime &lt; startTime) correctly by splitting the check
     * into four cases:
     * <ol>
     *   <li>Both existing and new shift are same-day (start &lt; end): classic interval overlap</li>
     *   <li>Existing is cross-midnight, new is same-day: new start falls within the existing window</li>
     *   <li>Existing is same-day, new is cross-midnight: existing window overlaps new start portion</li>
     *   <li>Both are cross-midnight: they always overlap (both span midnight)</li>
     * </ol>
     */
    @Query("SELECT CASE WHEN COUNT(s) > 0 THEN true ELSE false END " +
           "FROM StaffShift s " +
           "WHERE s.staff.id = :staffId " +
           "AND s.shiftDate = :shiftDate " +
           "AND s.status <> com.example.hms.enums.StaffShiftStatus.CANCELLED " +
           "AND (:excludeId IS NULL OR s.id <> :excludeId) " +
           "AND (" +
           "  (s.startTime < s.endTime AND :startTime < :endTime AND s.startTime < :endTime AND s.endTime > :startTime) " +
           "  OR (s.startTime >= s.endTime AND :startTime < :endTime AND (:startTime >= s.startTime OR :endTime <= s.endTime)) " +
           "  OR (s.startTime < s.endTime AND :startTime >= :endTime AND (s.startTime >= :startTime OR s.endTime <= :endTime)) " +
           "  OR (s.startTime >= s.endTime AND :startTime >= :endTime)" +
           ")")
    boolean existsOverlappingShift(@Param("staffId") UUID staffId,
                                   @Param("shiftDate") LocalDate shiftDate,
                                   @Param("startTime") LocalTime startTime,
                                   @Param("endTime") LocalTime endTime,
                                   @Param("excludeId") UUID excludeId);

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

    @Query("SELECT s FROM StaffShift s " +
           "WHERE s.staff.id = :staffId " +
           "AND s.shiftDate BETWEEN :startDate AND :endDate " +
           "AND s.status <> com.example.hms.enums.StaffShiftStatus.CANCELLED")
    List<StaffShift> findActiveShiftsBetween(@Param("staffId") UUID staffId,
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
}

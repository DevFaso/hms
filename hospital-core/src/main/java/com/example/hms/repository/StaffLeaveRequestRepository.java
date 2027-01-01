package com.example.hms.repository;

import com.example.hms.enums.StaffLeaveStatus;
import com.example.hms.model.StaffLeaveRequest;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface StaffLeaveRequestRepository extends JpaRepository<StaffLeaveRequest, UUID> {

    @Query("SELECT CASE WHEN COUNT(l) > 0 THEN true ELSE false END " +
           "FROM StaffLeaveRequest l " +
           "WHERE l.staff.id = :staffId " +
           "AND (:excludeId IS NULL OR l.id <> :excludeId) " +
           "AND l.status IN :statuses " +
           "AND l.endDate >= :startDate " +
           "AND l.startDate <= :endDate")
    boolean existsOverlappingLeave(@Param("staffId") UUID staffId,
                                   @Param("startDate") LocalDate startDate,
                                   @Param("endDate") LocalDate endDate,
                                   @Param("statuses") Collection<StaffLeaveStatus> statuses,
                                   @Param("excludeId") UUID excludeId);

    /** The staff member's leaves in one of {@code statuses} that touch the days {@code startDate}..{@code endDate}. */
    @Query("SELECT l FROM StaffLeaveRequest l " +
           "WHERE l.staff.id = :staffId " +
           "AND l.status IN :statuses " +
           "AND l.endDate >= :startDate " +
           "AND l.startDate <= :endDate")
    List<StaffLeaveRequest> findOverlapping(@Param("staffId") UUID staffId,
                                            @Param("startDate") LocalDate startDate,
                                            @Param("endDate") LocalDate endDate,
                                            @Param("statuses") Collection<StaffLeaveStatus> statuses);

    /*
     * Review of #1870: the lists of leaves read those that touch the window (begun on or before its last day,
     * not over before its first), not those that begin inside it: a long leave under way stays listed, so it
     * can still be ended early.
     */
    @Query("SELECT l FROM StaffLeaveRequest l WHERE l.hospital.id = :hospitalId " +
           "AND l.startDate <= :endDate AND (l.endDate IS NULL OR l.endDate >= :startDate) ORDER BY l.startDate ASC")
    List<StaffLeaveRequest> findTouchingAtHospital(
        @Param("hospitalId") UUID hospitalId,
        @Param("startDate") LocalDate startDate,
        @Param("endDate") LocalDate endDate
    );

    @Query("SELECT l FROM StaffLeaveRequest l WHERE l.staff.id = :staffId " +
           "AND l.startDate <= :endDate AND (l.endDate IS NULL OR l.endDate >= :startDate) ORDER BY l.startDate ASC")
    List<StaffLeaveRequest> findTouchingOfStaff(
        @Param("staffId") UUID staffId,
        @Param("startDate") LocalDate startDate,
        @Param("endDate") LocalDate endDate
    );

    @Query("SELECT l FROM StaffLeaveRequest l WHERE l.department.id = :departmentId " +
           "AND l.startDate <= :endDate AND (l.endDate IS NULL OR l.endDate >= :startDate) ORDER BY l.startDate ASC")
    List<StaffLeaveRequest> findTouchingInDepartment(
        @Param("departmentId") UUID departmentId,
        @Param("startDate") LocalDate startDate,
        @Param("endDate") LocalDate endDate
    );

    List<StaffLeaveRequest> findByStatusInAndHospital_IdOrderByStartDateAsc(
        Collection<StaffLeaveStatus> statuses,
        UUID hospitalId
    );

    @EntityGraph(attributePaths = {"staff", "staff.user", "hospital", "department", "requestedBy", "reviewedBy"})
    Optional<StaffLeaveRequest> findDetailedById(UUID id);

    /**
     * Review of #1870: the request's row, locked until the transaction ends. A decision and a cancellation each
     * take it before reading the state, so the second of two at once reads what the first wrote.
     */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT l FROM StaffLeaveRequest l WHERE l.id = :id")
    Optional<StaffLeaveRequest> findLockedById(@Param("id") UUID id);

    @Query("SELECT l FROM StaffLeaveRequest l " +
           "WHERE l.staff.id = :staffId " +
           "AND l.status IN :statuses " +
           "AND l.endDate >= :targetDate " +
           "AND l.startDate <= :targetDate")
    List<StaffLeaveRequest> findLeavesOverlappingDate(@Param("staffId") UUID staffId,
                                                     @Param("targetDate") LocalDate targetDate,
                                                     @Param("statuses") Collection<StaffLeaveStatus> statuses);

    @Query("SELECT l FROM StaffLeaveRequest l " +
           "WHERE l.startDate <= :endDate AND (l.endDate IS NULL OR l.endDate >= :startDate) ORDER BY l.startDate ASC")
    List<StaffLeaveRequest> findTouchingAnywhere(
        @Param("startDate") LocalDate startDate,
        @Param("endDate") LocalDate endDate
    );

    @Query("SELECT COUNT(DISTINCT l.staff.id) FROM StaffLeaveRequest l WHERE l.hospital.id = :hospitalId "
        + "AND l.status = com.example.hms.enums.StaffLeaveStatus.APPROVED "
        + "AND l.startDate <= :toDate AND (l.endDate IS NULL OR l.endDate >= :fromDate)")
    long countStaffOnApprovedLeave(@Param("hospitalId") UUID hospitalId,
                                   @Param("fromDate") LocalDate fromDate,
                                   @Param("toDate") LocalDate toDate);
}

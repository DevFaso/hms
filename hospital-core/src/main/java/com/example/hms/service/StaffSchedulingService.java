package com.example.hms.service;

import com.example.hms.payload.dto.BulkShiftRequestDTO;
import com.example.hms.payload.dto.BulkShiftResultDTO;
import com.example.hms.payload.dto.StaffLeaveDecisionDTO;
import com.example.hms.payload.dto.StaffLeaveRequestDTO;
import com.example.hms.payload.dto.StaffLeaveResponseDTO;
import com.example.hms.payload.dto.StaffShiftRequestDTO;
import com.example.hms.payload.dto.StaffShiftResponseDTO;
import com.example.hms.payload.dto.StaffShiftStatusUpdateDTO;

import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

public interface StaffSchedulingService {

    /** The roles that may ask for a leave: those of the gate of {@code POST /staff/scheduling/leaves}. */
    List<String> LEAVE_REQUEST_ROLES = List.of("HOSPITAL_ADMIN", "DOCTOR", "NURSE", "MIDWIFE", "STAFF",
        "RECEPTIONIST", "PHARMACIST", "RADIOLOGIST", "LAB_SCIENTIST");

    /** The roles that may approve or refuse a leave: those of the gate of the decision endpoint. */
    List<String> LEAVE_DECISION_ROLES = List.of("HOSPITAL_ADMIN", "DOCTOR", "NURSE", "MIDWIFE");

    /** The roles that may cancel a leave: those of the gate of the cancellation endpoint. */
    List<String> LEAVE_CANCELLATION_ROLES = LEAVE_REQUEST_ROLES;

    StaffShiftResponseDTO scheduleShift(StaffShiftRequestDTO dto, Locale locale);

    /**
     * Bulk-schedule recurring shifts over a date range filtered by day-of-week.
     *
     * <p>When {@code dto.skipConflicts()} is {@code true} each conflicting date
     * is skipped silently and reported in {@link BulkShiftResultDTO#skipped()}.
     * When {@code false} the first conflict aborts the entire batch.
     */
    BulkShiftResultDTO bulkScheduleShifts(BulkShiftRequestDTO dto, Locale locale);

    /** QA D878: true when the caller's shift-planning writes for others can succeed (administrator or department head). */
    boolean canManageSchedules();

    /**
     * Whether the caller may ask for a leave where the request acts: they hold one of
     * {@link #LEAVE_REQUEST_ROLES} there themselves (never a platform administrator's inherited role, never a
     * support session). The portal offers "Request leave" only then.
     */
    boolean canRequestLeave();

    StaffShiftResponseDTO updateShift(UUID shiftId, StaffShiftRequestDTO dto, Locale locale);

    StaffShiftResponseDTO updateShiftStatus(UUID shiftId, StaffShiftStatusUpdateDTO dto, Locale locale);

    List<StaffShiftResponseDTO> findShifts(UUID hospitalId,
                                           UUID departmentId,
                                           UUID staffId,
                                           LocalDate startDate,
                                           LocalDate endDate,
                                           Locale locale);

    StaffLeaveResponseDTO requestLeave(StaffLeaveRequestDTO dto, Locale locale);

    StaffLeaveResponseDTO decideLeave(UUID leaveId, StaffLeaveDecisionDTO dto, Locale locale);

    /** Cancels the request whatever its state among those that can be cancelled. */
    default StaffLeaveResponseDTO cancelLeave(UUID leaveId, Locale locale) {
        return cancelLeave(leaveId, null, locale);
    }

    /**
     * Cancels the request, or withdraws the approved leave. With {@code expectedStatus}, only when the request is
     * still in that state: one decided since the caller was shown it is refused, so nobody withdraws an approved
     * leave believing they cancel a pending request.
     */
    default StaffLeaveResponseDTO cancelLeave(UUID leaveId, com.example.hms.enums.StaffLeaveStatus expectedStatus,
                                              Locale locale) {
        return cancelLeave(leaveId, expectedStatus, null, locale);
    }

    /**
     * As above and, with {@code expectedKind}, only when the cancellation is still the act the caller confirmed
     * (cancel the request, cancel the approved leave, or end it early) on the server's date: a leave that started
     * since it was shown is not cancelled whole by someone who confirmed something else, nor the reverse.
     */
    StaffLeaveResponseDTO cancelLeave(UUID leaveId, com.example.hms.enums.StaffLeaveStatus expectedStatus,
                                      com.example.hms.enums.StaffLeaveCancellationKind expectedKind, Locale locale);

    List<StaffLeaveResponseDTO> findLeaves(UUID hospitalId,
                                           UUID departmentId,
                                           UUID staffId,
                                           LocalDate startDate,
                                           LocalDate endDate,
                                           Locale locale);
}

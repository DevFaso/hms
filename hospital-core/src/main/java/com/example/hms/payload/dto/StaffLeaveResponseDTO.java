package com.example.hms.payload.dto;

import com.example.hms.enums.StaffLeaveStatus;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.UUID;

/**
 * A leave request as one reader sees it.
 *
 * <p>Finding SCH1 (owner's policy of 2026-12-10): why a colleague is away is theirs. {@code leaveType}
 * is the real type (a {@code StaffLeaveType} name) only for the person on leave, whoever filed the request, and
 * those who decide it or administer the hospital; every other reader of the planning gets
 * {@link #NEUTRAL_LEAVE_TYPE} (« Absence ») and neither the reason nor the manager's note.
 *
 * <p>{@code canDecide} and {@code canCancel} say whether this reader's approval or refusal, and their
 * cancellation, of this request would be accepted now: the portal offers an action only then.
 */
public record StaffLeaveResponseDTO(
    UUID id,
    UUID staffId,
    String staffName,
    String staffRole,
    UUID hospitalId,
    String hospitalName,
    UUID departmentId,
    String departmentName,
    String leaveType,
    StaffLeaveStatus status,
    LocalDate startDate,
    LocalDate endDate,
    LocalTime startTime,
    LocalTime endTime,
    boolean requiresCoverage,
    String reason,
    String managerNote,
    UUID requestedByUserId,
    String requestedByName,
    UUID reviewedByUserId,
    String reviewedByName,
    LocalDateTime reviewedAt,
    LocalDateTime createdAt,
    LocalDateTime updatedAt,
    boolean canDecide,
    boolean canCancel
) {

    /** What a reader who may not know why reads in place of the leave type. */
    public static final String NEUTRAL_LEAVE_TYPE = "ABSENCE";
}

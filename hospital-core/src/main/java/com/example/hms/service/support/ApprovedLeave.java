package com.example.hms.service.support;

import com.example.hms.enums.StaffLeaveStatus;
import com.example.hms.model.StaffLeaveRequest;
import com.example.hms.repository.StaffLeaveRequestRepository;
import com.example.hms.repository.StaffShiftRepository;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * A practitioner's approved leave, as the slot inventory reads it: no slot is put on sale inside it, and a free
 * slot already published inside it is closed.
 *
 * <p>The same reading of a leave as the rota's shift check ({@code StaffSchedulingServiceImpl.ensureNoLeaveConflict}):
 * a leave with no hours holds each of its days whole; a part-day leave holds its hours on each of its days, into
 * the next day when it runs past midnight. Only an APPROVED leave counts: a request still pending closes nothing.
 */
public final class ApprovedLeave {

    /**
     * The reason written on a free slot closed because its practitioner is on approved leave. Reserved: a slot
     * closed by hand may not carry it, so generation reopens these (and only these) once the leave no longer
     * covers them.
     */
    public static final String BLOCKED_REASON = "Practitioner on approved leave";

    private static final Set<StaffLeaveStatus> APPROVED = Set.of(StaffLeaveStatus.APPROVED);

    private ApprovedLeave() {
    }

    /**
     * The practitioner's approved leaves at {@code hospitalId} that touch the days {@code from}..{@code to} (or
     * the day before). Review of #1864: a leave belongs to the hospital it was asked at. A staff record moved to
     * another hospital keeps its id, and a leave approved at the old one closes nothing at the new one.
     */
    public static List<StaffLeaveRequest> touching(StaffLeaveRequestRepository leaves, UUID staffId, UUID hospitalId,
                                                   LocalDate from, LocalDate to) {
        if (leaves == null || staffId == null || hospitalId == null || from == null || to == null) {
            return List.of();
        }
        // A day back: a part-day leave that runs past midnight reaches into the first day.
        List<StaffLeaveRequest> found = leaves.findOverlapping(staffId, from.minusDays(1), to, APPROVED);
        if (found == null) {
            return List.of();
        }
        return found.stream()
            .filter(leave -> leave.getHospital() != null && hospitalId.equals(leave.getHospital().getId()))
            .toList();
    }

    /** Whether any of these leaves holds part of {@code start}..{@code end}. */
    public static boolean covers(List<StaffLeaveRequest> leaves, LocalDateTime start, LocalDateTime end) {
        if (leaves == null || leaves.isEmpty() || start == null || end == null) {
            return false;
        }
        for (StaffLeaveRequest leave : leaves) {
            if (leave.getStartDate() == null || leave.getEndDate() == null) {
                continue;
            }
            LocalDate first = later(leave.getStartDate(), start.toLocalDate().minusDays(1));
            LocalDate last = earlier(leave.getEndDate(), end.toLocalDate());
            for (LocalDate day = first; !day.isAfter(last); day = day.plusDays(1)) {
                boolean fullDay = leave.getStartTime() == null || leave.getEndTime() == null;
                LocalDateTime from = fullDay ? day.atStartOfDay() : day.atTime(leave.getStartTime());
                LocalDateTime until = fullDay ? day.plusDays(1).atStartOfDay()
                    : StaffShiftRepository.shiftEnd(day, leave.getStartTime(), leave.getEndTime());
                if (com.example.hms.service.AppointmentSlotRules.overlaps(from, until, start, end)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static LocalDate later(LocalDate a, LocalDate b) {
        return a.isAfter(b) ? a : b;
    }

    private static LocalDate earlier(LocalDate a, LocalDate b) {
        return a.isBefore(b) ? a : b;
    }
}

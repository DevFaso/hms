package com.example.hms.enums;

import java.time.LocalDate;

/**
 * What cancelling a leave request does on a given day, decided in one place and on the server's date.
 *
 * <p>Review of #1870: the portal chose between « cancel the leave » and « end it early » from the browser's date
 * while the server acted on its own, so on a PC with a wrong clock (or around midnight) a person confirmed one act
 * and got the other. The server now says the kind with each leave, the portal shows that one and sends it back with
 * the confirmation, and the cancellation is refused when it is no longer the act the server would do.
 */
public enum StaffLeaveCancellationKind {
    /** A pending request is cancelled. */
    CANCEL_REQUEST,
    /** An approved leave not started yet (or starting today) is cancelled whole. */
    CANCEL_APPROVED,
    /** An approved leave under way stays approved and ends the day before. */
    END_EARLY;

    /**
     * The act a cancellation of this leave is on {@code today}, or null when it cannot be cancelled (refused,
     * cancelled already, or approved and over).
     */
    public static StaffLeaveCancellationKind on(StaffLeaveStatus status, LocalDate startDate, LocalDate endDate,
                                                LocalDate today) {
        if (status == StaffLeaveStatus.PENDING) {
            return CANCEL_REQUEST;
        }
        if (status != StaffLeaveStatus.APPROVED || (endDate != null && endDate.isBefore(today))) {
            return null;
        }
        return startDate != null && startDate.isBefore(today) ? END_EARLY : CANCEL_APPROVED;
    }
}

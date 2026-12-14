package com.example.hms.enums;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

/**
 * Where an open release-of-information request stands against its internal response target
 * ({@code due_on}, 30 days by default). Computed on the server from the application clock so the web
 * portal and any other client agree. The target is an internal one, never a statutory deadline.
 *
 * <ul>
 *   <li>{@link #ON_TRACK}: more than {@link #SOON_DAYS} days left.</li>
 *   <li>{@link #DUE_SOON}: {@link #SOON_DAYS} days left or fewer, up to and including the target day.</li>
 *   <li>{@link #OVERDUE}: the target day is past and the request is still open.</li>
 * </ul>
 */
public enum RoiDueStatus {
    ON_TRACK,
    DUE_SOON,
    OVERDUE;

    /** The reminder and the « échéance proche » mark start this many days before the target. */
    public static final int SOON_DAYS = 7;

    /**
     * The status of a request, or {@code null} when it has none: a closed request (decided or cancelled) is
     * never late, and a legacy row has no target.
     */
    public static RoiDueStatus of(RoiRequestStatus status, LocalDate dueOn, LocalDate today) {
        if (status != RoiRequestStatus.PENDING || dueOn == null || today == null) {
            return null;
        }
        if (today.isAfter(dueOn)) {
            return OVERDUE;
        }
        return ChronoUnit.DAYS.between(today, dueOn) <= SOON_DAYS ? DUE_SOON : ON_TRACK;
    }
}

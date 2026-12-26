package com.example.hms.service.support;

import com.example.hms.exception.FieldBusinessException;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;

/**
 * QA R116 RT2-L5 class: a step of an order (a specimen collected, a culture
 * collected, an imaging study performed) cannot have happened before the order
 * was placed. The specimen API took a collection at 09:09 on an order placed at
 * 09:10, and the drawer then read « Demandée 09:10 … Prélevée 09:09 ».
 *
 * <p>Every write that takes such a time from a request checks it here, so the
 * rule is one rule (guard: {@code OrderTimelineGuardTest}). A time the server
 * stamps itself ({@code now()}) needs no check.
 */
public final class OrderTimeline {

    private OrderTimeline() {
    }

    /**
     * Refuses (400 on {@code field}) a step dated before the order it belongs to.
     * Compared to the minute: a time typed in a form carries no seconds, so a
     * collection entered as 09:10 on an order placed at 09:10:42 is the same
     * minute, not a minute early. Nothing to check when either time is unknown.
     *
     * @param stepAt     when the request says the step happened
     * @param orderedAt  when the order was placed
     * @param field      the request property the refusal names
     * @param messageKey the translated reason (EN/FR/ES)
     * @see #reasonBeforeOrder for a sample, which may have been collected first
     */
    public static void refuseBeforeOrder(LocalDateTime stepAt, LocalDateTime orderedAt, String field,
                                         String messageKey) {
        if (stepAt != null && orderedAt != null && stepAt.isBefore(orderedAt.truncatedTo(ChronoUnit.MINUTES))) {
            throw new FieldBusinessException(field, messageKey);
        }
    }

    /** The request property and the column of a sample's reason. */
    public static final String REASON_FIELD = "collectedBeforeOrderReason";
    static final String REASON_REQUIRED = "lab.specimen.collectedBeforeOrder";
    static final String REASON_LENGTH = "lab.specimen.beforeOrderReasonLength";
    static final int REASON_MIN = 3;
    static final int REASON_MAX = 500;

    /**
     * Owner decision: a sample is often drawn first and its order entered afterwards (an emergency, a ward round),
     * so a collection dated before the order is accepted with a short reason, and refused on {@code collectedAt}
     * without one. Compared to the minute, as above.
     *
     * @return the reason to store, trimmed; null when the collection does not precede the order (a reason sent
     *         with an ordinary time explains nothing and is not kept)
     */
    public static String reasonBeforeOrder(LocalDateTime collectedAt, LocalDateTime orderedAt, String reason) {
        if (collectedAt == null || orderedAt == null
                || !collectedAt.isBefore(orderedAt.truncatedTo(ChronoUnit.MINUTES))) {
            return null;
        }
        String given = reason == null ? "" : reason.trim();
        if (given.isEmpty()) {
            throw new FieldBusinessException("collectedAt", REASON_REQUIRED);
        }
        if (given.length() < REASON_MIN || given.length() > REASON_MAX) {
            throw new FieldBusinessException(REASON_FIELD, REASON_LENGTH);
        }
        return given;
    }
}

package com.example.hms.service.billing.claim;

import com.example.hms.exception.FieldBusinessException;
import com.example.hms.model.InsurerClaimBatch;
import com.example.hms.utility.DisplayDates;

import java.time.LocalDate;

/**
 * QA D4850, D4851 (r82): the one place every date typed on the claims path is checked against the care it covers.
 *
 * <ul>
 *   <li>A bordereau is <b>sent</b> once its period is over, so from the day after its last day (QA D6206, D6311:
 *       care is still given on that last day), on or after the last care it claims (the discharge day of a stay),
 *       never in the future: on submission and when finance corrects the send date.</li>
 *   <li>Every act it claims is dated in its period ({@link #inPeriod}): the period is that of the care (the service
 *       date; the discharge day of a stay), never the invoice date.</li>
 *   <li>The payer <b>receives</b> it, <b>pays</b> for it and <b>decides</b> a refusal on or after the day it was sent,
 *       never in the future.</li>
 * </ul>
 *
 * The ageing and the reconciliation run from the send date, so a back-dated send would move money between the age
 * columns the day the care is given.
 */
final class InsurerClaimDates {

    static final String IN_FUTURE = "billing.claim.dateInFuture";

    private InsurerClaimDates() {
    }

    /**
     * A send date for a bordereau of period [.., {@code periodTo}] whose latest care is {@code lastCare} (null when
     * none is known): refused under {@code field} when it is in the future, on or before the period's last day (the
     * period is not over until that day is) or before that care.
     */
    static void requireSendDate(LocalDate submittedOn, LocalDate today, LocalDate periodTo, LocalDate lastCare,
                                String field) {
        if (submittedOn.isAfter(today)) {
            throw new FieldBusinessException(field, IN_FUTURE);
        }
        if (periodTo != null && !submittedOn.isAfter(periodTo)) {
            throw new FieldBusinessException(field, "billing.claim.sentBeforePeriodEnd", DisplayDates.date(periodTo));
        }
        if (lastCare != null && submittedOn.isBefore(lastCare)) {
            throw new FieldBusinessException(field, "billing.claim.sentBeforeCare", DisplayDates.date(lastCare));
        }
    }

    /**
     * A day the payer acted on a sent bordereau (received it, paid it, decided a refusal): refused under
     * {@code field} with {@code beforeSentKey} when it is before the bordereau was sent, and when it is in the future.
     * The message of {@code beforeSentKey} takes the bordereau's number and its send date.
     */
    static void requirePayerDay(LocalDate payerDay, LocalDate today, InsurerClaimBatch batch, String field,
                                String beforeSentKey) {
        if (payerDay.isAfter(today)) {
            throw new FieldBusinessException(field, IN_FUTURE);
        }
        if (batch.getSubmittedOn() != null && payerDay.isBefore(batch.getSubmittedOn())) {
            throw new FieldBusinessException(field, beforeSentKey, batch.getNumber(),
                DisplayDates.date(batch.getSubmittedOn()));
        }
    }

    /**
     * QA D6206, D6311 (r94): whether the claim day of an act ({@code claimDay}, the service date; the discharge day of
     * a stay) is in the period [{@code periodFrom}, {@code periodTo}]. An act with no claim day is not.
     */
    static boolean inPeriod(LocalDate claimDay, LocalDate periodFrom, LocalDate periodTo) {
        return claimDay != null && periodFrom != null && periodTo != null
            && !claimDay.isBefore(periodFrom) && !claimDay.isAfter(periodTo);
    }

    /** The later of two days, either may be null. */
    static LocalDate latest(LocalDate first, LocalDate second) {
        if (first == null) {
            return second;
        }
        return second == null || !second.isAfter(first) ? first : second;
    }

    /** The earlier of two days, either may be null. */
    static LocalDate earliest(LocalDate first, LocalDate second) {
        if (first == null) {
            return second;
        }
        return second == null || !second.isBefore(first) ? first : second;
    }
}

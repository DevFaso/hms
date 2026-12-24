package com.example.hms.service.support;

import com.example.hms.exception.FieldBusinessException;
import com.example.hms.validation.NotInClinicalFutureValidator;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * QA R117 RT-F-02: a stay is opened when the patient is admitted, never ahead of time. The product has no
 * planned stay (every path that builds an {@code Admission} opens it ACTIVE), so an admission time in the
 * future is a typing error, and it let the stay be discharged before it had begun. The tolerance is the one
 * every clinical timestamp has ({@link NotInClinicalFutureValidator#CLOCK_SKEW}).
 *
 * <p>The other half of the rule, a stay never ends before it began, is the entity's for a time this server
 * reads from its own clock ({@code Admission.endNotBeforeAdmission}), and this class's for a day or a time
 * somebody types (QA R117 RT-K: a discharge summary dated before the admission was saved): the discharge day
 * and time of a summary, the expected discharge of an admission. {@code AdmissionCreationGuardTest} holds every
 * path to the first, {@code StayEndWriterGuardTest} every writer of a typed end.</p>
 */
public final class StayTimeRule {

    /** The request property the refusal is about. */
    public static final String FIELD = "admissionDateTime";

    /** The message of a typed end that precedes the start; its argument is the day the stay began. */
    public static final String END_BEFORE_START = "stay.end.beforeStart";

    private StayTimeRule() {
    }

    /** True when the day a stay is said to end is before the day it began. A missing value is not. */
    public static boolean endsBeforeStart(LocalDate endDay, LocalDateTime startedAt) {
        return endDay != null && startedAt != null && endDay.isBefore(startedAt.toLocalDate());
    }

    /** True when the time a stay is said to end is before the time it began, by any margin. A missing value is not. */
    public static boolean endsBeforeStart(LocalDateTime endsAt, LocalDateTime startedAt) {
        return endsAt != null && startedAt != null && endsAt.isBefore(startedAt);
    }

    /** Refuses, on {@code field}, a typed end day earlier than the day the stay (or the visit) began. */
    public static void requireEndNotBeforeStart(String field, LocalDate endDay, LocalDateTime startedAt) {
        if (endsBeforeStart(endDay, startedAt)) {
            throw new FieldBusinessException(field, END_BEFORE_START,
                com.example.hms.utility.DisplayDates.date(startedAt.toLocalDate()));
        }
    }

    /** Refuses, on {@code field}, a typed end time earlier than the time the stay began. */
    public static void requireEndNotBeforeStart(String field, LocalDateTime endsAt, LocalDateTime startedAt) {
        if (endsBeforeStart(endsAt, startedAt)) {
            throw new FieldBusinessException(field, END_BEFORE_START,
                com.example.hms.utility.DisplayDates.date(startedAt.toLocalDate()));
        }
    }

    /** True when {@code admittedAt} lies in the future, beyond the tolerated clock lead. Null is not. */
    public static boolean opensInFuture(LocalDateTime admittedAt) {
        return !NotInClinicalFutureValidator.isAllowed(admittedAt, Clock.systemDefaultZone());
    }

    /** Refuses, on the admission time field, a stay that would open in the future. */
    public static void requireNotOpenedInFuture(LocalDateTime admittedAt) {
        if (opensInFuture(admittedAt)) {
            throw new FieldBusinessException(FIELD, "clinical.timestamp.future");
        }
    }
}

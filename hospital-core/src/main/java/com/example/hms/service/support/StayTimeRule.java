package com.example.hms.service.support;

import com.example.hms.exception.FieldBusinessException;
import com.example.hms.validation.NotInClinicalFutureValidator;

import java.time.Clock;
import java.time.LocalDateTime;

/**
 * QA R117 RT-F-02: a stay is opened when the patient is admitted, never ahead of time. The product has no
 * planned stay (every path that builds an {@code Admission} opens it ACTIVE), so an admission time in the
 * future is a typing error, and it let the stay be discharged before it had begun. The tolerance is the one
 * every clinical timestamp has ({@link NotInClinicalFutureValidator#CLOCK_SKEW}).
 *
 * <p>The other half of the rule, a stay never ends before it began, is the entity's:
 * {@code Admission.endNotBeforeAdmission}. {@code AdmissionCreationGuardTest} holds every path to both.</p>
 */
public final class StayTimeRule {

    /** The request property the refusal is about. */
    public static final String FIELD = "admissionDateTime";

    private StayTimeRule() {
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

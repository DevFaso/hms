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
 * <p>Review of #1802, the clock. A zone-less time is read here as everywhere else in the server: against
 * the server's own clock and zone (the shared validator, {@code LocalDateTime.now()} for every time the
 * server writes, the shared {@code Clock} bean). The portal sends such times in UTC, so the two agree when
 * the server runs in UTC, which {@code HmsApplication.main} sets before anything else. This rule keeps to the shared source
 * on purpose: read in UTC here alone, it would disagree, on a server that is not in UTC, with the admission
 * and discharge times that same server stamps. The zone is one decision for the whole server, not this
 * rule's.</p>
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

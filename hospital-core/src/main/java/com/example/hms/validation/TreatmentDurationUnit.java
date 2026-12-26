package com.example.hms.validation;

import jakarta.validation.Constraint;
import jakarta.validation.Payload;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * QA R108-03: a treatment duration states its unit. « 3 » was stored as typed and shown as « Durée du
 * traitement : 3 » on the patient's prescription; nothing says whether three days or three weeks was meant.
 * A bare count is refused ({@link com.example.hms.service.support.TreatmentDurations#isUnitless}); « 5 jours »,
 * "2 weeks" and the prescriber's own wording (« en continu ») pass. Blank is allowed (no duration recorded).
 * {@code TreatmentDurationDisplayGuardTest} holds every request field named {@code duration} to this constraint.
 */
@Target(ElementType.FIELD)
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = TreatmentDurationUnitValidator.class)
public @interface TreatmentDurationUnit {

    String message() default "{prescription.duration.unitRequired}";

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};
}

package com.example.hms.validation;

import jakarta.validation.Constraint;
import jakarta.validation.Payload;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * QA R97-28 / D1371 class: the colleague named to witness a controlled dose must be someone other than the
 * caller, an active nurse, midwife or doctor of the hospital the request acts at. Checked here, with every
 * other refusal of the body, on the annotated field, so a body that also lacks the witness's password or code
 * names the witness in the same answer. The service keeps its own check, which decides when no request is
 * being read.
 */
@Target(ElementType.FIELD)
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = AdministrationWitnessEligibleValidator.class)
public @interface AdministrationWitnessEligible {

    String message() default "{nurse.mar.witness.invalid}";

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};
}

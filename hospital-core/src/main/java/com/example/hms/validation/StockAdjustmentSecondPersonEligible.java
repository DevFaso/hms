package com.example.hms.validation;

import jakarta.validation.Constraint;
import jakarta.validation.Payload;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * QA R117-D-13 (D1371 class): the colleague named as the second person of a stock adjustment must be someone
 * other than the caller, with a current stock role at the hospital the request acts at. Checked here, with every
 * other refusal of the body, on the annotated field, so a body that also lacks the second person's password or
 * code names both at once. {@code StockAdjustmentSecondPerson} keeps the same check, which decides when no
 * request is being read.
 */
@Target(ElementType.FIELD)
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = StockAdjustmentSecondPersonEligibleValidator.class)
public @interface StockAdjustmentSecondPersonEligible {

    String message() default "{stockTransaction.secondPerson.invalid}";

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};
}

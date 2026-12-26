package com.example.hms.payload.dto.superadmin;

import jakarta.validation.Constraint;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import jakarta.validation.Payload;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.Currency;
import java.util.Locale;

@Target(ElementType.FIELD)
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = PlanCurrency.Validator.class)
public @interface PlanCurrency {
    String message() default "{subscription.plan.currency.invalid}";
    Class<?>[] groups() default {};
    Class<? extends Payload>[] payload() default {};

    class Validator implements ConstraintValidator<PlanCurrency, String> {
        @Override
        public boolean isValid(String value, ConstraintValidatorContext context) {
            if (value == null || value.isBlank()) return true; // @NotBlank owns the required message.
            try {
                Currency.getInstance(value.trim().toUpperCase(Locale.ROOT));
                return true;
            } catch (IllegalArgumentException invalid) {
                return false;
            }
        }
    }
}

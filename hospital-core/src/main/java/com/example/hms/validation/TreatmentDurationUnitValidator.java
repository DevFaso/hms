package com.example.hms.validation;

import com.example.hms.service.support.TreatmentDurations;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;

/** QA R108-03: a duration with its unit, other wording, or none; never a bare count. */
public class TreatmentDurationUnitValidator implements ConstraintValidator<TreatmentDurationUnit, String> {

    @Override
    public boolean isValid(String value, ConstraintValidatorContext context) {
        return !TreatmentDurations.isUnitless(value);
    }
}

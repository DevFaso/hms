package com.example.hms.validation;

import com.example.hms.service.pharmacy.StockAdjustmentSecondPerson;
import com.example.hms.utility.RoleValidator;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import org.springframework.beans.factory.ObjectProvider;

import java.util.UUID;

/**
 * The {@link StockAdjustmentSecondPersonEligible} check: the same "not the caller" and "a current stock role at
 * this hospital" tests as {@link StockAdjustmentSecondPerson#confirm}, with the same messages. Without the rule
 * or the caller's scope (a test slice, a validator built by hand, an unpinned caller) it says nothing and the
 * service check decides.
 */
public class StockAdjustmentSecondPersonEligibleValidator
        implements ConstraintValidator<StockAdjustmentSecondPersonEligible, UUID> {

    private static final String NOT_SELF = "{stockTransaction.secondPerson.notSelf}";

    private final ObjectProvider<StockAdjustmentSecondPerson> rule;
    private final ObjectProvider<RoleValidator> roles;

    /** Built by Spring's validator factory, with the beans when the context has them. */
    @org.springframework.beans.factory.annotation.Autowired
    public StockAdjustmentSecondPersonEligibleValidator(ObjectProvider<StockAdjustmentSecondPerson> rule,
                                                        ObjectProvider<RoleValidator> roles) {
        this.rule = rule;
        this.roles = roles;
    }

    /** Built by a plain Bean Validation factory: no beans, so the service check decides. */
    public StockAdjustmentSecondPersonEligibleValidator() {
        this.rule = null;
        this.roles = null;
    }

    @Override
    public boolean isValid(UUID secondPersonId, ConstraintValidatorContext context) {
        if (secondPersonId == null || rule == null || roles == null) {
            return true;
        }
        RoleValidator roleValidator = roles.getIfAvailable();
        StockAdjustmentSecondPerson secondPersons = rule.getIfAvailable();
        if (roleValidator == null || secondPersons == null) {
            return true;
        }
        UUID self;
        UUID hospitalId;
        try {
            self = roleValidator.getCurrentUserId();
            hospitalId = roleValidator.getCurrentHospitalId();
        } catch (RuntimeException noScope) {
            return true;
        }
        if (secondPersonId.equals(self)) {
            context.disableDefaultConstraintViolation();
            context.buildConstraintViolationWithTemplate(NOT_SELF).addConstraintViolation();
            return false;
        }
        return self == null || hospitalId == null || secondPersons.mayConfirm(secondPersonId, self, hospitalId);
    }
}

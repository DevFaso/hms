package com.example.hms.validation;

import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.service.emar.ControlledAdministrationWitness;
import com.example.hms.utility.RoleValidator;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.UUID;

/**
 * The {@link AdministrationWitnessEligible} check: the same "not the caller" and "an active nurse, midwife or
 * doctor of this hospital" tests as {@code ControlledAdministrationWitness#confirmWitness}, with the same
 * messages. Without the repository or the caller's scope (a test slice, a validator built by hand, an unpinned
 * caller), or when the request names its hospital itself, it says nothing and the service check decides.
 */
public class AdministrationWitnessEligibleValidator implements ConstraintValidator<AdministrationWitnessEligible, UUID> {

    private static final String NOT_SELF = "{nurse.mar.witness.notSelf}";

    private final ObjectProvider<UserRoleHospitalAssignmentRepository> assignments;
    private final ObjectProvider<RoleValidator> roles;

    /** Built by Spring's validator factory, with the beans when the context has them. */
    @org.springframework.beans.factory.annotation.Autowired
    public AdministrationWitnessEligibleValidator(ObjectProvider<UserRoleHospitalAssignmentRepository> assignments,
                                                  ObjectProvider<RoleValidator> roles) {
        this.assignments = assignments;
        this.roles = roles;
    }

    /** Built by a plain Bean Validation factory: no beans, so the service check decides. */
    public AdministrationWitnessEligibleValidator() {
        this.assignments = null;
        this.roles = null;
    }

    @Override
    public boolean isValid(UUID witnessId, ConstraintValidatorContext context) {
        if (witnessId == null || assignments == null || roles == null) {
            return true;
        }
        RoleValidator roleValidator = roles.getIfAvailable();
        UserRoleHospitalAssignmentRepository repository = assignments.getIfAvailable();
        if (roleValidator == null || repository == null) {
            return true;
        }
        UUID self;
        UUID hospitalId;
        try {
            self = roleValidator.getCurrentUserId();
            hospitalId = requestNamesItsHospital() ? null : roleValidator.getCurrentHospitalId();
        } catch (RuntimeException noScope) {
            return true;
        }
        if (witnessId.equals(self)) {
            context.disableDefaultConstraintViolation();
            context.buildConstraintViolationWithTemplate(NOT_SELF).addConstraintViolation();
            return false;
        }
        return hospitalId == null
            || repository.existsActiveWitness(witnessId, hospitalId, ControlledAdministrationWitness.WITNESS_ROLE_CODES);
    }

    /** The endpoint takes an optional {@code hospitalId} parameter: the controller scopes it, not this check. */
    private static boolean requestNamesItsHospital() {
        return RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes request
            && request.getRequest().getParameter("hospitalId") != null;
    }
}

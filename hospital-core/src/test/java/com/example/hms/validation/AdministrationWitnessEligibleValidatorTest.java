package com.example.hms.validation;

import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.service.emar.ControlledAdministrationWitness;
import com.example.hms.utility.RoleValidator;
import jakarta.validation.ConstraintValidatorContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** QA R97-28: the bedside witness is refused with the body's other refusals, and silent when it cannot know. */
class AdministrationWitnessEligibleValidatorTest {

    private final UserRoleHospitalAssignmentRepository repository = mock(UserRoleHospitalAssignmentRepository.class);
    private final RoleValidator roleValidator = mock(RoleValidator.class);
    @SuppressWarnings("unchecked")
    private final ObjectProvider<UserRoleHospitalAssignmentRepository> repositories = mock(ObjectProvider.class);
    @SuppressWarnings("unchecked")
    private final ObjectProvider<RoleValidator> validators = mock(ObjectProvider.class);
    private final ConstraintValidatorContext context = mock(ConstraintValidatorContext.class);
    private final AdministrationWitnessEligibleValidator validator =
        new AdministrationWitnessEligibleValidator(repositories, validators);

    private final UUID self = UUID.randomUUID();
    private final UUID hospitalId = UUID.randomUUID();
    private final UUID witnessId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        when(repositories.getIfAvailable()).thenReturn(repository);
        when(validators.getIfAvailable()).thenReturn(roleValidator);
        when(roleValidator.getCurrentUserId()).thenReturn(self);
        when(roleValidator.getCurrentHospitalId()).thenReturn(hospitalId);
        when(context.buildConstraintViolationWithTemplate(any()))
            .thenReturn(mock(ConstraintValidatorContext.ConstraintViolationBuilder.class));
    }

    @AfterEach
    void tearDown() {
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void aClinicianOfTheHospitalIsAccepted() {
        when(repository.existsActiveWitness(witnessId, hospitalId, ControlledAdministrationWitness.WITNESS_ROLE_CODES))
            .thenReturn(true);

        assertThat(validator.isValid(witnessId, context)).isTrue();
    }

    @Test
    void someoneWhoIsNotAClinicianOfTheHospitalIsRefused() {
        assertThat(validator.isValid(witnessId, context)).isFalse();
    }

    @Test
    void theCallerIsRefusedWithTheNotSelfMessage() {
        assertThat(validator.isValid(self, context)).isFalse();

        verify(context).buildConstraintViolationWithTemplate("{nurse.mar.witness.notSelf}");
        verify(repository, never()).existsActiveWitness(any(), any(), any());
    }

    @Test
    void itSaysNothingWhenItCannotKnow() {
        assertThat(validator.isValid(null, context)).isTrue();
        assertThat(new AdministrationWitnessEligibleValidator().isValid(witnessId, context)).isTrue();

        when(roleValidator.getCurrentHospitalId()).thenReturn(null);
        assertThat(validator.isValid(witnessId, context)).isTrue();

        when(roleValidator.getCurrentUserId()).thenThrow(new IllegalStateException("no caller"));
        assertThat(validator.isValid(witnessId, context)).isTrue();

        when(validators.getIfAvailable()).thenReturn(null);
        assertThat(validator.isValid(witnessId, context)).isTrue();
        verify(repository, never()).existsActiveWitness(any(), any(), any());
    }

    @Test
    void aRequestThatNamesItsHospitalIsLeftToTheService() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setParameter("hospitalId", UUID.randomUUID().toString());
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));

        assertThat(validator.isValid(witnessId, context)).isTrue();
        verify(repository, never()).existsActiveWitness(any(), any(), any());
    }

    @Test
    void aRequestWithoutTheParameterIsChecked() {
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()));

        assertThat(validator.isValid(witnessId, context)).isFalse();
    }
}

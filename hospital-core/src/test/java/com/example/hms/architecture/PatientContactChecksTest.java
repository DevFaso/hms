package com.example.hms.architecture;

import com.example.hms.controller.PatientController;
import com.example.hms.payload.dto.PatientRequestDTO;
import jakarta.validation.Valid;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.groups.Default;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;

import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The contact checks of a patient record ({@link PatientRequestDTO.HomeContacts}) are a group of their own, so a
 * full replace sent by another organisation (which reads them masked) is not refused on them. Every path that
 * creates a record checks them with the other fields; the full replace checks the other fields at the edge and the
 * contacts in the service, for the home organisation only.
 */
@DisplayName("A patient record's contact checks: on every create, and on a full replace by the home organisation")
class PatientContactChecksTest {

    private static final Validator VALIDATOR = Validation.buildDefaultValidatorFactory().getValidator();

    @Test
    @DisplayName("the create checks the contacts at the edge, with every other field")
    void theCreateChecksTheContacts() {
        Validated validated = body(PostMapping.class).getAnnotation(Validated.class);
        assertThat(validated).isNotNull();
        assertThat(validated.value()).contains(Default.class, PatientRequestDTO.HomeContacts.class);
    }

    @Test
    @DisplayName("the full replace checks every other field at the edge")
    void theReplaceChecksTheOtherFieldsAtTheEdge() {
        assertThat(body(PutMapping.class).isAnnotationPresent(Valid.class)).isTrue();
    }

    @Test
    @DisplayName("a masked phone and e-mail pass the edge checks and fail the contact checks")
    void theMasksFailOnlyTheContactChecks() {
        PatientRequestDTO masked = PatientRequestDTO.builder().firstName("Awa").lastName("Test")
            .dateOfBirth(LocalDate.of(1991, 3, 4)).gender("F").userId(UUID.randomUUID())
            .phoneNumberPrimary("+•••••••••34")
            .email("a•••@example.test").build();

        assertThat(VALIDATOR.validate(masked)).isEmpty();
        assertThat(VALIDATOR.validate(masked, PatientRequestDTO.HomeContacts.class))
            .extracting(violation -> violation.getPropertyPath().toString()).contains("phoneNumberPrimary");
    }

    private static Parameter body(Class<? extends java.lang.annotation.Annotation> mapping) {
        Method handler = Arrays.stream(PatientController.class.getDeclaredMethods())
            .filter(method -> method.isAnnotationPresent(mapping))
            .filter(method -> Arrays.stream(method.getParameters())
                .anyMatch(p -> p.isAnnotationPresent(RequestBody.class) && p.getType() == PatientRequestDTO.class))
            .findFirst().orElseThrow();
        return Arrays.stream(handler.getParameters())
            .filter(p -> p.isAnnotationPresent(RequestBody.class)).findFirst().orElseThrow();
    }
}

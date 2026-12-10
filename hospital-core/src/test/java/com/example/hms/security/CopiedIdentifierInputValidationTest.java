package com.example.hms.security;

import com.example.hms.model.*;
import com.example.hms.payload.dto.credential.UserRecoveryContactRequestDTO;
import jakarta.validation.Validation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.Arguments;
import java.util.stream.Stream;
import static org.assertj.core.api.Assertions.assertThat;

class CopiedIdentifierInputValidationTest {
    static Stream<Arguments> inputs() {
        return Stream.of(Arguments.of(UserRecoveryContact.class, "contactValue", 255),
            Arguments.of(UserRecoveryContactRequestDTO.class, "contactValue", 255),
            Arguments.of(PatientFamilyHistory.class, "relativeName", 200),
            Arguments.of(AdvanceDirective.class, "witnessName", 255),
            Arguments.of(EmailChangeRequest.class, "pendingEmail", 100),
            Arguments.of(PhoneOtpChallenge.class, "phoneNumber", 30));
    }
    @ParameterizedTest @MethodSource("inputs")
    void plaintextLimitsRemainEnforcedBeforeConversion(Class<?> type, String field, int limit) throws Exception {
        Object input = type.getDeclaredConstructor().newInstance();
        var properties = org.springframework.beans.PropertyAccessorFactory.forBeanPropertyAccess(input);
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            properties.setPropertyValue(field, "a".repeat(limit));
            assertThat(factory.getValidator().validateProperty(input, field)).isEmpty();
            properties.setPropertyValue(field, "a".repeat(limit + 1));
            assertThat(factory.getValidator().validateProperty(input, field)).hasSize(1);
        }
    }
    @Test void requestRecordsRejectOversizedContactsBeforeServicesAreCalled() {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var validator = factory.getValidator();
            assertThat(validator.validate(new com.example.hms.controller.PhoneVerificationController.RequestVerificationBody("1".repeat(31))))
                .extracting(v -> v.getPropertyPath().toString()).containsExactly("phoneNumber");
            assertThat(validator.validate(new com.example.hms.controller.OwnEmailChangeController.ChangeEmailRequest("synthetic", "a".repeat(101))))
                .extracting(v -> v.getPropertyPath().toString()).containsExactly("newEmail");
        }
    }
}

package com.example.hms.model;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.hms.security.EncryptedIdentifierConverter;
import com.example.hms.security.EncryptedStringConverter;
import jakarta.persistence.Convert;
import java.lang.reflect.Field;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Verifies always-encrypted clinical text and switch-controlled patient identifier mappings. */
class PatientEncryptionWiringTest {

    @ParameterizedTest
    @ValueSource(strings = {
        "address",
        "addressLine1",
        "addressLine2",
        "emergencyContactName",
        "emergencyContactPhone",
        "emergencyContactRelationship",
        "allergies",
        "medicalHistorySummary",
        "careTeamNotes",
        "chronicConditions"
    })
    void encryptedPhiFields_haveEncryptedStringConverter(String fieldName) throws NoSuchFieldException {
        Field field = Patient.class.getDeclaredField(fieldName);
        Convert convert = field.getAnnotation(Convert.class);

        assertThat(convert)
            .as("Patient.%s must be annotated with @Convert for at-rest PHI encryption", fieldName)
            .isNotNull();
        assertThat(convert.converter())
            .as("Patient.%s converter must be EncryptedStringConverter", fieldName)
            .isEqualTo(EncryptedStringConverter.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"firstName", "middleName", "lastName", "phoneNumberPrimary", "phoneNumberSecondary",
        "email", "city", "state", "zipCode"})
    void patientIdentifiersUseTheSwitchControlledConverter(String fieldName) throws NoSuchFieldException {
        Convert convert = Patient.class.getDeclaredField(fieldName).getAnnotation(Convert.class);
        assertThat(convert).as("Patient.%s converter", fieldName).isNotNull();
        assertThat(convert.converter()).isEqualTo(EncryptedIdentifierConverter.class);
        assertThat(convert.disableConversion()).isFalse();
    }
}

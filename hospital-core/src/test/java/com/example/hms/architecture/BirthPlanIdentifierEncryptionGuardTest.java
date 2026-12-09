package com.example.hms.architecture;

import com.example.hms.model.BirthPlan;
import com.example.hms.security.EncryptedIdentifierConverter;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class BirthPlanIdentifierEncryptionGuardTest {
    @Test
    void patientSnapshotUsesIdentifierConverter() throws Exception {
        var field = BirthPlan.class.getDeclaredField("patientName");
        assertThat(field.getAnnotation(Convert.class).converter()).isEqualTo(EncryptedIdentifierConverter.class);
        assertThat(field.getAnnotation(Column.class).columnDefinition()).isEqualTo("TEXT");
    }
}

package com.example.hms.architecture;

import com.example.hms.model.BirthPlan;
import com.example.hms.security.EncryptedIdentifierConverter;
import com.example.hms.security.IdentifierEncryptionSwitch;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest
@org.springframework.test.context.ActiveProfiles("test")
@org.springframework.context.annotation.Import(com.example.hms.security.EncryptionKeyHolder.class)
class BirthPlanIdentifierEncryptionGuardTest {
    @org.springframework.beans.factory.annotation.Autowired jakarta.persistence.EntityManager entities;
    @org.springframework.beans.factory.annotation.Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;
    @Test
    void patientSnapshotUsesIdentifierConverter() throws Exception {
        var field = BirthPlan.class.getDeclaredField("patientName");
        assertThat(field.getAnnotation(Convert.class).converter()).isEqualTo(EncryptedIdentifierConverter.class);
        assertThat(field.getAnnotation(Column.class).columnDefinition()).isEqualTo("TEXT");
    }

    @Test
    void legacyPlaintextSnapshotRemainsReadableWhenEncryptionIsEnabled() {
        boolean previous = IdentifierEncryptionSwitch.isOn();
        com.example.hms.security.context.HospitalContextHolder.setContext(
            com.example.hms.security.context.HospitalContext.builder().superAdmin(true).build());
        try {
            IdentifierEncryptionSwitch.setForTesting(false);
            var organization = com.example.hms.model.Organization.builder().name("Fictional organization")
                .code("QA-" + UUID.randomUUID()).type(com.example.hms.enums.OrganizationType.HOSPITAL_CHAIN).active(true).build();
            entities.persist(organization);
            var hospital = com.example.hms.model.Hospital.builder().name("Fictional hospital")
                .code("QA-" + UUID.randomUUID()).organization(organization).build(); entities.persist(hospital);
            var user = com.example.hms.model.User.builder().username("qa-" + UUID.randomUUID())
                .passwordHash("synthetic").email(UUID.randomUUID() + "@example.test").firstName("Example").lastName("Patient").isActive(true).build();
            entities.persist(user);
            var patient = com.example.hms.model.Patient.builder().user(user).firstName("Example").lastName("Patient")
                .phoneNumberPrimary("+22600001001").gender("F").country("Burkina Faso")
                .dateOfBirth(java.time.LocalDate.of(1990, 1, 1)).build(); entities.persist(patient);
            var plan = BirthPlan.builder().patient(patient).hospital(hospital).patientName("example-patient")
                .expectedDueDate(java.time.LocalDate.now().plusMonths(2)).flexibilityAcknowledgment(true).build();
            entities.persist(plan); entities.flush(); entities.clear();
            assertThat(jdbc.queryForObject("SELECT patient_name FROM clinical.birth_plans WHERE id = ?", String.class, plan.getId()))
                .isEqualTo("example-patient");
            IdentifierEncryptionSwitch.setForTesting(true);
            assertThat(entities.find(BirthPlan.class, plan.getId()).getPatientName()).isEqualTo("example-patient");
        } finally {
            IdentifierEncryptionSwitch.setForTesting(previous);
            com.example.hms.security.context.HospitalContextHolder.clear();
        }
    }

}

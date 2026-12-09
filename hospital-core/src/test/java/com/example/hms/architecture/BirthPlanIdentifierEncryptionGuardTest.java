package com.example.hms.architecture;

import com.example.hms.model.BirthPlan;
import com.example.hms.security.EncryptedIdentifierConverter;
import com.example.hms.security.IdentifierEncryptionSwitch;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import com.example.hmsprobe.identifier.ProbePerson;
import org.hibernate.cfg.Configuration;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class BirthPlanIdentifierEncryptionGuardTest {
    @Test
    void patientSnapshotUsesIdentifierConverter() throws Exception {
        var field = BirthPlan.class.getDeclaredField("patientName");
        assertThat(field.getAnnotation(Convert.class).converter()).isEqualTo(EncryptedIdentifierConverter.class);
        assertThat(field.getAnnotation(Column.class).columnDefinition()).isEqualTo("TEXT");
    }

    @Test
    void legacyPlaintextSnapshotRemainsReadableWhenEncryptionIsEnabled() {
        boolean previous = IdentifierEncryptionSwitch.isOn();
        try (var factory = new Configuration().addAnnotatedClass(ProbePerson.class)
                .setProperty("hibernate.connection.driver_class", "org.h2.Driver")
                .setProperty("hibernate.connection.url", "jdbc:h2:mem:birth-legacy-" + UUID.randomUUID())
                .setProperty("hibernate.hbm2ddl.auto", "create-drop").buildSessionFactory();
             var session = factory.openSession()) {
            IdentifierEncryptionSwitch.setForTesting(false);
            var tx = session.beginTransaction();
            UUID id = UUID.randomUUID();
            session.persist(new ProbePerson(id, "example-patient", null, "BF"));
            tx.commit();
            session.clear();
            IdentifierEncryptionSwitch.setForTesting(true);
            assertThat(session.find(ProbePerson.class, id).getFamilyName()).isEqualTo("example-patient");
        } finally {
            IdentifierEncryptionSwitch.setForTesting(previous);
        }
    }

}

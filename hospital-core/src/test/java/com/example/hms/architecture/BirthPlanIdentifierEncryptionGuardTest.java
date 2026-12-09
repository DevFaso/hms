package com.example.hms.architecture;

import com.example.hms.model.BirthPlan;
import com.example.hms.security.EncryptedIdentifierConverter;
import com.example.hms.security.IdentifierEncryptionSwitch;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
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
        try (var factory = new Configuration().addAnnotatedClass(SnapshotRow.class)
                .setProperty("hibernate.connection.driver_class", "org.h2.Driver")
                .setProperty("hibernate.connection.url", "jdbc:h2:mem:birth-legacy-" + UUID.randomUUID())
                .setProperty("hibernate.hbm2ddl.auto", "create-drop").buildSessionFactory();
             var session = factory.openSession()) {
            IdentifierEncryptionSwitch.setForTesting(false);
            var tx = session.beginTransaction();
            session.persist(new SnapshotRow(1L, "example-patient"));
            tx.commit();
            session.clear();
            IdentifierEncryptionSwitch.setForTesting(true);
            assertThat(session.find(SnapshotRow.class, 1L).value).isEqualTo("example-patient");
        } finally {
            IdentifierEncryptionSwitch.setForTesting(previous);
        }
    }

    @Entity(name = "LegacyBirthPlanSnapshotRow")
    @Table(name = "legacy_birth_snapshot")
    public static class SnapshotRow {
        @Id private Long id;
        @Convert(converter = EncryptedIdentifierConverter.class)
        @Column(name = "patient_name", columnDefinition = "TEXT")
        private String value;
        protected SnapshotRow() { }
        SnapshotRow(Long id, String value) { this.id = id; this.value = value; }
    }
}

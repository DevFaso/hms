package com.example.hms.architecture;

import com.example.hms.model.empi.EmpiMasterIdentity;
import com.example.hms.model.Patient;
import com.example.hms.security.EncryptedIdentifierConverter;
import com.example.hms.security.IdentifierEncryptionSwitch;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.cfg.Configuration;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import java.util.UUID;

class EmpiSnapshotEncryptionGuardTest {
    @Test
    void snapshotUsesIdentifierConverterAndIsNotLogged() throws Exception {
        var snapshot = EmpiMasterIdentity.class.getDeclaredField("mrnSnapshot");
        assertThat(snapshot.getAnnotation(Convert.class).converter()).isEqualTo(EncryptedIdentifierConverter.class);
        assertThat(snapshot.getAnnotation(Column.class).columnDefinition()).isEqualTo("TEXT");
        assertThat(Patient.class.getDeclaredField("nationalUniqueIdHash").getAnnotation(Column.class).length())
            .isEqualTo(76);
        assertThat(EmpiMasterIdentity.builder().mrnSnapshot("example-record").build().toString())
            .doesNotContain("example-record");
    }

    @Test
    void legacyPlaintextSnapshotRemainsReadableWhenEncryptionIsEnabled() {
        boolean previous = IdentifierEncryptionSwitch.isOn();
        try (var factory = new Configuration().addAnnotatedClass(SnapshotRow.class)
                .setProperty("hibernate.connection.driver_class", "org.h2.Driver")
                .setProperty("hibernate.connection.url", "jdbc:h2:mem:empi-legacy-" + UUID.randomUUID())
                .setProperty("hibernate.hbm2ddl.auto", "create-drop").buildSessionFactory();
             var session = factory.openSession()) {
            IdentifierEncryptionSwitch.setForTesting(false);
            var tx = session.beginTransaction();
            session.persist(new SnapshotRow(1L, "example-record"));
            tx.commit();
            session.clear();
            IdentifierEncryptionSwitch.setForTesting(true);
            assertThat(session.find(SnapshotRow.class, 1L).value).isEqualTo("example-record");
        } finally {
            IdentifierEncryptionSwitch.setForTesting(previous);
        }
    }

    @Entity(name = "LegacyEmpiSnapshotRow")
    @Table(name = "legacy_empi_snapshot")
    public static class SnapshotRow {
        @Id private Long id;
        @Convert(converter = EncryptedIdentifierConverter.class)
        @Column(name = "mrn_snapshot", columnDefinition = "TEXT")
        private String value;
        protected SnapshotRow() { }
        SnapshotRow(Long id, String value) { this.id = id; this.value = value; }
    }
}

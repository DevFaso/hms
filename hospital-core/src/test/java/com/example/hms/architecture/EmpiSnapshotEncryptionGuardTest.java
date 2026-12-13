package com.example.hms.architecture;

import com.example.hms.model.empi.EmpiMasterIdentity;
import com.example.hms.model.Patient;
import com.example.hms.security.EncryptedIdentifierConverter;
import com.example.hms.security.IdentifierEncryptionSwitch;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import com.example.hmsprobe.identifier.ProbePerson;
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
        try (var factory = new Configuration().addAnnotatedClass(ProbePerson.class)
                .setProperty("hibernate.connection.driver_class", "org.h2.Driver")
                .setProperty("hibernate.connection.url", "jdbc:h2:mem:empi-legacy-" + UUID.randomUUID())
                .setProperty("hibernate.hbm2ddl.auto", "create-drop").buildSessionFactory();
             var session = factory.openSession()) {
            IdentifierEncryptionSwitch.setForTesting(false);
            var tx = session.beginTransaction();
            UUID id = UUID.randomUUID();
            session.persist(new ProbePerson(id, "example-record", null, "BF"));
            tx.commit();
            session.clear();
            IdentifierEncryptionSwitch.setForTesting(true);
            assertThat(session.find(ProbePerson.class, id).getFamilyName()).isEqualTo("example-record");
        } finally {
            IdentifierEncryptionSwitch.setForTesting(previous);
        }
    }

}

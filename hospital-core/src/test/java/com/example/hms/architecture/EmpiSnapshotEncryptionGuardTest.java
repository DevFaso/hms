package com.example.hms.architecture;

import com.example.hms.model.empi.EmpiMasterIdentity;
import com.example.hms.security.EncryptedIdentifierConverter;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class EmpiSnapshotEncryptionGuardTest {
    @Test
    void snapshotUsesIdentifierConverterAndIsNotLogged() throws Exception {
        var snapshot = EmpiMasterIdentity.class.getDeclaredField("mrnSnapshot");
        assertThat(snapshot.getAnnotation(Convert.class).converter()).isEqualTo(EncryptedIdentifierConverter.class);
        assertThat(snapshot.getAnnotation(Column.class).columnDefinition()).isEqualTo("TEXT");
        assertThat(EmpiMasterIdentity.builder().mrnSnapshot("example-record").build().toString())
            .doesNotContain("example-record");
    }
}

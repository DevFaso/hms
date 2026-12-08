package com.example.hms.security.rotation;

import com.example.hms.security.EncryptedStringConverter;
import com.example.hms.security.EncryptionKeyHolder;
import com.example.hms.security.crypto.EncryptionKeyRing;
import com.example.hms.security.crypto.EncryptionKeyRingException;
import com.example.hms.security.crypto.TotpSecretEncryptor;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;

import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@DisplayName("Key usage: which key ids the data names, and the startup check built on it")
class EncryptionKeyUsageScannerTest {

    private static final EncryptedStringConverter FIELD = new EncryptedStringConverter();

    private RotationTestDb db;
    private EncryptionKeyRing original;
    private EncryptedColumnRegistry registry;
    private IdentifierIndexUsageScanner indexes;

    @BeforeEach
    void setUp() {
        db = new RotationTestDb();
        original = EncryptionKeyHolder.getRing();
        registry = mock(EncryptedColumnRegistry.class);
        when(registry.columns()).thenReturn(RotationTestDb.COLUMNS);
        when(registry.unsupported()).thenReturn(List.of());
        // The identifier indexes are read from tables of their own, which this small database has not.
        indexes = mock(IdentifierIndexUsageScanner.class);
        when(indexes.scan(org.mockito.ArgumentMatchers.any()))
            .thenReturn(new IdentifierIndexUsageScanner.Result(List.of(), java.util.Set.of()));
    }

    @AfterEach
    void tearDown() {
        EncryptionKeyHolder.setRingForTesting(original);
    }

    private EncryptionKeyUsageScanner scanner(TotpSecretEncryptor totp) {
        return new EncryptionKeyUsageScanner(db.jdbc, registry, new KeyRings(totp), indexes);
    }

    private void noteUnder(EncryptionKeyRing ring) {
        EncryptionKeyHolder.setRingForTesting(ring);
        db.note(FIELD.convertToDatabaseColumn("Compte rendu opératoire"));
    }

    @Test
    @DisplayName("an untouched deployment: only the legacy key is named, nothing is missing or stale")
    void singleKeyDeployment() {
        noteUnder(RotationTestDb.fieldRing(""));
        db.note("texte en clair");
        db.secret(RotationTestDb.totp("").convertToDatabaseColumn("JBSWY3DPEHPK3PXP"));

        KeyUsageReport report = scanner(RotationTestDb.totp("")).scan();

        KeyUsageReport.FamilyUsage field = report.families().get(EncryptedColumn.Family.FIELD);
        assertThat(field.activeKeyId()).isEqualTo("legacy");
        assertThat(field.configuredKeyIds()).containsExactly("legacy");
        assertThat(field.referencedKeyIds()).containsExactly("legacy");
        assertThat(field.missingKeyIds()).isEmpty();
        assertThat(field.staleKeyIds()).isEmpty();
        assertThat(field.columnsScanned()).isEqualTo(1);
        assertThat(report.families().get(EncryptedColumn.Family.TOTP).referencedKeyIds()).containsExactly("legacy");
        assertThat(report.hasMissingKeys()).isFalse();
    }

    @Test
    @DisplayName("mid-rotation: older keys are stale, a key the ring lost is missing")
    void staleAndMissing() {
        noteUnder(RotationTestDb.fieldRing(""));
        noteUnder(RotationTestDb.fieldRing("k2", 2));
        noteUnder(RotationTestDb.fieldRing("k3", 3));
        noteUnder(RotationTestDb.fieldRing("k9", 9));
        db.note("gcm2:not an id:AAAA");
        db.secret(RotationTestDb.totp("t12", 12).convertToDatabaseColumn("JBSWY3DPEHPK3PXP"));
        EncryptionKeyHolder.setRingForTesting(RotationTestDb.fieldRing("k3", 2, 3));

        KeyUsageReport report = scanner(RotationTestDb.totp("")).scan();

        KeyUsageReport.FamilyUsage field = report.families().get(EncryptedColumn.Family.FIELD);
        assertThat(field.activeKeyId()).isEqualTo("k3");
        assertThat(field.referencedKeyIds()).containsExactlyInAnyOrder("legacy", "k2", "k3", "k9", "(malformed)");
        assertThat(field.staleKeyIds()).containsExactlyInAnyOrder("legacy", "k2");
        assertThat(field.missingKeyIds()).containsExactlyInAnyOrder("k9", "(malformed)");
        KeyUsageReport.FamilyUsage totp = report.families().get(EncryptedColumn.Family.TOTP);
        assertThat(totp.missingKeyIds()).containsExactly("t12");
        assertThat(report.hasMissingKeys()).isTrue();
        assertThat(report.toString()).doesNotContain(RotationTestDb.b64(2)).doesNotContain(RotationTestDb.b64(3))
            .doesNotContain("gcm2:").doesNotContain("Compte rendu");
    }

    @Test
    @DisplayName("the legacy key removed while values still need it: 'legacy' is missing")
    void legacyRetiredTooEarly() {
        noteUnder(RotationTestDb.fieldRing(""));
        EncryptionKeyHolder.setRingForTesting(EncryptionKeyRing.parse("legacy", "", "list",
            "k2:" + RotationTestDb.b64(2), "active", "k2", EncryptionKeyRing.Encoding.BASE64));

        KeyUsageReport report = scanner(RotationTestDb.totp("")).scan();

        assertThat(report.families().get(EncryptedColumn.Family.FIELD).missingKeyIds()).containsExactly("legacy");
    }

    @Test
    @DisplayName("a column that cannot be read is reported, not fatal")
    void unreadableColumn() {
        when(registry.columns()).thenReturn(List.of(RotationTestDb.NOTES,
            new EncryptedColumn(EncryptedColumn.Family.FIELD, "no_such_table", "id", "body",
                EncryptedColumn.Shape.TEXT, null),
            new EncryptedColumn(EncryptedColumn.Family.FIELD, "clinical_notes", "id", "body",
                EncryptedColumn.Shape.SEALED_JSON, null)));

        KeyUsageReport report = scanner(RotationTestDb.totp("")).scan();

        KeyUsageReport.FamilyUsage field = report.families().get(EncryptedColumn.Family.FIELD);
        assertThat(field.columnsScanned()).isEqualTo(1);
        // The failed table, and the sealed JSON shape, which needs PostgreSQL.
        assertThat(field.columnsNotScanned()).containsExactly("no_such_table.body", "clinical_notes.body");
    }

    @Test
    @DisplayName("startup check, strict: a missing key id stops the boot and names the id, never a key")
    void strictRefusesToBoot() {
        noteUnder(RotationTestDb.fieldRing("k9", 9));
        EncryptionKeyHolder.setRingForTesting(RotationTestDb.fieldRing("k2", 2));
        EncryptionKeyRingStartupCheck check = new EncryptionKeyRingStartupCheck(scanner(RotationTestDb.totp("")),
            "strict");

        DefaultApplicationArguments arguments = new DefaultApplicationArguments();
        assertThatThrownBy(() -> check.run(arguments))
            .isInstanceOf(EncryptionKeyRingException.class)
            .hasMessageContaining("FIELD [k9]")
            .satisfies(ex -> assertThat(ex.getMessage()).doesNotContain(RotationTestDb.b64(2)));
        assertThat(check.last()).isNotNull();
    }

    @Test
    @DisplayName("startup check, strict: every key present, the boot goes on")
    void strictPasses() {
        noteUnder(RotationTestDb.fieldRing(""));
        EncryptionKeyHolder.setRingForTesting(RotationTestDb.fieldRing("k2", 2));
        EncryptionKeyRingStartupCheck check = new EncryptionKeyRingStartupCheck(scanner(RotationTestDb.totp("")),
            " Strict ");

        check.run(new DefaultApplicationArguments());

        assertThat(check.last().hasMissingKeys()).isFalse();
    }

    @Test
    @DisplayName("startup check, warn (default): the boot never fails; the result arrives for the health details")
    void warnNeverBlocksTheBoot() {
        noteUnder(RotationTestDb.fieldRing("k9", 9));
        EncryptionKeyHolder.setRingForTesting(RotationTestDb.fieldRing("k2", 2));
        EncryptionKeyRingStartupCheck check = new EncryptionKeyRingStartupCheck(scanner(RotationTestDb.totp("")),
            "anything else");

        check.run(new DefaultApplicationArguments());

        Awaitility.await().atMost(10, TimeUnit.SECONDS).until(() -> check.last() != null);
        assertThat(check.last().families().get(EncryptedColumn.Family.FIELD).missingKeyIds()).containsExactly("k9");
    }

    @Test
    @DisplayName("startup check, off: no scan")
    void off() {
        EncryptionKeyUsageScanner scanner = mock(EncryptionKeyUsageScanner.class);
        EncryptionKeyRingStartupCheck check = new EncryptionKeyRingStartupCheck(scanner, "off");

        check.run(new DefaultApplicationArguments());

        verifyNoInteractions(scanner);
        assertThat(check.last()).isNull();
    }
}

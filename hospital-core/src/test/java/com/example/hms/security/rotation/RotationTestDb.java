package com.example.hms.security.rotation;

import com.example.hms.security.crypto.EncryptionKeyRing;
import com.example.hms.security.crypto.TotpSecretEncryptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

/** A small in-memory database with one encrypted column per key ring, and the rings to go with it. */
final class RotationTestDb {

    static final EncryptedColumn NOTES = new EncryptedColumn(EncryptedColumn.Family.FIELD, "clinical_notes", "id",
        "body", EncryptedColumn.Shape.TEXT, "ClinicalNote");
    static final EncryptedColumn TOTP = new EncryptedColumn(EncryptedColumn.Family.TOTP, "mfa_enrollments", "id",
        "totp_secret", EncryptedColumn.Shape.TEXT, "UserMfaEnrollment");
    static final List<EncryptedColumn> COLUMNS = List.of(NOTES, TOTP);

    final JdbcTemplate jdbc;
    final DataSourceTransactionManager transactionManager;

    RotationTestDb() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
            "jdbc:h2:mem:keyring-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        dataSource.setDriverClassName("org.h2.Driver");
        jdbc = new JdbcTemplate(dataSource);
        transactionManager = new DataSourceTransactionManager(dataSource);
        // TEXT (a CLOB on H2) for the field column, as the entities declare theirs.
        jdbc.execute("CREATE TABLE clinical_notes (id UUID PRIMARY KEY, body TEXT)");
        jdbc.execute("CREATE TABLE mfa_enrollments (id UUID PRIMARY KEY, totp_secret VARCHAR(512))");
    }

    static byte[] raw(int seed) {
        byte[] raw = new byte[32];
        for (int i = 0; i < raw.length; i++) {
            raw[i] = (byte) (seed + i);
        }
        return raw;
    }

    static String b64(int seed) {
        return Base64.getEncoder().encodeToString(raw(seed));
    }

    static String hex(int seed) {
        return HexFormat.of().formatHex(raw(seed));
    }

    /** A field ring: the legacy key is seed 1, {@code kN} is seed N. */
    static EncryptionKeyRing fieldRing(String active, int... listed) {
        StringBuilder list = new StringBuilder();
        for (int seed : listed) {
            list.append(list.isEmpty() ? "" : ",").append('k').append(seed).append(':').append(b64(seed));
        }
        return EncryptionKeyRing.parse("legacy", b64(1), "list", list.toString(), "active", active,
            EncryptionKeyRing.Encoding.BASE64);
    }

    /** A TOTP encryptor: the legacy key is seed 11, {@code tN} is seed N. */
    static TotpSecretEncryptor totp(String active, int... listed) {
        StringBuilder list = new StringBuilder();
        for (int seed : listed) {
            list.append(list.isEmpty() ? "" : ",").append('t').append(seed).append(':').append(hex(seed));
        }
        return new TotpSecretEncryptor(hex(11), list.toString(), active);
    }

    UUID note(String stored) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO clinical_notes (id, body) VALUES (?, ?)", id, stored);
        return id;
    }

    String storedNote(UUID id) {
        return jdbc.queryForObject("SELECT body FROM clinical_notes WHERE id = ?", String.class, id);
    }

    UUID secret(String stored) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO mfa_enrollments (id, totp_secret) VALUES (?, ?)", id, stored);
        return id;
    }

    String storedSecret(UUID id) {
        return jdbc.queryForObject("SELECT totp_secret FROM mfa_enrollments WHERE id = ?", String.class, id);
    }
}

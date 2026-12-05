package com.example.hms.security;

import com.example.hms.security.crypto.EncryptionKeyRing;
import com.example.hms.security.crypto.TotpSecretEncryptor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Base64;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Data written before the key ring must read back with no configuration change at all.
 *
 * <p>The two fixtures below were produced by the classes as they were before the key ring (the
 * single-key {@code EncryptedStringConverter} and {@code TotpSecretEncryptor}), with the fixture key
 * {@code 01 02 … 20}. They are never regenerated: if they stop decrypting, existing databases stop
 * decrypting.
 */
@DisplayName("Values stored before the key ring read back with the same single key and no new configuration")
class EncryptionBackwardCompatibilityTest {

    /** Written by the pre-key-ring EncryptedStringConverter. */
    private static final String FIELD_FIXTURE =
        "gcm1:DM6IyDljDSL0EzW7Gy8cCVHiLLyOSt7xBI1JBfDPbOTKTKa4T8rLDz35YTaHxKIWgY+qEv7EO1a90ATm77mXiXM=";
    private static final String FIELD_PLAIN = "Allergie: pénicilline — fixture v1";

    /** Written by the pre-key-ring TotpSecretEncryptor. */
    private static final String TOTP_FIXTURE = "ENC:RzdhmP2p6oN3B8grrIqawYgJWrK8LKbZRooZv/Hxu11pZ5HOkdxFsqg5p2U=";
    private static final String TOTP_PLAIN = "JBSWY3DPEHPK3PXP";

    private static byte[] fixtureKey() {
        byte[] raw = new byte[32];
        for (int i = 0; i < raw.length; i++) {
            raw[i] = (byte) (i + 1);
        }
        return raw;
    }

    private static byte[] otherKey() {
        byte[] raw = fixtureKey();
        raw[0] = 0x55;
        return raw;
    }

    private EncryptionKeyRing original;

    @BeforeEach
    void remember() {
        original = EncryptionKeyHolder.getRing();
    }

    @AfterEach
    void restore() {
        EncryptionKeyHolder.setRingForTesting(original);
    }

    @Test
    @DisplayName("field encryption: only APP_ENCRYPTION_KEY set, as on every existing environment")
    void fieldFixtureReadsWithTheSingleKey() {
        // Exactly what an existing deployment has: the one property, nothing else.
        new EncryptionKeyHolder(Base64.getEncoder().encodeToString(fixtureKey()), "", "").init();
        EncryptedStringConverter converter = new EncryptedStringConverter();

        assertThat(converter.convertToEntityAttribute(FIELD_FIXTURE)).isEqualTo(FIELD_PLAIN);
        // And what it writes is still the old format, so an older build reads it too (rollback).
        String written = converter.convertToDatabaseColumn(FIELD_PLAIN);
        assertThat(written).startsWith("gcm1:");
        assertThat(converter.convertToEntityAttribute(written)).isEqualTo(FIELD_PLAIN);
    }

    @Test
    @DisplayName("field encryption: after a rotation the fixture still reads, and new writes carry the new key id")
    void fieldFixtureReadsAfterRotation() {
        new EncryptionKeyHolder(Base64.getEncoder().encodeToString(fixtureKey()),
            "k2:" + Base64.getEncoder().encodeToString(otherKey()), "k2").init();
        EncryptedStringConverter converter = new EncryptedStringConverter();

        assertThat(converter.convertToEntityAttribute(FIELD_FIXTURE)).isEqualTo(FIELD_PLAIN);
        String written = converter.convertToDatabaseColumn(FIELD_PLAIN);
        assertThat(written).startsWith("gcm2:k2:");
        assertThat(converter.convertToEntityAttribute(written)).isEqualTo(FIELD_PLAIN);
    }

    @Test
    @DisplayName("TOTP secrets: only TOTP_ENCRYPTION_KEY set, as on every existing environment")
    void totpFixtureReadsWithTheSingleKey() {
        TotpSecretEncryptor encryptor = new TotpSecretEncryptor(HexFormat.of().formatHex(fixtureKey()), "", "");

        assertThat(encryptor.convertToEntityAttribute(TOTP_FIXTURE)).isEqualTo(TOTP_PLAIN);
        String written = encryptor.convertToDatabaseColumn(TOTP_PLAIN);
        assertThat(written).startsWith("ENC:");
        assertThat(encryptor.convertToEntityAttribute(written)).isEqualTo(TOTP_PLAIN);
    }

    @Test
    @DisplayName("TOTP secrets: after a rotation the fixture still reads, and new writes carry the new key id")
    void totpFixtureReadsAfterRotation() {
        TotpSecretEncryptor encryptor = new TotpSecretEncryptor(HexFormat.of().formatHex(fixtureKey()),
            "t2:" + HexFormat.of().formatHex(otherKey()), "t2");

        assertThat(encryptor.convertToEntityAttribute(TOTP_FIXTURE)).isEqualTo(TOTP_PLAIN);
        String written = encryptor.convertToDatabaseColumn(TOTP_PLAIN);
        assertThat(written).startsWith("ENC2:t2:");
        assertThat(encryptor.convertToEntityAttribute(written)).isEqualTo(TOTP_PLAIN);
        // Plaintext from before TOTP encryption, and blanks, still pass through.
        assertThat(encryptor.convertToEntityAttribute("JBSWY3DPEHPK3PXP")).isEqualTo("JBSWY3DPEHPK3PXP");
        assertThat(encryptor.convertToDatabaseColumn(" ")).isEqualTo(" ");
        assertThat(encryptor.convertToDatabaseColumn(null)).isNull();
    }

    @Test
    @DisplayName("TOTP secrets: no key at all is still refused at startup; a listed active key alone is enough")
    void totpNeedsAKey() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new TotpSecretEncryptor(" ", "", ""))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("must be configured");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new TotpSecretEncryptor(null))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("must be configured");

        TotpSecretEncryptor listedOnly = new TotpSecretEncryptor("",
            "t2:" + HexFormat.of().formatHex(otherKey()), "t2");
        String written = listedOnly.convertToDatabaseColumn(TOTP_PLAIN);
        assertThat(written).startsWith("ENC2:t2:");
        assertThat(listedOnly.convertToEntityAttribute(written)).isEqualTo(TOTP_PLAIN);
    }
}

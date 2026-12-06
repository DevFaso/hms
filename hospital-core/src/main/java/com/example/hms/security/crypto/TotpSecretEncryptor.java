package com.example.hms.security.crypto;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * JPA AttributeConverter that encrypts/decrypts TOTP secrets at rest using AES-256-GCM, under its own
 * key ring (separate from the field-encryption ring).
 *
 * <h2>Stored formats</h2>
 * <ul>
 *   <li>{@code ENC2:<keyId>:<base64(iv + ciphertext + tag)>}: encrypted with the ring key of that id.</li>
 *   <li>{@code ENC:<base64(iv + ciphertext + tag)>}: the format from before key ids. Read with the
 *       {@code legacy} key ({@code app.security.totp-encryption-key}), and still written while that key
 *       is the active one.</li>
 * </ul>
 *
 * <h2>Configuration</h2>
 * <ul>
 *   <li>{@code app.security.totp-encryption-key} ({@code TOTP_ENCRYPTION_KEY}): a 32-byte hex-encoded
 *       key, the legacy key. Required, unless the list below holds the active key.</li>
 *   <li>{@code app.security.totp-encryption-keys} ({@code TOTP_ENCRYPTION_KEYS}): further keys,
 *       {@code id:hex,id:hex}.</li>
 *   <li>{@code app.security.totp-encryption-active-key-id} ({@code TOTP_ENCRYPTION_ACTIVE_KEY_ID}): the
 *       id new secrets are encrypted under; blank means the legacy key.</li>
 * </ul>
 * See {@code docs/runbooks/key-rotation.md}.
 */
@Component
@Converter
public class TotpSecretEncryptor implements AttributeConverter<String, String> {

    /** Prefix of the format from before key ids. */
    public static final String PREFIX = "ENC:";

    /** Prefix of the format that carries a key id. */
    public static final String KEYED_PREFIX = "ENC2:";

    /** The one cipher of this family: every TOTP secret goes through it. */
    public static final KeyRingCipher CIPHER = new KeyRingCipher(PREFIX, KEYED_PREFIX, "TOTP secret");

    private static final String KEY_PROPERTY = "app.security.totp-encryption-key";

    private final EncryptionKeyRing ring;

    /** The single-key form: the legacy key alone, active. */
    public TotpSecretEncryptor(String hexKey) {
        this(hexKey, "", "");
    }

    @Autowired
    public TotpSecretEncryptor(
            @Value("${app.security.totp-encryption-key}") String hexKey,
            @Value("${app.security.totp-encryption-keys:}") String keyList,
            @Value("${app.security.totp-encryption-active-key-id:}") String activeKeyId) {
        this.ring = EncryptionKeyRing.parse(KEY_PROPERTY, hexKey,
            "app.security.totp-encryption-keys", keyList,
            "app.security.totp-encryption-active-key-id", activeKeyId,
            EncryptionKeyRing.Encoding.HEX);
        if (ring.isEmpty()) {
            throw new EncryptionKeyRingException(
                    KEY_PROPERTY + " must be configured. "
                  + "Generate a 32-byte hex key: openssl rand -hex 32");
        }
    }

    /** The TOTP key ring: ids and the active id, for the rotation tooling. */
    public EncryptionKeyRing ring() {
        return ring;
    }

    @Override
    public String convertToDatabaseColumn(String attribute) {
        if (attribute == null || attribute.isBlank()) {
            return attribute;
        }
        return CIPHER.encrypt(ring, attribute);
    }

    @Override
    public String convertToEntityAttribute(String dbData) {
        if (dbData == null || dbData.isBlank()) {
            return dbData;
        }
        // Support reading plaintext secrets during migration
        if (!CIPHER.isCiphertext(dbData)) {
            return dbData;
        }
        return CIPHER.decrypt(ring, dbData);
    }
}

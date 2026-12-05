package com.example.hms.security;

import com.example.hms.security.crypto.EncryptionKeyRing;
import com.example.hms.security.crypto.EncryptionKeyRingException;
import com.example.hms.security.crypto.KeyRingCipher;
import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

/**
 * JPA {@link AttributeConverter} that transparently encrypts {@link String}
 * columns at rest using AES-256-GCM with per-row random IVs, under the key
 * ring of {@link EncryptionKeyHolder}.
 *
 * <h2>Wire format</h2>
 * <ul>
 *   <li>{@code gcm2:<keyId>:<Base64(iv || ciphertext+tag)>}: encrypted with
 *       the ring key of that id.</li>
 *   <li>{@code gcm1:<Base64(iv || ciphertext+tag)>}: the format from before
 *       key ids. Read with the ring's {@code legacy} key
 *       ({@code app.encryption.key}), and still written while that key is the
 *       active one.</li>
 * </ul>
 * Writes always use the ring's active key; reads pick the key the stored value
 * names. See {@link KeyRingCipher} and {@code docs/runbooks/key-rotation.md}.
 *
 * <h2>Migration safety</h2>
 * <ul>
 *   <li>{@code null} ↔ {@code null}, empty string ↔ empty string — never
 *       encrypted, so empty PHI columns stay readable in DB tooling.</li>
 *   <li>On read, any value <em>without</em> one of the two prefixes is
 *       returned verbatim, allowing legacy plaintext rows to coexist with
 *       freshly encrypted writes during a rolling migration.</li>
 * </ul>
 *
 * <h2>Configuration</h2>
 * See {@link EncryptionKeyHolder}. Apply per field using
 * {@code @Convert(converter = EncryptedStringConverter.class)} — never set
 * {@code autoApply=true} (that would silently encrypt every String column).
 *
 * <p>Security task S-05.
 */
@Converter(autoApply = false)
public class EncryptedStringConverter implements AttributeConverter<String, String> {

    /** Prefix of the format from before key ids (AES-GCM, legacy key). */
    public static final String VERSION_PREFIX = "gcm1:";

    /** Prefix of the format that carries a key id. */
    public static final String KEYED_PREFIX = "gcm2:";

    /** The one cipher of this family: every field value goes through it. */
    public static final KeyRingCipher CIPHER = new KeyRingCipher(VERSION_PREFIX, KEYED_PREFIX, "PHI column");

    private static final String NOT_CONFIGURED =
        "app.encryption.key is not configured — cannot encrypt/decrypt PHI columns";

    @Override
    public String convertToDatabaseColumn(String attribute) {
        if (attribute == null) {
            return null;
        }
        if (attribute.isEmpty()) {
            return attribute;
        }
        return CIPHER.encrypt(requireRing(), attribute);
    }

    @Override
    public String convertToEntityAttribute(String dbData) {
        if (dbData == null) {
            return null;
        }
        if (dbData.isEmpty() || !CIPHER.isCiphertext(dbData)) {
            // Legacy plaintext value written before encryption was enabled.
            return dbData;
        }
        return CIPHER.decrypt(requireRing(), dbData);
    }

    private static EncryptionKeyRing requireRing() {
        EncryptionKeyRing ring = EncryptionKeyHolder.getRing();
        if (ring.isEmpty()) {
            throw new EncryptionKeyRingException(NOT_CONFIGURED);
        }
        return ring;
    }
}

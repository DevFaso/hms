package com.example.hms.security.crypto;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * AES-256-GCM over an {@link EncryptionKeyRing}, for one family of stored
 * values. The only place in the application that turns a ring key into a
 * cipher.
 *
 * <h2>Stored formats</h2>
 * <ul>
 *   <li><b>Unversioned</b> (what existed before key ids):
 *       {@code <legacyPrefix><Base64(iv || ciphertext+tag)>}. Read with the
 *       ring's legacy key; written only while the legacy key is the active
 *       one, so a deployment that has configured no key ring keeps writing
 *       exactly what it wrote before (an older build can still read it, which
 *       keeps a rollback safe).</li>
 *   <li><b>Versioned</b>:
 *       {@code <versionedPrefix><keyId>:<Base64(iv || ciphertext+tag)>}. Read
 *       with the key of that id; the prefix and id are bound to the value as
 *       GCM associated data.</li>
 * </ul>
 *
 * <p>A value with neither prefix is not ciphertext of this family and is the
 * caller's to pass through.
 */
public final class KeyRingCipher {

    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int TAG_BITS = 128;
    private static final int IV_BYTES = 12;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final String legacyPrefix;
    private final String versionedPrefix;
    private final String what;

    /**
     * @param legacyPrefix    prefix of the unversioned format, e.g. {@code gcm1:}
     * @param versionedPrefix prefix of the versioned format, e.g. {@code gcm2:}
     * @param what            what is being protected, for error messages (no value ever is)
     */
    public KeyRingCipher(String legacyPrefix, String versionedPrefix, String what) {
        this.legacyPrefix = legacyPrefix;
        this.versionedPrefix = versionedPrefix;
        this.what = what;
    }

    public String legacyPrefix() {
        return legacyPrefix;
    }

    public String versionedPrefix() {
        return versionedPrefix;
    }

    /** @return {@code true} when {@code stored} carries one of this family's two prefixes. */
    public boolean isCiphertext(String stored) {
        return stored != null && (stored.startsWith(legacyPrefix) || stored.startsWith(versionedPrefix));
    }

    /**
     * The id of the key {@code stored} was encrypted with: the legacy id for the unversioned format, the
     * embedded id for the versioned one, {@code null} when the value is not ciphertext of this family or
     * its id cannot be read.
     */
    public String keyIdOf(String stored) {
        if (stored == null) {
            return null;
        }
        if (stored.startsWith(legacyPrefix)) {
            return EncryptionKeyRing.LEGACY_KEY_ID;
        }
        if (!stored.startsWith(versionedPrefix)) {
            return null;
        }
        int end = stored.indexOf(':', versionedPrefix.length());
        if (end < 0) {
            return null;
        }
        String id = stored.substring(versionedPrefix.length(), end);
        return EncryptionKeyRing.isWellFormedId(id) && !EncryptionKeyRing.LEGACY_KEY_ID.equals(id) ? id : null;
    }

    /** @return {@code true} when {@code stored} is already encrypted with the ring's active key. */
    public boolean isOnActiveKey(EncryptionKeyRing ring, String stored) {
        String id = keyIdOf(stored);
        return id != null && id.equals(ring.activeKeyId());
    }

    /** Encrypts with the ring's active key. */
    public String encrypt(EncryptionKeyRing ring, String plain) {
        SecretKey key = ring.activeKey();
        if (key == null) {
            throw new EncryptionKeyRingException("No active key is configured: cannot encrypt " + what);
        }
        boolean legacy = EncryptionKeyRing.LEGACY_KEY_ID.equals(ring.activeKeyId());
        String header = legacy ? legacyPrefix : versionedPrefix + ring.activeKeyId() + ":";
        try {
            byte[] iv = new byte[IV_BYTES];
            RANDOM.nextBytes(iv);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            if (!legacy) {
                cipher.updateAAD(header.getBytes(StandardCharsets.UTF_8));
            }
            byte[] cipherText = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            byte[] combined = new byte[iv.length + cipherText.length];
            System.arraycopy(iv, 0, combined, 0, iv.length);
            System.arraycopy(cipherText, 0, combined, iv.length, cipherText.length);
            return header + Base64.getEncoder().encodeToString(combined);
        } catch (GeneralSecurityException ex) {
            throw new EncryptionKeyRingException("Failed to encrypt " + what, ex);
        }
    }

    /** Decrypts with the key the stored value names. {@code stored} must be ciphertext of this family. */
    public String decrypt(EncryptionKeyRing ring, String stored) {
        String keyId = keyIdOf(stored);
        if (keyId == null) {
            throw new EncryptionKeyRingException("Failed to decrypt " + what + ": the stored value names no readable key id");
        }
        boolean legacy = EncryptionKeyRing.LEGACY_KEY_ID.equals(keyId);
        SecretKey key = ring.key(keyId).orElse(null);
        if (key == null) {
            throw EncryptionKeyRingException.missingKey(ring.isEmpty()
                ? "No key is configured: cannot decrypt " + what
                : "Failed to decrypt " + what + ": no key with id '" + keyId + "' is configured");
        }
        String header = legacy ? legacyPrefix : versionedPrefix + keyId + ":";
        try {
            byte[] combined = Base64.getDecoder().decode(stored.substring(header.length()));
            if (combined.length <= IV_BYTES) {
                throw new EncryptionKeyRingException("Failed to decrypt " + what + ": the stored value is too short");
            }
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, combined, 0, IV_BYTES));
            if (!legacy) {
                cipher.updateAAD(header.getBytes(StandardCharsets.UTF_8));
            }
            byte[] plain = cipher.doFinal(combined, IV_BYTES, combined.length - IV_BYTES);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException ex) {
            // The cause's class says enough; an IllegalArgumentException from Base64 can quote the input.
            throw new EncryptionKeyRingException("Failed to decrypt " + what + " (key id '" + keyId + "', "
                + ex.getClass().getSimpleName() + ")");
        }
    }
}

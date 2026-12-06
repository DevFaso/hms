package com.example.hms.security.crypto;

/**
 * A key ring that cannot be built, or a stored value that cannot be read or
 * written with it. The message names a property or a key id, never key
 * material and never a stored or decrypted value.
 */
public class EncryptionKeyRingException extends IllegalStateException {

    private final boolean keyMissing;

    public EncryptionKeyRingException(String message) {
        this(message, null, false);
    }

    public EncryptionKeyRingException(String message, Throwable cause) {
        this(message, cause, false);
    }

    private EncryptionKeyRingException(String message, Throwable cause, boolean keyMissing) {
        super(message, cause);
        this.keyMissing = keyMissing;
    }

    /** The value names a key id that the ring does not hold. */
    public static EncryptionKeyRingException missingKey(String message) {
        return new EncryptionKeyRingException(message, null, true);
    }

    /** @return {@code true} when the failure is a key id absent from the ring, not a damaged value. */
    public boolean isKeyMissing() {
        return keyMissing;
    }
}

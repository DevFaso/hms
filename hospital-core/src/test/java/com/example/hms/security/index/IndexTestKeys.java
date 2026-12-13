package com.example.hms.security.index;

import com.example.hms.security.crypto.EncryptionKeyRing;

import java.util.Base64;

/** Index key rings for tests: fixed, made-up keys. */
public final class IndexTestKeys {

    private IndexTestKeys() {
    }

    private static String b64(int seed) {
        byte[] raw = new byte[32];
        for (int i = 0; i < raw.length; i++) {
            raw[i] = (byte) (seed * 7 + i);
        }
        return Base64.getEncoder().encodeToString(raw);
    }

    /** One key, whose id is {@code legacy}. */
    public static EncryptionKeyRing single() {
        return EncryptionKeyRing.parse("key", b64(1), "keys", "", "active", "", EncryptionKeyRing.Encoding.BASE64);
    }

    /** The key of {@link #single()} kept, and a second key {@code k2} made the active one. */
    public static EncryptionKeyRing rotated() {
        return EncryptionKeyRing.parse("key", b64(1), "keys", "k2:" + b64(2), "active", "k2",
            EncryptionKeyRing.Encoding.BASE64);
    }

    /** A field-encryption key ring, of a key that is no index key: for tests that switch encryption on. */
    public static EncryptionKeyRing field() {
        return EncryptionKeyRing.parse("key", b64(9), "keys", "", "active", "", EncryptionKeyRing.Encoding.BASE64);
    }
}

package com.example.hms.security;

import com.example.hms.security.crypto.EncryptionKeyRing;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Holds the AES-256 key ring used by {@link EncryptedStringConverter}.
 *
 * <h2>Configuration</h2>
 * <ul>
 *   <li>{@code app.encryption.key} ({@code APP_ENCRYPTION_KEY}): one
 *       Base64-encoded 32-byte key. This is the key that existed before key
 *       ids; in the ring its id is {@code legacy}. With nothing else set it is
 *       the active key and the application behaves exactly as it did.</li>
 *   <li>{@code app.encryption.keys} ({@code APP_ENCRYPTION_KEYS}): further
 *       keys, {@code id:base64,id:base64}. Ids are 1 to 32 letters, digits or
 *       hyphens.</li>
 *   <li>{@code app.encryption.active-key-id}
 *       ({@code APP_ENCRYPTION_ACTIVE_KEY_ID}): the id new values are
 *       encrypted under. Blank means the legacy key. Every other key is kept
 *       for decryption only.</li>
 * </ul>
 * See {@code docs/runbooks/key-rotation.md}.
 *
 * <p>The ring is loaded once at startup and exposed through a static accessor
 * so that JPA {@code AttributeConverter} instances, which Hibernate constructs
 * without Spring injection, can reach it. If no key is configured the ring is
 * empty and any encryption attempt fails fast with a descriptive error.
 *
 * <p>Security task S-05.
 */
@Component
public class EncryptionKeyHolder {

    static final String KEY_PROPERTY = "app.encryption.key";
    static final String KEYS_PROPERTY = "app.encryption.keys";
    static final String ACTIVE_PROPERTY = "app.encryption.active-key-id";

    private final String configuredKey;
    private final String configuredKeys;
    private final String configuredActiveKeyId;

    /**
     * Thread-safe holder for the loaded ring. Used through an
     * {@link AtomicReference} so the static accessor contract is visible to
     * JPA {@code AttributeConverter} instances across threads.
     */
    private static final AtomicReference<EncryptionKeyRing> RING_REF =
        new AtomicReference<>(EncryptionKeyRing.empty());

    /** The single-key form: the legacy key alone, active. */
    public EncryptionKeyHolder(String configuredKey) {
        this(configuredKey, "", "");
    }

    @Autowired
    public EncryptionKeyHolder(@Value("${app.encryption.key:}") String configuredKey,
                               @Value("${app.encryption.keys:}") String configuredKeys,
                               @Value("${app.encryption.active-key-id:}") String configuredActiveKeyId) {
        this.configuredKey = configuredKey == null ? "" : configuredKey.trim();
        this.configuredKeys = configuredKeys == null ? "" : configuredKeys.trim();
        this.configuredActiveKeyId = configuredActiveKeyId == null ? "" : configuredActiveKeyId.trim();
    }

    @PostConstruct
    void init() {
        RING_REF.set(EncryptionKeyRing.parse(KEY_PROPERTY, configuredKey, KEYS_PROPERTY, configuredKeys,
            ACTIVE_PROPERTY, configuredActiveKeyId, EncryptionKeyRing.Encoding.BASE64));
    }

    /** @return the loaded key ring; the empty ring when nothing is configured. Never {@code null}. */
    public static EncryptionKeyRing getRing() {
        return RING_REF.get();
    }

    /**
     * The legacy key ({@code app.encryption.key}), or {@code null} when it is not configured.
     *
     * <p><b>Not for encryption.</b> Encrypting and decrypting go through {@link EncryptedStringConverter},
     * which takes the right key from the ring. This accessor exists for the one keyed lookup index that is
     * derived from this key ({@link PatientNationalUniqueId}); {@code EncryptionCallSiteGuardTest} holds
     * the list of callers.
     */
    public static SecretKey getKey() {
        return RING_REF.get().legacyKey();
    }

    /**
     * Whether the field ring holds exactly this key material. For the start-up check that keeps the other
     * key families (the blind-index key) separate from the encryption keys; nothing is returned but the
     * answer.
     */
    public static boolean holdsKey(byte[] material) {
        EncryptionKeyRing ring = RING_REF.get();
        boolean held = false;
        for (String id : ring.keyIds()) {
            SecretKey key = ring.key(id).orElse(null);
            // No early exit: every key is compared, in constant time each.
            held |= key != null && java.security.MessageDigest.isEqual(key.getEncoded(), material);
        }
        return held;
    }

    /** @return {@code true} when the ring has an active key, so values can be encrypted. */
    public static boolean isConfigured() {
        return !RING_REF.get().isEmpty();
    }

    /**
     * Test-only hook to install a single key (as the legacy key, active) without going through the Spring
     * lifecycle; {@code null} empties the ring. Production code should always rely on {@link #init()}.
     */
    static void setKeyForTesting(SecretKey key) {
        RING_REF.set(EncryptionKeyRing.legacyOnly(key));
    }

    /**
     * Test-only accessor for snapshot/restore patterns. Returns the legacy key currently held (which may
     * be a Spring-managed key installed by {@link #init()} or a previously-installed test key).
     */
    static SecretKey getKeyForTesting() {
        return RING_REF.get().legacyKey();
    }

    /** Test-only hook to install a whole ring; {@code null} empties it. */
    public static void setRingForTesting(EncryptionKeyRing ring) {
        RING_REF.set(ring == null ? EncryptionKeyRing.empty() : ring);
    }
}

package com.example.hms.security;

import com.example.hms.security.crypto.EncryptionKeyRing;
import com.example.hms.security.crypto.EncryptionKeyRingException;
import com.example.hms.security.crypto.TotpSecretEncryptor;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.security.MessageDigest;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Holds the key ring of the blind indexes ({@link BlindIndex}): the keys of the keyed hashes that stand
 * in for an encrypted identifier wherever it is looked up, compared or made unique.
 *
 * <h2>Configuration</h2>
 * The same shape and the same parser as the field-encryption ring ({@link EncryptionKeyHolder}):
 * <ul>
 *   <li>{@code app.encryption.index.key} ({@code APP_INDEX_KEY}): one Base64-encoded 32-byte key; in
 *       the ring its id is {@code legacy}.</li>
 *   <li>{@code app.encryption.index.keys} ({@code APP_INDEX_KEYS}): further keys,
 *       {@code id:base64,id:base64}.</li>
 *   <li>{@code app.encryption.index.active-key-id} ({@code APP_INDEX_ACTIVE_KEY_ID}): the id new index
 *       entries are made under. Blank means the key of {@code APP_INDEX_KEY}.</li>
 * </ul>
 *
 * <h2>What stops the application at startup</h2>
 * <ul>
 *   <li>a malformed key, a duplicate or unknown key id (the message names the variable and the key id,
 *       never the key);</li>
 *   <li>an index key that is also a field-encryption or TOTP key: the index key is a key of its own,
 *       never the encryption key and never derived from it;</li>
 *   <li>{@code app.encryption.identifiers.enabled=true} with no index key: encrypted identifiers could
 *       not be searched;</li>
 *   <li>{@code app.encryption.identifiers.enabled=true} with no field-encryption key: the first write
 *       of an identifier would fail instead.</li>
 * </ul>
 * With nothing configured the ring is empty, nothing is indexed and the application starts as before.
 *
 * <p>See {@code docs/runbooks/key-rotation.md} and {@code docs/security/key-management.md}.
 */
@Component
public class BlindIndexKeyHolder {

    static final String KEY_PROPERTY = "app.encryption.index.key (APP_INDEX_KEY)";
    static final String KEYS_PROPERTY = "app.encryption.index.keys (APP_INDEX_KEYS)";
    static final String ACTIVE_PROPERTY = "app.encryption.index.active-key-id (APP_INDEX_ACTIVE_KEY_ID)";

    private static final String FIELD_KEY_PROPERTY = "app.encryption.key (APP_ENCRYPTION_KEY)";

    private static final AtomicReference<EncryptionKeyRing> RING_REF =
        new AtomicReference<>(EncryptionKeyRing.empty());

    /** Counts the replacements of the ring ({@link #generation()}). */
    private static final AtomicLong GENERATION = new AtomicLong();

    private final String configuredKey;
    private final String configuredKeys;
    private final String configuredActiveKeyId;
    private final boolean identifierEncryptionOn;
    private final EncryptionKeyRing totpRing;

    /**
     * The other key holders are taken as providers: asking for them makes Spring build them first, so the
     * separation check below sees their keys; a context without them (a test slice) still starts.
     */
    @Autowired
    public BlindIndexKeyHolder(@Value("${app.encryption.index.key:}") String configuredKey,
                               @Value("${app.encryption.index.keys:}") String configuredKeys,
                               @Value("${app.encryption.index.active-key-id:}") String configuredActiveKeyId,
                               ObjectProvider<IdentifierEncryptionSwitch> identifierSwitch,
                               ObjectProvider<EncryptionKeyHolder> fieldKeys,
                               ObjectProvider<TotpSecretEncryptor> totp) {
        this(configuredKey, configuredKeys, configuredActiveKeyId, isConfiguredOn(identifierSwitch),
            totpRingOf(totp));
        // Only for the ordering: its @PostConstruct has loaded the field ring by the time ours runs.
        fieldKeys.getIfAvailable();
    }

    BlindIndexKeyHolder(String configuredKey, String configuredKeys, String configuredActiveKeyId,
                        boolean identifierEncryptionOn, EncryptionKeyRing totpRing) {
        this.configuredKey = configuredKey == null ? "" : configuredKey.trim();
        this.configuredKeys = configuredKeys == null ? "" : configuredKeys.trim();
        this.configuredActiveKeyId = configuredActiveKeyId == null ? "" : configuredActiveKeyId.trim();
        this.identifierEncryptionOn = identifierEncryptionOn;
        this.totpRing = totpRing == null ? EncryptionKeyRing.empty() : totpRing;
    }

    private static boolean isConfiguredOn(ObjectProvider<IdentifierEncryptionSwitch> identifierSwitch) {
        IdentifierEncryptionSwitch found = identifierSwitch.getIfAvailable();
        return found != null && found.configured();
    }

    private static EncryptionKeyRing totpRingOf(ObjectProvider<TotpSecretEncryptor> totp) {
        TotpSecretEncryptor found = totp.getIfAvailable();
        return found == null ? EncryptionKeyRing.empty() : found.ring();
    }

    @PostConstruct
    void init() {
        EncryptionKeyRing ring = EncryptionKeyRing.parse(KEY_PROPERTY, configuredKey, KEYS_PROPERTY,
            configuredKeys, ACTIVE_PROPERTY, configuredActiveKeyId, EncryptionKeyRing.Encoding.BASE64);
        for (String id : ring.keyIds()) {
            byte[] material = ring.key(id).map(SecretKey::getEncoded).orElseThrow();
            if (EncryptionKeyHolder.holdsKey(material) || holds(totpRing, material)) {
                throw new EncryptionKeyRingException("The index key with id '" + id + "' (" + KEY_PROPERTY
                    + " / " + KEYS_PROPERTY + ") is also an encryption key. The index key must be a key of"
                    + " its own: generate a new one");
            }
        }
        if (identifierEncryptionOn && ring.isEmpty()) {
            throw new EncryptionKeyRingException(IdentifierEncryptionSwitch.PROPERTY + " is on but "
                + KEY_PROPERTY + " is not configured: encrypted identifiers could not be searched");
        }
        if (identifierEncryptionOn && !EncryptionKeyHolder.isConfigured()) {
            throw new EncryptionKeyRingException(IdentifierEncryptionSwitch.PROPERTY + " is on but "
                + FIELD_KEY_PROPERTY + " is not configured: identifiers could not be encrypted");
        }
        RING_REF.set(ring);
        GENERATION.incrementAndGet();
    }

    private static boolean holds(EncryptionKeyRing ring, byte[] material) {
        boolean held = false;
        for (String id : ring.keyIds()) {
            SecretKey key = ring.key(id).orElse(null);
            held |= key != null && MessageDigest.isEqual(key.getEncoded(), material);
        }
        return held;
    }

    /** @return the index key ring; the empty ring when nothing is configured. Never {@code null}. */
    public static EncryptionKeyRing getRing() {
        return RING_REF.get();
    }

    /**
     * A number that changes each time the ring is replaced. What is learnt about the indexes under one
     * ring (that a rebuild run found them complete) holds only while this number is the same.
     */
    public static long generation() {
        return GENERATION.get();
    }

    /** Test-only hook to install a ring without going through the Spring lifecycle; {@code null} empties it. */
    public static void setRingForTesting(EncryptionKeyRing ring) {
        RING_REF.set(ring == null ? EncryptionKeyRing.empty() : ring);
        GENERATION.incrementAndGet();
    }
}

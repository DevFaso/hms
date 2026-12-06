package com.example.hms.security.crypto;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.util.Base64;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * An immutable set of AES-256 keys, each under an id, one of them active.
 *
 * <ul>
 *   <li>Encryption always uses the <b>active</b> key.</li>
 *   <li>Decryption picks the key by the id the stored value carries; every
 *       other key in the ring is there for decryption only.</li>
 *   <li>The key that existed before key ids did has the reserved id
 *       {@value #LEGACY_KEY_ID}: values stored without a key id are read with
 *       it, and while it is the active key new values keep that same format.
 *       A deployment that configures nothing new therefore behaves exactly as
 *       before.</li>
 * </ul>
 *
 * <p>Configuration is one legacy key (the property that already existed), an
 * optional list {@code id:key,id:key} and an optional active id. With no
 * active id the legacy key is active.
 *
 * <p>Nothing here logs or returns key material; errors name the property and
 * the key id only.
 */
public final class EncryptionKeyRing {

    /** The id of the key that predates key ids. Reserved: a listed key cannot take it. */
    public static final String LEGACY_KEY_ID = "legacy";

    /**
     * Letters, digits and hyphens. No {@code :} or {@code ,} (the separators of the stored format and of
     * the list) and no {@code _} or {@code %} (SQL LIKE wildcards: stored values are selected by prefix).
     */
    private static final Pattern KEY_ID = Pattern.compile("[A-Za-z0-9-]{1,32}");

    private static final int KEY_BYTES = 32;

    /** How the key material of a property is written. */
    public enum Encoding { BASE64, HEX }

    private final Map<String, SecretKey> keys;
    private final String activeKeyId;

    private EncryptionKeyRing(Map<String, SecretKey> keys, String activeKeyId) {
        this.keys = Collections.unmodifiableMap(new LinkedHashMap<>(keys));
        this.activeKeyId = activeKeyId;
    }

    /** A ring with no key: nothing can be encrypted or decrypted. */
    public static EncryptionKeyRing empty() {
        return new EncryptionKeyRing(Map.of(), null);
    }

    /** A ring holding only the legacy key, active. {@code null} gives the empty ring. */
    public static EncryptionKeyRing legacyOnly(SecretKey legacyKey) {
        if (legacyKey == null) {
            return empty();
        }
        return new EncryptionKeyRing(Map.of(LEGACY_KEY_ID, legacyKey), LEGACY_KEY_ID);
    }

    /**
     * Builds the ring from configuration text.
     *
     * @param legacyProperty name of the legacy key's property, for error messages
     * @param legacyKey      the legacy key, blank when there is none
     * @param listProperty   name of the key list's property, for error messages
     * @param keyList        {@code id:key,id:key}, blank when there is none
     * @param activeProperty name of the active id's property, for error messages
     * @param activeId       the active key id, blank for the legacy key
     * @param encoding       how the key material is written in both properties
     */
    public static EncryptionKeyRing parse(String legacyProperty, String legacyKey,
                                          String listProperty, String keyList,
                                          String activeProperty, String activeId,
                                          Encoding encoding) {
        Map<String, SecretKey> keys = new LinkedHashMap<>();
        String legacy = trim(legacyKey);
        if (!legacy.isEmpty()) {
            keys.put(LEGACY_KEY_ID, decode(legacyProperty, legacy, encoding));
        }
        String list = trim(keyList);
        if (!list.isEmpty()) {
            for (String entry : list.split(",")) {
                addListed(keys, listProperty, entry.trim(), encoding);
            }
        }
        String active = trim(activeId);
        if (keys.isEmpty()) {
            if (!active.isEmpty()) {
                throw new EncryptionKeyRingException(activeProperty + " names a key but no key is configured");
            }
            return empty();
        }
        if (active.isEmpty()) {
            if (!keys.containsKey(LEGACY_KEY_ID)) {
                throw new EncryptionKeyRingException(activeProperty + " is required when "
                    + legacyProperty + " is not set");
            }
            active = LEGACY_KEY_ID;
        }
        if (!keys.containsKey(active)) {
            throw new EncryptionKeyRingException(activeProperty + " names key id '" + safeId(active)
                + "', which is not configured");
        }
        return new EncryptionKeyRing(keys, active);
    }

    private static void addListed(Map<String, SecretKey> keys, String listProperty, String entry,
                                  Encoding encoding) {
        if (entry.isEmpty()) {
            return;
        }
        int colon = entry.indexOf(':');
        if (colon <= 0) {
            throw new EncryptionKeyRingException(listProperty + " must be a list of id:key entries");
        }
        String id = entry.substring(0, colon).trim();
        if (!KEY_ID.matcher(id).matches()) {
            throw new EncryptionKeyRingException(listProperty
                + " holds a key id that is not 1 to 32 letters, digits or hyphens");
        }
        if (LEGACY_KEY_ID.equals(id)) {
            throw new EncryptionKeyRingException(listProperty + " cannot use the reserved key id '"
                + LEGACY_KEY_ID + "'");
        }
        if (keys.containsKey(id)) {
            throw new EncryptionKeyRingException(listProperty + " lists key id '" + id + "' twice");
        }
        keys.put(id, decode(listProperty + " (key id '" + id + "')", entry.substring(colon + 1).trim(), encoding));
    }

    private static SecretKey decode(String label, String material, Encoding encoding) {
        byte[] raw;
        try {
            raw = encoding == Encoding.HEX ? HexFormat.of().parseHex(material) : Base64.getDecoder().decode(material);
        } catch (IllegalArgumentException ex) {
            // The cause is dropped on purpose: its message can quote the input.
            throw new EncryptionKeyRingException(label + " is not valid " + (encoding == Encoding.HEX ? "hex" : "Base64"));
        }
        if (raw.length != KEY_BYTES) {
            throw new EncryptionKeyRingException(label + " must decode to exactly 32 bytes (256 bits); got "
                + raw.length);
        }
        return new SecretKeySpec(raw, "AES");
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }

    /** An id fit for a message or a log line: what is not a well-formed id is not echoed. */
    public static String safeId(String id) {
        return id != null && KEY_ID.matcher(id).matches() ? id : "(malformed)";
    }

    /** @return {@code true} when {@code id} is a well-formed key id (the legacy id included). */
    public static boolean isWellFormedId(String id) {
        return id != null && KEY_ID.matcher(id).matches();
    }

    public boolean isEmpty() {
        return keys.isEmpty();
    }

    /** The id new values are encrypted under, {@code null} for the empty ring. */
    public String activeKeyId() {
        return activeKeyId;
    }

    /** The key new values are encrypted with, {@code null} for the empty ring. */
    public SecretKey activeKey() {
        return activeKeyId == null ? null : keys.get(activeKeyId);
    }

    /** The key for values stored without a key id, {@code null} when the ring has none. */
    public SecretKey legacyKey() {
        return keys.get(LEGACY_KEY_ID);
    }

    public Optional<SecretKey> key(String id) {
        return Optional.ofNullable(keys.get(id));
    }

    /** Every key id in the ring, the legacy id included when that key is present. Ids only. */
    public Set<String> keyIds() {
        return keys.keySet();
    }

    @Override
    public String toString() {
        return "EncryptionKeyRing[active=" + activeKeyId + ", ids=" + keys.keySet() + "]";
    }
}

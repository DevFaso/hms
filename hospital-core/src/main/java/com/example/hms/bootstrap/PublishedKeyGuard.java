package com.example.hms.bootstrap;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.Environment;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

import com.example.hms.security.crypto.EncryptionKeyRing;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Fails the start-up when, outside the developer and test profiles, an encryption key is the
 * development value committed in {@code application-local-h2.yml}. Sibling of
 * {@link JwtSecretValidator}, which does the same for the JWT signing secret.
 *
 * <p>A published key is refused only when it is the <em>active</em> (encrypting) key of its ring.
 * Present only as a retired, decrypt-only entry it is allowed, with an ERROR log line asking for the
 * re-encryption ({@code KeyRingReEncryptionService}, the super-admin encryption-key endpoint) and
 * the removal of the entry; refusing it would block the very rotation that retires it.
 *
 * <p>The committed values are read from that resource at start-up rather than copied into this
 * class, so the two cannot drift apart. The guarded settings are the TOTP encryption key, the PHI
 * column encryption key and the blind-index key.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class PublishedKeyGuard implements InitializingBean {

    static final String LOCAL_RESOURCE = "application-local-h2.yml";

    /** The properties that carry key material, including the key-ring list variants. */
    static final List<String> GUARDED_PROPERTIES = List.of(
        "app.security.totp-encryption-key",
        "app.security.totp-encryption-keys",
        "app.encryption.key",
        "app.encryption.keys",
        "app.encryption.index.key",
        "app.encryption.index.keys");

    /** The rings: legacy key property, key list property, active key id property. */
    static final List<String[]> RINGS = List.of(
        new String[] {"app.security.totp-encryption-key", "app.security.totp-encryption-keys",
            "app.security.totp-encryption-active-key-id"},
        new String[] {"app.encryption.key", "app.encryption.keys", "app.encryption.active-key-id"},
        new String[] {"app.encryption.index.key", "app.encryption.index.keys",
            "app.encryption.index.active-key-id"});

    /** Id of the key that predates key ids, as {@code EncryptionKeyRing} names it. */
    private static final String LEGACY_ID = "legacy";

    /** Properties holding a ring: comma-separated {@code id:key} entries, as {@code EncryptionKeyRing} parses them. */
    private static boolean isRing(String property) {
        return property.endsWith("keys");
    }


    private final Environment environment;

    @Override
    public void afterPropertiesSet() {
        String[] profiles = environment.getActiveProfiles();
        if (DeploymentProfiles.onlyDeveloperOrTest(profiles)) {
            return;
        }
        Map<String, List<String>> configured = new LinkedHashMap<>();
        for (String property : GUARDED_PROPERTIES) {
            configured.put(property, environmentValues(property));
        }
        for (String[] ring : RINGS) {
            configured.put(ring[2], environmentValues(ring[2]));
        }
        requirePhiKey(configured, profiles);
        for (String retired : validate(configured, loadPublishedKeys(new ClassPathResource(LOCAL_RESOURCE)), profiles)) {
            log.error("{}", retired);
        }
    }

    /**
     * Refuses to start a deployed profile with no PHI column key at all. Without one, an empty
     * database starts and only the first encrypted write fails, rolling back its transaction.
     */
    static void requirePhiKey(Map<String, List<String>> configured, String[] activeProfiles) {
        if (DeploymentProfiles.onlyDeveloperOrTest(activeProfiles)) {
            return;
        }
        boolean anyKey = false;
        for (String property : List.of("app.encryption.key", "app.encryption.keys")) {
            for (String raw : configured.getOrDefault(property, List.of())) {
                anyKey |= !individualKeys(property, raw).isEmpty();
            }
        }
        if (!anyKey) {
            throw new StartupConfigurationException("No PHI encryption key is configured (app.encryption.key or "
                + "app.encryption.keys), and profiles " + Arrays.toString(activeProfiles)
                + " are not developer or test profiles. Set APP_ENCRYPTION_KEYS and APP_ENCRYPTION_ACTIVE_KEY_ID.");
        }
    }

    /** The raw values of a property in this environment, including indexed list entries ({@code name[0]}). */
    private List<String> environmentValues(String property) {
        List<String> values = new ArrayList<>();
        values.add(environment.getProperty(property));
        if (environment instanceof ConfigurableEnvironment configurable) {
            for (PropertySource<?> source : configurable.getPropertySources()) {
                if (source instanceof EnumerablePropertySource<?> enumerable) {
                    for (String name : enumerable.getPropertyNames()) {
                        if (name.startsWith(property + "[")) {
                            values.add(environment.getProperty(name));
                        }
                    }
                }
            }
        }
        return values;
    }

    /**
     * The individual keys the local profile file commits for the guarded properties. Throws when the
     * file is missing or yields no key, so the guard can never silently check against nothing.
     */
    static List<String> loadPublishedKeys(Resource localYaml) {
        if (!localYaml.exists()) {
            throw new StartupConfigurationException(
                LOCAL_RESOURCE + " is not on the classpath, so development keys cannot be recognised; "
                    + "refusing to start outside developer or test profiles.");
        }
        List<String> keys = new ArrayList<>();
        try {
            for (PropertySource<?> source : new YamlPropertySourceLoader().load("local", localYaml)) {
                if (!(source instanceof EnumerablePropertySource<?> enumerable)) {
                    continue;
                }
                for (String property : GUARDED_PROPERTIES) {
                    for (String name : enumerable.getPropertyNames()) {
                        if (name.equals(property) || name.startsWith(property + "[")) {
                            Object value = enumerable.getProperty(name);
                            keys.addAll(individualKeys(property, value == null ? null : value.toString()));
                        }
                    }
                }
            }
        } catch (IOException e) {
            throw new StartupConfigurationException("Cannot read " + LOCAL_RESOURCE + " to check key material: "
                + e.getMessage());
        }
        if (keys.isEmpty()) {
            throw new StartupConfigurationException(
                LOCAL_RESOURCE + " yields no key material to compare against; refusing to start outside "
                    + "developer or test profiles.");
        }
        return keys;
    }

    /**
     * Splits a configured value into its individual keys the way the key-ring parser does: a ring is
     * comma-separated entries, each {@code id:key} (the key is what follows the first colon); a single
     * key setting is the value itself.
     */
    static List<String> individualKeys(String property, String value) {
        List<String> keys = new ArrayList<>();
        if (value == null || value.isBlank()) {
            return keys;
        }
        if (!isRing(property)) {
            keys.add(value.trim());
            return keys;
        }
        for (String entry : value.split(",")) {
            String trimmed = entry.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            int colon = trimmed.indexOf(':');
            keys.add(colon < 0 ? trimmed : trimmed.substring(colon + 1).trim());
        }
        return keys;
    }

    /**
     * Refuses a published key that is the active key of its ring; returns one message per published
     * key that is only a retired entry (no key value in it), for the caller to log at ERROR.
     *
     * @param configured the raw values of each guarded property and of each active-id property
     * @param published  the individual development keys committed to the source tree
     */
    static List<String> validate(Map<String, List<String>> configured, List<String> published,
                                 String[] activeProfiles) {
        List<String> retired = new ArrayList<>();
        if (DeploymentProfiles.onlyDeveloperOrTest(activeProfiles)) {
            return retired;
        }
        if (published.isEmpty()) {
            throw new StartupConfigurationException(
                "No published development keys to compare against; refusing to start outside developer or test profiles.");
        }
        for (String[] ring : RINGS) {
            // Every value seen for an id is kept: a scalar and an indexed source may disagree, and the
            // guard must not let one of them hide a published key the encryptor would use.
            Map<String, List<String>> entries = new LinkedHashMap<>();
            for (String raw : configured.getOrDefault(ring[0], List.of())) {
                if (raw != null && !raw.isBlank()) {
                    entries.computeIfAbsent(LEGACY_ID, k -> new ArrayList<>()).add(raw.trim());
                }
            }
            for (String raw : configured.getOrDefault(ring[1], List.of())) {
                addListed(entries, raw);
            }
            String active = "";
            for (String raw : configured.getOrDefault(ring[2], List.of())) {
                if (raw != null && !raw.isBlank()) {
                    active = raw.trim();
                }
            }
            // Same rule as EncryptionKeyRing.parse: a blank active id means the legacy key.
            if (active.isEmpty() && entries.containsKey(LEGACY_ID)) {
                active = LEGACY_ID;
            }
            for (Map.Entry<String, List<String>> entry : entries.entrySet()) {
                if (entry.getValue().stream().noneMatch(published::contains)) {
                    continue;
                }
                String id = EncryptionKeyRing.safeId(entry.getKey());
                String property = LEGACY_ID.equals(entry.getKey()) ? ring[0] : ring[1];
                if (entry.getKey().equals(active)) {
                    throw new StartupConfigurationException(
                        "Encryption key setting '" + property + "' (key id '" + id + "') is the ACTIVE key and is the "
                            + "development key committed in " + LOCAL_RESOURCE + ", and profiles "
                            + Arrays.toString(activeProfiles) + " are not developer or test profiles. "
                            + "Set a private active key (for example through its environment variable).");
                }
                retired.add("Encryption key setting '" + property + "' still holds the development key committed in "
                    + LOCAL_RESOURCE + " as retired entry '" + id + "'. Run the re-encryption "
                    + "(KeyRingReEncryptionService, the super-admin encryption-key endpoint) and then remove the entry.");
            }
        }
        return retired;
    }

    /** Adds the {@code id:key} entries of a ring value, as {@code EncryptionKeyRing} reads them. */
    private static void addListed(Map<String, List<String>> entries, String raw) {
        if (raw == null || raw.isBlank()) {
            return;
        }
        for (String entry : raw.split(",")) {
            String trimmed = entry.trim();
            int colon = trimmed.indexOf(':');
            if (colon > 0) {
                entries.computeIfAbsent(trimmed.substring(0, colon).trim(), k -> new ArrayList<>())
                    .add(trimmed.substring(colon + 1).trim());
            }
        }
    }
}

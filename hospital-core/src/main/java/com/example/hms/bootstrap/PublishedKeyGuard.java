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
        validate(configured, loadPublishedKeys(new ClassPathResource(LOCAL_RESOURCE)), profiles);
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
     * @param configured the raw values of each guarded property in this environment
     * @param published  the individual development keys committed to the source tree
     */
    static void validate(Map<String, List<String>> configured, List<String> published, String[] activeProfiles) {
        if (DeploymentProfiles.onlyDeveloperOrTest(activeProfiles)) {
            return;
        }
        if (published.isEmpty()) {
            throw new StartupConfigurationException(
                "No published development keys to compare against; refusing to start outside developer or test profiles.");
        }
        for (Map.Entry<String, List<String>> entry : configured.entrySet()) {
            for (String raw : entry.getValue()) {
                for (String key : individualKeys(entry.getKey(), raw)) {
                    if (published.contains(key)) {
                        throw new StartupConfigurationException(
                            "Encryption key setting '" + entry.getKey() + "' contains the development key committed in "
                                + LOCAL_RESOURCE + ", and profiles " + Arrays.toString(activeProfiles)
                                + " are not developer or test profiles. Set it to a private random value "
                                + "(for example through its environment variable).");
                    }
                }
            }
        }
    }
}

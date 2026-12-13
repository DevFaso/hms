package com.example.hms.bootstrap;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.Environment;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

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

    private final Environment environment;

    @Override
    public void afterPropertiesSet() {
        List<String> published = loadPublishedValues(new ClassPathResource(LOCAL_RESOURCE));
        List<String> configured = new ArrayList<>();
        for (String property : GUARDED_PROPERTIES) {
            configured.add(environment.getProperty(property));
        }
        validate(GUARDED_PROPERTIES, configured, published, environment.getActiveProfiles());
    }

    /** The values the local profile file commits for the guarded properties (blank ones skipped). */
    static List<String> loadPublishedValues(Resource localYaml) {
        List<String> values = new ArrayList<>();
        if (!localYaml.exists()) {
            return values;
        }
        try {
            for (PropertySource<?> source : new YamlPropertySourceLoader().load("local", localYaml)) {
                for (String property : GUARDED_PROPERTIES) {
                    Object value = source.getProperty(property);
                    if (value != null && !value.toString().isBlank()) {
                        values.add(value.toString().trim());
                    }
                }
            }
        } catch (IOException e) {
            throw new StartupConfigurationException("Cannot read " + LOCAL_RESOURCE + " to check key material: "
                + e.getMessage());
        }
        return values;
    }

    /**
     * @param properties names of the guarded properties, parallel to {@code configured}
     * @param configured the value each property has in this environment (may be null)
     * @param published  the development values committed to the source tree
     */
    static void validate(List<String> properties, List<String> configured, List<String> published,
                         String[] activeProfiles) {
        if (DeploymentProfiles.onlyDeveloperOrTest(activeProfiles)) {
            return;
        }
        for (int i = 0; i < properties.size(); i++) {
            String value = configured.get(i);
            if (value == null || value.isBlank()) {
                continue;
            }
            for (String committed : published) {
                if (containsEntry(value, committed)) {
                    throw new StartupConfigurationException(
                        "Encryption key setting '" + properties.get(i) + "' is the development value committed in "
                            + LOCAL_RESOURCE + ", and profiles " + Arrays.toString(activeProfiles)
                            + " are not developer or test profiles. Set it to a private random value "
                            + "(for example through its environment variable).");
                }
            }
        }
    }

    /** True when the whole value, or one comma/colon/semicolon-separated entry of a key ring, is the committed one. */
    private static boolean containsEntry(String value, String committed) {
        if (value.trim().equals(committed)) {
            return true;
        }
        for (String part : value.split("[,;\\s]+")) {
            String entry = part.contains(":") && !part.equals(committed)
                ? part.substring(part.lastIndexOf(':') + 1) : part;
            if (entry.equals(committed) || part.equals(committed)) {
                return true;
            }
        }
        return false;
    }
}

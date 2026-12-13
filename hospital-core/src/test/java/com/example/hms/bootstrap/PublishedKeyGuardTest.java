package com.example.hms.bootstrap;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.FileSystemResource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PublishedKeyGuardTest {

    private static final String[] PROD = {"prod"};
    private static final String[] LOCAL_H2 = {"local-h2"};
    private static final String[] TEST = {"test"};

    /** Fixture keys written for this test; they are not the committed values. */
    private static final List<String> PUBLISHED = List.of("fixture-published-key-one", "fixture-published-key-two");

    private static Map<String, List<String>> configured(String property, String value) {
        return Map.of(property, List.of(value));
    }

    @Test
    @DisplayName("the real local profile file yields key material")
    void loadsCommittedKeys() {
        assertThat(PublishedKeyGuard.loadPublishedKeys(new ClassPathResource(PublishedKeyGuard.LOCAL_RESOURCE)))
            .hasSizeGreaterThanOrEqualTo(2);
    }

    private static final String PUB1 = "fixture-published-key-one";
    private static final String PUB2 = "fixture-published-key-two";
    private static final String[] DEV = {"dev"};

    @Test
    @DisplayName("a single published key with no ring is the active key and is refused under prod and dev")
    void singlePublishedKeyRefused() {
        for (String property : List.of("app.security.totp-encryption-key", "app.encryption.key", "app.encryption.index.key")) {
            for (String[] profiles : List.of(PROD, DEV)) {
                assertThatThrownBy(() -> PublishedKeyGuard.validate(
                    configured(property, " " + PUB1 + " "), PUBLISHED, profiles))
                    .isInstanceOf(StartupConfigurationException.class)
                    .hasMessageContaining("ACTIVE");
            }
        }
    }

    @Test
    @DisplayName("a published key that is the active entry of a ring is refused, whatever its id")
    void activeRingEntryRefused() {
        Map<String, List<String>> configured = Map.of(
            "app.encryption.keys", List.of("k1:private-key-aaa, k9: " + PUB2),
            "app.encryption.active-key-id", List.of("k9"));
        assertThatThrownBy(() -> PublishedKeyGuard.validate(configured, PUBLISHED, PROD))
            .isInstanceOf(StartupConfigurationException.class).hasMessageContaining("ACTIVE");
        Map<String, List<String>> indexed = Map.of(
            "app.security.totp-encryption-keys", List.of("", "a:private", "b:" + PUB1),
            "app.security.totp-encryption-active-key-id", List.of("b"));
        assertThatThrownBy(() -> PublishedKeyGuard.validate(indexed, PUBLISHED, DEV))
            .isInstanceOf(StartupConfigurationException.class);
    }

    @Test
    @DisplayName("an indexed entry with the same id cannot hide a published active scalar entry")
    void conflictingSourcesCannotHidePublishedActiveKey() {
        Map<String, List<String>> configured = Map.of(
            "app.encryption.keys", List.of("k9:" + PUB2, "k9:private-key-zzz"),
            "app.encryption.active-key-id", List.of("k9"));
        assertThatThrownBy(() -> PublishedKeyGuard.validate(configured, PUBLISHED, PROD))
            .isInstanceOf(StartupConfigurationException.class).hasMessageContaining("ACTIVE");
    }

    @Test
    @DisplayName("a published legacy key with a private active ring entry starts and is reported as retired")
    void retiredLegacyKeyWarns() {
        for (String[] ring : PublishedKeyGuard.RINGS) {
            Map<String, List<String>> configured = Map.of(
                ring[0], List.of(PUB1),
                ring[1], List.of("k2:private-key-bbb"),
                ring[2], List.of("k2"));
            List<String> retired = PublishedKeyGuard.validate(configured, PUBLISHED, PROD);
            assertThat(retired).hasSize(1);
            assertThat(retired.get(0))
                .contains(ring[0]).contains("legacy").contains("KeyRingReEncryptionService")
                .doesNotContain(PUB1);
        }
    }

    @Test
    @DisplayName("a published entry in a ring that is not the active one is retired, not refused")
    void retiredListedKeyWarns() {
        Map<String, List<String>> configured = Map.of(
            "app.encryption.keys", List.of("old:" + PUB1 + ",new:private-key-ccc"),
            "app.encryption.active-key-id", List.of("new"));
        assertThat(PublishedKeyGuard.validate(configured, PUBLISHED, PROD)).hasSize(1);
    }

    @Test
    @DisplayName("private keys are accepted with nothing to report, and blank or unset ones are ignored")
    void privateKeysAccepted() {
        assertThat(PublishedKeyGuard.validate(
            Map.of("app.encryption.keys", List.of("k1:private-one,k2:private-two"),
                "app.encryption.active-key-id", List.of("k1")), PUBLISHED, PROD)).isEmpty();
        assertThat(PublishedKeyGuard.validate(
            Map.of("app.encryption.key", java.util.Arrays.asList((String) null),
                "app.security.totp-encryption-key", List.of(" ")), PUBLISHED, PROD)).isEmpty();
    }

    @Test
    @DisplayName("published keys are accepted under the developer and test profiles")
    void acceptedUnderLocalProfiles() {
        Map<String, List<String>> configured = configured("app.encryption.key", "fixture-published-key-one");
        assertThat(PublishedKeyGuard.validate(configured, PUBLISHED, LOCAL_H2)).isEmpty();
        assertThat(PublishedKeyGuard.validate(configured, PUBLISHED, TEST)).isEmpty();
    }

    @Test
    @DisplayName("no active profile counts as deployed")
    void noProfileIsDeployed() {
        assertThatThrownBy(() -> PublishedKeyGuard.validate(
            configured("app.encryption.key", "fixture-published-key-one"), PUBLISHED, new String[0]))
            .isInstanceOf(StartupConfigurationException.class);
    }

    @Test
    @DisplayName("fails closed: a missing local profile file is refused")
    void missingResourceFailsClosed() {
        assertThatThrownBy(() -> PublishedKeyGuard.loadPublishedKeys(new ClassPathResource("no-such-local-profile.yml")))
            .isInstanceOf(StartupConfigurationException.class)
            .hasMessageContaining("not on the classpath");
    }

    @Test
    @DisplayName("fails closed: a local profile file with no key material is refused")
    void emptyResourceFailsClosed() {
        ByteArrayResource noKeys = new ByteArrayResource("app:\n  other: value\n".getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> PublishedKeyGuard.loadPublishedKeys(noKeys))
            .isInstanceOf(StartupConfigurationException.class)
            .hasMessageContaining("no key material");
        assertThatThrownBy(() -> PublishedKeyGuard.validate(Map.of(), List.of(), PROD))
            .isInstanceOf(StartupConfigurationException.class);
    }

    @Test
    @DisplayName("an indexed YAML list in the local file is read key by key")
    void indexedYamlListLoaded() {
        ByteArrayResource yaml = new ByteArrayResource(
            "app:\n  encryption:\n    keys:\n      - k1:fixture-a\n      - k2:fixture-b\n".getBytes(StandardCharsets.UTF_8));
        assertThat(PublishedKeyGuard.loadPublishedKeys(yaml)).containsExactlyInAnyOrder("fixture-a", "fixture-b");
    }

    @Test
    @DisplayName("deployed-profile config files commit no key material, not even as a placeholder fallback")
    void deployedProfileFilesCommitNoKeyMaterial() throws IOException {
        List<String> found = new ArrayList<>();
        for (String file : List.of("application-dev.yml", "application-prod.yml")) {
            var resource = new FileSystemResource("src/main/resources/" + file);
            for (PropertySource<?> source : new YamlPropertySourceLoader().load(file, resource)) {
                if (!(source instanceof EnumerablePropertySource<?> enumerable)) {
                    continue;
                }
                for (String name : enumerable.getPropertyNames()) {
                    if (!isKeyProperty(name)) {
                        continue;
                    }
                    String raw = String.valueOf(enumerable.getProperty(name)).trim();
                    if (!(raw.isEmpty() || raw.matches("\\$\\{[A-Z0-9_]+:?}"))) {
                        found.add(file + " " + name);
                    }
                }
            }
        }
        assertThat(found).as("key settings must come from the environment with no committed default").isEmpty();
    }

    private static boolean isKeyProperty(String name) {
        for (String[] ring : PublishedKeyGuard.RINGS) {
            if (name.equals(ring[0]) || name.equals(ring[1]) || name.startsWith(ring[1] + "[")) {
                return true;
            }
        }
        return false;
    }

    @Test
    @DisplayName("a deployed profile with no PHI key refuses to start; a ring or a legacy key is enough")
    void deployedProfileNeedsAPhiKey() {
        assertThatThrownBy(() -> PublishedKeyGuard.requirePhiKey(
            Map.of("app.encryption.key", List.of(""), "app.encryption.keys", List.of("")), PROD))
            .isInstanceOf(StartupConfigurationException.class).hasMessageContaining("No PHI encryption key");
        assertThatThrownBy(() -> PublishedKeyGuard.requirePhiKey(Map.of(), new String[] {"dev"}))
            .isInstanceOf(StartupConfigurationException.class);
        PublishedKeyGuard.requirePhiKey(Map.of("app.encryption.keys", List.of("2026-12:private-key")), PROD);
        PublishedKeyGuard.requirePhiKey(Map.of("app.encryption.key", List.of("private-key")), PROD);
        PublishedKeyGuard.requirePhiKey(Map.of(), LOCAL_H2);
        PublishedKeyGuard.requirePhiKey(Map.of(), TEST);
    }
}

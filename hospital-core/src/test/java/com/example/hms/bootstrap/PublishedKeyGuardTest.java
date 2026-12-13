package com.example.hms.bootstrap;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ClassPathResource;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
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

    @Test
    @DisplayName("a single-key setting equal to a published key is refused under prod")
    void singleKeyRefused() {
        for (String property : List.of("app.security.totp-encryption-key", "app.encryption.key", "app.encryption.index.key")) {
            assertThatThrownBy(() -> PublishedKeyGuard.validate(
                configured(property, " fixture-published-key-one "), PUBLISHED, PROD))
                .isInstanceOf(StartupConfigurationException.class)
                .hasMessageContaining("committed");
        }
    }

    @Test
    @DisplayName("one published key reused in a ring under another key id is refused")
    void ringWithReusedKeyRefused() {
        String ring = "k1:private-key-aaa, k9: fixture-published-key-two";
        assertThatThrownBy(() -> PublishedKeyGuard.validate(
            configured("app.encryption.keys", ring), PUBLISHED, PROD))
            .isInstanceOf(StartupConfigurationException.class);
        assertThatThrownBy(() -> PublishedKeyGuard.validate(
            Map.of("app.security.totp-encryption-keys", List.of("a:private", "b:fixture-published-key-one")),
            PUBLISHED, PROD))
            .isInstanceOf(StartupConfigurationException.class);
    }

    @Test
    @DisplayName("indexed list entries are checked individually")
    void indexedEntriesRefused() {
        Map<String, List<String>> configured = Map.of("app.encryption.keys",
            List.of("", "k1:private-key-aaa", "k2:fixture-published-key-one"));
        assertThatThrownBy(() -> PublishedKeyGuard.validate(configured, PUBLISHED, PROD))
            .isInstanceOf(StartupConfigurationException.class);
    }

    @Test
    @DisplayName("private keys are accepted, and blank or unset ones are ignored")
    void privateKeysAccepted() {
        assertThatCode(() -> PublishedKeyGuard.validate(
            configured("app.encryption.keys", "k1:private-one,k2:private-two"), PUBLISHED, PROD))
            .doesNotThrowAnyException();
        assertThatCode(() -> PublishedKeyGuard.validate(
            Map.of("app.encryption.key", java.util.Arrays.asList((String) null), "app.security.totp-encryption-key", List.of(" ")),
            PUBLISHED, PROD))
            .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("published keys are accepted under the developer and test profiles")
    void acceptedUnderLocalProfiles() {
        Map<String, List<String>> configured = configured("app.encryption.key", "fixture-published-key-one");
        assertThatCode(() -> PublishedKeyGuard.validate(configured, PUBLISHED, LOCAL_H2)).doesNotThrowAnyException();
        assertThatCode(() -> PublishedKeyGuard.validate(configured, PUBLISHED, TEST)).doesNotThrowAnyException();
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
}

package com.example.hms.bootstrap;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PublishedKeyGuardTest {

    private static final String[] PROD = {"prod"};
    private static final String[] LOCAL_H2 = {"local-h2"};
    private static final String[] TEST = {"test"};
    private static final List<String> PROPS = PublishedKeyGuard.GUARDED_PROPERTIES;

    private final List<String> published =
        PublishedKeyGuard.loadPublishedValues(new ClassPathResource(PublishedKeyGuard.LOCAL_RESOURCE));

    /** A configuration where the guarded property at {@code index} has {@code value} and the rest are private. */
    private List<String> configuredWith(int index, String value) {
        String[] values = new String[PROPS.size()];
        Arrays.fill(values, "private-random-value");
        values[index] = value;
        return Arrays.asList(values);
    }

    @Test
    @DisplayName("the committed development values are found for the TOTP and PHI keys")
    void loadsCommittedValues() {
        assertThat(published).hasSizeGreaterThanOrEqualTo(2);
    }

    @Test
    @DisplayName("every guarded property is refused under a deployed profile when it holds the committed value")
    void refusedUnderDeployedProfile() {
        for (int i = 0; i < PROPS.size(); i++) {
            for (String committed : published) {
                List<String> configured = configuredWith(i, committed);
                assertThatThrownBy(() -> PublishedKeyGuard.validate(PROPS, configured, published, PROD))
                    .isInstanceOf(StartupConfigurationException.class)
                    .hasMessageContaining("committed");
            }
        }
    }

    @Test
    @DisplayName("a committed value inside a key ring is refused too")
    void refusedInsideKeyRing() {
        String ring = "k1:" + published.get(0);
        assertThatThrownBy(() -> PublishedKeyGuard.validate(PROPS, configuredWith(1, ring), published, PROD))
            .isInstanceOf(StartupConfigurationException.class);
    }

    @Test
    @DisplayName("private values are accepted under a deployed profile, and blank or unset ones are ignored")
    void acceptedWithPrivateValues() {
        assertThatCode(() -> PublishedKeyGuard.validate(PROPS, configuredWith(0, "another-key"), published, PROD))
            .doesNotThrowAnyException();
        assertThatCode(() -> PublishedKeyGuard.validate(PROPS, configuredWith(2, null), published, PROD))
            .doesNotThrowAnyException();
        assertThatCode(() -> PublishedKeyGuard.validate(PROPS, configuredWith(2, " "), published, PROD))
            .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("the committed values are accepted under the developer and test profiles")
    void acceptedUnderLocalProfiles() {
        for (int i = 0; i < PROPS.size(); i++) {
            List<String> configured = configuredWith(i, published.get(0));
            assertThatCode(() -> PublishedKeyGuard.validate(PROPS, configured, published, LOCAL_H2))
                .doesNotThrowAnyException();
            assertThatCode(() -> PublishedKeyGuard.validate(PROPS, configured, published, TEST))
                .doesNotThrowAnyException();
        }
    }

    @Test
    @DisplayName("no active profile counts as deployed")
    void noProfileIsDeployed() {
        List<String> configured = configuredWith(0, published.get(0));
        assertThatThrownBy(() -> PublishedKeyGuard.validate(PROPS, configured, published, new String[0]))
            .isInstanceOf(StartupConfigurationException.class);
    }
}

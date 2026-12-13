package com.example.hms.bootstrap;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.mock.env.MockEnvironment;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("A deployed environment accepts identity-provider tokens only with an audience configured")
class OidcStartupGuardTest {

    private static final String ISSUER = "https://keycloak.example.com/realms/hms";

    private static MockEnvironment environment(String... profiles) {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles(profiles);
        return environment;
    }

    @Test
    @DisplayName("every deployed profile refuses an issuer without an audience, naming both variables")
    void deployedProfileWithIssuerAndNoAudienceIsRefused() {
        for (String profile : DeploymentProfiles.DEPLOYED) {
            MockEnvironment unset = environment(profile).withProperty(OidcStartupGuard.ISSUER_URI, ISSUER);
            assertThatThrownBy(() -> OidcStartupGuard.check(unset)).as(profile + ", audience unset")
                .isInstanceOf(StartupConfigurationException.class)
                .hasMessageContaining("OIDC_ISSUER_URI")
                .hasMessageContaining("OIDC_AUDIENCE");
            // The shipped default: OIDC_AUDIENCE resolves to an empty string.
            MockEnvironment blank = environment(profile)
                .withProperty(OidcStartupGuard.ISSUER_URI, ISSUER)
                .withProperty(OidcStartupGuard.AUDIENCE, "  ");
            assertThatThrownBy(() -> OidcStartupGuard.check(blank)).as(profile + ", audience blank")
                .isInstanceOf(StartupConfigurationException.class);
        }
    }

    @Test
    @DisplayName("a platform environment named production is held to the rule whatever its profile")
    void productionByPlatformNameIsRefused() {
        MockEnvironment environment = environment("test")
            .withProperty("RAILWAY_ENVIRONMENT_NAME", "production")
            .withProperty(OidcStartupGuard.ISSUER_URI, ISSUER);
        assertThatThrownBy(() -> OidcStartupGuard.check(environment))
            .isInstanceOf(StartupConfigurationException.class);
    }

    @Test
    @DisplayName("a deployed profile with both the issuer and the audience starts")
    void deployedProfileWithAudienceStarts() {
        for (String profile : DeploymentProfiles.DEPLOYED) {
            MockEnvironment environment = environment(profile)
                .withProperty(OidcStartupGuard.ISSUER_URI, ISSUER)
                .withProperty(OidcStartupGuard.AUDIENCE, "hms-backend");
            assertThatCode(() -> OidcStartupGuard.check(environment)).as(profile).doesNotThrowAnyException();
        }
    }

    @Test
    @DisplayName("with the identity-provider sign-in off, no audience is asked of any profile")
    void noIssuerStartsEverywhere() {
        for (String profile : List.of("prod", "dev", "test", "local", "local-h2")) {
            assertThatCode(() -> OidcStartupGuard.check(environment(profile))).as(profile).doesNotThrowAnyException();
            MockEnvironment blankIssuer = environment(profile).withProperty(OidcStartupGuard.ISSUER_URI, "");
            assertThatCode(() -> OidcStartupGuard.check(blankIssuer)).as(profile).doesNotThrowAnyException();
        }
    }

    @Test
    @DisplayName("developer and test profiles may run the identity provider without an audience")
    void developerAndTestProfilesAreNotHeldToIt() {
        for (String profile : List.of("test", "local", "local-h2")) {
            MockEnvironment environment = environment(profile).withProperty(OidcStartupGuard.ISSUER_URI, ISSUER);
            assertThatCode(() -> OidcStartupGuard.check(environment)).as(profile).doesNotThrowAnyException();
        }
    }

    @Test
    @DisplayName("the guard is registered, so it runs at every start")
    void guardIsRegistered() throws IOException {
        // Read as text: instantiating every registered post-processor needs Boot's own arguments.
        List<String> registrations = new ArrayList<>();
        for (URL factories : Collections.list(getClass().getClassLoader().getResources("META-INF/spring.factories"))) {
            Properties properties = new Properties();
            try (InputStream in = factories.openStream()) {
                properties.load(in);
            }
            registrations.add(properties.getProperty(EnvironmentPostProcessor.class.getName(), ""));
        }
        assertThat(registrations).anySatisfy(registered ->
            assertThat(Arrays.asList(registered.split("\\s*,\\s*"))).contains(OidcStartupGuard.class.getName()));
    }
}

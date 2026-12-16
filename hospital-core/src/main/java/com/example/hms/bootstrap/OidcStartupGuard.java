package com.example.hms.bootstrap;

import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.Environment;
import org.springframework.util.StringUtils;

/**
 * Refuses to start a deployed environment that accepts identity-provider tokens without
 * checking who they were issued for.
 *
 * <p>{@code app.auth.oidc.issuer-uri} ({@code OIDC_ISSUER_URI}) switches the Keycloak
 * resource server on; {@code app.auth.oidc.audience} ({@code OIDC_AUDIENCE}) is the value the
 * token's {@code aud} claim must hold. With the first set and the second empty, any token the
 * realm signs is accepted, whichever client it was minted for. A deployed profile
 * ({@link DeploymentProfiles#DEPLOYED}), or a platform environment named production, therefore
 * needs both or neither. Developer and test profiles may still run without an audience.
 *
 * <p>Runs as an {@link EnvironmentPostProcessor} next to {@link SessionStoreStartupGuard}, so it
 * fails before any bean is created. Registered in {@code META-INF/spring.factories}.
 */
public class OidcStartupGuard implements EnvironmentPostProcessor, Ordered {

    static final String ISSUER_URI = "app.auth.oidc.issuer-uri";
    static final String AUDIENCE = "app.auth.oidc.audience";

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        check(environment);
    }

    static void check(Environment environment) {
        if (!StringUtils.hasText(environment.getProperty(ISSUER_URI))) {
            return;
        }
        boolean deployed = DeploymentProfiles.anyDeployed(environment.getActiveProfiles())
            || SessionStoreStartupGuard.isProduction(environment);
        if (deployed && !StringUtils.hasText(environment.getProperty(AUDIENCE))) {
            throw new StartupConfigurationException(
                "OIDC_ISSUER_URI (" + ISSUER_URI + ") is set but OIDC_AUDIENCE (" + AUDIENCE + ") is empty. "
                    + "A deployed environment must check the audience of identity-provider tokens: set "
                    + "OIDC_AUDIENCE to this API's client id in the realm (hms-backend), or unset "
                    + "OIDC_ISSUER_URI to switch the identity-provider sign-in off.");
        }
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }
}

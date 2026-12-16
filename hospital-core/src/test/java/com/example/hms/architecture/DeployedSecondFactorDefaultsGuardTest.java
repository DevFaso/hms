package com.example.hms.architecture;

import com.example.hms.model.Role;
import com.example.hms.security.HmsRoles;
import com.example.hms.security.RoleExpansion;
import com.example.hms.model.User;
import com.example.hms.model.UserRole;
import com.example.hms.security.SecondFactorRule;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.ResourcePropertySource;
import org.springframework.mock.env.MockEnvironment;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What a deployed environment gets when it overrides nothing:
 * <ul>
 *   <li>every administrator role (platform, organisation, hospital) is in the shipped
 *       {@code app.mfa.required-roles};</li>
 *   <li>every {@code require-mfa-strict} property the code reads resolves to {@code true}
 *       in the production profile, so a step-up is never skipped for an actor with no
 *       authenticator. A new property of that family fails here until production sets it.</li>
 *   <li>the realm ({@code keycloak/realm-export.json}) asks for a code at sign-in for every
 *       role the shipped list requires one of: the backend accepts such a role's token only
 *       with {@code otp} in {@code amr} ({@code OidcSecondFactorGate}), so a role the realm
 *       does not ask could never present one.</li>
 * </ul>
 */
class DeployedSecondFactorDefaultsGuardTest {

    private static final Path MAIN = Path.of("src", "main", "java");
    private static final Path REALM = Path.of("..", "keycloak", "realm-export.json");
    private static final String ROLE_CONDITION = "conditional-user-role";
    private static final String OTP_FORM = "auth-otp-form";
    private static final Pattern STRICT_PROPERTY = Pattern.compile("\\$\\{([a-z0-9.-]*require-mfa-strict)[:}]");

    /** {@code app.mfa.required-roles} as shipped, with no variable set. */
    private static List<String> shippedRequiredRoles() throws IOException {
        MockEnvironment environment = new MockEnvironment();
        environment.getPropertySources().addLast(
            new ResourcePropertySource(new ClassPathResource("application.properties")));
        return Arrays.stream(environment.getRequiredProperty("app.mfa.required-roles").split(","))
            .map(String::trim)
            .toList();
    }

    @Test
    @DisplayName("the shipped MFA role list names every administrator role")
    void shippedRoleListNamesEveryAdministratorRole() throws IOException {
        List<String> required = shippedRequiredRoles();

        assertThat(required).contains("ROLE_SUPER_ADMIN", "ROLE_ADMIN", "ROLE_HOSPITAL_ADMIN");
        for (String role : List.of("ROLE_SUPER_ADMIN", "ROLE_ADMIN", "ROLE_HOSPITAL_ADMIN")) {
            User account = new User();
            account.getUserRoles().add(UserRole.builder().role(Role.builder().code(role).build()).build());
            assertThat(SecondFactorRule.requiredFor(account, List.of(), required))
                .as("an account holding %s is asked for a second factor", role).isTrue();
        }
    }

    @Test
    @DisplayName("production turns every require-mfa-strict property on")
    void productionTurnsEveryStrictStepUpOn() throws IOException {
        Set<String> properties = new TreeSet<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                Matcher matcher = STRICT_PROPERTY.matcher(Files.readString(file, StandardCharsets.UTF_8));
                while (matcher.find()) {
                    properties.add(matcher.group(1));
                }
            }
        }
        assertThat(properties).as("the scan finds the family").contains(
            "hms.support-impersonation.require-mfa-strict",
            "hms.hospital-lifecycle.require-mfa-strict",
            "hms.tenant-lifecycle.require-mfa-strict");

        MockEnvironment production = new MockEnvironment();
        for (PropertySource<?> source : new YamlPropertySourceLoader()
                .load("application-prod", new ClassPathResource("application-prod.yml"))) {
            production.getPropertySources().addLast(source);
        }
        for (String property : properties) {
            assertThat(production.getProperty(property, Boolean.class))
                .as("%s in application-prod.yml, with no variable set", property).isTrue();
        }
    }

    // ── The realm asks for the code the backend requires ──

    @Test
    @DisplayName("the realm's sign-in asks every role on the shipped MFA list for a code, once")
    void realmAsksEveryRequiredRoleForACode() throws IOException {
        List<String> required = shippedRequiredRoles();
        JsonNode realm = new ObjectMapper().readTree(Files.readString(REALM, StandardCharsets.UTF_8));

        Map<String, JsonNode> flows = new HashMap<>();
        for (JsonNode flow : realm.path("authenticationFlows")) {
            flows.put(flow.path("alias").asText(), flow);
        }
        Map<String, JsonNode> configs = new HashMap<>();
        for (JsonNode config : realm.path("authenticatorConfig")) {
            configs.put(config.path("alias").asText(), config.path("config"));
        }

        // Every flow of the bound browser flow that holds an OTP form, with its role conditions.
        List<JsonNode> otpFlows = new ArrayList<>();
        collectOtpFlows(realm.path("browserFlow").asText(), flows, otpFlows, new TreeSet<>());
        String marker = null;
        List<JsonNode> others = new ArrayList<>();
        for (JsonNode flow : otpFlows) {
            String asked = mandatoryRoleOf(flow, configs);
            if (asked == null) {
                others.add(flow);
            } else {
                assertThat(marker).as("one subflow makes the code mandatory").isNull();
                marker = asked;
            }
        }
        assertThat(marker).as("a subflow of the bound browser flow asks a role for OTP whether or not it is set up")
            .isNotNull();
        for (JsonNode other : others) {
            assertThat(skipsRole(other, configs, marker))
                .as("%s skips the role the mandatory subflow asks, so nobody is asked twice",
                    other.path("alias").asText())
                .isTrue();
        }

        // The role the condition names exists (client.role, or a realm role).
        assertThat(roleExists(realm, marker)).as("the realm defines %s", marker).isTrue();

        // Every realm role whose authorities require the factor includes it.
        List<String> realmRoles = new ArrayList<>();
        for (JsonNode role : realm.path("roles").path("realm")) {
            String name = role.path("name").asText();
            realmRoles.add(name);
            User account = new User();
            for (String authority : RoleExpansion.expand(List.of(name))) {
                account.getUserRoles().add(
                    UserRole.builder().role(Role.builder().code(authority).build()).build());
            }
            if (SecondFactorRule.requiredFor(account, List.of(), required)) {
                assertThat(includes(realm, role, marker, 0))
                    .as("realm role %s must include %s: the backend refuses its token without a code",
                        name, marker)
                    .isTrue();
            }
        }
        assertThat(realmRoles).as("the walk saw the realm's roles").contains("ROLE_NURSE", "ROLE_DOCTOR");
        User nurse = new User();
        nurse.getUserRoles().add(UserRole.builder().role(Role.builder().code("ROLE_NURSE").build()).build());
        assertThat(SecondFactorRule.requiredFor(nurse, List.of(), required))
            .as("the check tells roles apart").isFalse();

        // A listed role the application knows is a role the realm can grant.
        for (String role : required) {
            if (HmsRoles.isHmsRole(role)) {
                assertThat(realmRoles).as("the realm defines the listed role %s", role).contains(role);
            }
        }

        // The claims both rules read reach the access token of every client.
        JsonNode profileScope = null;
        for (JsonNode scope : realm.path("clientScopes")) {
            if ("hms-profile".equals(scope.path("name").asText())) {
                profileScope = scope;
            }
        }
        assertThat(profileScope).isNotNull();
        Set<String> claims = new TreeSet<>();
        for (JsonNode mapper : profileScope.path("protocolMappers")) {
            if ("true".equals(mapper.path("config").path("access.token.claim").asText())) {
                claims.add(mapper.path("name").asText());
            }
        }
        assertThat(claims).as("hms-profile puts the second factor and the sign-in time in the access token")
            .contains("amr", "auth_time");
        for (JsonNode client : realm.path("clients")) {
            List<String> scopes = new ArrayList<>();
            client.path("defaultClientScopes").forEach(scope -> scopes.add(scope.asText()));
            assertThat(scopes).as("client %s carries hms-profile", client.path("clientId").asText())
                .contains("hms-profile");
        }
    }

    /** Walks the flow and its subflows; keeps each one that holds an enabled OTP form. */
    private static void collectOtpFlows(String alias, Map<String, JsonNode> flows, List<JsonNode> found,
                                        Set<String> seen) {
        JsonNode flow = flows.get(alias);
        if (flow == null || !seen.add(alias)) {
            return;
        }
        for (JsonNode execution : flow.path("authenticationExecutions")) {
            if ("DISABLED".equals(execution.path("requirement").asText())) {
                continue;
            }
            if (OTP_FORM.equals(execution.path("authenticator").asText())) {
                found.add(flow);
            }
            if (execution.hasNonNull("flowAlias")) {
                collectOtpFlows(execution.path("flowAlias").asText(), flows, found, seen);
            }
        }
    }

    /**
     * The role this flow makes OTP mandatory for: its only condition is one
     * required, not negated role condition, and its OTP form is required.
     * {@code null} for any other flow (the "if set up" one).
     */
    private static String mandatoryRoleOf(JsonNode flow, Map<String, JsonNode> configs) {
        String role = null;
        for (JsonNode execution : flow.path("authenticationExecutions")) {
            String authenticator = execution.path("authenticator").asText();
            boolean required = "REQUIRED".equals(execution.path("requirement").asText());
            if (OTP_FORM.equals(authenticator)) {
                if (!required) {
                    return null;
                }
            } else if (ROLE_CONDITION.equals(authenticator) && required && role == null) {
                JsonNode config = configs.get(execution.path("authenticatorConfig").asText());
                if (config == null || config.path("negate").asBoolean(false)) {
                    return null;
                }
                role = config.path("condUserRole").asText(null);
            } else {
                // Any further condition (user-configured, a second role) narrows who is asked.
                return null;
            }
        }
        return role;
    }

    /** The flow holds a required, negated condition on the role. */
    private static boolean skipsRole(JsonNode flow, Map<String, JsonNode> configs, String role) {
        for (JsonNode execution : flow.path("authenticationExecutions")) {
            JsonNode config = configs.get(execution.path("authenticatorConfig").asText());
            if (ROLE_CONDITION.equals(execution.path("authenticator").asText())
                    && "REQUIRED".equals(execution.path("requirement").asText())
                    && config != null
                    && config.path("negate").asBoolean(false)
                    && role.equals(config.path("condUserRole").asText())) {
                return true;
            }
        }
        return false;
    }

    /** {@code client.role} names a client role, anything else a realm role (Keycloak's own reading). */
    private static boolean roleExists(JsonNode realm, String role) {
        int dot = role.indexOf('.');
        JsonNode defined = dot < 0
            ? realm.path("roles").path("realm")
            : realm.path("roles").path("client").path(role.substring(0, dot));
        String name = dot < 0 ? role : role.substring(dot + 1);
        for (JsonNode candidate : defined) {
            if (name.equals(candidate.path("name").asText())) {
                return true;
            }
        }
        return false;
    }

    /** The realm role is the marker, or includes it through its composites (realm composites followed). */
    private static boolean includes(JsonNode realm, JsonNode role, String marker, int depth) {
        if (marker.equals(role.path("name").asText())) {
            return true;
        }
        int dot = marker.indexOf('.');
        if (dot >= 0) {
            for (JsonNode clientRole : role.path("composites").path("client").path(marker.substring(0, dot))) {
                if (marker.substring(dot + 1).equals(clientRole.asText())) {
                    return true;
                }
            }
        }
        if (depth > 8) {
            return false;
        }
        for (JsonNode included : role.path("composites").path("realm")) {
            if (dot < 0 && marker.equals(included.asText())) {
                return true;
            }
            for (JsonNode candidate : realm.path("roles").path("realm")) {
                if (included.asText().equals(candidate.path("name").asText())
                        && includes(realm, candidate, marker, depth + 1)) {
                    return true;
                }
            }
        }
        return false;
    }
}

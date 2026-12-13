package com.example.hms.architecture;

import com.example.hms.model.Role;
import com.example.hms.model.User;
import com.example.hms.model.UserRole;
import com.example.hms.security.SecondFactorRule;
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
import java.util.Arrays;
import java.util.List;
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
 * </ul>
 */
class DeployedSecondFactorDefaultsGuardTest {

    private static final Path MAIN = Path.of("src", "main", "java");
    private static final Pattern STRICT_PROPERTY = Pattern.compile("\\$\\{([a-z0-9.-]*require-mfa-strict)[:}]");

    @Test
    @DisplayName("the shipped MFA role list names every administrator role")
    void shippedRoleListNamesEveryAdministratorRole() throws IOException {
        MockEnvironment environment = new MockEnvironment();
        environment.getPropertySources().addLast(
            new ResourcePropertySource(new ClassPathResource("application.properties")));
        List<String> required = Arrays.stream(
                environment.getRequiredProperty("app.mfa.required-roles").split(","))
            .map(String::trim)
            .toList();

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
}

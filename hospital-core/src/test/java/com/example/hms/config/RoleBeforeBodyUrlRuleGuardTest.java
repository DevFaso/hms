package com.example.hms.config;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA D4282: a role an endpoint refuses got its request's field list (400) before
 * the refusal, because method security runs after the body is read and checked.
 * The writes below are refused by the URL rules instead, before the body is
 * read. The rules are matched in order, so each must come before the wider rule
 * that admits more roles; and a URL rule must never refuse a role its handler
 * admits.
 */
class RoleBeforeBodyUrlRuleGuardTest {

    private static final Path CONFIG = Path.of("src/main/java/com/example/hms/config/SecurityConfig.java");
    private static final Path CONTROLLERS = Path.of("src/main/java/com/example/hms/controller");

    @Test
    void organizationWritesAreRefusedBeforeTheBodyAndBeforeTheWiderRule() throws IOException {
        String config = Files.readString(CONFIG, StandardCharsets.UTF_8);
        int wider = config.indexOf(".requestMatchers(\"/organizations/**\")");
        assertThat(wider).as("the organisations rule").isPositive();
        for (String method : List.of("POST", "PUT", "PATCH", "DELETE")) {
            int narrow = config.indexOf(".requestMatchers(HttpMethod." + method
                + ", \"/organizations/**\").hasAuthority(ROLE_SUPER_ADMIN)");
            assertThat(narrow).as(method + " /organizations/** is the super-admin's").isPositive().isLessThan(wider);
        }
    }

    @Test
    void channelPreferenceWritesAreRefusedBeforeTheWiderPatientRule() throws IOException {
        String config = Files.readString(CONFIG, StandardCharsets.UTF_8);
        int narrow = config.indexOf(".requestMatchers(HttpMethod.PUT, \"/patients/*/channel-preferences\")");
        int wider = config.indexOf(".requestMatchers(HttpMethod.PUT, API_PATIENTS_PATTERN)");
        assertThat(narrow).isPositive().isLessThan(wider);
        String controller = Files.readString(
            CONTROLLERS.resolve("PatientChannelPreferenceController.java"), StandardCharsets.UTF_8);
        assertThat(controller).contains("hasAnyAuthority('ROLE_HOSPITAL_ADMIN','ROLE_RECEPTIONIST')");
    }

    /** Every write handler under /organizations admits the super-admin alone, so the URL rule refuses nobody it admits. */
    @Test
    void everyOrganizationWriteHandlerIsTheSuperAdminsAlone() throws IOException {
        Pattern write = Pattern.compile("@(Post|Put|Patch|Delete)Mapping[^\\n]*\\n\\s*@PreAuthorize\\(\"([^\"]+)\"\\)");
        List<String> wider = new ArrayList<>();
        int seen = 0;
        for (String name : List.of("OrganizationController.java", "OrganizationSecurityController.java")) {
            String src = Files.readString(CONTROLLERS.resolve(name), StandardCharsets.UTF_8);
            Matcher m = write.matcher(src);
            while (m.find()) {
                seen++;
                if (!m.group(2).equals("hasAuthority('ROLE_SUPER_ADMIN')")) {
                    wider.add(name + ": " + m.group(0).trim());
                }
            }
        }
        try (var files = Files.walk(CONTROLLERS)) {
            List<String> others = files.filter(f -> f.toString().endsWith(".java"))
                .filter(f -> !List.of("OrganizationController.java", "OrganizationSecurityController.java")
                    .contains(f.getFileName().toString()))
                .filter(f -> read(f).contains("@RequestMapping(\"/organizations"))
                .map(f -> f.getFileName().toString())
                .toList();
            assertThat(others).as("another controller under /organizations: check its writes' roles").isEmpty();
        }
        assertThat(seen).as("organisation writes found").isGreaterThanOrEqualTo(6);
        assertThat(wider).isEmpty();
    }

    private static String read(Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }
}

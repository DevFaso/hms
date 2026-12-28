package com.example.hms.config;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class SecurityConfigRegionPolicyMatcherTest {
    @Test
    void policyUpdateUsesThePlatformRoleAtRequestEntry() throws IOException {
        String source = Files.readString(Path.of("src/main/java/com/example/hms/config/SecurityConfig.java"));
        String matcher = ".requestMatchers(HttpMethod.PUT, \"/super-admin/data-residency/policies/*\")";
        int at = source.indexOf(matcher);
        assertThat(at).isPositive().isLessThan(source.indexOf(".anyRequest().authenticated()"));
        assertThat(source.substring(at + matcher.length()).stripLeading()).startsWith(".hasAuthority(ROLE_SUPER_ADMIN)");
    }
}

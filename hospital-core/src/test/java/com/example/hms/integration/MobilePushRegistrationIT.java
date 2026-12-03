package com.example.hms.integration;

import com.example.hms.BaseIT;
import com.example.hms.security.EncryptedStringConverter;
import com.example.hms.security.HospitalUserDetails;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Transactional
@Testcontainers
class MobilePushRegistrationIT extends BaseIT {
    @Container
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine");

    @Autowired WebApplicationContext context;
    @Autowired JdbcTemplate jdbc;
    @Autowired com.example.hms.service.MobilePushDeviceService pushDeviceService;

    @Test
    void registeringAgainReplacesTheStoredLocale() {
        UUID owner = ((HospitalUserDetails) account("+22600000031").getPrincipal()).getUserId();
        UUID installation = UUID.randomUUID();
        pushDeviceService.registerInstallation(installation, owner, "fixture-one", "ANDROID", "fr", "1");
        pushDeviceService.registerInstallation(installation, owner, "fixture-two", "ANDROID", "es", "2");
        assertEquals("es", jdbc.queryForObject(
            "SELECT locale FROM security.mobile_push_devices WHERE installation_id = ?", String.class, installation));
    }

    @DynamicPropertySource
    static void encryption(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        properties.add("spring.datasource.username", POSTGRES::getUsername);
        properties.add("spring.datasource.password", POSTGRES::getPassword);
        properties.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        properties.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
        properties.add("spring.jpa.hibernate.ddl-auto", () -> "none");
        properties.add("spring.liquibase.enabled", () -> "true");
        properties.add("spring.sql.init.mode", () -> "never");
        byte[] key = new byte[32];
        new SecureRandom().nextBytes(key);
        properties.add("app.encryption.key", () -> Base64.getEncoder().encodeToString(key));
    }

    @Test
    @org.springframework.security.test.context.support.WithMockUser(roles = "PATIENT")
    void registrationTracksTheCurrentAccountAndLatestDeviceToken() throws Exception {
        MockMvc mvc = MockMvcBuilders.webAppContextSetup(context).build();
        UUID installation = UUID.randomUUID();
        Authentication first = account("+22600000011");
        Authentication second = account("+22600000012");
        String route = "/me/push-devices/" + installation;
        for (Authentication caller : List.of(first, second, second)) {
            String platform = caller == first ? "ANDROID" : "IOS";
            String body = """
                {"token":"fixture-%s","platform":"%s","locale":"fr","appVersion":"1.0"}
                """.formatted(platform, platform);
            mvc.perform(put(route).principal(caller).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isNoContent());
        }
        mvc.perform(delete(route).principal(first)).andExpect(status().isNoContent());
        var row = jdbc.queryForMap("SELECT * FROM security.mobile_push_devices WHERE installation_id = ?", installation);
        assertEquals(((HospitalUserDetails) second.getPrincipal()).getUserId(), row.get("user_id"));
        assertEquals("IOS", row.get("platform"));
        assertEquals("fr", row.get("locale"));
        assertEquals("1.0", row.get("app_version"));
        String stored = (String) row.get("token_ciphertext");
        assertTrue(stored.startsWith("gcm1:"));
        assertEquals("fixture-IOS", new EncryptedStringConverter().convertToEntityAttribute(stored));
        mvc.perform(delete(route).principal(second)).andExpect(status().isNoContent());
        mvc.perform(delete(route).principal(second)).andExpect(status().isNoContent());
        assertEquals(0, jdbc.queryForObject(
            "SELECT count(*) FROM security.mobile_push_devices WHERE installation_id = ?", Integer.class, installation));
    }

    private Authentication account(String phone) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
            INSERT INTO security.users (id, username, first_name, last_name, password_hash, email, phone_number,
                is_active, is_deleted, force_password_change, created_at, updated_at)
            VALUES (?, ?, 'Camille', 'Test', 'fixture', ?, ?, true, false, false, now(), now())
            """, id, id.toString(), id + "@example.test", phone);
        HospitalUserDetails details = mock(HospitalUserDetails.class);
        when(details.getUserId()).thenReturn(id);
        return new UsernamePasswordAuthenticationToken(details, null, List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_PATIENT")));
    }
}

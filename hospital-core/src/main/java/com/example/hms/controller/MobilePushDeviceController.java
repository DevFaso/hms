package com.example.hms.controller;

import com.example.hms.security.EncryptedStringConverter;
import com.example.hms.security.PrincipalUserIds;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/me/push-devices/{installationId}")
public class MobilePushDeviceController {
    private final JdbcTemplate jdbc;
    private final EncryptedStringConverter encryption = new EncryptedStringConverter();

    public MobilePushDeviceController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    enum Platform { ANDROID, IOS }

    record Registration(@NotBlank @Size(max = 4096) String token, @NotNull Platform platform,
                        @Size(max = 64) String locale, @Size(max = 128) String appVersion) {
        @Override
        public String toString() {
            return "Registration[platform=" + platform + "]";
        }
    }

    @PutMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void register(@PathVariable UUID installationId, @RequestBody @Valid Registration registration,
                         Authentication authentication) {
        UUID owner = owner(authentication);
        jdbc.update("""
            INSERT INTO security.mobile_push_devices
                (installation_id, user_id, token_ciphertext, platform, locale, app_version)
            VALUES (?, ?, ?, ?, ?, ?)
            ON CONFLICT (installation_id) DO UPDATE SET
                user_id = excluded.user_id, token_ciphertext = excluded.token_ciphertext,
                platform = excluded.platform, locale = excluded.locale, app_version = excluded.app_version
            """, installationId, owner, encryption.convertToDatabaseColumn(registration.token()),
            registration.platform().name(), registration.locale(), registration.appVersion());
    }

    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unregister(@PathVariable UUID installationId, Authentication authentication) {
        jdbc.update("DELETE FROM security.mobile_push_devices WHERE installation_id = ? AND user_id = ?",
            installationId, owner(authentication));
    }

    private static UUID owner(Authentication authentication) {
        return PrincipalUserIds.of(authentication)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED));
    }
}

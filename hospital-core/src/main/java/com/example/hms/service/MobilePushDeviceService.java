package com.example.hms.service;

import com.example.hms.security.EncryptedStringConverter;
import java.util.UUID;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class MobilePushDeviceService {
    private static final String COLUMNS =
        "(installation_id, user_id, token_ciphertext, platform, locale, app_version)";
    private static final String REGISTER_POSTGRES = "INSERT INTO security.mobile_push_devices " + COLUMNS + """
         VALUES (?, ?, ?, ?, ?, ?)
         ON CONFLICT (installation_id) DO UPDATE SET
             user_id = excluded.user_id, token_ciphertext = excluded.token_ciphertext,
             platform = excluded.platform, locale = excluded.locale, app_version = excluded.app_version
        """;
    private static final String REGISTER_H2 = "MERGE INTO security.mobile_push_devices " + COLUMNS
        + " KEY (installation_id) VALUES (?, ?, ?, ?, ?, ?)";

    private final JdbcTemplate jdbc;
    private final EncryptedStringConverter encryption = new EncryptedStringConverter();

    public MobilePushDeviceService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void registerInstallation(UUID installationId, UUID owner, String token, String platform,
                                     String locale, String appVersion) {
        String ciphertext = encryption.convertToDatabaseColumn(token);
        jdbc.execute((ConnectionCallback<Void>) connection -> {
            String sql = "H2".equals(connection.getMetaData().getDatabaseProductName()) ? REGISTER_H2 : REGISTER_POSTGRES;
            try (var statement = connection.prepareStatement(sql)) {
                statement.setObject(1, installationId);
                statement.setObject(2, owner);
                statement.setString(3, ciphertext);
                statement.setString(4, platform);
                statement.setString(5, locale);
                statement.setString(6, appVersion);
                statement.executeUpdate();
            }
            return null;
        });
    }

    public void unregisterInstallation(UUID installationId, UUID owner) {
        jdbc.update("DELETE FROM security.mobile_push_devices WHERE installation_id = ? AND user_id = ?",
            installationId, owner);
    }
}

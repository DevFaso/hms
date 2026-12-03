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
    private static final int MAX_DEVICES = 5;
    private static final String INSERT_DEVICE = "INSERT INTO security.mobile_push_devices " + COLUMNS
            + " VALUES (?, ?, ?, ?, ?, ?)";
    private static final String INSERT_IF_ABSENT_H2 = """
            MERGE INTO security.mobile_push_devices d USING (VALUES(CAST(? AS UUID), CAST(? AS UUID),
              CAST(? AS VARCHAR), CAST(? AS VARCHAR), CAST(? AS VARCHAR), CAST(? AS VARCHAR)))
              s(id, owner, token, platform, locale, version)
            ON d.installation_id = s.id WHEN NOT MATCHED THEN INSERT
              (installation_id, user_id, token_ciphertext, platform, locale, app_version)
              VALUES(s.id, s.owner, s.token, s.platform, s.locale, s.version)
            """;

    private final JdbcTemplate jdbc;
    private final EncryptedStringConverter encryption = new EncryptedStringConverter();

    public MobilePushDeviceService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @org.springframework.transaction.annotation.Transactional
    public void registerInstallation(UUID installationId, UUID owner, String token, String platform,
                                     String locale, String appVersion) {
        // Serialize every registration and eviction for this account, including its first device.
        var active = jdbc.queryForList("SELECT id FROM security.users WHERE id = ? AND is_active = true "
                + "AND is_deleted = false FOR UPDATE", UUID.class, owner);
        if (active.isEmpty()) throw new org.springframework.security.access.AccessDeniedException("access.denied");

        String ciphertext = encryption.convertToDatabaseColumn(token);
        boolean h2 = Boolean.TRUE.equals(jdbc.execute((ConnectionCallback<Boolean>) connection ->
                "H2".equals(connection.getMetaData().getDatabaseProductName())));
        // PostgreSQL locks the conflicting installation even when the WHERE clause skips the update.
        int inserted = jdbc.update(h2 ? INSERT_IF_ABSENT_H2 : INSERT_DEVICE
                        + " ON CONFLICT (installation_id) DO UPDATE SET user_id=EXCLUDED.user_id WHERE FALSE",
                installationId, owner, ciphertext, platform, locale, appVersion);
        if (inserted == 0) {
            UUID current = jdbc.queryForObject("SELECT user_id FROM security.mobile_push_devices WHERE installation_id = ? FOR UPDATE",
                    UUID.class, installationId);
            if (owner.equals(current)) {
                jdbc.update("UPDATE security.mobile_push_devices SET token_ciphertext=?, platform=?, locale=?, app_version=? "
                        + "WHERE installation_id=?", ciphertext, platform, locale, appVersion, installationId);
            } else {
                unregisterInstallation(installationId, current);
                jdbc.update(INSERT_DEVICE, installationId, owner, ciphertext, platform, locale, appVersion);
            }
        }
        jdbc.update("DELETE FROM security.mobile_push_devices WHERE user_id = ? AND installation_id IN "
                + "(SELECT installation_id FROM security.mobile_push_devices WHERE user_id = ? "
                + "ORDER BY registration_order DESC OFFSET ? ROWS)", owner, owner, MAX_DEVICES);
    }

    public void unregisterInstallation(UUID installationId, UUID owner) {
        jdbc.update("DELETE FROM security.mobile_push_devices WHERE installation_id = ? AND user_id = ?",
            installationId, owner);
    }
}

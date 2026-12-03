package com.example.hms.security;

import com.example.hms.service.MobilePushDeviceService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;

class MobileDeviceRetentionTest {
    private final UUID owner = UUID.randomUUID();
    private final UUID nextOwner = UUID.randomUUID();
    private final DriverManagerDataSource source = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
    private final JdbcTemplate db = new JdbcTemplate(source);
    private final MobilePushDeviceService service = new MobilePushDeviceService(db);
    private SecretKey prior;

    @BeforeEach void setup() throws Exception {
        prior = EncryptionKeyHolder.getKeyForTesting();
        EncryptionKeyHolder.setKeyForTesting(KeyGenerator.getInstance("AES").generateKey());
        db.execute("create schema security");
        db.execute("create table security.users (id uuid primary key, is_active boolean default true, is_deleted boolean default false)");
        db.update("insert into security.users(id) values (?), (?)", owner, nextOwner);
        db.execute(Files.readString(Path.of("src/main/resources/db/migration/V506__mobile_push_devices.sql")));
    }

    @AfterEach void restore() { EncryptionKeyHolder.setKeyForTesting(prior); }

    private void register(UUID id, UUID account) {
        new TransactionTemplate(new DataSourceTransactionManager(source)).executeWithoutResult(tx ->
                service.registerInstallation(id, account, "fixture", "IOS", "fr", "1"));
    }

    @Test void sixthInstallationDropsOnlyThatOwnersOldestDevice() {
        UUID oldest = UUID.randomUUID();
        register(oldest, owner);
        register(UUID.randomUUID(), nextOwner);
        for (int i = 0; i < 5; i++) register(UUID.randomUUID(), owner);
        assertEquals(5, db.queryForObject("select count(*) from security.mobile_push_devices where user_id=?", Integer.class, owner));
        assertEquals(0, db.queryForObject("select count(*) from security.mobile_push_devices where installation_id=?", Integer.class, oldest));
        assertEquals(1, db.queryForObject("select count(*) from security.mobile_push_devices where user_id=?", Integer.class, nextOwner));
    }

    @Test void transferCreatesAFreshRowAndRetryKeepsIt() {
        UUID id = UUID.randomUUID();
        db.execute("alter table security.mobile_push_devices add row_generation uuid default random_uuid()");
        register(id, owner);
        String query = "select row_generation from security.mobile_push_devices where installation_id=?";
        UUID original = db.queryForObject(query, UUID.class, id);
        register(id, nextOwner);
        UUID replacement = db.queryForObject(query, UUID.class, id);
        assertNotEquals(original, replacement);
        register(id, nextOwner);
        assertEquals(replacement, db.queryForObject(query, UUID.class, id));
    }
}

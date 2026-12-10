package com.example.hms.security.rotation;

import com.example.hms.model.Notification;
import com.example.hms.repository.NotificationRepository;
import com.example.hms.security.EncryptionKeyHolder;
import com.example.hms.security.crypto.EncryptionKeyRing;
import com.example.hms.security.crypto.TotpSecretEncryptor;
import com.example.hms.service.AuditEventLogService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * The key ring on real PostgreSQL built by Liquibase, with the real entity mappings: the registry finds
 * every encrypted column, the usage scan and the re-encryption statements run on every one of them
 * (the sealed jsonb document included), and a rotated value reads back whole.
 */
@Testcontainers
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({EncryptionKeyHolder.class, TotpSecretEncryptor.class, EncryptedColumnRegistry.class, KeyRings.class,
    EncryptionKeyUsageScanner.class, IdentifierIndexUsageScanner.class})
@DisplayName("Key ring rotation on PostgreSQL, over every encrypted column")
class KeyRingRotationPostgresIT {

    @Container
    @SuppressWarnings("resource")
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
        .withDatabaseName("hms_key_ring")
        .withUsername("hms_test_user")
        .withPassword("hms_test_pass");

    @DynamicPropertySource
    static void realDatabase(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "none");
        registry.add("spring.liquibase.enabled", () -> "true");
        registry.add("spring.sql.init.mode", () -> "never");
    }

    private static final String BODY = "Résultat critique : Potassium 6,8 mmol/L pour Traore Awa";

    @Autowired private EncryptedColumnRegistry registry;
    @Autowired private EncryptionKeyUsageScanner scanner;
    @Autowired private KeyRings keyRings;
    @Autowired private NotificationRepository notifications;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactionManager;

    private EncryptionKeyRing original;
    private final List<UUID> created = new ArrayList<>();

    @BeforeEach
    void remember() {
        original = EncryptionKeyHolder.getRing();
    }

    @AfterEach
    void restore() {
        notifications.deleteAllByIdInBatch(created);
        created.clear();
        EncryptionKeyHolder.setRingForTesting(original);
    }

    private KeyRingReEncryptionService service() {
        return new KeyRingReEncryptionService(jdbc, transactionManager, registry, keyRings,
            mock(AuditEventLogService.class));
    }

    private static EncryptionKeyRing rotated(EncryptionKeyRing from) {
        // The key every environment already has stays in the ring; k2 becomes the active one.
        return EncryptionKeyRing.parse("legacy",
            java.util.Base64.getEncoder().encodeToString(from.legacyKey().getEncoded()),
            "list", "k2:" + RotationTestDb.b64(2), "active", "k2", EncryptionKeyRing.Encoding.BASE64);
    }

    private UUID notification(String body, List<Object> args) {
        UUID id = notifications.save(Notification.builder().message(body).messageKey("keyring.test.key")
            .messageArgs(args).recipientUsername("keyring-" + UUID.randomUUID()).type("CRITICAL_LAB_RESULT")
            .createdAt(LocalDateTime.now()).read(false).build()).getId();
        created.add(id);
        return id;
    }

    private String storedBody(UUID id) {
        return jdbc.queryForObject("SELECT message FROM security.notifications WHERE id = ?", String.class, id);
    }

    private String storedArgs(UUID id) {
        return jdbc.queryForObject("SELECT CAST(message_args AS TEXT) FROM security.notifications WHERE id = ?",
            String.class, id);
    }

    @Test
    @DisplayName("the registry finds every encrypted attribute of every entity, and the SQL-only table")
    void theRegistryIsComplete() throws IOException {
        List<EncryptedColumn> columns = registry.columns();

        assertThat(registry.unsupported()).as("no encrypted attribute is left out").isEmpty();
        assertThat(columns).extracting(EncryptedColumn::label).contains(
            "security.notifications.message", "security.notifications.message_args",
            "security.mobile_push_devices.token_ciphertext");
        assertThat(columns).filteredOn(c -> c.label().equals("security.notifications.message_args"))
            .extracting(EncryptedColumn::shape).containsExactly(EncryptedColumn.Shape.SEALED_JSON);
        assertThat(columns).filteredOn(c -> c.family() == EncryptedColumn.Family.TOTP)
            .extracting(EncryptedColumn::column).containsExactlyInAnyOrder("totp_secret", "pending_totp_secret");

        // Held to the source: one registry column per annotated field.
        // The identifier converter is a subclass: its columns hold the same ciphertext, behind its switch.
        long annotated = annotatedFields("EncryptedStringConverter") + annotatedFields("EncryptedIdentifierConverter");
        assertThat(annotated).isGreaterThan(40);
        assertThat(columns).filteredOn(c -> c.family() == EncryptedColumn.Family.FIELD
                && c.shape() == EncryptedColumn.Shape.TEXT && c.entity() != null)
            .as("every @Convert field of EncryptedStringConverter or EncryptedIdentifierConverter is a registry column")
            .hasSize((int) annotated);
        assertThat(columns).filteredOn(c -> c.shape() == EncryptedColumn.Shape.SEALED_JSON)
            .hasSize((int) (annotatedFields("SealedJsonListConverter")
                + annotatedFields("SealedIdentifierJsonListConverter")));
        assertThat(columns).filteredOn(c -> c.family() == EncryptedColumn.Family.TOTP)
            .hasSize((int) annotatedFields("TotpSecretEncryptor"));
    }

    private static long annotatedFields(String converter) throws IOException {
        // Any spelling of the annotation (qualified or not), in mapped entities and embeddables:
        // collection elements are encrypted fields too; a Javadoc mention elsewhere is not a field.
        Pattern annotation = Pattern.compile("@(?:jakarta\\.persistence\\.)?Convert\\([^)]*\\b" + converter
            + "\\.class[^)]*\\)");
        long count = 0;
        try (Stream<Path> files = Files.walk(Paths.get("src/main/java"))) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                String source = Files.readString(file, StandardCharsets.UTF_8);
                if (!source.contains("@Entity") && !source.contains("@Embeddable")) {
                    continue;
                }
                Matcher matcher = annotation.matcher(source);
                while (matcher.find()) {
                    count++;
                }
            }
        }
        return count;
    }

    @Test
    @DisplayName("the usage scan reads every encrypted column of the real schema")
    void theScanReadsEveryColumn() {
        UUID id = notification(BODY, List.of(7, "Traore Awa"));
        assertThat(storedBody(id)).startsWith("gcm1:");

        KeyUsageReport report = scanner.scan();

        KeyUsageReport.FamilyUsage field = report.families().get(EncryptedColumn.Family.FIELD);
        KeyUsageReport.FamilyUsage totp = report.families().get(EncryptedColumn.Family.TOTP);
        assertThat(field.columnsNotScanned()).as("every field column's statements run on PostgreSQL").isEmpty();
        assertThat(totp.columnsNotScanned()).isEmpty();
        assertThat(field.columnsScanned() + totp.columnsScanned()).isEqualTo(registry.columns().size());
        assertThat(field.referencedKeyIds()).containsExactly("legacy");
        assertThat(field.missingKeyIds()).isEmpty();
        assertThat(report.hasMissingKeys()).isFalse();
    }

    @Test
    @DisplayName("a rotation moves the text column and the sealed jsonb document, page after page, and both read back")
    void rotationOnTheRealSchema() {
        List<Object> args = List.of(7, "Traore Awa", Map.of("key", "lab.test.potassium"));
        UUID first = notification(BODY, args);
        UUID bare = notification("Sans argument", null);
        // More than one page of the job, to cross a page boundary on a uuid key.
        for (int i = 0; i < KeyRingReEncryptionService.BATCH_SIZE + 30; i++) {
            notification(BODY + " #" + i, null);
        }
        assertThat(storedBody(first)).startsWith("gcm1:");
        assertThat(storedArgs(first)).startsWith("{\"sealed\": \"gcm1:");
        EncryptionKeyHolder.setRingForTesting(rotated(original));

        ReEncryptionReport report = service().run(10_000, null);

        assertThat(report.outcome()).as(report.toString()).isEqualTo(ReEncryptionReport.Outcome.COMPLETE);
        assertThat(report.columns()).as("no column's statements failed on PostgreSQL")
            .noneMatch(ReEncryptionReport.ColumnResult::failed);
        assertThat(report.reEncrypted()).isEqualTo(created.size() + 1L);
        assertThat(storedBody(first)).startsWith("gcm2:k2:").doesNotContain("Traore", "Potassium");
        assertThat(storedArgs(first)).startsWith("{\"sealed\": \"gcm2:k2:").doesNotContain("Traore", "potassium");
        assertThat(storedBody(bare)).startsWith("gcm2:k2:");
        assertThat(storedArgs(bare)).isNull();
        assertThat(jdbc.queryForObject(
            "SELECT COUNT(*) FROM security.notifications WHERE message LIKE 'gcm1:%'", Long.class)).isZero();
        Notification read = notifications.findById(first).orElseThrow();
        assertThat(read.getMessage()).isEqualTo(BODY);
        assertThat(read.getMessageArgs()).isEqualTo(args);

        // Idempotent, and the scan agrees that nothing is left on the older key.
        ReEncryptionReport again = service().run(10_000, null);
        assertThat(again.examined()).isZero();
        assertThat(again.outcome()).isEqualTo(ReEncryptionReport.Outcome.COMPLETE);
        KeyUsageReport.FamilyUsage field = scanner.scan().families().get(EncryptedColumn.Family.FIELD);
        assertThat(field.referencedKeyIds()).containsExactly("k2");
        assertThat(field.staleKeyIds()).isEmpty();
        assertThat(field.missingKeyIds()).isEmpty();

        // A value written after the rotation carries the active key id straight away.
        UUID later = notification(BODY, args);
        assertThat(storedBody(later)).startsWith("gcm2:k2:");
        assertThat(storedArgs(later)).startsWith("{\"sealed\": \"gcm2:k2:");
        assertThat(notifications.findById(later).orElseThrow().getMessageArgs()).isEqualTo(args);
    }
}

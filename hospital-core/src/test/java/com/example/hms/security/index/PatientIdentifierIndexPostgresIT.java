package com.example.hms.security.index;

import com.example.hms.security.IdentifierEncryptionSwitch;
import com.example.hms.security.EncryptedStringConverter;
import com.example.hms.security.rotation.IdentifierEncryptionBackfill;
import com.example.hms.fhir.mapper.PatientFhirMapper;
import com.example.hms.model.LabOrder;
import com.example.hms.model.LabSpecimen;
import com.example.hms.model.Patient;
import com.example.hms.utility.Hl7v2MessageBuilder;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.security.BlindIndex;
import com.example.hms.security.BlindIndex.Label;
import com.example.hms.security.BlindIndexKeyHolder;
import com.example.hms.security.EncryptionKeyHolder;
import com.example.hms.security.crypto.EncryptionKeyRing;
import com.example.hms.security.crypto.TotpSecretEncryptor;
import com.example.hms.security.rotation.EncryptedColumn;
import com.example.hms.security.rotation.EncryptedColumnRegistry;
import com.example.hms.security.rotation.EncryptionKeyUsageScanner;
import com.example.hms.security.rotation.IdentifierIndexRebuildService;
import com.example.hms.security.rotation.IdentifierIndexReport;
import com.example.hms.security.rotation.IdentifierIndexUsage;
import com.example.hms.security.rotation.IdentifierIndexUsageScanner;
import com.example.hms.security.rotation.KeyRingReEncryptionService;
import com.example.hms.security.rotation.KeyRings;
import com.example.hms.security.rotation.KeyUsageReport;
import com.example.hms.security.rotation.ReEncryptionReport;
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
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The patient identifier indexes on real PostgreSQL built by Liquibase (V530): the write path, the
 * rebuild run and the usage report run on the migrated tables, with their foreign key and their types.
 */
@Testcontainers
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({EncryptionKeyHolder.class, TotpSecretEncryptor.class, EncryptedColumnRegistry.class, KeyRings.class,
    EncryptionKeyUsageScanner.class, IdentifierIndexUsageScanner.class})
@DisplayName("Patient identifier indexes on PostgreSQL, on the migrated schema")
class PatientIdentifierIndexPostgresIT {

    @Container
    @SuppressWarnings("resource")
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
        .withDatabaseName("hms_identifier_index")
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

    @Autowired private PatientRepository patients;
    @Autowired private UserRepository users;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private KeyRings keyRings;
    @Autowired private EncryptedColumnRegistry registry;
    @Autowired private EncryptionKeyUsageScanner scanner;

    private PatientIndexFixture fixture;
    private EncryptionKeyRing indexRingBefore;
    private EncryptionKeyRing fieldRingBefore;

    @BeforeEach
    void setUp() {
        indexRingBefore = BlindIndexKeyHolder.getRing();
        fieldRingBefore = EncryptionKeyHolder.getRing();
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.single());
        fixture = new PatientIndexFixture(patients, users, jdbc);
    }

    @AfterEach
    void tearDown() {
        fixture.cleanUp();
        BlindIndexKeyHolder.setRingForTesting(indexRingBefore);
        EncryptionKeyHolder.setRingForTesting(fieldRingBefore);
    }

    private IdentifierIndexRebuildService rebuild() {
        return new IdentifierIndexRebuildService(jdbc, transactionManager, keyRings, mock(AuditEventLogService.class),
            0, false);
    }

    @Test
    @DisplayName("V530: the index columns, the token table and its keys exist, and the identifier columns are text")
    void theMigratedSchema() {
        List<String> text = jdbc.queryForList("""
            SELECT column_name FROM information_schema.columns
             WHERE table_schema = 'clinical' AND table_name = 'patients' AND data_type = 'text'
               AND column_name IN ('first_name', 'last_name', 'middle_name', 'phone_number_primary',
                   'phone_number_secondary', 'email', 'city', 'state', 'zip_code')
            """, String.class);
        assertThat(text).hasSize(9);
        List<String> indexed = jdbc.queryForList("""
            SELECT indexname FROM pg_indexes WHERE schemaname = 'clinical'
               AND tablename IN ('patients', 'patient_search_tokens') AND indexname LIKE '%bidx'
            """, String.class);
        // The six of V530 and the national health code's (V810).
        assertThat(indexed).hasSize(7).contains("idx_patient_national_health_code_bidx");
        assertThat(jdbc.queryForObject("""
            SELECT COUNT(*) FROM pg_indexes WHERE schemaname = 'clinical' AND tablename = 'patients'
               AND indexname = 'idx_patient_email_bidx' AND indexdef LIKE 'CREATE UNIQUE%'
            """, Long.class)).as("relatives share an e-mail address: the entry's index is not unique").isZero();
        assertThat(jdbc.queryForObject("""
            SELECT confdeltype FROM pg_constraint WHERE conname = 'fk_patient_search_tokens_patient'
            """, String.class)).as("a patient's tokens go with the patient").isEqualTo("c");
    }

    private IdentifierEncryptionBackfill runnerFor(List<EncryptedColumn> targets) {
        var testRegistry = mock(EncryptedColumnRegistry.class);
        when(testRegistry.identifiers()).thenReturn(targets);
        var indexes = mock(IdentifierIndexUsageScanner.class);
        var ready = new IdentifierIndexUsage("clinical.patients", 1, 1, 0, 0, 0, List.of(), null, 0, 0);
        when(indexes.scan(BlindIndex.activeKeyId()))
            .thenReturn(new IdentifierIndexUsageScanner.Result(List.of(ready), Set.of()));
        return new IdentifierEncryptionBackfill(testRegistry, jdbc, indexes, mock(AuditEventLogService.class), transactionManager);
    }

    @Test
    void legacyJsonArraysAndWrappedListsSurviveBothDirections() {
        boolean previous = IdentifierEncryptionSwitch.isOn();
        jdbc.execute("CREATE TABLE storage_json_fixture (id int PRIMARY KEY, payload jsonb)");
        try {
            jdbc.update("INSERT INTO storage_json_fixture VALUES (1, CAST(? AS jsonb)), (2, jsonb_build_object('sealed', CAST(? AS text)))",
                "[1]", "[2]");
            var runner = runnerFor(List.of(new EncryptedColumn(EncryptedColumn.Family.FIELD,
                "storage_json_fixture", "id", "payload", EncryptedColumn.Shape.SEALED_JSON, null)));
            EncryptionKeyHolder.setRingForTesting(IndexTestKeys.field());
            IdentifierEncryptionSwitch.setForTesting(true);
            assertThat(runner.run(false, 2, null).converted()).isEqualTo(2);
            assertThat(jdbc.queryForList("SELECT payload ->> 'sealed' FROM storage_json_fixture", String.class))
                .allMatch(EncryptedStringConverter.CIPHER::isCiphertext);
            IdentifierEncryptionSwitch.setForTesting(false);
            assertThat(runner.run(true, 2, null).converted()).isEqualTo(2);
            assertThat(jdbc.queryForList("SELECT payload::text FROM storage_json_fixture ORDER BY id", String.class))
                .containsExactly("[1]", "[2]");
        } finally {
            IdentifierEncryptionSwitch.setForTesting(previous);
            jdbc.execute("DROP TABLE storage_json_fixture");
        }
    }

    @Test
    void reversalReportsUnreadableAndConflictingCellsAndCommitsOtherValues() {
        boolean previous = IdentifierEncryptionSwitch.isOn();
        jdbc.execute("CREATE TABLE storage_unique_fixture (id int PRIMARY KEY, payload text UNIQUE)");
        try {
            EncryptionKeyHolder.setRingForTesting(IndexTestKeys.field());
            var cipher = new EncryptedStringConverter();
            jdbc.update("INSERT INTO storage_unique_fixture VALUES (1, ?), (2, ?), (3, ?), (4, ?)",
                "first", cipher.convertToDatabaseColumn("first"), "gcm1:invalid", cipher.convertToDatabaseColumn("second"));
            var runner = runnerFor(List.of(new EncryptedColumn(EncryptedColumn.Family.FIELD,
                "storage_unique_fixture", "id", "payload", EncryptedColumn.Shape.TEXT, null)));
            IdentifierEncryptionSwitch.setForTesting(false);
            var result = runner.run(true, 10, null);
            assertThat(result.outcome()).isEqualTo(IdentifierEncryptionBackfill.Outcome.INCOMPLETE);
            assertThat(result.conflicts()).isOne();
            assertThat(result.unreadable()).isOne();
            assertThat(result.converted()).isOne();
            assertThat(jdbc.queryForObject("SELECT payload FROM storage_unique_fixture WHERE id = 4", String.class))
                .isEqualTo("second");
        } finally {
            IdentifierEncryptionSwitch.setForTesting(previous);
            jdbc.execute("DROP TABLE storage_unique_fixture");
        }
    }

    @Test
    void forwardAndReverseConvertOnlyIdentifierColumnsAndResumeAtTheRowLimit() {
        boolean previous = IdentifierEncryptionSwitch.isOn();
        try {
            EncryptionKeyHolder.setRingForTesting(IndexTestKeys.field());
            IdentifierEncryptionSwitch.setForTesting(false);
            UUID id = fixture.patient("Test", null, "Patient", "+22670001009", "storage@example.invalid");
            var targets = registry.identifiers().stream().filter(c -> c.label().equals("clinical.patients.first_name")
                || c.label().equals("clinical.patients.last_name")).toList();
            assertThat(targets).hasSize(2);
            var runner = runnerFor(targets);
            IdentifierEncryptionSwitch.setForTesting(true);
            assertThat(runner.run(false, 1, null).converted()).isEqualTo(1);
            runner.run(false, 100000, null);
            assertThat(runner.run(false, 1, null).converted()).isZero();
            assertThat(jdbc.queryForObject("SELECT first_name FROM clinical.patients WHERE id = ?", String.class, id))
                .isNotEqualTo("Test");
            assertThat(patients.findById(id).orElseThrow().getFirstName()).isEqualTo("Test");
            assertThat(runner.run(true, 1, null).outcome().name()).isEqualTo("NOT_READY");
            IdentifierEncryptionSwitch.setForTesting(false);
            assertThat(runner.run(true, 100000, null).outcome().name()).isEqualTo("COMPLETE");
            assertThat(jdbc.queryForObject("SELECT first_name FROM clinical.patients WHERE id = ?", String.class, id))
                .isEqualTo("Test");
            assertThat(runner.run(true, 1, null).converted()).isZero();
        } finally {
            IdentifierEncryptionSwitch.setForTesting(previous);
        }
    }

    @Test
    void encryptedPatientRoundTripsAndIndexesThePlainName() {
        boolean previous = IdentifierEncryptionSwitch.isOn();
        try {
            EncryptionKeyHolder.setRingForTesting(IndexTestKeys.field());
            IdentifierEncryptionSwitch.setForTesting(true);
            UUID id = fixture.patient("First", "Middle", "Family", "+22670001002", "fixture@example.invalid");
            new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
                Patient patient = patients.findById(id).orElseThrow();
                patient.setCity("City");
                patient.setState("Region");
                patient.setZipCode("0000");
                patient.setPhoneNumberSecondary("+22670001003");
            });
            var values = jdbc.queryForMap("""
                SELECT first_name, middle_name, last_name, phone_number_primary, phone_number_secondary,
                       email, city, state, zip_code FROM clinical.patients WHERE id = ?
                """, id);
            assertThat(values).hasSize(9);
            assertThat(values.values()).allSatisfy(value ->
                assertThat(EncryptedStringConverter.CIPHER.isCiphertext((String) value)).isTrue());
            assertThat(scanner.scan().identifierStorage()).filteredOn(column -> column.column().equals("clinical.patients.city"))
                .singleElement().satisfies(column -> assertThat(column.encrypted()).isPositive());
            assertThat(fixture.tokens(id)).isEqualTo(PatientIndexFixture.expectedTokens("legacy", "first", "middle", "family"));
            Patient loaded = patients.findById(id).orElseThrow();
            assertThat(loaded.getCity()).isEqualTo("City");
            var resource = new PatientFhirMapper().toFhir(loaded, null);
            assertThat(resource.getNameFirstRep().getFamily()).isEqualTo("Family");
            assertThat(resource.getAddressFirstRep().getPostalCode()).isEqualTo("0000");
            assertThat(resource.getTelecom()).extracting(org.hl7.fhir.r4.model.ContactPoint::getValue)
                .contains("+22670001002", "fixture@example.invalid");
            var order = new LabOrder();
            order.setPatient(loaded);
            var specimen = new LabSpecimen();
            specimen.setLabOrder(order);
            assertThat(new Hl7v2MessageBuilder().buildOml021(specimen)).contains("Family^First^Middle");
        } finally {
            IdentifierEncryptionSwitch.setForTesting(previous);
        }
    }

    @Test
    @DisplayName("a patient saved through the repository is indexed in its transaction; its tokens go when it goes")
    void theWritePath() {
        UUID id = fixture.patient("Awa", "Mariam", "Kaboré", "+226 70 00 10 02", "Awa.PG1@Example.org");

        Map<String, Object> columns = fixture.columns(id);
        assertThat(columns).containsEntry("search_index_key_id", "legacy");
        assertThat(columns).containsEntry("email_bidx", BlindIndex.of(Label.PATIENT_EMAIL, "awa.pg1@example.org"));
        assertThat(columns).containsEntry("phone_primary_e164_bidx", BlindIndex.of(Label.PATIENT_PHONE_E164, "70001002"));
        assertThat(columns).containsEntry("family_key_bidx", BlindIndex.of(Label.PATIENT_FAMILY_KEY, "kabore"));
        assertThat(fixture.tokens(id)).isEqualTo(PatientIndexFixture.expectedTokens("legacy", "awa", "mariam", "kabore"));

        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            Patient patient = patients.findById(id).orElseThrow();
            patient.setLastName("Ki-Zerbo");
            patient.setMiddleName(null);
        });
        assertThat(fixture.tokens(id)).isEqualTo(PatientIndexFixture.expectedTokens("legacy", "awa", null, "ki zerbo"));

        // Two relatives on one e-mail address: both are indexed, with the same entry.
        UUID relative = fixture.patient("Issa", null, "Kaboré", "+22670001002", "awa.pg1@example.org");
        assertThat(fixture.columns(relative).get("email_bidx")).isEqualTo(columns.get("email_bidx"));

        jdbc.update("DELETE FROM clinical.patients WHERE id = ?", id);
        assertThat(fixture.tokens(id)).isEmpty();
        assertThat(fixture.tokens(relative)).isNotEmpty();
    }

    @Test
    @DisplayName("a patient created and removed in one transaction commits, with no token left")
    void createdAndRemovedInOneTransaction() {
        UUID[] id = new UUID[1];
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            com.example.hms.model.User user = users.save(com.example.hms.model.User.builder()
                .username("idx-gone-" + UUID.randomUUID()).passwordHash("hashed-password")
                .email(UUID.randomUUID() + "@index.test").firstName("Compte").lastName("Fictif")
                .phoneNumber("+22659990002").isActive(true).build());
            Patient patient = patients.saveAndFlush(Patient.builder().firstName("Issa").lastName("Zongo")
                .dateOfBirth(java.time.LocalDate.of(1988, 1, 1)).phoneNumberPrimary("+22670001003").user(user).build());
            id[0] = patient.getId();
            patients.delete(patient);
            patients.flush();
            users.delete(user);
        });

        assertThat(patients.existsById(id[0])).isFalse();
        assertThat(fixture.tokens(id[0])).isEmpty();
    }

    @Test
    @DisplayName("the run indexes the rows written before the key, twice with no change, and the report says so")
    void backfillAndReport() {
        BlindIndexKeyHolder.setRingForTesting(null);
        UUID first = fixture.patient("Awa", null, "Kaboré", "+22670001002", "awa.pg2@example.org");
        UUID second = fixture.patient("Ki", null, "Ba", "70 11 22 33", null);
        IdentifierIndexUsage unindexed = scanner.scan().identifierIndexes().get(0);
        assertThat(unindexed.notIndexed()).isGreaterThanOrEqualTo(2);
        assertThat(rebuild().run(1_000, null).outcome()).isEqualTo(IdentifierIndexReport.Outcome.NOT_CONFIGURED);
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.single());

        IdentifierIndexReport report = rebuild().run(10_000, null);

        assertThat(report.outcome()).as(report.toString()).isEqualTo(IdentifierIndexReport.Outcome.COMPLETE);
        assertThat(report.indexed()).isGreaterThanOrEqualTo(2);
        assertThat(report.failed() + report.unreadable()).isZero();
        assertThat(fixture.columns(first).get("email_bidx")).isEqualTo(BlindIndex.of(Label.PATIENT_EMAIL, "awa.pg2@example.org"));
        assertThat(fixture.tokens(first)).isEqualTo(PatientIndexFixture.expectedTokens("legacy", "awa", null, "kabore"));
        assertThat(fixture.columns(second).get("email_bidx")).isNull();
        assertThat(fixture.tokens(second)).hasSize(2);
        Map<String, Object> columns = fixture.columns(first);
        Set<String> tokens = fixture.tokens(first);

        IdentifierIndexReport again = rebuild().run(10_000, null);

        assertThat(again.examined()).isZero();
        assertThat(again.outcome()).isEqualTo(IdentifierIndexReport.Outcome.COMPLETE);
        assertThat(fixture.columns(first)).isEqualTo(columns);
        assertThat(fixture.tokens(first)).isEqualTo(tokens);
        KeyUsageReport usage = scanner.scan();
        IdentifierIndexUsage table = usage.identifierIndexes().get(0);
        assertThat(table.table()).isEqualTo("clinical.patients");
        assertThat(table.isCurrent()).isTrue();
        assertThat(table.onActiveKey()).isEqualTo(table.rows());
        KeyUsageReport.FamilyUsage index = usage.families().get(EncryptedColumn.Family.INDEX);
        assertThat(index.referencedKeyIds()).containsExactly("legacy");
        assertThat(index.missingKeyIds()).isEmpty();
        assertThat(index.columnsNotScanned()).isEmpty();
        assertThat(usage.isComplete()).isTrue();
    }

    @Test
    @DisplayName("values changed by a statement that does not index: the report counts the row, the run repairs it")
    void aRowChangedWithoutTheWritePathIsRepaired() {
        UUID id = fixture.patient("Awa", null, "Kaboré", "+22670001002", "awa.pg6@example.org");
        assertThat(rebuild().run(10_000, null).outcome()).isEqualTo(IdentifierIndexReport.Outcome.COMPLETE);
        long before = scanner.scan().identifierIndexes().get(0).outOfDate();
        jdbc.update("UPDATE clinical.patients SET first_name = 'Aminata', phone_number_primary = '+22676111213'"
            + " WHERE id = ?", id);

        assertThat(scanner.scan().identifierIndexes().get(0).outOfDate()).isEqualTo(before + 1);
        IdentifierIndexReport report = rebuild().run(10_000, null);

        assertThat(report.indexed()).isEqualTo(1);
        assertThat(fixture.columns(id))
            .containsEntry("phone_primary_e164_bidx", BlindIndex.of(Label.PATIENT_PHONE_E164, "76111213"));
        assertThat(fixture.tokens(id)).isEqualTo(PatientIndexFixture.expectedTokens("legacy", "aminata", null, "kabore"));
        assertThat(scanner.scan().identifierIndexes().get(0).outOfDate()).isEqualTo(before);
    }

    @Test
    @DisplayName("an index-key rotation: the run rebuilds every row under the new key, and the old id leaves the report")
    void indexKeyRotation() {
        UUID id = fixture.patient("Awa", null, "Kaboré", "+22670001002", "awa.pg3@example.org");
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.rotated());
        KeyUsageReport.FamilyUsage during = scanner.scan().families().get(EncryptedColumn.Family.INDEX);
        assertThat(during.activeKeyId()).isEqualTo("k2");
        assertThat(during.staleKeyIds()).containsExactly("legacy");

        IdentifierIndexReport report = rebuild().run(10_000, null);

        assertThat(report.outcome()).isEqualTo(IdentifierIndexReport.Outcome.COMPLETE);
        assertThat(fixture.columns(id).get("search_index_key_id")).isEqualTo("k2");
        assertThat(fixture.tokens(id)).isEqualTo(PatientIndexFixture.expectedTokens("k2", "awa", null, "kabore"));
        KeyUsageReport after = scanner.scan();
        assertThat(after.families().get(EncryptedColumn.Family.INDEX).referencedKeyIds()).containsExactly("k2");
        assertThat(after.identifierIndexes().get(0).isCurrent()).isTrue();
    }

    @Test
    @DisplayName("with the index key removed, the entries name a key that is not configured, and the report shows it")
    void aRemovedIndexKeyIsReportedMissing() {
        fixture.patient("Awa", null, "Kaboré", "+22670001002", "awa.pg4@example.org");
        BlindIndexKeyHolder.setRingForTesting(null);

        KeyUsageReport usage = scanner.scan();

        assertThat(usage.families().get(EncryptedColumn.Family.INDEX).missingKeyIds()).containsExactly("legacy");
        assertThat(usage.hasMissingKeys()).isTrue();
    }

    @Test
    @DisplayName("a field-key rotation re-encrypts the patient's encrypted columns and leaves its index untouched")
    void fieldKeyRotationLeavesTheIndex() {
        UUID id = fixture.patient("Awa", null, "Kaboré", "+22670001002", "awa.pg5@example.org");
        new TransactionTemplate(transactionManager).executeWithoutResult(
            status -> patients.findById(id).orElseThrow().setAddressLine1("Secteur 12, Ouagadougou"));
        String address = jdbc.queryForObject("SELECT address_line1 FROM clinical.patients WHERE id = ?", String.class, id);
        assertThat(address).startsWith("gcm1:");
        Map<String, Object> columns = fixture.columns(id);
        Set<String> tokens = fixture.tokens(id);
        byte[] rawK2 = new byte[32];
        java.util.Arrays.fill(rawK2, (byte) 42);
        EncryptionKeyHolder.setRingForTesting(EncryptionKeyRing.parse("legacy",
            Base64.getEncoder().encodeToString(fieldRingBefore.legacyKey().getEncoded()), "list",
            "k2:" + Base64.getEncoder().encodeToString(rawK2), "active", "k2", EncryptionKeyRing.Encoding.BASE64));

        ReEncryptionReport report = new KeyRingReEncryptionService(jdbc, transactionManager, registry, keyRings,
            mock(AuditEventLogService.class)).run(10_000, null);

        assertThat(report.outcome()).as(report.toString()).isEqualTo(ReEncryptionReport.Outcome.COMPLETE);
        assertThat(jdbc.queryForObject("SELECT address_line1 FROM clinical.patients WHERE id = ?", String.class, id))
            .startsWith("gcm2:k2:");
        assertThat(fixture.columns(id)).isEqualTo(columns);
        assertThat(fixture.tokens(id)).isEqualTo(tokens);
        assertThat(rebuild().run(10_000, null).examined()).as("nothing to rebuild after a field-key rotation").isZero();
        assertThat(patients.findById(id).orElseThrow().getAddressLine1()).isEqualTo("Secteur 12, Ouagadougou");
    }
}

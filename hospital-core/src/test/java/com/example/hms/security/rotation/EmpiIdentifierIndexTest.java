package com.example.hms.security.rotation;

import com.example.hms.enums.empi.EmpiAliasType;
import com.example.hms.model.empi.EmpiIdentityAlias;
import com.example.hms.model.empi.EmpiMasterIdentity;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.empi.EmpiIdentityAliasRepository;
import com.example.hms.repository.empi.EmpiMasterIdentityRepository;
import com.example.hms.security.*;
import com.example.hms.security.crypto.EncryptionKeyRing;
import com.example.hms.security.index.*;
import com.example.hms.security.index.EmpiIdentifierIndexWriter.Kind;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.service.AuditEventLogService;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.mock;

@DataJpaTest
@ActiveProfiles("test")
@Import(EncryptionKeyHolder.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class EmpiIdentifierIndexTest {
    enum State { NO_KEY, INDEXED, ENCRYPTED }
    @Autowired EmpiIdentityAliasRepository aliases;
    @Autowired EmpiMasterIdentityRepository masters;
    @Autowired PatientRepository patients;
    @Autowired UserRepository users;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;
    @Autowired jakarta.persistence.EntityManagerFactory entityManagers;
    private EncryptionKeyRing oldField;
    private EncryptionKeyRing oldIndex;
    private boolean oldSwitch;
    private PatientIndexFixture fixture;
    private final List<UUID> aliasIds = new ArrayList<>();
    private final List<UUID> masterIds = new ArrayList<>();

    @BeforeEach void before() {
        oldField = EncryptionKeyHolder.getRing(); oldIndex = BlindIndexKeyHolder.getRing();
        oldSwitch = IdentifierEncryptionSwitch.isOn();
        fixture = new PatientIndexFixture(patients, users, jdbc);
        HospitalContextHolder.setContext(HospitalContext.builder().superAdmin(true).build());
        enter(State.NO_KEY);
    }
    @AfterEach void after() {
        for (UUID id : aliasIds) jdbc.update("DELETE FROM empi.identity_aliases WHERE id = ?", id);
        for (UUID id : masterIds) jdbc.update("DELETE FROM empi.master_identities WHERE id = ?", id);
        fixture.cleanUp(); HospitalContextHolder.clear();
        IdentifierEncryptionSwitch.setForTesting(oldSwitch);
        EncryptionKeyHolder.setRingForTesting(oldField); BlindIndexKeyHolder.setRingForTesting(oldIndex);
    }
    void enter(State state) {
        EncryptionKeyHolder.setRingForTesting(IndexTestKeys.field());
        BlindIndexKeyHolder.setRingForTesting(state == State.NO_KEY ? null : IndexTestKeys.single());
        IdentifierEncryptionSwitch.setForTesting(state == State.ENCRYPTED);
    }
    private EmpiIdentityAlias alias(EmpiAliasType type, String value, UUID owner) {
        var identity = masters.saveAndFlush(EmpiMasterIdentity.builder().empiNumber("QA-" + UUID.randomUUID()).build());
        masterIds.add(identity.getId());
        var alias = aliases.saveAndFlush(EmpiIdentityAlias.builder().masterIdentity(identity).aliasType(type)
            .aliasValue(value).nationalUniqueIdPatientId(owner).build());
        aliasIds.add(alias.getId());
        return alias;
    }
    private String column(UUID id, String column) {
        // Constant column choices; identifiers are never placed into SQL.
        String sql = "entry".equals(column) ? "SELECT alias_value_bidx FROM empi.identity_aliases WHERE id = ?"
            : "SELECT alias_value FROM empi.identity_aliases WHERE id = ?";
        return jdbc.queryForObject(sql, String.class, id);
    }
    private IdentifierIndexRebuildService service(Kind kind) {
        return new IdentifierIndexRebuildService(jdbc, transactions, new KeyRings(null), mock(AuditEventLogService.class), 0, false)
            .limitedTo(kind.table());
    }

    @ParameterizedTest @EnumSource(State.class)
    void aliasesKeepAllThreeLookupsAndOnlyCiphertextIsStoredWhenEnabled(State state) {
        enter(state);
        var alias = alias(EmpiAliasType.MRN, "qa-record-01", null);
        assertThat(aliases.existsByAliasTypeAndAliasValueIgnoreCase(EmpiAliasType.MRN, "QA-RECORD-01")).isTrue();
        assertThat(aliases.findByAliasTypeAndAliasValueIgnoreCase(EmpiAliasType.MRN, "QA-RECORD-01"))
            .map(EmpiIdentityAlias::getId).contains(alias.getId());
        assertThat(masters.findByAliasesAliasTypeAndAliasesAliasValue(EmpiAliasType.MRN, "QA-RECORD-01"))
            .map(EmpiMasterIdentity::getId).contains(alias.getMasterIdentity().getId());
        assertThat(aliases.existsByAliasTypeAndAliasValueIgnoreCase(EmpiAliasType.PASSPORT, "QA-RECORD-01")).isFalse();
        assertThat(column(alias.getId(), "value").equals("qa-record-01")).isEqualTo(state != State.ENCRYPTED);
        assertThat(column(alias.getId(), "entry") == null).isEqualTo(state == State.NO_KEY);
        assertThat(alias.toString()).doesNotContain("qa-record-01");
    }

    @Test void legacyPlaintextAndRetainedKeyEntriesRemainReadableAfterTheSwitchAndRotation() {
        var legacy = alias(EmpiAliasType.MRN, "qa-legacy", null);
        enter(State.INDEXED);
        var indexed = alias(EmpiAliasType.PASSPORT, "qa-indexed", null);
        enter(State.ENCRYPTED);
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.rotated());
        assertThat(aliases.findByAliasTypeAndAliasValueIgnoreCase(EmpiAliasType.MRN, "QA-LEGACY")).map(EmpiIdentityAlias::getId).contains(legacy.getId());
        assertThat(aliases.findByAliasTypeAndAliasValueIgnoreCase(EmpiAliasType.PASSPORT, "QA-INDEXED")).map(EmpiIdentityAlias::getId).contains(indexed.getId());
        assertThat(service(Kind.ALIAS).run(1000, null).outcome()).isEqualTo(IdentifierIndexReport.Outcome.COMPLETE);
        assertThat(column(legacy.getId(), "entry")).startsWith("k2.");
        assertThat(column(indexed.getId(), "entry")).startsWith("k2.");
        assertThat(service(Kind.ALIAS).run(1000, null).indexed()).isZero();
    }

    @Test void privateAliasesStayOutsidePublicLookupAndUniqueNamespace() {
        enter(State.ENCRYPTED);
        var publicAlias = alias(EmpiAliasType.NATIONAL_ID, "qa-private", null);
        var first = alias(EmpiAliasType.NATIONAL_ID, "qa-private", UUID.randomUUID());
        alias(EmpiAliasType.NATIONAL_ID, "qa-private", UUID.randomUUID());
        assertThat(column(first.getId(), "entry")).isNull();
        assertThat(aliases.findByAliasTypeAndAliasValueIgnoreCase(EmpiAliasType.NATIONAL_ID, "qa-private"))
            .map(EmpiIdentityAlias::getId).contains(publicAlias.getId());
    }

    @Test void conflictsAreReportedAndEncryptedWritesRefuseAnUnindexedDuplicate() {
        alias(EmpiAliasType.MRN, "qa-conflict", null);
        alias(EmpiAliasType.MRN, "QA-CONFLICT", null);
        enter(State.INDEXED);
        var result = service(Kind.ALIAS).run(1000, null);
        assertThat(result.conflicts()).isEqualTo(2);
        assertThat(result.outcome()).isEqualTo(IdentifierIndexReport.Outcome.INCOMPLETE);
        IdentifierEncryptionSwitch.setForTesting(true);
        assertThatThrownBy(() -> alias(EmpiAliasType.MRN, "Qa-Conflict", null)).isInstanceOf(RuntimeException.class);
        assertThat(aliases.existsByAliasTypeAndAliasValueIgnoreCase(EmpiAliasType.MRN, "QA-CONFLICT")).isTrue();
        assertThatThrownBy(() -> aliases.findByAliasTypeAndAliasValueIgnoreCase(EmpiAliasType.MRN, "qa-conflict"))
            .isInstanceOf(org.springframework.dao.IncorrectResultSizeDataAccessException.class);
    }

    @Test void retainedAndMissingEntriesBothParticipateInEncryptedWriteChecks() {
        enter(State.INDEXED);
        alias(EmpiAliasType.PASSPORT, "qa-retained", null);
        enter(State.NO_KEY);
        alias(EmpiAliasType.MRN, "qa-legacy-match", null);
        enter(State.ENCRYPTED);
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.rotated());
        assertThatThrownBy(() -> alias(EmpiAliasType.PASSPORT, "QA-RETAINED", null)).isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> alias(EmpiAliasType.MRN, "QA-LEGACY-MATCH", null)).isInstanceOf(RuntimeException.class);
        assertThat(aliases.findByAliasTypeAndAliasValueIgnoreCase(EmpiAliasType.PASSPORT, "qa-retained")).isPresent();
        assertThat(aliases.findByAliasTypeAndAliasValueIgnoreCase(EmpiAliasType.MRN, "qa-legacy-match")).isPresent();
    }

    @Test void legacyPagesKeepUnrelatedAliasesOutOfThePersistenceContext() {
        enter(State.ENCRYPTED);
        var target = alias(EmpiAliasType.MRN, "qa-encrypted-legacy", null);
        jdbc.update("UPDATE empi.identity_aliases SET alias_value_bidx = NULL WHERE id = ?", target.getId());
        enter(State.NO_KEY);
        for (int n = 0; n < 205; n++) alias(EmpiAliasType.MRN, "qa-legacy-unrelated-" + n, null);
        enter(State.ENCRYPTED);
        var stats = entityManagers.unwrap(org.hibernate.engine.spi.SessionFactoryImplementor.class).getStatistics();
        boolean before = stats.isStatisticsEnabled(); stats.setStatisticsEnabled(true); stats.clear();
        try {
            assertThat(aliases.findByAliasTypeAndAliasValueIgnoreCase(EmpiAliasType.MRN, "QA-ENCRYPTED-LEGACY"))
                .map(EmpiIdentityAlias::getId).contains(target.getId());
            assertThat(stats.getEntityLoadCount()).isLessThanOrEqualTo(2);
            assertThat(stats.getCollectionFetchCount()).isZero();
        } finally { stats.setStatisticsEnabled(before); }
    }

    @Test void aPlaintextLegacyEditDoesNotDisappearBehindItsPreviousEntry() {
        enter(State.INDEXED);
        var original = alias(EmpiAliasType.MRN, "qa-previous", null);
        jdbc.update("UPDATE empi.identity_aliases SET alias_value = ? WHERE id = ?", "qa-current", original.getId());
        enter(State.ENCRYPTED);
        assertThat(aliases.findByAliasTypeAndAliasValueIgnoreCase(EmpiAliasType.MRN, "QA-CURRENT"))
            .map(EmpiIdentityAlias::getId).contains(original.getId());
        assertThat(aliases.findByAliasTypeAndAliasValueIgnoreCase(EmpiAliasType.MRN, "qa-previous")).isEmpty();
        assertThatThrownBy(() -> alias(EmpiAliasType.MRN, "QA-CURRENT", null)).isInstanceOf(RuntimeException.class);
    }

    @Test void existingAliasMetadataAndDeactivationRemainWritableWithEncryptionEnabled() {
        enter(State.INDEXED);
        var first = alias(EmpiAliasType.MRN, "qa-metadata", null);
        var second = alias(EmpiAliasType.MRN, "QA-METADATA", null);
        String entry = column(first.getId(), "entry");
        assertThat(column(second.getId(), "entry")).isNull();
        enter(State.ENCRYPTED);
        for (var row : List.of(first, second)) {
            var current = aliases.findById(row.getId()).orElseThrow();
            current.setActive(false); current.setSourceSystem("qa-source");
            aliases.saveAndFlush(current);
            assertThat(aliases.findById(row.getId()).orElseThrow().isActive()).isFalse();
        }
        assertThat(column(first.getId(), "entry")).isEqualTo(entry);
        var current = aliases.findById(second.getId()).orElseThrow();
        current.setAliasValue("qa-metadata");
        assertThatThrownBy(() -> aliases.saveAndFlush(current)).isInstanceOf(RuntimeException.class);
    }

    @Test void noKeyLookupsLoadOnlyTheMatchingAliasAndMaster() {
        var target = alias(EmpiAliasType.MRN, "qa-exact-target", null);
        for (int n = 0; n < 205; n++) alias(EmpiAliasType.MRN, "qa-unrelated-" + n, null);
        var stats = entityManagers.unwrap(org.hibernate.engine.spi.SessionFactoryImplementor.class).getStatistics();
        boolean before = stats.isStatisticsEnabled(); stats.setStatisticsEnabled(true); stats.clear();
        try {
            assertThat(aliases.existsByAliasTypeAndAliasValueIgnoreCase(EmpiAliasType.MRN, "QA-EXACT-TARGET")).isTrue();
            assertThat(aliases.findByAliasTypeAndAliasValueIgnoreCase(EmpiAliasType.MRN, "QA-EXACT-TARGET")).map(EmpiIdentityAlias::getId).contains(target.getId());
            assertThat(masters.findByAliasesAliasTypeAndAliasesAliasValue(EmpiAliasType.MRN, "QA-EXACT-TARGET"))
                .map(EmpiMasterIdentity::getId).contains(target.getMasterIdentity().getId());
            assertThat(stats.getEntityLoadCount()).isLessThanOrEqualTo(6);
            assertThat(stats.getPrepareStatementCount()).isEqualTo(3);
            assertThat(stats.getCollectionFetchCount()).isZero();
        } finally { stats.setStatisticsEnabled(before); }
    }

    @Test void rebuildIsBoundedAndResumesPastMoreThanOnePage() {
        for (int n = 0; n < 203; n++) alias(EmpiAliasType.MRN, "qa-page-" + n, null);
        enter(State.INDEXED);
        var rebuild = service(Kind.ALIAS);
        assertThat(rebuild.run(2, null).outcome()).isEqualTo(IdentifierIndexReport.Outcome.PARTIAL);
        assertThat(rebuild.run(1000, null).indexed()).isEqualTo(201);
        assertThat(rebuild.run(1000, null).indexed()).isZero();
    }

    @Test void rebuildNeverStampsAnEntryFromAValueThatChangedAfterItWasRead() {
        var alias = alias(EmpiAliasType.MRN, "qa-before", null);
        enter(State.INDEXED);
        var snapshot = jdbc.execute((ConnectionCallback<EmpiIdentifierIndexWriter.Row>) c -> EmpiIdentifierIndexWriter.read(c, Kind.ALIAS, alias.getId()));
        jdbc.update("UPDATE empi.identity_aliases SET alias_value = ? WHERE id = ?", "qa-after", alias.getId());
        var result = new TransactionTemplate(transactions).execute(status -> jdbc.execute(
            (ConnectionCallback<EmpiIdentifierIndexWriter.Result>) c -> EmpiIdentifierIndexWriter.write(c, snapshot)));
        assertThat(result).isEqualTo(EmpiIdentifierIndexWriter.Result.CHANGED);
        assertThat(service(Kind.ALIAS).run(1000, null).outcome()).isEqualTo(IdentifierIndexReport.Outcome.COMPLETE);
        assertThat(aliases.findByAliasTypeAndAliasValueIgnoreCase(EmpiAliasType.MRN, "qa-after")).isPresent();
        assertThat(aliases.findByAliasTypeAndAliasValueIgnoreCase(EmpiAliasType.MRN, "qa-before")).isEmpty();
    }

    @Test void commitIndexUsesTheStoredAliasAfterAnotherTransactionChangesIt() {
        enter(State.INDEXED);
        var alias = alias(EmpiAliasType.MRN, "qa-old-name", null);
        try (var earlier = entityManagers.createEntityManager(); var later = entityManagers.createEntityManager()) {
            earlier.getTransaction().begin();
            var stale = earlier.find(EmpiIdentityAlias.class, alias.getId());
            later.getTransaction().begin();
            later.find(EmpiIdentityAlias.class, alias.getId()).setAliasValue("qa-new-name");
            later.getTransaction().commit();
            BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.rotated());
            stale.setSourceSystem("qa-source");
            earlier.getTransaction().commit();
        }
        assertThat(column(alias.getId(), "entry")).isEqualTo(EmpiAliasIndex.entry(EmpiAliasType.MRN, "qa-new-name"));
        assertThat(aliases.findByAliasTypeAndAliasValueIgnoreCase(EmpiAliasType.MRN, "qa-new-name")).isPresent();
        assertThat(aliases.findByAliasTypeAndAliasValueIgnoreCase(EmpiAliasType.MRN, "qa-old-name")).isEmpty();
    }

    @Test void usageIncludesAliasEntriesAndStopsCallingThemCurrentAfterRotation() {
        alias(EmpiAliasType.MRN, "qa-usage", null);
        enter(State.INDEXED);
        var scanner = new IdentifierIndexUsageScanner(jdbc, new KeyRings(null));
        var before = scanner.scan("legacy");
        assertThat(before.tables().stream().filter(table -> table.table().equals(Kind.ALIAS.table())).findFirst().orElseThrow().outOfDate()).isEqualTo(1);
        service(Kind.ALIAS).run(1000, null);
        assertThat(scanner.scan("legacy").keyIds()).contains("legacy");
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.rotated());
        assertThat(scanner.scan("k2").tables().stream().filter(table -> table.table().equals(Kind.ALIAS.table())).findFirst().orElseThrow().outOfDate()).isEqualTo(1);
        service(Kind.ALIAS).run(1000, null);
        assertThat(scanner.scan("k2").keyIds()).contains("k2").doesNotContain("legacy");
    }

    @Test void unreadableRowsKeepTheRebuildIncompleteAndTheReportContainsNoValues() {
        var alias = alias(EmpiAliasType.MRN, "qa-unreadable", null);
        enter(State.ENCRYPTED);
        String damaged = "gcm1:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";
        jdbc.update("UPDATE empi.identity_aliases SET alias_value = ? WHERE id = ?", damaged, alias.getId());
        var report = service(Kind.ALIAS).run(1000, null);
        assertThat(report.outcome()).isEqualTo(IdentifierIndexReport.Outcome.INCOMPLETE);
        assertThat(report.unreadable()).isEqualTo(1);
        assertThat(report.toString()).doesNotContain(damaged, alias.getId().toString(), "qa-unreadable");
    }

    @Test void damagedLegacyCandidatesDoNotInterruptOtherIdentityReadsOrWrites() {
        var damagedAlias = alias(EmpiAliasType.MRN, "unreadable", null);
        UUID damagedPatient = fixture.patient("Synthetic", null, "Record", "+22600001021", "row@example.invalid");
        String damaged = "gcm1:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";
        jdbc.update("UPDATE empi.identity_aliases SET alias_value = ?, alias_value_bidx = NULL WHERE id = ?",
            damaged, damagedAlias.getId());
        jdbc.update("UPDATE clinical.patients SET national_unique_id = ?, national_unique_id_hash = NULL WHERE id = ?",
            damaged, damagedPatient);
        enter(State.ENCRYPTED);
        var saved = alias(EmpiAliasType.MRN, "unrelated", null);
        assertThat(aliases.findByAliasTypeAndAliasValueIgnoreCase(EmpiAliasType.MRN, "UNRELATED"))
            .map(EmpiIdentityAlias::getId).contains(saved.getId());
        assertThat(patients.existsOtherNationalUniqueIdValue("000123456789", null)).isFalse();
    }

    /** Ciphertext that opens under no key, and ciphertext naming a key the ring does not hold. */
    private static final String DAMAGED_VALUE = "gcm1:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";
    private static final String KEYLESS_VALUE = "gcm2:retired:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";

    @Test void oneUnreadableUnindexedAliasLeavesEveryOtherAliasOfItsTypeWritableFindableAndRebuilt() {
        var damaged = alias(EmpiAliasType.MRN, "fixture-damaged", null);
        var keyless = alias(EmpiAliasType.MRN, "fixture-keyless", null);
        var legacy = alias(EmpiAliasType.MRN, "fixture-legacy", null);
        jdbc.update("UPDATE empi.identity_aliases SET alias_value = ? WHERE id = ?", DAMAGED_VALUE, damaged.getId());
        jdbc.update("UPDATE empi.identity_aliases SET alias_value = ? WHERE id = ?", KEYLESS_VALUE, keyless.getId());
        enter(State.ENCRYPTED);

        var saved = alias(EmpiAliasType.MRN, "fixture-new", null);
        assertThat(column(saved.getId(), "entry")).isNotNull();
        assertThat(aliases.existsByAliasTypeAndAliasValueIgnoreCase(EmpiAliasType.MRN, "FIXTURE-NEW")).isTrue();
        assertThat(aliases.existsByAliasTypeAndAliasValueIgnoreCase(EmpiAliasType.MRN, "fixture-absent")).isFalse();
        assertThat(aliases.findByAliasTypeAndAliasValueIgnoreCase(EmpiAliasType.MRN, "FIXTURE-LEGACY"))
            .map(EmpiIdentityAlias::getId).contains(legacy.getId());
        assertThat(masters.findByAliasesAliasTypeAndAliasesAliasValue(EmpiAliasType.MRN, "fixture-new"))
            .map(EmpiMasterIdentity::getId).contains(saved.getMasterIdentity().getId());
        assertThat(masters.findByAliasesAliasTypeAndAliasesAliasValue(EmpiAliasType.MRN, "fixture-absent")).isEmpty();

        var metadata = aliases.findById(saved.getId()).orElseThrow();
        metadata.setSourceSystem("fixture-source");
        aliases.saveAndFlush(metadata);
        var renamed = aliases.findById(saved.getId()).orElseThrow();
        renamed.setAliasValue("fixture-renamed");
        aliases.saveAndFlush(renamed);
        assertThat(aliases.findByAliasTypeAndAliasValueIgnoreCase(EmpiAliasType.MRN, "FIXTURE-RENAMED"))
            .map(EmpiIdentityAlias::getId).contains(saved.getId());
        assertThatThrownBy(() -> alias(EmpiAliasType.MRN, "Fixture-Legacy", null)).isInstanceOf(RuntimeException.class);

        var report = service(Kind.ALIAS).run(1000, null);
        assertThat(report.unreadable()).isEqualTo(2);
        assertThat(report.indexed()).isEqualTo(1);
        assertThat(report.failed()).isZero();
        assertThat(report.outcome()).isEqualTo(IdentifierIndexReport.Outcome.INCOMPLETE);
        assertThat(column(legacy.getId(), "entry")).isNotNull();
        assertThat(column(damaged.getId(), "entry")).isNull();
        assertThat(report.toString()).doesNotContain(DAMAGED_VALUE, KEYLESS_VALUE, damaged.getId().toString());
        var usage = new IdentifierIndexUsageScanner(jdbc, new KeyRings(null)).scan("legacy").tables().stream()
            .filter(table -> table.table().equals(Kind.ALIAS.table())).findFirst().orElseThrow();
        assertThat(usage.outOfDate()).isEqualTo(2);
    }

    @Test void oneUnreadableLegacyNationalIdLeavesDuplicateChecksAndTheRebuildWorkingForEveryOtherPatient() {
        UUID damaged = fixture.patient("Synthetic", null, "Damaged", "+22600001031", "damaged@example.invalid");
        UUID keyless = fixture.patient("Synthetic", null, "Keyless", "+22600001032", "keyless@example.invalid");
        UUID readable = fixture.patient("Synthetic", null, "Readable", "+22600001033", "readable@example.invalid");
        UUID malformed = fixture.patient("Synthetic", null, "Malformed", "+22600001034", "malformed@example.invalid");
        String value = "000123456789";
        jdbc.update("UPDATE clinical.patients SET national_unique_id = ?, national_unique_id_hash = NULL WHERE id = ?",
            "FIXTURE-0001", malformed);
        jdbc.update("UPDATE clinical.patients SET national_unique_id = ?, national_unique_id_hash = NULL WHERE id = ?",
            DAMAGED_VALUE, damaged);
        jdbc.update("UPDATE clinical.patients SET national_unique_id = ?, national_unique_id_hash = ? WHERE id = ?",
            KEYLESS_VALUE, "1".repeat(64), keyless);
        jdbc.update("UPDATE clinical.patients SET national_unique_id = ?, national_unique_id_hash = ? WHERE id = ?",
            new EncryptedStringConverter().convertToDatabaseColumn(value), "0".repeat(64), readable);
        enter(State.ENCRYPTED);

        assertThat(patients.existsOtherNationalUniqueIdValue("000987654321", null)).isFalse();
        assertThat(patients.existsOtherNationalUniqueIdValue(value, null)).isTrue();
        assertThat(patients.existsOtherNationalUniqueIdValue(value, readable)).isFalse();

        var report = service(Kind.NATIONAL_ID).run(1000, null);
        assertThat(report.unreadable()).isEqualTo(3);
        assertThat(report.indexed()).isEqualTo(1);
        assertThat(report.failed()).isZero();
        assertThat(report.outcome()).isEqualTo(IdentifierIndexReport.Outcome.INCOMPLETE);
        assertThat(jdbc.queryForObject("SELECT national_unique_id_hash FROM clinical.patients WHERE id = ?", String.class, readable))
            .isEqualTo(PatientNationalUniqueId.fingerprint(value));
        assertThat(patients.existsOtherNationalUniqueIdValue(value, null)).isTrue();
        assertThat(report.toString()).doesNotContain(DAMAGED_VALUE, KEYLESS_VALUE, "FIXTURE-0001", damaged.toString(), keyless.toString(), malformed.toString());
    }

    /** Counts the rows a connection hands back, to show what a pass reads. */
    private static final class RowCounter implements java.lang.reflect.InvocationHandler {
        private final Object target;
        private final java.util.concurrent.atomic.AtomicLong rows;
        RowCounter(Object target, java.util.concurrent.atomic.AtomicLong rows) { this.target = target; this.rows = rows; }
        @Override public Object invoke(Object proxy, java.lang.reflect.Method method, Object[] arguments) throws Throwable {
            Object result;
            try { result = method.invoke(target, arguments); }
            catch (java.lang.reflect.InvocationTargetException failure) { throw failure.getCause(); }
            if (target instanceof java.sql.ResultSet && method.getName().equals("next") && Boolean.TRUE.equals(result)) rows.incrementAndGet();
            if (result instanceof java.sql.PreparedStatement statement) return wrap(java.sql.PreparedStatement.class, statement);
            if (result instanceof java.sql.ResultSet set) return wrap(java.sql.ResultSet.class, set);
            return result;
        }
        private Object wrap(Class<?> type, Object wrapped) {
            return java.lang.reflect.Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, new RowCounter(wrapped, rows));
        }
        static java.sql.Connection counting(java.sql.Connection connection, java.util.concurrent.atomic.AtomicLong rows) {
            return (java.sql.Connection) new RowCounter(connection, rows).wrap(java.sql.Connection.class, connection);
        }
    }

    private List<UUID> encryptedAliasesWithoutAnEntry(int count) {
        enter(State.ENCRYPTED);
        List<UUID> ids = new ArrayList<>();
        for (int n = 0; n < count; n++) ids.add(alias(EmpiAliasType.MRN, "fixture-pending-" + n, null).getId());
        for (UUID id : ids) jdbc.update("UPDATE empi.identity_aliases SET alias_value_bidx = NULL WHERE id = ?", id);
        return ids;
    }

    @Test void theRebuildConflictCheckReadsNoOtherPendingAliasHoweverManyThereAre() {
        List<UUID> ids = encryptedAliasesWithoutAnEntry(40);
        var read = new java.util.concurrent.atomic.AtomicLong();
        for (UUID id : ids) {
            var result = new TransactionTemplate(transactions).execute(status -> jdbc.execute(
                (ConnectionCallback<EmpiIdentifierIndexWriter.Result>) connection -> {
                    var row = EmpiIdentifierIndexWriter.read(connection, Kind.ALIAS, id);
                    return EmpiIdentifierIndexWriter.rebuild(RowCounter.counting(connection, read), row);
                }));
            assertThat(result).isEqualTo(EmpiIdentifierIndexWriter.Result.UPDATED);
        }
        // A check that read the pending aliases again for each row would read 780 rows here.
        assertThat(read.get()).isZero();
        for (UUID id : ids) assertThat(column(id, "entry")).isNotNull();
    }

    @Test void theRebuildIndexesManyPendingAliasesAndStillReportsTwoThatAreTheSameAlias() {
        List<UUID> ids = encryptedAliasesWithoutAnEntry(12);
        var first = alias(EmpiAliasType.MRN, "fixture-twin-a", null);
        var second = alias(EmpiAliasType.MRN, "fixture-twin-b", null);
        for (var twin : List.of(first, second)) {
            jdbc.update("UPDATE empi.identity_aliases SET alias_value = ?, alias_value_bidx = NULL WHERE id = ?",
                new EncryptedStringConverter().convertToDatabaseColumn("fixture-twin"), twin.getId());
        }
        var report = service(Kind.ALIAS).run(1000, null);
        assertThat(report.indexed()).isEqualTo(13);
        assertThat(report.conflicts()).isEqualTo(1);
        assertThat(report.outcome()).isEqualTo(IdentifierIndexReport.Outcome.INCOMPLETE);
        for (UUID id : ids) assertThat(column(id, "entry")).isNotNull();
        assertThat(java.util.stream.Stream.of(first, second).filter(twin -> column(twin.getId(), "entry") != null).count()).isEqualTo(1);
        // The pair stays visible as a pair to readers and writers, and to the next pass.
        assertThatThrownBy(() -> aliases.findByAliasTypeAndAliasValueIgnoreCase(EmpiAliasType.MRN, "FIXTURE-TWIN"))
            .isInstanceOf(org.springframework.dao.IncorrectResultSizeDataAccessException.class);
        assertThatThrownBy(() -> alias(EmpiAliasType.MRN, "Fixture-Twin", null)).isInstanceOf(RuntimeException.class);
        var again = service(Kind.ALIAS).run(1000, null);
        assertThat(again.indexed()).isZero();
        assertThat(again.conflicts()).isEqualTo(1);
    }

    @Test void nationalIdRebuildReadsLegacyCiphertextAndUpdatesItsPrivateAliasWithoutExposingIt() {
        UUID patient = fixture.patient("Synthetic", null, "Person", "+22600001020", "qa-national@example.invalid");
        String value = "000123456789";
        String legacy = "0".repeat(64);
        jdbc.update("UPDATE clinical.patients SET national_unique_id = ?, national_unique_id_hash = ? WHERE id = ?",
            new EncryptedStringConverter().convertToDatabaseColumn(value), legacy, patient);
        var alias = alias(EmpiAliasType.NATIONAL_ID, legacy, patient);
        enter(State.ENCRYPTED);
        assertThat(patients.existsOtherNationalUniqueIdValue(value, null)).isTrue();
        assertThat(patients.existsOtherNationalUniqueIdValue(value, patient)).isFalse();
        assertThat(service(Kind.NATIONAL_ID).run(1000, null).indexed()).isEqualTo(1);
        var snapshot = jdbc.execute((ConnectionCallback<EmpiIdentifierIndexWriter.Row>) connection ->
            EmpiIdentifierIndexWriter.read(connection, Kind.ALIAS, alias.getId()));
        String currentOwnerEntry = PatientNationalUniqueId.fingerprint(value);
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.rotated());
        jdbc.update("UPDATE clinical.patients SET national_unique_id_hash = ? WHERE id = ?", PatientNationalUniqueId.fingerprint(value), patient);
        assertThat(jdbc.execute((ConnectionCallback<EmpiIdentifierIndexWriter.Result>) connection ->
            EmpiIdentifierIndexWriter.write(connection, snapshot))).isEqualTo(EmpiIdentifierIndexWriter.Result.CHANGED);
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.single());
        jdbc.update("UPDATE clinical.patients SET national_unique_id_hash = ? WHERE id = ?", currentOwnerEntry, patient);
        assertThat(service(Kind.ALIAS).run(1000, null).outcome()).isEqualTo(IdentifierIndexReport.Outcome.COMPLETE);
        assertThat(jdbc.queryForObject("SELECT national_unique_id_hash FROM clinical.patients WHERE id = ?", String.class, patient))
            .isEqualTo(PatientNationalUniqueId.fingerprint(value));
        assertThat(new EncryptedIdentifierConverter().convertToEntityAttribute(column(alias.getId(), "value")))
            .isEqualTo(PatientNationalUniqueId.fingerprint(value));
        assertThat(column(alias.getId(), "entry")).isNull();
        assertThat(aliases.findByAliasTypeAndAliasValueIgnoreCase(EmpiAliasType.NATIONAL_ID, PatientNationalUniqueId.fingerprint(value))).isEmpty();
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.rotated());
        assertThat(patients.existsOtherNationalUniqueIdValue(value, null)).isTrue();
        assertThat(service(Kind.NATIONAL_ID).run(1000, null).indexed()).isEqualTo(1);
    }
}

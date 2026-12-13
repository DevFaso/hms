package com.example.hms.security.rotation;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.security.BlindIndex;
import com.example.hms.security.BlindIndex.Label;
import com.example.hms.security.BlindIndexKeyHolder;
import com.example.hms.security.EncryptionKeyHolder;
import com.example.hms.security.crypto.EncryptionKeyRing;
import com.example.hms.security.index.IndexTestKeys;
import com.example.hms.security.index.PatientIndexReads;
import com.example.hms.security.index.PatientIndexFixture;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.testsupport.RandomIds;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import javax.sql.DataSource;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * The run that indexes what is not indexed under the active key, on the tables the entities build:
 * patients written before an index key existed, and patients indexed under a key that was rotated away.
 */
@DataJpaTest
@ActiveProfiles("test")
@Import(EncryptionKeyHolder.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DisplayName("Identifier index rebuild: complete, bounded, resumable, idempotent, audited, and silent about values")
class IdentifierIndexRebuildServiceTest {

    /** These tests are about the patients; the accounts behind them have a test of their own. */
    private static final String PATIENTS = "clinical.patients";

    private static final String DAMAGED = "gcm1:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";

    @Autowired private PatientRepository patients;
    @Autowired private UserRepository users;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private DataSource dataSource;
    @Autowired private PlatformTransactionManager transactionManager;

    private PatientIndexFixture fixture;
    private EncryptionKeyRing before;
    private boolean completeBefore;
    private AuditEventLogService audit;
    private ListAppender<ILoggingEvent> logs;
    private Logger logger;

    @BeforeEach
    void setUp() {
        before = BlindIndexKeyHolder.getRing();
        completeBefore = PatientIndexReads.complete();
        PatientIndexReads.setCompleteForTesting(false);
        BlindIndexKeyHolder.setRingForTesting(null);
        fixture = new PatientIndexFixture(patients, users, jdbc);
        audit = mock(AuditEventLogService.class);
        logger = (Logger) LoggerFactory.getLogger(IdentifierIndexRebuildService.class);
        logs = new ListAppender<>();
        logs.start();
        logger.addAppender(logs);
        // Rows another class committed to this database are not this test's to count.
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM clinical.patients", Long.class))
            .as("the patients table starts empty").isZero();
    }

    @AfterEach
    void tearDown() {
        logger.detachAppender(logs);
        fixture.cleanUp();
        BlindIndexKeyHolder.setRingForTesting(before);
        PatientIndexReads.setCompleteForTesting(completeBefore);
    }

    private IdentifierIndexRebuildService service() {
        return service(jdbc);
    }

    private IdentifierIndexRebuildService service(JdbcTemplate template) {
        return new IdentifierIndexRebuildService(template, transactionManager, new KeyRings(null), audit, 0, false)
            .limitedTo(PATIENTS);
    }

    private IdentifierIndexUsage usage() {
        return new IdentifierIndexUsageScanner(jdbc, new KeyRings(null)).scan(BlindIndex.activeKeyId()).tables().get(0);
    }

    /** Patients written while no index key was configured. */
    private List<UUID> unindexedPatients(int count) {
        List<UUID> ids = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            ids.add(fixture.patient("Awa" + i, null, "Kaboré", "+2267000" + String.format("%04d", i),
                "awa.rb" + i + "@example.org"));
        }
        return ids;
    }

    @Test
    @DisplayName("an existing table is brought to 100 % indexed, and a second run changes nothing")
    void backfillIsCompleteAndIdempotent() {
        List<UUID> ids = unindexedPatients(3);
        UUID bare = fixture.patient("Ki", null, "Ba", "70 11 22 33", null);
        assertThat(fixture.columns(ids.get(0)).values()).containsOnlyNulls();
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.single());

        IdentifierIndexReport report = service().run(1_000, null);

        assertThat(report.outcome()).as(report.toString()).isEqualTo(IdentifierIndexReport.Outcome.COMPLETE);
        assertThat(report.activeKeyId()).isEqualTo("legacy");
        assertThat(report.examined()).isEqualTo(4);
        assertThat(report.indexed()).isEqualTo(4);
        assertThat(report.changedMeanwhile() + report.unreadable() + report.failed()).isZero();
        assertThat(report.tables()).extracting(IdentifierIndexReport.TableResult::table)
            .containsExactly("clinical.patients");
        Map<String, Object> columns = fixture.columns(ids.get(1));
        assertThat(columns).containsEntry("search_index_key_id", "legacy");
        assertThat(columns).containsEntry("email_bidx", BlindIndex.of(Label.PATIENT_EMAIL, "awa.rb1@example.org"));
        assertThat(columns).containsEntry("phone_primary_e164_bidx", BlindIndex.of(Label.PATIENT_PHONE_E164, "+22670000001"));
        assertThat(columns).containsEntry("phone_primary_sub8_bidx", BlindIndex.of(Label.PATIENT_PHONE_SUB8, "70000001"));
        assertThat(columns).containsEntry("family_key_bidx", BlindIndex.of(Label.PATIENT_FAMILY_KEY, "kabore"));
        assertThat(fixture.tokens(ids.get(1))).isEqualTo(PatientIndexFixture.expectedTokens("legacy", "awa1", null, "kabore"));
        assertThat(fixture.columns(bare).get("email_bidx")).as("no e-mail address, no entry").isNull();
        assertThat(fixture.tokens(bare)).isEqualTo(PatientIndexFixture.expectedTokens("legacy", "ki", null, "ba")).hasSize(2);
        assertUsageOfFourIndexedPatients();
        assertASecondRunChangesNothing(ids.get(1));
    }

    private void assertUsageOfFourIndexedPatients() {
        IdentifierIndexUsage usage = usage();
        assertThat(usage.rows()).isEqualTo(4);
        assertThat(usage.onActiveKey()).isEqualTo(4);
        assertThat(usage.notIndexed() + usage.onAnotherKey() + usage.tokensOnAnotherKey()).isZero();
        assertThat(usage.isCurrent()).isTrue();
        assertThat(usage.columns()).extracting(IdentifierIndexUsage.ColumnUsage::column, IdentifierIndexUsage.ColumnUsage::values,
            IdentifierIndexUsage.ColumnUsage::indexed).containsExactly(
                org.assertj.core.groups.Tuple.tuple("email", 3L, 3L),
                org.assertj.core.groups.Tuple.tuple("phone_number_primary", 4L, 4L),
                org.assertj.core.groups.Tuple.tuple("phone_number_secondary", 0L, 0L),
                org.assertj.core.groups.Tuple.tuple("last_name", 4L, 4L));
    }

    private void assertASecondRunChangesNothing(UUID id) {
        Map<String, Object> afterFirst = fixture.columns(id);
        Set<String> tokensAfterFirst = fixture.tokens(id);
        IdentifierIndexReport again = service().run(1_000, null);

        assertThat(again.outcome()).isEqualTo(IdentifierIndexReport.Outcome.COMPLETE);
        assertThat(again.examined()).isZero();
        assertThat(again.indexed()).isZero();
        assertThat(again.tables()).isEmpty();
        assertThat(fixture.columns(id)).isEqualTo(afterFirst);
        assertThat(fixture.tokens(id)).isEqualTo(tokensAfterFirst);
        verify(audit, times(1)).logEvent(any());
    }

    @Test
    @DisplayName("a run indexes exactly what a save would have written")
    void theRunAndTheWritePathAgree() {
        UUID backfilled = fixture.patient("Aïcha-Mariam", "N'Diaye", "Sawadogo", "70 00 10 02", "Aicha.RB@example.org");
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.single());
        // The test database holds a patient's e-mail address unique, so the second has another.
        UUID saved = fixture.patient("Aïcha-Mariam", "N'Diaye", "Sawadogo", "70 00 10 02", "Aicha.RB2@example.org");

        IdentifierIndexReport report = service().run(1_000, null);

        assertThat(report.indexed()).as(report.toString()).isEqualTo(1);
        Map<String, Object> fromTheRun = fixture.columns(backfilled);
        Map<String, Object> fromTheSave = fixture.columns(saved);
        assertThat(fromTheRun.remove("email_bidx")).isEqualTo(BlindIndex.of(Label.PATIENT_EMAIL, "aicha.rb@example.org"));
        assertThat(fromTheSave.remove("email_bidx")).isEqualTo(BlindIndex.of(Label.PATIENT_EMAIL, "aicha.rb2@example.org"));
        assertThat(fromTheRun).isEqualTo(fromTheSave);
        assertThat(fixture.tokens(backfilled)).isEqualTo(fixture.tokens(saved)).isNotEmpty();
    }

    @Test
    @DisplayName("the row limit bounds a run, and the next run continues with no cursor")
    void boundedAndResumable() {
        unindexedPatients(5);
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.single());

        IdentifierIndexReport first = service().run(2, null);
        assertThat(first.outcome()).isEqualTo(IdentifierIndexReport.Outcome.PARTIAL);
        assertThat(first.indexed()).isEqualTo(2);
        assertThat(first.moreRemaining()).isTrue();
        assertThat(usage().notIndexed()).isEqualTo(3);

        // Another instance, after a restart: nothing was kept but the rows themselves.
        IdentifierIndexReport second = service().run(2, null);
        assertThat(second.indexed()).isEqualTo(2);
        IdentifierIndexReport third = service().run(2, null);
        assertThat(third.outcome()).isEqualTo(IdentifierIndexReport.Outcome.COMPLETE);
        assertThat(third.indexed()).isEqualTo(1);
        assertThat(usage().isCurrent()).isTrue();
    }

    @Test
    @DisplayName("more rows than a page: every one is indexed, each once")
    void acrossPages() {
        int count = IdentifierIndexRebuildService.BATCH_SIZE + 7;
        unindexedPatients(count);
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.single());

        IdentifierIndexReport report = service().run(10_000, null);

        assertThat(report.outcome()).isEqualTo(IdentifierIndexReport.Outcome.COMPLETE);
        assertThat(report.examined()).isEqualTo(count);
        assertThat(report.indexed()).isEqualTo(count);
        assertThat(usage().onActiveKey()).isEqualTo(count);
    }

    @Test
    @DisplayName("after an index-key rotation the run rebuilds every row and token under the active key")
    void rebuildAfterAnIndexKeyRotation() {
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.single());
        UUID id = fixture.patient("Awa", null, "Kaboré", "+22670001002", "awa.rot@example.org");
        fixture.patient("Issa", null, "Zongo", "+22670001003", "issa.rot@example.org");
        Object oldEntry = fixture.columns(id).get("email_bidx");
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.rotated());
        assertThat(usage().onAnotherKey()).isEqualTo(2);
        assertThat(usage().tokensOnAnotherKey()).isEqualTo(usage().tokens()).isPositive();
        assertThat(new IdentifierIndexUsageScanner(jdbc, new KeyRings(null)).scan("k2").keyIds()).containsExactly("legacy");
        assertThat(BlindIndex.candidates(Label.PATIENT_EMAIL, "awa.rot@example.org"))
            .as("a lookup under every key still finds the row during the window").contains((String) oldEntry);

        IdentifierIndexReport report = service().run(1_000, null);

        assertThat(report.outcome()).isEqualTo(IdentifierIndexReport.Outcome.COMPLETE);
        assertThat(report.activeKeyId()).isEqualTo("k2");
        assertThat(report.indexed()).isEqualTo(2);
        Map<String, Object> columns = fixture.columns(id);
        assertThat(columns).containsEntry("search_index_key_id", "k2");
        assertThat(columns.get("email_bidx")).isEqualTo(BlindIndex.of(Label.PATIENT_EMAIL, "awa.rot@example.org"))
            .isNotEqualTo(oldEntry);
        assertThat(fixture.tokens(id)).isEqualTo(PatientIndexFixture.expectedTokens("k2", "awa", null, "kabore"));
        assertThat(usage().isCurrent()).isTrue();
        // The accounts behind these patients are indexed too: the old key goes once their table is done.
        new IdentifierIndexRebuildService(jdbc, transactionManager, new KeyRings(null), audit, 0, false).run(1_000, null);
        assertThat(new IdentifierIndexUsageScanner(jdbc, new KeyRings(null)).scan("k2").keyIds()).as("the old key can be retired")
            .containsExactly("k2");
    }

    /** A template that lets another writer change a row between the run's read and its write. */
    private JdbcTemplate withAWriteInBetween(UUID victim) {
        return new JdbcTemplate(dataSource) {
            private boolean done;

            @Override
            public <T> List<T> query(String sql, RowMapper<T> rowMapper, Object... args) {
                List<T> rows = super.query(sql, rowMapper, args);
                if (!done && sql.contains("FROM clinical.patients")) {
                    done = true;
                    jdbc.update("UPDATE clinical.patients SET last_name = 'Sawadogo' WHERE id = ?", victim);
                }
                return rows;
            }
        };
    }

    /** A template behind which another writer, one that does not index, renames a row at every read. */
    private JdbcTemplate withAWriterThatKeepsWriting(UUID victim) {
        return new JdbcTemplate(dataSource) {
            private int writes;

            @Override
            public <T> List<T> query(String sql, RowMapper<T> rowMapper, Object... args) {
                List<T> rows = super.query(sql, rowMapper, args);
                if (sql.contains("FROM clinical.patients")) {
                    jdbc.update("UPDATE clinical.patients SET last_name = ? WHERE id = ?", "Sawadogo" + writes++,
                        victim);
                }
                return rows;
            }
        };
    }

    @Test
    @DisplayName("a row written during the run is never given the entries of the name that was read: the same run reads it again and indexes what was written")
    void aConcurrentWriteWins() {
        List<UUID> ids = unindexedPatients(2);
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.single());

        IdentifierIndexReport report = service(withAWriteInBetween(ids.get(0))).run(1_000, null);

        assertThat(report.changedMeanwhile()).as("the write that lost to the other writer").isEqualTo(1);
        assertThat(report.indexed()).as("the other row, then the row as it was written").isEqualTo(2);
        assertThat(report.outcome()).isEqualTo(IdentifierIndexReport.Outcome.COMPLETE);
        assertThat(report.moreRemaining()).isFalse();
        assertThat(fixture.columns(ids.get(0)).get("family_key_bidx"))
            .isEqualTo(BlindIndex.of(Label.PATIENT_FAMILY_KEY, "Sawadogo"));
        assertThat(fixture.tokens(ids.get(0))).isEqualTo(PatientIndexFixture.expectedTokens("legacy", "awa0", null, "sawadogo"));
        assertThat(PatientIndexReads.complete()).as("nothing is left to index").isTrue();
    }

    @Test
    @DisplayName("rows that are still being written when the run ends are not called complete: PARTIAL, and lookups keep comparing the columns")
    void aWriterThatKeepsWritingLeavesTheRunUnsettled() {
        List<UUID> ids = unindexedPatients(2);
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.single());

        IdentifierIndexReport report = service(withAWriterThatKeepsWriting(ids.get(0))).run(1_000, null);

        assertThat(report.changedMeanwhile()).as("once each time over the patients")
            .isEqualTo(IdentifierIndexRebuildService.SETTLE_SWEEPS);
        assertThat(report.indexed()).isEqualTo(1);
        assertThat(report.outcome()).isEqualTo(IdentifierIndexReport.Outcome.PARTIAL);
        assertThat(report.moreRemaining()).isTrue();
        assertThat(fixture.columns(ids.get(0)).values()).as("no entry made from a name that was read").containsOnlyNulls();
        assertThat(PatientIndexReads.complete()).isFalse();
        assertThat(PatientIndexReads.on()).as("a row is not indexed: the columns answer").isFalse();

        assertThat(service().run(1_000, null).outcome()).as("the writer has stopped")
            .isEqualTo(IdentifierIndexReport.Outcome.COMPLETE);
        assertThat(PatientIndexReads.on()).isTrue();
    }

    /** What a writer that does not index leaves: a patient with no entry and no token. */
    private UUID writtenWithoutIndexing() {
        UUID id = fixture.patient("Mariam", null, "Compaoré", "+22670009001", "mariam.rc@example.org");
        jdbc.update("UPDATE clinical.patients SET email_bidx = NULL, phone_primary_e164_bidx = NULL,"
            + " phone_primary_sub8_bidx = NULL, phone_secondary_e164_bidx = NULL, phone_secondary_sub8_bidx = NULL,"
            + " family_key_bidx = NULL, name_bidx = NULL, search_index_key_id = NULL WHERE id = ?", id);
        jdbc.update("DELETE FROM clinical.patient_search_tokens WHERE patient_id = ?", id);
        return id;
    }

    @Test
    @DisplayName("a patient written without indexes after the switch: the re-check hands the lookups back to the columns")
    void theRecheckHandsLookupsBackToTheColumns() {
        unindexedPatients(2);
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.single());
        IdentifierIndexRebuildService leftToTheEndpoint = service();
        assertThat(leftToTheEndpoint.run(1_000, null).outcome()).isEqualTo(IdentifierIndexReport.Outcome.COMPLETE);
        assertThat(leftToTheEndpoint.verify()).as("every patient is indexed: nothing to do").isFalse();
        assertThat(PatientIndexReads.on()).isTrue();

        UUID missed = writtenWithoutIndexing();

        assertThat(leftToTheEndpoint.verify()).as("the startup pass is off: no run is started").isFalse();
        assertThat(PatientIndexReads.complete()).isFalse();
        assertThat(PatientIndexReads.on()).as("the columns answer, and they find the patient").isFalse();
        assertThat(fixture.columns(missed).values()).containsOnlyNulls();

        assertThat(leftToTheEndpoint.run(1_000, null).outcome()).isEqualTo(IdentifierIndexReport.Outcome.COMPLETE);
        assertThat(PatientIndexReads.on()).as("a complete run switches the lookups back").isTrue();
        assertThat(fixture.tokens(missed)).isEqualTo(PatientIndexFixture.expectedTokens("legacy", "mariam", null, "compaore"));
    }

    @Test
    @DisplayName("with the startup pass on, the re-check calls for the run that indexes the patient and switches the lookups back")
    void theRecheckCallsForTheRunThatRepairs() {
        unindexedPatients(2);
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.single());
        IdentifierIndexRebuildService atStartup = new IdentifierIndexRebuildService(jdbc, transactionManager,
            new KeyRings(null), audit, 0, true);
        atStartup.runUntilDone();
        assertThat(PatientIndexReads.on()).isTrue();
        UUID missed = writtenWithoutIndexing();

        assertThat(atStartup.verify()).as("a run is called for").isTrue();
        assertThat(PatientIndexReads.on()).as("at once, before the run").isFalse();
        atStartup.runUntilDone();

        assertThat(fixture.columns(missed)).containsEntry("search_index_key_id", "legacy");
        assertThat(PatientIndexReads.on()).isTrue();
    }

    @Test
    @DisplayName("a patient renamed without indexes keeps its key id, so the count does not see it: the whole pass, made at a longer interval, does")
    void theWholePassFindsWhatTheCountCannot() {
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.single());
        UUID renamed = fixture.patient("Awa", null, "Kaboré", "+22670009002", "awa.rc@example.org");
        IdentifierIndexRebuildService atStartup = new IdentifierIndexRebuildService(jdbc, transactionManager,
            new KeyRings(null), audit, 0, true);
        atStartup.runUntilDone();
        assertThat(PatientIndexReads.on()).isTrue();
        jdbc.update("UPDATE clinical.patients SET last_name = 'Zongo' WHERE id = ?", renamed);

        int called = 0;
        for (int i = 0; i < IdentifierIndexRebuildService.FULL_RECHECK_EVERY; i++) {
            called += atStartup.verify() ? 1 : 0;
        }
        assertThat(called).as("once in " + IdentifierIndexRebuildService.FULL_RECHECK_EVERY + " re-checks").isEqualTo(1);
        atStartup.runUntilDone();

        assertThat(fixture.columns(renamed))
            .containsEntry("family_key_bidx", BlindIndex.of(Label.PATIENT_FAMILY_KEY, "Zongo"));
        assertThat(PatientIndexReads.on()).isTrue();
    }

    @Test
    @DisplayName("a run that finds rows it cannot index withdraws « complete »")
    void aRunThatIsNotCompleteWithdrawsTheSwitch() {
        List<UUID> ids = unindexedPatients(2);
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.single());
        assertThat(service().run(1_000, null).outcome()).isEqualTo(IdentifierIndexReport.Outcome.COMPLETE);
        assertThat(PatientIndexReads.on()).isTrue();
        jdbc.update("UPDATE clinical.patients SET first_name = ? WHERE id = ?", DAMAGED, ids.get(1));

        assertThat(service().run(1_000, null).outcome()).isEqualTo(IdentifierIndexReport.Outcome.INCOMPLETE);

        assertThat(PatientIndexReads.on()).isFalse();
    }

    @Test
    @DisplayName("a row with an identifier that cannot be read is counted and left; the rows after it are indexed")
    void anUnreadableRowDoesNotStopTheRun() {
        List<UUID> ids = unindexedPatients(3);
        jdbc.update("UPDATE clinical.patients SET first_name = ? WHERE id = ?", DAMAGED, ids.get(1));
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.single());

        IdentifierIndexReport report = service().run(1_000, null);

        assertThat(report.outcome()).isEqualTo(IdentifierIndexReport.Outcome.INCOMPLETE);
        assertThat(report.examined()).isEqualTo(3);
        assertThat(report.indexed()).isEqualTo(2);
        assertThat(report.unreadable()).isEqualTo(1);
        assertThat(fixture.columns(ids.get(1)).values()).containsOnlyNulls();
        ArgumentCaptor<AuditEventRequestDTO> event = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(audit).logEvent(event.capture());
        assertThat(event.getValue().getStatus()).isEqualTo(AuditStatus.FAILURE);
    }

    @Test
    @DisplayName("after a revert: values changed by a build that does not index are found and indexed again")
    void valuesChangedWithoutTheWritePathAreRepaired() {
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.single());
        UUID renamed = fixture.patient("Awa", null, "Kaboré", "+22670001002", "awa.rv1@example.org");
        UUID moved = fixture.patient("Issa", null, "Zongo", "+22670001003", "issa.rv@example.org");
        UUID untouched = fixture.patient("Fatimata", null, "Sawadogo", "+22670001004", "fati.rv@example.org");
        Map<String, Object> untouchedColumns = fixture.columns(untouched);
        Set<String> untouchedTokens = fixture.tokens(untouched);
        assertThat(service().run(1_000, null).examined()).as("all three are up to date").isZero();
        // The older build: it writes the values and knows nothing of the index columns or the tokens.
        jdbc.update("UPDATE clinical.patients SET first_name = 'Aminata' WHERE id = ?", renamed);
        jdbc.update("UPDATE clinical.patients SET phone_number_primary = '+22676111213', email = 'issa.autre@example.org'"
            + " WHERE id = ?", moved);
        assertThat(fixture.columns(renamed)).as("still naming the active key").containsEntry("search_index_key_id", "legacy");
        assertThat(usage().outOfDate()).isEqualTo(2);
        assertThat(usage().isCurrent()).isFalse();

        IdentifierIndexReport report = service().run(1_000, null);

        assertThat(report.outcome()).isEqualTo(IdentifierIndexReport.Outcome.COMPLETE);
        assertThat(report.examined()).isEqualTo(2);
        assertThat(report.indexed()).isEqualTo(2);
        assertThat(fixture.tokens(renamed)).as("the first name is only in the tokens, and they follow")
            .isEqualTo(PatientIndexFixture.expectedTokens("legacy", "aminata", null, "kabore"));
        assertThat(fixture.columns(renamed)).containsEntry("name_bidx", BlindIndex.of(Label.PATIENT_NAME, "aminata kabore"));
        assertThat(fixture.columns(moved))
            .containsEntry("phone_primary_e164_bidx", BlindIndex.of(Label.PATIENT_PHONE_E164, "76111213"))
            .containsEntry("phone_primary_sub8_bidx", BlindIndex.of(Label.PATIENT_PHONE_SUB8, "76111213"))
            .containsEntry("email_bidx", BlindIndex.of(Label.PATIENT_EMAIL, "issa.autre@example.org"));
        assertThat(fixture.columns(untouched)).isEqualTo(untouchedColumns);
        assertThat(fixture.tokens(untouched)).isEqualTo(untouchedTokens);
        assertThat(usage().outOfDate()).isZero();
        assertThat(usage().isCurrent()).isTrue();
        assertThat(service().run(1_000, null).examined()).as("and nothing is left to do").isZero();
    }

    @Test
    @DisplayName("stopped on rows that cannot be indexed, with nothing indexed: INCOMPLETE, not a call to run again")
    void stoppedOnUnreadableRowsIsNotPartial() {
        List<UUID> ids = unindexedPatients(3);
        ids.forEach(id -> jdbc.update("UPDATE clinical.patients SET first_name = ? WHERE id = ?", DAMAGED, id));
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.single());
        IdentifierIndexRebuildService capped = new IdentifierIndexRebuildService(jdbc, transactionManager,
            new KeyRings(null), audit, 0, false, 2).limitedTo(PATIENTS);

        IdentifierIndexReport report = capped.run(1_000, null);

        assertThat(report.outcome()).isEqualTo(IdentifierIndexReport.Outcome.INCOMPLETE);
        assertThat(report.moreRemaining()).isTrue();
        assertThat(report.unreadable()).isEqualTo(2);
        assertThat(report.indexed() + report.changedMeanwhile()).isZero();
        capped.runUntilDone();
        // One run by the call above, one by the startup pass: it did not chain on the same rows.
        verify(audit, times(2)).logEvent(any());
    }

    @Test
    @DisplayName("stopped by the scan cap after indexing something: PARTIAL, the next run goes on")
    void stoppedAfterProgressIsPartial() {
        unindexedPatients(3);
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.single());

        IdentifierIndexReport report = new IdentifierIndexRebuildService(jdbc, transactionManager,
            new KeyRings(null), audit, 0, false, 2).limitedTo(PATIENTS).run(1_000, null);

        assertThat(report.outcome()).isEqualTo(IdentifierIndexReport.Outcome.PARTIAL);
        assertThat(report.indexed()).isEqualTo(2);
    }

    @Test
    @DisplayName("with no index key the run does nothing and says so")
    void notConfigured() {
        List<UUID> ids = unindexedPatients(1);

        IdentifierIndexReport report = service().run(1_000, UUID.randomUUID());

        assertThat(report.outcome()).isEqualTo(IdentifierIndexReport.Outcome.NOT_CONFIGURED);
        assertThat(report.examined()).isZero();
        assertThat(fixture.columns(ids.get(0)).values()).containsOnlyNulls();
        verify(audit, never()).logEvent(any());
        // Built as the application builds it, with the startup pass on: only the missing key stops it.
        IdentifierIndexRebuildService atStartup = new IdentifierIndexRebuildService(jdbc, transactionManager,
            new KeyRings(null), audit, 0, true);
        atStartup.startAfterReady();
        atStartup.runUntilDone();
        assertThat(Thread.getAllStackTraces().keySet()).extracting(Thread::getName)
            .doesNotContain("identifier-index-rebuild");
        assertThat(fixture.columns(ids.get(0)).values()).containsOnlyNulls();
        assertThat(PatientIndexReads.complete()).isFalse();
        assertThat(PatientIndexReads.on()).isFalse();
    }

    @Test
    @DisplayName("lookups read the indexes only once a run has found every patient indexed")
    void readsSwitchOnWhenARunIsComplete() {
        unindexedPatients(3);
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.single());
        assertThat(PatientIndexReads.on()).as("a key, rows not indexed yet").isFalse();

        assertThat(service().run(2, null).outcome()).isEqualTo(IdentifierIndexReport.Outcome.PARTIAL);
        assertThat(PatientIndexReads.on()).as("a run that left rows to index").isFalse();

        assertThat(service().run(1_000, null).outcome()).isEqualTo(IdentifierIndexReport.Outcome.COMPLETE);
        assertThat(PatientIndexReads.on()).as("every row indexed").isTrue();

        BlindIndexKeyHolder.setRingForTesting(null);
        assertThat(PatientIndexReads.on()).as("no key: never").isFalse();
    }

    @Test
    @DisplayName("the startup pass chains runs until nothing is left")
    void theStartupPassFinishes() {
        unindexedPatients(4);
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.single());

        service().runUntilDone();

        assertThat(usage().isCurrent()).isTrue();
        assertThat(usage().onActiveKey()).isEqualTo(4);
    }

    @Test
    @DisplayName("one audit event per run, with counts and the key id; a request with nothing to do is still recorded")
    void audited() {
        unindexedPatients(2);
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.single());
        UUID actor = UUID.randomUUID();

        service().run(1_000, actor);
        service().run(1_000, actor);

        ArgumentCaptor<AuditEventRequestDTO> events = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(audit, times(2)).logEvent(events.capture());
        AuditEventRequestDTO first = events.getAllValues().get(0);
        assertThat(first.getEventType()).isEqualTo(AuditEventType.CONFIGURATION_CHANGED);
        assertThat(first.getStatus()).isEqualTo(AuditStatus.SUCCESS);
        assertThat(first.getEntityType()).isEqualTo("IDENTIFIER_INDEX");
        assertThat(first.getUserId()).isEqualTo(actor);
        assertThat(first.getEventDescription()).isEqualTo("Identifier indexes rebuilt under the active index key: 2 rows indexed");
        assertThat(first.getDetails()).asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.MAP)
            .containsEntry("activeKeyId", "legacy").containsEntry("indexed", 2L)
            .containsEntry("examined", 2L).containsEntry("outcome", "COMPLETE");
        assertThat(events.getAllValues().get(1).getEventDescription()).endsWith(": 0 rows indexed");
    }

    @Test
    @DisplayName("an audit failure does not fail the run")
    void anAuditFailureIsNotTheRunS() {
        unindexedPatients(1);
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.single());
        doThrow(new IllegalStateException("audit store down")).when(audit).logEvent(any());

        assertThat(service().run(1_000, null).outcome()).isEqualTo(IdentifierIndexReport.Outcome.COMPLETE);
    }

    @Test
    @DisplayName("neither the log, the report nor the audit event carries a value, an entry, a token or a row id")
    void silentAboutValues() {
        List<UUID> ids = unindexedPatients(2);
        jdbc.update("UPDATE clinical.patients SET first_name = ? WHERE id = ?", DAMAGED, ids.get(1));
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.single());

        IdentifierIndexReport report = service().run(1_000, UUID.randomUUID());

        ArgumentCaptor<AuditEventRequestDTO> event = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(audit).logEvent(event.capture());
        StringBuilder said = new StringBuilder(report.toString()).append(event.getValue().getEventDescription())
            .append(event.getValue().getDetails());
        logs.list.forEach(line -> said.append(line.getFormattedMessage()));
        Map<String, Object> columns = fixture.columns(ids.get(0));
        assertThat(logs.list).isNotEmpty();
        assertThat(said.toString()).doesNotContain(ids.get(0).toString(), ids.get(1).toString());
        assertThat(RandomIds.withoutRandomIds(said))
            .doesNotContain("Awa0", "Kabor", "awa.rb0", "70000000", DAMAGED)
            .doesNotContain((String) columns.get("email_bidx"), (String) columns.get("family_key_bidx"))
            .doesNotContain(fixture.tokens(ids.get(0)).iterator().next().split(":")[1]);
    }
}

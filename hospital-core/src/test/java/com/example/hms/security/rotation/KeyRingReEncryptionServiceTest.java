package com.example.hms.security.rotation;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.security.EncryptedStringConverter;
import com.example.hms.security.EncryptionKeyHolder;
import com.example.hms.security.crypto.EncryptionKeyRing;
import com.example.hms.security.crypto.TotpSecretEncryptor;
import com.example.hms.service.AuditEventLogService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("Re-encryption: bounded, resumable, idempotent, audited, and silent about values and keys")
class KeyRingReEncryptionServiceTest {

    private static final String PLAIN = "Antécédents : diabète de type 2, HTA";
    private static final String SECRET = "JBSWY3DPEHPK3PXP";
    private static final String DAMAGED = "gcm1:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";
    private static final EncryptedStringConverter FIELD = new EncryptedStringConverter();

    private RotationTestDb db;
    private EncryptionKeyRing original;
    private EncryptedColumnRegistry registry;
    private AuditEventLogService audit;
    private ListAppender<ILoggingEvent> logs;
    private Logger logger;

    @BeforeEach
    void setUp() {
        db = new RotationTestDb();
        original = EncryptionKeyHolder.getRing();
        registry = mock(EncryptedColumnRegistry.class);
        when(registry.columns()).thenReturn(RotationTestDb.COLUMNS);
        audit = mock(AuditEventLogService.class);
        logger = (Logger) LoggerFactory.getLogger(KeyRingReEncryptionService.class);
        logs = new ListAppender<>();
        logs.start();
        logger.addAppender(logs);
    }

    @AfterEach
    void tearDown() {
        logger.detachAppender(logs);
        EncryptionKeyHolder.setRingForTesting(original);
    }

    private KeyRingReEncryptionService service(TotpSecretEncryptor totp) {
        return service(db.jdbc, totp);
    }

    private KeyRingReEncryptionService service(JdbcTemplate jdbc, TotpSecretEncryptor totp) {
        return new KeyRingReEncryptionService(jdbc, db.transactionManager, registry, new KeyRings(totp), audit);
    }

    private static void use(EncryptionKeyRing ring) {
        EncryptionKeyHolder.setRingForTesting(ring);
    }

    /** A note written while {@code ring} was the configuration. */
    private UUID noteWrittenUnder(EncryptionKeyRing ring, String plain) {
        use(ring);
        return db.note(FIELD.convertToDatabaseColumn(plain));
    }

    @Test
    @DisplayName("values on the legacy key and on an older key move to the active key and read back whole")
    void movesEveryOlderValueToTheActiveKey() {
        UUID legacy = noteWrittenUnder(RotationTestDb.fieldRing(""), PLAIN);
        UUID older = noteWrittenUnder(RotationTestDb.fieldRing("k2", 2), PLAIN + " (2)");
        UUID current = noteWrittenUnder(RotationTestDb.fieldRing("k3", 2, 3), PLAIN + " (3)");
        UUID plaintext = db.note("jamais chiffré");
        UUID empty = db.note("");
        UUID absent = db.note(null);
        String currentBefore = db.storedNote(current);
        assertThat(db.storedNote(legacy)).startsWith("gcm1:");
        assertThat(db.storedNote(older)).startsWith("gcm2:k2:");
        use(RotationTestDb.fieldRing("k3", 2, 3));

        ReEncryptionReport report = service(RotationTestDb.totp("")).run(1_000, UUID.randomUUID());

        assertThat(report.outcome()).isEqualTo(ReEncryptionReport.Outcome.COMPLETE);
        assertThat(report.examined()).isEqualTo(2);
        assertThat(report.reEncrypted()).isEqualTo(2);
        assertThat(report.moreRemaining()).isFalse();
        assertThat(report.activeKeyIds()).containsEntry(EncryptedColumn.Family.FIELD, "k3")
            .containsEntry(EncryptedColumn.Family.TOTP, "legacy");
        assertThat(report.columns()).extracting(ReEncryptionReport.ColumnResult::column)
            .containsExactly("clinical_notes.body");
        assertThat(db.storedNote(legacy)).startsWith("gcm2:k3:");
        assertThat(db.storedNote(older)).startsWith("gcm2:k3:");
        assertThat(db.storedNote(current)).as("already on the active key: untouched").isEqualTo(currentBefore);
        assertThat(db.storedNote(plaintext)).isEqualTo("jamais chiffré");
        assertThat(db.storedNote(empty)).isEmpty();
        assertThat(db.storedNote(absent)).isNull();
        assertThat(FIELD.convertToEntityAttribute(db.storedNote(legacy))).isEqualTo(PLAIN);
        assertThat(FIELD.convertToEntityAttribute(db.storedNote(older))).isEqualTo(PLAIN + " (2)");

        // The older keys can now go: everything reads with the active key alone.
        use(EncryptionKeyRing.parse("legacy", "", "list", "k3:" + RotationTestDb.b64(3), "active", "k3",
            EncryptionKeyRing.Encoding.BASE64));
        assertThat(FIELD.convertToEntityAttribute(db.storedNote(legacy))).isEqualTo(PLAIN);
        assertThat(FIELD.convertToEntityAttribute(db.storedNote(older))).isEqualTo(PLAIN + " (2)");
    }

    @Test
    @DisplayName("idempotent: a second run finds nothing and changes nothing")
    void idempotent() {
        UUID id = noteWrittenUnder(RotationTestDb.fieldRing(""), PLAIN);
        use(RotationTestDb.fieldRing("k2", 2));
        KeyRingReEncryptionService service = service(RotationTestDb.totp(""));

        assertThat(service.run(100, null).reEncrypted()).isEqualTo(1);
        String after = db.storedNote(id);
        ReEncryptionReport again = service.run(100, null);

        assertThat(again.outcome()).isEqualTo(ReEncryptionReport.Outcome.COMPLETE);
        assertThat(again.examined()).isZero();
        assertThat(again.reEncrypted()).isZero();
        assertThat(db.storedNote(id)).isEqualTo(after);
    }

    @Test
    @DisplayName("bounded and resumable: each run stops at its row limit and the next one carries on")
    void boundedAndResumable() {
        use(RotationTestDb.fieldRing(""));
        List<UUID> ids = new ArrayList<>();
        for (int i = 0; i < 450; i++) {
            ids.add(db.note(FIELD.convertToDatabaseColumn(PLAIN + " #" + i)));
        }
        use(RotationTestDb.fieldRing("k2", 2));
        // A fresh service each time: nothing is carried in memory between runs.
        ReEncryptionReport first = service(RotationTestDb.totp("")).run(200, null);
        assertThat(first.outcome()).isEqualTo(ReEncryptionReport.Outcome.PARTIAL);
        assertThat(first.reEncrypted()).isEqualTo(200);
        assertThat(first.moreRemaining()).isTrue();
        assertThat(onKey("gcm2:k2:")).isEqualTo(200);

        ReEncryptionReport second = service(RotationTestDb.totp("")).run(200, null);
        assertThat(second.reEncrypted()).isEqualTo(200);
        assertThat(second.outcome()).isEqualTo(ReEncryptionReport.Outcome.PARTIAL);

        ReEncryptionReport third = service(RotationTestDb.totp("")).run(200, null);
        assertThat(third.reEncrypted()).isEqualTo(50);
        assertThat(third.outcome()).isEqualTo(ReEncryptionReport.Outcome.COMPLETE);
        assertThat(onKey("gcm2:k2:")).isEqualTo(450);
        assertThat(onKey("gcm1:")).isZero();
        for (int i = 0; i < 450; i += 37) {
            assertThat(FIELD.convertToEntityAttribute(db.storedNote(ids.get(i)))).isEqualTo(PLAIN + " #" + i);
        }
    }

    private long onKey(String prefix) {
        Long n = db.jdbc.queryForObject("SELECT COUNT(*) FROM clinical_notes WHERE body LIKE ?", Long.class,
            prefix + "%");
        return n == null ? 0 : n;
    }

    @Test
    @DisplayName("a value whose key is not configured, or that does not decrypt, is counted and left as it was")
    void missingAndUnreadableValuesAreLeftAlone() {
        UUID fine = noteWrittenUnder(RotationTestDb.fieldRing(""), PLAIN);
        UUID orphan = noteWrittenUnder(RotationTestDb.fieldRing("k9", 9), PLAIN);
        String orphanStored = db.storedNote(orphan);
        UUID damaged = db.note(DAMAGED);
        UUID oddId = db.note("gcm2:not an id:AAAA");
        use(RotationTestDb.fieldRing("k2", 2));

        ReEncryptionReport report = service(RotationTestDb.totp("")).run(100, null);

        assertThat(report.outcome()).isEqualTo(ReEncryptionReport.Outcome.INCOMPLETE);
        assertThat(report.examined()).isEqualTo(4);
        assertThat(report.reEncrypted()).isEqualTo(1);
        assertThat(report.missingKey()).isEqualTo(1);
        assertThat(report.unreadable()).isEqualTo(2);
        assertThat(db.storedNote(fine)).startsWith("gcm2:k2:");
        assertThat(db.storedNote(orphan)).isEqualTo(orphanStored);
        assertThat(db.storedNote(damaged)).isEqualTo(DAMAGED);
        assertThat(db.storedNote(oddId)).isEqualTo("gcm2:not an id:AAAA");

        // Once the key is back, the same run finishes the job.
        use(RotationTestDb.fieldRing("k2", 2, 9));
        assertThat(service(RotationTestDb.totp("")).run(100, null).reEncrypted()).isEqualTo(1);
        assertThat(FIELD.convertToEntityAttribute(db.storedNote(orphan))).isEqualTo(PLAIN);
    }

    @Test
    @DisplayName("a row the application rewrote during the run is not overwritten")
    void aConcurrentWriteWins() {
        UUID id = noteWrittenUnder(RotationTestDb.fieldRing(""), "ancienne valeur");
        use(RotationTestDb.fieldRing("k2", 2));
        String rewritten = FIELD.convertToDatabaseColumn("nouvelle valeur");
        JdbcTemplate racing = spy(db.jdbc);
        doAnswer(call -> {
            // The application saves the row after the job read it and before the job writes it.
            db.jdbc.update("UPDATE clinical_notes SET body = ? WHERE id = ?", rewritten, id);
            return call.callRealMethod();
        }).when(racing).batchUpdate(anyString(), anyList());

        ReEncryptionReport report = service(racing, RotationTestDb.totp("")).run(100, null);

        assertThat(report.reEncrypted()).isZero();
        assertThat(report.changedMeanwhile()).isEqualTo(1);
        assertThat(report.outcome()).isEqualTo(ReEncryptionReport.Outcome.COMPLETE);
        assertThat(db.storedNote(id)).isEqualTo(rewritten);
        assertThat(FIELD.convertToEntityAttribute(db.storedNote(id))).isEqualTo("nouvelle valeur");
    }

    @Test
    @DisplayName("the active key set back to the legacy key: keyed values move back to the old format")
    void backToTheLegacyKey() {
        UUID id = noteWrittenUnder(RotationTestDb.fieldRing("k2", 2), PLAIN);
        use(RotationTestDb.fieldRing("", 2));

        ReEncryptionReport report = service(RotationTestDb.totp("")).run(100, null);

        assertThat(report.reEncrypted()).isEqualTo(1);
        assertThat(db.storedNote(id)).startsWith("gcm1:");
        use(RotationTestDb.fieldRing(""));
        assertThat(FIELD.convertToEntityAttribute(db.storedNote(id))).isEqualTo(PLAIN);
    }

    @Test
    @DisplayName("TOTP secrets move with their own ring, independently of the field ring")
    void totpSecretsUseTheirOwnRing() {
        UUID legacy = db.secret(RotationTestDb.totp("").convertToDatabaseColumn(SECRET));
        UUID older = db.secret(RotationTestDb.totp("t12", 12).convertToDatabaseColumn(SECRET));
        UUID plaintext = db.secret(SECRET);
        UUID note = noteWrittenUnder(RotationTestDb.fieldRing(""), PLAIN);
        String noteBefore = db.storedNote(note);
        TotpSecretEncryptor rotated = RotationTestDb.totp("t13", 12, 13);

        ReEncryptionReport report = service(rotated).run(100, null);

        assertThat(report.outcome()).isEqualTo(ReEncryptionReport.Outcome.COMPLETE);
        assertThat(report.reEncrypted()).isEqualTo(2);
        assertThat(db.storedSecret(legacy)).startsWith("ENC2:t13:");
        assertThat(db.storedSecret(older)).startsWith("ENC2:t13:");
        assertThat(db.storedSecret(plaintext)).isEqualTo(SECRET);
        assertThat(rotated.convertToEntityAttribute(db.storedSecret(legacy))).isEqualTo(SECRET);
        assertThat(rotated.convertToEntityAttribute(db.storedSecret(older))).isEqualTo(SECRET);
        assertThat(db.storedNote(note)).as("the field ring did not rotate").isEqualTo(noteBefore);
    }

    @Test
    @DisplayName("one audit event per run, with counts and key ids, and nothing of the values or the keys")
    void audited() {
        noteWrittenUnder(RotationTestDb.fieldRing(""), PLAIN);
        db.secret(RotationTestDb.totp("").convertToDatabaseColumn(SECRET));
        use(RotationTestDb.fieldRing("k2", 2));
        UUID actor = UUID.randomUUID();

        service(RotationTestDb.totp("t12", 12)).run(100, actor);

        ArgumentCaptor<AuditEventRequestDTO> event = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(audit, times(1)).logEvent(event.capture());
        AuditEventRequestDTO dto = event.getValue();
        assertThat(dto.getEventType()).isEqualTo(AuditEventType.CONFIGURATION_CHANGED);
        assertThat(dto.getStatus()).isEqualTo(AuditStatus.SUCCESS);
        assertThat(dto.getEntityType()).isEqualTo("ENCRYPTION_KEY_RING");
        assertThat(dto.getUserId()).isEqualTo(actor);
        String text = dto.toString();
        assertThat(text).contains("k2", "t12", "clinical_notes.body=1", "mfa_enrollments.totp_secret=1",
            "reEncrypted=2", "columnsTouched=2");
        assertNothingSensitive(text);
    }

    @Test
    @DisplayName("a run over many columns still fits the audit row: the details stay under its 2048 characters")
    void auditDetailsStayBounded() {
        List<EncryptedColumn> many = new ArrayList<>();
        use(RotationTestDb.fieldRing(""));
        for (int i = 0; i < 60; i++) {
            String table = "clinical_table_with_a_rather_long_descriptive_name_" + i;
            db.jdbc.execute("CREATE TABLE " + table + " (id UUID PRIMARY KEY, a_long_encrypted_column_name TEXT)");
            db.jdbc.update("INSERT INTO " + table + " VALUES (?, ?)", UUID.randomUUID(),
                FIELD.convertToDatabaseColumn(PLAIN));
            many.add(new EncryptedColumn(EncryptedColumn.Family.FIELD, table, "id", "a_long_encrypted_column_name",
                EncryptedColumn.Shape.TEXT, null));
        }
        when(registry.columns()).thenReturn(many);
        use(RotationTestDb.fieldRing("k2", 2));

        ReEncryptionReport report = service(RotationTestDb.totp("")).run(1_000, null);

        assertThat(report.reEncrypted()).isEqualTo(60);
        assertThat(report.columns()).hasSize(60);
        ArgumentCaptor<AuditEventRequestDTO> event = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(audit).logEvent(event.capture());
        String details = new tools.jackson.databind.ObjectMapper().writeValueAsString(event.getValue().getDetails());
        assertThat(details.length()).as(details).isLessThan(2048);
        assertThat(details).contains("\"columnsTouched\":60").contains("\"columnsNotListed\":50")
            .contains("\"reEncrypted\":60");
        assertThat(event.getValue().getEventDescription().length()).isLessThan(2048);
    }

    @Test
    @DisplayName("an incomplete run is audited as a failure; an audit that fails does not undo the run")
    void auditOfAnIncompleteRunAndAuditFailure() {
        UUID id = noteWrittenUnder(RotationTestDb.fieldRing(""), PLAIN);
        noteWrittenUnder(RotationTestDb.fieldRing("k9", 9), PLAIN);
        use(RotationTestDb.fieldRing("k2", 2));
        doThrow(new IllegalStateException("audit store down")).when(audit).logEvent(any());

        ReEncryptionReport report = service(RotationTestDb.totp("")).run(100, null);

        assertThat(report.outcome()).isEqualTo(ReEncryptionReport.Outcome.INCOMPLETE);
        assertThat(db.storedNote(id)).startsWith("gcm2:k2:");
        ArgumentCaptor<AuditEventRequestDTO> event = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(audit).logEvent(event.capture());
        assertThat(event.getValue().getStatus()).isEqualTo(AuditStatus.FAILURE);
    }

    @Test
    @DisplayName("nothing logged carries a value, a secret or key material")
    void logsAreSilentAboutValuesAndKeys() {
        noteWrittenUnder(RotationTestDb.fieldRing(""), PLAIN);
        noteWrittenUnder(RotationTestDb.fieldRing("k9", 9), PLAIN);
        db.note(DAMAGED);
        db.secret(RotationTestDb.totp("").convertToDatabaseColumn(SECRET));
        use(RotationTestDb.fieldRing("k2", 2));

        service(RotationTestDb.totp("t12", 12)).run(100, null);

        assertThat(logs.list).isNotEmpty();
        for (ILoggingEvent line : logs.list) {
            assertNothingSensitive(line.getFormattedMessage());
            assertThat(line.getThrowableProxy()).as("no stack trace that could quote a value").isNull();
        }
    }

    private static void assertNothingSensitive(String text) {
        assertThat(text).doesNotContain(PLAIN).doesNotContain("diabète").doesNotContain(SECRET)
            .doesNotContain("gcm1:").doesNotContain("gcm2:").doesNotContain("ENC:").doesNotContain("ENC2:");
        for (int seed : new int[] {1, 2, 9, 11, 12}) {
            assertThat(text).doesNotContain(RotationTestDb.b64(seed)).doesNotContain(RotationTestDb.hex(seed));
        }
    }

    @Test
    @DisplayName("a column whose pass fails does not stop the others")
    void oneFailingColumnDoesNotStopTheRun() {
        when(registry.columns()).thenReturn(List.of(
            new EncryptedColumn(EncryptedColumn.Family.FIELD, "no_such_table", "id", "body",
                EncryptedColumn.Shape.TEXT, null),
            RotationTestDb.NOTES));
        UUID id = noteWrittenUnder(RotationTestDb.fieldRing(""), PLAIN);
        use(RotationTestDb.fieldRing("k2", 2));

        ReEncryptionReport report = service(RotationTestDb.totp("")).run(100, null);

        assertThat(report.outcome()).isEqualTo(ReEncryptionReport.Outcome.INCOMPLETE);
        assertThat(report.reEncrypted()).isEqualTo(1);
        assertThat(db.storedNote(id)).startsWith("gcm2:k2:");
        assertThat(report.columns()).filteredOn(ReEncryptionReport.ColumnResult::failed)
            .extracting(ReEncryptionReport.ColumnResult::column).containsExactly("no_such_table.body");
    }

    @Test
    @DisplayName("no field key configured: the field columns are skipped, nothing fails")
    void noFieldKey() {
        db.note(DAMAGED);
        use(EncryptionKeyRing.empty());

        ReEncryptionReport report = service(RotationTestDb.totp("")).run(100, null);

        assertThat(report.outcome()).isEqualTo(ReEncryptionReport.Outcome.COMPLETE);
        assertThat(report.examined()).isZero();
        assertThat(report.activeKeyIds()).doesNotContainKey(EncryptedColumn.Family.FIELD);
    }

    @Test
    @DisplayName("one run at a time on an instance: a second request is told so and does nothing")
    void oneRunAtATime() throws Exception {
        CountDownLatch inside = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(registry.columns()).thenAnswer(call -> {
            inside.countDown();
            release.await(10, TimeUnit.SECONDS);
            return RotationTestDb.COLUMNS;
        });
        KeyRingReEncryptionService service = service(RotationTestDb.totp(""));
        AtomicReference<ReEncryptionReport> first = new AtomicReference<>();
        Thread runner = new Thread(() -> first.set(service.run(100, null)));
        runner.start();
        try {
            assertThat(inside.await(5, TimeUnit.SECONDS)).isTrue();
            ReEncryptionReport second = service.run(100, null);
            assertThat(second.outcome()).isEqualTo(ReEncryptionReport.Outcome.ALREADY_RUNNING);
            verify(audit, never()).logEvent(any());
        } finally {
            release.countDown();
            runner.join(10_000);
        }
        assertThat(first.get().outcome()).isEqualTo(ReEncryptionReport.Outcome.COMPLETE);
        assertThat(service.run(100, null).outcome()).as("free again").isEqualTo(ReEncryptionReport.Outcome.COMPLETE);
    }

    @Test
    @DisplayName("values that cannot be moved do not use the run's allowance: movable rows behind them, and later columns, still move")
    void unmovableRowsDoNotStarveTheRun() {
        use(RotationTestDb.fieldRing("k9", 9));
        // Unmovable rows sort first (ids are the paging order); movable ones come after them.
        for (int i = 0; i < 6; i++) {
            db.jdbc.update("INSERT INTO clinical_notes (id, body) VALUES (?, ?)",
                UUID.fromString("00000000-0000-0000-0000-00000000000" + i), FIELD.convertToDatabaseColumn(PLAIN));
        }
        use(RotationTestDb.fieldRing(""));
        List<UUID> movable = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            UUID id = UUID.fromString("ffffffff-0000-0000-0000-00000000000" + i);
            db.jdbc.update("INSERT INTO clinical_notes (id, body) VALUES (?, ?)", id,
                FIELD.convertToDatabaseColumn(PLAIN + " #" + i));
            movable.add(id);
        }
        UUID secret = db.secret(RotationTestDb.totp("").convertToDatabaseColumn(SECRET));
        use(RotationTestDb.fieldRing("k2", 2));
        TotpSecretEncryptor rotated = RotationTestDb.totp("t13", 13);

        // The allowance (5) is smaller than the unmovable rows (6) in front of the movable ones.
        ReEncryptionReport report = service(rotated).run(5, null);
        assertThat(report.reEncrypted()).isEqualTo(4);

        assertThat(report.missingKey()).isEqualTo(6);
        for (UUID id : movable) {
            assertThat(db.storedNote(id)).startsWith("gcm2:k2:");
        }
        assertThat(db.storedSecret(secret)).startsWith("ENC2:t13:");
        assertThat(report.moreRemaining()).isFalse();
        assertThat(report.outcome()).as("nothing movable is left, only values that cannot be moved")
            .isEqualTo(ReEncryptionReport.Outcome.INCOMPLETE);
    }

    @Test
    @DisplayName("the row limit is held to a sane range")
    void rowLimitIsClamped() {
        use(RotationTestDb.fieldRing(""));
        for (int i = 0; i < 3; i++) {
            db.note(FIELD.convertToDatabaseColumn(PLAIN));
        }
        use(RotationTestDb.fieldRing("k2", 2));

        ReEncryptionReport report = service(RotationTestDb.totp("")).run(-5, null);

        assertThat(report.examined()).as("a non-positive limit still means one").isEqualTo(1);
        assertThat(report.outcome()).isEqualTo(ReEncryptionReport.Outcome.PARTIAL);
    }
}

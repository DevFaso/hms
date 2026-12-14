package com.example.hms.security.rotation;

import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientHospitalRegistration;
import com.example.hms.model.User;
import com.example.hms.security.BlindIndex;
import com.example.hms.security.BlindIndexKeyHolder;
import com.example.hms.security.EncryptionKeyHolder;
import com.example.hms.security.IdentifierEncryptionSwitch;
import com.example.hms.security.crypto.EncryptionKeyRing;
import com.example.hms.security.index.IndexTestKeys;
import com.example.hms.security.index.RegistrationMrnIndex;
import com.example.hms.service.AuditEventLogService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;

import javax.sql.DataSource;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * The rebuild run and the usage report over the registrations: the record-number entry of every row is
 * brought to what its number gives within its hospital under the active index key, within the run's
 * row limit, and a row is never left with an entry of a number it does not hold.
 *
 * <p>Everything here happens in the test's transaction and is rolled back with it.
 */
@DataJpaTest
@ActiveProfiles("test")
@Import(EncryptionKeyHolder.class)
@DisplayName("Record-number index rebuild: complete, bounded, resumable, idempotent, and it reads encrypted numbers")
class RegistrationMrnIndexRebuildTest {

    private static final String TABLE = "clinical.patient_hospital_registrations";
    private static final String DAMAGED = "gcm1:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";

    @Autowired private TestEntityManager em;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private DataSource dataSource;
    @Autowired private PlatformTransactionManager transactionManager;

    private EncryptionKeyRing indexRingBefore;
    private EncryptionKeyRing fieldRingBefore;
    private boolean switchBefore;
    private Hospital hospitalA;
    private Hospital hospitalB;
    private int seq;

    @BeforeEach
    void setUp() {
        indexRingBefore = BlindIndexKeyHolder.getRing();
        fieldRingBefore = EncryptionKeyHolder.getRing();
        switchBefore = IdentifierEncryptionSwitch.isOn();
        BlindIndexKeyHolder.setRingForTesting(null);
        IdentifierEncryptionSwitch.setForTesting(false);
        byte[] fieldKey = new byte[32];
        java.util.Arrays.fill(fieldKey, (byte) 0x3c);
        EncryptionKeyHolder.setRingForTesting(EncryptionKeyRing.parse("field",
            Base64.getEncoder().encodeToString(fieldKey), "list", "", "active", "", EncryptionKeyRing.Encoding.BASE64));
        // Rows another class committed to this database are not this test's to count.
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + TABLE, Long.class)).isZero();
        hospitalA = em.persist(Hospital.builder().name("Clinique fictive A").code("RMA").build());
        hospitalB = em.persist(Hospital.builder().name("Clinique fictive B").code("RMB").build());
    }

    @AfterEach
    void tearDown() {
        BlindIndexKeyHolder.setRingForTesting(indexRingBefore);
        EncryptionKeyHolder.setRingForTesting(fieldRingBefore);
        IdentifierEncryptionSwitch.setForTesting(switchBefore);
    }

    private IdentifierIndexRebuildService service() {
        return service(jdbc, IdentifierIndexRebuildService.HARD_MAX_ROWS);
    }

    /** The run, held to the registrations: the patients behind them are another pass's, tested elsewhere. */
    private IdentifierIndexRebuildService service(JdbcTemplate template, int scanCap) {
        return new IdentifierIndexRebuildService(template, transactionManager, new KeyRings(null),
            mock(AuditEventLogService.class), 0, false, scanCap).limitedTo(TABLE);
    }

    private IdentifierIndexUsage usage() {
        return new IdentifierIndexUsageScanner(jdbc, new KeyRings(null)).scan(BlindIndex.activeKeyId()).tables()
            .stream().filter(table -> TABLE.equals(table.table())).findFirst().orElseThrow();
    }

    private UUID registration(Hospital hospital, String mrn) {
        int n = ++seq;
        User user = em.persist(User.builder().username("rmrn" + n).passwordHash("hashed-password")
            .email("rmrn" + n + "@dossier.test").firstName("Compte").lastName("Fictif")
            .phoneNumber("+22678220" + String.format("%03d", n)).isActive(true).build());
        Patient patient = em.persist(Patient.builder().firstName("Awa").lastName("Fictive " + n)
            .dateOfBirth(LocalDate.of(1990, 5, 2)).gender("F").country("Burkina Faso")
            .phoneNumberPrimary("+22670220" + String.format("%03d", n)).user(user).build());
        UUID id = em.persist(PatientHospitalRegistration.builder().patient(patient).hospital(hospital).mrn(mrn)
            .registrationDate(LocalDate.of(2026, 9, 1)).active(true).build()).getId();
        em.flush();
        return id;
    }

    private List<UUID> registrations(int count) {
        List<UUID> ids = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            ids.add(registration(hospitalA, "RMA" + (1000 + i)));
        }
        return ids;
    }

    private String entry(UUID id) {
        return jdbc.queryForObject("SELECT mrn_bidx FROM " + TABLE + " WHERE id = ?", String.class, id);
    }

    private static IdentifierIndexReport.TableResult registrations(IdentifierIndexReport report) {
        return report.tables().stream().filter(table -> TABLE.equals(table.table())).findFirst().orElse(null);
    }

    @Test
    @DisplayName("an existing table is brought to 100 % indexed, each number within its hospital, and a second run changes nothing")
    void backfillIsCompleteAndIdempotent() {
        List<UUID> ids = registrations(3);
        UUID atB = registration(hospitalB, "RMA1001");
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.single());
        IdentifierIndexUsage before = usage();
        assertThat(before.rows()).isEqualTo(4);
        assertThat(before.notIndexed()).isEqualTo(4);
        assertThat(before.isCurrent()).isFalse();

        IdentifierIndexReport report = service().run(1_000, null);

        assertThat(report.outcome()).as(report.toString()).isEqualTo(IdentifierIndexReport.Outcome.COMPLETE);
        assertThat(report.tables()).extracting(IdentifierIndexReport.TableResult::table).containsExactly(TABLE);
        assertThat(registrations(report).examined()).isEqualTo(4);
        assertThat(registrations(report).indexed()).isEqualTo(4);
        assertThat(entry(ids.get(1))).isEqualTo(RegistrationMrnIndex.entry(hospitalA.getId(), "RMA1001"))
            .startsWith("legacy.");
        assertThat(entry(atB)).as("the same number at another hospital is another entry")
            .isEqualTo(RegistrationMrnIndex.entry(hospitalB.getId(), "RMA1001")).isNotEqualTo(entry(ids.get(1)));

        IdentifierIndexUsage after = usage();
        assertThat(after.onActiveKey()).isEqualTo(4);
        assertThat(after.notIndexed() + after.onAnotherKey() + after.outOfDate()).isZero();
        assertThat(after.isCurrent()).isTrue();
        assertThat(after.columns()).singleElement().satisfies(column -> {
            assertThat(column.column()).isEqualTo("mrn");
            assertThat(column.values()).isEqualTo(4);
            assertThat(column.indexed()).isEqualTo(4);
        });

        IdentifierIndexReport again = service().run(1_000, null);
        assertThat(again.outcome()).isEqualTo(IdentifierIndexReport.Outcome.COMPLETE);
        assertThat(again.examined()).isZero();
        assertThat(again.tables()).isEmpty();
    }

    @Test
    @DisplayName("after an index-key rotation every entry is rebuilt under the active key, and the old key can go")
    void rotationRebuildsEveryEntry() {
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.single());
        List<UUID> ids = registrations(3);
        assertThat(entry(ids.get(0))).startsWith("legacy.");
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.rotated());
        assertThat(usage().onAnotherKey()).isEqualTo(3);

        IdentifierIndexReport report = service().run(1_000, null);

        assertThat(report.outcome()).isEqualTo(IdentifierIndexReport.Outcome.COMPLETE);
        assertThat(registrations(report).indexed()).isEqualTo(3);
        assertThat(entry(ids.get(2))).isEqualTo(RegistrationMrnIndex.entry(hospitalA.getId(), "RMA1002"))
            .startsWith("k2.");
        assertThat(usage().isCurrent()).isTrue();
    }

    @Test
    @DisplayName("a number or a hospital changed by something that does not index is reported out of date and indexed again")
    void aRowOutOfDateIsIndexedAgain() {
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.single());
        List<UUID> ids = registrations(3);
        jdbc.update("UPDATE " + TABLE + " SET mrn = 'NEW-77' WHERE id = ?", ids.get(0));
        jdbc.update("UPDATE " + TABLE + " SET hospital_id = ? WHERE id = ?", hospitalB.getId(), ids.get(1));
        assertThat(usage().outOfDate()).isEqualTo(2);

        IdentifierIndexReport report = service().run(1_000, null);

        assertThat(registrations(report).examined()).isEqualTo(2);
        assertThat(entry(ids.get(0))).isEqualTo(RegistrationMrnIndex.entry(hospitalA.getId(), "NEW-77"));
        assertThat(entry(ids.get(1))).isEqualTo(RegistrationMrnIndex.entry(hospitalB.getId(), "RMA1001"));
        assertThat(usage().outOfDate()).isZero();
    }

    @Test
    @DisplayName("a number stored encrypted is indexed from what it reads as; one that cannot be read is left alone")
    void encryptedNumbersAreIndexedFromTheirValue() {
        IdentifierEncryptionSwitch.setForTesting(true);
        UUID id = registration(hospitalA, "Rma-123");
        UUID damaged = registration(hospitalA, "RMA-9");
        jdbc.update("UPDATE " + TABLE + " SET mrn = ? WHERE id = ?", DAMAGED, damaged);
        assertThat(jdbc.queryForObject("SELECT mrn FROM " + TABLE + " WHERE id = ?", String.class, id))
            .startsWith("gcm");
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.single());

        IdentifierIndexReport report = service().run(1_000, null);

        assertThat(report.outcome()).as("a row could not be read").isEqualTo(IdentifierIndexReport.Outcome.INCOMPLETE);
        assertThat(registrations(report).indexed()).isEqualTo(1);
        assertThat(registrations(report).unreadable()).isEqualTo(1);
        assertThat(entry(id)).isEqualTo(RegistrationMrnIndex.entry(hospitalA.getId(), "RMA-123"));
        assertThat(entry(damaged)).isNull();
        assertThat(report.toString()).doesNotContain("Rma-123").doesNotContain(entry(id));
        assertThat(usage().notIndexed()).as("the unreadable row is the run's to report").isZero();
    }

    @Test
    @DisplayName("a run stops at its row limit and says so; the next runs continue, with no cursor")
    void boundedAndResumable() {
        List<UUID> ids = registrations(5);
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.single());

        IdentifierIndexReport first = service().run(2, null);
        assertThat(first.outcome()).isEqualTo(IdentifierIndexReport.Outcome.PARTIAL);
        assertThat(first.moreRemaining()).isTrue();
        assertThat(first.indexed()).isEqualTo(2);
        assertThat(service().run(2, null).outcome()).isEqualTo(IdentifierIndexReport.Outcome.PARTIAL);
        IdentifierIndexReport third = service().run(2, null);
        assertThat(third.outcome()).isEqualTo(IdentifierIndexReport.Outcome.COMPLETE);
        assertThat(third.indexed()).isEqualTo(1);
        assertThat(ids).isNotEmpty().allSatisfy(id -> assertThat(entry(id)).isNotNull());
    }

    /** A template that lets another writer change a row between the run's read and its write. */
    private JdbcTemplate withAWriteInBetween(UUID victim) {
        return new JdbcTemplate(dataSource) {
            private boolean done;

            @Override
            public <T> List<T> query(String sql, RowMapper<T> rowMapper, Object... args) {
                List<T> rows = super.query(sql, rowMapper, args);
                if (!done && sql.contains("FROM " + TABLE)) {
                    done = true;
                    jdbc.update("UPDATE " + TABLE + " SET mrn = 'AUTRE-1' WHERE id = ?", victim);
                }
                return rows;
            }
        };
    }

    @Test
    @DisplayName("a row written during the run keeps no entry of the number it no longer holds; the next run indexes it")
    void aConcurrentWriteWins() {
        List<UUID> ids = registrations(2);
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.single());

        IdentifierIndexReport report = service(withAWriteInBetween(ids.get(0)),
            IdentifierIndexRebuildService.HARD_MAX_ROWS).run(1_000, null);

        assertThat(registrations(report).changedMeanwhile()).isEqualTo(1);
        assertThat(report.outcome()).as("a row left unindexed is never COMPLETE")
            .isNotEqualTo(IdentifierIndexReport.Outcome.COMPLETE);
        assertThat(registrations(report).indexed()).isEqualTo(1);
        assertThat(entry(ids.get(0))).as("never the entry of the number that was read").isNull();

        service().run(1_000, null);
        assertThat(entry(ids.get(0))).isEqualTo(RegistrationMrnIndex.entry(hospitalA.getId(), "AUTRE-1"));
    }

    /** A template whose write of an entry is refused as a second active holder of it would be. */
    private JdbcTemplate refusingTheEntry() {
        return new JdbcTemplate(dataSource) {
            @Override
            public int update(String sql, Object... args) {
                if (sql.startsWith("UPDATE " + TABLE)) {
                    throw new org.springframework.dao.DuplicateKeyException("made-up refusal");
                }
                return super.update(sql, args);
            }
        };
    }

    @Test
    @DisplayName("an entry the database refuses as already held is counted as a conflict; the run reports INCOMPLETE")
    void aRefusedEntryIsAConflict() {
        List<UUID> ids = registrations(2);
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.single());

        IdentifierIndexReport report = service(refusingTheEntry(), IdentifierIndexRebuildService.HARD_MAX_ROWS)
            .run(1_000, null);

        assertThat(report.outcome()).isEqualTo(IdentifierIndexReport.Outcome.INCOMPLETE);
        assertThat(registrations(report).conflicts()).isEqualTo(2);
        assertThat(report.conflicts()).isEqualTo(2);
        assertThat(registrations(report).indexed() + registrations(report).failed()).isZero();
        assertThat(ids).isNotEmpty().allSatisfy(id -> assertThat(entry(id)).isNull());
    }

    @Test
    @DisplayName("a field-key rotation covers the record number and the registration name, and never the index entry")
    void theFieldKeyRotationCoversTheRegistrationColumns() {
        List<String> columns = new EncryptedColumnRegistry(em.getEntityManager().getEntityManagerFactory())
            .columns().stream().map(EncryptedColumn::label).toList();

        assertThat(columns).contains(TABLE + ".mrn", TABLE + ".patient_name")
            .noneMatch(column -> column.endsWith("_bidx"));
    }

    @Test
    @DisplayName("with no index key the run does nothing and the table is counted as not indexed")
    void noIndexKey() {
        registrations(2);

        assertThat(service().run(1_000, null).outcome()).isEqualTo(IdentifierIndexReport.Outcome.NOT_CONFIGURED);
        IdentifierIndexUsage usage = usage();
        assertThat(usage.rows()).isEqualTo(2);
        assertThat(usage.notIndexed()).isEqualTo(2);
        assertThat(usage.onActiveKey() + usage.onAnotherKey() + usage.outOfDate()).isZero();
    }
}

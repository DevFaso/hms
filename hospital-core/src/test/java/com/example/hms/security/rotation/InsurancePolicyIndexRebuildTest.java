package com.example.hms.security.rotation;

import com.example.hms.model.PatientInsurance;
import com.example.hms.security.BlindIndex;
import com.example.hms.security.BlindIndexKeyHolder;
import com.example.hms.security.EncryptionKeyHolder;
import com.example.hms.security.IdentifierEncryptionSwitch;
import com.example.hms.security.crypto.EncryptionKeyRing;
import com.example.hms.security.index.IndexTestKeys;
import com.example.hms.security.index.InsurancePolicyIndex;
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
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * The rebuild run and the usage report over the coverage rows: the policy-number entry of every row is
 * brought to what its number gives under the active index key, within the run's row limit, and a row
 * is never left with an entry of a number it does not hold.
 *
 * <p>Everything here happens in the test's transaction and is rolled back with it.
 */
@DataJpaTest
@ActiveProfiles("test")
@Import(EncryptionKeyHolder.class)
@DisplayName("Policy-number index rebuild: complete, bounded, resumable, idempotent, and it reads encrypted numbers")
class InsurancePolicyIndexRebuildTest {

    private static final String TABLE = "clinical.patient_insurances";
    private static final String DAMAGED = "gcm1:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";

    @Autowired private TestEntityManager em;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private DataSource dataSource;
    @Autowired private PlatformTransactionManager transactionManager;

    private EncryptionKeyRing indexRingBefore;
    private EncryptionKeyRing fieldRingBefore;
    private boolean switchBefore;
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
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM clinical.patients", Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + TABLE, Long.class)).isZero();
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

    private IdentifierIndexRebuildService service(JdbcTemplate template, int scanCap) {
        return new IdentifierIndexRebuildService(template, transactionManager, new KeyRings(null),
            mock(AuditEventLogService.class), 0, false, scanCap);
    }

    private IdentifierIndexUsage usage() {
        return new IdentifierIndexUsageScanner(jdbc, new KeyRings(null)).scan(BlindIndex.activeKeyId()).tables()
            .stream().filter(table -> TABLE.equals(table.table())).findFirst().orElseThrow();
    }

    private UUID coverage(String policyNumber) {
        UUID id = em.persist(PatientInsurance.builder().providerName("Mutuelle Faso " + (++seq))
            .policyNumber(policyNumber).build()).getId();
        em.flush();
        return id;
    }

    private List<UUID> coverages(int count) {
        List<UUID> ids = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            ids.add(coverage("POL-" + (1000 + i)));
        }
        return ids;
    }

    private String entry(UUID id) {
        return jdbc.queryForObject("SELECT policy_number_bidx FROM " + TABLE + " WHERE id = ?", String.class, id);
    }

    private static IdentifierIndexReport.TableResult insurances(IdentifierIndexReport report) {
        return report.tables().stream().filter(table -> TABLE.equals(table.table())).findFirst().orElse(null);
    }

    @Test
    @DisplayName("an existing table is brought to 100 % indexed, and a second run changes nothing")
    void backfillIsCompleteAndIdempotent() {
        List<UUID> ids = coverages(3);
        UUID nothingToIndex = coverage("--/--");
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.single());
        IdentifierIndexUsage before = usage();
        assertThat(before.rows()).isEqualTo(4);
        assertThat(before.notIndexed()).as("the row with nothing to index is not one to index").isEqualTo(3);
        assertThat(before.isCurrent()).isFalse();

        IdentifierIndexReport report = service().run(1_000, null);

        assertThat(report.outcome()).as(report.toString()).isEqualTo(IdentifierIndexReport.Outcome.COMPLETE);
        assertThat(report.tables()).extracting(IdentifierIndexReport.TableResult::table).containsExactly(TABLE);
        assertThat(insurances(report).examined()).isEqualTo(3);
        assertThat(insurances(report).indexed()).isEqualTo(3);
        assertThat(report.indexed()).isEqualTo(3);
        assertThat(entry(ids.get(1))).isEqualTo(InsurancePolicyIndex.entry("POL-1001")).startsWith("legacy.");
        assertThat(entry(nothingToIndex)).isNull();

        IdentifierIndexUsage after = usage();
        assertThat(after.onActiveKey()).isEqualTo(3);
        assertThat(after.notIndexed() + after.onAnotherKey() + after.outOfDate()).isZero();
        assertThat(after.isCurrent()).isTrue();
        assertThat(after.columns()).singleElement().satisfies(column -> {
            assertThat(column.column()).isEqualTo("policy_number");
            assertThat(column.values()).isEqualTo(4);
            assertThat(column.indexed()).isEqualTo(3);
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
        List<UUID> ids = coverages(3);
        assertThat(entry(ids.get(0))).startsWith("legacy.");
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.rotated());
        assertThat(usage().onAnotherKey()).isEqualTo(3);

        IdentifierIndexReport report = service().run(1_000, null);

        assertThat(report.outcome()).isEqualTo(IdentifierIndexReport.Outcome.COMPLETE);
        assertThat(insurances(report).indexed()).isEqualTo(3);
        assertThat(entry(ids.get(2))).isEqualTo(InsurancePolicyIndex.entry("POL-1002")).startsWith("k2.");
        assertThat(usage().isCurrent()).isTrue();
        assertThat(new IdentifierIndexUsageScanner(jdbc, new KeyRings(null)).scan("k2").keyIds())
            .as("the old key can be retired").containsExactly("k2");
    }

    @Test
    @DisplayName("a number changed by something that does not index is reported out of date and indexed again")
    void aRowOutOfDateIsIndexedAgain() {
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.single());
        List<UUID> ids = coverages(2);
        jdbc.update("UPDATE " + TABLE + " SET policy_number = 'NEW-77' WHERE id = ?", ids.get(0));
        assertThat(usage().outOfDate()).isEqualTo(1);

        IdentifierIndexReport report = service().run(1_000, null);

        assertThat(insurances(report).examined()).isEqualTo(1);
        assertThat(entry(ids.get(0))).isEqualTo(InsurancePolicyIndex.entry("NEW-77"));
        assertThat(usage().outOfDate()).isZero();
    }

    @Test
    @DisplayName("a number stored encrypted is indexed from what it reads as; one that cannot be read is left alone")
    void encryptedNumbersAreIndexedFromTheirValue() {
        IdentifierEncryptionSwitch.setForTesting(true);
        UUID id = coverage("Pol-123/A");
        UUID damaged = coverage("POL-9");
        jdbc.update("UPDATE " + TABLE + " SET policy_number = ? WHERE id = ?", DAMAGED, damaged);
        assertThat(jdbc.queryForObject("SELECT policy_number FROM " + TABLE + " WHERE id = ?", String.class, id))
            .startsWith("gcm");
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.single());

        IdentifierIndexReport report = service().run(1_000, null);

        assertThat(report.outcome()).as("a row could not be read").isEqualTo(IdentifierIndexReport.Outcome.INCOMPLETE);
        assertThat(insurances(report).indexed()).isEqualTo(1);
        assertThat(insurances(report).unreadable()).isEqualTo(1);
        assertThat(entry(id)).isEqualTo(InsurancePolicyIndex.entry("POL123A"));
        assertThat(entry(damaged)).isNull();
        assertThat(report.toString()).doesNotContain("Pol-123").doesNotContain(entry(id));
        assertThat(usage().notIndexed()).as("the unreadable row is the run's to report").isZero();
    }

    @Test
    @DisplayName("a run stops at its row limit and says so; the next runs continue, with no cursor")
    void boundedAndResumable() {
        List<UUID> ids = coverages(5);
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

    @Test
    @DisplayName("cut short on rows it cannot read with nothing indexed, a run reports INCOMPLETE, not PARTIAL")
    void cutShortWithNoProgressIsIncomplete() {
        List<UUID> ids = coverages(3);
        for (UUID id : ids) {
            jdbc.update("UPDATE " + TABLE + " SET policy_number = ? WHERE id = ?", DAMAGED, id);
        }
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.single());

        IdentifierIndexReport report = service(jdbc, 2).run(1_000, null);

        assertThat(report.outcome()).isEqualTo(IdentifierIndexReport.Outcome.INCOMPLETE);
        assertThat(report.moreRemaining()).isTrue();
        assertThat(report.unreadable()).isEqualTo(2);
        assertThat(report.indexed() + report.changedMeanwhile()).isZero();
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
                    jdbc.update("UPDATE " + TABLE + " SET policy_number = 'AUTRE-1' WHERE id = ?", victim);
                }
                return rows;
            }
        };
    }

    @Test
    @DisplayName("a row written during the run keeps no entry of the number it no longer holds; the next run indexes it")
    void aConcurrentWriteWins() {
        List<UUID> ids = coverages(2);
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.single());

        IdentifierIndexReport report = service(withAWriteInBetween(ids.get(0)),
            IdentifierIndexRebuildService.HARD_MAX_ROWS).run(1_000, null);

        assertThat(insurances(report).changedMeanwhile()).isEqualTo(1);
        assertThat(insurances(report).indexed()).isEqualTo(1);
        assertThat(entry(ids.get(0))).as("never the entry of the number that was read").isNull();

        service().run(1_000, null);
        assertThat(entry(ids.get(0))).isEqualTo(InsurancePolicyIndex.entry("AUTRE-1"));
    }

    /** A template whose statements on the coverage rows fail: the read when {@code onRead}, else the write. */
    private JdbcTemplate failingOnCoverageRows(boolean onRead) {
        return new JdbcTemplate(dataSource) {
            @Override
            public <T> List<T> query(String sql, RowMapper<T> rowMapper, Object... args) {
                if (onRead && sql.contains("FROM " + TABLE)) {
                    throw new org.springframework.dao.QueryTimeoutException("made-up failure");
                }
                return super.query(sql, rowMapper, args);
            }

            @Override
            public int update(String sql, Object... args) {
                if (!onRead && sql.startsWith("UPDATE " + TABLE)) {
                    throw new org.springframework.dao.QueryTimeoutException("made-up failure");
                }
                return super.update(sql, args);
            }
        };
    }

    @Test
    @DisplayName("a row whose write fails is counted and left as it was; the run reports INCOMPLETE")
    void aFailedWriteIsCounted() {
        List<UUID> ids = coverages(2);
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.single());

        IdentifierIndexReport report = service(failingOnCoverageRows(false),
            IdentifierIndexRebuildService.HARD_MAX_ROWS).run(1_000, null);

        assertThat(report.outcome()).isEqualTo(IdentifierIndexReport.Outcome.INCOMPLETE);
        assertThat(insurances(report).failed()).isEqualTo(2);
        assertThat(insurances(report).indexed()).isZero();
        assertThat(insurances(report).stopped()).isFalse();
        assertThat(ids).isNotEmpty().allSatisfy(id -> assertThat(entry(id)).isNull());
    }

    @Test
    @DisplayName("a pass that stops on an error is listed as stopped, and the run reports INCOMPLETE")
    void aPassThatStopsIsReported() {
        coverages(2);
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.single());

        IdentifierIndexReport report = service(failingOnCoverageRows(true),
            IdentifierIndexRebuildService.HARD_MAX_ROWS).run(1_000, null);

        assertThat(report.outcome()).isEqualTo(IdentifierIndexReport.Outcome.INCOMPLETE);
        assertThat(insurances(report).stopped()).isTrue();
        assertThat(report.indexed()).isZero();
    }

    @Test
    @DisplayName("a field-key rotation covers the eleven insurance identifier columns, and never the index entry")
    void theFieldKeyRotationCoversTheInsuranceColumns() {
        List<String> columns = new EncryptedColumnRegistry(em.getEntityManager().getEntityManagerFactory())
            .columns().stream().map(EncryptedColumn::label).toList();

        assertThat(columns).contains(
            "clinical.patient_insurances.policy_number", "clinical.patient_insurances.group_number",
            "clinical.patient_insurances.subscriber_name", "clinical.patient_guarantors.full_name",
            "clinical.patient_guarantors.phone", "clinical.patient_guarantors.email",
            "clinical.patient_guarantors.address", "billing.insurer_claim_lines.patient_mrn",
            "billing.insurer_claim_lines.policy_number", "clinical.eligibility_checks.member_id",
            "clinical.eligibility_checks.payer_response_text")
            .noneMatch(column -> column.endsWith("_bidx"));
    }

    @Test
    @DisplayName("with no index key the run does nothing and the table is counted as not indexed")
    void noIndexKey() {
        coverages(2);

        assertThat(service().run(1_000, null).outcome()).isEqualTo(IdentifierIndexReport.Outcome.NOT_CONFIGURED);
        IdentifierIndexUsage usage = usage();
        assertThat(usage.rows()).isEqualTo(2);
        assertThat(usage.notIndexed()).isEqualTo(2);
        assertThat(usage.onActiveKey() + usage.onAnotherKey() + usage.outOfDate()).isZero();
    }
}

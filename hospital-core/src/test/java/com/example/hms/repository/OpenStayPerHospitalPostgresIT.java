package com.example.hms.repository;

import com.example.hms.service.support.OpenStayRule;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DuplicateKeyException;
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

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Re-test of QA R117-I-01: the hospital that receives a woman transferred in labour could still not admit her. The
 * service check let the admission through and PostgreSQL refused the insert: V209's partial unique index allowed one
 * open stay per patient across ALL hospitals. A partial index is a property of the database, which the H2 suite
 * never builds, so the rule is shown here on PostgreSQL with the real changelog:
 * <ul>
 *   <li>the database refuses a second open stay at the SAME hospital, and no longer one at another (V771);</li>
 *   <li>the cross-hospital rule is {@link OpenStayRule}'s, and its patient row lock makes two admissions of one
 *       patient run one after the other, at one hospital or at two, so the second gets the plain refusal;</li>
 *   <li>V771 on existing data: nothing deleted, the index skipped while one hospital holds two open stays.</li>
 * </ul>
 */
@Testcontainers
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@org.springframework.context.annotation.Import(com.example.hms.security.EncryptionKeyHolder.class)
@org.junit.jupiter.api.Timeout(240)
@DisplayName("One open stay per patient per hospital; another hospital's stay is the service's rule, under the patient lock")
class OpenStayPerHospitalPostgresIT {

    private static final String OLD_INDEX = "ux_admissions_one_open_per_patient";
    private static final String NEW_INDEX = "ux_admissions_one_open_per_patient_hospital";
    private static final String MIGRATION = "db/migration/V771__one_open_admission_per_patient_per_hospital.sql";

    @Container
    @SuppressWarnings("resource")
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
        .withDatabaseName("hms_open_stay")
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

    @Autowired private AdmissionRepository admissions;
    @Autowired private PatientRepository patients;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactions;

    private TransactionTemplate tx;
    private UUID patient;
    private final UUID sending = UUID.randomUUID();
    private final UUID receiving = UUID.randomUUID();
    private final UUID third = UUID.randomUUID();

    @BeforeEach
    void aPatient() {
        tx = new TransactionTemplate(transactions);
        tx.executeWithoutResult(status -> {
            withoutForeignKeys();
            jdbc.execute("DELETE FROM clinical.labor_episodes");
            jdbc.execute("DELETE FROM public.admissions");
        });
        patient = UUID.randomUUID();
        insert("clinical", "patients", Map.of("id", patient));
    }

    // ── the database rule ───────────────────────────────────────────────────

    @Test
    @DisplayName("the changelog leaves the per-hospital index and not the per-patient one")
    void theChangelogReplacesTheIndex() {
        assertThat(indexDefinition(OLD_INDEX)).isEmpty();
        assertThat(indexDefinition(NEW_INDEX)).hasValueSatisfying(definition -> assertThat(definition)
            .contains("UNIQUE").contains("(patient_id, hospital_id)")
            .contains("PENDING").contains("ACTIVE").contains("ON_LEAVE").contains("AWAITING_DISCHARGE"));
    }

    @Test
    @DisplayName("a second open stay is stored at another hospital and refused at the same one, whatever its open status")
    void theDatabaseRefusesOnlyTheSameHospital() {
        stay(sending, "ACTIVE");
        stay(receiving, "ACTIVE");

        for (String open : List.of("PENDING", "ACTIVE", "ON_LEAVE", "AWAITING_DISCHARGE")) {
            assertThatThrownBy(() -> stay(sending, open)).as(open).isInstanceOf(DuplicateKeyException.class);
        }
        stay(sending, "DISCHARGED");
        stay(sending, "CANCELLED");
        assertThat(openStays()).isEqualTo(2);
    }

    // ── the service rule on the real database ───────────────────────────────

    @Test
    @DisplayName("R117-I-01: with the sending hospital's stay open, the receiving hospital admits her; a third does not")
    void theReceivingHospitalAdmitsTheWomanTransferredInLabour() {
        stay(sending, "ACTIVE");
        assertThat(admit(receiving)).as("before the transfer").contains(OpenStayRule.Refusal.OPEN_ELSEWHERE);

        UUID left = episode(sending, "TRANSFERRED_OUT", receiving, null);
        episode(receiving, "ACTIVE", null, left);

        assertThat(admit(third)).as("a hospital that received nothing").contains(OpenStayRule.Refusal.OPEN_ELSEWHERE);
        assertThat(admit(sending)).as("the sending hospital, which has its own to close").contains(OpenStayRule.Refusal.OPEN_HERE);
        assertThat(admit(receiving)).as("the receiving hospital").isEmpty();
        assertThat(openStays()).as("the sending hospital's stay and the receiving hospital's").isEqualTo(2);
        assertThat(admit(receiving)).as("admitted there once").contains(OpenStayRule.Refusal.OPEN_HERE);
    }

    @Test
    @DisplayName("transferred on to a third hospital, she is admitted there with the first two stays open")
    void theSecondReceivingHospitalAdmitsToo() {
        stay(sending, "ACTIVE");
        UUID first = episode(sending, "TRANSFERRED_OUT", receiving, null);
        UUID second = episode(receiving, "ACTIVE", null, first);
        assertThat(admit(receiving)).isEmpty();
        assertThat(admit(third)).as("before the second transfer").contains(OpenStayRule.Refusal.OPEN_ELSEWHERE);

        tx.executeWithoutResult(status -> {
            withoutForeignKeys();
            jdbc.update("UPDATE clinical.labor_episodes SET status = 'TRANSFERRED_OUT', transferred_at = now(), "
                + "transfer_hospital_id = ? WHERE id = ?", third, second);
        });
        episode(third, "ACTIVE", null, second);

        assertThat(admit(third)).as("the hospital she was handed on to").isEmpty();
        assertThat(admit(UUID.randomUUID())).as("a fourth, which received nothing").contains(OpenStayRule.Refusal.OPEN_ELSEWHERE);
        assertThat(openStays()).isEqualTo(3);
    }

    @Test
    @DisplayName("two admissions at one hospital, sent together: one is stored, the other reads it and is refused plainly")
    void twoAdmissionsAtOneHospital() throws Exception {
        List<Optional<OpenStayRule.Refusal>> answers = together(sending, sending);

        assertThat(answers.get(0)).as("the first").isEmpty();
        assertThat(answers.get(1)).as("the second waited, then read the first one's stay").contains(OpenStayRule.Refusal.OPEN_HERE);
        assertThat(openStays()).isOne();
    }

    @Test
    @DisplayName("two admissions at two hospitals without a transfer, sent together: one is stored, the other is refused")
    void twoAdmissionsAtTwoHospitals() throws Exception {
        List<Optional<OpenStayRule.Refusal>> answers = together(sending, receiving);

        assertThat(answers.get(0)).as("the first").isEmpty();
        assertThat(answers.get(1)).as("the database would store it: only the lock stops it").contains(OpenStayRule.Refusal.OPEN_ELSEWHERE);
        assertThat(openStays()).isOne();
    }

    // ── where the labour is now (review of #1800) ───────────────────────────

    @org.junit.jupiter.params.ParameterizedTest(name = "{0}")
    @org.junit.jupiter.params.provider.MethodSource("com.example.hms.repository.LabourChainTable#cases")
    @DisplayName("the chain table on PostgreSQL: the hospital that holds the labour admits, the one she left is told")
    void whereTheLabourIsNowDecidesBothAnswers(LabourChainTable.Case scenario) {
        LabourChainTable.World world = new LabourChainTable.World() {
            @Override
            public UUID hospital(String name) {
                return UUID.randomUUID();
            }

            @Override
            public void stay(UUID hospital, java.time.LocalDateTime admittedAt) {
                OpenStayPerHospitalPostgresIT.this.stay(hospital, "ACTIVE", admittedAt);
            }

            @Override
            public UUID episode(UUID hospital, com.example.hms.enums.LaborStatus status, java.time.LocalDateTime admittedAt,
                                java.time.LocalDateTime leftAt, UUID handedTo, UUID continues) {
                UUID id = UUID.randomUUID();
                Map<String, Object> values = new LinkedHashMap<>();
                values.put("id", id);
                values.put("patient_id", patient);
                values.put("hospital_id", hospital);
                values.put("status", status.name());
                values.put("admitted_at", java.sql.Timestamp.valueOf(admittedAt));
                if (leftAt != null) {
                    values.put("transferred_at", java.sql.Timestamp.valueOf(leftAt));
                    values.put("transfer_hospital_id", handedTo);
                }
                if (continues != null) {
                    values.put("transferred_from_episode_id", continues);
                }
                insert("clinical", "labor_episodes", values);
                return id;
            }
        };
        LabourChainTable.check(scenario, world, admissions, patient);
    }

    @Test
    @DisplayName("A→B→C→D on PostgreSQL, under the lock: D's admission is stored, B's and C's are refused and store nothing")
    void onlyTheEndOfTheChainStoresAStay() {
        UUID fourth = UUID.randomUUID();
        stay(sending, "ACTIVE");
        UUID a = episode(sending, "TRANSFERRED_OUT", receiving, null);
        UUID b = episode(receiving, "TRANSFERRED_OUT", third, a);
        UUID c = episode(third, "TRANSFERRED_OUT", fourth, b);
        episode(fourth, "ACTIVE", null, c);

        assertThat(admit(receiving)).contains(OpenStayRule.Refusal.OPEN_ELSEWHERE);
        assertThat(admit(third)).contains(OpenStayRule.Refusal.OPEN_ELSEWHERE);
        assertThat(openStays()).isOne();
        assertThat(admit(fourth)).isEmpty();
        assertThat(openStays()).isEqualTo(2);
    }

    // ── V771 on existing data ───────────────────────────────────────────────

    @Test
    @DisplayName("V771 on a database with V209's index: two hospitals' open stays kept, old index dropped, new one created")
    void migrationOverTheOldIndex() {
        jdbc.execute("DROP INDEX public." + NEW_INDEX);
        stay(sending, "ACTIVE");
        jdbc.execute("CREATE UNIQUE INDEX " + OLD_INDEX + " ON public.admissions (patient_id) "
            + "WHERE status IN ('PENDING', 'ACTIVE', 'ON_LEAVE', 'AWAITING_DISCHARGE')");
        assertThatThrownBy(() -> stay(receiving, "ACTIVE")).as("what the re-test met").isInstanceOf(DuplicateKeyException.class);

        runMigration();
        runMigration();

        assertThat(indexDefinition(OLD_INDEX)).isEmpty();
        assertThat(indexDefinition(NEW_INDEX)).isPresent();
        stay(receiving, "ACTIVE");
        assertThat(openStays()).isEqualTo(2);
    }

    @Test
    @DisplayName("V771 where V209 had skipped its index: stays at two hospitals do not stop it, two at one hospital do, and no row is touched")
    void migrationOverExistingDuplicates() {
        jdbc.execute("DROP INDEX public." + NEW_INDEX);
        try {
            stay(sending, "ACTIVE");
            stay(receiving, "ACTIVE");
            runMigration();
            assertThat(indexDefinition(NEW_INDEX)).as("one open stay at each of two hospitals").isPresent();

            jdbc.execute("DROP INDEX public." + NEW_INDEX);
            UUID duplicate = stay(sending, "ON_LEAVE");
            runMigration();
            assertThat(indexDefinition(NEW_INDEX)).as("two open stays at one hospital: skipped, left to a person").isEmpty();
            assertThat(openStays()).as("nothing deleted or closed").isEqualTo(3);

            jdbc.update("UPDATE public.admissions SET status = 'CANCELLED' WHERE id = ?", duplicate);
            runMigration();
            assertThat(indexDefinition(NEW_INDEX)).as("once a person closed one").isPresent();
        } finally {
            jdbc.execute("DELETE FROM public.admissions");
            runMigration();
        }
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    /** What an admission does: the rule under the patient lock, then the stay, in one transaction. */
    private Optional<OpenStayRule.Refusal> admit(UUID hospital) {
        return tx.execute(status -> {
            Optional<OpenStayRule.Refusal> refusal = OpenStayRule.refusalUnderPatientLock(patients, admissions, patient, hospital);
            if (refusal.isEmpty()) {
                stay(hospital, "ACTIVE");
            }
            return refusal;
        });
    }

    /**
     * Two admissions of the patient at once. The first holds its transaction open until PostgreSQL reports the
     * second as waiting for a lock, so the second has really asked before the first stores its stay.
     */
    private List<Optional<OpenStayRule.Refusal>> together(UUID firstHospital, UUID secondHospital) throws Exception {
        CountDownLatch firstHasChecked = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Optional<OpenStayRule.Refusal>> first = pool.submit(() -> tx.execute(status -> {
                Optional<OpenStayRule.Refusal> refusal = OpenStayRule.refusalUnderPatientLock(patients, admissions, patient, firstHospital);
                firstHasChecked.countDown();
                org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(30))
                    .until(() -> waitingForALock() > 0);
                if (refusal.isEmpty()) {
                    stay(firstHospital, "ACTIVE");
                }
                return refusal;
            }));
            Future<Optional<OpenStayRule.Refusal>> second = pool.submit(() -> {
                if (!firstHasChecked.await(60, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("the first admission never checked");
                }
                return admit(secondHospital);
            });
            return List.of(first.get(90, TimeUnit.SECONDS), second.get(90, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
    }

    /** Sessions waiting for a lock somebody else holds, as PostgreSQL itself reports them. */
    private int waitingForALock() {
        Integer waiting = jdbc.queryForObject("SELECT count(*) FROM pg_locks WHERE NOT granted", Integer.class);
        return waiting == null ? 0 : waiting;
    }

    private UUID stay(UUID hospital, String status) {
        return stay(hospital, status, java.time.LocalDateTime.now().minusHours(6));
    }

    private UUID stay(UUID hospital, String status, java.time.LocalDateTime admittedAt) {
        UUID id = UUID.randomUUID();
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("id", id);
        values.put("patient_id", patient);
        values.put("hospital_id", hospital);
        values.put("status", status);
        values.put("admission_type", "LABOR_DELIVERY");
        values.put("acuity_level", "LEVEL_1_MINIMAL");
        values.put("admission_date_time", java.sql.Timestamp.valueOf(admittedAt));
        insert("public", "admissions", values);
        return id;
    }

    private UUID episode(UUID hospital, String status, UUID handedTo, UUID receivedFrom) {
        UUID id = UUID.randomUUID();
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("id", id);
        values.put("patient_id", patient);
        values.put("hospital_id", hospital);
        values.put("status", status);
        values.put("admitted_at", java.sql.Timestamp.valueOf(java.time.LocalDateTime.now().minusHours(receivedFrom == null ? 5 : 0)));
        if (handedTo != null) {
            values.put("transfer_hospital_id", handedTo);
            values.put("transferred_at", java.sql.Timestamp.valueOf(java.time.LocalDateTime.now().minusMinutes(1)));
        }
        if (receivedFrom != null) {
            values.put("transferred_from_episode_id", receivedFrom);
        }
        insert("clinical", "labor_episodes", values);
        return id;
    }

    /**
     * A row with the given values; every other required column gets filler. Foreign keys are off for the
     * statement's transaction: the hospitals, staff and users these rows name are not what is under test.
     */
    private void insert(String schema, String table, Map<String, Object> given) {
        List<String> columns = new ArrayList<>(given.keySet());
        List<String> marks = new ArrayList<>(java.util.Collections.nCopies(given.size(), "?"));
        List<Object> args = new ArrayList<>(given.values());
        List<Map<String, Object>> required = jdbc.queryForList("""
            SELECT column_name, data_type FROM information_schema.columns
             WHERE table_schema = ? AND table_name = ? AND is_nullable = 'NO' AND column_default IS NULL
            """, schema, table);
        for (Map<String, Object> column : required) {
            String name = String.valueOf(column.get("column_name"));
            String type = String.valueOf(column.get("data_type"));
            if (given.containsKey(name)) {
                continue;
            }
            columns.add(name);
            if (type.equals("uuid")) {
                marks.add("'" + UUID.randomUUID() + "'");
            } else if (type.startsWith("timestamp") || type.equals("date")) {
                marks.add("now()");
            } else if (type.equals("boolean")) {
                marks.add("false");
            } else if (type.startsWith("character") || type.equals("text")) {
                marks.add("'x" + UUID.randomUUID().toString().substring(0, 8) + "'");
            } else {
                marks.add("0");
            }
        }
        String sql = "INSERT INTO " + schema + "." + table + " (" + String.join(", ", columns) + ") VALUES ("
            + String.join(", ", marks) + ")";
        tx.executeWithoutResult(status -> {
            withoutForeignKeys();
            jdbc.update(sql, args.toArray());
        });
    }

    /** For the current transaction only. */
    private void withoutForeignKeys() {
        jdbc.execute("SET LOCAL session_replication_role = replica");
    }

    private int openStays() {
        Integer open = jdbc.queryForObject("SELECT count(*) FROM public.admissions WHERE patient_id = ? "
            + "AND status IN ('PENDING', 'ACTIVE', 'ON_LEAVE', 'AWAITING_DISCHARGE')", Integer.class, patient);
        return open == null ? 0 : open;
    }

    private Optional<String> indexDefinition(String name) {
        return jdbc.queryForList("SELECT indexdef FROM pg_indexes WHERE schemaname = 'public' AND indexname = ?",
            String.class, name).stream().findFirst();
    }

    /** The migration file itself, as one statement, the way its changeSet runs it (splitStatements="false"). */
    private void runMigration() {
        try {
            jdbc.execute(new ClassPathResource(MIGRATION).getContentAsString(StandardCharsets.UTF_8));
        } catch (java.io.IOException unreadable) {
            throw new IllegalStateException(unreadable);
        }
    }
}

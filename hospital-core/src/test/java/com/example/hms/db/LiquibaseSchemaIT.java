package com.example.hms.db;

import liquibase.Liquibase;
import liquibase.Scope;
import liquibase.changelog.FastCheckService;
import liquibase.database.Database;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.awaitility.Awaitility.await;

/**
 * Runs the full Liquibase changelog against a real PostgreSQL instance.
 *
 * <p>Why this exists: the standard {@code @SpringBootTest} suite uses H2 with
 * {@code spring.liquibase.enabled=false} (see TestPostgresConfig), so PG-specific
 * SQL — PL/pgSQL DO blocks, dollar quoting, partial indexes, the
 * {@code splitStatements} XML attribute — never executes during CI. V63 shipped
 * with two latent bugs (chopped DO block on internal {@code ;}; missing
 * {@code seed RECORD} declaration) that only surfaced on the dev deploy. This
 * test closes that gap by applying every changeSet against a freshly-spun
 * {@code postgres:16-alpine} container.
 */
@Testcontainers
class LiquibaseSchemaIT {

    @Container
    @SuppressWarnings("resource")
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
        .withDatabaseName("hms_test")
        .withUsername("hms_test_user")
        .withPassword("hms_test_pass");

    private static final String CHANGELOG = "db/migration/changelog.xml";

    @BeforeAll
    static void verifyContainerRunning() {
        assertThat(POSTGRES.isRunning()).isTrue();
    }

    @Test
    void migrationsApplyCleanly() {
        assertThatCode(() -> runLiquibaseUpdate()).doesNotThrowAnyException();
    }

    @Test
    void migrationsAreIdempotent() throws Exception {
        runLiquibaseUpdate();
        // Second invocation must be a no-op: every changeSet is recorded in
        // databasechangelog and skipped. If any sqlFile is missing
        // runOnChange="false" or the checksum drifts, this fails.
        assertThatCode(() -> runLiquibaseUpdate()).doesNotThrowAnyException();
    }

    @Test
    void keySchemaObjectsExist() throws Exception {
        runLiquibaseUpdate();

        try (Connection conn = newConnection(); Statement stmt = conn.createStatement()) {
            assertSchemaExists(stmt, "clinical");
            assertSchemaExists(stmt, "lab");

            // V61: SYSTEM-actor support on lab_results
            assertColumnExists(stmt, "lab", "lab_results", "actor_type");
            assertColumnExists(stmt, "lab", "lab_results", "actor_label");

            // V62: MLLP allowed-senders allowlist
            assertTableExists(stmt, "platform", "mllp_allowed_senders");

            // V63: CDS rule-engine reference data + seeded interactions
            assertTableExists(stmt, "clinical", "drug_interactions");
            assertColumnExists(stmt, "clinical", "medication_catalog_items",
                "pediatric_max_dose_mg_per_kg");
            // V120 widened this from V63's 12-pair seed. A checker with almost
            // nothing to check against is worse than none, because green reads
            // as "no interaction" when it means "not in our twelve rows".
            // Asserted as a floor, not an equality: the admin API can add more.
            assertSeedRowsPresent(stmt, "clinical", "drug_interactions", 25);

            // V68: DHIS2 ADX export integration tables
            assertSchemaExists(stmt, "integration");
            assertTableExists(stmt, "integration", "dhis2_facility_config");
            assertTableExists(stmt, "integration", "dhis2_dataelement_mapping");
            assertTableExists(stmt, "integration", "dhis2_export_run");
            assertTableExists(stmt, "integration", "dhis2_export_outbox");
            assertColumnExists(stmt, "hospital", "hospitals", "dhis2_org_unit_uid");

            // V71: referral state-machine audit trail
            final String publicSchema = "public";
            final String referralEventsTable = "referral_events";
            assertTableExists(stmt, publicSchema, referralEventsTable);
            assertColumnExists(stmt, publicSchema, referralEventsTable, "actor_label");
            assertColumnExists(stmt, publicSchema, referralEventsTable, "from_status");
            assertColumnExists(stmt, publicSchema, referralEventsTable, "to_status");

            // V72: optimistic-lock @Version on general_referrals
            assertColumnExists(stmt, publicSchema, "general_referrals", "version");

            // V121: slot inventory. Entity-mapped columns are now covered
            // wholesale by EntitySchemaValidationIT (ddl-auto=validate over
            // the Liquibase-built schema); keep this test for schemas, seed
            // rows and objects no entity maps.
            assertTableExists(stmt, "clinical", "visit_types");
            assertTableExists(stmt, "clinical", "session_templates");
            assertTableExists(stmt, "clinical", "appointment_slots");
            assertColumnExists(stmt, "clinical", "appointment_slots", "held_until");
            assertColumnExists(stmt, "clinical", "session_templates", "capacity_per_slot");

            // V124: microbiology — culture report, isolates, susceptibilities
            assertTableExists(stmt, "lab", "micro_culture_results");
            assertTableExists(stmt, "lab", "micro_isolates");
            assertTableExists(stmt, "lab", "micro_susceptibilities");
            assertColumnExists(stmt, "lab", "micro_culture_results", "growth_result");
            assertColumnExists(stmt, "lab", "micro_susceptibilities", "interpretation");

            // V125: encounter-note sign/co-sign ceremony columns
            assertColumnExists(stmt, "clinical", "encounter_notes", "signature_value");
            assertColumnExists(stmt, "clinical", "encounter_notes", "requires_cosign");
            assertColumnExists(stmt, "clinical", "encounter_notes", "cosigned_by_staff_id");

            // V126: registration extras — photo columns, consent-to-treat, guarantors
            assertColumnExists(stmt, "clinical", "patients", "photo_file_path");
            assertTableExists(stmt, "clinical", "patient_treatment_consents");
            assertTableExists(stmt, "clinical", "patient_guarantors");
            assertColumnExists(stmt, "clinical", "patient_treatment_consents", "signature_hash");

            // V127: downtime read-only singleton (seeded so reads never return empty)
            assertTableExists(stmt, "platform", "platform_downtime_state");
            assertSeedRowsPresent(stmt, "platform", "platform_downtime_state", 1);

            // V128: recall lists + waitlist offers + slot booking
            assertTableExists(stmt, "scheduling", "patient_recalls");
            assertColumnExists(stmt, "scheduling", "appointment_waitlist", "offered_slot_id");
            assertColumnExists(stmt, "clinical", "appointment_slots", "version");

            // V129: persistent FHIR bulk-export jobs
            assertTableExists(stmt, "platform", "fhir_bulk_export_jobs");
            assertTableExists(stmt, "platform", "fhir_bulk_export_files");

            // V130: NEWS2 capture columns + scheduled-report tables
            assertColumnExists(stmt, "clinical", "patient_vital_signs", "on_oxygen");
            assertColumnExists(stmt, "clinical", "patient_vital_signs", "consciousness_level");
            assertTableExists(stmt, "platform", "report_definitions");
            assertTableExists(stmt, "platform", "report_runs");

            // V131: multi-OBX ORU ingestion — per-observation discriminator +
            // the analyte metadata columns the parser used to drop
            assertColumnExists(stmt, "lab", "lab_results", "source_observation_set_id");
            assertColumnExists(stmt, "lab", "lab_results", "test_code");
            assertColumnExists(stmt, "lab", "lab_results", "reference_range");
        }
    }

    /**
     * V131 redefines the V98 dedup index to include the OBX set id —
     * without the discriminator every OBX of one message shares the
     * (app, facility, MSH-10) triple and the second row of every panel
     * would be rejected. The index must exist, be unique, and cover the
     * set-id expression.
     */
    @Test
    void v131DedupIndexIncludesObservationSetId() throws Exception {
        runLiquibaseUpdate();

        try (Connection conn = newConnection(); Statement stmt = conn.createStatement()) {
            try (ResultSet rs = stmt.executeQuery(
                "SELECT pg_get_indexdef(i.indexrelid) AS def, i.indisunique "
                    + "FROM pg_index i "
                    + "JOIN pg_class c ON c.oid = i.indexrelid "
                    + "JOIN pg_namespace n ON n.oid = c.relnamespace "
                    + "WHERE c.relname = 'uk_lab_result_source_message' "
                    + "  AND n.nspname = 'lab'")) {

                assertThat(rs.next())
                    .as("uk_lab_result_source_message must exist on lab.lab_results")
                    .isTrue();
                assertThat(rs.getBoolean("indisunique"))
                    .as("dedup index must be UNIQUE")
                    .isTrue();
                assertThat(rs.getString("def"))
                    .as("index must include the V131 per-OBX discriminator")
                    .contains("source_observation_set_id");
            }
        }
    }

    /**
     * V115: the registrations table finally has the foreign key its JPA mapping
     * has always named.
     *
     * <p>A registration pointing at a deleted patient returned 500 for the entire
     * Hospital Registrations desk, because
     * {@code PatientHospitalRegistration.patient} is {@code optional = false} and
     * Hibernate therefore treats a missing target as an error rather than a null.
     * Nothing had ever stopped that row being written: V1 came from Hibernate's
     * SchemaExport, which emits no foreign keys at all.
     *
     * <p>Asserted here rather than in the H2 suite because H2 creates the
     * constraint itself from the {@code @JoinColumn} — which is exactly why the
     * gap survived so long. Only a real PostgreSQL run distinguishes "the ORM
     * declares it" from "the database enforces it".
     */
    @Test
    void v115RegistrationPatientForeignKeyExistsAndCascades() throws Exception {
        runLiquibaseUpdate();

        try (Connection conn = newConnection(); Statement stmt = conn.createStatement()) {
            try (ResultSet rs = stmt.executeQuery(
                "SELECT c.confdeltype, c.convalidated "
                    + "FROM pg_constraint c "
                    + "JOIN pg_class t ON t.oid = c.conrelid "
                    + "JOIN pg_namespace n ON n.oid = t.relnamespace "
                    + "WHERE c.conname = 'fk_phr_patient' "
                    + "  AND n.nspname = 'clinical' "
                    + "  AND t.relname = 'patient_hospital_registrations'")) {

                assertThat(rs.next())
                    .as("fk_phr_patient must exist on clinical.patient_hospital_registrations")
                    .isTrue();

                // 'c' = ON DELETE CASCADE. This mirrors the orphanRemoval already on
                // Patient.hospitalRegistrations, so it changes no ORM behaviour — and
                // unlike RESTRICT it can never block a delete, so deploying it cannot
                // wedge an existing flow.
                assertThat(rs.getString("confdeltype"))
                    .as("must be ON DELETE CASCADE — RESTRICT could block a delete path in production")
                    .isEqualTo("c");

                // NOT VALID: existing orphans are left for reconciliation rather than
                // failing the deploy. New rows are still checked.
                assertThat(rs.getBoolean("convalidated"))
                    .as("must be NOT VALID so a surviving orphan cannot fail the deploy")
                    .isFalse();
            }
        }
    }

    /**
     * The constraint has to actually reject a new orphan — being present but
     * unenforced would reproduce the original bug with extra steps. NOT VALID
     * skips only the check of pre-existing rows; INSERTs are still checked.
     */
    @Test
    void v115RejectsANewlyInsertedOrphanedRegistration() throws Exception {
        runLiquibaseUpdate();

        try (Connection conn = newConnection(); Statement stmt = conn.createStatement()) {
            stmt.executeUpdate("INSERT INTO hospital.hospitals "
                + "(id, name, code, active, created_at, updated_at) "
                + "VALUES ('a0000000-0000-0000-0000-000000000115', "
                + "'IT-Hospital-115', 'IT-FK115', TRUE, NOW(), NOW())");

            assertThatCode(() -> stmt.executeUpdate("INSERT INTO clinical.patient_hospital_registrations "
                + "(id, mrn, patient_id, hospital_id, registration_date, is_active, "
                + " stay_status, created_at, updated_at) "
                + "VALUES ('b0000000-0000-0000-0000-000000000115', 'mrn-FK115', "
                + "'00000000-0000-0000-0000-0000000000ff', "
                + "'a0000000-0000-0000-0000-000000000115', CURRENT_DATE, TRUE, "
                + "'ADMITTED', NOW(), NOW())"))
                .as("a registration referencing a non-existent patient must now be rejected")
                .hasMessageContaining("fk_phr_patient");
        }
    }

    /**
     * V156: every one of the ten patient foreign keys has to exist, block the
     * delete, and stay NOT VALID.
     *
     * <p>The delete behaviour is the whole point. {@code confdeltype = 'a'} is
     * NO ACTION, which refuses to remove a patient that still has clinical
     * rows. Anything else would reproduce the original bug: CASCADE would
     * silently destroy the chart, and SET NULL would keep the PHI while
     * detaching the identity — exactly the orphaned consultations the dev log
     * showed on 2026-09-07.
     */
    @Test
    void v156PatientForeignKeysBlockTheDeleteAndAreNotValid() throws Exception {
        runLiquibaseUpdate();

        record Fk(String schema, String table, String name) {}
        List<Fk> expected = List.of(
            new Fk("clinical", "consultations", "fk_consultations_patient"),
            new Fk("public", "admissions", "fk_admissions_patient"),
            new Fk("clinical", "encounters", "fk_encounters_patient"),
            new Fk("clinical", "prescriptions", "fk_prescriptions_patient"),
            new Fk("clinical", "patient_vital_signs", "fk_patient_vital_signs_patient"),
            new Fk("clinical", "patient_allergies", "fk_patient_allergies_patient"),
            new Fk("clinical", "patient_problems", "fk_patient_problems_patient"),
            new Fk("clinical", "imaging_orders", "fk_imaging_orders_patient"),
            new Fk("clinical", "appointments", "fk_appointments_patient"),
            new Fk("lab", "lab_orders", "fk_lab_orders_patient"));

        try (Connection conn = newConnection(); Statement stmt = conn.createStatement()) {
            for (Fk fk : expected) {
                try (ResultSet rs = stmt.executeQuery(
                    "SELECT c.confdeltype, c.convalidated "
                        + "FROM pg_constraint c "
                        + "JOIN pg_class t ON t.oid = c.conrelid "
                        + "JOIN pg_namespace n ON n.oid = t.relnamespace "
                        + "WHERE c.conname = '" + fk.name() + "' "
                        + "  AND n.nspname = '" + fk.schema() + "' "
                        + "  AND t.relname = '" + fk.table() + "'")) {

                    assertThat(rs.next())
                        .as("%s must exist on %s.%s", fk.name(), fk.schema(), fk.table())
                        .isTrue();
                    assertThat(rs.getString("confdeltype"))
                        .as("%s must be NO ACTION so deleting the patient cannot orphan or "
                            + "destroy the chart", fk.name())
                        .isEqualTo("a");
                    assertThat(rs.getBoolean("convalidated"))
                        .as("%s must be NOT VALID so a surviving orphan cannot fail the deploy",
                            fk.name())
                        .isFalse();
                }
            }
        }
    }

    /**
     * Present but unenforced would reproduce the bug with extra steps. NOT
     * VALID skips only the scan of pre-existing rows — new writes are checked.
     */
    @Test
    void v156RejectsAConsultationForANonExistentPatient() throws Exception {
        runLiquibaseUpdate();

        try (Connection conn = newConnection(); Statement stmt = conn.createStatement()) {
            stmt.executeUpdate("INSERT INTO hospital.hospitals "
                + "(id, name, code, active, created_at, updated_at) "
                + "VALUES ('a0000000-0000-0000-0000-000000000156', "
                + "'IT-Hospital-156', 'IT-FK156', TRUE, NOW(), NOW())");

            assertThatCode(() -> stmt.executeUpdate("INSERT INTO clinical.consultations "
                + "(id, patient_id, hospital_id, requesting_provider_id, specialty_requested, "
                + " reason_for_consult, consultation_type, status, urgency, "
                + " requested_at, created_at, updated_at) "
                + "VALUES ('b0000000-0000-0000-0000-000000000156', "
                + "'00000000-0000-0000-0000-0000000000fe', "
                + "'a0000000-0000-0000-0000-000000000156', "
                + "'c0000000-0000-0000-0000-000000000156', 'CARDIOLOGY', "
                + "'IT reason', 'INPATIENT', 'REQUESTED', 'ROUTINE', "
                + "NOW(), NOW(), NOW())"))
                .as("a consultation referencing a non-existent patient must now be rejected")
                .hasMessageContaining("fk_consultations_patient");
        }
    }

    /**
     * V157 (E8 #48/#52): the posture column defaults to TREATMENT_PRESUMED for
     * every existing hospital, and the opt-out table is constrained to
     * clinical.patients so an opt-out can never outlive its patient — the
     * exact orphan shape V156 exists to prevent.
     */
    @Test
    void v157PostureDefaultsAndOptOutIsConstrained() throws Exception {
        runLiquibaseUpdate();

        try (Connection conn = newConnection(); Statement stmt = conn.createStatement()) {
            try (ResultSet rs = stmt.executeQuery(
                "SELECT column_default, is_nullable FROM information_schema.columns "
                    + "WHERE table_schema = 'hospital' AND table_name = 'hospitals' "
                    + "  AND column_name = 'record_access_posture'")) {
                assertThat(rs.next()).as("hospital.hospitals.record_access_posture must exist").isTrue();
                assertThat(rs.getString("column_default")).contains("TREATMENT_PRESUMED");
                assertThat(rs.getString("is_nullable")).isEqualTo("NO");
            }

            assertThatCode(() -> stmt.executeUpdate("INSERT INTO clinical.patient_record_sharing_optouts "
                + "(id, patient_id, opted_out_at, created_at, updated_at) "
                + "VALUES ('b0000000-0000-0000-0000-000000000157', "
                + "'00000000-0000-0000-0000-0000000000fd', NOW(), NOW(), NOW())"))
                .as("an opt-out for a non-existent patient must be rejected")
                .hasMessageContaining("fk_prso_patient");
        }
    }

    /**
     * V158 (E8 #51): the sensitivity column exists on every row type that can
     * carry a category independently, and on departments as a default. All
     * nullable — NULL is ordinary information and travels; anything else is
     * withheld cross-hospital.
     */
    @Test
    void v158SensitivityColumnsExistAndAreNullable() throws Exception {
        runLiquibaseUpdate();

        record Col(String schema, String table, String column) {}
        List<Col> expected = List.of(
            new Col("hospital", "departments", "default_sensitivity_category"),
            new Col("clinical", "encounters", "sensitivity_category"),
            new Col("public", "admissions", "sensitivity_category"),
            new Col("clinical", "consultations", "sensitivity_category"),
            new Col("clinical", "patient_problems", "sensitivity_category"),
            new Col("clinical", "nursing_notes", "sensitivity_category"));

        try (Connection conn = newConnection(); Statement stmt = conn.createStatement()) {
            for (Col c : expected) {
                try (ResultSet rs = stmt.executeQuery(
                    "SELECT is_nullable, character_maximum_length FROM information_schema.columns "
                        + "WHERE table_schema = '" + c.schema() + "' AND table_name = '" + c.table() + "' "
                        + "  AND column_name = '" + c.column() + "'")) {
                    assertThat(rs.next())
                        .as("%s.%s.%s must exist", c.schema(), c.table(), c.column()).isTrue();
                    assertThat(rs.getString("is_nullable"))
                        .as("%s must be nullable — NULL means ordinary information", c.column())
                        .isEqualTo("YES");
                    assertThat(rs.getInt("character_maximum_length")).isEqualTo(32);
                }
            }
        }
    }

    /**
     * V68 regression: the outbox UNIQUE INDEX uses
     * {@code COALESCE(category_option_combo_uid, '__DEFAULT_COC__')} so two
     * "default-COC" rows for the same (run, period, orgUnit, dataElement)
     * collide as a duplicate even when both have NULL category_option_combo_uid.
     * A plain UNIQUE constraint would have allowed both rows because Postgres
     * treats NULLs as distinct.
     */
    @Test
    void v68OutboxNullCocDuplicateIsRejected() throws Exception {
        runLiquibaseUpdate();

        try (Connection conn = newConnection(); Statement stmt = conn.createStatement()) {
            stmt.executeUpdate("INSERT INTO hospital.hospitals "
                + "(id, name, code, active, created_at, updated_at) "
                + "VALUES ('a0000000-0000-0000-0000-000000000001', "
                + "'IT-Hospital', 'IT-NULLCOC', TRUE, NOW(), NOW())");
            stmt.executeUpdate("INSERT INTO integration.dhis2_export_run "
                + "(id, hospital_id, dataset_uid, period_iso, started_at, status, "
                + " value_count, skipped_count, request_id, created_at, updated_at) "
                + "VALUES ('b0000000-0000-0000-0000-000000000001', "
                + "'a0000000-0000-0000-0000-000000000001', 'DS00000DEFK', '202604', "
                + "NOW(), 'PENDING', 0, 0, "
                + "'c0000000-0000-0000-0000-000000000001', NOW(), NOW())");
            stmt.executeUpdate("INSERT INTO integration.dhis2_export_outbox "
                + "(id, run_id, period_iso, org_unit_uid, dataelement_uid, "
                + " data_value, status, attempts, created_at, updated_at) "
                + "VALUES ('d0000000-0000-0000-0000-000000000001', "
                + "'b0000000-0000-0000-0000-000000000001', '202604', "
                + "'OU000000001', 'DE000000001', '42', 'PENDING', 0, NOW(), NOW())");

            String dupSql = "INSERT INTO integration.dhis2_export_outbox "
                + "(id, run_id, period_iso, org_unit_uid, dataelement_uid, "
                + " data_value, status, attempts, created_at, updated_at) "
                + "VALUES ('d0000000-0000-0000-0000-000000000002', "
                + "'b0000000-0000-0000-0000-000000000001', '202604', "
                + "'OU000000001', 'DE000000001', '99', 'PENDING', 0, NOW(), NOW())";
            assertThatCode(() -> {
                try (Statement s = conn.createStatement()) {
                    s.executeUpdate(dupSql);
                }
            }).isInstanceOf(java.sql.SQLException.class);
        }
    }

    /**
     * V95 regression: medication catalog becomes a platform / LNME catalog.
     *
     * <p>Pinned end-to-end (Hibernate's H2 dialect can't model PostgreSQL
     * partial unique indexes, so this Testcontainers run is the only thing
     * that proves the migration actually does what the SQL says it does):
     *
     * <ol>
     *   <li>{@code hospital_id} is nullable on {@code clinical
     *       .medication_catalog_items} — a global row inserts cleanly with
     *       {@code hospital_id = NULL}.</li>
     *   <li>{@code code} is nullable — the DTO doesn't carry an internal
     *       formulary code and globals legitimately don't need one
     *       (RxNorm is their natural identifier).</li>
     *   <li>{@code uq_mci_rxnorm_global} rejects two globals sharing the
     *       same RxNorm code — uniqueness on the natural global key.</li>
     *   <li>{@code uq_mci_code_hospital} rejects two hospital-scoped rows
     *       sharing the same {@code (hospital_id, code)} — preserves the
     *       V43 hospital-scoped invariant.</li>
     *   <li>The two partial indexes don't shadow each other: a global with
     *       a given RxNorm and a hospital-scoped row with a code that
     *       reuses some identifier are independently uniqueness-checked.</li>
     * </ol>
     */
    @Test
    void v95MedicationCatalogPlatformScopeIndexesHold() throws Exception {
        runLiquibaseUpdate();

        try (Connection conn = newConnection(); Statement stmt = conn.createStatement()) {
            // hospital_id must be nullable on medication_catalog_items.
            assertColumnNullable(stmt, "clinical", "medication_catalog_items", "hospital_id");
            // code must be nullable too — V43 had it NOT NULL, V95 relaxes it.
            assertColumnNullable(stmt, "clinical", "medication_catalog_items", "code");

            // Insert a tenant for the hospital-scoped half of the test.
            stmt.executeUpdate("INSERT INTO hospital.hospitals "
                + "(id, name, code, active, created_at, updated_at) "
                + "VALUES ('e0000000-0000-0000-0000-000000000001', "
                + "'IT-MedCatalog', 'IT-MEDCAT', TRUE, NOW(), NOW())");

            // (1) A global row inserts cleanly with hospital_id = NULL and
            //     code = NULL — RxNorm is its identifier.
            stmt.executeUpdate("INSERT INTO clinical.medication_catalog_items "
                + "(id, code, name_fr, generic_name, rxnorm_code, "
                + " essential_list, controlled, active, hospital_id, "
                + " created_at, updated_at) "
                + "VALUES ('e0000000-0000-0000-0000-000000000002', "
                + "NULL, 'Amoxicilline', 'Amoxicillin', '112233', "
                + "FALSE, FALSE, TRUE, NULL, NOW(), NOW())");

            // (2) A second global row with the SAME RxNorm must be rejected
            //     by uq_mci_rxnorm_global.
            String dupGlobalSql = "INSERT INTO clinical.medication_catalog_items "
                + "(id, code, name_fr, generic_name, rxnorm_code, "
                + " essential_list, controlled, active, hospital_id, "
                + " created_at, updated_at) "
                + "VALUES ('e0000000-0000-0000-0000-000000000003', "
                + "NULL, 'Amoxicilline dup', 'Amoxicillin', '112233', "
                + "FALSE, FALSE, TRUE, NULL, NOW(), NOW())";
            assertThatCode(() -> {
                try (Statement s = conn.createStatement()) {
                    s.executeUpdate(dupGlobalSql);
                }
            }).as("duplicate global RxNorm must be rejected by uq_mci_rxnorm_global")
                .isInstanceOf(java.sql.SQLException.class);

            // (3) A hospital-scoped row succeeds with an explicit code — the
            //     two partial indexes don't shadow each other.
            stmt.executeUpdate("INSERT INTO clinical.medication_catalog_items "
                + "(id, code, name_fr, generic_name, rxnorm_code, "
                + " essential_list, controlled, active, hospital_id, "
                + " created_at, updated_at) "
                + "VALUES ('e0000000-0000-0000-0000-000000000004', "
                + "'AMOX500-LOCAL', 'Amoxicilline Hospital A', 'Amoxicillin', "
                + "'112233', FALSE, FALSE, TRUE, "
                + "'e0000000-0000-0000-0000-000000000001', NOW(), NOW())");

            // (4) A second hospital-scoped row in the SAME hospital reusing
            //     the same code is rejected by uq_mci_code_hospital.
            String dupHospitalSql = "INSERT INTO clinical.medication_catalog_items "
                + "(id, code, name_fr, generic_name, rxnorm_code, "
                + " essential_list, controlled, active, hospital_id, "
                + " created_at, updated_at) "
                + "VALUES ('e0000000-0000-0000-0000-000000000005', "
                + "'AMOX500-LOCAL', 'Amoxicilline Hospital A dup', 'Amoxicillin', "
                + "'445566', FALSE, FALSE, TRUE, "
                + "'e0000000-0000-0000-0000-000000000001', NOW(), NOW())";
            assertThatCode(() -> {
                try (Statement s = conn.createStatement()) {
                    s.executeUpdate(dupHospitalSql);
                }
            }).as("duplicate hospital-scoped code must be rejected by uq_mci_code_hospital")
                .isInstanceOf(java.sql.SQLException.class);
        }
    }

    /**
     * V750 to V753: the watch agents read the last minutes of these tables every 15 seconds. Sequential scans are switched off
     * because the tables are empty here: PostgreSQL then uses an index if one serves the read, and only then.
     */
    @Test
    void v750RecentRowsAreReadThroughAnIndex() throws Exception {
        runLiquibaseUpdate();

        String recent = " >= now() - interval '30 minutes'";
        try (Connection conn = newConnection(); Statement stmt = conn.createStatement()) {
            stmt.execute("SET enable_seqscan = off");
            assertThat(plan(stmt, "billing.payment_transactions WHERE created_at" + recent + " OR confirmed_at" + recent))
                .contains("idx_pt_created_at", "idx_pt_confirmed_at");
            assertThat(plan(stmt, "billing.pharmacy_payments WHERE created_at" + recent)).contains("idx_pp_created_at");
            assertThat(plan(stmt, "clinical.pharmacy_sales WHERE created_at" + recent)).contains("idx_psale_created_at");
            assertThat(plan(stmt, "clinical.dispenses WHERE created_at" + recent)).contains("idx_disp_created_at");
        }
    }

    /**
     * V750 to V753 during a rolling deploy: a dispense cancellation changes the dispense, then its payments, while the
     * migration waits for the dispenses. Built in one transaction, the indexes would hold the payments meanwhile and
     * PostgreSQL would stop one of the two. An UPDATE that matches no row takes the same table lock.
     */
    @Test
    void v750ToV753DoNotDeadlockWithADispenseCancellation() throws Exception {
        runLiquibaseUpdate();
        ExecutorService deploy = Executors.newSingleThreadExecutor();
        try (Connection cancellation = newConnection(); Statement cancel = cancellation.createStatement();
             Connection other = newConnection(); Statement stmt = other.createStatement()) {
            stmt.execute("DROP INDEX billing.idx_pt_created_at, billing.idx_pt_confirmed_at, billing.idx_pp_created_at, "
                + "clinical.idx_psale_created_at, clinical.idx_disp_created_at");
            assertThat(stmt.executeUpdate("DELETE FROM public.databasechangelog WHERE id ~ '^V75[0-3]-'")).isEqualTo(4);
            // Liquibase remembers, for the whole JVM, that this database was up to date.
            Scope.getCurrentScope().getSingleton(FastCheckService.class).clearCache();

            cancellation.setAutoCommit(false);
            cancel.executeUpdate("UPDATE clinical.dispenses SET notes = notes WHERE false");
            Future<?> migration = deploy.submit(() -> {
                runLiquibaseUpdate();
                return null;
            });
            await().atMost(Duration.ofSeconds(60)).until(() -> waitsForTheDispenses(stmt));

            assertThatCode(() -> cancel.executeUpdate("UPDATE billing.pharmacy_payments SET notes = notes WHERE false"))
                .as("the cancellation").doesNotThrowAnyException();
            cancellation.commit();
            assertThatCode(() -> migration.get(60, TimeUnit.SECONDS)).as("the migration").doesNotThrowAnyException();
        } finally {
            deploy.shutdownNow();
        }
    }

    private static boolean waitsForTheDispenses(Statement stmt) throws Exception {
        try (ResultSet rs = stmt.executeQuery("SELECT count(*) FROM pg_locks WHERE NOT granted "
            + "AND mode = 'ShareLock' AND relation = 'clinical.dispenses'::regclass")) {
            return rs.next() && rs.getInt(1) > 0;
        }
    }

    /** V773: the prescribing watch agent reads the prescriptions signed in the last minutes every 15 seconds. */
    @Test
    void v773RecentSignaturesAreReadThroughAnIndex() throws Exception {
        runLiquibaseUpdate();

        try (Connection conn = newConnection(); Statement stmt = conn.createStatement()) {
            stmt.execute("SET enable_seqscan = off");
            assertThat(plan(stmt, "clinical.prescriptions WHERE signed_at >= now() - interval '30 minutes' "
                + "AND signed_at < now()")).contains("idx_rx_signed_at");
        }
    }

    /** V774: the lab watch agent reads the released critical results without an alert stamp every 15 seconds. */
    @Test
    void v774UnalertedCriticalResultsAreReadThroughAnIndex() throws Exception {
        runLiquibaseUpdate();

        try (Connection conn = newConnection(); Statement stmt = conn.createStatement()) {
            // The escalation sweep's indexes (V109, V116) also start with the alert stamp, and on an empty table the planner
            // takes either. They hold every result that is not critical, though; this read is given its own. Rolled back.
            conn.setAutoCommit(false);
            stmt.execute("DROP INDEX lab.idx_lab_results_critical_sweep, lab.idx_lab_results_critical_pending");
            stmt.execute("SET LOCAL enable_seqscan = off");
            assertThat(plan(stmt, "lab.lab_results WHERE released AND abnormal_flag = 'CRITICAL' "
                + "AND critical_notified_at IS NULL AND released_at >= now() - interval '30 minutes' AND released_at < now()"))
                .contains("idx_lab_results_critical_unalerted");
            conn.rollback();
        }
    }

    /** V775: the blood bank watch agent reads the transfusions started in the last minutes every 15 seconds. */
    @Test
    void v775RecentTransfusionsAreReadThroughAnIndex() throws Exception {
        runLiquibaseUpdate();

        try (Connection conn = newConnection(); Statement stmt = conn.createStatement()) {
            stmt.execute("SET enable_seqscan = off");
            assertThat(plan(stmt, "clinical.transfusion_administrations WHERE started_at >= now() - interval '30 minutes' "
                + "AND started_at < now()")).contains("idx_admin_started_at");
        }
    }

    /** V776: the round reads the waiting failures oldest first, and the sign-in agent the locks of a period, every 15 seconds. */
    @Test
    void v776WaitingFailuresAndAccountLocksAreReadThroughTheirIndexes() throws Exception {
        runLiquibaseUpdate();

        try (Connection conn = newConnection(); Statement stmt = conn.createStatement()) {
            stmt.execute("SET enable_seqscan = off");
            assertThat(plan(stmt, "platform.watch_failures_waiting ORDER BY seen_at, id LIMIT 1000"))
                .contains("idx_watch_failures_waiting_seen");
            assertThat(plan(stmt, "platform.watch_account_locks WHERE locked_at > now() - interval '40 minutes' "
                + "AND locked_at <= now()")).contains("idx_watch_account_locks_at");
        }
    }

    /**
     * V778: the watch agents' data checks read the invoices written in the last days every 5 minutes. The queries are
     * explained as they run, with their order and their cap and with sequential scans allowed, on a table of invoices
     * most of which are older than the period: the index of V778 is what PostgreSQL then chooses. The SQL is written
     * here, not taken from the checks: that every check is ordered by its period is {@code WatchDataCheckGuardTest}'s.
     */
    @Test
    void v778RecentlyWrittenInvoicesAreReadThroughAnIndex() throws Exception {
        runLiquibaseUpdate();

        try (Connection conn = newConnection(); Statement stmt = conn.createStatement()) {
            conn.setAutoCommit(false);
            stmt.execute("SET LOCAL session_replication_role = replica");
            stmt.execute("INSERT INTO billing.billing_invoices (id, patient_id, hospital_id, invoice_number, invoice_date, "
                + "due_date, total_amount, amount_paid, amount_refunded, status, created_at, updated_at) "
                + "SELECT gen_random_uuid(), gen_random_uuid(), gen_random_uuid(), 'T-' || n, current_date, current_date, "
                + "1000, 1000, 0, 'PAID', now(), now() - (n * 30 || ' minutes')::interval FROM generate_series(1, 20000) n");
            // One line each: an invoice table with no line at all would be read from its lines, whatever the index.
            stmt.execute("INSERT INTO billing.invoice_items (id, billing_invoice_id, assignment_id, item_description, "
                + "item_category, quantity, unit_price, total_price, created_at, updated_at) "
                + "SELECT gen_random_uuid(), i.id, gen_random_uuid(), 'test', 'GENERAL', 1, 1000, 1000, now(), now() "
                + "FROM billing.billing_invoices i");
            stmt.execute("ANALYZE billing.billing_invoices");
            stmt.execute("ANALYZE billing.invoice_items");
            String latestOfThePeriod = " ORDER BY i.updated_at DESC, i.id LIMIT 51";

            assertThat(explain(stmt, "SELECT i.id, i.hospital_id FROM billing.billing_invoices i "
                + "WHERE i.updated_at >= now() - interval '14 days' AND i.amount_refunded > i.amount_paid" + latestOfThePeriod))
                .contains("idx_bi_updated_at").doesNotContain("Seq Scan on billing_invoices");
            assertThat(explain(stmt, "SELECT i.id, i.hospital_id FROM billing.billing_invoices i "
                + "WHERE i.updated_at >= now() - interval '14 days' AND i.status IN ('SENT', 'PARTIALLY_PAID', 'PAID') "
                + "AND EXISTS (SELECT 1 FROM billing.invoice_items l WHERE l.billing_invoice_id = i.id) "
                + "AND i.total_amount <> (SELECT COALESCE(SUM(l.total_price), 0) FROM billing.invoice_items l "
                + "WHERE l.billing_invoice_id = i.id) - (SELECT COALESCE(SUM(a.amount), 0) "
                + "FROM billing.invoice_adjustments a WHERE a.invoice_id = i.id AND a.reversed_at IS NULL)" + latestOfThePeriod))
                .contains("idx_bi_updated_at").doesNotContain("Seq Scan on billing_invoices");
            conn.rollback();
        }
        try (Connection conn = newConnection(); Statement stmt = conn.createStatement()) {
            // The other checks bounded by a period read through indexes that were already there. Their tables are empty
            // here, where the planner would read them whole whatever the index.
            stmt.execute("SET enable_seqscan = off");
            assertThat(plan(stmt, "public.admissions WHERE created_at >= now() - interval '14 days' "
                + "ORDER BY created_at DESC, id LIMIT 51")).contains("idx_admissions_created_at_desc");
            assertThat(plan(stmt, "lab.qc_events WHERE recorded_at >= now() - interval '14 days' "
                + "ORDER BY recorded_at DESC, id LIMIT 51")).contains("idx_qc_events_recorded_at");
            assertThat(plan(stmt, "clinical.transfusion_administrations WHERE started_at >= now() - interval '14 days' "
                + "ORDER BY started_at DESC, id LIMIT 51")).contains("idx_admin_started_at");
            assertThat(plan(stmt, "clinical.patient_notification_deliveries WHERE status IN ('PENDING', 'RETRYING') "
                + "AND next_attempt_at >= now() - interval '14 days' AND next_attempt_at < now() - interval '15 minutes' "
                + "ORDER BY next_attempt_at DESC, id LIMIT 51")).contains("idx_pnd_dispatch");
        }
    }

    private static String explain(Statement stmt, String query) throws Exception {
        StringBuilder plan = new StringBuilder();
        try (ResultSet rs = stmt.executeQuery("EXPLAIN " + query)) {
            while (rs.next()) {
                plan.append(rs.getString(1)).append('\n');
            }
        }
        return plan.toString();
    }

    private static String plan(Statement stmt, String fromAndWhere) throws Exception {
        StringBuilder plan = new StringBuilder();
        try (ResultSet rs = stmt.executeQuery("EXPLAIN SELECT * FROM " + fromAndWhere)) {
            while (rs.next()) {
                plan.append(rs.getString(1)).append('\n');
            }
        }
        return plan.toString();
    }

    private static void assertColumnNullable(Statement stmt, String schema, String table, String column) throws Exception {
        try (ResultSet rs = stmt.executeQuery(
            "SELECT is_nullable FROM information_schema.columns "
                + "WHERE table_schema = '" + schema + "' "
                + "AND table_name = '" + table + "' "
                + "AND column_name = '" + column + "'")) {
            assertThat(rs.next()).as("%s.%s.%s exists", schema, table, column).isTrue();
            assertThat(rs.getString("is_nullable"))
                .as("V95 must make %s.%s.%s nullable", schema, table, column)
                .isEqualTo("YES");
        }
    }

    private static void runLiquibaseUpdate() throws Exception {
        try (Connection conn = newConnection()) {
            Database database = DatabaseFactory.getInstance()
                .findCorrectDatabaseImplementation(new JdbcConnection(conn));
            try (Liquibase liquibase = new Liquibase(CHANGELOG, new ClassLoaderResourceAccessor(), database)) {
                liquibase.update("");
            }
        }
    }

    private static Connection newConnection() throws Exception {
        return DriverManager.getConnection(
            POSTGRES.getJdbcUrl(),
            POSTGRES.getUsername(),
            POSTGRES.getPassword()
        );
    }

    private static void assertSchemaExists(Statement stmt, String schema) throws Exception {
        try (ResultSet rs = stmt.executeQuery(
            "SELECT 1 FROM information_schema.schemata WHERE schema_name = '" + schema + "'")) {
            assertThat(rs.next()).as("schema %s exists", schema).isTrue();
        }
    }

    private static void assertTableExists(Statement stmt, String schema, String table) throws Exception {
        try (ResultSet rs = stmt.executeQuery(
            "SELECT 1 FROM information_schema.tables "
                + "WHERE table_schema = '" + schema + "' AND table_name = '" + table + "'")) {
            assertThat(rs.next()).as("table %s.%s exists", schema, table).isTrue();
        }
    }

    private static void assertColumnExists(Statement stmt, String schema, String table, String column) throws Exception {
        try (ResultSet rs = stmt.executeQuery(
            "SELECT 1 FROM information_schema.columns "
                + "WHERE table_schema = '" + schema + "' "
                + "AND table_name = '" + table + "' "
                + "AND column_name = '" + column + "'")) {
            assertThat(rs.next()).as("column %s.%s.%s exists", schema, table, column).isTrue();
        }
    }

    private static void assertSeedRowsPresent(Statement stmt, String schema, String table, int minimumRows) throws Exception {
        try (ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM " + schema + "." + table)) {
            assertThat(rs.next()).isTrue();
            int count = rs.getInt(1);
            assertThat(count)
                .as("%s.%s should be seeded with at least %d rows", schema, table, minimumRows)
                .isGreaterThanOrEqualTo(minimumRows);
        }
    }
}

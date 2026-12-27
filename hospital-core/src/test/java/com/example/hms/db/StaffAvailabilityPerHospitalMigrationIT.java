package com.example.hms.db;

import liquibase.Liquibase;
import liquibase.database.Database;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * V791 on a real PostgreSQL: a day record (day off, or working hours) is unique per hospital, staff record and
 * date. Two hospitals each hold their own record of one staff record's day; one hospital never holds two.
 *
 * <p>The full changelog is applied first (V791 included), and the key it left is read at once, before the file is
 * run by hand: a changeSet Liquibase skipped is seen. The tests that need rows from before the key remove it,
 * plant their rows and run the V791 file again, as a deploy would.
 */
@Testcontainers
class StaffAvailabilityPerHospitalMigrationIT {

    @Container
    @SuppressWarnings("resource")
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
        .withDatabaseName("hms_v791")
        .withUsername("hms_test_user")
        .withPassword("hms_test_pass");

    private static final String V791 = "db/migration/V791__staff_availability_unique_per_hospital.sql";
    private static final String KEY = "uq_staff_availability_hospital_staff_date";
    private static final String KEPT_ASIDE = "hospital.staff_availability_v791_duplicates";

    private static final String HOSPITAL_A = "aaaaaaaa-0000-0000-0000-000000000001";
    private static final String HOSPITAL_B = "bbbbbbbb-0000-0000-0000-000000000001";
    private static final String STAFF = "55555555-0000-0000-0000-000000000001";
    private static final String OTHER_STAFF = "55555555-0000-0000-0000-000000000002";
    private static final String DAY = "2031-03-10";

    /** The key's definition as the changelog alone left it; null when the changelog did not create it. */
    private static String keyAfterTheChangelog;

    @BeforeAll
    static void migrate() throws Exception {
        try (Connection conn = newConnection()) {
            Database database = DatabaseFactory.getInstance()
                .findCorrectDatabaseImplementation(new JdbcConnection(conn));
            try (Liquibase liquibase = new Liquibase("db/migration/changelog.xml",
                    new ClassLoaderResourceAccessor(), database)) {
                liquibase.update("");
            }
        }
        // Read before any test runs the file itself (each one restores the key that way).
        try (Connection conn = newConnection(); Statement stmt = conn.createStatement()) {
            keyAfterTheChangelog = keyDefinition(stmt);
        }
    }

    @BeforeEach
    void startWithoutRowsAndWithTheKey() throws Exception {
        try (Connection conn = newConnection(); Statement stmt = conn.createStatement()) {
            stmt.execute("DELETE FROM hospital.staff_availability");
            stmt.execute("DROP TABLE IF EXISTS " + KEPT_ASIDE);
            runV791(stmt);
        }
    }

    @Test
    void theChangelogAloneCreatesTheKeyOnHospitalStaffAndDate() {
        assertThat(keyAfterTheChangelog).as("the unique key exists once Liquibase has run, V791 not run by hand")
            .isNotNull()
            .contains("UNIQUE", "(hospital_id, staff_id, date)");
    }

    @Test
    void theHospitalAStaffRecordMovedToEntersItsOwnDayAndNeverTwice() throws Exception {
        try (Connection conn = newConnection(); Statement stmt = conn.createStatement()) {
            plant(stmt, "10000000-0000-0000-0000-000000000001", HOSPITAL_A, STAFF, DAY, true, true, "09:00");
            // The same staff record, the same date, at the hospital it moved to.
            plant(stmt, "10000000-0000-0000-0000-000000000002", HOSPITAL_B, STAFF, DAY, false, true, "09:00");
            plant(stmt, "10000000-0000-0000-0000-000000000003", HOSPITAL_B, OTHER_STAFF, DAY, true, true, "09:00");

            assertThatThrownBy(() ->
                plant(stmt, "10000000-0000-0000-0000-000000000004", HOSPITAL_B, STAFF, DAY, true, true, "10:00"))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining(KEY);
            assertThat(ids(stmt, "hospital.staff_availability")).hasSize(3);
        }
    }

    @Test
    void aHospitalsDuplicatesOfADayAreKeptAsideAndOneStays() throws Exception {
        try (Connection conn = newConnection(); Statement stmt = conn.createStatement()) {
            stmt.execute("DROP INDEX hospital." + KEY);
            // Hospital A entered the day three times: hours, then a day off, then hours again (the latest).
            plant(stmt, "20000000-0000-0000-0000-000000000001", HOSPITAL_A, STAFF, DAY, false, true, "08:00");
            plant(stmt, "20000000-0000-0000-0000-000000000002", HOSPITAL_A, STAFF, DAY, true, true, "09:00");
            plant(stmt, "20000000-0000-0000-0000-000000000003", HOSPITAL_A, STAFF, DAY, false, true, "10:00");
            // Twice the same hours: the latest stays.
            plant(stmt, "20000000-0000-0000-0000-000000000004", HOSPITAL_A, OTHER_STAFF, DAY, false, true, "08:00");
            plant(stmt, "20000000-0000-0000-0000-000000000005", HOSPITAL_A, OTHER_STAFF, DAY, false, true, "11:00");
            // An inactive day off does not win over an active record.
            plant(stmt, "20000000-0000-0000-0000-000000000006", HOSPITAL_B, OTHER_STAFF, DAY, true, false, "12:00");
            plant(stmt, "20000000-0000-0000-0000-000000000007", HOSPITAL_B, OTHER_STAFF, DAY, false, true, "08:00");
            // Hospital B's own record of the first staff record's day is not a duplicate of hospital A's.
            plant(stmt, "20000000-0000-0000-0000-000000000008", HOSPITAL_B, STAFF, DAY, false, true, "08:00");
            List<String> before = snapshot(stmt, "hospital.staff_availability");

            runV791(stmt);

            assertThat(ids(stmt, "hospital.staff_availability")).containsExactly(
                "20000000-0000-0000-0000-000000000002", "20000000-0000-0000-0000-000000000005",
                "20000000-0000-0000-0000-000000000007", "20000000-0000-0000-0000-000000000008");
            assertThat(ids(stmt, KEPT_ASIDE)).containsExactly(
                "20000000-0000-0000-0000-000000000001", "20000000-0000-0000-0000-000000000003",
                "20000000-0000-0000-0000-000000000004", "20000000-0000-0000-0000-000000000006");
            // No row is lost or altered: the two tables together hold exactly what was there.
            List<String> after = new ArrayList<>(snapshot(stmt, "hospital.staff_availability"));
            after.addAll(snapshot(stmt, KEPT_ASIDE));
            assertThat(after).containsExactlyInAnyOrderElementsOf(before);
            assertThatThrownBy(() ->
                plant(stmt, "20000000-0000-0000-0000-000000000009", HOSPITAL_A, STAFF, DAY, false, true, "13:00"))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining(KEY);
        }
    }

    @Test
    void aKeyOnStaffAndDateAloneLeftByAnOlderSchemaIsDropped() throws Exception {
        try (Connection conn = newConnection(); Statement stmt = conn.createStatement()) {
            stmt.execute("ALTER TABLE hospital.staff_availability "
                + "ADD CONSTRAINT uq_staff_availability_staff_date UNIQUE (staff_id, date)");
            plant(stmt, "30000000-0000-0000-0000-000000000001", HOSPITAL_A, STAFF, DAY, true, true, "09:00");

            runV791(stmt);

            plant(stmt, "30000000-0000-0000-0000-000000000002", HOSPITAL_B, STAFF, DAY, false, true, "09:00");
            assertThat(ids(stmt, "hospital.staff_availability")).hasSize(2);
        }
    }

    @Test
    void aSecondRunChangesNothingAndKeepsNothingAside() throws Exception {
        try (Connection conn = newConnection(); Statement stmt = conn.createStatement()) {
            plant(stmt, "40000000-0000-0000-0000-000000000001", HOSPITAL_A, STAFF, DAY, true, true, "09:00");
            plant(stmt, "40000000-0000-0000-0000-000000000002", HOSPITAL_B, STAFF, DAY, false, true, "09:00");
            List<String> before = snapshot(stmt, "hospital.staff_availability");

            runV791(stmt);
            runV791(stmt);

            assertThat(snapshot(stmt, "hospital.staff_availability")).containsExactlyElementsOf(before);
            try (ResultSet rs = stmt.executeQuery("SELECT to_regclass('" + KEPT_ASIDE + "')")) {
                rs.next();
                assertThat(rs.getString(1)).as("no table is created when there is no duplicate").isNull();
            }
        }
    }

    // ------------------------------------------------------------------

    private static void plant(Statement stmt, String id, String hospital, String staff, String day, boolean dayOff,
                              boolean active, String updatedAt) throws SQLException {
        // Foreign keys are bypassed for the fixtures only: the hospital and staff graphs are not what is tested.
        stmt.execute("SET session_replication_role = replica");
        try {
            stmt.executeUpdate("INSERT INTO hospital.staff_availability (id, hospital_id, staff_id, date, day_off, "
                + "is_active, available_from, available_to, note, created_at, updated_at) VALUES ('" + id + "', '"
                + hospital + "', '" + staff + "', '" + day + "', " + dayOff + ", " + active + ", "
                + (dayOff ? "NULL, NULL" : "'08:00', '16:00'") + ", 'fixture', '2031-01-01 08:00', '2031-01-02 "
                + updatedAt + "')");
        } finally {
            stmt.execute("SET session_replication_role = origin");
        }
    }

    private static String keyDefinition(Statement stmt) throws SQLException {
        try (ResultSet rs = stmt.executeQuery("SELECT indexdef FROM pg_indexes WHERE schemaname = 'hospital' "
                + "AND tablename = 'staff_availability' AND indexname = '" + KEY + "'")) {
            return rs.next() ? rs.getString(1) : null;
        }
    }

    private static List<String> ids(Statement stmt, String table) throws SQLException {
        List<String> ids = new ArrayList<>();
        try (ResultSet rs = stmt.executeQuery("SELECT id::text FROM " + table + " ORDER BY id")) {
            while (rs.next()) {
                ids.add(rs.getString(1));
            }
        }
        return ids;
    }

    /** Every row, every column named, in a stable order (the two tables list their columns in the same order). */
    private static List<String> snapshot(Statement stmt, String table) throws SQLException {
        List<String> rows = new ArrayList<>();
        try (ResultSet rs = stmt.executeQuery("SELECT to_jsonb(t)::text FROM " + table + " t ORDER BY t.id")) {
            while (rs.next()) {
                rows.add(rs.getString(1));
            }
        }
        return rows;
    }

    private static void runV791(Statement stmt) throws Exception {
        try (InputStream in = StaffAvailabilityPerHospitalMigrationIT.class.getClassLoader().getResourceAsStream(V791)) {
            assertThat(in).as(V791).isNotNull();
            stmt.execute(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    private static Connection newConnection() throws SQLException {
        return DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    }
}

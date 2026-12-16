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

/**
 * QA R101-04, review of #1672: V680's backfill on a real PostgreSQL.
 *
 * <p>Billing reads the bed periods for a newborn only, and the backfill reconstructs no newborn
 * history (owner decision 2026-12-15): a newborn stay gets no historical period, whatever its
 * transfers or recorded releases say; a newborn who holds a structured cot at the rollout gets one
 * open period from the rollout. Every other stay keeps its history: dated by its completed
 * transfers, else one period for its whole length.
 */
@Testcontainers
class AdmissionBedStayBackfillMigrationIT {

    @Container
    @SuppressWarnings("resource")
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
        .withDatabaseName("hms_v680")
        .withUsername("hms_test_user")
        .withPassword("hms_test_pass");

    private static final String V680 = "db/migration/V680__admission_bed_stays.sql";
    private static final String HOSPITAL = "bbbbbbbb-0000-0000-0000-000000000001";
    private static final String PATIENT = "cccccccc-0000-0000-0000-000000000001";
    private static final String STAFF = "dddddddd-0000-0000-0000-000000000001";

    private static final String ADMITTED = "2026-12-10 08:00:00";
    private static final String DAY_3 = "2026-12-12 09:00:00";
    private static final String DAY_4 = "2026-12-13 10:00:00";
    private static final String DAY_4_EVENING = "2026-12-13 20:00:00";
    private static final String DISCHARGED = "2026-12-14 09:00:00";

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
    }

    @BeforeEach
    void noRows() throws Exception {
        try (Connection conn = newConnection(); Statement stmt = conn.createStatement()) {
            stmt.execute("SET session_replication_role = replica");
            stmt.execute("DELETE FROM clinical.admission_bed_stays");
            stmt.execute("DELETE FROM clinical.transfer_orders");
            stmt.execute("DELETE FROM public.admissions");
            stmt.execute("DELETE FROM support.audit_event_logs");
            stmt.execute("SET session_replication_role = origin");
        }
    }

    @Test
    void aNewbornGetsNoHistoricalPeriod_onlyTheCotHeldAtTheRolloutFromTheRollout() throws Exception {
        try (Connection conn = newConnection(); Statement stmt = conn.createStatement()) {
            // 1: directly assigned cot, still held.
            plantAdmission(stmt, 1, "NEWBORN", "ACTIVE", bed(1), null);
            // 2: moved to a cot by a completed transfer on day 3, still held: the transfer dates nothing here.
            plantAdmission(stmt, 2, "NEWBORN", "ACTIVE", bed(2), null);
            plantTransfer(stmt, 1, 2, null, bed(2), "COMPLETED", DAY_3);
            // 3: cot A by transfer, a recorded release, cot B by transfer, still held.
            plantAdmission(stmt, 3, "NEWBORN", "ACTIVE", bed(4), null);
            plantTransfer(stmt, 2, 3, null, bed(3), "COMPLETED", DAY_3);
            plantRelease(stmt, 3, DAY_4);
            plantTransfer(stmt, 3, 3, null, bed(4), "COMPLETED", DAY_4_EVENING);
            // 4: was in a cot (transfer), no longer holds one.
            plantAdmission(stmt, 4, "NEWBORN", "ACTIVE", null, null);
            plantTransfer(stmt, 4, 4, null, bed(5), "COMPLETED", DAY_3);
            // 5 and 6: discharged, with a cot and with a transfer into one.
            plantAdmission(stmt, 5, "NEWBORN", "DISCHARGED", bed(6), DISCHARGED);
            plantAdmission(stmt, 6, "NEWBORN", "DISCHARGED", bed(7), DISCHARGED);
            plantTransfer(stmt, 5, 6, null, bed(7), "COMPLETED", DAY_3);
            // 7: rooming in, no cot.
            plantAdmission(stmt, 7, "NEWBORN", "ACTIVE", null, null);

            runV680(stmt);
            runV680(stmt);

            // A cot held now: exactly one period, open, from the rollout; nothing historical, also after a re-run.
            assertThat(periods(stmt, 1)).hasSize(1);
            assertThat(heldSinceRollout(stmt, 1, bed(1))).isTrue();
            assertThat(periods(stmt, 2)).hasSize(1);
            assertThat(heldSinceRollout(stmt, 2, bed(2))).isTrue();
            assertThat(periods(stmt, 3)).hasSize(1);
            assertThat(heldSinceRollout(stmt, 3, bed(4))).isTrue();
            // No cot now, or discharged: nothing at all.
            assertThat(periods(stmt, 4)).isEmpty();
            assertThat(periods(stmt, 5)).isEmpty();
            assertThat(periods(stmt, 6)).isEmpty();
            assertThat(periods(stmt, 7)).isEmpty();
        }
    }

    @Test
    void eachBedOfAnAdultStayThatMovedIsDatedByItsMoves() throws Exception {
        try (Connection conn = newConnection(); Statement stmt = conn.createStatement()) {
            // An adult: bed 1 from the admission, bed 2 from day 3, bed 3 from day 4, discharged.
            plantAdmission(stmt, 1, "EMERGENCY", "DISCHARGED", bed(3), DISCHARGED);
            plantTransfer(stmt, 1, 1, bed(1), bed(2), "COMPLETED", DAY_3);
            plantTransfer(stmt, 2, 1, bed(2), bed(3), "COMPLETED", DAY_4);
            // An order that was cancelled moved nobody.
            plantTransfer(stmt, 3, 1, bed(3), bed(4), "CANCELLED", null);
            // An adult moved from no bed into one on day 3, still there.
            plantAdmission(stmt, 2, "EMERGENCY", "ACTIVE", bed(5), null);
            plantTransfer(stmt, 4, 2, null, bed(5), "COMPLETED", DAY_3);
            // An adult moved from bed 1 to bed 2 on day 3, still there: the bed left from the admission is kept.
            plantAdmission(stmt, 3, "EMERGENCY", "ACTIVE", bed(2), null);
            plantTransfer(stmt, 5, 3, bed(1), bed(2), "COMPLETED", DAY_3);
            // An adult moved into a bed on day 3, no longer holds one, edited on day 4: ends at the last edit.
            plantAdmission(stmt, 4, "EMERGENCY", "ACTIVE", null, null);
            plantTransfer(stmt, 6, 4, null, bed(1), "COMPLETED", DAY_3);
            stmt.executeUpdate("UPDATE public.admissions SET updated_at = '" + DAY_4 + "' WHERE id = '" + id(4, "aaaa") + "'");

            runV680(stmt);

            assertThat(periods(stmt, 1)).containsExactly(
                bed(1) + " 2026-12-10 08:00:00 -> 2026-12-12 09:00:00",
                bed(2) + " 2026-12-12 09:00:00 -> 2026-12-13 10:00:00",
                bed(3) + " 2026-12-13 10:00:00 -> 2026-12-14 09:00:00");
            assertThat(periods(stmt, 2)).containsExactly(bed(5) + " 2026-12-12 09:00:00 -> null");
            assertThat(periods(stmt, 3)).containsExactly(
                bed(1) + " 2026-12-10 08:00:00 -> 2026-12-12 09:00:00",
                bed(2) + " 2026-12-12 09:00:00 -> null");
            assertThat(periods(stmt, 4)).containsExactly(bed(1) + " 2026-12-12 09:00:00 -> 2026-12-13 10:00:00");
        }
    }

    @Test
    void aStayWithNoTransferKeepsTheWholeStayFallback_andOneWithNoBedGetsNothing() throws Exception {
        try (Connection conn = newConnection(); Statement stmt = conn.createStatement()) {
            plantAdmission(stmt, 1, "EMERGENCY", "ACTIVE", bed(1), null);
            plantAdmission(stmt, 2, "EMERGENCY", "DISCHARGED", bed(2), DISCHARGED);
            plantAdmission(stmt, 3, "NEWBORN", "ACTIVE", null, null);

            runV680(stmt);

            assertThat(periods(stmt, 1)).containsExactly(bed(1) + " 2026-12-10 08:00:00 -> null");
            assertThat(periods(stmt, 2)).containsExactly(bed(2) + " 2026-12-10 08:00:00 -> 2026-12-14 09:00:00");
            assertThat(periods(stmt, 3)).isEmpty();
        }
    }

    @Test
    void theRolloutInstantIsUtc_whateverTheMigrationSessionZone() throws Exception {
        try (Connection conn = newConnection(); Statement stmt = conn.createStatement()) {
            plantAdmission(stmt, 1, "NEWBORN", "ACTIVE", bed(1), null);
            // Stored instants are UTC (hibernate.jdbc.time_zone=UTC); a UTC-5 migration session must not
            // date the cot five hours early and bill a night the newborn never spent there.
            stmt.execute("SET TIME ZONE 'America/New_York'");
            try {
                runV680(stmt);
            } finally {
                stmt.execute("RESET TIME ZONE");
            }
            assertThat(heldSinceRollout(stmt, 1, bed(1))).isTrue();
        }
    }

    @Test
    void aBedAssignedDirectlyAfterATransferIsHeldFromTheEndOfTheTransferredBed() throws Exception {
        try (Connection conn = newConnection(); Statement stmt = conn.createStatement()) {
            // Moved into bed 2 on day 3, then directly assigned bed 3 (last edit day 4), still open.
            plantAdmission(stmt, 1, "EMERGENCY", "ACTIVE", bed(3), null);
            plantTransfer(stmt, 1, 1, null, bed(2), "COMPLETED", DAY_3);
            stmt.executeUpdate("UPDATE public.admissions SET updated_at = '" + DAY_4 + "' WHERE id = '" + id(1, "aaaa") + "'");

            runV680(stmt);
            runV680(stmt);

            assertThat(periods(stmt, 1)).containsExactly(
                bed(2) + " 2026-12-12 09:00:00 -> 2026-12-13 10:00:00",
                bed(3) + " 2026-12-13 10:00:00 -> null");
        }
    }

    @Test
    void aSecondRunAddsNothing() throws Exception {
        try (Connection conn = newConnection(); Statement stmt = conn.createStatement()) {
            plantAdmission(stmt, 1, "EMERGENCY", "ACTIVE", bed(1), null);
            plantTransfer(stmt, 1, 1, null, bed(1), "COMPLETED", DAY_3);
            plantAdmission(stmt, 2, "EMERGENCY", "ACTIVE", bed(2), null);
            plantAdmission(stmt, 3, "NEWBORN", "ACTIVE", bed(3), null);

            runV680(stmt);
            runV680(stmt);

            assertThat(periods(stmt, 1)).hasSize(1);
            assertThat(periods(stmt, 2)).hasSize(1);
            assertThat(periods(stmt, 3)).hasSize(1);
        }
    }

    private static String id(int n, String prefix) {
        return prefix + prefix + "-0000-0000-0000-" + String.format("%012d", n);
    }

    private static String bed(int n) {
        return id(n, "bed0");
    }

    private static String quoted(String value) {
        return value == null ? "NULL" : "'" + value + "'";
    }

    private static void replica(Statement stmt, String sql) throws SQLException {
        stmt.execute("SET session_replication_role = replica");
        try {
            stmt.executeUpdate(sql);
        } finally {
            stmt.execute("SET session_replication_role = origin");
        }
    }

    /** One patient per stay: a patient has one open admission at a time. */
    private static void plantAdmission(Statement stmt, int n, String type, String status, String bedId,
                                       String dischargedAt) throws SQLException {
        replica(stmt, "INSERT INTO public.admissions (id, patient_id, hospital_id, admitting_provider_id, "
            + "admission_date_time, chief_complaint, acuity_level, admission_type, status, bed_id, "
            + "actual_discharge_date_time, created_at, updated_at) VALUES ('" + id(n, "aaaa") + "', '" + id(n, "cccc")
            + "', '" + HOSPITAL + "', '" + STAFF + "', '" + ADMITTED + "', 'test', 'LEVEL_3_MAJOR', '" + type + "', '"
            + status + "', " + quoted(bedId) + ", " + quoted(dischargedAt) + ", now(), now())");
    }

    private static void plantTransfer(Statement stmt, int n, int admission, String fromBed, String toBed,
                                      String status, String completedAt) throws SQLException {
        replica(stmt, "INSERT INTO clinical.transfer_orders (id, hospital_id, admission_id, patient_id, from_bed_id, "
            + "to_bed_id, to_ward_id, transfer_type, status, reason, requested_at, completed_at, created_at, "
            + "updated_at) VALUES ('" + id(n, "7777") + "', '" + HOSPITAL + "', '" + id(admission, "aaaa") + "', '"
            + PATIENT + "', " + quoted(fromBed) + ", '" + toBed + "', '" + id(1, "3333") + "', 'BED_TO_BED', '"
            + status + "', 'test', '" + ADMITTED + "', " + quoted(completedAt) + ", now(), now())");
    }

    /** A recorded release of the stay's bed (ADMISSION_BED_RELEASED), as the admission service audits it. */
    private static void plantRelease(Statement stmt, int admission, String at) throws SQLException {
        replica(stmt, "INSERT INTO support.audit_event_logs (id, created_at, updated_at, event_timestamp, actor_type, actor_label, "
            + "event_type, status, event_description, target_entity_type, target_resource_id, hospital_id) VALUES ('"
            + id(admission, "9999") + "', now(), now(), '" + at + "', 'SYSTEM', 'test', 'ADMISSION_BED_RELEASED', 'SUCCESS', "
            + "'test', 'ADMISSION', '" + id(admission, "aaaa") + "', '" + HOSPITAL + "')");
    }

    /** The stay's periods, oldest first, as "bed start -> end". */
    private static List<String> periods(Statement stmt, int admission) throws SQLException {
        List<String> rows = new ArrayList<>();
        try (ResultSet rs = stmt.executeQuery("SELECT bed_id, to_char(started_at, 'YYYY-MM-DD HH24:MI:SS'), "
                + "to_char(ended_at, 'YYYY-MM-DD HH24:MI:SS') FROM clinical.admission_bed_stays "
                + "WHERE admission_id = '" + id(admission, "aaaa") + "' ORDER BY started_at")) {
            while (rs.next()) {
                rows.add(rs.getString(1) + " " + rs.getString(2) + " -> " + rs.getString(3));
            }
        }
        return rows;
    }

    /** Whether the stay has an open period in this bed that began at the migration (the last minutes), not before. */
    private static boolean heldSinceRollout(Statement stmt, int admission, String bedId) throws SQLException {
        try (ResultSet rs = stmt.executeQuery("SELECT count(*) FROM clinical.admission_bed_stays "
                + "WHERE admission_id = '" + id(admission, "aaaa") + "' AND bed_id = '" + bedId + "' "
                + "AND ended_at IS NULL AND started_at > (CURRENT_TIMESTAMP AT TIME ZONE 'UTC') - INTERVAL '10 minutes' "
                + "AND started_at <= (CURRENT_TIMESTAMP AT TIME ZONE 'UTC')")) {
            rs.next();
            return rs.getInt(1) == 1;
        }
    }

    private static void runV680(Statement stmt) throws Exception {
        String sql;
        try (InputStream in = AdmissionBedStayBackfillMigrationIT.class.getClassLoader().getResourceAsStream(V680)) {
            assertThat(in).as(V680).isNotNull();
            sql = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        // The planted rows name no real hospital, patient or bed, so the keys are off.
        stmt.execute("SET session_replication_role = replica");
        try {
            stmt.execute(sql);
        } finally {
            stmt.execute("SET session_replication_role = origin");
        }
    }

    private static Connection newConnection() throws SQLException {
        return DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    }
}

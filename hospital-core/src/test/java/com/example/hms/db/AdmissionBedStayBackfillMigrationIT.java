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
 * QA R101-04, review of #1672 (F1): V680's backfill on a real PostgreSQL. A stay that already holds
 * a bed when the migration runs has no dated bed history, except the transfer orders completed on
 * it. The backfill reads them, so a newborn moved to a cot on day 3 is recorded in that cot from
 * day 3 and is not billed the two nights spent with the mother; only a stay with no such history
 * gets one period for its whole length.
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
    void aNewbornMovedToACotOnDayThreeIsInThatCotFromDayThree() throws Exception {
        try (Connection conn = newConnection(); Statement stmt = conn.createStatement()) {
            // With the mother (no bed) until the transfer completed on day 3; still in the cot.
            plantAdmission(stmt, 1, "NEWBORN", "ACTIVE", bed(1), null);
            plantTransfer(stmt, 1, 1, null, bed(1), "COMPLETED", DAY_3);

            runV680(stmt);

            assertThat(periods(stmt, 1)).containsExactly(bed(1) + " 2026-12-12 09:00:00 -> null");
        }
    }

    @Test
    void eachBedOfAStayThatMovedIsDatedByItsMoves() throws Exception {
        try (Connection conn = newConnection(); Statement stmt = conn.createStatement()) {
            // An adult: bed 1 from the admission, bed 2 from day 3, bed 3 from day 4, discharged. (A newborn's
            // first bed, whose start is the admission, is not backfilled: see round2_aNewbornsCotWithNoDatedPlacement.)
            plantAdmission(stmt, 1, "EMERGENCY", "DISCHARGED", bed(3), DISCHARGED);
            plantTransfer(stmt, 1, 1, bed(1), bed(2), "COMPLETED", DAY_3);
            plantTransfer(stmt, 2, 1, bed(2), bed(3), "COMPLETED", DAY_4);
            // An order that was cancelled moved nobody.
            plantTransfer(stmt, 3, 1, bed(3), bed(4), "CANCELLED", null);

            runV680(stmt);

            assertThat(periods(stmt, 1)).containsExactly(
                bed(1) + " 2026-12-10 08:00:00 -> 2026-12-12 09:00:00",
                bed(2) + " 2026-12-12 09:00:00 -> 2026-12-13 10:00:00",
                bed(3) + " 2026-12-13 10:00:00 -> 2026-12-14 09:00:00");
        }
    }

    @Test
    void round2_aNewbornsCotWithNoDatedPlacementGetsNoPeriod() throws Exception {
        try (Connection conn = newConnection(); Statement stmt = conn.createStatement()) {
            // Directly assigned, no transfer: the start would be inferred at the admission.
            plantAdmission(stmt, 1, "NEWBORN", "ACTIVE", bed(1), null);
            // Discharged with a cot and no transfer: the same.
            plantAdmission(stmt, 2, "NEWBORN", "DISCHARGED", bed(2), DISCHARGED);
            // Moved from cot 1 to cot 2 on day 3: cot 1's start is inferred, cot 2's is dated.
            plantAdmission(stmt, 3, "NEWBORN", "ACTIVE", bed(2), null);
            plantTransfer(stmt, 1, 3, bed(1), bed(2), "COMPLETED", DAY_3);
            // The same shapes for an adult keep the whole-stay fallback and the bed left from the admission.
            plantAdmission(stmt, 4, "EMERGENCY", "ACTIVE", bed(3), null);
            plantAdmission(stmt, 5, "EMERGENCY", "ACTIVE", bed(2), null);
            plantTransfer(stmt, 2, 5, bed(1), bed(2), "COMPLETED", DAY_3);

            runV680(stmt);

            // No past night is inferred: the cot still held is recorded from the rollout only (round 3).
            assertThat(periods(stmt, 1)).hasSize(1);
            assertThat(heldSinceRollout(stmt, 1, bed(1))).isTrue();
            assertThat(periods(stmt, 2)).isEmpty();
            assertThat(periods(stmt, 3)).containsExactly(bed(2) + " 2026-12-12 09:00:00 -> null");
            assertThat(periods(stmt, 4)).containsExactly(bed(3) + " 2026-12-10 08:00:00 -> null");
            assertThat(periods(stmt, 5)).containsExactly(
                bed(1) + " 2026-12-10 08:00:00 -> 2026-12-12 09:00:00",
                bed(2) + " 2026-12-12 09:00:00 -> null");
        }
    }

    @Test
    void round2_aNewbornsCotLeftWithoutADatedReleaseIsNotRecorded_aDatedReleaseEndsIt() throws Exception {
        try (Connection conn = newConnection(); Statement stmt = conn.createStatement()) {
            // Moved to a cot on day 3, no longer holds it, the admission edited on day 4: no dated end.
            plantAdmission(stmt, 1, "NEWBORN", "ACTIVE", null, null);
            plantTransfer(stmt, 1, 1, null, bed(1), "COMPLETED", DAY_3);
            stmt.executeUpdate("UPDATE public.admissions SET updated_at = '" + DAY_4 + "' WHERE id = '" + id(1, "aaaa") + "'");
            // The same, with the release recorded on day 4.
            plantAdmission(stmt, 2, "NEWBORN", "ACTIVE", null, null);
            plantTransfer(stmt, 2, 2, null, bed(1), "COMPLETED", DAY_3);
            plantRelease(stmt, 2, DAY_4);
            // Discharged, still holding the cot: the discharge ends it.
            plantAdmission(stmt, 3, "NEWBORN", "DISCHARGED", bed(1), DISCHARGED);
            plantTransfer(stmt, 3, 3, null, bed(1), "COMPLETED", DAY_3);
            // Closed with no dated end at all (no discharge time): not recorded.
            plantAdmission(stmt, 4, "NEWBORN", "DISCHARGED", null, null);
            plantTransfer(stmt, 4, 4, null, bed(1), "COMPLETED", DAY_3);
            // An adult in the first shape keeps the old end (the last edit), unchanged by this round.
            plantAdmission(stmt, 5, "EMERGENCY", "ACTIVE", null, null);
            plantTransfer(stmt, 5, 5, null, bed(1), "COMPLETED", DAY_3);
            stmt.executeUpdate("UPDATE public.admissions SET updated_at = '" + DAY_4 + "' WHERE id = '" + id(5, "aaaa") + "'");

            runV680(stmt);

            assertThat(periods(stmt, 1)).isEmpty();
            assertThat(periods(stmt, 2)).containsExactly(bed(1) + " 2026-12-12 09:00:00 -> 2026-12-13 10:00:00");
            assertThat(periods(stmt, 3)).containsExactly(bed(1) + " 2026-12-12 09:00:00 -> 2026-12-14 09:00:00");
            assertThat(periods(stmt, 4)).isEmpty();
            assertThat(periods(stmt, 5)).containsExactly(bed(1) + " 2026-12-12 09:00:00 -> 2026-12-13 10:00:00");
        }
    }

    @Test
    void round3_aRecordedReleaseEndsTheCotBeforeTheNextMoveOrALaterReassignment() throws Exception {
        try (Connection conn = newConnection(); Statement stmt = conn.createStatement()) {
            // Cot A by transfer on day 3, released to the mother on day 4, cot B by transfer that evening.
            plantAdmission(stmt, 1, "NEWBORN", "ACTIVE", bed(2), null);
            plantTransfer(stmt, 1, 1, null, bed(1), "COMPLETED", DAY_3);
            plantRelease(stmt, 1, DAY_4);
            plantTransfer(stmt, 2, 1, null, bed(2), "COMPLETED", DAY_4_EVENING);
            // Cot A by transfer on day 3, released on day 4, then the same cot assigned again directly.
            plantAdmission(stmt, 2, "NEWBORN", "ACTIVE", bed(1), null);
            plantTransfer(stmt, 3, 2, null, bed(1), "COMPLETED", DAY_3);
            plantRelease(stmt, 2, DAY_4);

            runV680(stmt);

            // The gap with the mother is in no period.
            assertThat(periods(stmt, 1)).containsExactly(
                bed(1) + " 2026-12-12 09:00:00 -> 2026-12-13 10:00:00",
                bed(2) + " 2026-12-13 20:00:00 -> null");
            // The release is not bypassed; the cot held again is recorded from the rollout only.
            assertThat(periods(stmt, 2)).hasSize(2)
                .contains(bed(1) + " 2026-12-12 09:00:00 -> 2026-12-13 10:00:00");
            assertThat(heldSinceRollout(stmt, 2, bed(1))).isTrue();
        }
    }

    @Test
    void round3_aCotHeldAcrossTheRolloutIsRecordedFromTheRollout_neverEarlier() throws Exception {
        try (Connection conn = newConnection(); Statement stmt = conn.createStatement()) {
            plantAdmission(stmt, 1, "NEWBORN", "ACTIVE", bed(1), null);
            // Not a newborn that holds no cot, nor one already discharged.
            plantAdmission(stmt, 2, "NEWBORN", "ACTIVE", null, null);
            plantAdmission(stmt, 3, "NEWBORN", "DISCHARGED", bed(2), DISCHARGED);

            runV680(stmt);
            runV680(stmt);

            assertThat(periods(stmt, 1)).as("one period, also after a second run").hasSize(1);
            assertThat(heldSinceRollout(stmt, 1, bed(1))).isTrue();
            assertThat(periods(stmt, 2)).isEmpty();
            assertThat(periods(stmt, 3)).isEmpty();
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
    void aSecondRunAddsNothing() throws Exception {
        try (Connection conn = newConnection(); Statement stmt = conn.createStatement()) {
            plantAdmission(stmt, 1, "NEWBORN", "ACTIVE", bed(1), null);
            plantTransfer(stmt, 1, 1, null, bed(1), "COMPLETED", DAY_3);
            plantAdmission(stmt, 2, "EMERGENCY", "ACTIVE", bed(2), null);

            runV680(stmt);
            runV680(stmt);

            assertThat(periods(stmt, 1)).hasSize(1);
            assertThat(periods(stmt, 2)).hasSize(1);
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
                + "AND ended_at IS NULL AND started_at > LOCALTIMESTAMP - INTERVAL '10 minutes' "
                + "AND started_at <= LOCALTIMESTAMP")) {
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

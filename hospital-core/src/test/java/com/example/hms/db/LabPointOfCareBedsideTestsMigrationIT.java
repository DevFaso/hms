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
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA D6501: V550 on a real PostgreSQL. It marks the bedside rapid tests point-of-care and nothing else:
 * never a laboratory hCG (serum, plasma, blood, beta / quantitative), a venous glucose, a culture, a
 * blood grouping or a compatibility test; it never unmarks, and a second run changes nothing.
 */
@Testcontainers
class LabPointOfCareBedsideTestsMigrationIT {

    @Container
    @SuppressWarnings("resource")
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
        .withDatabaseName("hms_v550")
        .withUsername("hms_test_user")
        .withPassword("hms_test_pass");

    private static final String V550 = "db/migration/V550__lab_point_of_care_bedside_tests.sql";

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
    void noDefinitions() throws Exception {
        try (Connection conn = newConnection(); Statement stmt = conn.createStatement()) {
            stmt.execute("SET session_replication_role = replica");
            stmt.execute("DELETE FROM lab.lab_test_definitions");
            stmt.execute("SET session_replication_role = origin");
        }
    }

    @Test
    void marksTheBedsideRapidTestsOnly() throws Exception {
        try (Connection conn = newConnection(); Statement stmt = conn.createStatement()) {
            UUID malaria = plant(conn, "TWP-TDR-PALU", "TDR paludisme");
            UUID urineHcg = plant(conn, "TWP-TEST-GROSS", "Test de grossesse urinaire");
            UUID urineHcgByName = plant(conn, "X-1", "Test de grossesse (urine)");
            UUID dipstick = plant(conn, "TWP-ALB-SUC", "Albumine et sucre urinaires");
            UUID capillary = plant(conn, "X-2", "Glycémie capillaire");
            UUID hemocue = plant(conn, "X-3", "Hémoglobine capillaire (HemoCue)");
            UUID hivRdt = plant(conn, "X-4", "Test rapide VIH");

            UUID serumHcg = plant(conn, "X-5", "Test de grossesse (sérum)");
            UUID bloodHcg = plant(conn, "X-6", "Test de grossesse sur sang");
            UUID betaHcg = plant(conn, "X-7", "Bêta-hCG quantitatif");
            UUID codedSerumHcg = plant(conn, "TEST-GROSS", "Test de grossesse sanguin");
            UUID unspecifiedHcg = plant(conn, "X-8", "Test de grossesse");
            UUID fastingGlucose = plant(conn, "TWP-GLY", "Glycémie à jeun");
            UUID crp = plant(conn, "TWP-CRP", "Protéine C réactive");
            UUID crossmatch = plant(conn, "X-9", "TDR compatibilité");
            UUID culture = plant(conn, "X-10", "TDR culture");
            UUID grouping = plant(conn, "X-11", "TDR groupage");
            stmt.executeUpdate("UPDATE lab.lab_test_definitions SET blood_grouping = true WHERE id = '" + grouping + "'");

            run(stmt);

            for (UUID id : new UUID[] {malaria, urineHcg, urineHcgByName, dipstick, capillary, hemocue, hivRdt}) {
                assertThat(pointOfCare(stmt, id)).as(name(stmt, id)).isTrue();
            }
            for (UUID id : new UUID[] {serumHcg, bloodHcg, betaHcg, codedSerumHcg, unspecifiedHcg, fastingGlucose,
                    crp, crossmatch, culture, grouping}) {
                assertThat(pointOfCare(stmt, id)).as(name(stmt, id)).isFalse();
            }
        }
    }

    @Test
    void neverUnmarksAndASecondRunChangesNothing() throws Exception {
        try (Connection conn = newConnection(); Statement stmt = conn.createStatement()) {
            UUID marked = plant(conn, "LOCAL-1", "Vitesse de sédimentation");
            stmt.executeUpdate("UPDATE lab.lab_test_definitions SET point_of_care = true WHERE id = '" + marked + "'");
            UUID malaria = plant(conn, "TDR-PALU", "TDR paludisme");

            run(stmt);
            run(stmt);

            assertThat(pointOfCare(stmt, marked)).as("a laboratory's own marking stays").isTrue();
            assertThat(pointOfCare(stmt, malaria)).isTrue();
        }
    }

    private static UUID plant(Connection conn, String code, String name) throws SQLException {
        UUID id = UUID.randomUUID();
        try (PreparedStatement ps = conn.prepareStatement("INSERT INTO lab.lab_test_definitions "
                + "(id, test_code, name, is_active, created_at, updated_at) VALUES (?, ?, ?, true, now(), now())")) {
            ps.setObject(1, id);
            ps.setString(2, code);
            ps.setString(3, name);
            ps.executeUpdate();
        }
        return id;
    }

    private static boolean pointOfCare(Statement stmt, UUID id) throws SQLException {
        try (ResultSet rs = stmt.executeQuery(
                "SELECT point_of_care FROM lab.lab_test_definitions WHERE id = '" + id + "'")) {
            assertThat(rs.next()).isTrue();
            return rs.getBoolean(1);
        }
    }

    private static String name(Statement stmt, UUID id) throws SQLException {
        try (ResultSet rs = stmt.executeQuery("SELECT name FROM lab.lab_test_definitions WHERE id = '" + id + "'")) {
            assertThat(rs.next()).isTrue();
            return rs.getString(1);
        }
    }

    private static void run(Statement stmt) throws Exception {
        String sql;
        try (InputStream in = LabPointOfCareBedsideTestsMigrationIT.class.getClassLoader().getResourceAsStream(V550)) {
            assertThat(in).as(V550).isNotNull();
            sql = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        stmt.execute(sql);
    }

    private static Connection newConnection() throws SQLException {
        return DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    }
}

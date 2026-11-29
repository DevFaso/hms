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

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA r82 D4705: V473 on a real PostgreSQL. An organization's {@code active}
 * flag follows its lifecycle state, as reactivate() / deactivate() do:
 * <ul>
 *   <li>flag off, state ACTIVE (written before the r81 fix, no active
 *       facility: V416 left it) → flag on; the state is not touched;</li>
 *   <li>flag on, state SUSPENDED / ARCHIVED / PENDING_PURGE → flag off;</li>
 *   <li>rows already aligned are left alone; a second run changes nothing.</li>
 * </ul>
 */
@Testcontainers
class OrganizationActiveFlagRealignMigrationIT {

    @Container
    @SuppressWarnings("resource")
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
        .withDatabaseName("hms_v473")
        .withUsername("hms_test_user")
        .withPassword("hms_test_pass");

    private static final String V473 = "db/migration/V473__organization_active_flag_realigned.sql";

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
    void noOrganizations() throws Exception {
        try (Connection conn = newConnection(); Statement stmt = conn.createStatement()) {
            stmt.execute("SET session_replication_role = replica");
            stmt.execute("DELETE FROM hospital.organizations");
            stmt.execute("SET session_replication_role = origin");
        }
    }

    @Test
    void theFlagFollowsTheLifecycleStateAndNothingElseMoves() throws Exception {
        try (Connection conn = newConnection(); Statement stmt = conn.createStatement()) {
            plant(stmt, 1, false, "ACTIVE");
            plant(stmt, 2, true, "SUSPENDED");
            plant(stmt, 3, true, "ARCHIVED");
            plant(stmt, 4, true, "PENDING_PURGE");
            plant(stmt, 5, true, "ACTIVE");
            plant(stmt, 6, false, "SUSPENDED");

            run(stmt);

            assertThat(active(stmt, 1)).as("pre-r81 deactivation: back in the default lists").isTrue();
            assertThat(state(stmt, 1)).as("nothing is suspended").isEqualTo("ACTIVE");
            assertThat(active(stmt, 2)).isFalse();
            assertThat(active(stmt, 3)).isFalse();
            assertThat(active(stmt, 4)).isFalse();
            assertThat(state(stmt, 2)).isEqualTo("SUSPENDED");
            assertThat(active(stmt, 5)).isTrue();
            assertThat(active(stmt, 6)).isFalse();
            try (ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM hospital.organizations "
                    + "WHERE active <> (lifecycle_state = 'ACTIVE')")) {
                rs.next();
                assertThat(rs.getInt(1)).isZero();
            }
        }
    }

    @Test
    void aSecondRunChangesNothing() throws Exception {
        try (Connection conn = newConnection(); Statement stmt = conn.createStatement()) {
            plant(stmt, 1, false, "ACTIVE");
            plant(stmt, 2, true, "ARCHIVED");
            run(stmt);

            assertThat(stmt.executeUpdate("UPDATE hospital.organizations SET active = active "
                + "WHERE active <> (lifecycle_state = 'ACTIVE')")).isZero();
            run(stmt);

            assertThat(active(stmt, 1)).isTrue();
            assertThat(active(stmt, 2)).isFalse();
        }
    }

    private static String id(int n) {
        return String.format("aaaaaaaa-0000-0000-0000-%012d", n);
    }

    private static void plant(Statement stmt, int n, boolean active, String state) throws SQLException {
        stmt.executeUpdate("INSERT INTO hospital.organizations (id, name, code, type, active, lifecycle_state, "
            + "created_at, updated_at) VALUES ('" + id(n) + "', 'Org " + n + "', 'V473-" + n
            + "', 'PRIVATE_PRACTICE', " + active + ", '" + state + "', now(), now())");
    }

    private static boolean active(Statement stmt, int n) throws SQLException {
        try (ResultSet rs = stmt.executeQuery("SELECT active FROM hospital.organizations WHERE id = '" + id(n) + "'")) {
            assertThat(rs.next()).isTrue();
            return rs.getBoolean(1);
        }
    }

    private static String state(Statement stmt, int n) throws SQLException {
        try (ResultSet rs = stmt.executeQuery(
                "SELECT lifecycle_state FROM hospital.organizations WHERE id = '" + id(n) + "'")) {
            assertThat(rs.next()).isTrue();
            return rs.getString(1);
        }
    }

    private static void run(Statement stmt) throws Exception {
        String sql;
        try (InputStream in = OrganizationActiveFlagRealignMigrationIT.class.getClassLoader().getResourceAsStream(V473)) {
            assertThat(in).as(V473).isNotNull();
            sql = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        stmt.execute(sql);
    }

    private static Connection newConnection() throws SQLException {
        return DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    }
}

package com.example.hms.service.notification;

import org.junit.jupiter.api.DisplayName;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * QA R115-P3-01: replays the inherited delivery-ledger tests (the claim, the outcomes, the sweep's skips on every
 * reason) on the migrated PostgreSQL schema, the engine dev and production run.
 *
 * <p>Why: {@link PatientNotificationLedgerIT} runs on H2, which accepted a bare timestamp parameter as a CASE
 * result. PostgreSQL typed that CASE as text and refused the skip statement on every call ("column last_attempt_at
 * is of type timestamp without time zone but expression is of type text"), so a notice that should have been
 * closed as SKIPPED was claimed again by each sweep until it ran out of attempts and read as a failed send.
 */
@Testcontainers
@DisplayName("Patient notification ledger (PostgreSQL)")
class PatientNotificationLedgerPostgresIT extends PatientNotificationLedgerIT {

    @Container
    @SuppressWarnings("resource")
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
        .withDatabaseName("hms_notification_ledger").withUsername("hms_test_user").withPassword("hms_test_pass");

    @DynamicPropertySource
    static void realDatabase(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        registry.add("spring.liquibase.enabled", () -> "true");
        registry.add("spring.sql.init.mode", () -> "never");   // schema-h2.sql is H2-only
    }
}

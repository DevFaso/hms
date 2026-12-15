package com.example.hms.repository;

import org.junit.jupiter.api.DisplayName;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * {@link CrossEntityPatientSearchTest}, every case of it, on a real PostgreSQL built by the changelog:
 * the indexed searches bind lists, counts and flags that H2 accepts more readily than PostgreSQL does,
 * and the token tables and the index columns are the migrated ones, not the ones H2 builds from the
 * entities.
 */
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(PatientIndexSearchTest.JpaConfig.class)
@DisplayName("Appointments, invoices and prescriptions found by their patient, on PostgreSQL")
class CrossEntityPatientSearchPostgresIT extends CrossEntityPatientSearchTest {

    // Started here, not by @Container: the context reads the URL before the Testcontainers extension runs.
    @SuppressWarnings("resource")
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
        .withDatabaseName("hms_cross_entity_search")
        .withUsername("hms_test_user")
        .withPassword("hms_test_pass");

    static {
        POSTGRES.start();
    }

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

    @Override
    protected boolean readsStoredTextComposed() {
        return true;
    }
}

package com.example.hms.security.rotation;

import com.example.hms.enums.empi.EmpiAliasType;
import com.example.hms.security.index.EmpiIdentifierIndexWriter;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Public-alias lookup and conflict regressions against the migrated PostgreSQL schema. */
@Testcontainers
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class EmpiIdentifierPostgresIT extends EmpiIdentifierIndexTest {
    @Container @SuppressWarnings("resource")
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
        .withDatabaseName("hms_empi_indexes").withUsername("hms_test_user").withPassword("hms_test_pass");

    @Test
    void checkingDifferentPublicAliasesUsesIndependentTransactionLocks() throws Exception {
        enter(State.ENCRYPTED);
        var source = java.util.Objects.requireNonNull(jdbc.getDataSource());
        try (var first = source.getConnection(); var second = source.getConnection()) {
            first.setAutoCommit(false);
            second.setAutoCommit(false);
            try (var statement = second.createStatement()) {
                statement.execute("SET LOCAL lock_timeout = '1s'");
                assertThat(EmpiIdentifierIndexWriter.held(first, EmpiAliasType.MRN, "fixture-alpha", UUID.randomUUID())).isFalse();
                assertThat(EmpiIdentifierIndexWriter.held(second, EmpiAliasType.MRN, "fixture-beta", UUID.randomUUID())).isFalse();
            } finally {
                first.rollback();
                second.rollback();
            }
        }
    }

    @DynamicPropertySource static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        properties.add("spring.datasource.username", POSTGRES::getUsername);
        properties.add("spring.datasource.password", POSTGRES::getPassword);
        properties.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        properties.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
        properties.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        properties.add("spring.liquibase.enabled", () -> "true");
        properties.add("spring.sql.init.mode", () -> "never");
    }
}

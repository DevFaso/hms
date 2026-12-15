package com.example.hms.repository;

import com.example.hms.utility.PatientMatchKeys;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link OrganisationAccentSearchTest}, every case of it, on a real PostgreSQL built by the changelog, and the
 * index the typeahead's prefix match needs: V683 is built on the folded name, the same expression
 * {@code HospitalRepository.FOLDED_NAME} compares, so the planner can answer the prefix with it.
 */
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@DisplayName("Hospitals and provider organisations found whatever their accents, on PostgreSQL")
class OrganisationAccentSearchPostgresIT extends OrganisationAccentSearchTest {

    // Started here, not by @Container: the context reads the URL before the Testcontainers extension runs.
    @SuppressWarnings("resource")
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
        .withDatabaseName("hms_organisation_search")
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

    @Autowired private JdbcTemplate jdbc;

    @Test
    @DisplayName("V683: the typeahead's folded-name prefix match is answered by the folded-name index")
    void theFoldedNamePrefixIsAnIndexScan() {
        // Few rows: without this the planner rightly prefers reading the table. The question is whether the
        // index CAN answer the comparison, which it only can when its expression is the query's.
        jdbc.execute("SET LOCAL enable_seqscan = off");
        String folded = "translate(lower(h.name), '" + PatientMatchKeys.NAME_FOLD_FROM + "', '"
            + PatientMatchKeys.NAME_FOLD_TO + "')";
        // The comparison as Hibernate writes it (the typed prefix bound, as the repository binds it).
        List<String> plan = jdbc.queryForList("EXPLAIN SELECT h.id FROM hospital.hospitals h WHERE " + folded
            + " LIKE ? ESCAPE '\\'", String.class, PatientMatchKeys.textStartsWithPattern("Hôpital"));

        assertThat(String.join("\n", plan)).contains("idx_hospitals_folded_name");
    }
}

package com.example.hms.repository;

import com.example.hms.enums.FacilityType;
import com.example.hms.enums.ProviderVerificationStatus;
import com.example.hms.model.Hospital;
import com.example.hms.model.provider.ProviderVerification;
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
 * index the typeahead's prefix match needs: V684 rebuilds V683's index on the folded name read in composed form, the same expression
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
    @DisplayName("V684: the typeahead's folded-name prefix match is answered by the folded-name index")
    void theFoldedNamePrefixIsAnIndexScan() {
        // Few rows: without this the planner rightly prefers reading the table. The question is whether the
        // index CAN answer the comparison, which it only can when its expression is the query's.
        jdbc.execute("SET LOCAL enable_seqscan = off");
        String folded = "translate(lower(normalize(h.name, NFC)), '" + PatientMatchKeys.NAME_FOLD_FROM + "', '"
            + PatientMatchKeys.NAME_FOLD_TO + "')";
        // The comparison as Hibernate writes it (the typed prefix bound, as the repository binds it).
        List<String> plan = jdbc.queryForList("EXPLAIN SELECT h.id FROM hospital.hospitals h WHERE " + folded
            + " LIKE ? ESCAPE '\\'", String.class, PatientMatchKeys.textStartsWithPattern("Hôpital"));

        assertThat(String.join("\n", plan)).contains("idx_hospitals_folded_name");
    }

    @Test
    @DisplayName("V684: the typeahead's own query reads the folded-name index")
    void theTypeaheadQueryReadsTheFoldedNameIndex() {
        // Review of #1675: the repository's query itself, as Hibernate writes it, not a copy of its expression.
        // On a handful of rows the planner rightly walks the LOWER(name) index in the list's order; a register
        // of some size (fictitious centres, analysed) is what a selective typed prefix is answered on.
        jdbc.update("""
            INSERT INTO hospital.hospitals
            SELECT (jsonb_populate_record(NULL::hospital.hospitals, to_jsonb(h) || jsonb_build_object(
                'id', gen_random_uuid(), 'name', 'Centre de remplissage ' || g, 'code', 'FILL-' || g,
                'tenant_schema_name', NULL))).*
            FROM hospital.hospitals h, generate_series(1, 5000) g
            WHERE h.code = 'CPF-03'""");
        jdbc.execute("ANALYZE hospital.hospitals");
        String scans = "SELECT pg_stat_get_xact_numscans('hospital.idx_hospitals_folded_name'::regclass)";
        Long before = jdbc.queryForObject(scans, Long.class);
        assertThat(names(hospitals.searchHospitals("Hôpital", null, null, true, FIRST_PAGE).getContent()))
            .containsExactly("Hôpital Régional Fictif");
        assertThat(jdbc.queryForObject(scans, Long.class)).as("scans of the folded-name index").isGreaterThan(before);
    }

    @Test
    @DisplayName("V684: after V683 ran, the folded-name index is rebuilt on the name read in composed form")
    void theFoldedNameIndexIsRebuiltOnTheComposedName() {
        // The changelog applies V683 as it ran on develop, then V684: the upgrade path of a database that has
        // V683 already (review of #1679).
        String definition = jdbc.queryForObject("SELECT indexdef FROM pg_indexes WHERE schemaname = 'hospital'"
            + " AND indexname = 'idx_hospitals_folded_name'", String.class);
        assertThat(definition).containsIgnoringCase("normalize(name, NFC)").doesNotContain("\u0301");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM databasechangelog WHERE id IN"
            + " ('V683-hospital-folded-name-index', 'V684-hospital-folded-name-index-nfc')", Integer.class))
            .as("both changesets ran, in order").isEqualTo(2);
    }

    // ── Stored decomposed (review of #1675) ────────────────────────────────
    // PostgreSQL only: the stored text is read in composed form (normalize(…, NFC)); H2 has no such
    // function, so nfc() leaves the text as it is there.

    /** "é" written as "e" then U+0301, as a name pasted from some sources is stored. */
    private static final String E_ACUTE = "e\u0301";

    @Test
    void aHospitalStoredDecomposedIsFoundByItsComposedAndDecomposedForms() {
        hospital("Centre D" + E_ACUTE + "compos" + E_ACUTE + " Fictif", "DEC-06", "T" + E_ACUTE + "nado",
            "Kayes", FacilityType.HOSPITAL);
        em.flush();
        em.clear();
        String stored = "Centre D" + E_ACUTE + "compos" + E_ACUTE + " Fictif";
        for (String typed : List.of("centre decompose", "Centre Décomposé", "Centre D" + E_ACUTE + "compos" + E_ACUTE)) {
            assertThat(names(hospitals.searchHospitals(typed, null, null, true, FIRST_PAGE).getContent()))
                .as("the typeahead: %s", typed).containsExactly(stored);
        }
        assertThat(names(hospitals.findAllForFilters(null, null, "Ténado", null))).containsExactly(stored);
        assertThat(names(hospitals.findAllWithDepartments("decompose", null))).containsExactly(stored);
    }

    @Test
    void aNameWithALetterTheFoldKeepsIsFoundAsTypedWhenStoredDecomposed() {
        // "Ş" written as "S" then U+0327: composed, it is a letter the fold keeps, so it is matched as typed.
        String stored = "Clinique S\u0327ahin Fictive";
        hospital(stored, "DEC-08", "Ville", "Région", FacilityType.HOSPITAL);
        em.flush();
        em.clear();
        for (String typed : List.of("clinique şahin", "Clinique Şahin", "Clinique S\u0327ahin")) {
            assertThat(names(hospitals.searchHospitals(typed, null, null, true, FIRST_PAGE).getContent()))
                .as("the typeahead: %s", typed).containsExactly(stored);
        }
    }

    @Test
    void aProviderStoredDecomposedIsFoundByItsComposedForm() {
        Hospital pharmacy = hospital("Pharmacie D" + E_ACUTE + "compos" + E_ACUTE + "e Fictive", "DEC-07", "Ville",
            "Région", FacilityType.PHARMACY);
        verification(pharmacy, "Officine R" + E_ACUTE + "unie SARL", "K" + E_ACUTE + "dougou",
            ProviderVerificationStatus.VERIFIED);
        em.flush();
        em.clear();
        for (String typed : List.of("décomposée", "reunie", "KÉDOUGOU")) {
            assertThat(verifications.searchLatestByFacilityTypes(PROVIDERS, null,
                    com.example.hms.utility.PatientMatchKeys.textContainsPattern(typed), FIRST_PAGE).getContent())
                .as("the super-admin search: %s", typed)
                .extracting(ProviderVerification::getRccmNumber).containsExactly("RCCM-DEC-07");
        }
        assertThat(verifications.findDirectory(PROVIDERS,
                com.example.hms.utility.PatientMatchKeys.textContainsPattern("Décomposée"), FIRST_PAGE))
            .extracting(v -> v.getRccmNumber()).containsExactly("RCCM-DEC-07");
    }
}

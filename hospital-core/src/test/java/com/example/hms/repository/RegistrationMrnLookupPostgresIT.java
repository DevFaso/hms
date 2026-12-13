package com.example.hms.repository;

import com.example.hms.model.Patient;
import com.example.hms.model.PatientHospitalRegistration;
import com.example.hms.security.index.RegistrationMrnIndex;
import com.example.hms.security.index.UserIndexFixture.State;
import com.example.hms.security.rotation.IdentifierIndexRebuildService;
import com.example.hms.security.rotation.IdentifierIndexReport;
import com.example.hms.security.rotation.KeyRings;
import com.example.hms.service.AuditEventLogService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

/**
 * {@link RegistrationMrnLookupTest}, every case of it, on a real PostgreSQL built by the changelog
 * (V531): the lookups bind lists and flags that H2 accepts more readily than PostgreSQL does, and the
 * entry column and its two indexes are the migrated ones, which H2 does not have. The unique index on
 * the entry is what keeps one active registration per record number and hospital once the number is
 * stored encrypted.
 */
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(PatientIndexSearchTest.JpaConfig.class)
@DisplayName("Record number lookups, on PostgreSQL")
class RegistrationMrnLookupPostgresIT extends RegistrationMrnLookupTest {

    private static final String TABLE = "clinical.patient_hospital_registrations";

    // Started here, not by @Container: the context reads the URL before the Testcontainers extension runs.
    @SuppressWarnings("resource")
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
        .withDatabaseName("hms_registration_mrn")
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

    @Autowired private PlatformTransactionManager transactionManager;

    private UUID registerAlso(UUID patientId, com.example.hms.model.Hospital hospital, String mrn, boolean active) {
        Patient patient = patients.findById(patientId).orElseThrow();
        return registrations.saveAndFlush(PatientHospitalRegistration.builder().patient(patient).hospital(hospital)
            .mrn(mrn).registrationDate(LocalDate.of(2026, 9, 2)).active(active).build()).getId();
    }

    @Test
    @DisplayName("V531: the entry column and its two indexes exist, and the record number and the name are text")
    void theMigratedSchema() {
        List<String> text = jdbc.queryForList("""
            SELECT column_name FROM information_schema.columns
             WHERE table_schema = 'clinical' AND table_name = 'patient_hospital_registrations'
               AND data_type = 'text' AND column_name IN ('mrn', 'patient_name')
            """, String.class);
        assertThat(text).containsExactlyInAnyOrder("mrn", "patient_name");
        assertThat(jdbc.queryForObject("""
            SELECT character_maximum_length FROM information_schema.columns
             WHERE table_schema = 'clinical' AND table_name = 'patient_hospital_registrations'
               AND column_name = 'mrn_bidx'
            """, Integer.class)).isEqualTo(76);
        List<String> indexes = jdbc.queryForList("""
            SELECT indexdef FROM pg_indexes WHERE schemaname = 'clinical'
               AND tablename = 'patient_hospital_registrations' AND indexname LIKE '%mrn_bidx'
            """, String.class);
        assertThat(indexes).hasSize(2)
            .anySatisfy(index -> assertThat(index).contains("UNIQUE").contains("is_active = true"))
            .allSatisfy(index -> assertThat(index).contains("(hospital_id, mrn_bidx)"));
    }

    @ParameterizedTest
    @EnumSource(value = State.class, names = {"INDEXED", "ENCRYPTED"})
    @DisplayName("two active registrations at one hospital cannot hold the same record number, in any letter case")
    void oneActiveRegistrationPerRecordNumberAndHospital(State state) {
        given(state);
        String mrn = fixture.mrn(awa, here);

        assertThatThrownBy(() -> registerAlso(aminata, here, mrn.toLowerCase(), true))
            .as("another active registration with the number, in another letter case, at that hospital")
            .isInstanceOf(DataIntegrityViolationException.class);

        // The same number on a deactivated registration, and at another hospital, is no conflict.
        assertThat(registerAlso(aminata, here, mrn.toLowerCase(), false)).isNotNull();
        UUID atTheOther = registerAlso(awa, elsewhere, mrn, true);
        assertThat(jdbc.queryForObject("SELECT mrn_bidx FROM " + TABLE + " WHERE id = ?", String.class, atTheOther))
            .isEqualTo(RegistrationMrnIndex.entry(elsewhere.getId(), mrn)).isNotEqualTo(entry(awa, here));
    }

    @Test
    @DisplayName("the rebuild run fills the entries on the migrated table, and counts an entry already held as a conflict")
    void theRebuildRunOnTheMigratedTable() {
        given(State.INDEXED);
        String mrn = fixture.mrn(awa, here);
        // Written by something that does not index: no entry, and a second active row whose number
        // differs only by a blank after it (the old unique index tells them apart; the entry does not).
        jdbc.update("UPDATE " + TABLE + " SET mrn_bidx = NULL");
        jdbc.update("UPDATE " + TABLE + " SET mrn = ? WHERE patient_id = ? AND hospital_id = ?", mrn + " ", salif,
            here.getId());
        IdentifierIndexRebuildService rebuild = new IdentifierIndexRebuildService(jdbc, transactionManager,
            new KeyRings(null), mock(AuditEventLogService.class), 0, false);

        IdentifierIndexReport report = rebuild.run(1_000, null);

        IdentifierIndexReport.TableResult table = report.tables().stream()
            .filter(result -> TABLE.equals(result.table())).findFirst().orElseThrow();
        assertThat(table.indexed()).as("the two other rows").isEqualTo(2);
        assertThat(table.conflicts()).isEqualTo(1);
        assertThat(table.failed()).isZero();
        assertThat(report.outcome()).isEqualTo(IdentifierIndexReport.Outcome.INCOMPLETE);
        assertThat(report.toString()).doesNotContain(mrn);
        List<String> entries = jdbc.queryForList("SELECT mrn_bidx FROM " + TABLE
            + " WHERE hospital_id = ? ORDER BY mrn_bidx NULLS LAST", String.class, here.getId());
        assertThat(entries).containsExactly(RegistrationMrnIndex.entry(here.getId(), mrn), null);
    }
}

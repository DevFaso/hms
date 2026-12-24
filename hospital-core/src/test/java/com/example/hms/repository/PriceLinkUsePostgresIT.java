package com.example.hms.repository;

import com.example.hms.enums.AdmissionType;
import com.example.hms.enums.EncounterType;
import com.example.hms.enums.ImagingModality;
import com.example.hms.model.LabTestDefinition;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA r117 M-02: the uses the price list is checked against, on a real PostgreSQL built by Liquibase: one hospital's,
 * since a date, without the cancelled orders and without the visits that belong to a stay.
 */
@Testcontainers
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DisplayName("QA r117 M-02: what a hospital used, counted on PostgreSQL")
class PriceLinkUsePostgresIT {

    @Container
    @SuppressWarnings("resource")
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
        .withDatabaseName("hms_price_link_use")
        .withUsername("hms_test_user")
        .withPassword("hms_test_pass");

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

    private static final LocalDateTime SINCE = LocalDateTime.of(2026, 12, 1, 0, 0);
    private static final LocalDateTime WITHIN = SINCE.plusDays(3);
    private static final LocalDateTime BEFORE = SINCE.minusDays(3);

    @Autowired private PriceLinkUseRepository uses;
    @Autowired private PlatformTransactionManager transactionManager;
    @PersistenceContext private EntityManager entityManager;

    private final UUID hospital = UUID.randomUUID();
    private final UUID other = UUID.randomUUID();
    private final UUID test = UUID.randomUUID();

    /** Each kind once within the period, and once each: before it, at another hospital, cancelled. */
    @BeforeEach
    void seed() {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            entityManager.createNativeQuery("SET LOCAL session_replication_role = replica").executeUpdate();
            run("INSERT INTO lab.lab_test_definitions (id, test_code, name, hospital_id, is_active, created_at, updated_at)"
                + " VALUES (?1, 'GLY-TEST', 'Test', ?2, true, now(), now())", test, hospital);
            for (UUID at : List.of(hospital, other)) {
                for (LocalDateTime when : List.of(WITHIN, BEFORE)) {
                    everyKind(at, when, "COMPLETED", "RESULTED");
                }
            }
            order(hospital, WITHIN, "CANCELLED", "CANCELLED");
        });
    }

    @Test
    @DisplayName("one hospital, since the date, without what was cancelled")
    void countsOnlyWhatWasUsedHere() {
        assertThat(uses.endedStays(hospital, SINCE)).as("ended, and not cancelled").singleElement()
            .isEqualTo(new Object[]{AdmissionType.OBSERVATION, WITHIN, WITHIN.plusHours(6), 0L});
        assertThat(uses.countVisits(hospital, SINCE)).singleElement().satisfies(row -> {
            assertThat(row[0]).isEqualTo(EncounterType.OUTPATIENT);
            assertThat(row[4]).as("the visit that belongs to a stay is not a consultation").isEqualTo(1L);
        });
        assertThat(uses.countProcedures(hospital, SINCE)).singleElement()
            .isEqualTo(new Object[]{null, "Suture simple", 1L});
        assertThat(uses.countFreeTextImaging(hospital, SINCE)).singleElement()
            .isEqualTo(new Object[]{ImagingModality.XRAY, "Thorax", 1L});
        assertThat(uses.countLabTests(hospital, SINCE)).singleElement().satisfies(row -> {
            assertThat(((LabTestDefinition) row[0]).getId()).isEqualTo(test);
            assertThat(row[1]).isEqualTo(1L);
        });
    }

    private void everyKind(UUID at, LocalDateTime when, String orders, String labs) {
        stay(at, when, when.plusHours(6), "DISCHARGED");
        stay(at, when, null, "ACTIVE");
        stay(at, when, when.plusHours(1), "CANCELLED");
        visit(at, when, "NULL");
        visit(at, when, "gen_random_uuid()");
        order(at, when, orders, labs);
    }

    private void stay(UUID at, LocalDateTime in, LocalDateTime out, String status) {
        run("INSERT INTO public.admissions (id, patient_id, hospital_id, admitting_provider_id, admission_type, status,"
            + " acuity_level, admission_date_time, actual_discharge_date_time, chief_complaint, created_at, updated_at)"
            + " VALUES (?1, ?2, ?3, ?4, 'OBSERVATION', ?5, 'LEVEL_3_MAJOR', ?6, CAST(?7 AS timestamp), 'Test', now(), now())",
            UUID.randomUUID(), UUID.randomUUID(), at, UUID.randomUUID(), status, in, out == null ? null : out.toString());
    }

    private void visit(UUID at, LocalDateTime when, String stay) {
        UUID id = UUID.randomUUID();
        run("INSERT INTO clinical.encounters (id, patient_id, staff_id, hospital_id, assignment_id, encounter_type,"
            + " encounter_date, status, admission_id, code, version, created_at, updated_at) VALUES (?1, ?2, ?3, ?4, ?5,"
            + " 'OUTPATIENT', ?6, 'COMPLETED', " + stay + ", ?7, 0, now(), now())",
            id, UUID.randomUUID(), UUID.randomUUID(), at, UUID.randomUUID(), when, "ENC-" + id.toString().substring(0, 8));
    }

    private void order(UUID at, LocalDateTime when, String status, String labStatus) {
        run("INSERT INTO clinical.procedure_orders (id, patient_id, hospital_id, ordering_provider_id, procedure_name,"
            + " indication, urgency, status, ordered_at, created_at, updated_at)"
            + " VALUES (?1, ?2, ?3, ?4, 'Suture simple', 'Test', 'ROUTINE', ?5, ?6, now(), now())",
            UUID.randomUUID(), UUID.randomUUID(), at, UUID.randomUUID(), status, when);
        run("INSERT INTO clinical.imaging_orders (id, patient_id, hospital_id, modality, study_type, priority, status,"
            + " ordered_at, created_at, updated_at)"
            + " VALUES (?1, ?2, ?3, 'XRAY', 'Thorax', 'ROUTINE', ?4, ?5, now(), now())",
            UUID.randomUUID(), UUID.randomUUID(), at, status, when);
        run("INSERT INTO lab.lab_orders (id, hospital_id, patient_id, lab_test_definition_id, ordering_staff_id,"
            + " assignment_id, status, order_datetime, priority, clinical_indication, medical_necessity_note,"
            + " primary_diagnosis_code, order_channel, documentation_shared_with_lab, standing_order, created_at,"
            + " updated_at) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, 'ROUTINE', 'Test', 'Test', 'R73', 'PORTAL', false,"
            + " false, now(), now())",
            UUID.randomUUID(), at, UUID.randomUUID(), test, UUID.randomUUID(), UUID.randomUUID(), labStatus, when);
    }

    private void run(String sql, Object... values) {
        var insert = entityManager.createNativeQuery(sql);
        for (int i = 0; i < values.length; i++) {
            insert.setParameter(i + 1, values[i]);
        }
        insert.executeUpdate();
    }
}

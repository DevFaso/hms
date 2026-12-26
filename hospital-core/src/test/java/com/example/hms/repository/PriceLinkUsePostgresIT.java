package com.example.hms.repository;

import com.example.hms.enums.AdmissionType;
import com.example.hms.enums.ImagingModality;
import com.example.hms.model.Encounter;
import com.example.hms.model.LabTestDefinition;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.data.domain.Limit;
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
    private UUID billed;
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
        assertThat(uses.visitsBilledAConsultation(hospital, SINCE, Limit.of(10))).as("billed its consultation here, "
            + "with no service of its own, on an invoice that stands").singleElement().satisfies(row -> {
                assertThat(((Encounter) row[0]).getId()).isEqualTo(billed);
                assertThat(row[1]).isEqualTo("CS-CPN");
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
        visit(at, when);
        order(at, when, orders, labs);
    }

    private void stay(UUID at, LocalDateTime in, LocalDateTime out, String status) {
        run("INSERT INTO public.admissions (id, patient_id, hospital_id, admitting_provider_id, admission_type, status,"
            + " acuity_level, admission_date_time, actual_discharge_date_time, chief_complaint, created_at, updated_at)"
            + " VALUES (?1, ?2, ?3, ?4, 'OBSERVATION', ?5, 'LEVEL_3_MAJOR', ?6, CAST(?7 AS timestamp), 'Test', now(), now())",
            UUID.randomUUID(), UUID.randomUUID(), at, UUID.randomUUID(), status, in, out == null ? null : out.toString());
    }

    /** A visit billed its consultation; the same with a service recorded, with a cancelled invoice, with no such line, with one the cashier added. */
    private void visit(UUID at, LocalDateTime when) {
        UUID visit = encounter(at, when, "SENT", "CONSULTATION");
        if (at.equals(hospital) && when.equals(WITHIN)) {
            billed = visit;
        }
        UUID type = UUID.randomUUID();
        run("INSERT INTO clinical.visit_types (id, hospital_id, code, name, duration_minutes, patient_bookable, active, created_at,"
            + " updated_at) VALUES (?1, ?2, ?3, 'Suivi', 15, false, true, now(), now())", type, at, when.equals(WITHIN) ? "CS-CPN" : "AVANT");
        run("INSERT INTO clinical.appointment_slots (id, hospital_id, staff_id, department_id, visit_type_id, appointment_id, slot_date,"
            + " start_at, end_at, status, version, created_at, updated_at)"
            + " SELECT gen_random_uuid(), ?1, gen_random_uuid(), gen_random_uuid(), ?2, e.appointment_id, CAST(e.encounter_date AS date),"
            + " e.encounter_date, e.encounter_date + interval '15 minutes', 'BOOKED', 0, now(), now()"
            + " FROM clinical.encounters e WHERE e.id = ?3", at, type, visit);
        UUID treated = encounter(at, when, "SENT", "CONSULTATION");
        run("INSERT INTO clinical.encounter_treatments (id, encounter_id, treatment_id, performed_at, created_at,"
            + " updated_at) VALUES (?1, ?2, ?3, ?4, now(), now())", UUID.randomUUID(), treated, UUID.randomUUID(), when);
        encounter(at, when, "CANCELLED", "CONSULTATION");
        encounter(at, when, "SENT", "OTHER_SERVICE");
        // The checkout's own line, issued at 0 F with a reason, still counts.
        run("UPDATE billing.invoice_items SET override_reason = 'Acte gratuit' WHERE billing_invoice_id IN"
            + " (SELECT id FROM billing.billing_invoices WHERE encounter_id = ?1)", visit);
        // One the cashier typed does not, even once its reason is gone (overridden, then back at the price list).
        UUID byHand = encounter(at, when, "SENT", "CONSULTATION");
        run("UPDATE billing.invoice_items SET added_by_hand = true WHERE billing_invoice_id IN"
            + " (SELECT id FROM billing.billing_invoices WHERE encounter_id = ?1)", byHand);
    }

    private UUID encounter(UUID at, LocalDateTime when, String invoiceStatus, String category) {
        UUID id = UUID.randomUUID();
        UUID booking = UUID.randomUUID();
        UUID clinician = UUID.randomUUID();
        run("INSERT INTO hospital.staff (id, user_id, hospital_id, assignment_id, active, employment_type, job_title,"
            + " created_at, updated_at) VALUES (?1, ?2, ?3, ?4, true, 'FULL_TIME', 'DOCTOR', now(), now())",
            clinician, UUID.randomUUID(), at, UUID.randomUUID());
        run("INSERT INTO clinical.appointments (id, patient_id, staff_id, hospital_id, department_id, assignment_id,"
            + " appointment_date, start_time, end_time, status, pre_checked_in, created_at, updated_at)"
            + " VALUES (?1, ?2, ?3, ?4, ?5, ?6, CAST(?7 AS date), '09:00', '09:15', 'COMPLETED', false, now(), now())",
            booking, UUID.randomUUID(), clinician, at, UUID.randomUUID(), UUID.randomUUID(), when);
        run("INSERT INTO clinical.encounters (id, patient_id, staff_id, hospital_id, assignment_id, encounter_type,"
            + " encounter_date, status, appointment_id, code, version, created_at, updated_at) VALUES (?1, ?2, ?3, ?4,"
            + " ?5, 'OUTPATIENT', ?6, 'COMPLETED', ?7, ?8, 0, now(), now())",
            id, UUID.randomUUID(), clinician, at, UUID.randomUUID(), when, booking, "ENC-" + id.toString().substring(0, 8));
        UUID invoice = UUID.randomUUID();
        run("INSERT INTO billing.billing_invoices (id, patient_id, hospital_id, encounter_id, invoice_number, invoice_date,"
            + " due_date, total_amount, amount_paid, status, check_in_copay, created_at, updated_at)"
            + " VALUES (?1, ?2, ?3, ?4, ?5, current_date, current_date, 0, 0, ?6, false, now(), now())",
            invoice, UUID.randomUUID(), at, id, "T-" + invoice.toString().substring(0, 8), invoiceStatus);
        run("INSERT INTO billing.invoice_items (id, billing_invoice_id, item_description, quantity, item_category,"
            + " unit_price, total_price, assignment_id, price_source, coverage_category, created_at, updated_at)"
            + " VALUES (?1, ?2, 'Consultation', 1, 'SERVICE', 0, 0, ?3, 'UNPRICED', ?4, now(), now())",
            UUID.randomUUID(), invoice, UUID.randomUUID(), category);
        return id;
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

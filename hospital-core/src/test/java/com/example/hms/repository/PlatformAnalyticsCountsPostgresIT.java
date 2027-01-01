package com.example.hms.repository;

import com.example.hms.model.Encounter;
import com.example.hms.payload.dto.analytics.PlatformAnalyticsDTO;
import com.example.hms.service.impl.PlatformAnalyticsServiceImpl;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.data.domain.PageRequest;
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

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA CX-002 / CX-003 (round 33) on a real PostgreSQL built by Liquibase: the
 * super-admin analytics, through the real service and every grouped query it
 * runs. Hospital A has three staff (one of them inactive) plus one on a deleted
 * account, and fourteen departments, more than the ten the table used to stop
 * at; a department of hospital B bears the same name as one of A's. The staff
 * count is held to {@code GET /staff/hospital/{id}}'s own query, the number
 * Codex compared with.
 */
@Testcontainers
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DisplayName("CX-002 / CX-003: the analytics count real rows on PostgreSQL")
class PlatformAnalyticsCountsPostgresIT {

    @Container
    @SuppressWarnings("resource")
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
        .withDatabaseName("hms_platform_analytics")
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

    private static final int DEPARTMENTS_AT_A = 14;
    private static final int TREND_DAYS = 3;

    @Autowired private PatientRepository patients;
    @Autowired private PatientHospitalRegistrationRepository registrations;
    @Autowired private AppointmentRepository appointments;
    @Autowired private EncounterRepository encounters;
    @Autowired private BillingInvoiceRepository invoices;
    @Autowired private LabOrderRepository labOrders;
    @Autowired private PrescriptionRepository prescriptions;
    @Autowired private UserRepository users;
    @Autowired private HospitalRepository hospitals;
    @Autowired private DepartmentRepository departments;
    @Autowired private StaffRepository staff;
    @Autowired private PlatformTransactionManager transactionManager;
    @PersistenceContext private EntityManager entityManager;

    private final UUID hospitalA = UUID.randomUUID();
    private final UUID hospitalB = UUID.randomUUID();
    private final UUID busyDepartment = UUID.randomUUID();
    private final UUID quietDepartment = UUID.randomUUID();
    private final UUID patient = UUID.randomUUID();
    private final List<UUID> staffRows = new ArrayList<>();
    private final List<UUID> userRows = new ArrayList<>();
    private final List<UUID> assignmentRows = new ArrayList<>();
    private final List<UUID> departmentRows = new ArrayList<>();
    private final List<UUID> encounterRows = new ArrayList<>();
    private final List<UUID> appointmentRows = new ArrayList<>();
    private String tag;

    @BeforeEach
    void seed() {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            entityManager.createNativeQuery("SET LOCAL session_replication_role = replica").executeUpdate();
            tag = UUID.randomUUID().toString().substring(0, 8);
            hospital(hospitalA, "A");
            hospital(hospitalB, "B");

            staffMember(hospitalA, true, false);
            staffMember(hospitalA, true, false);
            staffMember(hospitalA, false, false);
            staffMember(hospitalA, true, true);
            staffMember(hospitalB, true, false);

            department(busyDepartment, hospitalA, "Urgences");
            department(quietDepartment, hospitalA, "Service 1");
            for (int i = 2; i < DEPARTMENTS_AT_A; i++) {
                department(UUID.randomUUID(), hospitalA, "Service " + i);
            }
            department(UUID.randomUUID(), hospitalB, "Urgences");

            entityManager.createNativeQuery("""
                INSERT INTO clinical.patients (id, user_id, hospital_id, first_name, last_name, date_of_birth,
                    phone_number_primary, is_active, created_at, updated_at)
                VALUES (:id, :u, :h, 'Awa', 'Kaboré', DATE '1990-06-15', :phone, true, now(), now())
                """).setParameter("id", patient).setParameter("u", UUID.randomUUID()).setParameter("h", hospitalA)
                .setParameter("phone", "+226 70 " + tag).executeUpdate();
            // QA R117-P-01: a patient counts where they are registered, not at the first hospital on their row.
            entityManager.createNativeQuery("""
                INSERT INTO clinical.patient_hospital_registrations (id, patient_id, hospital_id, mrn, is_active, stay_status,
                    registration_date, created_at, updated_at)
                VALUES (gen_random_uuid(), :p, :h, :mrn, true, 'REGISTERED', CURRENT_DATE, now(), now())
                """).setParameter("p", patient).setParameter("h", hospitalA).setParameter("mrn", "PA-" + tag).executeUpdate();

            LocalDateTime today = LocalDate.now().atTime(9, 0);
            encounter(busyDepartment, "COMPLETED", null, today);
            encounter(busyDepartment, "IN_PROGRESS", "a visit note", today.minusDays(1));
            // An anchor is not a visit (QA D791), and a visit before the window is not in the trend.
            encounter(busyDepartment, "COMPLETED", Encounter.PRESCRIPTION_ANCHOR_NOTE, today);
            encounter(busyDepartment, "COMPLETED", null, today.minusDays(TREND_DAYS + 5L));

            appointment(busyDepartment, LocalDate.now());
            // Before the window: in the totals, not in the trend. No visit, so the busy department sorts first.
            appointment(quietDepartment, LocalDate.now().minusDays(TREND_DAYS + 5L));
        });
    }

    @AfterEach
    void clear() {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            entityManager.createNativeQuery("SET LOCAL session_replication_role = replica").executeUpdate();
            delete("clinical.appointments", appointmentRows);
            delete("clinical.encounters", encounterRows);
            entityManager.createNativeQuery("DELETE FROM clinical.patient_hospital_registrations WHERE patient_id = :p")
                .setParameter("p", patient).executeUpdate();
            delete("clinical.patients", List.of(patient));
            delete("hospital.departments", departmentRows);
            delete("hospital.staff", staffRows);
            delete("security.user_role_hospital_assignment", assignmentRows);
            delete("security.users", userRows);
            delete("hospital.hospitals", List.of(hospitalA, hospitalB));
        });
    }

    private PlatformAnalyticsDTO analytics() {
        return analytics(null);
    }

    private PlatformAnalyticsDTO analytics(UUID hospital) {
        return new TransactionTemplate(transactionManager).execute(status -> new PlatformAnalyticsServiceImpl(
            patients, registrations, appointments, encounters, invoices, labOrders, prescriptions, users, hospitals,
            departments, staff).getAnalytics(TREND_DAYS, hospital));
    }

    @Test
    @DisplayName("QA analytics-scope: with a hospital chosen, every figure is that hospital's own")
    void everyFigureFollowsTheChosenHospital() {
        PlatformAnalyticsDTO atA = analytics(hospitalA);
        PlatformAnalyticsDTO atB = analytics(hospitalB);
        PlatformAnalyticsDTO platform = analytics();

        assertThat(atA.getHospitalId()).isEqualTo(hospitalA);
        assertThat(platform.getHospitalId()).isNull();

        // Hospital A holds the patient, the three visits (the anchor left out) and the two appointments.
        assertThat(atA.getTotalPatients()).isEqualTo(1);
        assertThat(atA.getTotalEncounters()).isEqualTo(3);
        assertThat(atA.getTotalAppointments()).isEqualTo(2);
        assertThat(atA.getTotalUsers()).as("four accounts assigned at A, one of them deleted").isEqualTo(3);
        assertThat(atA.getTotalInvoices()).isZero();
        assertThat(atA.getTotalLabOrders()).isZero();
        assertThat(atA.getTotalPrescriptions()).isZero();
        assertThat(atA.getEncountersByStatus()).containsOnly(
            java.util.Map.entry("COMPLETED", 2L), java.util.Map.entry("IN_PROGRESS", 1L));
        assertThat(atA.getAppointmentsByStatus()).containsOnly(java.util.Map.entry("SCHEDULED", 2L));
        assertThat(atA.getInvoicesByStatus()).isEmpty();
        assertThat(atA.getEncounterTrend().get(TREND_DAYS - 1).getCount()).isEqualTo(1);
        assertThat(atA.getAppointmentTrend().get(TREND_DAYS - 1).getCount()).isEqualTo(1);
        assertThat(atA.getPatientRegistrationTrend().get(TREND_DAYS - 1).getCount()).isEqualTo(1);
        assertThat(atA.getDepartmentUtilization()).as("A's departments, and no other hospital's")
            .hasSize(DEPARTMENTS_AT_A)
            .allSatisfy(d -> assertThat(departmentRows).contains(d.getDepartmentId()));
        assertThat(atA.getHospitalMetrics()).singleElement().satisfies(row -> {
            assertThat(row.getHospitalId()).isEqualTo(hospitalA);
            assertThat(row.getPatientCount()).isEqualTo(1);
            assertThat(row.getAppointmentCount()).isEqualTo(2);
            assertThat(row.getStaffCount()).isEqualTo(3);
        });

        // Hospital B has one staff member and one department: nothing of A's is shown under its name.
        assertThat(atB.getTotalPatients()).isZero();
        assertThat(atB.getTotalEncounters()).isZero();
        assertThat(atB.getTotalAppointments()).isZero();
        assertThat(atB.getTotalUsers()).isEqualTo(1);
        assertThat(atB.getEncountersByStatus()).isEmpty();
        assertThat(atB.getAppointmentsByStatus()).isEmpty();
        assertThat(atB.getEncounterTrend()).hasSize(TREND_DAYS).allSatisfy(p -> assertThat(p.getCount()).isZero());
        assertThat(atB.getAppointmentTrend()).allSatisfy(p -> assertThat(p.getCount()).isZero());
        assertThat(atB.getPatientRegistrationTrend()).allSatisfy(p -> assertThat(p.getCount()).isZero());
        assertThat(atB.getDepartmentUtilization()).singleElement()
            .satisfies(d -> assertThat(d.getEncounterCount()).isZero());
        assertThat(atB.getHospitalMetrics()).singleElement().satisfies(row -> {
            assertThat(row.getHospitalId()).isEqualTo(hospitalB);
            assertThat(row.getPatientCount()).isZero();
            assertThat(row.getStaffCount()).isEqualTo(1);
        });

        // The platform view still counts every hospital, and the one network-wide figure is the same in all three.
        assertThat(platform.getTotalPatients()).isGreaterThanOrEqualTo(atA.getTotalPatients() + atB.getTotalPatients());
        assertThat(platform.getTotalEncounters()).isGreaterThanOrEqualTo(3);
        assertThat(platform.getTotalUsers()).isGreaterThanOrEqualTo(5);
        assertThat(platform.getHospitalMetrics()).hasSizeGreaterThanOrEqualTo(2);
        assertThat(atA.getActiveHospitals()).isEqualTo(platform.getActiveHospitals()).isEqualTo(atB.getActiveHospitals());
    }

    @Test
    @DisplayName("a hospital's registration trend counts the day the patient registered there, not the day the record was created")
    void aHospitalsRegistrationTrendReadsItsOwnRegistrations() {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            entityManager.createNativeQuery("SET LOCAL session_replication_role = replica").executeUpdate();
            // The record was created at A before the window; the patient registers at B today.
            entityManager.createNativeQuery("UPDATE clinical.patients SET created_at = now() - INTERVAL '30 days' WHERE id = :p")
                .setParameter("p", patient).executeUpdate();
            entityManager.createNativeQuery("""
                UPDATE clinical.patient_hospital_registrations SET registration_date = CURRENT_DATE - 30
                WHERE patient_id = :p AND hospital_id = :h
                """).setParameter("p", patient).setParameter("h", hospitalA).executeUpdate();
            registrationAt(hospitalB, "PB-" + tag);
        });

        PlatformAnalyticsDTO atB = analytics(hospitalB);
        assertThat(atB.getTotalPatients()).isEqualTo(1);
        assertThat(atB.getPatientRegistrationTrend().get(TREND_DAYS - 1).getCount()).as("registered at B today").isEqualTo(1);
        assertThat(atB.getPatientRegistrationTrend().get(0).getCount()).isZero();

        PlatformAnalyticsDTO atA = analytics(hospitalA);
        assertThat(atA.getTotalPatients()).isEqualTo(1);
        assertThat(atA.getPatientRegistrationTrend()).as("registered at A a month ago: nothing in the window")
            .allSatisfy(p -> assertThat(p.getCount()).isZero());

        // The registration at B is deactivated: the patient leaves B's total, the day it happened stays on the trend.
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> entityManager.createNativeQuery("""
            UPDATE clinical.patient_hospital_registrations SET is_active = false WHERE patient_id = :p AND hospital_id = :h
            """).setParameter("p", patient).setParameter("h", hospitalB).executeUpdate());
        PlatformAnalyticsDTO afterLeaving = analytics(hospitalB);
        assertThat(afterLeaving.getTotalPatients()).isZero();
        assertThat(afterLeaving.getPatientRegistrationTrend().get(TREND_DAYS - 1).getCount()).isEqualTo(1);
    }

    private void registrationAt(UUID hospital, String mrn) {
        entityManager.createNativeQuery("""
            INSERT INTO clinical.patient_hospital_registrations (id, patient_id, hospital_id, mrn, is_active, stay_status,
                registration_date, created_at, updated_at)
            VALUES (gen_random_uuid(), :p, :h, :mrn, true, 'REGISTERED', CURRENT_DATE, now(), now())
            """).setParameter("p", patient).setParameter("h", hospital).setParameter("mrn", mrn).executeUpdate();
    }

    private PlatformAnalyticsDTO.HospitalMetric metricOf(PlatformAnalyticsDTO result, UUID hospital) {
        return result.getHospitalMetrics().stream().filter(m -> hospital.equals(m.getHospitalId())).findFirst()
            .orElseThrow();
    }

    @Test
    @DisplayName("staff per hospital equals what GET /staff/hospital/{id} counts")
    void staffCountIsTheHospitalPagesCount() {
        PlatformAnalyticsDTO result = analytics();

        for (UUID hospital : List.of(hospitalA, hospitalB)) {
            long scoped = staff.findByHospitalIdExcludingDeletedUsers(hospital, PageRequest.of(0, 1)).getTotalElements();
            assertThat(metricOf(result, hospital).getStaffCount()).as("analytics against the hospital's page")
                .isEqualTo(scoped).isPositive();
        }
        assertThat(metricOf(result, hospitalA).getStaffCount()).isEqualTo(3);
        assertThat(metricOf(result, hospitalB).getStaffCount()).isEqualTo(1);
        assertThat(metricOf(result, hospitalA).getPatientCount()).isEqualTo(1);
        assertThat(metricOf(result, hospitalA).getAppointmentCount()).isEqualTo(2);
    }

    @Test
    @DisplayName("every department is listed, with its real visits; a department with none is a true zero")
    void everyDepartmentWithItsRealCounts() {
        PlatformAnalyticsDTO result = analytics();

        List<PlatformAnalyticsDTO.DepartmentUtilization> ours = result.getDepartmentUtilization().stream()
            .filter(d -> departmentRows.contains(d.getDepartmentId())).toList();
        assertThat(ours).as("nothing is cut at ten").hasSize(DEPARTMENTS_AT_A + 1);
        PlatformAnalyticsDTO.DepartmentUtilization busy = ours.get(0);
        assertThat(busy.getDepartmentId()).isEqualTo(busyDepartment);
        assertThat(busy.getEncounterCount()).as("three visits, the anchor left out").isEqualTo(3);
        assertThat(busy.getAppointmentCount()).isEqualTo(1);
        assertThat(ours.stream().filter(d -> "Urgences".equals(d.getDepartmentName()))
            .map(PlatformAnalyticsDTO.DepartmentUtilization::getHospitalName).distinct())
            .as("two hospitals' Urgences are told apart").hasSize(2);
        assertThat(ours.subList(1, ours.size()))
            .allSatisfy(d -> assertThat(d.getEncounterCount()).isZero());
    }

    @Test
    @DisplayName("the status breakdowns and the three trends run on PostgreSQL and hold real counts")
    void breakdownsAndTrendsAreReal() {
        PlatformAnalyticsDTO result = analytics();

        assertThat(result.getEncountersByStatus()).containsEntry("IN_PROGRESS", 1L).containsEntry("COMPLETED", 2L);
        assertThat(result.getAppointmentsByStatus()).containsEntry("SCHEDULED", 2L);
        assertThat(result.getInvoicesByStatus()).isNotNull();

        LocalDate today = LocalDate.now();
        assertThat(result.getEncounterTrend()).hasSize(TREND_DAYS);
        assertThat(result.getEncounterTrend().get(TREND_DAYS - 1).getDate()).isEqualTo(today);
        assertThat(result.getEncounterTrend().get(TREND_DAYS - 1).getCount()).as("today, the anchor left out").isEqualTo(1);
        assertThat(result.getEncounterTrend().get(TREND_DAYS - 2).getCount()).as("yesterday").isEqualTo(1);
        assertThat(result.getEncounterTrend().get(0).getCount()).isZero();
        assertThat(result.getAppointmentTrend()).hasSize(TREND_DAYS);
        assertThat(result.getAppointmentTrend().get(TREND_DAYS - 1).getCount()).isEqualTo(1);
        assertThat(result.getPatientRegistrationTrend()).hasSize(TREND_DAYS);
        assertThat(result.getPatientRegistrationTrend().get(TREND_DAYS - 1).getCount()).isPositive();
    }

    private void hospital(UUID id, String suffix) {
        entityManager.createNativeQuery("""
            INSERT INTO hospital.hospitals (id, code, name, active, created_at, updated_at)
            VALUES (:id, :code, :name, true, now(), now())
            """).setParameter("id", id).setParameter("code", "CX2-" + tag + suffix)
            .setParameter("name", "Hôpital CX2 " + tag + suffix).executeUpdate();
    }

    private void staffMember(UUID hospital, boolean active, boolean accountDeleted) {
        UUID user = UUID.randomUUID();
        String handle = "cx2-" + user;
        entityManager.createNativeQuery("""
            INSERT INTO security.users (id, username, password_hash, email, phone_number, is_active, is_deleted,
                force_password_change, created_at, updated_at)
            VALUES (:id, :username, 'x', :email, :phone, true, :deleted, false, now(), now())
            """).setParameter("id", user).setParameter("username", handle).setParameter("email", handle + "@example.test")
            .setParameter("phone", "+226" + Math.abs(handle.hashCode())).setParameter("deleted", accountDeleted)
            .executeUpdate();
        userRows.add(user);
        // The staff read inner-joins the assignment and its role (fk_staff_assignment holds it in production).
        UUID assignment = UUID.randomUUID();
        entityManager.createNativeQuery("""
            INSERT INTO security.user_role_hospital_assignment (id, user_id, role_id, hospital_id, is_active,
                assigned_at, created_at, updated_at)
            VALUES (:id, :u, (SELECT r.id FROM security.roles r ORDER BY r.id LIMIT 1), :h, true, now(), now(), now())
            """).setParameter("id", assignment).setParameter("u", user).setParameter("h", hospital).executeUpdate();
        assignmentRows.add(assignment);
        UUID row = UUID.randomUUID();
        entityManager.createNativeQuery("""
            INSERT INTO hospital.staff (id, user_id, hospital_id, assignment_id, active, employment_type, job_title,
                created_at, updated_at)
            VALUES (:id, :u, :h, :a, :active, 'FULL_TIME', 'DOCTOR', now(), now())
            """).setParameter("id", row).setParameter("u", user).setParameter("h", hospital)
            .setParameter("a", assignment).setParameter("active", active).executeUpdate();
        staffRows.add(row);
    }

    private void department(UUID id, UUID hospital, String name) {
        entityManager.createNativeQuery("""
            INSERT INTO hospital.departments (id, hospital_id, assignment_id, code, email, name, is_active,
                created_at, updated_at)
            VALUES (:id, :h, :a, :code, 'dept@example.test', :name, true, now(), now())
            """).setParameter("id", id).setParameter("h", hospital).setParameter("a", UUID.randomUUID())
            .setParameter("code", id.toString().substring(0, 12)).setParameter("name", name).executeUpdate();
        departmentRows.add(id);
    }

    private void encounter(UUID department, String encounterStatus, String notes, LocalDateTime at) {
        UUID id = UUID.randomUUID();
        entityManager.createNativeQuery("""
            INSERT INTO clinical.encounters (id, patient_id, staff_id, hospital_id, department_id, assignment_id, code,
                encounter_type, status, encounter_date, notes, created_at, updated_at)
            VALUES (:id, :p, :s, :h, :d, :a, :code, 'CONSULTATION', :status, :at, CAST(:notes AS text), now(), now())
            """).setParameter("id", id).setParameter("p", patient).setParameter("s", staffRows.get(0))
            .setParameter("h", hospitalA).setParameter("d", department).setParameter("a", UUID.randomUUID())
            .setParameter("code", "ENC-" + id.toString().substring(0, 12)).setParameter("status", encounterStatus)
            .setParameter("at", at).setParameter("notes", notes).executeUpdate();
        encounterRows.add(id);
    }

    private void appointment(UUID department, LocalDate day) {
        UUID id = UUID.randomUUID();
        entityManager.createNativeQuery("""
            INSERT INTO clinical.appointments (id, patient_id, staff_id, hospital_id, department_id, assignment_id,
                appointment_date, start_time, end_time, status, pre_checked_in, created_at, updated_at)
            VALUES (:id, :p, :s, :h, :d, :a, :day, TIME '09:00', TIME '09:30', 'SCHEDULED', false, now(), now())
            """).setParameter("id", id).setParameter("p", patient).setParameter("s", staffRows.get(0))
            .setParameter("h", hospitalA).setParameter("d", department).setParameter("a", UUID.randomUUID())
            .setParameter("day", day).executeUpdate();
        appointmentRows.add(id);
    }

    private void delete(String table, List<UUID> ids) {
        entityManager.createNativeQuery("DELETE FROM " + table + " WHERE id IN (:ids)")
            .setParameter("ids", ids).executeUpdate();
    }

    @Autowired private org.springframework.jdbc.core.JdbcTemplate jdbc;

    @Test
    void overagesAreReportedWithoutBlockingNewModulesStaffOrHospitalMoves() {
        var access = new com.example.hms.service.subscription.HospitalPlanAccess(jdbc);
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            status.setRollbackOnly();
            assertThat(access.summary(hospitalA).name()).isNull();
            access.remember(hospitalA, "imaging", null);
            UUID organizationId = UUID.randomUUID();
            UUID plan = UUID.randomUUID();
            jdbc.update("""
                insert into hospital.organizations(id, name, code, type, active, created_at, updated_at)
                values (?, 'Fixture', ?, 'HOSPITAL_CHAIN', true, now(), now())
                """, organizationId, tag);
            jdbc.update("update hospital.hospitals set organization_id = ? where id = ?", organizationId, hospitalA);
            jdbc.update("""
                insert into platform.subscription_plans(id, name, tier_code, feature_keys, included_seats)
                values (?, 'Test', ?, 'lab', 1)
                """, plan, tag);
            jdbc.update("""
                insert into platform.organization_subscriptions(id, organization_id, plan_id, seat_limit)
                values (?, ?, ?, 1)
                """, UUID.randomUUID(), organizationId, plan);
            var summary = access.summary(hospitalA);
            assertThat(summary.used()).isEqualTo(2);
            assertThat(summary.allowed()).isOne();
            assertThat(summary.retained()).contains("imaging");
            assertThat(access.summary(hospitalB).name()).isNull();
            access.recordUse(hospitalA, "emergency");
            access.recordUse(hospitalA, "pharmacy");
            access.recordUse(hospitalA, "lab");
            assertThat(access.summary(hospitalA).retained()).containsExactly("emergency", "imaging", "pharmacy");
            assertThat(jdbc.queryForList("select module_key from platform.out_of_plan_usage where hospital_id = ?",
                String.class, hospitalA)).containsExactlyInAnyOrder("emergency", "pharmacy");
            jdbc.update("update hospital.staff set active = true where id = ?", staffRows.get(2));
            assertThat(access.summary(hospitalA).used()).isEqualTo(3);
            jdbc.update("update hospital.hospitals set organization_id = ? where id = ?", organizationId, hospitalB);
            assertThat(access.summary(hospitalB).used()).isEqualTo(4);
            assertThat(access.summary(hospitalB).allowed()).isOne();

            // R115-P4b-M1: the platform reads the same overage for every organisation, no hospital picked.
            // Earlier activity must not contribute to the current subscription, even on the same plan.
            jdbc.update("""
                insert into platform.out_of_plan_usage(hospital_id, module_key, plan_name, occurred_at)
                values (?, 'imaging', 'Test', current_timestamp - interval '1 day')
                """, hospitalA);
            var fixture = access.organizations().stream()
                .filter(row -> row.organizationId().equals(organizationId)).findFirst().orElseThrow();
            assertThat(fixture.planName()).isEqualTo("Test");
            assertThat(fixture.used()).isEqualTo(4);
            assertThat(fixture.allowed()).isOne();
            var atHospitalA = fixture.hospitals().stream()
                .filter(row -> row.hospitalId().equals(hospitalA)).findFirst().orElseThrow();
            assertThat(atHospitalA.outOfPlan())
                .extracting(com.example.hms.service.subscription.HospitalPlanAccess.ModuleUse::module)
                .containsExactly("emergency", "imaging", "pharmacy");
            assertThat(atHospitalA.outOfPlan())
                .extracting(com.example.hms.service.subscription.HospitalPlanAccess.ModuleUse::uses)
                .containsExactly(1L, 0L, 1L);
            assertThat(atHospitalA.outOfPlan().get(0).lastUsedAt()).isNotNull();
            assertThat(atHospitalA.outOfPlan().get(1).lastUsedAt()).isNull();
            assertThat(fixture.hospitals()).isNotEmpty();
            assertThat(fixture.hospitals().stream()
                .flatMap(row -> row.outOfPlan().stream())
                .map(com.example.hms.service.subscription.HospitalPlanAccess.ModuleUse::module))
                .isNotEmpty().doesNotContain("lab");
        });
    }
}

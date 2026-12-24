package com.example.hms.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.enums.LabOrderStatus;
import com.example.hms.model.Appointment;
import com.example.hms.model.LabOrder;
import com.example.hms.service.support.ClinicianBookings;
import com.example.hms.service.support.StaffRecords;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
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

/**
 * Review of #1772, on PostgreSQL built by Liquibase (V743): a person has one staff record per hospital, and what reads
 * an account, or a record's account, still answers once.
 */
@Testcontainers
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import(com.example.hms.security.EncryptionKeyHolder.class)
@org.junit.jupiter.api.Timeout(180)
class StaffRecordPerHospitalPostgresIT {

    @Container
    @SuppressWarnings("resource")
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
        .withDatabaseName("hms_staff_record")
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

    @Autowired private StaffRepository staff;
    @Autowired private UserRepository users;
    @Autowired private AppointmentRepository appointments;
    @Autowired private LabOrderRepository labOrders;
    @Autowired private LabResultRepository labResults;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactions;

    private UUID hospitalA;
    private UUID hospitalB;
    private UUID person;
    private UUID atA;
    private UUID atB;

    @BeforeEach
    void seed() {
        hospitalA = hospital();
        hospitalB = hospital();
        person = account();
        atA = record(person, hospitalA, "LIC-" + tag(person), 2);
        atB = record(person, hospitalB, "LIC-" + tag(person), 1);
    }

    private static String tag(UUID id) {
        return id.toString().substring(0, 8);
    }

    /** Rows whose foreign keys say nothing here are written with the constraint triggers off. */
    private void seeded(Runnable inserts) {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            jdbc.execute("SET LOCAL session_replication_role = replica");
            inserts.run();
        });
    }

    private UUID hospital() {
        UUID id = UUID.randomUUID();
        seeded(() -> jdbc.update("""
            INSERT INTO hospital.hospitals (id, code, name, active, created_at, updated_at)
            VALUES (?, ?, ?, true, now(), now())
            """, id, "REC-" + tag(id), "Hopital " + tag(id)));
        return id;
    }

    private UUID account() {
        User user = User.builder().username("fiche" + tag(UUID.randomUUID())).passwordHash("hash")
            .firstName("Fiche").lastName("Test").isActive(true).build();
        return users.saveAndFlush(user).getId();
    }

    private UUID record(UUID user, UUID hospital, String licence, int daysAgo) {
        UUID id = UUID.randomUUID();
        seeded(() -> jdbc.update("""
            INSERT INTO hospital.staff (id, user_id, hospital_id, assignment_id, license_number, active,
                employment_type, job_title, created_at, updated_at)
            VALUES (?, ?, ?, ?, ?, true, 'FULL_TIME', 'DOCTOR', now() - make_interval(days => ?), now())
            """, id, user, hospital, UUID.randomUUID(), licence, daysAgo));
        return id;
    }

    @Test
    @DisplayName("one record per hospital: a second hospital is accepted, a second record at the same one is not")
    void oneRecordPerHospital() {
        assertThat(staff.findByUserId(person)).extracting(Staff::getId).containsExactlyInAnyOrder(atA, atB);

        assertThatThrownBy(() -> record(person, hospitalA, null, 0))
            .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("uq_staff_user_hospital");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM pg_indexes WHERE schemaname = 'hospital' "
            + "AND indexname IN ('uq_staff_user_id', 'uq_staff_user')", Integer.class)).isZero();
    }

    @Test
    @DisplayName("each hospital finds its own record, and the licence, the same on both, names one person")
    void eachHospitalFindsItsOwn() {
        assertThat(StaffRecords.at(staff, person, hospitalA)).map(Staff::getId).contains(atA);
        assertThat(StaffRecords.at(staff, person, hospitalB)).map(Staff::getId).contains(atB);
        assertThat(StaffRecords.at(staff, person, null)).map(Staff::getId).contains(atA);
        String licence = "LIC-" + tag(person);
        assertThat(staff.findUserIdByLicense(licence)).contains(person);
        assertThat(staff.existsByLicenseNumberAndUserIdNot(licence, person)).isFalse();
        assertThat(staff.existsByLicenseNumberAndUserIdNot(licence, UUID.randomUUID())).isTrue();
    }

    @Test
    @DisplayName("the account read alone, in the directory or through one of its records is one account, with both records")
    void theAccountIsStillOne() {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            User account = users.findByIdWithRolesAndProfiles(person).orElseThrow();
            assertThat(account.getStaffRecords()).extracting(Staff::getId).containsExactlyInAnyOrder(atA, atB);
        });
        assertThat(users.findAllPaged(false, false, false, UserRepository.DIRECTORY_UNSCOPED, PageRequest.of(0, 200))
            .getContent()).extracting(User::getId).filteredOn(person::equals).hasSize(1);
        new TransactionTemplate(transactions).executeWithoutResult(status ->
            assertThat(staff.findById(atB).orElseThrow().getUser().getId()).isEqualTo(person));
    }

    private UUID booking(UUID staffId, UUID hospital, LocalDate day, String from, String to) {
        UUID id = UUID.randomUUID();
        seeded(() -> jdbc.update("""
            INSERT INTO clinical.appointments (id, patient_id, staff_id, hospital_id, department_id, assignment_id,
                appointment_date, start_time, end_time, status, pre_checked_in, created_at, updated_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?::time, ?::time, 'SCHEDULED', false, now(), now())
            """, id, UUID.randomUUID(), staffId, hospital, UUID.randomUUID(), UUID.randomUUID(), day, from, to));
        return id;
    }

    private java.util.List<Appointment> bookedOn(UUID staffId, LocalDate day) {
        return new TransactionTemplate(transactions).execute(status ->
            ClinicianBookings.onDay(appointments, staffId, day));
    }

    @Test
    @DisplayName("review of #1788: a booking at one hospital takes the time at the other, on its own clock, and shows nothing else")
    void aPersonIsBookedInOnePlaceAtATime() {
        LocalDate day = LocalDate.of(2026, 7, 15);
        jdbc.update("UPDATE hospital.hospitals SET time_zone = 'Africa/Ouagadougou' WHERE id = ?", hospitalA);
        jdbc.update("UPDATE hospital.hospitals SET time_zone = 'Africa/Lagos' WHERE id = ?", hospitalB);
        booking(atA, hospitalA, day, "09:00", "09:30");
        booking(atA, hospitalA, day, "23:30", "23:50");
        UUID somebodyElse = record(account(), hospitalA, null, 0);
        booking(somebodyElse, hospitalA, day, "14:00", "14:30");

        java.util.List<Appointment> atTheOther = bookedOn(atB, day);
        assertThat(atTheOther).singleElement().satisfies(time -> {
            assertThat(time.getStartTime()).isEqualTo(LocalTime.of(10, 0));
            assertThat(time.getEndTime()).isEqualTo(LocalTime.of(10, 30));
            assertThat(time.getId()).isNull();
            assertThat(time.getPatient()).isNull();
            assertThat(time.getHospital()).isNull();
        });
        assertThat(bookedOn(atB, day.plusDays(1))).as("half past midnight there").singleElement()
            .extracting(Appointment::getStartTime).isEqualTo(LocalTime.of(0, 30));
        assertThat(bookedOn(atA, day)).as("at home, as before").hasSize(2);
    }

    @Test
    @DisplayName("review of #1788: two hospitals booking the same person at once wait for each other")
    void bothRecordsAreLocked() throws Exception {
        java.util.concurrent.CountDownLatch locked = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch mayCommit = new java.util.concurrent.CountDownLatch(1);
        var one = java.util.concurrent.CompletableFuture.runAsync(() ->
            new TransactionTemplate(transactions).executeWithoutResult(status -> {
                assertThat(staff.lockAllOfSamePerson(atA)).hasSize(2);
                locked.countDown();
                try {
                    mayCommit.await(30, java.util.concurrent.TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }));
        assertThat(locked.await(30, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        var two = java.util.concurrent.CompletableFuture.supplyAsync(() ->
            new TransactionTemplate(transactions).execute(status -> staff.lockAllOfSamePerson(atB).size()));
        try {
            assertThatThrownBy(() -> two.get(2, java.util.concurrent.TimeUnit.SECONDS)).as("it waits")
                .isInstanceOf(java.util.concurrent.TimeoutException.class);
        } finally {
            mayCommit.countDown();
        }
        one.get(30, java.util.concurrent.TimeUnit.SECONDS);
        assertThat(two.get(30, java.util.concurrent.TimeUnit.SECONDS)).isEqualTo(2);
    }

    @Test
    @DisplayName("review of #1788: results of orders placed under a record since moved still await their orderer")
    void theOrdersOfAMovedRecordAreStillTheirs() {
        UUID order = UUID.randomUUID();
        seeded(() -> {
            jdbc.update("""
                INSERT INTO lab.lab_orders (id, hospital_id, patient_id, lab_test_definition_id, ordering_staff_id,
                    assignment_id, status, order_datetime, priority, clinical_indication, medical_necessity_note,
                    primary_diagnosis_code, order_channel, documentation_shared_with_lab, standing_order,
                    created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, 'RESULTED', now(), 'ROUTINE', 'Test', 'Test', 'R73', 'PORTAL', false, false,
                    now(), now())
                """, order, hospitalB, UUID.randomUUID(), UUID.randomUUID(), atA, UUID.randomUUID());
            jdbc.update("""
                INSERT INTO lab.lab_results (id, lab_order_id, result_value, result_date, actor_type, acknowledged, released,
                    created_at, updated_at)
                VALUES (?, ?, '5', now(), 'SYSTEM', false, false, now(), now())
                """, UUID.randomUUID(), order);
        });

        assertThat(labResults.findOrderIdsAwaitingAcknowledgement(atB, hospitalB, java.util.List.of(LabOrderStatus.RESULTED)))
            .containsExactly(order);
        assertThat(labResults.findOrderIdsAwaitingAcknowledgement(atB, hospitalA, java.util.List.of(LabOrderStatus.RESULTED)))
            .isEmpty();
        assertThat(labOrders.findByOrderingStaff_IdAndHospital_Id(atB, hospitalB)).extracting(LabOrder::getId)
            .containsExactly(order);
    }
}

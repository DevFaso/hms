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
        UUID[] id = new UUID[1];
        seeded(() -> id[0] = insertBooking(staffId, hospital, day, from, to));
        return id[0];
    }

    private UUID insertBooking(UUID staffId, UUID hospital, LocalDate day, String from, String to) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
            INSERT INTO clinical.appointments (id, patient_id, staff_id, hospital_id, department_id, assignment_id,
                appointment_date, start_time, end_time, status, pre_checked_in, created_at, updated_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?::time, ?::time, 'SCHEDULED', false, now(), now())
            """, id, UUID.randomUUID(), staffId, hospital, UUID.randomUUID(), UUID.randomUUID(), day, from, to);
        return id;
    }

    private java.util.List<Appointment> bookedOn(UUID staffId, LocalDate day) {
        return new TransactionTemplate(transactions).execute(status ->
            ClinicianBookings.onDay(appointments, staffId, day, null));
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
    @DisplayName("review of #1788: an edit of a weekly template takes every record of the person, so a booking elsewhere never holds the one it needs")
    void aTemplateEditTakesEveryRecord() {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            assertThat(staff.lockAllOfSamePeople(java.util.List.of(atB))).extracting(Staff::getId)
                .containsExactlyInAnyOrder(atA, atB);
            // Another transaction cannot take the record of the other hospital, not only the one named.
            var elsewhere = new TransactionTemplate(transactions);
            elsewhere.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            assertThat(elsewhere.<java.util.List<UUID>>execute(other -> jdbc.queryForList(
                "SELECT id FROM hospital.staff WHERE id IN (?, ?) FOR UPDATE SKIP LOCKED", UUID.class, atA, atB))).isEmpty();
        });
    }

    @Test
    @DisplayName("review of #1788: two hospitals booking the same person at once: the second waits, then sees the first")
    void bothRecordsAreLocked() throws Exception {
        LocalDate day = LocalDate.of(2026, 7, 17);
        java.util.concurrent.CountDownLatch checked = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch mayCommit = new java.util.concurrent.CountDownLatch(1);
        var one = java.util.concurrent.CompletableFuture.runAsync(() ->
            new TransactionTemplate(transactions).executeWithoutResult(status -> {
                assertThat(ClinicianBookings.toBook(staff, appointments, atA, day, null)).isEmpty();
                checked.countDown();
                try {
                    mayCommit.await(30, java.util.concurrent.TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                jdbc.execute("SET LOCAL session_replication_role = replica");
                insertBooking(atA, hospitalA, day, "09:00", "09:30");
            }));
        assertThat(checked.await(30, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        var two = java.util.concurrent.CompletableFuture.supplyAsync(() ->
            new TransactionTemplate(transactions).execute(status ->
                ClinicianBookings.toBook(staff, appointments, atB, day, null).size()));
        try {
            assertThatThrownBy(() -> two.get(2, java.util.concurrent.TimeUnit.SECONDS)).as("it waits")
                .isInstanceOf(java.util.concurrent.TimeoutException.class);
        } finally {
            mayCommit.countDown();
        }
        one.get(30, java.util.concurrent.TimeUnit.SECONDS);
        assertThat(two.get(30, java.util.concurrent.TimeUnit.SECONDS)).as("the time is taken").isEqualTo(1);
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

    @Autowired private EncounterRepository encounters;
    @Autowired private PrescriptionRepository prescriptions;
    @Autowired private RefillRequestRepository refills;
    @Autowired private AdmissionRepository admissions;
    @Autowired private ConsultationRepository consultations;
    @Autowired private DigitalSignatureRepository signatures;

    /**
     * One row, foreign keys off. A NOT NULL column with no default and no value here gets one of its type, so the
     * row follows the schema Liquibase builds.
     */
    private UUID plant(String schema, String table, java.util.Map<String, Object> given) {
        UUID id = UUID.randomUUID();
        java.util.Map<String, Object> row = new java.util.LinkedHashMap<>();
        for (java.util.Map<String, Object> column : jdbc.queryForList(
                "SELECT column_name, data_type FROM information_schema.columns WHERE table_schema = ? AND table_name = ?"
                    + " AND is_nullable = 'NO' AND column_default IS NULL", schema, table)) {
            String type = (String) column.get("data_type");
            row.put((String) column.get("column_name"), switch (type) {
                case "uuid" -> UUID.randomUUID();
                case "boolean" -> false;
                case "date" -> LocalDate.now();
                case "bigint", "integer", "smallint", "numeric" -> 0;
                default -> type.startsWith("timestamp") ? java.time.LocalDateTime.now() : "T" + tag(id);
            });
        }
        row.putAll(given);
        row.put("id", id);
        if (jdbc.queryForObject("SELECT count(*) FROM information_schema.columns WHERE table_schema = ? AND "
                + "table_name = ? AND column_name = 'version'", Integer.class, schema, table) == 1) {
            row.putIfAbsent("version", 0);
        }
        seeded(() -> jdbc.update("INSERT INTO " + schema + "." + table + " (" + String.join(", ", row.keySet())
            + ") VALUES (" + String.join(", ", java.util.Collections.nCopies(row.size(), "?")) + ")",
            row.values().toArray()));
        return id;
    }

    @Test
    @DisplayName("review of #1788: a record that moved leaves its patients and its work at the hospital they are of")
    void theWorkOfAMovedRecordStaysWhereItWasDone() {
        // atB is the record that worked at hospital A and moved to B; atA is the one made since at A.
        UUID patient = plant("clinical", "patients", java.util.Map.of("first_name", "Awa", "last_name", "Fixture",
            "is_active", true, "user_id", person));
        UUID visit = plant("clinical", "encounters", java.util.Map.of("patient_id", patient, "staff_id", atB, "hospital_id", hospitalA,
            "encounter_type", "OUTPATIENT", "status", "IN_PROGRESS"));
        UUID prescription = plant("clinical", "prescriptions", java.util.Map.of("patient_id", patient, "staff_id", atB,
            "hospital_id", hospitalA, "encounter_id", visit, "status", "PENDING_CLARIFICATION"));
        plant("clinical", "refill_requests", java.util.Map.of("patient_id", patient, "prescription_id", prescription, "status", "REQUESTED"));
        plant("public", "admissions", java.util.Map.of("patient_id", patient, "admitting_provider_id", atB, "hospital_id", hospitalA,
            "admission_type", "EMERGENCY", "status", "ACTIVE", "acuity_level", "LEVEL_3_MAJOR"));
        plant("clinical", "consultations", java.util.Map.of("patient_id", patient, "consultant_id", atB, "requesting_provider_id", atB,
            "hospital_id", hospitalA, "status", "REQUESTED", "urgency", "ROUTINE", "consultation_type", "INPATIENT_CONSULT"));
        plant("clinical", "digital_signatures", java.util.Map.of("signed_by_staff_id", atB, "hospital_id", hospitalA,
            "report_type", "CONSULTATION_NOTE", "status", "PENDING"));
        booking(atB, hospitalA, LocalDate.of(2026, 7, 16), "09:00", "09:30");

        PageRequest page = PageRequest.of(0, 5);
        var requested = java.util.EnumSet.of(com.example.hms.enums.RefillStatus.REQUESTED);
        java.util.Map<String, java.util.function.BiFunction<UUID, UUID, Long>> reads = new java.util.LinkedHashMap<>();
        reads.put("open visits", (id, at) -> (long) encounters.findByStaff_IdAndStatus(id, at,
            com.example.hms.enums.EncounterStatus.IN_PROGRESS).size());
        // QA r117: several statuses in one read, by the same person-and-hospital rule; the visit once.
        reads.put("open visits, several statuses in one read", (id, at) -> (long) encounters.findByStaff_IdAndStatusIn(id, at,
            java.util.EnumSet.of(com.example.hms.enums.EncounterStatus.ARRIVED,
                com.example.hms.enums.EncounterStatus.IN_PROGRESS)).size());
        reads.put("prescriptions to clarify", (id, at) -> prescriptions.countByStaff_IdAndStatus(id, at,
            com.example.hms.enums.PrescriptionStatus.PENDING_CLARIFICATION));
        reads.put("renewals counted", (id, at) -> refills.countByPrescription_Staff_IdAndStatus(id, at,
            com.example.hms.enums.RefillStatus.REQUESTED));
        reads.put("renewals listed", (id, at) -> refills.findByPrescription_Staff_Id(id, at, page).getTotalElements());
        reads.put("renewals by status", (id, at) -> refills.findByPrescription_Staff_IdAndStatus(id, at,
            com.example.hms.enums.RefillStatus.REQUESTED, page).getTotalElements());
        reads.put("renewals in the inbox", (id, at) -> (long) refills.findByPrescription_Staff_IdAndStatusOrderByCreatedAtDesc(
            id, at, com.example.hms.enums.RefillStatus.REQUESTED).size());
        reads.put("renewals with a cover", (id, at) -> refills.countAnsweredBy(java.util.Set.of(id),
            at, requested));
        reads.put("consultations asked of them", (id, at) -> (long) consultations
            .findByConsultant_IdAndStatusOrderByRequestedAtDesc(id, at, com.example.hms.enums.ConsultationStatus.REQUESTED).size());
        reads.put("their consultations", (id, at) -> (long) consultations.findByConsultant_IdOrderByRequestedAtDesc(id, at).size());
        reads.put("consultations they asked", (id, at) -> (long) consultations
            .findByRequestingProvider_IdOrderByRequestedAtDesc(id, at).size());
        reads.put("signatures", (id, at) -> signatures.countBySignedBy_IdAndStatus(id, at,
            com.example.hms.enums.SignatureStatus.PENDING));
        reads.put("appointments of the day", (id, at) -> (long) appointments.findOfPersonAtHospitalOn(id, at,
            LocalDate.of(2026, 7, 16)).size());
        reads.put("prescriptions", (id, at) -> prescriptions.findByStaff_IdAndHospital_Id(id,
            at, page).getTotalElements());

        reads.put("current stays", (id, at) -> (long) admissions.findActiveByAdmittingProvider(id, at).size());
        reads.put("stays", (id, at) -> (long) admissions.findByAdmittingProviderIdOrderByAdmissionDateTimeDesc(id, at).size());

        // Either record says who they are; the hospital given says where, whatever the record's own is now.
        new TransactionTemplate(transactions).executeWithoutResult(status -> reads.forEach((what, read) -> {
            for (UUID record : java.util.List.of(atA, atB)) {
                assertThat(read.apply(record, hospitalA)).as(what + ", where it was done").isEqualTo(1);
                assertThat(read.apply(record, hospitalB)).as(what + ", at the hospital the record moved to").isZero();
            }
        }));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM public.admissions WHERE admitting_provider_id = ?",
            Integer.class, atB)).isEqualTo(1);
        assertThat(ClinicianBookings.onDay(appointments, atB, LocalDate.of(2026, 7, 16), null)).singleElement()
            .satisfies(time -> assertThat(time.getPatient()).as("a taken time, no patient").isNull());
    }

    @Autowired private jakarta.persistence.EntityManager entities;

    /** What was done at hospital A under the record that is now of hospital B, each saved with one of its own changes. */
    private java.util.Map<Class<? extends com.example.hms.model.WorkOfStaff>, UUID> workOfTheMovedRecord() {
        UUID patient = plant("clinical", "patients", java.util.Map.of("first_name", "Awa", "last_name", "Fixture",
            "is_active", true, "user_id", person));
        UUID assignment = plant("security", "user_role_hospital_assignment", java.util.Map.of("user_id", person,
            "hospital_id", hospitalA, "is_active", true, "role_id", jdbc.queryForObject(
                "SELECT id FROM security.roles WHERE code = 'ROLE_DOCTOR'", UUID.class)));
        UUID test = plant("lab", "lab_test_definitions", java.util.Map.of("hospital_id", hospitalA, "is_active", true));
        UUID treatment = plant("clinical", "treatments", java.util.Map.of(
            "hospital_id", hospitalA, "assignment_id", assignment,
            "active", true));
        java.util.Map<String, Object> theirs = java.util.Map.of("patient_id", patient, "staff_id", atB, "hospital_id",
            hospitalA, "assignment_id", assignment);
        UUID visit = plant("clinical", "encounters", with(theirs, "encounter_type", "OUTPATIENT", "status", "IN_PROGRESS"));
        java.util.Map<Class<? extends com.example.hms.model.WorkOfStaff>, UUID> work = new java.util.LinkedHashMap<>();
        work.put(com.example.hms.model.Encounter.class, visit);
        work.put(com.example.hms.model.Prescription.class, plant("clinical", "prescriptions",
            with(theirs, "encounter_id", visit, "status", "SIGNED")));
        work.put(com.example.hms.model.Appointment.class, plant("clinical", "appointments", with(theirs, "status",
            "SCHEDULED", "start_time", java.time.LocalTime.of(9, 0), "end_time", java.time.LocalTime.of(9, 30))));
        work.put(LabOrder.class, plant("lab", "lab_orders", java.util.Map.ofEntries(
            java.util.Map.entry("patient_id", patient), java.util.Map.entry("ordering_staff_id", atB),
            java.util.Map.entry("hospital_id", hospitalA), java.util.Map.entry("assignment_id", assignment),
            java.util.Map.entry("lab_test_definition_id", test), java.util.Map.entry("encounter_id", visit),
            java.util.Map.entry("status", "ORDERED"), java.util.Map.entry("order_channel", "PORTAL"),
            java.util.Map.entry("priority", "ROUTINE"), java.util.Map.entry("primary_diagnosis_code", "R73"))));
        work.put(com.example.hms.model.EncounterTreatment.class, plant("clinical", "encounter_treatments",
            java.util.Map.of("encounter_id", visit, "staff_id", atB, "treatment_id", treatment)));
        java.util.Map<String, Object> planned = java.util.Map.of("staff_id", atB, "hospital_id", hospitalA);
        work.put(com.example.hms.model.StaffShift.class, plant("hospital", "staff_shifts", with(planned, "shift_date",
            LocalDate.now(), "start_time", java.time.LocalTime.of(8, 0), "end_time", java.time.LocalTime.of(16, 0),
            "shift_type", "MORNING", "status", "SCHEDULED")));
        work.put(com.example.hms.model.StaffAvailability.class, plant("hospital", "staff_availability", with(planned,
            "date", LocalDate.now(), "day_off", true)));
        work.put(com.example.hms.model.StaffLeaveRequest.class, plant("hospital", "staff_leave_requests", with(planned,
            "start_date", LocalDate.now(), "end_date", LocalDate.now(), "leave_type", "VACATION", "status", "PENDING")));
        return work;
    }

    private static java.util.Map<String, Object> with(java.util.Map<String, Object> row, Object... more) {
        java.util.Map<String, Object> all = new java.util.HashMap<>(row);
        for (int i = 0; i < more.length; i += 2) {
            all.put((String) more[i], more[i + 1]);
        }
        return all;
    }

    private static void change(Object work) {
        switch (work) {
            case com.example.hms.model.Encounter visit -> visit.setNotes("Relu");
            case com.example.hms.model.Prescription order -> order.setNotes("Relu");
            case com.example.hms.model.Appointment booking -> booking.setNotes("Relu");
            case LabOrder order -> order.setNotes("Relu");
            case com.example.hms.model.EncounterTreatment act -> act.setNotes("Relu");
            case com.example.hms.model.StaffShift shift -> shift.setNotes("Relu");
            case com.example.hms.model.StaffAvailability day -> day.setNote("Relu");
            case com.example.hms.model.StaffLeaveRequest leave -> leave.setReason("Relu");
            default -> throw new IllegalStateException(work.getClass().getName());
        }
    }

    private static void moveTo(Object work, com.example.hms.model.Hospital hospital) {
        switch (work) {
            case com.example.hms.model.Encounter visit -> visit.setHospital(hospital);
            case com.example.hms.model.Prescription order -> order.setHospital(hospital);
            case com.example.hms.model.Appointment booking -> booking.setHospital(hospital);
            case LabOrder order -> order.setHospital(hospital);
            case com.example.hms.model.StaffShift shift -> shift.setHospital(hospital);
            case com.example.hms.model.StaffAvailability day -> day.setHospital(hospital);
            case com.example.hms.model.StaffLeaveRequest leave -> leave.setHospital(hospital);
            default -> throw new IllegalStateException(work.getClass().getName());
        }
    }

    private static void giveTo(Object work, com.example.hms.model.Staff record) {
        switch (work) {
            case com.example.hms.model.Encounter visit -> visit.setStaff(record);
            case com.example.hms.model.Prescription order -> order.setStaff(record);
            case com.example.hms.model.Appointment booking -> booking.setStaff(record);
            case LabOrder order -> order.setOrderingStaff(record);
            case com.example.hms.model.EncounterTreatment act -> act.setStaff(record);
            case com.example.hms.model.StaffShift shift -> shift.setStaff(record);
            case com.example.hms.model.StaffAvailability day -> day.setStaff(record);
            case com.example.hms.model.StaffLeaveRequest leave -> leave.setStaff(record);
            default -> throw new IllegalStateException(work.getClass().getName());
        }
    }

    @Test
    @DisplayName("review of #1807: the work of a record since moved is still updated at its hospital; no other record of "
        + "another hospital is written on it")
    void theWorkOfAMovedRecordIsStillUpdated() {
        UUID elsewhere = hospital();
        UUID stranger = record(account(), hospitalB, "LIC-X" + tag(UUID.randomUUID()), 1);
        TransactionTemplate transaction = new TransactionTemplate(transactions);

        workOfTheMovedRecord().forEach((type, id) -> {
            transaction.executeWithoutResult(status -> {
                Object work = entities.find(type, id);
                change(work);
                entities.flush();
                entities.clear();
                String words = type == com.example.hms.model.StaffAvailability.class ? "note"
                    : type == com.example.hms.model.StaffLeaveRequest.class ? "reason" : "notes";
                assertThat(entities.createQuery("SELECT w." + words + " FROM " + type.getSimpleName() + " w WHERE w.id = :id",
                    String.class).setParameter("id", id).getSingleResult()).as(type.getSimpleName()).isEqualTo("Relu");
            });
            assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
                giveTo(entities.find(type, id), staff.findById(stranger).orElseThrow());
                entities.flush();
            })).as("%s given to a record of another hospital", type.getSimpleName())
                .hasStackTraceContaining("IllegalStateException");
            if (type != com.example.hms.model.EncounterTreatment.class) {
                // The same record, but the row moved to a third hospital: that record never worked there.
                assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
                    moveTo(entities.find(type, id), entities.find(com.example.hms.model.Hospital.class, elsewhere));
                    entities.flush();
                })).as("%s moved to another hospital", type.getSimpleName()).hasStackTraceContaining("IllegalStateException");
            }
        });
    }

    @Test
    @DisplayName("review of #1807: a new row is still written by a record of its hospital only")
    void newWorkIsWrittenByARecordOfItsHospital() {
        UUID visit = workOfTheMovedRecord().get(com.example.hms.model.Encounter.class);
        TransactionTemplate transaction = new TransactionTemplate(transactions);

        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
            var read = entities.find(com.example.hms.model.Encounter.class, visit);
            entities.persist(com.example.hms.model.Prescription.builder().patient(read.getPatient()).staff(read.getStaff())
                .encounter(read).hospital(read.getHospital()).assignment(read.getAssignment())
                .medicationName("Paracetamol").build());
            entities.flush();
        })).hasStackTraceContaining("Staff.hospital must match Prescription.hospital");
    }

    @Test
    @DisplayName("review of #1807: a record of theirs at another hospital is theirs; another person's, or an unknown one, is not")
    void aRecordIsTheirsByItsAccount() {
        UUID stranger = record(account(), hospitalA, "LIC-Y" + tag(UUID.randomUUID()), 1);
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            var author = staff.findById(atA).orElseThrow();
            assertThat(com.example.hms.service.support.StaffRecords.isTheirs(staff, author, atB)).isTrue();
            for (UUID other : new UUID[] {stranger, UUID.randomUUID(), null}) {
                assertThat(com.example.hms.service.support.StaffRecords.isTheirs(staff, author, other)).isFalse();
            }
            assertThat(com.example.hms.service.support.StaffRecords.isTheirs(staff, null, atB)).isFalse();
        });
    }

    @Autowired private NotificationRepository notices;

    private UUID notice(String username, UUID prescription) {
        return notices.saveAndFlush(com.example.hms.model.Notification.builder().message("Délivré").type("PHARMACY_EVENT")
            .recipientUsername(username).subjectId(prescription).createdAt(java.time.LocalDateTime.now()).build()).getId();
    }

    private java.util.List<UUID> shownAt(String username, UUID hospital) {
        return shownTo(person, username, hospital);
    }

    private java.util.List<UUID> shownTo(UUID account, String username, UUID hospital) {
        return notices.findUnreadPrescriptionNotices(username, account, "PHARMACY_EVENT", hospital).stream()
            .map(com.example.hms.model.Notification::getId).toList();
    }

    @Test
    @DisplayName("review of #1807: a pharmacy notice is shown at the hospital of its prescription, whatever record wrote it")
    void aPharmacyNoticeIsOfItsPrescriptionsHospital() {
        String username = users.findById(person).orElseThrow().getUsername();
        UUID here = plant("clinical", "prescriptions", java.util.Map.of("staff_id", atB, "hospital_id", hospitalA));
        UUID there = plant("clinical", "prescriptions", java.util.Map.of("staff_id", atB, "hospital_id", hospitalB));
        UUID ofA = notice(username, here);
        UUID ofB = notice(username, there);
        notice(username, null);
        notice("somebody-else", here);

        assertThat(shownAt(username, hospitalA)).containsExactly(ofA);
        assertThat(shownAt(username, hospitalB)).containsExactly(ofB);
        assertThat(shownAt(username, hospital())).isEmpty();
    }

    @Test
    @DisplayName("review of #1820: a notice is its prescriber's: not of whoever has taken their login since, and one that "
        + "names no prescription is in the bell alone")
    void aPharmacyNoticeIsItsPrescribers() {
        String username = users.findById(person).orElseThrow().getUsername();
        UUID theirs = notice(username, plant("clinical", "prescriptions", java.util.Map.of("staff_id", atA, "hospital_id", hospitalA)));
        notice(username, null);
        UUID newcomer = account();
        plant("clinical", "prescriptions", java.util.Map.of("staff_id", record(newcomer, hospitalA, "LIC-N" + tag(newcomer), 1),
            "hospital_id", hospitalA));

        assertThat(shownAt(username, hospitalA)).containsExactly(theirs);
        assertThat(shownTo(newcomer, username, hospitalA)).as("the login is theirs now, the notice is not").isEmpty();
    }

    @Autowired private StaffShiftRepository shifts;

    @Test
    @DisplayName("review of #1820: the shifts a leave takes are those of its hospital, not of the one the record moved to")
    void aLeaveOfTheHospitalLeftTakesNoShiftElsewhere() {
        java.util.Map<UUID, UUID> shiftAt = new java.util.HashMap<>();
        for (UUID at : java.util.List.of(hospitalA, hospitalB)) {
            shiftAt.put(at, plant("hospital", "staff_shifts", java.util.Map.of("staff_id", atB, "hospital_id", at,
                "shift_date", LocalDate.now(), "start_time", java.time.LocalTime.of(at.equals(hospitalA) ? 8 : 14, 0),
                "end_time", java.time.LocalTime.of(at.equals(hospitalA) ? 12 : 18, 0), "shift_type", "MORNING",
                "status", "SCHEDULED")));
        }
        for (UUID at : java.util.List.of(hospitalA, hospitalB)) {
            assertThat(shifts.findActiveShiftsBetween(atB, at, LocalDate.now(), LocalDate.now()))
                .extracting(com.example.hms.model.StaffShift::getId).containsExactly(shiftAt.get(at));
        }
    }

    @Test
    @DisplayName("review of #1820: a leave takes the shifts still planned; one worked is kept as it was")
    void aLeaveKeepsTheShiftsWorked() {
        for (String status : java.util.List.of("COMPLETED", "CANCELLED", "SCHEDULED")) {
            int hour = status.length();
            plant("hospital", "staff_shifts", java.util.Map.of("staff_id", atA, "hospital_id", hospitalA, "shift_date",
                LocalDate.now(), "start_time", java.time.LocalTime.of(hour, 0), "end_time",
                java.time.LocalTime.of(hour + (status.equals("SCHEDULED") ? 2 : 1), 30), "shift_type", "MORNING", "status", status));
        }
        assertThat(shifts.findActiveShiftsBetween(atA, hospitalA, LocalDate.now(), LocalDate.now()))
            .extracting(com.example.hms.model.StaffShift::getStatus)
            .containsExactly(com.example.hms.enums.StaffShiftStatus.SCHEDULED);
    }
}

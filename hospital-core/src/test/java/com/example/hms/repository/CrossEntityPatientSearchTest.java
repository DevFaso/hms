package com.example.hms.repository;

import com.example.hms.enums.AppointmentStatus;
import com.example.hms.enums.EmploymentType;
import com.example.hms.enums.EncounterType;
import com.example.hms.enums.InvoiceStatus;
import com.example.hms.enums.JobTitle;
import com.example.hms.enums.PrescriptionStatus;
import com.example.hms.model.Appointment;
import com.example.hms.model.BillingInvoice;
import com.example.hms.model.Department;
import com.example.hms.model.Encounter;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.Prescription;
import com.example.hms.model.Role;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.model.pharmacy.PrescriptionQueueClaim;
import com.example.hms.payload.dto.AppointmentFilterDTO;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.security.index.PatientIndexReads;
import com.example.hms.security.index.RegistrationMrnIndex;
import com.example.hms.security.index.UserIndexFixture;
import com.example.hms.security.index.UserIndexFixture.State;
import com.example.hms.specification.AppointmentSpecification;
import com.example.hms.specification.UserRoleHospitalAssignmentSpecification;
import com.example.hms.utility.PatientMatchKeys;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The appointment, invoice and prescription searches that find a row by its patient, in the three
 * states an environment can be in: no index key (the columns are compared, as always), an index key
 * with the indexes complete, and the identifier encryption switched on (both read the blind indexes
 * and the name search tokens).
 *
 * <p>In every state: an e-mail address and a phone number find their patient's rows, a name finds
 * them, and a row of another hospital is never returned by a search made at one hospital. Through the
 * indexes a name is found by the start of its words, not by letters from its middle: the stated loss,
 * pinned here so that it cannot change silently.
 */
@TenantScopedDataJpaTest
@Import(PatientIndexSearchTest.JpaConfig.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DisplayName("Appointments, invoices and prescriptions found by their patient")
class CrossEntityPatientSearchTest {

    private static final Pageable FIRST_PAGE = PageRequest.of(0, 20);
    private static final List<PrescriptionStatus> QUEUE = List.of(PrescriptionStatus.SIGNED);
    private static final String AWA_EMAIL = "Awa.Kabore@Exemple.test";
    private static final String AWA_PHONE = "+226 70 00 10 02";

    @Autowired private PatientRepository patients;
    @Autowired private UserRepository users;
    @Autowired private HospitalRepository hospitals;
    @Autowired private PatientHospitalRegistrationRepository registrations;
    @Autowired private AppointmentRepository appointments;
    @Autowired private BillingInvoiceRepository invoices;
    @Autowired private PrescriptionRepository prescriptions;
    @Autowired private UserRoleHospitalAssignmentRepository assignments;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private EntityManager em;
    @Autowired private PlatformTransactionManager transactionManager;

    private IndexedPatientFixture fixture;
    private UserIndexFixture keys;
    private boolean completeBefore;
    private final List<String[]> written = new ArrayList<>();

    private Hospital here;
    private Hospital elsewhere;
    private UUID awa;
    private UUID salif;
    private UUID aminata;
    private UUID pharmacist;

    private UUID awaAppointmentHere;
    private UUID awaAppointmentElsewhere;
    private UUID salifAppointment;
    private UUID aminataAppointment;
    private UUID awaInvoice;
    private UUID salifInvoice;
    private UUID aminataInvoice;
    private UUID awaRx;
    private UUID salifRx;
    private UUID aminataRx;
    private UUID awaDraftRx;

    @BeforeEach
    void setUp() {
        completeBefore = PatientIndexReads.complete();
        keys = new UserIndexFixture(users, jdbc);
        fixture = new IndexedPatientFixture(patients, users, hospitals, registrations, jdbc);
        HospitalContextHolder.setContext(HospitalContext.builder().superAdmin(true).build());
    }

    @AfterEach
    void tearDown() {
        for (int i = written.size() - 1; i >= 0; i--) {
            jdbc.update("DELETE FROM " + written.get(i)[0] + " WHERE id = ?", UUID.fromString(written.get(i)[1]));
        }
        written.clear();
        fixture.cleanUp();
        keys.cleanUp();
        PatientIndexReads.setCompleteForTesting(completeBefore);
        HospitalContextHolder.clear();
    }

    /**
     * Enters the state and writes, in it: two hospitals; Awa Kaboré and Salif Ouédraogo at this one,
     * Aminata Kaboré at the other; an appointment, an invoice and a signed prescription for each at
     * their hospital, written by that hospital's doctor; and a second appointment of Awa at the other
     * hospital.
     */
    private void given(State state) {
        keys.enter(state);
        PatientIndexReads.setCompleteForTesting(state == State.INDEXED);
        here = fixture.hospital("Clinique fictive");
        elsewhere = fixture.hospital("Autre clinique fictive");
        awa = fixture.patient(here, "Awa", null, "Kaboré", AWA_PHONE, AWA_EMAIL);
        salif = fixture.patient(here, "Salif", "Wendkouni", "Ouédraogo", "76111213", "salif@exemple.test");
        aminata = fixture.patient(elsewhere, "Aminata", null, "Kaboré", "+22675000005", "aminata@exemple.test");
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            Care careHere = care(here, "Issa", "Compaoré");
            Care careElsewhere = care(elsewhere, "Moussa", "Zongo");
            pharmacist = save("\"security\".users", account("Pharmacienne", "Fictive")).getId();

            awaAppointmentHere = appointment(careHere, awa);
            awaAppointmentElsewhere = appointment(careElsewhere, awa);
            salifAppointment = appointment(careHere, salif);
            aminataAppointment = appointment(careElsewhere, aminata);

            awaInvoice = invoice(here, awa);
            salifInvoice = invoice(here, salif);
            aminataInvoice = invoice(elsewhere, aminata);

            awaRx = prescription(careHere, awa, "Amoxicilline", PrescriptionStatus.SIGNED);
            awaDraftRx = prescription(careHere, awa, "Paracétamol", PrescriptionStatus.DRAFT);
            salifRx = prescription(careHere, salif, "Ibuprofène", PrescriptionStatus.SIGNED);
            aminataRx = prescription(careElsewhere, aminata, "Amoxicilline", PrescriptionStatus.SIGNED);
            PrescriptionQueueClaim claim = PrescriptionQueueClaim.builder()
                .prescription(em.getReference(Prescription.class, awaRx))
                .claimedBy(em.getReference(User.class, pharmacist)).claimedAt(LocalDateTime.now()).build();
            em.persist(claim);
            em.flush();
            written.add(new String[] {"clinical.prescription_queue_claims", claim.getId().toString()});
        });
    }

    /** What a hospital's rows are written with: its doctor, the doctor's assignment and a department. */
    private record Care(Hospital hospital, Staff doctor, UserRoleHospitalAssignment assignment, Department department) {
    }

    private Care care(Hospital hospital, String firstName, String lastName) {
        String tag = UUID.randomUUID().toString().substring(0, 8);
        Role role = save("\"security\".roles",
            Role.builder().name("Rôle fictif " + tag).code("ROLE_X_" + tag).description("fictif").build());
        User account = save("\"security\".users", account(firstName, lastName));
        UserRoleHospitalAssignment assignment = save("\"security\".user_role_hospital_assignment",
            UserRoleHospitalAssignment.builder().assignmentCode("A-" + tag).description("fictif").user(account)
                .hospital(hospital).role(role).startDate(LocalDate.now()).assignedAt(LocalDateTime.now())
                .active(true).build());
        Staff doctor = save("hospital.staff", Staff.builder().user(account).hospital(hospital).assignment(assignment)
            .jobTitle(JobTitle.PHYSICIAN).employmentType(EmploymentType.FULL_TIME).licenseNumber("L-" + tag)
            .name(firstName + " " + lastName).active(true).build());
        Department department = save("hospital.departments", Department.builder().hospital(hospital)
            .assignment(assignment).name("Service fictif " + tag).code("D-" + tag).build());
        return new Care(hospital, doctor, assignment, department);
    }

    private static User account(String firstName, String lastName) {
        String tag = "x3b-" + UUID.randomUUID().toString().substring(0, 8);
        return User.builder().username(tag).passwordHash("hashed-password").email(tag + "@search.test")
            .firstName(firstName).lastName(lastName)
            .phoneNumber("+2265" + String.format("%07d", Math.abs(tag.hashCode()) % 10_000_000)).isActive(true).build();
    }

    private UUID appointment(Care care, UUID patientId) {
        return save("clinical.appointments", Appointment.builder().patient(em.getReference(Patient.class, patientId))
            .staff(care.doctor()).hospital(care.hospital()).department(care.department())
            .assignment(care.assignment()).appointmentDate(LocalDate.of(2026, 12, 1))
            .startTime(LocalTime.of(9, 0)).endTime(LocalTime.of(9, 30)).status(AppointmentStatus.SCHEDULED)
            .build()).getId();
    }

    private UUID invoice(Hospital hospital, UUID patientId) {
        return save("billing.billing_invoices", BillingInvoice.builder()
            .patient(em.getReference(Patient.class, patientId)).hospital(hospital)
            .invoiceNumber("F-" + UUID.randomUUID().toString().substring(0, 12))
            .invoiceDate(LocalDate.of(2026, 12, 1)).dueDate(LocalDate.of(2026, 12, 31))
            .totalAmount(new BigDecimal("1000.00")).amountPaid(new BigDecimal("0.00"))
            .status(InvoiceStatus.SENT).build()).getId();
    }

    private UUID prescription(Care care, UUID patientId, String medication, PrescriptionStatus status) {
        Patient patient = em.getReference(Patient.class, patientId);
        Encounter encounter = save("clinical.encounters", Encounter.builder().patient(patient).staff(care.doctor())
            .hospital(care.hospital()).assignment(care.assignment()).encounterType(EncounterType.CONSULTATION)
            .encounterDate(LocalDateTime.now()).code("V-" + UUID.randomUUID().toString().substring(0, 12)).build());
        return save("clinical.prescriptions", Prescription.builder().patient(patient).staff(care.doctor())
            .encounter(encounter).hospital(care.hospital()).assignment(care.assignment()).medicationName(medication)
            .quantity(BigDecimal.TEN).status(status).build()).getId();
    }

    private Role save(String table, Role row) {
        em.persist(row);
        written.add(new String[] {table, row.getId().toString()});
        return row;
    }

    private User save(String table, User row) {
        em.persist(row);
        // The fixture removes the account's name search tokens with it.
        keys.track(row.getId());
        written.add(new String[] {table, row.getId().toString()});
        return row;
    }

    private UserRoleHospitalAssignment save(String table, UserRoleHospitalAssignment row) {
        em.persist(row);
        written.add(new String[] {table, row.getId().toString()});
        return row;
    }

    private Staff save(String table, Staff row) {
        em.persist(row);
        written.add(new String[] {table, row.getId().toString()});
        return row;
    }

    private Department save(String table, Department row) {
        em.persist(row);
        written.add(new String[] {table, row.getId().toString()});
        return row;
    }

    private Appointment save(String table, Appointment row) {
        em.persist(row);
        written.add(new String[] {table, row.getId().toString()});
        return row;
    }

    private BillingInvoice save(String table, BillingInvoice row) {
        em.persist(row);
        written.add(new String[] {table, row.getId().toString()});
        return row;
    }

    private Encounter save(String table, Encounter row) {
        em.persist(row);
        written.add(new String[] {table, row.getId().toString()});
        return row;
    }

    private Prescription save(String table, Prescription row) {
        em.persist(row);
        written.add(new String[] {table, row.getId().toString()});
        return row;
    }

    private static boolean throughTheIndexes(State state) {
        return state != State.NO_KEY;
    }

    // ── Appointments: the lookups by e-mail address and phone number ──────

    private static List<UUID> appointmentIds(List<Appointment> found) {
        return found.stream().map(Appointment::getId).toList();
    }

    @ParameterizedTest
    @EnumSource(State.class)
    @DisplayName("appointments by the patient's e-mail address: any letter case, every hospital or one")
    void appointmentsByEmail(State state) {
        given(state);
        assertThat(PatientIndexReads.on()).isEqualTo(throughTheIndexes(state));

        assertThat(appointmentIds(appointments.findByPatientEmail("awa.kabore@exemple.test")))
            .containsExactlyInAnyOrder(awaAppointmentHere, awaAppointmentElsewhere);
        assertThat(appointmentIds(appointments.findByPatientEmail(AWA_EMAIL.toUpperCase())))
            .containsExactlyInAnyOrder(awaAppointmentHere, awaAppointmentElsewhere);
        assertThat(appointmentIds(appointments.findByPatientEmailAndHospitalId(AWA_EMAIL, here.getId())))
            .containsExactly(awaAppointmentHere);
        assertThat(appointments.findByPatientEmailAndHospitalId("aminata@exemple.test", here.getId()))
            .as("the patient of the other hospital has no appointment at this one").isEmpty();
    }

    @ParameterizedTest
    @EnumSource(State.class)
    @DisplayName("appointments by e-mail: a part of an address, an unknown one and no address find nothing")
    void appointmentsByEmailFindNothingForAPartOrNoAddress(State state) {
        given(state);

        assertThat(appointments.findByPatientEmail("awa.kabore")).isEmpty();
        assertThat(appointments.findByPatientEmail("inconnu@exemple.test")).isEmpty();
        assertThat(appointments.findByPatientEmail(null)).isEmpty();
        assertThat(appointments.findByPatientEmail(" ")).isEmpty();
        assertThat(appointments.findByPatientEmailAndHospitalId(null, here.getId())).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(State.class)
    @DisplayName("appointments by the patient's phone number: its national digits, every hospital or one")
    void appointmentsByPhone(State state) {
        given(state);
        String pattern = "%" + PatientMatchKeys.phoneKey(AWA_PHONE);

        assertThat(appointmentIds(appointments.findByPatientPhoneNumber(pattern)))
            .containsExactlyInAnyOrder(awaAppointmentHere, awaAppointmentElsewhere);
        assertThat(appointmentIds(appointments.findByPatientPhoneNumberAndHospitalId(pattern, here.getId())))
            .containsExactly(awaAppointmentHere);
        assertThat(appointmentIds(appointments.findByPatientPhoneNumberAndHospitalId(
            "%" + PatientMatchKeys.phoneKey("76 11 12 13"), here.getId()))).containsExactly(salifAppointment);
        assertThat(appointments.findByPatientPhoneNumberAndHospitalId("%75000005", here.getId()))
            .as("the number of the other hospital's patient finds nothing at this one").isEmpty();
        assertThat(appointments.findByPatientPhoneNumber("%70999999")).isEmpty();
        assertThat(appointments.findByPatientPhoneNumber(null)).isEmpty();
        assertThat(appointments.findByPatientPhoneNumberAndHospitalId(null, here.getId())).isEmpty();
    }

    // ── Appointments: the list's filter and search box ───────────────────

    private List<UUID> appointmentsAt(Hospital hospital, AppointmentFilterDTO.AppointmentFilterDTOBuilder filter) {
        return appointments.findAll(AppointmentSpecification.withFilter(filter.hospitalId(hospital.getId()).build()),
            FIRST_PAGE).getContent().stream().map(Appointment::getId).toList();
    }

    private List<UUID> appointmentSearch(String typed) {
        return appointmentsAt(here, AppointmentFilterDTO.builder().search(typed));
    }

    @ParameterizedTest
    @EnumSource(State.class)
    @DisplayName("the appointment list finds a patient by name, e-mail address and phone number, at its hospital only")
    void appointmentListSearch(State state) {
        given(state);

        assertThat(appointmentSearch("Kaboré")).containsExactly(awaAppointmentHere);
        assertThat(appointmentSearch("kab")).containsExactly(awaAppointmentHere);
        assertThat(appointmentSearch(AWA_EMAIL.toLowerCase())).containsExactly(awaAppointmentHere);
        assertThat(appointmentSearch("70 00 10 02")).containsExactly(awaAppointmentHere);
        assertThat(appointmentSearch("76111213")).containsExactly(salifAppointment);
        assertThat(appointmentSearch("15/03/1990")).as("the birth date, as before")
            .containsExactlyInAnyOrder(awaAppointmentHere, salifAppointment);
        assertThat(appointmentSearch("aminata")).as("a patient of the other hospital").isEmpty();
        assertThat(appointmentsAt(elsewhere, AppointmentFilterDTO.builder().search("Kaboré")))
            .containsExactlyInAnyOrder(awaAppointmentElsewhere, aminataAppointment);
        assertThat(appointmentSearch("compaor")).as("the doctor's name still finds the doctor's appointments")
            .containsExactlyInAnyOrder(awaAppointmentHere, salifAppointment);
    }

    @ParameterizedTest
    @EnumSource(State.class)
    @DisplayName("the appointment list's patient-name filter")
    void appointmentListPatientNameFilter(State state) {
        given(state);

        assertThat(appointmentsAt(here, AppointmentFilterDTO.builder().patientName("Ouédraogo")))
            .containsExactly(salifAppointment);
        assertThat(appointmentsAt(here, AppointmentFilterDTO.builder().patientName("  awa ")))
            .containsExactly(awaAppointmentHere);
        assertThat(appointmentsAt(here, AppointmentFilterDTO.builder().patientName("aminata"))).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(State.class)
    @DisplayName("the appointment list: letters from the middle of a name, or a part of an address or a number, by state")
    void appointmentListFragments(State state) {
        given(state);

        if (throughTheIndexes(state)) {
            assertThat(appointmentSearch("abor")).as("letters from the middle of a name").isEmpty();
            assertThat(appointmentSearch("awa.kabore@")).as("a part of an address").isEmpty();
            assertThat(appointmentSearch("700010")).as("a part of a number").isEmpty();
            assertThat(appointmentsAt(here, AppointmentFilterDTO.builder().patientName("edrao"))).isEmpty();
            assertThat(appointmentSearch("kabore awa")).as("two words, either order").containsExactly(awaAppointmentHere);
            assertThat(appointmentSearch("wendkouni")).as("the middle name").containsExactly(salifAppointment);
        } else {
            assertThat(appointmentSearch("abor")).containsExactly(awaAppointmentHere);
            assertThat(appointmentSearch("awa.kabore@")).containsExactly(awaAppointmentHere);
            assertThat(appointmentSearch("700010")).containsExactly(awaAppointmentHere);
            assertThat(appointmentsAt(here, AppointmentFilterDTO.builder().patientName("édrao")))
                .containsExactly(salifAppointment);
        }
    }

    @ParameterizedTest
    @EnumSource(State.class)
    @DisplayName("QA 2026-12-16 Lows: the appointment list finds a full name, either order, whatever its accents")
    void appointmentListFindsAFullName(State state) {
        given(state);

        for (String typed : List.of("Awa Kaboré", "awa kabore", "Kaboré Awa", "KABORE AWA")) {
            assertThat(appointmentSearch(typed)).as("the patient: %s", typed).containsExactly(awaAppointmentHere);
        }
        for (String typed : List.of("Salif Wendkouni Ouédraogo", "salif ouedraogo", "ouedraogo salif")) {
            assertThat(appointmentSearch(typed)).as("the patient: %s", typed).containsExactly(salifAppointment);
            assertThat(appointmentsAt(here, AppointmentFilterDTO.builder().patientName(typed)))
                .as("the patient-name filter: %s", typed).containsExactly(salifAppointment);
        }
        for (String typed : List.of("Issa Compaoré", "compaore issa")) {
            assertThat(appointmentSearch(typed)).as("the doctor: %s", typed)
                .containsExactlyInAnyOrder(awaAppointmentHere, salifAppointment);
            assertThat(appointmentsAt(here, AppointmentFilterDTO.builder().staffName(typed)))
                .as("the doctor-name filter: %s", typed)
                .containsExactlyInAnyOrder(awaAppointmentHere, salifAppointment);
        }
        assertThat(appointmentSearch("Awa Ouédraogo")).as("two names of two people are no one's full name").isEmpty();
    }

    @ParameterizedTest
    @EnumSource(State.class)
    @DisplayName("QA 2026-12-16 Lows: the staff directory and the assignment search find a full name, either order")
    void staffDirectoryAndAssignmentsFindAFullName(State state) {
        given(state);

        for (String typed : List.of("Issa Compaoré", "issa compaore", "Compaoré Issa")) {
            assertThat(staffIds(typed)).as("the staff directory: %s", typed).hasSize(1);
            assertThat(assignments.findAll(UserRoleHospitalAssignmentSpecification.matchesSearch(typed)))
                .as("the assignment search: %s", typed)
                .extracting(a -> a.getHospital().getId()).containsExactly(here.getId());
        }
        assertThat(staffIds("Issa Zongo")).as("a first and a last name of two people").isEmpty();
        assertThat(assignments.findAll(UserRoleHospitalAssignmentSpecification.matchesSearch("Issa Zongo"))).isEmpty();
    }

    // ── Invoices ─────────────────────────────────────────────────────────

    private List<UUID> invoiceSearch(Hospital hospital, String typed) {
        String term = typed == null ? null : "%" + typed.trim().toLowerCase() + "%";
        String phone = typed != null && PatientMatchKeys.looksLikePhone(typed)
            ? PatientMatchKeys.phoneContainsPattern(typed) : null;
        Page<BillingInvoice> page = invoices.findAllWithFilters(null, hospital == null ? null : hospital.getId(),
            null, null, null, term, null, phone, FIRST_PAGE);
        assertThat(page.getTotalElements()).as("the count query agrees").isEqualTo(page.getContent().size());
        return page.getContent().stream().map(BillingInvoice::getId).toList();
    }

    @ParameterizedTest
    @EnumSource(State.class)
    @DisplayName("the invoice list finds a patient by name, e-mail address and phone number, at its hospital only")
    void invoiceListSearch(State state) {
        given(state);

        assertThat(invoiceSearch(here, "kaboré")).containsExactly(awaInvoice);
        assertThat(invoiceSearch(here, "Awa")).containsExactly(awaInvoice);
        assertThat(invoiceSearch(here, AWA_EMAIL)).containsExactly(awaInvoice);
        assertThat(invoiceSearch(here, "70 00 10 02")).containsExactly(awaInvoice);
        assertThat(invoiceSearch(here, "+22676111213")).containsExactly(salifInvoice);
        assertThat(invoiceSearch(here, "aminata")).as("a patient of the other hospital").isEmpty();
        assertThat(invoiceSearch(here, "75000005")).as("the number of a patient of the other hospital").isEmpty();
        assertThat(invoiceSearch(elsewhere, "kaboré")).containsExactly(aminataInvoice);
        assertThat(invoiceSearch(null, "kaboré")).as("every hospital, for a caller that has them all")
            .contains(awaInvoice, aminataInvoice).doesNotContain(salifInvoice);
    }

    @ParameterizedTest
    @EnumSource(State.class)
    @DisplayName("the invoice list: no term lists the hospital's invoices; the invoice number and the birth date as before")
    void invoiceListOtherCriteria(State state) {
        given(state);
        String number = jdbc.queryForObject("SELECT invoice_number FROM billing.billing_invoices WHERE id = ?",
            String.class, salifInvoice);

        assertThat(invoiceSearch(here, null)).containsExactlyInAnyOrder(awaInvoice, salifInvoice);
        assertThat(invoiceSearch(here, number)).containsExactly(salifInvoice);
        assertThat(invoices.findAllWithFilters(null, here.getId(), null, null, null, null, "1990-03-15", null,
            FIRST_PAGE).getContent()).extracting(BillingInvoice::getId)
            .containsExactlyInAnyOrder(awaInvoice, salifInvoice);
        assertThat(invoices.findAllWithFilters(awa, here.getId(), List.of(InvoiceStatus.SENT), LocalDate.of(2026, 11, 1),
            LocalDate.of(2026, 12, 31), "%kabor%", FIRST_PAGE).getContent()).extracting(BillingInvoice::getId)
            .containsExactly(awaInvoice);
    }

    @ParameterizedTest
    @EnumSource(State.class)
    @DisplayName("the invoice list: letters from the middle of a name or a part of an address, by state")
    void invoiceListFragments(State state) {
        given(state);

        if (throughTheIndexes(state)) {
            assertThat(invoiceSearch(here, "abor")).isEmpty();
            assertThat(invoiceSearch(here, "kabore@exemple")).isEmpty();
            assertThat(invoiceSearch(here, "ouedraogo salif")).containsExactly(salifInvoice);
            assertThat(invoiceSearch(here, "Wendkouni Oued")).containsExactly(salifInvoice);
        } else {
            assertThat(invoiceSearch(here, "abor")).containsExactly(awaInvoice);
            assertThat(invoiceSearch(here, "kabore@exemple")).containsExactly(awaInvoice);
        }
    }

    @ParameterizedTest
    @EnumSource(State.class)
    @DisplayName("QA R101-01: the invoice list finds a patient's name whatever its accents and letter case")
    void invoiceListIgnoresAccents(State state) {
        given(state);

        assertThat(invoiceSearch(here, "kabore")).containsExactly(awaInvoice);
        assertThat(invoiceSearch(here, "KABORE")).containsExactly(awaInvoice);
        assertThat(invoiceSearch(here, "Ouedraogo")).containsExactly(salifInvoice);
        assertThat(invoiceSearch(here, "salif ouedraogo")).containsExactly(salifInvoice);
        if (!throughTheIndexes(state)) {
            assertThat(invoiceSearch(here, "edraog")).as("a piece of the name, its accent left out")
                .containsExactly(salifInvoice);
        }
    }

    /** The invoice search as the service runs it: {@code query} with its wildcards removed (QA D203), the typed text beside it. */
    private List<UUID> invoiceSearchAsTyped(Hospital hospital, String typed) {
        String stripped = typed.trim().toLowerCase(java.util.Locale.ROOT).replace("%", "").replace("_", "");
        Page<BillingInvoice> page = invoices.findAllWithFilters(null, hospital.getId(), null, null, null,
            stripped.isEmpty() ? null : "%" + stripped + "%", typed, null, null, FIRST_PAGE);
        assertThat(page.getTotalElements()).as("the count query agrees").isEqualTo(page.getContent().size());
        return page.getContent().stream().map(BillingInvoice::getId).toList();
    }

    @ParameterizedTest
    @EnumSource(State.class)
    @DisplayName("review of #1675: the invoice list matches a name as typed: its spaces kept, a typed _ a letter")
    void invoiceListMatchesTheNameAsTyped(State state) {
        given(state);
        UUID spaced = fixture.patient(here, "Ana", null, "Van  Fictif", "+22670000101", "ana@exemple.test");
        UUID underscored = fixture.patient(here, "Bintou", null, "Ki_Fictif", "+22670000102", "bintou@exemple.test");
        UUID[] rows = new UUID[2];
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            rows[0] = invoice(here, spaced);
            rows[1] = invoice(here, underscored);
        });

        assertThat(invoiceSearchAsTyped(here, "_")).as("a typed _ alone never lists every invoice")
            .doesNotContain(awaInvoice, salifInvoice, rows[0]);
        if (throughTheIndexes(state)) {
            return; // the indexes read whole words of the name: a space or a _ inside one is not searched
        }
        assertThat(invoiceSearchAsTyped(here, "Van  Fictif")).as("two spaces, as stored").containsExactly(rows[0]);
        assertThat(invoiceSearchAsTyped(here, "ki_f")).as("a typed _ is a letter").containsExactly(rows[1]);
        assertThat(invoiceSearchAsTyped(here, "_")).as("a typed _ alone still filters").containsExactly(rows[1]);
        assertThat(invoiceSearchAsTyped(here, "kabore")).containsExactly(awaInvoice);
    }

    @ParameterizedTest
    @EnumSource(State.class)
    @DisplayName("review of #1675: a blank staff name is no filter, as no name is")
    void aBlankStaffNameIsNoFilter(State state) {
        given(state);
        List<UUID> unfiltered = staffIds(null);
        assertThat(unfiltered).isNotEmpty();
        assertThat(staffIds("")).containsExactlyElementsOf(unfiltered);
        assertThat(staffIds("   ")).containsExactlyElementsOf(unfiltered);
    }

    private List<UUID> staffIds(String name) {
        return users.searchUsers(name, null, null, null, false, false, false, false,
            UserRepository.DIRECTORY_UNSCOPED, FIRST_PAGE).getContent().stream().map(User::getId).toList();
    }

    /**
     * Whether the database reads a stored text in composed form ({@code nfc}): PostgreSQL does
     * ({@code normalize(…, NFC)}); H2 has no such function, so a name stored decomposed stays so there.
     */
    protected boolean readsStoredTextComposed() {
        return false;
    }

    @Test
    @DisplayName("review of #1675: a patient name and a staff name stored decomposed are found by their composed spelling")
    void namesStoredDecomposedAreFound() {
        org.junit.jupiter.api.Assumptions.assumeTrue(readsStoredTextComposed(), "PostgreSQL only");
        given(State.NO_KEY);
        String decomposed = "Me\u0301dard";
        UUID patient = fixture.patient(here, decomposed, null, "Fictif", "+22670000103", "medard@exemple.test");
        UUID[] row = new UUID[1];
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            row[0] = invoice(here, patient);
            save("\"security\".users", account(decomposed, "Fictive"));
        });
        for (String typed : List.of("medard", "Médard", decomposed, "medard fictif")) {
            assertThat(invoiceSearchAsTyped(here, typed)).as("the invoice list: %s", typed).containsExactly(row[0]);
            assertThat(users.searchUsers(typed.split(" ")[0], null, null, null, false, false, false, false,
                UserRepository.DIRECTORY_UNSCOPED, FIRST_PAGE).getContent())
                .as("the staff directory: %s", typed).extracting(User::getLastName).containsExactly("Fictive");
        }
    }

    @ParameterizedTest
    @EnumSource(State.class)
    @DisplayName("QA R101-01: the staff directory finds a first or last name whatever its accents and letter case")
    void staffDirectoryIgnoresAccents(State state) {
        given(state);
        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
            save("\"security\".users", account("Éléonore", "Fictive")));

        for (String typed : List.of("eleonore", "ELEONORE", "Éléonore")) {
            assertThat(users.searchUsers(typed, null, null, null, false, false, false, false,
                UserRepository.DIRECTORY_UNSCOPED, FIRST_PAGE).getContent())
                .as(typed).extracting(User::getFirstName).containsExactly("Éléonore");
        }

        for (String typed : List.of("compaore", "COMPAORE", "Compaoré")) {
            assertThat(users.searchUsers(typed, null, null, null, false, false, false, false,
                UserRepository.DIRECTORY_UNSCOPED, FIRST_PAGE).getContent())
                .as(typed).extracting(User::getLastName).containsExactly("Compaoré");
        }
        if (!throughTheIndexes(state)) {
            assertThat(users.searchUsers("mpaor", null, null, null, false, false, false, false,
                UserRepository.DIRECTORY_UNSCOPED, FIRST_PAGE).getContent())
                .as("a piece of the name").extracting(User::getLastName).containsExactly("Compaoré");
            assertThat(users.searchUsers("comp%", null, null, null, false, false, false, false,
                UserRepository.DIRECTORY_UNSCOPED, FIRST_PAGE).getContent())
                .as("a typed % is a letter, not a wildcard").isEmpty();
        }
    }

    @ParameterizedTest
    @EnumSource(State.class)
    @DisplayName("invoices by the patient's e-mail address")
    void invoicesByEmail(State state) {
        given(state);

        assertThat(invoices.findByPatientEmail(AWA_EMAIL.toLowerCase())).extracting(BillingInvoice::getId)
            .containsExactly(awaInvoice);
        assertThat(invoices.findByPatientEmail("awa.kabore")).isEmpty();
        assertThat(invoices.findByPatientEmail(null)).isEmpty();
    }

    // ── Prescriptions: the list's search box ─────────────────────────────

    private static List<UUID> rxIds(Page<Prescription> page) {
        assertThat(page.getTotalElements()).as("the count query agrees").isEqualTo(page.getContent().size());
        return page.getContent().stream().map(Prescription::getId).toList();
    }

    private static String pattern(String typed) {
        return PatientMatchKeys.nameContainsPattern(typed);
    }

    @ParameterizedTest
    @EnumSource(State.class)
    @DisplayName("the prescription list finds a patient by name at its hospital only, and the drug as before")
    void prescriptionListSearch(State state) {
        given(state);

        assertThat(rxIds(prescriptions.searchAtHospital(here.getId(), pattern("Kaboré"), FIRST_PAGE)))
            .containsExactlyInAnyOrder(awaRx, awaDraftRx);
        assertThat(rxIds(prescriptions.searchAtHospital(here.getId(), pattern("awa kabore"), FIRST_PAGE)))
            .containsExactlyInAnyOrder(awaRx, awaDraftRx);
        assertThat(rxIds(prescriptions.searchAtHospital(here.getId(), pattern("aminata"), FIRST_PAGE)))
            .as("a patient of the other hospital").isEmpty();
        assertThat(rxIds(prescriptions.searchAtHospitalInStatuses(here.getId(), QUEUE, pattern("kabore"), FIRST_PAGE)))
            .containsExactly(awaRx);
        assertThat(rxIds(prescriptions.searchAtHospital(here.getId(), pattern("ibuprof"), FIRST_PAGE)))
            .containsExactly(salifRx);
        assertThat(rxIds(prescriptions.searchEveryHospital(pattern("kabore"), FIRST_PAGE)))
            .contains(awaRx, awaDraftRx, aminataRx).doesNotContain(salifRx);
        assertThat(rxIds(prescriptions.searchEveryHospitalInStatuses(QUEUE, pattern("kabore"), FIRST_PAGE)))
            .contains(awaRx, aminataRx).doesNotContain(salifRx, awaDraftRx);
    }

    @ParameterizedTest
    @EnumSource(State.class)
    @DisplayName("the prescription list finds the prescriber by name, encrypted or not")
    void prescriptionListFindsThePrescriber(State state) {
        given(state);
        if (state == State.ENCRYPTED) {
            assertThat(jdbc.queryForList("SELECT u.last_name FROM \"security\".users u JOIN hospital.staff s"
                + " ON s.user_id = u.id WHERE s.hospital_id = ?", String.class, here.getId()))
                .as("the account's name as the table holds it").noneMatch(name -> name.contains("Compaor"));
        }

        assertThat(rxIds(prescriptions.searchAtHospital(here.getId(), pattern("Compaoré"), FIRST_PAGE)))
            .containsExactlyInAnyOrder(awaRx, awaDraftRx, salifRx);
        assertThat(rxIds(prescriptions.searchAtHospital(here.getId(), pattern("issa comp"), FIRST_PAGE)))
            .containsExactlyInAnyOrder(awaRx, awaDraftRx, salifRx);
        assertThat(rxIds(prescriptions.searchAtHospitalInStatuses(here.getId(), QUEUE, pattern("compaore"), FIRST_PAGE)))
            .containsExactlyInAnyOrder(awaRx, salifRx);
        assertThat(rxIds(prescriptions.searchAtHospital(here.getId(), pattern("zongo"), FIRST_PAGE)))
            .as("the other hospital's doctor wrote nothing here").isEmpty();
        assertThat(rxIds(prescriptions.searchEveryHospital(pattern("zongo"), FIRST_PAGE))).contains(aminataRx)
            .doesNotContain(awaRx, salifRx);
    }

    @ParameterizedTest
    @EnumSource(State.class)
    @DisplayName("the prescription list: letters from the middle of a name, by state")
    void prescriptionListFragments(State state) {
        given(state);

        List<UUID> byPatientFragment = rxIds(prescriptions.searchAtHospital(here.getId(), pattern("abor"), FIRST_PAGE));
        List<UUID> byPrescriberFragment = rxIds(prescriptions.searchAtHospital(here.getId(), pattern("ompaor"), FIRST_PAGE));
        if (throughTheIndexes(state)) {
            assertThat(byPatientFragment).isEmpty();
            assertThat(byPrescriberFragment).as("an indexed account is found by the start of a word").isEmpty();
            assertThat(rxIds(prescriptions.searchAtHospital(here.getId(), pattern("wendkouni"), FIRST_PAGE)))
                .as("the middle name").containsExactly(salifRx);
        } else {
            assertThat(byPatientFragment).containsExactlyInAnyOrder(awaRx, awaDraftRx);
            assertThat(byPrescriberFragment).containsExactlyInAnyOrder(awaRx, awaDraftRx, salifRx);
        }
    }

    // ── Prescriptions: the pharmacy queue's search box ───────────────────

    @ParameterizedTest
    @EnumSource(State.class)
    @DisplayName("the pharmacy queue finds a patient by name among its hospital's rows, with each claim filter")
    void workQueueSearch(State state) {
        given(state);
        LocalDateTime activeAfter = LocalDateTime.now().minusMinutes(15);

        assertThat(rxIds(prescriptions.searchWorkQueue(here.getId(), QUEUE, pattern("Kaboré"), FIRST_PAGE)))
            .containsExactly(awaRx);
        assertThat(rxIds(prescriptions.searchWorkQueue(here.getId(), QUEUE, pattern("ouedraogo salif"), FIRST_PAGE)))
            .containsExactly(salifRx);
        assertThat(rxIds(prescriptions.searchWorkQueue(here.getId(), QUEUE, pattern("aminata"), FIRST_PAGE)))
            .as("a patient of the other hospital").isEmpty();
        assertThat(rxIds(prescriptions.searchWorkQueue(elsewhere.getId(), QUEUE, pattern("kabore"), FIRST_PAGE)))
            .containsExactly(aminataRx);
        assertThat(rxIds(prescriptions.searchWorkQueue(here.getId(), QUEUE, pattern("amoxi"), FIRST_PAGE)))
            .as("the drug, as before").containsExactly(awaRx);
        assertThat(rxIds(prescriptions.searchWorkQueue(here.getId(), QUEUE,
            pattern(fixture.mrn(salif, here)), FIRST_PAGE))).as("the record number, as before").containsExactly(salifRx);

        assertThat(rxIds(prescriptions.searchWorkQueueClaimedBy(here.getId(), QUEUE, pattern("kabore"), pharmacist,
            activeAfter, FIRST_PAGE))).containsExactly(awaRx);
        assertThat(rxIds(prescriptions.searchWorkQueueClaimedBy(here.getId(), QUEUE, pattern("ouedraogo"), pharmacist,
            activeAfter, FIRST_PAGE))).isEmpty();
        assertThat(rxIds(prescriptions.searchWorkQueueUnclaimed(here.getId(), QUEUE, pattern("ouedraogo"), activeAfter,
            FIRST_PAGE))).containsExactly(salifRx);
        assertThat(rxIds(prescriptions.searchWorkQueueUnclaimed(here.getId(), QUEUE, pattern("kabore"), activeAfter,
            FIRST_PAGE))).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(State.class)
    @DisplayName("the pharmacy queue: letters from the middle of a name, by state")
    void workQueueFragments(State state) {
        given(state);

        List<UUID> found = rxIds(prescriptions.searchWorkQueue(here.getId(), QUEUE, pattern("abor"), FIRST_PAGE));
        if (throughTheIndexes(state)) {
            assertThat(found).isEmpty();
        } else {
            assertThat(found).containsExactly(awaRx);
        }
    }

    // ── The record number (MRN), in every list ───────────────────────────

    private List<UUID> appointmentSearchByRecordNumber(Hospital hospital, String typed) {
        AppointmentFilterDTO filter = AppointmentFilterDTO.builder().search(typed).hospitalId(hospital.getId()).build();
        return appointments.findAll(AppointmentSpecification.withFilter(filter,
                RegistrationMrnIndex.candidates(hospital.getId(), typed)), FIRST_PAGE)
            .getContent().stream().map(Appointment::getId).toList();
    }

    @ParameterizedTest
    @EnumSource(State.class)
    @DisplayName("the record number finds the patient's appointments, invoices and queue rows, encrypted or not")
    void recordNumberFindsThePatientsRows(State state) {
        given(state);
        String mrn = fixture.mrn(salif, here);
        if (state == State.ENCRYPTED) {
            assertThat(fixture.storedMrn(salif, here)).as("stored encrypted").startsWith("gcm").doesNotContain(mrn);
        } else {
            assertThat(fixture.storedMrn(salif, here)).isEqualTo(mrn);
        }

        // The two lookups by record number: the number as it is written, at any hospital.
        assertThat(appointmentIds(appointments.findByPatientMrn(mrn))).containsExactly(salifAppointment);
        assertThat(appointmentIds(appointments.findByPatientMrnAndHospitalId(mrn, here.getId())))
            .containsExactly(salifAppointment);
        assertThat(appointmentIds(appointments.findByPatientMrnAndHospitalId(mrn, elsewhere.getId()))).isEmpty();
        assertThat(appointmentIds(appointments.findByPatientMrn(fixture.mrn(awa, here))))
            .as("every appointment of the patient, at any hospital")
            .containsExactlyInAnyOrder(awaAppointmentHere, awaAppointmentElsewhere);
        assertThat(appointments.findByPatientMrn(mrn.toLowerCase())).as("in another letter case: not the number").isEmpty();
        assertThat(appointments.findByPatientMrn("NO-SUCH-NUMBER")).isEmpty();
        assertThat(appointments.findByPatientMrn(null)).isEmpty();

        // The search boxes: the whole number, in any letter case, at the row's own hospital.
        assertThat(appointmentSearchByRecordNumber(here, mrn)).containsExactly(salifAppointment);
        assertThat(appointmentSearchByRecordNumber(here, " " + mrn.toLowerCase() + " ")).containsExactly(salifAppointment);
        assertThat(appointmentSearchByRecordNumber(elsewhere, mrn)).isEmpty();
        assertThat(invoiceSearch(here, mrn)).containsExactly(salifInvoice);
        assertThat(invoiceSearch(null, mrn)).as("every hospital").containsExactly(salifInvoice);
        assertThat(invoiceSearch(elsewhere, mrn)).isEmpty();
        assertThat(rxIds(prescriptions.searchWorkQueue(here.getId(), QUEUE, pattern(mrn), FIRST_PAGE)))
            .containsExactly(salifRx);
        assertThat(rxIds(prescriptions.searchWorkQueue(elsewhere.getId(), QUEUE, pattern(mrn), FIRST_PAGE))).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(State.class)
    @DisplayName("a part of a record number finds the rows while the column can be compared, and nothing once it is encrypted")
    void partOfARecordNumberByState(State state) {
        given(state);
        String mrn = fixture.mrn(salif, here);
        String part = mrn.substring(1);

        List<UUID> appointmentsFound = appointmentSearchByRecordNumber(here, part);
        List<UUID> invoicesFound = invoiceSearch(here, part);
        List<UUID> queueFound = rxIds(prescriptions.searchWorkQueue(here.getId(), QUEUE, pattern(part), FIRST_PAGE));
        if (state == State.ENCRYPTED) {
            assertThat(appointmentsFound).isEmpty();
            assertThat(invoicesFound).isEmpty();
            assertThat(queueFound).isEmpty();
        } else {
            assertThat(appointmentsFound).containsExactly(salifAppointment);
            assertThat(invoicesFound).containsExactly(salifInvoice);
            assertThat(queueFound).containsExactly(salifRx);
        }
    }

    // ── Between the two: an index key, the indexes not yet complete ──────

    @org.junit.jupiter.api.Test
    @DisplayName("with an index key and the indexes not complete, the columns still answer")
    void columnsAnswerUntilTheIndexesAreComplete() {
        given(State.INDEXED);
        PatientIndexReads.setCompleteForTesting(false);

        assertThat(PatientIndexReads.on()).isFalse();
        assertThat(appointmentSearch("abor")).containsExactly(awaAppointmentHere);
        assertThat(invoiceSearch(here, "abor")).containsExactly(awaInvoice);
        assertThat(rxIds(prescriptions.searchWorkQueue(here.getId(), QUEUE, pattern("abor"), FIRST_PAGE)))
            .containsExactly(awaRx);
        assertThat(appointmentIds(appointments.findByPatientEmailAndHospitalId(AWA_EMAIL, here.getId())))
            .containsExactly(awaAppointmentHere);
    }

    // ── Another organisation's record: never found by a phone number or an e-mail address ──

    /** Staff acting at one hospital, as a request pinned to it. */
    private void actingAt(Hospital hospital) {
        HospitalContextHolder.setContext(HospitalContext.builder().principalUserId(UUID.randomUUID())
            .activeHospitalId(hospital.getId()).permittedHospitalIds(java.util.Set.of(hospital.getId())).build());
    }

    /** Awa, whose home is this hospital, is also registered at the other one, and has an invoice there. */
    private UUID awaAlsoAtTheOtherHospital() {
        Patient patient = patients.findByIdUnscoped(awa).orElseThrow();
        registrations.save(com.example.hms.model.PatientHospitalRegistration.builder().patient(patient)
            .hospital(elsewhere).mrn(elsewhere.getCode() + "-90001").registrationDate(LocalDate.of(2026, 10, 1))
            .active(true).build());
        UUID[] invoice = new UUID[1];
        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
            invoice[0] = invoice(elsewhere, awa));
        return invoice[0];
    }

    private List<UUID> patientSearch(Hospital hospital, String name, String phone, String email) {
        Page<Patient> page = patients.searchPatientsExtended(null, PatientMatchKeys.nameContainsPattern(name), null,
            PatientMatchKeys.phoneContainsPattern(phone), email == null ? null : "%" + email.toLowerCase() + "%",
            hospital.getId(), null, FIRST_PAGE);
        assertThat(page.getTotalElements()).as("the count agrees").isEqualTo(page.getContent().size());
        return page.getContent().stream().map(Patient::getId).toList();
    }

    @ParameterizedTest
    @EnumSource(State.class)
    @DisplayName("a hospital of another organisation finds the record by name and record number, never by its phone "
        + "number or its e-mail address, whole or in part: patient search, lookups, appointments, invoices")
    void anotherOrganisationNeverFindsARecordByItsContact(State state) {
        given(state);
        UUID awaInvoiceElsewhere = awaAlsoAtTheOtherHospital();
        String digits = "%" + PatientMatchKeys.phoneKey(AWA_PHONE);

        // The other hospital belongs to no organisation of Awa's home: an organisation of its own.
        actingAt(elsewhere);

        assertThat(patientSearch(elsewhere, "Awa", null, null)).as("by name, as before").containsExactly(awa);
        assertThat(patientSearch(elsewhere, null, AWA_PHONE, null)).as("by the whole number").isEmpty();
        assertThat(patientSearch(elsewhere, null, null, AWA_EMAIL)).as("by the whole address").isEmpty();
        assertThat(patientSearch(elsewhere, null, "7000", null)).as("by a part of the number").isEmpty();
        assertThat(patientSearch(elsewhere, null, null, "awa.kab")).as("by a part of the address").isEmpty();
        assertThat(patientSearch(elsewhere, "Awa", AWA_PHONE, null)).as("the name with the number").isEmpty();
        assertThat(patientSearch(elsewhere, null, "75000005", null)).as("its own patient, by the number")
            .containsExactly(aminata);

        assertThat(patients.findByUsernameOrEmail(AWA_EMAIL)).as("named by the address").isEmpty();
        assertThat(patients.findByUsernameOrEmail(fixture.username(awa))).as("named by the account").isPresent();
        assertThat(registrations.findActiveByHospitalIdAndIdentifier(elsewhere.getId(), AWA_EMAIL)).isEmpty();
        assertThat(registrations.findActiveByHospitalIdAndIdentifier(elsewhere.getId(), elsewhere.getCode() + "-90001"))
            .as("by the record number here, as before").hasSize(1);

        assertThat(appointments.findByPatientEmailAndHospitalId(AWA_EMAIL, elsewhere.getId())).isEmpty();
        assertThat(appointments.findByPatientEmail(AWA_EMAIL)).isEmpty();
        assertThat(appointments.findByPatientPhoneNumberAndHospitalId(digits, elsewhere.getId())).isEmpty();
        assertThat(appointments.findByPatientPhoneNumber(digits)).isEmpty();
        assertThat(appointmentsAt(elsewhere, AppointmentFilterDTO.builder().search("Awa")))
            .as("the appointment list by name, as before").containsExactly(awaAppointmentElsewhere);
        assertThat(appointmentsAt(elsewhere, AppointmentFilterDTO.builder().search(AWA_EMAIL))).isEmpty();
        assertThat(appointmentsAt(elsewhere, AppointmentFilterDTO.builder().search(AWA_PHONE))).isEmpty();
        assertThat(appointmentsAt(elsewhere, AppointmentFilterDTO.builder().search(fixture.username(awa) + "@search.test")))
            .as("the address of the patient's account").isEmpty();
        assertThat(appointmentsAt(elsewhere, AppointmentFilterDTO.builder()
            .patientEmail(fixture.username(awa) + "@search.test"))).isEmpty();

        assertThat(invoiceSearch(elsewhere, "Awa")).as("the invoice list by name, as before")
            .containsExactly(awaInvoiceElsewhere);
        assertThat(invoiceSearch(elsewhere, AWA_EMAIL)).isEmpty();
        assertThat(invoiceSearch(elsewhere, AWA_PHONE)).isEmpty();
        assertThat(invoiceSearch(elsewhere, "awa.kab")).as("a part of the address").isEmpty();
        assertThat(invoices.findByPatientEmail(AWA_EMAIL)).isEmpty();

        // Her home hospital finds her as it always did.
        actingAt(here);

        assertThat(patientSearch(here, null, AWA_PHONE, null)).containsExactly(awa);
        assertThat(patientSearch(here, null, null, AWA_EMAIL)).containsExactly(awa);
        assertThat(patients.findByUsernameOrEmail(AWA_EMAIL)).isPresent();
        assertThat(registrations.findActiveByHospitalIdAndIdentifier(here.getId(), AWA_EMAIL)).hasSize(1);
        assertThat(appointmentIds(appointments.findByPatientEmailAndHospitalId(AWA_EMAIL, here.getId())))
            .containsExactly(awaAppointmentHere);
        assertThat(appointmentIds(appointments.findByPatientPhoneNumberAndHospitalId(digits, here.getId())))
            .containsExactly(awaAppointmentHere);
        assertThat(appointmentSearch(AWA_EMAIL)).containsExactly(awaAppointmentHere);
        assertThat(appointmentSearch(AWA_PHONE)).containsExactly(awaAppointmentHere);
        assertThat(invoiceSearch(here, AWA_EMAIL)).containsExactly(awaInvoice);
        assertThat(invoiceSearch(here, AWA_PHONE)).containsExactly(awaInvoice);
        assertThat(invoices.findByPatientEmail(AWA_EMAIL)).extracting(BillingInvoice::getId)
            .containsExactlyInAnyOrder(awaInvoice, awaInvoiceElsewhere);
        if (!throughTheIndexes(state)) {
            assertThat(patientSearch(here, null, "7000", null)).as("a part of the number, at home").contains(awa);
            assertThat(patientSearch(here, null, null, "awa.kab")).containsExactly(awa);
        }
    }

    @ParameterizedTest
    @EnumSource(State.class)
    @DisplayName("a second hospital of the patient's own organisation finds the record by its contact, as before; "
        + "with no hospital to act at, no contact finds anybody")
    void theSameOrganisationFindsByContact(State state) {
        given(state);
        awaAlsoAtTheOtherHospital();
        String tag = UUID.randomUUID().toString().substring(0, 8);
        UUID organisation = new TransactionTemplate(transactionManager).execute(status -> {
            com.example.hms.model.Organization row = com.example.hms.model.Organization.builder()
                .name("Organisation fictive " + tag).code("ORG-" + tag)
                .type(com.example.hms.enums.OrganizationType.HOSPITAL_CHAIN).active(true).build();
            em.persist(row);
            em.flush();
            return row.getId();
        });
        try {
            jdbc.update("UPDATE hospital.hospitals SET organization_id = ? WHERE id IN (?, ?)", organisation,
                here.getId(), elsewhere.getId());
            String digits = "%" + PatientMatchKeys.phoneKey(AWA_PHONE);

            actingAt(elsewhere);

            assertThat(patientSearch(elsewhere, null, AWA_PHONE, null)).containsExactly(awa);
            assertThat(patientSearch(elsewhere, null, null, AWA_EMAIL)).containsExactly(awa);
            assertThat(appointmentIds(appointments.findByPatientEmailAndHospitalId(AWA_EMAIL, elsewhere.getId())))
                .containsExactly(awaAppointmentElsewhere);
            assertThat(appointmentIds(appointments.findByPatientPhoneNumberAndHospitalId(digits, elsewhere.getId())))
                .containsExactly(awaAppointmentElsewhere);
            assertThat(appointmentsAt(elsewhere, AppointmentFilterDTO.builder().search(AWA_EMAIL)))
                .containsExactly(awaAppointmentElsewhere);
            assertThat(invoiceSearch(elsewhere, AWA_EMAIL)).hasSize(1);

            // A record with no home hospital is its stamped organisation's.
            jdbc.update("UPDATE clinical.patients SET hospital_id = NULL, organization_id = ? WHERE id = ?",
                organisation, awa);
            assertThat(patientSearch(elsewhere, null, null, AWA_EMAIL)).containsExactly(awa);
            jdbc.update("UPDATE clinical.patients SET organization_id = ? WHERE id = ?", UUID.randomUUID(), awa);
            assertThat(patientSearch(elsewhere, null, null, AWA_EMAIL)).isEmpty();
            assertThat(patientSearch(elsewhere, "Awa", null, null)).containsExactly(awa);

            // Staff holding several hospitals who named none act at no hospital: nothing is confirmed.
            HospitalContextHolder.setContext(HospitalContext.builder().principalUserId(UUID.randomUUID())
                .permittedHospitalIds(java.util.Set.of(here.getId(), elsewhere.getId())).build());
            assertThat(patientSearch(here, null, "76 11 12 13", null)).isEmpty();
            assertThat(patientSearch(here, "Salif", null, null)).containsExactly(salif);
        } finally {
            jdbc.update("UPDATE hospital.hospitals SET organization_id = NULL WHERE id IN (?, ?)", here.getId(),
                elsewhere.getId());
            jdbc.update("DELETE FROM hospital.organizations WHERE id = ?", organisation);
        }
    }
}

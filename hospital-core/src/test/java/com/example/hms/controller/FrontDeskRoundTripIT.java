package com.example.hms.controller;

import com.example.hms.BaseIT;
import com.example.hms.enums.AppointmentStatus;
import com.example.hms.enums.EmploymentType;
import com.example.hms.enums.JobTitle;
import com.example.hms.enums.OrganizationType;
import com.example.hms.enums.RecallStatus;
import com.example.hms.model.Appointment;
import com.example.hms.model.Department;
import com.example.hms.model.Hospital;
import com.example.hms.model.Organization;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientHospitalRegistration;
import com.example.hms.model.Role;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.model.scheduling.PatientRecall;
import com.example.hms.repository.AppointmentRepository;
import com.example.hms.repository.DepartmentRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.OrganizationRepository;
import com.example.hms.repository.PatientHospitalRegistrationRepository;
import com.example.hms.repository.PatientInsuranceRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.RoleRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.repository.scheduling.PatientRecallRepository;
import com.example.hms.security.CustomUserDetails;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * QA round 16, the front-desk calls of the report replayed on a real
 * persistence context, as RECEPTIONIST_A (the evidence scripts drive dev; this
 * is their local equivalent). Each test is the exact QA call and a round trip:
 * the write, then a fresh read of what was stored.
 *
 * <ul>
 *   <li>D923: {@code PUT /appointments/{id}} answered 200 and stored nothing.</li>
 *   <li>D937: a cancelled booking kept blocking its slot.</li>
 *   <li>D946: a past SCHEDULED appointment could not be marked absent.</li>
 *   <li>D985: booking the visit a recall asks for left the recall PENDING.</li>
 *   <li>D925: {@code PUT /patient-insurances/link} answered 500 for every new policy.</li>
 *   <li>D926: the desk could not correct demographics or record a guardian.</li>
 *   <li>D924, D942, D943: duplicate check, registration match and search missed
 *       other phone formats, accents and a different phone.</li>
 * </ul>
 */
@AutoConfigureMockMvc(addFilters = false)
class FrontDeskRoundTripIT extends BaseIT {

    private static final String API = "/api";
    private static final String ROLE_RECEPTIONIST = "ROLE_RECEPTIONIST";
    private static final String ROLE_DOCTOR = "ROLE_DOCTOR";

    private final AtomicInteger sequence = new AtomicInteger();

    @Autowired private ApplicationContext applicationContext;
    @Autowired protected MockMvc mockMvc;
    @Autowired private OrganizationRepository organizationRepository;
    @Autowired private HospitalRepository hospitalRepository;
    @Autowired private DepartmentRepository departmentRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private UserRoleHospitalAssignmentRepository assignmentRepository;
    @Autowired private StaffRepository staffRepository;
    @Autowired private PatientRepository patientRepository;
    @Autowired private PatientHospitalRegistrationRepository registrationRepository;
    @Autowired protected AppointmentRepository appointmentRepository;
    @Autowired private PatientInsuranceRepository insuranceRepository;
    @Autowired private PatientRecallRepository recallRepository;
    @Autowired private com.example.hms.repository.EncounterRepository encounterRepository;
    @Autowired private com.example.hms.repository.scheduling.AppointmentSlotRepository slotRepository;

    private Organization organization;
    private Hospital hospital;
    private Department department;
    private User receptionist;
    private Staff doctor;
    private UserRoleHospitalAssignment doctorAssignment;
    protected Patient aicha;

    @BeforeEach
    void setUp() {
        cleanUp();
        organization = organizationRepository.save(Organization.builder()
            .name("R16 Desk Network").code("R16D-" + nextId()).type(OrganizationType.HOSPITAL_CHAIN).active(true).build());
        hospital = hospitalRepository.save(Hospital.builder()
            .name("R16 Desk Hospital").code("R16DH" + nextId()).city("Ouagadougou").country("Burkina Faso")
            .address("1 Main St").phoneNumber("+226553" + nextId()).email("r16d" + nextId() + "@hospital.test")
            .organization(organization).build());

        receptionist = userRepository.save(user("recep"));
        UserRoleHospitalAssignment desk = assignmentRepository.save(assignment(receptionist, role(ROLE_RECEPTIONIST)));
        department = departmentRepository.save(Department.builder()
            .name("R16 Pediatrie").code("R16P" + nextId()).email("r16ped" + nextId() + "@dept.test")
            .phoneNumber("+226-111-1616").active(true).hospital(hospital).assignment(desk).build());
        staffRepository.save(Staff.builder()
            .user(receptionist).hospital(hospital).assignment(desk).department(department)
            .jobTitle(JobTitle.values()[0]).employmentType(EmploymentType.FULL_TIME)
            .name("Desk " + receptionist.getFirstName()).active(true).build());

        User doctorUser = userRepository.save(user("doc"));
        doctorAssignment = assignmentRepository.save(assignment(doctorUser, role(ROLE_DOCTOR)));
        doctor = staffRepository.save(Staff.builder()
            .user(doctorUser).hospital(hospital).assignment(doctorAssignment).department(department)
            .jobTitle(JobTitle.values()[0]).employmentType(EmploymentType.FULL_TIME)
            .name("Dr " + doctorUser.getFirstName()).active(true).build());

        aicha = patient("Aïcha", "Kaboré", LocalDate.of(1991, 7, 22), "70161099");
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        HospitalContextHolder.clear();
        cleanUp();
    }

    private void cleanUp() {
        slotRepository.deleteAll();
        recallRepository.deleteAll();
        insuranceRepository.deleteAll();
        // The flow-board round trip writes an encounter (and its history).
        org.springframework.jdbc.core.JdbcTemplate jdbc =
            applicationContext.getBean(org.springframework.jdbc.core.JdbcTemplate.class);
        jdbc.update("DELETE FROM clinical.encounter_history");
        // QA R97-31: the walk-in then admission round trip bills two visits and opens a stay.
        jdbc.update("DELETE FROM billing.invoice_items");
        jdbc.update("DELETE FROM billing.billing_invoices");
        applicationContext.getBean(com.example.hms.repository.DischargeSummaryRepository.class).deleteAll();
        encounterRepository.deleteAll();
        jdbc.update("DELETE FROM public.admissions");
        appointmentRepository.deleteAll();
        // D926 corrects the address, which files an address-history row.
        applicationContext.getBean(com.example.hms.repository.PatientAddressHistoryRepository.class).deleteAll();
        SharedClinicalRowsCleanup.deleteAll(applicationContext);
    }

    // ------------------------------------------------------------- appointments

    @Test
    void legacyBookingRescheduledThroughTheRealEndpointCanBookItsOriginalSlotAgain() throws Exception {
        LocalDate originalDay = LocalDate.now().plusDays(10);
        String originalBody = appointmentBody(aicha, originalDay, "09:00", "09:30", "Legacy booking");
        UUID first = createBooking(originalBody);
        assertThat(createBooking(originalBody)).isEqualTo(first);

        mockMvc.perform(put(API + "/appointments/{id}", first).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content(appointmentBody(aicha, originalDay.plusDays(3), "09:00", "09:30", "Moved visit"))
                .with(asReceptionist()))
            .andExpect(status().isOk());

        Appointment moved = appointmentRepository.findById(first).orElseThrow();
        assertThat(moved.getBookingRequestKey()).isNull();
        assertThat(moved.getBookingRequestFingerprint()).isNull();
        UUID replacement = createBooking(originalBody);
        assertThat(replacement).isNotEqualTo(first);
        assertThat(createBooking(originalBody)).isEqualTo(replacement);
        assertThat(appointmentRepository.findById(replacement).orElseThrow().getAppointmentDate())
            .isEqualTo(originalDay);
        assertThat(appointmentRepository.findById(first).orElseThrow().getAppointmentDate())
            .isEqualTo(originalDay.plusDays(3));
    }

    @Test
    void explicitBookingRetryStillReturnsItsOriginalVisitAfterRescheduling() throws Exception {
        LocalDate day = LocalDate.now().plusDays(10);
        String body = appointmentBody(aicha, day, "09:00", "09:30", "Explicit booking")
            .replace("\"patientId\"", "\"bookingRequestId\":\"" + UUID.randomUUID() + "\",\"patientId\"");
        UUID first = createBooking(body);
        mockMvc.perform(put(API + "/appointments/{id}", first).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content(appointmentBody(aicha, day.plusDays(3), "09:00", "09:30", "Moved visit"))
                .with(asReceptionist()))
            .andExpect(status().isOk());
        assertThat(createBooking(body)).isEqualTo(first);
        assertThat(appointmentRepository.findById(first).orElseThrow().getBookingRequestKey()).isNotBlank();
    }

    protected UUID createBooking(String body) throws Exception {
        String response = mockMvc.perform(post(API + "/appointments").contextPath(API)
                .contentType(MediaType.APPLICATION_JSON).content(body).with(asReceptionist()))
            .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return UUID.fromString(com.jayway.jsonpath.JsonPath.read(response, "$.id"));
    }

    @Test
    @DisplayName("D923: a reschedule PUT stores the new date, time and notes, and a fresh read shows them")
    void aReschedulePersists() throws Exception {
        Appointment appt = appointment(aicha, LocalDate.now().plusDays(1), LocalTime.of(9, 0), AppointmentStatus.SCHEDULED);
        LocalDate newDate = LocalDate.now().plusDays(2);

        mockMvc.perform(put(API + "/appointments/{id}", appt.getId()).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content(appointmentBody(aicha, newDate, "11:00", "11:30", "Demande du patient - demo-r16"))
                .with(asReceptionist()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.appointmentDate").value(newDate.toString()));

        Appointment stored = appointmentRepository.findById(appt.getId()).orElseThrow();
        assertThat(stored.getAppointmentDate()).isEqualTo(newDate);
        assertThat(stored.getStartTime()).isEqualTo(LocalTime.of(11, 0));
        assertThat(stored.getEndTime()).isEqualTo(LocalTime.of(11, 30));
        assertThat(stored.getNotes()).isEqualTo("Demande du patient - demo-r16");
    }

    @Test
    @DisplayName("D1018 / D923: a PUT that changes the department stores it, and a fresh read shows it")
    void anEditStoresTheNewDepartment() throws Exception {
        Department urgences = departmentRepository.save(Department.builder()
            .name("R17 Urgences").code("R17U" + nextId()).email("r17urg" + nextId() + "@dept.test")
            .phoneNumber("+226-111-1717").active(true).hospital(hospital).assignment(doctorAssignment).build());
        Appointment appt = appointment(aicha, LocalDate.now().plusDays(1), LocalTime.of(9, 0), AppointmentStatus.SCHEDULED);
        String body = appointmentBody(aicha, LocalDate.now().plusDays(1), "09:00", "09:30", "demo-r17")
            .replace(department.getId().toString(), urgences.getId().toString());

        mockMvc.perform(put(API + "/appointments/{id}", appt.getId()).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON).content(body).with(asReceptionist()))
            .andExpect(status().isOk());

        Appointment stored = appointmentRepository.findById(appt.getId()).orElseThrow();
        assertThat(stored.getDepartment().getId()).isEqualTo(urgences.getId());
    }

    @Test
    @DisplayName("D1019: the pickers' term search finds a patient by phone, however the number is written")
    void thePickerSearchFindsAPhoneInEveryFormat() throws Exception {
        for (String typed : List.of("70161099", "70 16 10 99", "+226 70 16 10 99", "0022670161099")) {
            mockMvc.perform(post(API + "/patients/term-search").contextPath(API).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"search\":\"" + typed + "\"}").with(asReceptionist()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].id", hasItem(aicha.getId().toString())));
        }
    }

    @Test
    @DisplayName("D1036: the desk corrects the postal code, the ethnicity and the blood group; a fresh read shows them")
    void theDeskCorrectsPostalCodeEthnicityAndBloodGroup() throws Exception {
        mockMvc.perform(patch(API + "/patients/{id}", aicha.getId()).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"postalCode\":\"01 BP 1234\",\"ethnicity\":\"Mossi\"}")
                .with(asReceptionist()))
            .andExpect(status().isOk());

        Patient stored = patientRepository.findById(aicha.getId()).orElseThrow();
        assertThat(stored.getZipCode()).isEqualTo("01 BP 1234");
        assertThat(stored.getEthnicity()).isEqualTo("Mossi");

        // User decision 2026-11-06: the blood type is not the desk's to read, so not its to correct.
        String before = stored.getBloodType();
        mockMvc.perform(patch(API + "/patients/{id}", aicha.getId()).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON).content("{\"bloodType\":\"o+\"}")
                .with(asReceptionist()))
            .andExpect(status().isForbidden());
        assertThat(patientRepository.findById(aicha.getId()).orElseThrow().getBloodType()).isEqualTo(before);

        mockMvc.perform(patch(API + "/patients/{id}", aicha.getId()).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON).content("{\"bloodType\":\"Z9\"}")
                .with(asReceptionist()))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.fieldErrors.bloodType").exists());
    }

    @Test
    @DisplayName("D937: a cancelled booking frees its slot for the next booking")
    void aCancelledBookingFreesTheSlot() throws Exception {
        LocalDate day = LocalDate.now().plusDays(12);
        Appointment first = appointment(aicha, day, LocalTime.of(14, 0), AppointmentStatus.SCHEDULED);
        mockMvc.perform(put(API + "/appointments/{id}/status", first.getId()).contextPath(API)
                .param("action", "cancel").with(asReceptionist())
                // QA D1126: a cancel or a no-show carries its reason.
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"Patient called to cancel\"}"))
            .andExpect(status().isOk());

        Patient other = patient("Karim", "Sanogo", LocalDate.of(1985, 1, 3), "76112233");
        mockMvc.perform(post(API + "/appointments").contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content(appointmentBody(other, day, "14:00", "14:30", "Consultation"))
                .with(asReceptionist()))
            .andExpect(status().isCreated());
    }

    /**
     * QA D1429 (coordinator's decision): the desk may overbook, with a reason. Every shape QA booked (a free
     * minute, a night, a Sunday) on the real endpoint, the slot path unchanged, the move too.
     */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"09:07", "23:15", "03:15"})
    @DisplayName("D1429: off the slots, the desk's booking is refused on the field, then kept with its reason")
    void d1429_offTheSlotsNeedsAReasonAndKeepsIt(String time) throws Exception {
        LocalDate sunday = LocalDate.now().plusDays(10).with(java.time.DayOfWeek.SUNDAY);
        long before = appointmentRepository.count();
        mockMvc.perform(post(API + "/appointments").contextPath(API).header("Accept-Language", "fr")
                .contentType(MediaType.APPLICATION_JSON)
                .content(appointmentBodyOnASlot(aicha, sunday, time, time, "x"))
                .with(asReceptionist()))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.field").value("overbookReason"))
            .andExpect(jsonPath("$.fieldErrors.overbookReason").value(org.hamcrest.Matchers.containsString("surbooking")));
        assertThat(appointmentRepository.count()).isEqualTo(before);

        String created = mockMvc.perform(post(API + "/appointments").contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content(appointmentBody(aicha, sunday, time, time, "x"))
                .with(asReceptionist()))
            .andExpect(status().isCreated())
            .andReturn().getResponse().getContentAsString();
        UUID id = UUID.fromString(com.jayway.jsonpath.JsonPath.read(created, "$.id"));
        mockMvc.perform(get(API + "/appointments/{id}", id).contextPath(API).with(asReceptionist()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.overbookReason").value("Demande du médecin"));
    }

    @Test
    @DisplayName("D1429: a published free slot needs no reason; a slot already blocked is off the slots")
    void d1429_aFreeSlotBooksAsBefore() throws Exception {
        LocalDate day = LocalDate.now().plusDays(4);
        publishedSlot(day, LocalTime.of(9, 0), com.example.hms.enums.SlotStatus.OPEN);
        publishedSlot(day, LocalTime.of(9, 40), com.example.hms.enums.SlotStatus.BLOCKED);

        String created = mockMvc.perform(post(API + "/appointments").contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content(appointmentBodyOnASlot(aicha, day, "09:00", "09:20", "x"))
                .with(asReceptionist()))
            .andExpect(status().isCreated())
            .andReturn().getResponse().getContentAsString();
        UUID id = UUID.fromString(com.jayway.jsonpath.JsonPath.read(created, "$.id"));
        assertThat(appointmentRepository.findById(id).orElseThrow().getOverbookReason()).isNull();

        mockMvc.perform(post(API + "/appointments").contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content(appointmentBodyOnASlot(aicha, day, "09:40", "10:00", "x"))
                .with(asReceptionist()))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.field").value("overbookReason"));
    }

    @Test
    @DisplayName("D1429: a move off the slots needs its reason; a move onto a slot drops it; a kept time asks nothing")
    void d1429_aMoveIsHeldToTheSameRule() throws Exception {
        LocalDate day = LocalDate.now().plusDays(6);
        publishedSlot(day, LocalTime.of(9, 0), com.example.hms.enums.SlotStatus.OPEN);
        String created = mockMvc.perform(post(API + "/appointments").contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content(appointmentBodyOnASlot(aicha, day, "09:00", "09:20", "x"))
                .with(asReceptionist()))
            .andExpect(status().isCreated())
            .andReturn().getResponse().getContentAsString();
        UUID id = UUID.fromString(com.jayway.jsonpath.JsonPath.read(created, "$.id"));

        mockMvc.perform(put(API + "/appointments/{id}", id).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content(appointmentBodyOnASlot(aicha, day, "11:07", "11:27", "moved"))
                .with(asReceptionist()))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.field").value("overbookReason"));

        mockMvc.perform(put(API + "/appointments/{id}", id).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content(appointmentBody(aicha, day, "11:07", "11:27", "moved"))
                .with(asReceptionist()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.overbookReason").value("Demande du médecin"));

        // The time stays: nothing to ask, and what is there stays.
        mockMvc.perform(put(API + "/appointments/{id}", id).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content(appointmentBodyOnASlot(aicha, day, "11:07", "11:27", "note edited"))
                .with(asReceptionist()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.overbookReason").value("Demande du médecin"));

        mockMvc.perform(put(API + "/appointments/{id}", id).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content(appointmentBodyOnASlot(aicha, day, "09:00", "09:20", "back on the slot"))
                .with(asReceptionist()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.overbookReason").doesNotExist());
    }

    /** QA D1126 / D1132: the desk's cancel without a reason is refused on the real endpoint; with one, it is kept. */
    @Test
    @DisplayName("D1126: a cancel without a reason is refused, and the reason given is kept")
    void d1126_aCancelNeedsItsReasonAndKeepsIt() throws Exception {
        Appointment booked = appointment(aicha, LocalDate.now().plusDays(3), LocalTime.of(10, 0),
            AppointmentStatus.CONFIRMED);

        mockMvc.perform(put(API + "/appointments/{id}/status", booked.getId()).contextPath(API)
                .param("action", "CANCEL").with(asReceptionist()))
            .andExpect(status().isBadRequest());
        assertThat(appointmentRepository.findById(booked.getId()).orElseThrow().getStatus())
            .isEqualTo(AppointmentStatus.CONFIRMED);

        mockMvc.perform(put(API + "/appointments/{id}/status", booked.getId()).contextPath(API)
                .param("action", "CANCEL").with(asReceptionist())
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"  Le patient a appelé  \"}"))
            .andExpect(status().isOk());
        Appointment cancelled = appointmentRepository.findById(booked.getId()).orElseThrow();
        assertThat(cancelled.getStatus()).isEqualTo(AppointmentStatus.CANCELLED);
        assertThat(cancelled.getStatusReason()).isEqualTo("Le patient a appelé");
    }

    @Test
    @DisplayName("D946: a SCHEDULED appointment whose time has passed is marked absent without a fake confirmation")
    void aPastScheduledAppointmentCanBeMarkedAbsent() throws Exception {
        Appointment past = appointment(aicha, LocalDate.now().minusDays(1), LocalTime.of(8, 0), AppointmentStatus.SCHEDULED);

        mockMvc.perform(put(API + "/appointments/{id}/status", past.getId()).contextPath(API)
                .param("action", "no_show").with(asReceptionist())
                // QA D1126: a cancel or a no-show carries its reason.
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"Did not come\"}"))
            .andExpect(status().isOk());

        assertThat(appointmentRepository.findById(past.getId()).orElseThrow().getStatus())
            .isEqualTo(AppointmentStatus.NO_SHOW);
    }

    @Test
    @DisplayName("D985: booking the visit a recall asks for schedules the recall; cancelling it reopens the recall")
    void bookingARecallSchedulesIt() throws Exception {
        PatientRecall recall = recallRepository.save(PatientRecall.builder()
            .patient(aicha).hospital(hospital).department(department)
            .dueDate(LocalDate.now().plusDays(5)).reason("Contrôle").build());

        String body = mockMvc.perform(post(API + "/appointments").contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content(appointmentBody(aicha, LocalDate.now().plusDays(5), "10:00", "10:30", "Contrôle"))
                .with(asReceptionist()))
            .andExpect(status().isCreated())
            .andReturn().getResponse().getContentAsString();
        UUID appointmentId = UUID.fromString(com.jayway.jsonpath.JsonPath.read(body, "$.id"));

        PatientRecall scheduled = recallRepository.findById(recall.getId()).orElseThrow();
        assertThat(scheduled.getStatus()).isEqualTo(RecallStatus.SCHEDULED);
        assertThat(scheduled.getLinkedAppointment().getId()).isEqualTo(appointmentId);

        mockMvc.perform(put(API + "/appointments/{id}/status", appointmentId).contextPath(API)
                .param("action", "cancel").with(asReceptionist())
                // QA D1126: a cancel or a no-show carries its reason.
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"Patient called to cancel\"}"))
            .andExpect(status().isOk());
        PatientRecall reopened = recallRepository.findById(recall.getId()).orElseThrow();
        assertThat(reopened.getStatus()).isEqualTo(RecallStatus.PENDING);
        // Review round 18: still pointing at the visit, so it can follow it back.
        assertThat(reopened.getLinkedAppointment().getId()).isEqualTo(appointmentId);
    }

    @Test
    @DisplayName("D985 review round 18: a missed visit brought back schedules its recall again, and its completion closes it")
    void aMissedVisitBroughtBackTakesItsRecallWithIt() throws Exception {
        LocalDate day = LocalDate.now().minusDays(1);
        Appointment visit = appointment(aicha, day, LocalTime.of(9, 0), AppointmentStatus.SCHEDULED);
        PatientRecall recall = recallRepository.save(PatientRecall.builder()
            .patient(aicha).hospital(hospital).department(department)
            .dueDate(day).reason("Contrôle").status(RecallStatus.SCHEDULED).linkedAppointment(visit).build());

        mockMvc.perform(put(API + "/appointments/{id}/status", visit.getId()).contextPath(API)
                .param("action", "no_show").with(asReceptionist())
                // QA D1126: a cancel or a no-show carries its reason.
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"Did not come\"}"))
            .andExpect(status().isOk());
        assertThat(recallRepository.findById(recall.getId()).orElseThrow().getStatus())
            .isEqualTo(RecallStatus.PENDING);

        // Its time is still free: the desk brings it back.
        mockMvc.perform(put(API + "/appointments/{id}/status", visit.getId()).contextPath(API)
                .param("action", "reschedule").with(asReceptionist()))
            .andExpect(status().isOk());
        assertThat(recallRepository.findById(recall.getId()).orElseThrow().getStatus())
            .isEqualTo(RecallStatus.SCHEDULED);
    }

    @Test
    @DisplayName("D985: a visit that does not answer the recall leaves it open; booking from the recall list links exactly that one")
    void onlyTheVisitARecallAsksForSchedulesIt() throws Exception {
        PatientRecall review = recallRepository.save(PatientRecall.builder()
            .patient(aicha).hospital(hospital)
            .dueDate(LocalDate.now().plusMonths(6)).reason("Bilan diabète").build());

        // An acute visit tomorrow: the recall names no department or clinician, so only an explicit link moves it.
        mockMvc.perform(post(API + "/appointments").contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content(appointmentBody(aicha, LocalDate.now().plusDays(1), "08:00", "08:30", "Fièvre"))
                .with(asReceptionist()))
            .andExpect(status().isCreated());
        assertThat(recallRepository.findById(review.getId()).orElseThrow().getStatus()).isEqualTo(RecallStatus.PENDING);

        String body = appointmentBody(aicha, LocalDate.now().plusMonths(6), "09:00", "09:30", "Bilan")
            .replace("\"reason\"", "\"recallId\":\"" + review.getId() + "\",\"reason\"");
        mockMvc.perform(post(API + "/appointments").contextPath(API)
                .contentType(MediaType.APPLICATION_JSON).content(body)
                .with(asReceptionist()))
            .andExpect(status().isCreated());
        assertThat(recallRepository.findById(review.getId()).orElseThrow().getStatus())
            .isEqualTo(RecallStatus.SCHEDULED);
    }

    // ---------------------------------------------------------------- insurance

    @Test
    @DisplayName("D925: linking a new policy stores it, named after its payer when no name is typed, and as primary")
    void linkingANewPolicyWorks() throws Exception {
        for (boolean primary : List.of(false, true)) {
            String policy = "AMU-2026-00451" + (primary ? "2" : "1");
            mockMvc.perform(put(API + "/patient-insurances/link").contextPath(API)
                    .header("X-Hospital-Id", hospital.getId().toString())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                        {"patientId":"%s","hospitalId":"%s","payerCode":"CNAMU","policyNumber":"%s","primary":%s}
                        """.formatted(aicha.getId(), hospital.getId(), policy, primary))
                    .with(asReceptionist()))
                .andExpect(status().isOk());
        }

        var stored = insuranceRepository.findAll();
        assertThat(stored).hasSize(2)
            .allSatisfy(i -> assertThat(i.getProviderName()).isEqualTo("CNAMU"));
        assertThat(stored).filteredOn(i -> i.isPrimary()).hasSize(1);
    }

    // ------------------------------------------------------------- demographics

    @Test
    @DisplayName("D926: the desk corrects name, DOB, phone, address and the guardian; a fresh read shows every field")
    void theDeskCorrectsDemographics() throws Exception {
        mockMvc.perform(patch(API + "/patients/{id}", aicha.getId()).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"firstName":"Aïchatou","lastName":"Kaboré","dateOfBirth":"1991-07-23","gender":"F",
                     "phoneNumberPrimary":"70 16 10 98","city":"Bobo-Dioulasso","addressLine1":"Secteur 22",
                     "emergencyContactName":"Mariam Ouattara","emergencyContactPhone":"70001014",
                     "emergencyContactRelationship":"Mère"}
                    """)
                .with(asReceptionist()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.emergencyContactRelationship").value("Mère"));

        Patient stored = patientRepository.findById(aicha.getId()).orElseThrow();
        assertThat(stored.getFirstName()).isEqualTo("Aïchatou");
        assertThat(stored.getDateOfBirth()).isEqualTo(LocalDate.of(1991, 7, 23));
        assertThat(stored.getPhoneNumberPrimary()).isEqualTo("+22670161098");
        assertThat(stored.getCity()).isEqualTo("Bobo-Dioulasso");
        assertThat(stored.getEmergencyContactName()).isEqualTo("Mariam Ouattara");
        assertThat(stored.getEmergencyContactPhone()).isEqualTo("+22670001014");
        assertThat(stored.getEmergencyContactRelationship()).isEqualTo("Mère");
        // The correction is audited, naming the fields and never their values.
        var audit = applicationContext.getBean(com.example.hms.repository.AuditEventLogRepository.class).findAll()
            .stream()
            .filter(a -> a.getEventType() == com.example.hms.enums.AuditEventType.PATIENT_UPDATE
                && aicha.getId().toString().equals(a.getResourceId())
                && a.getEventDescription() != null && a.getEventDescription().startsWith("Patient demographics"))
            .toList();
        assertThat(audit).hasSize(1);
        assertThat(audit.get(0).getEventDescription()).contains("firstName").doesNotContain("Aïchatou");
    }

    @Test
    @DisplayName("D-SMS-1: a phone corrected at the desk reaches the account that waits for its activation, where the activation code goes")
    void aCorrectedPhoneReachesTheSignInAccount() throws Exception {
        UUID accountId = aicha.getUser().getId();
        // As a registration leaves them: the account signs in with the record's number and waits for
        // its activation.
        User registered = userRepository.findById(accountId).orElseThrow();
        registered.setPhoneNumber("+22670161099");
        registered.setActive(false);
        userRepository.saveAndFlush(registered);
        String before = "+22670161099";

        mockMvc.perform(patch(API + "/patients/{id}", aicha.getId()).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"phoneNumberPrimary\":\"70 16 10 97\"}")
                .with(asReceptionist()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.accountPhoneSynced").value(true))
            .andExpect(jsonPath("$.accountPhoneSyncIssue").doesNotExist());

        assertThat(before).isNotEqualTo("+22670161097");
        assertThat(patientRepository.findById(aicha.getId()).orElseThrow().getPhoneNumberPrimary())
            .isEqualTo("+22670161097");
        User account = userRepository.findById(accountId).orElseThrow();
        assertThat(account.getPhoneNumber()).isEqualTo("+22670161097");
        // Found by the number, as the reset-by-SMS and the sign-in look it up (the unique entry followed).
        assertThat(userRepository.findByPhoneNumber("+22670161097")).map(User::getId).contains(accountId);
        assertThat(userRepository.findByPhoneNumber(before)).isEmpty();

        // An edit that leaves the phone alone says nothing about the account.
        mockMvc.perform(patch(API + "/patients/{id}", aicha.getId()).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"city\":\"Koudougou\",\"phoneNumberPrimary\":\"70 16 10 97\"}")
                .with(asReceptionist()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.accountPhoneSynced").doesNotExist());
    }

    @Test
    @DisplayName("D-SMS-1: an activated account keeps its sign-in phone when the desk corrects the record, and the desk is told")
    void anActivatedAccountKeepsItsSignInPhone() throws Exception {
        UUID accountId = aicha.getUser().getId();
        User activated = userRepository.findById(accountId).orElseThrow();
        activated.setPhoneNumber("+22670161099");
        activated.setActive(true);
        userRepository.saveAndFlush(activated);

        mockMvc.perform(patch(API + "/patients/{id}", aicha.getId()).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"phoneNumberPrimary\":\"70 16 10 97\"}")
                .with(asReceptionist()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.accountPhoneSynced").value(false))
            .andExpect(jsonPath("$.accountPhoneSyncIssue").value("ACCOUNT_ACTIVE_VERIFY_REQUIRED"));

        assertThat(patientRepository.findById(aicha.getId()).orElseThrow().getPhoneNumberPrimary())
            .isEqualTo("+22670161097");
        assertThat(userRepository.findById(accountId).orElseThrow().getPhoneNumber()).isEqualTo("+22670161099");
    }

    @Test
    @DisplayName("D-SMS-1: a number another account holds is saved on the record, the account keeps its own, and the desk is told")
    void aNumberOnAnotherAccountStaysOnTheRecordOnly() throws Exception {
        UUID accountId = aicha.getUser().getId();
        // As a registration leaves them: the account signs in with the record's number and waits for
        // its activation.
        User registered = userRepository.findById(accountId).orElseThrow();
        registered.setPhoneNumber("+22670161099");
        registered.setActive(false);
        userRepository.saveAndFlush(registered);
        String before = "+22670161099";
        // The mother's number: her own account signs in with it, her child's record may carry it.
        Patient mother = patient("Mariam", "Kaboré", LocalDate.of(1965, 3, 2), "70161050");
        String mothersNumber = "+22670161050";
        User mothersAccount = userRepository.findById(mother.getUser().getId()).orElseThrow();
        mothersAccount.setPhoneNumber(mothersNumber);
        userRepository.save(mothersAccount);

        String answer = mockMvc.perform(patch(API + "/patients/{id}", aicha.getId()).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"phoneNumberPrimary\":\"" + mothersNumber + "\"}")
                .with(asReceptionist()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.accountPhoneSynced").value(false))
            .andExpect(jsonPath("$.accountPhoneSyncIssue").value("PHONE_ON_ANOTHER_ACCOUNT"))
            .andReturn().getResponse().getContentAsString();

        assertThat(patientRepository.findById(aicha.getId()).orElseThrow().getPhoneNumberPrimary())
            .isEqualTo(mothersNumber);
        assertThat(userRepository.findById(accountId).orElseThrow().getPhoneNumber()).isEqualTo(before);
        assertThat(userRepository.findById(mother.getUser().getId()).orElseThrow().getPhoneNumber())
            .isEqualTo(mothersNumber);
        // Never whose account holds it.
        assertThat(answer).doesNotContain(mother.getUser().getId().toString(), "Mariam");
    }

    @Test
    @DisplayName("D926 review: an address-only correction is audited too, naming the field")
    void anAddressOnlyCorrectionIsAudited() throws Exception {
        mockMvc.perform(patch(API + "/patients/{id}", aicha.getId()).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON).content("{\"city\":\"Koudougou\"}")
                .with(asReceptionist()))
            .andExpect(status().isOk());

        var audit = applicationContext.getBean(com.example.hms.repository.AuditEventLogRepository.class).findAll()
            .stream()
            .filter(a -> a.getEventType() == com.example.hms.enums.AuditEventType.PATIENT_UPDATE
                && aicha.getId().toString().equals(a.getResourceId())
                && a.getEventDescription() != null && a.getEventDescription().startsWith("Patient demographics"))
            .toList();
        assertThat(audit).singleElement().satisfies(a ->
            assertThat(a.getEventDescription()).contains("address").doesNotContain("Koudougou"));
    }

    @Test
    @DisplayName("D926 review round 8: a field resent with its stored value is not named, and a no-op PATCH writes no audit")
    void onlyRealChangesAreAudited() throws Exception {
        String body = "{\"lastName\":\"Kaboré\",\"city\":\"Koudougou\"}";
        for (int i = 0; i < 2; i++) {
            mockMvc.perform(patch(API + "/patients/{id}", aicha.getId()).contextPath(API)
                    .contentType(MediaType.APPLICATION_JSON).content(body)
                    .with(asReceptionist()))
                .andExpect(status().isOk());
        }

        var audit = applicationContext.getBean(com.example.hms.repository.AuditEventLogRepository.class).findAll()
            .stream()
            .filter(a -> a.getEventType() == com.example.hms.enums.AuditEventType.PATIENT_UPDATE
                && aicha.getId().toString().equals(a.getResourceId())
                && a.getEventDescription() != null && a.getEventDescription().startsWith("Patient demographics"))
            .toList();
        // The first PATCH moved the city (lastName was already Kaboré); the second changed nothing.
        assertThat(audit).singleElement().satisfies(a -> {
            assertThat(a.getEventDescription()).contains("address").doesNotContain("lastName");
            // Round 12: anchored at the desk's hospital, so its audit log shows it.
            assertThat(a.getHospitalId()).isEqualTo(hospital.getId());
        });
    }

    @Test
    @DisplayName("D926: a required field sent blank is refused and nothing is changed")
    void blanksAreRefused() throws Exception {
        for (String body : List.of("{\"lastName\":\"  \"}", "{\"phoneNumberPrimary\":\" \"}",
                "{\"gender\":\"\"}")) {
            mockMvc.perform(patch(API + "/patients/{id}", aicha.getId()).contextPath(API)
                    .contentType(MediaType.APPLICATION_JSON).content(body)
                    .with(asReceptionist()))
                .andExpect(status().isBadRequest());
        }

        Patient stored = patientRepository.findById(aicha.getId()).orElseThrow();
        assertThat(stored.getLastName()).isEqualTo("Kaboré");
        assertThat(stored.getPhoneNumberPrimary()).isEqualTo("70161099");
        assertThat(stored.getGender()).isEqualTo("F");
    }

    // ------------------------------------------------------------ match/search

    @Test
    @DisplayName("D924: the duplicate check finds the same name and birth date whatever phone is typed")
    void theDuplicateCheckIgnoresADifferentPhone() throws Exception {
        mockMvc.perform(post(API + "/reception/patients/duplicate-candidates").contextPath(API).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Aicha Kabore\",\"dob\":\"1991-07-22\",\"phone\":\"+22670161000\"}")
                .with(asReceptionist()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$", hasSize(1)))
            .andExpect(jsonPath("$[0].patientId").value(aicha.getId().toString()));
    }

    @Test
    @DisplayName("D942: the registration match finds a number stored as typed, whatever format is typed now")
    void theRegistrationMatchFoldsPhoneFormats() throws Exception {
        for (String typed : List.of("+22670161099", "70 16 10 99", "0022670161099")) {
            mockMvc.perform(post(API + "/patients/registration-match").contextPath(API).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"phone\":\"" + typed + "\"}").with(asReceptionist()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].patientId", hasItem(aicha.getId().toString())));
        }
    }

    @Test
    @DisplayName("D943/D942: the patient list search ignores accents, and the picker search ignores phone formatting")
    void theSearchFoldsAccentsAndPhones() throws Exception {
        for (String typed : List.of("Kabore", "Aicha", "aïcha kaboré", "Kaboré Aïcha")) {
            mockMvc.perform(post(API + "/patients/term-search").contextPath(API).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"search\":\"" + typed + "\"}").with(asReceptionist()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].id", hasItem(aicha.getId().toString())));
        }
        mockMvc.perform(post(API + "/patients/search").contextPath(API).contentType(MediaType.APPLICATION_JSON)
                .content("{\"phone\":\"+226 70 16 10 99\"}").with(asReceptionist()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[*].id", hasItem(aicha.getId().toString())));
    }

    @Test
    @DisplayName("D926 review: a child may carry the mother's number; both are stored in E.164")
    void aSharedFamilyNumberIsAllowed() throws Exception {
        Patient child = patient("Ibrahim", "Ouattara", LocalDate.of(2020, 3, 1), "76112233");
        mockMvc.perform(patch(API + "/patients/{id}", child.getId()).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON).content("{\"phoneNumberPrimary\":\"70 16 10 99\"}")
                .with(asReceptionist()))
            .andExpect(status().isOk());
        mockMvc.perform(patch(API + "/patients/{id}", aicha.getId()).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON).content("{\"phoneNumberPrimary\":\"+22670161099\"}")
                .with(asReceptionist()))
            .andExpect(status().isOk());

        assertThat(patientRepository.findById(child.getId()).orElseThrow().getPhoneNumberPrimary())
            .isEqualTo("+22670161099");
        assertThat(patientRepository.findById(aicha.getId()).orElseThrow().getPhoneNumberPrimary())
            .isEqualTo("+22670161099");
        // Both are found by the number, however it is typed.
        mockMvc.perform(post(API + "/patients/registration-match").contextPath(API).contentType(MediaType.APPLICATION_JSON)
                .content("{\"phone\":\"70161099\"}").with(asReceptionist()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$", hasSize(2)));
    }

    @Test
    @DisplayName("D937 review: a no-show whose freed time was rebooked can still be moved on")
    void aMissedVisitWhoseTimeWasRebookedCanBeMovedOn() throws Exception {
        LocalDate day = LocalDate.now().minusDays(1);
        Appointment missed = appointment(aicha, day, LocalTime.of(9, 0), AppointmentStatus.NO_SHOW);
        Patient other = patient("Karim", "Sanogo", LocalDate.of(1985, 1, 3), "76112244");
        appointment(other, day, LocalTime.of(9, 0), AppointmentStatus.SCHEDULED);

        // Review round 8: parking it in RESCHEDULED AT ITS OWN TIME (the status
        // action) would hold 09:00 next to the visit booked there: refused.
        mockMvc.perform(put(API + "/appointments/{id}/status", missed.getId()).contextPath(API)
                .param("action", "reschedule").with(asReceptionist()))
            .andExpect(status().isBadRequest());
        assertThat(appointmentRepository.findById(missed.getId()).orElseThrow().getStatus())
            .isEqualTo(AppointmentStatus.NO_SHOW);

        // Moving it on to a free time (the PUT, checked at the new time) works.
        LocalDate newDay = LocalDate.now().plusDays(3);
        mockMvc.perform(put(API + "/appointments/{id}", missed.getId()).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content(appointmentBody(aicha, newDay, "11:00", "11:30", "demo-r16")
                    .replace("\"reason\"", "\"status\":\"RESCHEDULED\",\"reason\""))
                .with(asReceptionist()))
            .andExpect(status().isOk());
        Appointment moved = appointmentRepository.findById(missed.getId()).orElseThrow();
        assertThat(moved.getStatus()).isEqualTo(AppointmentStatus.RESCHEDULED);
        assertThat(moved.getAppointmentDate()).isEqualTo(newDay);
    }

    @Test
    @DisplayName("D942 review: appointments looked up by phone find a number stored in E.164, typed any way")
    void appointmentsByPhoneFoldTheFormat() throws Exception {
        mockMvc.perform(patch(API + "/patients/{id}", aicha.getId()).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON).content("{\"phoneNumberPrimary\":\"70 16 10 99\"}")
                .with(asReceptionist()))
            .andExpect(status().isOk());
        appointment(aicha, LocalDate.now().plusDays(2), LocalTime.of(10, 0), AppointmentStatus.SCHEDULED);

        for (String typed : List.of("70161099", "70 16 10 99", "+22670161099")) {
            mockMvc.perform(post(API + "/lookup/appointment/patient/phone").contextPath(API).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"phone\":\"" + typed + "\"}")
                    .with(asReceptionist()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)));
        }
    }

    @Test
    @DisplayName("D943 review: the EMPI and audit name lookup ignores accents too")
    void theEmpiNameLookupFoldsAccents() {
        assertThat(patientRepository.findByFirstNameContainingIgnoreCaseOrLastNameContainingIgnoreCase("aicha", "zzz"))
            .extracting(Patient::getId).contains(aicha.getId());
        assertThat(patientRepository.findByFirstNameContainingIgnoreCaseOrLastNameContainingIgnoreCase("zzz", "KABORE"))
            .extracting(Patient::getId).contains(aicha.getId());
        // Review round 14: '%' and '_' are literal, as the derived query escaped them.
        assertThat(patientRepository.findByFirstNameContainingIgnoreCaseOrLastNameContainingIgnoreCase("%", "_"))
            .extracting(Patient::getId).doesNotContain(aicha.getId());
        assertThat(patientRepository.findByFirstNameContainingIgnoreCaseOrLastNameContainingIgnoreCase("a_cha", "zzz"))
            .extracting(Patient::getId).doesNotContain(aicha.getId());
    }

    // ------------------------------------------- the other write endpoints

    @Test
    @DisplayName("PUT /patients/{id} round trip: the replaced fields are stored, the phone in E.164")
    void aPatientPutPersists() throws Exception {
        mockMvc.perform(put(API + "/patients/{id}", aicha.getId()).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"firstName":"Aïcha","lastName":"Kaboré","dateOfBirth":"1991-07-22","gender":"F",
                     "phoneNumberPrimary":"70 16 10 99","city":"Koudougou","country":"Burkina Faso",
                     "emergencyContactName":"Adjaratou Kaboré","emergencyContactRelationship":"Mère",
                     "userId":"%s","hospitalId":"%s"}
                    """.formatted(aicha.getUser().getId(), hospital.getId()))
                .with(asReceptionist()))
            .andExpect(status().isOk());

        Patient stored = patientRepository.findById(aicha.getId()).orElseThrow();
        assertThat(stored.getCity()).isEqualTo("Koudougou");
        assertThat(stored.getEmergencyContactRelationship()).isEqualTo("Mère");
        assertThat(stored.getPhoneNumberPrimary()).isEqualTo("+22670161099");
    }

    @Test
    @DisplayName("RCPT-CLIN: a desk PUT keeps the clinical text it cannot read; a desk PATCH of it is refused")
    void aDeskPutKeepsTheClinicalText() throws Exception {
        aicha.setMedicalHistorySummary("Ant\u00e9c\u00e9dent de l'interne");
        aicha.setCareTeamNotes("Note de l'\u00e9quipe");
        aicha.setChronicConditions("HTA");
        patientRepository.saveAndFlush(aicha);

        mockMvc.perform(put(API + "/patients/{id}", aicha.getId()).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"firstName":"A\u00efcha","lastName":"Kabor\u00e9","dateOfBirth":"1991-07-22","gender":"F",
                     "phoneNumberPrimary":"70 16 10 99","city":"Koudougou","country":"Burkina Faso",
                     "emergencyContactName":"Adjaratou Kabor\u00e9","emergencyContactRelationship":"M\u00e8re",
                     "medicalHistorySummary":"","careTeamNotes":"","chronicConditions":[],
                     "userId":"%s","hospitalId":"%s"}
                    """.formatted(aicha.getUser().getId(), hospital.getId()))
                .with(asReceptionist()))
            .andExpect(status().isOk());
        mockMvc.perform(patch(API + "/patients/{id}", aicha.getId()).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"careTeamNotes\":\"\"}")
                .with(asReceptionist()))
            .andExpect(status().isForbidden());

        Patient stored = patientRepository.findById(aicha.getId()).orElseThrow();
        assertThat(stored.getCity()).isEqualTo("Koudougou");
        assertThat(stored.getMedicalHistorySummary()).isEqualTo("Ant\u00e9c\u00e9dent de l'interne");
        assertThat(stored.getCareTeamNotes()).isEqualTo("Note de l'\u00e9quipe");
        assertThat(stored.getChronicConditions()).isEqualTo("HTA");
    }

    @Test
    @DisplayName("D1383: PUT /patients/{id} refuses a blood type outside ABO x Rh by name, as PATCH does; a valid one is stored")
    void aPatientPutRefusesAFreeTextBloodType() throws Exception {
        String body = """
            {"firstName":"Aïcha","lastName":"Kaboré","dateOfBirth":"1991-07-22","gender":"F",
             "phoneNumberPrimary":"70 16 10 99","city":"Koudougou","country":"Burkina Faso",
             "emergencyContactName":"Adjaratou Kaboré","emergencyContactRelationship":"Mère",
             "bloodType":"%s","userId":"%s","hospitalId":"%s"}
            """;
        for (String bad : List.of("ZZ", "B", "Q-")) {
            mockMvc.perform(put(API + "/patients/{id}", aicha.getId()).contextPath(API)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(body.formatted(bad, aicha.getUser().getId(), hospital.getId()))
                    .with(asReceptionist()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors.bloodType").exists());
            assertThat(patientRepository.findById(aicha.getId()).orElseThrow().getBloodType()).as(bad)
                .isNotEqualTo(bad);
        }
        mockMvc.perform(put(API + "/patients/{id}", aicha.getId()).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body.formatted("ab-", aicha.getUser().getId(), hospital.getId()))
                .with(asDoctor()))
            .andExpect(status().isOk());
        assertThat(patientRepository.findById(aicha.getId()).orElseThrow().getBloodType()).isEqualTo("AB-");

        // User decision 2026-11-06: the desk's whole-record PUT does not touch the type it cannot read.
        mockMvc.perform(put(API + "/patients/{id}", aicha.getId()).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body.formatted("o+", aicha.getUser().getId(), hospital.getId()))
                .with(asReceptionist()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.bloodType").doesNotExist());
        assertThat(patientRepository.findById(aicha.getId()).orElseThrow().getBloodType()).isEqualTo("AB-");
    }

    @Test
    @DisplayName("PUT /patient-insurances/{id} and /{id}/link round trips: the edit and the primary flag are stored")
    void insuranceEditsPersist() throws Exception {
        mockMvc.perform(put(API + "/patient-insurances/link").contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"patientId":"%s","hospitalId":"%s","payerCode":"CNAMU","policyNumber":"AMU-1"}
                    """.formatted(aicha.getId(), hospital.getId()))
                .with(asReceptionist()))
            .andExpect(status().isOk());
        UUID insuranceId = insuranceRepository.findAll().get(0).getId();

        mockMvc.perform(put(API + "/patient-insurances/{id}", insuranceId).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"patientId":"%s","providerName":"Caisse Nationale AMU","policyNumber":"AMU-2"}
                    """.formatted(aicha.getId()))
                .with(asReceptionist()))
            .andExpect(status().isOk());
        mockMvc.perform(put(API + "/patient-insurances/{id}/link", insuranceId).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"patientId":"%s","hospitalId":"%s","primary":true}
                    """.formatted(aicha.getId(), hospital.getId()))
                .with(asReceptionist()))
            .andExpect(status().isOk());

        var stored = insuranceRepository.findById(insuranceId).orElseThrow();
        assertThat(stored.getProviderName()).isEqualTo("Caisse Nationale AMU");
        assertThat(stored.getPolicyNumber()).isEqualTo("AMU-2");
    }

    /**
     * Billing-money plan PR 6: reception links a coverage to a plan of its own hospital (the "Formule" picker); the
     * link is stored and read back with the plan's and the payer's names, a plan of another hospital answers 404,
     * and null removes the link. Fictional payers only (docs/plan/test-hospital).
     */
    @Test
    @DisplayName("PUT /patient-insurances/{id}/payer-plan round trip: a plan of the hospital is stored, another's is 404")
    void aCoverageIsLinkedToAPayerPlanOfItsHospital() throws Exception {
        var payers = applicationContext.getBean(com.example.hms.repository.PayerRepository.class);
        var plans = applicationContext.getBean(com.example.hms.repository.PayerPlanRepository.class);
        var payerA = payers.save(com.example.hms.model.Payer.builder().hospitalId(hospital.getId())
            .code("AMU-TEST").name("Assurance maladie test (FICTIVE)")
            .payerType(com.example.hms.enums.PayerType.AMU).active(true).build());
        var planA = plans.save(com.example.hms.model.PayerPlan.builder().hospitalId(hospital.getId())
            .payerId(payerA.getId()).code("AMU-BASE").name("Formule Base").effectiveFrom(LocalDate.now()).build());
        // Hospital B: a real row, so the Postgres replay (AppointmentBookingEndpointPostgresIT) holds its FKs.
        UUID hospitalB = hospitalRepository.save(Hospital.builder()
            .name("R16 Desk Hospital B").code("R16DB" + nextId()).city("Ouagadougou").country("Burkina Faso")
            .address("2 Main St").phoneNumber("+226554" + nextId()).email("r16db" + nextId() + "@hospital.test")
            .organization(organization).build()).getId();
        var payerB = payers.save(com.example.hms.model.Payer.builder().hospitalId(hospitalB)
            .code("MUT-TEST-B").name("Mutuelle Test B (FICTIVE)")
            .payerType(com.example.hms.enums.PayerType.MUTUELLE).active(true).build());
        var planB = plans.save(com.example.hms.model.PayerPlan.builder().hospitalId(hospitalB)
            .payerId(payerB.getId()).code("MTB-ESS").name("Formule B").effectiveFrom(LocalDate.now()).build());

        mockMvc.perform(put(API + "/patient-insurances/link").contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"patientId":"%s","hospitalId":"%s","payerCode":"AMU-TEST","policyNumber":"BC2-0001"}
                    """.formatted(aicha.getId(), hospital.getId()))
                .with(asReceptionist()))
            .andExpect(status().isOk());
        UUID insuranceId = insuranceRepository.findAll().get(0).getId();

        mockMvc.perform(put(API + "/patient-insurances/{id}/payer-plan", insuranceId).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"payerPlanId\":\"%s\"}".formatted(planB.getId()))
                .with(asReceptionist()))
            .andExpect(status().isNotFound());
        assertThat(insuranceRepository.findById(insuranceId).orElseThrow().getPayerPlanId()).isNull();

        mockMvc.perform(put(API + "/patient-insurances/{id}/payer-plan", insuranceId).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"payerPlanId\":\"%s\"}".formatted(planA.getId()))
                .with(asReceptionist()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.payerPlanName").value("Formule Base"))
            .andExpect(jsonPath("$.planPayerName").value("Assurance maladie test (FICTIVE)"));
        assertThat(insuranceRepository.findById(insuranceId).orElseThrow().getPayerPlanId())
            .isEqualTo(planA.getId());
        mockMvc.perform(get(API + "/patient-insurances/patient/{id}", aicha.getId()).contextPath(API)
                .with(asReceptionist()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[0].payerPlanId").value(planA.getId().toString()))
            .andExpect(jsonPath("$[0].payerPlanCode").value("AMU-BASE"));

        mockMvc.perform(put(API + "/patient-insurances/{id}/payer-plan", insuranceId).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"payerPlanId\":null}")
                .with(asReceptionist()))
            .andExpect(status().isOk());
        assertThat(insuranceRepository.findById(insuranceId).orElseThrow().getPayerPlanId()).isNull();
    }

    @Test
    @DisplayName("PUT /assignments/{id} round trip: the hospital admin's edit is stored")
    void anAssignmentEditPersists() throws Exception {
        User admin = userRepository.save(user("hadm"));
        assignmentRepository.save(assignment(admin, role("ROLE_HOSPITAL_ADMIN")));
        User nurse = userRepository.save(user("nur"));
        UserRoleHospitalAssignment nurseRow = assignmentRepository.save(assignment(nurse, role("ROLE_NURSE")));
        LocalDate start = LocalDate.now().minusDays(3);

        mockMvc.perform(put(API + "/assignments/{id}", nurseRow.getId()).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"userId":"%s","hospitalId":"%s","roleId":"%s","startDate":"%s"}
                    """.formatted(nurse.getId(), hospital.getId(), nurseRow.getRole().getId(), start))
                .with(as(admin, "ROLE_HOSPITAL_ADMIN")))
            .andExpect(status().isOk());

        assertThat(assignmentRepository.findById(nurseRow.getId()).orElseThrow().getStartDate()).isEqualTo(start);
    }

    @Test
    @DisplayName("QA R97-31: a walk-in admitted the same day is one episode, billed one consultation")
    void aWalkInAdmittedTheSameDayPaysOneConsultation() throws Exception {
        org.springframework.jdbc.core.JdbcTemplate jdbc =
            applicationContext.getBean(org.springframework.jdbc.core.JdbcTemplate.class);
        // The billing desk owns the lines of a visit whose clinician has no assignment of their own.
        assignmentRepository.save(assignment(userRepository.save(user("bill")), role("ROLE_BILLING_SPECIALIST")));
        User doctorUser = doctor.getUser();

        // 1. The desk registers the walk-in: POST /encounters, the reception's call.
        String walkInJson = mockMvc.perform(post(API + "/encounters").contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"patientId":"%s","hospitalId":"%s","staffId":"%s","departmentId":"%s","encounterType":"CONSULTATION",
                     "status":"ARRIVED","chiefComplaint":"Douleur abdominale"}
                    """.formatted(aicha.getId(), hospital.getId(), doctor.getId(), department.getId()))
                .with(asReceptionist()))
            .andExpect(status().is2xxSuccessful())
            .andReturn().getResponse().getContentAsString();
        UUID walkInId = UUID.fromString(com.jayway.jsonpath.JsonPath.read(walkInJson, "$.id"));

        // 2. The doctor admits the patient as an emergency while the walk-in is still open: POST /admissions.
        String admissionJson = mockMvc.perform(post(API + "/admissions").contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"patientId":"%s","hospitalId":"%s","admittingProviderId":"%s","departmentId":"%s",
                     "admissionType":"EMERGENCY","acuityLevel":"LEVEL_3_MAJOR","admissionDateTime":"%s",
                     "chiefComplaint":"Douleur abdominale"}
                    """.formatted(aicha.getId(), hospital.getId(), doctor.getId(), department.getId(),
                        LocalDateTime.now().withNano(0)))
                .with(as(doctorUser, ROLE_DOCTOR)))
            .andExpect(status().is2xxSuccessful())
            // The admission ended the walk-in and records it as the visit it came from: one episode.
            .andExpect(jsonPath("$.originatingEncounterId").value(walkInId.toString()))
            .andReturn().getResponse().getContentAsString();
        UUID admissionId = UUID.fromString(com.jayway.jsonpath.JsonPath.read(admissionJson, "$.id"));
        UUID stayVisitId = UUID.fromString(com.jayway.jsonpath.JsonPath.read(admissionJson, "$.encounterId"));
        assertThat(encounterRepository.findById(walkInId).orElseThrow().getStatus())
            .isEqualTo(com.example.hms.enums.EncounterStatus.COMPLETED);
        assertThat(stayVisitId).isNotEqualTo(walkInId);

        // The walk-in was billed its consultation when the admission closed it.
        assertThat(consultationLinesOf(jdbc, walkInId)).as("the walk-in's consultation").isEqualTo(1);

        // This H2 database cannot read back the empty JSON lists a new admission stores (PostgreSQL jsonb can):
        // they are cleared so the discharge can load the stay. Nothing the rule reads.
        jdbc.update("UPDATE public.admissions SET secondary_diagnoses = NULL, custom_orders = NULL, "
            + "consulting_physicians = NULL, follow_up_appointments = NULL, metadata = NULL WHERE id = ?", admissionId);

        // 3. The doctor discharges the stay: POST /admissions/{id}/discharge bills the stay's own visit.
        mockMvc.perform(post(API + "/admissions/{id}/discharge", admissionId).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"dischargeDisposition":"HOME","dischargeSummary":"Sortie sans complication",
                     "dischargeDiagnosis":"Colique","dischargingProviderId":"%s"}
                    """.formatted(doctor.getId()))
                .with(as(doctorUser, ROLE_DOCTOR)))
            .andExpect(status().is2xxSuccessful());

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM billing.billing_invoices WHERE encounter_id = ?",
            Integer.class, stayVisitId)).as("the stay has its own invoice").isEqualTo(1);
        assertThat(consultationLinesOf(jdbc, stayVisitId)).as("no second consultation on the stay").isZero();
        assertThat(consultationLinesOf(jdbc, walkInId)).as("the one consultation of the episode").isEqualTo(1);
        String code = jdbc.queryForObject("SELECT code FROM clinical.encounters WHERE id = ?", String.class, walkInId);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM support.audit_event_logs WHERE event_description = ? "
            + "AND event_type = 'CONSULTATION_FEE_NOT_REPEATED'",
            Integer.class, "Consultation fee not repeated: already billed on visit " + code)).isEqualTo(1);
    }

    /** R116-P1-01: what stood between the desk visit's bill and the admission. */
    enum ClosedVisit { SAME_DAY, DAY_BEFORE, INVOICE_CANCELLED }

    @org.junit.jupiter.params.ParameterizedTest(name = "{0}")
    @org.junit.jupiter.params.provider.EnumSource(ClosedVisit.class)
    @DisplayName("R116-P1-01: a visit billed and closed, then an admission: one fee the same day, else one each")
    void aClosedVisitThenAnAdmission(ClosedVisit before) throws Exception {
        org.springframework.jdbc.core.JdbcTemplate jdbc =
            applicationContext.getBean(org.springframework.jdbc.core.JdbcTemplate.class);
        assignmentRepository.save(assignment(userRepository.save(user("bill")), role("ROLE_BILLING_SPECIALIST")));
        User doctorUser = doctor.getUser();
        UUID visitId = UUID.fromString(com.jayway.jsonpath.JsonPath.read(mockMvc.perform(post(API + "/encounters")
                .contextPath(API).contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"patientId":"%s","hospitalId":"%s","staffId":"%s","departmentId":"%s","encounterType":"CONSULTATION",
                     "status":"ARRIVED","chiefComplaint":"Douleur abdominale"}
                    """.formatted(aicha.getId(), hospital.getId(), doctor.getId(), department.getId()))
                .with(asReceptionist()))
            .andExpect(status().is2xxSuccessful()).andReturn().getResponse().getContentAsString(), "$.id"));
        // The doctor has examined the patient; the check-out closes the visit and bills it.
        jdbc.update("UPDATE clinical.encounters SET status = 'READY_FOR_DISCHARGE' WHERE id = ?", visitId);
        mockMvc.perform(post(API + "/encounters/{id}/checkout", visitId).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON).content("{\"dischargeDiagnoses\":[\"Colique\"]}")
                .with(as(doctorUser, ROLE_DOCTOR)))
            .andExpect(status().is2xxSuccessful());
        assertThat(consultationLinesOf(jdbc, visitId)).as("the visit's consultation").isEqualTo(1);
        if (before == ClosedVisit.DAY_BEFORE) {
            jdbc.update("UPDATE clinical.encounters SET encounter_date = ?, checkout_timestamp = ? WHERE id = ?",
                LocalDateTime.now().minusDays(1), LocalDateTime.now().minusDays(1), visitId);
        } else if (before == ClosedVisit.INVOICE_CANCELLED) {
            jdbc.update("UPDATE billing.billing_invoices SET status = 'CANCELLED' WHERE encounter_id = ?", visitId);
        }

        String admissionJson = mockMvc.perform(post(API + "/admissions").contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"patientId":"%s","hospitalId":"%s","admittingProviderId":"%s","departmentId":"%s",
                     "admissionType":"EMERGENCY","acuityLevel":"LEVEL_3_MAJOR","admissionDateTime":"%s",
                     "chiefComplaint":"Douleur abdominale"}
                    """.formatted(aicha.getId(), hospital.getId(), doctor.getId(), department.getId(),
                        LocalDateTime.now().withNano(0)))
                .with(as(doctorUser, ROLE_DOCTOR)))
            .andExpect(status().is2xxSuccessful()).andReturn().getResponse().getContentAsString();
        UUID admissionId = UUID.fromString(com.jayway.jsonpath.JsonPath.read(admissionJson, "$.id"));
        UUID stayVisitId = UUID.fromString(com.jayway.jsonpath.JsonPath.read(admissionJson, "$.encounterId"));
        // As above: the H2 database cannot read back the empty JSON lists.
        jdbc.update("UPDATE public.admissions SET secondary_diagnoses = NULL, custom_orders = NULL, "
            + "consulting_physicians = NULL, follow_up_appointments = NULL, metadata = NULL WHERE id = ?", admissionId);
        mockMvc.perform(post(API + "/admissions/{id}/discharge", admissionId).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"dischargeDisposition":"HOME","dischargeSummary":"Sortie sans complication",
                     "dischargeDiagnosis":"Colique","dischargingProviderId":"%s"}
                    """.formatted(doctor.getId()))
                .with(as(doctorUser, ROLE_DOCTOR)))
            .andExpect(status().is2xxSuccessful());

        assertThat(consultationLinesOf(jdbc, stayVisitId)).as("consultations on the stay")
            .isEqualTo(before == ClosedVisit.SAME_DAY ? 0 : 1);
    }

    private static Integer consultationLinesOf(org.springframework.jdbc.core.JdbcTemplate jdbc, UUID visitId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM billing.invoice_items i JOIN billing.billing_invoices b "
            + "ON b.id = i.billing_invoice_id WHERE b.encounter_id = ? AND i.coverage_category = 'CONSULTATION'",
            Integer.class, visitId);
    }

    @Test
    @DisplayName("PATCH /reception/encounters/{id}/status round trip: the desk's move is stored")
    void aFlowBoardMovePersists() throws Exception {
        com.example.hms.model.Encounter visit = encounterRepository.save(com.example.hms.model.Encounter.builder()
            .patient(aicha).staff(doctor).hospital(hospital).assignment(doctorAssignment).department(department)
            .encounterType(com.example.hms.enums.EncounterType.CONSULTATION)
            .encounterDate(LocalDateTime.now()).status(com.example.hms.enums.EncounterStatus.ARRIVED)
            .code("R16ENC-" + nextId()).build());

        mockMvc.perform(patch(API + "/reception/encounters/{id}/status", visit.getId()).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"WAITING_FOR_PHYSICIAN\"}")
                .with(asReceptionist()))
            .andExpect(status().isNoContent());

        assertThat(encounterRepository.findById(visit.getId()).orElseThrow().getStatus())
            .isEqualTo(com.example.hms.enums.EncounterStatus.WAITING_FOR_PHYSICIAN);
    }

    @Test
    @DisplayName("PUT then DELETE /reception/patients/{id}/self-pay round trip: the declaration is stored, read back, and withdrawn")
    void aSelfPayDeclarationPersistsAndIsWithdrawn() throws Exception {
        mockMvc.perform(get(API + "/reception/patients/{id}/snapshot", aicha.getId()).contextPath(API)
                .with(asReceptionist()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.insurance.selfPay").value(false))
            .andExpect(jsonPath("$.alerts.missingInsurance").value(true));

        mockMvc.perform(put(API + "/reception/patients/{id}/self-pay", aicha.getId()).contextPath(API)
                .with(asReceptionist()))
            .andExpect(status().isNoContent());

        PatientHospitalRegistration declared = registrationRepository
            .findByPatientIdAndHospitalId(aicha.getId(), hospital.getId()).orElseThrow();
        assertThat(declared.getSelfPayDeclaredAt()).isNotNull();
        assertThat(declared.getSelfPayDeclaredBy()).isEqualTo(receptionist.getId());
        mockMvc.perform(get(API + "/reception/patients/{id}/snapshot", aicha.getId()).contextPath(API)
                .with(asReceptionist()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.insurance.selfPay").value(true))
            .andExpect(jsonPath("$.alerts.missingInsurance").value(false));

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .delete(API + "/reception/patients/{id}/self-pay", aicha.getId()).contextPath(API)
                .with(asReceptionist()))
            .andExpect(status().isNoContent());

        assertThat(registrationRepository.findByPatientIdAndHospitalId(aicha.getId(), hospital.getId())
            .orElseThrow().getSelfPayDeclaredAt()).isNull();
        mockMvc.perform(get(API + "/reception/patients/{id}/snapshot", aicha.getId()).contextPath(API)
                .with(asReceptionist()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.insurance.selfPay").value(false))
            .andExpect(jsonPath("$.alerts.missingInsurance").value(true));
    }

    // ------------------------------------------------------------------ helpers

    /** QA D1429: these visits are at times no slot is published for, so the desk says why. */
    protected String appointmentBody(Patient patient, LocalDate date, String start, String end, String notes) {
        return appointmentBodyOnASlot(patient, date, start, end, notes)
            .replace("\"reason\"", "\"overbookReason\":\"Demande du médecin\",\"reason\"");
    }

    private String appointmentBodyOnASlot(Patient patient, LocalDate date, String start, String end, String notes) {
        return """
            {"patientId":"%s","appointmentDate":"%s","startTime":"%s","endTime":"%s","staffId":"%s",
             "hospitalId":"%s","departmentId":"%s","reason":"Consultation","notes":"%s"}
            """.formatted(patient.getId(), date, start, end, doctor.getId(), hospital.getId(),
            department.getId(), notes);
    }

    private void publishedSlot(LocalDate date, LocalTime start, com.example.hms.enums.SlotStatus status) {
        slotRepository.save(com.example.hms.model.scheduling.AppointmentSlot.builder()
            .hospital(hospital).department(department).staff(doctor).slotDate(date)
            .startAt(date.atTime(start)).endAt(date.atTime(start).plusMinutes(20)).status(status).build());
    }

    private Appointment appointment(Patient patient, LocalDate date, LocalTime start, AppointmentStatus status) {
        Appointment a = new Appointment();
        a.setPatient(patient);
        a.setStaff(doctor);
        a.setHospital(hospital);
        a.setDepartment(department);
        a.setAssignment(doctorAssignment);
        a.setAppointmentDate(date);
        a.setStartTime(start);
        a.setEndTime(start.plusMinutes(30));
        a.setStatus(status);
        a.setReason("Consultation");
        a.setNotes("demo-r16");
        a.setCreatedBy(receptionist);
        return appointmentRepository.save(a);
    }

    private Patient patient(String first, String last, LocalDate dob, String phone) {
        String suffix = nextId();
        Patient p = patientRepository.save(Patient.builder()
            .firstName(first).lastName(last).dateOfBirth(dob).gender("F")
            .address("Secteur 15").city("Ouagadougou").country("Burkina Faso")
            .phoneNumberPrimary(phone).email("r16p" + suffix + "@patient.test")
            .emergencyContactName("Contact").emergencyContactPhone("71" + suffix)
            .organizationId(organization.getId()).hospitalId(hospital.getId())
            .user(userRepository.save(user("pat"))).build());
        registrationRepository.save(PatientHospitalRegistration.builder()
            .patient(p).hospital(hospital).mrn("CHW" + suffix)
            .registrationDate(LocalDate.now()).active(true).build());
        return p;
    }

    private Role role(String code) {
        return roleRepository.findByCode(code)
            .orElseGet(() -> roleRepository.save(Role.builder().name(code.substring(5)).code(code)
                .description(code).build()));
    }

    private UserRoleHospitalAssignment assignment(User user, Role role) {
        return UserRoleHospitalAssignment.builder()
            .assignmentCode("R16D-" + nextId()).description("r16").user(user).hospital(hospital).role(role)
            .startDate(LocalDate.now()).assignedAt(LocalDateTime.now()).active(true).build();
    }

    private User user(String prefix) {
        String suffix = nextId();
        return User.builder().username("r16d" + prefix + suffix).passwordHash("hashed")
            .email("r16d" + prefix + suffix + "@example.test").firstName(prefix).lastName("R16" + suffix)
            .phoneNumber("+22678" + suffix).isActive(true).build();
    }

    private RequestPostProcessor asDoctor() {
        return as(receptionist, "ROLE_DOCTOR");
    }

    protected RequestPostProcessor asReceptionist() {
        return as(receptionist, ROLE_RECEPTIONIST);
    }

    private RequestPostProcessor as(User caller, String roleCode) {
        Collection<GrantedAuthority> authorities = List.of(new SimpleGrantedAuthority(roleCode));
        CustomUserDetails principal = new CustomUserDetails(caller.getId(), caller.getUsername(),
            caller.getPasswordHash(), true, authorities);
        Authentication auth = new UsernamePasswordAuthenticationToken(principal, caller.getPasswordHash(),
            authorities);
        return request -> {
            SecurityContextHolder.getContext().setAuthentication(auth);
            HospitalContextHolder.setContext(HospitalContext.builder()
                .principalUserId(caller.getId())
                .principalUsername(caller.getUsername())
                .activeOrganizationId(organization.getId())
                .activeHospitalId(hospital.getId())
                .permittedOrganizationIds(Set.of(organization.getId()))
                .permittedHospitalIds(Set.of(hospital.getId()))
                .build());
            request.setUserPrincipal(auth);
            return authentication(auth).postProcessRequest(request);
        };
    }

    private String nextId() {
        return String.format("%06d", sequence.incrementAndGet());
    }

    @Test
    void quoteRequiresBothFieldsAndRejectsFreeText() throws Exception {
        String path = API + "/reception/patients/{id}/check-in-quote";
        mockMvc.perform(post(path, aicha.getId()).contextPath(API).with(asReceptionist())
                .contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.fieldErrors.appointmentId").exists())
            .andExpect(jsonPath("$.fieldErrors.visitType").exists());
        String request = """
            {"appointmentId":"%s","visitType":"CPN","chiefComplaint":"unexpected"}
            """.formatted(UUID.randomUUID());
        mockMvc.perform(post(path, aicha.getId()).contextPath(API).with(asReceptionist())
                .contentType(MediaType.APPLICATION_JSON).content(request))
            .andExpect(status().isBadRequest());
    }
}

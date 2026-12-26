package com.example.hms.controller;

import com.example.hms.BaseIT;
import com.example.hms.enums.EmploymentType;
import com.example.hms.enums.JobTitle;
import com.example.hms.enums.LabOrderStatus;
import com.example.hms.enums.OrganizationType;
import com.example.hms.model.Hospital;
import com.example.hms.model.LabResult;
import com.example.hms.model.LabInventoryItem;
import com.example.hms.model.LabTestDefinition;
import com.example.hms.model.LabTestReferenceRange;
import com.example.hms.model.Notification;
import com.example.hms.model.Organization;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientHospitalRegistration;
import com.example.hms.model.Role;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.payload.dto.CriticalValueReadBackRequestDTO;
import com.example.hms.payload.dto.LabOrderRequestDTO;
import com.example.hms.payload.dto.LabResultRequestDTO;
import com.example.hms.payload.dto.LabSpecimenRequestDTO;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.LabOrderRepository;
import com.example.hms.repository.LabInventoryItemRepository;
import com.example.hms.repository.LabResultRepository;
import com.example.hms.repository.LabTestDefinitionRepository;
import com.example.hms.repository.NotificationRepository;
import com.example.hms.repository.OrganizationRepository;
import com.example.hms.repository.PatientHospitalRegistrationRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.RoleRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.security.CustomUserDetails;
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
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Hospital → laboratory → ordering doctor, through the REAL filter chain and
 * the real services on H2.
 *
 * <p>The audit that led here found the pieces individually correct and the
 * flow broken: nothing advanced {@code LabOrderStatus}, so a released result
 * never reached the doctor's review queue (B2); the edge matcher 403'd roles
 * the annotation admits (B8); release admitted the ordering roles the
 * authority class excludes (B10) and skipped the tenancy guard (B11); and
 * normal results were auto-released with no human (B5). Each step below is
 * one of those, asserted at the HTTP boundary.
 */
@AutoConfigureMockMvc
class LabOrderEndToEndIT extends BaseIT {

    private static final String API = "/api";
    private static final String LAB_ORDERS = API + "/lab-orders";
    private static final String LAB_RESULTS = API + "/lab-results";
    private static final String LAB_ORDER_SPECIMENS = LAB_ORDERS + "/{id}/specimens";
    private static final String SPECIMEN_RECEIVE = API + "/lab-specimens/{id}/receive";
    private static final String RESULT_RELEASE = LAB_RESULTS + "/{id}/release";

    /**
     * r63 D2305: a release documents the laboratory's call; required for a
     * critical result, ignored for any other, so every release here sends it.
     * QA D3900: the read-back is checked against the result, so the call log
     * records the value as it was phoned through.
     */
    private String criticalCall(UUID resultId) throws Exception {
        LabResult reviewed = labResultRepository.findById(resultId).orElseThrow();
        String value = reviewed.getResultValue();
        return objectMapper.writeValueAsString(java.util.Map.of(
            "workflowVersion", reviewed.getWorkflowVersion(),
            "criticalCommunicatedTo", "Dr On Call",
            "criticalCommunicatedAt", java.time.LocalDateTime.now().minusMinutes(1).withNano(0).toString(),
            "criticalReadBack", value == null ? "" : value));
    }
    private static final String RESULT_ACKNOWLEDGE = LAB_RESULTS + "/{id}/acknowledge";
    private static final String RESULT_READ_BACK = LAB_RESULTS + "/{id}/critical-read-back";
    private static final String REVIEW_QUEUE = API + "/me/results/review-queue";

    private static final String ROLE_DOCTOR = "ROLE_DOCTOR";
    private static final String ROLE_NURSE = "ROLE_NURSE";
    private static final String ROLE_LAB_TECHNICIAN = "ROLE_LAB_TECHNICIAN";
    private static final String ROLE_LAB_SCIENTIST = "ROLE_LAB_SCIENTIST";
    private static final String ROLE_LAB_DIRECTOR = "ROLE_LAB_DIRECTOR";
    private static final String ROLE_QUALITY_MANAGER = "ROLE_QUALITY_MANAGER";

    /** Reference range 0-10 with a critical limit of 20 (QA D313: out of range alone is HIGH, not critical). */
    private static final double RANGE_MAX = 10.0;
    private static final double CRITICAL_HIGH = 20.0;
    private static final String NORMAL_VALUE = "5";
    private static final String CRITICAL_VALUE = "50";

    private final AtomicInteger sequence = new AtomicInteger();

    @Autowired private ApplicationContext applicationContext;
    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private OrganizationRepository organizationRepository;
    @Autowired private HospitalRepository hospitalRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private UserRoleHospitalAssignmentRepository assignmentRepository;
    @Autowired private StaffRepository staffRepository;
    @Autowired private PatientRepository patientRepository;
    @Autowired private PatientHospitalRegistrationRepository registrationRepository;
    @Autowired private LabTestDefinitionRepository labTestDefinitionRepository;
    @Autowired private LabOrderRepository labOrderRepository;
    @Autowired private LabInventoryItemRepository labInventoryItemRepository;
    @Autowired private LabResultRepository labResultRepository;
    @Autowired private NotificationRepository notificationRepository;

    private Organization organization;
    private Hospital hospital;
    private Hospital otherHospital;
    private Patient patient;
    private LabTestDefinition testDefinition;

    private Actor doctor;
    private Actor nurse;
    private Actor technician;
    private Actor scientist;
    private Actor director;
    private Actor qualityManager;
    private Actor labManager;
    private Actor foreignScientist;

    /** A signed-in person: the user row, their single assignment, and the authority the JWT would carry. */
    private record Actor(User user, UserRoleHospitalAssignment assignment, String role) {
        UUID assignmentId() {
            return assignment.getId();
        }
    }

    @Test
    void inventorySearchScopesActiveItemsAndPaginatesByNameOrCode() throws Exception {
        var items = List.of(
            LabInventoryItem.builder().hospital(hospital).name("Reagent Alpha").itemCode("MATCH-A").build(),
            LabInventoryItem.builder().hospital(hospital).name("Reagent Beta").itemCode("MATCH-B").build(),
            LabInventoryItem.builder().hospital(otherHospital).name("Reagent Foreign").itemCode("MATCH-F").build(),
            LabInventoryItem.builder().hospital(hospital).name("Reagent Inactive").itemCode("MATCH-I").active(false).build());
        labInventoryItemRepository.saveAllAndFlush(items);
        try {
            var first = labInventoryItemRepository.searchActive(hospital.getId(), "REAGENT", org.springframework.data.domain.PageRequest.of(0, 1));
            assertThat(first.getTotalElements()).isEqualTo(2);
            assertThat(first.getContent()).hasSize(1);
            var second = labInventoryItemRepository.searchActive(hospital.getId(), "match-b", org.springframework.data.domain.PageRequest.of(0, 10));
            assertThat(second.getContent()).extracting(LabInventoryItem::getItemCode).containsExactly("MATCH-B");
            assertThat(labInventoryItemRepository.searchActive(hospital.getId(), "foreign", org.springframework.data.domain.PageRequest.of(0, 10))).isEmpty();
            // A typed % or _ is a literal character, not a wildcard.
            assertThat(labInventoryItemRepository.searchActive(hospital.getId(), "%", org.springframework.data.domain.PageRequest.of(0, 10))).isEmpty();
            assertThat(labInventoryItemRepository.searchActive(hospital.getId(), "match_a", org.springframework.data.domain.PageRequest.of(0, 10))).isEmpty();
            mockMvc.perform(post(API + "/lab/inventory/hospital/{hospitalId}/search", hospital.getId())
                    .contextPath(API).with(scopedAs(labManager)).with(csrf())
                    .contentType(MediaType.APPLICATION_JSON).content("{\"query\":\"reagent\"}"))
                .andExpect(status().isOk());
            mockMvc.perform(post(API + "/lab/inventory/hospital/{hospitalId}/search", otherHospital.getId())
                    .contextPath(API).with(scopedAs(labManager)).with(csrf())
                    .contentType(MediaType.APPLICATION_JSON).content("{\"query\":\"reagent\"}"))
                .andExpect(status().isForbidden());
            // Another hospital's item, read by id while acting here: not found, as an unknown id
            // (the caller also holds a role at that hospital; they are not acting there).
            mockMvc.perform(get(API + "/lab/inventory/{id}", items.get(2).getId())
                    .contextPath(API).with(scopedAs(labManager)))
                .andExpect(status().isNotFound());
            mockMvc.perform(post(API + "/lab/inventory/hospital/{hospitalId}", otherHospital.getId())
                    .contextPath(API).with(scopedAs(labManager)).with(csrf())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"name\":\"Test\",\"itemCode\":\"X\",\"quantity\":1,\"reorderThreshold\":0}"))
                .andExpect(status().isForbidden());
        } finally {
            labInventoryItemRepository.deleteAll(items);
            labInventoryItemRepository.flush();
        }
    }

    @Test
    void labScientistMayReadScopedInventoryAndInstrumentsButNotWrite() throws Exception {
        for (String area : List.of("inventory", "instruments")) {
            String path = API + "/lab/" + area + "/hospital/{hospitalId}";
            mockMvc.perform(get(path, hospital.getId()).contextPath(API).with(scopedAs(scientist)))
                .andExpect(status().isOk());
            mockMvc.perform(get(path, otherHospital.getId()).contextPath(API).with(scopedAs(scientist)))
                .andExpect(status().isForbidden());
            String body = area.equals("inventory")
                ? "{\"name\":\"Test\",\"itemCode\":\"X\",\"quantity\":1,\"reorderThreshold\":0}"
                : "{\"name\":\"Test\",\"serialNumber\":\"X\"}";
            mockMvc.perform(post(path, hospital.getId()).contextPath(API).with(scopedAs(scientist)).with(csrf())
                    .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden());
        }
        mockMvc.perform(post(API + "/lab/inventory/hospital/{hospitalId}/search", hospital.getId())
                .contextPath(API).with(scopedAs(scientist)).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"query\":\"reagent\"}"))
            .andExpect(status().isOk());
    }

    @BeforeEach
    void seed() {
        wipe();

        organization = organizationRepository.save(Organization.builder()
            .name("Keneya Network")
            .code("ORG-" + nextId())
            .type(OrganizationType.HOSPITAL_CHAIN)
            .active(true)
            .build());
        hospital = saveHospital("Ordering Hospital");
        otherHospital = saveHospital("Somewhere Else");

        doctor = actor("doctor", ROLE_DOCTOR, hospital);
        nurse = actor("nurse", ROLE_NURSE, hospital);
        technician = actor("tech", ROLE_LAB_TECHNICIAN, hospital);
        scientist = actor("scientist", ROLE_LAB_SCIENTIST, hospital);
        director = actor("director", ROLE_LAB_DIRECTOR, hospital);
        qualityManager = actor("qm", ROLE_QUALITY_MANAGER, hospital);
        labManager = actor("labmgr", "ROLE_LAB_MANAGER", hospital);
        foreignScientist = actor("foreign", ROLE_LAB_SCIENTIST, otherHospital);

        staffRepository.save(Staff.builder()
            .user(doctor.user())
            .hospital(hospital)
            .assignment(doctor.assignment())
            .jobTitle(JobTitle.DOCTOR)
            .employmentType(EmploymentType.FULL_TIME)
            .licenseNumber("LIC-" + nextId())
            .name("Dr. " + doctor.user().getFirstName())
            .active(true)
            .build());

        patient = createPatient();

        testDefinition = labTestDefinitionRepository.save(LabTestDefinition.builder()
            .testCode("K-" + nextId())
            .name("Potassium")
            .unit("mmol/L")
            .referenceRanges(List.of(LabTestReferenceRange.builder()
                .minValue(0.0).maxValue(RANGE_MAX).criticalHigh(CRITICAL_HIGH).unit("mmol/L").build()))
            .approvalStatus(com.example.hms.enums.LabTestDefinitionApprovalStatus.ACTIVE)
            .build());
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
        HospitalContextHolder.clear();
        // The H2 database is shared with the sibling ITs, whose own cleanup
        // does not know about lab orders: an order left here would pin the
        // doctor's staff row, which pins the assignment, and their
        // deleteAll() fails on the FK. Leave nothing behind.
        wipe();
    }

    // ── the flow ──────────────────────────────────────────────────────────

    @Test
    @DisplayName("order → specimen → result → release → review queue, with every gate on the way")
    void orderTravelsFromTheDoctorToTheLabAndBack() throws Exception {
        // 1. The doctor places the order.
        UUID orderId = placeOrder(LocalDateTime.now().minusHours(3));
        assertThat(orderStatus(orderId)).isEqualTo(LabOrderStatus.ORDERED);

        // 2. The technician collects and receives the specimen (B2: each
        //    event is the order's state, no transition call needed).
        String specimenId = jsonData(mockMvc.perform(post(LAB_ORDER_SPECIMENS, orderId)
                .contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsBytes(LabSpecimenRequestDTO.builder().specimenType("BLOOD").build()))
                .with(signedInAs(technician)).with(csrf()))
            .andExpect(status().isCreated())
            .andReturn(), "id");
        assertThat(orderStatus(orderId)).isEqualTo(LabOrderStatus.COLLECTED);

        mockMvc.perform(post(SPECIMEN_RECEIVE, specimenId).contextPath(API)
                .with(signedInAs(technician)).with(csrf()))
            .andExpect(status().isOk());
        assertThat(orderStatus(orderId)).isEqualTo(LabOrderStatus.RECEIVED);

        // 3. The scientist posts a result: the order is RESULTED, and the
        //    normal-range value is NOT released behind anyone's back (B5).
        UUID resultId = postResult(scientist, orderId, NORMAL_VALUE).andExpect(status().isCreated())
            .andExpect(jsonPath("$.released").value(false))
            .andReturn().getResponse().getContentAsString().transform(this::idOf);
        assertThat(orderStatus(orderId)).isEqualTo(LabOrderStatus.RESULTED);
        assertThat(labResultRepository.findById(resultId).orElseThrow().isReleased()).isFalse();

        // 3b. B8: the roles the annotation admits get past the edge too. They
        //     post on a second order so the queue assertion below stays exact.
        //     QA D708: one result per order, so each role posts on its own.
        UUID secondOrderId = resultedOrderPostedBy(director);
        resultedOrderPostedBy(qualityManager);

        // 4. B10: the ordering roles cannot release — the annotation says so
        //    before the service is reached.
        mockMvc.perform(post(RESULT_RELEASE, resultId).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON).content(reviewVersion(resultId)).with(signedInAs(doctor)).with(csrf()))
            .andExpect(status().isForbidden());
        mockMvc.perform(post(RESULT_RELEASE, resultId).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON).content(reviewVersion(resultId)).with(signedInAs(nurse)).with(csrf()))
            .andExpect(status().isForbidden());
        assertThat(labResultRepository.findById(resultId).orElseThrow().isReleased()).isFalse();

        // Neither the ordinary nor the legacy confirmed request lets an author release.
        for (String confirmed : List.of("false", "true")) {
            mockMvc.perform(post(RESULT_RELEASE, resultId).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON).content(reviewVersion(resultId)).param("selfRelease", confirmed)
                    .with(signedInAs(scientist)).with(csrf()))
                .andExpect(status().isForbidden());
        }
        assertThat(labResultRepository.findById(resultId).orElseThrow().isReleased()).isFalse();
        releaseAs(director, resultId);
        assertThat(orderStatus(orderId)).isEqualTo(LabOrderStatus.COMPLETED);
        assertThat(orderStatus(secondOrderId)).isEqualTo(LabOrderStatus.RESULTED);

        // 6. The ordering doctor's review queue now shows exactly that result.
        mockMvc.perform(get(REVIEW_QUEUE).contextPath(API).with(signedInAs(doctor)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data", hasSize(1)))
            .andExpect(jsonPath("$.data[0].id").value(resultId.toString()))
            .andExpect(jsonPath("$.data[0].patientId").value(patient.getId().toString()))
            .andExpect(jsonPath("$.data[0].resultValue").value(NORMAL_VALUE));
    }

    @Test
    @DisplayName("QA D708: a second post on a single-test order is refused; the first result stands")
    void aSecondPostOnTheSameOrderIsRefused() throws Exception {
        // QA D708: two POSTs 240 ms apart both got 201 on a TDR order; one was
        // never released, so the patient saw a permanent "pending" row and the
        // chart and record PDF listed the result twice. An order is one test,
        // one value: an unreleased result is edited, a released one corrected.
        UUID orderId = placeOrder(LocalDateTime.now().minusMinutes(20));
        collectSpecimen(orderId);
        LocalDateTime resultedAt = LocalDateTime.now().withNano(0);

        String first = postResult(scientist, orderId, NORMAL_VALUE, resultedAt)
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.labTestName").value("Potassium"))
            .andReturn().getResponse().getContentAsString();
        postResult(scientist, orderId, NORMAL_VALUE, resultedAt).andExpect(status().isConflict());

        assertThat(labResultRepository.findAll()).hasSize(1)
            .allMatch(row -> row.getId().equals(idOf(first)));
        assertThat(orderStatus(orderId)).isEqualTo(LabOrderStatus.RESULTED);
    }

    @Test
    @DisplayName("B11 — a lab scientist of another hospital neither sees the order nor can attach a result to it")
    void foreignLaboratoryStaffSeeNothing() throws Exception {
        UUID orderId = placeOrder(LocalDateTime.now().minusHours(1));

        mockMvc.perform(get(LAB_ORDERS + "/{id}", orderId).contextPath(API).with(signedInAs(foreignScientist)))
            .andExpect(status().isNotFound());

        postResult(foreignScientist, orderId, NORMAL_VALUE).andExpect(status().isNotFound());

        assertThat(labResultRepository.findAll()).isEmpty();
        assertThat(orderStatus(orderId)).isEqualTo(LabOrderStatus.ORDERED);
    }

    /** QA D1394: reached by the doctor's notification on release, in every spelling of the report. */
    @org.junit.jupiter.params.ParameterizedTest(name = "{0} {1}")
    @org.junit.jupiter.params.provider.CsvSource(delimiter = '|', value = {
        ">20    | mmol/L", "> 25,5 | mmol/L", ">=21 | MMOL/L", "50 | mEq/L", "50 | MEQ/L", "50 | MMOL/L",
    })
    @DisplayName("a critical value with a comparator or another unit spelling reaches the doctor on release")
    void aCriticalInAnySpellingReachesTheDoctor(String value, String unit) throws Exception {
        UUID orderId = placeOrder(LocalDateTime.now().minusMinutes(30));
        collectSpecimen(orderId);

        UUID resultId = postResult(scientist, orderId, value, unit).andExpect(status().isCreated())
            .andExpect(jsonPath("$.severityFlag").value("CRITICAL"))
            .andExpect(jsonPath("$.gradeUnknown").value(false))
            .andReturn().getResponse().getContentAsString().transform(this::idOf);

        releaseAs(director, resultId);

        assertThat(labResultRepository.findById(resultId).orElseThrow().getCriticalNotifiedAt()).isNotNull();
        assertThat(notificationRepository
            .findByRecipientUsernameAndReadOrderByCreatedAtDesc(doctor.user().getUsername(), false))
            .extracting(Notification::getType).contains("CRITICAL_LAB_RESULT");

        // The doctor repeats it the way it was phoned through; the loop closes.
        mockMvc.perform(post(RESULT_READ_BACK, resultId).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsBytes(readBack(value)))
                .with(signedInAs(doctor)).with(csrf()))
            .andExpect(status().isOk());
    }

    /** QA D1394: what the bound cannot settle is reviewed, marked, never passed as fine. */
    @Test
    @DisplayName("a comparator its bound cannot settle is marked and released only by someone who reviewed it")
    void aComparatorThatSettlesNoGradeIsReviewedBeforeRelease() throws Exception {
        UUID orderId = placeOrder(LocalDateTime.now().minusMinutes(30));
        collectSpecimen(orderId);

        UUID resultId = postResult(scientist, orderId, ">1", "mmol/L").andExpect(status().isCreated())
            .andExpect(jsonPath("$.severityFlag").value("UNSPECIFIED"))
            .andExpect(jsonPath("$.gradeUnknown").value(true))
            .andExpect(jsonPath("$.unitMismatch").value(false))
            .andReturn().getResponse().getContentAsString().transform(this::idOf);

        // Never in one unconsidered click.
        mockMvc.perform(post(RESULT_RELEASE, resultId).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON).content(reviewVersion(resultId)).with(signedInAs(director)).with(csrf()))
            .andExpect(status().isConflict());
        assertThat(labResultRepository.findById(resultId).orElseThrow().isReleased()).isFalse();

        mockMvc.perform(post(RESULT_RELEASE, resultId).contextPath(API).param("ungradedConfirmed", "true")
                .with(signedInAs(director)).with(csrf())
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content(criticalCall(resultId)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.gradeUnknown").value(true));

        LabResult released = labResultRepository.findById(resultId).orElseThrow();
        assertThat(released.isReleased()).isTrue();
        assertThat(released.getCriticalNotifiedAt()).as("nothing says it is critical").isNull();
    }

    @Test
    @DisplayName("a critical value notifies the doctor, stays unreleased, and is acknowledged only by a matching read-back")
    void criticalValueClosesTheLoopThroughReadBack() throws Exception {
        UUID orderId = placeOrder(LocalDateTime.now().minusMinutes(30));
        collectSpecimen(orderId);

        UUID resultId = postResult(scientist, orderId, CRITICAL_VALUE).andExpect(status().isCreated())
            .andExpect(jsonPath("$.severityFlag").value("CRITICAL")) // QA D206: paged, so labelled critical
            .andExpect(jsonPath("$.released").value(false))
            .andReturn().getResponse().getContentAsString().transform(this::idOf);

        // QA D709: nobody is paged about a result they cannot read yet, and
        // the ordering side can neither read it back nor acknowledge it.
        LabResult draft = labResultRepository.findById(resultId).orElseThrow();
        assertThat(draft.isReleased()).isFalse();
        assertThat(draft.getCriticalNotifiedAt()).isNull();
        assertThat(notificationRepository
            .findByRecipientUsernameAndReadOrderByCreatedAtDesc(doctor.user().getUsername(), false)).isEmpty();
        mockMvc.perform(post(RESULT_READ_BACK, resultId).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsBytes(readBack(CRITICAL_VALUE)))
                .with(signedInAs(doctor)).with(csrf()))
            .andExpect(status().isNotFound());
        mockMvc.perform(post(RESULT_ACKNOWLEDGE, resultId).contextPath(API).with(signedInAs(doctor)).with(csrf()))
            .andExpect(status().isNotFound());
        assertThat(labResultRepository.findById(resultId).orElseThrow().isAcknowledged()).isFalse();

        // The release pages the doctor.
        releaseAs(director, resultId);
        LabResult stored = labResultRepository.findById(resultId).orElseThrow();
        assertThat(stored.isReleased()).isTrue();
        assertThat(stored.getCriticalNotifiedAt()).isNotNull();
        List<Notification> forDoctor = notificationRepository
            .findByRecipientUsernameAndReadOrderByCreatedAtDesc(doctor.user().getUsername(), false);
        assertThat(forDoctor).hasSize(1);
        assertThat(forDoctor.get(0).getType()).isEqualTo("CRITICAL_LAB_RESULT");

        // Dismissing the alert is not acknowledging a critical value.
        mockMvc.perform(post(RESULT_ACKNOWLEDGE, resultId).contextPath(API).with(signedInAs(doctor)).with(csrf()))
            .andExpect(status().isBadRequest());
        assertThat(labResultRepository.findById(resultId).orElseThrow().isAcknowledged()).isFalse();

        // A wrong read-back is rejected (and recorded), a right one resolves it.
        mockMvc.perform(post(RESULT_READ_BACK, resultId).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsBytes(readBack("51")))
                .with(signedInAs(doctor)).with(csrf()))
            .andExpect(status().isBadRequest());
        assertThat(labResultRepository.findById(resultId).orElseThrow().isAcknowledged()).isFalse();

        MvcResult readBackResponse = mockMvc.perform(post(RESULT_READ_BACK, resultId).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsBytes(readBack(CRITICAL_VALUE)))
                .with(signedInAs(doctor)).with(csrf()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.acknowledged").value(true)).andReturn();
        responseVersion(readBackResponse, resultId, stored.getWorkflowVersion());
        LabResult acknowledged = labResultRepository.findById(resultId).orElseThrow();
        assertThat(acknowledged.isAcknowledged()).isTrue();
        assertThat(acknowledged.getCriticalReadBackAt()).isNotNull();
        assertThat(acknowledged.getAcknowledgedByUserId()).isEqualTo(doctor.user().getId());
    }

    @Test
    @DisplayName("QA D402: the real sweep escalates a still-critical result and drops only a no-longer-critical one")
    void sweepEscalatesAStillCriticalResultAndDropsOnlyANormalOne() throws Exception {
        UUID criticalOrder = placeOrder(LocalDateTime.now().minusMinutes(90));
        collectSpecimen(criticalOrder);
        UUID critical = idOf(postResult(scientist, criticalOrder, CRITICAL_VALUE).andExpect(status().isCreated())
            .andReturn().getResponse().getContentAsString());
        UUID normalOrder = placeOrder(LocalDateTime.now().minusMinutes(90));
        collectSpecimen(normalOrder);
        UUID normal = idOf(postResult(scientist, normalOrder, NORMAL_VALUE).andExpect(status().isCreated())
            .andReturn().getResponse().getContentAsString());

        // Both carry a page 35 minutes old: the critical one because it paged,
        // the normal one as the stale stamp of D305 (a value amended since).
        LocalDateTime paged = LocalDateTime.now().minusMinutes(35);
        for (UUID id : List.of(critical, normal)) {
            LabResult row = labResultRepository.findById(id).orElseThrow();
            row.setCriticalNotifiedAt(paged);
            labResultRepository.save(row);
        }

        // The scheduled sweep: no request, no security context, lazy order proxies.
        SecurityContextHolder.clearContext();
        HospitalContextHolder.clear();
        com.example.hms.service.CriticalValueNotificationService sweep =
            applicationContext.getBean(com.example.hms.service.CriticalValueNotificationService.class);
        assertThat(runSweep(sweep)).isEqualTo(1);

        LabResult escalated = labResultRepository.findById(critical).orElseThrow();
        assertThat(escalated.getCriticalNotifiedAt()).isNotNull();
        assertThat(escalated.getCriticalEscalationLevel()).isEqualTo((short) 1);
        assertThat(escalated.getCriticalEscalatedAt()).isNotNull();
        assertThat(notificationRepository
            .findByRecipientUsernameAndReadOrderByCreatedAtDesc(doctor.user().getUsername(), false))
            .anyMatch(n -> "CRITICAL_LAB_RESULT_ESCALATION".equals(n.getType()));

        LabResult dropped = labResultRepository.findById(normal).orElseThrow();
        assertThat(dropped.getCriticalNotifiedAt()).isNull();
        assertThat(dropped.getCriticalEscalationLevel()).isZero();

        // Round 2 a further interval later: still critical, so it climbs.
        escalated.setCriticalEscalatedAt(LocalDateTime.now().minusMinutes(35));
        labResultRepository.save(escalated);
        assertThat(runSweep(sweep)).isEqualTo(1);
        assertThat(labResultRepository.findById(critical).orElseThrow().getCriticalEscalationLevel())
            .isEqualTo((short) 2);
    }

    /**
     * QA r70 (C5), rule CRITICAL_RESULT_ESCALATION. The sweep and the read-back are reached through the Spring
     * beans, as in production, so each runs in its own transaction and every read below is of what it
     * committed: the step taken, the incident opened, then who closed it, in which role and by which channel.
     */
    @Test
    @DisplayName("QA r70 (C5): the last step of the ladder and its incident are kept, no step is taken twice, and the read-back closes the incident with who, in which role and how")
    void theLastStepItsIncidentAndTheReadBackAreKept() throws Exception {
        UUID orderId = placeOrder(LocalDateTime.now().minusMinutes(120));
        collectSpecimen(orderId);
        UUID resultId = idOf(postResult(scientist, orderId, CRITICAL_VALUE).andExpect(status().isCreated())
            .andReturn().getResponse().getContentAsString());
        releaseAs(director, resultId);

        // Told 61 minutes ago; the cover and the médecin-chef were told in their turn: the last step is due.
        LabResult told = labResultRepository.findById(resultId).orElseThrow();
        told.setCriticalNotifiedAt(LocalDateTime.now().minusMinutes(61));
        told.setCriticalEscalationLevel((short) 2);
        told.setCriticalEscalatedAt(LocalDateTime.now().minusMinutes(31));
        labResultRepository.save(told);

        SecurityContextHolder.clearContext();
        HospitalContextHolder.clear();
        com.example.hms.service.CriticalValueNotificationService sweep =
            applicationContext.getBean(com.example.hms.service.CriticalValueNotificationService.class);
        com.example.hms.repository.CriticalResultIncidentRepository incidents =
            applicationContext.getBean(com.example.hms.repository.CriticalResultIncidentRepository.class);
        assertThat(runSweep(sweep)).isEqualTo(1);

        LabResult unresolved = labResultRepository.findById(resultId).orElseThrow();
        assertThat(unresolved.getCriticalEscalationLevel()).isEqualTo((short) 3);
        assertThat(unresolved.isAcknowledged()).isFalse();
        com.example.hms.model.CriticalResultIncident opened = incidents.findByLabResultIdOrderByOpenedAtDesc(resultId).get(0);
        assertThat(opened.getHospitalId()).isEqualTo(hospital.getId());
        assertThat(opened.getMinutesUnacknowledged()).isBetween(61, 63);
        assertThat(opened.getOpenedAt()).isNotNull();
        assertThat(opened.getResolvedAt()).isNull();
        assertThat(notificationRepository
            .findByRecipientUsernameAndReadOrderByCreatedAtDesc(doctor.user().getUsername(), false))
            .anyMatch(n -> "CRITICAL_LAB_RESULT_ESCALATION".equals(n.getType()));

        // The next sweep, a moment later: the reminder is not due, so nothing is told twice and nothing moves.
        assertThat(runSweep(sweep)).isZero();
        assertThat(labResultRepository.findById(resultId).orElseThrow().getCriticalEscalationLevel()).isEqualTo((short) 3);
        assertThat(incidents.findByHospitalIdOrderByOpenedAtDesc(hospital.getId())).hasSize(1);

        // The prescriber is reached by telephone and reads the value back: only that ends the chain.
        CriticalValueReadBackRequestDTO byPhone = readBack(CRITICAL_VALUE);
        byPhone.setChannel("PHONE");
        mockMvc.perform(post(RESULT_READ_BACK, resultId).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsBytes(byPhone))
                .with(signedInAs(doctor)).with(csrf()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.acknowledged").value(true));

        LabResult acknowledged = labResultRepository.findById(resultId).orElseThrow();
        assertThat(acknowledged.isAcknowledged()).isTrue();
        assertThat(acknowledged.getCriticalAckRole()).isEqualTo(ROLE_DOCTOR);
        assertThat(acknowledged.getCriticalAckChannel()).isEqualTo("PHONE");
        com.example.hms.model.CriticalResultIncident closed = incidents.findByLabResultIdOrderByOpenedAtDesc(resultId).get(0);
        assertThat(closed.getResolvedAt()).isNotNull();
        assertThat(closed.getResolvedByUserId()).isEqualTo(doctor.user().getId());
        assertThat(closed.getResolvedByDisplay()).isNotBlank();
        assertThat(closed.getResolution()).isEqualTo(com.example.hms.model.CriticalResultIncident.RESOLVED_READ_BACK);

        SecurityContextHolder.clearContext();
        HospitalContextHolder.clear();
        assertThat(runSweep(sweep)).isZero();
        assertThat(labResultRepository.findById(resultId).orElseThrow().getCriticalEscalationLevel()).isEqualTo((short) 3);
    }

    /**
     * QA r70 (C5), review M2. The sweep reads its rows once, then takes them one by one. A clinician who reads a
     * value back while the sweep is on another result commits an acknowledgement the sweep has not seen. The sweep
     * used to save each result as it had read it, every column included: it wrote {@code acknowledged = false}
     * back over the read-back and the result paged for ever. Here the read-back is committed from another thread
     * in the middle of the sweep (when the sweep looks up the cover of the OTHER result), and must stand.
     */
    @Test
    @DisplayName("review M2: a read-back committed while the sweep runs stands: nobody is told about that result and its acknowledgement is not written over")
    void aReadBackCommittedDuringTheSweepIsNotWrittenOver() throws Exception {
        // Two critical results of two prescribers: the cover lookup of a step says whose result is being told.
        Actor colleague = actor("colleague", ROLE_DOCTOR, hospital);
        Staff colleagueStaff = staffRepository.save(Staff.builder()
            .user(colleague.user())
            .hospital(hospital)
            .assignment(colleague.assignment())
            .jobTitle(JobTitle.DOCTOR)
            .employmentType(EmploymentType.FULL_TIME)
            .licenseNumber("LIC-" + nextId())
            .name("Dr. " + colleague.user().getFirstName())
            .active(true)
            .build());
        UUID myOrder = placeOrder(LocalDateTime.now().minusMinutes(120));
        UUID theirOrder = placeOrder(LocalDateTime.now().minusMinutes(120));
        java.util.Map<String, UUID> resultOf = new java.util.HashMap<>();
        for (UUID orderId : List.of(myOrder, theirOrder)) {
            collectSpecimen(orderId);
            UUID resultId = idOf(postResult(scientist, orderId, CRITICAL_VALUE).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString());
            releaseAs(director, resultId);
            LabResult paged = labResultRepository.findById(resultId).orElseThrow();
            paged.setCriticalNotifiedAt(LocalDateTime.now().minusMinutes(16));
            labResultRepository.save(paged);
            resultOf.put(orderId.equals(myOrder) ? doctor.user().getUsername() : colleague.user().getUsername(), resultId);
        }
        com.example.hms.model.LabOrder theirs = labOrderRepository.findById(theirOrder).orElseThrow();
        theirs.setOrderingStaff(colleagueStaff);
        labOrderRepository.save(theirs);

        SecurityContextHolder.clearContext();
        HospitalContextHolder.clear();
        com.example.hms.service.CriticalValueNotificationService sweep =
            applicationContext.getBean(com.example.hms.service.CriticalValueNotificationService.class);
        com.example.hms.service.lab.CriticalResultRecipients roster =
            applicationContext.getBean(com.example.hms.service.lab.CriticalResultRecipients.class);
        com.example.hms.repository.CriticalResultIncidentRepository incidents =
            applicationContext.getBean(com.example.hms.repository.CriticalResultIncidentRepository.class);
        java.util.concurrent.atomic.AtomicReference<UUID> acknowledgedMeanwhile = new java.util.concurrent.atomic.AtomicReference<>();
        com.example.hms.service.lab.CriticalResultRecipients rosterDuringTheSweep = mock(
            com.example.hms.service.lab.CriticalResultRecipients.class, delegatesTo(roster));
        doAnswer(call -> {
            String prescriberBeingTold = call.getArgument(1);
            UUID other = resultOf.entrySet().stream().filter(entry -> !entry.getKey().equals(prescriberBeingTold))
                .map(java.util.Map.Entry::getValue).findFirst().orElseThrow();
            if (acknowledgedMeanwhile.compareAndSet(null, other)) {
                // Another thread, so another transaction: it commits while the sweep's is still open.
                java.util.concurrent.CompletableFuture.runAsync(() -> readBackAs(doctor, other))
                    .get(30, java.util.concurrent.TimeUnit.SECONDS);
            }
            return roster.cover(call.getArgument(0), prescriberBeingTold);
        }).when(rosterDuringTheSweep).cover(any(), any());

        Integer escalated;
        sweep.setEscalationCollaborators(rosterDuringTheSweep, incidents, userRepository);
        try {
            escalated = runSweep(sweep);
        } finally {
            sweep.setEscalationCollaborators(roster, incidents, userRepository);
        }

        UUID stood = acknowledgedMeanwhile.get();
        assertThat(stood).as("the read-back was committed during the sweep").isNotNull();
        UUID stepped = resultOf.values().stream().filter(id -> !id.equals(stood)).findFirst().orElseThrow();
        assertThat(escalated).as("one result took its step; the acknowledged one took none").isEqualTo(1);

        LabResult acknowledged = labResultRepository.findById(stood).orElseThrow();
        assertThat(acknowledged.isAcknowledged()).as("the acknowledgement is not written over").isTrue();
        assertThat(acknowledged.getCriticalReadBackAt()).isNotNull();
        assertThat(acknowledged.getAcknowledgedByUserId()).isEqualTo(doctor.user().getId());
        assertThat(acknowledged.getCriticalAckRole()).isEqualTo(ROLE_DOCTOR);
        assertThat(acknowledged.getCriticalEscalationLevel()).as("no step was taken for it").isZero();
        assertThat(acknowledged.getCriticalEscalatedAt()).isNull();
        LabResult told = labResultRepository.findById(stepped).orElseThrow();
        assertThat(told.getCriticalEscalationLevel()).isEqualTo((short) 1);
        assertThat(told.isAcknowledged()).isFalse();

        // And it stays out of the chain: the next sweep (nothing is due yet for the other one) leaves it alone.
        assertThat(runSweep(sweep)).isZero();
        assertThat(labResultRepository.findById(stood).orElseThrow().isAcknowledged()).isTrue();
        assertThat(labResultRepository.findById(stood).orElseThrow().getCriticalEscalationLevel()).isZero();
    }

    private void readBackAs(Actor actor, UUID resultId) {
        try {
            mockMvc.perform(post(RESULT_READ_BACK, resultId).contextPath(API)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsBytes(readBack(CRITICAL_VALUE)))
                    .with(signedInAs(actor)).with(csrf()))
                .andExpect(status().isOk());
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    @Test
    @DisplayName("QA D415: a French read-back with a decimal comma matches the reported value")
    void readBackAcceptsTheFrenchDecimalComma() throws Exception {
        UUID orderId = placeOrder(LocalDateTime.now().minusMinutes(30));
        collectSpecimen(orderId);
        UUID resultId = idOf(postResult(scientist, orderId, "28.5").andExpect(status().isCreated())
            .andReturn().getResponse().getContentAsString());
        // QA D709: a read-back is of a released result.
        releaseAs(director, resultId);

        // QA D429: the write audit names the lab event and the patient, not a bare DATA_CREATE.
        assertThat(applicationContext.getBean(com.example.hms.repository.AuditEventLogRepository.class).findAll())
            .anyMatch(row -> row.getEventType() == com.example.hms.enums.AuditEventType.LAB_RESULT_CREATED
                && patient.getId().equals(row.getPatientId())
                && resultId.toString().equals(row.getResourceId()))
            .anyMatch(row -> row.getEventType() == com.example.hms.enums.AuditEventType.LAB_ORDER_CREATED
                && patient.getId().equals(row.getPatientId()))
            .noneMatch(row -> row.getEventType() == com.example.hms.enums.AuditEventType.DATA_CREATE
                && String.valueOf(row.getEventDescription()).contains("/lab-"));

        mockMvc.perform(post(RESULT_READ_BACK, resultId).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsBytes(readBack("28,5")))
                .with(signedInAs(doctor)).with(csrf()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.acknowledged").value(true));
    }

    @Test
    @DisplayName("QA D638/D650: every approval step writes a named audit row; a retired definition is read-only")
    void approvalStepsAreAuditedAndARetiredDefinitionIsReadOnly() throws Exception {
        LabTestDefinition draft = labTestDefinitionRepository.save(LabTestDefinition.builder()
            .testCode("TDR-" + nextId())
            .name("R9 draft " + nextId())
            .unit("mg/L")
            .hospital(hospital)
            .referenceRanges(List.of(LabTestReferenceRange.builder()
                .minValue(0.0).maxValue(5.0).unit("mg/L").build()))
            .approvalStatus(com.example.hms.enums.LabTestDefinitionApprovalStatus.DRAFT)
            .active(false)
            .build());
        UUID id = draft.getId();

        approval(id, "SUBMIT_FOR_QA", scientist);
        approval(id, "COMPLETE_QA_REVIEW", qualityManager);
        approval(id, "APPROVE", director);
        approval(id, "RETIRE", director);

        List<com.example.hms.model.AuditEventLog> steps = applicationContext
            .getBean(com.example.hms.repository.AuditEventLogRepository.class).findAll().stream()
            .filter(row -> id.toString().equals(row.getResourceId())
                && row.getEventType() == com.example.hms.enums.AuditEventType.LAB_APPROVAL_STEP)
            .toList();
        assertThat(steps).hasSize(4)
            .allMatch(row -> hospital.getName().equals(row.getHospitalName()));
        assertThat(steps).extracting(com.example.hms.model.AuditEventLog::getEventDescription)
            .anyMatch(d -> d.contains("SUBMIT_FOR_QA"))
            .anyMatch(d -> d.contains("COMPLETE_QA_REVIEW"))
            .anyMatch(d -> d.contains("APPROVE"))
            .anyMatch(d -> d.contains("RETIRE"));

        // D650: the QA call - PUT the definition back unchanged - and the ranges sibling.
        java.util.Map<String, Object> body = new java.util.HashMap<>();
        body.put("testCode", draft.getTestCode());
        body.put("testName", draft.getName());
        body.put("unit", "mg/L");
        mockMvc.perform(put(API + "/lab-test-definitions/{id}", id).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsBytes(body))
                .with(signedInAs(director)).with(csrf()))
            .andExpect(status().isConflict());
        mockMvc.perform(put(API + "/lab-test-definitions/{id}/reference-ranges", id).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content("[{\"minValue\":0.0,\"maxValue\":5.0,\"unit\":\"mg/L\"}]")
                .with(signedInAs(director)).with(csrf()))
            .andExpect(status().isConflict());
    }

    @Test
    @DisplayName("QA D648/D645: a result whose definition was deleted stays readable everywhere, and its order can be cancelled")
    void resultOfADeletedDefinitionStaysReadable() throws Exception {
        UUID orderId = placeOrder(LocalDateTime.now().minusHours(2));
        collectSpecimen(orderId);
        UUID resultId = idOf(postResult(scientist, orderId, CRITICAL_VALUE).andExpect(status().isCreated())
            .andReturn().getResponse().getContentAsString());
        mockMvc.perform(post(RESULT_RELEASE, resultId).contextPath(API).with(signedInAs(director)).with(csrf())
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content(criticalCall(resultId)))
            .andExpect(status().isOk());
        UUID strandedOrderId = placeOrder(LocalDateTime.now().minusHours(1));
        UUID definitionId = testDefinition.getId();

        // The rows D601 deleted on dev before the fix: no FK on Postgres, so the orders kept the id.
        org.springframework.jdbc.core.JdbcTemplate jdbc =
            applicationContext.getBean(org.springframework.jdbc.core.JdbcTemplate.class);
        jdbc.execute("SET REFERENTIAL_INTEGRITY FALSE");
        try {
            jdbc.update("DELETE FROM lab.lab_test_definitions WHERE id = ?", definitionId);
        } finally {
            jdbc.execute("SET REFERENTIAL_INTEGRITY TRUE");
        }

        // The QA calls (t4.js / t5.js), as the doctor.
        mockMvc.perform(get(LAB_RESULTS + "/{id}", resultId).contextPath(API).with(signedInAs(doctor)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.resultValue").value(CRITICAL_VALUE))
            .andExpect(jsonPath("$.labTestDefinitionMissing").value(true))
            .andExpect(jsonPath("$.labTestName").isNotEmpty());
        assertThat(mockMvc.perform(get(API + "/patients/{pid}/lab-results", patient.getId()).contextPath(API)
                .with(signedInAs(doctor)))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString())
            .contains(resultId.toString());
        assertThat(mockMvc.perform(get(LAB_RESULTS + "/hospital/{hid}/critical", hospital.getId()).contextPath(API)
                .with(signedInAs(doctor)))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString())
            .contains(resultId.toString());

        // D645: the /lab worklist labels both orders instead of a dash.
        String orders = mockMvc.perform(get(LAB_ORDERS).contextPath(API).param("size", "50")
                .with(signedInAs(technician)))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        tools.jackson.databind.JsonNode content = objectMapper.readTree(orders).path("data").path("content");
        assertThat(content.size()).isEqualTo(2);
        content.forEach(o -> {
            assertThat(o.path("labTestDefinitionMissing").asBoolean()).isTrue();
            assertThat(o.path("labTestName").asText()).isNotBlank();
        });

        // ...and the stranded ORDERED order can be resolved (cancelled), keeping its column.
        mockMvc.perform(post(LAB_ORDERS + "/{id}/transition", strandedOrderId).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"CANCELLED\",\"reason\":\"Test definition withdrawn\"}")
                .with(signedInAs(labManager)).with(csrf()))
            .andExpect(status().isOk());
        assertThat(orderStatus(strandedOrderId)).isEqualTo(LabOrderStatus.CANCELLED);
        assertThat(jdbc.queryForObject("SELECT lab_test_definition_id FROM lab.lab_orders WHERE id = ?",
            UUID.class, strandedOrderId)).isEqualTo(definitionId);
    }

    @Test
    @DisplayName("QA D666/D673: a cancel needs a stated reason, is kept and audited, and a hospital admin cannot cancel")
    void cancellationNeedsAReasonAndIsAudited() throws Exception {
        // The QA calls (r9-retest/lab3/d666.js): POST /lab-orders/{id}/transition.
        UUID orderId = placeOrder(LocalDateTime.now().minusHours(1));
        Actor hospitalAdmin = actor("hadmin", "ROLE_HOSPITAL_ADMIN", hospital);

        // D666 decision (E9 #67): HOSPITAL_ADMIN does not cancel a clinical order.
        mockMvc.perform(post(LAB_ORDERS + "/{id}/transition", orderId).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"CANCELLED\",\"reason\":\"QA R9 rt3 test supprimé\"}")
                .with(signedInAs(hospitalAdmin)).with(csrf()))
            .andExpect(status().isForbidden());

        // D673: no reason, then a blank one: a translated 400, the order untouched.
        mockMvc.perform(post(LAB_ORDERS + "/{id}/transition", orderId).contextPath(API)
                .header("Accept-Language", "fr")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"CANCELLED\"}")
                .with(signedInAs(director)).with(csrf()))
            .andExpect(status().isBadRequest())
            .andExpect(content().string(org.hamcrest.Matchers.containsString("Un motif est requis")));
        mockMvc.perform(post(LAB_ORDERS + "/{id}/transition", orderId).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"CANCELLED\",\"reason\":\"  \"}")
                .with(signedInAs(director)).with(csrf()))
            .andExpect(status().isBadRequest());
        assertThat(orderStatus(orderId)).isEqualTo(LabOrderStatus.ORDERED);

        mockMvc.perform(post(LAB_ORDERS + "/{id}/transition", orderId).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"CANCELLED\",\"reason\":\"QA R9 rt3 annulation directeur\"}")
                .with(signedInAs(director)).with(csrf()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.cancellationReason").value("QA R9 rt3 annulation directeur"));
        assertThat(orderStatus(orderId)).isEqualTo(LabOrderStatus.CANCELLED);
        org.springframework.jdbc.core.JdbcTemplate jdbc =
            applicationContext.getBean(org.springframework.jdbc.core.JdbcTemplate.class);
        assertThat(jdbc.queryForObject("SELECT cancellation_reason FROM lab.lab_orders WHERE id = ?",
            String.class, orderId)).isEqualTo("QA R9 rt3 annulation directeur");
        assertThat(applicationContext.getBean(com.example.hms.repository.AuditEventLogRepository.class).findAll())
            .anyMatch(row -> row.getEventType() == com.example.hms.enums.AuditEventType.LAB_ORDER_CANCELLED
                && orderId.toString().equals(row.getResourceId())
                && patient.getId().equals(row.getPatientId()));
    }

    @Test
    @DisplayName("QA D820: a COMPLETED order is voided as entered in error, audited, its result hidden and kept")
    void aCompletedOrderIsVoidedNotDeleted() throws Exception {
        // The QA order LAB-000035: resulted, released, COMPLETED.
        UUID orderId = placeOrder(LocalDateTime.now().minusHours(2));
        collectSpecimen(orderId);
        UUID resultId = postResult(scientist, orderId, NORMAL_VALUE).andExpect(status().isCreated())
            .andReturn().getResponse().getContentAsString().transform(this::idOf);
        releaseAs(director, resultId);
        assertThat(orderStatus(orderId)).isEqualTo(LabOrderStatus.COMPLETED);

        // The QA attempt: a cancel of a COMPLETED order is still refused.
        mockMvc.perform(post(LAB_ORDERS + "/{id}/transition", orderId).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"CANCELLED\",\"reason\":\"Mauvais patient\"}")
                .with(signedInAs(director)).with(csrf()))
            .andExpect(status().isBadRequest());

        // The ordering doctor does not void (the annotation), and nobody voids without a reason.
        mockMvc.perform(post(LAB_ORDERS + "/{id}/void", orderId).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"Mauvais patient\"}")
                .with(signedInAs(doctor)).with(csrf()))
            .andExpect(status().isForbidden());
        mockMvc.perform(post(LAB_ORDERS + "/{id}/void", orderId).contextPath(API)
                .header("Accept-Language", "fr")
                .contentType(MediaType.APPLICATION_JSON).content("{}")
                .with(signedInAs(director)).with(csrf()))
            .andExpect(status().isBadRequest())
            .andExpect(content().string(org.hamcrest.Matchers.containsString("Un motif est requis")));
        assertThat(orderStatus(orderId)).isEqualTo(LabOrderStatus.COMPLETED);

        mockMvc.perform(post(LAB_ORDERS + "/{id}/void", orderId).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"Doublon : mauvais dossier patient\"}")
                .with(signedInAs(director)).with(csrf()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.status").value("ENTERED_IN_ERROR"))
            .andExpect(jsonPath("$.data.cancellationReason").value("Doublon : mauvais dossier patient"));
        assertThat(orderStatus(orderId)).isEqualTo(LabOrderStatus.ENTERED_IN_ERROR);

        // Audited as its own event, naming the order and the patient.
        assertThat(applicationContext.getBean(com.example.hms.repository.AuditEventLogRepository.class).findAll())
            .anyMatch(row -> row.getEventType() == com.example.hms.enums.AuditEventType.LAB_ORDER_ENTERED_IN_ERROR
                && orderId.toString().equals(row.getResourceId())
                && patient.getId().equals(row.getPatientId()));

        // Hidden from the clinical views: the result, the order's result list, the review queue.
        mockMvc.perform(get(LAB_RESULTS + "/{id}", resultId).contextPath(API).with(signedInAs(doctor)))
            .andExpect(status().isNotFound());
        mockMvc.perform(get(LAB_RESULTS).contextPath(API).param("labOrderId", orderId.toString())
                .with(signedInAs(director)))
            .andExpect(status().isOk())
            .andExpect(content().string(org.hamcrest.Matchers.not(
                org.hamcrest.Matchers.containsString(resultId.toString()))));
        mockMvc.perform(get(REVIEW_QUEUE).contextPath(API).with(signedInAs(doctor)))
            .andExpect(status().isOk())
            .andExpect(content().string(org.hamcrest.Matchers.not(
                org.hamcrest.Matchers.containsString(resultId.toString()))));

        // Kept, never deleted.
        org.springframework.jdbc.core.JdbcTemplate jdbc =
            applicationContext.getBean(org.springframework.jdbc.core.JdbcTemplate.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM lab.lab_results WHERE id = ?", Long.class, resultId))
            .isEqualTo(1L);

        // A voided order takes no new result, and is not voided twice.
        postResult(scientist, orderId, NORMAL_VALUE).andExpect(status().isBadRequest());
        mockMvc.perform(post(LAB_ORDERS + "/{id}/void", orderId).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"encore\"}")
                .with(signedInAs(director)).with(csrf()))
            .andExpect(status().isBadRequest());
        assertThat(jdbc.queryForObject("SELECT cancellation_reason FROM lab.lab_orders WHERE id = ?",
            String.class, orderId)).isEqualTo("Doublon : mauvais dossier patient");
    }

    @Test
    @DisplayName("QA D649: a specimen collected in the future is refused")
    void futureCollectionIsRefused() throws Exception {
        UUID orderId = placeOrder(LocalDateTime.now().minusHours(1));
        mockMvc.perform(post(LAB_ORDER_SPECIMENS, orderId)
                .contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsBytes(LabSpecimenRequestDTO.builder()
                    .specimenType("BLOOD").collectedAt(LocalDateTime.now().plusHours(48)).build()))
                .with(signedInAs(technician)).with(csrf()))
            .andExpect(status().isBadRequest());
        assertThat(orderStatus(orderId)).isEqualTo(LabOrderStatus.ORDERED);
    }

    private void approval(UUID definitionId, String action, Actor actor) throws Exception {
        mockMvc.perform(post(API + "/lab-test-definitions/{id}/approval", definitionId).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"action\":\"" + action + "\"}")
                .with(signedInAs(actor)).with(csrf()))
            .andExpect(status().isOk());
    }

    /**
     * The sweep behind its real ShedLock: a run inside the previous run's
     * lockAtLeastFor window (or the scheduler's) is skipped and answers null,
     * so wait for the lock rather than read a skip as "nothing escalated".
     */
    private static Integer runSweep(com.example.hms.service.CriticalValueNotificationService sweep) {
        long deadline = System.currentTimeMillis() + 20_000;
        Integer escalated = sweep.escalateOverdue();
        while (escalated == null && System.currentTimeMillis() < deadline) {
            java.util.concurrent.locks.LockSupport.parkNanos(500_000_000L);
            escalated = sweep.escalateOverdue();
        }
        return escalated;
    }

    // ── HTTP helpers ─────────────────────────────────────────────────────

    /** Places and collects a fresh order, posts a normal result on it as {@code actor}, and checks it is RESULTED. */
    @Test
    void sampleHistoryDistinguishesRejectionRecollectionAndReceipt() throws Exception {
        UUID order = placeOrder(LocalDateTime.now().minusHours(2));
        String first = collectSpecimen(order);
        mockMvc.perform(post(API + "/lab-specimens/{id}/reject", first).contextPath(API)
            .with(signedInAs(technician)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
            .content(objectMapper.writeValueAsBytes(java.util.Map.of("reason", "  Insufficient volume  "))))
            .andExpect(status().isOk());
        String second = collectSpecimen(order);
        mockMvc.perform(post(SPECIMEN_RECEIVE, second).contextPath(API)
            .with(signedInAs(technician)).with(csrf())).andExpect(status().isOk());
        var rows = applicationContext.getBean(com.example.hms.repository.AuditEventLogRepository.class)
            .findAll().stream().filter(row -> first.equals(row.getResourceId()) || second.equals(row.getResourceId()))
            .toList();
        assertThat(rows).extracting(row -> row.getEventType().name()).contains(
            "LAB_SPECIMEN_COLLECTED", "LAB_SPECIMEN_REJECTED", "LAB_SPECIMEN_RECOLLECTED", "LAB_SPECIMEN_RECEIVED");
        assertThat(rows).anyMatch(row -> "LAB_SPECIMEN_REJECTED".equals(row.getEventType().name())
            && row.getDetails().contains("Insufficient volume"));
    }

    @Test
    void correctionIsAssignedAndAuditedBeforeIndependentRelease() throws Exception {
        Staff author = staffRepository.saveAndFlush(Staff.builder()
            .user(scientist.user()).hospital(hospital).assignment(scientist.assignment())
            .jobTitle(JobTitle.LABORATORY_SCIENTIST).employmentType(EmploymentType.FULL_TIME)
            .licenseNumber("LIC-" + nextId()).name("Laboratory author").active(true).build());
        UUID order = placeOrder(LocalDateTime.now().minusHours(2));
        collectSpecimen(order);
        UUID id = idOf(postResult(scientist, order, "4").andExpect(status().isCreated())
            .andReturn().getResponse().getContentAsString());
        mockMvc.perform(post(RESULT_RELEASE, id).contextPath(API).with(signedInAs(director)).with(csrf()))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.fieldErrors.workflowVersion").exists());
        String previousReview = reviewVersion(id);
        long displayed = labResultRepository.findById(id).orElseThrow().getWorkflowVersion();
        String returnBody = objectMapper.writeValueAsString(java.util.Map.of(
            "reason", "  Verify units  ", "workflowVersion", displayed));
        String path = LAB_RESULTS + "/{id}";
        LabResultRequestDTO change = LabResultRequestDTO.builder().workflowVersion(displayed)
            .labOrderId(order).assignmentId(scientist.assignmentId()).patientId(patient.getId())
            .resultValue(NORMAL_VALUE).resultUnit("mmol/L").resultDate(LocalDateTime.now()).build();
        mockMvc.perform(put(path, id).contextPath(API).with(signedInAs(scientist)).with(csrf())
            .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsBytes(change))).andExpect(status().isForbidden());
        MvcResult returned = mockMvc.perform(post(path + "/return", id).contextPath(API).with(signedInAs(director)).with(csrf())
            .contentType(MediaType.APPLICATION_JSON).content(returnBody))
            .andExpect(status().isOk()).andExpect(jsonPath("$.returnReason").value("Verify units")).andReturn();
        long returnedVersion = responseVersion(returned, id, displayed);
        mockMvc.perform(get(path, id).contextPath(API).with(signedInAs(doctor))).andExpect(status().isNotFound());
        assertThat(labResultRepository.findPendingReleaseHandledBy(hospital.getId(),
            org.springframework.data.domain.PageRequest.of(0, 20))).extracting(LabResult::getId).doesNotContain(id);
        mockMvc.perform(put(path, id).contextPath(API).with(signedInAs(scientist)).with(csrf())
            .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsBytes(change)))
            .andExpect(status().isConflict());
        change.setWorkflowVersion(returnedVersion);
        author.setActive(false);
        author = staffRepository.saveAndFlush(author);
        mockMvc.perform(put(path, id).contextPath(API).with(signedInAs(scientist)).with(csrf())
            .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsBytes(change)))
            .andExpect(status().isNotFound());
        assertThat(labResultRepository.findById(id).orElseThrow().getReturnReason()).isEqualTo("Verify units");
        author.setActive(true);
        staffRepository.saveAndFlush(author);
        MvcResult resubmitted = mockMvc.perform(put(path, id).contextPath(API).with(signedInAs(scientist)).with(csrf())
            .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsBytes(change)))
            .andExpect(status().isOk()).andReturn();
        long reviewedVersion = responseVersion(resubmitted, id, returnedVersion);
        mockMvc.perform(post(path + "/return", id).contextPath(API).with(signedInAs(director)).with(csrf())
            .contentType(MediaType.APPLICATION_JSON).content(returnBody)).andExpect(status().isConflict());
        assertThat(labResultRepository.findPendingReleaseHandledBy(hospital.getId(),
            org.springframework.data.domain.PageRequest.of(0, 20))).extracting(LabResult::getId).contains(id);
        mockMvc.perform(post(RESULT_RELEASE, id).contextPath(API).with(signedInAs(director)).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(previousReview)).andExpect(status().isConflict());
        mockMvc.perform(post(RESULT_RELEASE, id).contextPath(API).with(signedInAs(director)).with(csrf())
            .contentType(MediaType.APPLICATION_JSON)
            .content(objectMapper.writeValueAsBytes(java.util.Map.of("workflowVersion", reviewedVersion))))
            .andExpect(status().isOk());
        var rows = applicationContext.getBean(com.example.hms.repository.AuditEventLogRepository.class)
            .findAll().stream().filter(row -> id.toString().equals(row.getResourceId())).toList();
        assertThat(rows).extracting(row -> row.getEventType().name()).contains(
            "LAB_RESULT_RETURNED", "LAB_RETURN_REASON", "LAB_RESULT_CORRECTED",
            "LAB_RESULT_RESUBMITTED", "LAB_RESULT_RELEASED");
        assertThat(rows).anyMatch(row -> row.getDetails() != null && row.getDetails().contains("Verify units"));
    }

    @Test
    void aSecondReviewerCanReleaseWithTheVersionReturnedBySigning() throws Exception {
        UUID order = placeOrder(LocalDateTime.now().minusHours(2));
        collectSpecimen(order);
        MvcResult created = postResult(scientist, order, NORMAL_VALUE)
            .andExpect(status().isCreated()).andReturn();
        UUID id = idOf(created.getResponse().getContentAsString());
        long initial = responseVersion(created, id, -1);

        // Before the release the doctor cannot read this result, so they cannot sign it either.
        mockMvc.perform(post(LAB_RESULTS + "/{id}/sign", id).contextPath(API)
                .with(signedInAs(doctor)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsBytes(java.util.Map.of("workflowVersion", initial))))
            .andExpect(status().isNotFound());
        mockMvc.perform(post(LAB_RESULTS + "/{id}/sign", id).contextPath(API)
                .with(signedInAs(scientist)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsBytes(java.util.Map.of("workflowVersion", initial + 1))))
            .andExpect(status().isConflict());
        MvcResult signed = mockMvc.perform(post(LAB_RESULTS + "/{id}/sign", id).contextPath(API)
                .with(signedInAs(scientist)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsBytes(java.util.Map.of("workflowVersion", initial))))
            .andExpect(status().isOk()).andReturn();
        long signedVersion = responseVersion(signed, id, initial);

        MvcResult released = mockMvc.perform(post(RESULT_RELEASE, id).contextPath(API)
                .with(signedInAs(director)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsBytes(java.util.Map.of("workflowVersion", signedVersion))))
            .andExpect(status().isOk()).andExpect(jsonPath("$.released").value(true)).andReturn();
        long releasedVersion = responseVersion(released, id, signedVersion);

        // S1753-6: the same release sent again answers 200 and is not counted a second time.
        mockMvc.perform(post(RESULT_RELEASE, id).contextPath(API)
                .with(signedInAs(director)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsBytes(java.util.Map.of("workflowVersion", releasedVersion))))
            .andExpect(status().isOk()).andExpect(jsonPath("$.released").value(true));
        assertThat(applicationContext.getBean(com.example.hms.repository.AuditEventLogRepository.class).findAll())
            .filteredOn(row -> id.toString().equals(row.getResourceId())
                && row.getEventType() == com.example.hms.enums.AuditEventType.LAB_RESULT_RELEASED)
            .hasSize(1);
    }

    @Test
    void aDoctorWhoAlsoHoldsALaboratoryRoleSignsBeforeTheReleaseOnlyWhenSignedInWithIt() throws Exception {
        // The scientist also holds a doctor's role here: the role of the session decides, as it does for reading.
        assignmentRepository.save(UserRoleHospitalAssignment.builder()
            .assignmentCode("ASSIGN-" + nextId()).user(scientist.user()).hospital(hospital)
            .role(doctor.assignment().getRole()).startDate(LocalDate.now()).assignedAt(LocalDateTime.now())
            .active(true).build());
        Actor sameUserAsDoctor = new Actor(scientist.user(), scientist.assignment(), ROLE_DOCTOR);
        UUID order = placeOrder(LocalDateTime.now().minusHours(2));
        collectSpecimen(order);
        MvcResult created = postResult(technician, order, NORMAL_VALUE).andExpect(status().isCreated()).andReturn();
        UUID id = idOf(created.getResponse().getContentAsString());
        byte[] shown = objectMapper.writeValueAsBytes(java.util.Map.of("workflowVersion", responseVersion(created, id, -1)));

        mockMvc.perform(get(LAB_RESULTS + "/{id}", id).contextPath(API).with(signedInAs(sameUserAsDoctor)))
            .andExpect(status().isNotFound());
        mockMvc.perform(post(LAB_RESULTS + "/{id}/sign", id).contextPath(API).with(signedInAs(sameUserAsDoctor))
            .with(csrf()).contentType(MediaType.APPLICATION_JSON).content(shown)).andExpect(status().isNotFound());
        assertThat(labResultRepository.findById(id).orElseThrow().getSignedAt()).isNull();

        mockMvc.perform(post(LAB_RESULTS + "/{id}/sign", id).contextPath(API).with(signedInAs(scientist))
            .with(csrf()).contentType(MediaType.APPLICATION_JSON).content(shown)).andExpect(status().isOk());
    }

    private long responseVersion(MvcResult response, UUID id, long previous) throws Exception {
        var field = objectMapper.readTree(response.getResponse().getContentAsString()).path("workflowVersion");
        assertThat(field.isIntegralNumber()).isTrue();
        long version = field.asLong();
        assertThat(version).isGreaterThan(previous)
            .isEqualTo(labResultRepository.findById(id).orElseThrow().getWorkflowVersion());
        return version;
    }

    private UUID resultedOrderPostedBy(Actor actor) throws Exception {
        UUID orderId = placeOrder(LocalDateTime.now().minusHours(2));
        collectSpecimen(orderId);
        postResult(actor, orderId, NORMAL_VALUE).andExpect(status().isCreated());
        assertThat(orderStatus(orderId)).isEqualTo(LabOrderStatus.RESULTED);
        return orderId;
    }

    /** Releases a result as someone other than its author (no self-release confirmation). */
    private void releaseAs(Actor actor, UUID resultId) throws Exception {
        mockMvc.perform(post(RESULT_RELEASE, resultId).contextPath(API).with(signedInAs(actor)).with(csrf())
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content(criticalCall(resultId)))
            .andExpect(status().isOk());
    }

    /** D107: a hand-entered result needs a collected specimen first. */
    private String collectSpecimen(UUID orderId) throws Exception {
        return jsonData(mockMvc.perform(post(LAB_ORDER_SPECIMENS, orderId)
                .contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsBytes(LabSpecimenRequestDTO.builder().specimenType("BLOOD").build()))
                .with(signedInAs(technician)).with(csrf()))
            .andExpect(status().isCreated()).andReturn(), "id");
    }

    @Test
    void anUnapprovedCultureDefinitionCannotBeBoundToANewOrderOverHttp() throws Exception {
        testDefinition.setCulture(true);
        testDefinition.setApprovalStatus(com.example.hms.enums.LabTestDefinitionApprovalStatus.DRAFT);
        labTestDefinitionRepository.saveAndFlush(testDefinition);
        mockMvc.perform(post(LAB_ORDERS).contextPath(API).contentType(MediaType.APPLICATION_JSON)
            .content(objectMapper.writeValueAsBytes(orderRequest(LocalDateTime.now())))
            .with(signedInAs(doctor)).with(csrf())).andExpect(status().isBadRequest());
        assertThat(labOrderRepository.existsByLabTestDefinition_Id(testDefinition.getId())).isFalse();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void mixedCultureAndOrdinaryReportsCompleteOnlyAfterTheLastRelease(boolean cultureFirst) throws Exception {
        testDefinition.setCulture(true);
        labTestDefinitionRepository.saveAndFlush(testDefinition);
        UUID orderId = placeOrder(LocalDateTime.now().minusMinutes(20));
        collectSpecimen(orderId);
        UUID resultId = idOf(postResult(scientist, orderId, NORMAL_VALUE).andExpect(status().isCreated())
            .andReturn().getResponse().getContentAsString());
        String report = mockMvc.perform(post(API + "/micro-cultures").contextPath(API)
            .contentType(MediaType.APPLICATION_JSON)
            .content(objectMapper.writeValueAsBytes(com.example.hms.payload.dto.MicroCultureRequestDTO.builder()
                .labOrderId(orderId).growthResult(com.example.hms.enums.MicroGrowthResult.NO_GROWTH).build()))
            .with(signedInAs(scientist)).with(csrf())).andExpect(status().isCreated())
            .andReturn().getResponse().getContentAsString();
        UUID cultureId = idOf(report);
        if (cultureFirst) {
            finalizeCultureReport(cultureId);
            assertThat(orderStatus(orderId)).isNotEqualTo(LabOrderStatus.COMPLETED);
        }
        releaseAs(director, resultId);
        if (!cultureFirst) {
            assertThat(orderStatus(orderId)).isNotEqualTo(LabOrderStatus.COMPLETED);
            finalizeCultureReport(cultureId);
        }
        assertThat(orderStatus(orderId)).isEqualTo(LabOrderStatus.COMPLETED);
    }

    // ── QA D3905: the blood-bank grouping answers the blood-group order ─────────

    private UUID receivedOrder() throws Exception {
        UUID orderId = placeOrder(LocalDateTime.now().minusMinutes(30));
        String specimenId = jsonData(mockMvc.perform(post(LAB_ORDER_SPECIMENS, orderId).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsBytes(LabSpecimenRequestDTO.builder().specimenType("BLOOD").build()))
                .with(signedInAs(technician)).with(csrf()))
            .andExpect(status().isCreated()).andReturn(), "id");
        mockMvc.perform(post(SPECIMEN_RECEIVE, specimenId).contextPath(API).with(signedInAs(technician)).with(csrf()))
            .andExpect(status().isOk());
        assertThat(orderStatus(orderId)).isEqualTo(LabOrderStatus.RECEIVED);
        return orderId;
    }

    private void recordGrouping() throws Exception {
        mockMvc.perform(post(API + "/transfusions/blood-groups").contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsBytes(com.example.hms.payload.dto.transfusion.PatientBloodGroupRequestDTO.builder()
                    .patientId(patient.getId())
                    .aboGroup(com.example.hms.enums.AboGroup.O)
                    .rhFactor(com.example.hms.enums.RhFactor.NEGATIVE)
                    .antibodyScreen(com.example.hms.enums.AntibodyScreenResult.NEGATIVE)
                    .build()))
                .with(signedInAs(scientist)).with(csrf()))
            .andExpect(status().isCreated());
    }

    @Test
    @DisplayName("QA D3905: the grouping recorded in the blood bank closes the received blood-group order")
    void theBloodBankGroupingClosesTheReceivedBloodGroupOrder() throws Exception {
        testDefinition.setBloodGrouping(true);
        labTestDefinitionRepository.saveAndFlush(testDefinition);
        UUID received = receivedOrder();
        // An order still awaiting its sample is left for the grouping of that sample.
        UUID awaiting = placeOrder(LocalDateTime.now().minusMinutes(10));

        recordGrouping();

        assertThat(orderStatus(received)).isEqualTo(LabOrderStatus.COMPLETED);
        assertThat(orderStatus(awaiting)).isEqualTo(LabOrderStatus.ORDERED);
    }

    @Test
    @DisplayName("QA D3905: a grouping closes no other test's order, and no order holding an unreleased result")
    void theGroupingClosesOnlyAnsweredBloodGroupOrders() throws Exception {
        UUID ordinary = receivedOrder();
        recordGrouping();
        assertThat(orderStatus(ordinary)).isEqualTo(LabOrderStatus.RECEIVED);

        testDefinition.setBloodGrouping(true);
        labTestDefinitionRepository.saveAndFlush(testDefinition);
        UUID resulted = receivedOrder();
        postResult(scientist, resulted, NORMAL_VALUE).andExpect(status().isCreated());
        assertThat(orderStatus(resulted)).isEqualTo(LabOrderStatus.RESULTED);
        recordGrouping();
        assertThat(orderStatus(resulted)).isEqualTo(LabOrderStatus.RESULTED);
    }

    private void finalizeCultureReport(UUID cultureId) throws Exception {
        mockMvc.perform(post(API + "/micro-cultures/{id}/finalize", cultureId).contextPath(API)
            .with(signedInAs(scientist)).with(csrf())).andExpect(status().isOk());
    }

    private LabOrderRequestDTO orderRequest(LocalDateTime orderedAt) {
        return LabOrderRequestDTO.builder()
            .patientId(patient.getId())
            .hospitalId(hospital.getId())
            .testName(testDefinition.getName())
            .status(LabOrderStatus.ORDERED.name())
            .clinicalIndication("Muscle weakness, on diuretics")
            .medicalNecessityNote("Electrolyte monitoring")
            .primaryDiagnosisCode("E87.6")
            .orderChannel("ELECTRONIC")
            .documentationSharedWithLab(true)
            .providerSignature("signed-by-" + doctor.user().getUsername())
            .orderDatetime(orderedAt)
            .orderingStaffId(staffRepository.findFirstByUserIdOrderByCreatedAtAsc(doctor.user().getId()).orElseThrow().getId())
            .labTestDefinitionId(testDefinition.getId())
            .assignmentId(doctor.assignmentId())
            .build();
    }

    @Test
    void creationReturnsTheDatabaseGeneratedOrderCode() throws Exception {
        var jdbc = applicationContext.getBean(org.springframework.jdbc.core.JdbcTemplate.class);
        String url = jdbc.execute((org.springframework.jdbc.core.ConnectionCallback<String>) connection -> connection.getMetaData().getURL());
        assertThat(url).startsWith("jdbc:h2:mem:");
        String code = "LAB-" + UUID.randomUUID().toString().replace("-", "").substring(0, 10).toUpperCase(java.util.Locale.ROOT);
        jdbc.execute("ALTER TABLE lab.lab_orders ALTER COLUMN order_number SET DEFAULT '" + code + "'");
        try {
            MvcResult created = mockMvc.perform(post(LAB_ORDERS).contextPath(API)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsBytes(orderRequest(LocalDateTime.now())))
                    .with(signedInAs(doctor)).with(csrf()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.labOrderCode").value(code))
                .andReturn();
            UUID id = UUID.fromString(jsonData(created, "id"));
            mockMvc.perform(get(LAB_ORDERS + "/{id}", id).contextPath(API).with(signedInAs(doctor)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.labOrderCode").value(code));
        } finally {
            jdbc.execute("ALTER TABLE lab.lab_orders ALTER COLUMN order_number SET DEFAULT NULL");
        }
    }

    private UUID placeOrder(LocalDateTime orderedAt) throws Exception {
        LabOrderRequestDTO request = orderRequest(orderedAt);
        MvcResult created = mockMvc.perform(post(LAB_ORDERS).contextPath(API)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsBytes(request))
                .with(signedInAs(doctor)).with(csrf()))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.data.status").value("ORDERED"))
            .andReturn();
        return UUID.fromString(jsonData(created, "id"));
    }

    private org.springframework.test.web.servlet.ResultActions postResult(Actor actor, UUID orderId, String value) throws Exception {
        return postResult(actor, orderId, value, LocalDateTime.now());
    }

    /** A retry resends the identical payload, result date included. */
    private org.springframework.test.web.servlet.ResultActions postResult(
            Actor actor, UUID orderId, String value, LocalDateTime resultDate) throws Exception {
        return postResult(actor, orderId, value, "mmol/L", resultDate);
    }

    private org.springframework.test.web.servlet.ResultActions postResult(
            Actor actor, UUID orderId, String value, String unit) throws Exception {
        return postResult(actor, orderId, value, unit, LocalDateTime.now());
    }

    private org.springframework.test.web.servlet.ResultActions postResult(
            Actor actor, UUID orderId, String value, String unit, LocalDateTime resultDate) throws Exception {
        LabResultRequestDTO request = LabResultRequestDTO.builder()
            .labOrderId(orderId)
            .assignmentId(actor.assignmentId())
            .patientId(patient.getId())
            .resultValue(value)
            .resultUnit(unit)
            .resultDate(resultDate)
            .build();
        return mockMvc.perform(post(LAB_RESULTS).contextPath(API)
            .contentType(MediaType.APPLICATION_JSON)
            .content(objectMapper.writeValueAsBytes(request))
            .with(signedInAs(actor)).with(csrf()));
    }

    private static CriticalValueReadBackRequestDTO readBack(String value) {
        CriticalValueReadBackRequestDTO request = new CriticalValueReadBackRequestDTO();
        request.setRepeatedValue(value);
        return request;
    }

    private LabOrderStatus orderStatus(UUID orderId) {
        return labOrderRepository.findById(orderId).orElseThrow().getStatus();
    }

    /** {@code $.data.<field>} of an ApiResponseWrapper body. */
    private String jsonData(MvcResult result, String field) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString()).path("data").path(field).asText();
    }

    /** {@code $.id} of a bare DTO body. */
    private UUID idOf(String body) {
        try {
            return UUID.fromString(objectMapper.readTree(body).path("id").asText());
        } catch (RuntimeException ex) {
            throw new IllegalStateException("No id in response body: " + body, ex);
        }
    }

    /** A signed-in user as the JWT filter builds one; the hospital scope resolves from their single assignment. */
    private RequestPostProcessor scopedAs(Actor actor) {
        return request -> {
            HospitalContextHolder.setContext(com.example.hms.security.context.HospitalContext.builder()
                .principalUserId(actor.user().getId())
                .activeHospitalId(hospital.getId())
                .permittedHospitalIds(java.util.Set.of(hospital.getId(), otherHospital.getId()))
                .hospitalRoles(java.util.Map.of(hospital.getId(), java.util.Set.of(actor.role()),
                    otherHospital.getId(), java.util.Set.of("ROLE_RECEPTIONIST")))
                .build());
            return signedInAs(actor).postProcessRequest(request);
        };
    }

    private static RequestPostProcessor signedInAs(Actor actor) {
        CustomUserDetails details = new CustomUserDetails(actor.user().getId(), actor.user().getUsername(), "n/a", true,
            List.of(new SimpleGrantedAuthority(actor.role())));
        return authentication(new UsernamePasswordAuthenticationToken(details, null, details.getAuthorities()));
    }

    // ── seeding ──────────────────────────────────────────────────────────

    private void wipe() {
        SharedClinicalRowsCleanup.deleteAll(applicationContext);
    }

    private Hospital saveHospital(String name) {
        String id = nextId();
        return hospitalRepository.save(Hospital.builder()
            .name(name)
            .code("H" + id)
            .city("Ouagadougou")
            .country("Burkina Faso")
            .address("1 Main St")
            .phoneNumber("+226555" + id)
            .email("contact" + id + "@hospital.test")
            .organization(organization)
            .build());
    }

    private Actor actor(String prefix, String roleCode, Hospital at) {
        Role role = roleRepository.findByCode(roleCode)
            .orElseGet(() -> roleRepository.save(Role.builder()
                .name(roleCode.substring("ROLE_".length()))
                .code(roleCode)
                .description(roleCode)
                .build()));
        User user = userRepository.save(buildUser(prefix));
        UserRoleHospitalAssignment assignment = assignmentRepository.save(UserRoleHospitalAssignment.builder()
            .assignmentCode("ASSIGN-" + nextId())
            .description(prefix + " at " + at.getName())
            .user(user)
            .hospital(at)
            .role(role)
            .startDate(LocalDate.now())
            .assignedAt(LocalDateTime.now())
            .active(true)
            .build());
        return new Actor(user, assignment, roleCode);
    }

    private User buildUser(String prefix) {
        String suffix = nextId();
        return User.builder()
            .username(prefix + suffix)
            .passwordHash("hashed-password")
            .email(prefix + suffix + "@example.test")
            .firstName(prefix + "FN")
            .lastName("User" + suffix)
            .phoneNumber("+22677" + suffix)
            .isActive(true)
            .build();
    }

    private Patient createPatient() {
        User patientUser = userRepository.save(buildUser("patient"));
        String suffix = nextId();
        Patient saved = patientRepository.save(Patient.builder()
            .firstName("Aminata")
            .lastName("Diallo")
            .dateOfBirth(LocalDate.of(1992, 3, 10))
            .gender("F")
            .address("Patient address")
            .city("Bobo-Dioulasso")
            .country("Burkina Faso")
            .phoneNumberPrimary("+22678" + suffix)
            .email("aminata" + suffix + "@patient.test")
            .emergencyContactName("Issa Diallo")
            .emergencyContactPhone("+22679" + suffix)
            .organizationId(organization.getId())
            .hospitalId(hospital.getId())
            .user(patientUser)
            .build());
        registrationRepository.save(PatientHospitalRegistration.builder()
            .patient(saved)
            .hospital(hospital)
            .mrn("MRN-" + suffix)
            .registrationDate(LocalDate.now())
            .active(true)
            .build());
        return saved;
    }

    private String nextId() {
        return String.format("%05d", sequence.incrementAndGet());
    }

    private String reviewVersion(UUID id) throws Exception {
        var reviewed = labResultRepository.findById(id).orElseThrow();
        return objectMapper.writeValueAsString(java.util.Map.of("workflowVersion", reviewed.getWorkflowVersion()));
    }
}

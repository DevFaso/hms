package com.example.hms.controller;

import com.example.hms.BaseIT;
import com.example.hms.enums.AbnormalFlag;
import com.example.hms.enums.ActorType;
import com.example.hms.enums.EmploymentType;
import com.example.hms.enums.JobTitle;
import com.example.hms.enums.LabOrderStatus;
import com.example.hms.enums.OrganizationType;
import com.example.hms.model.Hospital;
import com.example.hms.model.LabOrder;
import com.example.hms.model.LabResult;
import com.example.hms.model.LabTestDefinition;
import com.example.hms.model.LabTestReferenceRange;
import com.example.hms.model.Organization;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientHospitalRegistration;
import com.example.hms.model.Role;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.repository.AuditEventLogRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.LabOrderRepository;
import com.example.hms.repository.LabResultRepository;
import com.example.hms.repository.LabTestDefinitionRepository;
import com.example.hms.repository.OrganizationRepository;
import com.example.hms.repository.PatientHospitalRegistrationRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.RoleRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.security.CustomUserDetails;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.service.LabResultService;
import com.example.hms.security.context.HospitalContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * B3 through the real chain: {@code GET /me/patient/lab-results} as the
 * patient, against rows persisted in the test database. An analyzer result
 * that the lab has not released yet must reach the patient as a pending
 * test and nothing more; once released, the value follows. The staff read
 * of the same rows ({@code GET /patients/{id}/lab-results}) keeps the
 * preliminary value and says {@code released=false} so a UI can label it.
 */
@AutoConfigureMockMvc
class PatientPortalLabResultsIT extends BaseIT {

    private static final String API = "/api";
    private static final String MY_LAB_RESULTS = "/api/me/patient/lab-results";
    private static final String STAFF_LAB_RESULTS = "/api/patients/{id}/lab-results";
    private static final String ROLE_PATIENT = "ROLE_PATIENT";
    private static final String ROLE_DOCTOR = "ROLE_DOCTOR";
    // #716 narrowed release to the laboratory: a doctor may read a result but not release it.
    private static final String ROLE_LAB_SCIENTIST = "ROLE_LAB_SCIENTIST";
    private static final String PRELIMINARY_VALUE = "13.7";
    private static final String PRELIMINARY_NOTES = "preliminary - repeat requested";

    private final AtomicInteger sequence = new AtomicInteger();

    @Autowired private ApplicationContext applicationContext;
    @Autowired private MockMvc mockMvc;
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
    @Autowired private LabResultRepository labResultRepository;
    @Autowired private AuditEventLogRepository auditEventLogRepository;
    @Autowired private LabResultService labResultService;
    @jakarta.persistence.PersistenceContext private jakarta.persistence.EntityManager entityManager;
    @Autowired private org.springframework.transaction.PlatformTransactionManager transactionManager;

    private Hospital hospital;
    private User patientUser;
    private User doctorUser;
    private User labScientistUser;
    private Patient patient;
    private LabTestDefinition hemoglobin;
    private LabOrder order;
    private LabResult result;
    private UserRoleHospitalAssignment assignment;

    @BeforeEach
    void seedAnUnreleasedAnalyzerResult() {
        SharedClinicalRowsCleanup.deleteAll(applicationContext);

        Organization organization = organizationRepository.save(Organization.builder()
            .name("Test Health Network")
            .code("ORG-" + nextId())
            .type(OrganizationType.HOSPITAL_CHAIN)
            .active(true)
            .build());
        hospital = hospitalRepository.save(Hospital.builder()
            .name("Test Teaching Hospital")
            .code("HTH" + nextId())
            .city("Ouagadougou")
            .country("Burkina Faso")
            .address("1 Main St")
            .phoneNumber("+226555" + nextId())
            .email("contact" + nextId() + "@hospital.test")
            .organization(organization)
            .build());

        Role doctorRole = roleRepository.save(Role.builder()
            .name("Doctor").code(ROLE_DOCTOR).description("Physician role").build());
        doctorUser = userRepository.save(buildUser("doctor"));
        assignment = assignmentRepository.save(UserRoleHospitalAssignment.builder()
            .assignmentCode("ASSIGN-" + nextId())
            .description("Ordering doctor")
            .user(doctorUser)
            .hospital(hospital)
            .role(doctorRole)
            .startDate(LocalDate.now())
            .assignedAt(LocalDateTime.now())
            .active(true)
            .build());
        Staff doctor = staffRepository.save(Staff.builder()
            .user(doctorUser)
            .hospital(hospital)
            .assignment(assignment)
            .jobTitle(JobTitle.SURGEON)
            .employmentType(EmploymentType.FULL_TIME)
            .licenseNumber("LIC-" + nextId())
            .name("Dr. " + doctorUser.getFirstName())
            .active(true)
            .build());

        Role labScientistRole = roleRepository.save(Role.builder()
            .name("Lab Scientist").code(ROLE_LAB_SCIENTIST).description("Releases lab results").build());
        labScientistUser = userRepository.save(buildUser("labsci"));
        assignmentRepository.save(UserRoleHospitalAssignment.builder()
            .assignmentCode("ASSIGN-" + nextId())
            .description("Releasing lab scientist")
            .user(labScientistUser)
            .hospital(hospital)
            .role(labScientistRole)
            .startDate(LocalDate.now())
            .assignedAt(LocalDateTime.now())
            .active(true)
            .build());

        patientUser = userRepository.save(buildUser("patient"));
        String suffix = nextId();
        patient = patientRepository.save(Patient.builder()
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
            .patient(patient)
            .hospital(hospital)
            .mrn("MRN-" + suffix)
            .registrationDate(LocalDate.now())
            .active(true)
            .build());

        hemoglobin = labTestDefinitionRepository.save(LabTestDefinition.builder()
            .testCode("HGB")
            .name("Hemoglobin")
            .category("HEMATOLOGY")
            .unit("g/dL")
            .hospital(hospital)
            .assignment(assignment)
            .build());
        order = labOrderRepository.save(LabOrder.builder()
            .patient(patient)
            .orderingStaff(doctor)
            .labTestDefinition(hemoglobin)
            .hospital(hospital)
            .assignment(assignment)
            .orderDatetime(LocalDateTime.now().minusHours(3))
            .clinicalIndication("Anaemia work-up")
            .status(LabOrderStatus.RESULTED)
            .build());
        // What the MLLP ingest writes: a SYSTEM row, unreleased, with a value.
        result = labResultRepository.save(LabResult.builder()
            .labOrder(order)
            .actorType(ActorType.SYSTEM)
            .actorLabel("MLLP:SYSMEX/LAB_A")
            .resultValue(PRELIMINARY_VALUE)
            .resultUnit("g/dL")
            .resultDate(LocalDateTime.now().minusHours(1))
            .abnormalFlag(AbnormalFlag.ABNORMAL_HIGH)
            .notes(PRELIMINARY_NOTES)
            .referenceRange("12.0-15.5")
            .testCode("HGB")
            .sourceSendingApplication("SYSMEX")
            .sourceSendingFacility("LAB_A")
            .sourceMessageControlId("MSG-PRELIM-1")
            .sourceObservationSetId("1")
            .observationResultStatus("P")
            .build());
    }

    @AfterEach
    void clearContexts() {
        SecurityContextHolder.clearContext();
        HospitalContextHolder.clear();
        auditEventLogRepository.deleteAllInBatch();
    }

    @Test
    @DisplayName("B3 - the patient sees a pending test and nothing of the unreleased value")
    void unreleasedResultReachesThePatientWithoutItsValue() throws Exception {
        mockMvc.perform(get(MY_LAB_RESULTS).contextPath(API).with(patient()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data", hasSize(1)))
            .andExpect(jsonPath("$.data[0].id").value(result.getId().toString()))
            .andExpect(jsonPath("$.data[0].testName").value("Hemoglobin"))
            .andExpect(jsonPath("$.data[0].testCode").value("HGB"))
            .andExpect(jsonPath("$.data[0].status").value("PENDING"))
            .andExpect(jsonPath("$.data[0].released").value(false))
            .andExpect(jsonPath("$.data[0].value").doesNotExist())
            .andExpect(jsonPath("$.data[0].unit").doesNotExist())
            .andExpect(jsonPath("$.data[0].referenceRange").doesNotExist())
            .andExpect(jsonPath("$.data[0].notes").doesNotExist())
            .andExpect(jsonPath("$.data[0].performedBy").doesNotExist());
    }

    @Test
    @DisplayName("B3 - once the lab releases it, the same row reaches the patient with its value and direction")
    void releasedResultReachesThePatientWhole() throws Exception {
        result.setReleased(true);
        result.setReleasedAt(LocalDateTime.now());
        result.setReleasedByDisplay("Lab supervisor");
        labResultRepository.save(result);

        mockMvc.perform(get(MY_LAB_RESULTS).contextPath(API).with(patient()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data", hasSize(1)))
            .andExpect(jsonPath("$.data[0].released").value(true))
            .andExpect(jsonPath("$.data[0].value").value(PRELIMINARY_VALUE))
            .andExpect(jsonPath("$.data[0].unit").value("g/dL"))
            // The lab's internal note and the technologist stay with the staff (data minimisation).
            .andExpect(jsonPath("$.data[0].notes").doesNotExist())
            .andExpect(jsonPath("$.data[0].performedBy").doesNotExist())
            // B18 - no configured range to grade against, so the analyzer's H decides.
            .andExpect(jsonPath("$.data[0].status").value("ABNORMAL_HIGH"));
    }

    /** The hospital's own range for hemoglobin: 13.7 sits inside it. */
    private void givenAConfiguredRange() {
        hemoglobin.setReferenceRanges(List.of(LabTestReferenceRange.builder()
            .minValue(12.0).maxValue(15.5).unit("g/dL").build()));
        labTestDefinitionRepository.save(hemoglobin);
    }

    private void release(AbnormalFlag flag) {
        result.setAbnormalFlag(flag);
        result.setReleased(true);
        result.setReleasedAt(LocalDateTime.now());
        result.setReleasedByDisplay("Lab supervisor");
        labResultRepository.save(result);
    }

    @Test
    @DisplayName("B18 - a value inside the configured range that the analyzer still flagged H reads ABNORMAL_HIGH")
    void rangeSaysNormalButAnalyzerFlaggedHigh() throws Exception {
        givenAConfiguredRange();
        release(AbnormalFlag.ABNORMAL_HIGH);

        mockMvc.perform(get(MY_LAB_RESULTS).contextPath(API).with(patient()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[0].referenceRange").value("12 - 15.5 g/dL"))
            .andExpect(jsonPath("$.data[0].status").value("ABNORMAL_HIGH"));
    }

    @Test
    @DisplayName("B18 - an HH row with a configured range reads CRITICAL, never merely ABNORMAL_HIGH")
    void analyzerCriticalOutranksTheRange() throws Exception {
        givenAConfiguredRange();
        release(AbnormalFlag.CRITICAL);

        mockMvc.perform(get(MY_LAB_RESULTS).contextPath(API).with(patient()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[0].status").value("CRITICAL"));
    }

    /** The final the analyzer sent after its preliminary: a second stored row, as the ingest writes it. */
    private LabResult ingestFinal(String value, boolean released) {
        LabResult finalRow = LabResult.builder()
            .labOrder(order)
            .actorType(ActorType.SYSTEM)
            .actorLabel("MLLP:SYSMEX/LAB_A")
            .resultValue(value)
            .resultUnit("g/dL")
            // One draw, reported twice: the pair MUST share its observation
            // time, or they are two draws of a timed series and neither
            // supersedes the other. Write order decides between them, and it
            // is stated below rather than left to @PrePersist's clock — which
            // stamps both rows within the same instant here, leaving the
            // winner to the random row id.
            .resultDate(result.getResultDate())
            .abnormalFlag(AbnormalFlag.ABNORMAL_HIGH)
            .referenceRange("12.0-15.5")
            .testCode("HGB")
            // The same observation, in the same position, from the same
            // analyzer — a second message, so a second control id.
            .sourceSendingApplication("SYSMEX")
            .sourceSendingFacility("LAB_A")
            .sourceMessageControlId("MSG-FINAL-1")
            .sourceObservationSetId("1")
            .observationResultStatus("F")
            .build();
        finalRow.setReleased(released);
        if (released) {
            finalRow.setReleasedAt(LocalDateTime.now());
            finalRow.setReleasedByDisplay("Lab supervisor");
        }
        LabResult saved = labResultRepository.save(finalRow);
        markWrittenAfterThePreliminary(saved);
        return saved;
    }

    /**
     * Say, in the fixture, which of the two messages arrived second.
     *
     * <p>{@code BaseEntity.@PrePersist} sets {@code createdAt} from the clock
     * and the column is not updatable, so two rows saved milliseconds apart can
     * carry the same instant — and the pairing would then fall through to the
     * random row id and decide this test by luck. A direct update makes the
     * ordering explicit and the assertion honest.
     */
    private void markWrittenAfterThePreliminary(LabResult finalRow) {
        new org.springframework.transaction.support.TransactionTemplate(transactionManager)
            .executeWithoutResult(status -> entityManager.createNativeQuery(
                    "UPDATE lab.lab_results SET created_at = ? WHERE id = ?")
                .setParameter(1, result.getCreatedAt().plusMinutes(5))
                .setParameter(2, finalRow.getId())
                .executeUpdate());
    }

    /**
     * QA D1213 (round 23), through the real chain and database: A2 had 21
     * released results, two corrected away, 19 current; the list at limit 20
     * showed 17 and dropped the oldest (a critical K 6.8 among them), and
     * there was no way to page. Both reads now filter before they cut.
     */
    @Test
    @DisplayName("QA D1213: every current result is reachable, by the list and by the pages")
    void everyCurrentResultIsReachable() throws Exception {
        labResultRepository.delete(result);
        java.util.List<LabResult> rows = new java.util.ArrayList<>();
        for (int i = 0; i < 21; i++) {
            LabOrder own = labOrderRepository.save(LabOrder.builder()
                .patient(patient).orderingStaff(order.getOrderingStaff()).labTestDefinition(hemoglobin)
                .hospital(hospital).assignment(assignment)
                .orderDatetime(LocalDateTime.now().minusDays(30))
                .clinicalIndication("Suivi").status(LabOrderStatus.RESULTED).build());
            rows.add(labResultRepository.save(LabResult.builder()
                .labOrder(own).actorType(ActorType.SYSTEM).actorLabel("MLLP:SYSMEX/LAB_A")
                .resultValue(String.valueOf(10 + i)).resultUnit("g/dL")
                .resultDate(LocalDateTime.now().minusHours(2L + i))
                .testCode("HGB").sourceSendingApplication("SYSMEX").sourceSendingFacility("LAB_A")
                .sourceMessageControlId("MSG-D1213-" + i).sourceObservationSetId("1")
                .observationResultStatus("F").released(true).build()));
        }
        rows.get(3).setSupersededByResultId(rows.get(2).getId());
        rows.get(10).setSupersededByResultId(rows.get(9).getId());
        labResultRepository.save(rows.get(3));
        labResultRepository.save(rows.get(10));

        mockMvc.perform(get(MY_LAB_RESULTS).param("limit", "20").contextPath(API).with(patient()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data", hasSize(19)));
        mockMvc.perform(get(MY_LAB_RESULTS).param("offset", "0").param("limit", "11")
                .contextPath(API).with(patient()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data", hasSize(11)));
        mockMvc.perform(get(MY_LAB_RESULTS).param("offset", "10").param("limit", "11")
                .contextPath(API).with(patient()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data", hasSize(9)))
            .andExpect(jsonPath("$.data[8].id").value(rows.get(20).getId().toString()));
    }

    @Test
    @DisplayName("the patient sees the released final alone, not a pending row beside it")
    void aReleasedFinalHidesItsPreliminaryFromThePatient() throws Exception {
        LabResult released = ingestFinal("14.2", true);
        // Both rows really are in the database — the record keeps them.
        assertThat(labResultRepository.findByLabOrder_Id(order.getId())).hasSize(2);

        mockMvc.perform(get(MY_LAB_RESULTS).contextPath(API).with(patient()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data", hasSize(1)))
            .andExpect(jsonPath("$.data[0].id").value(released.getId().toString()))
            .andExpect(jsonPath("$.data[0].released").value(true))
            .andExpect(jsonPath("$.data[0].value").value("14.2"));
    }

    @Test
    @DisplayName("releasing the final completes the order even though the preliminary stays unreleased")
    void aSupersededPreliminaryDoesNotBlockOrderCompletion() {
        LabResult pendingFinal = ingestFinal("14.2", false);
        asLabScientistInTheirHospital();

        labResultService.releaseLabResult(pendingFinal.getId(), Locale.ENGLISH);

        assertThat(labOrderRepository.findById(order.getId()))
            .get()
            .extracting(LabOrder::getStatus)
            .isEqualTo(LabOrderStatus.COMPLETED);
        // The preliminary is untouched: only the reading changed, not the record.
        assertThat(labResultRepository.findById(result.getId())).get()
            .extracting(LabResult::isReleased).isEqualTo(false);
    }

    /** The release path reads both the security context and the tenant scope. */
    private void asLabScientistInTheirHospital() {
        CustomUserDetails principal = new CustomUserDetails(
            labScientistUser.getId(), labScientistUser.getUsername(), "n/a", true,
            List.of(new SimpleGrantedAuthority(ROLE_LAB_SCIENTIST)));
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities()));
        HospitalContextHolder.setContext(HospitalContext.builder()
            .principalUserId(labScientistUser.getId())
            .principalUsername(labScientistUser.getUsername())
            .activeHospitalId(hospital.getId())
            .permittedHospitalIds(Set.of(hospital.getId()))
            .build());
    }

    @Test
    @DisplayName("QA D160: a doctor's read shows the pending row, released=false, without the lab's preliminary value")
    void doctorReadHidesThePreliminaryValue() throws Exception {
        mockMvc.perform(get(STAFF_LAB_RESULTS, patient.getId()).contextPath(API)
                .param("hospitalId", hospital.getId().toString())
                .with(doctor()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$", hasSize(1)))
            .andExpect(jsonPath("$[0].status").value("PENDING"))
            .andExpect(jsonPath("$[0].released").value(false))
            .andExpect(jsonPath("$[0].value").doesNotExist());
    }

    private RequestPostProcessor patient() {
        return signedInAs(patientUser, ROLE_PATIENT);
    }

    private RequestPostProcessor doctor() {
        return signedInAs(doctorUser, ROLE_DOCTOR);
    }

    /** A signed-in user as the JWT filter builds one: CustomUserDetails carrying the user id and the role. */
    private static RequestPostProcessor signedInAs(User user, String role) {
        List<SimpleGrantedAuthority> authorities = List.of(new SimpleGrantedAuthority(role));
        CustomUserDetails details = new CustomUserDetails(user.getId(), user.getUsername(), "n/a", true, authorities);
        return authentication(new UsernamePasswordAuthenticationToken(details, null, authorities));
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

    private String nextId() {
        return String.format("%05d", sequence.incrementAndGet());
    }
    @Test
    @DisplayName("dashboard result count follows ordering-or-performing scope without double counting")
    void dashboardResultCountMatchesHandledHospitalScope() {
        Hospital performing = hospitalRepository.save(Hospital.builder()
            .name("Receiving laboratory").code("LAB-" + nextId())
            .city("Bobo-Dioulasso").country("Burkina Faso").address("2 Lab Street")
            .phoneNumber("+226555" + nextId()).email("lab" + nextId() + "@hospital.test")
            .organization(hospital.getOrganization()).build());
        assertThat(labResultRepository.countHandledByHospital(hospital.getId())).isEqualTo(1);
        assertThat(labResultRepository.countHandledByHospital(performing.getId())).isZero();
        assertThat(labResultRepository.countHandledByHospital(java.util.UUID.randomUUID())).isZero();
        order.setPerformingHospital(performing);
        labOrderRepository.saveAndFlush(order);
        assertThat(labResultRepository.countHandledByHospital(hospital.getId())).isEqualTo(1);
        assertThat(labResultRepository.countHandledByHospital(performing.getId())).isEqualTo(1);
        order.setPerformingHospital(hospital);
        labOrderRepository.saveAndFlush(order);
        assertThat(labResultRepository.countHandledByHospital(hospital.getId())).isEqualTo(1);
        assertThat(labResultRepository.countHandledByHospital(performing.getId())).isZero();
    }

}

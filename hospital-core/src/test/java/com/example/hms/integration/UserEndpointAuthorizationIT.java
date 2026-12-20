package com.example.hms.integration;

import com.example.hms.BaseIT;
import com.example.hms.enums.OrganizationType;
import com.example.hms.model.Hospital;
import com.example.hms.model.Organization;
import com.example.hms.enums.AuditStatus;
import com.example.hms.model.AuditEventLog;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientHospitalRegistration;
import com.example.hms.model.PatientPrimaryCare;
import com.example.hms.model.Role;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.repository.AuditEventLogRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.OrganizationRepository;
import com.example.hms.repository.PatientHospitalRegistrationRepository;
import com.example.hms.repository.PatientPrimaryCareRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.RoleRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.security.IdleSessionTracker;
import com.example.hms.security.JwtTokenProvider;
import com.example.hms.security.TokenUserDescriptor;
import com.example.hms.security.oidc.KeycloakJwtFixture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * {@code /users} through the REAL security filter chain with real bearer
 * tokens: the account-takeover hole (any authenticated principal could
 * {@code PUT /users/<id> {"password": ...}}) is closed, and every legitimate
 * caller the portal has still works.
 *
 * <p>Callers mapped before the rules were chosen:
 * <ul>
 *   <li>{@code GET /users}: staff-list's account picker; {@code POST /users/search}:
 *       user-list and the super-admin emergency MFA-reset picker. Both are the
 *       administrators' (QA D790); chat's new-conversation picker reads
 *       {@code GET /users/chat-recipients}, open to every staff member;</li>
 *   <li>{@code GET/PUT /users/{own id}}: the profile page, for every signed-in
 *       user including patients (names and phone; the username and email are
 *       sent back unchanged, and a changed email is refused: an administrator
 *       of the account changes it);</li>
 *   <li>{@code GET/PUT/DELETE /users/{id}}, {@code PATCH .../restore}: the
 *       user-list admin page (super-admin);</li>
 *   <li>{@code DELETE /users/{id}}: patient-form's compensation when the
 *       patient row fails after admin-register created the account.</li>
 * </ul>
 */
// OidcResourceServerIntegrationTest's configuration, like FhirRoleGateIT, so
// the classes share one cached context.
@AutoConfigureMockMvc
@Import(OidcResourceServerIntegrationTest.OidcTestConfig.class)
class UserEndpointAuthorizationIT extends BaseIT {

    private static final AtomicInteger SEQUENCE = new AtomicInteger();
    private static final String ORIGINAL_HASH_PASSWORD = "Original-Pass-1";

    @Autowired private MockMvc mockMvc;
    @Autowired private List<org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping> handlerMappings;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JwtTokenProvider jwtTokenProvider;
    @Autowired private IdleSessionTracker idleSessionTracker;
    @Autowired private KeycloakJwtFixture keycloak;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private OrganizationRepository organizationRepository;
    @Autowired private HospitalRepository hospitalRepository;
    @Autowired private UserRoleHospitalAssignmentRepository assignmentRepository;
    @Autowired private PatientRepository patientRepository;
    @Autowired private AuditEventLogRepository auditEventLogRepository;
    @Autowired private PatientHospitalRegistrationRepository registrationRepository;
    @Autowired private PatientPrimaryCareRepository primaryCareRepository;
    @Autowired private StaffRepository staffRepository;
    @Autowired private com.example.hms.repository.PatientAddressHistoryRepository addressHistoryRepository;
    @Autowired private org.springframework.security.crypto.password.PasswordEncoder passwordEncoder;

    private final List<UUID> createdUsers = new ArrayList<>();
    private final List<UUID> createdRoles = new ArrayList<>();
    private final List<UUID> createdPatients = new ArrayList<>();

    private Organization organization;
    private Hospital hospitalA;
    private Hospital hospitalB;
    private User superAdmin;
    private User adminA;
    private User receptionistA;
    private User nurseA;
    private User doctorB;
    private User patientA;

    @BeforeEach
    void setUp() {
        organization = organizationRepository.save(Organization.builder()
            .name("Users Gate Network " + next())
            .code("UGN" + next())
            .type(OrganizationType.HOSPITAL_CHAIN)
            .active(true)
            .build());
        hospitalA = saveHospital("Users Gate A");
        hospitalB = saveHospital("Users Gate B");

        superAdmin = account("sa", "ROLE_SUPER_ADMIN", null);
        adminA = account("hadmA", "ROLE_HOSPITAL_ADMIN", hospitalA);
        receptionistA = account("recA", "ROLE_RECEPTIONIST", hospitalA);
        nurseA = account("nurA", "ROLE_NURSE", hospitalA);
        doctorB = account("docB", "ROLE_DOCTOR", hospitalB);
        patientA = account("patA", "ROLE_PATIENT", hospitalA);
    }

    @AfterEach
    void tearDown() {
        auditEventLogRepository.deleteAllInBatch();
        for (UUID patientId : createdPatients) {
            registrationRepository.deleteAll(registrationRepository.findByPatientId(patientId));
            primaryCareRepository.deleteAll(primaryCareRepository.findByPatient_IdOrderByStartDateDesc(patientId));
        }
        // QA D926's address correction files an address-history row.
        addressHistoryRepository.deleteAll();
        patientRepository.deleteAllById(createdPatients);
        // Includes accounts admin-register made during a test.
        for (UUID userId : createdUsers) {
            staffRepository.deleteAll(staffRepository.findByUserId(userId));
            assignmentRepository.deleteAll(assignmentRepository.findByUserId(userId));
        }
        userRepository.deleteAllById(createdUsers);
        roleRepository.deleteAllById(createdRoles);
        hospitalRepository.deleteAll(List.of(hospitalA, hospitalB));
        organizationRepository.delete(organization);
        if (hospitalC != null) {
            hospitalRepository.delete(hospitalC);
            organizationRepository.delete(otherOrganisation);
            hospitalC = null;
        }
    }

    // ------------------------------------------------------------ the hole

    @Test
    @DisplayName("a patient token cannot take over the super-admin: password, status, rename and delete all refused, hash unchanged")
    void patientCannotTakeOverSuperAdmin() throws Exception {
        String hashBefore = hashOf(superAdmin);
        for (String patient : new String[] {hms(patientA, "ROLE_PATIENT"), keycloakPatient()}) {
            assertThat(status(put("/users/" + superAdmin.getId()), patient,
                Map.of("password", "Attacker-Chosen-1"))).isEqualTo(404);
            assertThat(status(put("/users/" + superAdmin.getId()), patient,
                Map.of("active", false))).isEqualTo(404);
            assertThat(status(put("/users/" + superAdmin.getId()), patient,
                Map.of("username", "pwned", "email", "attacker@evil.test"))).isEqualTo(404);
            assertThat(status(delete("/users/" + superAdmin.getId()), patient, null)).isEqualTo(403);
            assertThat(status(get("/users/" + superAdmin.getId()), patient, null)).isEqualTo(404);
        }

        User after = userRepository.findById(superAdmin.getId()).orElseThrow();
        assertThat(after.getPasswordHash()).isEqualTo(hashBefore);
        assertThat(passwordEncoder.matches("Attacker-Chosen-1", after.getPasswordHash())).isFalse();
        assertThat(after.isActive()).isTrue();
        assertThat(after.isDeleted()).isFalse();
        assertThat(after.getUsername()).isEqualTo(superAdmin.getUsername());
    }

    @Test
    @DisplayName("a refused id answers exactly like a missing one")
    void refusalIsNotAnExistenceOracle() throws Exception {
        String patient = hms(patientA, "ROLE_PATIENT");
        MvcResult refused = perform(put("/users/" + nurseA.getId()), patient, Map.of("firstName", "X"));
        UUID missing = UUID.randomUUID();
        MvcResult absent = perform(put("/users/" + missing), patient, Map.of("firstName", "X"));

        assertThat(refused.getResponse().getStatus()).isEqualTo(absent.getResponse().getStatus()).isEqualTo(404);
        assertThat(message(refused).replace(nurseA.getId().toString(), "<id>"))
            .isEqualTo(message(absent).replace(missing.toString(), "<id>"));
    }

    @Test
    @DisplayName("a patient cannot list or search the directory, on either auth path")
    void patientCannotEnumerateAccounts() throws Exception {
        for (String patient : new String[] {hms(patientA, "ROLE_PATIENT"), keycloakPatient()}) {
            assertThat(status(get("/users"), patient, null)).isEqualTo(403);
            assertThat(status(userSearch("name", "a"), patient, null)).isEqualTo(403);
            assertThat(status(get("/users/chat-recipients"), patient, null)).isEqualTo(403);
        }
    }

    @Test
    @DisplayName("the patient chat picker's sources answer the patient /users refuses, with an addressable user id")
    void patientChatPickerSourcesStayOpen() throws Exception {
        // The portal's new-conversation picker, for a patient, reads the care
        // team and the appointments instead of the directory (#776 closed it).
        // Registered, as every portal patient is: without a registration row
        // /me/patient/appointments answered 404 "Patient not found" here.
        Patient patientRecord = patientRow(patientA);
        registrationRepository.save(PatientHospitalRegistration.builder()
            .patient(patientRecord)
            .hospital(hospitalA)
            .mrn("MRN-A-" + next())
            .registrationDate(LocalDate.now())
            .active(true)
            .build());
        User doctorA = account("docA", "ROLE_DOCTOR", hospitalA);
        primaryCareRepository.save(PatientPrimaryCare.builder()
            .patient(patientRecord)
            .hospital(hospitalA)
            .assignment(assignmentRepository.findByUserId(doctorA.getId()).get(0))
            .startDate(LocalDate.now())
            .current(true)
            .build());
        String patient = hms(patientA, "ROLE_PATIENT");

        assertThat(status(get("/users"), patient, null)).isEqualTo(403);
        MvcResult careTeam = perform(get("/me/patient/care-team"), patient, null);
        assertThat(careTeam.getResponse().getStatus()).isEqualTo(200);
        // The chat send API addresses a USER id: the entry carries it.
        assertThat(objectMapper.readTree(careTeam.getResponse().getContentAsString())
            .at("/data/primaryCare/doctorUserId").asText()).isEqualTo(doctorA.getId().toString());
        MvcResult appointments = perform(get("/me/patient/appointments"), patient, null);
        assertThat(appointments.getResponse().getStatus())
            .as(appointments.getResponse().getContentAsString()).isEqualTo(200);
    }

    @Test
    @DisplayName("staff who are not administrators cannot edit or read another account")
    void staffCannotEditOthers() throws Exception {
        String doctor = hms(doctorB, "ROLE_DOCTOR");
        assertThat(status(put("/users/" + nurseA.getId()), doctor, Map.of("password", "Attacker-Chosen-1")))
            .isEqualTo(404);
        assertThat(status(get("/users/" + nurseA.getId()), doctor, null)).isEqualTo(404);
        // QA D55: a doctor is no longer a registrar, so the delete is refused at the door.
        assertThat(status(delete("/users/" + nurseA.getId()), doctor, null)).isEqualTo(403);
    }

    @Test
    @DisplayName("a hospital admin cannot edit a user at another hospital, nor any super-admin, nor restore one")
    void hospitalAdminStaysInTheirHospital() throws Exception {
        String admin = hms(adminA, "ROLE_HOSPITAL_ADMIN");
        String doctorHash = hashOf(doctorB);

        assertThat(status(put("/users/" + doctorB.getId()), admin, Map.of("password", "Attacker-Chosen-1")))
            .isEqualTo(404);
        assertThat(status(put("/users/" + superAdmin.getId()), admin, Map.of("password", "Attacker-Chosen-1")))
            .isEqualTo(404);
        assertThat(status(delete("/users/" + doctorB.getId()), admin, null)).isEqualTo(404);
        assertThat(status(patch("/users/" + doctorB.getId() + "/restore"), admin, null)).isEqualTo(404);

        assertThat(hashOf(doctorB)).isEqualTo(doctorHash);
        assertThat(userRepository.findById(doctorB.getId()).orElseThrow().isDeleted()).isFalse();
    }

    @Test
    @DisplayName("a hospital admin cannot rename their nurse to a case variant of the super-admin's username")
    void caseVariantRenameCannotLockOutTheSuperAdmin() throws Exception {
        String admin = hms(adminA, "ROLE_HOSPITAL_ADMIN");
        String variant = superAdmin.getUsername().toUpperCase(java.util.Locale.ROOT);

        MvcResult refused = perform(put("/users/" + nurseA.getId()), admin, Map.of("username", variant));

        assertThat(refused.getResponse().getStatus()).isEqualTo(400);
        assertThat(refused.getResponse().getContentAsString())
            .doesNotContainIgnoringCase(superAdmin.getUsername());
        assertThat(userRepository.findById(nurseA.getId()).orElseThrow().getUsername())
            .isEqualTo(nurseA.getUsername());
        // The super-admin's login lookup still resolves to exactly one row.
        assertThat(userRepository.findByUsernameIgnoreCase(variant)).map(User::getId).contains(superAdmin.getId());

        String email = superAdmin.getEmail().toUpperCase(java.util.Locale.ROOT);
        assertThat(status(put("/users/" + nurseA.getId()), admin, Map.of("email", email))).isEqualTo(400);
    }

    @Test
    @DisplayName("a hospital admin cannot reset a patient who is assigned here but registered at another hospital")
    void patientRegisteredElsewhereIsNotThisAdminsToReset() throws Exception {
        String admin = hms(adminA, "ROLE_HOSPITAL_ADMIN");
        Patient record = patientRow(patientA);
        registrationRepository.save(PatientHospitalRegistration.builder()
            .patient(record)
            .hospital(hospitalB)
            .mrn("MRN-B-" + next())
            .registrationDate(LocalDate.now())
            .active(false)
            .build());
        String hashBefore = hashOf(patientA);

        // QA D914: the admin reads this account (GET answers it), so the
        // refusal says why (403) instead of calling it missing.
        assertThat(status(put("/users/" + patientA.getId()), admin, Map.of("password", "Admin-Reset-Pass-1")))
            .isEqualTo(403);
        assertThat(hashOf(patientA)).isEqualTo(hashBefore);
    }

    @Test
    @DisplayName("a refused cross-account write answers 404 and leaves one FAILURE row: actor and target ids, no values")
    void refusedWriteIsAudited() throws Exception {
        auditEventLogRepository.deleteAllInBatch();
        String doctor = hms(doctorB, "ROLE_DOCTOR");
        String hashBefore = hashOf(nurseA);

        assertThat(status(put("/users/" + nurseA.getId()), doctor,
            Map.of("password", "Attacker-Chosen-1", "email", "attacker@evil.test"))).isEqualTo(404);

        List<AuditEventLog> failures = auditEventLogRepository.findAll().stream()
            .filter(row -> nurseA.getId().toString().equals(row.getResourceId()))
            .filter(row -> row.getStatus() == AuditStatus.FAILURE)
            .toList();
        assertThat(failures).hasSize(1);
        AuditEventLog row = failures.get(0);
        assertThat(row.getUser()).isNotNull();
        assertThat(row.getUser().getId()).isEqualTo(doctorB.getId());
        assertThat(String.valueOf(row.getDetails()) + row.getEventDescription() + row.getResourceName())
            .doesNotContain("Attacker").doesNotContain("evil").doesNotContain(nurseA.getUsername());
        assertThat(hashOf(nurseA)).isEqualTo(hashBefore);
    }

    // ------------------------------------------------ the legitimate callers

    @Test
    @DisplayName("a hospital admin edits an account at their own hospital")
    void hospitalAdminEditsOwnStaff() throws Exception {
        String admin = hms(adminA, "ROLE_HOSPITAL_ADMIN");

        assertThat(status(put("/users/" + nurseA.getId()), admin,
            Map.of("password", "Admin-Reset-Pass-1", "firstName", "Renamed"))).isEqualTo(200);

        User after = userRepository.findById(nurseA.getId()).orElseThrow();
        assertThat(passwordEncoder.matches("Admin-Reset-Pass-1", after.getPasswordHash())).isTrue();
        assertThat(after.getFirstName()).isEqualTo("Renamed");
        assertThat(status(get("/users/" + nurseA.getId()), admin, null)).isEqualTo(200);
    }

    @Test
    @DisplayName("the super-admin's user list: list, search, read, edit, delete and restore anyone")
    void superAdminUserList() throws Exception {
        String sa = hms(superAdmin, "ROLE_SUPER_ADMIN");

        assertThat(status(get("/users").param("onlyDeleted", "true"), sa, null)).isEqualTo(200);
        assertThat(status(userSearch("name", "doc"), sa, null)).isEqualTo(200);
        assertThat(status(get("/users/" + doctorB.getId()), sa, null)).isEqualTo(200);
        assertThat(status(put("/users/" + doctorB.getId()), sa, Map.of("password", "Sa-Reset-Pass-1")))
            .isEqualTo(200);
        assertThat(passwordEncoder.matches("Sa-Reset-Pass-1", hashOf(doctorB))).isTrue();
        assertThat(status(delete("/users/" + doctorB.getId()), sa, null)).isEqualTo(200);
        assertThat(status(patch("/users/" + doctorB.getId() + "/restore"), sa, null)).isEqualTo(204);
        assertThat(userRepository.findById(doctorB.getId()).orElseThrow().isDeleted()).isFalse();
    }

    @Test
    @DisplayName("QA D790: staff are refused the directory, the hospital admin lists it, and staff pick chat recipients")
    void staffAreRefusedTheDirectoryButPickChatRecipients() throws Exception {
        User pharmacistA = account("pharA", "ROLE_PHARMACIST", hospitalA);
        User labTechA = account("labA", "ROLE_LAB_TECHNICIAN", hospitalA);
        Map<String, String> staff = Map.of(
            "doctor", hms(doctorB, "ROLE_DOCTOR"),
            "receptionist", hms(receptionistA, "ROLE_RECEPTIONIST"),
            "nurse", hms(nurseA, "ROLE_NURSE"),
            "pharmacist", hms(pharmacistA, "ROLE_PHARMACIST"),
            "lab technician", hms(labTechA, "ROLE_LAB_TECHNICIAN"));
        for (Map.Entry<String, String> caller : staff.entrySet()) {
            assertThat(status(get("/users").param("size", "100"), caller.getValue(), null))
                .as(caller.getKey() + " GET /users").isEqualTo(403);
            assertThat(status(userSearch("name", "a"), caller.getValue(), null))
                .as(caller.getKey() + " POST /users/search").isEqualTo(403);
            assertThat(status(get("/users/chat-recipients"), caller.getValue(), null))
                .as(caller.getKey() + " GET /users/chat-recipients").isEqualTo(200);
        }
        String admin = hms(adminA, "ROLE_HOSPITAL_ADMIN");
        assertThat(status(get("/users").param("size", "500"), admin, null)).isEqualTo(200);
        assertThat(status(userSearch("name", "a"), admin, null)).isEqualTo(200);

        // The picker lists A's colleagues by id, name and role: never the patient,
        // never B's doctor, never a contact detail.
        MvcResult picker = perform(get("/users/chat-recipients"), hms(nurseA, "ROLE_NURSE"), null);
        var rows = objectMapper.readTree(picker.getResponse().getContentAsString());
        List<UUID> recipients = new ArrayList<>();
        rows.forEach(row -> {
            recipients.add(UUID.fromString(row.get("id").asText()));
            assertThat(row.has("email") || row.has("username")).isFalse();
        });
        assertThat(recipients)
            .contains(adminA.getId(), receptionistA.getId(), pharmacistA.getId(), labTechA.getId())
            .doesNotContain(patientA.getId(), doctorB.getId());
    }

    @Test
    @DisplayName("the profile page: a patient reads and edits their own contact fields, but not their password or status")
    void profileSelfEdit() throws Exception {
        String patient = hms(patientA, "ROLE_PATIENT");
        String hashBefore = hashOf(patientA);

        assertThat(status(get("/users/" + patientA.getId()), patient, null)).isEqualTo(200);
        // The form sends the email and username back unchanged; changing either has its own endpoint.
        assertThat(status(put("/users/" + patientA.getId()), patient, Map.of(
            "firstName", "Awa", "lastName", "Traore", "email", patientA.getEmail(),
            "phoneNumber", "+226710" + next(), "username", patientA.getUsername()))).isEqualTo(200);
        assertThat(userRepository.findById(patientA.getId()).orElseThrow().getFirstName()).isEqualTo("Awa");

        assertThat(status(put("/users/" + patientA.getId()), patient, Map.of("password", "Self-Set-Pass-1")))
            .isEqualTo(400);
        assertThat(status(put("/users/" + patientA.getId()), patient, Map.of("active", false))).isEqualTo(400);
        assertThat(hashOf(patientA)).isEqualTo(hashBefore);
        assertThat(userRepository.findById(patientA.getId()).orElseThrow().isActive()).isTrue();
    }

    @Test
    @DisplayName("patient-form's compensation: the receptionist discards the account its failed registration just made, and nothing else")
    void receptionistCompensationDelete() throws Exception {
        String receptionist = hms(receptionistA, "ROLE_RECEPTIONIST");

        // QA D1416: a receptionist without a patient record gets what an admin gets, and no account.
        String suffix = next();
        MvcResult refused = perform(post("/users/admin-register"), receptionist, Map.of(
            "username", "orphan" + suffix,
            "firstName", "Orphan",
            "lastName", "Account",
            "phoneNumber", "+226720" + suffix,
            "roleNames", List.of("PATIENT"),
            "hospitalId", hospitalA.getId().toString(),
            "forcePasswordChange", true));
        assertThat(refused.getResponse().getStatus()).isEqualTo(400);
        assertThat(objectMapper.readTree(refused.getResponse().getContentAsString())
            .get("fieldErrors").get("patient").asText()).isNotBlank();
        assertThat(userRepository.findByUsername("orphan" + suffix)).isEmpty();

        // An account left without its patient row, as older registrations did; the compensation deletes it.
        UUID orphanId = account("orphan" + suffix, "ROLE_PATIENT", hospitalA).getId();
        createdUsers.add(orphanId);

        assertThat(status(delete("/users/" + orphanId), receptionist, null)).isEqualTo(200);
        assertThat(userRepository.findById(orphanId).orElseThrow().isDeleted()).isTrue();

        // The same call against anyone else is refused as missing.
        Patient realPatient = patientRow(patientA);
        assertThat(status(delete("/users/" + patientA.getId()), receptionist, null)).isEqualTo(404);
        assertThat(status(delete("/users/" + nurseA.getId()), receptionist, null)).isEqualTo(404);
        assertThat(status(delete("/users/" + superAdmin.getId()), receptionist, null)).isEqualTo(404);
        assertThat(userRepository.findById(patientA.getId()).orElseThrow().isDeleted()).isFalse();
        assertThat(realPatient.getId()).isNotNull();
    }

    // ------------------------------------------------ who may grant what

    @Test
    @DisplayName("a nurse requesting SUPER_ADMIN gets 403, no account is created, and one FAILURE row names the roles only")
    void nurseCannotMintASuperAdmin() throws Exception {
        auditEventLogRepository.deleteAllInBatch();
        String nurse = hms(nurseA, "ROLE_NURSE");
        String suffix = next();
        String username = "minted" + suffix;

        MvcResult refused = perform(post("/users/admin-register"), nurse, Map.of(
            "username", username,
            "email", username + "@evil.test",
            "password", "Chosen-Pass-1",
            "firstName", "Mint",
            "lastName", "Admin",
            "phoneNumber", "+226760" + suffix,
            "roleNames", List.of("SUPER_ADMIN")));

        assertThat(refused.getResponse().getStatus()).isEqualTo(403);
        assertThat(userRepository.findByUsernameIgnoreCase(username)).isEmpty();
        List<AuditEventLog> failures = auditEventLogRepository.findAll().stream()
            .filter(row -> row.getStatus() == AuditStatus.FAILURE)
            .toList();
        assertThat(failures).hasSize(1);
        assertThat(failures.get(0).getUser().getId()).isEqualTo(nurseA.getId());
        assertThat(String.valueOf(failures.get(0).getDetails())).contains("SUPER_ADMIN")
            .doesNotContain(username).doesNotContain("Chosen").doesNotContain("evil");

        // Nor any other staff role, even at the nurse's own hospital.
        Map<String, Object> doctor = new java.util.HashMap<>(signup("docmint", "DOCTOR", hospitalA));
        doctor.put("licenseNumber", "LIC-" + next());
        assertThat(status(post("/users/admin-register"), nurse, doctor)).isEqualTo(403);
    }

    @Test
    @DisplayName("a hospital admin cannot grant HOSPITAL_ADMIN, nor any role at another hospital")
    void hospitalAdminCannotGrantAdminOrElsewhere() throws Exception {
        String admin = hms(adminA, "ROLE_HOSPITAL_ADMIN");

        assertThat(status(post("/users/admin-register"), admin, signup("peer", "HOSPITAL_ADMIN", hospitalA)))
            .isEqualTo(403);
        assertThat(status(post("/users/admin-register"), admin, signup("sa", "SUPER_ADMIN", hospitalA)))
            .isEqualTo(403);
        assertThat(status(post("/users/admin-register"), admin, signup("recB", "RECEPTIONIST", hospitalB)))
            .isEqualTo(403);

        // QA r81 D4260: a body naming a hospital the caller holds no role at is refused whatever
        // the role granted; a PATIENT registration used to be accepted and created at the caller's
        // own hospital instead. At the caller's hospital it is created there.
        assertThat(status(post("/users/admin-register"), admin, signup("patB", "PATIENT", hospitalB)))
            .isEqualTo(403);
        MvcResult patient = perform(post("/users/admin-register"), admin, signup("patA", "PATIENT", hospitalA));
        assertThat(patient.getResponse().getStatus()).isEqualTo(201);
        UUID patientId = idOf(patient);
        createdUsers.add(patientId);
        UUID recordId = UUID.fromString(objectMapper.readTree(
            patient.getResponse().getContentAsString()).get("patientId").asText());
        createdPatients.add(recordId);
        assertThat(assignmentRepository.findByUserId(patientId))
            .allSatisfy(a -> assertThat(a.getHospital().getId()).isEqualTo(hospitalA.getId()));
        // QA D626: the record exists with the account, at the same hospital.
        assertThat(patientRepository.findByUserId(patientId)).map(p -> p.getId()).contains(recordId);
        assertThat(registrationRepository.findByPatientId(recordId))
            .anySatisfy(r -> assertThat(r.getHospital().getId()).isEqualTo(hospitalA.getId()));
    }

    @Test
    @DisplayName("staff creation still works: a hospital admin at home, the super-admin anywhere")
    void staffCreationStillWorks() throws Exception {
        Map<String, Object> receptionist = new java.util.HashMap<>(signup("recnew", "RECEPTIONIST", hospitalA));
        receptionist.put("jobTitle", "RECEPTIONIST");
        MvcResult byAdmin = perform(post("/users/admin-register"), hms(adminA, "ROLE_HOSPITAL_ADMIN"), receptionist);
        assertThat(byAdmin.getResponse().getStatus()).isEqualTo(201);
        createdUsers.add(idOf(byAdmin));

        Map<String, Object> doctor = new java.util.HashMap<>(signup("docnew", "DOCTOR", hospitalB));
        doctor.put("licenseNumber", "LIC-" + next());
        doctor.put("jobTitle", "DOCTOR");
        MvcResult bySuperAdmin = perform(post("/users/admin-register"), hms(superAdmin, "ROLE_SUPER_ADMIN"), doctor);
        assertThat(bySuperAdmin.getResponse().getStatus()).isEqualTo(201);
        createdUsers.add(idOf(bySuperAdmin));
    }

    @Test
    @DisplayName("a hospital admin cannot take over a peer admin at the same hospital")
    void hospitalAdminCannotTakeOverPeer() throws Exception {
        User peer = account("hadmA2", "ROLE_HOSPITAL_ADMIN", hospitalA);
        String hashBefore = hashOf(peer);

        // QA D914: a peer the admin can read is refused in words (403), not as missing.
        assertThat(status(put("/users/" + peer.getId()), hms(adminA, "ROLE_HOSPITAL_ADMIN"),
            Map.of("password", "Takeover-Pass-1"))).isEqualTo(403);
        assertThat(hashOf(peer)).isEqualTo(hashBefore);
        assertThat(status(put("/users/" + peer.getId()), hms(superAdmin, "ROLE_SUPER_ADMIN"),
            Map.of("firstName", "Renamed"))).isEqualTo(200);
    }

    @Test
    @DisplayName("QA D55: a surgeon cannot open a patient registration POST /patients would refuse")
    void surgeonCompensation() throws Exception {
        User surgeon = account("surA", "ROLE_SURGEON", hospitalA);
        String token = hms(surgeon, "ROLE_SURGEON");

        MvcResult registered = perform(post("/users/admin-register"), token, signup("orphan", "PATIENT", hospitalA));
        assertThat(registered.getResponse().getStatus()).isEqualTo(403);
    }

    // ------------------------------------------------- the directory's scope

    @Test
    @DisplayName("A's administrator lists and searches only accounts assigned at A, with correct paging totals")
    void directoryIsScopedToTheCallersHospitals() throws Exception {
        // Assigned at A but not yet verified (inactive, as every admin-registered
        // account starts): staff-list's picker must still offer it.
        User pendingA = account("pendA", "ROLE_NURSE", hospitalA);
        deactivateAssignments(pendingA);
        // Assigned at A and at B: one row, not two.
        User dualAB = account("dual", "ROLE_DOCTOR", hospitalA);
        assignAlso(dualAB, "ROLE_DOCTOR", hospitalB);
        // QA r112 R112-05: A's patient is assigned at A but is never listed to its administrator.
        List<UUID> atA = List.of(adminA.getId(), receptionistA.getId(), nurseA.getId(),
            pendingA.getId(), dualAB.getId());

        // QA D790: a nurse no longer reads the directory at all (D430 kept her to colleagues).
        String nurse = hms(nurseA, "ROLE_NURSE");
        assertThat(status(get("/users").param("size", "100"), nurse, null)).isEqualTo(403);
        assertThat(status(userSearch("email", "users-gate.test"), nurse, null)).isEqualTo(403);

        String admin = hms(adminA, "ROLE_HOSPITAL_ADMIN");
        var all = page(get("/users").param("size", "100"), admin);
        assertThat(ids(all)).containsExactlyInAnyOrderElementsOf(atA).doesNotContain(patientA.getId());
        assertThat(total(all)).isEqualTo(atA.size());

        // Paging: one row per page, the total still counts the whole scope.
        var first = page(get("/users").param("size", "1").param("page", "0"), admin);
        assertThat(List.of((long) ids(first).size(), total(first)))
            .containsExactly(1L, (long) atA.size());
        var last = page(get("/users").param("size", "4").param("page", "1"), admin);
        assertThat(ids(last)).hasSize(atA.size() - 4);

        // Search: B's doctor is not found by name, email or role; A's accounts are.
        assertThat(List.of(
                total(page(userSearch("name", doctorB.getUsername()), admin)),
                total(page(userSearch("email", doctorB.getEmail()), admin)),
                total(page(userSearch("name", superAdmin.getUsername()), admin))))
            .containsOnly(0L);
        var doctors = page(userSearch("role", "ROLE_DOCTOR").param("size", "1"), admin);
        assertThat(List.<Object>of(total(doctors), ids(doctors)))
            .containsExactly(1L, List.of(dualAB.getId()));
        var byDomain = page(userSearch("email", "users-gate.test").param("size", "2"), admin);
        assertThat(total(byDomain)).isEqualTo(atA.size());
        assertThat(ids(byDomain)).hasSize(2);

        // And B's administrator sees B only: itself, B's doctor and the account assigned at both.
        User adminB = account("hadmB", "ROLE_HOSPITAL_ADMIN", hospitalB);
        var fromB = page(get("/users").param("size", "100"), hms(adminB, "ROLE_HOSPITAL_ADMIN"));
        assertThat(ids(fromB)).containsExactlyInAnyOrder(adminB.getId(), doctorB.getId(), dualAB.getId());
        assertThat(total(fromB)).isEqualTo(3);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/users", "/users/search"})
    @DisplayName("QA D919: every deleted-directory entrypoint keeps role and flag semantics")
    void deletedViewStaysSuperAdminOnly(String endpoint) throws Exception {
        String sa = hms(superAdmin, "ROLE_SUPER_ADMIN");
        String admin = hms(adminA, "ROLE_HOSPITAL_ADMIN");
        assertThat(status(delete("/users/" + nurseA.getId()), sa, null)).isEqualTo(200);
        assertThat(status(delete("/users/" + doctorB.getId()), sa, null)).isEqualTo(200);
        for (boolean includeDeleted : List.of(false, true)) {
            var hidden = page(directory(endpoint).param("onlyDeleted", "true")
                .param("includeDeleted", Boolean.toString(includeDeleted)).param("size", "100"), admin);
            assertThat(ids(hidden)).isEmpty();
            assertThat(total(hidden)).isZero();
            var deleted = page(directory(endpoint).param("onlyDeleted", "true")
                .param("includeDeleted", Boolean.toString(includeDeleted)).param("size", "100"), sa);
            assertThat(ids(deleted)).contains(nurseA.getId(), doctorB.getId());
            deleted.get("content").forEach(row -> assertThat(row.path("deleted").asBoolean()).isTrue());
        }
        var live = page(directory(endpoint).param("includeDeleted", "true").param("size", "100"), admin);
        assertThat(ids(live)).doesNotContain(nurseA.getId(), doctorB.getId());
        live.get("content").forEach(row -> assertThat(row.path("deleted").asBoolean()).isFalse());

        assertThat(status(patch("/users/" + nurseA.getId() + "/restore"), sa, null)).isEqualTo(204);
        assertThat(userRepository.findById(nurseA.getId()).orElseThrow().isDeleted()).isFalse();
        var afterRestore = page(directory(endpoint).param("onlyDeleted", "true").param("includeDeleted", "true")
            .param("size", "100"), sa);
        assertThat(ids(afterRestore)).doesNotContain(nurseA.getId()).contains(doctorB.getId());
    }

    @Test
    void everyOnlyDeletedMvcMappingIsIncludedInTheRoleMatrix() {
        var actual = handlerMappings.stream().flatMap(mapping -> mapping.getHandlerMethods().entrySet().stream())
            .filter(entry -> entry.getValue().getBeanType() == com.example.hms.controller.UserController.class)
            .filter(entry -> java.util.Arrays.stream(entry.getValue().getMethod().getParameters())
                .anyMatch(parameter -> parameter.getName().equals("onlyDeleted")))
            .flatMap(entry -> entry.getKey().getPatternValues().stream()).collect(java.util.stream.Collectors.toSet());
        assertThat(actual).containsExactlyInAnyOrder("/users", "/users/search");
    }

    @Test
    @DisplayName("QA D926: through the real filter chain, the desk and the hospital admin correct a chart's demographics (PATCH /patients/{id})")
    void theDeskCorrectsDemographicsThroughTheRealChain() throws Exception {
        Patient patientRecord = patientRow(patientA);
        registrationRepository.save(PatientHospitalRegistration.builder()
            .patient(patientRecord).hospital(hospitalA).mrn("MRN-A-" + next())
            .registrationDate(LocalDate.now()).active(true).build());

        assertThat(status(patch("/patients/" + patientRecord.getId()), hms(receptionistA, "ROLE_RECEPTIONIST"),
            Map.of("city", "Koudougou", "addressLine1", "Secteur 22"))).isEqualTo(200);
        assertThat(status(patch("/patients/" + patientRecord.getId()), hms(adminA, "ROLE_HOSPITAL_ADMIN"),
            Map.of("emergencyContactName", "Mariam Ouattara", "emergencyContactRelationship", "Mère")))
            .isEqualTo(200);

        Patient stored = patientRepository.findByIdUnscoped(patientRecord.getId()).orElseThrow();
        assertThat(stored.getCity()).isEqualTo("Koudougou");
        assertThat(stored.getEmergencyContactRelationship()).isEqualTo("Mère");
    }

    @Test
    @DisplayName("QA D920: a hospital admin's GET, PUT and DELETE of a deleted account of their hospital all answer 404")
    void aDeletedAccountIsMissingForAHospitalAdmin() throws Exception {
        String sa = hms(superAdmin, "ROLE_SUPER_ADMIN");
        String admin = hms(adminA, "ROLE_HOSPITAL_ADMIN");
        assertThat(status(delete("/users/" + nurseA.getId()), sa, null)).isEqualTo(200);

        assertThat(status(get("/users/" + nurseA.getId()), admin, null)).isEqualTo(404);
        assertThat(status(put("/users/" + nurseA.getId()), admin, Map.of("firstName", "Renamed"))).isEqualTo(404);
        assertThat(status(delete("/users/" + nurseA.getId()), admin, null)).isEqualTo(404);

        // A deleted identity at another hospital and a never-existing UUID must
        // be indistinguishable from the deleted local identity, including prose.
        assertThat(status(delete("/users/" + doctorB.getId()), sa, null)).isEqualTo(200);
        String expected = null;
        for (UUID target : List.of(nurseA.getId(), doctorB.getId(), UUID.randomUUID())) {
            for (var method : List.of(org.springframework.http.HttpMethod.GET, org.springframework.http.HttpMethod.PUT,
                    org.springframework.http.HttpMethod.DELETE)) {
                var operation = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request(method, "/users/" + target);
                MvcResult refusal = perform(operation.header(HttpHeaders.ACCEPT_LANGUAGE, "en"), admin,
                    method.equals(org.springframework.http.HttpMethod.PUT) ? Map.of("firstName", "Renamed") : null);
                assertThat(refusal.getResponse().getStatus()).isEqualTo(404);
                String prose = message(refusal).replace(target.toString(), "<id>");
                if (expected == null) expected = prose;
                else assertThat(prose).isEqualTo(expected);
            }
        }

        // The super-admin still gets the actionable answers.
        assertThat(status(put("/users/" + nurseA.getId()), sa, Map.of("firstName", "Renamed"))).isEqualTo(400);
        assertThat(status(delete("/users/" + nurseA.getId()), sa, null)).isEqualTo(409);
        assertThat(userRepository.findById(nurseA.getId()).orElseThrow().getFirstName()).isNotEqualTo("Renamed");
    }

    @Test
    @DisplayName("the super-admin's directory is every account, on list and search")
    void superAdminSeesEveryAccount() throws Exception {
        String sa = hms(superAdmin, "ROLE_SUPER_ADMIN");
        var byDomain = page(userSearch("email", "users-gate.test").param("size", "100"), sa);
        assertThat(ids(byDomain)).contains(superAdmin.getId(), adminA.getId(), receptionistA.getId(),
            nurseA.getId(), doctorB.getId(), patientA.getId());
        assertThat(ids(page(userSearch("name", doctorB.getUsername()), sa)))
            .containsExactly(doctorB.getId());
    }

    // ------------------------------------------------- self email change

    @Test
    @DisplayName("an account holder cannot change their own email on PUT; an administrator of the account still can")
    void selfEmailChangeIsRefusedAdminChangeIsNot() throws Exception {
        String patient = hms(patientA, "ROLE_PATIENT");
        String original = patientA.getEmail();
        String wanted = "awa" + next() + "@self.test";

        MvcResult self = perform(put("/users/" + patientA.getId()).header(HttpHeaders.ACCEPT_LANGUAGE, "en"),
            patient, Map.of("email", wanted));
        assertThat(self.getResponse().getStatus()).isEqualTo(400);
        assertThat(message(self)).isEqualTo(com.example.hms.utility.MessageUtil.resolve("user.update.self.email"));
        assertThat(emailOf(patientA)).isEqualTo(original);

        // A hospital admin of the account: unchanged by this PR.
        String nurseWanted = "nurse" + next() + "@admin.test";
        assertThat(status(put("/users/" + nurseA.getId()), hms(adminA, "ROLE_HOSPITAL_ADMIN"),
            Map.of("email", nurseWanted))).isEqualTo(200);
        assertThat(emailOf(nurseA)).isEqualTo(nurseWanted);
    }

    @Test
    @DisplayName("a scoped role search does not reveal a role held at another hospital")
    void scopedRoleSearchStaysInTheCallersHospitals() throws Exception {
        // X: a receptionist at A who is also HOSPITAL_ADMIN at B.
        User x = account("recAB", "ROLE_RECEPTIONIST", hospitalA);
        assignAlso(x, "ROLE_HOSPITAL_ADMIN", hospitalB);
        // QA D790: the directory is the administrators', so A's administrator asks.
        String adminOfA = hms(adminA, "ROLE_HOSPITAL_ADMIN");

        for (String role : new String[] {"ROLE_HOSPITAL_ADMIN", "HOSPITAL_ADMIN"}) {
            var admins = page(userSearch("role", role).param("size", "100"), adminOfA);
            assertThat(ids(admins)).as(role).containsExactly(adminA.getId());
            assertThat(total(admins)).as(role).isEqualTo(1);
        }
        assertThat(ids(page(userSearch("role", "ROLE_RECEPTIONIST").param("size", "100"), adminOfA)))
            .containsExactlyInAnyOrder(receptionistA.getId(), x.getId());
        // The super-admin, unscoped, sees X's admin role at B.
        assertThat(ids(page(userSearch("role", "ROLE_HOSPITAL_ADMIN").param("size", "500"),
            hms(superAdmin, "ROLE_SUPER_ADMIN")))).contains(x.getId(), adminA.getId());
    }

    @Test
    @DisplayName("a scoped role search finds an admin-registered nurse still waiting for her code, as the list does")
    void scopedRoleSearchFindsAPendingAccount() throws Exception {
        User pendingNurse = account("pendN", "ROLE_NURSE", hospitalA);
        deactivateAssignments(pendingNurse);
        // QA D790: the directory is the administrators', so A's administrator asks.
        String adminOfA = hms(adminA, "ROLE_HOSPITAL_ADMIN");

        assertThat(ids(page(get("/users").param("size", "100"), adminOfA))).contains(pendingNurse.getId());
        var nurses = page(userSearch("role", "ROLE_NURSE").param("size", "100"), adminOfA);
        assertThat(ids(nurses)).containsExactlyInAnyOrder(nurseA.getId(), pendingNurse.getId());
        assertThat(total(nurses)).isEqualTo(2);
        // A nurse assigned only at B, pending or not, stays out.
        User pendingAtB = account("pendB", "ROLE_NURSE", hospitalB);
        deactivateAssignments(pendingAtB);
        assertThat(ids(page(userSearch("role", "NURSE").param("size", "100"), adminOfA)))
            .doesNotContain(pendingAtB.getId());
    }

    // ------------------------------------------- the organisation admin
    // Platform admin rules 2026-11-20, rules 1a to 1c, through the real filter
    // chain. Hospitals A and B share the test's organisation; hospital C is
    // another organisation's. The caller is an ADMIN assigned at A.

    private Organization otherOrganisation;
    private Hospital hospitalC;

    /** An organisation admin of the test's organisation (assigned at A), with hospital C created in another one. */
    private String organisationAdmin() {
        otherOrganisation = organizationRepository.save(Organization.builder()
            .name("Other Network " + next()).code("OTN" + next())
            .type(OrganizationType.HOSPITAL_CHAIN).active(true).build());
        String id = next();
        hospitalC = hospitalRepository.save(Hospital.builder()
            .name("Other Gate C " + id).code("OG" + id).city("Ouagadougou").country("Burkina Faso")
            .address("2 Main St").phoneNumber("+226557" + id).email("other-gate" + id + "@hospital.test")
            .organization(otherOrganisation).build());
        organisationAdminAccount = account("orgadm", "ROLE_ADMIN", hospitalA);
        return hms(organisationAdminAccount, "ROLE_ADMIN");
    }

    private User organisationAdminAccount;

    private Map<String, Object> grantOf(User holder, Hospital hospital) {
        return Map.of(
            "userId", holder.getId().toString(),
            "roleId", ensureRole("ROLE_NURSE").getId().toString(),
            "hospitalId", hospital.getId().toString());
    }

    private UUID rowOf(User holder) {
        return assignmentRepository.findByUserId(holder.getId()).get(0).getId();
    }

    @Test
    @DisplayName("rule 1a: an organisation admin registers staff at a sister hospital; never elsewhere, an admin role or a patient")
    void organisationAdminRegistersStaffAcrossItsOrganisation() throws Exception {
        String token = organisationAdmin();

        Map<String, Object> receptionist = new java.util.HashMap<>(signup("orgrec", "RECEPTIONIST", hospitalB));
        receptionist.put("jobTitle", "RECEPTIONIST");
        MvcResult created = perform(post("/users/admin-register"), token, receptionist);
        assertThat(created.getResponse().getStatus()).as(created.getResponse().getContentAsString()).isEqualTo(201);
        UUID createdId = idOf(created);
        createdUsers.add(createdId);
        assertThat(assignmentRepository.findByUserId(createdId)).isNotEmpty()
            .allSatisfy(a -> assertThat(a.getHospital().getId()).isEqualTo(hospitalB.getId()));

        assertThat(status(post("/users/admin-register"), token, signup("orgc", "RECEPTIONIST", hospitalC)))
            .as("another organisation's hospital").isEqualTo(403);
        for (String adminRole : List.of("HOSPITAL_ADMIN", "ADMIN", "SUPER_ADMIN")) {
            assertThat(status(post("/users/admin-register"), token, signup("orgad", adminRole, hospitalA)))
                .as(adminRole).isEqualTo(403);
        }
        assertThat(status(post("/users/admin-register"), token, signup("orgpat", "PATIENT", hospitalA)))
            .as("a patient").isEqualTo(403);
        // The role list of its register form; and no account is its to edit or delete.
        assertThat(status(get("/roles"), token, null)).isEqualTo(200);
        assertThat(status(put("/users/" + nurseA.getId()), token, Map.of("firstName", "X"))).isEqualTo(404);
        assertThat(status(delete("/users/" + nurseA.getId()), token, null)).isEqualTo(403);
    }

    @Test
    @DisplayName("rules 1a and 1b: it lists and works the staff assignments of its organisation; no patient row, no other organisation's, no edit or delete")
    void organisationAdminWorksStaffAssignmentsOfItsOrganisation() throws Exception {
        String token = organisationAdmin();
        User nurseC = account("nurC", "ROLE_NURSE", hospitalC);

        tools.jackson.databind.JsonNode listed = page(get("/assignments").param("size", "200"), token);
        List<String> hospitals = new ArrayList<>();
        List<String> roles = new ArrayList<>();
        List<String> holders = new ArrayList<>();
        listed.get("content").forEach(row -> {
            hospitals.add(row.get("hospitalId").asText());
            roles.add(row.get("roleCode").asText());
            holders.add(row.get("userId").asText());
        });
        assertThat(hospitals).isNotEmpty()
            .allMatch(h -> h.equals(hospitalA.getId().toString()) || h.equals(hospitalB.getId().toString()));
        assertThat(holders).contains(doctorB.getId().toString(), nurseA.getId().toString())
            .doesNotContain(patientA.getId().toString(), nurseC.getId().toString());
        assertThat(roles).doesNotContain("ROLE_PATIENT");
        // A hospital of another organisation named as the filter is refused before the handler runs.
        assertThat(status(get("/assignments").param("hospitalId", hospitalC.getId().toString()), token, null))
            .isEqualTo(403);

        // One row at a time. A patient's row, or one at C, answers as a missing id.
        UUID doctorRow = rowOf(doctorB);
        assertThat(status(get("/assignments/" + doctorRow), token, null)).isEqualTo(200);
        assertThat(status(get("/assignments/" + rowOf(patientA)), token, null)).isEqualTo(404);
        assertThat(status(get("/assignments/" + rowOf(nurseC)), token, null)).isEqualTo(404);
        assertThat(status(patch("/assignments/" + rowOf(nurseC) + "/deactivate"), token, null)).isEqualTo(404);
        // No edit, no hard delete, no multi-hospital grant, no import: those handlers keep their own roles.
        assertThat(status(put("/assignments/" + doctorRow), token, grantOf(doctorB, hospitalB))).isEqualTo(403);
        assertThat(status(delete("/assignments/" + doctorRow), token, null)).isEqualTo(403);
        assertThat(status(delete("/assignments/user/" + doctorB.getId()), token, null)).isEqualTo(403);
        assertThat(status(post("/assignments/multi-scope"), token, Map.of(
            "userId", nurseA.getId().toString(), "roleId", ensureRole("ROLE_NURSE").getId().toString(),
            "hospitalIds", List.of(hospitalB.getId().toString())))).isEqualTo(403);
        assertThat(status(post("/assignments/bulk-import"), token, Map.of("csvContent", "user,role,hospital")))
            .isEqualTo(403);
        // The switch-off, and a new assignment for an existing account at B (never at C).
        assertThat(status(patch("/assignments/" + doctorRow + "/deactivate"), token, null)).isEqualTo(204);
        assertThat(assignmentRepository.findById(doctorRow).orElseThrow().getActive()).isFalse();
        MvcResult granted = perform(post("/assignments"), token, grantOf(nurseA, hospitalB));
        assertThat(granted.getResponse().getStatus()).as(granted.getResponse().getContentAsString()).isEqualTo(200);
        assertThat(assignmentRepository.findByUserId(nurseA.getId()))
            .anySatisfy(a -> assertThat(a.getHospital().getId()).isEqualTo(hospitalB.getId()));
        assertThat(status(post("/assignments"), token, grantOf(nurseA, hospitalC))).isEqualTo(403);

        // Review of #1246, item 4: the grant at B is filed at B, where B's own administrator reads it.
        String grantedId = objectMapper.readTree(granted.getResponse().getContentAsString()).get("id").asText();
        User adminB = account("hadmB", "ROLE_HOSPITAL_ADMIN", hospitalB);
        MvcResult trail = readOnly(get("/audit-logs").param("size", "200"), hms(adminB, "ROLE_HOSPITAL_ADMIN"));
        assertThat(trail.getResponse().getStatus()).as(trail.getResponse().getContentAsString()).isEqualTo(200);
        tools.jackson.databind.JsonNode trailOfB = objectMapper.readTree(trail.getResponse().getContentAsString());
        List<String> grantsFiledAtB = new ArrayList<>();
        trailOfB.get("content").forEach(row -> {
            if ("ROLE_ASSIGNED".equals(row.get("eventType").asText())) {
                grantsFiledAtB.add(row.get("resourceId").asText());
            }
        });
        assertThat(grantsFiledAtB).contains(grantedId);
    }

    @Test
    @DisplayName("review of #1246: an organisation admin names an existing account only among its organisation's staff")
    void organisationAdminNamesOnlyItsOrganisationsStaff() throws Exception {
        String token = organisationAdmin();
        User nurseC = account("nurC", "ROLE_NURSE", hospitalC);
        String nurseRole = ensureRole("ROLE_NURSE").getId().toString();
        String atB = hospitalB.getId().toString();

        // A patient found by phone number, and another organisation's nurse found by e-mail or by id:
        // each answers exactly as a number nobody has. Nothing is created, nothing is confirmed.
        MvcResult aPatient = perform(post("/assignments"), token, Map.of(
            "userIdentifier", userRepository.findById(patientA.getId()).orElseThrow().getPhoneNumber(),
            "roleId", nurseRole, "hospitalId", atB));
        MvcResult nobody = perform(post("/assignments"), token, Map.of(
            "userIdentifier", "+22679999999", "roleId", nurseRole, "hospitalId", atB));
        assertThat(aPatient.getResponse().getStatus()).isEqualTo(404);
        assertThat(nobody.getResponse().getStatus()).isEqualTo(404);
        assertThat(message(aPatient).replaceAll("\\+?\\d{6,}", "<n>"))
            .isEqualTo(message(nobody).replaceAll("\\+?\\d{6,}", "<n>"));
        assertThat(status(post("/assignments"), token, Map.of(
            "userIdentifier", emailOf(nurseC), "roleId", nurseRole, "hospitalId", atB))).isEqualTo(404);
        assertThat(status(post("/assignments"), token, grantOf(nurseC, hospitalB))).isEqualTo(404);
        assertThat(assignmentRepository.findByUserId(patientA.getId())).hasSize(1);
        assertThat(assignmentRepository.findByUserId(nurseC.getId())).hasSize(1);

        // Its organisation's staff, by e-mail: granted.
        assertThat(status(post("/assignments"), token, Map.of(
            "userIdentifier", emailOf(nurseA), "roleId", nurseRole, "hospitalId", atB))).isEqualTo(200);
        // A hospital admin at its own hospital is not held to this: it names a patient's account as before.
        assertThat(status(post("/assignments"), hms(adminA, "ROLE_HOSPITAL_ADMIN"), Map.of(
            "userIdentifier", emailOf(patientA), "roleId", ensureRole("ROLE_RECEPTIONIST").getId().toString(),
            "hospitalId", hospitalA.getId().toString()))).isEqualTo(200);
    }

    /** QA D4020: a pending staff row at {@code hospital} that its holder never accepted. */
    private UserRoleHospitalAssignment pendingRow(User holder, String roleCode, Hospital hospital) {
        return assignmentRepository.save(UserRoleHospitalAssignment.builder()
            .assignmentCode("UG-" + next())
            .description(roleCode)
            .user(holder)
            .hospital(hospital)
            .role(ensureRole(roleCode))
            .startDate(LocalDate.now())
            .assignedAt(LocalDateTime.now())
            .active(false)
            .build());
    }

    private List<UUID> termSearch(String token, String term) throws Exception {
        MvcResult result = perform(post("/assignments/term-search")
            .param("size", "200").param("hospitalId", hospitalB.getId().toString()), token, Map.of("search", term));
        assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString()).isEqualTo(200);
        return ids(objectMapper.readTree(result.getResponse().getContentAsString()));
    }

    @Test
    @DisplayName("QA D4020: a pending invitation to another hospital's account gives no reach, and is never found by who holds it")
    void aStrayPendingInvitationOpensNothing() throws Exception {
        User adminB = account("hadmB", "ROLE_HOSPITAL_ADMIN", hospitalB);
        String token = hms(adminB, "ROLE_HOSPITAL_ADMIN");
        UserRoleHospitalAssignment stray = pendingRow(nurseA, "ROLE_RECEPTIONIST", hospitalB);

        // It does not make A's nurse B's to name: another role for them is refused like an unknown account.
        assertThat(status(post("/assignments"), token, grantOf(nurseA, hospitalB))).isEqualTo(404);
        assertThat(status(post("/assignments"), token, Map.of(
            "userIdentifier", emailOf(nurseA), "roleId", ensureRole("ROLE_NURSE").getId().toString(),
            "hospitalId", hospitalB.getId().toString()))).isEqualTo(404);
        assertThat(assignmentRepository.findByUserId(nurseA.getId())).hasSize(2);

        // The search never finds it by the holder's e-mail, username or name...
        User storedNurse = userRepository.findById(nurseA.getId()).orElseThrow();
        assertThat(termSearch(token, storedNurse.getEmail())).doesNotContain(stray.getId());
        assertThat(termSearch(token, storedNurse.getUsername())).doesNotContain(stray.getId());
        assertThat(termSearch(token, storedNurse.getLastName())).doesNotContain(stray.getId());
        // ...only by what the row itself says, and then without the holder's name or e-mail.
        MvcResult byCode = perform(post("/assignments/term-search")
            .param("size", "200").param("hospitalId", hospitalB.getId().toString()), token,
            Map.of("search", stray.getAssignmentCode()));
        tools.jackson.databind.JsonNode rows = objectMapper.readTree(byCode.getResponse().getContentAsString());
        assertThat(ids(rows)).containsExactly(stray.getId());
        assertThat(byCode.getResponse().getContentAsString())
            .doesNotContain(storedNurse.getEmail(), storedNurse.getUsername());

        // B's own staff is still found by e-mail.
        assertThat(termSearch(token, emailOf(doctorB))).contains(rowOf(doctorB));
    }

    /** A clinician's staff record with a licence number, at the hospital of their one assignment. */
    private String licensed(User clinician, Hospital hospital) {
        String licence = "LIC-UG-" + next();
        staffRepository.save(com.example.hms.model.Staff.builder()
            .user(clinician).hospital(hospital)
            .assignment(assignmentRepository.findByUserId(clinician.getId()).get(0))
            .jobTitle(com.example.hms.enums.JobTitle.DOCTOR)
            .employmentType(com.example.hms.enums.EmploymentType.FULL_TIME)
            .licenseNumber(licence).name("Dr " + clinician.getFirstName()).active(true).build());
        return licence;
    }

    /** "A new doctor" at this hospital, with fresh identifiers and someone's licence number. */
    private Map<String, Object> newDoctorWithLicence(String licence, Hospital hospital) {
        Map<String, Object> request = new java.util.HashMap<>(signup("newdoc", "DOCTOR", hospital));
        request.put("licenseNumber", licence);
        request.put("jobTitle", "DOCTOR");
        request.put("forcePasswordChange", true);
        return request;
    }

    private void assertNothingOf(User account, MvcResult answer) throws Exception {
        User stored = userRepository.findById(account.getId()).orElseThrow();
        assertThat(answer.getResponse().getContentAsString())
            .doesNotContain(stored.getUsername(), stored.getEmail(), stored.getPhoneNumber());
    }

    @Test
    @DisplayName("review round 2 of #1246: a licence number never hands an organisation admin another organisation's clinician")
    void organisationAdminCannotReachAnotherOrganisationsClinicianByLicence() throws Exception {
        String token = organisationAdmin();
        User doctorC = account("docC", "ROLE_DOCTOR", hospitalC);
        String licenceOfC = licensed(doctorC, hospitalC);

        MvcResult refused = perform(post("/users/admin-register"), token, newDoctorWithLicence(licenceOfC, hospitalB));

        // The answer any registrar gets for a number already in use, on its field, with nothing of the account.
        assertThat(refused.getResponse().getStatus()).as(refused.getResponse().getContentAsString())
            .isBetween(400, 409);
        assertThat(refused.getResponse().getContentAsString()).contains("licenseNumber");
        assertNothingOf(doctorC, refused);
        User untouched = userRepository.findById(doctorC.getId()).orElseThrow();
        assertThat(untouched.isForcePasswordChange()).isFalse();
        assertThat(assignmentRepository.findByUserId(doctorC.getId())).hasSize(1)
            .allSatisfy(a -> assertThat(a.getHospital().getId()).isEqualTo(hospitalC.getId()));

        // Soft-deleted: the same refusal, and it stays deleted. A registration is no way to restore it.
        untouched.setDeleted(true);
        userRepository.save(untouched);
        MvcResult stillRefused =
            perform(post("/users/admin-register"), token, newDoctorWithLicence(licenceOfC, hospitalB));
        assertThat(stillRefused.getResponse().getStatus()).isBetween(400, 409);
        assertNothingOf(doctorC, stillRefused);
        assertThat(userRepository.findById(doctorC.getId()).orElseThrow().isDeleted()).isTrue();
        // ...nor for a hospital admin, who does not administer that account either.
        MvcResult byHospitalAdmin = perform(post("/users/admin-register"), hms(adminA, "ROLE_HOSPITAL_ADMIN"),
            newDoctorWithLicence(licenceOfC, hospitalA));
        assertThat(byHospitalAdmin.getResponse().getStatus()).isBetween(400, 409);
        assertNothingOf(doctorC, byHospitalAdmin);
        assertThat(userRepository.findById(doctorC.getId()).orElseThrow().isDeleted()).isTrue();
    }

    @Test
    @DisplayName("review round 2 of #1246: attaching a colleague by licence never echoes their contact details nor forces their password")
    void attachingByLicenceEchoesNoContactDetails() throws Exception {
        String token = organisationAdmin();
        String licenceOfB = licensed(doctorB, hospitalB);
        User doctorC = account("docC", "ROLE_DOCTOR", hospitalC);
        String licenceOfC = licensed(doctorC, hospitalC);

        // The organisation admin, its own organisation's doctor: whatever the outcome, no contact detail.
        MvcResult ownStaff = perform(post("/users/admin-register"), token, newDoctorWithLicence(licenceOfB, hospitalA));
        assertNothingOf(doctorB, ownStaff);
        assertThat(userRepository.findById(doctorB.getId()).orElseThrow().isForcePasswordChange()).isFalse();

        // A hospital admin, a live clinician of another hospital (and another organisation).
        MvcResult elsewhere = perform(post("/users/admin-register"), hms(adminA, "ROLE_HOSPITAL_ADMIN"),
            newDoctorWithLicence(licenceOfC, hospitalA));
        assertNothingOf(doctorC, elsewhere);
        assertThat(userRepository.findById(doctorC.getId()).orElseThrow().isForcePasswordChange()).isFalse();
    }

    @Test
    @DisplayName("review of #1246 (rule 1b): an organisation admin reads no patient, front-desk, audit or clinical data")
    void organisationAdminReadsNoPatientOrClinicalData() throws Exception {
        String token = organisationAdmin();

        // The patient picker's search is a POST (its identifiers travel in the body).
        assertThat(status(post("/patients/search"), token, java.util.Map.of("name", "a"))).isEqualTo(403);
        for (String path : List.of("/patients", "/audit-logs", "/patient-tracker",
            "/dashboard/hospital-admin/summary", "/dashboard/lab-ops/summary", "/reception/queue",
            "/imaging/orders")) {
            assertThat(readOnly(get(path), token).getResponse().getStatus()).as(path).isEqualTo(403);
        }
        // The hospital's own administrator keeps its reads at its own hospital.
        String hospitalAdmin = hms(adminA, "ROLE_HOSPITAL_ADMIN");
        assertThat(readOnly(get("/patients"), hospitalAdmin).getResponse().getStatus()).isEqualTo(200);
        assertThat(readOnly(get("/audit-logs"), hospitalAdmin).getResponse().getStatus()).isEqualTo(200);
    }

    /** A GET as a browser sends it: the bearer token and no CSRF parameter (some reads refuse an unknown one). */
    private MvcResult readOnly(MockHttpServletRequestBuilder request, String bearer) throws Exception {
        return mockMvc.perform(request.header(HttpHeaders.AUTHORIZATION, "Bearer " + bearer)).andReturn();
    }

    @Test
    @DisplayName("rule 1c: no administrator grants a role to their own account, whatever their role")
    void noAdministratorGrantsThemselvesARole() throws Exception {
        String token = organisationAdmin();

        assertThat(status(post("/assignments"), token, grantOf(organisationAdminAccount, hospitalB))).isEqualTo(409);
        assertThat(status(post("/assignments"), hms(superAdmin, "ROLE_SUPER_ADMIN"), grantOf(superAdmin, hospitalB)))
            .isEqualTo(409);
        assertThat(status(post("/assignments"), hms(adminA, "ROLE_HOSPITAL_ADMIN"), grantOf(adminA, hospitalA)))
            .isEqualTo(409);
        for (User administrator : List.of(organisationAdminAccount, superAdmin, adminA)) {
            assertThat(assignmentRepository.findByUserId(administrator.getId())).hasSize(1);
        }
        // The same grant to someone else, by the same callers, is not refused.
        assertThat(status(post("/assignments"), hms(adminA, "ROLE_HOSPITAL_ADMIN"), grantOf(receptionistA, hospitalA)))
            .isEqualTo(200);
    }

    @Test
    @DisplayName("rule 1b: it reads its organisation's hospitals and totals, and nobody else reads them")
    void organisationAdminReadsItsOwnTotals() throws Exception {
        String token = organisationAdmin();
        List<String> own = List.of(hospitalA.getId().toString(), hospitalB.getId().toString());

        MvcResult mine = perform(get("/organization-admin/hospitals"), token, null);
        assertThat(mine.getResponse().getStatus()).isEqualTo(200);
        List<String> mineIds = new ArrayList<>();
        objectMapper.readTree(mine.getResponse().getContentAsString())
            .forEach(row -> mineIds.add(row.get("id").asText()));
        assertThat(mineIds).containsExactlyInAnyOrderElementsOf(own);

        MvcResult summary = perform(get("/organization-admin/summary"), token, null);
        assertThat(summary.getResponse().getStatus()).as(summary.getResponse().getContentAsString()).isEqualTo(200);
        List<String> totalled = new ArrayList<>();
        objectMapper.readTree(summary.getResponse().getContentAsString()).get("hospitals")
            .forEach(row -> totalled.add(row.get("hospitalId").asText()));
        assertThat(totalled).containsExactlyInAnyOrderElementsOf(own);

        // Review of #1246, item 3: one calendar month, never a free range (nothing to subtract).
        assertThat(status(get("/organization-admin/summary").param("month", "2026-10"), token, null)).isEqualTo(200);
        assertThat(status(get("/organization-admin/summary").param("from", "2026-11-03").param("to", "2026-11-04"),
            token, null)).isEqualTo(400);
        assertThat(status(get("/organization-admin/summary").param("month", "2026-10").param("to", "2026-10-02"),
            token, null)).isEqualTo(400);
        assertThat(status(get("/organization-admin/summary").param("month", "2999-01"), token, null)).isEqualTo(400);

        for (String outsider : new String[] {hms(adminA, "ROLE_HOSPITAL_ADMIN"), hms(nurseA, "ROLE_NURSE"),
            hms(superAdmin, "ROLE_SUPER_ADMIN"), hms(patientA, "ROLE_PATIENT")}) {
            assertThat(status(get("/organization-admin/summary"), outsider, null)).isEqualTo(403);
            assertThat(status(get("/organization-admin/hospitals"), outsider, null)).isEqualTo(403);
        }
    }

    private void deactivateAssignments(User user) {
        List<UserRoleHospitalAssignment> rows = assignmentRepository.findByUserId(user.getId());
        rows.forEach(a -> a.setActive(false));
        assignmentRepository.saveAll(rows);
    }

    private void assignAlso(User user, String roleCode, Hospital hospital) {
        assignmentRepository.save(UserRoleHospitalAssignment.builder()
            .assignmentCode("UG-" + next())
            .description(roleCode)
            .user(user)
            .hospital(hospital)
            .role(ensureRole(roleCode))
            .startDate(LocalDate.now())
            .assignedAt(LocalDateTime.now())
            .active(true)
            .build());
    }

    private String emailOf(User user) {
        return userRepository.findById(user.getId()).orElseThrow().getEmail();
    }

    /** A directory page; 200 is asserted here, so every caller of it is admitted. */
    private tools.jackson.databind.JsonNode page(MockHttpServletRequestBuilder request, String bearer)
            throws Exception {
        MvcResult result = perform(request, bearer, null);
        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    private static List<UUID> ids(tools.jackson.databind.JsonNode page) {
        List<UUID> ids = new ArrayList<>();
        page.get("content").forEach(row -> ids.add(UUID.fromString(row.get("id").asText())));
        return ids;
    }

    /** The total, whichever of Spring Data's two page shapes the app serializes. */
    private static long total(tools.jackson.databind.JsonNode page) {
        return page.has("totalElements")
            ? page.get("totalElements").asLong()
            : page.get("page").get("totalElements").asLong();
    }

    // -------------------------------------------------------------- helpers

    private String next() {
        return String.format("%05d", SEQUENCE.incrementAndGet());
    }

    private Hospital saveHospital(String name) {
        String id = next();
        return hospitalRepository.save(Hospital.builder()
            .name(name + " " + id)
            .code("UG" + id)
            .city("Ouagadougou")
            .country("Burkina Faso")
            .address("1 Main St")
            .phoneNumber("+226556" + id)
            .email("users-gate" + id + "@hospital.test")
            .organization(organization)
            .build());
    }

    private Role ensureRole(String code) {
        return roleRepository.findByCode(code).orElseGet(() -> {
            Role saved = roleRepository.save(Role.builder()
                .name(code.substring("ROLE_".length()))
                .code(code)
                .description(code)
                .build());
            createdRoles.add(saved.getId());
            return saved;
        });
    }

    private User account(String prefix, String roleCode, Hospital hospital) {
        String suffix = next();
        User user = userRepository.save(User.builder()
            .username(prefix + suffix)
            .passwordHash(passwordEncoder.encode(ORIGINAL_HASH_PASSWORD))
            .email(prefix + suffix + "@users-gate.test")
            .firstName(prefix)
            .lastName("Gate" + suffix)
            .phoneNumber("+22673" + suffix)
            .isActive(true)
            .build());
        createdUsers.add(user.getId());
        assignmentRepository.save(UserRoleHospitalAssignment.builder()
            .assignmentCode("UG-" + next())
            .description(roleCode)
            .user(user)
            .hospital(hospital)
            .role(ensureRole(roleCode))
            .startDate(LocalDate.now())
            .assignedAt(LocalDateTime.now())
            .active(true)
            .build());
        return user;
    }

    private Patient patientRow(User user) {
        String suffix = next();
        Patient saved = patientRepository.save(Patient.builder()
            .firstName("Aminata")
            .lastName("Diallo")
            .dateOfBirth(LocalDate.of(1992, 3, 10))
            .gender("F")
            .address("Patient address")
            .city("Bobo-Dioulasso")
            .country("Burkina Faso")
            .phoneNumberPrimary("+22674" + suffix)
            .email("aminata" + suffix + "@patient.test")
            .emergencyContactName("Issa Diallo")
            .emergencyContactPhone("+22675" + suffix)
            .organizationId(organization.getId())
            .hospitalId(hospitalA.getId())
            .user(user)
            .build());
        createdPatients.add(saved.getId());
        return saved;
    }

    private Map<String, Object> signup(String prefix, String role, Hospital hospital) {
        String suffix = next();
        if ("PATIENT".equals(role)) {
            // The patient form's step 1 says it is one (QA D626).
            return Map.of(
                "username", prefix + suffix,
                "email", prefix + suffix + "@signup.test",
                "firstName", prefix,
                "lastName", "Signup" + suffix,
                "phoneNumber", "+226770" + suffix,
                "roleNames", List.of(role),
                "hospitalId", hospital.getId().toString(),
                "patientRegistration", true,
                // ...and carries the record it creates in the same transaction.
                "patient", Map.of(
                    "firstName", prefix,
                    "lastName", "Signup" + suffix,
                    "dateOfBirth", "1990-01-01",
                    "gender", "F",
                    "phoneNumberPrimary", "+226770" + suffix));
        }
        return Map.of(
            "username", prefix + suffix,
            "email", prefix + suffix + "@signup.test",
            "firstName", prefix,
            "lastName", "Signup" + suffix,
            "phoneNumber", "+226770" + suffix,
            "roleNames", List.of(role),
            "hospitalId", hospital.getId().toString());
    }

    private UUID idOf(MvcResult result) throws Exception {
        return UUID.fromString(objectMapper.readTree(result.getResponse().getContentAsString()).get("id").asText());
    }

    private String hashOf(User user) {
        return userRepository.findById(user.getId()).orElseThrow().getPasswordHash();
    }

    /** An HMS-minted token, read back by JwtAuthenticationFilter as after a password login. */
    private String hms(User user, String role) {
        idleSessionTracker.touch(user.getId());
        return jwtTokenProvider.generateAccessToken(
            new TokenUserDescriptor(user.getId(), user.getUsername(), List.of(role)));
    }

    /** A Keycloak patient token, with the default realm roles Keycloak adds to everyone. */
    private String keycloakPatient() {
        return keycloak.mintToken(KeycloakJwtFixture.TokenSpec
            .defaults(OidcResourceServerIntegrationTest.TEST_ISSUER, OidcResourceServerIntegrationTest.TEST_AUDIENCE)
            .withRealmRoles(List.of("PATIENT", "offline_access", "uma_authorization", "default-roles-hms")));
    }

    private MvcResult perform(MockHttpServletRequestBuilder request, String bearer, Object body) throws Exception {
        // With a valid CSRF token: /users is not CSRF-exempt, and CSRF is no
        // defence against a caller who holds a bearer token anyway, since
        // GET /auth/csrf-token hands one to anyone. The authorization decision
        // is what is under test.
        request = request.header(HttpHeaders.AUTHORIZATION, "Bearer " + bearer).with(csrf());
        if (body != null) {
            request = request.contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body));
        }
        return mockMvc.perform(request).andReturn();
    }

    /** POST /users/search: the name, the e-mail and the role travel in the body, never in the URL. */
    private MockHttpServletRequestBuilder userSearch(String... filters) {
        java.util.Map<String, String> body = new java.util.LinkedHashMap<>();
        for (int i = 0; i < filters.length; i += 2) {
            body.put(filters[i], filters[i + 1]);
        }
        return post("/users/search").contentType(MediaType.APPLICATION_JSON)
            .content(objectMapper.writeValueAsString(body));
    }

    /** The directory's two entry points: GET /users, POST /users/search with no filter. */
    private MockHttpServletRequestBuilder directory(String endpoint) {
        return "/users/search".equals(endpoint) ? userSearch() : get(endpoint);
    }

    private int status(MockHttpServletRequestBuilder request, String bearer, Object body) throws Exception {
        return perform(request, bearer, body).getResponse().getStatus();
    }

    private String message(MvcResult result) throws Exception {
        var node = objectMapper.readTree(result.getResponse().getContentAsString());
        return node.has("message") ? node.get("message").asText() : node.toString();
    }
}

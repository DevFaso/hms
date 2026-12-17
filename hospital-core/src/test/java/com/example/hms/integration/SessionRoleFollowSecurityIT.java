package com.example.hms.integration;

import com.example.hms.BaseIT;
import com.example.hms.enums.EmploymentType;
import com.example.hms.enums.JobTitle;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.repository.AuditEventLogRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.RoleRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.security.IdleSessionTracker;
import com.example.hms.security.JwtTokenProvider;
import com.example.hms.security.TokenUserDescriptor;
import com.example.hms.security.WsTicketService;
import com.example.hms.security.tenant.LinkedTestAccounts;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * A staff member with several roles opens a session with ONE of them (and, where it is held at
 * several hospitals, acts at one). Through the REAL filter chain, with signed tokens on both auth
 * paths: the session bootstrap, the live-update ticket and a support session each describe that
 * session, never the account's first staff row or every role it holds. Single-role staff and
 * patients answer as before.
 */
@AutoConfigureMockMvc
@Import(ProviderConfinementSecurityIT.SignedKeycloakTokens.class)
class SessionRoleFollowSecurityIT extends BaseIT {

    private static final String CSRF = "session-role-follow-csrf";
    private static final String NURSE = "ROLE_NURSE";
    private static final String HOSPITAL_ADMIN = "ROLE_HOSPITAL_ADMIN";
    private static final String PASSWORD = "Role-Follow-Pass-1";

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private HospitalRepository hospitalRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private UserRoleHospitalAssignmentRepository assignmentRepository;
    @Autowired private StaffRepository staffRepository;
    @Autowired private AuditEventLogRepository auditEventLogRepository;
    @Autowired private IdleSessionTracker idleSessionTracker;
    @Autowired private JwtTokenProvider jwtTokenProvider;
    @Autowired private WsTicketService wsTicketService;
    @Autowired private org.springframework.security.crypto.password.PasswordEncoder passwordEncoder;

    private final List<UUID> staffIds = new ArrayList<>();

    private LinkedTestAccounts accounts;
    private UUID wardA;
    private UUID wardC;
    private UUID adminB;
    /** NURSE at A (its staff record) and at C, HOSPITAL_ADMIN at B. */
    private User multi;
    private UUID multiStaffId;

    @BeforeEach
    void setUp() {
        accounts = new LinkedTestAccounts(hospitalRepository, userRepository, roleRepository,
            assignmentRepository, auditEventLogRepository);
        wardA = accounts.hospital("Role Follow A").getId();
        adminB = accounts.hospital("Role Follow B").getId();
        wardC = accounts.hospital("Role Follow C").getId();
        multi = accounts.userAt("multi", wardA, "NURSE");
        accounts.assign(multi, adminB, "HOSPITAL_ADMIN");
        accounts.assign(multi, wardC, "NURSE");
        multiStaffId = staffAt(multi, wardA, NURSE);
    }

    @AfterEach
    void tearDown() {
        staffRepository.deleteAllByIdInBatch(staffIds);
        staffIds.clear();
        accounts.cleanUp();
    }

    // ── Session bootstrap ───────────────────────────────────────────────────

    @Test
    @DisplayName("bootstrap of a session opened as hospital admin: that role, its hospital, no nurse staff row")
    void bootstrapFollowsTheAdminSession() throws Exception {
        JsonNode session = json(as(legacy(multi, HOSPITAL_ADMIN), get("/auth/session/bootstrap")));

        assertThat(texts(session.get("roles"))).containsExactly(HOSPITAL_ADMIN);
        assertThat(session.get("hospitalAdmin").asBoolean()).isTrue();
        assertThat(session.get("superAdmin").asBoolean()).isFalse();
        assertThat(session.get("primaryHospitalId").asString()).isEqualTo(adminB.toString());
        assertThat(texts(session.get("permittedHospitalIds"))).containsExactly(adminB.toString());
        assertThat(session.get("staffId").isNull()).as("the nurse record at A is not this session's").isTrue();
        assertThat(session.get("staffRoleCode").isNull()).isTrue();
    }

    @Test
    @DisplayName("bootstrap of the same account's nurse session: the nurse role, its hospitals, its staff row")
    void bootstrapFollowsTheNurseSession() throws Exception {
        JsonNode session = json(as(legacy(multi, NURSE), get("/auth/session/bootstrap")));

        assertThat(texts(session.get("roles"))).containsExactly(NURSE);
        assertThat(session.get("hospitalAdmin").asBoolean()).isFalse();
        assertThat(texts(session.get("permittedHospitalIds")))
            .containsExactlyInAnyOrder(wardA.toString(), wardC.toString());
        assertThat(session.get("staffId").asString()).isEqualTo(multiStaffId.toString());
        assertThat(session.get("staffRoleCode").asString()).isEqualTo(NURSE);
    }

    @Test
    @DisplayName("Keycloak: a token carrying one realm role is described as that session too")
    void keycloakBootstrapFollowsItsRoles() throws Exception {
        idleSessionTracker.touch(multi.getId());
        String token = ProviderConfinementSecurityIT.token(multi.getUsername(), multi.getId(), "HOSPITAL_ADMIN");

        JsonNode session = json(as(token, get("/auth/session/bootstrap")));

        assertThat(texts(session.get("roles"))).containsExactly(HOSPITAL_ADMIN);
        assertThat(session.get("primaryHospitalId").asString()).isEqualTo(adminB.toString());
        assertThat(session.get("staffId").isNull()).isTrue();
    }

    @Test
    @DisplayName("single-role staff: unchanged (its role, its hospital, its staff row)")
    void singleRoleStaffUnchanged() throws Exception {
        User nurse = accounts.userAt("single", wardA, "NURSE");
        UUID staffId = staffAt(nurse, wardA, NURSE);

        JsonNode session = json(as(legacy(nurse, NURSE), get("/auth/session/bootstrap")));

        assertThat(texts(session.get("roles"))).containsExactly(NURSE);
        assertThat(session.get("primaryHospitalId").asString()).isEqualTo(wardA.toString());
        assertThat(session.get("staffId").asString()).isEqualTo(staffId.toString());
        assertThat(session.get("staffRoleCode").asString()).isEqualTo(NURSE);
        assertThat(session.get("hospitalAdmin").asBoolean()).isFalse();
    }

    @Test
    @DisplayName("patients: unchanged; a staff member signed in as a patient is a patient session")
    void patientsUnchanged() throws Exception {
        User patient = accounts.userAt("patient", wardA, "PATIENT");
        JsonNode session = json(as(legacy(patient, "ROLE_PATIENT"), get("/auth/session/bootstrap")));
        assertThat(texts(session.get("roles"))).containsExactly("ROLE_PATIENT");
        assertThat(session.get("staffId").isNull()).isTrue();
        assertThat(texts(session.get("permittedHospitalIds"))).containsExactly(wardA.toString());

        accounts.assign(multi, wardC, "PATIENT");
        JsonNode asPatient = json(as(legacy(multi, "ROLE_PATIENT"), get("/auth/session/bootstrap")));
        assertThat(texts(asPatient.get("roles"))).containsExactly("ROLE_PATIENT");
        assertThat(asPatient.get("staffId").isNull()).isTrue();
        assertThat(asPatient.get("hospitalAdmin").asBoolean()).isFalse();
    }

    @Test
    @DisplayName("password sign-in with a chosen role: the answer's staff record and hospitals are that session's")
    void signInAnswerFollowsTheChosenRole() throws Exception {
        User desk = accounts.userAt("desk", wardA, "NURSE");
        accounts.assign(desk, adminB, "RECEPTIONIST");
        UUID deskStaff = staffAt(desk, wardA, NURSE);
        desk.setPasswordHash(passwordEncoder.encode(PASSWORD));
        desk.setPasswordChangedAt(java.time.LocalDateTime.now().minusDays(1));
        userRepository.save(desk);

        JsonNode picker = signIn(desk, null);
        assertThat(picker.get("roleSelectionRequired").asBoolean()).isTrue();

        JsonNode reception = signIn(desk, "ROLE_RECEPTIONIST");
        assertThat(texts(reception.get("roles"))).containsExactly("ROLE_RECEPTIONIST");
        assertThat(texts(reception.get("hospitalIds"))).containsExactly(adminB.toString());
        assertThat(reception.get("staffId") == null || reception.get("staffId").isNull())
            .as("the nurse record at A does not describe a reception session at B").isTrue();

        JsonNode nurse = signIn(desk, NURSE);
        assertThat(nurse.get("staffId").asString()).isEqualTo(deskStaff.toString());
        assertThat(nurse.get("profileType").asString()).isEqualTo("STAFF");
        assertThat(texts(nurse.get("hospitalIds"))).containsExactly(wardA.toString());
    }

    // ── Live-update ticket ──────────────────────────────────────────────────

    @Test
    @DisplayName("ws-ticket carries the session's role and the hospital it acts at")
    void ticketCarriesTheSession() throws Exception {
        String nurseAtC = ticket(as(legacy(multi, NURSE),
            csrf(post("/auth/ws-ticket")).header("X-Hospital-Id", wardC.toString())));
        WsTicketService.Session nurse = wsTicketService.redeem(nurseAtC);
        assertThat(nurse.username()).isEqualTo(multi.getUsername());
        assertThat(nurse.roles()).contains(NURSE).doesNotContain(HOSPITAL_ADMIN);
        assertThat(nurse.hospitalId()).isEqualTo(wardC);

        String admin = ticket(as(legacy(multi, HOSPITAL_ADMIN), csrf(post("/auth/ws-ticket"))));
        WsTicketService.Session adminSession = wsTicketService.redeem(admin);
        assertThat(adminSession.roles()).contains(HOSPITAL_ADMIN).doesNotContain(NURSE);
        assertThat(adminSession.hospitalId()).as("the admin session's only hospital").isEqualTo(adminB);

        idleSessionTracker.touch(multi.getId());
        String keycloak = ProviderConfinementSecurityIT.token(multi.getUsername(), multi.getId(), "NURSE");
        WsTicketService.Session sso = wsTicketService.redeem(ticket(as(keycloak,
            csrf(post("/auth/ws-ticket")).header("X-Hospital-Id", wardA.toString()))));
        assertThat(sso.roles()).contains(NURSE).doesNotContain(HOSPITAL_ADMIN);
        assertThat(sso.hospitalId()).isEqualTo(wardA);
    }

    @Test
    @DisplayName("ws-ticket of single-role staff and of a patient: as before, their own role")
    void ticketOfSingleRoleAndPatient() throws Exception {
        User nurse = accounts.userAt("single", wardA, "NURSE");
        WsTicketService.Session session = wsTicketService.redeem(
            ticket(as(legacy(nurse, NURSE), csrf(post("/auth/ws-ticket")))));
        assertThat(session.roles()).containsExactly(NURSE);
        assertThat(session.hospitalId()).isEqualTo(wardA);

        User patient = accounts.userAt("patient", wardA, "PATIENT");
        WsTicketService.Session patientSession = wsTicketService.redeem(
            ticket(as(legacy(patient, "ROLE_PATIENT"), csrf(post("/auth/ws-ticket")))));
        assertThat(patientSession.roles()).containsExactly("ROLE_PATIENT");
        assertThat(patientSession.hospitalId()).as("a patient acts on their own records, at no hospital").isNull();
    }

    // ── Support session ─────────────────────────────────────────────────────

    @Test
    @DisplayName("support session: the target's roles are offered, one must be chosen, and the session is that role")
    void supportSessionChoosesOneRole() throws Exception {
        String admin = superAdmin();

        JsonNode offered = json(as(admin, get("/super-admin/impersonation/roles")
            .param("targetUserId", multi.getId().toString())));
        assertThat(texts(offered.get("roles"))).containsExactlyInAnyOrder(NURSE, HOSPITAL_ADMIN);

        MvcResult noChoice = as(admin, start(multi, null));
        assertThat(noChoice.getResponse().getStatus()).isEqualTo(400);
        assertThat(noChoice.getResponse().getContentAsString()).contains("role");

        MvcResult notHeld = as(admin, start(multi, "ROLE_DOCTOR"));
        assertThat(notHeld.getResponse().getStatus()).isEqualTo(400);

        MvcResult started = as(admin, start(multi, "nurse"));
        assertThat(started.getResponse().getStatus()).as(started.getResponse().getContentAsString()).isEqualTo(201);
        JsonNode body = objectMapper.readTree(started.getResponse().getContentAsString());
        assertThat(body.get("role").asString()).isEqualTo(NURSE);
        String impersonation = body.get("accessToken").asString();
        assertThat(jwtTokenProvider.getRolesFromToken(impersonation)).containsExactly(NURSE);

        idleSessionTracker.touch(multi.getId());
        JsonNode session = json(as(impersonation, get("/auth/session/bootstrap")));
        assertThat(texts(session.get("roles"))).containsExactly(NURSE);
        assertThat(session.get("hospitalAdmin").asBoolean()).isFalse();
        assertThat(session.get("staffId").asString()).isEqualTo(multiStaffId.toString());
        WsTicketService.Session ws = wsTicketService.redeem(ticket(as(impersonation,
            csrf(post("/auth/ws-ticket")).header("X-Hospital-Id", wardA.toString()))));
        assertThat(ws.roles()).contains(NURSE).doesNotContain(HOSPITAL_ADMIN);

        assertThat(as(impersonation, csrf(post("/super-admin/impersonation/stop"))).getResponse().getStatus())
            .isEqualTo(200);
    }

    @Test
    @DisplayName("support session as single-role staff: no choice needed, as before")
    void supportSessionOfSingleRoleStaff() throws Exception {
        User nurse = accounts.userAt("single", wardA, "NURSE");
        String admin = superAdmin();

        assertThat(texts(json(as(admin, get("/super-admin/impersonation/roles")
            .param("targetUserId", nurse.getId().toString()))).get("roles"))).containsExactly(NURSE);
        MvcResult started = as(admin, start(nurse, null));
        assertThat(started.getResponse().getStatus()).as(started.getResponse().getContentAsString()).isEqualTo(201);
        String impersonation = objectMapper.readTree(started.getResponse().getContentAsString())
            .get("accessToken").asString();
        assertThat(jwtTokenProvider.getRolesFromToken(impersonation)).containsExactly(NURSE);

        idleSessionTracker.touch(nurse.getId());
        assertThat(as(impersonation, csrf(post("/super-admin/impersonation/stop"))).getResponse().getStatus())
            .isEqualTo(200);
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    private UUID staffAt(User user, UUID hospitalId, String roleCode) {
        var assignment = assignmentRepository
            .findByUserIdAndHospitalIdAndRole_CodeIgnoreCaseAndActiveTrue(user.getId(), hospitalId, roleCode)
            .orElseThrow();
        UUID id = staffRepository.save(Staff.builder()
            .user(user)
            .hospital(hospitalRepository.findById(hospitalId).orElseThrow())
            .assignment(assignment)
            .jobTitle(JobTitle.NURSE)
            .employmentType(EmploymentType.FULL_TIME)
            .name("Role Follow Nurse")
            .active(true)
            .build()).getId();
        staffIds.add(id);
        return id;
    }

    /** A password-path session opened with exactly {@code role}, as the sign-in mints it. */
    private String legacy(User user, String role) {
        idleSessionTracker.touch(user.getId());
        return jwtTokenProvider.generateAccessToken(new TokenUserDescriptor(user.getId(), user.getUsername(),
            List.of(role)));
    }

    private String superAdmin() {
        User admin = accounts.userAt("support", null, "SUPER_ADMIN");
        return legacy(admin, "ROLE_SUPER_ADMIN");
    }

    private MockHttpServletRequestBuilder start(User target, String role) throws Exception {
        Map<String, Object> body = new java.util.HashMap<>();
        body.put("targetUserId", target.getId().toString());
        body.put("reason", "Reproducing a reported screen issue");
        if (role != null) {
            body.put("role", role);
        }
        return csrf(post("/super-admin/impersonation/start"))
            .contentType(MediaType.APPLICATION_JSON)
            .content(objectMapper.writeValueAsString(body));
    }

    private JsonNode signIn(User user, String role) throws Exception {
        Map<String, Object> body = new java.util.HashMap<>();
        body.put("username", user.getUsername());
        body.put("password", PASSWORD);
        if (role != null) {
            body.put("selectedRole", role);
        }
        return json(mockMvc.perform(csrf(post("/auth/login"))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)))
            .andReturn());
    }

    private String ticket(MvcResult result) throws Exception {
        return json(result).get("ticket").asString();
    }

    private static List<String> texts(JsonNode array) {
        List<String> out = new ArrayList<>();
        array.forEach(node -> out.add(node.asString()));
        return out;
    }

    private JsonNode json(MvcResult result) throws Exception {
        assertThat(result.getResponse().getStatus())
            .as(result.getRequest().getRequestURI() + " " + result.getResponse().getContentAsString())
            .isEqualTo(200);
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    private MvcResult as(String token, MockHttpServletRequestBuilder request) throws Exception {
        return mockMvc.perform(request.header(HttpHeaders.AUTHORIZATION, "Bearer " + token)).andReturn();
    }

    private static MockHttpServletRequestBuilder csrf(MockHttpServletRequestBuilder request) {
        return request.cookie(new Cookie("XSRF-TOKEN", CSRF)).header("X-XSRF-TOKEN", CSRF);
    }
}

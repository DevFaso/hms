package com.example.hms.controller;

import com.example.hms.BaseIT;
import com.example.hms.enums.PhoneOtpPurpose;
import com.example.hms.enums.EmploymentType;
import com.example.hms.enums.JobTitle;
import com.example.hms.enums.OrganizationType;
import com.example.hms.model.Hospital;
import com.example.hms.model.Organization;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientHospitalRegistration;
import com.example.hms.model.Role;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.OrganizationRepository;
import com.example.hms.repository.PatientHospitalRegistrationRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.RoleRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.security.CustomUserDetails;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.security.tenant.ActingScope;
import com.example.hms.security.tenant.ActingScopeResolver;
import com.example.hms.service.PhoneVerificationService;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * QA D4806 (r82): one person who is a nurse at hospital B and a patient at hospital A, with one account. Over the
 * real controllers, services and database, every caller's context built from their real assignments as the auth
 * filters build it.
 *
 * <p>The desk at A registers the patient record on the nurse's existing account through the explicit
 * « link an existing account » step (the code the person reads back is the one service replaced here: no SMS
 * leaves a test). Then both directions of the #1387 / #1392 separation hold, from the assignments the step wrote:
 * at A the person acts only as a patient (their own portal reads their A record; a staff read naming A does not
 * act at A), and at B only as staff (they act at B by default and read B's patient).
 */
@AutoConfigureMockMvc(addFilters = false)
@DisplayName("D4806: a nurse at B registered as a patient at A on her existing account")
class StaffElsewherePatientHereIT extends BaseIT {

    private static final String API = "/api";
    private static final String ROLE_NURSE = "ROLE_NURSE";
    private static final String ROLE_PATIENT = "ROLE_PATIENT";
    private static final String ROLE_RECEPTIONIST = "ROLE_RECEPTIONIST";

    private final AtomicInteger sequence = new AtomicInteger(
        java.util.concurrent.ThreadLocalRandom.current().nextInt(10_000, 60_000));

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
    @Autowired private ActingScopeResolver actingScopeResolver;

    @MockitoBean private PhoneVerificationService phoneVerificationService;

    private Organization organization;
    private Hospital hospitalA;
    private Hospital hospitalB;
    private User nurseB;
    private User receptionistA;
    private Patient patientA;
    private Patient patientB;
    private final UUID challengeId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        wipe();
        organization = organizationRepository.save(Organization.builder()
            .name("Dual Account Network").code("ORG-" + nextId()).type(OrganizationType.HOSPITAL_CHAIN)
            .active(true).build());
        hospitalA = saveHospital("Dual A");
        hospitalB = saveHospital("Dual B");
        nurseB = saveUser("dualNurseB", "Awa", "Ouedraogo");
        staffRepository.save(Staff.builder()
            .user(nurseB).hospital(hospitalB).assignment(assign(nurseB, hospitalB, ROLE_NURSE))
            .jobTitle(JobTitle.NURSE).employmentType(EmploymentType.FULL_TIME).licenseNumber("LIC-DA-" + nextId())
            .name(nurseB.getFirstName()).active(true).build());
        receptionistA = saveUser("dualDeskA", "Fatim", "Sawadogo");
        assign(receptionistA, hospitalA, ROLE_RECEPTIONIST);
        patientA = savePatient("Mariam", "Elsewhere", hospitalA);
        patientB = savePatient("Bintou", "Elsewhere", hospitalB);

        when(phoneVerificationService.requestVerification(eq(nurseB.getPhoneNumber()), any(), any(),
                eq(PhoneOtpPurpose.EXISTING_ACCOUNT_LINK), any()))
            .thenReturn(new PhoneVerificationService.ChallengeView(challengeId, "+226 ** ** 12 34",
                LocalDateTime.now().plusMinutes(10), false));
        when(phoneVerificationService.consumeBoundChallenge(eq(challengeId), anyString(),
                eq(PhoneOtpPurpose.EXISTING_ACCOUNT_LINK), any(), any(), any()))
            .thenAnswer(call -> nurseB.getPhoneNumber().equals(call.getArgument(1))
                && receptionistA.getId().equals(call.getArgument(3))
                && hospitalA.getId().equals(call.getArgument(4)));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        HospitalContextHolder.clear();
        wipe();
    }

    private void wipe() {
        SharedClinicalRowsCleanup.deleteAll(applicationContext);
    }

    @Test
    @DisplayName("before the step: the nurse's account has no patient record and no role at A")
    void beforeTheStepThereIsNoPatientAtA() {
        assertThat(patientRepository.findByUserId(nurseB.getId())).isEmpty();
        assertThat(assignmentRepository.existsByUserIdAndHospitalIdAndActiveTrue(nurseB.getId(), hospitalA.getId()))
            .isFalse();
    }

    @Test
    @DisplayName("the desk at A sends the code to the account's own phone, then registers the record on that account")
    void theDeskRegistersThePatientOnTheExistingAccount() throws Exception {
        Patient own = registerAtA();

        assertThat(own.getUser().getId()).isEqualTo(nurseB.getId());
        assertThat(registrationRepository.findByPatientIdAndHospitalIdAndActiveTrue(own.getId(), hospitalA.getId()))
            .isPresent();
        List<UserRoleHospitalAssignment> roles = assignmentRepository.findByUserId(nurseB.getId());
        assertThat(roles).anyMatch(a -> a.getHospital().getId().equals(hospitalA.getId())
            && ROLE_PATIENT.equals(a.getRole().getCode()) && Boolean.TRUE.equals(a.getActive()));
        assertThat(roles).noneMatch(a -> a.getHospital().getId().equals(hospitalA.getId())
            && !ROLE_PATIENT.equals(a.getRole().getCode()));
        assertThat(roles).anyMatch(a -> a.getHospital().getId().equals(hospitalB.getId())
            && ROLE_NURSE.equals(a.getRole().getCode()));
        verify(phoneVerificationService).consumeBoundChallenge(challengeId, nurseB.getPhoneNumber(),
            PhoneOtpPurpose.EXISTING_ACCOUNT_LINK, receptionistA.getId(), hospitalA.getId(), null);
    }

    @Test
    @DisplayName("a code not read back for this account registers nothing")
    void withoutTheCodeNothingIsRegistered() throws Exception {
        when(phoneVerificationService.consumeBoundChallenge(eq(challengeId), anyString(), any(), any(), any(), any()))
            .thenReturn(false);

        MvcResult refused = mockMvc.perform(post(API + "/patients/existing-account")
                .contentType(MediaType.APPLICATION_JSON).content(registrationBody())
                .with(as(receptionistA, List.of(ROLE_RECEPTIONIST), null)))
            .andReturn();

        assertThat(refused.getResponse().getStatus()).as(refused.getResponse().getContentAsString()).isEqualTo(409);
        assertThat(patientRepository.findByUserId(nurseB.getId())).isEmpty();
        assertThat(assignmentRepository.existsByUserIdAndHospitalIdAndActiveTrue(nurseB.getId(), hospitalA.getId()))
            .isFalse();
    }

    @Test
    @DisplayName("at B, as staff: they act at B by default and read B's patient; a read naming A does not act at A")
    void atBTheyActOnlyAsStaff() throws Exception {
        Patient own = registerAtA();

        HospitalContext live = actingScopeResolver.sessionContext(nurseB.getId(), nurseB.getUsername(), null);
        assertThat(ActingScopeResolver.scopeOf(live))
            .isEqualTo(new ActingScope.Pinned(hospitalB.getId(), ActingScope.Source.DEFAULT));

        List<String> nurseRoles = List.of(ROLE_NURSE, ROLE_PATIENT);
        MvcResult readB = mockMvc.perform(get(API + "/patients/{id}", patientB.getId())
            .with(as(nurseB, nurseRoles, null))).andReturn();
        MvcResult readAByHeader = mockMvc.perform(get(API + "/patients/{id}", patientA.getId())
            .with(as(nurseB, nurseRoles, hospitalA.getId()))).andReturn();
        MvcResult readAByParam = mockMvc.perform(get(API + "/patients/{id}", patientA.getId())
            .param("hospitalId", hospitalA.getId().toString()).with(as(nurseB, nurseRoles, null))).andReturn();

        assertThat(readB.getResponse().getStatus()).as(readB.getResponse().getContentAsString()).isEqualTo(200);
        assertThat(readAByHeader.getResponse().getStatus()).isIn(403, 404);
        assertThat(readAByHeader.getResponse().getContentAsString()).doesNotContain(patientA.getLastName());
        assertThat(readAByParam.getResponse().getStatus()).isEqualTo(403);
        assertThat(readAByParam.getResponse().getContentAsString()).doesNotContain(patientA.getLastName());
        assertThat(own.getId()).isNotNull();
    }

    @Test
    @DisplayName("at A, as a patient: their portal reads their own A record, and no staff scope ever covers A")
    void atATheyActOnlyAsAPatient() throws Exception {
        Patient own = registerAtA();

        HospitalContext live = actingScopeResolver.sessionContext(nurseB.getId(), nurseB.getUsername(), null);
        org.springframework.web.context.request.RequestContextHolder.setRequestAttributes(
            new org.springframework.web.context.request.ServletRequestAttributes(request("/patients")));
        try {
            assertThat(ActingScopeResolver.readableHospitalIds(live)).containsExactly(hospitalB.getId());
        } finally {
            org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes();
        }

        MvcResult profile = mockMvc.perform(get(API + "/me/patient/profile")
            .with(as(nurseB, List.of(ROLE_NURSE, ROLE_PATIENT), null))).andReturn();
        assertThat(profile.getResponse().getStatus()).as(profile.getResponse().getContentAsString()).isEqualTo(200);
        assertThat(profile.getResponse().getContentAsString()).contains(own.getId().toString());

        // The desk of A sees them only as A's patient: A's receptionist reads the record, B's patient stays B's.
        MvcResult deskReadsOwn = mockMvc.perform(get(API + "/patients/{id}", own.getId())
            .with(as(receptionistA, List.of(ROLE_RECEPTIONIST), null))).andReturn();
        MvcResult deskReadsB = mockMvc.perform(get(API + "/patients/{id}", patientB.getId())
            .with(as(receptionistA, List.of(ROLE_RECEPTIONIST), null))).andReturn();
        assertThat(deskReadsOwn.getResponse().getStatus()).isEqualTo(200);
        assertThat(deskReadsB.getResponse().getStatus()).isIn(403, 404);
    }

    /* --------------------------------------------------------------------- */

    /** The two desk steps at A (code, then registration), as the portal sends them. */
    private Patient registerAtA() throws Exception {
        MvcResult code = mockMvc.perform(post(API + "/patients/existing-account/code")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"identifier\":\"" + nurseB.getEmail() + "\"}")
                .with(as(receptionistA, List.of(ROLE_RECEPTIONIST), null)))
            .andReturn();
        assertThat(code.getResponse().getStatus()).as(code.getResponse().getContentAsString()).isEqualTo(200);
        assertThat(code.getResponse().getContentAsString())
            .contains(challengeId.toString())
            .doesNotContain(nurseB.getLastName(), "NURSE");

        MvcResult created = mockMvc.perform(post(API + "/patients/existing-account")
                .contentType(MediaType.APPLICATION_JSON).content(registrationBody())
                .with(as(receptionistA, List.of(ROLE_RECEPTIONIST), null)))
            .andReturn();
        assertThat(created.getResponse().getStatus()).as(created.getResponse().getContentAsString()).isEqualTo(201);
        return patientRepository.findByUserId(nurseB.getId()).orElseThrow();
    }

    private String registrationBody() {
        String id = nextId();
        return "{\"identifier\":\"" + nurseB.getEmail() + "\","
            + "\"phoneVerificationId\":\"" + challengeId + "\","
            + "\"documentType\":\"NATIONAL_ID_CARD\",\"documentReference\":\"B1234567\","
            + "\"identityConfirmed\":true,"
            + "\"patient\":{\"firstName\":\"Awa\",\"lastName\":\"Ouedraogo" + id + "\","
            + "\"dateOfBirth\":\"1991-03-04\",\"gender\":\"F\",\"phoneNumberPrimary\":\"+22676" + id + "1\","
            + "\"country\":\"Burkina Faso\",\"city\":\"Ouagadougou\",\"address\":\"Secteur 15\","
            + "\"emergencyContactName\":\"Issa Ouedraogo\",\"emergencyContactPhone\":\"+22670" + id + "2\","
            + "\"emergencyContactRelationship\":\"Frère\"}}";
    }

    private static org.springframework.mock.web.MockHttpServletRequest request(String path) {
        org.springframework.mock.web.MockHttpServletRequest request =
            new org.springframework.mock.web.MockHttpServletRequest("GET", API + path);
        request.setContextPath(API);
        return request;
    }

    /** As {@code user}, the context built from their live assignments, with {@code header} applied when given. */
    private RequestPostProcessor as(User user, List<String> roles, UUID header) {
        return request -> {
            Collection<GrantedAuthority> authorities = new ArrayList<>();
            roles.forEach(role -> authorities.add(new SimpleGrantedAuthority(role)));
            CustomUserDetails principal = new CustomUserDetails(
                user.getId(), user.getUsername(), user.getPasswordHash(), true, authorities);
            Authentication auth = new UsernamePasswordAuthenticationToken(principal, user.getPasswordHash(),
                authorities);
            SecurityContextHolder.getContext().setAuthentication(auth);
            request.setContextPath(API);
            if (header != null) {
                request.addHeader("X-Hospital-Id", header.toString());
            }
            HospitalContextHolder.clear();
            HospitalContext context = actingScopeResolver.withHeader(
                actingScopeResolver.sessionContext(user.getId(), user.getUsername(), null), request);
            assertThat(ActingScopeResolver.isRefusedHeader(context)).isFalse();
            HospitalContextHolder.setContext(context);
            request.setUserPrincipal(auth);
            return authentication(auth).postProcessRequest(request);
        };
    }

    private Hospital saveHospital(String name) {
        String id = nextId();
        return hospitalRepository.save(Hospital.builder()
            .name(name + " " + id).code("DA" + id).city("Ouagadougou").country("Burkina Faso")
            .address("1 Main St").phoneNumber("+226554" + id).email("da" + id + "@hospital.test")
            .organization(organization).build());
    }

    private User saveUser(String prefix, String firstName, String lastName) {
        String id = nextId();
        return userRepository.save(User.builder()
            .username(prefix + id).passwordHash("hashed-password").email(prefix + id + "@example.test")
            .firstName(firstName).lastName(lastName + id).phoneNumber("+226731" + id.substring(1) + "4")
            .isActive(true).build());
    }

    private UserRoleHospitalAssignment assign(User user, Hospital hospital, String roleCode) {
        String name = roleCode.substring("ROLE_".length());
        Role role = roleRepository.findByCode(roleCode)
            .orElseGet(() -> roleRepository.save(Role.builder().name(name).code(roleCode)
                .description(roleCode).build()));
        return assignmentRepository.save(UserRoleHospitalAssignment.builder()
            .assignmentCode("ASSIGN-DA-" + nextId()).description(name + " at " + hospital.getName())
            .user(user).hospital(hospital).role(role).startDate(LocalDate.now())
            .assignedAt(LocalDateTime.now()).active(true).build());
    }

    /** A patient registered at {@code hospital} on an account of their own. */
    private Patient savePatient(String firstName, String lastName, Hospital hospital) {
        String id = nextId();
        User account = saveUser("dapatient", firstName, lastName);
        assign(account, hospital, ROLE_PATIENT);
        Patient saved = patientRepository.save(Patient.builder()
            .firstName(firstName).lastName(lastName + id).dateOfBirth(LocalDate.of(1990, 5, 2)).gender("F")
            .address("Patient address").city("Bobo-Dioulasso").country("Burkina Faso")
            .phoneNumberPrimary("+22675" + id + "9").email(firstName.toLowerCase() + id + "@patient.test")
            .emergencyContactName("Issa Diallo").emergencyContactPhone("+22679" + id + "8")
            .organizationId(organization.getId()).hospitalId(hospital.getId()).user(account).build());
        registrationRepository.save(PatientHospitalRegistration.builder()
            .patient(saved).hospital(hospital).mrn("MRN-DA-" + id).registrationDate(LocalDate.now())
            .active(true).build());
        return saved;
    }

    private String nextId() {
        return String.format("%05d", sequence.incrementAndGet());
    }
}

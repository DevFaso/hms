package com.example.hms.controller;

import com.example.hms.BaseIT;
import com.example.hms.enums.OrganizationType;
import com.example.hms.model.Hospital;
import com.example.hms.model.Organization;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientHospitalRegistration;
import com.example.hms.model.Role;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.OrganizationRepository;
import com.example.hms.repository.PatientHospitalRegistrationRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.RoleRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.security.BlindIndex;
import com.example.hms.security.CustomUserDetails;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The national health code on real PostgreSQL: Liquibase (V810), the encrypted column and its lookup
 * entry, method security, the tenant-scoped queries and the audit rows. Synthetic data only.
 */
@Testcontainers
@AutoConfigureMockMvc(addFilters = false)
class PatientNationalHealthCodePostgresIT extends BaseIT {
    private static final String CODE = "QA-HC/0042-X";
    private static final String ROOT = "/api/patients/national-health-code";
    @Container @SuppressWarnings("resource")
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
        .withDatabaseName("hms_hc_test").withUsername("hms_test_user").withPassword("hms_test_pass");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        properties.add("spring.datasource.username", POSTGRES::getUsername);
        properties.add("spring.datasource.password", POSTGRES::getPassword);
        properties.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        properties.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
        properties.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        properties.add("spring.liquibase.enabled", () -> "true");
        properties.add("spring.sql.init.mode", () -> "never");
        properties.add("app.encryption.index.key", () -> "BwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyAhIiMkJSY=");
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired OrganizationRepository organizations;
    @Autowired HospitalRepository hospitals;
    @Autowired PatientRepository patients;
    @Autowired PatientHospitalRegistrationRepository registrations;
    @Autowired UserRepository users;
    @Autowired RoleRepository roles;
    @Autowired UserRoleHospitalAssignmentRepository assignments;
    private Organization organizationA;
    private Organization organizationB;
    private Hospital hospitalA;
    private Hospital hospitalB;
    private User actor;
    private Patient patientA;
    private Patient secondAtA;
    private Patient patientB;

    @BeforeEach
    void fixtures() {
        String tag = UUID.randomUUID().toString().substring(0, 8);
        organizationA = organization("A" + tag);
        organizationB = organization("B" + tag);
        hospitalA = hospital(organizationA, "A" + tag);
        hospitalB = hospital(organizationB, "B" + tag);
        actor = user("staff" + tag);
        Role role = roles.findByCode("ROLE_RECEPTIONIST").orElseGet(() -> roles.save(Role.builder()
            .name("Receptionist").code("ROLE_RECEPTIONIST").description("health code test").build()));
        for (Hospital hospital : List.of(hospitalA, hospitalB)) {
            assignments.save(UserRoleHospitalAssignment.builder().user(actor).role(role).hospital(hospital)
                .assignmentCode("HC" + hospital.getCode()).description("health code test").startDate(LocalDate.now())
                .assignedAt(LocalDateTime.now()).active(true).build());
        }
        patientA = patient(hospitalA, "A" + tag);
        secondAtA = patient(hospitalA, "C" + tag);
        patientB = patient(hospitalB, "B" + tag);
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
        HospitalContextHolder.clear();
        // Unique fixtures stay inside this disposable container; only the code is taken back.
        for (Patient patient : List.of(patientA, secondAtA, patientB)) {
            jdbc.update("UPDATE clinical.patients SET national_health_code = NULL, national_health_code_bidx = NULL"
                + " WHERE id = ?", patient.getId());
        }
    }

    @Test
    void aFreeTextCodeIsStoredEncryptedWithItsLookupEntryAndAuditedWithoutItsValue() throws Exception {
        save(patientA, " qa-hc/0042 -x ", false, null, hospitalA).andExpect(status().isOk())
            .andExpect(jsonPath("$.nationalHealthCodeMasked").value("•••• 42-X"))
            .andExpect(jsonPath("$.nationalHealthCode").doesNotExist())
            .andExpect(jsonPath("$.nationalHealthCodeBidx").doesNotExist());

        Map<String, Object> stored = jdbc.queryForMap(
            "SELECT national_health_code, national_health_code_bidx FROM clinical.patients WHERE id = ?", patientA.getId());
        assertThat(stored.get("national_health_code").toString()).startsWith("gcm").doesNotContain(CODE);
        assertThat(stored.get("national_health_code_bidx"))
            .isEqualTo(BlindIndex.of(BlindIndex.Label.PATIENT_HEALTH_CODE, CODE));

        List<Map<String, Object>> events = jdbc.queryForList(
            "SELECT event_description, details FROM support.audit_event_logs WHERE target_resource_id = ?",
            patientA.getId().toString());
        assertThat(events.toString()).contains("Patient national health code: CREATE")
            .doesNotContain(CODE, stored.get("national_health_code_bidx").toString());

        // Any other staff member reads the end of the code only.
        mvc.perform(get("/api/patients/{id}", patientA.getId()).contextPath("/api").with(as(hospitalA, "ROLE_NURSE")))
            .andExpect(status().isOk()).andExpect(jsonPath("$.nationalHealthCodeMasked").value("•••• 42-X"))
            .andExpect(jsonPath("$.nationalHealthCode").doesNotExist());
    }

    @Test
    void omittedKeepsBlankClearsAndAnImpossibleCodeIsAFieldRefusalThatDoesNotEchoIt() throws Exception {
        save(patientA, CODE, false, null, hospitalA).andExpect(status().isOk());
        mvc.perform(patch("/api/patients/{id}", patientA.getId()).contextPath("/api").with(as(hospitalA, "ROLE_RECEPTIONIST"))
            .contentType(MediaType.APPLICATION_JSON).content("{\"city\":\"Ville test\"}")).andExpect(status().isOk())
            .andExpect(jsonPath("$.nationalHealthCodeMasked").value("•••• 42-X"));
        String refusal = save(patientA, "zz", false, null, hospitalA).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.fieldErrors.nationalHealthCode").exists())
            .andReturn().getResponse().getContentAsString();
        assertThat(refusal).doesNotContain("zz\"");
        save(patientA, "", false, null, hospitalA).andExpect(status().isOk())
            .andExpect(jsonPath("$.nationalHealthCodeMasked").doesNotExist());
        assertThat(jdbc.queryForMap("SELECT national_health_code, national_health_code_bidx FROM clinical.patients"
            + " WHERE id = ?", patientA.getId()).values()).containsOnlyNulls();
    }

    @Test
    void receptionFindsThePatientByTheCodeInTheOneSearchBoxHoweverItIsWritten() throws Exception {
        save(patientA, CODE, false, null, hospitalA).andExpect(status().isOk());
        for (String typed : List.of(CODE, "qa-hc/0042-x", " QA-HC/ 0042 -X ")) {
            termSearch(typed, hospitalA, "ROLE_RECEPTIONIST")
                .andExpect(jsonPath("$[0].id").value(patientA.getId().toString()))
                // The match is confirmed on the other identity details; the code itself is not echoed.
                .andExpect(jsonPath("$[0].lastName").value(patientA.getLastName()))
                .andExpect(jsonPath("$[0].dateOfBirth").exists())
                .andExpect(jsonPath("$[0].nationalHealthCode").doesNotExist());
        }
        mvc.perform(post("/api/patients/search").contextPath("/api").with(as(hospitalA, "ROLE_RECEPTIONIST"))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("name", CODE))))
            .andExpect(status().isOk()).andExpect(jsonPath("$[*].id", hasItem(patientA.getId().toString())));
        // Part of a code is not the code.
        termSearch("QA-HC/0042", hospitalA, "ROLE_RECEPTIONIST")
            .andExpect(jsonPath("$[*].id", not(hasItem(patientA.getId().toString()))));
        // The list page asks which rows hold the code: identity only.
        String exact = mvc.perform(post(ROOT + "/search").contextPath("/api").with(as(hospitalA, "ROLE_PHARMACIST"))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("nationalHealthCode", CODE))))
            .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].id").value(patientA.getId().toString()))
            .andExpect(jsonPath("$[0].nationalHealthCodeMasked").value("•••• 42-X"))
            .andReturn().getResponse().getContentAsString();
        assertThat(exact).doesNotContain(CODE, "+22670000000");
    }

    @Test
    void aCodeHeldAtAnotherTenantIsNeitherFoundNorCountedNorRevealed() throws Exception {
        save(patientB, CODE, false, null, hospitalB).andExpect(status().isOk());

        // Hospital A's desk: no search finds the other tenant's patient by the code.
        termSearch(CODE, hospitalA, "ROLE_RECEPTIONIST")
            .andExpect(jsonPath("$[*].id", not(hasItem(patientB.getId().toString()))));
        mvc.perform(post(ROOT + "/search").contextPath("/api").with(as(hospitalA, "ROLE_RECEPTIONIST"))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("nationalHealthCode", CODE))))
            .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        // The duplicate check does not say the code exists elsewhere.
        String check = mvc.perform(post(ROOT + "/check").contextPath("/api").with(as(hospitalA, "ROLE_RECEPTIONIST"))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("nationalHealthCode", CODE))))
            .andExpect(status().isOk()).andExpect(jsonPath("$.matches").isEmpty())
            .andReturn().getResponse().getContentAsString();
        assertThat(check).doesNotContain(patientB.getId().toString(), hospitalB.getId().toString(), patientB.getLastName());
        // The other tenant's record cannot be revealed, used as the excluded record, or written from here.
        mvc.perform(post(ROOT + "/{id}/reveal", patientB.getId()).contextPath("/api").with(as(hospitalA, "ROLE_RECEPTIONIST")))
            .andExpect(status().isNotFound());
        mvc.perform(post(ROOT + "/check").contextPath("/api").with(as(hospitalA, "ROLE_RECEPTIONIST"))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(
                    Map.of("nationalHealthCode", CODE, "excludePatientId", patientB.getId().toString()))))
            .andExpect(status().isNotFound());
        // The same code saves at hospital A with no warning, and the two records stay unrelated.
        save(patientA, CODE, false, null, hospitalA).andExpect(status().isOk());
        assertThat(registrationsOf(patientA)).containsExactly(hospitalA.getId());
        assertThat(registrationsOf(patientB)).containsExactly(hospitalB.getId());
        // Each desk finds its own patient only.
        termSearch(CODE, hospitalA, "ROLE_RECEPTIONIST").andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].id").value(patientA.getId().toString()));
        termSearch(CODE, hospitalB, "ROLE_RECEPTIONIST").andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].id").value(patientB.getId().toString()));
    }

    @Test
    void aCodeAnotherPatientOfTheHospitalHoldsIsShownForADecisionAndNeverMergesOrLinks() throws Exception {
        save(patientA, CODE, false, null, hospitalA).andExpect(status().isOk());

        mvc.perform(post(ROOT + "/check").contextPath("/api").with(as(hospitalA, "ROLE_RECEPTIONIST"))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(
                    Map.of("nationalHealthCode", "qa-hc/0042-x", "excludePatientId", secondAtA.getId().toString()))))
            .andExpect(status().isOk()).andExpect(jsonPath("$.matches.length()").value(1))
            .andExpect(jsonPath("$.matches[0].id").value(patientA.getId().toString()))
            .andExpect(jsonPath("$.matches[0].lastName").value(patientA.getLastName()))
            .andExpect(jsonPath("$.matches[0].dateOfBirth").exists())
            .andExpect(jsonPath("$.matches[0].mrn").exists());
        // The record that already holds the code is not its own duplicate.
        mvc.perform(post(ROOT + "/check").contextPath("/api").with(as(hospitalA, "ROLE_RECEPTIONIST"))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(
                    Map.of("nationalHealthCode", CODE, "excludePatientId", patientA.getId().toString()))))
            .andExpect(status().isOk()).andExpect(jsonPath("$.matches").isEmpty());

        save(secondAtA, CODE, false, null, hospitalA).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.fieldErrors.nationalHealthCode").exists());
        save(secondAtA, CODE, true, " ", hospitalA).andExpect(status().isBadRequest());
        assertThat(jdbc.queryForObject("SELECT national_health_code FROM clinical.patients WHERE id = ?", String.class,
            secondAtA.getId())).isNull();

        save(secondAtA, CODE, true, "Twins on one card " + CODE, hospitalA).andExpect(status().isOk());
        // Two records, each its own identity and registration: nothing was merged or linked.
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM clinical.patients WHERE national_health_code_bidx = ?",
            Integer.class, BlindIndex.of(BlindIndex.Label.PATIENT_HEALTH_CODE, CODE))).isEqualTo(2);
        assertThat(patients.findByIdUnscoped(patientA.getId()).orElseThrow().getLastName()).isEqualTo(patientA.getLastName());
        assertThat(patients.findByIdUnscoped(secondAtA.getId()).orElseThrow().getLastName()).isEqualTo(secondAtA.getLastName());
        assertThat(registrationsOf(patientA)).containsExactly(hospitalA.getId());
        assertThat(registrationsOf(secondAtA)).containsExactly(hospitalA.getId());
        String auditRows = jdbc.queryForList("SELECT event_description, details FROM support.audit_event_logs"
            + " WHERE target_resource_id = ?", secondAtA.getId().toString()).toString();
        assertThat(auditRows).contains("Twins on one card").doesNotContain(CODE);
        // The desk's search then shows both, to choose from on their identity.
        termSearch(CODE, hospitalA, "ROLE_RECEPTIONIST").andExpect(jsonPath("$.length()").value(2));
    }

    @Test
    void theWholeCodeIsReadOnlyByAnIdentityEditorInScopeAndTheReadIsAudited() throws Exception {
        save(patientA, CODE, false, null, hospitalA).andExpect(status().isOk());
        mvc.perform(post(ROOT + "/{id}/reveal", patientA.getId()).contextPath("/api").with(as(hospitalA, "ROLE_RECEPTIONIST")))
            .andExpect(status().isOk()).andExpect(jsonPath("$.nationalHealthCode").value(CODE));
        assertThat(jdbc.queryForList("SELECT event_description FROM support.audit_event_logs WHERE target_resource_id = ?",
            patientA.getId().toString()).toString()).contains("Patient national health code: SHOW_FULL");
        // A role of the patient search that does not edit identity finds the patient, never the whole code.
        mvc.perform(post(ROOT + "/{id}/reveal", patientA.getId()).contextPath("/api").with(as(hospitalA, "ROLE_PHARMACIST")))
            .andExpect(status().isForbidden());
        mvc.perform(post(ROOT + "/check").contextPath("/api").with(as(hospitalA, "ROLE_PHARMACIST"))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("nationalHealthCode", CODE))))
            .andExpect(status().isForbidden());
        mvc.perform(post(ROOT + "/search").contextPath("/api").with(as(hospitalA, "ROLE_PATIENT"))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("nationalHealthCode", CODE))))
            .andExpect(status().isForbidden());
    }

    @Test
    void aCodeWhoseLookupEntryIsMissingIsStillFoundAndStillADuplicate() throws Exception {
        save(patientA, CODE, false, null, hospitalA).andExpect(status().isOk());
        jdbc.update("UPDATE clinical.patients SET national_health_code_bidx = NULL WHERE id = ?", patientA.getId());
        termSearch(CODE, hospitalA, "ROLE_RECEPTIONIST").andExpect(jsonPath("$[0].id").value(patientA.getId().toString()));
        save(secondAtA, CODE, false, null, hospitalA).andExpect(status().isBadRequest());
        // And never across tenants, by that path either.
        termSearch(CODE, hospitalB, "ROLE_RECEPTIONIST")
            .andExpect(jsonPath("$[*].id", not(hasItem(patientA.getId().toString()))));
    }

    private ResultActions termSearch(String typed, Hospital scope, String role) throws Exception {
        return mvc.perform(post("/api/patients/term-search").contextPath("/api").with(as(scope, role))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("search", typed))))
            .andExpect(status().isOk());
    }

    private ResultActions save(Patient patient, String value, boolean override, String reason, Hospital scope) throws Exception {
        var body = new LinkedHashMap<String, Object>();
        body.put("nationalHealthCode", value);
        body.put("allowNationalHealthCodeDuplicate", override);
        if (reason != null) body.put("nationalHealthCodeDuplicateReason", reason);
        return mvc.perform(patch("/api/patients/{id}", patient.getId()).contextPath("/api").with(as(scope, "ROLE_RECEPTIONIST"))
            .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)));
    }

    private List<UUID> registrationsOf(Patient patient) {
        return jdbc.queryForList("SELECT hospital_id FROM clinical.patient_hospital_registrations WHERE patient_id = ?",
            UUID.class, patient.getId());
    }

    private Organization organization(String tag) {
        return organizations.save(Organization.builder().name("Health code test " + tag).code("HC" + tag)
            .type(OrganizationType.HOSPITAL_CHAIN).active(true).build());
    }

    private Hospital hospital(Organization organization, String tag) {
        return hospitals.save(Hospital.builder().name("Health Code Hospital " + tag).code("HC" + tag).city("Ville test")
            .country("Burkina Faso").address("Test address").phoneNumber("+22670000000")
            .email(tag + "@hospital.test").organization(organization).build());
    }

    private User user(String tag) {
        return users.save(User.builder().username("hc" + tag).passwordHash("synthetic")
            .email(tag + "@example.test").firstName("Test").lastName(tag).isActive(true).build());
    }

    private Patient patient(Hospital hospital, String tag) {
        Patient patient = patients.save(Patient.builder().firstName("Test").lastName("Synthetic" + tag)
            .dateOfBirth(LocalDate.of(1990, 1, 1)).gender("F").phoneNumberPrimary("+22670000000")
            .hospitalId(hospital.getId()).organizationId(hospital.getOrganization().getId())
            .user(user("patient" + tag)).build());
        registrations.save(PatientHospitalRegistration.builder().patient(patient).hospital(hospital).mrn("HC" + tag)
            .registrationDate(LocalDate.now()).active(true).build());
        return patient;
    }

    private RequestPostProcessor as(Hospital hospital, String role) {
        return request -> {
            var authorities = List.of(new SimpleGrantedAuthority(role));
            var principal = new CustomUserDetails(actor.getId(), actor.getUsername(), actor.getPasswordHash(), true, authorities);
            var auth = new UsernamePasswordAuthenticationToken(principal, null, authorities);
            SecurityContextHolder.getContext().setAuthentication(auth);
            UUID organizationId = hospital.getOrganization().getId();
            HospitalContextHolder.setContext(HospitalContext.builder().principalUserId(actor.getId())
                .principalUsername(actor.getUsername()).activeHospitalId(hospital.getId())
                .activeOrganizationId(organizationId).permittedHospitalIds(Set.of(hospital.getId()))
                .permittedOrganizationIds(Set.of(organizationId)).build());
            request.setUserPrincipal(auth);
            return authentication(auth).postProcessRequest(request);
        };
    }
}

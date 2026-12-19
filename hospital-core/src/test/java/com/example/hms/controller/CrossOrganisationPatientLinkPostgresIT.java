package com.example.hms.controller;

import static com.example.hms.testsupport.RandomIds.withoutRandomIds;
import com.example.hms.BaseIT;
import com.example.hms.enums.OrganizationType;
import com.example.hms.model.Hospital;
import com.example.hms.model.Organization;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientHospitalRegistration;
import com.example.hms.model.PatientRecordSharingOptOut;
import com.example.hms.model.Role;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.NotificationRepository;
import com.example.hms.repository.OrganizationRepository;
import com.example.hms.repository.PatientHospitalRegistrationRepository;
import com.example.hms.repository.PatientRecordSharingOptOutRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.RoleRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.security.CustomUserDetails;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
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
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Two organisations on real PostgreSQL (Liquibase, method security, the audit and notification tables):
 * organisation A holds the patient at hospital A1 and has a second hospital A2; organisation B has hospital B1.
 * <ul>
 *   <li>B1 cannot link A's patient by id, username or e-mail, and each refusal answers exactly as a patient that
 *       does not exist;</li>
 *   <li>B1 links them on a matching identity with the patient attested present: the link is audited with the
 *       attestation and the patient is told in their portal;</li>
 *   <li>a patient who closed record sharing is refused as an unknown one;</li>
 *   <li>B1 reads the patient's contact details masked; A1 reads them whole;</li>
 *   <li>A2 links A's patient by id as before.</li>
 * </ul>
 */
@Testcontainers
@AutoConfigureMockMvc(addFilters = false)
@DisplayName("Linking a patient across organisations: identity, attestation, notice, masking")
class CrossOrganisationPatientLinkPostgresIT extends BaseIT {

    private static final String PHONE = "+22670009876";

    @Container @SuppressWarnings("resource")
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
        .withDatabaseName("hms_link_test").withUsername("hms_test_user").withPassword("hms_test_pass");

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
    @Autowired PatientRecordSharingOptOutRepository optOuts;
    @Autowired NotificationRepository notifications;
    @Autowired UserRepository users;
    @Autowired RoleRepository roles;
    @Autowired UserRoleHospitalAssignmentRepository assignments;
    @Autowired com.example.hms.repository.PatientAddressHistoryRepository addressHistory;
    @Autowired org.springframework.transaction.PlatformTransactionManager transactions;
    @Autowired com.example.hms.service.PatientHospitalRegistrationService registrationService;
    @Autowired com.example.hms.service.support.PatientOrganisationBoundary boundary;

    private Organization organisationA;
    private Organization organisationB;
    private Hospital hospitalA1;
    private Hospital hospitalA2;
    private Hospital hospitalB1;
    private User deskA1;
    private User deskA2;
    private User deskB1;
    private Patient patient;
    private User patientAccount;
    private String tag;

    @BeforeEach
    void fixtures() {
        tag = UUID.randomUUID().toString().substring(0, 8);
        organisationA = organizations.save(Organization.builder().name("Link A " + tag).code("LA" + tag)
            .type(OrganizationType.HOSPITAL_CHAIN).active(true).build());
        organisationB = organizations.save(Organization.builder().name("Link B " + tag).code("LB" + tag)
            .type(OrganizationType.HOSPITAL_CHAIN).active(true).build());
        hospitalA1 = hospital("A1" + tag, organisationA);
        hospitalA2 = hospital("A2" + tag, organisationA);
        hospitalB1 = hospital("B1" + tag, organisationB);
        Role receptionist = roles.findByCode("ROLE_RECEPTIONIST").orElseGet(() -> roles.save(Role.builder()
            .name("Receptionist").code("ROLE_RECEPTIONIST").description("link test").build()));
        deskA1 = desk("da1" + tag, hospitalA1, receptionist);
        deskA2 = desk("da2" + tag, hospitalA2, receptionist);
        deskB1 = desk("db1" + tag, hospitalB1, receptionist);
        patientAccount = users.save(User.builder().username("pt" + tag).passwordHash("synthetic")
            .email("pt" + tag + "@example.test").firstName("Awa").lastName("Test" + tag).isActive(true).build());
        patient = patients.save(Patient.builder().firstName("Awa").lastName("Test" + tag)
            .dateOfBirth(LocalDate.of(1991, 3, 4)).gender("F").phoneNumberPrimary(PHONE)
            .email("pt" + tag + "@example.test").emergencyContactName("Contact " + tag)
            .emergencyContactPhone("+22670001111").emergencyContactRelationship("Sister")
            .hospitalId(hospitalA1.getId()).organizationId(organisationA.getId()).user(patientAccount).build());
        registrations.save(PatientHospitalRegistration.builder().patient(patient).hospital(hospitalA1)
            .mrn("LA" + tag).registrationDate(LocalDate.of(2026, 1, 5)).active(true).build());
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
        HospitalContextHolder.clear();
        // Unique fixtures stay inside this disposable container; no shared or environment data.
    }

    // ── refusals ─────────────────────────────────────────────────────────────

    @Test
    @DisplayName("by id, username or e-mail across organisations: refused exactly as an unknown patient")
    void bareIdentifiersAcrossOrganisationsAnswerAsUnknown() throws Exception {
        MvcResult unknown = link(deskB1, hospitalB1, Map.of("patientId", UUID.randomUUID().toString()));
        MvcResult byId = link(deskB1, hospitalB1, Map.of("patientId", patient.getId().toString()));
        MvcResult byUsername = link(deskB1, hospitalB1, Map.of("patientUsername", patientAccount.getUsername()));
        MvcResult byEmail = link(deskB1, hospitalB1, Map.of("patientUsername", patient.getEmail()));
        MvcResult unknownUsername = link(deskB1, hospitalB1, Map.of("patientUsername", "nobody" + tag));

        assertThat(unknown.getResponse().getStatus()).isEqualTo(404);
        for (MvcResult refused : List.of(byId, byUsername, byEmail, unknownUsername)) {
            assertThat(refused.getResponse().getStatus()).isEqualTo(404);
            assertThat(comparable(refused)).isEqualTo(comparable(unknown));
            assertThat(refused.getResponse().getContentAsString())
                .doesNotContain(patient.getId().toString(), patientAccount.getUsername(), "Awa");
        }
        assertThat(registrations.findByPatientIdAndHospitalId(patient.getId(), hospitalB1.getId())).isEmpty();
    }

    @Test
    @DisplayName("an identity that does not match, or a patient who closed sharing: refused as an unknown patient")
    void mismatchOrSharingClosedAnswersAsUnknown() throws Exception {
        MvcResult unknown = link(deskB1, hospitalB1, Map.of("patientId", UUID.randomUUID().toString()));

        MvcResult wrongPhone = link(deskB1, hospitalB1, identity(Map.of("phone", "70 00 55 55")));
        MvcResult wrongBirth = link(deskB1, hospitalB1, identity(Map.of("dateOfBirth", "1991-03-05")));
        optOuts.save(PatientRecordSharingOptOut.builder().patient(patient).optedOutAt(LocalDateTime.now())
            .recordedByUserId(patientAccount.getId()).build());
        MvcResult sharingClosed = link(deskB1, hospitalB1, identity(Map.of()));

        for (MvcResult refused : List.of(wrongPhone, wrongBirth, sharingClosed)) {
            assertThat(refused.getResponse().getStatus()).isEqualTo(404);
            assertThat(comparable(refused)).isEqualTo(comparable(unknown));
        }
        assertThat(registrations.findByPatientIdAndHospitalId(patient.getId(), hospitalB1.getId())).isEmpty();
    }

    @Test
    @DisplayName("an identity without the attestation is a 400 on its field, and links nobody")
    void attestationRequired() throws Exception {
        Map<String, Object> body = identity(Map.of());
        body.put("patientPresentAttested", false);

        MvcResult refused = link(deskB1, hospitalB1, body);

        assertThat(refused.getResponse().getStatus()).isEqualTo(400);
        assertThat(refused.getResponse().getContentAsString()).contains("patientPresentAttested");
        assertThat(registrations.findByPatientIdAndHospitalId(patient.getId(), hospitalB1.getId())).isEmpty();
    }

    // ── the link ─────────────────────────────────────────────────────────────

    @Test
    @DisplayName("a matching identity, attested: linked, audited with the attestation, the patient told; contacts masked")
    void matchingIdentityLinksAuditsAndTells() throws Exception {
        MvcResult linked = link(deskB1, hospitalB1, identity(Map.of()));

        assertThat(linked.getResponse().getStatus()).isEqualTo(201);
        JsonNode answer = json.readTree(linked.getResponse().getContentAsString());
        assertThat(answer.path("patientPhone").asString()).isEqualTo("+•••••••••76");
        assertThat(answer.path("patientUsername").isMissingNode() || answer.path("patientUsername").isNull()).isTrue();
        assertThat(linked.getResponse().getContentAsString()).doesNotContain(PHONE, patientAccount.getUsername());
        assertThat(registrations.findByPatientIdAndHospitalId(patient.getId(), hospitalB1.getId())).isPresent();

        List<Map<String, Object>> audit = jdbc.queryForList(
            "SELECT event_description, details::text AS details FROM support.audit_event_logs"
                + " WHERE event_description LIKE ?", "%" + hospitalB1.getName() + "' from another organisation%");
        assertThat(audit).hasSize(1);
        String auditDetails = audit.get(0).get("details").toString();
        assertThat(auditDetails).contains("\"patientPresentAttested\"", "\"crossOrganisation\"", "PHONE");
        // The audit names what matched, never the values typed (ids stripped: a UUID may hold the digits).
        assertThat(withoutRandomIds(auditDetails)).doesNotContain("9876", "Awa");

        assertThat(notifications.findByRecipientUsernameAndReadOrderByCreatedAtDesc(patientAccount.getUsername(), false))
            .anySatisfy(n -> assertThat(n.getType()).isEqualTo("RECORD_LINKED_BY_OTHER_ORGANISATION"));

        // What B1 reads of the patient now; A1 reads it whole.
        JsonNode atB = json.readTree(read(deskB1, hospitalB1).getResponse().getContentAsString());
        assertThat(atB.path("firstName").asString()).isEqualTo("Awa");
        assertThat(atB.path("dateOfBirth").asString()).isEqualTo("1991-03-04");
        assertThat(atB.path("phoneNumberPrimary").asString()).isEqualTo("+•••••••••76");
        assertThat(atB.path("emergencyContactName").isNull() || atB.path("emergencyContactName").isMissingNode()).isTrue();
        assertThat(atB.path("username").isNull() || atB.path("username").isMissingNode()).isTrue();
        assertThat(atB.toString()).doesNotContain(PHONE, "LA" + tag, "2026-01-05", "+22670001111");
        assertThat(atB.path("mrn").asString()).isNotBlank();

        JsonNode atA = json.readTree(read(deskA1, hospitalA1).getResponse().getContentAsString());
        assertThat(atA.path("phoneNumberPrimary").asString()).isEqualTo(PHONE);
        assertThat(atA.path("emergencyContactName").asString()).isEqualTo("Contact " + tag);
        assertThat(atA.path("mrn").asString()).isEqualTo("LA" + tag);
    }

    @Test
    @DisplayName("inside the organisation: linked by id, as before, without notice")
    void sameOrganisationUnchanged() throws Exception {
        MvcResult linked = link(deskA2, hospitalA2, Map.of("patientId", patient.getId().toString()));

        assertThat(linked.getResponse().getStatus()).isEqualTo(201);
        assertThat(linked.getResponse().getContentAsString()).contains(PHONE);
        assertThat(registrations.findByPatientIdAndHospitalId(patient.getId(), hospitalA2.getId())).isPresent();
        assertThat(notifications.findByRecipientUsernameAndReadOrderByCreatedAtDesc(patientAccount.getUsername(), false))
            .noneSatisfy(n -> assertThat(n.getType()).isEqualTo("RECORD_LINKED_BY_OTHER_ORGANISATION"));
    }

    @Test
    @DisplayName("B1's change to a field of A's record outside the shared clinical data is refused by name, by PATCH "
        + "or by PUT, and nothing is written")
    void maskedContactsAreNotWrittenBack() throws Exception {
        assertThat(link(deskB1, hospitalB1, identity(Map.of())).getResponse().getStatus()).isEqualTo(201);

        Map<String, Object> patch = new LinkedHashMap<>();
        patch.put("emergencyContactName", "Someone else");
        patch.put("phoneNumberSecondary", "70001313");
        patch.put("city", "Bobo-Dioulasso");
        assertThat(refusedFields(send(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
            .patch("/api/patients/{id}", patient.getId()), patch)))
            .containsOnlyKeys("emergencyContactName", "phoneNumberSecondary", "city");

        Map<String, Object> put = replaceBody(hospitalB1);
        put.put("phoneNumberPrimary", "70001212");
        assertThat(refusedFields(replace(deskB1, hospitalB1, put))).containsOnlyKeys("phoneNumberPrimary", "city");

        Patient stored = patients.findByIdUnscoped(patient.getId()).orElseThrow();
        assertThat(stored.getPhoneNumberPrimary()).isEqualTo(PHONE);
        assertThat(stored.getPhoneNumberSecondary()).isNull();
        assertThat(stored.getEmail()).isEqualTo("pt" + tag + "@example.test");
        assertThat(stored.getEmergencyContactName()).isEqualTo("Contact " + tag);
        assertThat(stored.getEmergencyContactPhone()).isEqualTo("+22670001111");
        assertThat(stored.getCity()).isNull();
        assertThat(stored.getHospitalId()).isEqualTo(hospitalA1.getId());
        assertThat(stored.getOrganizationId()).isEqualTo(organisationA.getId());
        // B1 reads that it may not change them.
        assertThat(json.readTree(read(deskB1, hospitalB1).getResponse().getContentAsString())
            .findValue("demographicsEditable").asBoolean()).isFalse();
        // QA R109-03: and that the contacts it does not see are withheld, not missing; A1 is not told so.
        assertThat(json.readTree(read(deskB1, hospitalB1).getResponse().getContentAsString())
            .findValue("contactsWithheld").asBoolean()).isTrue();
        assertThat(json.readTree(read(deskA1, hospitalA1).getResponse().getContentAsString())
            .findValue("contactsWithheld").asBoolean()).isFalse();
        assertThat(read(deskB1, hospitalB1).getResponse().getContentAsString())
            .doesNotContain(PHONE, "+22670001111", "Contact " + tag);
    }

    @Test
    @DisplayName("B1's partial update sending back what it read passes, and changes nothing stored")
    void aPartialUpdateWithTheValuesReadPasses() throws Exception {
        assertThat(link(deskB1, hospitalB1, identity(Map.of())).getResponse().getStatus()).isEqualTo(201);

        Map<String, Object> patch = new LinkedHashMap<>();
        patch.put("firstName", "Awa");
        patch.put("dateOfBirth", "1991-03-04");
        patch.put("phoneNumberPrimary", com.example.hms.service.PatientServiceImpl.maskPhone(PHONE));
        patch.put("email", com.example.hms.service.PatientServiceImpl.maskEmail(patient.getEmail()));
        patch.put("emergencyContactName", "");
        assertThat(write(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
            .patch("/api/patients/{id}", patient.getId()), patch)).isEqualTo(200);

        Patient stored = patients.findByIdUnscoped(patient.getId()).orElseThrow();
        assertThat(stored.getPhoneNumberPrimary()).isEqualTo(PHONE);
        assertThat(stored.getEmergencyContactName()).isEqualTo("Contact " + tag);
    }

    @Test
    @DisplayName("QA R109-04: B1 sends back by PUT exactly the record it read: accepted; another organisation is refused")
    void aFullReplaceOfTheRecordAsReadPasses() throws Exception {
        assertThat(link(deskB1, hospitalB1, identity(Map.of())).getResponse().getStatus()).isEqualTo(201);
        String asRead = read(deskB1, hospitalB1).getResponse().getContentAsString();
        @SuppressWarnings("unchecked")
        Map<String, Object> put = json.readValue(asRead, Map.class);
        assertThat(put.get("organizationId")).as("the answer names B1's organisation")
            .isEqualTo(organisationB.getId().toString());

        MvcResult replaced = replace(deskB1, hospitalB1, put);
        assertThat(replaced.getResponse().getStatus()).as(replaced.getResponse().getContentAsString()).isEqualTo(200);
        Patient stored = patients.findByIdUnscoped(patient.getId()).orElseThrow();
        assertThat(stored.getOrganizationId()).isEqualTo(organisationA.getId());
        assertThat(stored.getPhoneNumberPrimary()).isEqualTo(PHONE);

        for (String other : List.of(organisationA.getId().toString(), UUID.randomUUID().toString())) {
            Map<String, Object> changed = new LinkedHashMap<>(put);
            changed.put("organizationId", other);
            assertThat(refusedFields(replace(deskB1, hospitalB1, changed))).containsOnlyKeys("organizationId");
        }
    }

    @Test
    @DisplayName("B1 sends back the masked contacts it read: accepted, nothing stored changes, both verified flags stay")
    void aFullReplaceWithTheMaskedContactsKeepsTheVerifiedRecipients() throws Exception {
        String email = patient.getEmail();
        Patient verified = patients.findByIdUnscoped(patient.getId()).orElseThrow();
        verified.setPhoneVerifiedAt(LocalDateTime.now());
        verified.setVerifiedSmsRecipient(PHONE);
        verified.setVerifiedEmailRecipient(email);
        patients.saveAndFlush(verified);
        assertThat(link(deskB1, hospitalB1, identity(Map.of())).getResponse().getStatus()).isEqualTo(201);

        Map<String, Object> put = replaceBody(hospitalB1);
        put.remove("city");
        put.put("phoneNumberPrimary", com.example.hms.service.PatientServiceImpl.maskPhone(PHONE));
        put.put("email", com.example.hms.service.PatientServiceImpl.maskEmail(email));
        assertThat(replace(deskB1, hospitalB1, put).getResponse().getStatus()).isEqualTo(200);

        Patient stored = patients.findByIdUnscoped(patient.getId()).orElseThrow();
        assertThat(stored.getPhoneNumberPrimary()).isEqualTo(PHONE);
        assertThat(stored.getEmail()).isEqualTo(email);
        assertThat(stored.getEmergencyContactPhone()).isEqualTo("+22670001111");
        assertThat(stored.getCity()).isNull();
        assertThat(stored.getVerifiedSmsRecipient()).isEqualTo(PHONE);
        assertThat(stored.getVerifiedEmailRecipient()).isEqualTo(email);
        assertThat(stored.getPhoneVerifiedAt()).isNotNull();
    }

    @Test
    @DisplayName("a field B1 reads masked or not at all: the stored value and any other get the same answer, by PUT and "
        + "PATCH, and no trace differs")
    void theStoredValueOfAFieldNotReadAnswersAsAnyOther() throws Exception {
        Patient full = patients.findByIdUnscoped(patient.getId()).orElseThrow();
        full.setPhoneNumberSecondary("+22676005678");
        full.setAddress("Secteur 12, Rue 4");
        full.setAddressLine1("Secteur 12");
        full.setAddressLine2("Rue 4");
        full.setZipCode("01 BP 1");
        patients.saveAndFlush(full);
        assertThat(link(deskB1, hospitalB1, identity(Map.of())).getResponse().getStatus()).isEqualTo(201);

        Map<String, List<String>> rightAndOther = new LinkedHashMap<>();
        rightAndOther.put("phoneNumberPrimary", List.of(PHONE, "+22670009999"));
        rightAndOther.put("phoneNumberSecondary", List.of("+22676005678", "+22676009999"));
        rightAndOther.put("email", List.of(patient.getEmail(), "other@example.test"));
        rightAndOther.put("address", List.of("Secteur 12, Rue 4", "Secteur 13"));
        rightAndOther.put("addressLine1", List.of("Secteur 12", "Secteur 13"));
        rightAndOther.put("addressLine2", List.of("Rue 4", "Rue 5"));
        rightAndOther.put("zipCode", List.of("01 BP 1", "01 BP 2"));
        rightAndOther.put("postalCode", List.of("01 BP 1", "01 BP 2"));
        rightAndOther.put("emergencyContactName", List.of("Contact " + tag, "Someone Else"));
        rightAndOther.put("emergencyContactPhone", List.of("+22670001111", "+22670002222"));
        rightAndOther.put("emergencyContactRelationship", List.of("Sister", "Brother"));
        rightAndOther.put("userId", List.of(patientAccount.getId().toString(), UUID.randomUUID().toString()));
        rightAndOther.put("organizationId", List.of(organisationA.getId().toString(), UUID.randomUUID().toString()));
        java.util.Set<String> onlyInAReplace = java.util.Set.of("address", "zipCode", "userId", "organizationId");
        Long auditRows = jdbc.queryForObject(AUDIT_ROWS, Long.class);

        for (Map.Entry<String, List<String>> field : rightAndOther.entrySet()) {
            if (!"postalCode".equals(field.getKey())) {
                List<MvcResult> answers = new java.util.ArrayList<>();
                for (String value : field.getValue()) {
                    Map<String, Object> put = replaceBody(hospitalB1);
                    put.remove("city");
                    put.put(field.getKey(), value);
                    answers.add(replace(deskB1, hospitalB1, put));
                }
                assertSameRefusal(field.getKey(), answers);
            }
            if (!onlyInAReplace.contains(field.getKey())) {
                List<MvcResult> answers = new java.util.ArrayList<>();
                for (String value : field.getValue()) {
                    answers.add(send(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .patch("/api/patients/{id}", patient.getId()), Map.of(field.getKey(), value)));
                }
                assertSameRefusal(field.getKey(), answers);
            }
        }
        assertThat(jdbc.queryForObject(AUDIT_ROWS, Long.class))
            .as("a refused write leaves no update row, whatever was sent").isEqualTo(auditRows);
    }

    private static final String AUDIT_ROWS =
        "select count(*) from support.audit_event_logs where event_description like 'Patient demographics%'";

    private void assertSameRefusal(String field, List<MvcResult> answers) throws Exception {
        assertThat(refusedFields(answers.get(0))).as(field).containsOnlyKeys(field);
        assertThat(comparable(answers.get(0))).as(field).isEqualTo(comparable(answers.get(1)));
    }

    @Test
    @DisplayName("B1 cannot give A's record another sign-in account, nor change its identity or standing, by PUT")
    void anotherOrganisationKeepsTheRecordsAccount() throws Exception {
        assertThat(link(deskB1, hospitalB1, identity(Map.of())).getResponse().getStatus()).isEqualTo(201);
        User unlinked = users.save(User.builder().username("nb" + tag).passwordHash("synthetic")
            .email("nb" + tag + "@example.test").firstName("New").lastName("Account").isActive(true).build());

        Map<String, Object> put = replaceBody(hospitalB1);
        put.remove("city");
        put.put("userId", unlinked.getId().toString());
        put.put("firstName", "Other");
        put.put("active", false);
        assertThat(refusedFields(replace(deskB1, hospitalB1, put))).containsOnlyKeys("userId", "firstName", "active");

        Patient stored = patients.findByIdUnscoped(patient.getId()).orElseThrow();
        assertThat(stored.getUser().getId()).isEqualTo(patientAccount.getId());
        assertThat(stored.getFirstName()).isEqualTo("Awa");
        assertThat(stored.isActive()).isTrue();
        assertThat(patients.existsByUserId(unlinked.getId())).isFalse();
    }

    @Test
    @DisplayName("whose record it is fails closed: only a confirmed home is the caller's, an unknown id is not")
    void onlyAConfirmedHomeIsTheCallers() {
        UUID nobody = UUID.randomUUID();
        Patient homeless = legacyPatient("R", null);
        assertThat(boundary.foreignAmong(Set.of(patient.getId(), nobody, homeless.getId()), hospitalA2.getId()))
            .containsExactlyInAnyOrder(nobody, homeless.getId());
        assertThat(boundary.foreignAmong(Set.of(patient.getId()), hospitalB1.getId())).containsExactly(patient.getId());
        assertThat(boundary.foreignAmong(Set.of(patient.getId()), null)).containsExactly(patient.getId());
    }

    @Test
    @DisplayName("the home organisation's full replace still checks the contacts it writes")
    void theHomeOrganisationsContactsAreStillChecked() throws Exception {
        Map<String, Object> invalid = replaceBody(hospitalA1);
        invalid.put("phoneNumberPrimary", "not a phone");
        MvcResult refused = replace(deskA1, hospitalA1, invalid);
        assertThat(refused.getResponse().getStatus()).isEqualTo(400);
        assertThat(refused.getResponse().getContentAsString()).contains("phoneNumberPrimary");

        Map<String, Object> blank = replaceBody(hospitalA1);
        blank.remove("phoneNumberPrimary");
        assertThat(replace(deskA1, hospitalA1, blank).getResponse().getStatus()).isEqualTo(400);

        Map<String, Object> valid = replaceBody(hospitalA1);
        valid.put("phoneNumberPrimary", "70001212");
        assertThat(replace(deskA1, hospitalA1, valid).getResponse().getStatus()).isEqualTo(200);
        assertThat(patients.findByIdUnscoped(patient.getId()).orElseThrow().getPhoneNumberPrimary())
            .isEqualTo("+22670001212");
    }

    @Test
    @DisplayName("B1 reads the patient's previous addresses without the street")
    void previousAddressesReachAnotherOrganisationWithoutTheStreet() throws Exception {
        addressHistory.saveAndFlush(com.example.hms.model.PatientAddressHistory.builder()
            .patient(patients.findByIdUnscoped(patient.getId()).orElseThrow())
            .address("12 Old Street " + tag).city("Koudougou").country("Burkina Faso").build());
        assertThat(link(deskB1, hospitalB1, identity(Map.of())).getResponse().getStatus()).isEqualTo(201);

        MvcResult atB = history(deskB1, hospitalB1);
        assertThat(atB.getResponse().getContentAsString()).contains("Koudougou").doesNotContain("Old Street");
        MvcResult atA = history(deskA1, hospitalA1);
        assertThat(atA.getResponse().getContentAsString()).contains("12 Old Street " + tag);
    }

    private MvcResult history(User desk, Hospital hospital) throws Exception {
        MvcResult result = mvc.perform(get("/api/patients/{id}/address-history", patient.getId()).contextPath("/api")
                .param("hospitalId", hospital.getId().toString()).with(as(desk, hospital)))
            .andReturn();
        SecurityContextHolder.clearContext();
        HospitalContextHolder.clear();
        assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString()).isEqualTo(200);
        return result;
    }

    private Map<String, Object> replaceBody(Hospital hospital) {
        Map<String, Object> put = new LinkedHashMap<>();
        put.put("firstName", "Awa");
        put.put("lastName", "Test" + tag);
        put.put("dateOfBirth", "1991-03-04");
        put.put("gender", "F");
        put.put("phoneNumberPrimary", com.example.hms.service.PatientServiceImpl.maskPhone(PHONE));
        put.put("city", "Bobo-Dioulasso");
        if (hospital == hospitalA1) {
            // The home organisation reads both in clear, and names the account its replace keeps.
            put.put("phoneNumberPrimary", PHONE);
            put.put("userId", patientAccount.getId().toString());
        }
        put.put("hospitalId", hospital.getId().toString());
        return put;
    }

    private MvcResult replace(User desk, Hospital hospital, Map<String, Object> body) throws Exception {
        MvcResult result = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .put("/api/patients/{id}", patient.getId()).contextPath("/api")
                .param("hospitalId", hospital.getId().toString()).with(as(desk, hospital))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)))
            .andReturn();
        SecurityContextHolder.clearContext();
        HospitalContextHolder.clear();
        return result;
    }

    @Test
    @DisplayName("a record without a home hospital keeps its organisation stamp, or its earlier registration, as home")
    void aLinkNeverTakesOverAnExistingHome() throws Exception {
        Patient stampedOnly = legacyPatient("S", organisationA.getId());
        Patient registeredOnly = legacyPatient("R", null);
        registrations.save(PatientHospitalRegistration.builder().patient(registeredOnly).hospital(hospitalA1)
            .mrn("LR" + tag).registrationDate(LocalDate.of(2025, 6, 1)).active(true).build());

        for (Patient legacy : List.of(stampedOnly, registeredOnly)) {
            Map<String, Object> body = identity(Map.of("patientId", legacy.getId().toString(),
                "lastName", legacy.getLastName(), "phone", legacy.getPhoneNumberPrimary()));
            assertThat(link(deskB1, hospitalB1, body).getResponse().getStatus()).as(legacy.getLastName())
                .isEqualTo(201);
            Patient stored = patients.findByIdUnscoped(legacy.getId()).orElseThrow();
            // The stamp stays the home; a record known only by its earlier registration is given that hospital.
            assertThat(stored.getHospitalId()).as(legacy.getLastName())
                .isEqualTo(legacy == registeredOnly ? hospitalA1.getId() : null);
            assertThat(stored.getOrganizationId()).as(legacy.getLastName()).isEqualTo(organisationA.getId());
            MvcResult atB = mvc.perform(get("/api/patients/{id}", legacy.getId()).contextPath("/api")
                    .param("hospitalId", hospitalB1.getId().toString()).with(as(deskB1, hospitalB1)))
                .andReturn();
            SecurityContextHolder.clearContext();
            HospitalContextHolder.clear();
            assertThat(atB.getResponse().getStatus()).isEqualTo(200);
            assertThat(atB.getResponse().getContentAsString()).as(legacy.getLastName())
                .doesNotContain(legacy.getPhoneNumberPrimary());
        }
    }

    @Test
    @DisplayName("removing the registration a home was read from does not hand the record to another organisation")
    void removingTheFirstRegistrationKeepsTheHome() throws Exception {
        Patient legacy = legacyPatient("R", null);
        PatientHospitalRegistration first = registrations.save(PatientHospitalRegistration.builder().patient(legacy)
            .hospital(hospitalA1).mrn("LR" + tag).registrationDate(LocalDate.of(2025, 6, 1)).active(true).build());
        registrations.save(PatientHospitalRegistration.builder().patient(legacy).hospital(hospitalB1)
            .mrn("LS" + tag).registrationDate(LocalDate.of(2026, 2, 1)).active(true).build());

        MvcResult removed = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .delete("/api/registrations/{id}", first.getId()).contextPath("/api").with(as(deskA1, hospitalA1)))
            .andReturn();
        SecurityContextHolder.clearContext();
        HospitalContextHolder.clear();
        assertThat(removed.getResponse().getStatus()).as(removed.getResponse().getContentAsString()).isEqualTo(204);

        Patient stored = patients.findByIdUnscoped(legacy.getId()).orElseThrow();
        assertThat(stored.getHospitalId()).isEqualTo(hospitalA1.getId());
        assertThat(stored.getOrganizationId()).isEqualTo(organisationA.getId());
        MvcResult atB = mvc.perform(get("/api/patients/{id}", legacy.getId()).contextPath("/api")
                .param("hospitalId", hospitalB1.getId().toString()).with(as(deskB1, hospitalB1)))
            .andReturn();
        SecurityContextHolder.clearContext();
        HospitalContextHolder.clear();
        assertThat(atB.getResponse().getStatus()).isEqualTo(200);
        assertThat(atB.getResponse().getContentAsString()).doesNotContain(legacy.getPhoneNumberPrimary());
    }

    @Test
    @DisplayName("two hospitals linking a record without a home at once: the first keeps it, the second waits")
    void concurrentLinksGiveTheHomeOnce() throws Exception {
        Patient homeless = legacyPatient("R", null);
        java.util.concurrent.CountDownLatch firstLinked = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch secondLinked = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch commitFirst = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch commitSecond = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var first = pool.submit(() -> linkHeldOpen(deskA1, hospitalA1, homeless, firstLinked, commitFirst));
            assertThat(firstLinked.await(30, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            var second = pool.submit(() -> linkHeldOpen(deskB1, hospitalB1, homeless, secondLinked, commitSecond));
            // The second link waits on the record while the first is open; it is let through either way.
            boolean secondRanAlongside = secondLinked.await(3, java.util.concurrent.TimeUnit.SECONDS);
            commitFirst.countDown();
            first.get(30, java.util.concurrent.TimeUnit.SECONDS);
            commitSecond.countDown();
            second.get(30, java.util.concurrent.TimeUnit.SECONDS);
            assertThat(secondRanAlongside).as("the second link ran while the first was open").isFalse();
        } finally {
            commitFirst.countDown();
            commitSecond.countDown();
            pool.shutdownNow();
        }

        Patient stored = patients.findByIdUnscoped(homeless.getId()).orElseThrow();
        assertThat(stored.getHospitalId()).isEqualTo(hospitalA1.getId());
        assertThat(stored.getOrganizationId()).isEqualTo(organisationA.getId());
        assertThat(registrations.existsByPatientIdAndHospitalId(homeless.getId(), hospitalB1.getId())).isTrue();
    }

    /** Links {@code patient} at {@code hospital} in a transaction kept open until {@code commit} opens. */
    private Void linkHeldOpen(User desk, Hospital hospital, Patient patient,
                              java.util.concurrent.CountDownLatch linked,
                              java.util.concurrent.CountDownLatch commit) throws Exception {
        Map<String, Object> body = identity(Map.of("patientId", patient.getId().toString(),
            "lastName", patient.getLastName(), "phone", patient.getPhoneNumberPrimary()));
        body.put("hospitalId", hospital.getId().toString());
        var request = json.convertValue(body, com.example.hms.payload.dto.PatientHospitalRegistrationRequestDTO.class);
        try {
            as(desk, hospital).postProcessRequest(new org.springframework.mock.web.MockHttpServletRequest());
            new org.springframework.transaction.support.TransactionTemplate(transactions).executeWithoutResult(tx -> {
                registrationService.registerPatient(request);
                linked.countDown();
                try {
                    commit.await(30, java.util.concurrent.TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            });
            return null;
        } finally {
            SecurityContextHolder.clearContext();
            HospitalContextHolder.clear();
        }
    }

    private Patient legacyPatient(String suffix, UUID organisationId) {
        String digits = suffix.equals("S") ? "70005501" : "70005502";
        User account = users.save(User.builder().username("lg" + suffix + tag).passwordHash("synthetic")
            .email("lg" + suffix + tag + "@example.test").firstName("Awa").lastName("Legacy" + suffix + tag)
            .isActive(true).build());
        return patients.save(Patient.builder().user(account).firstName("Awa").lastName("Legacy" + suffix + tag)
            .dateOfBirth(LocalDate.of(1991, 3, 4)).gender("F").phoneNumberPrimary("+226" + digits)
            .email("legacy" + suffix + tag + "@example.test").organizationId(organisationId).build());
    }

    /** The request as B1's desk, answered as it is. */
    private MvcResult send(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request,
                           Map<String, Object> body) throws Exception {
        MvcResult result = mvc.perform(request.contextPath("/api")
                .param("hospitalId", hospitalB1.getId().toString()).with(as(deskB1, hospitalB1))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)))
            .andReturn();
        SecurityContextHolder.clearContext();
        HospitalContextHolder.clear();
        return result;
    }

    /** A 400 naming its fields: each field's reason. */
    private Map<String, String> refusedFields(MvcResult result) throws Exception {
        String body = result.getResponse().getContentAsString();
        assertThat(result.getResponse().getStatus()).as(body).isEqualTo(400);
        Map<String, String> fields = new LinkedHashMap<>();
        for (var e : json.readTree(body).path("fieldErrors").properties()) {
            fields.put(e.getKey(), e.getValue().asString());
        }
        return fields;
    }

    private int write(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request,
                      Map<String, Object> body) throws Exception {
        MvcResult result = mvc.perform(request.contextPath("/api")
                .param("hospitalId", hospitalB1.getId().toString()).with(as(deskB1, hospitalB1))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)))
            .andReturn();
        SecurityContextHolder.clearContext();
        HospitalContextHolder.clear();
        assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString()).isEqualTo(200);
        return result.getResponse().getStatus();
    }

    // ── the registration form's match ────────────────────────────────────────

    @Test
    @DisplayName("the registration form's match: another organisation's record only on its full identity, else no match")
    void registrationMatchAcrossOrganisations() throws Exception {
        String noMatch = match(deskB1, hospitalB1, Map.of("phone", "70 00 44 44"));
        assertThat(noMatch).isEqualTo("[]");

        // A contact alone, or an identity still being typed: the answer for a number nobody holds.
        assertThat(match(deskB1, hospitalB1, Map.of("phone", "70 00 98 76"))).isEqualTo(noMatch);
        assertThat(match(deskB1, hospitalB1, Map.of("email", patient.getEmail()))).isEqualTo(noMatch);
        assertThat(match(deskB1, hospitalB1, Map.of("phone", "70 00 98 76", "firstName", "AWA")))
            .isEqualTo(noMatch);
        // A complete identity that is not the record's: the same answer, counted against the desk.
        assertThat(match(deskB1, hospitalB1, matchIdentity(Map.of("lastName", "Other" + tag)))).isEqualTo(noMatch);
        assertThat(match(deskB1, hospitalB1, matchIdentity(Map.of("dateOfBirth", "1991-03-05")))).isEqualTo(noMatch);
        // Counted against the desk's duplicate-check budget, whatever was typed; not written as refusals.
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM support.audit_event_logs WHERE user_id = ?"
            + " AND event_description = 'Patient link refused at the desk'", Integer.class, deskB1.getId()))
            .isZero();

        // The full identity: the record is proposed, masked.
        String found = match(deskB1, hospitalB1, matchIdentity(Map.of()));
        assertThat(found).contains(patient.getId().toString(), "\"sameIdentity\":true")
            .doesNotContain(PHONE, patient.getEmail());

        // A patient who closed sharing is not proposed to another organisation.
        optOuts.save(PatientRecordSharingOptOut.builder().patient(patient).optedOutAt(LocalDateTime.now())
            .recordedByUserId(patientAccount.getId()).build());
        assertThat(match(deskB1, hospitalB1, matchIdentity(Map.of()))).isEqualTo(noMatch);

        // Inside the organisation the phone alone finds the record, as before.
        assertThat(match(deskA2, hospitalA2, Map.of("phone", "70 00 98 76"))).contains(patient.getId().toString());
    }

    @Test
    @DisplayName("QA R109-01: a number whose national part starts with 00: the match proposes what the link accepts")
    void matchAndLinkAgreeOnANumberStartingWithZeroZero() throws Exception {
        // Fictional patient and number.
        User account = users.save(User.builder().username("rz" + tag).passwordHash("synthetic")
            .email("rz" + tag + "@example.test").firstName("Rasmata").lastName("Fictive" + tag).isActive(true)
            .build());
        Patient holder = patients.save(Patient.builder().user(account).firstName("Rasmata").lastName("Fictive" + tag)
            .dateOfBirth(LocalDate.of(1990, 6, 1)).gender("F").phoneNumberPrimary("+22600123456")
            .hospitalId(hospitalA1.getId()).organizationId(organisationA.getId()).build());
        registrations.save(PatientHospitalRegistration.builder().patient(holder).hospital(hospitalA1)
            .mrn("LZ" + tag).registrationDate(LocalDate.of(2026, 1, 5)).active(true).build());
        Map<String, Object> typed = new LinkedHashMap<>();
        typed.put("firstName", "Rasmata");
        typed.put("lastName", "Fictive" + tag);
        typed.put("dateOfBirth", "1990-06-01");
        typed.put("phone", "+226 00 12 34 56");

        assertThat(match(deskB1, hospitalB1, typed)).as("the registration form's duplicate check")
            .contains(holder.getId().toString(), "\"sameIdentity\":true");
        // Inside the organisation the phone alone finds it, too.
        assertThat(match(deskA2, hospitalA2, Map.of("phone", "+226 00 12 34 56"))).contains(holder.getId().toString());

        Map<String, Object> linkBody = new LinkedHashMap<>(typed);
        linkBody.put("patientId", holder.getId().toString());
        linkBody.put("patientPresentAttested", true);
        assertThat(link(deskB1, hospitalB1, linkBody).getResponse().getStatus()).as("the link").isEqualTo(201);
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private Map<String, Object> matchIdentity(Map<String, Object> overrides) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("phone", "70 00 98 76");
        body.put("firstName", "AWA");
        body.put("lastName", "test" + tag);
        body.put("dateOfBirth", "1991-03-04");
        body.putAll(overrides);
        return body;
    }

    private String match(User desk, Hospital hospital, Map<String, ?> body) throws Exception {
        MvcResult result = mvc.perform(post("/api/patients/registration-match").contextPath("/api")
                .param("hospitalId", hospital.getId().toString()).with(as(desk, hospital))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)))
            .andReturn();
        SecurityContextHolder.clearContext();
        HospitalContextHolder.clear();
        assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString()).isEqualTo(200);
        return result.getResponse().getContentAsString();
    }

    private Map<String, Object> identity(Map<String, Object> overrides) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("patientId", patient.getId().toString());
        body.put("firstName", "AWA");
        body.put("lastName", "test" + tag);
        body.put("dateOfBirth", "1991-03-04");
        body.put("phone", "70 00 98 76");
        body.put("patientPresentAttested", true);
        body.putAll(overrides);
        return body;
    }

    private MvcResult link(User desk, Hospital hospital, Map<String, ?> body) throws Exception {
        Map<String, Object> withHospital = new LinkedHashMap<>(body);
        withHospital.put("hospitalId", hospital.getId().toString());
        MvcResult result = mvc.perform(post("/api/registrations").contextPath("/api").with(as(desk, hospital))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(withHospital)))
            .andReturn();
        SecurityContextHolder.clearContext();
        HospitalContextHolder.clear();
        return result;
    }

    private MvcResult read(User desk, Hospital hospital) throws Exception {
        MvcResult result = mvc.perform(get("/api/patients/{id}", patient.getId()).contextPath("/api")
                .param("hospitalId", hospital.getId().toString()).with(as(desk, hospital)))
            .andReturn();
        assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString()).isEqualTo(200);
        SecurityContextHolder.clearContext();
        HospitalContextHolder.clear();
        return result;
    }

    /** The answer without what differs by construction between two requests (time, path). */
    private String comparable(MvcResult result) throws Exception {
        return result.getResponse().getContentAsString()
            .replaceAll("\"timestamp\"\\s*:\\s*\"[^\"]*\"", "")
            .replaceAll("\"(path|traceId|correlationId|requestId)\"\\s*:\\s*\"[^\"]*\"", "");
    }

    private Hospital hospital(String code, Organization organisation) {
        return hospitals.save(Hospital.builder().name("Link Hospital " + code).code("LK" + code).city("Ouagadougou")
            .country("Burkina Faso").address("Test address").phoneNumber("+22670000000")
            .email(code + "@hospital.test").organization(organisation).build());
    }

    private User desk(String username, Hospital hospital, Role role) {
        User user = users.save(User.builder().username(username).passwordHash("synthetic")
            .email(username + "@example.test").firstName("Desk").lastName(username).isActive(true).build());
        assignments.save(UserRoleHospitalAssignment.builder().user(user).role(role).hospital(hospital)
            .assignmentCode("LK" + username).description("link test").startDate(LocalDate.now())
            .assignedAt(LocalDateTime.now()).active(true).build());
        return user;
    }

    private RequestPostProcessor as(User caller, Hospital hospital) {
        return request -> {
            var authorities = List.of(new SimpleGrantedAuthority("ROLE_RECEPTIONIST"));
            var principal = new CustomUserDetails(caller.getId(), caller.getUsername(), caller.getPasswordHash(), true,
                authorities);
            var auth = new UsernamePasswordAuthenticationToken(principal, null, authorities);
            SecurityContextHolder.getContext().setAuthentication(auth);
            UUID organisationId = hospital.getOrganization().getId();
            HospitalContextHolder.setContext(HospitalContext.builder().principalUserId(caller.getId())
                .principalUsername(caller.getUsername()).activeHospitalId(hospital.getId())
                .activeOrganizationId(organisationId).permittedHospitalIds(Set.of(hospital.getId()))
                .permittedOrganizationIds(Set.of(organisationId)).build());
            request.setUserPrincipal(auth);
            return authentication(auth).postProcessRequest(request);
        };
    }
}

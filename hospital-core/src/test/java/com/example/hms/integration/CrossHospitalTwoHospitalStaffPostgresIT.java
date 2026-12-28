package com.example.hms.integration;

import com.example.hms.model.PatientFamilyHistory;
import com.example.hms.repository.FamilyHistoryRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.JsonNode;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * Staff who work at hospital A AND hospital B, through the real filters and a real database: a
 * request acts at the hospital it selected ({@code X-Hospital-Id}) and at no other. Acting at B,
 * a doctor of both is answered exactly as a colleague who works at B alone: A's patient is not
 * found, a hospital id naming A is refused, nothing of A is written or deleted. Acting at A they
 * reach it all; with no hospital selected, the id the request carries still names the hospital;
 * and a patient B registered too is read at B as before.
 */
@DisplayName("Staff of two hospitals act at the one they selected")
class CrossHospitalTwoHospitalStaffPostgresIT extends CrossHospitalPostgresSupport {

    @Autowired private FamilyHistoryRepository familyHistories;

    /** B's doctor and B's administrator, who hold the same role at A as well. */
    private Staff doctorAtB;
    private Staff doctorAtA;
    private Staff adminAtB;
    private Staff adminAtA;
    /** A colleague who works at B alone: the answer the staff of both get while acting at B. */
    private Staff nurseOfBAlone;

    @BeforeEach
    void twoOfBsStaffAlsoWorkAtA() {
        doctorAtB = atB.get(StaffRole.DOCTOR);
        assign(doctorAtB.user(), hospitalA, StaffRole.DOCTOR.code);
        doctorAtA = new Staff(StaffRole.DOCTOR, doctorAtB.user(), hospitalA, doctorAtB.token());
        adminAtB = atB.get(StaffRole.ADMIN);
        assign(adminAtB.user(), hospitalA, StaffRole.ADMIN.code);
        adminAtA = new Staff(StaffRole.ADMIN, adminAtB.user(), hospitalA, adminAtB.token());
        nurseOfBAlone = atB.get(StaffRole.NURSE);
    }

    @AfterEach
    void removeFamilyHistories() {
        jdbc.update("DELETE FROM clinical.patient_family_history WHERE patient_id = ?", patient.getId());
    }

    @Test
    @DisplayName("acting at B, A's patient is not found, exactly as an unknown id and as for a colleague of B alone")
    void actingAtBTheOtherHospitalsPatientIsUnknown() throws Exception {
        UUID unknown = UUID.randomUUID();
        for (String path : new String[] {"/patients/{id}", "/medical-history/patient/{id}/family"}) {
            MvcResult ofA = mvc.perform(get(path, patient.getId()).with(reading(doctorAtB))).andReturn();
            MvcResult missing = mvc.perform(get(path, unknown).with(reading(doctorAtB))).andReturn();
            MvcResult colleague = mvc.perform(get(path, patient.getId()).with(reading(nurseOfBAlone))).andReturn();

            assertThat(ofA.getResponse().getStatus()).as(path + ": " + ofA.getResponse().getContentAsString())
                .isEqualTo(404);
            assertThat(shape(ofA, patient.getId())).as(path).isEqualTo(shape(missing, unknown));
            assertThat(shape(ofA, patient.getId())).as(path).isEqualTo(shape(colleague, patient.getId()));
            assertThat(ofA.getResponse().getContentAsString()).as(path)
                .doesNotContain(patient.getLastName(), mrnAtA);
        }
    }

    @Test
    @DisplayName("acting at A, the same doctor reads A's patient")
    void actingAtATheSameDoctorReadsThePatient() throws Exception {
        MvcResult chart = mvc.perform(get("/patients/{id}", patient.getId()).with(reading(doctorAtA))).andReturn();
        MvcResult family = mvc.perform(get("/medical-history/patient/{id}/family", patient.getId())
            .with(reading(doctorAtA))).andReturn();

        assertThat(chart.getResponse().getStatus()).as(chart.getResponse().getContentAsString()).isEqualTo(200);
        assertThat(chart.getResponse().getContentAsString()).contains(patient.getLastName());
        assertThat(family.getResponse().getStatus()).as(family.getResponse().getContentAsString()).isEqualTo(200);
    }

    @Test
    @DisplayName("acting at B, a hospitalId naming A is refused (403, OTHER_HOSPITAL): in the query and in a body")
    void actingAtBAnIdNamingTheOtherHospitalIsRefused() throws Exception {
        MvcResult read = mvc.perform(get("/patients/{id}", patient.getId())
            .param("hospitalId", hospitalA.getId().toString()).with(reading(doctorAtB))).andReturn();

        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("patientId", patient.getId());
        entry.put("hospitalId", hospitalA.getId());
        entry.put("recordedDate", LocalDate.now().toString());
        entry.put("relationship", "Mother");
        entry.put("conditionDisplay", "Hypertension");
        MvcResult write = mvc.perform(post("/medical-history/family").with(as(doctorAtB))
            .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(entry))).andReturn();

        for (MvcResult refused : new MvcResult[] {read, write}) {
            assertThat(refused.getResponse().getStatus()).as(refused.getResponse().getContentAsString())
                .isEqualTo(403);
            assertThat(json.readTree(refused.getResponse().getContentAsString()).path("reason").asText())
                .isEqualTo("OTHER_HOSPITAL");
            assertThat(refused.getResponse().getContentAsString()).doesNotContain(patient.getLastName(), mrnAtA);
        }
        assertThat(familyHistories.findByPatient_IdOrderByRecordedDateDesc(patient.getId())).isEmpty();
    }

    @Test
    @DisplayName("with no hospital selected, the hospitalId the request carries still names the hospital acted at")
    void withNoHospitalSelectedTheIdNamesTheHospital() throws Exception {
        RequestPostProcessor noneSelected = request -> {
            request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer " + doctorAtB.token());
            return request;
        };

        MvcResult atA = mvc.perform(get("/patients/{id}", patient.getId())
            .param("hospitalId", hospitalA.getId().toString()).with(noneSelected)).andReturn();
        MvcResult atB = mvc.perform(get("/patients/{id}", patient.getId())
            .param("hospitalId", hospitalB.getId().toString()).with(noneSelected)).andReturn();

        assertThat(atA.getResponse().getStatus()).as(atA.getResponse().getContentAsString()).isEqualTo(200);
        assertThat(atB.getResponse().getStatus()).as(atB.getResponse().getContentAsString()).isEqualTo(404);
    }

    @Test
    @DisplayName("acting at B, an administrator of both cannot delete A's patient: not found, and the patient remains")
    void actingAtBTheOtherHospitalsPatientIsNotDeleted() throws Exception {
        UUID unknown = UUID.randomUUID();

        MvcResult ofA = mvc.perform(delete("/patients/{id}", patient.getId()).with(as(adminAtB))).andReturn();
        MvcResult missing = mvc.perform(delete("/patients/{id}", unknown).with(as(adminAtB))).andReturn();

        assertThat(ofA.getResponse().getStatus()).as(ofA.getResponse().getContentAsString()).isEqualTo(404);
        assertThat(shape(ofA, patient.getId())).isEqualTo(shape(missing, unknown));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM clinical.patients WHERE id = ?", Long.class,
            patient.getId())).isEqualTo(1L);
        // The same administrator, acting at A, still reads the patient they administer there.
        MvcResult chart = mvc.perform(get("/patients/{id}", patient.getId()).with(reading(adminAtA))).andReturn();
        assertThat(chart.getResponse().getStatus()).as(chart.getResponse().getContentAsString()).isEqualTo(200);
    }

    @Test
    @DisplayName("a patient B registered too: acting at B, the staff of both read what a colleague of B alone reads")
    void aPatientOfBothHospitalsIsReadAtBAsByAColleagueOfBAlone() throws Exception {
        registerAtB();
        familyHistories.save(PatientFamilyHistory.builder()
            .patient(patient).hospital(hospitalA).recordedDate(LocalDate.now())
            .relationship("Mother").conditionDisplay("Hypertension notee a A " + tag).build());

        MvcResult chart = mvc.perform(get("/patients/{id}", patient.getId()).with(reading(doctorAtB))).andReturn();
        MvcResult ofBoth = mvc.perform(get("/medical-history/patient/{id}/family", patient.getId())
            .with(reading(doctorAtB))).andReturn();
        MvcResult colleague = mvc.perform(get("/medical-history/patient/{id}/family", patient.getId())
            .with(reading(nurseOfBAlone))).andReturn();
        MvcResult atA = mvc.perform(get("/medical-history/patient/{id}/family", patient.getId())
            .with(reading(doctorAtA))).andReturn();

        assertThat(chart.getResponse().getStatus()).as(chart.getResponse().getContentAsString()).isEqualTo(200);
        assertThat(ofBoth.getResponse().getStatus()).as(ofBoth.getResponse().getContentAsString()).isEqualTo(200);
        assertThat(colleague.getResponse().getStatus()).isEqualTo(200);
        assertThat(json.readTree(ofBoth.getResponse().getContentAsString()))
            .as("holding a role at A as well opens nothing more of A's rows at B")
            .isEqualTo(json.readTree(colleague.getResponse().getContentAsString()));
        assertThat(atA.getResponse().getContentAsString()).as("at A, A's own row is shown")
            .contains("Hypertension notee a A " + tag);
    }

    @Test
    @DisplayName("acting at B, an administrator of both reads and changes no account or role held at A alone")
    void actingAtBTheOtherHospitalsStaffAreNotAdministered() throws Exception {
        Staff nurseOfA = atA.get(StaffRole.NURSE);
        Staff billingOfA = atA.get(StaffRole.BILLING);
        UUID nurseId = nurseOfA.user().getId();
        UUID nurseRow = assignments.findByUserIdAndHospitalIdAndRole_CodeIgnoreCaseAndActiveTrue(
            nurseId, hospitalA.getId(), StaffRole.NURSE.code).orElseThrow().getId();
        String firstName = nurseOfA.user().getFirstName();

        MvcResult account = mvc.perform(get("/users/{id}", nurseId).with(reading(adminAtB))).andReturn();
        MvcResult role = mvc.perform(get("/assignments/{id}", nurseRow).with(reading(adminAtB))).andReturn();
        MvcResult edit = mvc.perform(put("/users/{id}", nurseId).with(as(adminAtB))
            .contentType(MediaType.APPLICATION_JSON).content("{\"firstName\":\"Changed\",\"lastName\":\"Elsewhere\"}"))
            .andReturn();
        MvcResult switchOff = mvc.perform(patch("/assignments/{id}/deactivate", nurseRow).with(as(adminAtB))).andReturn();
        MvcResult removal = mvc.perform(delete("/users/{id}", billingOfA.user().getId()).with(as(adminAtB))).andReturn();
        MvcResult directory = mvc.perform(get("/users").param("size", "200").with(reading(adminAtB))).andReturn();
        MvcResult colleagues = mvc.perform(get("/users/chat-recipients").with(reading(adminAtB))).andReturn();

        for (MvcResult refused : java.util.List.of(account, role, edit, switchOff, removal)) {
            assertThat(refused.getResponse().getStatus())
                .as(refused.getRequest().getMethod() + " " + refused.getRequest().getRequestURI()
                    + ": " + refused.getResponse().getContentAsString())
                .isIn(403, 404);
        }
        assertThat(jdbc.queryForObject("SELECT first_name FROM security.users WHERE id = ?", String.class, nurseId))
            .isEqualTo(firstName);
        assertThat(jdbc.queryForObject("SELECT is_active FROM security.user_role_hospital_assignment WHERE id = ?",
            Boolean.class, nurseRow)).isTrue();
        assertThat(jdbc.queryForObject("SELECT is_deleted FROM security.users WHERE id = ?", Boolean.class,
            billingOfA.user().getId())).isFalse();
        assertThat(directory.getResponse().getStatus()).as(directory.getResponse().getContentAsString()).isEqualTo(200);
        assertThat(directory.getResponse().getContentAsString())
            .as("the directory at B lists nobody of A alone").doesNotContain(nurseId.toString());
        assertThat(colleagues.getResponse().getStatus()).isEqualTo(200);
        assertThat(colleagues.getResponse().getContentAsString())
            .as("the colleagues offered at B are B's").doesNotContain(nurseId.toString())
            .contains(nurseOfBAlone.user().getId().toString());

        // Acting at A, the same administrator administers A's staff.
        MvcResult atHome = mvc.perform(get("/users/{id}", nurseId).with(reading(adminAtA))).andReturn();
        assertThat(atHome.getResponse().getStatus()).as(atHome.getResponse().getContentAsString()).isEqualTo(200);
    }

    @Test
    @DisplayName("acting at B, an administrator of both grants no role at A: one hospital or a list of them")
    void actingAtBNoRoleIsGrantedAtTheOtherHospital() throws Exception {
        UUID nurseOfB = nurseOfBAlone.user().getId();
        UUID labOfB = atB.get(StaffRole.LAB).user().getId();

        MvcResult several = mvc.perform(post("/assignments/multi-scope").with(as(adminAtB))
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"userId\":\"" + nurseOfB + "\",\"roleName\":\"ROLE_NURSE\",\"hospitalIds\":[\""
                + hospitalA.getId() + "\"],\"sendNotifications\":false}")).andReturn();
        MvcResult single = mvc.perform(post("/assignments").with(as(adminAtB))
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"userId\":\"" + labOfB + "\",\"roleName\":\"" + StaffRole.LAB.code + "\",\"hospitalId\":\""
                + hospitalA.getId() + "\",\"active\":true}")).andReturn();

        assertThat(several.getResponse().getStatus()).as(several.getResponse().getContentAsString()).isEqualTo(403);
        assertThat(single.getResponse().getStatus()).as(single.getResponse().getContentAsString()).isEqualTo(403);
        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM security.user_role_hospital_assignment WHERE user_id IN (?, ?) AND hospital_id = ?",
            Long.class, nurseOfB, labOfB, hospitalA.getId())).isZero();
    }

    @Test
    @DisplayName("the diagnoses page of an administrator of both is the hospital acted at, with no other offered")
    void theDiagnosesPageOffersNoOtherHospital() throws Exception {
        MvcResult page = mvc.perform(get("/morbidity/top-diagnoses").with(reading(adminAtB))).andReturn();
        MvcResult other = mvc.perform(get("/morbidity/top-diagnoses")
            .param("hospitalId", hospitalA.getId().toString()).with(reading(adminAtB))).andReturn();

        assertThat(page.getResponse().getStatus()).as(page.getResponse().getContentAsString()).isEqualTo(200);
        JsonNode body = json.readTree(page.getResponse().getContentAsString());
        assertThat(body.path("scope").asText()).isEqualTo("HOSPITAL");
        assertThat(body.path("hospitalName").asText()).isEqualTo(hospitalB.getName());
        assertThat(body.path("hospitalOptions")).isEmpty();
        assertThat(other.getResponse().getStatus()).as(other.getResponse().getContentAsString()).isIn(403, 404);
    }

    @Test
    @DisplayName("the visits chart of an administrator of both is the hospital acted at; the other answers as unknown")
    void theVisitsChartCountsOnlyTheHospitalActedAt() throws Exception {
        MvcResult page = mvc.perform(get("/morbidity/visits-by-hospital").with(reading(adminAtB))).andReturn();
        MvcResult other = mvc.perform(get("/morbidity/visits-by-hospital")
            .param("hospitalId", hospitalA.getId().toString()).with(reading(adminAtB))).andReturn();
        MvcResult unknown = mvc.perform(get("/morbidity/visits-by-hospital")
            .param("hospitalId", UUID.randomUUID().toString()).with(reading(adminAtB))).andReturn();
        MvcResult nurse = mvc.perform(get("/morbidity/visits-by-hospital").with(reading(nurseOfBAlone))).andReturn();

        assertThat(page.getResponse().getStatus()).as(page.getResponse().getContentAsString()).isEqualTo(200);
        JsonNode body = json.readTree(page.getResponse().getContentAsString());
        assertThat(body.path("scope").asText()).isEqualTo("HOSPITAL");
        assertThat(body.path("hospitals")).hasSize(1);
        assertThat(body.path("hospitals").get(0).path("hospitalId").asText()).isEqualTo(hospitalB.getId().toString());
        assertThat(page.getResponse().getContentAsString()).doesNotContain(hospitalA.getId().toString());
        // Refused before any count: by the hospital-scope filter (403) or by the service, as unknown (404).
        assertThat(other.getResponse().getStatus()).as(other.getResponse().getContentAsString()).isIn(403, 404);
        assertThat(other.getResponse().getContentAsString()).doesNotContain("totalVisits");
        assertThat(unknown.getResponse().getStatus()).as(unknown.getResponse().getContentAsString()).isIn(403, 404);
        assertThat(unknown.getResponse().getContentAsString()).doesNotContain("totalVisits");
        assertThat(nurse.getResponse().getStatus()).isEqualTo(403);
    }

    @Test
    @DisplayName("with no hospital selected, a doctor of both is not shown a patient's family history across hospitals")
    void withNoHospitalSelectedTheFamilyHistoryIsNotRead() throws Exception {
        familyHistories.save(PatientFamilyHistory.builder()
            .patient(patient).hospital(hospitalA).recordedDate(LocalDate.now())
            .relationship("Mother").conditionDisplay("Notee a A " + tag).build());

        MvcResult unselected = mvc.perform(get("/medical-history/patient/{id}/family", patient.getId())
            .with(request -> {
                request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer " + doctorAtB.token());
                return request;
            })).andReturn();

        assertThat(unselected.getResponse().getStatus()).isNotEqualTo(200);
        assertThat(unselected.getResponse().getContentAsString()).doesNotContain("Notee a A " + tag);
    }

    /* --------------------------------------------------------------------- */

    /** {@link #as(Staff)} without the CSRF parameter, which strict query-parameter endpoints refuse on a GET. */
    private static RequestPostProcessor reading(Staff who) {
        return request -> {
            request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer " + who.token());
            request.addHeader("X-Hospital-Id", who.hospital().getId().toString());
            return request;
        };
    }

    /** Status, message (the id masked) and path: everything a refusal says. */
    private String shape(MvcResult result, UUID maskedId) throws Exception {
        String content = result.getResponse().getContentAsString();
        JsonNode body = content.isBlank() ? json.createObjectNode() : json.readTree(content);
        return result.getResponse().getStatus()
            + "|" + body.path("message").asText().replace(maskedId.toString(), "<id>")
            + "|" + body.path("path").asText().replace(maskedId.toString(), "<id>");
    }
}

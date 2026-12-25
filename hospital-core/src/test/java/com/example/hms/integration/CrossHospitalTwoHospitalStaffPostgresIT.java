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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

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

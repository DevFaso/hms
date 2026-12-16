package com.example.hms.integration;

import com.example.hms.enums.EmploymentType;
import com.example.hms.enums.JobTitle;
import com.example.hms.model.Hospital;
import com.example.hms.model.PatientRecordSharingOptOut;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.repository.PatientRecordSharingOptOutRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.service.transfusion.PositiveAntibodyScreenService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Cross-hospital guards: the safety data that follows the patient. An allergy and the blood bank's
 * allo-immunisation flag (a positive antibody screen, an identified antibody) are recorded at A, through A's
 * real endpoints by A's own staff; the patient is then seen at B. B's clinicians see both on the views they
 * work from, B's safety checks (the prescribing allergy stop, the duplicate-allergy guard, the positive antibody
 * screen rule on requests and crossmatches) act on them, and neither is lost because it was written under A's
 * hospital id.
 */
class CrossHospitalFollowsPatientPostgresIT extends CrossHospitalPostgresSupport {

    private static final String ALLERGY_REACH = "Cross-hospital allergy read on the treatment relationship";

    @Autowired private StaffRepository staffRows;
    @Autowired private PatientRecordSharingOptOutRepository optOuts;

    // ── the allergy ────────────────────────────────────────────────────────

    @Test
    @DisplayName("an allergy A's doctor records is on the allergy list B's doctor, nurse and pharmacist read, labelled as A's, and each read is accounted")
    void allergyRecordedAtAIsListedAtB() throws Exception {
        UUID allergyId = allergyRecordedAtA("Amoxicilline");
        registerAtB();

        for (StaffRole role : List.of(StaffRole.DOCTOR, StaffRole.NURSE, StaffRole.PHARMACIST)) {
            Staff reader = atB.get(role);
            long before = countRecordShares(reader.user().getId(), ALLERGY_REACH);
            JsonNode list = read(mvc.perform(get("/patients/{id}/allergies", patient.getId()).with(as(reader)))
                .andExpect(status().isOk())
                .andExpect(header().doesNotExist("X-Records-Withheld"))
                .andReturn());
            JsonNode row = rowWithId(list, allergyId);
            assertThat(row).as("A's allergy on the list %s reads at B", role).isNotNull();
            assertThat(row.path("allergenDisplay").asText()).isEqualTo("Amoxicilline");
            assertThat(row.path("severity").asText()).isEqualTo("SEVERE");
            assertThat(row.path("active").asBoolean()).isTrue();
            assertThat(row.path("hospitalId").asText()).as("labelled with the hospital that recorded it")
                .isEqualTo(hospitalA.getId().toString());
            assertThat(row.path("hospitalName").asText()).isEqualTo(hospitalA.getName());
            assertThat(recordSharesAbove(reader.user().getId(), ALLERGY_REACH, before))
                .as("B's %s read of A's allergy is accounted as a cross-hospital read by that reader", role)
                .isEqualTo(before + 1);
        }
    }

    @Test
    @DisplayName("B's chart summary of the patient names the allergy recorded at A")
    void allergyRecordedAtAIsOnBsChart() throws Exception {
        allergyRecordedAtA("Amoxicilline");
        registerAtB();

        JsonNode chart = read(mvc.perform(get("/patients/{id}", patient.getId()).with(as(atB.get(StaffRole.DOCTOR))))
            .andExpect(status().isOk()).andReturn());
        assertThat(chart.path("allergies").asText()).contains("Amoxicilline");
        assertThat(chart.path("allergiesWithheld").isBoolean()).as("allergiesWithheld is present").isTrue();
        assertThat(chart.path("allergiesWithheld").booleanValue()).isFalse();
    }

    @Test
    @DisplayName("before the patient is seen at B, B's doctor gets no such patient on the allergy list, not A's allergy")
    void allergyListBeforeRegistrationAtBIsNotFound() throws Exception {
        allergyRecordedAtA("Amoxicilline");

        mvc.perform(get("/patients/{id}/allergies", patient.getId()).with(as(atB.get(StaffRole.DOCTOR))))
            .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("B's doctor cannot record the same allergen again as a second active entry: A's entry is the one in force")
    void duplicateOfAsAllergyIsRefusedAtB() throws Exception {
        allergyRecordedAtA("Amoxicilline");
        registerAtB();
        staffRow(atB.get(StaffRole.DOCTOR), JobTitle.PHYSICIAN);

        mvc.perform(post("/patients/{id}/allergies", patient.getId()).with(as(atB.get(StaffRole.DOCTOR)))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(allergy("Amoxicilline"))))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.field").value("allergenDisplay"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM clinical.patient_allergies WHERE patient_id = ? AND hospital_id = ?",
            Long.class, patient.getId(), hospitalB.getId())).isZero();
    }

    @Test
    @DisplayName("B's doctor prescribing the drug the patient is allergic to at A is stopped by the allergy check")
    void prescribingAtBIsStoppedByAsAllergy() throws Exception {
        allergyRecordedAtA("Amoxicilline");
        registerAtB();
        staffRow(atB.get(StaffRole.DOCTOR), JobTitle.PHYSICIAN);

        MvcResult refused = mvc.perform(post("/prescriptions").with(as(atB.get(StaffRole.DOCTOR)))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(amoxicillin())))
            .andReturn();
        assertThat(refused.getResponse().getStatus()).as(refused.getResponse().getContentAsString()).isEqualTo(400);
        JsonNode body = read(refused);
        assertThat(body.path("error").asText()).isEqualTo("CDS Critical Advisory");
        assertThat(body.path("message").asText()).containsIgnoringCase("Amoxicilline");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM clinical.prescriptions WHERE patient_id = ?",
            Long.class, patient.getId())).as("nothing is written").isZero();
    }

    @Test
    @DisplayName("under the patient's sharing opt-out, B's list withholds A's allergy and says so, while B's prescribing check still stops on it")
    void optOutWithholdsTheListButNotTheSafetyStop() throws Exception {
        allergyRecordedAtA("Amoxicilline");
        registerAtB();
        staffRow(atB.get(StaffRole.DOCTOR), JobTitle.PHYSICIAN);
        optOuts.save(PatientRecordSharingOptOut.builder().patient(patient).optedOutAt(LocalDateTime.now())
            .reason("Synthetic opt-out " + tag).build());

        JsonNode list = read(mvc.perform(get("/patients/{id}/allergies", patient.getId()).with(as(atB.get(StaffRole.DOCTOR))))
            .andExpect(status().isOk())
            .andExpect(header().string("X-Records-Withheld", "OTHER_HOSPITALS"))
            .andReturn());
        assertThat(list).as("the list says rows are withheld rather than reading as complete").isEmpty();

        mvc.perform(post("/prescriptions").with(as(atB.get(StaffRole.DOCTOR)))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(amoxicillin())))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.error").value("CDS Critical Advisory"));
    }

    // ── the blood bank's allo-immunisation flag ────────────────────────────

    @Test
    @DisplayName("a positive antibody screen recorded at A puts the allo-immunisation flag, named as A's, on the antibody status B's doctor, nurse and lab read, and each read is accounted")
    void positiveScreenAtAIsFlaggedAtB() throws Exception {
        positiveScreenAtA();
        registerAtB();

        for (StaffRole role : List.of(StaffRole.DOCTOR, StaffRole.NURSE, StaffRole.LAB)) {
            UUID reader = atB.get(role).user().getId();
            long before = countRecordShares(reader, PositiveAntibodyScreenService.REACH_DESCRIPTION);
            JsonNode statusAtB = antibodyStatusAt(atB.get(role));
            assertThat(statusAtB.path("alloImmunised").asBoolean()).as("flag as %s reads it at B", role).isTrue();
            assertThat(statusAtB.path("identified").isBoolean()).as("identified is present (%s)", role).isTrue();
            assertThat(statusAtB.path("identified").booleanValue()).isFalse();
            assertThat(statusAtB.hasNonNull("positiveScreenAt")).as("positiveScreenAt is present (%s)", role).isTrue();
            assertThat(statusAtB.path("positiveScreenHospitalName").asText()).isEqualTo(hospitalA.getName());
            assertThat(texts(statusAtB.path("otherHospitalNames"))).containsExactly(hospitalA.getName());
            assertThat(recordSharesAbove(reader, PositiveAntibodyScreenService.REACH_DESCRIPTION, before))
                .as("B's %s read of A's screen is accounted as a cross-hospital read by that reader", role)
                .isEqualTo(before + 1);
        }
    }

    @Test
    @DisplayName("B's chart and B's own type and screen carry A's allo-immunisation flag, and a negative screen at B does not clear it")
    void negativeScreenAtBDoesNotClearAsFlag() throws Exception {
        positiveScreenAtA();
        registerAtB();

        JsonNode chart = read(mvc.perform(get("/patients/{id}", patient.getId()).with(as(atB.get(StaffRole.DOCTOR))))
            .andExpect(status().isOk()).andReturn());
        assertThat(chart.path("bloodGroup").path("alloImmunised").asBoolean())
            .as("the antibody flag on B's chart read").isTrue();

        JsonNode screenedAtB = bloodGroupAt(atB.get(StaffRole.LAB), "NEGATIVE");
        assertThat(screenedAtB.path("antibodyScreen").asText()).isEqualTo("NEGATIVE");
        assertThat(screenedAtB.path("alloImmunised").asBoolean()).as("a later negative screen clears nothing").isTrue();

        JsonNode current = read(mvc.perform(get("/transfusions/blood-groups/patient/{id}", patient.getId())
                .with(as(atB.get(StaffRole.DOCTOR))))
            .andExpect(status().isOk()).andReturn());
        assertThat(current.path("alloImmunised").asBoolean()).isTrue();
        assertThat(antibodyStatusAt(atB.get(StaffRole.DOCTOR)).path("alloImmunised").asBoolean()).isTrue();
    }

    @Test
    @DisplayName("B's emergency red-cell request for the patient flagged at A must declare the vital urgency, and B's request carries the flag")
    void emergencyRequestAtBMustBeDeclared() throws Exception {
        positiveScreenAtA();
        registerAtB();
        staffRow(atB.get(StaffRole.DOCTOR), JobTitle.PHYSICIAN);

        Map<String, Object> undeclared = redCells("EMERGENCY");
        mvc.perform(post("/transfusions/requests").with(as(atB.get(StaffRole.DOCTOR)))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(undeclared)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.field").value("vitalUrgencyLevel"));

        Map<String, Object> declared = redCells("EMERGENCY");
        declared.put("vitalUrgencyLevel", "UV");
        declared.put("vitalUrgencyReason", "Hémorragie active, Hb 5 g/dL");
        declared.put("preTransfusionSampleDrawn", true);
        JsonNode request = read(mvc.perform(post("/transfusions/requests").with(as(atB.get(StaffRole.DOCTOR)))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(declared)))
            .andExpect(status().isCreated()).andReturn());
        assertThat(request.path("alloImmunised").asBoolean()).isTrue();
    }

    @Test
    @DisplayName("B's laboratory cannot write a compatible crossmatch for the patient screened positive at A until the antibody is identified")
    void crossmatchAtBIsHeldByAsPositiveScreen() throws Exception {
        positiveScreenAtA();
        registerAtB();
        staffRow(atB.get(StaffRole.DOCTOR), JobTitle.PHYSICIAN);
        staffRow(atB.get(StaffRole.LAB), JobTitle.LAB_SCIENTIST);
        bloodGroupAt(atB.get(StaffRole.LAB), "NEGATIVE");

        UUID requestId = routineRequestAtB();
        UUID bagId = bagAtB();

        mvc.perform(post("/transfusions/requests/{id}/crossmatch", requestId).with(as(atB.get(StaffRole.LAB)))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(compatibilised(bagId))))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.field").value("bloodUnitId"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM clinical.transfusion_crossmatches WHERE request_id = ?",
            Long.class, requestId)).isZero();
    }

    @Test
    @DisplayName("the antibody A's biologist identified is shown at B with A's name and date only, and serves B's compatibilised crossmatch")
    void identificationAtAServesB() throws Exception {
        positiveScreenAtA();
        Staff biologist = labDirectorAt(hospitalA);
        mvc.perform(post("/transfusions/antibody-workups").with(as(biologist))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("patientId", patient.getId(), "status", "IDENTIFIED",
                    "antibodySpecificities", "Anti-K", "notes", "Note interne de A " + tag))))
            .andExpect(status().isCreated());
        registerAtB();

        JsonNode statusAtB = antibodyStatusAt(atB.get(StaffRole.DOCTOR));
        assertThat(statusAtB.path("alloImmunised").asBoolean()).isTrue();
        assertThat(statusAtB.path("identified").asBoolean()).isTrue();
        assertThat(statusAtB.path("antibodySpecificities").asText()).isEqualTo("Anti-K");
        assertThat(statusAtB.path("identifiedHospitalName").asText()).isEqualTo(hospitalA.getName());
        assertThat(statusAtB.path("workups")).hasSize(1);
        JsonNode workup = statusAtB.path("workups").get(0);
        assertThat(workup.path("otherHospital").asBoolean()).isTrue();
        assertThat(workup.path("antibodySpecificities").asText()).isEqualTo("Anti-K");
        assertThat(workup.path("hospitalName").asText()).isEqualTo(hospitalA.getName());
        assertThat(workup.path("notes").isMissingNode() || workup.path("notes").isNull())
            .as("A's notes do not cross").isTrue();
        assertThat(workup.path("recordedByDisplay").isMissingNode() || workup.path("recordedByDisplay").isNull())
            .as("nor A's author").isTrue();

        staffRow(atB.get(StaffRole.DOCTOR), JobTitle.PHYSICIAN);
        staffRow(atB.get(StaffRole.LAB), JobTitle.LAB_SCIENTIST);
        bloodGroupAt(atB.get(StaffRole.LAB), "NEGATIVE");
        UUID requestId = routineRequestAtB();
        JsonNode request = read(mvc.perform(get("/transfusions/requests/{id}", requestId).with(as(atB.get(StaffRole.DOCTOR))))
            .andExpect(status().isOk()).andReturn());
        assertThat(request.path("alloImmunised").asBoolean()).isTrue();
        assertThat(request.path("antibodyWorkupServes").asBoolean()).as("A's identification serves B's request").isTrue();

        UUID bagId = bagAtB();
        Map<String, Object> bare = new LinkedHashMap<>();
        bare.put("bloodUnitId", bagId);
        bare.put("compatible", true);
        mvc.perform(post("/transfusions/requests/{id}/crossmatch", requestId).with(as(atB.get(StaffRole.LAB)))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(bare)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.field").value("antiglobulinMethod"));
        mvc.perform(post("/transfusions/requests/{id}/crossmatch", requestId).with(as(atB.get(StaffRole.LAB)))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(compatibilised(bagId))))
            .andExpect(status().isCreated());
    }

    // ── recording at A ─────────────────────────────────────────────────────

    private UUID allergyRecordedAtA(String allergen) throws Exception {
        staffRow(atA.get(StaffRole.DOCTOR), JobTitle.PHYSICIAN);
        JsonNode created = read(mvc.perform(post("/patients/{id}/allergies", patient.getId()).with(as(atA.get(StaffRole.DOCTOR)))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(allergy(allergen))))
            .andExpect(status().isCreated()).andReturn());
        assertThat(created.path("hospitalId").asText()).isEqualTo(hospitalA.getId().toString());
        return UUID.fromString(created.path("id").asText());
    }

    private static Map<String, Object> allergy(String allergen) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("allergenDisplay", allergen);
        body.put("category", "MEDICATION");
        body.put("severity", "SEVERE");
        body.put("verificationStatus", "CONFIRMED");
        body.put("reaction", "Urticaire généralisée");
        body.put("onsetDate", LocalDate.now().minusYears(2).toString());
        return body;
    }

    private Map<String, Object> amoxicillin() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("patientId", patient.getId());
        body.put("quantity", 21);
        body.put("quantityUnit", "comprimé");
        body.put("medicationName", "Amoxicilline");
        body.put("dosage", "500 mg");
        body.put("frequency", "3 fois par jour");
        body.put("frequencyConfirmed", true);
        body.put("route", "PO");
        body.put("duration", "7 jours");
        return body;
    }

    private void positiveScreenAtA() throws Exception {
        staffRow(atA.get(StaffRole.LAB), JobTitle.LAB_SCIENTIST);
        JsonNode screen = bloodGroupAt(atA.get(StaffRole.LAB), "POSITIVE");
        assertThat(screen.path("alloImmunised").asBoolean()).isTrue();
    }

    private JsonNode bloodGroupAt(Staff lab, String screen) throws Exception {
        if (staffRows.findByUserIdAndHospitalId(lab.user().getId(), lab.hospital().getId()).isEmpty()) {
            staffRow(lab, JobTitle.LAB_SCIENTIST);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("patientId", patient.getId());
        body.put("aboGroup", "B");
        body.put("rhFactor", "POSITIVE");
        body.put("antibodyScreen", screen);
        body.put("specimenCollectedAt", LocalDateTime.now().minusMinutes(30).toString());
        body.put("expiresAt", LocalDateTime.now().plusHours(72).toString());
        MvcResult result = mvc.perform(post("/transfusions/blood-groups").with(as(lab))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)))
            .andReturn();
        assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString()).isEqualTo(201);
        return read(result);
    }

    private JsonNode antibodyStatusAt(Staff reader) throws Exception {
        return read(mvc.perform(get("/transfusions/antibody-status/patient/{id}", patient.getId()).with(as(reader)))
            .andExpect(status().isOk()).andReturn());
    }

    private Map<String, Object> redCells(String urgency) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("patientId", patient.getId());
        body.put("productType", "PACKED_RED_CELLS");
        body.put("unitsRequested", 1);
        body.put("indication", "Anémie sévère");
        body.put("urgency", urgency);
        return body;
    }

    private UUID routineRequestAtB() throws Exception {
        MvcResult result = mvc.perform(post("/transfusions/requests").with(as(atB.get(StaffRole.DOCTOR)))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(redCells("ROUTINE"))))
            .andReturn();
        assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString()).isEqualTo(201);
        JsonNode request = read(result);
        assertThat(request.path("alloImmunised").asBoolean()).as("B's request carries A's flag").isTrue();
        return UUID.fromString(request.path("id").asText());
    }

    private UUID bagAtB() throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("unitNumber", "XHB" + UUID.randomUUID().toString().substring(0, 10).toUpperCase());
        body.put("productType", "PACKED_RED_CELLS");
        body.put("aboGroup", "O");
        body.put("rhFactor", "NEGATIVE");
        body.put("expiresOn", LocalDate.now().plusDays(20).toString());
        MvcResult result = mvc.perform(post("/transfusions/units").with(as(atB.get(StaffRole.LAB)))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)))
            .andReturn();
        assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString()).isEqualTo(201);
        return UUID.fromString(read(result).path("id").asText());
    }

    private static Map<String, Object> compatibilised(UUID bagId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("bloodUnitId", bagId);
        body.put("compatible", true);
        body.put("antiglobulinMethod", true);
        body.put("antigenNegative", true);
        body.put("rhKellMatched", true);
        body.put("sampleCollectedAt", LocalDateTime.now().minusHours(1).toString());
        return body;
    }

    // ── helpers of this class ──────────────────────────────────────────────

    /** The hospital staff row the clinical writes resolve the caller to (the base world holds accounts only). */
    private void staffRow(Staff who, JobTitle title) {
        if (staffRows.findByUserIdAndHospitalId(who.user().getId(), who.hospital().getId()).isPresent()) {
            return;
        }
        UserRoleHospitalAssignment held = assignments
            .findByUserIdAndHospitalIdAndRole_CodeIgnoreCaseAndActiveTrue(who.user().getId(), who.hospital().getId(), who.role().code)
            .orElseThrow();
        staffRows.save(com.example.hms.model.Staff.builder().user(who.user()).hospital(who.hospital()).assignment(held)
            .employmentType(EmploymentType.FULL_TIME).jobTitle(title)
            .licenseNumber("LIC-" + UUID.randomUUID().toString().substring(0, 8))
            .name(who.role().name() + " " + tag).active(true).build());
    }

    /** The hospital's biologist: the only role that records an antibody work-up. */
    private Staff labDirectorAt(Hospital at) {
        User account = user("xh.biologist", "Biologiste");
        assign(account, at, "ROLE_LAB_DIRECTOR");
        idleSessions.touch(account.getId());
        UserRoleHospitalAssignment held = assignments
            .findByUserIdAndHospitalIdAndRole_CodeIgnoreCaseAndActiveTrue(account.getId(), at.getId(), "ROLE_LAB_DIRECTOR")
            .orElseThrow();
        staffRows.save(com.example.hms.model.Staff.builder().user(account).hospital(at).assignment(held)
            .employmentType(EmploymentType.FULL_TIME).jobTitle(JobTitle.LAB_DIRECTOR)
            .licenseNumber("LIC-" + UUID.randomUUID().toString().substring(0, 8))
            .name("Biologiste " + tag).active(true).build());
        return new Staff(StaffRole.LAB, account, at, token(account.getUsername(), account.getId(), at.getId(), "LAB_DIRECTOR"));
    }

    private JsonNode read(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsString());
    }

    private static JsonNode rowWithId(JsonNode list, UUID id) {
        for (JsonNode row : list) {
            if (id.toString().equals(row.path("id").asText())) {
                return row;
            }
        }
        return null;
    }

    private static List<String> texts(JsonNode array) {
        List<String> out = new ArrayList<>();
        array.forEach(node -> out.add(node.asText()));
        return out;
    }

    /** RECORD_SHARE audit rows for this patient by this reader with this description: the count once it rises above {@code floor} (the audit row is written after the read), or as it stands after 5 s. */
    private long recordSharesAbove(UUID readerUserId, String description, long floor) throws InterruptedException {
        long count = countRecordShares(readerUserId, description);
        for (int attempt = 0; attempt < 50 && count <= floor; attempt++) {
            Thread.sleep(100);
            count = countRecordShares(readerUserId, description);
        }
        return count;
    }

    private long countRecordShares(UUID readerUserId, String description) {
        return jdbc.queryForObject("""
            SELECT count(*) FROM support.audit_event_logs
            WHERE event_type = 'RECORD_SHARE' AND patient_id = ? AND user_id = ? AND event_description = ?
            """, Long.class, patient.getId(), readerUserId, description);
    }
}

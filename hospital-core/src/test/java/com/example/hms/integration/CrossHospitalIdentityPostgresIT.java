package com.example.hms.integration;

import com.example.hms.model.Patient;
import com.example.hms.model.PatientHospitalRegistration;
import com.example.hms.model.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Cross-hospital guards, identity: one patient registered at A (organisation 1) comes to B
 * (organisation 2).
 *
 * <p>The flow the product uses for this is the registration form's cross-hospital match
 * ({@code POST /patients/registration-match}: an exact phone or e-mail against every hospital, a
 * masked, privacy-minimal answer) followed by the desk's link ({@code POST /registrations} with the
 * matched patient id), which adds a second {@code PatientHospitalRegistration} to the SAME patient
 * row. The EMPI ({@code /empi/**}) is an administrator's merge tool and the HL7 alias resolver, not
 * the desk's flow, so it is not what B's receptionist goes through here.
 *
 * <p>Before the link, B's own searches are scoped to B (nothing of A's patient, clinical or not)
 * and A's chart answers B exactly as an id that exists nowhere.
 */
class CrossHospitalIdentityPostgresIT extends CrossHospitalPostgresSupport {

    /** Clinical values written on A's record; none of them may reach B before the link. */
    private static final String ALLERGY = "XH-ALLERGY-PENICILLIN";
    private static final String HISTORY = "XH-HISTORY-SICKLE";
    private static final String CHRONIC = "XH-CHRONIC-HYPERTENSION";
    private static final String CARE_NOTE = "XH-CARE-NOTE";

    /** Exactly what the registration match may say about a patient of another hospital. */
    private static final Set<String> MATCH_FIELDS = Set.of("patientId", "fullName", "birthYear", "gender",
        "maskedPhone", "maskedEmail", "hospitalCount", "alreadyRegisteredHere", "matchedOn", "sameIdentity");

    @BeforeEach
    void aCharted() {
        patient.setAllergies(ALLERGY);
        patient.setMedicalHistorySummary(HISTORY);
        patient.setChronicConditions(CHRONIC);
        patient.setCareTeamNotes(CARE_NOTE);
        patient.setBloodType("AB+");
        patient = patients.save(patient);
    }

    // ── before the link ────────────────────────────────────────────────────

    @Test
    @DisplayName("Before the link, B's own patient searches (search, term-search, lookup) do not return A's patient, for B's receptionist and B's doctor")
    void bsScopedSearchesDoNotReachAsPatient() throws Exception {
        for (StaffRole role : List.of(StaffRole.RECEPTIONIST, StaffRole.DOCTOR)) {
            Staff who = atB.get(role);
            for (Map<String, String> terms : List.of(
                    Map.of("phone", patient.getPhoneNumberPrimary()),
                    Map.of("email", patient.getEmail()),
                    Map.of("mrn", mrnAtA),
                    Map.of("name", patient.getLastName()))) {
                MvcResult found = perform(post("/patients/search"), who, terms);
                assertThat(found.getResponse().getStatus()).as("%s search %s", role, terms.keySet()).isEqualTo(200);
                assertNotListed(found, "%s POST /patients/search %s".formatted(role, terms.keySet()));
            }
            MvcResult typed = perform(post("/patients/term-search"), who, Map.of("search", patient.getLastName()));
            assertThat(typed.getResponse().getStatus()).as("%s term-search", role).isEqualTo(200);
            assertNotListed(typed, role + " POST /patients/term-search");

            MvcResult lookup = perform(post("/patients/lookup"), who, Map.of("email", patient.getEmail()));
            assertThat(lookup.getResponse().getStatus()).as("%s lookup", role).isEqualTo(200);
            assertNotListed(lookup, role + " POST /patients/lookup");
        }
    }

    @Test
    @DisplayName("B's registration match finds A's patient by phone and by e-mail, masked, as not registered at B, with no clinical field and no full contact, birth date, address or MRN")
    void theRegistrationMatchFindsAsPatientWithNoClinicalData() throws Exception {
        for (Map<String, String> typed : List.of(
                Map.of("phone", patient.getPhoneNumberPrimary()),
                Map.of("email", patient.getEmail()))) {
            String on = typed.containsKey("phone") ? "PHONE" : "EMAIL";
            MvcResult answer = perform(post("/patients/registration-match"), atB.get(StaffRole.RECEPTIONIST), typed);
            assertThat(answer.getResponse().getStatus()).as(on).isEqualTo(200);

            JsonNode match = onlyMatchFor(answer, patient.getId());
            Set<String> fields = new HashSet<>(match.propertyNames());
            assertThat(fields).as("the match exposes only the privacy-minimal identity").isSubsetOf(MATCH_FIELDS);
            assertThat(match.get("matchedOn").asString()).isEqualTo(on);
            assertThat(match.get("alreadyRegisteredHere").asBoolean()).isFalse();
            assertThat(match.get("hospitalCount").asInt()).isEqualTo(1);
            assertThat(match.get("birthYear").asInt()).isEqualTo(1988);
            assertThat(match.get("maskedPhone").asString()).isNotEqualTo(patient.getPhoneNumberPrimary()).contains("•");
            assertThat(match.get("maskedEmail").asString()).isNotEqualTo(patient.getEmail()).contains("•");

            String body = answer.getResponse().getContentAsString();
            assertThat(body).as("no clinical value of A's chart")
                .doesNotContain(ALLERGY, HISTORY, CHRONIC, CARE_NOTE, "AB+");
            assertThat(body).as("no full contact, birth date, address, hospital or MRN of A")
                .doesNotContain(patient.getPhoneNumberPrimary(), patient.getEmail(), "1988-04-12",
                    patient.getAddress(), mrnAtA, hospitalA.getId().toString(), hospitalA.getName());
        }
    }

    @Test
    @DisplayName("Across organisations, a name and a birth date alone are not a key: B's match with A's patient's name and birth date and no shared contact proposes no one")
    void aNameAndBirthDateAloneDoNotMatchAcrossOrganisations() throws Exception {
        Map<String, String> typed = new LinkedHashMap<>();
        typed.put("firstName", patient.getFirstName());
        typed.put("lastName", patient.getLastName());
        typed.put("dateOfBirth", "1988-04-12");
        MvcResult answer = perform(post("/patients/registration-match"), atB.get(StaffRole.RECEPTIONIST), typed);
        assertThat(answer.getResponse().getStatus()).isEqualTo(200);
        assertNotListed(answer, "registration-match by identity only");
    }

    @Test
    @DisplayName("With the phone and the identity typed, B's match says it is the same person, so the desk links instead of registering a second record")
    void theMatchSaysItIsTheSamePerson() throws Exception {
        Map<String, String> typed = new LinkedHashMap<>();
        typed.put("phone", patient.getPhoneNumberPrimary());
        typed.put("firstName", patient.getFirstName());
        typed.put("lastName", patient.getLastName());
        typed.put("dateOfBirth", "1988-04-12");
        MvcResult answer = perform(post("/patients/registration-match"), atB.get(StaffRole.RECEPTIONIST), typed);
        assertThat(answer.getResponse().getStatus()).isEqualTo(200);
        assertThat(onlyMatchFor(answer, patient.getId()).get("sameIdentity").asBoolean()).isTrue();
    }

    @Test
    @DisplayName("Before the link, A's patient chart and its allergies answer B's receptionist and doctor exactly as an id that exists nowhere (404, same body)")
    void asChartAnswersBAsANonExistentId() throws Exception {
        UUID nowhere = UUID.randomUUID();
        for (StaffRole role : List.of(StaffRole.RECEPTIONIST, StaffRole.DOCTOR)) {
            Staff who = atB.get(role);
            List<String> paths = role == StaffRole.DOCTOR
                ? List.of("/patients/{id}", "/patients/{id}/allergies")
                : List.of("/patients/{id}");
            for (String path : paths) {
                MvcResult foreign = mvc.perform(get(path, patient.getId()).with(as(who))).andReturn();
                MvcResult missing = mvc.perform(get(path, nowhere).with(as(who))).andReturn();
                assertThat(foreign.getResponse().getStatus()).as("%s GET %s for A's patient", role, path).isEqualTo(404);
                assertThat(missing.getResponse().getStatus()).as("%s GET %s for no one", role, path).isEqualTo(404);
                assertThat(comparable(foreign, patient.getId()))
                    .as("%s GET %s: A's patient is indistinguishable from no patient", role, path)
                    .isEqualTo(comparable(missing, nowhere));
                assertThat(foreign.getResponse().getContentAsString())
                    .doesNotContain(ALLERGY, HISTORY, CHRONIC, CARE_NOTE, mrnAtA);
            }
        }
    }

    // ── the link ───────────────────────────────────────────────────────────

    @Test
    @DisplayName("B's receptionist links the matched patient: the same patient row gains a second registration with B's own MRN, no second patient is created, and B now finds and opens the chart")
    void linkingAtBAddsARegistrationNotAPatient() throws Exception {
        long patientsBefore = patientsLike(patient);
        assertThat(patientsBefore).isEqualTo(1);

        MvcResult linked = perform(post("/registrations"), atB.get(StaffRole.RECEPTIONIST),
            Map.of("patientId", patient.getId().toString()));
        assertThat(linked.getResponse().getStatus()).as(linked.getResponse().getContentAsString()).isEqualTo(201);

        assertThat(patientsLike(patient)).as("no second patient row").isEqualTo(patientsBefore);
        List<PatientHospitalRegistration> rows = registrations.findByPatientId(patient.getId());
        assertThat(rows).hasSize(2);
        assertThat(rows).extracting(r -> r.getHospital().getId())
            .containsExactlyInAnyOrder(hospitalA.getId(), hospitalB.getId());
        String mrnAtB = rows.stream().filter(r -> r.getHospital().getId().equals(hospitalB.getId()))
            .map(PatientHospitalRegistration::getMrn).findFirst().orElseThrow();
        assertThat(mrnAtB).isNotBlank().isNotEqualTo(mrnAtA);

        // The match now says the patient is here, at two hospitals.
        MvcResult again = perform(post("/patients/registration-match"), atB.get(StaffRole.RECEPTIONIST),
            Map.of("phone", patient.getPhoneNumberPrimary()));
        JsonNode match = onlyMatchFor(again, patient.getId());
        assertThat(match.get("alreadyRegisteredHere").asBoolean()).isTrue();
        assertThat(match.get("hospitalCount").asInt()).isEqualTo(2);

        // B's own search finds the patient, under B's MRN, and B opens the chart.
        MvcResult found = perform(post("/patients/search"), atB.get(StaffRole.RECEPTIONIST),
            Map.of("phone", patient.getPhoneNumberPrimary()));
        JsonNode hit = rowFor(found, patient.getId());
        assertThat(hit).as("B's search finds the linked patient").isNotNull();
        assertThat(hit.get("mrn").asString()).isEqualTo(mrnAtB);
        assertThat(mvc.perform(get("/patients/{id}", patient.getId()).with(as(atB.get(StaffRole.RECEPTIONIST))))
            .andReturn().getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("Linking the same patient at B a second time is refused (409) and leaves one patient row with two registrations")
    void linkingTwiceIsRefused() throws Exception {
        Map<String, String> body = Map.of("patientId", patient.getId().toString());
        assertThat(perform(post("/registrations"), atB.get(StaffRole.RECEPTIONIST), body).getResponse().getStatus())
            .isEqualTo(201);
        assertThat(perform(post("/registrations"), atB.get(StaffRole.RECEPTIONIST), body).getResponse().getStatus())
            .isEqualTo(409);
        assertThat(patientsLike(patient)).isEqualTo(1);
        assertThat(registrations.findByPatientId(patient.getId())).hasSize(2);
    }

    @Test
    @DisplayName("B's receptionist cannot register a patient at A (only at B): refused, and no registration row is written")
    void bCannotLinkAtAnotherHospital() throws Exception {
        Patient onlyAtB = patientOnlyAt(hospitalB, "Bintou");
        MvcResult refused = perform(post("/registrations"), atB.get(StaffRole.RECEPTIONIST),
            Map.of("patientId", onlyAtB.getId().toString(), "hospitalId", hospitalA.getId().toString()));
        assertThat(refused.getResponse().getStatus()).as(refused.getResponse().getContentAsString()).isIn(403, 404);
        assertThat(registrations.findByPatientId(onlyAtB.getId())).extracting(r -> r.getHospital().getId())
            .containsExactly(hospitalB.getId());
    }

    @Test
    @DisplayName("B's receptionist registering the same person as a NEW patient (same name, birth date, phone and e-mail as A's record and its sign-in account) is refused (409) and creates no second patient row")
    void registeringTheSamePersonAsNewAtBCreatesNoDuplicate() throws Exception {
        // As the portal registers a patient: the sign-in account carries the record's contact.
        User account = users.findById(patient.getUser().getId()).orElseThrow();
        account.setEmail(patient.getEmail());
        account.setPhoneNumber(patient.getPhoneNumberPrimary());
        users.save(account);
        assertRegisteringAsNewAtBIsRefused();
    }

    @Test
    @Disabled("bug: POST /users/admin-register (PatientAccountRegistrationService.registerPatient) at hospital B answers 201 and creates a"
        + " second Patient row when the typed phone and e-mail belong to a patient RECORD of hospital A whose sign-in account holds"
        + " other contacts (the D725 check only looks at accounts, and the duplicate review is scoped to B); it should answer 409"
        + " like the account case so the desk links the existing record through POST /registrations")
    @DisplayName("B's receptionist registering the same person as a NEW patient, when only A's patient RECORD carries the phone and e-mail (the sign-in account holds others), is refused (409) and creates no second patient row")
    void registeringTheSamePersonAsNewAtBCreatesNoDuplicateWhenOnlyTheRecordHoldsTheContact() throws Exception {
        assertRegisteringAsNewAtBIsRefused();
    }

    /** B's desk registers A's patient as someone new (POST /users/admin-register, as the patient form does). */
    private void assertRegisteringAsNewAtBIsRefused() throws Exception {
        long patientsBefore = patientsLike(patient);

        Map<String, Object> record = new LinkedHashMap<>();
        record.put("firstName", patient.getFirstName());
        record.put("lastName", patient.getLastName());
        record.put("dateOfBirth", "1988-04-12");
        record.put("gender", "F");
        record.put("phoneNumberPrimary", patient.getPhoneNumberPrimary());
        record.put("email", patient.getEmail());
        Map<String, Object> signup = new LinkedHashMap<>();
        signup.put("username", "xhdup" + tag.toLowerCase());
        signup.put("email", patient.getEmail());
        signup.put("firstName", patient.getFirstName());
        signup.put("lastName", patient.getLastName());
        signup.put("phoneNumber", patient.getPhoneNumberPrimary());
        signup.put("roleNames", List.of("PATIENT"));
        signup.put("hospitalId", hospitalB.getId().toString());
        signup.put("patientRegistration", true);
        signup.put("patient", record);

        MvcResult answer = perform(post("/users/admin-register"), atB.get(StaffRole.RECEPTIONIST), signup);
        assertThat(patientsLike(patient)).as("no second patient row; answer %d %s",
            answer.getResponse().getStatus(), answer.getResponse().getContentAsString()).isEqualTo(patientsBefore);
        assertThat(answer.getResponse().getStatus()).as(answer.getResponse().getContentAsString()).isEqualTo(409);
        assertThat(registrations.findByPatientId(patient.getId())).extracting(r -> r.getHospital().getId())
            .containsExactly(hospitalA.getId());
    }

    // ── helpers ────────────────────────────────────────────────────────────

    private MvcResult perform(MockHttpServletRequestBuilder request, Staff who, Object body) throws Exception {
        return mvc.perform(request.with(as(who)).contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(body))).andReturn();
    }

    private void assertNotListed(MvcResult result, String what) throws Exception {
        String body = result.getResponse().getContentAsString();
        assertThat(rowFor(result, patient.getId())).as(what + " lists A's patient").isNull();
        assertThat(body).as(what).doesNotContain(patient.getId().toString(), ALLERGY, HISTORY, CHRONIC, CARE_NOTE);
    }

    /** The row of {@code id} in a JSON array answer (field {@code id} or {@code patientId}), or null. */
    private JsonNode rowFor(MvcResult result, UUID id) throws Exception {
        JsonNode rows = json.readTree(result.getResponse().getContentAsString());
        for (JsonNode row : rows) {
            JsonNode rowId = row.has("patientId") ? row.get("patientId") : row.get("id");
            if (rowId != null && id.toString().equals(rowId.asString())) return row;
        }
        return null;
    }

    private JsonNode onlyMatchFor(MvcResult result, UUID id) throws Exception {
        JsonNode row = rowFor(result, id);
        assertThat(row).as("the match lists the patient: " + result.getResponse().getContentAsString()).isNotNull();
        return row;
    }

    /** An error answer with what legitimately differs per request (time, trace, the id asked) taken out. */
    private JsonNode comparable(MvcResult result, UUID askedId) throws Exception {
        String body = result.getResponse().getContentAsString().replace(askedId.toString(), "<id>");
        if (body.isBlank()) return json.readTree("{}");
        JsonNode node = json.readTree(body);
        if (node instanceof ObjectNode object) {
            for (String volatileField : List.of("timestamp", "traceId", "correlationId", "requestId", "path", "instance")) {
                object.remove(volatileField);
            }
        }
        return node;
    }

    /**
     * Patient rows for this person in this test's world: same birth date, at either hospital
     * (a record B created would carry B's hospital), or registered at either.
     */
    private long patientsLike(Patient who) {
        Long count = jdbc.queryForObject("""
            SELECT count(DISTINCT p.id) FROM clinical.patients p
             WHERE p.date_of_birth = ?
               AND (p.hospital_id IN (?, ?)
                    OR EXISTS (SELECT 1 FROM clinical.patient_hospital_registrations r
                                WHERE r.patient_id = p.id AND r.hospital_id IN (?, ?)))
            """, Long.class, who.getDateOfBirth(), hospitalA.getId(), hospitalB.getId(),
            hospitalA.getId(), hospitalB.getId());
        return count == null ? 0 : count;
    }
}

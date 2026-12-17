package com.example.hms.integration;

import com.example.hms.enums.EmploymentType;
import com.example.hms.enums.EncounterType;
import com.example.hms.enums.JobTitle;
import com.example.hms.enums.PrescriptionStatus;
import com.example.hms.enums.RecordAccessPosture;
import com.example.hms.enums.SensitivityCategory;
import com.example.hms.model.Encounter;
import com.example.hms.model.Hospital;
import com.example.hms.model.NursingNote;
import com.example.hms.model.NursingNoteTemplate;
import com.example.hms.model.PatientRecordSharingOptOut;
import com.example.hms.model.Prescription;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.repository.EncounterRepository;
import com.example.hms.repository.NursingNoteRepository;
import com.example.hms.repository.PatientRecordSharingOptOutRepository;
import com.example.hms.repository.PrescriptionRepository;
import com.example.hms.repository.StaffRepository;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * Cross-hospital guards, read-only sharing. The patient is registered at A, where A's doctor wrote
 * prescriptions and A's nurse wrote nursing notes, and is then seen at B (registered at B: the
 * treatment relationship, E9 #58 D1). Through the real endpoints and filters:
 * <ul>
 *   <li>B's doctor reads A's sent prescriptions, on the list and by id, and every such read writes a
 *       {@code RECORD_SHARE} row naming the reader and the patient;</li>
 *   <li>B cannot modify, cancel, sign or otherwise write A's prescriptions: each write is refused
 *       and the row is unchanged;</li>
 *   <li>A's clinical records surface at B only where the sharing rules ({@code RecordAccessPolicy},
 *       {@code CrossHospitalRows}, {@code NeverSentRule}) allow: untagged travels; a sensitive visit
 *       or note, a never-sent draft, a patient's opt-out, a restricted chart, a source hospital that
 *       requires consent, and a patient never seen at B do not.</li>
 * </ul>
 */
class CrossHospitalSharingPostgresIT extends CrossHospitalPostgresSupport {

    private static final AtomicInteger CODES = new AtomicInteger();

    @Autowired private StaffRepository staffRows;
    @Autowired private EncounterRepository encounters;
    @Autowired private PrescriptionRepository prescriptions;
    @Autowired private NursingNoteRepository nursingNotes;
    @Autowired private PatientRecordSharingOptOutRepository optOuts;

    private com.example.hms.model.Staff doctorAtA;
    private com.example.hms.model.Staff nurseAtA;
    private UserRoleHospitalAssignment doctorAssignmentAtA;

    /** A's ordinary visit, and a visit classified HIV (withheld across hospitals, D3). */
    private Encounter visitAtA;
    private Encounter hivVisitAtA;

    /** Signed in the ordinary visit: shared. */
    private Prescription signedAtA;
    /** Signed in the HIV visit: withheld with its visit. */
    private Prescription signedInHivVisitAtA;
    /** A's draft: never sent, A's work in progress (NeverSentRule). */
    private Prescription draftAtA;

    /** Untagged nursing note at A: travels. */
    private NursingNote plainNoteAtA;
    /** Nursing note tagged BEHAVIOURAL_HEALTH at A: withheld. */
    private NursingNote sensitiveNoteAtA;

    @BeforeEach
    void clinicalRecordsAtA() {
        doctorAtA = staffRow(atA.get(StaffRole.DOCTOR), JobTitle.DOCTOR);
        nurseAtA = staffRow(atA.get(StaffRole.NURSE), JobTitle.NURSE);
        staffRow(atB.get(StaffRole.DOCTOR), JobTitle.DOCTOR);
        staffRow(atB.get(StaffRole.NURSE), JobTitle.NURSE);
        staffRow(atB.get(StaffRole.PHARMACIST), JobTitle.PHARMACIST);
        doctorAssignmentAtA = doctorAtA.getAssignment();

        visitAtA = visit(null);
        hivVisitAtA = visit(SensitivityCategory.HIV);
        signedAtA = prescription(visitAtA, PrescriptionStatus.SIGNED, "Amoxicilline");
        signedInHivVisitAtA = prescription(hivVisitAtA, PrescriptionStatus.SIGNED, "Tenofovir");
        draftAtA = prescription(visitAtA, PrescriptionStatus.DRAFT, "Ibuprofene");

        plainNoteAtA = nursingNote(null, "Pansement refait, plaie propre");
        sensitiveNoteAtA = nursingNote(SensitivityCategory.BEHAVIOURAL_HEALTH, "Entretien de soutien psychologique");
    }

    // ── read-only sharing: prescriptions ──────────────────────────────────

    @Test
    @DisplayName("B's doctor lists the patient's prescriptions and sees A's signed one, and the read writes one RECORD_SHARE row naming B's doctor, the patient and A as the source")
    void bDoctorListsAsSignedPrescription() throws Exception {
        registerAtB();
        Staff reader = atB.get(StaffRole.DOCTOR);
        long before = shares(reader);

        List<String> ids = ids(mvc.perform(get("/prescriptions").param("patientId", patient.getId().toString())
            .param("size", "50").with(as(reader))).andReturn(), 200, "$.content[*].id");

        assertThat(ids).contains(signedAtA.getId().toString());
        assertThat(shares(reader)).isEqualTo(before + 1);
        assertLatestShareNames(reader, hospitalA);
    }

    @Test
    @DisplayName("B's doctor reads A's signed prescription by id, and every by-id read writes its own RECORD_SHARE row: two reads, two rows")
    void bDoctorReadsAsPrescriptionByIdAndEveryReadIsAudited() throws Exception {
        registerAtB();
        Staff reader = atB.get(StaffRole.DOCTOR);
        long before = shares(reader);

        MvcResult first = mvc.perform(get("/prescriptions/{id}", signedAtA.getId()).with(as(reader))).andReturn();
        assertThat(first.getResponse().getStatus()).as(body(first)).isEqualTo(200);
        assertThat((String) JsonPath.read(body(first), "$.id")).isEqualTo(signedAtA.getId().toString());
        assertThat(shares(reader)).isEqualTo(before + 1);
        assertLatestShareNames(reader, hospitalA);

        MvcResult second = mvc.perform(get("/prescriptions/{id}", signedAtA.getId()).with(as(reader))).andReturn();
        assertThat(second.getResponse().getStatus()).as(body(second)).isEqualTo(200);
        assertThat(shares(reader)).isEqualTo(before + 2);
    }

    @Test
    @DisplayName("B's own reads of its own records write no RECORD_SHARE row: only a disclosure from another hospital is accounted")
    void readingNothingForeignWritesNoShareRow() throws Exception {
        registerAtB();
        Staff reader = atB.get(StaffRole.DOCTOR);
        long before = shares(reader);

        // A prescription list filtered to a status A's rows do not have: no foreign row on the page.
        MvcResult result = mvc.perform(get("/prescriptions").param("patientId", patient.getId().toString())
            .param("status", "DISPENSED").with(as(reader))).andReturn();
        assertThat(result.getResponse().getStatus()).as(body(result)).isEqualTo(200);
        assertThat((List<?>) JsonPath.read(body(result), "$.content")).isEmpty();
        assertThat(shares(reader)).isEqualTo(before);
    }

    @Test
    @DisplayName("A's draft (never sent) and A's prescription written in an HIV-classified visit are neither listed at B nor readable by id there, and no share row is written for them")
    void neverSentAndSensitiveVisitPrescriptionsStayAtA() throws Exception {
        registerAtB();
        Staff reader = atB.get(StaffRole.DOCTOR);

        List<String> ids = ids(mvc.perform(get("/prescriptions").param("patientId", patient.getId().toString())
            .param("size", "50").with(as(reader))).andReturn(), 200, "$.content[*].id");
        assertThat(ids).contains(signedAtA.getId().toString())
            .doesNotContain(draftAtA.getId().toString(), signedInHivVisitAtA.getId().toString());

        long before = shares(reader);
        for (Prescription withheld : List.of(draftAtA, signedInHivVisitAtA)) {
            MvcResult byId = mvc.perform(get("/prescriptions/{id}", withheld.getId()).with(as(reader))).andReturn();
            assertThat(byId.getResponse().getStatus()).as(withheld.getMedicationName() + ": " + body(byId))
                .isEqualTo(404);
        }
        assertThat(shares(reader)).isEqualTo(before);
    }

    // ── read-only sharing: B never writes A's prescriptions ───────────────

    @Test
    @DisplayName("B's doctor cannot modify, cancel, sign, co-sign, review or resolve A's prescription, and B's pharmacist cannot verify or send it back: every write is refused (403/404) and the row is unchanged")
    void bCannotWriteAsPrescriptions() throws Exception {
        registerAtB();
        Staff doctor = atB.get(StaffRole.DOCTOR);
        Staff pharmacist = atB.get(StaffRole.PHARMACIST);
        Map<String, Object> unchanged = snapshot(signedAtA);
        Map<String, Object> draftUnchanged = snapshot(draftAtA);
        UUID id = signedAtA.getId();

        Map<String, MockHttpServletRequestBuilder> writes = new LinkedHashMap<>();
        writes.put("modify the dose", put("/prescriptions/{id}", id).with(as(doctor)).contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("patientId", patient.getId().toString(),
                "encounterId", visitAtA.getId().toString(), "medicationName", "Amoxicilline",
                "dosage", "1 g", "frequency", "3 fois par jour", "quantity", 30))));
        writes.put("cancel", put("/prescriptions/{id}", id).with(as(doctor)).contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("patientId", patient.getId().toString(),
                "encounterId", visitAtA.getId().toString(), "medicationName", "Amoxicilline", "status", "CANCELLED",
                "withdrawalReason", "Annulation depuis l'hopital B"))));
        writes.put("discontinue", put("/prescriptions/{id}", id).with(as(doctor)).contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("patientId", patient.getId().toString(),
                "encounterId", visitAtA.getId().toString(), "medicationName", "Amoxicilline", "status", "DISCONTINUED",
                "withdrawalReason", "Arret depuis l'hopital B"))));
        writes.put("hard delete", delete("/prescriptions/{id}", id).with(as(doctor)));
        writes.put("cosign", post("/prescriptions/{id}/cosign", id).with(as(doctor)));
        writes.put("allergy review", post("/prescriptions/{id}/allergy-review", id).with(as(doctor))
            .contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("decision", "STOP", "rationale", "Arret depuis B"))));
        writes.put("resolve clarification", post("/prescriptions/{id}/resolve-clarification", id).with(as(doctor))
            .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("response", "Dose maintenue"))));
        writes.put("paediatric dose review", post("/prescriptions/{id}/pediatric-dose-review", id).with(as(doctor))
            .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("reason", "Revue depuis B"))));
        writes.put("pharmacist verify", post("/prescriptions/{id}/pharmacist-verify", id).with(as(pharmacist))
            .contentType(MediaType.APPLICATION_JSON).content("{}"));
        writes.put("request clarification", post("/prescriptions/{id}/request-clarification", id).with(as(pharmacist))
            .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("reason", "Dose a verifier"))));
        // A's draft: B's doctor may not sign it in A's name.
        writes.put("sign A's draft", post("/prescriptions/{id}/sign", draftAtA.getId()).with(as(doctor))
            .contentType(MediaType.APPLICATION_JSON).content("{}"));

        for (Map.Entry<String, MockHttpServletRequestBuilder> write : writes.entrySet()) {
            MvcResult result = mvc.perform(write.getValue()).andReturn();
            assertThat(result.getResponse().getStatus()).as(write.getKey() + ": " + body(result)).isIn(403, 404);
        }
        assertThat(snapshot(signedAtA)).isEqualTo(unchanged);
        assertThat(snapshot(draftAtA)).isEqualTo(draftUnchanged);
    }

    // ── sharing rules: clinical notes ─────────────────────────────────────

    @Test
    @DisplayName("B's nurse reads A's untagged nursing note but never A's behavioural-health note, and the read writes one RECORD_SHARE row for the note that surfaced")
    void untaggedNoteTravelsSensitiveNoteStays() throws Exception {
        registerAtB();
        for (StaffRole role : List.of(StaffRole.NURSE, StaffRole.DOCTOR)) {
            Staff reader = atB.get(role);
            long before = shares(reader);

            List<String> ids = ids(mvc.perform(get("/nurse/notes").param("patientId", patient.getId().toString())
                .with(as(reader))).andReturn(), 200, "$[*].id");

            assertThat(ids).as(role.name()).contains(plainNoteAtA.getId().toString())
                .doesNotContain(sensitiveNoteAtA.getId().toString());
            assertThat(shares(reader)).as(role.name()).isEqualTo(before + 1);
            assertLatestShareNames(reader, hospitalA);
        }
    }

    @Test
    @Disabled("bug: GET /nurse/notes/{noteId} (NursingNoteServiceImpl.getNote) reads findByIdAndHospital_Id at the"
        + " acting hospital only, so A's untagged note that GET /nurse/notes?patientId= shows at B answers 404 by id"
        + " at B; it should answer 200 (and write a RECORD_SHARE row) exactly when the list shows it, as"
        + " GET /prescriptions/{id} does (QA D652)")
    @DisplayName("A's untagged nursing note that B's list shows is readable by id at B too (a list never shows a row its by-id read answers 404 for, QA D623/D652), and the read is audited")
    void sharedNoteIsReadableByIdWhereTheListShowsIt() throws Exception {
        registerAtB();
        Staff reader = atB.get(StaffRole.NURSE);
        long before = shares(reader);

        MvcResult byId = mvc.perform(get("/nurse/notes/{id}", plainNoteAtA.getId()).with(as(reader))).andReturn();

        assertThat(byId.getResponse().getStatus()).as(body(byId)).isEqualTo(200);
        assertThat(shares(reader)).isEqualTo(before + 1);
    }

    @Test
    @DisplayName("A's behavioural-health nursing note is not readable by id at B")
    void sensitiveNoteIsNotReadableByIdAtB() throws Exception {
        registerAtB();
        MvcResult byId = mvc.perform(get("/nurse/notes/{id}", sensitiveNoteAtA.getId())
            .with(as(atB.get(StaffRole.NURSE)))).andReturn();
        assertThat(byId.getResponse().getStatus()).as(body(byId)).isEqualTo(404);
    }

    @Test
    @DisplayName("B's nurse cannot add an addendum to A's nursing note: refused, and the note gains no addendum")
    void bCannotAmendAsNote() throws Exception {
        registerAtB();
        Integer addendaBefore = addenda(plainNoteAtA);

        MvcResult result = mvc.perform(post("/nurse/notes/{id}/addenda", plainNoteAtA.getId())
            .with(as(atB.get(StaffRole.NURSE))).contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("content", "Complement depuis B", "attestAccuracy", true,
                "attestNoAbbreviations", true))))
            .andReturn();

        assertThat(result.getResponse().getStatus()).as(body(result)).isIn(403, 404);
        assertThat(addenda(plainNoteAtA)).isEqualTo(addendaBefore);
    }

    // ── sharing rules: the refused cases ──────────────────────────────────

    @Test
    @DisplayName("Before the patient is seen at B (no registration, no treatment relationship), B's doctor reads none of A's prescriptions or notes, and nothing is accounted as shared")
    void notSeenAtBSharesNothing() throws Exception {
        assertNothingSharedWithB();
    }

    @Test
    @DisplayName("After the patient opts out of sharing, B's doctor and nurse read none of A's prescriptions or notes, on the lists or by id, and no share row is written")
    void optOutWithholdsEverything() throws Exception {
        registerAtB();
        optOuts.save(PatientRecordSharingOptOut.builder().patient(patient).optedOutAt(LocalDateTime.now())
            .reason("Refus du partage inter-etablissements").recordedByUserId(patient.getUser().getId()).build());
        assertNothingSharedWithB();
    }

    @Test
    @DisplayName("When A keeps its records behind explicit consent, B's doctor and nurse read none of A's prescriptions or notes, though the patient is registered at B")
    void sourceHospitalRequiringConsentDisclosesNothing() throws Exception {
        registerAtB();
        Hospital a = hospitals.findById(hospitalA.getId()).orElseThrow();
        a.setRecordAccessPosture(RecordAccessPosture.EXPLICIT_CONSENT);
        hospitals.save(a);
        assertNothingSharedWithB();
    }

    @Test
    @DisplayName("When the patient's chart is restricted, B's doctor and nurse read none of A's records without break-the-glass")
    void restrictedChartDisclosesNothingWithoutBreakGlass() throws Exception {
        registerAtB();
        jdbc.update("UPDATE clinical.patients SET chart_restricted = true WHERE id = ?", patient.getId());
        // B holds a treatment relationship here, so the restriction may be named (RestrictedChartGate:
        // 403 CHART_RESTRICTED, pointing to break-the-glass); it must still disclose nothing.
        assertNothingSharedWithB(true);
    }

    @Test
    @Disabled("bug: GET /prescriptions/{id} on a restricted chart, from a hospital where the patient is not"
        + " registered, is answered by RestrictedChartGate.refusal (via RestrictedChartGuardInterceptor) with 404"
        + " 'patient.notFound' carrying the record's PATIENT id, so a stranger learns the id exists and whose it is;"
        + " it should answer exactly as a missing prescription id does (same 404 message, no patient id)")
    @DisplayName("A restricted chart of a patient never seen at B: B's doctor probing A's prescription id gets the plain 404 of a missing id, never a CHART_RESTRICTED answer naming the patient")
    void restrictedChartIsNotAnOracleForAStranger() throws Exception {
        jdbc.update("UPDATE clinical.patients SET chart_restricted = true WHERE id = ?", patient.getId());
        Staff doctor = atB.get(StaffRole.DOCTOR);

        MvcResult foreign = mvc.perform(get("/prescriptions/{id}", signedAtA.getId()).with(as(doctor))).andReturn();
        MvcResult missing = mvc.perform(get("/prescriptions/{id}", UUID.randomUUID()).with(as(doctor))).andReturn();

        assertThat(foreign.getResponse().getStatus()).as(body(foreign)).isEqualTo(404);
        assertThat(body(foreign)).doesNotContain(patient.getId().toString()).doesNotContain("CHART_RESTRICTED");
        assertThat(JsonPath.<String>read(body(foreign), "$.message"))
            .isEqualTo(JsonPath.<String>read(body(missing), "$.message"));
    }

    // ── helpers ───────────────────────────────────────────────────────────

    /** B's doctor and nurse see none of A's prescriptions or notes, anywhere, and no RECORD_SHARE row is written. */
    private void assertNothingSharedWithB() throws Exception {
        assertNothingSharedWithB(false);
    }

    /** As above; {@code restrictionMayBeNamed}: a by-id read may answer 403 CHART_RESTRICTED instead of 404. */
    private void assertNothingSharedWithB(boolean restrictionMayBeNamed) throws Exception {
        Staff doctor = atB.get(StaffRole.DOCTOR);
        Staff nurse = atB.get(StaffRole.NURSE);
        long doctorBefore = shares(doctor);
        long nurseBefore = shares(nurse);

        MvcResult list = mvc.perform(get("/prescriptions").param("patientId", patient.getId().toString())
            .param("size", "50").with(as(doctor))).andReturn();
        if (list.getResponse().getStatus() == 200) {
            assertThat(JsonPath.<List<String>>read(body(list), "$.content[*].id"))
                .doesNotContain(signedAtA.getId().toString(), draftAtA.getId().toString(),
                    signedInHivVisitAtA.getId().toString());
        } else if (restrictionMayBeNamed && list.getResponse().getStatus() == 403) {
            assertThat(JsonPath.<String>read(body(list), "$.code")).isEqualTo("CHART_RESTRICTED");
        } else {
            assertThat(list.getResponse().getStatus()).as(body(list)).isIn(403, 404);
        }
        MvcResult byId = mvc.perform(get("/prescriptions/{id}", signedAtA.getId()).with(as(doctor))).andReturn();
        assertRefusedById(byId, restrictionMayBeNamed, signedAtA.getMedicationName());

        MvcResult notes = mvc.perform(get("/nurse/notes").param("patientId", patient.getId().toString())
            .with(as(nurse))).andReturn();
        if (notes.getResponse().getStatus() == 200) {
            assertThat(JsonPath.<List<String>>read(body(notes), "$[*].id"))
                .doesNotContain(plainNoteAtA.getId().toString(), sensitiveNoteAtA.getId().toString());
        } else if (restrictionMayBeNamed && notes.getResponse().getStatus() == 403) {
            assertThat(JsonPath.<String>read(body(notes), "$.code")).isEqualTo("CHART_RESTRICTED");
        } else {
            assertThat(notes.getResponse().getStatus()).as(body(notes)).isIn(403, 404);
        }
        MvcResult noteById = mvc.perform(get("/nurse/notes/{id}", plainNoteAtA.getId()).with(as(nurse))).andReturn();
        assertRefusedById(noteById, restrictionMayBeNamed, plainNoteAtA.getNarrative());

        assertThat(shares(doctor)).isEqualTo(doctorBefore);
        assertThat(shares(nurse)).isEqualTo(nurseBefore);
    }

    private static void assertRefusedById(MvcResult result, boolean restrictionMayBeNamed, String content)
            throws Exception {
        int status = result.getResponse().getStatus();
        if (restrictionMayBeNamed && status == 403) {
            assertThat(JsonPath.<String>read(body(result), "$.code")).isEqualTo("CHART_RESTRICTED");
        } else {
            assertThat(status).as(body(result)).isEqualTo(404);
        }
        assertThat(body(result)).doesNotContain(content);
    }

    private com.example.hms.model.Staff staffRow(Staff who, JobTitle title) {
        UserRoleHospitalAssignment assignment = assignments
            .findFirstByUser_IdAndHospital_IdAndActiveTrue(who.user().getId(), who.hospital().getId()).orElseThrow();
        return staffRows.save(com.example.hms.model.Staff.builder()
            .user(who.user()).hospital(who.hospital()).assignment(assignment)
            .jobTitle(title).employmentType(EmploymentType.FULL_TIME)
            .licenseNumber("LIC-" + who.role().name() + "-" + UUID.randomUUID().toString().substring(0, 8))
            .name(who.user().getFirstName() + " " + who.user().getLastName()).active(true).build());
    }

    private Encounter visit(SensitivityCategory category) {
        Encounter visit = Encounter.builder()
            .patient(patient).staff(doctorAtA).hospital(hospitalA).assignment(doctorAssignmentAtA)
            .encounterType(EncounterType.CONSULTATION).encounterDate(LocalDateTime.now().minusDays(2))
            .code("XHE" + tag + CODES.incrementAndGet()).build();
        visit.setSensitivityCategory(category);
        return encounters.save(visit);
    }

    private Prescription prescription(Encounter in, PrescriptionStatus status, String drug) {
        return prescriptions.save(Prescription.builder()
            .patient(patient).staff(doctorAtA).encounter(in).hospital(hospitalA).assignment(doctorAssignmentAtA)
            .medicationName(drug).dosage("500 mg").frequency("2 fois par jour").quantity(BigDecimal.TEN)
            .status(status).build());
    }

    private NursingNote nursingNote(SensitivityCategory category, String narrative) {
        NursingNote note = NursingNote.builder()
            .patient(patient).hospital(hospitalA).author(atA.get(StaffRole.NURSE).user()).authorStaff(nurseAtA)
            .authorName("Infirmiere A").template(NursingNoteTemplate.DAR).narrative(narrative)
            .documentedAt(LocalDateTime.now().minusDays(1)).build();
        note.setSensitivityCategory(category);
        return nursingNotes.save(note);
    }

    /** RECORD_SHARE rows naming this reader and the patient. */
    private long shares(Staff reader) {
        Long n = jdbc.queryForObject("SELECT count(*) FROM support.audit_event_logs WHERE event_type = 'RECORD_SHARE'"
            + " AND patient_id = ? AND user_id = ?", Long.class, patient.getId(), reader.user().getId());
        return n == null ? 0 : n;
    }

    /** The newest RECORD_SHARE row for this reader names the patient, the acting hospital and the source hospital. */
    private void assertLatestShareNames(Staff reader, Hospital source) {
        Map<String, Object> row = jdbc.queryForMap("SELECT patient_id, user_id, hospital_id, details, target_resource_id"
            + " FROM support.audit_event_logs WHERE event_type = 'RECORD_SHARE' AND patient_id = ? AND user_id = ?"
            + " ORDER BY event_timestamp DESC LIMIT 1", patient.getId(), reader.user().getId());
        assertThat(row.get("patient_id")).isEqualTo(patient.getId());
        assertThat(row.get("user_id")).isEqualTo(reader.user().getId());
        assertThat(row.get("target_resource_id")).isEqualTo(patient.getId().toString());
        assertThat(String.valueOf(row.get("details")))
            .contains(source.getId().toString()).contains(reader.hospital().getId().toString());
        assertThat(row.get("hospital_id")).as("the share row is anchored at the reading hospital")
            .isEqualTo(reader.hospital().getId());
    }

    private Map<String, Object> snapshot(Prescription rx) {
        return jdbc.queryForMap("SELECT status, dosage, frequency, medication_name, signed_at, updated_at,"
            + " pharmacist_verified_at, cosigned_at FROM clinical.prescriptions WHERE id = ?", rx.getId());
    }

    private Integer addenda(NursingNote note) {
        return jdbc.queryForObject("SELECT count(*) FROM clinical.nursing_note_addenda WHERE note_id = ?",
            Integer.class, note.getId());
    }

    private static List<String> ids(MvcResult result, int expectedStatus, String path) throws Exception {
        assertThat(result.getResponse().getStatus()).as(body(result)).isEqualTo(expectedStatus);
        return JsonPath.read(body(result), path);
    }

    private static String body(MvcResult result) throws Exception {
        return result.getResponse().getContentAsString();
    }
}

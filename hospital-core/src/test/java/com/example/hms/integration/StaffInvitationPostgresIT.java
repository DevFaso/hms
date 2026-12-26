package com.example.hms.integration;

import com.example.hms.repository.StaffInvitationRepository;
import com.example.hms.service.StaffInvitationNotifier;
import com.example.hms.service.StaffInvitationService;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;

/**
 * V755 (review of #1772): a clinician of hospital A is invited to B, accepts from their own account and works at both.
 * Through the real filters, on a real PostgreSQL: the staff record and the audit rows of each hospital, and what two
 * people do at the same moment.
 */
class StaffInvitationPostgresIT extends CrossHospitalPostgresSupport {

    private static final String INVITATIONS = "/staff-invitations";
    private static final String WAITING = "PENDING";

    @Autowired private StaffInvitationService service;
    @Autowired private StaffInvitationNotifier notifier;
    @Autowired private StaffInvitationRepository invitations;
    @Autowired private PlatformTransactionManager transactions;
    @Autowired private javax.sql.DataSource dataSource;

    private Staff adminOfB;
    /** Works at A, with a staff record there. */
    private Staff doctorOfA;
    private UUID recordAtA;
    private UUID department;

    @BeforeEach
    void aDoctorOfAAndADepartmentOfB() {
        adminOfB = atB.get(StaffRole.ADMIN);
        doctorOfA = atA.get(StaffRole.DOCTOR);
        recordAtA = UUID.randomUUID();
        jdbc.update("""
            INSERT INTO hospital.staff (id, user_id, hospital_id, assignment_id, active, employment_type, job_title,
                created_at, updated_at) VALUES (?, ?, ?, ?, true, 'FULL_TIME', 'DOCTOR', now(), now())
            """, recordAtA, doctorOfA.user().getId(), hospitalA.getId(), assignmentOf(doctorOfA));
        department = UUID.randomUUID();
        jdbc.update("""
            INSERT INTO hospital.departments (id, hospital_id, assignment_id, code, name, email, is_active,
                created_at, updated_at) VALUES (?, ?, ?, ?, 'Maternité', ?, true, now(), now())
            """, department, hospitalB.getId(), assignmentOf(adminOfB), "MAT" + tag, "mat." + tag + "@hospital.test");
    }

    private UUID assignmentOf(Staff who) {
        return assignments.findFirstByUser_IdAndHospital_IdAndActiveTrue(who.user().getId(), who.hospital().getId())
            .orElseThrow().getId();
    }

    // ── requests ─────────────────────────────────────────────────────────

    private MockHttpServletResponse send(Staff who, MockHttpServletRequestBuilder request) throws Exception {
        MockHttpServletResponse answer = mvc.perform(request.with(as(who)).header("Accept-Language", "fr"))
            .andReturn().getResponse();
        answer.setCharacterEncoding("UTF-8");
        return answer;
    }

    private String ok(Staff who, MockHttpServletRequestBuilder request) throws Exception {
        MockHttpServletResponse answer = send(who, request);
        assertThat(answer.getStatus()).as(answer.getContentAsString()).isBetween(200, 299);
        return answer.getContentAsString();
    }

    private static MockHttpServletRequestBuilder body(MockHttpServletRequestBuilder request, String json) {
        return request.contentType(MediaType.APPLICATION_JSON).content(json);
    }

    private MockHttpServletRequestBuilder invitationTo(String identifier) {
        return body(post(INVITATIONS), """
            {"identifier":"%s","roleId":"%s","departmentId":"%s"}
            """.formatted(identifier, roles.findByCode("ROLE_DOCTOR").orElseThrow().getId(), department));
    }

    /** B's admin invites A's doctor; the invitation's id. */
    private UUID invited() throws Exception {
        ok(adminOfB, invitationTo(doctorOfA.user().getUsername()));
        return jdbc.queryForObject("SELECT id FROM security.staff_invitations WHERE invitee_user_id = ? "
            + "ORDER BY created_at DESC LIMIT 1", UUID.class, doctorOfA.user().getId());
    }

    private static MockHttpServletRequestBuilder accept(UUID id) {
        return post("/me/staff-invitations/{id}/accept", id);
    }

    private static MockHttpServletRequestBuilder decline(UUID id) {
        return post("/me/staff-invitations/{id}/decline", id);
    }

    private static MockHttpServletRequestBuilder withdraw(UUID id) {
        return post(INVITATIONS + "/{id}/withdraw", id);
    }

    /** The invitation as B's admin reads it. */
    private Map<String, Object> asSent(UUID id) throws Exception {
        List<Map<String, Object>> rows = JsonPath.read(ok(adminOfB, get(INVITATIONS)), "$.content[?(@.id=='" + id + "')]");
        assertThat(rows).hasSize(1);
        return rows.get(0);
    }

    private String stored(UUID id) {
        return jdbc.queryForObject("SELECT status FROM security.staff_invitations WHERE id = ?", String.class, id);
    }

    private void pastItsDate(UUID id) {
        jdbc.update("UPDATE security.staff_invitations SET expires_at = ? WHERE id = ?",
            LocalDateTime.now().minusMinutes(1), id);
    }

    /** The hospital each audit row of this kind about the invitation (or its assignment) is filed at. */
    private List<UUID> filedAt(String event, UUID resource) {
        return jdbc.queryForList("SELECT hospital_id FROM support.audit_event_logs WHERE event_type = ? AND target_resource_id = ?",
            UUID.class, event, resource.toString());
    }

    private long activeRolesAtB() {
        return jdbc.queryForObject("SELECT count(*) FROM security.user_role_hospital_assignment WHERE user_id = ? "
            + "AND hospital_id = ? AND is_active", Long.class, doctorOfA.user().getId(), hospitalB.getId());
    }

    // ── working at both hospitals ────────────────────────────────────────

    private void leadsAVisitAndPrescribesAtB(UUID record) throws Exception {
        registerAtB();
        Staff samePersonAtB = new Staff(StaffRole.DOCTOR, doctorOfA.user(), hospitalB, doctorOfA.token());
        String visit = ok(samePersonAtB, body(post("/encounters"), """
            {"patientId":"%s","hospitalId":"%s","departmentId":"%s","staffId":"%s","encounterType":"OUTPATIENT",
             "encounterDate":"%s","chiefComplaint":"Fièvre"}
            """.formatted(patient.getId(), hospitalB.getId(), department, record,
                LocalDateTime.now().minusMinutes(5).withNano(0))));
        assertThat(jdbc.queryForObject("SELECT staff_id FROM clinical.encounters WHERE id = ?::uuid", UUID.class,
            JsonPath.<String>read(visit, "$.id"))).isEqualTo(record);
        String prescription = ok(samePersonAtB, body(post("/prescriptions"), """
            {"patientId":"%s","encounterId":"%s","medicationName":"Paracétamol 500 mg","dosage":"500 mg","route":"ORAL",
             "frequency":"3 fois par jour","duration":"5 jours","quantity":15,"quantityUnit":"comprimé"}
            """.formatted(patient.getId(), JsonPath.<String>read(visit, "$.id"))));
        assertThat(jdbc.queryForObject("SELECT staff_id FROM clinical.prescriptions WHERE id = ?::uuid", UUID.class,
            JsonPath.<String>read(prescription, "$.id"))).as("signed with their record at B").isEqualTo(record);
    }

    @Test
    @DisplayName("somebody whose role there was ended comes back in the new one: their record follows, and they work")
    void aRoleEndedEarlierIsNotTheirsAnyMore() throws Exception {
        assign(doctorOfA.user(), hospitalB, StaffRole.NURSE.code);
        UUID nurse = jdbc.queryForObject("SELECT id FROM security.user_role_hospital_assignment WHERE user_id = ? "
            + "AND hospital_id = ?", UUID.class, doctorOfA.user().getId(), hospitalB.getId());
        UUID former = formerRecordAtB("NURSE");
        jdbc.update("UPDATE hospital.staff SET active = true, end_date = NULL, assignment_id = ? WHERE id = ?", nurse, former);
        ok(adminOfB, body(patch("/assignments/{id}/deactivate", nurse), "{}"));
        assertThat(recordAtB()).as("ending a role leaves the record active").containsEntry("active", true);

        ok(doctorOfA, accept(invited()));

        assertThat(recordAtB()).containsEntry("id", former).containsEntry("job_title", "DOCTOR")
            .containsEntry("license_number", null);
        leadsAVisitAndPrescribesAtB(former);
    }

    /** On B's staff now, as a pharmacist, with a licence of that profession. */
    private void pharmacistAtB() {
        assign(doctorOfA.user(), hospitalB, StaffRole.PHARMACIST.code);
        UUID role = jdbc.queryForObject("SELECT id FROM security.user_role_hospital_assignment WHERE user_id = ? "
            + "AND hospital_id = ?", UUID.class, doctorOfA.user().getId(), hospitalB.getId());
        UUID record = formerRecordAtB("PHARMACIST");
        jdbc.update("UPDATE hospital.staff SET active = true, end_date = NULL, assignment_id = ? WHERE id = ?", role, record);
    }

    @Test
    @DisplayName("somebody on the hospital's staff in another profession is not given a second one by an invitation")
    void oneProfessionPerRecord() throws Exception {
        UUID sentBefore = invited();
        pharmacistAtB();

        MockHttpServletResponse refused = send(doctorOfA, accept(sentBefore));
        assertThat(refused.getStatus()).isEqualTo(409);
        assertThat(refused.getContentAsString()).contains("avec une autre profession");
        ok(adminOfB, withdraw(sentBefore));
        ok(adminOfB, invitationTo(doctorOfA.user().getUsername()));

        assertThat(ok(doctorOfA, get("/me/staff-invitations"))).as("answered as any other, and reaches nobody").isEqualTo("[]");
        assertThat(recordAtB()).containsEntry("job_title", "PHARMACIST").containsEntry("license_number", "LIC-" + tag);
        assertThat(activeRolesAtB()).isEqualTo(1);
    }

    @Test
    @DisplayName("each hospital's administrator reads the roles held at their own hospital only")
    void eachAdministratorReadsTheirOwnRoles() throws Exception {
        assign(doctorOfA.user(), hospitalB, StaffRole.NURSE.code);
        jdbc.update("UPDATE hospital.staff SET license_number = ? WHERE id = ?", "LIC-A-" + tag, recordAtA);

        List<String> atHome = JsonPath.read(ok(atA.get(StaffRole.ADMIN), get("/users/{id}", doctorOfA.user().getId())),
            "$.roles[*].code");
        List<String> atB = JsonPath.read(ok(adminOfB, get("/users/{id}", doctorOfA.user().getId())), "$.roles[*].code");

        // Their record at A, the only one they have, is A's to read.
        Map<String, Object> atHomeAnswer = JsonPath.read(ok(atA.get(StaffRole.ADMIN), get("/users/{id}", doctorOfA.user().getId())), "$");
        Map<String, Object> atBAnswer = JsonPath.read(ok(adminOfB, get("/users/{id}", doctorOfA.user().getId())), "$");
        assertThat(atHomeAnswer).containsEntry("staffId", recordAtA.toString()).containsEntry("licenseNumber", "LIC-A-" + tag)
            .containsEntry("profileType", "STAFF");
        assertThat(java.util.Arrays.asList(atBAnswer.get("staffId"), atBAnswer.get("licenseNumber"), atBAnswer.get("profileType")))
            .containsOnlyNulls();
        assertThat(atHome).containsExactly("ROLE_DOCTOR");
        assertThat(atB).containsExactly("ROLE_NURSE");
    }

    @Test
    @DisplayName("accepted, the clinician has a staff record at each hospital, and leads a visit and prescribes at the new one")
    void theyWorkAtBoth() throws Exception {
        UUID id = invited();
        assertThat(activeRolesAtB()).as("nothing before the acceptance").isZero();

        ok(doctorOfA, accept(id));

        Map<String, Object> atNewHospital = jdbc.queryForMap("SELECT id, department_id, job_title, active "
            + "FROM hospital.staff WHERE user_id = ? AND hospital_id = ?", doctorOfA.user().getId(), hospitalB.getId());
        assertThat(atNewHospital).containsEntry("department_id", department).containsEntry("job_title", "DOCTOR")
            .containsEntry("active", true);
        assertThat(jdbc.queryForObject("SELECT hospital_id FROM hospital.staff WHERE id = ?", UUID.class, recordAtA))
            .as("their record at A is as it was").isEqualTo(hospitalA.getId());

        leadsAVisitAndPrescribesAtB((UUID) atNewHospital.get("id"));

        ok(doctorOfA, get("/patients/{id}", patient.getId()));
    }

    @Test
    @DisplayName("the acceptance and the new role are in the journal of the hospital that invited, and in no other")
    void theAcceptanceIsFiledAtTheInvitingHospital() throws Exception {
        UUID id = invited();
        ok(doctorOfA, accept(id));

        UUID assignment = jdbc.queryForObject("SELECT assignment_id FROM security.staff_invitations WHERE id = ?",
            UUID.class, id);
        assertThat(filedAt("STAFF_INVITATION_ACCEPTED", id)).containsExactly(hospitalB.getId());
        assertThat(filedAt("ASSIGNMENT_CONFIRMED", assignment)).containsExactly(hospitalB.getId());
        assertThat(asSent(id)).containsEntry("status", "ACCEPTED");
    }

    /** Their record at B from an earlier time, ended, with the licence and the specialization of {@code title}. */
    private UUID formerRecordAtB(String title) {
        UUID former = UUID.randomUUID();
        jdbc.update("""
            INSERT INTO hospital.staff (id, user_id, hospital_id, assignment_id, active, employment_type, job_title,
                end_date, specialization, license_number, license_expiry_date, license_issuing_authority,
                license_verified_at, license_verified_by, created_at, updated_at)
            VALUES (?, ?, ?, ?, false, 'FULL_TIME', ?, current_date - 30, 'CARDIOLOGY', ?, current_date + 300, 'Ordre',
                now(), ?, now(), now())
            """, former, doctorOfA.user().getId(), hospitalB.getId(), assignmentOf(adminOfB), title, "LIC-" + tag,
            adminOfB.user().getId());
        return former;
    }

    private Map<String, Object> recordAtB() {
        return jdbc.queryForMap("SELECT id, active, job_title, end_date, specialization, license_number, "
            + "license_expiry_date, license_issuing_authority, license_verified_at, license_verified_by "
            + "FROM hospital.staff WHERE user_id = ? AND hospital_id = ?", doctorOfA.user().getId(), hospitalB.getId());
    }

    @Test
    @DisplayName("a record they left at the hospital earlier is taken up again, without the licence of another profession")
    void aFormerRecordIsTakenUpAgain() throws Exception {
        UUID former = formerRecordAtB("NURSE");

        ok(doctorOfA, accept(invited()));

        Map<String, Object> now = recordAtB();
        assertThat(now).containsEntry("id", former).containsEntry("active", true).containsEntry("job_title", "DOCTOR");
        assertThat(now).extracting("end_date", "specialization", "license_number", "license_expiry_date",
            "license_issuing_authority", "license_verified_at", "license_verified_by").containsOnlyNulls();
    }

    @Test
    @DisplayName("what they signed there in the former profession is still printed with its licence; what comes next is not")
    void whatTheySignedKeepsItsLicence() throws Exception {
        UUID former = formerRecordAtB("DOCTOR");
        jdbc.update("UPDATE hospital.staff SET active = true, end_date = NULL, assignment_id = ? WHERE id = ?", doctorRoleAtB(), former);
        leadsAVisitAndPrescribesAtB(former);
        UUID signed = jdbc.queryForObject("SELECT id FROM clinical.prescriptions WHERE staff_id = ?", UUID.class, former);
        UUID draft = UUID.randomUUID();
        jdbc.update("""
            INSERT INTO clinical.prescriptions
            SELECT (jsonb_populate_record(p, jsonb_build_object('id', ?::text, 'status', 'DRAFT'))).*
            FROM clinical.prescriptions p WHERE p.id = ?
            """, draft, signed);
        jdbc.update("UPDATE clinical.prescriptions SET status = 'SIGNED' WHERE id = ?", signed);
        jdbc.update("UPDATE security.user_role_hospital_assignment SET is_active = false WHERE user_id = ? AND hospital_id = ?",
            doctorOfA.user().getId(), hospitalB.getId());

        UUID midwife = roles.findByCode("ROLE_MIDWIFE").orElseGet(() -> roles.save(com.example.hms.model.Role.builder()
            .name("ROLE_MIDWIFE").code("ROLE_MIDWIFE").description("midwife").build())).getId();

        ok(adminOfB, body(post(INVITATIONS), """
            {"identifier":"%s","roleId":"%s"}
            """.formatted(doctorOfA.user().getUsername(), midwife)));
        ok(doctorOfA, accept(jdbc.queryForObject("SELECT id FROM security.staff_invitations WHERE invitee_user_id = ?",
            UUID.class, doctorOfA.user().getId())));

        assertThat(recordAtB()).containsEntry("job_title", "MIDWIFE").containsEntry("license_number", null);
        assertThat(jdbc.queryForMap("SELECT prescriber_license_number, prescriber_specialization FROM clinical.prescriptions "
            + "WHERE id = ?", signed)).containsEntry("prescriber_license_number", "LIC-" + tag)
            .containsEntry("prescriber_specialization", "CARDIOLOGY");
        assertThat(jdbc.queryForMap("SELECT prescriber_license_number, prescriber_credentials_kept_at "
            + "FROM clinical.prescriptions WHERE id = ?", draft).values()).as("not signed yet").containsOnlyNulls();
        jdbc.update("UPDATE hospital.staff SET license_number = 'LIC-NOUVELLE' WHERE id = ?", former);
        assertThat(printed(signed)).contains("LIC-" + tag).doesNotContain("LIC-NOUVELLE");
    }

    private UUID doctorRoleAtB() {
        assign(doctorOfA.user(), hospitalB, StaffRole.DOCTOR.code);
        return jdbc.queryForObject("SELECT id FROM security.user_role_hospital_assignment WHERE user_id = ? "
            + "AND hospital_id = ?", UUID.class, doctorOfA.user().getId(), hospitalB.getId());
    }

    /** The text of the printed ordonnance, as its prescriber gets it at B. */
    private String printed(UUID prescription) throws Exception {
        byte[] pdf = mvc.perform(get("/prescriptions/{id}/ordonnance", prescription)
                .with(as(new Staff(StaffRole.DOCTOR, doctorOfA.user(), hospitalB,
                    token(doctorOfA.user().getUsername(), doctorOfA.user().getId(), hospitalB.getId(), "MIDWIFE")))))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
            .andReturn().getResponse().getContentAsByteArray();
        try (org.apache.pdfbox.pdmodel.PDDocument document = org.apache.pdfbox.pdmodel.PDDocument.load(pdf)) {
            return new org.apache.pdfbox.text.PDFTextStripper().getText(document);
        }
    }

    // ── a role that was deactivated here ─────────────────────────────────

    /** They accepted, worked at B, and B's admin deactivated their role there; that role. */
    private UUID deactivatedAtB() throws Exception {
        ok(doctorOfA, accept(invited()));
        UUID role = jdbc.queryForObject("SELECT id FROM security.user_role_hospital_assignment WHERE user_id = ? "
            + "AND hospital_id = ?", UUID.class, doctorOfA.user().getId(), hospitalB.getId());
        ok(adminOfB, body(patch("/assignments/{id}/deactivate", role), "{}"));
        assertThat(activeRolesAtB()).isZero();
        return role;
    }

    @Test
    @DisplayName("somebody whose role was deactivated is invited again: they receive it, and accepting gives that role back")
    void invitedAgainAfterADeactivation() throws Exception {
        UUID role = deactivatedAtB();

        ok(adminOfB, invitationTo(doctorOfA.user().getUsername()));

        List<String> received = JsonPath.read(ok(doctorOfA, get("/me/staff-invitations")), "$[*].id");
        assertThat(received).as("the invitation reached them").hasSize(1);
        ok(doctorOfA, accept(UUID.fromString(received.get(0))));
        assertThat(jdbc.queryForList("SELECT id FROM security.user_role_hospital_assignment WHERE user_id = ? "
            + "AND hospital_id = ? AND is_active AND confirmation_verified_at IS NOT NULL AND confirmation_code IS NULL",
            UUID.class, doctorOfA.user().getId(), hospitalB.getId())).as("the same row, once").containsExactly(role);
        assertThat(recordAtB()).containsEntry("active", true).containsEntry("job_title", "DOCTOR");
        leadsAVisitAndPrescribesAtB((UUID) recordAtB().get("id"));
    }

    @Test
    @DisplayName("a new code issued without sending it is read by the admin who issued it, can be sent, and brings the person back")
    void aCodeNotSentIsNotLost() throws Exception {
        UUID role = deactivatedAtB();
        // Registered by somebody else: the code is read by whoever issued it.
        jdbc.update("UPDATE security.user_role_hospital_assignment SET registered_by_user_id = ? WHERE id = ?",
            atA.get(StaffRole.ADMIN).user().getId(), role);

        String issued = ok(adminOfB, post("/assignments/{id}/regenerate-code", role).param("resendNotifications", "false"));

        assertThat(JsonPath.<List<String>>read(issued, "$.availableActions"))
            .contains("REVEAL_CODE", "RESEND_ACTIVATION", "REGENERATE_CODE");
        String code = JsonPath.read(ok(adminOfB, post("/assignments/{id}/activation-code", role)), "$.confirmationCode");
        assertThat(code).isNotBlank();
        assertThat(JsonPath.<List<String>>read(ok(adminOfB, body(post("/assignments/term-search"),
            "{\"search\":\"" + doctorOfA.user().getUsername() + "\"}")),
            "$.content[*].id")).as("found by the person's name in the list").contains(role.toString());
        ok(adminOfB, body(post("/assignments/{id}/confirm", role), "{\"confirmationCode\":\"" + code + "\"}"));
        assertThat(activeRolesAtB()).isEqualTo(1);
    }

    @Test
    @DisplayName("a role deactivated after the invitation was sent is not given back by it; one sent afterwards is")
    void anInvitationSentBeforeADeactivationIsClosed() throws Exception {
        UUID role = deactivatedAtB();
        ok(adminOfB, post("/assignments/{id}/regenerate-code", role).param("resendNotifications", "false"));
        String code = JsonPath.read(ok(adminOfB, post("/assignments/{id}/activation-code", role)), "$.confirmationCode");
        UUID before = invited();
        ok(adminOfB, body(post("/assignments/{id}/confirm", role), "{\"confirmationCode\":\"" + code + "\"}"));

        ok(adminOfB, body(patch("/assignments/{id}/deactivate", role), "{}"));

        assertThat(send(doctorOfA, accept(before)).getStatus()).isEqualTo(409);
        assertThat(activeRolesAtB()).isZero();
        assertThat(JsonPath.<List<String>>read(ok(doctorOfA, get("/me/staff-invitations")), "$[*].id")).isEmpty();
        assertThat(asSent(before)).as("the hospital reads it as before").containsEntry("status", WAITING);
        assertThat(filedAt("STAFF_INVITATION_WITHDRAWN", before)).isEmpty();
        ok(doctorOfA, accept(invited()));
        assertThat(activeRolesAtB()).isEqualTo(1);
    }

    @Test
    @DisplayName("an invitation its person declined is closed with the role like any other")
    void aDeclinedInvitationIsClosedAlike() throws Exception {
        UUID role = deactivatedAtB();
        UUID declined = invited();
        ok(doctorOfA, decline(declined));

        ok(adminOfB, body(patch("/assignments/{id}/deactivate", role), "{}"));

        assertThat(asSent(declined)).containsEntry("status", WAITING);
    }

    @Test
    @DisplayName("an invitation sent after the deactivation survives an edit that changes neither the role nor its state")
    void anEditOfTheStartDateClosesNothing() throws Exception {
        UUID role = deactivatedAtB();
        UUID after = invited();

        ok(adminOfB, body(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/assignments/{id}", role),
            """
            {"userId":"%s","roleId":"%s","hospitalId":"%s","startDate":"2026-01-05"}
            """.formatted(doctorOfA.user().getId(), roles.findByCode("ROLE_DOCTOR").orElseThrow().getId(), hospitalB.getId())));

        ok(doctorOfA, accept(after));
        assertThat(activeRolesAtB()).isEqualTo(1);
    }

    @org.junit.jupiter.params.ParameterizedTest(name = "{0}")
    @org.junit.jupiter.params.provider.ValueSource(strings = {"role", "hospital"})
    @DisplayName("race: a role changed or moved by somebody else while its deactivation waits is left as they set it")
    void aDeactivationNeverActsOnAnotherRole(String changed) throws Exception {
        ok(doctorOfA, accept(invited()));
        UUID role = assignments.findFirstByUser_IdAndHospital_IdAndActiveTrue(doctorOfA.user().getId(), hospitalB.getId())
            .orElseThrow().getId();
        UUID nurse = roles.findByCode("ROLE_NURSE").orElseThrow().getId();
        // One row per person, hospital and role: their role at A makes room for the one moved there.
        jdbc.update("UPDATE security.user_role_hospital_assignment SET role_id = ? WHERE id = ?", nurse, assignmentOf(doctorOfA));
        boolean moved = "hospital".equals(changed);
        String column = moved ? "hospital_id" : "role_id";
        UUID value = moved ? hospitalA.getId() : nurse;
        java.util.concurrent.ExecutorService other = java.util.concurrent.Executors.newSingleThreadExecutor();
        try (java.sql.Connection edit = java.util.Objects.requireNonNull(jdbc.getDataSource()).getConnection()) {
            edit.setAutoCommit(false);
            try (java.sql.Statement sql = edit.createStatement()) {
                sql.execute("UPDATE security.user_role_hospital_assignment SET " + column + " = '" + value + "' WHERE id = '" + role + "'");
                java.util.concurrent.Future<MockHttpServletResponse> answer = other.submit(
                    () -> send(adminOfB, body(patch("/assignments/{id}/deactivate", role), "{}")));
                org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(20)).until(() -> jdbc.queryForObject(
                    "SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock' "
                        + "AND query ILIKE '%user_role_hospital_assignment%'", Long.class) > 0);
                edit.commit();
                assertThat(answer.get(30, java.util.concurrent.TimeUnit.SECONDS).getStatus()).isEqualTo(409);
            }
        } finally {
            other.shutdownNow();
        }
        assertThat(jdbc.queryForMap("SELECT " + column + ", is_active FROM security.user_role_hospital_assignment WHERE id = ?", role))
            .containsEntry(column, value).containsEntry("is_active", true);
    }

    @org.junit.jupiter.params.ParameterizedTest(name = "{0}")
    @org.junit.jupiter.params.provider.ValueSource(strings = {"the role", "the staff record", "every role of the person"})
    @DisplayName("race: a removal that waited for an acceptance being saved takes the role away all the same")
    void aRemovalSeesTheAcceptanceItWaitedFor(String what) throws Exception {
        UUID role = deactivatedAtB();
        UUID open = invited();
        UUID record = (UUID) recordAtB().get("id");
        MockHttpServletRequestBuilder removal = switch (what) {
            case "the role" -> body(patch("/assignments/{id}/deactivate", role), "{}");
            case "the staff record" -> org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .delete("/staff/{id}", record);
            default -> org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .delete("/assignments/user/{id}", doctorOfA.user().getId());
        };
        java.util.concurrent.ExecutorService other = java.util.concurrent.Executors.newSingleThreadExecutor();
        try (java.sql.Connection acceptance = java.util.Objects.requireNonNull(jdbc.getDataSource()).getConnection()) {
            acceptance.setAutoCommit(false);
            try (java.sql.Statement sql = acceptance.createStatement()) {
                sql.execute("SELECT 1 FROM security.staff_invitations WHERE id = '" + open + "' FOR UPDATE");
                java.util.concurrent.Future<MockHttpServletResponse> answer = other.submit(() -> send(adminOfB, removal));
                org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(20)).until(() -> jdbc.queryForObject(
                    "SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock' AND query ILIKE '%staff_invitations%'",
                    Long.class) > 0);
                sql.execute("UPDATE security.staff_invitations SET status = 'ACCEPTED' WHERE id = '" + open + "'");
                sql.execute("UPDATE security.user_role_hospital_assignment SET is_active = true WHERE id = '" + role + "'");
                acceptance.commit();
                assertThat(answer.get(30, java.util.concurrent.TimeUnit.SECONDS).getStatus()).isBetween(200, 299);
            }
        } finally {
            other.shutdownNow();
        }
        assertThat(activeRolesAtB()).isZero();
    }

    @Test
    @DisplayName("a nurse's role edited to doctor, then accepted: the record does not keep the nurse's licence")
    void anEditedRoleDoesNotCarryTheFormerLicence() throws Exception {
        assign(doctorOfA.user(), hospitalB, StaffRole.NURSE.code);
        UUID role = jdbc.queryForObject("SELECT id FROM security.user_role_hospital_assignment WHERE user_id = ? "
            + "AND hospital_id = ?", UUID.class, doctorOfA.user().getId(), hospitalB.getId());
        UUID record = formerRecordAtB("NURSE");
        jdbc.update("UPDATE hospital.staff SET active = true, end_date = NULL, assignment_id = ? WHERE id = ?", role, record);
        jdbc.update("UPDATE security.user_role_hospital_assignment SET confirmation_verified_at = now() WHERE id = ?", role);
        ok(adminOfB, body(patch("/assignments/{id}/deactivate", role), "{}"));
        ok(adminOfB, body(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/assignments/{id}", role),
            """
            {"userId":"%s","roleId":"%s","hospitalId":"%s"}
            """.formatted(doctorOfA.user().getId(), roles.findByCode("ROLE_DOCTOR").orElseThrow().getId(), hospitalB.getId())));

        ok(doctorOfA, accept(invited()));

        assertThat(recordAtB()).containsEntry("id", record).containsEntry("job_title", "DOCTOR")
            .containsEntry("license_number", null).containsEntry("specialization", null);
    }

    @Test
    @DisplayName("V758: a row already left waiting that way is given the date its holder accepted it")
    void rowsAlreadyWaitingAreRepaired() throws Exception {
        UUID role = deactivatedAtB();
        ok(adminOfB, post("/assignments/{id}/regenerate-code", role).param("resendNotifications", "false"));
        jdbc.update("UPDATE security.user_role_hospital_assignment SET previously_verified_at = NULL WHERE id = ?", role);

        jdbc.execute(new org.springframework.core.io.ClassPathResource(
            "db/migration/V758__assignment_previously_verified.sql").getContentAsString(java.nio.charset.StandardCharsets.UTF_8));

        assertThat(jdbc.queryForObject("SELECT a.previously_verified_at = i.responded_at FROM "
            + "security.user_role_hospital_assignment a JOIN security.staff_invitations i ON i.assignment_id = a.id "
            + "WHERE a.id = ?", Boolean.class, role)).isTrue();
    }

    @Test
    @DisplayName("somebody left waiting for a code nobody gave them is invited, and answers from their own account")
    void anInvitationReplacesACodeThatWaits() throws Exception {
        UUID role = deactivatedAtB();
        ok(adminOfB, post("/assignments/{id}/regenerate-code", role).param("resendNotifications", "false"));

        ok(doctorOfA, accept(invited()));

        assertThat(jdbc.queryForMap("SELECT is_active, confirmation_code FROM security.user_role_hospital_assignment "
            + "WHERE id = ?", role)).containsEntry("is_active", true).containsEntry("confirmation_code", null);
    }

    @Test
    @DisplayName("somebody back in the same profession keeps the licence and the specialization recorded there")
    void theSameProfessionKeepsItsLicence() throws Exception {
        formerRecordAtB("DOCTOR");

        ok(doctorOfA, accept(invited()));

        assertThat(recordAtB()).containsEntry("active", true).containsEntry("license_number", "LIC-" + tag)
            .containsEntry("specialization", "CARDIOLOGY");
    }

    // ── on whose authority ───────────────────────────────────────────────

    @Test
    @DisplayName("an invitation is not accepted once its sender is no longer an administrator of the hospital")
    void theSenderMustStillAdminister() throws Exception {
        UUID id = invited();
        jdbc.update("UPDATE security.user_role_hospital_assignment SET is_active = false WHERE id = ?",
            assignmentOf(adminOfB));

        MockHttpServletResponse refused = send(doctorOfA, accept(id));

        assertThat(refused.getStatus()).isEqualTo(409);
        assertThat(refused.getContentAsString()).contains("ne peut plus être acceptée");
        assertThat(activeRolesAtB()).isZero();
        assertThat(stored(id)).isEqualTo(WAITING);
    }

    @Test
    @DisplayName("another administrator of the hospital withdraws an invitation; it is then never accepted")
    void withdrawn() throws Exception {
        UUID id = invited();
        assertThat(send(atA.get(StaffRole.ADMIN), withdraw(id)).getStatus()).as("another hospital's").isEqualTo(404);
        assertThat(send(atB.get(StaffRole.DOCTOR), withdraw(id)).getStatus()).isEqualTo(403);
        assertThat(stored(id)).isEqualTo(WAITING);

        ok(adminOfB, withdraw(id));

        assertThat(asSent(id)).containsEntry("status", "WITHDRAWN");
        assertThat(filedAt("STAFF_INVITATION_WITHDRAWN", id)).containsExactly(hospitalB.getId());
        assertThat(ok(doctorOfA, get("/me/staff-invitations"))).isEqualTo("[]");
        assertThat(send(doctorOfA, accept(id)).getStatus()).isEqualTo(409);
        assertThat(send(adminOfB, withdraw(id)).getStatus()).as("once").isEqualTo(409);
        assertThat(activeRolesAtB()).isZero();
    }

    // ── what the inviting hospital learns ────────────────────────────────

    @Test
    @DisplayName("every invitation expires exactly seven days after the date it shows")
    void oneInstantForBothDates() throws Exception {
        invited();
        ok(adminOfB, invitationTo("personne." + tag.toLowerCase()));

        assertThat(jdbc.queryForList("SELECT expires_at = created_at + interval '7 days' FROM security.staff_invitations "
            + "WHERE hospital_id = ?", Boolean.class, hospitalB.getId())).hasSize(2).containsOnly(true);
    }

    @Test
    @DisplayName("a refusal is never told: to the hospital it waits, then expires, as one to an unknown identifier does")
    void aRefusalReadsAsNoAnswer() throws Exception {
        UUID declined = invited();
        ok(adminOfB, invitationTo("personne." + tag.toLowerCase()));
        UUID unknown = jdbc.queryForObject("SELECT id FROM security.staff_invitations WHERE hospital_id = ? "
            + "AND invitee_user_id IS NULL", UUID.class, hospitalB.getId());
        ok(doctorOfA, decline(declined));
        assertThat(stored(declined)).isEqualTo("DECLINED");

        assertThat(asSent(declined)).containsEntry("status", WAITING).containsEntry("respondedAt", null);
        assertThat(filedAt("STAFF_INVITATION_DECLINED", declined)).as("in no hospital's journal")
            .hasSize(1).containsOnlyNulls();

        pastItsDate(declined);
        pastItsDate(unknown);
        service.expireOverdue();
        for (UUID id : List.of(declined, unknown)) {
            assertThat(asSent(id)).containsEntry("status", "EXPIRED").containsEntry("respondedAt", null);
            assertThat(filedAt("STAFF_INVITATION_EXPIRED", id)).containsExactly(hospitalB.getId());
        }
        service.expireOverdue();
        assertThat(filedAt("STAFF_INVITATION_EXPIRED", declined)).as("told once").hasSize(1);
        assertThat(stored(declined)).isEqualTo("DECLINED");
    }

    @Test
    @DisplayName("a declined invitation is withdrawn like any other: the answer says nothing about the account")
    void aRefusedOneIsWithdrawnAlike() throws Exception {
        UUID id = invited();
        ok(doctorOfA, decline(id));

        assertThat(JsonPath.<String>read(ok(adminOfB, withdraw(id)), "$.status")).isEqualTo("WITHDRAWN");
    }

    // ── at the same moment ───────────────────────────────────────────────

    @Test
    @DisplayName("race: more invitations at once than the database has connections: the limit holds, and none waits")
    void theLimitHoldsInParallel() throws Exception {
        int sent = dataSource.unwrap(com.zaxxer.hikari.HikariDataSource.class).getMaximumPoolSize() + 20;
        CountDownLatch together = new CountDownLatch(1);
        List<CompletableFuture<Integer>> answers = new ArrayList<>();
        for (int i = 0; i < sent; i++) {
            String identifier = "personne" + i + "." + tag.toLowerCase();
            answers.add(CompletableFuture.supplyAsync(() -> {
                try {
                    together.await(30, TimeUnit.SECONDS);
                    return send(adminOfB, invitationTo(identifier)).getStatus();
                } catch (Exception failed) {
                    throw new IllegalStateException(failed);
                }
            }, task -> new Thread(task).start()));
        }
        long start = System.nanoTime();
        together.countDown();
        List<Integer> statuses = answers.stream().map(CompletableFuture::join).toList();

        assertThat(TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - start)).as("nobody waited for a connection")
            .isLessThan(20);
        assertThat(statuses).as("sent, asked to try again, or past the limit").allMatch(List.of(202, 400, 409)::contains);
        int accepted = java.util.Collections.frequency(statuses, 202);
        assertThat(accepted).isBetween(1, StaffInvitationService.MAX_PER_HOUR);
        for (int i = accepted; i < StaffInvitationService.MAX_PER_HOUR; i++) {
            ok(adminOfB, invitationTo("encore" + i + "." + tag.toLowerCase()));
        }
        assertThat(send(adminOfB, invitationTo("trop." + tag.toLowerCase())).getStatus()).isEqualTo(400);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM security.staff_invitations WHERE hospital_id = ?",
            Integer.class, hospitalB.getId())).isEqualTo(StaffInvitationService.MAX_PER_HOUR);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM support.audit_event_logs WHERE event_type = "
            + "'STAFF_INVITATION_SENT' AND status = 'SUCCESS' AND user_id = ?", Integer.class, adminOfB.user().getId()))
            .as("each is in the journal").isEqualTo(StaffInvitationService.MAX_PER_HOUR);
    }

    @Test
    @DisplayName("race: two administrators inviting the same person at once leave one invitation to answer")
    void twoAdministratorsAtOnce() throws Exception {
        com.example.hms.model.User second = user("xh.admin2", "Admin");
        assign(second, hospitalB, StaffRole.ADMIN.code);
        idleSessions.touch(second.getId());
        Staff otherAdmin = new Staff(StaffRole.ADMIN, second, hospitalB,
            token(second.getUsername(), second.getId(), hospitalB.getId(), "HOSPITAL_ADMIN"));
        CountDownLatch counted = new CountDownLatch(1);
        CountDownLatch mayCommit = new CountDownLatch(1);
        // The first is being saved: it holds the hospital's turn, and its row is not visible yet.
        CompletableFuture<Void> first = CompletableFuture.runAsync(() ->
            new TransactionTemplate(transactions).executeWithoutResult(status -> {
                assertThat(invitations.takeTurn(hospitalB.getId())).isTrue();
                jdbc.update("""
                    INSERT INTO security.staff_invitations (id, hospital_id, role_id, invited_by_user_id, invitee_user_id,
                        status, expires_at, created_at, updated_at)
                    VALUES (?, ?, ?, ?, ?, 'PENDING', now() + interval '7 days', now(), now())
                    """, UUID.randomUUID(), hospitalB.getId(), roles.findByCode("ROLE_DOCTOR").orElseThrow().getId(),
                    adminOfB.user().getId(), doctorOfA.user().getId());
                counted.countDown();
                try {
                    mayCommit.await(60, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }));
        assertThat(counted.await(30, TimeUnit.SECONDS)).isTrue();
        try {
            MockHttpServletResponse meanwhile = send(otherAdmin, invitationTo(doctorOfA.user().getUsername()));
            assertThat(meanwhile.getStatus()).isEqualTo(409);
            assertThat(meanwhile.getContentAsString()).contains("Réessayez dans un instant");
        } finally {
            mayCommit.countDown();
        }
        first.get(30, TimeUnit.SECONDS);

        assertThat(send(otherAdmin, invitationTo(doctorOfA.user().getUsername())).getStatus())
            .as("answered like any other").isEqualTo(202);
        assertThat(JsonPath.<List<Object>>read(ok(doctorOfA, get("/me/staff-invitations")), "$")).hasSize(1);
    }

    /** Accepts the two invitations at the same moment: the answers, in order. */
    private List<Integer> acceptedTogether(UUID one, UUID other) {
        CountDownLatch together = new CountDownLatch(1);
        List<CompletableFuture<Integer>> answers = java.util.stream.Stream.of(one, other).map(id ->
            CompletableFuture.supplyAsync(() -> {
                try {
                    together.await(30, TimeUnit.SECONDS);
                    return send(doctorOfA, accept(id)).getStatus();
                } catch (Exception failed) {
                    throw new IllegalStateException(failed);
                }
            }, task -> new Thread(task).start())).toList();
        together.countDown();
        return answers.stream().map(CompletableFuture::join).toList();
    }

    @org.junit.jupiter.params.ParameterizedTest(name = "with a record they had there earlier: {0}")
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    @DisplayName("race: two roles of two professions accepted at once: one is given")
    void twoProfessionsAcceptedAtOnce(boolean formerRecord) throws Exception {
        if (formerRecord) {
            formerRecordAtB("PHARMACIST");
        }
        UUID asDoctor = invited();
        ok(adminOfB, body(post(INVITATIONS), """
            {"identifier":"%s","roleId":"%s"}
            """.formatted(doctorOfA.user().getUsername(), roles.findByCode("ROLE_NURSE").orElseThrow().getId())));
        UUID asNurse = jdbc.queryForObject("SELECT id FROM security.staff_invitations WHERE invitee_user_id = ? AND id <> ?",
            UUID.class, doctorOfA.user().getId(), asDoctor);

        assertThat(acceptedTogether(asDoctor, asNurse)).containsExactlyInAnyOrder(200, 409);

        assertThat(activeRolesAtB()).isEqualTo(1);
        UUID left = "PENDING".equals(stored(asDoctor)) ? asDoctor : asNurse;
        assertThat(send(doctorOfA, accept(left)).getStatus()).as("nor afterwards").isEqualTo(409);
        String role = jdbc.queryForObject("SELECT r.code FROM security.user_role_hospital_assignment a JOIN security.roles r "
            + "ON r.id = a.role_id WHERE a.user_id = ? AND a.hospital_id = ? AND a.is_active", String.class,
            doctorOfA.user().getId(), hospitalB.getId());
        assertThat(recordAtB()).as("the record is of the role given").containsEntry("job_title", role.substring(5));
    }

    @Test
    @DisplayName("race: an acceptance being saved when the sweep passes stays accepted")
    void theSweepNeverUndoesAnAcceptance() throws Exception {
        UUID id = invited();
        pastItsDate(id);
        UUID assignment = assignmentOf(doctorOfA);
        CountDownLatch answered = new CountDownLatch(1);
        CountDownLatch mayCommit = new CountDownLatch(1);
        CompletableFuture<Void> acceptance = CompletableFuture.runAsync(() ->
            new TransactionTemplate(transactions).executeWithoutResult(status -> {
                jdbc.update("UPDATE security.staff_invitations SET status = 'ACCEPTED', assignment_id = ? WHERE id = ?",
                    assignment, id);
                answered.countDown();
                try {
                    mayCommit.await(60, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }));
        assertThat(answered.await(30, TimeUnit.SECONDS)).isTrue();
        CompletableFuture<Integer> sweep = CompletableFuture.supplyAsync(service::expireOverdue);
        try {
            assertThatThrownBy(() -> sweep.get(2, TimeUnit.SECONDS)).as("it waits").isInstanceOf(TimeoutException.class);
        } finally {
            mayCommit.countDown();
        }
        acceptance.get(30, TimeUnit.SECONDS);
        sweep.get(30, TimeUnit.SECONDS);

        assertThat(jdbc.queryForMap("SELECT status, assignment_id FROM security.staff_invitations WHERE id = ?", id))
            .containsEntry("status", "ACCEPTED").containsEntry("assignment_id", assignment);
        assertThat(filedAt("STAFF_INVITATION_EXPIRED", id)).isEmpty();
    }

    // ── the notice ───────────────────────────────────────────────────────

    @Test
    @DisplayName("invited again and again by one hospital, a person is told three times a month, and still finds the invitation")
    void noticesAreFew() throws Exception {
        UUID last = null;
        for (int i = 0; i < 5; i++) {
            if (last != null) {
                ok(adminOfB, withdraw(last));
            }
            last = invited();
            notifier.notifyPending();
        }

        assertThat(jdbc.queryForObject("SELECT count(*) FROM security.notifications WHERE recipient_username = ? "
            + "AND type = 'STAFF_INVITATION'", Integer.class, doctorOfA.user().getUsername())).isEqualTo(3);
        assertThat(JsonPath.<List<Object>>read(ok(doctorOfA, get("/me/staff-invitations")), "$")).hasSize(1);
    }

    @Test
    @DisplayName("the invited person finds one notice in the portal, whatever the number of sweeps")
    void oneNoticeInThePortal() throws Exception {
        UUID id = invited();

        notifier.notifyPending();
        notifier.notifyPending();

        assertThat(jdbc.queryForObject("SELECT count(*) FROM security.notifications WHERE recipient_username = ? "
            + "AND type = 'STAFF_INVITATION'", Integer.class, doctorOfA.user().getUsername())).isEqualTo(1);
        assertThat(invitations.findById(id).orElseThrow().getNotifiedAt()).isNotNull();
    }
}

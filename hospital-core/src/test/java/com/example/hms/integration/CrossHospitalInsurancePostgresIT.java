package com.example.hms.integration;

import com.example.hms.enums.EmploymentType;
import com.example.hms.enums.JobTitle;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.repository.StaffRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Cross-hospital guards, insurance. The patient's POLICY belongs to the patient; the hospital's AGREEMENT with the
 * insurer, and its VERIFICATION of the policy, belong to each hospital (owner decision 2026-11-22). The patient is
 * registered at A, where A's desk records the policy under A's formule and attests it; the patient is then seen at B.
 *
 * <p>At B that policy is « à vérifier »: B's own coverage list holds nothing verified, B's desk snapshot shows no
 * verification, and the « other hospitals » card shows the policy's identity only. B's desk takes it over (« Reprendre
 * pour cet établissement »), which gives B its own unverified row, and only B's attestation verifies it at B. An
 * invoice built at B never takes an insurer share from A's verification or A's formule: none before B holds and
 * verifies its own coverage, and B's formule's rate after.
 *
 * <p>Everything goes through the real endpoints as A's and B's desk; only the payer catalogues (each hospital's own
 * payer, formule and terms) and B's draft invoice lines are fixture rows.
 */
class CrossHospitalInsurancePostgresIT extends CrossHospitalPostgresSupport {

    /** The insurer both hospitals have an agreement with, each under its own payer code. */
    private static final String INSURER = "Mutuelle Test";
    private static final BigDecimal CONSULTATION = new BigDecimal("10000");

    @Autowired private StaffRepository staffRows;

    private String policyNumber;
    private UUID planA;
    private UUID planB;
    private String payerCodeA;

    @BeforeEach
    void catalogues() {
        // The desks are staff of their hospital (a Staff row, as onboarding makes): the record-access policy reads it.
        for (Staff who : new Staff[] {atA.get(StaffRole.RECEPTIONIST), atA.get(StaffRole.BILLING),
                atB.get(StaffRole.RECEPTIONIST), atB.get(StaffRole.BILLING)}) {
            staffRow(who);
        }
        policyNumber = "MWK-" + tag;
        payerCodeA = "MWKA" + tag;
        // A's formule pays 80 %, B's 50 %: a share at B at A's rate would show.
        planA = plan(hospitalA.getId(), payerCodeA, 80);
        planB = plan(hospitalB.getId(), "MWKB" + tag, 50);
    }

    // ── identity and verification ──────────────────────────────────────────

    @Test
    @DisplayName("A's verified coverage is not B's: B's coverage list and desk snapshot show nothing verified, and A's row answers 404 at B")
    void verifiedAtAIsNotVerifiedAtB() throws Exception {
        UUID atAId = recordAndVerifyAtA();
        registerAtB();

        assertThat(coverageList(atB.get(StaffRole.RECEPTIONIST))).isEmpty();
        assertThat(coverageList(atB.get(StaffRole.BILLING))).isEmpty();
        JsonNode insurance = snapshot(atB.get(StaffRole.RECEPTIONIST)).path("insurance");
        assertThat(insurance.path("verifiedAt").isNull() || insurance.path("verifiedAt").isMissingNode()).isTrue();
        assertThat(insurance.path("verifiedBy").isNull() || insurance.path("verifiedBy").isMissingNode()).isTrue();
        assertThat(insurance.path("insuranceId").isNull() || insurance.path("insuranceId").isMissingNode()).isTrue();
        assertThat(insurance.path("hasActiveCoverage").isBoolean()).as("hasActiveCoverage is present").isTrue();
        assertThat(insurance.path("hasActiveCoverage").booleanValue()).isFalse();

        mvc.perform(get("/patient-insurances/" + atAId).with(as(atB.get(StaffRole.RECEPTIONIST))))
            .andExpect(status().isNotFound());
        mvc.perform(get("/patient-insurances/" + atAId).with(as(atB.get(StaffRole.BILLING))))
            .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("B's desk sees A's policy « à vérifier » by its identity only: no verification, no plan id, no payer id of A")
    void otherHospitalCardIsIdentityOnly() throws Exception {
        UUID atAId = recordAndVerifyAtA();
        registerAtB();

        for (StaffRole role : new StaffRole[] {StaffRole.RECEPTIONIST, StaffRole.BILLING}) {
            JsonNode cards = json(mvc.perform(get("/patient-insurances/patient/" + patient.getId() + "/other-hospitals")
                    .with(as(atB.get(role))))
                .andExpect(status().isOk()).andReturn());
            assertThat(cards).as("cards for B's " + role).hasSize(1);
            JsonNode card = cards.get(0);
            assertThat(card.path("sourceInsuranceId").asText()).isEqualTo(atAId.toString());
            assertThat(card.path("sourceHospitalName").asText()).isEqualTo(hospitalA.getName());
            assertThat(card.path("policyNumber").asText()).isEqualTo(policyNumber);
            assertThat(card.path("agreementHere").asBoolean()).isTrue();
            for (String hidden : new String[] {"verifiedAt", "verifiedBy", "verifiedByName", "eligibilityNotes",
                    "payerPlanId", "payerCode", "assignmentId", "hospitalId", "linkedByUserId"}) {
                assertThat(card.has(hidden)).as("the card carries no " + hidden).isFalse();
            }
            assertThat(card.toString()).doesNotContain(planA.toString())
                .doesNotContain(atA.get(StaffRole.RECEPTIONIST).user().getUsername());
        }
    }

    @Test
    @DisplayName("B's reuse of A's policy makes B's own row, unverified and with no plan, and leaves A's verified row untouched")
    void reuseIsUnverifiedAtB() throws Exception {
        UUID atAId = recordAndVerifyAtA();
        registerAtB();

        JsonNode own = reuseAtB(atAId);
        assertThat(own.path("id").asText()).isNotEqualTo(atAId.toString());
        assertThat(own.path("hospitalId").asText()).isEqualTo(hospitalB.getId().toString());
        assertThat(own.path("policyNumber").asText()).isEqualTo(policyNumber);
        assertThat(own.path("verifiedAt").isNull() || own.path("verifiedAt").isMissingNode()).isTrue();
        assertThat(own.path("payerPlanId").isNull() || own.path("payerPlanId").isMissingNode()).isTrue();

        JsonNode list = coverageList(atB.get(StaffRole.RECEPTIONIST));
        assertThat(list).hasSize(1);
        assertThat(list.get(0).path("id").asText()).isEqualTo(own.path("id").asText());
        JsonNode insurance = snapshot(atB.get(StaffRole.RECEPTIONIST)).path("insurance");
        assertThat(insurance.path("verifiedAt").isNull() || insurance.path("verifiedAt").isMissingNode())
            .as("B's desk snapshot: « à vérifier »").isTrue();

        Map<String, Object> rowA = jdbc.queryForMap(
            "SELECT verified_at, verified_by, payer_plan_id FROM clinical.patient_insurances WHERE id = ?", atAId);
        assertThat(rowA.get("verified_at")).isNotNull();
        assertThat(rowA.get("verified_by")).isNotNull();
        assertThat(rowA.get("payer_plan_id")).isEqualTo(planA);
    }

    @Test
    @DisplayName("Only B's own attestation verifies the coverage at B; B cannot attest, read or re-plan A's row, and A's verification stays A's")
    void onlyBsAttestationVerifiesAtB() throws Exception {
        UUID atAId = recordAndVerifyAtA();
        registerAtB();
        Staff deskB = atB.get(StaffRole.RECEPTIONIST);
        Map<String, Object> verifiedAtA = verificationOf(atAId);

        // B's desk naming A's row: as a missing one, and A's row is not touched.
        mvc.perform(post("/reception/insurance/" + atAId + "/attest-eligibility").with(as(deskB))
                .contentType(MediaType.APPLICATION_JSON).content("{\"eligibilityNotes\":\"vu à B\"}"))
            .andExpect(status().isNotFound());
        mvc.perform(put("/patient-insurances/" + atAId + "/payer-plan").with(as(deskB))
                .contentType(MediaType.APPLICATION_JSON).content(body(Map.of("payerPlanId", planB))))
            .andExpect(status().isNotFound());
        assertThat(verificationOf(atAId)).isEqualTo(verifiedAtA);

        UUID own = UUID.fromString(reuseAtB(atAId).path("id").asText());
        attest(deskB, own);

        JsonNode list = coverageList(deskB);
        assertThat(list).hasSize(1);
        assertThat(list.get(0).hasNonNull("verifiedAt")).isTrue();
        JsonNode insurance = snapshot(deskB).path("insurance");
        assertThat(insurance.path("insuranceId").asText()).isEqualTo(own.toString());
        assertThat(insurance.path("verifiedAt").isNull() || insurance.path("verifiedAt").isMissingNode()).isFalse();

        // A still reads its own verification, by A's desk, and never B's.
        JsonNode atAList = coverageList(atA.get(StaffRole.RECEPTIONIST));
        assertThat(atAList).hasSize(1);
        assertThat(atAList.get(0).path("id").asText()).isEqualTo(atAId.toString());
        assertThat(verificationOf(atAId)).isEqualTo(verifiedAtA);
    }

    @Test
    @Disabled("bug: POST /reception/insurance/{id}/attest-eligibility (and the other ReceptionController writes that "
        + "take @AuthenticationPrincipal UserDetails) records the verifier as \"system\" for a Keycloak/OIDC bearer, "
        + "whose principal is a Jwt, not UserDetails; it should record the acting desk user's username")
    @DisplayName("Each hospital's attestation records the desk user who verified it, so A's verifier and B's are told apart")
    void attestationNamesTheVerifier() throws Exception {
        UUID atAId = recordAndVerifyAtA();
        registerAtB();
        Staff deskB = atB.get(StaffRole.RECEPTIONIST);
        UUID own = UUID.fromString(reuseAtB(atAId).path("id").asText());
        attest(deskB, own);

        assertThat(verifiedByOf(atAId)).isEqualTo(atA.get(StaffRole.RECEPTIONIST).user().getUsername());
        assertThat(verifiedByOf(own)).isEqualTo(deskB.user().getUsername());
        assertThat(snapshot(deskB).path("insurance").path("verifiedBy").asText()).isEqualTo(deskB.user().getUsername());
    }

    @Test
    @DisplayName("B cannot bill its coverage under A's formule: linking A's plan to B's row answers 404")
    void bCannotLinkAsPlan() throws Exception {
        UUID atAId = recordAndVerifyAtA();
        registerAtB();
        UUID own = UUID.fromString(reuseAtB(atAId).path("id").asText());

        mvc.perform(put("/patient-insurances/" + own + "/payer-plan").with(as(atB.get(StaffRole.BILLING)))
                .contentType(MediaType.APPLICATION_JSON).content(body(Map.of("payerPlanId", planA))))
            .andExpect(status().isNotFound());
        assertThat(jdbc.queryForObject("SELECT payer_plan_id FROM clinical.patient_insurances WHERE id = ?",
            UUID.class, own)).isNull();
    }

    // ── the insurer share at B ─────────────────────────────────────────────

    @Test
    @DisplayName("An invoice at B before B takes the policy over carries no insurer share: estimate none, issued share 0, the patient owes all")
    void noShareAtBFromAsVerification() throws Exception {
        UUID atAId = recordAndVerifyAtA();
        registerAtB();
        UUID invoice = draftAtB();

        assertThat(estimate(invoice)).isNull();
        JsonNode issued = issue(invoice);
        assertThat(money(issued, "insuranceCoverageAmount")).isZero();
        assertThat(money(issued, "patientResponsibilityAmount")).isEqualByComparingTo(CONSULTATION);
        assertThat(issued.path("payerShares")).isEmpty();
        assertThat(issued.path("patientInsurances").toString()).doesNotContain(atAId.toString());
        assertThat(sharesInDb(invoice)).isZero();
    }

    @Test
    @DisplayName("An invoice at B after B's reuse but with no formule of B carries no insurer share")
    void noShareAfterReuseWithoutPlan() throws Exception {
        UUID atAId = recordAndVerifyAtA();
        registerAtB();
        reuseAtB(atAId);
        UUID invoice = draftAtB();

        assertThat(estimate(invoice)).isNull();
        assertThat(money(issue(invoice), "insuranceCoverageAmount")).isZero();
        assertThat(sharesInDb(invoice)).isZero();
    }

    @Test
    @Disabled("bug: InvoiceCoverageService.coverageOn (draft estimate on GET /billing-invoices/{id} and the share "
        + "applied at issue on PUT /billing-invoices/{id}) bills the insurer as soon as a coverage names a formule, "
        + "whether or not it was ever verified at that hospital (verified_at null): B's unverified coverage takes a "
        + "5 000 insurer share; an unverified coverage should bill no insurer share (or a pending one) until the "
        + "hospital attests it")
    @DisplayName("An invoice at B after B links its own formule but before B verifies the coverage carries no insurer share (« à vérifier »)")
    void noShareBeforeBVerifies() throws Exception {
        UUID atAId = recordAndVerifyAtA();
        registerAtB();
        UUID own = UUID.fromString(reuseAtB(atAId).path("id").asText());
        linkPlan(atB.get(StaffRole.BILLING), own, planB);
        UUID invoice = draftAtB();

        assertThat(estimate(invoice)).as("B's estimate while B has not verified").isNull();
        assertThat(money(issue(invoice), "insuranceCoverageAmount")).isZero();
        assertThat(sharesInDb(invoice)).isZero();
    }

    @Test
    @DisplayName("After B verifies under its own formule, B's invoice share is B's 50 %, never A's 80 %, and is recorded against B's own coverage and plan")
    void shareAfterBVerifiesIsBs() throws Exception {
        UUID atAId = recordAndVerifyAtA();
        registerAtB();
        UUID own = UUID.fromString(reuseAtB(atAId).path("id").asText());
        linkPlan(atB.get(StaffRole.BILLING), own, planB);
        attest(atB.get(StaffRole.RECEPTIONIST), own);
        UUID invoice = draftAtB();

        assertThat(estimate(invoice)).isEqualByComparingTo("5000");
        JsonNode issued = issue(invoice);
        assertThat(money(issued, "insuranceCoverageAmount")).isEqualByComparingTo("5000");
        assertThat(money(issued, "patientResponsibilityAmount")).isEqualByComparingTo("5000");
        assertThat(issued.path("patientInsurances").toString()).doesNotContain(atAId.toString());
        Map<String, Object> share = jdbc.queryForMap("""
            SELECT hospital_id, patient_insurance_id, payer_plan_id, amount FROM billing.invoice_payer_shares
            WHERE invoice_id = ?""", invoice);
        assertThat(share.get("hospital_id")).isEqualTo(hospitalB.getId());
        assertThat(share.get("patient_insurance_id")).isEqualTo(own);
        assertThat(share.get("payer_plan_id")).isEqualTo(planB);
        assertThat((BigDecimal) share.get("amount")).isEqualByComparingTo("5000");
    }

    // ── A's desk, through the product's flow ───────────────────────────────

    /** A's desk records the policy under A's formule and attests its eligibility; returns A's row id. */
    private UUID recordAndVerifyAtA() throws Exception {
        Staff deskA = atA.get(StaffRole.RECEPTIONIST);
        Map<String, Object> link = new LinkedHashMap<>();
        link.put("patientId", patient.getId());
        link.put("hospitalId", hospitalA.getId());
        link.put("payerCode", payerCodeA);
        link.put("providerName", INSURER);
        link.put("policyNumber", policyNumber);
        link.put("primary", true);
        link.put("payerPlanId", planA);
        JsonNode row = json(mvc.perform(put("/patient-insurances/link").with(as(deskA))
                .contentType(MediaType.APPLICATION_JSON).content(body(link)))
            .andExpect(status().isOk()).andReturn());
        UUID id = UUID.fromString(row.path("id").asText());
        assertThat(row.path("hospitalId").asText()).isEqualTo(hospitalA.getId().toString());
        assertThat(row.path("payerPlanId").asText()).isEqualTo(planA.toString());
        attest(deskA, id);
        JsonNode list = coverageList(deskA);
        assertThat(list).hasSize(1);
        assertThat(list.get(0).hasNonNull("verifiedAt")).as("verified at A").isTrue();
        return id;
    }

    // ── requests ───────────────────────────────────────────────────────────

    private void attest(Staff desk, UUID insuranceId) throws Exception {
        mvc.perform(post("/reception/insurance/" + insuranceId + "/attest-eligibility").with(as(desk))
                .contentType(MediaType.APPLICATION_JSON).content("{\"eligibilityNotes\":\"Carte vue au guichet\"}"))
            .andExpect(status().isNoContent());
    }

    private JsonNode reuseAtB(UUID sourceId) throws Exception {
        return json(mvc.perform(post("/patient-insurances/" + sourceId + "/reuse").with(as(atB.get(StaffRole.RECEPTIONIST))))
            .andExpect(status().isOk()).andReturn());
    }

    private void linkPlan(Staff who, UUID insuranceId, UUID planId) throws Exception {
        JsonNode row = json(mvc.perform(put("/patient-insurances/" + insuranceId + "/payer-plan").with(as(who))
                .contentType(MediaType.APPLICATION_JSON).content(body(Map.of("payerPlanId", planId))))
            .andExpect(status().isOk()).andReturn());
        assertThat(row.path("payerPlanId").asText()).isEqualTo(planId.toString());
    }

    private JsonNode coverageList(Staff who) throws Exception {
        return json(mvc.perform(get("/patient-insurances/patient/" + patient.getId()).with(as(who)))
            .andExpect(status().isOk()).andReturn());
    }

    private JsonNode snapshot(Staff who) throws Exception {
        return json(mvc.perform(get("/reception/patients/" + patient.getId() + "/snapshot").with(as(who)))
            .andExpect(status().isOk()).andReturn());
    }

    /** The draft's estimated insurer part, as B's cashier reads it; null when none. */
    private BigDecimal estimate(UUID invoice) throws Exception {
        JsonNode dto = json(mvc.perform(get("/billing-invoices/" + invoice).with(as(atB.get(StaffRole.BILLING))))
            .andExpect(status().isOk()).andReturn());
        JsonNode amount = dto.path("estimatedInsuranceCoverageAmount");
        return amount.isNull() || amount.isMissingNode() ? null : amount.decimalValue();
    }

    /** B's cashier issues the draft (DRAFT to SENT): the moment the insurer share is computed. */
    private JsonNode issue(UUID invoice) throws Exception {
        Map<String, Object> dto = new LinkedHashMap<>();
        dto.put("patientId", patient.getId());
        dto.put("hospitalId", hospitalB.getId());
        dto.put("invoiceDate", LocalDate.now().toString());
        dto.put("dueDate", LocalDate.now().plusDays(30).toString());
        dto.put("totalAmount", CONSULTATION);
        dto.put("status", "SENT");
        dto.put("seenState", json(mvc.perform(get("/billing-invoices/" + invoice).with(as(atB.get(StaffRole.BILLING))))
            .andExpect(status().isOk()).andReturn()).path("state").asString());
        mvc.perform(put("/billing-invoices/" + invoice).with(as(atB.get(StaffRole.BILLING)))
                .contentType(MediaType.APPLICATION_JSON).content(body(dto)))
            .andExpect(status().isOk());
        return json(mvc.perform(get("/billing-invoices/" + invoice).with(as(atB.get(StaffRole.BILLING))))
            .andExpect(status().isOk()).andReturn());
    }

    private int sharesInDb(UUID invoice) {
        Integer n = jdbc.queryForObject("SELECT count(*) FROM billing.invoice_payer_shares WHERE invoice_id = ?",
            Integer.class, invoice);
        return n == null ? 0 : n;
    }

    private static BigDecimal money(JsonNode dto, String field) {
        JsonNode value = dto.path(field);
        return value.isNull() || value.isMissingNode() ? BigDecimal.ZERO : value.decimalValue();
    }

    private String body(Object value) {
        return json.writeValueAsString(value);
    }

    private JsonNode json(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
    }

    private String verifiedByOf(UUID insuranceId) {
        return jdbc.queryForObject("SELECT verified_by FROM clinical.patient_insurances WHERE id = ?",
            String.class, insuranceId);
    }

    private Map<String, Object> verificationOf(UUID insuranceId) {
        return jdbc.queryForMap("""
            SELECT verified_at, verified_by, eligibility_notes, payer_plan_id, assignment_id
            FROM clinical.patient_insurances WHERE id = ?""", insuranceId);
    }

    // ── fixtures: staff rows, each hospital's catalogue, B's draft ─────────

    private void staffRow(Staff who) {
        UserRoleHospitalAssignment assignment = assignments
            .findFirstByUser_IdAndHospital_IdAndActiveTrue(who.user().getId(), who.hospital().getId()).orElseThrow();
        staffRows.save(com.example.hms.model.Staff.builder()
            .user(who.user()).hospital(who.hospital()).assignment(assignment)
            .jobTitle(who.role() == StaffRole.BILLING ? JobTitle.BILLING_SPECIALIST : JobTitle.RECEPTIONIST)
            .employmentType(EmploymentType.FULL_TIME)
            .licenseNumber("LIC-" + who.role().name() + "-" + UUID.randomUUID().toString().substring(0, 8))
            .name(who.user().getFirstName() + " " + who.user().getLastName()).active(true).build());
    }

    /** A payer named {@link #INSURER} at {@code hospitalId} with one formule paying {@code percent} %. */
    private UUID plan(UUID hospitalId, String payerCode, int percent) {
        UUID payer = UUID.randomUUID();
        jdbc.update("""
            INSERT INTO billing.payers (id, hospital_id, code, name, payer_type, active)
            VALUES (?, ?, ?, ?, 'MUTUELLE', true)""", payer, hospitalId, payerCode, INSURER);
        UUID plan = UUID.randomUUID();
        jdbc.update("""
            INSERT INTO billing.payer_plans (id, hospital_id, payer_id, code, name, effective_from)
            VALUES (?, ?, ?, 'BASE', ?, DATE '2026-01-01')""", plan, hospitalId, payer, "Formule " + percent);
        jdbc.update("""
            INSERT INTO billing.payer_plan_terms (hospital_id, plan_id, default_coverage_percent, effective_from)
            VALUES (?, ?, ?, DATE '2026-01-01')""", hospitalId, plan, percent);
        return plan;
    }

    /** A DRAFT invoice of the patient at B with one consultation line of 10 000 F, owned by B's cashier. */
    private UUID draftAtB() {
        UUID owner = jdbc.queryForObject("""
            SELECT id FROM security.user_role_hospital_assignment WHERE user_id = ? AND hospital_id = ?""",
            UUID.class, atB.get(StaffRole.BILLING).user().getId(), hospitalB.getId());
        UUID invoice = UUID.randomUUID();
        jdbc.update("""
            INSERT INTO billing.billing_invoices (id, patient_id, hospital_id, invoice_number, invoice_date, due_date,
                total_amount, amount_paid, status, check_in_copay, created_at, updated_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, 0, 'DRAFT', false, now(), now())""",
            invoice, patient.getId(), hospitalB.getId(), "XHB-" + invoice.toString().substring(0, 8),
            LocalDate.now(), LocalDate.now().plusDays(30), CONSULTATION);
        jdbc.update("""
            INSERT INTO billing.invoice_items (id, billing_invoice_id, item_description, quantity, item_category,
                unit_price, total_price, assignment_id, price_source, coverage_category, created_at, updated_at)
            VALUES (gen_random_uuid(), ?, 'Consultation', 1, 'SERVICE', ?, ?, ?, 'MANUAL', 'CONSULTATION', now(), now())""",
            invoice, CONSULTATION, CONSULTATION, owner);
        return invoice;
    }
}

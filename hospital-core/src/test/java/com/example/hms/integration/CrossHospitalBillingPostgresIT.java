package com.example.hms.integration;

import com.example.hms.enums.EmploymentType;
import com.example.hms.enums.EncounterType;
import com.example.hms.enums.JobTitle;
import com.example.hms.model.Hospital;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.repository.StaffRepository;
import com.example.hms.service.InvoiceNumberAllocator;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * Cross-hospital guards: billing kept apart. The patient is registered at A, then seen at B. A and B each price the
 * same service (the default consultation) in their own price list, at different prices, and bill the patient
 * through the real checkout. B's invoices are priced from B's list, numbered from B's sequence and paid into B's
 * till; B's invoice reads never return A's invoices or lines; and the one-consultation-fee-per-episode rule
 * ({@code ConsultationFeeDecision}) never counts a visit of one hospital for an episode of the other.
 *
 * <p>Setup that is not under test (the visits, the stay, the clinician's staff row) is written with SQL; what is under
 * test (pricing, checkout billing, issuing, payment, reads) goes through the real HTTP flow and filters.
 */
class CrossHospitalBillingPostgresIT extends CrossHospitalPostgresSupport {

    private static final String PRICE_AT_A = "2000";
    private static final String PRICE_AT_B = "3500";

    @Autowired private StaffRepository staffRows;

    /** The doctor's clinical staff row at each hospital (a visit names its clinician). */
    private UUID clinicianAtA;
    private UUID clinicianAtB;
    private UUID consultationItemAtA;
    private UUID consultationItemAtB;

    @BeforeEach
    void eachHospitalPricesTheConsultation() throws Exception {
        clinicianAtA = clinicianRow(atA.get(StaffRole.DOCTOR));
        clinicianAtB = clinicianRow(atB.get(StaffRole.DOCTOR));
        consultationItemAtA = priceTheConsultation(atA.get(StaffRole.ADMIN), PRICE_AT_A);
        consultationItemAtB = priceTheConsultation(atB.get(StaffRole.ADMIN), PRICE_AT_B);
        registerAtB();
    }

    // ── price list and numbering ─────────────────────────────────────────

    @Test
    @DisplayName("B's visit is priced from B's price list at B's price, and A's visit from A's, for the same service")
    void eachVisitIsPricedFromItsOwnHospitalsList() throws Exception {
        Billed billed = billedAtBoth();

        assertThat(lines(billed.atB())).singleElement().satisfies(line -> {
            assertThat((BigDecimal) line.get("unit_price")).isEqualByComparingTo(PRICE_AT_B);
            assertThat(line.get("price_list_item_id")).isEqualTo(consultationItemAtB);
            assertThat(line.get("price_source")).isEqualTo("TARIFF");
        });
        assertThat(lines(billed.atA())).singleElement().satisfies(line -> {
            assertThat((BigDecimal) line.get("unit_price")).isEqualByComparingTo(PRICE_AT_A);
            assertThat(line.get("price_list_item_id")).isEqualTo(consultationItemAtA);
        });
        assertThat(jdbc.queryForObject("SELECT total_amount FROM billing.billing_invoices WHERE id = ?",
            BigDecimal.class, billed.atB())).isEqualByComparingTo(PRICE_AT_B);
        assertThat(jdbc.queryForObject("SELECT hospital_id FROM billing.billing_invoices WHERE id = ?",
            UUID.class, billed.atB())).isEqualTo(hospitalB.getId());
    }

    @Test
    @DisplayName("B's invoice takes B's number prefix and B's sequence, and does not advance A's sequence")
    void bsInvoiceIsNumberedFromBsSequence() throws Exception {
        UUID atA = billVisit(hospitalA, this.atA.get(StaffRole.DOCTOR), clinicianAtA);
        int year = LocalDate.now(ZoneId.systemDefault()).getYear();
        long aSequenceBefore = sequenceOf(hospitalA, year);

        UUID atB = billVisit(hospitalB, this.atB.get(StaffRole.DOCTOR), clinicianAtB);

        String numberAtA = numberOf(atA);
        String numberAtB = numberOf(atB);
        assertThat(numberAtB).isEqualTo(InvoiceNumberAllocator.prefixOf(hospitalB) + "-" + year + "-000001");
        assertThat(numberAtA).isEqualTo(InvoiceNumberAllocator.prefixOf(hospitalA) + "-" + year + "-000001");
        assertThat(sequenceOf(hospitalA, year)).as("A's sequence after B's invoice").isEqualTo(aSequenceBefore);
        assertThat(sequenceOf(hospitalB, year)).isEqualTo(1L);
    }

    // ── reads ────────────────────────────────────────────────────────────

    @ParameterizedTest(name = "as B''s {0}")
    @ValueSource(strings = {"BILLING", "RECEPTIONIST", "ADMIN"})
    @DisplayName("B's invoice lists and searches, by patient and overall, return B's invoice and never A's invoice or lines")
    void bsInvoiceReadsNeverReturnAs(String roleName) throws Exception {
        Billed billed = billedAtBoth();
        Staff reader = atB.get(StaffRole.valueOf(roleName));
        List<String> aMarkers = aMarkers(billed.atA());

        String byPatient = ok(get("/billing-invoices/patient/{id}", patient.getId()).param("size", "100"), reader);
        assertThat(ids(byPatient)).containsExactly(billed.atB().toString());
        assertThat(byPatient).doesNotContain(aMarkers);

        String everything = ok(post("/billing-invoices/search").param("size", "100")
            .contentType(MediaType.APPLICATION_JSON).content("{}"), reader);
        assertThat(ids(everything)).contains(billed.atB().toString()).doesNotContain(billed.atA().toString());
        assertThat(everything).doesNotContain(aMarkers);

        String searchByPatient = ok(post("/billing-invoices/search").param("size", "100")
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"patientId\":\"" + patient.getId() + "\"}"), reader);
        assertThat(ids(searchByPatient)).containsExactly(billed.atB().toString());

        String searchByName = ok(post("/billing-invoices/search").param("size", "100")
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"query\":\"" + patient.getLastName() + "\"}"), reader);
        assertThat(ids(searchByName)).doesNotContain(billed.atA().toString());
        assertThat(searchByName).doesNotContain(aMarkers);

        String searchByAsNumber = ok(post("/billing-invoices/search").param("size", "100")
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"query\":\"" + numberOf(billed.atA()) + "\"}"), reader);
        assertThat(ids(searchByAsNumber)).isEmpty();

        // A's hospital named in the search body is refused, never rewritten into A's invoices.
        MvcResult namedA = send(post("/billing-invoices/search").contentType(MediaType.APPLICATION_JSON)
            .content("{\"hospitalId\":\"" + hospitalA.getId() + "\"}"), reader);
        assertThat(namedA.getResponse().getStatus()).isBetween(400, 499);
        assertThat(namedA.getResponse().getContentAsString()).doesNotContain(aMarkers);

        // A's invoice by id, its lines, its payments and its PDF: no such invoice. The refusal may echo the id the
        // caller sent; it never shows anything of the invoice itself (its number, its lines).
        List<String> aContent = aMarkers.subList(1, aMarkers.size());
        for (String path : List.of("/billing-invoices/{id}", "/invoice-items/invoice/{id}",
                "/billing-invoices/{id}/payments", "/billing-invoices/{id}/adjustments", "/billing-invoices/{id}/pdf")) {
            MvcResult read = send(get(path, billed.atA()), reader);
            assertThat(read.getResponse().getStatus()).as(path).isIn(403, 404);
            assertThat(read.getResponse().getStatus()).as(path + ": the same answer as an invoice that exists nowhere")
                .isEqualTo(send(get(path, UUID.randomUUID()), reader).getResponse().getStatus());
            assertThat(read.getResponse().getContentAsString()).as(path).doesNotContain(aContent);
        }
        // B's own lines are B's.
        String linesAtB = ok(get("/invoice-items/invoice/{id}", billed.atB()), reader);
        assertThat(linesAtB).doesNotContain(aMarkers);
    }

    @ParameterizedTest(name = "as B''s {0}")
    @ValueSource(strings = {"BILLING", "ADMIN"})
    @DisplayName("B's hospital invoice list holds B's invoice only, and naming A's hospital never lists A's invoices")
    void bsHospitalListNeverReturnsAs(String roleName) throws Exception {
        Billed billed = billedAtBoth();
        Staff reader = atB.get(StaffRole.valueOf(roleName));
        List<String> aMarkers = aMarkers(billed.atA());

        String own = ok(get("/billing-invoices/hospital/{id}", hospitalB.getId()).param("size", "100"), reader);
        assertThat(ids(own)).containsExactly(billed.atB().toString());

        MvcResult namedA = send(get("/billing-invoices/hospital/{id}", hospitalA.getId()).param("size", "100"),
            reader);
        assertThat(namedA.getResponse().getContentAsString()).doesNotContain(aMarkers);
        if (namedA.getResponse().getStatus() == 200) {
            assertThat(ids(namedA.getResponse().getContentAsString())).doesNotContain(billed.atA().toString());
        } else {
            assertThat(namedA.getResponse().getStatus()).isIn(403, 404);
        }
    }

    @Test
    @DisplayName("A doctor at B reading the patient's invoices sees B's invoice only")
    void bsDoctorReadsBsInvoicesOnly() throws Exception {
        Billed billed = billedAtBoth();

        String byPatient = ok(get("/billing-invoices/patient/{id}", patient.getId()).param("size", "100"),
            atB.get(StaffRole.DOCTOR));

        assertThat(ids(byPatient)).containsExactly(billed.atB().toString());
        assertThat(byPatient).doesNotContain(aMarkers(billed.atA()));
    }

    // ── the till ─────────────────────────────────────────────────────────

    @Test
    @DisplayName("A cashier who works at both hospitals: the payment taken at B lands in B's open session, never A's")
    void aPaymentAtBGoesToBsTill() throws Exception {
        Billed billed = billedAtBoth();
        issue(billed.atA(), atA.get(StaffRole.BILLING));
        issue(billed.atB(), atB.get(StaffRole.BILLING));
        User cashier = user("xh.cashier", "Caissier");
        assign(cashier, hospitalA, StaffRole.BILLING.code);
        assign(cashier, hospitalB, StaffRole.BILLING.code);
        idleSessions.touch(cashier.getId());
        Staff cashierAtA = cashierAt(cashier, hospitalA);
        Staff cashierAtB = cashierAt(cashier, hospitalB);

        // A's till is opened first, by a payment at A.
        pay(billed.atA(), PRICE_AT_A, cashierAtA);
        UUID sessionAtA = sessionOfPayment(billed.atA());
        assertThat(hospitalOfSession(sessionAtA)).isEqualTo(hospitalA.getId());

        // The same person, at B, pays B's invoice while A's session is still open.
        pay(billed.atB(), PRICE_AT_B, cashierAtB);
        UUID sessionAtB = sessionOfPayment(billed.atB());

        assertThat(sessionAtB).isNotEqualTo(sessionAtA);
        assertThat(hospitalOfSession(sessionAtB)).isEqualTo(hospitalB.getId());
        assertThat(jdbc.queryForObject("SELECT status FROM billing.cash_sessions WHERE id = ?", String.class,
            sessionAtB)).isEqualTo("OPEN");
        assertThat(jdbc.queryForObject(
            "SELECT coalesce(sum(amount), 0) FROM billing.payment_transactions WHERE cash_session_id = ?",
            BigDecimal.class, sessionAtA)).as("A's session holds A's payment only").isEqualByComparingTo(PRICE_AT_A);

        // What each till shows its holder.
        String mineAtB = ok(get("/cash-sessions/mine"), cashierAtB);
        assertThat(JsonPath.<List<String>>read(mineAtB, "$[*].id")).containsExactly(sessionAtB.toString());
        assertThat(new BigDecimal(JsonPath.read(mineAtB, "$[0].totalIn").toString())).isEqualByComparingTo(PRICE_AT_B);
        String mineAtA = ok(get("/cash-sessions/mine"), cashierAtA);
        assertThat(JsonPath.<List<String>>read(mineAtA, "$[*].id")).containsExactly(sessionAtA.toString());
        assertThat(new BigDecimal(JsonPath.read(mineAtA, "$[0].totalIn").toString())).isEqualByComparingTo(PRICE_AT_A);

        // B's supervisor lists B's sessions only, and cannot open A's.
        String supervised = ok(get("/cash-sessions"), atB.get(StaffRole.ADMIN));
        assertThat(JsonPath.<List<String>>read(supervised, "$[*].id")).contains(sessionAtB.toString())
            .doesNotContain(sessionAtA.toString());
        assertThat(send(get("/cash-sessions/{id}", sessionAtA), atB.get(StaffRole.ADMIN)).getResponse().getStatus())
            .isIn(403, 404);
    }

    @Test
    @DisplayName("A payment on A's invoice sent at B is no such invoice, and no money reaches any till")
    void aPaymentOnAsInvoiceSentAtBIsRefused() throws Exception {
        Billed billed = billedAtBoth();
        issue(billed.atA(), atA.get(StaffRole.BILLING));

        MvcResult refused = send(post("/billing-invoices/{id}/payments", billed.atA())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"amount\":" + PRICE_AT_A + ",\"method\":\"CASH\"}"), atB.get(StaffRole.BILLING));

        assertThat(refused.getResponse().getStatus()).isEqualTo(404);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM billing.payment_transactions WHERE invoice_id = ?",
            Integer.class, billed.atA())).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM billing.cash_sessions WHERE hospital_id IN (?, ?)",
            Integer.class, hospitalA.getId(), hospitalB.getId())).isZero();
    }

    // ── one consultation fee per episode ─────────────────────────────────

    @Test
    @DisplayName("Control, inside B: B's emergency visit already billed waives the consultation of B's admission it led to")
    void insideOneHospitalTheEpisodeIsBilledOneConsultation() throws Exception {
        Staff doctor = atB.get(StaffRole.DOCTOR);
        UUID emergency = visit(hospitalB, clinicianAtB, doctor, EncounterType.EMERGENCY, null);
        checkOut(emergency, doctor);
        UUID emergencyInvoice = invoiceOfVisit(emergency).orElseThrow();
        assertThat(consultationLines(emergencyInvoice)).hasSize(1);

        UUID stay = admission(hospitalB, clinicianAtB, emergency);
        jdbc.update("UPDATE clinical.encounters SET led_to_admission_id = ? WHERE id = ?", stay, emergency);
        UUID stayVisit = visit(hospitalB, clinicianAtB, doctor, EncounterType.INPATIENT, stay);
        checkOut(stayVisit, doctor);

        assertThat(invoiceOfVisit(stayVisit).map(this::consultationLines).orElse(List.of()))
            .as("the stay's consultation, already billed on the emergency visit").isEmpty();
    }

    @ParameterizedTest(name = "visit billed at {0}, admission at the other hospital")
    @ValueSource(strings = {"A", "B"})
    @DisplayName("A consultation billed at one hospital never waives the consultation of an admission at the other")
    void aVisitAtOneHospitalNeverWaivesTheOthersFee(String visitSide) throws Exception {
        boolean visitAtA = "A".equals(visitSide);
        Hospital visitHospital = visitAtA ? hospitalA : hospitalB;
        Hospital stayHospital = visitAtA ? hospitalB : hospitalA;
        Staff visitDoctor = (visitAtA ? atA : atB).get(StaffRole.DOCTOR);
        Staff stayDoctor = (visitAtA ? atB : atA).get(StaffRole.DOCTOR);
        UUID visitClinician = visitAtA ? clinicianAtA : clinicianAtB;
        UUID stayClinician = visitAtA ? clinicianAtB : clinicianAtA;
        String visitPrice = visitAtA ? PRICE_AT_A : PRICE_AT_B;
        String stayPrice = visitAtA ? PRICE_AT_B : PRICE_AT_A;
        UUID stayItem = visitAtA ? consultationItemAtB : consultationItemAtA;

        // The patient is seen in emergency at one hospital, the same day, and that visit is billed its consultation.
        UUID emergency = visit(visitHospital, visitClinician, visitDoctor, EncounterType.EMERGENCY, null);
        // Then admitted in emergency at the other. Even with the admission (wrongly) naming the first hospital's
        // visit as its origin, and that visit naming the admission, the episode is read inside its own hospital.
        UUID stay = admission(stayHospital, stayClinician, emergency);
        jdbc.update("UPDATE clinical.encounters SET led_to_admission_id = ? WHERE id = ?", stay, emergency);
        checkOut(emergency, visitDoctor);
        UUID emergencyInvoice = invoiceOfVisit(emergency).orElseThrow();
        assertThat(consultationLines(emergencyInvoice)).singleElement()
            .satisfies(line -> assertThat((BigDecimal) line.get("unit_price")).isEqualByComparingTo(visitPrice));
        List<Map<String, Object>> emergencyLinesBefore = lines(emergencyInvoice);

        UUID stayVisit = visit(stayHospital, stayClinician, stayDoctor, EncounterType.INPATIENT, stay);
        checkOut(stayVisit, stayDoctor);

        UUID stayInvoice = invoiceOfVisit(stayVisit)
            .orElseThrow(() -> new AssertionError("the stay at the other hospital opened no invoice"));
        assertThat(jdbc.queryForObject("SELECT hospital_id FROM billing.billing_invoices WHERE id = ?", UUID.class,
            stayInvoice)).isEqualTo(stayHospital.getId());
        assertThat(consultationLines(stayInvoice)).as("the stay's own consultation").singleElement()
            .satisfies(line -> {
                assertThat((BigDecimal) line.get("unit_price")).isEqualByComparingTo(stayPrice);
                assertThat(line.get("price_list_item_id")).isEqualTo(stayItem);
            });
        // The first hospital's invoice is untouched by the other's episode.
        assertThat(lines(emergencyInvoice)).isEqualTo(emergencyLinesBefore);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM billing.billing_invoices WHERE patient_id = ? "
            + "AND hospital_id = ?", Integer.class, patient.getId(), visitHospital.getId())).isEqualTo(1);
    }

    // ── the flow ─────────────────────────────────────────────────────────

    private record Billed(UUID atA, UUID atB) { }

    /** One outpatient visit at A and one at B, each checked out by its own doctor: each opens its draft invoice. */
    private Billed billedAtBoth() throws Exception {
        UUID atAInvoice = billVisit(hospitalA, atA.get(StaffRole.DOCTOR), clinicianAtA);
        UUID atBInvoice = billVisit(hospitalB, atB.get(StaffRole.DOCTOR), clinicianAtB);
        return new Billed(atAInvoice, atBInvoice);
    }

    private UUID billVisit(Hospital at, Staff doctor, UUID clinician) throws Exception {
        UUID visit = visit(at, clinician, doctor, EncounterType.OUTPATIENT, null);
        checkOut(visit, doctor);
        return invoiceOfVisit(visit)
            .orElseThrow(() -> new AssertionError("the checkout at " + at.getCode() + " opened no invoice"));
    }

    private UUID priceTheConsultation(Staff admin, String price) throws Exception {
        String body = """
            {"code":"CS-GEN","label":"Consultation générale %s","category":"CONSULTATION","unitPrice":%s,
             "linkType":"SYSTEM","linkKey":"CONSULTATION_DEFAULT"}
            """.formatted(admin.hospital().getCode(), price);
        MvcResult created = send(post("/billing/price-list").contentType(MediaType.APPLICATION_JSON).content(body),
            admin);
        assertThat(created.getResponse().getStatus()).as(created.getResponse().getContentAsString()).isEqualTo(201);
        return UUID.fromString(JsonPath.read(created.getResponse().getContentAsString(), "$.id"));
    }

    private void checkOut(UUID encounterId, Staff doctor) throws Exception {
        MvcResult done = send(post("/encounters/{id}/checkout", encounterId).contentType(MediaType.APPLICATION_JSON)
            .content("{\"followUpInstructions\":\"Revoir si la fièvre persiste\","
                + "\"dischargeDiagnoses\":[\"Paludisme simple\"]}"), doctor);
        assertThat(done.getResponse().getStatus()).as(done.getResponse().getContentAsString()).isEqualTo(200);
    }

    /** The cashier issues the draft (DRAFT to SENT), as the billing desk does. */
    private void issue(UUID invoiceId, Staff billing) throws Exception {
        Map<String, Object> row = jdbc.queryForMap(
            "SELECT invoice_date, due_date FROM billing.billing_invoices WHERE id = ?", invoiceId);
        MvcResult issued = send(put("/billing-invoices/{id}", invoiceId).contentType(MediaType.APPLICATION_JSON)
            .content("{\"invoiceDate\":\"" + row.get("invoice_date") + "\",\"dueDate\":\"" + row.get("due_date")
                + "\",\"status\":\"SENT\",\"seenState\":\""
                + JsonPath.read(ok(get("/billing-invoices/{id}", invoiceId), billing), "$.state") + "\"}"), billing);
        assertThat(issued.getResponse().getStatus()).as(issued.getResponse().getContentAsString()).isEqualTo(200);
    }

    private void pay(UUID invoiceId, String amount, Staff cashier) throws Exception {
        MvcResult paid = send(post("/billing-invoices/{id}/payments", invoiceId).contentType(MediaType.APPLICATION_JSON)
            .content("{\"amount\":" + amount + ",\"method\":\"CASH\",\"clientRequestId\":\"" + UUID.randomUUID()
                + "\"}"), cashier);
        assertThat(paid.getResponse().getStatus()).as(paid.getResponse().getContentAsString()).isEqualTo(200);
    }

    private Staff cashierAt(User cashier, Hospital at) {
        return new Staff(StaffRole.BILLING, cashier, at,
            token(cashier.getUsername(), cashier.getId(), at.getId(), StaffRole.BILLING.code.substring(5)));
    }

    private MvcResult send(MockHttpServletRequestBuilder request, Staff who) throws Exception {
        return mvc.perform(request.with(as(who))).andReturn();
    }

    private String ok(MockHttpServletRequestBuilder request, Staff who) throws Exception {
        MvcResult result = send(request, who);
        assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString()).isEqualTo(200);
        return result.getResponse().getContentAsString();
    }

    private static List<String> ids(String page) {
        return JsonPath.read(page, "$.content[*].id");
    }

    /** What would show that A's invoice leaked: its id, its number, and each of its lines' ids. */
    private List<String> aMarkers(UUID invoiceAtA) {
        List<String> markers = new ArrayList<>();
        markers.add(invoiceAtA.toString());
        markers.add(numberOf(invoiceAtA));
        for (Map<String, Object> line : lines(invoiceAtA)) {
            markers.add(line.get("id").toString());
        }
        return markers;
    }

    // ── rows (setup not under test) ──────────────────────────────────────

    /** The doctor's clinical staff row at their hospital. */
    private UUID clinicianRow(Staff doctor) {
        return staffRows.save(com.example.hms.model.Staff.builder()
            .user(doctor.user()).hospital(doctor.hospital()).assignment(assignmentOf(doctor))
            .jobTitle(JobTitle.DOCTOR).employmentType(EmploymentType.FULL_TIME).active(true)
            .build()).getId();
    }

    private UserRoleHospitalAssignment assignmentOf(Staff who) {
        return assignments.findFirstByUser_IdAndHospital_IdAndActiveTrue(who.user().getId(), who.hospital().getId())
            .orElseThrow();
    }

    /** A visit of the patient at {@code at}, examined and ready for its checkout; begun two hours ago. */
    private UUID visit(Hospital at, UUID clinician, Staff doctor, EncounterType type, UUID admissionId) {
        UUID id = UUID.randomUUID();
        LocalDateTime began = LocalDateTime.now(ZoneId.systemDefault()).minusHours(2);
        jdbc.update("""
            INSERT INTO clinical.encounters (id, patient_id, hospital_id, staff_id, assignment_id, code, encounter_type,
                status, encounter_date, arrival_timestamp, admission_id, version, created_at, updated_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, 'READY_FOR_DISCHARGE', ?, ?, ?, 0, now(), now())
            """, id, patient.getId(), at.getId(), clinician, assignmentOf(doctor).getId(),
            "XHE-" + id.toString().substring(0, 13), type.name(), began, began, admissionId);
        return id;
    }

    /** An emergency admission of the patient at {@code at}, admitted now, naming {@code origin} as its visit. */
    private UUID admission(Hospital at, UUID clinician, UUID origin) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
            INSERT INTO public.admissions (id, patient_id, hospital_id, admitting_provider_id, admission_date_time,
                chief_complaint, acuity_level, admission_type, status, originating_encounter_id, created_at, updated_at)
            VALUES (?, ?, ?, ?, ?, 'Fièvre', 'LEVEL_3_MAJOR', 'EMERGENCY', 'ACTIVE', ?, now(), now())
            """, id, patient.getId(), at.getId(), clinician, LocalDateTime.now(ZoneId.systemDefault()), origin);
        return id;
    }

    private Optional<UUID> invoiceOfVisit(UUID encounterId) {
        return jdbc.queryForList("SELECT id FROM billing.billing_invoices WHERE encounter_id = ? "
            + "AND coalesce(check_in_copay, false) = false", UUID.class, encounterId).stream().findFirst();
    }

    private List<Map<String, Object>> lines(UUID invoiceId) {
        return jdbc.queryForList("""
            SELECT id, item_description, quantity, unit_price, total_price, price_source, price_list_item_id,
                   coverage_category, text_code
              FROM billing.invoice_items WHERE billing_invoice_id = ? ORDER BY id
            """, invoiceId);
    }

    /** The consultation lines: priced from a consultation item, or the default consultation however worded. */
    private List<Map<String, Object>> consultationLines(UUID invoiceId) {
        return lines(invoiceId).stream()
            .filter(line -> "CONSULTATION".equals(line.get("coverage_category"))
                || consultationItemAtA.equals(line.get("price_list_item_id"))
                || consultationItemAtB.equals(line.get("price_list_item_id")))
            .toList();
    }

    private String numberOf(UUID invoiceId) {
        return jdbc.queryForObject("SELECT invoice_number FROM billing.billing_invoices WHERE id = ?", String.class,
            invoiceId);
    }

    private long sequenceOf(Hospital hospital, int year) {
        return jdbc.queryForList("SELECT last_value FROM billing.invoice_number_sequences WHERE hospital_id = ? "
            + "AND sequence_year = ?", Long.class, hospital.getId(), year).stream().findFirst().orElse(0L);
    }

    private UUID sessionOfPayment(UUID invoiceId) {
        return jdbc.queryForObject("SELECT cash_session_id FROM billing.payment_transactions WHERE invoice_id = ?",
            UUID.class, invoiceId);
    }

    private UUID hospitalOfSession(UUID sessionId) {
        return jdbc.queryForObject("SELECT hospital_id FROM billing.cash_sessions WHERE id = ?", UUID.class,
            sessionId);
    }
}

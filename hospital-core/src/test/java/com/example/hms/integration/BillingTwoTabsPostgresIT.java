package com.example.hms.integration;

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

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * Dev re-test RT-H (Medium, money): the same draft open in two tabs. A price saved from the older tab put back the
 * quantity the other had just changed, and the invoice went out at a total its cashier never saw. Every write names the
 * state its tab was showing, and an older one is a 409 that changes nothing. Through the real filters and screens' calls;
 * the two-transaction cases hold the invoice's row lock on a real PostgreSQL.
 */
class BillingTwoTabsPostgresIT extends CrossHospitalPostgresSupport {

    @Autowired private PlatformTransactionManager transactions;
    @Autowired private jakarta.persistence.EntityManager entities;

    /** Only a page loaded before the rule sends no state: reading the invoice again would not help it. */
    private static final String OLD_PAGE = "Rechargez la page dans le navigateur";

    private Staff cashier;
    private UUID invoice;
    private UUID dressing;
    private UUID suture;

    @BeforeEach
    void aDraftWithTwoLines() {
        // An administrator: the one role that makes every one of these writes (a draft is deleted by nobody else).
        cashier = atA.get(StaffRole.ADMIN);
        invoice = UUID.randomUUID();
        jdbc.update("""
            INSERT INTO billing.billing_invoices (id, patient_id, hospital_id, invoice_number, invoice_date, due_date,
                total_amount, amount_paid, status, created_at, updated_at)
            VALUES (?, ?, ?, ?, current_date, current_date + 30, 5000, 0, 'DRAFT', now(), now())
            """, invoice, patient.getId(), hospitalA.getId(), "TAB-" + tag);
        dressing = line("Pansement", 2, 1000);
        suture = line("Suture", 1, 3000);
    }

    private UUID line(String what, int quantity, int price) {
        UUID id = UUID.randomUUID();
        UUID assignment = assignments.findFirstByUser_IdAndHospital_IdAndActiveTrue(cashier.user().getId(),
            hospitalA.getId()).orElseThrow().getId();
        jdbc.update("""
            INSERT INTO billing.invoice_items (id, billing_invoice_id, item_description, quantity, unit_price,
                total_price, item_category, assignment_id, added_by_hand, created_at, updated_at)
            VALUES (?, ?, ?, ?, ?, ?, 'SERVICE', ?, true, now(), now())
            """, id, invoice, what, quantity, price, quantity * price, assignment);
        return id;
    }

    // ── what a tab shows ─────────────────────────────────────────────────

    /** The states a tab holds once it has opened the invoice. */
    private record Tab(String invoice, Map<String, String> lines) {
        String line(UUID id) {
            return lines.get(id.toString());
        }
    }

    private Tab open() throws Exception {
        String detail = ok(get("/billing-invoices/{id}", invoice));
        List<Map<String, Object>> rows = JsonPath.read(ok(get("/invoice-items/invoice/{id}", invoice)), "$[*]");
        assertThat(rows).as("the lines say they are of the bill read").allSatisfy(row ->
            assertThat(row.get("billedTo")).isNotNull().isEqualTo(JsonPath.read(detail, "$.billedTo")));
        Map<String, String> states = new LinkedHashMap<>();
        rows.forEach(row -> states.put((String) row.get("id"), (String) row.get("state")));
        assertThat(states).hasSize(rows.size()).doesNotContainValue(null);
        return new Tab(JsonPath.read(detail, "$.state"), states);
    }

    private MockHttpServletRequestBuilder edit(UUID line, String what, int quantity, int price, String seen) {
        return body(put("/invoice-items/{id}", line), """
            {"itemDescription":"%s","quantity":%d,"unitPrice":%d,"itemCategory":"SERVICE","seenState":%s}
            """.formatted(what, quantity, price, quoted(seen)));
    }

    private MockHttpServletRequestBuilder add(String seen) {
        return body(post("/invoice-items"), """
            {"billingInvoiceId":"%s","itemDescription":"Bande","quantity":1,"unitPrice":500,"itemCategory":"SERVICE",
             "seenState":%s}
            """.formatted(invoice, quoted(seen)));
    }

    private MockHttpServletRequestBuilder save(String status, String seen) {
        return body(put("/billing-invoices/{id}", invoice), """
            {"invoiceDate":"%s","dueDate":"%s","status":"%s","seenState":%s}
            """.formatted(LocalDate.now(), LocalDate.now().plusDays(30), status, quoted(seen)));
    }

    private MockHttpServletRequestBuilder discount(String seen) {
        return body(post("/billing-invoices/{id}/adjustments", invoice), """
            {"type":"DISCOUNT","amount":500,"reason":"Geste commercial","seenState":%s}
            """.formatted(quoted(seen)));
    }

    private static MockHttpServletRequestBuilder removal(MockHttpServletRequestBuilder request, String seen) {
        return seen == null ? request : request.param("seenState", seen);
    }

    private static MockHttpServletRequestBuilder body(MockHttpServletRequestBuilder request, String json) {
        return request.contentType(MediaType.APPLICATION_JSON).content(json);
    }

    private static String quoted(String seen) {
        return seen == null ? "null" : "\"" + seen + "\"";
    }

    private MockHttpServletResponse send(MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.with(as(cashier)).header("Accept-Language", "fr")).andReturn().getResponse();
    }

    private String ok(MockHttpServletRequestBuilder request) throws Exception {
        MockHttpServletResponse answer = send(request);
        assertThat(answer.getStatus()).as(answer.getContentAsString()).isBetween(200, 201);
        return answer.getContentAsString();
    }

    private void refused(String what, MockHttpServletRequestBuilder request) throws Exception {
        refused(what, request, "a changé");
    }

    private void refused(String what, MockHttpServletRequestBuilder request, String says) throws Exception {
        List<Map<String, Object>> before = stored();
        MockHttpServletResponse answer = send(request);
        answer.setCharacterEncoding("UTF-8");
        assertThat(answer.getStatus()).as("%s: %s", what, answer.getContentAsString()).isEqualTo(409);
        assertThat(answer.getContentAsString()).as(what).contains(says);
        assertThat(stored()).as("%s changed nothing", what).isEqualTo(before);
    }

    private List<Map<String, Object>> stored() {
        return jdbc.queryForList("""
            SELECT b.status, b.total_amount, b.invoice_date, i.id, i.item_description, i.quantity, i.unit_price
              FROM billing.billing_invoices b LEFT JOIN billing.invoice_items i ON i.billing_invoice_id = b.id
             WHERE b.id = ? ORDER BY i.id
            """, invoice);
    }

    private BigDecimal total() {
        return jdbc.queryForObject("SELECT total_amount FROM billing.billing_invoices WHERE id = ?", BigDecimal.class,
            invoice);
    }

    // ── two tabs ─────────────────────────────────────────────────────────

    @Test
    @DisplayName("RT-H as reported: a price saved from the older tab does not put the other tab's quantity back, and the "
        + "invoice is not issued at a total this tab never showed")
    void theReportedCase() throws Exception {
        Tab older = open();
        ok(edit(dressing, "Pansement", 5, 1000, open().line(dressing)));
        assertThat(total()).isEqualByComparingTo("8000");

        refused("the price", edit(dressing, "Pansement", 2, 1200, older.line(dressing)));
        refused("the issue", save("SENT", older.invoice()));

        // Reloaded, both go through on what is shown.
        ok(edit(dressing, "Pansement", 5, 1200, open().line(dressing)));
        ok(save("SENT", open().invoice()));
        assertThat(total()).isEqualByComparingTo("9000");
        assertThat(stored().get(0)).containsEntry("status", "SENT");
    }

    @Test
    @DisplayName("every write on the draft from the older tab is refused, whatever the other tab changed")
    void everyWriteOfTheOlderTabIsRefused() throws Exception {
        Tab older = open();
        ok(edit(dressing, "Pansement", 3, 1000, older.line(dressing)));

        refused("line added", add(older.invoice()));
        refused("line edited", edit(dressing, "Pansement", 1, 1000, older.line(dressing)));
        refused("line deleted", removal(delete("/invoice-items/{id}", dressing).param("reason", "Erreur"),
            older.line(dressing)));
        refused("discount", discount(older.invoice()));
        refused("dates saved", save("DRAFT", older.invoice()));
        refused("issued", save("SENT", older.invoice()));
        refused("draft deleted", removal(delete("/billing-invoices/{id}", invoice), older.invoice()));

        // The line the other tab did not touch is still this tab's to edit.
        ok(edit(suture, "Suture", 1, 3500, older.line(suture)));
        assertThat(total()).isEqualByComparingTo("6500");
    }

    @Test
    @DisplayName("a line added, or removed, in the other tab also makes the older one stale")
    void aLineAddedOrRemovedElsewhere() throws Exception {
        Tab older = open();
        ok(add(older.invoice()));
        refused("issued without the new line on screen", save("SENT", older.invoice()));

        Tab reloaded = open();
        ok(removal(delete("/invoice-items/{id}", dressing).param("reason", "Erreur"), reloaded.line(dressing)));
        refused("issued with a removed line on screen", save("SENT", reloaded.invoice()));
        MockHttpServletResponse gone = send(edit(dressing, "Pansement", 1, 1000, reloaded.line(dressing)));
        gone.setCharacterEncoding("UTF-8");
        assertThat(gone.getStatus()).isEqualTo(404);
        assertThat(JsonPath.<String>read(gone.getContentAsString(), "$.message")).as("says what happened, not an id")
            .isNotBlank().doesNotContain(dressing.toString());
    }

    @Test
    @DisplayName("a write that does not say what it was made from is refused like a stale one")
    void aWriteWithNoStateIsRefused() throws Exception {
        refused("line added", add(null), OLD_PAGE);
        refused("line edited", edit(dressing, "Pansement", 1, 1000, null), OLD_PAGE);
        refused("line deleted", removal(delete("/invoice-items/{id}", dressing).param("reason", "Erreur"), null), OLD_PAGE);
        refused("discount", discount(null), OLD_PAGE);
        refused("issued", save("SENT", null), OLD_PAGE);
        refused("draft deleted", removal(delete("/billing-invoices/{id}", invoice), null), OLD_PAGE);
    }

    @Test
    @DisplayName("nothing changed: two readings give the same state, and the older tab's delete goes through")
    void readingChangesNothing() throws Exception {
        Tab first = open();
        assertThat(open()).isEqualTo(first);
        ok(removal(delete("/billing-invoices/{id}", invoice), first.invoice()));
        assertThat(stored()).isEmpty();
    }

    private MockHttpServletRequestBuilder credit(UUID line, String seen) {
        return body(post("/billing-invoices/{id}/adjustments", invoice), """
            {"type":"CREDIT_NOTE","invoiceItemId":"%s","reason":"Non fait","seenState":%s}
            """.formatted(line, quoted(seen)));
    }

    @Test
    @DisplayName("review of #1815: a credit moved to another line elsewhere: the total is the same, the older tab's credit is "
        + "refused")
    void aCreditMovedElsewhere() throws Exception {
        UUID otherDressing = line("Pansement 2", 2, 1000);
        jdbc.update("UPDATE billing.billing_invoices SET total_amount = 7000 WHERE id = ?", invoice);
        ok(save("SENT", open().invoice()));
        ok(credit(dressing, open().invoice()));
        Tab older = open();

        String adjustment = JsonPath.read(ok(get("/billing-invoices/{id}/adjustments", invoice)), "$[0].id");
        ok(body(post("/billing-invoices/{id}/adjustments/{adjustment}/reverse", invoice, adjustment),
            "{\"reason\":\"Mauvaise ligne\"}"));
        ok(credit(otherDressing, open().invoice()));
        assertThat(total()).isEqualByComparingTo("5000");

        refused("the older tab's credit", credit(dressing, older.invoice()));
    }

    @Test
    @DisplayName("review of #1815: a line of a draft given to another patient elsewhere is neither edited nor removed")
    void aDraftGivenToAnotherPatientElsewhere() throws Exception {
        Tab older = open();
        UUID other = patientOnlyAt(hospitalA, "Binta").getId();
        jdbc.update("UPDATE billing.billing_invoices SET patient_id = ? WHERE id = ?", other, invoice);

        refused("line edited", edit(suture, "Suture", 1, 3500, older.line(suture)));
        refused("line deleted", removal(delete("/invoice-items/{id}", suture).param("reason", "Erreur"),
            older.line(suture)));
    }

    // ── at the same moment ───────────────────────────────────────────────

    /** {@code first} holds the invoice's lock; {@code then} is sent, waits for it, and answers once it is committed. */
    private MockHttpServletResponse whileHeld(Runnable first, MockHttpServletRequestBuilder then) throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        CountDownLatch mayCommit = new CountDownLatch(1);
        CompletableFuture<Void> one = CompletableFuture.runAsync(() ->
            new TransactionTemplate(transactions).executeWithoutResult(status -> {
                jdbc.queryForList("SELECT id FROM billing.billing_invoices WHERE id = ? FOR UPDATE", invoice);
                first.run();
                done.countDown();
                await(mayCommit);
            }));
        CompletableFuture<MockHttpServletResponse> two;
        try {
            assertThat(done.await(30, TimeUnit.SECONDS)).isTrue();
            two = CompletableFuture.supplyAsync(() -> {
                try {
                    return send(then);
                } catch (Exception failed) {
                    throw new IllegalStateException(failed);
                }
            });
            CompletableFuture<MockHttpServletResponse> waiting = two;
            assertThatThrownBy(() -> waiting.get(2, TimeUnit.SECONDS)).as("it waits")
                .isInstanceOf(TimeoutException.class);
        } finally {
            mayCommit.countDown();
        }
        one.get(30, TimeUnit.SECONDS);
        return two.get(60, TimeUnit.SECONDS);
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(60, TimeUnit.SECONDS)) {
                throw new IllegalStateException("not released");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(interrupted);
        }
    }

    @Test
    @DisplayName("race: the draft is issued while its deletion waits: the deletion is refused, the invoice stays")
    void aDraftIssuedDuringItsDeletionStays() throws Exception {
        MockHttpServletRequestBuilder deletion = removal(delete("/billing-invoices/{id}", invoice), open().invoice());

        MockHttpServletResponse answer = whileHeld(() -> jdbc.update(
            "UPDATE billing.billing_invoices SET status = 'SENT' WHERE id = ?", invoice), deletion);

        assertThat(answer.getStatus()).isBetween(400, 422);
        assertThat(stored()).hasSize(2).allSatisfy(row -> assertThat(row).containsEntry("status", "SENT"));
    }

    @Test
    @DisplayName("race: the invoice is issued and paid while its deletion waits: refused, the payment keeps its invoice")
    void anInvoicePaidDuringItsDeletionStays() throws Exception {
        MockHttpServletRequestBuilder deletion = removal(delete("/billing-invoices/{id}", invoice), open().invoice());

        MockHttpServletResponse answer = whileHeld(() -> {
            jdbc.update("UPDATE billing.billing_invoices SET status = 'PAID', amount_paid = 5000 WHERE id = ?", invoice);
            jdbc.update("""
                INSERT INTO billing.payment_transactions (id, invoice_id, amount, payment_date, payment_method, status,
                    created_at, updated_at)
                VALUES (?, ?, 5000, current_date, 'CASH', 'CONFIRMED', now(), now())
                """, UUID.randomUUID(), invoice);
        }, deletion);

        assertThat(answer.getStatus()).isBetween(400, 422);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM billing.payment_transactions WHERE invoice_id = ?",
            Integer.class, invoice)).isEqualTo(1);
        assertThat(stored()).hasSize(2);
    }

    @Test
    @DisplayName("race: the draft is deleted while its issue waits: no such invoice, and none comes back")
    void aDraftDeletedDuringItsIssueIsGone() throws Exception {
        MockHttpServletRequestBuilder issue = save("SENT", open().invoice());

        MockHttpServletResponse answer = whileHeld(() -> {
            jdbc.update("DELETE FROM billing.invoice_items WHERE billing_invoice_id = ?", invoice);
            jdbc.update("DELETE FROM billing.billing_invoices WHERE id = ?", invoice);
        }, issue);

        assertThat(answer.getStatus()).isEqualTo(404);
        assertThat(stored()).isEmpty();
    }

    @Test
    @DisplayName("race: a line changes while the issue waits: compared once locked, the issue is refused")
    void aLineChangedDuringTheIssueStopsIt() throws Exception {
        MockHttpServletRequestBuilder issue = save("SENT", open().invoice());

        MockHttpServletResponse answer = whileHeld(() -> {
            jdbc.update("UPDATE billing.invoice_items SET quantity = 5, total_price = 5000 WHERE id = ?", dressing);
            jdbc.update("UPDATE billing.billing_invoices SET total_amount = 8000 WHERE id = ?", invoice);
        }, issue);

        assertThat(answer.getStatus()).isEqualTo(409);
        assertThat(stored()).allSatisfy(row -> assertThat(row).containsEntry("status", "DRAFT"));
    }

    // ── money the patient sent, and a visit nobody saw ───────────────────

    /** An arrived visit with its check-in copay, issued and unpaid. */
    private UUID visitWithCopay() {
        UUID visit = UUID.randomUUID();
        UUID doctor = UUID.randomUUID();
        UUID assignment = assignments.findFirstByUser_IdAndHospital_IdAndActiveTrue(
            atA.get(StaffRole.DOCTOR).user().getId(), hospitalA.getId()).orElseThrow().getId();
        jdbc.update("""
            INSERT INTO hospital.staff (id, user_id, hospital_id, assignment_id, active, employment_type, job_title,
                created_at, updated_at) VALUES (?, ?, ?, ?, true, 'FULL_TIME', 'DOCTOR', now(), now())
            """, doctor, atA.get(StaffRole.DOCTOR).user().getId(), hospitalA.getId(), assignment);
        jdbc.update("""
            INSERT INTO clinical.encounters (id, patient_id, hospital_id, staff_id, assignment_id, code, encounter_type,
                status, encounter_date, arrival_timestamp, version, created_at, updated_at)
            VALUES (?, ?, ?, ?, ?, ?, 'OUTPATIENT', 'ARRIVED', now(), now(), 0, now(), now())
            """, visit, patient.getId(), hospitalA.getId(), doctor, assignment, "TAB-" + visit.toString().substring(0, 13));
        jdbc.update("UPDATE billing.billing_invoices SET encounter_id = ?, status = 'SENT', check_in_copay = true "
            + "WHERE id = ?", visit, invoice);
        return visit;
    }

    private void payment(String status) {
        jdbc.update("""
            INSERT INTO billing.payment_transactions (id, invoice_id, amount, payment_date, payment_method, status,
                hospital_id, created_at, updated_at)
            VALUES (?, ?, 5000, current_date, 'MOBILE_MONEY', ?, ?, now(), now())
            """, UUID.randomUUID(), invoice, status, hospitalA.getId());
    }

    private MockHttpServletRequestBuilder closeUnseen(UUID visit) {
        return body(post("/encounters/{id}/close-unseen", visit),
            "{\"outcome\":\"LEFT_WITHOUT_BEING_SEEN\",\"reason\":\"Parti avant l'appel\"}");
    }

    private String statusOf(String table, UUID id) {
        return jdbc.queryForObject("SELECT status FROM " + table + " WHERE id = ?", String.class, id);
    }

    @Test
    @DisplayName("review of #1826: a copay the patient declares paid keeps its visit open, and its invoice, until it is decided")
    void aDeclaredPaymentIsDecidedFirst() throws Exception {
        UUID visit = visitWithCopay();
        payment("PENDING");

        cashier = atA.get(StaffRole.DOCTOR);
        MockHttpServletResponse close = send(closeUnseen(visit));
        close.setCharacterEncoding("UTF-8");
        assertThat(close.getStatus()).as(close.getContentAsString()).isBetween(400, 422);
        assertThat(close.getContentAsString()).contains("a déclaré un paiement");
        cashier = atA.get(StaffRole.ADMIN);
        MockHttpServletResponse cancel = send(body(put("/billing-invoices/{id}", invoice), """
            {"invoiceDate":"%s","dueDate":"%s","status":"CANCELLED","cancelReason":"Erreur","seenState":"%s"}
            """.formatted(LocalDate.now(), LocalDate.now().plusDays(30), open().invoice())));
        cancel.setCharacterEncoding("UTF-8");
        assertThat(cancel.getStatus()).as(cancel.getContentAsString()).isBetween(400, 422);
        assertThat(cancel.getContentAsString()).contains("déclaré par le patient");
        assertThat(statusOf("billing.billing_invoices", invoice)).isEqualTo("SENT");
        assertThat(statusOf("clinical.encounters", visit)).isEqualTo("ARRIVED");

        jdbc.update("UPDATE billing.payment_transactions SET status = 'REJECTED' WHERE invoice_id = ?", invoice);
        cashier = atA.get(StaffRole.DOCTOR);
        ok(closeUnseen(visit));
        assertThat(statusOf("billing.billing_invoices", invoice)).isEqualTo("CANCELLED");
    }

    @Test
    @DisplayName("race: a copay is paid while its visit is closed unseen: the close is refused, the payment keeps its invoice")
    void aCopayPaidDuringTheClose() throws Exception {
        UUID visit = visitWithCopay();
        cashier = atA.get(StaffRole.DOCTOR);

        MockHttpServletResponse close = whileHeld(() -> {
            jdbc.update("UPDATE billing.billing_invoices SET status = 'PAID', amount_paid = 5000 WHERE id = ?", invoice);
            payment("CONFIRMED");
        }, closeUnseen(visit));

        assertThat(close.getStatus()).isBetween(400, 422);
        assertThat(statusOf("billing.billing_invoices", invoice)).isEqualTo("PAID");
        assertThat(statusOf("clinical.encounters", visit)).isEqualTo("ARRIVED");
    }

    @Test
    @DisplayName("race: a line edit in progress leaves the pre-authorisation number recorded from the order meanwhile")
    void aLineEditKeepsTheNumberRecordedMeanwhile() {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            com.example.hms.model.InvoiceItem line = entities.find(com.example.hms.model.InvoiceItem.class, dressing);
            CompletableFuture.runAsync(() -> jdbc.update(
                "UPDATE billing.invoice_items SET pre_authorisation_number = 'PA-7', "
                    + "pre_authorisation_recorded_at = now() WHERE id = ?", dressing)).join();
            line.setItemDescription("Grand pansement");
        });

        assertThat(jdbc.queryForMap("SELECT item_description, pre_authorisation_number FROM billing.invoice_items "
            + "WHERE id = ?", dressing)).containsEntry("item_description", "Grand pansement")
            .containsEntry("pre_authorisation_number", "PA-7");
    }
}

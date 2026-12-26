package com.example.hms.repository;

import com.example.hms.enums.InvoiceStatus;
import com.example.hms.mapper.InvoiceItemMapper;
import com.example.hms.model.BillingInvoice;
import com.example.hms.model.User;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.service.billing.BillableOrderType;
import com.example.hms.service.billing.CancelledOrderBilling;
import com.example.hms.utility.RoleValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Review of #1815 on PostgreSQL: an invoice has no version column and is saved whole, so a writer that read it before
 * its lock puts back what a cashier has just changed. The two that did: an order cancelled, a visit closed unseen.
 */
@Testcontainers
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({com.example.hms.security.EncryptionKeyHolder.class, CancelledOrderBilling.class, InvoiceItemMapper.class,
    InvoiceWrittenUnderItsLockPostgresIT.Config.class})
@org.junit.jupiter.api.Timeout(180)
class InvoiceWrittenUnderItsLockPostgresIT {

    @Container
    @SuppressWarnings("resource")
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
        .withDatabaseName("hms_invoice_lock").withUsername("hms_test_user").withPassword("hms_test_pass");

    @DynamicPropertySource
    static void realDatabase(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "none");
        registry.add("spring.liquibase.enabled", () -> "true");
        registry.add("spring.sql.init.mode", () -> "never");
    }

    @TestConfiguration
    static class Config {
        @Bean
        Clock clock() {
            return Clock.systemDefaultZone();
        }
    }

    @Autowired private CancelledOrderBilling cancelledOrders;
    @Autowired private BillingInvoiceRepository invoices;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactions;

    @MockitoBean private AuditEventLogService audit;
    @MockitoBean private RoleValidator roleValidator;

    private final UUID hospital = UUID.randomUUID();
    private final UUID patient = UUID.randomUUID();
    private final UUID visit = UUID.randomUUID();
    private final UUID assignment = UUID.randomUUID();
    private final UUID order = UUID.randomUUID();

    @BeforeEach
    void seed() {
        seeded(() -> {
            jdbc.update("INSERT INTO hospital.hospitals (id, code, name, active, created_at, updated_at) "
                + "VALUES (?, ?, 'Hopital Test', true, now(), now())", hospital, "LCK-" + tag(hospital));
            jdbc.update("INSERT INTO clinical.patients (id, user_id, first_name, last_name, date_of_birth, "
                + "phone_number_primary, is_active, created_at, updated_at) "
                + "VALUES (?, ?, 'Awa', 'Fixture', DATE '1990-06-15', ?, true, now(), now())", patient,
                UUID.randomUUID(), "+226 70 " + tag(patient));
            jdbc.update("INSERT INTO security.user_role_hospital_assignment (id, user_id, role_id, hospital_id, "
                + "is_active, assigned_at, created_at, updated_at) SELECT ?, ?, r.id, ?, true, now(), now(), now() "
                + "FROM security.roles r WHERE r.code = 'ROLE_DOCTOR'", assignment, UUID.randomUUID(), hospital);
        });
    }

    private static String tag(UUID id) {
        return id.toString().substring(0, 8);
    }

    /** Rows whose foreign keys say nothing here are written with the constraint triggers off. */
    private void seeded(Runnable inserts) {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            jdbc.execute("SET LOCAL session_replication_role = replica");
            inserts.run();
        });
    }

    private UUID invoice(boolean copay, int total) {
        UUID id = UUID.randomUUID();
        seeded(() -> jdbc.update("INSERT INTO billing.billing_invoices (id, patient_id, hospital_id, encounter_id, "
            + "invoice_number, invoice_date, due_date, total_amount, amount_paid, status, check_in_copay, created_at, "
            + "updated_at) VALUES (?, ?, ?, ?, ?, current_date, current_date, ?, 0, ?, ?, now(), now())", id, patient,
            hospital, visit, "LCK-" + tag(id), total, copay ? "SENT" : "DRAFT", copay));
        return id;
    }

    private UUID line(UUID invoice, UUID ofOrder, int price) {
        UUID id = UUID.randomUUID();
        seeded(() -> jdbc.update("INSERT INTO billing.invoice_items (id, billing_invoice_id, item_description, quantity, "
            + "unit_price, total_price, item_category, assignment_id, source_order_type, source_order_id, created_at, "
            + "updated_at) VALUES (?, ?, 'Suture', 1, ?, ?, 'SERVICE', ?, ?, ?, now(), now())", id, invoice, price, price,
            assignment, ofOrder == null ? null : "PROCEDURE_ORDER", ofOrder));
        return id;
    }

    private Map<String, Object> stored(UUID invoice) {
        return jdbc.queryForMap("SELECT status, total_amount, payer_share_total, amount_paid "
            + "FROM billing.billing_invoices WHERE id = ?", invoice);
    }

    /** {@code cashier} writes and holds the invoice; {@code then} runs meanwhile, waits, and ends once it is committed. */
    private <T> T whileHeld(Runnable cashier, Supplier<T> then) throws Exception {
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch mayCommit = new CountDownLatch(1);
        CompletableFuture<Void> one = CompletableFuture.runAsync(() ->
            new TransactionTemplate(transactions).executeWithoutResult(status -> {
                cashier.run();
                held.countDown();
                await(mayCommit);
            }));
        CompletableFuture<T> two;
        try {
            assertThat(held.await(30, TimeUnit.SECONDS)).isTrue();
            two = CompletableFuture.supplyAsync(() -> {
                User actor = new User();
                actor.setId(UUID.randomUUID());
                SecurityContextHolder.getContext().setAuthentication(
                    new UsernamePasswordAuthenticationToken(actor, null, List.of()));
                try {
                    return new TransactionTemplate(transactions).execute(status -> then.get());
                } finally {
                    SecurityContextHolder.clearContext();
                }
            });
            CompletableFuture<T> waiting = two;
            assertThatThrownBy(() -> waiting.get(2, TimeUnit.SECONDS)).as("it waits")
                .isInstanceOf(TimeoutException.class);
        } finally {
            mayCommit.countDown();
        }
        one.get(30, TimeUnit.SECONDS);
        return two.get(30, TimeUnit.SECONDS);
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
    @DisplayName("an order cancelled while its draft is being issued: the invoice stays issued, its line is flagged")
    void anOrderCancelledDuringTheIssue() throws Exception {
        UUID draft = invoice(false, 5000);
        UUID ofTheOrder = line(draft, order, 3000);
        line(draft, null, 2000);

        // Read by the caller before the wait too, as a cancellation that has looked at the visit's bill would.
        int touched = whileHeld(() -> jdbc.update("UPDATE billing.billing_invoices SET status = 'SENT', "
            + "payer_share_total = 4000 WHERE id = ?", draft), () -> {
                invoices.findById(draft).orElseThrow();
                return cancelledOrders.orderWithdrawn(BillableOrderType.PROCEDURE_ORDER, order, hospital);
            });

        assertThat(touched).isEqualTo(1);
        assertThat(stored(draft)).containsEntry("status", "SENT");
        assertThat((BigDecimal) stored(draft).get("total_amount")).isEqualByComparingTo("5000");
        assertThat((BigDecimal) stored(draft).get("payer_share_total")).isEqualByComparingTo("4000");
        assertThat(jdbc.queryForObject("SELECT source_order_cancelled_at IS NOT NULL FROM billing.invoice_items "
            + "WHERE id = ?", Boolean.class, ofTheOrder)).isTrue();
    }

    @Test
    @DisplayName("an order cancelled while the cashier takes its line off: nothing left to do, the total is the cashier's")
    void anOrderCancelledWhileItsLineIsRemoved() throws Exception {
        UUID draft = invoice(false, 5000);
        UUID ofTheOrder = line(draft, order, 3000);
        line(draft, null, 2000);

        int touched = whileHeld(() -> {
            jdbc.update("UPDATE billing.billing_invoices SET total_amount = 2000 WHERE id = ?", draft);
            jdbc.update("DELETE FROM billing.invoice_items WHERE id = ?", ofTheOrder);
        }, () -> cancelledOrders.orderWithdrawn(BillableOrderType.PROCEDURE_ORDER, order, hospital));

        assertThat(touched).isZero();
        assertThat((BigDecimal) stored(draft).get("total_amount")).isEqualByComparingTo("2000");
    }

    @Test
    @DisplayName("alone, a cancelled order still leaves its draft, and the total is computed again")
    void alone() {
        UUID draft = invoice(false, 5000);
        line(draft, order, 3000);
        line(draft, null, 2000);
        User actor = new User();
        actor.setId(UUID.randomUUID());
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken(actor, null, List.of()));
        try {
            new TransactionTemplate(transactions).executeWithoutResult(status ->
                cancelledOrders.orderWithdrawn(BillableOrderType.PROCEDURE_ORDER, order, hospital));
        } finally {
            SecurityContextHolder.clearContext();
        }
        assertThat(stored(draft)).containsEntry("status", "DRAFT");
        assertThat((BigDecimal) stored(draft).get("total_amount")).isEqualByComparingTo("2000");
    }

    @Test
    @DisplayName("a copay paid while its visit is closed unseen is read as paid, not as it was before the wait")
    void aCopayPaidDuringTheClose() throws Exception {
        UUID copay = invoice(true, 1500);
        invoice(false, 5000);
        UUID cancelled = invoice(true, 1500);
        jdbc.update("UPDATE billing.billing_invoices SET status = 'CANCELLED' WHERE id = ?", cancelled);

        List<InvoiceStatus> read = whileHeld(() -> jdbc.update("UPDATE billing.billing_invoices SET status = 'PAID', "
            + "amount_paid = 1500 WHERE id = ?", copay), () -> invoices.findLockedStandingCopaysOf(visit).stream()
                .map(BillingInvoice::getStatus).toList());

        assertThat(read).containsExactly(InvoiceStatus.PAID);
    }
}

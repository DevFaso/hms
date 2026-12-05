package com.example.hms.service;

import com.example.hms.model.Hospital;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.time.LocalDate;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * V514: the credit-note series on a real PostgreSQL, with the real changelog. Two first credit notes of a year at
 * once both get a number (neither fails on the counter row), the numbers follow each other, and a credit note that
 * is rolled back gives its number back.
 *
 * <p>The overlap is forced: the first transaction takes its number and is held open, the second is started and
 * seen waiting, and only then does the first commit.
 */
@Testcontainers
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({CreditNoteNumberAllocator.class, com.example.hms.security.EncryptionKeyHolder.class})
@org.junit.jupiter.api.Timeout(180)
class CreditNoteNumberAllocatorPostgresIT {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 5);

    @Container
    @SuppressWarnings("resource")
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
        .withDatabaseName("hms_credit_note_numbers")
        .withUsername("hms_test_user")
        .withPassword("hms_test_pass");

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

    @Autowired private CreditNoteNumberAllocator allocator;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactions;

    private TransactionTemplate tx;
    private Hospital hospital;

    @BeforeEach
    void setUp() {
        // The counter names a hospital; this test is about the counter itself.
        jdbc.execute("ALTER TABLE billing.credit_note_number_sequences DISABLE TRIGGER ALL");
        tx = new TransactionTemplate(transactions);
        hospital = new Hospital();
        hospital.setId(UUID.randomUUID());
        hospital.setCode("HOP");
    }

    private String take() {
        return tx.execute(status -> allocator.next(hospital, TODAY));
    }

    private Long lastValue() {
        return jdbc.queryForObject(
            "SELECT last_value FROM billing.credit_note_number_sequences WHERE hospital_id = ? AND sequence_year = 2026",
            Long.class, hospital.getId());
    }

    @Test
    @DisplayName("two first credit notes of the year at once: both are numbered, 1 then 2, on one counter row")
    void twoFirstCreditNotesAtOnceBothGetANumber() throws Exception {
        CountDownLatch taken = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CompletableFuture<String> first = CompletableFuture.supplyAsync(() -> tx.execute(status -> {
            String number = allocator.next(hospital, TODAY);
            taken.countDown();
            try {
                release.await(60, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            return number;
        }));
        assertThat(taken.await(60, TimeUnit.SECONDS)).as("the first credit note took its number").isTrue();
        CompletableFuture<String> second = CompletableFuture.supplyAsync(this::take);
        boolean waiting = false;
        for (int i = 0; i < 300 && !waiting; i++) {
            Integer blocked = jdbc.queryForObject("SELECT count(*) FROM pg_locks WHERE NOT granted", Integer.class);
            waiting = blocked != null && blocked > 0;
            if (!waiting) {
                TimeUnit.MILLISECONDS.sleep(100);
            }
        }
        assertThat(waiting).as("the second credit note is waiting on the first one's counter row").isTrue();
        release.countDown();

        assertThat(first.get(60, TimeUnit.SECONDS)).isEqualTo("HOP-AV-2026-000001");
        assertThat(second.get(60, TimeUnit.SECONDS)).isEqualTo("HOP-AV-2026-000002");
        assertThat(lastValue()).isEqualTo(2L);
        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM billing.credit_note_number_sequences WHERE hospital_id = ?", Integer.class,
            hospital.getId())).isEqualTo(1);
    }

    @Test
    @DisplayName("a credit note that is rolled back gives its number back: the series has no gap")
    void aRolledBackCreditNoteLeavesNoGap() {
        assertThat(take()).isEqualTo("HOP-AV-2026-000001");
        String refused = tx.execute(status -> {
            String number = allocator.next(hospital, TODAY);
            status.setRollbackOnly();
            return number;
        });
        assertThat(refused).isEqualTo("HOP-AV-2026-000002");

        assertThat(take()).isEqualTo("HOP-AV-2026-000002");
        assertThat(lastValue()).isEqualTo(2L);
    }
}

package com.example.hms.repository;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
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

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Review of #1753: two discharges of one stay, sent together, each read the stay open and each
 * wrote a discharge row for the cost estimate. The discharge lock
 * ({@link AdmissionRepository#lockStatusById}) is what makes the second wait and then read what the
 * first committed. That is a property of the database, so it is shown on PostgreSQL: of two
 * transactions that take the lock on the same stay and close it when they find it open, exactly
 * one finds it open.
 */
@Testcontainers
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@org.springframework.context.annotation.Import(com.example.hms.security.EncryptionKeyHolder.class)
@org.junit.jupiter.api.Timeout(180)
@DisplayName("Discharge lock: of two discharges of one stay, one finds it open")
class AdmissionDischargeLockPostgresIT {

    @Container
    @SuppressWarnings("resource")
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
        .withDatabaseName("hms_discharge_lock")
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

    @Autowired private AdmissionRepository admissions;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactions;

    private UUID stay;

    /** One open stay. Only the lock and the status matter here, so the row's other required columns get filler. */
    @BeforeEach
    void anOpenStay() {
        jdbc.execute("ALTER TABLE public.admissions DISABLE TRIGGER ALL");
        stay = UUID.randomUUID();
        List<String> columns = new ArrayList<>(List.of("id", "status"));
        List<String> values = new ArrayList<>(List.of("'" + stay + "'", "'ACTIVE'"));
        List<Map<String, Object>> required = jdbc.queryForList("""
            SELECT column_name, data_type FROM information_schema.columns
             WHERE table_schema = 'public' AND table_name = 'admissions'
               AND is_nullable = 'NO' AND column_default IS NULL
               AND column_name NOT IN ('id', 'status')
            """);
        for (Map<String, Object> column : required) {
            String name = String.valueOf(column.get("column_name"));
            String type = String.valueOf(column.get("data_type"));
            columns.add(name);
            if (name.equals("admission_type")) {
                values.add("'EMERGENCY'");
            } else if (name.equals("acuity_level")) {
                values.add("'LEVEL_1_MINIMAL'");
            } else if (type.equals("uuid")) {
                values.add("'" + UUID.randomUUID() + "'");
            } else if (type.startsWith("timestamp") || type.equals("date")) {
                values.add("now()");
            } else if (type.equals("boolean")) {
                values.add("false");
            } else if (type.startsWith("character") || type.equals("text")) {
                values.add("'x'");
            } else {
                values.add("0");
            }
        }
        jdbc.execute("INSERT INTO public.admissions (" + String.join(", ", columns) + ") VALUES ("
            + String.join(", ", values) + ")");
    }

    @Test
    @DisplayName("the second transaction waits for the first, then reads the stay it closed")
    void ofTwoDischargesOneFindsTheStayOpen() throws Exception {
        TransactionTemplate tx = new TransactionTemplate(transactions);
        CountDownLatch firstHoldsTheLock = new CountDownLatch(1);
        CountDownLatch secondIsWaiting = new CountDownLatch(1);
        AtomicInteger foundOpen = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<String> first = pool.submit(() -> tx.execute(status -> {
                String read = admissions.lockStatusById(stay).orElseThrow();
                firstHoldsTheLock.countDown();
                awaitQuietly(secondIsWaiting);
                // Until the second is really blocked on the row, not merely about to ask for it.
                org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(30))
                    .until(() -> waitingForARowLock() > 0);
                if (read.equals("ACTIVE")) {
                    foundOpen.incrementAndGet();
                    jdbc.update("UPDATE public.admissions SET status = 'DISCHARGED' WHERE id = ?", stay);
                }
                return read;
            }));
            Future<String> second = pool.submit(() -> {
                awaitQuietly(firstHoldsTheLock);
                return tx.execute(status -> {
                    secondIsWaiting.countDown();
                    String read = admissions.lockStatusById(stay).orElseThrow();
                    if (read.equals("ACTIVE")) {
                        foundOpen.incrementAndGet();
                        jdbc.update("UPDATE public.admissions SET status = 'DISCHARGED' WHERE id = ?", stay);
                    }
                    return read;
                });
            });

            assertThat(first.get(60, TimeUnit.SECONDS)).isEqualTo("ACTIVE");
            assertThat(second.get(60, TimeUnit.SECONDS)).as("read after the first committed, not before").isEqualTo("DISCHARGED");
            assertThat(foundOpen.get()).as("discharges that found the stay open").isOne();
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("no such stay answers empty; an open one answers its status")
    void theLockAnswersTheStatus() {
        TransactionTemplate tx = new TransactionTemplate(transactions);

        java.util.Optional<String> ofNoStay = tx.execute(status -> admissions.lockStatusById(UUID.randomUUID()));
        java.util.Optional<String> ofTheStay = tx.execute(status -> admissions.lockStatusById(stay));

        assertThat(ofNoStay).isEmpty();
        assertThat(ofTheStay).contains("ACTIVE");
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            if (!latch.await(60, TimeUnit.SECONDS)) {
                throw new IllegalStateException("the other transaction never arrived");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(interrupted);
        }
    }

    /** Sessions waiting for a lock somebody else holds, as PostgreSQL itself reports them. */
    private int waitingForARowLock() {
        Integer waiting = jdbc.queryForObject("SELECT count(*) FROM pg_locks WHERE NOT granted", Integer.class);
        return waiting == null ? 0 : waiting;
    }
}

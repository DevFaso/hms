package com.example.hms.service.billing;

import com.example.hms.enums.MedicineRefundReason;
import com.example.hms.exception.ConflictException;
import com.example.hms.payload.dto.billing.HospitalBillingPolicyDTO;
import com.example.hms.payload.dto.billing.HospitalBillingPolicyUpdateDTO;
import com.example.hms.repository.HospitalBillingPolicyRepository;
import com.example.hms.i18n.TestMessageSources;
import com.example.hms.utility.MessageUtil;
import com.example.hms.utility.RoleValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.i18n.LocaleContextHolder;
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

import java.math.BigDecimal;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * V511: two administrators save the hospital's billing policy at the same moment. On a real PostgreSQL, with the
 * real changelog: the second save is refused (409) and nothing the first one wrote is put back. In particular a
 * refund approval threshold that was just lowered stays lowered.
 *
 * <p>The interleaving is forced, not hoped for: the first save is flushed and held open (its row lock taken), the
 * second is started and seen waiting on that lock, and only then does the first commit.
 */
@Testcontainers
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@org.springframework.context.annotation.Import(com.example.hms.security.EncryptionKeyHolder.class)
@org.junit.jupiter.api.Timeout(180)
class HospitalBillingPolicyConcurrencyPostgresIT {

    @Container
    @SuppressWarnings("resource")
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
        .withDatabaseName("hms_billing_policy")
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

    @Autowired private HospitalBillingPolicyRepository policies;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactions;

    private final RoleValidator roles = mock(RoleValidator.class);
    private HospitalBillingPolicyService service;
    private TransactionTemplate tx;
    private UUID hospital;

    @BeforeEach
    void setUp() {
        MessageUtil.setMessageSource(TestMessageSources.bundles());
        LocaleContextHolder.setLocale(Locale.FRENCH);
        // The policy row names a hospital; this test is about the row itself.
        jdbc.execute("ALTER TABLE hospital.hospital_billing_policies DISABLE TRIGGER ALL");
        hospital = UUID.randomUUID();
        UUID admin = UUID.randomUUID();
        tx = new TransactionTemplate(transactions);
        service = new HospitalBillingPolicyService(policies, roles,
                org.mockito.Mockito.mock(com.example.hms.service.AuditEventLogService.class));
        when(roles.requireActiveHospitalId()).thenReturn(hospital);
        when(roles.getCurrentUserId()).thenReturn(admin);
        when(roles.canSetHospitalBillingPolicy(any(), any())).thenReturn(true);
    }

    private HospitalBillingPolicyDTO save(HospitalBillingPolicyUpdateDTO body) {
        return tx.execute(status -> service.update(body));
    }

    private static HospitalBillingPolicyUpdateDTO threshold(String amount) {
        return new HospitalBillingPolicyUpdateDTO(null, null, null, new BigDecimal(amount));
    }

    private static HospitalBillingPolicyUpdateDTO reasons(MedicineRefundReason... reasons) {
        return new HospitalBillingPolicyUpdateDTO(null, null, Set.of(reasons), null);
    }

    /**
     * Runs {@code first} to its flush and holds its transaction open, starts {@code second}, waits until the
     * database shows a session waiting on a lock, then lets {@code first} commit. Returns what {@code second} did.
     */
    private CompletableFuture<HospitalBillingPolicyDTO> overlapped(HospitalBillingPolicyUpdateDTO first,
                                                                    HospitalBillingPolicyUpdateDTO second)
            throws Exception {
        CountDownLatch flushed = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CompletableFuture<HospitalBillingPolicyDTO> winner = CompletableFuture.supplyAsync(() -> tx.execute(status -> {
            HospitalBillingPolicyDTO saved = service.update(first);
            flushed.countDown();
            try {
                release.await(60, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            return saved;
        }));
        assertThat(flushed.await(60, TimeUnit.SECONDS)).as("the first save reached its flush").isTrue();
        CompletableFuture<HospitalBillingPolicyDTO> loser = CompletableFuture.supplyAsync(() -> save(second));
        boolean waiting = false;
        for (int i = 0; i < 300 && !waiting; i++) {
            Integer blocked = jdbc.queryForObject("SELECT count(*) FROM pg_locks WHERE NOT granted", Integer.class);
            waiting = blocked != null && blocked > 0;
            if (!waiting) {
                TimeUnit.MILLISECONDS.sleep(100);
            }
        }
        assertThat(waiting).as("the second save is waiting on the first one's row").isTrue();
        release.countDown();
        winner.get(60, TimeUnit.SECONDS);
        return loser;
    }

    private BigDecimal storedThreshold() {
        return jdbc.queryForObject(
            "SELECT refund_admin_threshold FROM hospital.hospital_billing_policies WHERE hospital_id = ?",
            BigDecimal.class, hospital);
    }

    @Test
    @DisplayName("two changes at once: the second is refused with a 409, and the lowered threshold stays lowered")
    void aConcurrentSaveNeverPutsBackALoweredThreshold() throws Exception {
        save(threshold("50000"));

        CompletableFuture<HospitalBillingPolicyDTO> second =
            overlapped(threshold("20000"), reasons(MedicineRefundReason.GOODWILL));

        assertThatThrownBy(() -> second.get(60, TimeUnit.SECONDS))
            .isInstanceOf(ExecutionException.class)
            .hasCauseInstanceOf(ConflictException.class);
        assertThat(storedThreshold()).isEqualByComparingTo("20000");
        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM hospital.hospital_billing_policies WHERE hospital_id = ?", Integer.class, hospital))
            .isEqualTo(1);

        // Made again on the current copy, the second change lands beside the first.
        HospitalBillingPolicyDTO retried = save(reasons(MedicineRefundReason.GOODWILL));
        assertThat(retried.getRefundAdminThreshold()).isEqualByComparingTo("20000");
        assertThat(retried.getMedicineRefundReasons()).contains(MedicineRefundReason.GOODWILL);
    }

    @Test
    @DisplayName("two first saves at once: one row, the second is refused with a 409")
    void twoFirstSavesMakeOneRow() throws Exception {
        CompletableFuture<HospitalBillingPolicyDTO> second =
            overlapped(threshold("20000"), threshold("90000"));

        assertThatThrownBy(() -> second.get(60, TimeUnit.SECONDS))
            .isInstanceOf(ExecutionException.class)
            .hasCauseInstanceOf(ConflictException.class);
        assertThat(storedThreshold()).isEqualByComparingTo("20000");
    }

    @Test
    @DisplayName("a save made on an older copy is refused, even long after the other one committed")
    void aStaleCopyIsRefused() {
        HospitalBillingPolicyDTO read = save(threshold("50000"));
        save(threshold("20000"));

        assertThatThrownBy(() -> save(new HospitalBillingPolicyUpdateDTO(null, null,
                Set.of(MedicineRefundReason.GOODWILL), null, read.getPolicyVersion())))
            .isInstanceOf(ConflictException.class)
            .hasMessageContaining("Rechargez-la");
        assertThat(storedThreshold()).isEqualByComparingTo("20000");
    }

    @Test
    @DisplayName("two admins load the defaults, A saves a lower threshold: B's stale save is refused")
    void twoAdminsLoadTheDefaults_theSecondSaveIsRefused() {
        HospitalBillingPolicyDTO seenByA = tx.execute(status -> service.current());
        HospitalBillingPolicyDTO seenByB = tx.execute(status -> service.current());
        assertThat(seenByA.getPolicyVersion()).isEqualTo(HospitalBillingPolicyService.NO_ROW_YET);
        assertThat(seenByB.getPolicyVersion()).isEqualTo(HospitalBillingPolicyService.NO_ROW_YET);

        HospitalBillingPolicyDTO savedByA = save(new HospitalBillingPolicyUpdateDTO(null, null, null,
            new BigDecimal("20000"), seenByA.getPolicyVersion()));
        assertThat(savedByA.getPolicyVersion()).isNotEqualTo(HospitalBillingPolicyService.NO_ROW_YET);

        // B still holds the defaults (threshold 50 000) and toggles something else: nothing of A's is put back.
        assertThatThrownBy(() -> save(new HospitalBillingPolicyUpdateDTO(null, null,
                Set.of(MedicineRefundReason.GOODWILL), new BigDecimal("50000"), seenByB.getPolicyVersion())))
            .isInstanceOf(ConflictException.class);
        assertThat(storedThreshold()).isEqualByComparingTo("20000");

        // On the current copy, B's change lands.
        HospitalBillingPolicyDTO current = tx.execute(status -> service.current());
        assertThat(save(new HospitalBillingPolicyUpdateDTO(null, null, Set.of(MedicineRefundReason.GOODWILL), null,
            current.getPolicyVersion())).getRefundAdminThreshold()).isEqualByComparingTo("20000");
    }
}

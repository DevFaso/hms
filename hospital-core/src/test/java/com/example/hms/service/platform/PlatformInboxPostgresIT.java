package com.example.hms.service.platform;

import com.example.hms.HmsApplication;
import com.example.hms.config.TestPostgresConfig;
import com.example.hms.model.Hospital;
import com.example.hms.model.Role;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.RoleRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.LocalDateTime;
import java.util.Locale;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA D4701 (r82): a provider's submission never reached the platform inbox. The item is filed after the
 * submission commits, and the removal of the previous item ran in the finished transaction, failed, and
 * stopped the filing. This runs each event inside a real transaction that commits, as the services do,
 * and reads the inbox back from the database.
 */
@Testcontainers
@SpringBootTest(classes = HmsApplication.class)
@ActiveProfiles("test")
@Import(TestPostgresConfig.class)
class PlatformInboxPostgresIT {

    @Container
    @SuppressWarnings("resource")
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
        .withDatabaseName("hms_platform_inbox")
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

    @Autowired private PlatformInbox inbox;
    @Autowired private TransactionTemplate tx;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private UserRoleHospitalAssignmentRepository assignmentRepository;
    @Autowired private HospitalRepository hospitalRepository;
    @org.springframework.test.context.bean.override.mockito.MockitoBean
    private com.example.hms.service.SmsService smsService;
    @org.springframework.test.context.bean.override.mockito.MockitoBean
    private com.example.hms.service.EmailService emailService;

    private UUID administrator;
    private String tag;

    @BeforeEach
    void setUp() {
        tag = UUID.randomUUID().toString().replace("-", "").substring(0, 6).toUpperCase(Locale.ROOT);
        Role superAdmin = roleRepository.findByCode("ROLE_SUPER_ADMIN").orElseGet(() -> {
            Role role = new Role();
            role.setCode("ROLE_SUPER_ADMIN");
            role.setName("ROLE_SUPER_ADMIN");
            return roleRepository.saveAndFlush(role);
        });
        User account = new User();
        account.setUsername("admin.plateforme." + tag.toLowerCase(Locale.ROOT));
        account.setPasswordHash("x");
        account.setFirstName("Admin");
        account.setLastName("Plateforme");
        account.setPhoneNumber("+2267" + (1_000_000 + Math.abs(tag.hashCode() % 8_999_999)));
        account.setActive(true);
        account = userRepository.saveAndFlush(account);
        assignmentRepository.saveAndFlush(UserRoleHospitalAssignment.builder()
            .user(account)
            .role(superAdmin)
            .active(true)
            .assignedAt(LocalDateTime.now())
            .build());
        administrator = account.getId();
    }

    private int items(UUID reference, String referenceType) {
        Integer count = jdbc.queryForObject(
            "SELECT COUNT(*) FROM clinical.in_basket_items WHERE recipient_user_id = ? AND reference_id = ? "
                + "AND reference_type = ?", Integer.class, administrator, reference, referenceType);
        return count == null ? 0 : count;
    }

    @Test
    @DisplayName("a provider's submission is a task for the platform administrator, replaced on resubmission, "
        + "removed on decision")
    void aProviderSubmissionReachesThePlatformInbox() {
        UUID facility = UUID.randomUUID();

        tx.executeWithoutResult(status ->
            inbox.providerAwaitingVerification(facility, "Labo Test Ouaga " + tag, "LB" + tag));
        assertThat(items(facility, PlatformInbox.PROVIDER_VERIFICATION)).isEqualTo(1);

        // Read, then submitted again after a revocation: the new submission is a new task, once.
        jdbc.update("UPDATE clinical.in_basket_items SET status = 'READ' WHERE recipient_user_id = ? "
            + "AND reference_id = ?", administrator, facility);
        tx.executeWithoutResult(status ->
            inbox.providerAwaitingVerification(facility, "Labo Test Ouaga " + tag, "LB" + tag));
        assertThat(items(facility, PlatformInbox.PROVIDER_VERIFICATION)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT status FROM clinical.in_basket_items WHERE recipient_user_id = ? "
            + "AND reference_id = ?", String.class, administrator, facility)).isEqualTo("UNREAD");

        tx.executeWithoutResult(status -> inbox.providerDecided(facility));
        assertThat(items(facility, PlatformInbox.PROVIDER_VERIFICATION)).isZero();
    }

    @Test
    @DisplayName("an integration failing repeatedly and a disabled webhook endpoint reach the platform inbox")
    void theOtherAfterCommitItemsReachThePlatformInbox() {
        UUID organization = UUID.randomUUID();
        LocalDateTime window = LocalDateTime.now().withNano(0);
        tx.executeWithoutResult(status -> inbox.integrationFailingRepeatedly("partner.nhis", organization, window, 3));
        UUID reference = UUID.nameUUIDFromBytes(("partner.nhis|" + organization + '|' + window)
            .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertThat(items(reference, PlatformInbox.INTEGRATION_FAILING)).isEqualTo(1);

        Hospital hospital = hospitalRepository.saveAndFlush(Hospital.builder()
            .name("Hôpital D4701 " + tag)
            .code("W" + tag)
            .city("Ouagadougou").state("Centre").country("Burkina Faso")
            .phoneNumber("+226-555-4701").email(tag.toLowerCase(Locale.ROOT) + "@hospital.test")
            .active(true)
            .build());
        UUID endpoint = UUID.randomUUID();
        tx.executeWithoutResult(status ->
            inbox.webhookEndpointDisabled(endpoint, hospital.getId(), hospital.getName(), 5));
        assertThat(items(endpoint, PlatformInbox.WEBHOOK_ENDPOINT_DISABLED)).isEqualTo(1);
    }
}

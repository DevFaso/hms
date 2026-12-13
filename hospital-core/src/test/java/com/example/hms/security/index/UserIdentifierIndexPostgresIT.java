package com.example.hms.security.index;

import com.example.hms.model.User;
import com.example.hms.repository.AppointmentRepository;
import com.example.hms.repository.ChatMessageRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.security.BlindIndex;
import com.example.hms.security.BlindIndex.Label;
import com.example.hms.security.EncryptionKeyHolder;
import com.example.hms.security.crypto.TotpSecretEncryptor;
import com.example.hms.security.index.UserIndexFixture.State;
import com.example.hms.security.rotation.EncryptedColumn;
import com.example.hms.security.rotation.EncryptedColumnRegistry;
import com.example.hms.security.rotation.EncryptionKeyUsageScanner;
import com.example.hms.security.rotation.IdentifierIndexRebuildService;
import com.example.hms.security.rotation.IdentifierIndexReport;
import com.example.hms.security.rotation.IdentifierIndexUsage;
import com.example.hms.security.rotation.IdentifierIndexUsageScanner;
import com.example.hms.security.rotation.KeyRings;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.specification.UserRoleHospitalAssignmentSpecification;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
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

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

/**
 * The account identifier indexes on real PostgreSQL built by Liquibase (V532): the migrated schema, the
 * write path, the lookups and the directory search in each state, two writers at once, and the rebuild
 * run.
 */
@Testcontainers
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({EncryptionKeyHolder.class, TotpSecretEncryptor.class, EncryptedColumnRegistry.class, KeyRings.class,
    EncryptionKeyUsageScanner.class, IdentifierIndexUsageScanner.class})
@DisplayName("Account identifier indexes on PostgreSQL, on the migrated schema")
class UserIdentifierIndexPostgresIT {

    @Container
    @SuppressWarnings("resource")
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
        .withDatabaseName("hms_user_identifier_index")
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

    @Autowired private UserRepository users;
    @Autowired private StaffRepository staff;
    @Autowired private AppointmentRepository appointments;
    @Autowired private ChatMessageRepository chatMessages;
    @Autowired private UserRoleHospitalAssignmentRepository assignments;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private KeyRings keyRings;
    @Autowired private EncryptedColumnRegistry registry;
    @Autowired private EncryptionKeyUsageScanner scanner;

    private UserIndexFixture fixture;

    @BeforeEach
    void setUp() {
        fixture = new UserIndexFixture(users, jdbc);
        fixture.enter(State.INDEXED);
    }

    @AfterEach
    void tearDown() {
        fixture.cleanUp();
    }

    private IdentifierIndexRebuildService rebuild() {
        return new IdentifierIndexRebuildService(jdbc, transactionManager, keyRings, mock(AuditEventLogService.class),
            0, false);
    }

    private void change(UUID id, Consumer<User> edit) {
        new TransactionTemplate(transactionManager).executeWithoutResult(
            status -> edit.accept(users.findById(id).orElseThrow()));
    }

    private List<UUID> search(String name, String email) {
        String digits = name == null ? null : name.replaceAll("\\D", "");
        return users.searchUsers(name, digits == null || digits.length() < 4 ? null : digits, null, email, true,
                false, false, false, UserRepository.DIRECTORY_UNSCOPED, PageRequest.of(0, 50))
            .getContent().stream().map(User::getId).filter(fixture.userIds()::contains).toList();
    }

    @Test
    @DisplayName("V532: the index columns, their unique indexes and the token table exist, and the identifier columns are text")
    void theMigratedSchema() {
        assertThat(jdbc.queryForList("""
            SELECT column_name FROM information_schema.columns
             WHERE table_schema = 'security' AND table_name = 'users' AND data_type = 'text'
               AND column_name IN ('first_name', 'last_name', 'phone_number', 'email')
            """, String.class)).hasSize(4);
        assertThat(jdbc.queryForObject("""
            SELECT data_type FROM information_schema.columns
             WHERE table_schema = 'hospital' AND table_name = 'staff' AND column_name = 'name'
            """, String.class)).isEqualTo("text");
        assertThat(jdbc.queryForList("""
            SELECT indexname FROM pg_indexes WHERE schemaname = 'security' AND tablename = 'users'
               AND indexname IN ('uq_user_email_bidx', 'uq_user_phone_e164_bidx')
               AND indexdef LIKE 'CREATE UNIQUE%' AND indexdef LIKE '%IS NOT NULL%'
            """, String.class)).as("unique where set, as the columns they stand for are").hasSize(2);
        assertThat(jdbc.queryForObject("""
            SELECT confdeltype FROM pg_constraint WHERE conname = 'fk_user_search_tokens_user'
            """, String.class)).as("an account's tokens go with the account").isEqualTo("c");
        assertThat(registry.columns()).as("the encrypted columns the key rotation covers")
            .extracting(EncryptedColumn::label)
            .contains("security.users.email", "security.users.phone_number", "security.users.first_name",
                "security.users.last_name", "hospital.staff.name");
    }

    @Test
    @DisplayName("an account saved through the repository is indexed in its transaction; its tokens go when it goes")
    void theWritePath() {
        UUID id = fixture.user("Awa", "Kaboré", "+226 70 30 10 01", "Awa.UPG1@Example.org");

        Map<String, Object> columns = fixture.columns(id);
        assertThat(columns).containsEntry("search_index_key_id", "legacy")
            .containsEntry("email_bidx", BlindIndex.of(Label.USER_EMAIL, "awa.upg1@example.org"))
            .containsEntry("phone_e164_bidx", BlindIndex.of(Label.USER_PHONE_E164, "70301001"));
        assertThat(fixture.tokens(id)).isEqualTo(UserIndexFixture.expectedTokens("legacy", "awa", "kabore"));

        jdbc.update("DELETE FROM \"security\".users WHERE id = ?", id);
        assertThat(fixture.tokens(id)).isEmpty();
    }

    @Test
    @DisplayName("an entry has one holder: the table refuses a second, and a second account on the same value is saved unindexed")
    void theEntriesAreUnique() {
        UUID first = fixture.user("Awa", "Kaboré", "+22670302001", "awa.upg2@example.org");

        // Saved after the key is set, both saves succeed: the second gives the entry up.
        UUID sameMail = fixture.user("Mariam", "Sawadogo", null, "AWA.upg2@example.org");
        UUID samePhone = fixture.user("Issa", "Ouédraogo", "0022670302001", "issa.upg2@example.org");
        for (UUID twin : new UUID[] {sameMail, samePhone}) {
            assertThat(fixture.columns(twin).values()).containsOnlyNulls();
            change(twin, user -> user.setPasswordHash("another-hash"));
            assertThat(fixture.stored(twin, "password_hash")).isEqualTo("another-hash");
            assertThat(fixture.columns(twin).values()).containsOnlyNulls();
            assertThat(fixture.tokens(twin)).isEmpty();
        }
        // The table itself holds the rule, whoever writes.
        Object entry = fixture.columns(first).get("email_bidx");
        assertThatThrownBy(() -> jdbc.update("UPDATE \"security\".users SET email_bidx = ? WHERE id = ?", entry, sameMail))
            .isInstanceOf(DataIntegrityViolationException.class);
        // Accounts with neither are as many as one likes.
        fixture.user("Issa", "Ouédraogo", null, null);
        fixture.user("Ali", "Traoré", null, null);
    }

    @ParameterizedTest
    @EnumSource(State.class)
    @DisplayName("the lookups of password reset, activation and uniqueness answer the same in every state")
    void theLookups(State state) {
        fixture.enter(state);
        String tag = UUID.randomUUID().toString().substring(0, 8);
        UUID awa = fixture.user("awa." + tag, "Awa", "Kaboré", "+22670303001", "awa." + tag + "@example.org");
        UUID mariam = fixture.user("Mariam", "Ki-Zerbo", "+22670303002", "mariam." + tag + "@example.org");

        assertThat(users.findByEmail("AWA." + tag + "@example.org")).map(User::getId).contains(awa);
        assertThat(users.findByPhoneNumber("+22670303001")).map(User::getId).contains(awa);
        assertThat(users.findActiveByEmailOrPhone("awa." + tag + "@example.org")).map(User::getId).contains(awa);
        assertThat(users.findActiveByEmailOrPhone("+22670303002")).map(User::getId).contains(mariam);
        assertThat(users.findFirstByUsernameIgnoreCaseOrEmailIgnoreCaseOrPhoneNumber("AWA." + tag, "AWA." + tag,
            "AWA." + tag)).map(User::getId).contains(awa);
        assertThat(users.findFirstByUsernameIgnoreCaseOrEmailIgnoreCaseOrPhoneNumber("nobody-" + tag, null, null))
            .isEmpty();
        assertThat(users.existsByEmail("awa." + tag + "@example.org")).isTrue();
        assertThat(users.existsByPhoneNumber("+22670303001")).isTrue();
        assertThat(users.existsEmailOnOtherAccount("Awa." + tag + "@example.org", mariam)).isTrue();
        assertThat(users.existsEmailOnOtherAccount("awa." + tag + "@example.org", awa)).isFalse();
        assertThat(users.existsByPhoneNumberInAndIdNot(Set.of("+22670303001", "70303001"), mariam)).isTrue();
        assertThat(users.existsByPhoneNumberInAndIdNot(Set.of("+22670303001", "70303001"), awa)).isFalse();
        assertThat(users.findByEmailInIgnoreCase(List.of("awa." + tag + "@example.org"))).extracting(User::getId)
            .containsExactly(awa);
        if (state != State.NO_KEY) {
            assertThat(users.findByPhoneNumber("00226 70 30 30 01")).map(User::getId).contains(awa);
        }
        // A national number names no country: never the account of the same digits elsewhere.
        assertThat(users.findByPhoneNumber("70303001")).isEmpty();
        assertThat(users.existsByPhoneNumberInAndIdNot(Set.of("+22370303001", "22370303001", "70303001"), mariam))
            .isFalse();
        // The queries that reach an account through a join: they run, and find nothing here.
        assertThat(staff.findByUserEmail("awa." + tag + "@example.org")).isEmpty();
        assertThat(staff.findByUserPhoneNumber("+22670303001")).isEmpty();
        assertThat(staff.findActiveByHospitalAndRoleAndIdentifier(UUID.randomUUID(), null, "awa kaboré")).isEmpty();
        assertThat(appointments.findByStaffEmail("awa." + tag + "@example.org")).isEmpty();
        assertThat(appointments.findByStaffEmailAndHospitalId("awa." + tag + "@example.org", UUID.randomUUID()))
            .isEmpty();
        assertThat(chatMessages.findByRecipientEmail("awa." + tag + "@example.org")).isEmpty();
        assertThat(chatMessages.findBySenderEmail("awa." + tag + "@example.org")).isEmpty();
        assertThat(assignments.findAll(UserRoleHospitalAssignmentSpecification.matchesSearch("awa kab"))).isEmpty();

        if (state == State.ENCRYPTED) {
            for (String column : new String[] {"first_name", "last_name", "phone_number", "email"}) {
                assertThat(fixture.stored(awa, column)).as(column).startsWith("gcm");
            }
        } else {
            assertThat(fixture.stored(awa, "email")).isEqualTo("awa." + tag + "@example.org");
        }
    }

    @ParameterizedTest
    @EnumSource(State.class)
    @DisplayName("the directory search runs and finds by name, e-mail address, phone number and username in every state")
    void theDirectorySearch(State state) {
        fixture.enter(state);
        String tag = UUID.randomUUID().toString().substring(0, 8);
        UUID awa = fixture.user("awa." + tag, "Awa", "Kaboré", "+22670304001", "awa." + tag + "@example.org");
        UUID mariam = fixture.user("Mariam", "Ki-Zerbo", "+22670304002", "mariam." + tag + "@example.org");

        assertThat(search("zerb", null)).containsExactly(mariam);
        assertThat(search("awa." + tag + "@example.org", null)).containsExactly(awa);
        assertThat(search(null, "awa." + tag + "@example.org")).containsExactly(awa);
        assertThat(search("+22670304001", null)).containsExactly(awa);
        assertThat(search("wa." + tag, null)).containsExactly(awa);
        if (state == State.NO_KEY) {
            assertThat(search("abor", null)).as("as today: any fragment").contains(awa);
            assertThat(search(null, tag + "@exam")).containsExactlyInAnyOrder(awa, mariam);
        } else {
            assertThat(search("kabore awa", null)).containsExactly(awa);
            assertThat(search("70 30 40 01", null)).containsExactly(awa);
            assertThat(search(null, tag + "@exam")).as("stated loss: a fragment of the address").isEmpty();
        }
    }

    @Test
    @DisplayName("two people editing one account at once: the tokens and the name entry are those of the name the row ends with")
    void twoWritersAtOnce() throws Exception {
        UUID id = fixture.user("Awa", "Kaboré", "+22670305001", "awa.upg5@example.org");
        CyclicBarrier bothHaveRead = new CyclicBarrier(2);
        TransactionTemplate tx = new TransactionTemplate(transactionManager);

        // Each reads the account before either writes; one changes the first name, the other the last.
        CompletableFuture<Void> first = CompletableFuture.runAsync(() -> tx.executeWithoutResult(status -> {
            User user = users.findById(id).orElseThrow();
            await(bothHaveRead);
            user.setFirstName("Aminata");
        }));
        CompletableFuture<Void> second = CompletableFuture.runAsync(() -> tx.executeWithoutResult(status -> {
            User user = users.findById(id).orElseThrow();
            await(bothHaveRead);
            user.setLastName("Sawadogo");
        }));
        CompletableFuture.allOf(first, second).get(30, TimeUnit.SECONDS);

        String firstName = fixture.stored(id, "first_name");
        String lastName = fixture.stored(id, "last_name");
        assertThat(firstName + " " + lastName).as("the later commit's whole row, as before this change")
            .isIn("Aminata Kaboré", "Awa Sawadogo");
        assertThat(fixture.tokens(id)).isEqualTo(UserIndexFixture.expectedTokens("legacy", firstName, lastName));
        assertThat(fixture.columns(id)).containsEntry("name_bidx", UserSearchIndex.nameEntry(firstName, lastName));
        IdentifierIndexUsage usage = scanner.scan().identifierIndexes().stream()
            .filter(table -> table.table().equals("security.users")).findFirst().orElseThrow();
        assertThat(usage.outOfDate()).isZero();
    }

    private static void await(CyclicBarrier barrier) {
        try {
            barrier.await(20, TimeUnit.SECONDS);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    @Test
    @DisplayName("the rebuild run indexes the accounts written before the key, repairs a changed row, and reports conflicts")
    void theRebuildRun() {
        fixture.enter(State.NO_KEY);
        UUID awa = fixture.user("Awa", "Kaboré", "+22670306001", "awa.upg6@example.org");
        fixture.user("Mariam", "Sawadogo", null, "dup.upg6@example.org");
        fixture.user("Issa", "Ouédraogo", null, "DUP.upg6@example.org");
        fixture.enter(State.INDEXED);

        IdentifierIndexReport report = rebuild().run(100_000, null);

        assertThat(report.conflicts()).isEqualTo(1);
        assertThat(report.outcome()).isEqualTo(IdentifierIndexReport.Outcome.INCOMPLETE);
        assertThat(report.failed() + report.unreadable()).isZero();
        assertThat(fixture.columns(awa)).containsEntry("search_index_key_id", "legacy")
            .containsEntry("email_bidx", BlindIndex.of(Label.USER_EMAIL, "awa.upg6@example.org"));
        assertThat(fixture.tokens(awa)).isEqualTo(UserIndexFixture.expectedTokens("legacy", "awa", "kabore"));
        assertThat(users.findByEmail("AWA.upg6@example.org")).map(User::getId).contains(awa);

        // The account the run left as a conflict is still written like any other.
        UUID twin = fixture.userIds().stream()
            .filter(id -> fixture.columns(id).get("search_index_key_id") == null).findFirst().orElseThrow();
        change(twin, user -> user.setLastLoginAt(java.time.LocalDateTime.of(2026, 12, 8, 9, 0)));
        change(twin, user -> user.setPasswordHash("another-hash"));
        assertThat(fixture.stored(twin, "password_hash")).isEqualTo("another-hash");
        assertThat(fixture.columns(twin).values()).containsOnlyNulls();

        jdbc.update("UPDATE \"security\".users SET last_name = 'Sawadogo' WHERE id = ?", awa);
        IdentifierIndexReport repaired = rebuild().run(100_000, null);
        assertThat(repaired.indexed()).isEqualTo(1);
        assertThat(fixture.tokens(awa)).isEqualTo(UserIndexFixture.expectedTokens("legacy", "awa", "sawadogo"));
    }

    @Test
    @DisplayName("a later change of an encrypted account is indexed from the row it wrote")
    void anEncryptedAccountChanges() {
        fixture.enter(State.ENCRYPTED);
        UUID id = fixture.user("Awa", "Kaboré", "+22670307001", "awa.upg7@example.org");

        change(id, user -> {
            user.setLastName("Ki-Zerbo");
            user.setEmail("awa.autre.upg7@example.org");
        });

        assertThat(fixture.stored(id, "last_name")).startsWith("gcm");
        assertThat(fixture.tokens(id)).isEqualTo(UserIndexFixture.expectedTokens("legacy", "awa", "ki zerbo"));
        assertThat(users.findByEmail("awa.autre.upg7@example.org")).map(User::getId).contains(id);
        assertThat(users.findByEmail("awa.upg7@example.org")).isEmpty();
        assertThat(search("zerbo awa", null)).containsExactly(id);
    }
}

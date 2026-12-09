package com.example.hms.security.rotation;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.example.hms.model.User;
import com.example.hms.repository.UserRepository;
import com.example.hms.security.BlindIndex;
import com.example.hms.testsupport.RandomIds;
import com.example.hms.security.BlindIndex.Label;
import com.example.hms.security.BlindIndexKeyHolder;
import com.example.hms.security.EncryptionKeyHolder;
import com.example.hms.security.index.IndexTestKeys;
import com.example.hms.security.index.UserIndexFixture;
import com.example.hms.security.index.UserIndexFixture.State;
import com.example.hms.security.index.UserSearchIndex;
import com.example.hms.service.AuditEventLogService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * The rebuild run over the accounts ({@code security.users}), on the tables the entities build: accounts
 * written before an index key existed, accounts whose entries no longer match their values, accounts
 * indexed under a key that was rotated away, and accounts that cannot be indexed because another one
 * already holds their e-mail address or phone number.
 */
@DataJpaTest
@ActiveProfiles("test")
@Import(EncryptionKeyHolder.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DisplayName("Identifier index rebuild over the accounts: complete, verified row by row, honest about conflicts")
class UserIndexRebuildTest {

    private static final String USERS = "security.users";
    private static final String DAMAGED = "gcm1:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";

    @Autowired private UserRepository users;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactionManager;

    private UserIndexFixture fixture;
    private AuditEventLogService audit;
    private ListAppender<ILoggingEvent> logs;
    private Logger logger;

    @BeforeEach
    void setUp() {
        fixture = new UserIndexFixture(users, jdbc);
        fixture.enter(State.NO_KEY);
        audit = mock(AuditEventLogService.class);
        logger = (Logger) LoggerFactory.getLogger(IdentifierIndexRebuildService.class);
        logs = new ListAppender<>();
        logs.start();
        logger.addAppender(logs);
        // Rows another class committed to this database are not this test's to count.
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM \"security\".users", Long.class))
            .as("the accounts table starts empty").isZero();
    }

    @AfterEach
    void tearDown() {
        logger.detachAppender(logs);
        fixture.cleanUp();
    }

    private IdentifierIndexRebuildService service() {
        return new IdentifierIndexRebuildService(jdbc, transactionManager, new KeyRings(null), audit, 0, false)
            .limitedTo(USERS);
    }

    private IdentifierIndexUsage usage() {
        return new IdentifierIndexUsageScanner(jdbc, new KeyRings(null)).scan(BlindIndex.activeKeyId()).tables()
            .stream().filter(table -> table.table().equals(USERS)).findFirst().orElseThrow();
    }

    @Test
    @DisplayName("an existing table is brought to 100 % indexed, and a second run changes nothing")
    void backfillIsCompleteAndIdempotent() {
        UUID awa = fixture.user("Awa", "Kaboré", "+22670201001", "Awa.RB1@example.org");
        UUID issa = fixture.user("Issa", "Ki-Zerbo", "70 20 10 02", null);
        UUID bare = fixture.user(null, null, null, null);
        assertThat(fixture.columns(awa).values()).containsOnlyNulls();
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.single());

        IdentifierIndexReport report = service().run(1_000, null);

        assertThat(report.outcome()).as(report.toString()).isEqualTo(IdentifierIndexReport.Outcome.COMPLETE);
        assertThat(report.examined()).isEqualTo(3);
        assertThat(report.indexed()).isEqualTo(3);
        assertThat(report.changedMeanwhile() + report.unreadable() + report.failed() + report.conflicts()).isZero();
        assertThat(report.tables()).extracting(IdentifierIndexReport.TableResult::table).containsExactly(USERS);
        // Exactly what a save would have written.
        UserSearchIndex.Entries expected = UserSearchIndex.of("Awa", "Kaboré", "+22670201001", "awa.rb1@example.org");
        assertThat(fixture.columns(awa)).containsEntry("search_index_key_id", "legacy")
            .containsEntry("email_bidx", expected.emailBidx())
            .containsEntry("phone_e164_bidx", expected.phoneE164Bidx())
            .containsEntry("name_bidx", expected.nameBidx());
        assertThat(fixture.tokens(awa)).isEqualTo(UserIndexFixture.expectedTokens("legacy", "awa", "kabore"));
        assertThat(fixture.columns(issa)).containsEntry("email_bidx", null)
            .containsEntry("phone_e164_bidx", BlindIndex.of(Label.USER_PHONE_E164, "+22670201002"));
        assertThat(fixture.columns(bare)).as("an account with nothing to index is indexed all the same")
            .containsEntry("search_index_key_id", "legacy").containsEntry("name_bidx", null);
        assertThat(fixture.tokens(bare)).isEmpty();
        assertThat(fixture.stored(awa, "email")).as("the values are not touched").isEqualTo("Awa.RB1@example.org");

        IdentifierIndexUsage usage = usage();
        assertThat(usage.rows()).isEqualTo(3);
        assertThat(usage.onActiveKey()).isEqualTo(3);
        assertThat(usage.isCurrent()).isTrue();
        assertThat(usage.columns()).extracting(IdentifierIndexUsage.ColumnUsage::column,
            IdentifierIndexUsage.ColumnUsage::values, IdentifierIndexUsage.ColumnUsage::indexed).containsExactly(
                org.assertj.core.groups.Tuple.tuple("email", 1L, 1L),
                org.assertj.core.groups.Tuple.tuple("phone_number", 2L, 2L));

        Map<String, Object> afterFirst = fixture.columns(awa);
        Set<String> tokensAfterFirst = fixture.tokens(awa);
        IdentifierIndexReport again = service().run(1_000, null);
        assertThat(again.outcome()).isEqualTo(IdentifierIndexReport.Outcome.COMPLETE);
        assertThat(again.examined()).isZero();
        assertThat(again.tables()).isEmpty();
        assertThat(fixture.columns(awa)).isEqualTo(afterFirst);
        assertThat(fixture.tokens(awa)).isEqualTo(tokensAfterFirst);
        verify(audit, times(1)).logEvent(any());
    }

    @Test
    @DisplayName("every row is verified against its values: an account changed outside the write path is repaired")
    void aRowChangedOutsideTheWritePathIsRepaired() {
        fixture.enter(State.INDEXED);
        UUID renamed = fixture.user("Awa", "Kaboré", "+22670202001", "awa.rb2@example.org");
        UUID moved = fixture.user("Issa", "Sawadogo", "+22670202002", "issa.rb2@example.org");
        UUID untouched = fixture.user("Mariam", "Ouédraogo", "+22670202003", "mariam.rb2@example.org");
        Map<String, Object> untouchedColumns = fixture.columns(untouched);
        // Statements written by hand: the rows keep the active key's id, and entries of values they no longer hold.
        jdbc.update("UPDATE \"security\".users SET first_name = 'Aminata' WHERE id = ?", renamed);
        jdbc.update("UPDATE \"security\".users SET email = 'issa.autre.rb2@example.org', phone_number = '+22676202002'"
            + " WHERE id = ?", moved);
        assertThat(usage().outOfDate()).isEqualTo(2);
        assertThat(usage().isCurrent()).isFalse();
        assertThat(users.findByEmail("issa.autre.rb2@example.org")).as("not found until the run repairs it").isEmpty();

        IdentifierIndexReport report = service().run(1_000, null);

        assertThat(report.outcome()).isEqualTo(IdentifierIndexReport.Outcome.COMPLETE);
        assertThat(report.examined()).isEqualTo(2);
        assertThat(report.indexed()).isEqualTo(2);
        assertThat(fixture.tokens(renamed)).isEqualTo(UserIndexFixture.expectedTokens("legacy", "aminata", "kabore"));
        assertThat(fixture.columns(renamed)).containsEntry("name_bidx", BlindIndex.of(Label.USER_NAME, "aminata kabore"));
        assertThat(users.findByEmail("issa.autre.rb2@example.org")).map(User::getId).contains(moved);
        assertThat(users.findByPhoneNumber("+226 76 20 20 02")).map(User::getId).contains(moved);
        assertThat(users.findByEmail("issa.rb2@example.org")).as("the old address names nobody now").isEmpty();
        assertThat(fixture.columns(untouched)).isEqualTo(untouchedColumns);
        assertThat(usage().outOfDate()).isZero();
        assertThat(service().run(1_000, null).examined()).as("and nothing is left to do").isZero();
    }

    @Test
    @DisplayName("two accounts on one address or one number: one stays unindexed, counted as a conflict, and still found")
    void conflictsAreCountedAndLeftAlone() {
        UUID mailA = fixture.user("Awa", "Kaboré", "+22670203001", "dup.rb3@example.org");
        UUID mailB = fixture.user("Mariam", "Sawadogo", "+22670203002", "DUP.rb3@example.org");
        UUID phoneA = fixture.user("Issa", "Ouédraogo", "+22670203003", "issa.rb3@example.org");
        UUID phoneB = fixture.user("Ali", "Traoré", "0022670203003", "ali.rb3@example.org");
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.single());

        IdentifierIndexReport report = service().run(1_000, null);

        assertThat(report.outcome()).as("conflicts are for a person to resolve")
            .isEqualTo(IdentifierIndexReport.Outcome.INCOMPLETE);
        assertThat(report.examined()).isEqualTo(4);
        assertThat(report.indexed()).isEqualTo(2);
        assertThat(report.conflicts()).isEqualTo(2);
        assertThat(report.failed()).isZero();
        assertThat(report.moreRemaining()).isFalse();
        // Whichever of each pair the run met first is indexed; the other keeps no partial entry and no token.
        List<UUID> left = fixture.userIds().stream()
            .filter(id -> fixture.columns(id).get("search_index_key_id") == null).toList();
        assertThat(left).hasSize(2);
        assertThat(left).containsAnyOf(mailA, mailB).containsAnyOf(phoneA, phoneB);
        for (UUID id : left) {
            assertThat(fixture.columns(id).values()).containsOnlyNulls();
            assertThat(fixture.tokens(id)).isEmpty();
        }
        // Each is still found: the indexed one through its entry, the other on its column.
        assertThat(users.findByEmail("issa.rb3@example.org")).map(User::getId).contains(phoneA);
        assertThat(users.findByEmail("ali.rb3@example.org")).map(User::getId).contains(phoneB);
        assertThat(usage().notIndexed()).isEqualTo(2);

        IdentifierIndexReport again = service().run(1_000, null);
        assertThat(again.outcome()).isEqualTo(IdentifierIndexReport.Outcome.INCOMPLETE);
        assertThat(again.conflicts()).isEqualTo(2);
        assertThat(again.indexed()).isZero();

        // An account left unindexed is still written like any other: signing in, a new password.
        for (UUID id : left) {
            new org.springframework.transaction.support.TransactionTemplate(transactionManager)
                .executeWithoutResult(status -> {
                    User twin = users.findById(id).orElseThrow();
                    twin.setPasswordHash("another-hash");
                    twin.setLastLoginAt(java.time.LocalDateTime.of(2026, 12, 8, 9, 0));
                });
            assertThat(fixture.stored(id, "password_hash")).isEqualTo("another-hash");
            assertThat(fixture.columns(id).values()).as("still unindexed, with no partial entry").containsOnlyNulls();
            assertThat(fixture.tokens(id)).isEmpty();
        }

        // Resolved by hand, on the accounts left unindexed: the run then indexes them.
        for (UUID id : left) {
            jdbc.update("UPDATE \"security\".users SET email = ?, phone_number = ? WHERE id = ?",
                "resolved." + id + "@example.org", id.equals(mailA) || id.equals(mailB) ? "+22670203008" : "+22670203009",
                id);
        }
        IdentifierIndexReport resolved = service().run(1_000, null);
        assertThat(resolved.outcome()).isEqualTo(IdentifierIndexReport.Outcome.COMPLETE);
        assertThat(resolved.conflicts()).isZero();
        assertThat(resolved.indexed()).isEqualTo(2);
        assertThat(usage().isCurrent()).isTrue();
    }

    @Test
    @DisplayName("stopped on rows that cannot be indexed, with nothing indexed: INCOMPLETE, not a call to run again")
    void stoppedWithNoProgressIsIncomplete() {
        for (int i = 0; i < 3; i++) {
            UUID id = fixture.user("Awa" + i, "Kaboré", null, null);
            jdbc.update("UPDATE \"security\".users SET first_name = ? WHERE id = ?", DAMAGED, id);
        }
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.single());
        EncryptionKeyHolder.setRingForTesting(IndexTestKeys.field());
        IdentifierIndexRebuildService capped = new IdentifierIndexRebuildService(jdbc, transactionManager,
            new KeyRings(null), audit, 0, false, 2).limitedTo(USERS);

        IdentifierIndexReport report = capped.run(1_000, null);

        assertThat(report.outcome()).isEqualTo(IdentifierIndexReport.Outcome.INCOMPLETE);
        assertThat(report.moreRemaining()).isTrue();
        assertThat(report.unreadable()).isEqualTo(2);
        assertThat(report.indexed() + report.changedMeanwhile()).isZero();
    }

    @Test
    @DisplayName("an index-key rotation: lookups and the name search work before, during and after the rebuild")
    void lookupsWorkThroughARotation() {
        fixture.enter(State.INDEXED);
        UUID awa = fixture.user("Awa", "Kaboré", "+22670205001", "awa.rb5@example.org");
        Object underOldKey = fixture.columns(awa).get("email_bidx");

        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.rotated());
        // The new key is active and the row is still on the old one.
        assertThat(users.findByEmail("AWA.rb5@example.org")).map(User::getId).contains(awa);
        assertThat(users.findByPhoneNumber("+226 70 20 50 01")).map(User::getId).contains(awa);
        assertThat(searchByName("kabo")).contains(awa);
        assertThat(usage().onAnotherKey()).isEqualTo(1);
        // An account written now is on the new key, and found as well.
        UUID issa = fixture.user("Issa", "Kaboré", "+22670205002", "issa.rb5@example.org");
        assertThat(searchByName("kabore")).contains(awa, issa);

        IdentifierIndexReport report = service().run(1_000, null);

        assertThat(report.outcome()).isEqualTo(IdentifierIndexReport.Outcome.COMPLETE);
        assertThat(report.activeKeyId()).isEqualTo("k2");
        assertThat(report.indexed()).isEqualTo(1);
        assertThat(fixture.columns(awa)).containsEntry("search_index_key_id", "k2");
        assertThat(fixture.columns(awa).get("email_bidx")).isNotEqualTo(underOldKey);
        assertThat(fixture.tokens(awa)).allMatch(token -> token.endsWith(":k2"));
        assertThat(users.findByEmail("awa.rb5@example.org")).map(User::getId).contains(awa);
        assertThat(searchByName("awa kabo")).containsExactly(awa);
        IdentifierIndexUsage usage = usage();
        assertThat(usage.onAnotherKey() + usage.tokensOnAnotherKey()).as("the old key can be retired").isZero();
    }

    @Test
    @DisplayName("encrypted accounts are indexed from their decrypted values, and the run prints none of them")
    void encryptedRowsAreIndexedAndNothingIsPrinted() {
        fixture.enter(State.ENCRYPTED);
        UUID awa = fixture.user("Awa", "Kaboré", "+22670206001", "awa.rb6@example.org");
        Map<String, Object> written = fixture.columns(awa);
        Set<String> tokens = fixture.tokens(awa);
        // As after a restore of the values without their index.
        jdbc.update("UPDATE \"security\".users SET email_bidx = NULL, phone_e164_bidx = NULL, name_bidx = NULL,"
            + " search_index_key_id = NULL WHERE id = ?", awa);
        jdbc.update("DELETE FROM \"security\".user_search_tokens WHERE user_id = ?", awa);
        assertThat(fixture.stored(awa, "email")).startsWith("gcm");

        IdentifierIndexReport report = service().run(1_000, UUID.randomUUID());

        assertThat(report.outcome()).isEqualTo(IdentifierIndexReport.Outcome.COMPLETE);
        assertThat(fixture.columns(awa)).isEqualTo(written);
        assertThat(fixture.tokens(awa)).isEqualTo(tokens);
        assertThat(fixture.stored(awa, "email")).as("the run writes no value").startsWith("gcm");
        String printed = logs.list.stream().map(ILoggingEvent::getFormattedMessage).reduce("", String::concat)
            + report;
        assertThat(printed).doesNotContain("Awa", "Kabor", "awa.rb6", awa.toString(),
            String.valueOf(written.get("email_bidx")));
        assertThat(RandomIds.withoutRandomIds(printed)).doesNotContain("70206001");
    }

    private List<UUID> searchByName(String name) {
        return users.searchUsers(name, null, null, null, true, false, false, false, UserRepository.DIRECTORY_UNSCOPED,
            PageRequest.of(0, 50)).getContent().stream().map(User::getId).toList();
    }
}

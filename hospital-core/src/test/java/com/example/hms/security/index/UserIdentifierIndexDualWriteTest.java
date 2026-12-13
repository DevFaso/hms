package com.example.hms.security.index;

import com.example.hms.model.User;
import com.example.hms.repository.UserRepository;
import com.example.hms.security.BlindIndex;
import com.example.hms.security.BlindIndex.Label;
import com.example.hms.security.EncryptionKeyHolder;
import com.example.hms.security.index.UserIndexFixture.State;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The write path, with real commits: an account saved through the repository carries its index entries
 * and its name search tokens when an index key is configured, and nothing at all when none is.
 */
@DataJpaTest
@ActiveProfiles("test")
@Import(EncryptionKeyHolder.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DisplayName("Account identifier indexes are written with the account, in its transaction")
class UserIdentifierIndexDualWriteTest {

    @Autowired private UserRepository users;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactionManager;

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

    /** Loads the account, changes it and commits, as a service method does. */
    private void change(UUID id, Consumer<User> edit) {
        new TransactionTemplate(transactionManager).executeWithoutResult(
            status -> edit.accept(users.findById(id).orElseThrow()));
    }

    @Test
    @DisplayName("with no index key, creating and updating an account writes no entry and no token, and the values as typed")
    void nothingWithoutAKey() {
        fixture.enter(State.NO_KEY);

        UUID id = fixture.user("Awa", "Kaboré", "+22670001002", "awa.udw1@example.org");
        change(id, user -> user.setLastName("Sawadogo"));

        assertThat(fixture.columns(id).values()).containsOnlyNulls();
        assertThat(fixture.tokens(id)).isEmpty();
        assertThat(fixture.stored(id, "last_name")).isEqualTo("Sawadogo");
        assertThat(fixture.stored(id, "email")).isEqualTo("awa.udw1@example.org");
        assertThat(fixture.stored(id, "phone_number")).isEqualTo("+22670001002");
    }

    @Test
    @DisplayName("a created account carries every entry and its tokens, under the active key")
    void createdAccountIsIndexed() {
        UUID id = fixture.user("Awa", "Kaboré", "+226 70 00 10 03", "Awa.UDW2@Example.org");

        Map<String, Object> columns = fixture.columns(id);
        assertThat(columns).containsEntry("search_index_key_id", "legacy");
        assertThat(columns).containsEntry("email_bidx", BlindIndex.of(Label.USER_EMAIL, "awa.udw2@example.org"));
        assertThat(columns).containsEntry("phone_e164_bidx", BlindIndex.of(Label.USER_PHONE_E164, "22670001003"));
        assertThat(columns).containsEntry("name_bidx", BlindIndex.of(Label.USER_NAME, "awa kabore"));
        assertThat(fixture.tokens(id)).isEqualTo(UserIndexFixture.expectedTokens("legacy", "awa", "kabore"))
            .hasSize(2 + 5);
        assertThat(fixture.stored(id, "email")).as("the switch is off: the value is stored as typed")
            .isEqualTo("Awa.UDW2@Example.org");
    }

    @Test
    @DisplayName("an account's tokens are not a patient's: the same name indexed as both gives unrelated tokens")
    void accountTokensAreTheirOwn() {
        assertThat(UserSearchIndex.tokens("Awa", "Kaboré"))
            .doesNotContainAnyElementsOf(PatientSearchIndex.tokens("Awa", null, "Kaboré"));
    }

    @Test
    @DisplayName("a changed name replaces the tokens and the name entry; a changed phone or e-mail, its entry")
    void updatesFollowTheValues() {
        UUID id = fixture.user("Awa", "Kaboré", "+22670001004", "awa.udw3@example.org");

        change(id, user -> {
            user.setLastName("Ki-Zerbo");
            user.setPhoneNumber("+22676111214");
            user.setEmail("awa.autre.udw3@example.org");
        });

        Map<String, Object> columns = fixture.columns(id);
        assertThat(columns).containsEntry("name_bidx", UserSearchIndex.nameEntry("Awa", "Ki-Zerbo"));
        assertThat(columns).containsEntry("phone_e164_bidx", BlindIndex.of(Label.USER_PHONE_E164, "76111214"));
        assertThat(columns).containsEntry("email_bidx", BlindIndex.of(Label.USER_EMAIL, "awa.autre.udw3@example.org"));
        assertThat(fixture.tokens(id)).isEqualTo(UserIndexFixture.expectedTokens("legacy", "awa", "ki zerbo"));
    }

    @Test
    @DisplayName("an account that loses its phone number and its e-mail address loses their entries")
    void clearedValuesClearTheirEntries() {
        UUID id = fixture.user("Awa", "Kaboré", "+22670001005", "awa.udw4@example.org");

        change(id, user -> {
            user.setPhoneNumber(null);
            user.setEmail(null);
        });

        assertThat(fixture.columns(id)).containsEntry("email_bidx", null).containsEntry("phone_e164_bidx", null)
            .containsEntry("search_index_key_id", "legacy");
    }

    @Test
    @DisplayName("an update that changes no name does not rewrite the tokens")
    void tokensAreRewrittenOnlyWhenANameChanges() {
        UUID id = fixture.user("Awa", "Kaboré", "+22670001006", "awa.udw5@example.org");
        Set<String> written = fixture.tokens(id);
        // A marker: were the tokens rewritten, this row would be gone and the removed one back.
        jdbc.update("UPDATE \"security\".user_search_tokens SET key_id = 'marker' WHERE user_id = ? AND kind = 0", id);

        change(id, user -> user.setProfileImageUrl("https://example.org/a.png"));

        assertThat(fixture.tokens(id)).isNotEqualTo(written).anyMatch(token -> token.endsWith(":marker"));
    }

    @Test
    @DisplayName("the tokens and the name entry are made from the name the row holds at commit, not from the entity")
    void tokensFollowTheRowNotTheEntity() {
        UUID id = fixture.user("Awa", "Kaboré", "+22670001007", "awa.udw6@example.org");

        // The entity says Sawadogo; before the commit the row is given another name by a statement the
        // entity knows nothing of (what a second writer's update amounts to once this one holds the row).
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            User user = users.findById(id).orElseThrow();
            user.setLastName("Sawadogo");
            users.saveAndFlush(user);
            jdbc.update("UPDATE \"security\".users SET first_name = 'Mariam' WHERE id = ?", id);
        });

        assertThat(fixture.stored(id, "first_name")).isEqualTo("Mariam");
        assertThat(fixture.tokens(id)).as("the tokens of the name the row holds")
            .isEqualTo(UserIndexFixture.expectedTokens("legacy", "mariam", "sawadogo"));
        assertThat(fixture.columns(id)).as("and the entry that stands for them")
            .containsEntry("name_bidx", BlindIndex.of(Label.USER_NAME, "Mariam Sawadogo"));
    }

    @Test
    @DisplayName("a rolled-back change leaves the tokens as they were")
    void aRollbackKeepsTheTokens() {
        UUID id = fixture.user("Awa", "Kaboré", "+22670001008", "awa.udw7@example.org");
        Set<String> written = fixture.tokens(id);

        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            User user = users.findById(id).orElseThrow();
            user.setLastName("Sawadogo");
            users.saveAndFlush(user);
            status.setRollbackOnly();
        });

        assertThat(fixture.tokens(id)).isEqualTo(written);
        assertThat(fixture.stored(id, "last_name")).isEqualTo("Kaboré");
    }

    @Test
    @DisplayName("an entry has one holder: a second account on the same address or number is written unindexed, and stays writable")
    void anEntryAnotherAccountHoldsIsGivenUp() {
        UUID first = fixture.user("Awa", "Kaboré", "+22670001009", "awa.udw8@example.org");

        UUID sameMail = fixture.user("Mariam", "Sawadogo", "+22670001019", "AWA.UDW8@example.org");
        UUID samePhone = fixture.user("Issa", "Ouédraogo", "0022670001009", "issa.udw8@example.org");

        assertThat(fixture.columns(first)).containsEntry("search_index_key_id", "legacy");
        for (UUID twin : new UUID[] {sameMail, samePhone}) {
            assertThat(fixture.columns(twin).values()).as("unindexed, with no partial entry").containsOnlyNulls();
            assertThat(fixture.tokens(twin)).isEmpty();
            // Any later save goes through, and the account stays as it is.
            change(twin, user -> user.setPasswordHash("another-hash"));
            change(twin, user -> user.setLastName("Zongo"));
            assertThat(fixture.stored(twin, "password_hash")).isEqualTo("another-hash");
            assertThat(fixture.columns(twin).values()).containsOnlyNulls();
            assertThat(fixture.tokens(twin)).isEmpty();
        }
        // Found as a row was before the index: on its column.
        assertThat(users.findByEmail("issa.udw8@example.org")).map(User::getId).contains(samePhone);
        assertThat(users.findByPhoneNumber("+22670001019")).map(User::getId).contains(sameMail);

        // The holder gives the address up: the other account takes the entry at its next save.
        change(first, user -> user.setEmail("awa.autre.udw8@example.org"));
        change(sameMail, user -> user.setPasswordHash("a-third-hash"));
        assertThat(fixture.columns(sameMail)).containsEntry("search_index_key_id", "legacy")
            .containsEntry("email_bidx", BlindIndex.of(Label.USER_EMAIL, "awa.udw8@example.org"));
        assertThat(fixture.tokens(sameMail)).isEqualTo(UserIndexFixture.expectedTokens("legacy", "mariam", "zongo"));
    }

    @Test
    @DisplayName("an indexed account that moves onto another account's number loses its entries and its tokens together")
    void anAccountThatStopsBeingIndexedLosesItsTokens() {
        fixture.user("Awa", "Kaboré", "+22670001021", "awa.udw10@example.org");
        UUID mariam = fixture.user("Mariam", "Sawadogo", "+22670001022", "mariam.udw10@example.org");
        assertThat(fixture.tokens(mariam)).isNotEmpty();

        change(mariam, user -> user.setPhoneNumber("0022670001021"));

        assertThat(fixture.columns(mariam).values()).containsOnlyNulls();
        assertThat(fixture.tokens(mariam)).as("no token outlives the entries").isEmpty();
    }

    @Test
    @DisplayName("with the switch on, a write that would leave an account unindexed is refused, and the row stays as it was")
    void aConflictIsRefusedOnceIdentifiersAreEncrypted() {
        fixture.user("Awa", "Kaboré", "+22670001023", "awa.udw11@example.org");
        // Saved while identifiers are readable: unindexed, found on its columns.
        UUID twin = fixture.user("Mariam", "Sawadogo", "+22670001024", "AWA.UDW11@example.org");
        fixture.enter(State.ENCRYPTED);

        assertThatThrownBy(() -> change(twin, user -> user.setPasswordHash("another-hash")))
            .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> fixture.user("Issa", "Ouédraogo", "0022670001023", "issa.udw11@example.org"))
            .isInstanceOf(DataIntegrityViolationException.class);

        assertThat(fixture.stored(twin, "email")).as("not written encrypted and unfindable")
            .isEqualTo("AWA.UDW11@example.org");
        assertThat(fixture.stored(twin, "password_hash")).isEqualTo("hashed-password");
        assertThat(fixture.stored(twin, "phone_number")).isEqualTo("+22670001024");
        assertThat(users.existsByEmail("issa.udw11@example.org")).isFalse();
    }

    @Test
    @DisplayName("with the switch on, the identifiers are stored encrypted, read back as typed, and indexed the same")
    void encryptedWhenTheSwitchIsOn() {
        fixture.enter(State.ENCRYPTED);

        UUID id = fixture.user("Awa", "Kaboré", "+22670001010", "awa.udw9@example.org");

        for (String column : new String[] {"first_name", "last_name", "phone_number", "email"}) {
            assertThat(fixture.stored(id, column)).as(column).startsWith("gcm");
        }
        User read = users.findById(id).orElseThrow();
        assertThat(read.getFirstName()).isEqualTo("Awa");
        assertThat(read.getLastName()).isEqualTo("Kaboré");
        assertThat(read.getPhoneNumber()).isEqualTo("+22670001010");
        assertThat(read.getEmail()).isEqualTo("awa.udw9@example.org");
        assertThat(fixture.columns(id))
            .containsEntry("email_bidx", BlindIndex.of(Label.USER_EMAIL, "awa.udw9@example.org"))
            .containsEntry("phone_e164_bidx", BlindIndex.of(Label.USER_PHONE_E164, "+22670001010"));
        assertThat(fixture.tokens(id)).isEqualTo(UserIndexFixture.expectedTokens("legacy", "awa", "kabore"));

        // A later change is read from the encrypted row and indexed from what it says.
        change(id, user -> user.setLastName("Sawadogo"));
        assertThat(fixture.tokens(id)).isEqualTo(UserIndexFixture.expectedTokens("legacy", "awa", "sawadogo"));

        // Switched off again: rows of both kinds are read, and the next write stores the value readable.
        fixture.enter(State.INDEXED);
        EncryptionKeyHolder.setRingForTesting(IndexTestKeys.field());
        assertThat(users.findById(id).orElseThrow().getEmail()).isEqualTo("awa.udw9@example.org");
        change(id, user -> user.setLastName("Ouédraogo"));
        assertThat(fixture.stored(id, "last_name")).isEqualTo("Ouédraogo");
    }
}

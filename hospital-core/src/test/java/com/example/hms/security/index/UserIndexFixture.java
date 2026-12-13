package com.example.hms.security.index;

import com.example.hms.model.User;
import com.example.hms.repository.UserRepository;
import com.example.hms.security.BlindIndexKeyHolder;
import com.example.hms.security.EncryptionKeyHolder;
import com.example.hms.security.IdentifierEncryptionSwitch;
import com.example.hms.security.crypto.EncryptionKeyRing;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Made-up accounts for the identifier-index tests, committed for real (the index is written at commit),
 * and removed again by {@link #cleanUp()} so a cached test database is left as it was found. It also
 * puts the keys and the switch in one of the three states an environment can be in, and back.
 */
public final class UserIndexFixture {

    /** The states an environment can be in. */
    public enum State {
        /** No index key, switch off: today's dev and prod. */
        NO_KEY,
        /** An index key, switch off: identifiers readable in the table, looked up through the index. */
        INDEXED,
        /** An index key and the switch on: identifiers encrypted in the table. */
        ENCRYPTED
    }

    private static final AtomicInteger SEQUENCE = new AtomicInteger();

    private final UserRepository users;
    private final JdbcTemplate jdbc;
    private final List<UUID> userIds = new ArrayList<>();
    private final EncryptionKeyRing indexRingBefore = BlindIndexKeyHolder.getRing();
    private final EncryptionKeyRing fieldRingBefore = EncryptionKeyHolder.getRing();
    private final boolean switchBefore = IdentifierEncryptionSwitch.isOn();

    public UserIndexFixture(UserRepository users, JdbcTemplate jdbc) {
        this.users = users;
        this.jdbc = jdbc;
    }

    /** Puts the keys and the switch in {@code state}. */
    public void enter(State state) {
        BlindIndexKeyHolder.setRingForTesting(state == State.NO_KEY ? null : IndexTestKeys.single());
        if (state == State.ENCRYPTED) {
            EncryptionKeyHolder.setRingForTesting(IndexTestKeys.field());
        }
        IdentifierEncryptionSwitch.setForTesting(state == State.ENCRYPTED);
    }

    /** A committed account with these identifiers and a username of its own. */
    public UUID user(String firstName, String lastName, String phone, String email) {
        return user("acct" + SEQUENCE.incrementAndGet() + "-" + UUID.randomUUID().toString().substring(0, 8),
            firstName, lastName, phone, email);
    }

    /** A committed account with this username. */
    public UUID user(String username, String firstName, String lastName, String phone, String email) {
        User user = users.saveAndFlush(User.builder().username(username).passwordHash("hashed-password")
            .email(email).firstName(firstName).lastName(lastName).phoneNumber(phone).isActive(true).build());
        userIds.add(user.getId());
        return user.getId();
    }

    /** Has {@link #cleanUp()} remove an account made elsewhere. */
    public void track(UUID userId) {
        userIds.add(userId);
    }

    /** The account's index columns as the table holds them. */
    public Map<String, Object> columns(UUID id) {
        return jdbc.queryForMap("SELECT email_bidx, phone_e164_bidx, name_bidx, search_index_key_id"
            + " FROM \"security\".users WHERE id = ?", id);
    }

    /** One identifier column of the account exactly as the table holds it. */
    public String stored(UUID id, String column) {
        return jdbc.queryForObject("SELECT " + column + " FROM \"security\".users WHERE id = ?", String.class, id);
    }

    /** The account's tokens as the table holds them, each as {@code kind:token:keyId}. */
    public Set<String> tokens(UUID id) {
        return new TreeSet<>(jdbc.query("SELECT kind, token, key_id FROM \"security\".user_search_tokens"
            + " WHERE user_id = ?", (rs, n) -> rs.getInt(1) + ":" + rs.getString(2) + ":" + rs.getString(3), id));
    }

    /** What {@link #tokens(UUID)} holds for an account with these names, indexed under {@code keyId}. */
    public static Set<String> expectedTokens(String keyId, String firstName, String lastName) {
        Set<String> expected = new TreeSet<>();
        for (PatientSearchIndex.Token token : UserSearchIndex.tokens(firstName, lastName)) {
            expected.add(token.kind() + ":" + token.token() + ":" + keyId);
        }
        return expected;
    }

    public List<UUID> userIds() {
        return List.copyOf(userIds);
    }

    /** Removes the accounts and puts the keys and the switch back. */
    public void cleanUp() {
        for (UUID id : userIds) {
            jdbc.update("DELETE FROM \"security\".user_search_tokens WHERE user_id = ?", id);
            jdbc.update("DELETE FROM \"security\".users WHERE id = ?", id);
        }
        userIds.clear();
        IdentifierEncryptionSwitch.setForTesting(switchBefore);
        BlindIndexKeyHolder.setRingForTesting(indexRingBefore);
        EncryptionKeyHolder.setRingForTesting(fieldRingBefore);
    }
}

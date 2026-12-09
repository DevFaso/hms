package com.example.hms.security.index;

import com.example.hms.model.User;
import com.example.hms.security.BlindIndex;
import com.example.hms.security.EncryptedIdentifierConverter;
import com.example.hms.security.index.PatientSearchIndex.Token;
import com.example.hms.security.index.UserSearchTokenWriter.StoredName;
import org.hibernate.engine.spi.SharedSessionContractImplementor;
import org.hibernate.engine.spi.TransactionCompletionCallbacks.BeforeCompletionCallback;
import org.hibernate.event.spi.PostInsertEvent;
import org.hibernate.event.spi.PostInsertEventListener;
import org.hibernate.event.spi.PostUpdateEvent;
import org.hibernate.event.spi.PostUpdateEventListener;
import org.hibernate.persister.entity.EntityPersister;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Writes an account's name search tokens in the transaction that writes the account.
 *
 * <p>The tokens are rows of another table, so they cannot be set on the entity as the index columns
 * are. When an account is inserted, or updated in a way that changes its tokens (a name, or the index
 * key the row is on), the rewrite is queued to run just before the transaction commits: after the last
 * flush, and inside the transaction, so the account and its tokens are committed or rolled back
 * together.
 *
 * <h2>Made from the row, not from the entity</h2>
 * Accounts are edited by several people at once. The rewrite therefore reads the name <b>the row
 * holds</b> at that moment, on the transaction's own connection: the transaction has just written the
 * row and holds its lock until it commits, so what it reads is what will be committed, and no other
 * transaction can write the row or its tokens in between. The tokens, and the entry of the whole name
 * that stands for them, are made from that name; an entity that went stale in memory cannot leave
 * tokens of a name the row does not hold.
 *
 * <p>With no index key configured, and an account that was never indexed, nothing is queued and nothing
 * is written.
 */
public class UserSearchTokenListener implements PostInsertEventListener, PostUpdateEventListener {

    private static final long serialVersionUID = 1L;

    /** The attributes whose change changes the tokens. */
    private static final Set<String> TOKEN_SOURCES = Set.of("firstName", "lastName", "searchIndexKeyId");

    /** Stateless: reads a stored name as the application does, encrypted or not. */
    private static final EncryptedIdentifierConverter STORED = new EncryptedIdentifierConverter();

    @Override
    public void onPostInsert(PostInsertEvent event) {
        if (event.getEntity() instanceof User user && user.getSearchIndexKeyId() != null) {
            queue(event.getSession(), user.getId());
        }
    }

    @Override
    public void onPostUpdate(PostUpdateEvent event) {
        if (event.getEntity() instanceof User user
                && changesTokens(event.getDirtyProperties(), event.getPersister())) {
            queue(event.getSession(), user.getId());
        }
    }

    @Override
    public boolean requiresPostCommitHandling(EntityPersister persister) {
        return false;
    }

    /** Unknown dirtiness counts as a change: writing the same tokens again is harmless. */
    private static boolean changesTokens(int[] dirty, EntityPersister persister) {
        if (dirty == null) {
            return true;
        }
        String[] names = persister.getPropertyNames();
        for (int index : dirty) {
            if (TOKEN_SOURCES.contains(names[index])) {
                return true;
            }
        }
        return false;
    }

    /** Has the account's tokens made again from its row just before the transaction commits. */
    static void queue(SharedSessionContractImplementor session, UUID userId) {
        BeforeCompletionCallback rewrite = completing -> completing.doWork(connection -> rewrite(connection, userId));
        session.getTransactionCompletionCallbacks().registerCallback(rewrite);
    }

    /** The account as its row stands at commit: its tokens under the key the row names, or none. */
    static void rewrite(Connection connection, UUID userId) throws SQLException {
        StoredName row = UserSearchTokenWriter.storedName(connection, userId);
        if (row == null || row.keyId() == null || !BlindIndex.isConfigured()) {
            // Removed in this transaction, or not indexed: no token (and none can be added).
            UserSearchTokenWriter.replace(connection, userId, null, Set.of());
            return;
        }
        String firstName = STORED.convertToEntityAttribute(row.firstName());
        String lastName = STORED.convertToEntityAttribute(row.lastName());
        String nameEntry = UserSearchIndex.nameEntry(firstName, lastName);
        if (!Objects.equals(nameEntry, row.nameBidx())) {
            UserSearchTokenWriter.setNameEntry(connection, userId, nameEntry);
        }
        Set<Token> tokens = UserSearchIndex.tokens(firstName, lastName);
        UserSearchTokenWriter.replace(connection, userId, BlindIndex.activeKeyId(), tokens);
    }
}

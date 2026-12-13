package com.example.hms.security.index;

import com.example.hms.model.User;
import com.example.hms.security.IdentifierEncryptionSwitch;
import org.hibernate.engine.spi.SharedSessionContractImplementor;
import org.hibernate.exception.ConstraintViolationException;
import org.hibernate.event.spi.PreInsertEvent;
import org.hibernate.event.spi.PreInsertEventListener;
import org.hibernate.event.spi.PreUpdateEvent;
import org.hibernate.event.spi.PreUpdateEventListener;
import org.hibernate.persister.entity.EntityPersister;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Objects;
import java.util.UUID;

/**
 * Keeps an account writable when another account already holds one of its unique index entries.
 *
 * <p>The entry of an e-mail address or of a phone number is unique, and it is made from the normalised
 * value: two accounts written before the index existed may hold addresses that differ only by case, or
 * one number written two ways. Only one of them can carry the entry. The identifier index run leaves
 * the other one unindexed and reports it as a conflict; this listener does the same on the write path.
 * Just before an account is inserted or updated, an entry it is about to take that another row already
 * holds is given up, together with the rest of the row's index columns: the row is written
 * <b>unindexed</b>, exactly as a row was before the index, and is still found by the comparison of its
 * columns. Signing in, a password change or any other save of such an account goes through.
 *
 * <p>That holds while identifiers are stored readable. With {@code app.encryption.identifiers.enabled}
 * on, the columns of an unindexed row would be written encrypted and nothing could find the account
 * again, so the write is refused instead: the identifier index run must report no conflict before the
 * switch is turned on.
 *
 * <p>The check runs on the transaction's own connection, so it also sees a row the same transaction has
 * written. An entry the row already held when it was loaded is not checked again.
 */
public class UserEntryConflictListener implements PreInsertEventListener, PreUpdateEventListener {

    private static final long serialVersionUID = 1L;

    private static final String EMAIL = "emailBidx";
    private static final String PHONE = "phoneE164Bidx";
    private static final String NAME = "nameBidx";
    private static final String KEY_ID = "searchIndexKeyId";

    /** The SQL state of a unique violation. */
    private static final String UNIQUE_VIOLATION = "23505";

    private static final String EMAIL_HELD =
        "SELECT 1 FROM \"security\".users WHERE email_bidx = ? AND id <> ? FETCH FIRST 1 ROWS ONLY";
    private static final String PHONE_HELD =
        "SELECT 1 FROM \"security\".users WHERE phone_e164_bidx = ? AND id <> ? FETCH FIRST 1 ROWS ONLY";

    @Override
    public boolean onPreInsert(PreInsertEvent event) {
        if (event.getEntity() instanceof User user) {
            resolve(user, event.getId(), event.getState(), null, event.getPersister(), event.getSession());
        }
        return false;
    }

    @Override
    public boolean onPreUpdate(PreUpdateEvent event) {
        if (event.getEntity() instanceof User user) {
            resolve(user, event.getId(), event.getState(), event.getOldState(), event.getPersister(),
                event.getSession());
        }
        return false;
    }

    private static void resolve(User user, Object id, Object[] state, Object[] loaded, EntityPersister persister,
                                SharedSessionContractImplementor session) {
        int email = persister.getPropertyIndex(EMAIL);
        int phone = persister.getPropertyIndex(PHONE);
        int keyId = persister.getPropertyIndex(KEY_ID);
        if (state[keyId] == null) {
            return;
        }
        boolean emailTaken = heldByAnother(session, EMAIL_HELD, state, loaded, email, keyId, id);
        if (!emailTaken && !heldByAnother(session, PHONE_HELD, state, loaded, phone, keyId, id)) {
            return;
        }
        if (IdentifierEncryptionSwitch.isOn()) {
            // An unindexed row is found on its columns, and these would be written encrypted: nothing
            // could find the account again. The write is refused, as the unique index would refuse it,
            // and reaches the caller as that refusal does (a data integrity violation).
            String index = emailTaken ? "uq_user_email_bidx" : "uq_user_phone_e164_bidx";
            throw new ConstraintViolationException(index, new SQLException(index, UNIQUE_VIOLATION), index);
        }
        if (loaded != null && loaded[keyId] != null) {
            // The row was indexed and stops being so: its tokens go with its entries, at commit.
            UserSearchTokenListener.queue(session, (UUID) id);
        }
        // What is written is the state; the entity is kept in step with it.
        for (int index : new int[] {email, phone, persister.getPropertyIndex(NAME), keyId}) {
            state[index] = null;
        }
        user.setEmailBidx(null);
        user.setPhoneE164Bidx(null);
        user.setNameBidx(null);
        user.setSearchIndexKeyId(null);
    }

    private static boolean heldByAnother(SharedSessionContractImplementor session, String sql, Object[] state,
                                         Object[] loaded, int entry, int keyId, Object id) {
        if (state[entry] == null) {
            return false;
        }
        if (loaded != null && loaded[keyId] != null && Objects.equals(loaded[entry], state[entry])) {
            // The row held this entry when it was loaded: it is its own.
            return false;
        }
        // Rows of this flush that are still waiting in a batch must be visible to the check.
        session.getJdbcCoordinator().executeBatch();
        return session.doReturningWork(connection -> {
            try (PreparedStatement held = connection.prepareStatement(sql)) {
                held.setString(1, (String) state[entry]);
                held.setObject(2, id);
                try (ResultSet rows = held.executeQuery()) {
                    return rows.next();
                }
            }
        });
    }
}

package com.example.hms.security.index;

import com.example.hms.model.Patient;
import com.example.hms.security.BlindIndex;
import com.example.hms.security.EncryptedIdentifierConverter;
import org.hibernate.engine.spi.SharedSessionContractImplementor;
import org.hibernate.engine.spi.TransactionCompletionCallbacks.BeforeCompletionCallback;
import org.hibernate.event.spi.PostInsertEvent;
import org.hibernate.event.spi.PostInsertEventListener;
import org.hibernate.event.spi.PostUpdateEvent;
import org.hibernate.event.spi.PostUpdateEventListener;
import org.hibernate.persister.entity.EntityPersister;

import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Writes a patient's name search tokens in the transaction that writes the patient.
 *
 * <p>The tokens are rows of another table, so they cannot be set on the entity as the index columns
 * are. When a patient is inserted, or updated in a way that changes its tokens (a name, or the index
 * key the row is on), the rewrite is queued to run just before the transaction commits: after the last
 * flush, so the patient's row is in the database and its names are final, and inside the transaction,
 * so the patient and its tokens are committed or rolled back together. The rewrite reads the names
 * from the row as the transaction then sees it, so two concurrent edits of one name cannot leave
 * entries of a name the row does not hold.
 *
 * <p>With no index key configured, and a patient that was never indexed, nothing is queued and nothing
 * is written.
 */
public class PatientSearchTokenListener implements PostInsertEventListener, PostUpdateEventListener {

    private static final long serialVersionUID = 1L;

    /** The attributes whose change changes the tokens. */
    private static final Set<String> TOKEN_SOURCES =
        Set.of("firstName", "middleName", "lastName", "searchIndexKeyId");

    /** Reads a name column as the entity mapping does, whether it is stored encrypted or not. */
    private static final EncryptedIdentifierConverter NAME_READER = new EncryptedIdentifierConverter();

    @Override
    public void onPostInsert(PostInsertEvent event) {
        if (event.getEntity() instanceof Patient patient && patient.getSearchIndexKeyId() != null) {
            queue(event.getSession(), patient);
        }
    }

    @Override
    public void onPostUpdate(PostUpdateEvent event) {
        if (event.getEntity() instanceof Patient patient
                && changesTokens(event.getDirtyProperties(), event.getPersister())) {
            queue(event.getSession(), patient);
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

    private static void queue(SharedSessionContractImplementor session, Patient patient) {
        BeforeCompletionCallback rewrite = completing -> rewrite(completing, patient);
        session.getTransactionCompletionCallbacks().registerCallback(rewrite);
    }

    /**
     * The patient as its row stands at commit: its tokens under the key its row names, or none.
     *
     * <p>The names are read from the row, not from the entity. An update writes only the columns it
     * changed, so when two transactions change different parts of the same patient's name, the row ends
     * with both changes while each entity knows only its own. The entry of the whole name, the family
     * entry and the tokens are therefore made again from the row here, where the second transaction
     * sees what the first one committed, and written if they differ.
     */
    private static void rewrite(SharedSessionContractImplementor session, Patient patient) {
        UUID id = patient.getId();
        boolean indexed = patient.getSearchIndexKeyId() != null && BlindIndex.isConfigured();
        session.doWork(connection -> {
            PatientSearchTokenWriter.NameRow row = PatientSearchTokenWriter.nameRow(connection, id);
            if (row == null || !indexed) {
                // A patient removed later in the same transaction keeps no token (and none can be added).
                PatientSearchTokenWriter.replace(connection, id, null, Set.of());
                return;
            }
            String first = plain(row.firstName());
            String middle = plain(row.middleName());
            String last = plain(row.lastName());
            String nameBidx = PatientSearchIndex.nameEntry(first, middle, last);
            String familyKeyBidx = PatientSearchIndex.familyEntry(last);
            if (!Objects.equals(nameBidx, row.nameBidx()) || !Objects.equals(familyKeyBidx, row.familyKeyBidx())) {
                PatientSearchTokenWriter.writeNameEntries(connection, id, nameBidx, familyKeyBidx);
            }
            PatientSearchTokenWriter.replace(connection, id, BlindIndex.activeKeyId(),
                PatientSearchIndex.tokens(first, middle, last));
        });
    }

    /** The value as the application reads it: decrypted when it is stored encrypted. */
    private static String plain(String stored) {
        return NAME_READER.convertToEntityAttribute(stored);
    }
}

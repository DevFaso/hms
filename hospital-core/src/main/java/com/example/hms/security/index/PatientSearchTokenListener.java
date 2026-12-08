package com.example.hms.security.index;

import com.example.hms.model.Patient;
import com.example.hms.security.BlindIndex;
import com.example.hms.security.index.PatientSearchIndex.Token;
import org.hibernate.engine.spi.SharedSessionContractImplementor;
import org.hibernate.engine.spi.TransactionCompletionCallbacks.BeforeCompletionCallback;
import org.hibernate.event.spi.PostInsertEvent;
import org.hibernate.event.spi.PostInsertEventListener;
import org.hibernate.event.spi.PostUpdateEvent;
import org.hibernate.event.spi.PostUpdateEventListener;
import org.hibernate.persister.entity.EntityPersister;

import java.util.Set;
import java.util.UUID;

/**
 * Writes a patient's name search tokens in the transaction that writes the patient.
 *
 * <p>The tokens are rows of another table, so they cannot be set on the entity as the index columns
 * are. When a patient is inserted, or updated in a way that changes its tokens (a name, or the index
 * key the row is on), the rewrite is queued to run just before the transaction commits: after the last
 * flush, so the patient's row is in the database and its names are final, and inside the transaction,
 * so the patient and its tokens are committed or rolled back together.
 *
 * <p>With no index key configured, and a patient that was never indexed, nothing is queued and nothing
 * is written.
 */
public class PatientSearchTokenListener implements PostInsertEventListener, PostUpdateEventListener {

    private static final long serialVersionUID = 1L;

    /** The attributes whose change changes the tokens. */
    private static final Set<String> TOKEN_SOURCES =
        Set.of("firstName", "middleName", "lastName", "searchIndexKeyId");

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

    /** The patient as it stands at commit: its tokens under the key its row names, or none. */
    private static void rewrite(SharedSessionContractImplementor session, Patient patient) {
        UUID id = patient.getId();
        boolean indexed = patient.getSearchIndexKeyId() != null && BlindIndex.isConfigured();
        String keyId = indexed ? BlindIndex.activeKeyId() : null;
        Set<Token> tokens = indexed
            ? PatientSearchIndex.tokens(patient.getFirstName(), patient.getMiddleName(), patient.getLastName())
            : Set.of();
        session.doWork(connection -> {
            // A patient removed later in the same transaction keeps no token (and none can be added).
            boolean there = PatientSearchTokenWriter.patientExists(connection, id);
            PatientSearchTokenWriter.replace(connection, id, keyId, there ? tokens : Set.of());
        });
    }
}

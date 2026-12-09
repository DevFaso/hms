package com.example.hms.security.index;

import com.example.hms.model.Patient;
import com.example.hms.model.empi.EmpiIdentityAlias;
import com.example.hms.security.BlindIndex;
import com.example.hms.security.IdentifierEncryptionSwitch;
import java.sql.SQLException;
import java.util.UUID;
import org.hibernate.engine.spi.TransactionCompletionCallbacks.BeforeCompletionCallback;
import org.hibernate.event.spi.PostInsertEvent;
import org.hibernate.event.spi.PostInsertEventListener;
import org.hibernate.event.spi.PostUpdateEvent;
import org.hibernate.event.spi.PostUpdateEventListener;
import org.hibernate.event.spi.PreInsertEvent;
import org.hibernate.event.spi.PreInsertEventListener;
import org.hibernate.event.spi.PreUpdateEvent;
import org.hibernate.event.spi.PreUpdateEventListener;
import org.hibernate.engine.spi.SharedSessionContractImplementor;
import org.hibernate.exception.ConstraintViolationException;
import org.hibernate.persister.entity.EntityPersister;

/** Final entries come from the written row, including two concurrent edits of different columns. */
public class EmpiIdentifierIndexListener implements PreInsertEventListener, PreUpdateEventListener,
        PostInsertEventListener, PostUpdateEventListener {
    private static final long serialVersionUID = 1L;
    private static final String CONSTRAINT = "uq_empi_public_alias_value_bidx";

    @Override public boolean onPreInsert(PreInsertEvent event) {
        resolve(event.getEntity(), event.getId(), event.getState(), null, event.getPersister(), event.getSession());
        return false;
    }
    @Override public boolean onPreUpdate(PreUpdateEvent event) {
        resolve(event.getEntity(), event.getId(), event.getState(), event.getOldState(), event.getPersister(), event.getSession());
        return false;
    }
    private static boolean sameIdentity(Object[] state, Object[] old, EntityPersister persister) {
        if (old == null || !persister.getMappedClass().equals(EmpiIdentityAlias.class)) return false;
        for (String name : new String[] {"aliasType", "aliasValue", "nationalUniqueIdPatientId"}) {
            int index = persister.getPropertyIndex(name);
            if (!java.util.Objects.equals(state[index], old[index])) return false;
        }
        return true;
    }
    private static void resolve(Object entity, Object id, Object[] state, Object[] old, EntityPersister persister,
                                SharedSessionContractImplementor session) {
        if (!(entity instanceof EmpiIdentityAlias alias) || alias.getAliasValueBidx() == null) return;
        session.getJdbcCoordinator().executeBatch();
        // The FK's parent lock precedes the shared entry lock, matching the EMPI merge order.
        session.doWork(connection -> {
            if (connection.getMetaData().getDatabaseProductName().equals("PostgreSQL")) {
                try (var parent = connection.prepareStatement("SELECT id FROM empi.master_identities WHERE id = ? FOR KEY SHARE")) {
                    parent.setObject(1, alias.getMasterIdentity().getId());
                    parent.execute();
                }
            }
        });
        boolean held = session.doReturningWork(connection -> EmpiIdentifierIndexWriter.held(
            connection, alias.getAliasType(), alias.getAliasValue(), (UUID) id));
        if (!held) return;
        if (IdentifierEncryptionSwitch.isOn() && !sameIdentity(state, old, persister)) {
            throw new ConstraintViolationException(CONSTRAINT, new SQLException("Alias index conflict", "23505"), CONSTRAINT);
        }
        int index = persister.getPropertyIndex("aliasValueBidx");
        String retained = sameIdentity(state, old, persister) ? (String) old[index] : null;
        state[index] = retained;
        alias.setAliasValueBidx(retained);
    }
    @Override public void onPostInsert(PostInsertEvent event) { queue(event.getEntity(), event.getId(), event.getSession(), false); }
    @Override public void onPostUpdate(PostUpdateEvent event) {
        queue(event.getEntity(), event.getId(), event.getSession(), sameIdentity(event.getState(), event.getOldState(), event.getPersister()));
    }
    private static void queue(Object entity, Object id, SharedSessionContractImplementor session, boolean existingIdentity) {
        if (!BlindIndex.isConfigured()) return;
        var kind = entity instanceof Patient ? EmpiIdentifierIndexWriter.Kind.NATIONAL_ID
            : entity instanceof EmpiIdentityAlias ? EmpiIdentifierIndexWriter.Kind.ALIAS : null;
        if (kind == null) return;
        session.getTransactionCompletionCallbacks().registerCallback((BeforeCompletionCallback) transaction -> {
            transaction.getJdbcCoordinator().executeBatch();
            transaction.doWork(connection -> EmpiIdentifierIndexWriter.reindex(connection, kind, (UUID) id, existingIdentity));
        });
    }
    @Override public boolean requiresPostCommitHandling(EntityPersister persister) { return false; }
}

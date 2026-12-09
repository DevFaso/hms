package com.example.hms.security.index;

import org.hibernate.boot.Metadata;
import org.hibernate.boot.spi.BootstrapContext;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.event.service.spi.EventListenerRegistry;
import org.hibernate.event.spi.EventType;
import org.hibernate.integrator.spi.Integrator;

/**
 * Registers {@link UserSearchTokenListener} and {@link UserEntryConflictListener} with every session factory. Found through
 * {@code META-INF/services/org.hibernate.integrator.spi.Integrator}, so it holds in the application and
 * in every test context alike, with nothing to import. It depends on no bean.
 */
public class UserSearchIndexIntegrator implements Integrator {

    @Override
    public void integrate(Metadata metadata, BootstrapContext bootstrapContext,
                          SessionFactoryImplementor sessionFactory) {
        UserSearchTokenListener listener = new UserSearchTokenListener();
        EventListenerRegistry registry = sessionFactory.getEventListenerRegistry();
        registry.appendListeners(EventType.POST_INSERT, listener);
        registry.appendListeners(EventType.POST_UPDATE, listener);
        UserEntryConflictListener conflicts = new UserEntryConflictListener();
        registry.appendListeners(EventType.PRE_INSERT, conflicts);
        registry.appendListeners(EventType.PRE_UPDATE, conflicts);
    }
}

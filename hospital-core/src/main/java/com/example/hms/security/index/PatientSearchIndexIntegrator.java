package com.example.hms.security.index;

import org.hibernate.boot.Metadata;
import org.hibernate.boot.spi.BootstrapContext;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.event.service.spi.EventListenerRegistry;
import org.hibernate.event.spi.EventType;
import org.hibernate.integrator.spi.Integrator;

/**
 * Registers {@link PatientSearchTokenListener} with every session factory. Found through
 * {@code META-INF/services/org.hibernate.integrator.spi.Integrator}, so it holds in the application and
 * in every test context alike, with nothing to import.
 */
public class PatientSearchIndexIntegrator implements Integrator {

    @Override
    public void integrate(Metadata metadata, BootstrapContext bootstrapContext,
                          SessionFactoryImplementor sessionFactory) {
        PatientSearchTokenListener listener = new PatientSearchTokenListener();
        EventListenerRegistry registry = sessionFactory.getEventListenerRegistry();
        registry.appendListeners(EventType.POST_INSERT, listener);
        registry.appendListeners(EventType.POST_UPDATE, listener);
    }
}

package com.example.hms.security.index;

import org.hibernate.boot.Metadata;
import org.hibernate.boot.spi.BootstrapContext;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.event.service.spi.EventListenerRegistry;
import org.hibernate.event.spi.EventType;
import org.hibernate.integrator.spi.Integrator;

/** Entity writes and repository-only test contexts share the same committed-row index maintenance. */
public class EmpiIdentifierIndexIntegrator implements Integrator {
    @Override public void integrate(Metadata metadata, BootstrapContext context, SessionFactoryImplementor factory) {
        var listener = new EmpiIdentifierIndexListener();
        var registry = factory.getServiceRegistry().getService(EventListenerRegistry.class);
        registry.appendListeners(EventType.PRE_INSERT, listener);
        registry.appendListeners(EventType.PRE_UPDATE, listener);
        registry.appendListeners(EventType.POST_INSERT, listener);
        registry.appendListeners(EventType.POST_UPDATE, listener);
    }
}

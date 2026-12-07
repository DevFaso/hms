package com.example.hms.service.integration.partner;

import com.example.hms.service.integration.health.IntegrationHealthRecorder;
import com.example.hms.service.integration.message.IntegrationMessageRecorder;
import org.springframework.stereotype.Component;

/**
 * QA D6308 (r94): the Burkina Faso universal health insurance fund (CNAMU, régime d'assurance maladie
 * universelle) connector, in stub mode like the other partner connectors until the fund publishes an
 * interface: the console shows it « not configured », never connected.
 */
@Component
public class CnamuConnector extends StubPartnerConnector {

    public CnamuConnector(IntegrationHealthRecorder recorder,
                          IntegrationMessageRecorder messageRecorder) {
        super(recorder, messageRecorder);
    }

    @Override
    public String integrationId() {
        return "partner.cnamu";
    }
}

package com.example.hms.service.integration.partner;

import com.example.hms.service.integration.health.IntegrationHealthRecorder;
import com.example.hms.service.integration.message.IntegrationMessageRecorder;

/**
 * NHIA (Nigeria / similar national insurance authority) connector stub
 * (MVP-c batch — MVP-3b).
 *
 * <p>QA D6308 (r94): not a bean. The platform serves Burkina Faso, and the console listed this Nigeria
 * scheme as a connector of the market (with a stub-mode failure every probe). The class stays for a
 * deployment that serves that country; it is registered again by annotating it {@code @Component}.
 */
public class NhiaConnector extends StubPartnerConnector {

    public NhiaConnector(IntegrationHealthRecorder recorder,
                         IntegrationMessageRecorder messageRecorder) {
        super(recorder, messageRecorder);
    }

    @Override
    public String integrationId() {
        return "partner.nhia";
    }
}

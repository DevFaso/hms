package com.example.hms.service.integration;

import org.springframework.web.client.RestClient;

/** Test access to the package-private gateway constructors, for tests outside this package. */
public final class SimulatedSmsGateways {

    private SimulatedSmsGateways() {
    }

    /** A configured IKODDI gateway on {@code client} with the given allowlist and simulated failures. */
    public static IkoddiGatewayImpl ikoddi(RestClient client, SmsRecipientAllowlist allowlist,
                                           SmsSimulatedFailures simulated) {
        return new IkoddiGatewayImpl(client, true, "key-123", "org-1", "otp-app-1", "HMS", "BF", "226", allowlist,
            simulated);
    }
}

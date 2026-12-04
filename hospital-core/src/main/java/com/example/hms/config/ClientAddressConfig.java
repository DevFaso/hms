package com.example.hms.config;

import com.example.hms.security.ClientAddress;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.Arrays;

/**
 * Hands the deployment's proxy facts to {@link ClientAddress}:
 * <ul>
 *   <li>{@code app.audit.trusted-proxies} (env {@code AUDIT_TRUSTED_PROXIES}):
 *       the addresses, CIDR blocks or leading parts (ending in '.' or ':') of an
 *       edge that reaches the application from outside the private ranges,
 *       comma separated. Empty by default: the private ranges are always our own.</li>
 *   <li>{@code app.audit.client-address-header} (env {@code AUDIT_CLIENT_ADDRESS_HEADER}):
 *       a header the platform's edge sets to the client's address, replacing any
 *       copy the caller sent. Empty by default.</li>
 * </ul>
 */
@Component
@lombok.extern.slf4j.Slf4j
public class ClientAddressConfig {

    public ClientAddressConfig(@Value("${app.audit.trusted-proxies:}") String trustedProxies,
                               @Value("${app.audit.client-address-header:}") String clientAddressHeader) {
        ClientAddress.trustAlso(Arrays.asList(trustedProxies.split(",")));
        ClientAddress.readPlatformHeader(clientAddressHeader);
        if (!ClientAddress.isConfigured()) {
            log.info("[CLIENT-ADDRESS] No edge configured (app.audit.trusted-proxies, app.audit.client-address-header):"
                + " behind a public edge, audit rows and the per-client sign-in throttle see the edge's address");
        }
    }
}

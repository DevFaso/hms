package com.example.hms.service.integration.eligibility;

import com.example.hms.enums.EligibilityScheme;

/**
 * SPI plugged in once per public-payer scheme (NHIS, CNAMGS, mutuelle, …).
 *
 * <p>No connector to a real insurer exists yet. The only implementation is
 * {@link StubEligibilityProvider}, a simulation that is not a Spring bean
 * unless a server property asks for it, so by default no provider is
 * registered and {@link com.example.hms.service.EligibilityService} refuses
 * every new check. Each provider is a Spring bean and the service resolves
 * the right one at request time via {@link #supports(EligibilityScheme)}.
 */
public interface EligibilityProvider {

    /** True when this provider is responsible for the given scheme. */
    boolean supports(EligibilityScheme scheme);

    /** Coverage / member-status check (analogue: X12 270/271). */
    EligibilityProviderResult checkCoverage(EligibilityProviderRequest request);

    /** Prior-authorisation request for a specific service (analogue: X12 278). */
    EligibilityProviderResult requestPriorAuth(EligibilityProviderRequest request);

    /**
     * True when the answers are made up by the application instead of coming
     * from an insurer. A simulated provider never counts as a connected
     * insurer: the integration console reports it as not configured.
     */
    default boolean isSimulated() {
        return false;
    }
}

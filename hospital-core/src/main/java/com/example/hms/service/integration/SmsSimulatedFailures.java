package com.example.hms.service.integration;

import com.example.hms.bootstrap.StartupConfigurationException;
import com.example.hms.utility.SmsCountryPolicy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * {@code app.sms.simulated-failure-recipients} ({@code SMS_SIMULATED_FAILURE_RECIPIENTS}): a
 * dev-only QA switch. A send to a listed number does not reach the provider; the gateway fails it
 * exactly as it fails a send when the provider cannot be reached ({@link SmsFailureKeys#UNREACHABLE}).
 * Everything after the gateway (patient-notification RETRYING with backoff, the terminal FAILED
 * state, the operator retry, the activation SMS outcome) then runs through the production code,
 * so QA can record a real failed delivery without breaking a provider.
 *
 * <p>Same normalisation as {@link SmsRecipientAllowlist}: comma-separated E.164 numbers, spaces,
 * dots and hyphens ignored, an invalid entry ignored with an error log.
 *
 * <p><b>Safety.</b> The gateways check it only <em>after</em> the allowlist, so a simulated number
 * must also be allowlisted, and the allowlist stays the single gate on real sends. Startup is
 * refused when the list is set and
 * <ul>
 *   <li>the recipient allowlist is empty (unrestricted: production's setting), or</li>
 *   <li>a production profile ({@code prod}, {@code production}) is active.</li>
 * </ul>
 * The startup log gives how many numbers are simulated, never the numbers.
 */
public final class SmsSimulatedFailures {

    private static final Logger LOG = LoggerFactory.getLogger(SmsSimulatedFailures.class);

    private static final Set<String> PRODUCTION_PROFILES = Set.of("prod", "production");

    private static final SmsSimulatedFailures NONE = new SmsSimulatedFailures(Set.of());

    private final Set<String> numbers;

    private SmsSimulatedFailures(Set<String> numbers) {
        this.numbers = numbers;
    }

    /** No simulation: what an unset or blank property gives. */
    public static SmsSimulatedFailures none() {
        return NONE;
    }

    /**
     * Reads the property value.
     *
     * @throws StartupConfigurationException when it is set while the allowlist is unrestricted or a
     *                               production profile is active: the application must not start
     */
    public static SmsSimulatedFailures parse(String raw, SmsRecipientAllowlist allowlist, String[] activeProfiles,
                                             String provider) {
        if (raw == null || raw.isBlank()) {
            return NONE;
        }
        if (activeProfiles != null && Arrays.stream(activeProfiles).anyMatch(PRODUCTION_PROFILES::contains)) {
            throw new StartupConfigurationException("SMS_SIMULATED_FAILURE_RECIPIENTS must not be set with a production "
                + "profile: it makes SMS sends fail on purpose and is for dev QA only");
        }
        if (!allowlist.restricts()) {
            throw new StartupConfigurationException("SMS_SIMULATED_FAILURE_RECIPIENTS needs SMS_RECIPIENT_ALLOWLIST: an "
                + "empty allowlist is production's setting, where simulated failures are refused");
        }
        Set<String> parsed = new LinkedHashSet<>();
        int invalid = 0;
        for (String entry : raw.split(",")) {
            String trimmed = entry.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            String compact = trimmed.replaceAll("[\\s.-]", "");
            if (SmsCountryPolicy.isE164(compact)) {
                parsed.add(compact);
            } else {
                invalid++;
            }
        }
        if (invalid > 0) {
            LOG.error("{} SMS simulated failures: {} entr{} ignored (not an E.164 number such as +22670000001)",
                provider, invalid, invalid == 1 ? "y" : "ies");
        }
        long notAllowlisted = parsed.stream().filter(n -> !allowlist.permits(n)).count();
        if (notAllowlisted > 0) {
            LOG.error("{} SMS simulated failures: {} number(s) not on SMS_RECIPIENT_ALLOWLIST; sends to them are "
                + "refused by the allowlist (SKIPPED), not failed", provider, notAllowlisted);
        }
        LOG.warn("{} SMS simulated provider failure ACTIVE (QA only): {} number(s) fail as unreachable and are never "
            + "sent to the provider", provider, parsed.size());
        return new SmsSimulatedFailures(Collections.unmodifiableSet(parsed));
    }

    /** Whether a send to {@code e164} ({@code +22600000001}) must fail without reaching the provider. */
    public boolean simulates(String e164) {
        return e164 != null && numbers.contains(e164);
    }

    /**
     * Throws {@link #failure(String)} when any of {@code e164s} is simulated; otherwise does nothing.
     * Called by the gateways after the allowlist, before any request to the provider.
     */
    void failIfAnySimulated(Collection<String> e164s, String provider) {
        if (e164s.stream().anyMatch(this::simulates)) {
            throw failure(provider);
        }
    }

    /** Number of simulated recipients (0 when off). */
    public int size() {
        return numbers.size();
    }

    /**
     * The failure a simulated send throws: the provider-unreachable one, carrying no recipient.
     * Logged without the number.
     */
    IllegalStateException failure(String provider) {
        LOG.warn("{} SMS not sent: simulated provider failure (SMS_SIMULATED_FAILURE_RECIPIENTS)", provider);
        return new IllegalStateException(SmsFailureKeys.UNREACHABLE);
    }
}

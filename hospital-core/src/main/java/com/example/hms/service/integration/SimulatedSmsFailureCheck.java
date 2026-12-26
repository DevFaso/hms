package com.example.hms.service.integration;

/**
 * Read-only view of the dev-only {@link SmsSimulatedFailures} list, with no way to send. Both
 * {@link IkoddiGateway} implementations answer it from the list they parsed at startup, so a
 * caller that must know whether a number is simulated (recipient verification) asks the active
 * gateway without holding the SMS transport.
 */
public interface SimulatedSmsFailureCheck {

    /**
     * Whether a send to {@code recipient} would pass the recipient allowlist and then fail as a
     * simulated provider failure, so that nothing is ever sent to it. Read with the same number
     * normalisation as the send. False when the simulation is off, which is always the case in
     * production.
     */
    default boolean simulatesFailure(String recipient) {
        return false;
    }
}

package com.example.hms.payload.dto;

import java.time.LocalDateTime;

/**
 * QA D4712: what the desk's « Compte portail » card shows about the latest
 * activation SMS of a patient's pending invitation.
 *
 * @param state           the stored {@code SmsDeliveryState} name
 * @param acceptedAt      when the provider accepted it (server time)
 * @param recipient       the number masked ({@code +226*****56}), never in full
 * @param receiptsTracked whether a delivery receipt can arrive at all (the
 *                        callback endpoint is configured and the provider gave
 *                        a message id); false on dev without a public callback
 * @param unconfirmed     the desk should not count on the SMS: not delivered to
 *                        the handset within the window, failed, or untracked.
 *                        The card then points to « Afficher le code »
 * @param awaiting        still inside the window, a receipt may yet come
 */
public record PortalActivationSmsStatusDTO(
    String state,
    LocalDateTime acceptedAt,
    String recipient,
    boolean receiptsTracked,
    boolean unconfirmed,
    boolean awaiting,
    boolean invitationConfirmed
) {
    public PortalActivationSmsStatusDTO(String state, LocalDateTime acceptedAt, String recipient,
                                        boolean receiptsTracked, boolean unconfirmed, boolean awaiting) {
        this(state, acceptedAt, recipient, receiptsTracked, unconfirmed, awaiting, false);
    }

    public PortalActivationSmsStatusDTO confirmed() {
        return new PortalActivationSmsStatusDTO(state, acceptedAt, recipient, receiptsTracked, unconfirmed, awaiting, true);
    }
}

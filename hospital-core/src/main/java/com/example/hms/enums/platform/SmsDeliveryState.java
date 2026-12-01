package com.example.hms.enums.platform;

import java.util.Locale;
import java.util.Optional;

/**
 * Where one SMS stands after the provider accepted it (V474, QA D4712).
 *
 * <p>The Orange values are the {@code deliveryStatus} of Orange's delivery
 * receipt (developer.orange.com/apis/sms/getting-started, « Delivery receipt
 * (DR) »): {@code MessageWaiting}, {@code DeliveredToNetwork},
 * {@code DeliveryUncertain}, {@code DeliveredToTerminal},
 * {@code DeliveryImpossible}. {@link #ACCEPTED} is the state before any
 * receipt, {@link #NO_RECEIPT} the one a sweep sets when none came in time.
 *
 * <p>{@link #rank} orders the states so receipts arriving out of order, or
 * twice, never move a message backwards: a receipt is applied only when it
 * ranks higher than the stored state. The two outcomes Orange calls final
 * share the top rank, so neither replaces the other.
 */
public enum SmsDeliveryState {
    ACCEPTED(0),
    NO_RECEIPT(0),
    MESSAGE_WAITING(1),
    DELIVERED_TO_NETWORK(2),
    DELIVERY_UNCERTAIN(3),
    DELIVERED_TO_TERMINAL(4),
    DELIVERY_IMPOSSIBLE(4);

    private final int rank;

    SmsDeliveryState(int rank) {
        this.rank = rank;
    }

    public int rank() {
        return rank;
    }

    /** Orange will not say anything more about this message. */
    public boolean isFinal() {
        return rank == DELIVERED_TO_TERMINAL.rank;
    }

    /** Whether a receipt carrying {@code next} may replace this state. */
    public boolean canMoveTo(SmsDeliveryState next) {
        return next != null && next.rank > rank;
    }

    /** The state an Orange {@code deliveryStatus} names, or empty for a value Orange does not document. */
    public static Optional<SmsDeliveryState> fromOrange(String deliveryStatus) {
        if (deliveryStatus == null) {
            return Optional.empty();
        }
        return switch (deliveryStatus.trim().toLowerCase(Locale.ROOT)) {
            case "messagewaiting" -> Optional.of(MESSAGE_WAITING);
            case "deliveredtonetwork" -> Optional.of(DELIVERED_TO_NETWORK);
            case "deliveryuncertain" -> Optional.of(DELIVERY_UNCERTAIN);
            case "deliveredtoterminal" -> Optional.of(DELIVERED_TO_TERMINAL);
            case "deliveryimpossible" -> Optional.of(DELIVERY_IMPOSSIBLE);
            default -> Optional.empty();
        };
    }
}

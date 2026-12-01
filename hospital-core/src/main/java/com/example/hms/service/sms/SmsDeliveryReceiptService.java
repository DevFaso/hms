package com.example.hms.service.sms;

import com.example.hms.enums.platform.SmsDeliveryState;
import com.example.hms.model.platform.SmsDeliveryReceipt;
import com.example.hms.payload.dto.PortalActivationSmsStatusDTO;
import com.example.hms.repository.platform.SmsDeliveryReceiptRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Per-message SMS delivery state (V474, QA D4712): what the provider accepted,
 * what its delivery receipts said since, and what the desk is shown.
 *
 * <p>Acceptance is not delivery. Orange answers 201 when it takes a message
 * and only later, through a delivery receipt posted to the endpoint registered
 * with Orange, says whether the handset got it. Without that endpoint (dev, or
 * before the owner registers it) every message stays ACCEPTED until the sweep
 * marks it NO_RECEIPT, and the desk is told the delivery is not confirmed.
 *
 * <p>Nothing here sees a full phone number or a message text.
 */
@Service
@Slf4j
public class SmsDeliveryReceiptService {

    /** What a receipt did. */
    public enum ReceiptOutcome {
        /** The state moved forward. */
        APPLIED,
        /** Already in that state or a later one: nothing changed (idempotent repeat). */
        UNCHANGED,
        /** No tracked message has that id: nothing was stored. */
        UNKNOWN_MESSAGE,
        /** A delivery status Orange does not document, or no message id: nothing was stored. */
        MALFORMED
    }

    /** Orange's resource ids are UUID-shaped; anything else is never looked up. */
    static final Pattern MESSAGE_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9-]{0,63}");

    static final String PROVIDER_ORANGE = "orange";

    private final SmsDeliveryReceiptRepository repository;
    private final Clock clock;
    private final boolean receiptsConfigured;
    private final Duration confirmWithin;
    private final Duration noReceiptAfter;
    private final Duration retention;

    public SmsDeliveryReceiptService(
        SmsDeliveryReceiptRepository repository,
        Clock clock,
        @Value("${app.orange-sms.delivery-receipt-token:}") String receiptToken,
        @Value("${app.sms.delivery-receipts.confirm-within-seconds:120}") long confirmWithinSeconds,
        @Value("${app.sms.delivery-receipts.no-receipt-after-minutes:30}") long noReceiptAfterMinutes,
        @Value("${app.sms.delivery-receipts.retention-days:90}") long retentionDays
    ) {
        this.repository = repository;
        this.clock = clock;
        this.receiptsConfigured = DeliveryReceiptToken.usable(receiptToken);
        this.confirmWithin = Duration.ofSeconds(Math.max(1, confirmWithinSeconds));
        this.noReceiptAfter = Duration.ofMinutes(Math.max(1, noReceiptAfterMinutes));
        this.retention = Duration.ofDays(Math.max(1, retentionDays));
    }

    /**
     * Track a message the provider accepted. Its own transaction: the
     * activation SMS goes out from an after-commit callback, and a failure here
     * must never undo or fail the send. Ids only, never an entity.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordAccepted(String provider, String providerMessageId, String purpose,
                               UUID hospitalId, UUID assignmentId, String recipientMasked) {
        String id = StringUtils.hasText(providerMessageId) && MESSAGE_ID.matcher(providerMessageId.trim()).matches()
            ? providerMessageId.trim() : null;
        LocalDateTime now = LocalDateTime.now(clock);
        repository.save(SmsDeliveryReceipt.builder()
            .provider(StringUtils.hasText(provider) ? provider.trim().toLowerCase(Locale.ROOT) : "unknown")
            .providerMessageId(id)
            .purpose(purpose)
            .hospitalId(hospitalId)
            .assignmentId(assignmentId)
            .recipientMasked(recipientMasked)
            .state(SmsDeliveryState.ACCEPTED)
            .acceptedAt(now)
            .stateChangedAt(now)
            .build());
    }

    /**
     * Apply one Orange delivery receipt. Only a message we tracked is touched;
     * a repeat, or a receipt older than the stored state, changes nothing.
     */
    @Transactional
    public ReceiptOutcome applyOrangeReceipt(String messageId, String deliveryStatus) {
        Optional<SmsDeliveryState> next = SmsDeliveryState.fromOrange(deliveryStatus);
        if (messageId == null || !MESSAGE_ID.matcher(messageId).matches() || next.isEmpty()) {
            return ReceiptOutcome.MALFORMED;
        }
        Optional<SmsDeliveryReceipt> found = repository.lockByProviderMessageId(PROVIDER_ORANGE, messageId);
        if (found.isEmpty()) {
            return ReceiptOutcome.UNKNOWN_MESSAGE;
        }
        SmsDeliveryReceipt row = found.get();
        LocalDateTime now = LocalDateTime.now(clock);
        row.setReceiptCount(row.getReceiptCount() + 1);
        row.setLastReceiptAt(now);
        if (!row.getState().canMoveTo(next.get())) {
            repository.save(row);
            return ReceiptOutcome.UNCHANGED;
        }
        row.setState(next.get());
        row.setStateChangedAt(now);
        repository.save(row);
        return ReceiptOutcome.APPLIED;
    }

    /** The sweep: a message with no receipt after the timeout is NO_RECEIPT; old rows are deleted. */
    @Transactional
    public int sweep() {
        LocalDateTime now = LocalDateTime.now(clock);
        int marked = repository.markWithoutReceipt(SmsDeliveryState.ACCEPTED, SmsDeliveryState.NO_RECEIPT,
            now.minus(noReceiptAfter), now);
        int purged = repository.deleteAcceptedBefore(now.minus(retention));
        if (marked > 0 || purged > 0) {
            log.info("SMS delivery receipts: {} marked without receipt, {} purged", marked, purged);
        }
        return marked;
    }

    /**
     * What the desk is shown about the latest activation SMS of one invitation
     * at its hospital, or empty when none was tracked. The caller has already
     * checked the desk may see that invitation.
     */
    @Transactional(readOnly = true)
    public Optional<PortalActivationSmsStatusDTO> latestActivationSms(UUID assignmentId, UUID hospitalId) {
        if (assignmentId == null || hospitalId == null) {
            return Optional.empty();
        }
        LocalDateTime now = LocalDateTime.now(clock);
        return repository.findFirstByAssignmentIdAndHospitalIdAndPurposeOrderByAcceptedAtDesc(
                assignmentId, hospitalId, SmsDeliveryReceipt.PURPOSE_ACTIVATION)
            .map(row -> toStatus(row, now));
    }

    private PortalActivationSmsStatusDTO toStatus(SmsDeliveryReceipt row, LocalDateTime now) {
        SmsDeliveryState state = row.getState();
        boolean delivered = state == SmsDeliveryState.DELIVERED_TO_TERMINAL;
        boolean failed = state == SmsDeliveryState.DELIVERY_IMPOSSIBLE;
        // The receipt only ever arrives when the endpoint is registered and the provider gave an id.
        boolean trackable = receiptsConfigured && row.getProviderMessageId() != null;
        boolean pastWindow = !row.getAcceptedAt().plus(confirmWithin).isAfter(now);
        boolean unconfirmed = !delivered
            && (failed || !trackable || pastWindow || state == SmsDeliveryState.NO_RECEIPT);
        return new PortalActivationSmsStatusDTO(
            state.name(),
            row.getAcceptedAt(),
            row.getRecipientMasked(),
            trackable,
            unconfirmed,
            !delivered && !failed && !unconfirmed);
    }

    /** Whether a delivery-receipt token is configured (the callback endpoint is on). */
    public boolean receiptsConfigured() {
        return receiptsConfigured;
    }
}

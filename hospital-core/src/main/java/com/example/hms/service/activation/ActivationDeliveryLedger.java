package com.example.hms.service.activation;

import com.example.hms.model.ActivationDeliveryState;
import com.example.hms.payload.dto.ActivationDeliveryStateDTO;
import com.example.hms.payload.dto.NotificationDeliveryStatusDTO;
import com.example.hms.repository.ActivationDeliveryStateRepository;
import com.example.hms.service.integration.SmsFailureKeys;
import com.example.hms.service.integration.SmsRecipientAllowlist;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Keeps the last activation-message outcome of each invitation per channel
 * (V716, R112-K3-02, go-live K3: delivery failures visible to operators).
 *
 * <p>The registration and re-send responses tell the registrar once; this
 * keeps it so the assignments list can show it later, and its « Messages
 * d'activation » filter can list the invitations whose code did not go out.
 * A later attempt overwrites the channel's row (a successful re-send
 * supersedes the failure); showing the code in person or entering it
 * resolves every row of the invitation.
 *
 * <p>Nothing here sees a full contact: callers pass the masked target, and
 * the reason is a fixed code mapped from the delivery report, never a
 * transport message.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ActivationDeliveryLedger {

    public static final String REASON_RECIPIENT_NOT_ALLOWED = "RECIPIENT_NOT_ALLOWED";
    public static final String REASON_NO_CONTACT = "NO_CONTACT";
    public static final String REASON_MOCK_CHANNEL = "MOCK_CHANNEL";
    public static final String REASON_TRANSPORT_NOT_CONFIGURED = "TRANSPORT_NOT_CONFIGURED";
    public static final String REASON_PROVIDER_UNREACHABLE = "PROVIDER_UNREACHABLE";
    public static final String REASON_PROVIDER_REJECTED = "PROVIDER_REJECTED";
    public static final String REASON_PROVIDER_AUTH_FAILED = "PROVIDER_AUTH_FAILED";
    public static final String REASON_NUMBER_NOT_SUPPORTED = "NUMBER_NOT_SUPPORTED";
    public static final String REASON_PROVIDER_NO_ANSWER = "PROVIDER_NO_ANSWER";
    public static final String REASON_CODE_MISSING = "CODE_MISSING";
    public static final String REASON_SEND_FAILED = "SEND_FAILED";

    /** What a stored row says, mapped from one delivery report. */
    public record Outcome(String outcome, String reasonCode) {
    }

    private final ActivationDeliveryStateRepository repository;

    /**
     * Records one attempt. Its own transaction: the activation message goes
     * out from an after-commit callback (no transaction to join), and a
     * desk re-send whose SMS fails rolls its own transaction back, which
     * must not take the record of the failure with it. Ids only.
     *
     * @param reportedOutcome one of the {@code NotificationDeliveryStatusDTO.OUTCOME_*} values
     * @param failureKey      the SMS failure key when one is known ({@link SmsFailureKeys}), else null
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void record(UUID assignmentId, UUID hospitalId, UUID userId, String channel,
                       String reportedOutcome, String failureKey, String maskedTarget) {
        if (assignmentId == null || channel == null || reportedOutcome == null) {
            return;
        }
        Outcome mapped = map(reportedOutcome, failureKey);
        LocalDateTime now = LocalDateTime.now(ZoneId.systemDefault());
        ActivationDeliveryState row = repository.findByAssignmentIdAndChannel(assignmentId, channel)
            .orElseGet(() -> ActivationDeliveryState.builder()
                .assignmentId(assignmentId)
                .channel(channel)
                .attemptCount(0)
                .build());
        row.setHospitalId(hospitalId);
        row.setUserId(userId);
        row.setOutcome(mapped.outcome());
        row.setReasonCode(mapped.reasonCode());
        row.setTargetMasked(maskedTarget);
        row.setAttemptedAt(now);
        row.setAttemptCount(row.getAttemptCount() + 1);
        // A new attempt is the state now: an earlier « code shown » no longer covers it.
        row.setResolvedAt(null);
        row.setResolution(null);
        repository.save(row);
    }

    /** Every unresolved row of the invitation stops needing the administrator. Joins the caller's transaction. */
    @Transactional
    public void resolve(UUID assignmentId, String resolution) {
        if (assignmentId != null) {
            repository.resolveAll(assignmentId, resolution, LocalDateTime.now(ZoneId.systemDefault()));
        }
    }

    /** The hard delete of an assignment takes its rows with it (no foreign key, see V716). */
    @Transactional
    public void forget(UUID assignmentId) {
        if (assignmentId != null) {
            repository.deleteByAssignment(assignmentId);
        }
    }

    /**
     * The rows of assignments the caller already sees, by assignment id, SMS
     * before EMAIL. The caller's scope is applied by whoever chose the ids.
     */
    @Transactional(readOnly = true)
    public Map<UUID, List<ActivationDeliveryStateDTO>> latestFor(Collection<UUID> assignmentIds) {
        Set<UUID> ids = assignmentIds == null ? Set.of()
            : assignmentIds.stream().filter(java.util.Objects::nonNull).collect(Collectors.toSet());
        if (ids.isEmpty()) {
            return Map.of();
        }
        return repository.findByAssignmentIdIn(ids).stream()
            .sorted(Comparator.comparing(ActivationDeliveryState::getChannel, Comparator.reverseOrder()))
            .collect(Collectors.groupingBy(ActivationDeliveryState::getAssignmentId,
                Collectors.mapping(ActivationDeliveryLedger::toDto, Collectors.toList())));
    }

    static ActivationDeliveryStateDTO toDto(ActivationDeliveryState row) {
        return ActivationDeliveryStateDTO.builder()
            .channel(row.getChannel())
            .outcome(row.getOutcome())
            .reasonCode(row.getReasonCode())
            .target(row.getTargetMasked())
            .attemptedAt(row.getAttemptedAt())
            .attemptCount(row.getAttemptCount())
            .resolution(row.getResolution())
            .resolvedAt(row.getResolvedAt())
            .needsAttention(row.getResolvedAt() == null && needsAttention(row.getOutcome(), row.getReasonCode()))
            .build();
    }

    /**
     * The outcomes the « Messages d'activation » filter lists: the message did
     * not reach the person (FAILED), was not sent (SKIPPED, except a channel
     * the account simply has no contact for), or may not have arrived (UNKNOWN).
     */
    public static boolean needsAttention(String outcome, String reasonCode) {
        if (ActivationDeliveryState.OUTCOME_FAILED.equals(outcome)
                || ActivationDeliveryState.OUTCOME_UNKNOWN.equals(outcome)) {
            return true;
        }
        return ActivationDeliveryState.OUTCOME_SKIPPED.equals(outcome) && !REASON_NO_CONTACT.equals(reasonCode);
    }

    /** The outcomes {@link #needsAttention} may hold for. */
    public static final List<String> ATTENTION_OUTCOMES = List.of(ActivationDeliveryState.OUTCOME_FAILED,
        ActivationDeliveryState.OUTCOME_UNKNOWN, ActivationDeliveryState.OUTCOME_SKIPPED);

    /** Maps one delivery report to the stored outcome and its fixed reason code. */
    public static Outcome map(String reportedOutcome, String failureKey) {
        return switch (reportedOutcome) {
            case NotificationDeliveryStatusDTO.OUTCOME_SENT -> new Outcome(ActivationDeliveryState.OUTCOME_SENT, null);
            case NotificationDeliveryStatusDTO.OUTCOME_QUEUED ->
                new Outcome(ActivationDeliveryState.OUTCOME_QUEUED, null);
            case NotificationDeliveryStatusDTO.OUTCOME_MOCKED ->
                new Outcome(ActivationDeliveryState.OUTCOME_SKIPPED, REASON_MOCK_CHANNEL);
            case NotificationDeliveryStatusDTO.OUTCOME_RECIPIENT_NOT_ALLOWED ->
                new Outcome(ActivationDeliveryState.OUTCOME_SKIPPED, REASON_RECIPIENT_NOT_ALLOWED);
            case NotificationDeliveryStatusDTO.OUTCOME_NO_CONTACT ->
                new Outcome(ActivationDeliveryState.OUTCOME_SKIPPED, REASON_NO_CONTACT);
            case NotificationDeliveryStatusDTO.OUTCOME_NOT_CONFIGURED ->
                new Outcome(ActivationDeliveryState.OUTCOME_FAILED, SmsFailureKeys.UNREACHABLE.equals(failureKey)
                    ? REASON_PROVIDER_UNREACHABLE : REASON_TRANSPORT_NOT_CONFIGURED);
            case NotificationDeliveryStatusDTO.OUTCOME_UNKNOWN ->
                new Outcome(ActivationDeliveryState.OUTCOME_UNKNOWN, REASON_PROVIDER_NO_ANSWER);
            default -> new Outcome(ActivationDeliveryState.OUTCOME_FAILED, failureReason(failureKey));
        };
    }

    private static String failureReason(String failureKey) {
        if (failureKey == null) {
            return REASON_SEND_FAILED;
        }
        return switch (failureKey) {
            case SmsFailureKeys.UNREACHABLE -> REASON_PROVIDER_UNREACHABLE;
            case SmsFailureKeys.REJECTED, SmsFailureKeys.INVALID_SENDER, SmsFailureKeys.MESSAGE_REQUIRED ->
                REASON_PROVIDER_REJECTED;
            case SmsFailureKeys.AUTH_FAILED -> REASON_PROVIDER_AUTH_FAILED;
            case SmsFailureKeys.RECIPIENT_NOT_SUPPORTED -> REASON_NUMBER_NOT_SUPPORTED;
            case SmsFailureKeys.UNKNOWN_OUTCOME -> REASON_PROVIDER_NO_ANSWER;
            case SmsRecipientAllowlist.KEY_NOT_ALLOWLISTED -> REASON_RECIPIENT_NOT_ALLOWED;
            case REASON_CODE_MISSING -> REASON_CODE_MISSING;
            default -> REASON_SEND_FAILED;
        };
    }
}

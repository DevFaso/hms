package com.example.hms.service;

import com.example.hms.service.integration.IkoddiGateway;
import com.example.hms.service.integration.SmsProvider;
import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.service.integration.SmsFailureKeys;
import com.example.hms.service.integration.SmsRecipientNotAllowedException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * Real {@link SmsService} backed by the active {@link IkoddiGateway}: Orange by
 * default, IKODDI when {@code app.sms.provider=ikoddi} (see {@link SmsProvider}).
 * Registered only when that provider has its credentials, and marked
 * {@code @Primary} so it wins over {@link MockSmsServiceImpl}: every existing
 * consumer (prescription dispatch, username reminders, partner notifications,
 * assignment confirmations) starts sending real SMS the moment the credentials
 * are set. The class keeps its historical name.
 */
@Service
@Primary
@Conditional(SmsProvider.TransportConfigured.class)
@RequiredArgsConstructor
@Slf4j
public class IkoddiSmsServiceImpl implements SmsService {

    private final IkoddiGateway ikoddiGateway;
    private final AuditEventLogService audit;

    @Override
    public void send(String phoneNumber, String message) {
        sendTracked(phoneNumber, message);
    }

    @Override
    public SmsSendReceipt sendTracked(String phoneNumber, String message) {
        IkoddiGateway.SmsDispatch dispatch;
        try {
            dispatch = ikoddiGateway.sendSms(List.of(phoneNumber), message, null);
            if (dispatch == null || !dispatch.delivered()) {
                throw new IllegalStateException(SmsFailureKeys.REJECTED);
            }
        } catch (RuntimeException failure) {
            if (SmsFailureKeys.UNKNOWN_OUTCOME.equals(failure.getMessage())) {
                SmsDispatchAudit.recordUnconfirmed(audit, ikoddiGateway.providerName(), failure);
            } else {
                recordFailure(failure);
            }
            throw failure;
        }
        List<String> ids = dispatch.messageIds();
        return new SmsSendReceipt(ikoddiGateway.providerName(), ids.isEmpty() ? null : ids.get(0));
    }

    private void recordFailure(RuntimeException failure) {
        String reason = SmsFailureKeys.reason(failure, SmsFailureKeys.UNREACHABLE);
        String status = "unavailable";
        if (failure instanceof SmsFailureKeys.ProviderFailure refusal) {
            status = Integer.toString(refusal.status());
        } else if (failure instanceof SmsRecipientNotAllowedException || SmsFailureKeys.INVALID_SENDER.equals(reason)) {
            status = "not_contacted";
        }
        String detail = "provider=" + ikoddiGateway.providerName() + " status=" + status + " reason=" + reason;
        log.warn("SMS dispatch failed: {}", detail);
        audit.logEvents(List.of(AuditEventRequestDTO.builder()
            .eventType(AuditEventType.SMS_DISPATCH_FAILED).status(AuditStatus.FAILURE)
            .entityType("SMS").eventDescription("SMS dispatch failed")
            .details(java.util.Map.of("provider", ikoddiGateway.providerName(), "status", status, "reason", reason))
            .build()));
    }

    @Override
    public boolean deliversRealSms() {
        return ikoddiGateway.isConfigured();
    }

}

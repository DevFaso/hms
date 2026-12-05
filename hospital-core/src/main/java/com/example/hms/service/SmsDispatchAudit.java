package com.example.hms.service;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.service.integration.SmsFailureKeys;
import lombok.extern.slf4j.Slf4j;

import java.util.List;
import java.util.Map;

@Slf4j
final class SmsDispatchAudit {

    private SmsDispatchAudit() {
    }

    static void recordUnconfirmed(AuditEventLogService audit, String provider, RuntimeException cause) {
        String status = cause instanceof SmsFailureKeys.ProviderFailure response
            ? Integer.toString(response.status()) : "unavailable";
        String transport = provider == null ? "unknown" : provider;
        log.warn("SMS dispatch unconfirmed: provider={} status={}", transport, status);
        try {
            audit.logEvents(List.of(AuditEventRequestDTO.builder()
                .eventType(AuditEventType.SMS_DISPATCH_UNCONFIRMED).status(AuditStatus.PENDING)
                .entityType("SMS").eventDescription("SMS dispatch unconfirmed")
                .details(Map.of("provider", transport, "status", status, "reason", SmsFailureKeys.UNKNOWN_OUTCOME))
                .build()));
        } catch (RuntimeException failure) {
            // An audit outage cannot make a possibly delivered code safe to replace.
            log.warn("Unable to record unconfirmed SMS dispatch: {}", failure.getClass().getSimpleName());
        }
    }
}

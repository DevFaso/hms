package com.example.hms.service;

import com.example.hms.enums.AuditStatus;
import com.example.hms.service.integration.IkoddiGateway;
import com.example.hms.service.integration.SmsFailureKeys;
import com.example.hms.service.integration.SmsRecipientNotAllowedException;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SmsDispatchRefusalTest {

    @Test
    void auditCarriesOnlyProviderReasonAndHttpStatus() {
        checkAudit(new SmsFailureKeys.ProviderFailure(SmsFailureKeys.REJECTED, 422),
            "422");
    }

    @Test
    void localBlockHasNoHttpStatus() {
        checkAudit(new SmsRecipientNotAllowedException(),
            "not_contacted");
    }

    private void checkAudit(RuntimeException failure, String expectedStatus) {
        var gateway = mock(IkoddiGateway.class);
        var audit = mock(AuditEventLogService.class);
        var service = new IkoddiSmsServiceImpl(gateway, audit);
        String phone = "+22670000000";
        String code = "123456";
        when(gateway.providerName()).thenReturn("ikoddi");
        when(gateway.sendSms(List.of(phone), code, null)).thenThrow(failure);
        assertThatThrownBy(() -> service.send(phone, code)).isSameAs(failure);
        verify(audit).logEvents(argThat(events -> {
            assertThat(events).singleElement().satisfies(event -> {
                assertThat(event.getStatus()).isEqualTo(AuditStatus.FAILURE);
                assertThat(event.getEventDescription()).isEqualTo("SMS dispatch failed");
                assertThat(event.getDetails()).isEqualTo(java.util.Map.of("provider", "ikoddi",
                    "status", expectedStatus, "reason", failure.getMessage()));
            });
            return true;
        }));
    }
}

package com.example.hms.service.sms;

import com.example.hms.enums.platform.SmsDeliveryState;
import com.example.hms.model.platform.SmsDeliveryReceipt;
import com.example.hms.payload.dto.PortalActivationSmsStatusDTO;
import com.example.hms.repository.platform.SmsDeliveryReceiptRepository;
import com.example.hms.service.sms.SmsDeliveryReceiptService.ReceiptOutcome;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("SmsDeliveryReceiptService (QA D4712)")
class SmsDeliveryReceiptServiceTest {

    private static final String TOKEN = "0123456789abcdef0123456789abcdef";
    private static final ZoneId ZONE = ZoneId.of("UTC");
    private static final Instant NOW = Instant.parse("2026-11-28T10:00:00Z");
    private static final LocalDateTime NOW_LOCAL = LocalDateTime.ofInstant(NOW, ZONE);

    private SmsDeliveryReceiptRepository repository;
    private SmsDeliveryReceiptService service;
    private final UUID hospitalId = UUID.randomUUID();
    private final UUID assignmentId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        repository = mock(SmsDeliveryReceiptRepository.class);
        service = service(TOKEN);
    }

    private SmsDeliveryReceiptService service(String token) {
        return new SmsDeliveryReceiptService(repository, Clock.fixed(NOW, ZONE), token, 120, 30, 90);
    }

    private SmsDeliveryReceipt row(SmsDeliveryState state, String messageId, LocalDateTime acceptedAt) {
        return SmsDeliveryReceipt.builder()
            .provider("orange").providerMessageId(messageId).purpose(SmsDeliveryReceipt.PURPOSE_ACTIVATION)
            .hospitalId(hospitalId).assignmentId(assignmentId).recipientMasked("+226*****56")
            .state(state).acceptedAt(acceptedAt).stateChangedAt(acceptedAt).build();
    }

    @Test
    @DisplayName("an accepted message is stored ACCEPTED with its scope and the masked number only")
    void recordsAccepted() {
        service.recordAccepted("Orange", " abc-1 ", SmsDeliveryReceipt.PURPOSE_ACTIVATION, hospitalId, assignmentId,
            "+226*****56");

        ArgumentCaptor<SmsDeliveryReceipt> saved = ArgumentCaptor.forClass(SmsDeliveryReceipt.class);
        verify(repository).save(saved.capture());
        SmsDeliveryReceipt row = saved.getValue();
        assertThat(row.getProvider()).isEqualTo("orange");
        assertThat(row.getProviderMessageId()).isEqualTo("abc-1");
        assertThat(row.getState()).isEqualTo(SmsDeliveryState.ACCEPTED);
        assertThat(row.getHospitalId()).isEqualTo(hospitalId);
        assertThat(row.getAssignmentId()).isEqualTo(assignmentId);
        assertThat(row.getRecipientMasked()).isEqualTo("+226*****56");
        assertThat(row.getAcceptedAt()).isEqualTo(NOW_LOCAL);
    }

    @Test
    @DisplayName("an id that is not id-shaped is not stored as one")
    void dropsOddMessageId() {
        service.recordAccepted("orange", "a b/../c", "ACTIVATION", hospitalId, assignmentId, null);

        ArgumentCaptor<SmsDeliveryReceipt> saved = ArgumentCaptor.forClass(SmsDeliveryReceipt.class);
        verify(repository).save(saved.capture());
        assertThat(saved.getValue().getProviderMessageId()).isNull();
    }

    @Test
    @DisplayName("a receipt for an unknown message stores nothing")
    void unknownMessage() {
        when(repository.lockByProviderMessageId("orange", "nope")).thenReturn(Optional.empty());

        assertThat(service.applyOrangeReceipt("nope", "DeliveredToTerminal")).isEqualTo(ReceiptOutcome.UNKNOWN_MESSAGE);
        verify(repository, never()).save(any());
    }

    @Test
    @DisplayName("no id, an odd id or an undocumented status is malformed and never looked up")
    void malformed() {
        assertThat(service.applyOrangeReceipt(null, "DeliveredToTerminal")).isEqualTo(ReceiptOutcome.MALFORMED);
        assertThat(service.applyOrangeReceipt("a b", "DeliveredToTerminal")).isEqualTo(ReceiptOutcome.MALFORMED);
        assertThat(service.applyOrangeReceipt("abc", "Delivered")).isEqualTo(ReceiptOutcome.MALFORMED);
        assertThat(service.applyOrangeReceipt("abc", null)).isEqualTo(ReceiptOutcome.MALFORMED);
        verify(repository, never()).lockByProviderMessageId(anyString(), anyString());
    }

    @Test
    @DisplayName("a receipt moves the message forward and counts")
    void applies() {
        SmsDeliveryReceipt row = row(SmsDeliveryState.ACCEPTED, "abc", NOW_LOCAL.minusMinutes(1));
        when(repository.lockByProviderMessageId("orange", "abc")).thenReturn(Optional.of(row));

        assertThat(service.applyOrangeReceipt("abc", "DeliveredToTerminal")).isEqualTo(ReceiptOutcome.APPLIED);
        assertThat(row.getState()).isEqualTo(SmsDeliveryState.DELIVERED_TO_TERMINAL);
        assertThat(row.getReceiptCount()).isEqualTo(1);
        assertThat(row.getStateChangedAt()).isEqualTo(NOW_LOCAL);
    }

    @Test
    @DisplayName("a repeat, or an earlier state arriving late, changes nothing (idempotent)")
    void idempotent() {
        SmsDeliveryReceipt row = row(SmsDeliveryState.DELIVERED_TO_TERMINAL, "abc", NOW_LOCAL.minusMinutes(1));
        when(repository.lockByProviderMessageId("orange", "abc")).thenReturn(Optional.of(row));

        assertThat(service.applyOrangeReceipt("abc", "DeliveredToTerminal")).isEqualTo(ReceiptOutcome.UNCHANGED);
        assertThat(service.applyOrangeReceipt("abc", "MessageWaiting")).isEqualTo(ReceiptOutcome.UNCHANGED);
        assertThat(service.applyOrangeReceipt("abc", "DeliveryImpossible")).isEqualTo(ReceiptOutcome.UNCHANGED);
        assertThat(row.getState()).isEqualTo(SmsDeliveryState.DELIVERED_TO_TERMINAL);
    }

    @Test
    @DisplayName("a late receipt still replaces NO_RECEIPT")
    void lateReceiptBeatsTimeout() {
        SmsDeliveryReceipt row = row(SmsDeliveryState.NO_RECEIPT, "abc", NOW_LOCAL.minusHours(1));
        when(repository.lockByProviderMessageId("orange", "abc")).thenReturn(Optional.of(row));

        assertThat(service.applyOrangeReceipt("abc", "DeliveryImpossible")).isEqualTo(ReceiptOutcome.APPLIED);
        assertThat(row.getState()).isEqualTo(SmsDeliveryState.DELIVERY_IMPOSSIBLE);
    }

    @Test
    @DisplayName("the sweep marks messages without a receipt after the timeout, and purges old rows")
    void sweep() {
        when(repository.markWithoutReceipt(any(), any(), any(), any())).thenReturn(2);

        assertThat(service.sweep()).isEqualTo(2);
        verify(repository).markWithoutReceipt(SmsDeliveryState.ACCEPTED, SmsDeliveryState.NO_RECEIPT,
            NOW_LOCAL.minusMinutes(30), NOW_LOCAL);
        verify(repository).deleteAcceptedBefore(NOW_LOCAL.minusDays(90));
    }

    private PortalActivationSmsStatusDTO status(SmsDeliveryReceiptService on, SmsDeliveryReceipt row) {
        when(repository.findFirstByAssignmentIdAndHospitalIdAndPurposeOrderByAcceptedAtDesc(
            eq(assignmentId), eq(hospitalId), eq(SmsDeliveryReceipt.PURPOSE_ACTIVATION))).thenReturn(Optional.of(row));
        return on.latestActivationSms(assignmentId, hospitalId).orElseThrow();
    }

    @Test
    @DisplayName("inside the two-minute window a tracked message is awaited, not yet unconfirmed")
    void awaitingInsideWindow() {
        PortalActivationSmsStatusDTO s = status(service, row(SmsDeliveryState.ACCEPTED, "abc", NOW_LOCAL.minusSeconds(30)));

        assertThat(s.state()).isEqualTo("ACCEPTED");
        assertThat(s.receiptsTracked()).isTrue();
        assertThat(s.awaiting()).isTrue();
        assertThat(s.unconfirmed()).isFalse();
        assertThat(s.recipient()).isEqualTo("+226*****56");
    }

    @Test
    @DisplayName("past the window without delivery to the handset, the desk is told it is unconfirmed")
    void unconfirmedPastWindow() {
        PortalActivationSmsStatusDTO s = status(service,
            row(SmsDeliveryState.DELIVERED_TO_NETWORK, "abc", NOW_LOCAL.minusSeconds(121)));

        assertThat(s.unconfirmed()).isTrue();
        assertThat(s.awaiting()).isFalse();
    }

    @Test
    @DisplayName("delivered to the handset is neither awaited nor unconfirmed")
    void delivered() {
        PortalActivationSmsStatusDTO s = status(service,
            row(SmsDeliveryState.DELIVERED_TO_TERMINAL, "abc", NOW_LOCAL.minusMinutes(10)));

        assertThat(s.unconfirmed()).isFalse();
        assertThat(s.awaiting()).isFalse();
    }

    @Test
    @DisplayName("an impossible delivery is unconfirmed at once")
    void impossible() {
        PortalActivationSmsStatusDTO s = status(service,
            row(SmsDeliveryState.DELIVERY_IMPOSSIBLE, "abc", NOW_LOCAL.minusSeconds(10)));

        assertThat(s.unconfirmed()).isTrue();
    }

    @Test
    @DisplayName("without a callback token (dev) a message can never be confirmed: unconfirmed at once")
    void noCallbackConfigured() {
        PortalActivationSmsStatusDTO s = status(service(""), row(SmsDeliveryState.ACCEPTED, "abc", NOW_LOCAL));

        assertThat(s.receiptsTracked()).isFalse();
        assertThat(s.unconfirmed()).isTrue();
        assertThat(s.awaiting()).isFalse();
        assertThat(service("too-short").receiptsConfigured()).isFalse();
    }

    @Test
    @DisplayName("a message the provider gave no id for is untracked: unconfirmed")
    void noMessageId() {
        PortalActivationSmsStatusDTO s = status(service, row(SmsDeliveryState.ACCEPTED, null, NOW_LOCAL));

        assertThat(s.receiptsTracked()).isFalse();
        assertThat(s.unconfirmed()).isTrue();
    }

    @Test
    @DisplayName("nothing tracked, or no scope, answers empty")
    void empty() {
        assertThat(service.latestActivationSms(null, hospitalId)).isEmpty();
        assertThat(service.latestActivationSms(assignmentId, null)).isEmpty();
        when(repository.findFirstByAssignmentIdAndHospitalIdAndPurposeOrderByAcceptedAtDesc(any(), any(), any()))
            .thenReturn(Optional.empty());
        assertThat(service.latestActivationSms(assignmentId, hospitalId)).isEmpty();
    }
}

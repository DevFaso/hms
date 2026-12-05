package com.example.hms.controller.pharmacy;

import com.example.hms.enums.RoutingDecisionStatus;
import com.example.hms.model.pharmacy.PrescriptionRoutingDecision;
import com.example.hms.service.pharmacy.partner.PartnerExchangeService;
import com.example.hms.service.webhook.WebhookSigner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PartnerSmsWebhookControllerTest {

    private static final String SECRET = "s3cret";
    private static final long NOW = 1_800_000_000L;
    private static final String BODY = "{\"from\":\"+22670000000\",\"body\":\"1 ABCD1234\"}";

    @Mock private PartnerExchangeService exchangeService;

    private final ObjectMapper objectMapper = JsonMapper.builder().build();
    private PartnerSmsWebhookController controller;

    @BeforeEach
    void setUp() {
        controller = new PartnerSmsWebhookController(exchangeService, objectMapper,
                Clock.fixed(Instant.ofEpochSecond(NOW), ZoneOffset.UTC));
        ReflectionTestUtils.setField(controller, "configuredSecret", SECRET);
    }

    private ResponseEntity<Map<String, Object>> signed(long timestamp, String body) {
        return controller.inbound(WebhookSigner.sign(SECRET, timestamp, body), String.valueOf(timestamp), body);
    }

    @Test
    @DisplayName("G8: the sender number travels with the body to the exchange service")
    void forwardsSenderAndBody() {
        PrescriptionRoutingDecision decision = PrescriptionRoutingDecision.builder()
                .status(RoutingDecisionStatus.ACCEPTED)
                .build();
        decision.setId(UUID.randomUUID());
        when(exchangeService.handleInboundReply("+22670000000", "1 ABCD1234"))
                .thenReturn(Optional.of(decision));

        ResponseEntity<Map<String, Object>> response = signed(NOW, BODY);

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody())
                .containsEntry("status", "applied")
                .containsEntry("routingDecisionId", decision.getId())
                .containsEntry("decisionStatus", "ACCEPTED");
    }

    @Test
    @DisplayName("an unmatched reply is acknowledged as ignored")
    void ignoredReply() {
        when(exchangeService.handleInboundReply(any(), anyString())).thenReturn(Optional.empty());

        ResponseEntity<Map<String, Object>> response = signed(NOW, "{\"body\":\"1 ZZZZ\"}");

        assertThat(response.getBody()).containsEntry("status", "ignored");
    }

    @Test
    @DisplayName("a wrong, missing or bare-secret signature is refused before the service is touched")
    void badSignature() {
        String ts = String.valueOf(NOW);
        assertThat(controller.inbound("v1=00", ts, BODY).getStatusCode().value()).isEqualTo(401);
        assertThat(controller.inbound(null, ts, BODY).getStatusCode().value()).isEqualTo(401);
        // The former contract (the raw secret in the header) no longer authenticates.
        assertThat(controller.inbound(SECRET, ts, BODY).getStatusCode().value()).isEqualTo(401);
        verify(exchangeService, never()).handleInboundReply(any(), any());
    }

    @Test
    @DisplayName("a signature over another body is refused (the body is covered)")
    void tamperedBody() {
        String sig = WebhookSigner.sign(SECRET, NOW, BODY);
        String tampered = BODY.replace("1 ABCD1234", "3 ABCD1234");

        assertThat(controller.inbound(sig, String.valueOf(NOW), tampered).getStatusCode().value()).isEqualTo(401);
        verify(exchangeService, never()).handleInboundReply(any(), any());
    }

    @Test
    @DisplayName("a timestamp outside the window, missing or not a number is refused")
    void staleOrMissingTimestamp() {
        long stale = NOW - PartnerSmsWebhookController.TOLERANCE_SECONDS - 1;
        long future = NOW + PartnerSmsWebhookController.TOLERANCE_SECONDS + 1;

        assertThat(signed(stale, BODY).getStatusCode().value()).isEqualTo(401);
        assertThat(signed(future, BODY).getStatusCode().value()).isEqualTo(401);
        assertThat(controller.inbound(WebhookSigner.sign(SECRET, NOW, BODY), null, BODY)
                .getStatusCode().value()).isEqualTo(401);
        assertThat(controller.inbound(WebhookSigner.sign(SECRET, NOW, BODY), "soon", BODY)
                .getStatusCode().value()).isEqualTo(401);
        verify(exchangeService, never()).handleInboundReply(any(), any());
    }

    @Test
    @DisplayName("the same signed request is accepted once; a replay inside the window is refused")
    void replayRefused() {
        when(exchangeService.handleInboundReply(any(), any())).thenReturn(Optional.empty());

        assertThat(signed(NOW, BODY).getStatusCode().value()).isEqualTo(200);
        assertThat(signed(NOW, BODY).getStatusCode().value()).isEqualTo(401);
        verify(exchangeService, times(1)).handleInboundReply(any(), any());
    }

    @Test
    @DisplayName("a request whose transaction fails frees its signature: the identical retry is applied")
    void failedRequestCanBeRetried() {
        when(exchangeService.handleInboundReply(any(), any()))
                .thenThrow(new org.springframework.dao.DataAccessResourceFailureException("commit failed"))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> signed(NOW, BODY))
                .isInstanceOf(org.springframework.dao.DataAccessResourceFailureException.class);
        assertThat(signed(NOW, BODY).getStatusCode().value()).isEqualTo(200);
        // Once applied, the same request is a replay again.
        assertThat(signed(NOW, BODY).getStatusCode().value()).isEqualTo(401);
        verify(exchangeService, times(2)).handleInboundReply(any(), any());
    }

    @Test
    @DisplayName("a malformed body does not use up its signature")
    void malformedBodyDoesNotReserve() {
        assertThat(signed(NOW, "{not json").getStatusCode().value()).isEqualTo(400);
        assertThat(signed(NOW, "{not json").getStatusCode().value()).isEqualTo(400);
    }

    @Test
    @DisplayName("no configured secret fails closed")
    void noSecretFailsClosed() {
        ReflectionTestUtils.setField(controller, "configuredSecret", "");

        ResponseEntity<Map<String, Object>> response = controller.inbound(
                WebhookSigner.sign(SECRET, NOW, BODY), String.valueOf(NOW), BODY);

        assertThat(response.getStatusCode().value()).isEqualTo(401);
        verify(exchangeService, never()).handleInboundReply(any(), any());
    }

    @Test
    @DisplayName("an empty signed body is passed as nulls, not a crash")
    void emptyBody() {
        when(exchangeService.handleInboundReply(null, null)).thenReturn(Optional.empty());

        ResponseEntity<Map<String, Object>> response = signed(NOW, "");

        assertThat(response.getBody()).containsEntry("status", "ignored");
    }

    @Test
    @DisplayName("a signed but malformed body is a 400, not a crash")
    void malformedBody() {
        ResponseEntity<Map<String, Object>> response = signed(NOW, "{not json");

        assertThat(response.getStatusCode().value()).isEqualTo(400);
        verify(exchangeService, never()).handleInboundReply(any(), any());
    }
}

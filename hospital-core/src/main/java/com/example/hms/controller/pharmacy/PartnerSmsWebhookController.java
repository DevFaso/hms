package com.example.hms.controller.pharmacy;

import com.example.hms.model.pharmacy.PrescriptionRoutingDecision;
import com.example.hms.service.pharmacy.partner.PartnerExchangeService;
import com.example.hms.service.webhook.WebhookSigner;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * T-55 — Inbound SMS webhook for partner pharmacy replies.
 * <p>
 * The sending gateway signs every request with the shared secret
 * {@code pharmacy.partner.webhook.secret}, using the same contract as the
 * outbound webhooks ({@link WebhookSigner}):
 * <pre>
 *   X-HMS-Partner-Timestamp: &lt;unix seconds&gt;
 *   X-HMS-Partner-Signature: v1=&lt;hex(HMAC-SHA256(secret, timestamp + "." + raw body))&gt;
 * </pre>
 * A request is accepted only when the signature matches the exact body, the
 * timestamp is within {@link #TOLERANCE_SECONDS} of the server clock, and the
 * same signature has not already been accepted inside that window. If no
 * secret is configured the endpoint refuses all requests (fail-closed).
 */
@RestController
@RequestMapping("/webhooks/partner-sms")
@RequiredArgsConstructor
@Slf4j
@Tag(name = "Partner Pharmacy Webhook",
     description = "Inbound SMS replies from partner pharmacies (Phase 7a)")
public class PartnerSmsWebhookController {

    static final String SIGNATURE_HEADER = "X-HMS-Partner-Signature";
    static final String TIMESTAMP_HEADER = "X-HMS-Partner-Timestamp";
    static final long TOLERANCE_SECONDS = 300;
    /** Upper bound on remembered signatures; a full cache refuses new requests rather than forgetting. */
    static final int MAX_REMEMBERED = 10_000;
    private static final String STATUS_KEY = "status";
    private static final String UNAUTHORIZED = "unauthorized";

    private final PartnerExchangeService exchangeService;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    /** Accepted signature → epoch second after which it can be forgotten. */
    private final Map<String, Long> acceptedSignatures = new ConcurrentHashMap<>();

    @Value("${pharmacy.partner.webhook.secret:}")
    private String configuredSecret;

    @Operation(summary = "Receive an inbound partner SMS reply and route it to the exchange service")
    @PostMapping
    public ResponseEntity<Map<String, Object>> inbound(
            @RequestHeader(value = SIGNATURE_HEADER, required = false) String signature,
            @RequestHeader(value = TIMESTAMP_HEADER, required = false) String timestamp,
            @RequestBody(required = false) String rawBody) {

        String body = rawBody == null ? "" : rawBody;
        if (!authorized(signature, timestamp, body)) {
            log.warn("Rejected partner-SMS webhook: bad or stale signature");
            return ResponseEntity.status(401).body(Map.of(STATUS_KEY, UNAUTHORIZED));
        }
        InboundSms payload;
        try {
            payload = body.isBlank() ? null : objectMapper.readValue(body, InboundSms.class);
        } catch (JacksonException e) {
            return ResponseEntity.badRequest().body(Map.of(STATUS_KEY, "malformed"));
        }
        String from = payload != null ? payload.from() : null;
        String text = payload != null ? payload.body() : null;
        // G8: the sender number is part of the match — a token alone must not
        // select a decision when one shared secret covers every gateway.
        Optional<PrescriptionRoutingDecision> result = exchangeService.handleInboundReply(from, text);
        return result
                .<ResponseEntity<Map<String, Object>>>map(d -> ResponseEntity.ok(Map.of(
                        STATUS_KEY, "applied",
                        "routingDecisionId", d.getId(),
                        "decisionStatus", d.getStatus().name())))
                .orElseGet(() -> ResponseEntity.ok(Map.of(STATUS_KEY, "ignored")));
    }

    private boolean authorized(String signature, String timestamp, String body) {
        if (configuredSecret == null || configuredSecret.isBlank()
                || signature == null || timestamp == null) {
            return false;
        }
        long sentAt;
        try {
            sentAt = Long.parseLong(timestamp.trim());
        } catch (NumberFormatException e) {
            return false;
        }
        long now = clock.instant().getEpochSecond();
        if (Math.abs(now - sentAt) > TOLERANCE_SECONDS) {
            return false;
        }
        byte[] expected = WebhookSigner.sign(configuredSecret, sentAt, body).getBytes(StandardCharsets.UTF_8);
        byte[] provided = signature.trim().getBytes(StandardCharsets.UTF_8);
        // Constant-time comparison to mitigate timing side-channels.
        if (!MessageDigest.isEqual(expected, provided)) {
            return false;
        }
        return rememberOnce(new String(expected, StandardCharsets.UTF_8), now);
    }

    /** True the first time a signature is seen inside its window; false for a replay. */
    private boolean rememberOnce(String acceptedSignature, long now) {
        acceptedSignatures.values().removeIf(forgetAfter -> forgetAfter < now);
        if (acceptedSignatures.size() >= MAX_REMEMBERED) {
            return false;
        }
        long forgetAfter = now + 2 * TOLERANCE_SECONDS;
        return acceptedSignatures.putIfAbsent(acceptedSignature, forgetAfter) == null;
    }

    /** Minimal payload accepted from SMS gateways. */
    public record InboundSms(String from, String body) { }
}

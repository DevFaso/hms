package com.example.hms.controller;

import com.example.hms.security.ClientAddress;
import com.example.hms.security.audit.WriteAudited;
import com.example.hms.service.sms.DeliveryReceiptToken;
import com.example.hms.service.sms.SmsDeliveryReceiptService;
import com.example.hms.service.sms.SmsDeliveryReceiptService.ReceiptOutcome;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * QA D4712: Orange's SMS delivery receipts (« Delivery receipt (DR) »,
 * developer.orange.com/apis/sms/getting-started). Orange posts a
 * {@code deliveryInfoNotification} whose {@code callbackData} is the message's
 * resource id and whose {@code deliveryInfo} holds the recipient and the
 * {@code deliveryStatus}, to an https URL on port 443 registered with Orange,
 * and expects 200. Only the id and the status are read.
 *
 * <p>Orange sends no credential, so the registered URL carries a long random
 * token ({@code ORANGE_SMS_DLR_TOKEN}); with none configured every request
 * answers 404, as an unknown path would. A request is counted against its
 * caller's rate limit before the token is checked. Only a message we tracked
 * is updated, and a repeat changes nothing. The recipient's number in the
 * payload is never read, and neither it nor the token is logged.
 */
@Slf4j
@Hidden
@RestController
@RequestMapping("/webhooks/orange-sms/delivery-receipts")
public class OrangeSmsDeliveryReceiptController {

    public static final String PATH = "/webhooks/orange-sms/delivery-receipts";

    /** A receipt is a few hundred bytes; anything far larger is not one. */
    static final int MAX_BODY_CHARS = 8 * 1024;

    /** Bounds the per-caller bucket map; idle callers are dropped past it. */
    private static final int MAX_TRACKED_CALLERS = 10_000;

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final SmsDeliveryReceiptService receipts;
    private final String token;
    private final int perMinute;
    private final Map<String, Bucket> buckets = new ConcurrentHashMap<>();

    public OrangeSmsDeliveryReceiptController(
        SmsDeliveryReceiptService receipts,
        @Value("${app.orange-sms.delivery-receipt-token:}") String token,
        @Value("${app.sms.delivery-receipts.callback-requests-per-minute:300}") int perMinute
    ) {
        this.receipts = receipts;
        this.token = token;
        this.perMinute = Math.max(1, perMinute);
        if (token != null && !token.isBlank() && !DeliveryReceiptToken.usable(token)) {
            log.error("ORANGE_SMS_DLR_TOKEN is shorter than {} characters: delivery receipts are refused",
                DeliveryReceiptToken.MIN_LENGTH);
        }
    }

    @WriteAudited(skip = true, reason = "machine callback with no user; only a delivery state changes")
    @PostMapping("/{token}")
    public ResponseEntity<Map<String, String>> receive(@PathVariable("token") String provided,
                                                       @RequestBody(required = false) String body,
                                                       HttpServletRequest request) {
        if (!bucketOf(callerOf(request)).tryConsume(1)) {
            log.warn("Orange delivery receipt refused: rate limit");
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).build();
        }
        if (!DeliveryReceiptToken.matches(token, provided)) {
            // As an unknown path: says nothing about whether the endpoint exists.
            return ResponseEntity.notFound().build();
        }
        if (body == null || body.isBlank() || body.length() > MAX_BODY_CHARS) {
            return ResponseEntity.badRequest().body(Map.of("status", "malformed"));
        }
        String messageId;
        String deliveryStatus;
        try {
            JsonNode notification = JSON.readTree(body).path("deliveryInfoNotification");
            messageId = text(notification.get("callbackData"));
            deliveryStatus = text(notification.path("deliveryInfo").get("deliveryStatus"));
        } catch (RuntimeException ex) {
            return ResponseEntity.badRequest().body(Map.of("status", "malformed"));
        }
        ReceiptOutcome outcome = receipts.applyOrangeReceipt(messageId, deliveryStatus);
        // The message id is the provider's opaque reference, not personal data.
        log.info("Orange delivery receipt {}: status={} outcome={}",
            outcome == ReceiptOutcome.MALFORMED ? "<invalid>" : messageId,
            outcome == ReceiptOutcome.MALFORMED ? "<invalid>" : deliveryStatus, outcome);
        if (outcome == ReceiptOutcome.MALFORMED) {
            return ResponseEntity.badRequest().body(Map.of("status", "malformed"));
        }
        // 200 for an unknown id too: Orange would only send it again.
        return ResponseEntity.ok(Map.of("status", outcome == ReceiptOutcome.UNKNOWN_MESSAGE ? "ignored" : "ok"));
    }

    private static String text(JsonNode node) {
        return node != null && node.isString() ? node.asString().trim() : null;
    }

    private static String callerOf(HttpServletRequest request) {
        String address = ClientAddress.of(request);
        return address != null ? address : "unknown";
    }

    private Bucket bucketOf(String caller) {
        if (buckets.size() > MAX_TRACKED_CALLERS) {
            buckets.clear();
        }
        return buckets.computeIfAbsent(caller, ignored -> Bucket.builder()
            .addLimit(Bandwidth.builder().capacity(perMinute).refillGreedy(perMinute, Duration.ofMinutes(1)).build())
            .build());
    }
}

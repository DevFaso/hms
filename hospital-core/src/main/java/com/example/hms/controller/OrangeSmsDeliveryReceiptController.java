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
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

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
 * answers 404, as an unknown path would. In order: the caller's rate limit,
 * the token, then the body, read by hand and never past {@link #MAX_BODY_BYTES}.
 * Only a message we tracked is updated, and a repeat changes nothing. The
 * recipient's number in the payload is never read, and neither it nor the
 * token is logged; a failure while applying the receipt is answered here with
 * a fixed 503 (Orange sends it again), so no generic handler sees the path.
 */
@Slf4j
@Hidden
@RestController
@RequestMapping("/webhooks/orange-sms/delivery-receipts")
public class OrangeSmsDeliveryReceiptController {

    public static final String PATH = "/webhooks/orange-sms/delivery-receipts";

    /** A receipt is a few hundred bytes; anything far larger is not one. */
    static final int MAX_BODY_BYTES = 8 * 1024;

    /** At most this many callers keep a bucket; the least recently seen one is dropped first. */
    static final int MAX_TRACKED_CALLERS = 10_000;

    private static final String STATUS = "status";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final SmsDeliveryReceiptService receipts;
    private final String token;
    private final int perMinute;
    private final int maxCallers;
    /** Access-ordered and bounded: a flood of new callers evicts the idlest buckets, never all of them. */
    private final Map<String, Bucket> buckets;

    @org.springframework.beans.factory.annotation.Autowired
    public OrangeSmsDeliveryReceiptController(
        SmsDeliveryReceiptService receipts,
        @Value("${app.orange-sms.delivery-receipt-token:}") String token,
        @Value("${app.sms.delivery-receipts.callback-requests-per-minute:300}") int perMinute
    ) {
        this(receipts, token, perMinute, MAX_TRACKED_CALLERS);
    }

    /** Package-private: tests shrink the caller bound. */
    OrangeSmsDeliveryReceiptController(SmsDeliveryReceiptService receipts, String token, int perMinute,
                                       int maxCallers) {
        this.receipts = receipts;
        this.token = token;
        this.perMinute = Math.max(1, perMinute);
        this.maxCallers = Math.max(1, maxCallers);
        this.buckets = new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, Bucket> eldest) {
                return size() > OrangeSmsDeliveryReceiptController.this.maxCallers;
            }
        };
        if (token != null && !token.isBlank() && !DeliveryReceiptToken.usable(token)) {
            log.error("ORANGE_SMS_DLR_TOKEN is shorter than {} characters: delivery receipts are refused",
                DeliveryReceiptToken.MIN_LENGTH);
        }
    }

    @WriteAudited(skip = true, reason = "machine callback with no user; only a delivery state changes")
    @PostMapping("/{token}")
    public ResponseEntity<Map<String, String>> receive(@PathVariable("token") String provided,
                                                       HttpServletRequest request) {
        if (!bucketOf(callerOf(request)).tryConsume(1)) {
            log.warn("Orange delivery receipt refused: rate limit");
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).build();
        }
        if (!DeliveryReceiptToken.matches(token, provided)) {
            // As an unknown path: says nothing about whether the endpoint exists.
            return ResponseEntity.notFound().build();
        }
        String body;
        try {
            body = readBounded(request);
        } catch (IOException ex) {
            return ResponseEntity.badRequest().body(Map.of(STATUS, "malformed"));
        }
        if (body == null) {
            return ResponseEntity.status(HttpStatus.CONTENT_TOO_LARGE).body(Map.of(STATUS, "too_large"));
        }
        if (body.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of(STATUS, "malformed"));
        }
        String messageId;
        String deliveryStatus;
        try {
            JsonNode notification = JSON.readTree(body).path("deliveryInfoNotification");
            messageId = text(notification.get("callbackData"));
            deliveryStatus = text(notification.path("deliveryInfo").get("deliveryStatus"));
        } catch (RuntimeException ex) {
            return ResponseEntity.badRequest().body(Map.of(STATUS, "malformed"));
        }
        ReceiptOutcome outcome;
        try {
            outcome = receipts.applyOrangeReceipt(messageId, deliveryStatus);
        } catch (RuntimeException ex) {
            // Answered here, by class name only: a generic handler would log the request path, token included.
            log.warn("Orange delivery receipt not applied: {}", ex.getClass().getSimpleName());
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of(STATUS, "retry"));
        }
        // The message id is the provider's opaque reference, not personal data.
        log.info("Orange delivery receipt {}: status={} outcome={}",
            outcome == ReceiptOutcome.MALFORMED ? "<invalid>" : messageId,
            outcome == ReceiptOutcome.MALFORMED ? "<invalid>" : deliveryStatus, outcome);
        if (outcome == ReceiptOutcome.MALFORMED) {
            return ResponseEntity.badRequest().body(Map.of(STATUS, "malformed"));
        }
        // 200 for an unknown id too: Orange would only send it again.
        return ResponseEntity.ok(Map.of(STATUS, outcome == ReceiptOutcome.UNKNOWN_MESSAGE ? "ignored" : "ok"));
    }

    /**
     * The body as UTF-8, or null when it is larger than {@link #MAX_BODY_BYTES}:
     * refused on its declared length first, and never read past the limit.
     */
    static String readBounded(HttpServletRequest request) throws IOException {
        long declared = request.getContentLengthLong();
        if (declared > MAX_BODY_BYTES) {
            return null;
        }
        try (InputStream in = request.getInputStream()) {
            byte[] bytes = in.readNBytes(MAX_BODY_BYTES + 1);
            if (bytes.length > MAX_BODY_BYTES) {
                return null;
            }
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }

    private static String text(JsonNode node) {
        return node != null && node.isString() ? node.asString().trim() : null;
    }

    private static String callerOf(HttpServletRequest request) {
        String address = ClientAddress.of(request);
        return address != null ? address : "unknown";
    }

    private Bucket bucketOf(String caller) {
        synchronized (buckets) {
            return buckets.computeIfAbsent(caller, ignored -> Bucket.builder()
                .addLimit(Bandwidth.builder().capacity(perMinute).refillGreedy(perMinute, Duration.ofMinutes(1))
                    .build())
                .build());
        }
    }

    /** How many callers hold a bucket now (tests). */
    int trackedCallers() {
        synchronized (buckets) {
            return buckets.size();
        }
    }
}

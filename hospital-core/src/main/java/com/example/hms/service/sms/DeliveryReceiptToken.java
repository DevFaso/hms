package com.example.hms.service.sms;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * The secret that authenticates delivery receipts (QA D4712). Orange posts
 * receipts to a URL registered with it and sends no credential of its own, so
 * the URL carries a long random token known only to us and Orange. A token
 * shorter than {@link #MIN_LENGTH} characters is treated as unset: the
 * endpoint then refuses every receipt.
 */
public final class DeliveryReceiptToken {

    /** 32 characters: at least 128 bits for a hex or base64url random value. */
    public static final int MIN_LENGTH = 32;

    private DeliveryReceiptToken() {
    }

    /** Whether {@code configured} is long enough to turn the endpoint on. */
    public static boolean usable(String configured) {
        return configured != null && configured.trim().length() >= MIN_LENGTH;
    }

    /** Constant-time match; false whenever the configured token is not usable. */
    public static boolean matches(String configured, String provided) {
        if (!usable(configured) || provided == null) {
            return false;
        }
        return MessageDigest.isEqual(configured.trim().getBytes(StandardCharsets.UTF_8),
            provided.getBytes(StandardCharsets.UTF_8));
    }
}

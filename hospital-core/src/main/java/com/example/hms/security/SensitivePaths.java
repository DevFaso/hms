package com.example.hms.security;

import java.util.regex.Pattern;

/**
 * Request paths that carry a secret in a path segment, masked before a path
 * is logged or echoed in an error body (QA D4712 review).
 *
 * <p>The Orange delivery-receipt callback is authenticated by a token in the
 * URL Orange posts to, because Orange sends no credential of its own. Every
 * place that logs a request URI, or writes it into a response, passes it
 * through {@link #redact} so that token never reaches a log line.
 */
public final class SensitivePaths {

    /** The segment after the receipt prefix, up to the next separator. */
    private static final Pattern RECEIPT_TOKEN =
        Pattern.compile("(/webhooks/orange-sms/delivery-receipts/)[^/?#;\\s]+");

    static final String MASK = "***";

    private SensitivePaths() {
    }

    /** {@code path} with every secret segment replaced by {@code ***}; null stays null. */
    public static String redact(String path) {
        if (path == null || path.indexOf("/delivery-receipts/") < 0) {
            return path;
        }
        return RECEIPT_TOKEN.matcher(path).replaceAll("$1" + MASK);
    }
}

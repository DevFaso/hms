package com.example.hms.utility;

import java.math.BigInteger;
import java.security.SecureRandom;

/**
 * The random token of a link the platform sends (password reset, activation), written with digits and
 * unaccented letters only (D-SMS-5, 2026-12-12).
 *
 * <p>These tokens were Base64url, which adds {@code -} and {@code _} to the alphabet. A link travels by e-mail
 * and by SMS, and an SMS is re-encoded on the way (GSM 7-bit, the operator's message centre, the phone's own
 * link detection): reset links sent by SMS were refused on real phones while the same links by e-mail worked
 * and the stored tokens were still valid. Whatever the exact hop, a token of {@code [0-9A-Za-z]} gives none of
 * them a character to touch, and a phone never ends the tappable link in the middle of it.
 *
 * <p>Same strength as before: 256 random bits, written in base 62 on a fixed 43 characters (62^43 > 2^256).
 * Only the alphabet changed, so what is stored and checked did not: the SHA-256 of the token as sent, and a
 * link issued before this rule keeps working until it expires.
 */
public final class LinkTokens {

    /** Random bytes behind a token: 256 bits. */
    public static final int TOKEN_BYTES = 32;

    /** Characters of a token: enough base-62 digits for {@value #TOKEN_BYTES} bytes. */
    public static final int TOKEN_LENGTH = 43;

    private static final String ALPHABET = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz";
    private static final BigInteger BASE = BigInteger.valueOf(ALPHABET.length());
    private static final SecureRandom RANDOM = new SecureRandom();

    private LinkTokens() {
    }

    /** A new token. */
    public static String random() {
        byte[] bytes = new byte[TOKEN_BYTES];
        RANDOM.nextBytes(bytes);
        return encode(bytes);
    }

    /** {@code bytes} ({@value #TOKEN_BYTES} of them, from the caller's own random source) as a token. */
    public static String encode(byte[] bytes) {
        if (bytes == null || bytes.length != TOKEN_BYTES) {
            // A programming error, never a caller's input: no message to translate.
            throw new IllegalArgumentException();
        }
        char[] out = new char[TOKEN_LENGTH];
        BigInteger value = new BigInteger(1, bytes);
        for (int i = TOKEN_LENGTH - 1; i >= 0; i--) {
            BigInteger[] step = value.divideAndRemainder(BASE);
            out[i] = ALPHABET.charAt(step[1].intValue());
            value = step[0];
        }
        return new String(out);
    }
}

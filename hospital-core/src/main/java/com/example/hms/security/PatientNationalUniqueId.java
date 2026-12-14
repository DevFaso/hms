package com.example.hms.security;

import com.example.hms.exception.FieldBusinessException;

import java.util.List;

/** The IU is optional identity data, never a numeric value or a public lookup token. */
public final class PatientNationalUniqueId {
    private static final String FIELD = "nationalUniqueId";
    private static final String MASK = "•••• •••• ";

    private PatientNationalUniqueId() {
    }

    public static String normalize(String input) {
        if (input == null) return null;
        StringBuilder value = new StringBuilder(12);
        for (int i = 0; i < input.length(); i++) {
            char character = input.charAt(i);
            if (isSeparator(character)) continue;
            if (!isDigit(character) || value.length() == 12) throw invalid();
            value.append(character);
        }
        if (value.isEmpty()) return null;
        if (value.length() != 12) throw invalid();
        return value.toString();
    }

    /**
     * Whether a stored value is the IU {@code canonical} (a result of {@link #normalize}). A stored value
     * that is absent or is not an IU matches nothing: an old row must not fail the check of another one.
     */
    public static boolean matches(String canonical, String stored) {
        if (canonical == null || stored == null) return false;
        try {
            return canonical.equals(normalize(stored));
        } catch (FieldBusinessException notAnIu) {
            return false;
        }
    }

    public static String fingerprint(String input) {
        String value = normalize(input);
        if (value == null) return null;
        requireIndexKey();
        return BlindIndex.of(BlindIndex.Label.PATIENT_NATIONAL_ID, value);
    }

    public static List<String> candidates(String input) {
        String value = normalize(input);
        if (value == null) return List.of();
        requireIndexKey();
        return BlindIndex.candidates(BlindIndex.Label.PATIENT_NATIONAL_ID, value);
    }

    private static void requireIndexKey() {
        if (!BlindIndex.isConfigured()) throw new FieldBusinessException(FIELD, "patient.iu.unavailable");
    }

    public static String masked(String input) {
        String value = normalize(input);
        return value == null ? null : MASK + value.substring(8);
    }

    public static String formatted(String input) {
        String value = normalize(input);
        return value == null ? null : value.substring(0, 4) + " " + value.substring(4, 8) + " " + value.substring(8);
    }

    /** Reasons remain human-authored; identifier-like values never enter the audit payload. */
    public static String auditReason(String reason) {
        if (reason == null) return null;
        return redactNumbers(redactHashes(reason.replaceAll("[A-Za-z0-9_-]{1,32}\\.[A-Za-z0-9_-]{43}", "[redacted]"))).trim();
    }

    private static String redactHashes(String reason) {
        StringBuilder safe = new StringBuilder();
        int index = 0;
        while (index < reason.length()) {
            int start = index;
            while (index < reason.length() && isHex(reason.charAt(index))) index++;
            if (index - start >= 64) safe.append("[redacted]");
            else safe.append(reason, start, index);
            if (index < reason.length()) safe.append(reason.charAt(index++));
        }
        return safe.toString();
    }

    private static String redactNumbers(String reason) {
        StringBuilder safe = new StringBuilder();
        int index = 0;
        while (index < reason.length()) {
            if (!isDigit(reason.charAt(index))) {
                safe.append(reason.charAt(index++));
                continue;
            }
            int start = index;
            int digits = 0;
            int lastDigitEnd = index;
            while (index < reason.length() && (isDigit(reason.charAt(index)) || isSeparator(reason.charAt(index)))) {
                if (isDigit(reason.charAt(index++))) {
                    digits++;
                    lastDigitEnd = index;
                }
            }
            if (digits >= 12) {
                safe.append("[redacted]").append(reason, lastDigitEnd, index);
            } else {
                safe.append(reason, start, index);
            }
        }
        return safe.toString();
    }

    private static boolean isDigit(char character) {
        return character >= '0' && character <= '9';
    }

    private static boolean isHex(char character) {
        return isDigit(character) || (character >= 'a' && character <= 'f') || (character >= 'A' && character <= 'F');
    }

    private static boolean isSeparator(char character) {
        return Character.isWhitespace(character) || Character.isSpaceChar(character)
            || Character.getType(character) == Character.DASH_PUNCTUATION;
    }

    private static FieldBusinessException invalid() {
        return new FieldBusinessException(FIELD, "patient.iu.invalid");
    }
}

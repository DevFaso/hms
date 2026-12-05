package com.example.hms.utility;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * QA D5020 (class of D4152): an HL7 v2 message as the platform's integration console shows it to an administrator.
 * Every segment, identifier, code and status stays, so the operator can still see what crossed the wire and why
 * it failed; the observation's value (OBX-5), units (OBX-6), reference range (OBX-7), abnormal flags (OBX-8) and
 * the free-text comments (NTE-3) are replaced by {@link #MASKED_FIELD}.
 *
 * <p>A text that is not a readable HL7 message (no {@code MSH} header) is withheld whole: nothing in it can be
 * told apart from a value.
 */
public final class Hl7ObservationValueMask {

    /** What stands in a masked field. */
    public static final String MASKED_FIELD = "***";

    /** What stands for a whole text that is not a readable HL7 message. */
    public static final String WITHHELD = "[" + MASKED_FIELD + "]";

    private static final Pattern SEGMENT_BREAK = Pattern.compile("\r\n|\r|\n");

    private Hl7ObservationValueMask() {
    }

    public static String mask(String payload) {
        if (payload == null || payload.isEmpty()) {
            return payload;
        }
        int start = payload.indexOf("MSH");
        // MSH-1 (the field separator) is the character right after "MSH"; MSH-2 follows it.
        if (start < 0 || payload.length() < start + 4 || !payload.substring(0, start).isBlank()) {
            return WITHHELD;
        }
        char separator = payload.charAt(start + 3);
        if (Character.isLetterOrDigit(separator) || Character.isWhitespace(separator)) {
            return WITHHELD;
        }
        StringBuilder out = new StringBuilder(payload.length());
        Matcher breaks = SEGMENT_BREAK.matcher(payload);
        int from = 0;
        while (breaks.find()) {
            out.append(maskSegment(payload.substring(from, breaks.start()), separator)).append(breaks.group());
            from = breaks.end();
        }
        out.append(maskSegment(payload.substring(from), separator));
        return out.toString();
    }

    private static String maskSegment(String segment, char separator) {
        String trimmed = segment.stripLeading();
        if (trimmed.startsWith("OBX" + separator)) {
            return maskFields(segment, separator, 5, 6, 7, 8);
        }
        if (trimmed.startsWith("NTE" + separator)) {
            return maskFields(segment, separator, 3);
        }
        return segment;
    }

    /** Field n of a non-MSH segment sits at split index n (index 0 is the segment name). */
    private static String maskFields(String segment, char separator, int... fields) {
        String[] parts = segment.split(Pattern.quote(String.valueOf(separator)), -1);
        for (int field : fields) {
            if (field < parts.length && !parts[field].isEmpty()) {
                parts[field] = MASKED_FIELD;
            }
        }
        return String.join(String.valueOf(separator), parts);
    }
}

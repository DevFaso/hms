package com.example.hms.security;

import com.example.hms.exception.FieldBusinessException;

import java.text.Normalizer;
import java.util.List;
import java.util.Locale;

/**
 * The code a national health system knows a patient by: the one a referring health post writes on a
 * referral, and the one the desk types to find the record again.
 *
 * <p>Its official format is not settled, so none is checked: any text of {@value #MIN_LENGTH} to
 * {@value #MAX_LENGTH} characters is a code. Two codes are the same when they give the same text here:
 * blanks removed (a code is read aloud and copied in groups), letters upper-cased, compatibility forms
 * folded. Punctuation is kept: it may be part of the code.
 *
 * <p>Optional identity data. Never a lookup token in a URL, never logged, never printed whole in an
 * ordinary answer ({@link #masked}).
 */
public final class NationalHealthCode {
    public static final String FIELD = "nationalHealthCode";
    public static final int MIN_LENGTH = 4;
    public static final int MAX_LENGTH = 64;
    private static final String MASK = "•••• ";

    private NationalHealthCode() {
    }

    /**
     * The code as it is stored and compared; {@code null} for none (null or blank input, an explicit clear).
     *
     * @throws FieldBusinessException when the text cannot be a code (too short, too long, a control character)
     */
    public static String normalize(String input) {
        if (input == null) return null;
        String folded = Normalizer.normalize(input, Normalizer.Form.NFKC);
        StringBuilder value = new StringBuilder(folded.length());
        for (int i = 0; i < folded.length(); ) {
            int point = folded.codePointAt(i);
            i += Character.charCount(point);
            if (Character.isWhitespace(point) || Character.isSpaceChar(point)) continue;
            if (Character.isISOControl(point) || Character.getType(point) == Character.FORMAT) throw invalid();
            value.appendCodePoint(point);
        }
        if (value.isEmpty()) return null;
        String code = value.toString().toUpperCase(Locale.ROOT);
        int length = code.codePointCount(0, code.length());
        if (length < MIN_LENGTH || length > MAX_LENGTH) throw invalid();
        return code;
    }

    /** Whether {@code term} could be a code: what a search box holds is looked up as one only then. */
    public static boolean isCandidate(String term) {
        if (term == null || term.isBlank()) return false;
        try {
            return normalize(term) != null;
        } catch (FieldBusinessException notACode) {
            return false;
        }
    }

    /** Whether a stored value is the code {@code canonical} (a result of {@link #normalize}). */
    public static boolean matches(String canonical, String stored) {
        if (canonical == null || stored == null) return false;
        try {
            return canonical.equals(normalize(stored));
        } catch (FieldBusinessException notACode) {
            return false;
        }
    }

    /** The entries a lookup of this code reads, one per index key; none while no index key is configured. */
    public static List<String> candidates(String canonical) {
        if (canonical == null || !BlindIndex.isConfigured()) return List.of();
        return BlindIndex.candidates(BlindIndex.Label.PATIENT_HEALTH_CODE, canonical);
    }

    /** The end of the code only (at most four characters, never more than half of it), for ordinary answers. */
    public static String masked(String stored) {
        if (stored == null || stored.isBlank()) return null;
        String code = stored.trim();
        int length = code.codePointCount(0, code.length());
        int shown = Math.min(4, length / 2);
        return MASK + code.substring(code.offsetByCodePoints(0, length - shown));
    }

    /**
     * A reason typed by staff, without the code it is about: the code never enters an audit payload.
     * Every writing {@link #normalize} reads as the code is removed: in groups, in another case, in
     * compatibility forms.
     */
    public static String auditReason(String reason, String canonical) {
        if (reason == null) return null;
        return PatientNationalUniqueId.auditReason(redact(reason, canonical));
    }

    private static String redact(String reason, String canonical) {
        if (canonical == null || canonical.isEmpty()) return reason;
        String text = Normalizer.normalize(reason, Normalizer.Form.NFKC);
        // The reason as normalize() would read it, each character remembering the code point it came from.
        StringBuilder folded = new StringBuilder(text.length());
        List<int[]> origin = new java.util.ArrayList<>(text.length());
        for (int i = 0; i < text.length(); ) {
            int point = text.codePointAt(i);
            int next = i + Character.charCount(point);
            boolean skipped = Character.isWhitespace(point) || Character.isSpaceChar(point)
                || Character.isISOControl(point) || Character.getType(point) == Character.FORMAT;
            if (!skipped) {
                String upper = new String(Character.toChars(point)).toUpperCase(Locale.ROOT);
                for (int k = 0; k < upper.length(); k++) origin.add(new int[] {i, next});
                folded.append(upper);
            }
            i = next;
        }
        boolean[] hidden = new boolean[text.length()];
        boolean any = false;
        for (int at = folded.indexOf(canonical); at >= 0; at = folded.indexOf(canonical, at + 1)) {
            int from = origin.get(at)[0];
            int to = origin.get(at + canonical.length() - 1)[1];
            java.util.Arrays.fill(hidden, from, to, true);
            any = true;
        }
        if (!any) return text;
        StringBuilder safe = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            if (!hidden[i]) safe.append(text.charAt(i));
            else if (i == 0 || !hidden[i - 1]) safe.append("[redacted]");
        }
        return safe.toString();
    }

    private static FieldBusinessException invalid() {
        return new FieldBusinessException(FIELD, "patient.healthCode.invalid");
    }
}

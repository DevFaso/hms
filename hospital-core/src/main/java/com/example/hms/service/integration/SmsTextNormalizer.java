package com.example.hms.service.integration;

import java.text.Normalizer;
import java.util.Map;

/**
 * Brings an outgoing SMS body into a conservative GSM-7 subset ({@link #PROVEN_ACCENTED} plus printable ASCII) before any
 * provider sees it (QA D5800: « contactez l'hôpital » arrived as
 * « l'h?pital », because ô is not in the alphabet and the operator replaced
 * it).
 *
 * <p>GSM-7 itself lacks ô ê â î û ç ë ï œ, typographic quotes, the ellipsis,
 * non-breaking spaces and « »; and the gateway path was seen dropping even à
 * (see {@link #PROVEN_ACCENTED}). A character outside the allowed set becomes its closest GSM-7 form; anything not listed
 * falls to its NFD base letter, then to '?'. Allowed characters are
 * never touched, so URLs, codes and digits pass through unchanged.
 *
 * <p>The extension-table characters (^ { } [ ] ~ | and backslash) are valid but cost two
 * septets each; {@link #septets(String)} counts them so a caller can size a
 * message. Pure and idempotent; it never logs the text.
 */
public final class SmsTextNormalizer {

    /**
     * The only non-ASCII letters sent as they are. Evidence (dev, Ikoddi,
     * 2026-12-05): a real phone received « Connectez-vous a votre » for
     * « à votre » and « l'h?pital » for « l'hôpital », while « Médical » and
     * « résultat » arrived intact. GSM 03.38 lists à, so the gateway path does
     * not carry the whole alphabet; only é is proven. Widen this constant
     * once a device test shows more characters survive.
     */
    public static final String PROVEN_ACCENTED = "éÉ";

    /** ASCII characters that GSM-7 sends as escape + code: two septets each. */
    private static final String EXTENSION = "^{}\\[~]|";

    private static final Map<Integer, String> REPLACEMENTS = Map.ofEntries(
        Map.entry((int) 'œ', "oe"), Map.entry((int) 'Œ', "OE"),
        Map.entry((int) '’', "'"), Map.entry((int) '‘', "'"),
        Map.entry((int) '‚', ","), Map.entry((int) '′', "'"),
        Map.entry((int) '“', "\""), Map.entry((int) '”', "\""), Map.entry((int) '„', "\""),
        Map.entry((int) '«', "\""), Map.entry((int) '»', "\""),
        Map.entry((int) '…', "..."),
        Map.entry((int) '\u00A0', " "), Map.entry((int) '\u202F', " "), Map.entry((int) '\u2009', " "),
        Map.entry((int) '\u200B', ""), Map.entry((int) '\uFEFF', ""),
        Map.entry((int) '–', "-"), Map.entry((int) '—', "-"), Map.entry((int) '‑', "-"),
        Map.entry((int) '−', "-"),
        Map.entry((int) '`', "'"), Map.entry((int) '´', "'"),
        Map.entry((int) '•', "*"), Map.entry((int) '·', "."),
        Map.entry((int) '×', "x"), Map.entry((int) '÷', "/"),
        Map.entry((int) '°', "o"), Map.entry((int) '©', "(c)"), Map.entry((int) '®', "(R)"),
        Map.entry((int) '™', "TM"));

    private SmsTextNormalizer() {
    }

    /** The text in pure GSM-7 (basic or extension characters only); null stays null. */
    public static String normalize(String text) {
        if (text == null) {
            return null;
        }
        // Compose first: a decomposed e + combining acute is the proven é, not a stray mark.
        String composed = Normalizer.normalize(text, Normalizer.Form.NFC);
        StringBuilder out = new StringBuilder(composed.length() + 8);
        int i = 0;
        while (i < composed.length()) {
            int cp = composed.codePointAt(i);
            i += Character.charCount(cp);
            if (isGsm7(cp)) {
                out.appendCodePoint(cp);
                continue;
            }
            if (isCombiningMark(cp)) {
                continue;
            }
            String mapped = REPLACEMENTS.get(cp);
            if (mapped == null) {
                mapped = decomposedBase(cp);
            }
            out.append(mapped);
        }
        return out.toString();
    }

    /** True when every character of the text is in the GSM-7 basic or extension table. */
    public static boolean isGsm7(String text) {
        return text != null && text.codePoints().allMatch(SmsTextNormalizer::isGsm7);
    }

    /** Septets the text costs once sent (extension characters count two). */
    public static int septets(String text) {
        int total = 0;
        for (int i = 0; i < text.length(); i++) {
            total += EXTENSION.indexOf(text.charAt(i)) >= 0 ? 2 : 1;
        }
        return total;
    }

    private static boolean isGsm7(int cp) {
        if (cp == '\n' || cp == '\r') {
            return true;
        }
        if (cp >= 0x20 && cp <= 0x7E) {
            return cp != '`';
        }
        return cp <= 0xFFFF && PROVEN_ACCENTED.indexOf(cp) >= 0;
    }

    /** A combining mark left after composition (no base letter to attach to) is dropped, never sent as '?'. */
    private static boolean isCombiningMark(int cp) {
        int type = Character.getType(cp);
        return type == Character.NON_SPACING_MARK || type == Character.COMBINING_SPACING_MARK
            || type == Character.ENCLOSING_MARK;
    }

    /** The NFD base letter when the character is a letter plus accents that GSM-7 has; '?' otherwise. */
    private static String decomposedBase(int cp) {
        String decomposed = Normalizer.normalize(new String(Character.toChars(cp)), Normalizer.Form.NFD);
        StringBuilder base = new StringBuilder();
        for (int i = 0; i < decomposed.length(); ) {
            int part = decomposed.codePointAt(i);
            i += Character.charCount(part);
            if (Character.getType(part) == Character.NON_SPACING_MARK) {
                continue;
            }
            if (!isGsm7(part)) {
                return "?";
            }
            base.appendCodePoint(part);
        }
        return base.length() == 0 ? "?" : base.toString();
    }
}

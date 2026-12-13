package com.example.hms.utility;

import java.text.Normalizer;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * The reference of a role assignment: what the activation link carries ({@code ?assignment=...}) and what the
 * desk searches by. Not a secret (the one-time code is), but it travels inside an SMS, so it is written with
 * digits and unaccented capitals only (D-SMS-5): it used to be {@code HSP1-TN-202508181200-ABCD}, with the
 * hospital's code and the holder's initials as typed, so a code with a hyphen or an accented initial
 * ({@code É} became {@code %C3%89} in the link) put characters in the SMS that are not letters or digits.
 * Codes issued before keep working: they are looked up as stored.
 */
public final class AssignmentCodes {

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyyMMddHHmm");

    private AssignmentCodes() {
    }

    /**
     * {@code HSP1TN202508181200ABCD}: the hospital's code (or {@code scopeWhenNoHospital}), the holder's
     * initials, the minute and four random characters, each part reduced to {@code [A-Z0-9]}.
     *
     * @param random four characters of the caller's random source
     */
    public static String generate(String hospitalCode, String scopeWhenNoHospital, String firstName, String lastName,
                                  LocalDateTime now, String random) {
        String scope = alphanumeric(hospitalCode);
        if (scope.isEmpty()) {
            scope = alphanumeric(scopeWhenNoHospital);
        }
        return scope + initial(firstName) + initial(lastName) + TS.format(now) + alphanumeric(random);
    }

    private static String initial(String name) {
        String letters = alphanumeric(name);
        return letters.isEmpty() ? "X" : letters.substring(0, 1);
    }

    /** {@code value} in capitals without its accents, keeping only A-Z and 0-9. */
    static String alphanumeric(String value) {
        if (value == null) {
            return "";
        }
        String folded = Normalizer.normalize(value.trim(), Normalizer.Form.NFD).toUpperCase(Locale.ROOT);
        StringBuilder out = new StringBuilder(folded.length());
        for (int i = 0; i < folded.length(); i++) {
            char c = folded.charAt(i);
            if ((c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')) {
                out.append(c);
            }
        }
        return out.toString();
    }
}

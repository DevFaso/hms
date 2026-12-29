package com.example.hms.service.integration;

import com.example.hms.terminology.TerminologyCodes;
import java.util.Arrays;
import java.util.Optional;

/**
 * What a DHIS2 dataElement mapping can ask the export to send, beyond vaccination counts.
 *
 * <p>A mapping row names what it sends with a (system, code) pair, as it always did for vaccines
 * (CVX). The pairs below are the other things e-Keneya can count. Every one is a total for a
 * hospital and a period: never a patient row.
 *
 * <ul>
 *   <li>{@link #SYSTEM_INDICATOR} + a {@link Fixed} name: one figure per hospital and period;</li>
 *   <li>{@link #SYSTEM_DISEASE} + a key of {@code SurveillanceDiseases}: the cases of one listed
 *       disease, all its codes together, as the surveillance page counts them;</li>
 *   <li>{@link #SYSTEM_DIAGNOSIS} + an ICD-10 code: the diagnoses recorded with that code.</li>
 * </ul>
 */
public final class Dhis2Indicators {

    /** A figure with no code of its own: the mapping's code is a {@link Fixed} name. */
    public static final String SYSTEM_INDICATOR = "urn:e-keneya:dhis2:indicator";

    /** A listed disease of the surveillance page: the mapping's code is its key (for example MALARIA). */
    public static final String SYSTEM_DISEASE = "urn:e-keneya:dhis2:surveillance-disease";

    /** A diagnosis by its ICD-10 code. */
    public static final String SYSTEM_DIAGNOSIS = TerminologyCodes.SYSTEM_ICD10;

    /** The figures counted once per hospital and period. Each is documented in docs/dhis2-adx.md. */
    public enum Fixed {
        /** Visits received: the figure of the "visits per hospital" chart. */
        CONSULTATIONS,
        /** Deaths after a live birth: the figure of the mortality register's "Deaths" card. */
        DEATHS,
        /** Stillbirths, each counted once: the figure of the register's "Stillbirths recorded" card. */
        STILLBIRTHS,
        /** Deliveries recorded: one per birth episode, whatever the number of babies. */
        DELIVERIES;

        public static Optional<Fixed> of(String code) {
            if (code == null) {
                return Optional.empty();
            }
            final String wanted = code.strip();
            return Arrays.stream(values()).filter(f -> f.name().equals(wanted)).findFirst();
        }
    }

    /**
     * The one spelling an ICD-10 code is stored and compared under: trimmed, upper case, with its dot
     * after the category ("e119" and "E11.9" both give "E11.9"; "J18" stays "J18"). Anything else is
     * returned trimmed and upper-cased, for the validator to refuse.
     */
    public static String canonicalIcd10(String code) {
        if (code == null) {
            return "";
        }
        final String bare = code.strip().toUpperCase(java.util.Locale.ROOT).replace(".", "");
        return bare.length() > 3 ? bare.substring(0, 3) + "." + bare.substring(3) : bare;
    }

    private Dhis2Indicators() {
    }
}

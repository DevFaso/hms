package com.example.hms.utility;

import java.util.Locale;

/** A display projection of a recorded elapsed duration. Does not recalculate its clinical anchor. */
public final class DisplayDurations {
    private DisplayDurations() { }

    public static String minutes(long minutes, Locale locale) {
        long total = Math.max(0, minutes);
        if (total >= 48 * 60) {
            String day = locale != null && "fr".equals(locale.getLanguage()) ? "j" : "d";
            return (total / 1440) + " " + day + " " + ((total % 1440) / 60) + " h";
        }
        if (total >= 60) return (total / 60) + " h " + (total % 60) + " min";
        return total + " min";
    }
}

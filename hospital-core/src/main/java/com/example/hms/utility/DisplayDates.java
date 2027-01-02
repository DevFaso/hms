package com.example.hms.utility;

import org.jspecify.annotations.Nullable;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.Locale;

/**
 * QA D1234 class (round 24): the one place the server writes a date or a time
 * that a person reads inside a sentence it composed - a refusal, a CDS card, a
 * check reason. The early-dose refusal printed {@code dd/MM HH:mm} in every
 * language, so "02/11 00:28" read as 11 February to an English reader, and
 * the French sentence said "administrée à 02/11". Every such text now takes
 * the reader's own way of writing a date (CLDR, through {@link FormatStyle}):
 * "2 nov. 2026, 00:28", "Nov 2, 2026, 12:28 AM", "2 nov 2026, 0:28".
 *
 * <p>The caller passes a wall-clock value: a server time is first moved to the
 * hospital's clock with {@link HospitalTime}. A missing value reads "—".
 * The numbers' sibling is {@link DisplayNumbers}; {@code RefusalDateFormatGuardTest}
 * fails on a day-month pattern, or a date handed raw to a refusal, anywhere else.
 */
public final class DisplayDates {

    private static final String NONE = "—";

    private DisplayDates() {
    }

    /** A date and a time in the request's language. */
    public static String dateTime(@Nullable LocalDateTime wallClock) {
        return dateTime(wallClock, DisplayNumbers.requestLocale());
    }

    /**
     * A date and a time in {@code locale}: the medium date, a comma, the short
     * time ("2 nov. 2026, 07:28", "Nov 2, 2026, 7:28 AM", "2 nov 2026, 7:28").
     *
     * <p>QA D1266 (round 26): the JDK's French date-time pattern glues the two
     * with a bare space ("2 nov. 2026 07:28") where English and Spanish put a
     * comma, so a French refusal or card read the time as part of the year. The
     * two halves are joined here, the same way in every language; English and
     * Spanish read exactly as before.
     */
    public static String dateTime(@Nullable LocalDateTime wallClock, Locale locale) {
        return joined(wallClock, FormatStyle.MEDIUM, locale);
    }

    /** A date and a time in the request's language, the date written short ("02/11/2026, 07:28"). */
    public static String shortDateTime(@Nullable LocalDateTime wallClock) {
        return shortDateTime(wallClock, DisplayNumbers.requestLocale());
    }

    /** A date and a time in {@code locale}, the date written short: a register row, a PDF stamp. */
    public static String shortDateTime(@Nullable LocalDateTime wallClock, Locale locale) {
        return joined(wallClock, FormatStyle.SHORT, locale);
    }

    private static String joined(@Nullable LocalDateTime wallClock, FormatStyle dateStyle, Locale locale) {
        if (wallClock == null) {
            return NONE;
        }
        return ordinal(wallClock.format(DateTimeFormatter.ofLocalizedDate(dateStyle).withLocale(locale)),
            wallClock.getDayOfMonth(), dateStyle, locale) + ", "
            + wallClock.format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale));
    }

    /** A calendar day in the request's language. */
    public static String date(@Nullable LocalDate day) {
        return date(day, DisplayNumbers.requestLocale());
    }

    /** A calendar day in {@code locale} (the medium style: "2 nov. 2026", "Nov 2, 2026"). */
    public static String date(@Nullable LocalDate day, Locale locale) {
        if (day == null) {
            return NONE;
        }
        return ordinal(day.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)),
            day.getDayOfMonth(), FormatStyle.MEDIUM, locale);
    }

    /** A calendar day in the request's language, the month in full. */
    public static String longDate(@Nullable LocalDate day) {
        return longDate(day, DisplayNumbers.requestLocale());
    }

    /**
     * A calendar day in {@code locale}, the month in full ("2 novembre 2026",
     * "November 2, 2026"): a letter, a certificate, a prescription.
     *
     * <p>QA r129 B-02: the PDFs and the e-mails built their own JDK formatter,
     * so the first of a month read "1 janv. 2027" there and "1er janv." in the
     * rest of the product. {@code DisplayDateFormatGuardTest} now fails on a
     * localized date formatter anywhere but here.
     */
    public static String longDate(@Nullable LocalDate day, Locale locale) {
        if (day == null) {
            return NONE;
        }
        return ordinal(day.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(locale)),
            day.getDayOfMonth(), FormatStyle.LONG, locale);
    }

    private static String ordinal(String date, int day, FormatStyle style, Locale locale) {
        return day == 1 && style != FormatStyle.SHORT && "fr".equals(locale.getLanguage())
            ? date.replaceFirst("^1 ", "1er ") : date;
    }

    /** A time of day in the request's language. */
    public static String time(@Nullable LocalTime time) {
        return time(time, DisplayNumbers.requestLocale());
    }

    /** A time of day in {@code locale} (the short style: "00:28", "12:28 AM"). */
    public static String time(@Nullable LocalTime time, Locale locale) {
        if (time == null) {
            return NONE;
        }
        return time.format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale));
    }
}

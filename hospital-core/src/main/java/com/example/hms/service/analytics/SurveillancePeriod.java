package com.example.hms.service.analytics;

import com.example.hms.payload.dto.analytics.MorbidityDashboardDTO.PeriodType;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.IsoFields;
import java.time.temporal.TemporalAdjusters;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * QA D4087 (r82): the period the surveillance page counts: a calendar month, or an ISO week
 * (Monday 00:00 to the next Monday, exclusive), the unit epidemiological reporting uses.
 *
 * @param type  month or week
 * @param label {@code yyyy-MM} or {@code yyyy-Www}
 * @param from  first instant counted
 * @param to    first instant not counted
 */
public record SurveillancePeriod(PeriodType type, String label, LocalDateTime from, LocalDateTime to) {

    private static final DateTimeFormatter MONTH_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM");
    private static final Pattern WEEK = Pattern.compile("^(\\d{4})-W(\\d{2})$");

    public static SurveillancePeriod ofMonth(YearMonth month) {
        return new SurveillancePeriod(PeriodType.MONTH, month.format(MONTH_FORMAT),
            month.atDay(1).atStartOfDay(), month.plusMonths(1).atDay(1).atStartOfDay());
    }

    /** The ISO week of {@code day}. */
    public static SurveillancePeriod weekOf(LocalDate day) {
        LocalDate monday = day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        int year = monday.get(IsoFields.WEEK_BASED_YEAR);
        int week = monday.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR);
        return new SurveillancePeriod(PeriodType.WEEK, String.format(Locale.ROOT, "%04d-W%02d", year, week),
            monday.atStartOfDay(), monday.plusWeeks(1).atStartOfDay());
    }

    /**
     * Parses {@code yyyy-Www}.
     *
     * @throws DateTimeParseException when it is not an existing ISO week
     */
    public static SurveillancePeriod parseWeek(String text) {
        Matcher matcher = WEEK.matcher(text == null ? "" : text.strip().toUpperCase(Locale.ROOT));
        if (!matcher.matches()) {
            throw new DateTimeParseException("not an ISO week", String.valueOf(text), 0);
        }
        int year = Integer.parseInt(matcher.group(1));
        int week = Integer.parseInt(matcher.group(2));
        // The 4th of January is always in week 1 of its week-based year.
        LocalDate anchor = LocalDate.of(year, 1, 4);
        long weeksInYear = anchor.range(IsoFields.WEEK_OF_WEEK_BASED_YEAR).getMaximum();
        if (week < 1 || week > weeksInYear) {
            throw new DateTimeParseException("no such ISO week", text, 0);
        }
        return weekOf(anchor.with(IsoFields.WEEK_OF_WEEK_BASED_YEAR, week));
    }
}

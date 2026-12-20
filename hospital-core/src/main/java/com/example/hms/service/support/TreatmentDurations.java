package com.example.hms.service.support;

import com.example.hms.utility.MessageUtil;

import java.text.Normalizer;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * QA R108-03: a treatment duration is shown with its unit, in the reader's language. A portal prescription read
 * « Durée du traitement : 3 »: the order's {@code duration} is free text, the prescriber typed a bare count, and
 * every screen and printed page showed it as stored. This is the one reading and the one display of that text on
 * the server; the portal's twin is {@code hospital-portal/src/app/shared/treatment-duration.ts} (same unit words).
 *
 * <ul>
 *   <li>« 5 jours », "2 weeks", « 1 mes », « 10 j » are a count and a unit, shown as « 5 jours » / "5 days" /
 *       « 5 días » in the reader's language ({@link #label}).</li>
 *   <li>A bare count (« 3 ») has no unit; nothing says which one was meant, so it is shown as
 *       « 3 (unité non précisée) », never guessed. A new order cannot be written that way
 *       ({@link #isUnitless}: {@code @TreatmentDurationUnit} on create, the edit and the order-set editor).</li>
 *   <li>Anything else (« en continu », « jusqu'à nouvel ordre ») is the prescriber's own wording, shown as written.</li>
 * </ul>
 *
 * {@code TreatmentDurationDisplayGuardTest} holds every read of a prescription's duration to this class or to an
 * allowlist entry saying why the raw text is right there (a digest, a parser, the FHIR narrative).
 */
public final class TreatmentDurations {

    /** The refusal of a duration written without its unit. */
    public static final String UNIT_REQUIRED_KEY = "prescription.duration.unitRequired";

    /** The units a duration is written in. */
    public enum Unit { HOUR, DAY, WEEK, MONTH, YEAR }

    /** A count and its unit. */
    public record Parsed(int count, Unit unit) {
    }

    private static final Pattern COUNT_AND_UNIT = Pattern.compile("^(\\d{1,4})\\s*([a-z]{1,10})\\.?$");
    /** A count with no unit: whole or decimal, any length, a leading zero optional (« 3 », "2.5", ".5", "1.0000"). */
    private static final Pattern BARE_COUNT = Pattern.compile("^(?:\\d+(?:[.,]\\d+)?|[.,]\\d+)$");
    /*
     * The course's end comes only from an allowlist (review of #1711): the whole text must be one length and nothing
     * that could change it. "N unit" alone ({@link #parse}), or "for / pendant / durante N unit", then only when to
     * take it (with meals, in the morning, at night, before food), then at most a whole-course stop ("then stop",
     * « puis arrêter »). Anything else - a condition ("if", "unless", "but"), a second count, a frequency, a later
     * phase, treatment said to go on - gives no end: the medicine stays active and its duration shows as written.
     * Each step below is one bounded alternation read where the last one stopped, so nothing backtracks across steps.
     * The portal's courseDays (shared/treatment-duration.ts) reads the same; both tests read
     * treatment-duration.cases.json.
     */
    /**
     * The course length opening the text: « pendant 3 mois », "for 7 days", « durante 2 semanas ». Without "for" a
     * count ends only when a whole-course stop closes the text ("7 days with meals then stop"); "7 days with meals"
     * alone may be a dosing note, so it gives no end.
     */
    private static final Pattern COURSE_HEAD = Pattern.compile(
        "(?:(for|pendant|durante|during)\\s+(?:(?:the|les|los|las)\\s+)?)?(\\d{1,4})\\s*([a-z]{1,10})\\b");
    /**
     * One dosing rhythm before a marked course ("every 8 hours for 7 days", « 3 fois par jour pendant 7 jours »,
     * "twice daily for 7 days"): every N hours (group 1), or so many times a day. Nothing else may stand before the
     * course: "every 2 days", "3 days per week", "quarterly" give no end. An interval must be shorter than the course;
     * a times-a-day rhythm is a frequency and is not compared with it (#1711 Low: "twice daily for 1 day" ends).
     */
    private static final Pattern DOSING_RHYTHM = Pattern.compile("(?:"
        + "(?:every|toutes les|tous les|cada)\\s+(\\d{1,4})\\s*(?:h|hr|hrs|hours?|heures?|horas?)"
        + "|(?:(?:0?[1-9]|[1-9]\\d|one|two|three|four|une|deux|trois|quatre|una|dos|tres|cuatro)\\s+(?:times?|fois|veces|vez)"
        + "|once|twice|thrice)\\s+(?:(?:a|per|par|al|por)\\s+(?:day|jour|dia)|daily)"
        + "|daily|par jour|al dia|por dia"
        + ")\\b(?:\\s*[,;]\\s*|\\s+)");
    /** What may stand between two parts: a comma or a space, and "and" / « et » / « y ». */
    private static final String SEP = "(?:\\s*[,;]\\s*|\\s+)(?:(?:and|et|y)\\s+)?";
    private static final String MEAL = "(?:meals?|food|eating|breakfast|lunch|dinner|supper|repas|manger"
        + "|petit dejeuner|dejeuner|diner|comidas?|alimentos?|comer|desayuno|almuerzo|cena)";
    /** When to take it: with or before a meal, a time of day, at night. It says nothing of how long. */
    private static final Pattern WHEN_TO_TAKE = Pattern.compile(SEP + "(?:"
        + "(?:with|during|before|after|avec|pendant|avant|apres|au cours|con|durante|antes|despues)"
        + "(?:\\s+(?:de|del|des|du))?(?:\\s+(?:a|an|the|each|every|les|le|la|chaque|las|los|el|cada))?\\s+" + MEAL
        + "|(?:(?:in|during) the\\s+)?(?:morning|evening)s?"
        + "|(?:at|before)\\s+(?:night|bedtime)"
        + "|(?:each|every|chaque|cada)\\s+(?:morning|evening|night|matin|soir|manana|tarde|noche)"
        + "|(?:le|au|du)\\s+(?:matin|soir|coucher)|la nuit|matin|soir"
        + "|(?:por|en)\\s+la\\s+(?:manana|tarde|noche)|al acostarse"
        + ")\\b");
    /** The whole course said to stop at its end: "then stop", « puis arrêter », « y luego suspender el tratamiento ». */
    private static final Pattern WHOLE_COURSE_STOP = Pattern.compile(SEP
        + "(?:(?:then|puis|ensuite|luego|despues|afterwards?)\\s+)?"
        + "(?:stop|discontinue|cease|arreter|arret|stopper|cesser|suspendre|detener|parar|suspender|interrumpir)"
        + "(?:\\s+(?:(?:the|le|el)\\s+)?(?:treatment|traitement|tratamiento|medication|medicament|medicamento))?"
        + "(?:\\s+(?:thereafter|afterwards?|ensuite|par la suite|despues|luego|posteriormente))?\\b");
    /** Nothing after the last part but a full stop. */
    private static final Pattern END = Pattern.compile("\\s*[.!]?\\s*");

    /** Every unit word read, accents removed, in EN, FR and ES (the portal's UNIT_WORDS lists the same). */
    private static final Map<String, Unit> UNIT_WORDS = Map.ofEntries(
        Map.entry("h", Unit.HOUR), Map.entry("hr", Unit.HOUR), Map.entry("hrs", Unit.HOUR),
        Map.entry("hour", Unit.HOUR), Map.entry("hours", Unit.HOUR), Map.entry("heure", Unit.HOUR),
        Map.entry("heures", Unit.HOUR), Map.entry("hora", Unit.HOUR), Map.entry("horas", Unit.HOUR),
        Map.entry("d", Unit.DAY), Map.entry("j", Unit.DAY), Map.entry("jr", Unit.DAY), Map.entry("jrs", Unit.DAY),
        Map.entry("day", Unit.DAY), Map.entry("days", Unit.DAY), Map.entry("jour", Unit.DAY),
        Map.entry("jours", Unit.DAY), Map.entry("dia", Unit.DAY), Map.entry("dias", Unit.DAY),
        Map.entry("w", Unit.WEEK), Map.entry("wk", Unit.WEEK), Map.entry("wks", Unit.WEEK),
        Map.entry("week", Unit.WEEK), Map.entry("weeks", Unit.WEEK), Map.entry("sem", Unit.WEEK),
        Map.entry("semaine", Unit.WEEK), Map.entry("semaines", Unit.WEEK), Map.entry("semana", Unit.WEEK),
        Map.entry("semanas", Unit.WEEK),
        Map.entry("mo", Unit.MONTH), Map.entry("month", Unit.MONTH), Map.entry("months", Unit.MONTH),
        Map.entry("mois", Unit.MONTH), Map.entry("mes", Unit.MONTH), Map.entry("meses", Unit.MONTH),
        Map.entry("y", Unit.YEAR), Map.entry("yr", Unit.YEAR), Map.entry("yrs", Unit.YEAR),
        Map.entry("year", Unit.YEAR), Map.entry("years", Unit.YEAR), Map.entry("an", Unit.YEAR),
        Map.entry("ans", Unit.YEAR), Map.entry("annee", Unit.YEAR), Map.entry("annees", Unit.YEAR),
        Map.entry("ano", Unit.YEAR), Map.entry("anos", Unit.YEAR));

    private TreatmentDurations() {
    }

    /** The count and unit of {@code text}, when it is written as one (« 5 jours », "2 weeks", « 10 j »). */
    public static Optional<Parsed> parse(String text) {
        if (text == null) {
            return Optional.empty();
        }
        Matcher m = COUNT_AND_UNIT.matcher(normalize(text));
        if (!m.matches()) {
            return Optional.empty();
        }
        Unit unit = UNIT_WORDS.get(m.group(2));
        return unit == null ? Optional.empty() : Optional.of(new Parsed(Integer.parseInt(m.group(1)), unit));
    }

    /**
     * How many days a course written as {@code text} lasts, for its end date: the same day counts as the portal's
     * {@code UNIT_DAYS} (a month 30, a year 365; hours none). Only a text that is one length and nothing that could
     * change it ends ({@link #COURSE_HEAD}); anything else gives no end, so the medicine stays active (QA R96-N5).
     */
    public static Optional<Integer> courseDays(String text) {
        if (text == null || text.isBlank()) {
            return Optional.empty();
        }
        Optional<Parsed> parsed = parse(text).or(() -> allowlistedCourse(normalize(text)));
        return parsed.flatMap(p -> {
            int days = days(p);
            return days <= 0 ? Optional.empty() : Optional.of(days);
        });
    }

    /**
     * The day a course written as {@code text} and started on {@code start} ends, on the calendar: the same reading
     * as {@link #courseDays} (the same texts end, the same give none), but a month or a year is a calendar month or
     * year, so a one-month course started on 31 January ends on the last day of February (review of #1711: a dated
     * medication history moved by up to three days when months became 30 days). Empty when either is missing or the
     * text gives no end.
     */
    public static Optional<java.time.LocalDate> courseEnd(java.time.LocalDate start, String text) {
        if (start == null || courseDays(text).isEmpty()) {
            return Optional.empty();
        }
        Parsed p = parse(text).or(() -> allowlistedCourse(normalize(text))).orElseThrow();
        return Optional.of(switch (p.unit()) {
            case HOUR -> start;
            case DAY -> start.plusDays(p.count());
            case WEEK -> start.plusWeeks(p.count());
            case MONTH -> start.plusMonths(p.count());
            case YEAR -> start.plusYears(p.count());
        });
    }

    /** The course length of a text of the allowlisted shape, read part by part; empty for any other text. */
    private static Optional<Parsed> allowlistedCourse(String folded) {
        int at = 0;
        boolean rhythmSeen = false;
        // "every N hours" is an interval; "twice daily", « 3 fois par jour » is a frequency, no interval (#1711 Low).
        long intervalHours = 0;
        Matcher rhythm = DOSING_RHYTHM.matcher(folded);
        if (rhythm.lookingAt()) {
            rhythmSeen = true;
            if (rhythm.group(1) != null) {
                intervalHours = Long.parseLong(rhythm.group(1));
                if (intervalHours <= 0) {
                    return Optional.empty();
                }
            }
            at = rhythm.end();
        }
        Matcher head = COURSE_HEAD.matcher(folded);
        if (!head.region(at, folded.length()).lookingAt()) {
            return Optional.empty();
        }
        Unit unit = UNIT_WORDS.get(head.group(3));
        if (unit == null) {
            return Optional.empty();
        }
        boolean marked = head.group(1) != null;
        Parsed course = new Parsed(Integer.parseInt(head.group(2)), unit);
        // A rhythm stands only before a marked course. An interval must be shorter than that course ("every 48 hours
        // for 2 days" gives no end); so many times a day is not compared with it ("twice daily for 1 day" ends).
        if (rhythmSeen && !marked) {
            return Optional.empty();
        }
        if (intervalHours > 0 && intervalHours >= 24L * days(course)) {
            return Optional.empty();
        }
        at = head.end();
        Matcher when = WHEN_TO_TAKE.matcher(folded);
        while (when.region(at, folded.length()).lookingAt()) {
            at = when.end();
        }
        Matcher stop = WHOLE_COURSE_STOP.matcher(folded);
        boolean stopped = stop.region(at, folded.length()).lookingAt();
        if (stopped) {
            at = stop.end();
        }
        return (marked || stopped) && END.matcher(folded).region(at, folded.length()).matches()
            ? Optional.of(course)
            : Optional.empty();
    }

    /** The days a count and unit cover (the portal's UNIT_DAYS); 0 for hours. */
    private static int days(Parsed p) {
        int perUnit = switch (p.unit()) {
            case HOUR -> 0;
            case DAY -> 1;
            case WEEK -> 7;
            case MONTH -> 30;
            case YEAR -> 365;
        };
        return p.count() * perUnit;
    }

    /** A duration written as a bare count (« 3 », "2.5"): which unit was meant is not said. */
    public static boolean isUnitless(Object text) {
        return text instanceof Number || (text instanceof String s && BARE_COUNT.matcher(spaced(s)).matches());
    }

    /**
     * The duration as the reader reads it: a count and unit in {@code locale} (the request's when null), a bare
     * count with « (unité non précisée) », other wording as written; null for none.
     */
    public static String label(String text, Locale locale) {
        if (text == null || text.isBlank()) {
            return null;
        }
        Optional<Parsed> parsed = parse(text);
        if (parsed.isPresent()) {
            int n = parsed.get().count();
            return switch (parsed.get().unit()) {
                case HOUR -> MessageUtil.resolve(locale, "treatment.duration.hours", n);
                case DAY -> MessageUtil.resolve(locale, "treatment.duration.days", n);
                case WEEK -> MessageUtil.resolve(locale, "treatment.duration.weeks", n);
                case MONTH -> MessageUtil.resolve(locale, "treatment.duration.months", n);
                case YEAR -> MessageUtil.resolve(locale, "treatment.duration.years", n);
            };
        }
        if (isUnitless(text)) {
            return MessageUtil.resolve(locale, "treatment.duration.unitMissing", spaced(text));
        }
        return spaced(text);
    }

    /** {@link #label(String, Locale)} in the request's language. */
    public static String label(String text) {
        return label(text, null);
    }

    /**
     * Every Unicode space (a pasted non-breaking « 5\u00a0jours », a narrow no-break space) as a plain one, trimmed:
     * Java's {@code \\s} and {@code strip()} miss them where the portal's JavaScript does not.
     */
    private static String spaced(String text) {
        // The same characters as the portal's spaced() (shared/treatment-duration.ts).
        // Any run of spaces reads as one (« every  other month »).
        return text.replaceAll("[\\p{Z}\\s\\u0085\\u200B\\uFEFF]+", " ").strip();
    }

    private static String normalize(String text) {
        String lower = spaced(text).toLowerCase(Locale.ROOT);
        return Normalizer.normalize(lower, Normalizer.Form.NFD).replaceAll("\\p{M}", "");
    }
}

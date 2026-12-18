package com.example.hms.service.support;

import com.example.hms.utility.MessageUtil;

import java.text.Normalizer;
import java.util.List;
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
    /**
     * The course's length said explicitly inside other wording: « pendant 3 mois », "for 7 days", « durante 2
     * semanas ». A whole count only (not the « 5 » of « 1.5 mois »). Wins over anything else in the text.
     */
    /** Any count and word: the candidates {@link #isCourseLength} keeps or drops. */
    private static final Pattern ANY_COUNT = Pattern.compile("(\\d{1,4})\\s*([a-z]{1,10})\\b");
    /** A frequency after the count (« 2 jours par semaine », "3 days per week"): a rhythm, not a length. */
    private static final Pattern FREQUENCY_AFTER =
        Pattern.compile("^\\s*(?:/|(?:par|per|a|por|x)\\b)");
    /** "every week" after a count: a frequency of the count only when that period is longer than its unit. */
    private static final Pattern RECURRENCE_AFTER =
        Pattern.compile("^\\s*(?:each|every|chaque|cada)\\s+(?:la\\s+|le\\s+|the\\s+)?([a-z]{1,10})\\b");
    /** An interval before the count (« every 2 days », « toutes les 6 h »): a rhythm, not a length. */
    private static final Pattern INTERVAL_BEFORE =
        Pattern.compile("(?:\\bevery|\\beach|\\btoutes les|\\btous les|\\bcada|\\bq)\\s*$");
    /**
     * A later phase (« pendant 3 jours puis 7 jours ») or a recurring course (« répéter », « renouveler », « cure »):
     * the whole treatment is not one length.
     */
    private static final Pattern CONTINUATION = Pattern.compile("\\b(?:puis|ensuite"
        // "after meals" is when to take it, not what follows the course.
        + "|(?:apres|after|despues)(?!\\s+(?:(?:the|a|an|les|le|la|un|une|los|las|una|de|del|each|every|chaque|cada)\\s+){0,3}(?:repas|meals?|food|eating|manger|comidas?|alimentos?|comer|desayuno|breakfast|lunch|dinner|supper|petit dejeuner|dejeuner|diner|cena|almuerzo|tetee?s?|feeds?|feeding)\\b)"
        + "|then|followed|thereafter|afterwards?|subsequently|par la suite|posteriormente|a continuacion|luego|seguido|repeter|repeat|repeated|renouveler|renouvelable|renew|renewable|repetir|renovar"
        + "|cycles?|ciclos?|cures?"
        // Alternation: one phase of a course that comes back (« un mois sur deux », "on alternate weeks").
        + "|altern\\w*|sur (?:deux|trois|quatre|\\d+)|uno? de cada|de cada (?:dos|tres|\\d+)"
        // Treatment said to go on (« continuer au long cours », "ongoing", « de por vida »).
        + "|(?:continu|poursui)\\w*(?!\\s+(?:pendant|for|durante|during)\\s+\\d)|long cours|a vie|for life|de por vida|lifelong|indefini\\w*|chroni\\w*"
        + "|cronic\\w*|ongoing|maintenance|entretien|mantenimiento|long[- ]term|largo plazo|until further notice"
        + "|nouvel ordre|nuevo aviso|permanent\\w*|sine die"
        // A stop left once the whole-course stops are set aside (CESSATION) stops part of the treatment.
        + "|stop|stopping|discontinue|discontinued|cease|arreter|arret|stopper|cesser|suspendre|detener|parar|suspender|interrumpir)\\b");
    /**
     * The whole course said to stop, at the end of a clause (« puis arrêter. », "stop thereafter", « luego suspender
     * el tratamiento »): no later phase, so its words are set aside before looking for one. "then stop the morning
     * dose" stops part of it, and is not set aside. As the portal's CESSATION.
     */
    private static final Pattern CESSATION = Pattern.compile(
        "\\b(?:(?:then|puis|ensuite|and|et|y|afterwards?|thereafter|luego|despues|a continuacion|posteriormente|par la suite)\\s+)?(?:stop|stopping|discontinue|discontinued|cease|arreter|arret|stopper|cesser|suspendre|detener|parar|suspender|interrumpir)\\b(?:\\s+(?:the\\s+|le\\s+|el\\s+)?(?:treatment|traitement|tratamiento|medication|medicament|medicamento))?(?:\\s+(?:thereafter|afterwards?|ensuite|par la suite|despues|luego|posteriormente))?(?=\\s*(?:[.,;:!?)]|$))"
        // A stop only on a condition ("stop sooner if a rash develops") keeps the course's own end: the stop and its
        // condition are set aside up to "otherwise" / « sinon » / « si no », so what follows them still reads.
        + "|\\b(?:stop|stopping|discontinue|discontinued|cease|arreter|stopper|cesser|suspendre|detener|parar|suspender|interrumpir)\\b(?:\\s+(?:sooner|earlier|early|plus tot|antes))?\\s+(?:if|si|en cas|en caso|in case|when|quand|lorsque|cuando|as soon as|des que)\\b(?:(?!\\b(?:otherwise|else|sinon|autrement|de lo contrario|si no|sino|then|puis|ensuite|luego|despues)\\b)[^.,;()])*");
    private static final Pattern COURSE_MARKER = Pattern.compile(
        "(?:^|\\s)(?:pendant|for|durante|during)\\s+(?:les\\s+|the\\s+|los\\s+|las\\s+)?(\\d{1,4})(?![.,]\\d)\\s*([a-z]{1,10})\\b");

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
     * {@code UNIT_DAYS} (a month 30, a year 365; hours none). Read as {@link #parse} reads it, else from an
     * explicit course length in the wording ({@link #COURSE_MARKER}). Other wording around a count (« 5 jours
     * puis réévaluer », « 2 jours par semaine ») gives no end: the course may go on (QA R96-N5), never a guess.
     */
    public static Optional<Integer> courseDays(String text) {
        if (text == null || text.isBlank()) {
            return Optional.empty();
        }
        // The portal's courseDays (shared/treatment-duration.ts) reads the same two steps; both tests share cases.
        Optional<Parsed> parsed = parse(text);
        if (parsed.isEmpty()) {
            // One explicit length, and nothing else in the wording that could be another phase: a taper, a later
            // phase (« puis 7 jours ») or a second length gives no end rather than the first.
            String folded = normalize(text);
            // The marked length must itself be that one length: « for 2 days per week over 6 weeks » marks a
            // frequency, so it gives no end.
            Matcher m = COURSE_MARKER.matcher(folded);
            List<Parsed> lengths = new java.util.ArrayList<>();
            List<Integer> at = new java.util.ArrayList<>();
            while (m.find()) {
                Unit unit = UNIT_WORDS.get(m.group(2));
                if (unit != null) {
                    lengths.add(new Parsed(Integer.parseInt(m.group(1)), unit));
                    at.add(m.start(1));
                }
            }
            List<Integer> courseCounts = courseLengths(folded);
            // An interval at least as long as the course (« pendant 5 jours, toutes les 4 semaines ») repeats the
            // course: no end. A shorter one is dosing inside it (« every 2 days for 10 days »).
            if (lengths.size() == 1 && courseCounts.equals(at)
                    && !CONTINUATION.matcher(CESSATION.matcher(folded).replaceAll(" ")).find()
                    && !unresolvedRecurrence(folded)
                    && longestRhythmHours(folded) <= 24L * days(lengths.get(0))
                    && longestRepeatHours(folded) < 24L * days(lengths.get(0))) {
                parsed = Optional.of(lengths.get(0));
            }
        }
        return parsed.flatMap(p -> {
            int days = days(p);
            return days <= 0 ? Optional.empty() : Optional.of(days);
        });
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

    /** An interval without a count: « tous les mois », « chaque semaine », "every month", « cada mes ». */
    private static final Pattern UNIT_INTERVAL = Pattern.compile(
        "\\b(?:tous les|toutes les|chaque|every|each|cada|todos los|todas las)\\s+([a-z]{1,10})\\b");
    /**
     * A rate per period anywhere in the wording, whatever stands before it: « par mois », "per month", « por mes »,
     * "a month", « /semaine » (« pendant 5 jours consécutifs par mois »).
     */
    private static final Pattern PER_PERIOD = Pattern.compile(
        "(?:\\b(?:par|per|por|al|a)\\s+(?:la\\s+|le\\s+|el\\s+|the\\s+)?|/\\s*)([a-z]{1,10})\\b");
    /** An interval said as one word, in days (« mensuel », "monthly", « semanal »). */
    private static final Map<String, Integer> INTERVAL_WORDS = Map.ofEntries(
        Map.entry("daily", 1), Map.entry("quotidien", 1), Map.entry("quotidienne", 1), Map.entry("diario", 1),
        Map.entry("diaria", 1), Map.entry("weekly", 7), Map.entry("hebdomadaire", 7), Map.entry("semanal", 7),
        Map.entry("monthly", 30), Map.entry("mensuel", 30), Map.entry("mensuelle", 30), Map.entry("mensual", 30),
        Map.entry("yearly", 365), Map.entry("annual", 365), Map.entry("annuel", 365), Map.entry("annuelle", 365),
        Map.entry("anual", 365),
        // Longer or shorter periods said as one word (« trimestriel », "quarterly", « quincenal »).
        Map.entry("fortnightly", 14),
        Map.entry("biweekly", 14),
        Map.entry("quincenal", 15),
        Map.entry("quincenales", 15),
        Map.entry("bimensuel", 15),
        Map.entry("bimensuelle", 15),
        Map.entry("bimensuels", 15),
        Map.entry("bimensuelles", 15),
        Map.entry("bimensual", 15),
        Map.entry("bimensuales", 15),
        Map.entry("bimonthly", 60),
        Map.entry("bimestriel", 60),
        Map.entry("bimestrielle", 60),
        Map.entry("bimestriels", 60),
        Map.entry("bimestrielles", 60),
        Map.entry("bimestral", 60),
        Map.entry("bimestrales", 60),
        Map.entry("quarterly", 90),
        Map.entry("trimestriel", 90),
        Map.entry("trimestrielle", 90),
        Map.entry("trimestriels", 90),
        Map.entry("trimestrielles", 90),
        Map.entry("trimestral", 90),
        Map.entry("trimestrales", 90),
        Map.entry("semiannual", 180),
        Map.entry("semiannually", 180),
        Map.entry("biannual", 180),
        Map.entry("biannually", 180),
        Map.entry("semestriel", 180),
        Map.entry("semestrielle", 180),
        Map.entry("semestriels", 180),
        Map.entry("semestrielles", 180),
        Map.entry("semestral", 180),
        Map.entry("semestrales", 180),
        Map.entry("annually", 365));
    private static final Pattern WORD = Pattern.compile("[a-z]+");
    /** What follows a recurrence word (« toutes les deux semaines », "every other", « cada tres meses »). */
    private static final Pattern RECURRENCE = Pattern.compile(
        "\\b(?:tous les|toutes les|chaque|every|each|cada|todos los|todas las)\\s+(\\S+)(?:\\s+(\\S+))?");
    /** A time of day or a meal after a recurrence word: a dosing time, not an interval (« chaque matin »). */
    private static final java.util.Set<String> DOSING_TIMES = java.util.Set.of("matin", "matins", "soir", "soirs",
        "midi", "nuit", "nuits", "repas", "morning", "mornings", "evening", "evenings", "night", "nights", "noon",
        "meal", "meals", "manana", "tarde", "noche", "noches", "comida", "comidas");

    /**
     * A recurrence whose interval this reader cannot resolve (« toutes les deux semaines », a spelled-out count):
     * the course may repeat on a rhythm we cannot measure, so no end is inferred (review of #1711).
     */
    private static boolean unresolvedRecurrence(String folded) {
        Matcher m = RECURRENCE.matcher(folded);
        while (m.find()) {
            String first = m.group(1).replaceAll("[^a-z0-9]", "");
            String second = m.group(2) == null ? "" : m.group(2).replaceAll("[^a-z0-9]", "");
            boolean resolved = isPeriod(first) || DOSING_TIMES.contains(first)
                || ("other".equals(first) && isPeriod(second))
                || (first.matches("\\d{1,4}") && isPeriod(second))
                || first.matches("\\d{1,4}[a-z]{1,3}");
            if (!resolved) {
                return true;
            }
        }
        // A rate whose period we do not know (« une fois par saison »): no end either.
        Matcher rate = RATE_PERIOD.matcher(folded);
        while (rate.find()) {
            if (!isPeriod(rate.group(1)) && !DOSING_TIMES.contains(rate.group(1))) {
                return true;
            }
        }
        return false;
    }

    /** « N fois par X », "N times a/per X", « N vez(es) al/por X »: X must be a period we can measure. */
    private static final Pattern RATE_PERIOD = Pattern.compile(
        "\\b(?:fois|times?|vez|veces)\\s+(?:par|per|a|al|por|each|every)\\s+(?:la\\s+|le\\s+|el\\s+|the\\s+)?([a-z]+)");
    /** Periods longer than a unit word names, in days (the portal's PERIOD_WORDS). */
    private static final Map<String, Integer> PERIOD_WORDS = Map.ofEntries(
        Map.entry("quinzaine", 14), Map.entry("quinzaines", 14), Map.entry("fortnight", 14),
        Map.entry("fortnights", 14), Map.entry("quincena", 15), Map.entry("quincenas", 15),
        Map.entry("bimestre", 60), Map.entry("bimestres", 60), Map.entry("trimestre", 90),
        Map.entry("trimestres", 90), Map.entry("quarter", 90), Map.entry("quarters", 90),
        Map.entry("semestre", 180), Map.entry("semestres", 180), Map.entry("semester", 180),
        Map.entry("semesters", 180));

    /** A word naming a period: a unit word (hours included) or a longer period (« trimestre »). */
    private static boolean isPeriod(String word) {
        return UNIT_WORDS.containsKey(word) || PERIOD_WORDS.containsKey(word);
    }

    /** The days a period word covers: a unit word (« mois », "week") or a longer period (« trimestre »); 0 else. */
    private static int periodDays(String word) {
        Unit unit = UNIT_WORDS.get(word);
        return unit != null ? days(new Parsed(1, unit)) : PERIOD_WORDS.getOrDefault(word, 0);
    }

    /**
     * The longest interval written in the wording, in days; 0 for none: a counted one (« toutes les 4 semaines »),
     * one without a count (« tous les mois », "every month") or one word ("monthly", « mensuel »). The portal's
     * longestRhythmHours and longestRepeatHours read the same.
     */
    private static final Pattern EVERY_OTHER = Pattern.compile("\\bevery other ([a-z]{1,10})\\b");

    /**
     * The longest dosing rhythm said without a count, in hours: « tous les jours », "daily", « par semaine ». It may
     * equal the course ("twice daily for 1 day"): a course is not repeated by its own dosing.
     */
    private static long longestRhythmHours(String folded) {
        long longest = 0;
        Matcher bare = UNIT_INTERVAL.matcher(folded);
        while (bare.find()) {
            longest = Math.max(longest, 24L * periodDays(bare.group(1)));
        }
        Matcher per = PER_PERIOD.matcher(folded);
        while (per.find()) {
            longest = Math.max(longest, 24L * periodDays(per.group(1)));
        }
        Matcher word = WORD.matcher(folded);
        while (word.find()) {
            longest = Math.max(longest, 24L * INTERVAL_WORDS.getOrDefault(word.group(), 0));
        }
        return longest;
    }

    /**
     * The longest counted interval, in hours: "every 72 hours", « toutes les 4 semaines », "every other week". It
     * must be shorter than the course: as long or longer, it repeats the course (« pendant 5 jours, tous les 5 jours »).
     */
    private static long longestRepeatHours(String folded) {
        long longest = 0;
        // "every other day" is every two days, "every other week" every two weeks.
        Matcher other = EVERY_OTHER.matcher(folded);
        while (other.find()) {
            long hours = UNIT_WORDS.get(other.group(1)) == Unit.HOUR ? 1 : 24L * periodDays(other.group(1));
            longest = Math.max(longest, 2 * hours);
        }
        Matcher m = ANY_COUNT.matcher(folded);
        while (m.find()) {
            // Counted in hours: "every 72 hours" is three days, longer than a two-day course.
            long hours = UNIT_WORDS.get(m.group(2)) == Unit.HOUR ? 1 : 24L * periodDays(m.group(2));
            if (hours > 0 && INTERVAL_BEFORE.matcher(folded.substring(0, m.start())).find()) {
                longest = Math.max(longest, Long.parseLong(m.group(1)) * hours);
            }
        }
        return longest;
    }

    /** Where the counts that read as a length start (not hours, not a frequency, not an interval). */
    private static List<Integer> courseLengths(String folded) {
        Matcher m = ANY_COUNT.matcher(folded);
        List<Integer> starts = new java.util.ArrayList<>();
        while (m.find()) {
            Unit unit = UNIT_WORDS.get(m.group(2));
            String after = folded.substring(m.end());
            boolean rhythm = unit == Unit.HOUR
                || FREQUENCY_AFTER.matcher(after).find()
                || (unit != null && frequencyOf(after, unit))
                || INTERVAL_BEFORE.matcher(folded.substring(0, m.start())).find();
            if (unit != null && !rhythm) {
                starts.add(m.start(1));
            }
        }
        return starts;
    }

    /**
     * « 3 jours chaque semaine », "3 days every week": a frequency, since a week is longer than a day. "every day",
     * "every morning", "every other day" or "every 8 hours" after a course is its dosing, not a frequency of it.
     */
    private static boolean frequencyOf(String after, Unit unit) {
        Matcher m = RECURRENCE_AFTER.matcher(after);
        return m.find() && periodDays(m.group(1)) > days(new Parsed(1, unit));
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

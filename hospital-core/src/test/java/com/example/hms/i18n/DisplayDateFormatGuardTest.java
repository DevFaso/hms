package com.example.hms.i18n;

import com.example.hms.utility.DisplayDates;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA D1234 (round 24): the early-dose refusal printed its times as
 * {@code dd/MM HH:mm} in every language - "02/11 00:28" reads as 11 February
 * to an English reader, and the French sentence said "administrée à 02/11".
 * Other refusals handed a {@code LocalDate} straight to the message, which
 * prints the ISO {@code 2026-11-02} in a French or Spanish sentence.
 *
 * <p>Every date or time a person reads in a server-composed sentence goes
 * through {@link DisplayDates} (the sibling of {@code DisplayNumbers}). This
 * reads the whole main tree for the two ways around it:
 * <ul>
 *   <li>a {@code DateTimeFormatter.ofPattern} with the day and the month in a
 *       fixed order ({@code dd/MM}, {@code MM/dd}, {@code d MMM}): the order
 *       and the month words are the reader's, never the code's. The ISO
 *       {@code yyyy-MM-dd} and compact machine tokens ({@code yyyyMMdd}) are
 *       not display formats and pass;</li>
 *   <li>a date or time value handed as an argument to a refusal or a resolved
 *       message - an exception constructor, {@code MessageUtil.resolve},
 *       {@code messageSource.getMessage}, {@code getLocalizedMessage},
 *       {@code NotificationText.of} - without {@code DisplayDates}: a
 *       date-typed getter ({@code getExpiresOn()}, {@code toLocalTime()}), or
 *       a local variable or field declared as a {@code java.time} type.</li>
 * </ul>
 * The FHIR package is outside: its texts are English OperationOutcomes by
 * convention, and its dates are FHIR instants.
 */
@DisplayName("A date in a server-composed sentence is written the reader's way (QA D1234)")
class DisplayDateFormatGuardTest {

    private static final Path MAIN_JAVA = Paths.get("src/main/java");

    /** A display pattern with the day and the month in a fixed order. */
    private static final Pattern DAY_MONTH_PATTERN = Pattern.compile(
        "ofPattern\\(\\s*\"([^\"]*(?:d{1,2}[/. ]M{1,4}|M{1,4}[/. ]d{1,2})[^\"]*)\"");

    /** Sites that parse typed input in both orders: reading, not writing. */
    private static final Map<String, String> PARSING_ONLY = Map.of(
        "com/example/hms/service/UserRoleHospitalAssignmentServiceImpl.java",
        "reads a bulk-import date the admin typed as dd/MM/yyyy or MM/dd/yyyy; never writes one");

    private static final Pattern MESSAGE_CALL = Pattern.compile(
        "(?:new\\s+(?:[a-z]\\w*+\\.)*+\\w*Exception|MessageUtil\\.resolve\\w*|messageSource\\.getMessage"
            + "|getLocalizedMessage|NotificationText\\.of|createNotification)\\s*+\\(");
    /**
     * QA D1710 (round 46): the stored arguments of an in-basket item, every one of them read by a person; the
     * first argument is not a key here, so none is skipped.
     */
    private static final Pattern ARGS_CALL = Pattern.compile("\\.(?:set)?(?:[Bb]ody|[Tt]itle)Args\\s*+\\(");
    /**
     * QA D1710: a day turned into its ISO text ({@code getEncounterDate().toLocalDate().toString()},
     * {@code String.valueOf(a.getAppointmentDate())}), which a helper then hands to a notice, an in-basket item
     * or an e-mail as a plain String the scans above cannot tell from a name.
     */
    private static final Pattern DATE_AS_ISO_TEXT = Pattern.compile(
        "\\.(?:get\\w*(?:Date|DateTime|At|On)\\(\\)(?:\\.toLocalDate\\(\\))?|toLocalDate\\(\\))\\.toString\\(\\)"
            // A timestamp's String.valueOf is a machine key (a signature payload, a change key), not a day.
            + "|String\\.valueOf\\(\\s*+(?:\\w++\\.)++get\\w*(?:Date|On)\\(\\)\\s*+\\)");
    /** A wire value: a DTO field or a JSON entry, ISO by the API's contract, read by code, not by a person. */
    private static final Pattern WIRE_VALUE = Pattern.compile("\\.set\\w++\\s*+\\(|\\.put\\s*+\\(");
    private static final Pattern DATE_GETTER = Pattern.compile(
        "\\.(?:get\\w*(?:Date|At|On|Time)|toLocalDate|toLocalTime)\\(\\)");
    private static final Pattern DATE_DECLARATION = Pattern.compile(
        "\\b(?:LocalDate|LocalDateTime|LocalTime|Instant|OffsetDateTime|ZonedDateTime)\\s++(\\w++)\\s*+[=;,)]");
    /** A comparison or computation on a date is not the date itself. */
    private static final Pattern NOT_A_DATE_VALUE = Pattern.compile(
        "\\.format\\(|isAfter|isBefore|isEqual|compareTo|==|!=|Duration|ChronoUnit|getYear|getMonth|getHour"
            + "|getMinute|getDayOf|toEpoch|until\\(");
    private static final Pattern OTHER_DECLARATION = Pattern.compile(
        "\\b([A-Z]\\w*+)(?:<[^<>;]*+>)?\\s++(\\w++)\\s*+[=;,)]");
    private static final Set<String> DATE_TYPES = Set.of(
        "LocalDate", "LocalDateTime", "LocalTime", "Instant", "OffsetDateTime", "ZonedDateTime");
    private static final Pattern JDK_DATE_TIME = Pattern.compile("ofLocalizedDateTime\\(");
    /**
     * QA r129 B-02: a date written with the JDK's own locale style ({@code ofLocalizedDate},
     * {@code appendLocalized}) reads "1 janv. 2027" on the first of a month in French.
     */
    private static final Pattern JDK_LOCALIZED_DATE = Pattern.compile("ofLocalizedDate\\(|appendLocalized\\(");
    private static final Pattern WRAPPED = Pattern.compile(
        "(?:DisplayDates\\.\\w++|NotificationLocalizer\\.date)\\s*+\\(");

    @Test
    @DisplayName("no display pattern fixes the order of the day and the month")
    void noFixedDayMonthPattern() throws IOException {
        List<String> found = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Map.Entry<String, String> file : mainSources().entrySet()) {
            Matcher m = DAY_MONTH_PATTERN.matcher(file.getValue());
            while (m.find()) {
                if (PARSING_ONLY.containsKey(file.getKey())) {
                    seen.add(file.getKey());
                } else {
                    found.add(file.getKey() + ":" + line(file.getValue(), m.start()) + " \"" + m.group(1) + "\"");
                }
            }
        }
        assertThat(found).as("Write the date with DisplayDates (the reader's order and words)").isEmpty();
        assertThat(seen).as("a parsing-only site was removed: delete its entry").containsExactlyInAnyOrderElementsOf(
            PARSING_ONLY.keySet());
    }

    @Test
    @DisplayName("no refusal or resolved message is handed a raw date or time")
    void noRawDateInAMessage() throws IOException {
        List<String> found = new ArrayList<>();
        for (Map.Entry<String, String> file : mainSources().entrySet()) {
            found.addAll(rawDates(file.getKey(), file.getValue()));
        }
        assertThat(found).as("Pass DisplayDates.date/time/dateTime(...) to the message, not the value").isEmpty();
    }

    @Test
    @DisplayName("the scans catch the D1234 shapes and pass the fixed ones")
    void scansCatchTheOldShapes() {
        assertThat(DAY_MONTH_PATTERN.matcher(
            "private static final DateTimeFormatter WALL_CLOCK = DateTimeFormatter.ofPattern(\"dd/MM HH:mm\");").find())
            .isTrue();
        assertThat(DAY_MONTH_PATTERN.matcher("DateTimeFormatter.ofPattern(\"MM/dd/yyyy\")").find()).isTrue();
        assertThat(DAY_MONTH_PATTERN.matcher("DateTimeFormatter.ofPattern(\"d MMM yyyy\")").find()).isTrue();
        assertThat(DAY_MONTH_PATTERN.matcher("DateTimeFormatter.ofPattern(\"yyyy-MM-dd HH:mm\")").find()).isFalse();
        assertThat(DAY_MONTH_PATTERN.matcher("DateTimeFormatter.ofPattern(\"yyyyMMdd\")").find()).isFalse();
        assertThat(DAY_MONTH_PATTERN.matcher("DateTimeFormatter.ofPattern(\"HH:mm\")").find()).isFalse();

        assertThat(rawDates("A.java",
            "throw new BusinessException(\"transfusion.unit.expired\", unit.getUnitNumber(), unit.getExpiresOn());"))
            .hasSize(1);
        assertThat(rawDates("A.java",
            "throw new BusinessException(\"reception.checkin.notToday\", String.valueOf(a.getAppointmentDate()));"))
            .hasSize(1);
        assertThat(rawDates("A.java", "LocalDate visitDate = x;\n"
            + "throw new BusinessException(\"program.visit\", visitDate);")).hasSize(1);
        assertThat(rawDates("A.java", "messageSource.getMessage(\"appointment.staff.unavailable\",\n"
            + "    new Object[]{staff.getId(), request.getAppointmentDate(), request.getStartTime()}, locale)"))
            .hasSize(2);
        assertThat(rawDates("A.java",
            "throw new BusinessException(\"transfusion.unit.expired\", unit.getUnitNumber(),\n"
                + "    com.example.hms.utility.DisplayDates.date(unit.getExpiresOn()));")).isEmpty();
        assertThat(rawDates("A.java", "throw new FieldBusinessException(F, KEY,\n"
            + "    DisplayDates.dateTime(HospitalTime.at(lastGiven.get(), hospital)));")).isEmpty();
        assertThat(rawDates("A.java", "throw new BusinessException(\"x\", rx.getId());")).isEmpty();
    }

    @Test
    @DisplayName("QA D1710: no notice, in-basket item or e-mail is handed the ISO text of a day")
    void noIsoDayInANotice() throws IOException {
        List<String> found = new ArrayList<>();
        for (Map.Entry<String, String> file : mainSources().entrySet()) {
            found.addAll(isoDayTexts(file.getKey(), file.getValue()));
        }
        assertThat(found)
            .as("Store NotificationLocalizer.date(day) (written the reader's way when read) or pass"
                + " DisplayDates.date(day, locale), never the day's ISO text (QA D1710)")
            .isEmpty();
    }

    @Test
    @DisplayName("QA D1710: the scans catch the round-46 shapes and pass the fixed ones")
    void scansCatchTheD1710Shapes() {
        assertThat(isoDayTexts("com/example/hms/service/A.java",
            "return e.getEncounterDate() != null ? e.getEncounterDate().toLocalDate().toString() : \"\";"))
            .hasSize(1);
        assertThat(isoDayTexts("com/example/hms/service/A.java",
            "String.valueOf(appointment.getAppointmentDate()),")).hasSize(1);
        assertThat(isoDayTexts("com/example/hms/service/A.java",
            "String appointmentDate = appointment.getAppointmentDate().toString();")).hasSize(1);
        assertThat(isoDayTexts("com/example/hms/service/A.java",
            "dto.setLastEncounterDate(e.getEncounterDate().toString());")).isEmpty();
        assertThat(isoDayTexts("com/example/hms/payload/dto/A.java",
            "row.getCreatedAt() != null ? row.getCreatedAt().toString() : null,")).isEmpty();
        assertThat(rawDates("A.java", "LocalDate day = x;\n"
            + ".bodyArgs(new Object[] {patientName, day})")).hasSize(1);
        assertThat(rawDates("A.java", "notificationService.createNotification(\"k\",\n"
            + "    new Object[]{a.getAppointmentDate(), b}, user, \"T\");")).hasSize(1);
        assertThat(rawDates("A.java", "LocalDate day = x;\n"
            + ".bodyArgs(new Object[] {patientName, NotificationLocalizer.date(day)})")).isEmpty();
    }

    @Test
    @DisplayName("QA D1266: no date-time is glued by the JDK's locale pattern outside DisplayDates")
    void noJdkGluedDateTime() throws IOException {
        List<String> found = new ArrayList<>();
        for (Map.Entry<String, String> file : mainSources().entrySet()) {
            if (file.getKey().endsWith("utility/DisplayDates.java")) {
                continue;
            }
            Matcher m = JDK_DATE_TIME.matcher(file.getValue());
            while (m.find()) {
                found.add(file.getKey() + ":" + line(file.getValue(), m.start()));
            }
        }
        assertThat(found)
            .as("French reads the JDK's date-time with no comma (\"2 nov. 2026 07:28\"): use DisplayDates.dateTime"
                + " or shortDateTime (QA D1266)")
            .isEmpty();
    }

    @Test
    @DisplayName("QA r129 B-02: no date is written with a JDK locale style outside DisplayDates")
    void noJdkLocalizedDateOutsideDisplayDates() throws IOException {
        List<String> found = new ArrayList<>();
        for (Map.Entry<String, String> file : mainSources().entrySet()) {
            if (file.getKey().endsWith("utility/DisplayDates.java")) {
                continue;
            }
            Matcher m = JDK_LOCALIZED_DATE.matcher(file.getValue());
            while (m.find()) {
                found.add(file.getKey() + ":" + line(file.getValue(), m.start()));
            }
        }
        assertThat(found)
            .as("The JDK writes the French first of a month \"1 janv. 2027\": use DisplayDates.date or"
                + " longDate, which write \"1er\" (QA r129 B-02)")
            .isEmpty();
        assertThat(JDK_LOCALIZED_DATE.matcher(
            "DateTimeFormatter date = DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(locale);").find())
            .isTrue();
        assertThat(JDK_LOCALIZED_DATE.matcher("new DateTimeFormatterBuilder().appendLocalized(FormatStyle.MEDIUM, null)")
            .find()).isTrue();
        assertThat(JDK_LOCALIZED_DATE.matcher("DisplayDates.longDate(day, locale)").find()).isFalse();
    }

    @Test
    @DisplayName("QA r129 B-02: French writes the first of a month \"1er\", and only the first")
    void theFirstOfAMonthIsOrdinalInFrenchOnly() {
        LocalDate first = LocalDate.of(2027, 1, 1);
        assertThat(DisplayDates.date(first, Locale.FRENCH)).isEqualTo("1er janv. 2027");
        assertThat(DisplayDates.longDate(first, Locale.FRENCH)).isEqualTo("1er janvier 2027");
        assertThat(DisplayDates.longDate(LocalDate.of(2027, 1, 11), Locale.FRENCH)).isEqualTo("11 janvier 2027");
        assertThat(DisplayDates.longDate(LocalDate.of(2027, 1, 21), Locale.FRENCH)).isEqualTo("21 janvier 2027");
        assertThat(DisplayDates.longDate(LocalDate.of(2027, 1, 31), Locale.FRENCH)).isEqualTo("31 janvier 2027");
        assertThat(DisplayDates.date(LocalDate.of(2027, 1, 31), Locale.FRENCH)).isEqualTo("31 janv. 2027");
        assertThat(DisplayDates.longDate(null, Locale.FRENCH)).isEqualTo("—");
        for (Locale unchanged : List.of(Locale.ENGLISH, Locale.forLanguageTag("es"))) {
            assertThat(DisplayDates.longDate(first, unchanged)).isEqualTo(first.format(
                java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.LONG)
                    .withLocale(unchanged)));
            assertThat(DisplayDates.date(first, unchanged)).isEqualTo(first.format(
                java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.MEDIUM)
                    .withLocale(unchanged)));
        }
    }

    @Test
    @DisplayName("QA D1266: French puts a comma before the time; English and Spanish read as before")
    void theDateAndTheTimeAreJoinedByACommaInEveryLanguage() {
        LocalDateTime at = LocalDateTime.of(2026, 11, 2, 7, 28);
        assertThat(DisplayDates.dateTime(at, Locale.FRENCH)).isEqualTo("2 nov. 2026, 07:28");
        assertThat(DisplayDates.shortDateTime(at, Locale.FRENCH)).isEqualTo("02/11/2026, 07:28");
        for (Locale unchanged : List.of(Locale.ENGLISH, Locale.forLanguageTag("es"))) {
            assertThat(DisplayDates.dateTime(at, unchanged)).isEqualTo(at.format(java.time.format.DateTimeFormatter
                .ofLocalizedDateTime(java.time.format.FormatStyle.MEDIUM, java.time.format.FormatStyle.SHORT)
                .withLocale(unchanged)));
            assertThat(DisplayDates.shortDateTime(at, unchanged)).isEqualTo(at.format(java.time.format.DateTimeFormatter
                .ofLocalizedDateTime(java.time.format.FormatStyle.SHORT).withLocale(unchanged)));
        }
        assertThat(DisplayDates.shortDateTime(null, Locale.FRENCH)).isEqualTo("—");
    }

    @Test
    @DisplayName("QA D1234: the formatter writes the reader's order, never dd/MM in English")
    void theFormatterWritesTheReadersWay() {
        LocalDateTime at = LocalDateTime.of(2026, 11, 2, 0, 28);
        assertThat(DisplayDates.dateTime(at, Locale.ENGLISH)).contains("Nov").contains("2026").doesNotContain("02/11");
        assertThat(DisplayDates.dateTime(at, Locale.FRENCH)).contains("nov.").contains("00:28");
        assertThat(DisplayDates.dateTime(at, Locale.forLanguageTag("es"))).contains("nov").contains("2026");
        assertThat(DisplayDates.date(LocalDate.of(2026, 11, 2), Locale.FRENCH)).isEqualTo("2 nov. 2026");
        assertThat(DisplayDates.time(LocalTime.of(0, 28), Locale.FRENCH)).isEqualTo("00:28");
        assertThat(DisplayDates.dateTime(null, Locale.FRENCH)).isEqualTo("—");
        assertThat(DisplayDates.date(null, Locale.FRENCH)).isEqualTo("—");
        assertThat(DisplayDates.time(null, Locale.FRENCH)).isEqualTo("—");
    }

    private static List<String> rawDates(String file, String source) {
        Set<String> dateNames = new HashSet<>();
        Matcher d = DATE_DECLARATION.matcher(source);
        while (d.find()) {
            dateNames.add(d.group(1));
        }
        // A name the file also declares with another type (a UUID "requested"
        // in one method, a LocalDateTime "requested" in another) cannot be
        // told apart by reading the text: it is left out rather than guessed.
        Matcher other = OTHER_DECLARATION.matcher(source);
        while (other.find()) {
            if (!DATE_TYPES.contains(other.group(1))) {
                dateNames.remove(other.group(2));
            }
        }
        List<String> out = new ArrayList<>();
        scanCalls(file, source, dateNames, MESSAGE_CALL, 1, out);
        scanCalls(file, source, dateNames, ARGS_CALL, 0, out);
        return out;
    }

    private static void scanCalls(String file, String source, Set<String> dateNames, Pattern calls, int skipped,
                                  List<String> out) {
        Matcher call = calls.matcher(source);
        while (call.find()) {
            List<String> args = SourceArguments.split(source, call.end());
            for (String arg : args.subList(Math.min(skipped, args.size()), args.size())) {
                for (String value : SourceArguments.arrayElements(arg)) {
                    String bare = unwrapped(value);
                    if (isRawDate(bare, dateNames)) {
                        out.add(file + ":" + line(source, call.start()) + " " + value.replaceAll("\\s+", " "));
                    }
                }
            }
        }
    }

    /** QA D1710: the ISO text of a day outside a wire value (a DTO field, a JSON entry, an API record). */
    private static List<String> isoDayTexts(String file, String source) {
        List<String> out = new ArrayList<>();
        if (file.startsWith("com/example/hms/payload/") || file.startsWith("com/example/hms/mapper/")) {
            return out;
        }
        Matcher m = DATE_AS_ISO_TEXT.matcher(source);
        while (m.find()) {
            int lineStart = source.lastIndexOf('\n', m.start()) + 1;
            int lineEnd = source.indexOf('\n', m.end());
            String text = source.substring(lineStart, lineEnd < 0 ? source.length() : lineEnd);
            if (!WIRE_VALUE.matcher(text).find()) {
                out.add(file + ":" + line(source, m.start()) + " " + text.trim());
            }
        }
        return out;
    }

    private static boolean isRawDate(String value, Set<String> dateNames) {
        String v = value.trim();
        String receiver = v.endsWith(".toString()") ? v.substring(0, v.length() - ".toString()".length()) : v;
        if (dateNames.contains(v) || dateNames.contains(receiver)) {
            return true;
        }
        return DATE_GETTER.matcher(v).find() && !NOT_A_DATE_VALUE.matcher(v).find();
    }

    /** The argument with every {@code DisplayDates.x(...)} call cut out. */
    private static String unwrapped(String value) {
        StringBuilder out = new StringBuilder();
        int from = 0;
        Matcher w = WRAPPED.matcher(value);
        while (w.find(from)) {
            out.append(value, from, w.start());
            from = SourceArguments.closingParen(value, w.end());
            if (from >= value.length()) {
                return out.toString();
            }
        }
        return out.append(value.substring(from)).toString();
    }

    private static int line(String source, int index) {
        int n = 1;
        for (int i = 0; i < index; i++) {
            if (source.charAt(i) == '\n') {
                n++;
            }
        }
        return n;
    }

    private static Map<String, String> mainSources() throws IOException {
        Map<String, String> out = new java.util.TreeMap<>();
        try (Stream<Path> files = Files.walk(MAIN_JAVA)) {
            for (Path p : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                String rel = MAIN_JAVA.relativize(p).toString().replace('\\', '/');
                if (!rel.startsWith("com/example/hms/fhir/")) {
                    out.put(rel, Files.readString(p, StandardCharsets.UTF_8));
                }
            }
        }
        return out;
    }

    /** Argument splitting that respects strings and nesting. */
    static final class SourceArguments {

        private SourceArguments() {
        }

        /** The top-level arguments of the call whose opening parenthesis ends at {@code from}. */
        static List<String> split(String source, int from) {
            int end = closingParen(source, from);
            return topLevel(source.substring(from, Math.max(from, end - 1)));
        }

        /** The elements of {@code new Object[]{...}}, or the argument itself. */
        static List<String> arrayElements(String arg) {
            String a = arg.trim();
            if (a.startsWith("new Object[]") && a.indexOf('{') > 0 && a.endsWith("}")) {
                return topLevel(a.substring(a.indexOf('{') + 1, a.length() - 1));
            }
            return List.of(a);
        }

        /** The index just past the parenthesis closing the one that ends at {@code from}. */
        static int closingParen(String source, int from) {
            int depth = 1;
            int i = from;
            while (i < source.length() && depth > 0) {
                char ch = source.charAt(i);
                if (ch == '"') {
                    i = skipString(source, i);
                    continue;
                }
                if (ch == '(') {
                    depth++;
                } else if (ch == ')') {
                    depth--;
                }
                i++;
            }
            return i;
        }

        private static int skipString(String source, int quote) {
            int i = quote + 1;
            while (i < source.length() && source.charAt(i) != '"') {
                i += source.charAt(i) == '\\' ? 2 : 1;
            }
            return i + 1;
        }

        private static List<String> topLevel(String text) {
            List<String> out = new ArrayList<>();
            int depth = 0;
            int start = 0;
            int i = 0;
            while (i < text.length()) {
                char ch = text.charAt(i);
                if (ch == '"') {
                    i = skipString(text, i);
                    continue;
                }
                if (ch == '(' || ch == '[' || ch == '{') {
                    depth++;
                } else if (ch == ')' || ch == ']' || ch == '}') {
                    depth--;
                } else if (ch == ',' && depth == 0) {
                    out.add(text.substring(start, i).trim());
                    start = i + 1;
                }
                i++;
            }
            if (!text.substring(start).isBlank()) {
                out.add(text.substring(start).trim());
            }
            return out;
        }
    }
}

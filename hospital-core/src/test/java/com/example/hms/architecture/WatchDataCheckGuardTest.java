package com.example.hms.architecture;

import com.example.hms.enums.WatchDataCheck;
import com.example.hms.payload.dto.watch.WatchDataCheckDTO;
import com.example.hms.service.watch.WatchDataCheckRow;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The watch agents' data checks read every hospital's records, on a schedule, for the super admin's watch page. That is
 * safe only while every check keeps to four rules, held here for every check there is and every one added later:
 * it only reads; it is bounded; it reads ids, and what the page gets of it is ids, counts, times and fixed codes,
 * never a name, a phone number or a text somebody typed; and the page can say in three languages what it checks.
 */
@DisplayName("Watch data checks: read-only, bounded, ids and counts only")
class WatchDataCheckGuardTest {

    private static final Path RUNNER = Paths.get("src/main/java/com/example/hms/service/watch/WatchDataCheckRunner.java");
    private static final Path PORTAL_I18N = Paths.get("..", "hospital-portal", "src", "assets", "i18n");
    private static final Pattern WRITES = Pattern.compile(
        "\\b(UPDATE|DELETE|INSERT|MERGE|TRUNCATE|DROP|ALTER|CREATE|CALL|LOCK)\\b", Pattern.CASE_INSENSITIVE);
    private static final String ROW = "SELECT new " + WatchDataCheckRow.class.getName() + "(";
    private static final int HIGHEST_CAP = 100;
    private static final Pattern PERIOD = Pattern.compile("(\\w+\\.\\w+) >= :since");

    /** Checks no period can bound, each with the set that bounds it instead. Add one only with such a reason. */
    private static final Map<WatchDataCheck, String> BOUNDED_BY_A_SMALL_SET = Map.of(
        WatchDataCheck.STOCK_BELOW_ZERO, "every stock summary, one row per medicine and pharmacy: an old negative stock stays",
        WatchDataCheck.STAFF_ACTIVE_WITHOUT_ACCESS, "every staff record, one row per person and hospital: an old one stays",
        WatchDataCheck.MEDICINE_WITHOUT_STRENGTH, "the medicine catalogue, a list of medicines and not of events");

    @Test
    @DisplayName("every check is one SELECT of the record's id and its hospital's id")
    void everyCheckOnlyReadsIds() {
        for (WatchDataCheck check : WatchDataCheck.values()) {
            assertThat(check.query()).as(check.name()).startsWith(ROW);
            String selected = check.query().substring(ROW.length(), check.query().indexOf(") FROM "));
            assertThat(selected.split(",")).as(check + " selects two ids").hasSize(2)
                .allSatisfy(column -> assertThat(column.trim()).matches("\\w+(\\.\\w+)*\\.(id|hospitalId)"));
            assertThat(WRITES.matcher(check.query()).find()).as(check + " writes nothing").isFalse();
            assertThat(check.query()).as(check + " is one statement").doesNotContain(";");
        }
        assertThat(WatchDataCheckRow.class.getRecordComponents()).extracting(RecordComponent::getType)
            .as("a row is the record's id and its hospital's id").containsExactly(UUID.class, UUID.class);
    }

    @Test
    @DisplayName("every check declares its cap and is bounded by a period or by a named small set")
    void everyCheckIsBounded() {
        for (WatchDataCheck check : WatchDataCheck.values()) {
            assertThat(check.cap()).as(check + " cap").isBetween(1, HIGHEST_CAP);
            assertThat(check.query()).as(check + " reads in a fixed order, so a capped round names the same records")
                .contains(" ORDER BY ");
            if (BOUNDED_BY_A_SMALL_SET.containsKey(check)) {
                assertThat(check.query()).as(check + " is listed as not bounded by a period").doesNotContain(":since");
            } else {
                Matcher period = PERIOD.matcher(check.query());
                assertThat(period.find()).as(check + " reads a period, or is listed here with what bounds it").isTrue();
                // Ordered by anything else, the cap makes PostgreSQL walk another index and read every row.
                assertThat(check.query()).as(check + " reads the latest of its period first, so the cap stops the read")
                    .endsWith(" ORDER BY " + period.group(1) + " DESC, " + period.group(1).split("\\.")[0] + ".id");
            }
        }
    }

    @Test
    @DisplayName("a check that picks one record of a pair ranks the pair by the column its period reads")
    void aPairIsRankedByThePeriodColumn() {
        // TWO_OPEN_STAYS once ranked its pair by the admission time and read its period by the record time: a stay
        // recorded today with an admission typed in the past was the earlier of the pair, and the pair was not seen.
        Pattern ranked = Pattern.compile("\\b(\\w+)\\.(\\w+) < (\\w+)\\.\\2\\b");
        for (WatchDataCheck check : WatchDataCheck.values()) {
            Matcher period = PERIOD.matcher(check.query());
            if (!period.find()) {
                continue;
            }
            String[] column = period.group(1).split("\\.");
            Matcher pair = ranked.matcher(check.query());
            while (pair.find()) {
                // « b.id < a.id » only breaks a tie between two records of the same time.
                if (pair.group(3).equals(column[0]) && !"id".equals(pair.group(2))) {
                    assertThat(pair.group(2)).as(check + " ranks its pair by the column its period reads")
                        .isEqualTo(column[1]);
                }
            }
        }
    }

    @Test
    @DisplayName("the runner gives a time to every time a check names")
    void everyTimeACheckNamesIsGiven() throws IOException {
        String runner = Files.readString(RUNNER, StandardCharsets.UTF_8);
        Pattern named = Pattern.compile(":(\\w+)");
        for (WatchDataCheck check : WatchDataCheck.values()) {
            Matcher time = named.matcher(check.query());
            while (time.find()) {
                assertThat(runner).as(check + " names :" + time.group(1) + ", which the runner must set")
                    .contains("setParameter(\"" + time.group(1) + "\"");
            }
        }
    }

    @Test
    @DisplayName("the runner reads in a read-only transaction, with the cap and a time limit")
    void theRunnerOnlyReads() throws IOException {
        String runner = Files.readString(RUNNER, StandardCharsets.UTF_8);

        assertThat(runner).contains("setReadOnly(true)", "setTimeout(", ".setMaxResults(check.cap() + 1)");
        assertThat(runner).as("it reads; it never writes, and never runs SQL of its own")
            .doesNotContain("persist(", "merge(", "remove(", "executeUpdate", "createNativeQuery", "flush(");
        assertThat(runner).as("a database message can quote a row: only the exception's class is logged")
            .doesNotContain("getMessage()");
    }

    @Test
    @DisplayName("what the page gets is ids, counts, times and fixed codes: no text")
    void thePageGetsNoText() {
        assertOnlyIdsAndCounts(WatchDataCheckDTO.class);
    }

    private static void assertOnlyIdsAndCounts(Class<?> dto) {
        Set<Class<?>> plain = Set.of(UUID.class, int.class, boolean.class, LocalDateTime.class);
        for (RecordComponent component : dto.getRecordComponents()) {
            Class<?> type = component.getType();
            if (type == List.class) {
                Type of = ((ParameterizedType) component.getGenericType()).getActualTypeArguments()[0];
                type = (Class<?>) of;
            }
            if (type.isRecord()) {
                assertOnlyIdsAndCounts(type);
            } else {
                assertThat(plain.contains(type) || type.isEnum())
                    .as(dto.getSimpleName() + "." + component.getName() + " is an id, a count, a time or a fixed code, not "
                        + type.getSimpleName()).isTrue();
            }
        }
    }

    @Test
    @DisplayName("the page says what every check verifies, in French, English and Spanish")
    void everyCheckHasItsSentence() throws IOException {
        for (String language : List.of("fr", "en", "es")) {
            String texts = Files.readString(PORTAL_I18N.resolve(language + ".json"), StandardCharsets.UTF_8);
            String checks = texts.substring(texts.indexOf("\"DATA_CHECK\": {"));
            for (WatchDataCheck check : WatchDataCheck.values()) {
                assertThat(checks).as(language.toUpperCase(Locale.ROOT) + " WATCH.DATA_CHECK." + check)
                    .contains("\"" + check.name() + "\": \"");
            }
        }
    }
}

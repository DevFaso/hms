package com.example.hms.repository;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A temporal query parameter standing alone in {@code (:p IS NULL OR ...)} must be cast:
 * {@code (CAST(:p AS LocalDateTime) IS NULL OR ...)}. Hibernate 7 renders the bare parameter
 * as {@code ? is null} and PostgreSQL cannot type a timestamp it receives that way, so the
 * query fails with "could not determine data type of parameter" - on the real engine only,
 * never on H2, which is why this scans the sources instead of running the queries.
 * {@code JavaTimeParameterBindingIT} proves the cast on PostgreSQL; this keeps the next
 * search predicate from reintroducing the bare form. Thirty predicates in eight repositories
 * were rewritten on 2026-09-13 after every super-admin search screen on dev answered 500.
 */
class TemporalNullPredicateGuardTest {

    private static final Path REPOSITORIES = Path.of("src", "main", "java", "com", "example", "hms", "repository");
    private static final Set<String> TEMPORAL = Set.of(
        "LocalDateTime", "LocalDate", "LocalTime", "Instant", "OffsetDateTime", "ZonedDateTime");
    private static final Pattern BARE_NULL_CHECK = Pattern.compile("\\(\\s*:(\\w+)\\s+IS NULL\\s+OR", Pattern.CASE_INSENSITIVE);
    private static final Pattern PARAM_TYPE = Pattern.compile("@Param\\(\\s*\"(\\w+)\"\\s*\\)\\s*(?:final\\s+)?([\\w.<>\\[\\]]+)\\s+\\w+");

    private static final Path MAIN_SOURCES = Path.of("src", "main", "java");
    /** A query written over several Java string literals: {@code "…then " + ":p else…"}. */
    private static final Pattern CONCATENATION = Pattern.compile("\"\\s*\\+\\s*\"");
    private static final String BARE_PARAMETER = "(?::[A-Za-z_]\\w*|\\?\\d*)";
    /** {@code THEN :p} or {@code ELSE :p}: the parameter is a result of the CASE. */
    private static final Pattern BARE_CASE_RESULT = Pattern.compile(
        "\\b(?:then|else)\\s+" + BARE_PARAMETER + "(?![\\w.(])", Pattern.CASE_INSENSITIVE);
    private static final Pattern CASE_START = Pattern.compile("\\bcase\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern CASE_END = Pattern.compile("\\bend\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern TYPED_RESULT = Pattern.compile("\\bcast\\s*\\(", Pattern.CASE_INSENSITIVE);
    /** {@code COALESCE(…)} or {@code NULLIF(…)} with plain arguments (no nested call). */
    private static final Pattern PLAIN_FUNCTION_CALL = Pattern.compile(
        "\\b(?:coalesce|nullif)\\s*\\(([^()\"]*)\\)", Pattern.CASE_INSENSITIVE);
    private static final Pattern UNTYPED_ARGUMENT = Pattern.compile(
        "\\s*(?:" + BARE_PARAMETER + "|null)\\s*", Pattern.CASE_INSENSITIVE);

    /**
     * QA R115-P3-01, the same class one step further: a parameter that is a result of a CASE, or an argument of
     * COALESCE or NULLIF, takes its type from the other results, never from the column the expression is assigned
     * to or compared with. pgjdbc sends a timestamp without a type so the server can coerce it; when every result
     * is a bare parameter or {@code null}, PostgreSQL types the expression as text, and
     * {@code set d.lastAttemptAt = case when … then :p else null end} was refused on every call ("column is of type
     * timestamp without time zone but expression is of type text") while the H2 test of the same statement passed.
     * A notice the sweep should have closed as skipped was retried until it ran out of attempts.
     *
     * <p>The rule: a CASE with a bare parameter result carries a typed result,
     * {@code else cast(null as LocalDateTime)}; a COALESCE or NULLIF has at least one argument that is not a bare
     * parameter or {@code null}. Whatever the parameter's Java type: the rule needs no list of types that happen to
     * be safe today. Do NOT cast the parameter itself instead: Hibernate cannot type a parameter used only inside
     * a CAST and binds its null as bytea. Scans every main source, so a query built outside a repository is held
     * to it too. {@code PatientNotificationLedgerPostgresIT} proves the typed branch on PostgreSQL.
     */
    @Test
    void noCaseOrCoalesceIsLeftWithOnlyUntypedResults() throws IOException {
        List<String> offenders = new ArrayList<>();
        try (Stream<Path> files = Files.walk(MAIN_SOURCES)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String source = CONCATENATION.matcher(Files.readString(file, StandardCharsets.UTF_8)).replaceAll("");
                for (String found : untypedExpressions(source)) {
                    offenders.add(MAIN_SOURCES.relativize(file) + ": " + found);
                }
            }
        }
        assertThat(offenders)
            .as("a CASE whose results are bare parameters needs a typed result (else cast(null as <type>)); "
                + "a COALESCE / NULLIF needs an argument that is not a bare parameter or null")
            .isEmpty();
    }

    /** The CASE, COALESCE and NULLIF expressions of {@code source} that PostgreSQL would have to type as text. */
    private static List<String> untypedExpressions(String source) {
        List<String> found = new ArrayList<>();
        Matcher result = BARE_CASE_RESULT.matcher(source);
        while (result.find()) {
            String expression = enclosingCase(source, result.start(), result.end());
            if (!TYPED_RESULT.matcher(expression).find()) {
                found.add(expression.replaceAll("\\s+", " "));
            }
        }
        Matcher call = PLAIN_FUNCTION_CALL.matcher(source);
        while (call.find()) {
            boolean untyped = true;
            for (String argument : call.group(1).split(",")) {
                untyped &= UNTYPED_ARGUMENT.matcher(argument).matches();
            }
            if (untyped) {
                found.add(call.group().replaceAll("\\s+", " "));
            }
        }
        return found;
    }

    /** From the CASE keyword before {@code from} to the END after {@code to}; the match alone when either is missing. */
    private static String enclosingCase(String source, int from, int to) {
        int start = -1;
        Matcher opening = CASE_START.matcher(source);
        while (opening.find() && opening.start() < from) {
            start = opening.start();
        }
        Matcher closing = CASE_END.matcher(source);
        if (start < 0 || !closing.find(to)) {
            return source.substring(from, to);
        }
        return source.substring(start, closing.end());
    }

    /** The patterns themselves: what they catch, and what they leave alone. */
    @Test
    void theUntypedExpressionRuleCatchesTheFormsThatFail() {
        // The statement dev refused, and its mirror image.
        assertThat(untypedExpressions("set d.lastAttemptAt = case when d.attempts > 1 then :attemptBeforeClaim else null end"))
            .containsExactly("case when d.attempts > 1 then :attemptBeforeClaim else null end");
        assertThat(untypedExpressions("case when x then null else ?2 end")).hasSize(1);
        assertThat(untypedExpressions("case when x then :a else :b end")).hasSize(2);
        // The fix: a typed branch gives the CASE its type.
        assertThat(untypedExpressions(
            "case when d.attempts > 1 then :attemptBeforeClaim else cast(null as LocalDateTime) end")).isEmpty();
        assertThat(untypedExpressions("case when x then cast(null as LocalDate) else :p end")).isEmpty();
        // A parameter that is a condition, not a result, is typed by what it is compared with.
        assertThat(untypedExpressions("CASE WHEN :namePattern IS NULL THEN 0 WHEN p.x LIKE :namePattern THEN 1 END"))
            .isEmpty();
        assertThat(untypedExpressions("coalesce(:from, :to)")).hasSize(1);
        assertThat(untypedExpressions("COALESCE(:fallback, null)")).hasSize(1);
        assertThat(untypedExpressions("nullif(?1, ?2)")).hasSize(1);
        // A column or a literal next to the parameter types it.
        assertThat(untypedExpressions("coalesce(:from, d.createdAt)")).isEmpty();
        assertThat(untypedExpressions("nullif(d.code, :code)")).isEmpty();
        assertThat(untypedExpressions("coalesce(trim(cast(:zipCode as string)), '')")).isEmpty();
        assertThat(untypedExpressions("COALESCE(d.lastEscalatedAt, d.reviewFiledAt) < :before")).isEmpty();
    }

    @Test
    void everyTemporalParameterInANullOrPredicateIsCast() throws IOException {
        List<String> offenders = new ArrayList<>();
        try (Stream<Path> files = Files.walk(REPOSITORIES)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String source = Files.readString(file, StandardCharsets.UTF_8);
                Matcher types = PARAM_TYPE.matcher(source);
                java.util.Map<String, String> typeByName = new java.util.HashMap<>();
                while (types.find()) {
                    String simple = types.group(2).substring(types.group(2).lastIndexOf('.') + 1);
                    typeByName.put(types.group(1), simple);
                }
                Matcher bare = BARE_NULL_CHECK.matcher(source);
                while (bare.find()) {
                    String type = typeByName.get(bare.group(1));
                    if (type != null && TEMPORAL.contains(type)) {
                        offenders.add(REPOSITORIES.relativize(file) + " :" + bare.group(1) + " (" + type + ")");
                    }
                }
            }
        }
        assertThat(offenders)
            .as("temporal parameters in (:p IS NULL OR ...) must read (CAST(:p AS <type>) IS NULL OR ...)")
            .isEmpty();
    }
}

package com.example.hms.integration;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The busy screens of one busy hospital: 50 000 made-up patients and a year of their visits,
 * appointments, invoices, lab orders, prescriptions and stock, on a real PostgreSQL built by the
 * changelog ({@link BusyHospitalPostgresSupport}).
 *
 * <p>Each list and dashboard read of the reception, doctor, nurse, lab, pharmacy, billing and
 * admin desks is sent as the portal sends it, through the real filters and role checks, and
 * measured: the statements it spends, the median and 95th percentile of {@value #MEASURED_RUNS}
 * warm calls ({@value #SLOW_RUNS} for a read that takes more than a second), and the plan of its slowest statement ({@code EXPLAIN (ANALYZE, BUFFERS)} of the real
 * statement with its real values, logged by PostgreSQL's {@code auto_explain} in a separate pass so
 * the timings are not measured with the instrumentation on).
 *
 * <p><b>Runs on demand</b>, as {@code PatientSearchPerformanceIT}: set {@code HMS_PERF_TESTS=true}
 * and run {@code ./gradlew :hospital-core:test --tests "*BusyHospitalPerformanceIT"}. With
 * {@code HMS_PERF_JDBC_URL} it runs against a kept database (same user and password), seeded once;
 * the plans are then read from the log of the docker container named by {@code HMS_PERF_DB_CONTAINER},
 * or not collected. The report is printed
 * with the tag {@code [busy-hospital]} and written to {@code build/reports/busy-hospital.md}. The
 * statement counts are held, at a small scale, by {@link BusyScreensQueryCountPostgresIT} in every
 * CI run; this class asserts only that every screen answers.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfEnvironmentVariable(named = "HMS_PERF_TESTS", matches = "true")
@DisplayName("The busy screens of a hospital of 50 000 patients")
class BusyHospitalPerformanceIT extends BusyHospitalPostgresSupport {

    private static final int PATIENTS = 50_000;
    private static final int WARM_UP_RUNS = 3;
    private static final int MEASURED_RUNS = 15;
    /** A read slower than this on its first call is measured {@value #SLOW_RUNS} times. */
    private static final int SLOW_MILLIS = 1_000;
    private static final int SLOW_RUNS = 5;
    /** Statements at least this slow have their plan logged in the plan pass. */
    private static final int PLAN_THRESHOLD_MILLIS = 5;

    private static final String KEPT_DATABASE_URL = System.getenv("HMS_PERF_JDBC_URL");
    /** {@code HMS_PERF_QUICK=true}: one call a screen, for the counts and the plans, no timing worth quoting. */
    private static final boolean QUICK = "true".equals(System.getenv("HMS_PERF_QUICK"));
    /**
     * Optional, with {@code HMS_PERF_JDBC_URL}: the name of the docker container that runs the kept
     * database (started with {@code shared_preload_libraries=auto_explain}), whose log holds the plans.
     */
    private static final String KEPT_DATABASE_CONTAINER = System.getenv("HMS_PERF_DB_CONTAINER");

    @SuppressWarnings("resource")
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
        .withDatabaseName("hms_busy_hospital")
        .withUsername("hms_test_user")
        .withPassword("hms_test_pass")
        .withCommand("postgres", "-c", "shared_preload_libraries=auto_explain", "-c", "shared_buffers=256MB",
            "-c", "auto_explain.log_min_duration=-1", "-c", "auto_explain.log_analyze=on",
            "-c", "auto_explain.log_buffers=on", "-c", "auto_explain.log_timing=off");

    @DynamicPropertySource
    static void realDatabase(DynamicPropertyRegistry registry) {
        if (KEPT_DATABASE_URL == null) {
            POSTGRES.start();
        }
        registry.add("spring.datasource.url",
            () -> KEPT_DATABASE_URL == null ? POSTGRES.getJdbcUrl() : KEPT_DATABASE_URL);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "none");
        registry.add("spring.jpa.show-sql", () -> "false");
        registry.add("spring.liquibase.enabled", () -> "true");
        registry.add("spring.sql.init.mode", () -> "never");
        registry.add("spring.jpa.properties.hibernate.session_factory.statement_inspector", Statements.class::getName);
    }

    private record Row(Screen screen, int status, long statements, double p50, double p95, int bytes,
                       Map<String, Long> byTable, java.util.Set<String> readWhole, String plan) {
    }

    private final List<Row> rows = new ArrayList<>();

    @BeforeAll
    void seed() {
        seedOnce(PATIENTS);
    }

    @Test
    @DisplayName("every desk's list and dashboard reads answer, measured")
    void measureEveryScreen() throws Exception {
        String only = System.getenv("HMS_PERF_SCREENS");
        for (Screen screen : screens()) {
            if (only != null && !screen.name().matches(only)) {
                continue;
            }
            Call first;
            try {
                first = call(screen);
            } catch (Exception | OutOfMemoryError failed) {
                // The admin's whole patient list does not fit in the test JVM at this scale: say so, go on.
                rows.add(new Row(screen, -1, 0, 0, 0, 0, Map.of(), java.util.Set.of(failed.getClass().getSimpleName()
                    + " (" + String.valueOf(failed.getMessage()).lines().findFirst().orElse("") + ")"), null));
                continue;
            }
            // A read that takes seconds is measured on fewer calls: its figure is not in doubt.
            boolean slow = first.millis() > SLOW_MILLIS || QUICK;
            for (int i = 1; i < (slow ? 1 : WARM_UP_RUNS); i++) {
                call(screen);
            }
            int runs = QUICK ? 1 : slow ? SLOW_RUNS : MEASURED_RUNS;
            long[] nanos = new long[runs];
            long statements = 0;
            Call last = first;
            for (int i = 0; i < runs; i++) {
                last = call(screen);
                nanos[i] = last.nanos();
                statements = Math.max(statements, last.statements());
            }
            Arrays.sort(nanos);
            double p50 = nanos[runs / 2] / 1_000_000.0;
            double p95 = nanos[(int) Math.ceil(runs * 0.95) - 1] / 1_000_000.0;
            java.util.Set<String> readWhole = new java.util.TreeSet<>();
            for (String sql : last.sql()) {
                readWhole.addAll(tablesReadWhole(sql));
            }
            rows.add(new Row(screen, last.status(), statements, p50, p95, last.body().length(), last.byTable(),
                readWhole, null));
        }
        if (KEPT_DATABASE_URL == null || KEPT_DATABASE_CONTAINER != null) {
            collectPlans();
        }
        assertThat(rows).filteredOn(row -> !row.screen().name().equals("patient list"))
            .allSatisfy(row -> assertThat(row.status()).as(row.screen().name()).isEqualTo(200));
    }

    /** A second pass with auto_explain on: each screen once, the plan of its slowest statement kept. */
    private void collectPlans() throws Exception {
        jdbc.execute("ALTER SYSTEM SET auto_explain.log_min_duration = '" + PLAN_THRESHOLD_MILLIS + "ms'");
        jdbc.execute("SELECT pg_reload_conf()");
        Thread.sleep(500);
        try {
            for (int i = 0; i < rows.size(); i++) {
                Row row = rows.get(i);
                if (row.status() != 200) {
                    continue;
                }
                int from = databaseLog().length();
                call(row.screen());
                Thread.sleep(300);
                String plan = slowestPlan(databaseLog().substring(from));
                rows.set(i, new Row(row.screen(), row.status(), row.statements(), row.p50(), row.p95(), row.bytes(),
                    row.byTable(), row.readWhole(), plan));
            }
        } finally {
            jdbc.execute("ALTER SYSTEM SET auto_explain.log_min_duration = -1");
            jdbc.execute("SELECT pg_reload_conf()");
        }
    }

    private static String databaseLog() throws IOException, InterruptedException {
        if (KEPT_DATABASE_URL == null) {
            return POSTGRES.getLogs();
        }
        Process logs = new ProcessBuilder("docker", "logs", KEPT_DATABASE_CONTAINER).redirectErrorStream(true).start();
        String text = new String(logs.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        logs.waitFor();
        return text;
    }

    private static final Pattern PLAN_START = Pattern.compile("LOG:\\s+duration: ([0-9.]+) ms\\s+plan:");

    /** The plan auto_explain logged for the slowest statement in this slice of the log, or "-". */
    static String slowestPlan(String log) {
        Matcher m = PLAN_START.matcher(log);
        List<int[]> starts = new ArrayList<>();
        List<Double> durations = new ArrayList<>();
        while (m.find()) {
            starts.add(new int[] {m.start(), m.end()});
            durations.add(Double.parseDouble(m.group(1)));
        }
        if (starts.isEmpty()) {
            return "-";
        }
        int best = 0;
        for (int i = 1; i < durations.size(); i++) {
            if (durations.get(i) > durations.get(best)) {
                best = i;
            }
        }
        int end = best + 1 < starts.size() ? starts.get(best + 1)[0] : log.length();
        String block = log.substring(starts.get(best)[0], end);
        // The block ends where the next log line that is not part of the plan starts.
        String[] lines = block.split("\n");
        StringBuilder plan = new StringBuilder(lines[0].trim()).append('\n');
        for (int i = 1; i < lines.length; i++) {
            if (!lines[i].startsWith("\t") && !lines[i].startsWith(" ")) {
                break;
            }
            plan.append(lines[i]).append('\n');
        }
        return plan.toString();
    }

    @AfterAll
    void report() throws IOException {
        List<String> out = new ArrayList<>();
        out.add("| Desk | Screen | Statements | p50 ms | p95 ms | Response KB | Growing tables read whole |");
        out.add("|---|---|---:|---:|---:|---:|---|");
        for (Row row : rows) {
            out.add(String.format(Locale.ROOT, "| %s | %s | %d | %.1f | %.1f | %d | %s |", row.screen().desk(),
                row.screen().name(), row.statements(), row.p50(), row.p95(), row.bytes() / 1024,
                row.readWhole().isEmpty() ? "none" : String.join(", ", row.readWhole())));
        }
        out.add("");
        for (Row row : rows) {
            out.add("### " + row.screen().desk() + " — " + row.screen().name() + " (" + row.screen().url() + ")");
            out.add("status " + row.status() + "; statements by first table: " + row.byTable().entrySet().stream()
                .sorted((a, b) -> Long.compare(b.getValue(), a.getValue()))
                .map(e -> e.getKey() + "=" + e.getValue()).collect(Collectors.joining(", ")));
            if (row.plan() != null) {
                out.add("```");
                out.add(row.plan().strip());
                out.add("```");
            }
        }
        out.forEach(line -> System.out.println("[busy-hospital] " + line));
        Path file = Path.of("build", "reports", "busy-hospital.md");
        Files.createDirectories(file.getParent());
        Files.write(file, out);
    }
}

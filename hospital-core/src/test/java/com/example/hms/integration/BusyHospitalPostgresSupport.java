package com.example.hms.integration;

import com.example.hms.BaseIT;
import com.example.hms.repository.UserRepository;
import com.example.hms.security.IdleSessionGate;
import com.example.hms.security.IdleSessionTracker;
import com.example.hms.security.TenantLifecycleGate;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.security.oidc.IssuerAwareBearerTokenResolver;
import com.example.hms.security.oidc.KeycloakHospitalContextFilter;
import com.example.hms.security.oidc.KeycloakHospitalContextResolver;
import com.example.hms.security.tenant.ActingScopeResolver;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.web.BearerTokenResolver;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * One busy, made-up hospital on a real PostgreSQL, and the screens its staff open all day: the
 * shared world of {@link BusyHospitalPerformanceIT} (50 000 patients, on demand) and
 * {@link BusyScreensQueryCountPostgresIT} (a small register, in every CI run).
 *
 * <p>The register and its year of activity (visits, appointments, invoices, lab orders,
 * prescriptions, stock) are written set-wise by {@code db/perf/busy-hospital-seed.sql}. Every
 * request goes through the real filter chain with a signed bearer token for a real account of the
 * role, naming the hospital in {@code X-Hospital-Id} as the portal does, so the role checks and the
 * hospital scope are the ones a user meets.
 *
 * <p>The statements a request spends are counted by a Hibernate {@link StatementInspector} on the
 * request's own thread (MockMvc serves the request on the calling thread): schedulers sharing the
 * JVM are not counted.
 */
@AutoConfigureMockMvc
@Import(BusyHospitalPostgresSupport.SignedTokens.class)
public abstract class BusyHospitalPostgresSupport extends BaseIT {

    static final UUID HOSPITAL = md5Uuid("busy-h");
    static final UUID OTHER_HOSPITAL = md5Uuid("busy-o");
    static final UUID PHARMACY = md5Uuid("busy-ph");
    static final String TEST_ISSUER = OidcResourceServerIntegrationTest.TEST_ISSUER;

    private static final KeyPair KEYS = rsaKeyPair();

    /** The desk roles of the seed, by the key the seed gives their account. */
    enum Desk {
        RECEPTION("r", "RECEPTIONIST"),
        DOCTOR("d1", "DOCTOR"),
        NURSE("n1", "NURSE"),
        LAB("l", "LAB_SCIENTIST"),
        PHARMACY("p", "PHARMACIST"),
        BILLING("b", "BILLING_SPECIALIST"),
        ADMIN("a", "HOSPITAL_ADMIN");

        final String key;
        final String realmRole;

        Desk(String key, String realmRole) {
            this.key = key;
            this.realmRole = realmRole;
        }

        UUID userId() {
            return md5Uuid("su" + key);
        }

        String username() {
            return "busy." + key;
        }
    }

    /** A screen's read: which desk opens it, and the request the portal sends. */
    record Screen(Desk desk, String name, String method, String url, String body) {
        static Screen get(Desk desk, String name, String url) {
            return new Screen(desk, name, "GET", url, null);
        }

        static Screen post(Desk desk, String name, String url, String body) {
            return new Screen(desk, name, "POST", url, body);
        }
    }

    /**
     * The list and dashboard reads of each desk, as the portal sends them when the screen opens
     * (its default filters and page size).
     */
    static List<Screen> screens() {
        String today = LocalDate.now().toString();
        return List.of(
            Screen.get(Desk.RECEPTION, "reception summary", "/reception/dashboard/summary"),
            Screen.get(Desk.RECEPTION, "reception queue", "/reception/queue"),
            Screen.get(Desk.RECEPTION, "reception flow board", "/reception/flow-board"),
            Screen.get(Desk.RECEPTION, "reception insurance issues", "/reception/insurance/issues"),
            Screen.get(Desk.RECEPTION, "reception payments pending", "/reception/payments/pending"),
            Screen.get(Desk.RECEPTION, "reception waitlist", "/reception/waitlist"),
            Screen.get(Desk.RECEPTION, "appointments of the day", "/appointments?fromDate=" + today + "&toDate=" + today),
            Screen.get(Desk.DOCTOR, "doctor clinical dashboard", "/me/clinical-dashboard"),
            Screen.get(Desk.DOCTOR, "doctor critical strip", "/me/critical-strip"),
            Screen.get(Desk.DOCTOR, "doctor worklist", "/me/worklist?date=" + today),
            Screen.get(Desk.DOCTOR, "doctor patient flow", "/me/patient-flow"),
            Screen.get(Desk.DOCTOR, "doctor inbox", "/me/inbox"),
            Screen.get(Desk.DOCTOR, "doctor recent patients", "/me/recent-patients"),
            Screen.get(Desk.DOCTOR, "doctor result review queue", "/me/results/review-queue"),
            Screen.get(Desk.NURSE, "nurse clinical dashboard", "/me/clinical-dashboard"),
            Screen.get(Desk.NURSE, "nurse summary", "/nurse/dashboard/summary"),
            Screen.get(Desk.NURSE, "nurse workboard", "/nurse/workboard"),
            Screen.get(Desk.NURSE, "nurse MAR", "/nurse/medications/mar"),
            Screen.get(Desk.NURSE, "nurse vitals due", "/nurse/vitals/due"),
            Screen.get(Desk.NURSE, "nurse patient list", "/patients?assignedTo=me"),
            Screen.get(Desk.LAB, "lab ops summary", "/dashboard/lab-ops/summary"),
            Screen.get(Desk.LAB, "lab orders, first page of 20", "/lab-orders?page=0&size=20"),
            Screen.get(Desk.LAB, "lab orders, worklist page of 200", "/lab-orders?page=0&size=200"),
            Screen.get(Desk.PHARMACY, "dispense work queue", "/pharmacy/dispense/work-queue?page=0&size=20"),
            Screen.get(Desk.PHARMACY, "reorder alerts", "/pharmacy/inventory/reorder-alerts"),
            Screen.get(Desk.PHARMACY, "inventory items", "/pharmacy/inventory/items?page=0&size=20"),
            Screen.post(Desk.BILLING, "invoice search, first page", "/billing-invoices/search?page=0&size=20", "{}"),
            Screen.get(Desk.BILLING, "billing summary", "/billing-invoices/summary"),
            Screen.get(Desk.BILLING, "overdue invoices", "/billing-invoices/overdue"),
            Screen.get(Desk.BILLING, "payments pending", "/reception/payments/pending"),
            Screen.get(Desk.ADMIN, "hospital admin summary", "/dashboard/hospital-admin/summary"),
            Screen.get(Desk.ADMIN, "active staff, first page", "/staff/hospital/" + HOSPITAL + "/active?page=0&size=200&sort=id"),
            Screen.get(Desk.ADMIN, "patient list", "/patients?hospitalId=" + HOSPITAL));
    }

    @Autowired protected MockMvc mvc;
    @Autowired protected JdbcTemplate jdbc;
    @Autowired protected IdleSessionTracker idleSessions;

    /* ── the seed ────────────────────────────────────────────────────── */

    /** Writes the busy hospital with {@code patients} patients, unless this database already holds it. */
    protected void seedOnce(int patients) {
        Integer present = jdbc.queryForObject("SELECT COUNT(*) FROM hospital.hospitals WHERE code = 'BUSY0'", Integer.class);
        if (present != null && present > 0) {
            return;
        }
        String script;
        try {
            script = new ClassPathResource("db/perf/busy-hospital-seed.sql").getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        String sql = script.replace(":patients", Integer.toString(patients));
        long started = System.nanoTime();
        jdbc.execute((org.springframework.jdbc.core.ConnectionCallback<Void>) connection -> {
            boolean auto = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try (var statement = connection.createStatement()) {
                statement.execute(sql);
                connection.commit();
            } finally {
                connection.setAutoCommit(auto);
            }
            return null;
        });
        jdbc.execute("ANALYZE");
        System.out.printf(Locale.ROOT, "[busy-hospital] seeded %d patients in %d s%n", patients,
            (System.nanoTime() - started) / 1_000_000_000);
    }

    /* ── requests ────────────────────────────────────────────────────── */

    /** The request of a screen, sent as its desk through the real filters. */
    protected MockHttpServletRequestBuilder request(Screen screen) {
        Desk desk = screen.desk();
        idleSessions.touch(desk.userId());
        MockHttpServletRequestBuilder builder = "POST".equals(screen.method())
            ? post(screen.url()).contentType(MediaType.APPLICATION_JSON).content(screen.body())
            : get(screen.url());
        return builder
            .header(HttpHeaders.AUTHORIZATION, "Bearer " + token(desk))
            .header("X-Hospital-Id", HOSPITAL.toString())
            .header(HttpHeaders.ACCEPT_LANGUAGE, "fr")
            .with(csrf());
    }

    /** One call of a screen: its status, body, statements, wall time and the distinct SQL it ran. */
    record Call(int status, String body, long statements, long nanos, Map<String, Long> byTable, List<String> sql) {
        double millis() {
            return nanos / 1_000_000.0;
        }
    }

    protected Call call(Screen screen) throws Exception {
        MockHttpServletRequestBuilder built = request(screen);
        Statements.begin();
        long started = System.nanoTime();
        MvcResult result;
        long counted;
        try {
            result = mvc.perform(built).andReturn();
        } finally {
            counted = Statements.end();
        }
        long nanos = System.nanoTime() - started;
        SecurityContextHolder.clearContext();
        HospitalContextHolder.clear();
        return new Call(result.getResponse().getStatus(),
            result.getResponse().getContentAsString(StandardCharsets.UTF_8), counted, nanos, Statements.byTable(),
            Statements.distinctSql());
    }

    /* ── the plans ───────────────────────────────────────────────────── */

    /**
     * The tables that grow with the hospital's register and its activity: read whole, they make a
     * screen slower every day.
     */
    static final Set<String> GROWING_TABLES = Set.of("patients", "patient_hospital_registrations", "users",
        "appointments", "encounters", "admissions", "patient_vital_signs", "patient_insurances",
        "billing_invoices", "invoice_items", "payment_transactions", "lab_orders", "lab_results",
        "prescriptions", "stock_lots", "user_role_hospital_assignment", "staff");

    private static final java.util.concurrent.atomic.AtomicLong PREPARED = new java.util.concurrent.atomic.AtomicLong();

    private static final Pattern SEQ_SCAN = Pattern.compile("Seq Scan on (?:\\w+\\.)?(\\w+)");

    /**
     * The growing tables a statement reads whole on this database: a sequential scan in its generic
     * plan (the plan a prepared statement settles on whatever its values,
     * {@code plan_cache_mode = force_generic_plan}). Meaningful on the 50 000-patient register, where
     * the planner reads a big table whole only when no index serves the statement. A statement
     * PostgreSQL cannot prepare is named as such.
     */
    protected Set<String> tablesReadWhole(String sql) {
        String lower = sql.stripLeading().toLowerCase(Locale.ROOT);
        if (!lower.startsWith("select") && !lower.startsWith("with")) {
            return Set.of();
        }
        StringBuilder numbered = new StringBuilder();
        int n = 0;
        boolean quoted = false;
        for (char c : sql.toCharArray()) {
            if (c == '\'') {
                quoted = !quoted;
            }
            if (c == '?' && !quoted) {
                numbered.append('$').append(++n);
            } else {
                numbered.append(c);
            }
        }
        int parameters = n;
        // A name of its own: a statement left prepared by a failed read cannot block the next one.
        String name = "busy_screen_read_" + PREPARED.incrementAndGet();
        List<String> plan;
        try {
            plan = new org.springframework.transaction.support.TransactionTemplate(transactions).execute(tx -> {
                // The plan a prepared statement settles on whatever its values (as a server that has run the
                // read a few times is on).
                jdbc.execute("SET LOCAL plan_cache_mode = force_generic_plan");
                jdbc.execute("PREPARE " + name + " AS " + numbered);
                try {
                    String values = String.join(", ", java.util.Collections.nCopies(parameters, "NULL"));
                    return jdbc.queryForList("EXPLAIN EXECUTE " + name + (parameters == 0 ? "" : "(" + values + ")"),
                        String.class);
                } finally {
                    jdbc.execute("DEALLOCATE " + name);
                }
            });
        } catch (RuntimeException unplannable) {
            Throwable cause = unplannable;
            while (cause.getCause() != null) {
                cause = cause.getCause();
            }
            return Set.of("(unplannable: " + String.valueOf(cause.getMessage()).lines().findFirst().orElse("") + ")");
        }
        Set<String> whole = new java.util.TreeSet<>();
        for (String line : plan == null ? List.<String>of() : plan) {
            Matcher m = SEQ_SCAN.matcher(line);
            if (m.find() && GROWING_TABLES.contains(m.group(1))) {
                whole.add(m.group(1));
            }
        }
        return whole;
    }

    @Autowired protected org.springframework.transaction.PlatformTransactionManager transactions;

    /* ── the count ───────────────────────────────────────────────────── */

    /** Counts the statements Hibernate prepares on the measured thread, by the table they read first. */
    public static final class Statements implements StatementInspector {
        private static final Pattern FROM = Pattern.compile("\\bfrom\\s++([\\w.\"]++)", Pattern.CASE_INSENSITIVE);
        private static final Map<String, LongAdder> SEEN = new ConcurrentHashMap<>();
        private static final LongAdder COUNTED = new LongAdder();
        private static final Set<String> SQL = ConcurrentHashMap.newKeySet();
        private static volatile Thread measuring;

        static void begin() {
            SEEN.clear();
            SQL.clear();
            COUNTED.reset();
            measuring = Thread.currentThread();
        }

        static long end() {
            measuring = null;
            return COUNTED.sum();
        }

        static Map<String, Long> byTable() {
            Map<String, Long> copy = new java.util.TreeMap<>();
            SEEN.forEach((table, count) -> copy.put(table, count.sum()));
            return copy;
        }

        static List<String> distinctSql() {
            return List.copyOf(SQL);
        }

        @Override
        public String inspect(String sql) {
            if (Thread.currentThread() != measuring) {
                return sql;
            }
            COUNTED.increment();
            SQL.add(sql);
            Matcher from = FROM.matcher(sql);
            String table = from.find() ? from.group(1) : sql.substring(0, Math.min(30, sql.length()));
            SEEN.computeIfAbsent(table, k -> new LongAdder()).increment();
            return sql;
        }
    }

    /* ── tokens ──────────────────────────────────────────────────────── */

    private static final Map<Desk, String> TOKENS = new ConcurrentHashMap<>();

    static String token(Desk desk) {
        return TOKENS.computeIfAbsent(desk, d -> mint(d.username(), d.userId(), d.realmRole));
    }

    private static String mint(String username, UUID appUserId, String realmRole) {
        Instant now = Instant.now();
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
            .jwtID(UUID.randomUUID().toString())
            .issuer(TEST_ISSUER)
            .subject(UUID.randomUUID().toString())
            .audience(List.of(OidcResourceServerIntegrationTest.TEST_AUDIENCE))
            .issueTime(Date.from(now))
            .notBeforeTime(Date.from(now))
            .expirationTime(Date.from(now.plusSeconds(4 * 3600)))
            .claim("preferred_username", username)
            .claim("typ", "Bearer")
            .claim("azp", "hms-portal")
            .claim("appUserId", appUserId.toString())
            .claim("hospital_id", HOSPITAL.toString())
            .claim("realm_access", Map.of("roles", List.of(realmRole)))
            .build();
        SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("busy-hospital").build(), claims);
        try {
            jwt.sign(new RSASSASigner(KEYS.getPrivate()));
        } catch (JOSEException e) {
            throw new IllegalStateException("Failed to sign test JWT", e);
        }
        return jwt.serialize();
    }

    private static KeyPair rsaKeyPair() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static UUID md5Uuid(String text) {
        try {
            byte[] digest = java.security.MessageDigest.getInstance("MD5").digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : digest) {
                hex.append(String.format("%02x", b));
            }
            return UUID.fromString(hex.substring(0, 8) + "-" + hex.substring(8, 12) + "-" + hex.substring(12, 16) + "-"
                + hex.substring(16, 20) + "-" + hex.substring(20));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The decoder, resolver and hospital-context filter of the other real-filter ITs, over this class's key. */
    @TestConfiguration
    static class SignedTokens {

        @Bean
        @Primary
        JwtDecoder oidcJwtDecoder() {
            NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey((RSAPublicKey) KEYS.getPublic()).build();
            OAuth2TokenValidator<Jwt> validators = new DelegatingOAuth2TokenValidator<>(
                JwtValidators.createDefaultWithIssuer(TEST_ISSUER),
                new OidcResourceServerIntegrationTest.TestAudienceValidator(OidcResourceServerIntegrationTest.TEST_AUDIENCE));
            decoder.setJwtValidator(validators);
            return decoder;
        }

        @Bean
        @Primary
        BearerTokenResolver issuerAwareBearerTokenResolver() {
            return new IssuerAwareBearerTokenResolver(TEST_ISSUER);
        }

        @Bean
        KeycloakHospitalContextFilter keycloakHospitalContextFilter(KeycloakHospitalContextResolver resolver,
                                                                   ActingScopeResolver actingScopeResolver,
                                                                   IdleSessionGate idleSessionGate,
                                                                   TenantLifecycleGate tenantLifecycleGate,
                                                                   UserRepository userRepository) {
            return new KeycloakHospitalContextFilter(resolver, actingScopeResolver, idleSessionGate,
                tenantLifecycleGate, userRepository);
        }
    }
}

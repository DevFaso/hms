package com.example.hms.repository;

import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientHospitalRegistration;
import com.example.hms.model.User;
import com.example.hms.security.BlindIndex;
import com.example.hms.security.BlindIndex.Label;
import com.example.hms.security.BlindIndexKeyHolder;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.security.crypto.EncryptionKeyRing;
import com.example.hms.security.index.IndexTestKeys;
import com.example.hms.security.index.PatientIndexReads;
import com.example.hms.utility.PatientMatchKeys;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * The performance check of the patient search read through the blind indexes: 50 000 made-up patients
 * over 5 hospitals, with the skewed distribution of names a real register has (one family name on about
 * 12 % of the patients, a long tail of rare ones), about 650 000 name search tokens, on a real
 * PostgreSQL built by the changelog.
 *
 * <p>Each search is measured where the server spends the time: the repository call, candidates read and
 * checked, ranked and paged. The figure held to its budget is the 95th percentile of
 * {@value #MEASURED_RUNS} warm runs.
 *
 * <p><b>Runs on demand</b>, not in the CI shards: it seeds for several minutes. Set
 * {@code HMS_PERF_TESTS=true} and run
 * {@code ./gradlew :hospital-core:test --tests "*PatientSearchPerformanceIT"}. With
 * {@code HMS_PERF_JDBC_URL} it runs against a database that is kept, and seeds it only once. The
 * budgets are asserted only on a machine that can time them ({@link #held}); the report, printed in
 * every case, is tagged {@code [patient-search-performance]}. The result of the run made with the
 * change that introduced it is in {@code docs/qa/patient-search-performance.md}.
 */
@TenantScopedDataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(PatientIndexSearchTest.JpaConfig.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfEnvironmentVariable(named = "HMS_PERF_TESTS", matches = "true")
@DisplayName("Patient search through the blind indexes: performance on 50 000 patients")
class PatientSearchPerformanceIT {

    private static final int PATIENTS = 50_000;
    private static final int HOSPITALS = 5;
    private static final int BATCH = 500;
    private static final int WARM_UP_RUNS = 10;
    private static final int MEASURED_RUNS = 40;
    /** Above this cost of an empty transaction, the budgets are not asserted ({@link #held}). */
    private static final double FLOOR_LIMIT_MILLIS = 5.0;

    /** Family names by share of the register, in percent; the rest is a long tail of rare names. */
    private static final String[] COMMON_FAMILY = {"Ouédraogo", "Sawadogo", "Kaboré", "Traoré", "Zongo", "Compaoré",
        "Ilboudo", "Nikiéma", "Sanou", "Kafando", "Tiendrébéogo", "Zoungrana"};
    private static final int[] COMMON_FAMILY_SHARE = {12, 8, 6, 5, 4, 4, 3, 3, 3, 2, 2, 2};

    private static final String[] FIRST = {"Aminata", "Fatimata", "Abdoul", "Awa", "Mariam", "Salif", "Issa", "Rasmané",
        "Boukaré", "Djénéba", "Adama", "Ousmane", "Safiatou", "Moussa", "Bintou", "Ibrahim", "Rakiéta", "Seydou",
        "Salamata", "Hamidou", "Alimata", "Souleymane", "Kadidiatou", "Boureima", "Aïssata", "Idrissa", "Zénabo",
        "Lassané", "Habibou", "Wendkouni"};

    private static final String[] SYLLABLES = {"ba", "da", "ga", "ka", "la", "ma", "na", "pa", "sa", "ta", "ya", "za",
        "bo", "do", "go", "ko", "lo", "mo", "no", "po", "so", "to", "yo", "zo", "bi", "di", "ki", "li", "mi", "ni",
        "si", "ti", "bou", "dou", "kou", "lou", "mou", "nou", "sou", "tou", "ré", "ré", "ngo", "nga", "mba"};

    private static final String RARE_FIRST = "Wendlasida";
    private static final String RARE_FAMILY = "Yerbanga-Tiendrebeogo";
    private static final String RARE_PHONE = "+22679990001";
    private static final String RARE_EMAIL = "wendlasida.yerbanga@performance.test";

    @SuppressWarnings("resource")
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
        .withDatabaseName("hms_patient_search_perf")
        .withUsername("hms_test_user")
        .withPassword("hms_test_pass");

    /**
     * Optional: the JDBC URL of a PostgreSQL database to run against instead of a fresh container
     * (same user and password as the container's). The register is seeded there once and kept, so a
     * second run measures without the long seeding.
     */
    private static final String KEPT_DATABASE_URL = System.getenv("HMS_PERF_JDBC_URL");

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
    }

    @Autowired private PatientRepository patients;
    @Autowired private UserRepository users;
    @Autowired private HospitalRepository hospitals;
    @Autowired private PatientHospitalRegistrationRepository registrations;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private EntityManager entityManager;
    @Autowired private PlatformTransactionManager transactionManager;

    private EncryptionKeyRing ringBefore;
    private boolean completeBefore;
    private final List<Hospital> seededHospitals = new ArrayList<>();
    private Hospital here;
    private String rareMrn;
    private final List<String> report = new ArrayList<>();
    private double lastMedianMillis;
    /** The median cost of an empty read-only transaction on this machine, in milliseconds. */
    private double floorMillis;

    @BeforeAll
    void seed() {
        ringBefore = BlindIndexKeyHolder.getRing();
        completeBefore = PatientIndexReads.complete();
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.single());
        PatientIndexReads.setCompleteForTesting(true);
        HospitalContextHolder.setContext(HospitalContext.builder().superAdmin(true).build());
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        // A kept database that already holds the register is measured as it is.
        boolean alreadySeeded = hospitals.findByCodeIgnoreCase("PERF0").isPresent();
        tx.executeWithoutResult(status -> {
            for (int h = 0; h < HOSPITALS; h++) {
                String code = "PERF" + h;
                seededHospitals.add(alreadySeeded ? hospitals.findByCodeIgnoreCase(code).orElseThrow()
                    : hospitals.save(Hospital.builder().name("Clinique fictive " + h).code(code).build()));
            }
        });
        here = seededHospitals.get(0);
        // A seeding that was cut short is taken up where its last whole batch ended.
        int kept = alreadySeeded ? jdbc.queryForObject("SELECT COUNT(*) FROM clinical.patients", Integer.class) : 0;
        Random random = new Random(20261208L + kept);
        long started = System.nanoTime();
        for (int from = kept; from < PATIENTS; from += BATCH) {
            int start = from;
            tx.executeWithoutResult(status -> {
                for (int n = start; n < Math.min(start + BATCH, PATIENTS); n++) {
                    seedPatient(n, random);
                }
                entityManager.flush();
                entityManager.clear();
            });
        }
        jdbc.execute("ANALYZE clinical.patients");
        jdbc.execute("ANALYZE clinical.patient_search_tokens");
        jdbc.execute("ANALYZE clinical.patient_hospital_registrations");
        rareMrn = "PERF0-0000000";
        report.add((kept >= PATIENTS ? "kept register of " : "seeded ") + PATIENTS + " patients over " + HOSPITALS
            + " hospitals in " + (System.nanoTime() - started) / 1_000_000_000 + " s; "
            + jdbc.queryForObject("SELECT COUNT(*) FROM clinical.patient_search_tokens", Long.class) + " token rows; "
            + jdbc.queryForObject("SELECT COUNT(*) FROM clinical.patients p JOIN clinical.patient_hospital_registrations r"
                + " ON r.patient_id = p.id WHERE r.hospital_id = ? AND p.last_name = 'Ouédraogo'", Long.class,
                here.getId()) + " patients named like the most common family name at the measured hospital");
        HospitalContextHolder.setContext(HospitalContext.builder().principalUserId(UUID.randomUUID())
            .activeHospitalId(here.getId()).permittedHospitalIds(Set.of(here.getId())).build());
        // What the measure itself costs here: a read-only transaction around a statement that reads nothing.
        p95("(no search: an empty read-only transaction)", 0, () -> jdbc.queryForObject("SELECT 1", Integer.class));
        floorMillis = lastMedianMillis;
    }

    private void seedPatient(int n, Random random) {
        boolean rare = n == 0;
        String first = rare ? RARE_FIRST : FIRST[skewed(random, FIRST.length)];
        String family = rare ? RARE_FAMILY : familyName(random);
        String middle = !rare && random.nextInt(4) == 0 ? FIRST[random.nextInt(FIRST.length)] : null;
        Hospital hospital = seededHospitals.get(n % HOSPITALS);
        String phone = rare ? RARE_PHONE : String.format("+2267%07d", n);
        User user = users.save(User.builder().username("perf" + n).passwordHash("hashed-password")
            .email("perf" + n + "@performance.test").firstName("Compte").lastName("Fictif")
            .phoneNumber(String.format("+2265%07d", n)).isActive(true).build());
        Patient patient = patients.save(Patient.builder().firstName(first).middleName(middle).lastName(family)
            .dateOfBirth(LocalDate.of(1950, 1, 1).plusDays(random.nextInt(25_000))).gender("F")
            .country("Burkina Faso").phoneNumberPrimary(phone)
            .email(rare ? RARE_EMAIL : (n % 3 == 0 ? "patient" + n + "@performance.test" : null))
            .user(user).hospitalId(hospital.getId()).build());
        registrations.save(PatientHospitalRegistration.builder().patient(patient).hospital(hospital)
            .mrn(hospital.getCode() + "-" + String.format("%07d", n)).registrationDate(LocalDate.of(2026, 9, 1))
            .active(true).build());
    }

    /** One of the common family names by its share, else a made-up rare one. */
    private static String familyName(Random random) {
        int draw = random.nextInt(100);
        int cumulated = 0;
        for (int i = 0; i < COMMON_FAMILY.length; i++) {
            cumulated += COMMON_FAMILY_SHARE[i];
            if (draw < cumulated) {
                return COMMON_FAMILY[i];
            }
        }
        StringBuilder name = new StringBuilder();
        int syllables = 2 + random.nextInt(3);
        for (int i = 0; i < syllables; i++) {
            name.append(SYLLABLES[random.nextInt(SYLLABLES.length)]);
        }
        return Character.toUpperCase(name.charAt(0)) + name.substring(1);
    }

    /** An index drawn so that the first values come up far more often than the last. */
    private static int skewed(Random random, int bound) {
        return Math.min(random.nextInt(bound), random.nextInt(bound));
    }

    @AfterAll
    void restore() {
        HospitalContextHolder.clear();
        BlindIndexKeyHolder.setRingForTesting(ringBefore);
        PatientIndexReads.setCompleteForTesting(completeBefore);
        report.forEach(line -> System.out.println("[patient-search-performance] " + line));
    }

    private void search(String name, String phone, String email, String mrn) {
        patients.searchPatientsExtended(mrn, PatientMatchKeys.nameContainsPattern(name), null,
            PatientMatchKeys.phoneContainsPattern(phone), email == null ? null : "%" + email + "%", here.getId(),
            null, PageRequest.of(0, 20)).getContent().forEach(Patient::getLastName);
    }

    /**
     * Holds a measure to its budget, on a machine that can time it. Where an empty transaction
     * already costs more than {@value #FLOOR_LIMIT_MILLIS} ms (a database behind a port proxy, a
     * processor shared with other builds), a budget of 50 ms measures the machine and not the search:
     * the test is then skipped, and the report still gives every figure next to that floor.
     */
    private void held(double p95Millis, long budgetMillis) {
        assumeTrue(floorMillis <= FLOOR_LIMIT_MILLIS, () -> String.format(
            "an empty read-only transaction takes %.1f ms here: this machine cannot time the budgets", floorMillis));
        assertThat(p95Millis).isLessThan(budgetMillis);
    }

    /** The 95th percentile of the measured runs, in milliseconds. */
    private double p95(String what, long budgetMillis, Runnable call) {
        for (int i = 0; i < WARM_UP_RUNS; i++) {
            run(call);
        }
        long[] nanos = new long[MEASURED_RUNS];
        for (int i = 0; i < MEASURED_RUNS; i++) {
            nanos[i] = run(call);
        }
        Arrays.sort(nanos);
        double p95 = nanos[(int) Math.ceil(MEASURED_RUNS * 0.95) - 1] / 1_000_000.0;
        double median = nanos[MEASURED_RUNS / 2] / 1_000_000.0;
        report.add(String.format("%-48s p95 %7.1f ms, median %7.1f ms, budget %d ms", what, p95, median, budgetMillis));
        lastMedianMillis = median;
        return p95;
    }

    /** One call in a read-only transaction of its own, as a request makes it; the session is not reused. */
    private long run(Runnable call) {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        tx.setReadOnly(true);
        long started = System.nanoTime();
        tx.executeWithoutResult(status -> call.run());
        return System.nanoTime() - started;
    }

    @Test
    @DisplayName("the start of the most common family name (thousands of matches, capped): 300 ms")
    void theStartOfTheMostCommonFamilyName() {
        assertThat(((PatientSearchPage) patients.searchPatientsExtended(null,
            PatientMatchKeys.nameContainsPattern("oue"), null, null, null, here.getId(), null, PageRequest.of(0, 20)))
            .refine()).as("the search is capped and says so").isTrue();
        held(p95("start of the most common family name (oue)", 300, () -> search("oue", null, null, null)), 300);
    }

    @Test
    @DisplayName("a rare whole name: 100 ms")
    void aRareWholeName() {
        assertThat(patients.searchPatientsExtended(null, PatientMatchKeys.nameContainsPattern("Yerbanga"), null, null,
            null, here.getId(), null, PageRequest.of(0, 20)).getTotalElements()).isEqualTo(1);
        held(p95("rare whole name (yerbanga)", 100, () -> search("Yerbanga", null, null, null)), 100);
    }

    @Test
    @DisplayName("two words: 200 ms")
    void twoWords() {
        double common = p95("two words (aminata oued)", 200, () -> search("Aminata Oued", null, null, null));
        double rare = p95("two words (wendlasida yerbanga)", 200, () -> search("Wendlasida Yerbanga", null, null, null));
        held(common, 200);
        held(rare, 200);
    }

    @Test
    @DisplayName("a phone number by its eight digits, a record number, an e-mail address: 50 ms each")
    void exactIdentifiers() {
        double phone = p95("phone, eight digits", 50, () -> search(null, "79990001", null, null));
        double recordNumber = p95("record number", 50, () -> search(null, null, null, rareMrn));
        double email = p95("e-mail address", 50, () -> search(null, null, RARE_EMAIL, null));
        assertThat(patients.findAllByEmailIgnoreCase(RARE_EMAIL)).hasSize(1);
        held(phone, 50);
        held(recordNumber, 50);
        held(email, 50);
    }

    @Test
    @DisplayName("the duplicate check of a registration, every candidate source: 300 ms")
    void theDuplicateCheckOfARegistration() {
        LocalDate born = LocalDate.of(1990, 3, 15);
        Runnable check = () -> {
            String name = "Aminata Ouédraogo";
            String pattern = PatientMatchKeys.nameContainsPattern(name);
            patients.searchPatientsExtended(null, pattern, born.toString(), null, null, here.getId(), true,
                PageRequest.of(0, 20)).getContent();
            patients.searchPatientsExtended(null, pattern, null, null, null, here.getId(), true,
                PageRequest.of(0, 20)).getContent();
            patients.findActiveBornBetweenAtHospital(born.minusDays(1), born.plusDays(1), here.getId(),
                    PageRequest.of(0, PatientRepository.BORN_NEAR_CAP))
                .forEach(p -> PatientMatchKeys.similarName(name, p.getFirstName(), p.getMiddleName(), p.getLastName()));
            patients.findActiveFamilyBornAtHospital(PatientMatchKeys.familyNameKeys(name), born, here.getId(),
                PageRequest.of(0, PatientRepository.FAMILY_DOB_CAP)).forEach(Patient::getLastName);
            patients.findAllByPhoneSubscriberAtHospital("%70001002", here.getId(),
                PageRequest.of(0, PatientRepository.PHONE_SUBSCRIBER_CAP)).forEach(Patient::getLastName);
        };
        held(p95("duplicate check on registration", 300, check), 300);
    }

    @Test
    @DisplayName("planned once for every value, the name lookup still starts from the token and reads no table whole")
    void thePlanUsesTheIndexes() {
        String commonToken = BlindIndex.token(Label.PATIENT_NAME_PART, "oue");
        // The statement PatientIndexCandidates builds for one typed word at one hospital, as SQL.
        String lookup = "SELECT p.id FROM clinical.patient_search_tokens t0"
            + " JOIN clinical.patients p ON p.id = t0.patient_id"
            + " WHERE t0.token IN ($1) AND EXISTS (SELECT 1 FROM clinical.patient_hospital_registrations r"
            + " WHERE r.patient_id = p.id AND r.is_active = true AND r.hospital_id = $2"
            + " AND ((p.hospital_id IS NOT NULL AND p.hospital_id IN ($2))"
            + " OR (r.hospital_id IS NOT NULL AND r.hospital_id IN ($2))))"
            + " GROUP BY p.id ORDER BY p.id FETCH FIRST 201 ROWS ONLY";
        // The plan the database keeps for a prepared statement, whatever the token: the one a server
        // that has run the search a few times is on.
        String plan = new TransactionTemplate(transactionManager).execute(status -> {
            jdbc.execute("SET LOCAL plan_cache_mode = force_generic_plan");
            jdbc.execute("PREPARE perf_name_lookup(text, uuid) AS " + lookup);
            try {
                return String.join("\n", jdbc.queryForList("EXPLAIN (ANALYZE, TIMING OFF)"
                    + " EXECUTE perf_name_lookup('" + commonToken + "', '" + here.getId() + "')", String.class));
            } finally {
                jdbc.execute("DEALLOCATE perf_name_lookup");
            }
        });
        report.add("plan kept for the name lookup, run for the start of the most common family name:\n" + plan);
        assertThat(plan).contains("pk_patient_search_tokens").contains("idx_phr_patient")
            .doesNotContain("Seq Scan");
    }
}

package com.example.hms.service.watch;

import com.example.hms.HmsApplication;
import com.example.hms.enums.WatchFindingStatus;
import com.example.hms.enums.WatchFunction;
import com.example.hms.enums.WatchRule;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.platform.WatchFinding;
import com.example.hms.payload.dto.watch.WatchOverviewDTO;
import com.example.hms.payload.dto.watch.WatchOverviewDTO.State;
import com.example.hms.repository.watch.WatchFindingRepository;
import com.example.hms.security.audit.CrossTenantReadAudit;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.security.tenant.ActingScopeTestSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.springframework.web.util.HtmlUtils;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The agents switched on, on the schema the migrations build, as dev runs them. */
@Testcontainers
@SpringBootTest(classes = HmsApplication.class)
@ActiveProfiles("test")
@DisplayName("Watch agents on PostgreSQL")
class WatchAgentsIT {

    @Container
    @SuppressWarnings("resource")
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
        .withDatabaseName("hms_watch").withUsername("hms_test_user").withPassword("hms_test_pass");

    @DynamicPropertySource
    static void dev(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        registry.add("spring.liquibase.enabled", () -> "true");
        registry.add("spring.sql.init.mode", () -> "never");
        registry.add("app.watch.enabled", () -> "true");
        registry.add("app.watch.recheck-delay", () -> "0s");
        registry.add("app.watch.round", () -> "PT1H");
    }

    private static final UUID HOSPITAL = UUID.randomUUID();
    private static final UUID PATIENT = UUID.randomUUID();

    /** The roots listed under Limits in docs/watch-agents.md. */
    private static final List<String> NOT_WATCHED = List.of("/billing", "/patient-insurances", "/me/patient", "/reception",
        "/pharmacies", "/pharmacy-registry");

    @TempDir
    private Path folder;
    @Autowired
    private MainWatchAgent mainAgent;
    @Autowired
    private WatchActivityLog activityLog;
    @Autowired
    private WatchConsoleService console;
    @Autowired
    private WatchFindingRepository findings;
    @Autowired
    private WebApplicationContext context;
    @Autowired
    private PlatformTransactionManager transactions;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private BillingWatchAgent billingAgent;
    @Autowired
    private PharmacyWatchAgent pharmacyAgent;
    @Autowired
    private PrescribingWatchAgent prescribingAgent;
    @Autowired
    private LabWatchAgent labAgent;
    @Autowired
    private StayWatchAgent stayAgent;
    @Autowired
    private BloodBankWatchAgent bloodBankAgent;
    @Autowired
    private com.example.hms.security.LoginAttemptService signInThrottle;
    @Autowired
    private com.example.hms.cdshooks.rules.CdsRuleEngine medicineChecks;
    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping handlerMapping;
    @MockitoSpyBean
    private CrossTenantReadAudit readAudit;

    @Test
    void aRepeatedFailureGoesFromReportToWorkbookToFixed() throws IOException {
        activityLog.note(WatchFunction.STOCK, "GET", true, "/pharmacy/stock-counts", 500, 40);
        mainAgent.round();
        assertThat(state(WatchFunction.STOCK)).as("one failed read is not confirmed by itself").isEqualTo(State.CHECKING);

        // Longer ago than one moment.
        WatchFinding first = findings.findByStatusInOrderByFirstSeenAtAsc(List.of(WatchFindingStatus.CHECKING,
            WatchFindingStatus.REPORTED)).stream().filter(open -> open.getFunction() == WatchFunction.STOCK).findFirst().orElseThrow();
        first.setFirstSeenAt(first.getFirstSeenAt().minusSeconds(20));
        findings.saveAndFlush(first);
        activityLog.note(WatchFunction.STOCK, "GET", true, "/pharmacy/stock-counts", 500, 40);
        mainAgent.round();

        WatchFinding finding = confirmed(WatchFunction.STOCK);
        assertThat(state(WatchFunction.STOCK)).isEqualTo(State.ISSUE);
        assertThat(state(WatchFunction.INSURER_CLAIMS)).isEqualTo(State.NOT_USED);

        List<String> sheets = new ArrayList<>();
        String text = sheetTexts(console.workbook(Locale.FRENCH), sheets);
        assertThat(sheets).hasSize(4);
        assertThat(text).contains("Critique", "Élevée", "Moyenne", "Faible", "F-%03d".formatted(finding.getFindingNumber()),
            "Stock de pharmacie", "GET /pharmacy/stock-counts");

        assertThat(console.resolve(finding.getId(), 1781).fixedInPullRequest()).isEqualTo(1781);
        assertThat(sheetTexts(console.workbook(Locale.FRENCH))).contains("Corrigé par la PR", "Corrigé");
        activityLog.note(WatchFunction.STOCK, "GET", true, "/pharmacy/stock-counts", 200, 40);
        assertThat(state(WatchFunction.STOCK)).isEqualTo(State.WORKING);

        // What a round read before the fix was marked cannot bring the issue back.
        finding.setOccurrences(9);
        assertThatThrownBy(() -> findings.saveAndFlush(finding)).isInstanceOf(OptimisticLockingFailureException.class);
        assertThat(state(WatchFunction.STOCK)).isEqualTo(State.WORKING);
        UUID id = finding.getId();
        assertThatThrownBy(() -> console.resolve(id, null)).isInstanceOf(BusinessException.class);
        UUID unknown = UUID.randomUUID();
        assertThatThrownBy(() -> console.resolve(unknown, null)).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void aFixMarkedOnWhatARoundHasSinceChangedIsRefused() {
        activityLog.note(WatchFunction.PHARMACY_SALES, "POST", false, "/pharmacy-sales", 500, 40);
        mainAgent.round();
        activityLog.note(WatchFunction.PHARMACY_SALES, "POST", false, "/pharmacy-sales", 500, 40);
        mainAgent.round();
        UUID id = confirmed(WatchFunction.PHARMACY_SALES).getId();
        TransactionTemplate marking = new TransactionTemplate(transactions);
        TransactionTemplate round = new TransactionTemplate(transactions);
        round.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

        assertThatThrownBy(() -> marking.executeWithoutResult(status -> {
            findings.findById(id).orElseThrow();
            round.executeWithoutResult(inner -> findings.findById(id).orElseThrow().setOccurrences(7));
            console.resolve(id, null);
        })).isInstanceOf(OptimisticLockingFailureException.class);

        assertThat(findings.findById(id).orElseThrow().getOccurrences()).as("the round's count is kept").isEqualTo(7);
        assertThat(console.resolve(id, null).status()).isEqualTo(WatchFindingStatus.RESOLVED);
    }

    private String sheetTexts(byte[] workbook) throws IOException {
        return sheetTexts(workbook, new ArrayList<>());
    }

    /** Through its index, as a spreadsheet program opens it. */
    private String sheetTexts(byte[] workbook, List<String> sheets) throws IOException {
        StringBuilder text = new StringBuilder();
        Path file = Files.write(folder.resolve("findings-" + UUID.randomUUID() + ".xlsx"), workbook);
        try (ZipFile zip = new ZipFile(file.toFile())) {
            for (ZipEntry entry : Collections.list(zip.entries())) {
                if (entry.getName().startsWith("xl/worksheets/sheet")) {
                    sheets.add(entry.getName());
                }
                // Accented letters are written as character references.
                text.append(HtmlUtils.htmlUnescape(
                    new String(zip.getInputStream(entry).readAllBytes(), StandardCharsets.UTF_8)));
            }
        }
        return text.toString();
    }

    /** What a restart used to lose: the count is in the database, and every server adds to it. */
    @Test
    void theDaysCountOutlivesARestartAndAddsUpEveryServer() {
        long before = usesToday(WatchFunction.DISPENSING);
        activityLog.note(WatchFunction.DISPENSING, "GET", true, "/pharmacy/dispense", 200, 40);
        activityLog.note(WatchFunction.DISPENSING, "GET", true, "/pharmacy/dispense", 200, 40);
        assertThat(usesToday(WatchFunction.DISPENSING)).as("not saved yet").isEqualTo(before + 2);

        mainAgent.saveUses();
        assertThat(activityLog.unsavedUses()).isEmpty();
        assertThat(usesToday(WatchFunction.DISPENSING)).as("saved, and counted once").isEqualTo(before + 2);

        new TransactionTemplate(transactions).executeWithoutResult(status ->
            findings.addUses(LocalDate.now(), WatchFunction.DISPENSING.name(), 3));
        assertThat(usesToday(WatchFunction.DISPENSING)).as("another server's").isEqualTo(before + 5);
        assertThat(state(WatchFunction.DISPENSING)).isIn(State.WORKING, State.CHECKING, State.ISSUE);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM platform.watch_uses WHERE use_day < ?", Long.class,
            LocalDate.now())).as("each day has its own count").isZero();
    }

    private long usesToday(WatchFunction function) {
        return console.overview().functions().stream().filter(entry -> entry.function() == function).findFirst()
            .orElseThrow().usesToday();
    }

    @Test
    @WithMockUser(authorities = "ROLE_SUPER_ADMIN")
    void aFixNamesItsPullRequestByNumberOnly() throws Exception {
        MockMvc mvc = MockMvcBuilders.webAppContextSetup(context).build();
        activityLog.note(WatchFunction.INSURER_CLAIMS, "POST", false, "/pharmacy/claims", 500, 40);
        mainAgent.round();
        mainAgent.round();
        UUID id = confirmed(WatchFunction.INSURER_CLAIMS).getId();
        try {
            HospitalContextHolder.clear();
            ActingScopeTestSupport.globalSuperAdmin(UUID.randomUUID());
            // A fraction is refused too: read as 1790, it would name another pull request than the one sent.
            for (String refused : List.of("{\"pullRequest\":\"Awa\"}", "{\"pullRequest\":0}", "{\"pullRequest\":10000000}",
                "{\"pullRequest\":1790.9}")) {
                mvc.perform(post("/super-admin/watch/findings/{id}/resolve", id).contentType(MediaType.APPLICATION_JSON)
                    .content(refused)).andExpect(status().isBadRequest());
            }
            assertThat(findings.findById(id).orElseThrow().getStatus()).isEqualTo(WatchFindingStatus.CONFIRMED);

            mvc.perform(post("/super-admin/watch/findings/{id}/resolve", id).contentType(MediaType.APPLICATION_JSON)
                .content("{\"pullRequest\":1781}")).andExpect(status().isOk());
        } finally {
            HospitalContextHolder.clear();
        }
        assertThat(findings.findById(id).orElseThrow()).returns(WatchFindingStatus.RESOLVED, WatchFinding::getStatus)
            .returns(1781, WatchFinding::getFixedInPullRequest);
    }

    private WatchFinding confirmed(WatchFunction function) {
        return findings.findByStatusInOrderByFirstSeenAtAsc(List.of(WatchFindingStatus.CONFIRMED)).stream()
            .filter(candidate -> candidate.getFunction() == function).findFirst().orElseThrow();
    }

    @Test
    void theRecordRulesRunOnTheRealTables() {
        LocalDateTime to = LocalDateTime.now();
        LocalDateTime from = to.minusHours(1);
        assertThatCode(() -> {
            findings.fillsFromStock(from, to);
            findings.dispenseMovements(List.of(UUID.randomUUID()), from, to);
            findings.invoicePayments(from, to);
            findings.pharmacyPayments(from, to);
            findings.signedWithoutSignature(from, to);
            findings.criticalResultsWithoutAlert(from, to);
            findings.closedStaysHoldingABed();
            findings.transfusionsWithoutTheirSafeguards(from, to);
            findings.closedAfter(WatchRule.SERVER_ERROR, "GET", "/pharmacy-sales", from);
        }).doesNotThrowAnyException();
    }

    @Test
    @WithMockUser(authorities = "ROLE_SUPER_ADMIN")
    void aRequestThroughTheApplicationIsNoted() throws Exception {
        MockMvc mvc = MockMvcBuilders.webAppContextSetup(context).build();
        LocalDateTime before = LocalDateTime.now().minusSeconds(1);
        mvc.perform(get("/cash-sessions/{id}", UUID.randomUUID()));

        assertThat(activityLog.between(before, LocalDateTime.now())).anySatisfy(activity -> {
            assertThat(activity.function()).isEqualTo(WatchFunction.CASH_DESK);
            assertThat(activity.route()).isEqualTo("/cash-sessions/{id}");
        });
    }

    @Test
    void aPaymentConfirmedLateIsComparedWithTheOneDeclaredBesideIt() {
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime declared = now.minusHours(3);
        UUID repeated = UUID.randomUUID();
        withoutParents(jdbc -> {
            UUID invoice = UUID.randomUUID();
            UUID patient = UUID.randomUUID();
            invoicePayment(jdbc, UUID.randomUUID(), invoice, patient, declared, now.minusHours(2));
            invoicePayment(jdbc, repeated, invoice, patient, declared.plusSeconds(4), now.minusMinutes(5));
            assertThat(billingAgent.readRecords(now.minusMinutes(30), now)).singleElement()
                .satisfies(signal -> assertThat(signal.referenceId()).isEqualTo(repeated));

            jdbc.update("UPDATE billing.payment_transactions SET status = 'PENDING' WHERE id = ?", repeated);
            assertThat(billingAgent.readRecords(now.minusMinutes(30), now)).as("not counted yet").isEmpty();
        });
    }

    @Test
    void aCounterSaleRecordedTwiceIsFoundWithoutAPatient() {
        LocalDateTime now = LocalDateTime.now();
        UUID repeated = UUID.randomUUID();
        withoutParents(jdbc -> {
            UUID pharmacy = UUID.randomUUID();
            UUID seller = UUID.randomUUID();
            UUID first = UUID.randomUUID();
            counterSale(jdbc, first, pharmacy, seller, now.minusMinutes(5));
            counterSale(jdbc, repeated, pharmacy, seller, now.minusMinutes(5).plusSeconds(1));
            assertThat(pharmacyAgent.readRecords(now.minusMinutes(30), now)).singleElement()
                .satisfies(signal -> assertThat(signal.referenceId()).isEqualTo(repeated));

            jdbc.update("UPDATE clinical.pharmacy_sales SET currency = 'xof ' WHERE id = ?", repeated);
            assertThat(pharmacyAgent.readRecords(now.minusMinutes(30), now)).as("the same currency, typed otherwise").hasSize(1);
            jdbc.update("UPDATE clinical.pharmacy_sales SET currency = 'EUR' WHERE id = ?", repeated);
            assertThat(pharmacyAgent.readRecords(now.minusMinutes(30), now)).as("another currency").isEmpty();

            jdbc.update("UPDATE clinical.pharmacy_sales SET currency = 'XOF', patient_id = ? WHERE id IN (?, ?)", PATIENT,
                first, repeated);
            assertThat(pharmacyAgent.readRecords(now.minusMinutes(30), now)).as("one buyer, one pharmacy").hasSize(1);
            jdbc.update("UPDATE clinical.pharmacy_sales SET pharmacy_id = ? WHERE id = ?", UUID.randomUUID(), repeated);
            assertThat(pharmacyAgent.readRecords(now.minusMinutes(30), now)).as("two pharmacies").isEmpty();
        });
    }

    @Test
    void aPharmacyPaymentRecordedTwiceIsFoundHoweverItsCurrencyIsTyped() {
        LocalDateTime now = LocalDateTime.now();
        UUID repeated = UUID.randomUUID();
        withoutParents(jdbc -> {
            UUID dispense = UUID.randomUUID();
            UUID cashier = UUID.randomUUID();
            pharmacyPayment(jdbc, UUID.randomUUID(), dispense, cashier, "XOF", now.minusMinutes(5));
            pharmacyPayment(jdbc, repeated, dispense, cashier, " xof", now.minusMinutes(5).plusSeconds(1));
            assertThat(pharmacyAgent.readRecords(now.minusMinutes(30), now)).singleElement()
                .satisfies(signal -> assertThat(signal.referenceId()).isEqualTo(repeated));

            jdbc.update("UPDATE billing.pharmacy_payments SET currency = 'EUR' WHERE id = ?", repeated);
            assertThat(pharmacyAgent.readRecords(now.minusMinutes(30), now)).as("another currency").isEmpty();
        });
    }

    @Test
    void aPrescriptionSignedWithoutItsProofIsFoundAndAWholeSignatureIsNot() {
        LocalDateTime now = LocalDateTime.now();
        UUID noProof = UUID.randomUUID();
        UUID noSigner = UUID.randomUUID();
        withoutParents(jdbc -> {
            UUID signer = UUID.randomUUID();
            prescription(jdbc, UUID.randomUUID(), now.minusMinutes(5), signer, "digest");
            prescription(jdbc, UUID.randomUUID(), null, null, null);
            prescription(jdbc, noProof, now.minusMinutes(4), signer, null);
            prescription(jdbc, noSigner, now.minusMinutes(3), null, "digest");
            prescription(jdbc, UUID.randomUUID(), now.minusHours(2), signer, null);

            assertThat(prescribingAgent.readRecords(now.minusMinutes(30), now))
                .allSatisfy(signal -> assertThat(signal.rule()).isEqualTo(WatchRule.SIGNED_WITHOUT_SIGNATURE))
                .extracting(WatchSignal::referenceId).containsExactlyInAnyOrder(noProof, noSigner);
        });
    }

    private static void prescription(JdbcTemplate jdbc, UUID id, LocalDateTime signedAt, UUID signer, String digest) {
        jdbc.update("INSERT INTO clinical.prescriptions (id, patient_id, hospital_id, staff_id, assignment_id, encounter_id, "
            + "medication_name, status, take_home, allergies_reviewed, contraindications_reviewed, controlled_substance, "
            + "inpatient_order, interactions_reviewed, requires_cosign, signed_at, signed_by_staff_id, signature_value, "
            + "created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, 'Test', 'SIGNED', false, false, false, false, false, false, "
            + "false, ?, ?, ?, now(), now())", id, PATIENT, HOSPITAL, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
            signedAt == null ? null : stored(signedAt), signer, digest);
    }

    /** The sign-in throttle the application runs is wired to the agents: a lock there is counted here. */
    @Test
    void theSignInThrottleTellsTheAgentsOfALock() {
        LocalDateTime before = LocalDateTime.now().minusSeconds(1);
        String name = "watch-it-" + UUID.randomUUID();
        for (int attempt = 0; attempt < 5; attempt++) {
            signInThrottle.recordFailure(name);
        }

        assertThat(activityLog.unsavedLocks()).filteredOn(at -> at.isAfter(before)).hasSize(1);
    }

    /**
     * What a restart used to lose: a failure waits in the database, where the round reads it whichever server saved it,
     * once. A lock's time waits there too, and is deleted when it is too old to be read.
     */
    @Test
    void aFailureAndALockWaitInTheDatabaseAndTheRoundReadsThemOnce() {
        String route = "/pharmacy/claims/{id}/watch-it-" + UUID.randomUUID();
        activityLog.note(WatchFunction.INSURER_CLAIMS, "PUT", false, route, 500, 40);
        activityLog.noteLock();
        mainAgent.saveFailures();

        assertThat(activityLog.unsavedFailures()).isEmpty();
        assertThat(activityLog.unsavedLocks()).isEmpty();
        assertThat(jdbcTemplate.queryForMap("SELECT rule_code, function_code, http_method, response_code, reads_only "
            + "FROM platform.watch_failures_waiting WHERE route = ?", route))
            .containsEntry("rule_code", "SERVER_ERROR").containsEntry("function_code", "INSURER_CLAIMS")
            .containsEntry("http_method", "PUT").containsEntry("response_code", 500).containsEntry("reads_only", false);
        // Another server's, and one written by a version whose rule this one does not know.
        LocalDateTime at = stored(LocalDateTime.now());
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            findings.keepFailure(UUID.randomUUID(), "SERVER_ERROR", "INSURER_CLAIMS", "PUT", route, 500, false, at);
            findings.keepLock(UUID.randomUUID(), at.minusDays(3));
        });
        jdbcTemplate.update("INSERT INTO platform.watch_failures_waiting (id, rule_code, function_code, http_method, route, "
            + "response_code, reads_only, seen_at) VALUES (?, 'A_RULE_OF_TOMORROW', 'INSURER_CLAIMS', 'PUT', ?, 500, false, ?)",
            UUID.randomUUID(), route, at);

        mainAgent.round();

        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM platform.watch_failures_waiting", Long.class)).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT occurrences FROM platform.watch_findings WHERE route = ?",
            Integer.class, route)).as("this server's and the other's, one issue").isEqualTo(2);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM platform.watch_account_locks "
            + "WHERE locked_at < now() - interval '2 days'", Long.class)).as("too old to be read").isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM platform.watch_account_locks", Long.class))
            .as("the recent one is kept for the burst rule").isPositive();
        mainAgent.round();
        assertThat(jdbcTemplate.queryForObject("SELECT occurrences FROM platform.watch_findings WHERE route = ?",
            Integer.class, route)).as("read once").isEqualTo(2);
        // The other tests read this function's state.
        jdbcTemplate.update("DELETE FROM platform.watch_findings WHERE route = ?", route);
    }

    /** The engine the application runs is wired to the agents: a check that breaks there reaches the page. */
    @Test
    void theMedicineChecksTellTheAgentsOfACheckThatBroke() {
        LocalDateTime before = LocalDateTime.now().minusSeconds(1);
        org.springframework.test.util.ReflectionTestUtils.invokeMethod(medicineChecks, "tellCheckFailed", "watch-it-check");

        assertThat(activityLog.unsavedFailures()).filteredOn(activity -> activity.at().isAfter(before)).anySatisfy(activity -> {
            assertThat(activity.function()).isEqualTo(WatchFunction.MEDICINE_CHECKS);
            assertThat(activity.route()).isEqualTo("watch-it-check");
            assertThat(activity.fault()).isEqualTo(WatchRule.CHECK_FAILED);
        });
    }

    @Test
    void aCriticalResultReleasedWithoutItsAlertIsFoundAndTheOthersAreNot() {
        LocalDateTime now = LocalDateTime.now();
        UUID unalerted = UUID.randomUUID();
        withoutParents(jdbc -> {
            UUID order = UUID.randomUUID();
            labResult(jdbc, unalerted, order, "CRITICAL", true, now.minusMinutes(5), null);
            labResult(jdbc, UUID.randomUUID(), order, "CRITICAL", true, now.minusMinutes(5), now.minusMinutes(5));
            labResult(jdbc, UUID.randomUUID(), order, "CRITICAL", false, null, null);
            labResult(jdbc, UUID.randomUUID(), order, "HIGH", true, now.minusMinutes(5), null);
            labResult(jdbc, UUID.randomUUID(), order, "CRITICAL", true, now.minusHours(2), null);

            assertThat(labAgent.readRecords(now.minusMinutes(30), now)).singleElement().satisfies(signal -> {
                assertThat(signal.rule()).isEqualTo(WatchRule.CRITICAL_RESULT_WITHOUT_ALERT);
                assertThat(signal.referenceId()).isEqualTo(unalerted);
            });
        });
    }

    private static void labResult(JdbcTemplate jdbc, UUID id, UUID order, String flag, boolean released,
                                  LocalDateTime releasedAt, LocalDateTime alertedAt) {
        jdbc.update("INSERT INTO lab.lab_results (id, lab_order_id, result_value, result_date, actor_type, acknowledged, "
            + "critical_escalation_level, critical_backlog, abnormal_flag, released, released_at, critical_notified_at, "
            + "created_at, updated_at) VALUES (?, ?, '1', now(), 'SYSTEM', false, 0, false, ?, ?, ?, ?, now(), now())",
            id, order, flag, released, releasedAt == null ? null : stored(releasedAt),
            alertedAt == null ? null : stored(alertedAt));
    }

    @Test
    void aDischargedStayThatStillHoldsItsBedIsFoundAndAnOpenOrReleasedOneIsNot() {
        LocalDateTime now = LocalDateTime.now();
        UUID stillInBed = UUID.randomUUID();
        withoutParents(jdbc -> {
            UUID open = UUID.randomUUID();
            UUID released = UUID.randomUUID();
            admission(jdbc, stillInBed, "DISCHARGED");
            admission(jdbc, open, "ACTIVE");
            admission(jdbc, released, "DISCHARGED");
            bedStay(jdbc, stillInBed, null);
            bedStay(jdbc, open, null);
            bedStay(jdbc, released, now.minusMinutes(5));

            assertThat(stayAgent.readRecords(now.minusMinutes(30), now)).singleElement().satisfies(signal -> {
                assertThat(signal.rule()).isEqualTo(WatchRule.CLOSED_STAY_HOLDS_BED);
                assertThat(signal.referenceId()).isEqualTo(stillInBed);
            });
        });
    }

    private static void admission(JdbcTemplate jdbc, UUID id, String status) {
        jdbc.update("INSERT INTO public.admissions (id, patient_id, hospital_id, admitting_provider_id, admission_date_time, "
            + "chief_complaint, acuity_level, admission_type, status, created_at, updated_at) "
            + "VALUES (?, ?, ?, ?, now(), 'test', 'LEVEL_3_MAJOR', 'EMERGENCY', ?, now(), now())", id, UUID.randomUUID(),
            HOSPITAL, UUID.randomUUID(), status);
    }

    private static void bedStay(JdbcTemplate jdbc, UUID admission, LocalDateTime endedAt) {
        jdbc.update("INSERT INTO clinical.admission_bed_stays (id, hospital_id, admission_id, started_at, ended_at, "
            + "created_at, updated_at) VALUES (?, ?, ?, now() - interval '1 day', ?, now(), now())", UUID.randomUUID(),
            HOSPITAL, admission, endedAt == null ? null : stored(endedAt));
    }

    @Test
    void aTransfusionCheckedByOnePersonOrWithAnotherRequestsBagIsFoundAndASafeOneIsNot() {
        LocalDateTime now = LocalDateTime.now();
        UUID alone = UUID.randomUUID();
        UUID otherBag = UUID.randomUUID();
        UUID otherPatient = UUID.randomUUID();
        UUID unchecked = UUID.randomUUID();
        UUID hungByNobody = UUID.randomUUID();
        withoutParents(jdbc -> {
            UUID request = UUID.randomUUID();
            UUID nurse = UUID.randomUUID();
            jdbc.update("INSERT INTO clinical.transfusion_requests (id, patient_id, hospital_id, product_type, "
                + "units_requested, indication) VALUES (?, ?, ?, 'RED_CELLS', 1, 'test')", request, PATIENT, HOSPITAL);
            transfusion(jdbc, UUID.randomUUID(), request, bag(jdbc, request), PATIENT, nurse, UUID.randomUUID(), now);
            transfusion(jdbc, alone, request, bag(jdbc, request), PATIENT, nurse, nurse, now);
            transfusion(jdbc, otherBag, request, bag(jdbc, UUID.randomUUID()), PATIENT, nurse, UUID.randomUUID(), now);
            transfusion(jdbc, otherPatient, request, bag(jdbc, request), UUID.randomUUID(), nurse, UUID.randomUUID(), now);
            transfusion(jdbc, unchecked, request, bag(jdbc, request), PATIENT, nurse, null, now);
            transfusion(jdbc, hungByNobody, request, bag(jdbc, request), PATIENT, null, UUID.randomUUID(), now);
            transfusion(jdbc, UUID.randomUUID(), request, bag(jdbc, request), PATIENT, nurse, nurse, now.minusHours(2));

            assertThat(bloodBankAgent.readRecords(now.minusMinutes(30), now.plusMinutes(1)))
                .allSatisfy(signal -> assertThat(signal.rule()).isEqualTo(WatchRule.TRANSFUSION_WITHOUT_SAFEGUARD))
                .extracting(WatchSignal::referenceId)
                .containsExactlyInAnyOrder(alone, otherBag, otherPatient, unchecked, hungByNobody);
        });
    }

    private static UUID bag(JdbcTemplate jdbc, UUID request) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO clinical.blood_units (id, hospital_id, request_id, unit_number, product_type, abo_group, "
            + "rh_factor, expires_on, status) VALUES (?, ?, ?, ?, 'RED_CELLS', 'O', 'POSITIVE', current_date + 10, "
            + "'TRANSFUSED')", id, HOSPITAL, request,
            id.toString().substring(0, 20));
        return id;
    }

    private static void transfusion(JdbcTemplate jdbc, UUID id, UUID request, UUID bag, UUID patient, UUID hungBy,
                                    UUID checkedBy, LocalDateTime startedAt) {
        jdbc.update("INSERT INTO clinical.transfusion_administrations (id, request_id, blood_unit_id, patient_id, hospital_id, "
            + "status, started_at, administered_by_staff_id, verified_by_staff_id) VALUES (?, ?, ?, ?, ?, 'IN_PROGRESS', ?, ?, ?)",
            id, request, bag, patient, HOSPITAL, stored(startedAt), hungBy, checkedBy);
    }

    /** Rows without the invoice, pharmacy and people they name, gone again at the end. */
    private void withoutParents(Consumer<JdbcTemplate> work) {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            status.setRollbackOnly();
            jdbcTemplate.execute("SET LOCAL session_replication_role = replica");
            work.accept(jdbcTemplate);
        });
    }

    private static void invoicePayment(JdbcTemplate jdbc, UUID id, UUID invoice, UUID by, LocalDateTime at,
                                       LocalDateTime confirmedAt) {
        jdbc.update("INSERT INTO billing.payment_transactions (id, invoice_id, amount, payment_date, payment_method, "
            + "recorded_by, status, confirmed_at, created_at, updated_at) "
            + "VALUES (?, ?, 5000, current_date, 'CASH', ?, 'CONFIRMED', ?, ?, ?)", id, invoice, by,
            stored(confirmedAt), stored(at), stored(at));
    }

    private static void pharmacyPayment(JdbcTemplate jdbc, UUID id, UUID dispense, UUID by, String currency,
                                        LocalDateTime at) {
        jdbc.update("INSERT INTO billing.pharmacy_payments (id, dispense_id, patient_id, hospital_id, payment_method, "
            + "amount, currency, received_by, status, created_at, updated_at) "
            + "VALUES (?, ?, ?, ?, 'CASH', 500, ?, ?, 'POSTED', ?, ?)", id, dispense, PATIENT, HOSPITAL,
            currency, by, stored(at), stored(at));
    }

    private static void counterSale(JdbcTemplate jdbc, UUID id, UUID pharmacy, UUID seller, LocalDateTime at) {
        jdbc.update("INSERT INTO clinical.pharmacy_sales (id, pharmacy_id, hospital_id, sold_by, sale_date, payment_method, "
            + "total_amount, currency, status, created_at, updated_at) "
            + "VALUES (?, ?, ?, ?, ?, 'CASH', 500, 'XOF', 'COMPLETED', ?, ?)", id, pharmacy, HOSPITAL, seller,
            stored(at), stored(at), stored(at));
    }

    /** Hibernate keeps times in UTC (hibernate.jdbc.time_zone); a plain insert has to do the same. */
    private static LocalDateTime stored(LocalDateTime at) {
        return at.atZone(ZoneId.systemDefault()).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();
    }

    @Test
    void everyPharmacyAndBillingRouteIsWatchedOrListedAsNotWatched() throws IOException {
        String limits = Files.readString(Path.of("..", "docs", "watch-agents.md"));
        Pattern area = Pattern.compile("pharmac|invoice|billing|cash|payment|claim|dispens");
        List<String> routes = handlerMapping.getHandlerMethods().keySet().stream()
            .flatMap(mapping -> mapping.getPatternValues().stream()).filter(route -> area.matcher(route).find()).toList();

        assertThat(routes).contains("/pharmacy/inventory/lots", "/pharmacy/refunds/{id}/pay");
        assertThat(routes.stream().filter(route -> WatchFunction.ofRoute(route).isEmpty())
            .filter(route -> NOT_WATCHED.stream().noneMatch(root -> route.startsWith(root + "/") || route.equals(root))))
            .as("watch it in WatchFunction, or list it under Limits in docs/watch-agents.md and here").isEmpty();
        assertThat(limits).contains(NOT_WATCHED.stream().map(root -> "`" + root + "`").toArray(String[]::new));
    }

    /** The page asks every five seconds: the visit is in the audit log once, not once per refresh. */
    @Test
    @WithMockUser(authorities = "ROLE_SUPER_ADMIN")
    void anOpenPageIsOneVisitInTheAuditLog() throws Exception {
        MockMvc mvc = MockMvcBuilders.webAppContextSetup(context).build();
        UUID admin = UUID.randomUUID();
        doReturn(true).when(readAudit).recordGlobalViewRequest(any(), any(), any(), any());
        try {
            for (int refresh = 0; refresh < 3; refresh++) {
                HospitalContextHolder.clear();
                ActingScopeTestSupport.globalSuperAdmin(admin);
                mvc.perform(get("/super-admin/watch")).andExpect(status().isOk());
            }
            verify(readAudit).recordGlobalViewRequest(admin, null, "GET", "/super-admin/watch");
        } finally {
            HospitalContextHolder.clear();
        }
    }

    private State state(WatchFunction function) {
        WatchOverviewDTO overview = console.overview();
        assertThat(overview.enabled()).isTrue();
        return overview.functions().stream().filter(entry -> entry.function() == function).findFirst().orElseThrow().state();
    }
}

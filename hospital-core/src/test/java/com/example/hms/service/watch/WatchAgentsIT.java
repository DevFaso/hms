package com.example.hms.service.watch;

import com.example.hms.HmsApplication;
import com.example.hms.enums.WatchFindingStatus;
import com.example.hms.enums.WatchFunction;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.platform.WatchFinding;
import com.example.hms.payload.dto.watch.WatchOverviewDTO;
import com.example.hms.payload.dto.watch.WatchOverviewDTO.State;
import com.example.hms.repository.watch.WatchFindingRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.util.HtmlUtils;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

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

    @Test
    void aRepeatedFailureGoesFromReportToWorkbookToFixed() throws IOException {
        activityLog.note(WatchFunction.STOCK, "GET", true, "/pharmacy/stock-counts", 500, 40);
        mainAgent.round();
        assertThat(state(WatchFunction.STOCK)).as("one failed read is not confirmed by itself").isEqualTo(State.CHECKING);

        activityLog.note(WatchFunction.STOCK, "GET", true, "/pharmacy/stock-counts", 500, 40);
        mainAgent.round();

        WatchFinding finding = confirmed(WatchFunction.STOCK);
        assertThat(state(WatchFunction.STOCK)).isEqualTo(State.ISSUE);
        assertThat(state(WatchFunction.INSURER_CLAIMS)).isEqualTo(State.NOT_USED);

        List<String> sheets = new ArrayList<>();
        StringBuilder text = new StringBuilder();
        // Through its index, as a spreadsheet program opens it.
        Path workbook = Files.write(folder.resolve("findings.xlsx"), console.workbook(Locale.FRENCH));
        try (ZipFile zip = new ZipFile(workbook.toFile())) {
            for (ZipEntry entry : Collections.list(zip.entries())) {
                if (entry.getName().startsWith("xl/worksheets/sheet")) {
                    sheets.add(entry.getName());
                }
                // Accented letters are written as character references.
                text.append(HtmlUtils.htmlUnescape(
                    new String(zip.getInputStream(entry).readAllBytes(), StandardCharsets.UTF_8)));
            }
        }
        assertThat(sheets).hasSize(4);
        assertThat(text).contains("Critique", "Élevée", "Moyenne", "Faible", "F-%03d".formatted(finding.getFindingNumber()),
            "Stock de pharmacie", "GET /pharmacy/stock-counts");

        console.resolve(finding.getId());
        activityLog.note(WatchFunction.STOCK, "GET", true, "/pharmacy/stock-counts", 200, 40);
        assertThat(state(WatchFunction.STOCK)).isEqualTo(State.WORKING);

        // What a round read before the fix was marked cannot bring the issue back.
        finding.setOccurrences(9);
        assertThatThrownBy(() -> findings.saveAndFlush(finding)).isInstanceOf(OptimisticLockingFailureException.class);
        assertThat(state(WatchFunction.STOCK)).isEqualTo(State.WORKING);
        UUID id = finding.getId();
        assertThatThrownBy(() -> console.resolve(id)).isInstanceOf(BusinessException.class);
        UUID unknown = UUID.randomUUID();
        assertThatThrownBy(() -> console.resolve(unknown)).isInstanceOf(ResourceNotFoundException.class);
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
            console.resolve(id);
        })).isInstanceOf(OptimisticLockingFailureException.class);

        assertThat(findings.findById(id).orElseThrow().getOccurrences()).as("the round's count is kept").isEqualTo(7);
        assertThat(console.resolve(id).status()).isEqualTo(WatchFindingStatus.RESOLVED);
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

    private State state(WatchFunction function) {
        WatchOverviewDTO overview = console.overview();
        assertThat(overview.enabled()).isTrue();
        return overview.functions().stream().filter(entry -> entry.function() == function).findFirst().orElseThrow().state();
    }
}

package com.example.hms.service.reporting;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.hms.enums.ReportPeriod;
import com.example.hms.enums.ReportRunStatus;
import com.example.hms.enums.ReportType;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.model.Hospital;
import com.example.hms.model.platform.ReportDefinition;
import com.example.hms.model.platform.ReportRun;
import com.example.hms.repository.ReportDefinitionRepository;
import com.example.hms.repository.ReportRunRepository;
import com.example.hms.service.EmailService;
import com.example.hms.service.reporting.ReportGenerationService.GeneratedReport;
import com.example.hms.i18n.TestMessageSources;
import com.example.hms.utility.MessageUtil;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.dao.DataIntegrityViolationException;

/**
 * The exactly-once report engine (P3 #25a): insert-first claim, per-run
 * failure isolation, and the manual retry/refusal contract.
 */
@ExtendWith({MockitoExtension.class, OutputCaptureExtension.class})
class ScheduledReportServiceTest {

    @Mock private ReportDefinitionRepository definitionRepository;
    @Mock private ReportRunRepository runRepository;
    @Mock private ReportGenerationService generationService;
    @Mock private EmailService emailService;

    private ScheduledReportService service;
    private ReportDefinition definition;

    @BeforeEach
    void setUp() {
        service = new ScheduledReportService(
            definitionRepository, runRepository, generationService, emailService);

        Hospital hospital = new Hospital();
        hospital.setId(UUID.randomUUID());
        definition = ReportDefinition.builder()
            .hospital(hospital)
            .name("Monthly encounters")
            .reportType(ReportType.ENCOUNTER_ACTIVITY)
            .period(ReportPeriod.MONTHLY)
            .recipients("a@example.org, b@example.org")
            .build();
        definition.setId(UUID.randomUUID());

        lenient().when(runRepository.saveAndFlush(any(ReportRun.class)))
            .thenAnswer(inv -> inv.getArgument(0));
        lenient().when(runRepository.save(any(ReportRun.class)))
            .thenAnswer(inv -> inv.getArgument(0));
        lenient().when(generationService.generate(any(), anyString()))
            .thenReturn(new GeneratedReport("csv".getBytes(), 3, "report.csv"));
    }

    @Test
    void sweepEmitsThePriorClosedPeriodOnce() {
        when(definitionRepository.findByActiveTrue()).thenReturn(List.of(definition));
        when(runRepository.findByDefinition_IdAndPeriodToken(any(), anyString()))
            .thenReturn(Optional.empty());

        int emitted = service.sweep();

        assertThat(emitted).isEqualTo(1);
        verify(emailService).sendWithAttachment(
            eqList("a@example.org", "b@example.org"), anyList(), anyList(),
            anyString(), anyString(), any(byte[].class), anyString(), anyString());
    }

    private static List<String> eqList(String... values) {
        return org.mockito.ArgumentMatchers.eq(List.of(values));
    }

    @Test
    void anAlreadyClaimedPeriodIsSkippedWithoutEmail() {
        when(definitionRepository.findByActiveTrue()).thenReturn(List.of(definition));
        when(runRepository.findByDefinition_IdAndPeriodToken(any(), anyString()))
            .thenReturn(Optional.of(ReportRun.builder()
                .definition(definition).periodToken("x")
                .status(ReportRunStatus.SUCCEEDED).build()));

        assertThat(service.sweep()).isZero();
        verify(emailService, never()).sendWithAttachment(
            anyList(), anyList(), anyList(), anyString(), anyString(),
            any(byte[].class), anyString(), anyString());
    }

    @Test
    void aRacingClaimLosesQuietlyOnTheSweepPath() {
        // The UNIQUE constraint fires under a concurrent sweep instance.
        when(runRepository.saveAndFlush(any(ReportRun.class)))
            .thenThrow(new DataIntegrityViolationException("uq_report_run_period"));
        when(runRepository.findByDefinition_IdAndPeriodToken(any(), anyString()))
            .thenReturn(Optional.of(ReportRun.builder()
                .definition(definition).periodToken("202607")
                .status(ReportRunStatus.GENERATING).build()));

        assertThat(service.execute(definition, "202607", false)).isNull();
        verify(emailService, never()).sendWithAttachment(
            anyList(), anyList(), anyList(), anyString(), anyString(),
            any(byte[].class), anyString(), anyString());
    }

    @Test
    void generationFailureMarksTheRunFailedWithoutKillingTheSweep() {
        when(generationService.generate(any(), anyString()))
            .thenThrow(new RuntimeException("query exploded"));

        ReportRun run = service.execute(definition, "202607", false);

        assertThat(run.getStatus()).isEqualTo(ReportRunStatus.FAILED);
        // QA D855: an unexpected failure is stored as the generic, translatable
        // reason; its English technical text is not frozen into the history.
        assertThat(run.getErrorMessage()).isEqualTo("i18n:" + ReportRunReason.GENERIC_FAILURE_KEY);
    }

    @Test
    void qaD855AScheduledFailureIsReadInTheReadersLanguageAndNeverLogsTheAddress(CapturedOutput output) {
        definition.setRecipients("accueil.clinique@@example");
        Locale jvmDefault = Locale.getDefault();
        Locale.setDefault(Locale.ENGLISH);
        LocaleContextHolder.setLocale(Locale.ENGLISH); // the scheduler thread: no request, English JVM
        MessageUtil.setMessageSource(TestMessageSources.bundles());
        try {
            ReportRun run = service.execute(definition, "202607", false);

            assertThat(run.getStatus()).isEqualTo(ReportRunStatus.FAILED);
            // Stored as the key and its argument, not as an English sentence.
            assertThat(run.getErrorMessage())
                .startsWith("i18n:reportDefinition.recipients.invalid")
                .doesNotContain("not a valid");
            // A French admin reading the history reads French; an English one, English.
            LocaleContextHolder.setLocale(Locale.FRENCH);
            assertThat(ReportRunReason.resolve(run.getErrorMessage()))
                .contains("accueil.clinique@@example", "n'est pas une adresse e-mail valide");
            LocaleContextHolder.setLocale(Locale.ENGLISH);
            assertThat(ReportRunReason.resolve(run.getErrorMessage()))
                .isEqualTo("\"accueil.clinique@@example\" is not a valid email address.");
            // The log names the definition and the key, never the address.
            assertThat(output.getAll())
                .contains(definition.getId().toString())
                .contains("reportDefinition.recipients.invalid")
                .doesNotContain("accueil.clinique@@example");
            verify(emailService, never()).sendWithAttachment(
                anyList(), anyList(), anyList(), anyString(), anyString(),
                any(byte[].class), anyString(), anyString());
        } finally {
            Locale.setDefault(jvmDefault);
            LocaleContextHolder.resetLocaleContext();
        }
    }

    @Test
    void qaD855ARowWrittenBeforeTheKeyFormIsShownAsWritten() {
        assertThat(ReportRunReason.resolve("boom")).isEqualTo("boom");
        assertThat(ReportRunReason.resolve(null)).isNull();
        assertThat(ReportRunReason.keyOf("boom")).isNull();
    }

    @Test
    void manualRetryOfAFailedPeriodReusesTheRow() {
        ReportRun failed = ReportRun.builder()
            .definition(definition).periodToken("202607")
            .status(ReportRunStatus.FAILED).errorMessage("boom").build();
        failed.setId(UUID.randomUUID());
        when(runRepository.saveAndFlush(any(ReportRun.class)))
            .thenThrow(new DataIntegrityViolationException("uq_report_run_period"))
            .thenAnswer(inv -> inv.getArgument(0));
        when(runRepository.findByDefinition_IdAndPeriodToken(definition.getId(), "202607"))
            .thenReturn(Optional.of(failed));

        ReportRun run = service.execute(definition, "202607", true);

        assertThat(run.getId()).isEqualTo(failed.getId());
        assertThat(run.getStatus()).isEqualTo(ReportRunStatus.SUCCEEDED);
        assertThat(run.getErrorMessage()).isNull();
    }

    @Test
    void manualDuplicateOfASucceededPeriodIsRefused() {
        when(runRepository.saveAndFlush(any(ReportRun.class)))
            .thenThrow(new DataIntegrityViolationException("uq_report_run_period"));
        when(runRepository.findByDefinition_IdAndPeriodToken(definition.getId(), "202607"))
            .thenReturn(Optional.of(ReportRun.builder()
                .definition(definition).periodToken("202607")
                .status(ReportRunStatus.SUCCEEDED).build()));

        assertThatThrownBy(() -> service.execute(definition, "202607", true))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "reportRun.alreadyGenerated");
        verify(emailService, never()).sendWithAttachment(
            anyList(), anyList(), anyList(), anyString(), anyString(),
            any(byte[].class), anyString(), anyString());
    }

    @Test
    void qaD855MalformedRecipientIsRefusedOnTheRecipientsField() {
        assertThatThrownBy(() -> ScheduledReportService.requireDeliverableRecipients("accueil.clinique@@example"))
            .isInstanceOf(FieldBusinessException.class)
            .hasFieldOrPropertyWithValue("field", "recipients")
            .hasFieldOrPropertyWithValue("messageKey", "reportDefinition.recipients.invalid");
        // The rule is the mail service's: no top-level domain is refused too.
        assertThatThrownBy(() -> ScheduledReportService.requireDeliverableRecipients("a@b.org, x@example"))
            .isInstanceOf(FieldBusinessException.class);
        assertThatThrownBy(() -> ScheduledReportService.requireDeliverableRecipients(" , ,"))
            .isInstanceOf(FieldBusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "reportDefinition.recipients.required");
    }

    @Test
    void qaD855RecipientsAreTrimmedAndStoredAsOneList() {
        assertThat(ScheduledReportService.requireDeliverableRecipients(" a@example.org , ,b@example.org "))
            .isEqualTo("a@example.org,b@example.org");
    }

    @Test
    void qaD855ARunOfALegacyMalformedDefinitionFailsWithTheTranslatedReasonAndSendsNothing() {
        definition.setRecipients("accueil.clinique@@example");

        assertThatThrownBy(() -> service.execute(definition, "202607", true))
            .isInstanceOf(FieldBusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "reportDefinition.recipients.invalid");
        verify(emailService, never()).sendWithAttachment(
            anyList(), anyList(), anyList(), anyString(), anyString(),
            any(byte[].class), anyString(), anyString());
    }

    @Test
    void manualFailureSurfacesTheErrorVerbatim() {
        when(generationService.generate(any(), anyString()))
            .thenThrow(new BusinessException("Unparseable period token 'garbage'"));

        assertThatThrownBy(() -> service.execute(definition, "202607", true))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("Unparseable");
    }

    /* ── QA D4703 (r82) ─────────────────────────────────────────────── */

    private void verifyNothingStoredOrSent() {
        verify(runRepository, never()).saveAndFlush(any(ReportRun.class));
        verify(runRepository, never()).save(any(ReportRun.class));
        verify(emailService, never()).sendWithAttachment(
            anyList(), anyList(), anyList(), anyString(), anyString(),
            any(byte[].class), anyString(), anyString());
    }

    @Test
    void qaD4703APeriodThatHasNotEndedIsRefusedOnItsFieldInWords() {
        definition.setPeriod(ReportPeriod.DAILY);
        MessageUtil.setMessageSource(TestMessageSources.bundles());
        LocaleContextHolder.setLocale(Locale.FRENCH);
        try {
            String today = LocalDate.now().toString();
            assertThatThrownBy(() -> service.execute(definition, "2099-12-25", true))
                .isInstanceOf(FieldBusinessException.class)
                .hasFieldOrPropertyWithValue("field", "periodToken")
                .hasFieldOrPropertyWithValue("messageKey", "reportRun.periodNotEnded")
                .hasMessageContaining("25 déc. 2099")
                .satisfies(ex -> assertThat(ex.getMessage()).doesNotContain("2099-12-25"));
            // Today has not ended either.
            assertThatThrownBy(() -> service.execute(definition, today, true))
                .hasFieldOrPropertyWithValue("messageKey", "reportRun.periodNotEnded");
            verifyNothingStoredOrSent();
        } finally {
            LocaleContextHolder.resetLocaleContext();
        }
    }

    @Test
    void qaD4703TheCurrentWeekAndMonthAreRefusedTooAndNamedInWords() {
        MessageUtil.setMessageSource(TestMessageSources.bundles());
        LocaleContextHolder.setLocale(Locale.FRENCH);
        try {
            String thisMonth = java.time.YearMonth.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMM"));
            assertThatThrownBy(() -> service.execute(definition, thisMonth, true))
                .hasFieldOrPropertyWithValue("messageKey", "reportRun.periodNotEnded")
                .satisfies(ex -> assertThat(ex.getMessage()).doesNotContain(thisMonth));
            definition.setPeriod(ReportPeriod.WEEKLY);
            assertThatThrownBy(() -> service.execute(definition, "2099-W10", true))
                .hasFieldOrPropertyWithValue("messageKey", "reportRun.periodNotEnded")
                .hasMessageContaining("semaine du 2 mars 2099");
            verifyNothingStoredOrSent();
        } finally {
            LocaleContextHolder.resetLocaleContext();
        }
    }

    @Test
    void qaD4703AStoppedReportIsNotRunOnDemand() {
        definition.setActive(false);

        assertThatThrownBy(() -> service.execute(definition, "202607", true))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "reportRun.definitionStopped");
        verifyNothingStoredOrSent();
    }

    @Test
    void qaD4703AnUnreadableTokenIsRefusedOnItsFieldAndNothingIsStored() {
        assertThatThrownBy(() -> service.execute(definition, "garbage", true))
            .isInstanceOf(FieldBusinessException.class)
            .hasFieldOrPropertyWithValue("field", "periodToken")
            .hasFieldOrPropertyWithValue("messageKey", "report.period.invalid");
        verifyNothingStoredOrSent();
    }

    @Test
    void qaD4703ARefusedSecondRunNamesThePeriodInWords() {
        MessageUtil.setMessageSource(TestMessageSources.bundles());
        LocaleContextHolder.setLocale(Locale.FRENCH);
        definition.setPeriod(ReportPeriod.DAILY);
        ReportRun sent = ReportRun.builder()
            .definition(definition).periodToken("2026-11-27")
            .status(ReportRunStatus.SUCCEEDED).generatedAt(LocalDateTime.of(2026, 11, 28, 6, 0)).build();
        when(runRepository.saveAndFlush(any(ReportRun.class)))
            .thenThrow(new DataIntegrityViolationException("uq_report_run_period"));
        when(runRepository.findByDefinition_IdAndPeriodToken(definition.getId(), "2026-11-27"))
            .thenReturn(Optional.of(sent));
        try {
            assertThatThrownBy(() -> service.execute(definition, "2026-11-27", true))
                .isInstanceOf(FieldBusinessException.class)
                .hasFieldOrPropertyWithValue("field", "periodToken")
                .hasFieldOrPropertyWithValue("messageKey", "reportRun.alreadyGenerated")
                .hasMessageContaining("27 nov. 2026")
                .satisfies(ex -> assertThat(ex.getMessage()).doesNotContain("2026-11-27"));
        } finally {
            LocaleContextHolder.resetLocaleContext();
        }
    }

    @Test
    void qaD4703ARunMadeBeforeItsPeriodEndedIsReplacedByTheRealOne() {
        definition.setPeriod(ReportPeriod.DAILY);
        // « Sent » for 25 December 2025 on 20 December: 0 rows, and it held the slot.
        ReportRun premature = ReportRun.builder()
            .definition(definition).periodToken("2025-12-25")
            .status(ReportRunStatus.SUCCEEDED).rowCount(0)
            .generatedAt(LocalDateTime.of(2025, 12, 20, 9, 0)).build();
        premature.setId(UUID.randomUUID());
        when(runRepository.saveAndFlush(any(ReportRun.class)))
            .thenThrow(new DataIntegrityViolationException("uq_report_run_period"))
            .thenAnswer(inv -> inv.getArgument(0));
        when(runRepository.findByDefinition_IdAndPeriodToken(definition.getId(), "2025-12-25"))
            .thenReturn(Optional.of(premature));

        ReportRun run = service.execute(definition, "2025-12-25", false);

        assertThat(run.getId()).isEqualTo(premature.getId());
        assertThat(run.getStatus()).isEqualTo(ReportRunStatus.SUCCEEDED);
        assertThat(run.getRowCount()).isEqualTo(3);
        assertThat(run.getGeneratedAt().toLocalDate()).isAfter(LocalDate.of(2025, 12, 25));
    }

    @Test
    void qaD4703TheSweepDoesNotSkipAPeriodHeldByARunMadeBeforeItEnded() {
        when(definitionRepository.findByActiveTrue()).thenReturn(List.of(definition));
        ReportRun premature = ReportRun.builder()
            .definition(definition).periodToken("x")
            .status(ReportRunStatus.SUCCEEDED).rowCount(0)
            .generatedAt(LocalDateTime.now().minusMonths(3)).build();
        when(runRepository.findByDefinition_IdAndPeriodToken(any(), anyString()))
            .thenReturn(Optional.of(premature));
        when(runRepository.saveAndFlush(any(ReportRun.class)))
            .thenThrow(new DataIntegrityViolationException("uq_report_run_period"))
            .thenAnswer(inv -> inv.getArgument(0));

        assertThat(service.sweep()).isEqualTo(1);
    }

    /** A UTC server and a hospital at UTC+1 (no daylight saving), 23:45 UTC = 00:45 on the 29th there. */
    private ReportRun utcPlusOneHospitalWithRunAt(LocalDateTime serverWallClock) {
        service.setClock(java.time.Clock.fixed(java.time.Instant.parse("2026-11-28T23:45:00Z"), java.time.ZoneOffset.UTC));
        definition.setPeriod(ReportPeriod.DAILY);
        when(definitionRepository.findByActiveTrue()).thenReturn(List.of(definition));
        lenient().when(definitionRepository.findHospitalTimeZoneById(definition.getId()))
            .thenReturn(Optional.of("Africa/Lagos"));
        ReportRun earlier = ReportRun.builder()
            .definition(definition).periodToken("2026-11-28")
            .status(ReportRunStatus.SUCCEEDED).rowCount(3)
            .generatedAt(serverWallClock).build();
        earlier.setId(UUID.randomUUID());
        when(runRepository.findByDefinition_IdAndPeriodToken(definition.getId(), "2026-11-28"))
            .thenReturn(Optional.of(earlier));
        return earlier;
    }

    @Test
    void reviewF2ARunMadeJustAfterTheHospitalsMidnightIsNotPrematureAndIsNotSentTwice() {
        // 23:30 on the server (UTC) is 00:30 on the 29th at the hospital: the 28th had ended.
        utcPlusOneHospitalWithRunAt(LocalDateTime.of(2026, 11, 28, 23, 30));

        assertThat(service.sweep()).isZero();

        verify(runRepository, never()).saveAndFlush(any(ReportRun.class));
        verify(emailService, never()).sendWithAttachment(
            any(), any(), any(), anyString(), anyString(), any(), anyString(), anyString());
    }

    @Test
    void reviewF2ARunMadeBeforeTheHospitalsMidnightIsStillReplaced() {
        // 22:30 on the server (UTC) is 23:30 on the 28th at the hospital: that day had not ended.
        utcPlusOneHospitalWithRunAt(LocalDateTime.of(2026, 11, 28, 22, 30));
        when(runRepository.saveAndFlush(any(ReportRun.class)))
            .thenThrow(new DataIntegrityViolationException("uq_report_run_period"))
            .thenAnswer(inv -> inv.getArgument(0));

        assertThat(service.sweep()).isEqualTo(1);
    }
}

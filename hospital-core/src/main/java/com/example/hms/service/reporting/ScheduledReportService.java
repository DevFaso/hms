package com.example.hms.service.reporting;

import com.example.hms.enums.ReportRunStatus;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.model.platform.ReportDefinition;
import com.example.hms.model.platform.ReportRun;
import com.example.hms.repository.ReportDefinitionRepository;
import com.example.hms.repository.ReportRunRepository;
import com.example.hms.service.EmailService;
import com.example.hms.enums.ReportPeriod;
import com.example.hms.service.reporting.ReportGenerationService.GeneratedReport;
import com.example.hms.service.reporting.ReportGenerationService.PeriodRange;
import com.example.hms.utility.EmailAddresses;
import com.example.hms.utility.HospitalCalendar;
import com.example.hms.utility.MessageUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Date;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The scheduled-report engine (P3 #25a): sweeps active definitions and
 * emits the PRIOR closed period exactly once.
 *
 * <p><strong>Exactly-once via insert-first.</strong> The run row is
 * inserted (and flushed) as GENERATING before any generation happens;
 * the UNIQUE (definition, period) constraint makes that insert the
 * claim, so a second sweep instance racing on the same period hits a
 * constraint violation instead of sending a duplicate email. This is
 * deliberately NOT the reminder-stamp idiom — a check-then-act stamp
 * cannot survive two instances, and this codebase runs without ShedLock.
 *
 * <p>Deliberately no outer transaction on the sweep: the claim must
 * COMMIT before the (slow) generation starts, or the claim window would
 * stay open until the email finished.
 *
 * <p>QA D4703 (r82), for every caller (the sweep and « Exécuter »): a stopped
 * report is not run; a period token that cannot be read is refused before
 * anything is stored; a period that has not ended at the hospital (its last
 * day is today or later) is refused. A run made before its period ended does
 * not count as that period's report: the real run replaces it. Refusals name
 * the period in words, in the reader's language.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ScheduledReportService {

    private final ReportDefinitionRepository definitionRepository;
    private final ReportRunRepository runRepository;
    private final ReportGenerationService generationService;
    private final EmailService emailService;

    private static final String RECIPIENTS_FIELD = "recipients";
    private static final String PERIOD_FIELD = "periodToken";

    /**
     * The server's clock. Run times are stored as its wall-clock time
     * ({@code generatedAt}, {@code createdAt}), so they are read back in its zone.
     */
    private Clock clock = Clock.systemDefaultZone();

    /** For tests: the clock "today" and the run times are read on. */
    void setClock(Clock clock) {
        this.clock = clock;
    }

    /**
     * QA D855: the recipients of a scheduled report, checked by the same rule
     * the mail service applies when it sends ({@link EmailAddresses#isDeliverable}),
     * and returned as the comma-separated list to store. The create endpoint
     * used to check only for an "@", so "name@@example" was saved and every run
     * then failed in the mail service with an English message.
     */
    public static String requireDeliverableRecipients(String recipients) {
        List<String> addresses = new ArrayList<>();
        for (String raw : (recipients == null ? "" : recipients).split(",")) {
            String address = raw.trim();
            if (address.isEmpty()) {
                continue;
            }
            if (!EmailAddresses.isDeliverable(address)) {
                throw new FieldBusinessException(RECIPIENTS_FIELD, "reportDefinition.recipients.invalid", address);
            }
            addresses.add(address);
        }
        if (addresses.isEmpty()) {
            throw new FieldBusinessException(RECIPIENTS_FIELD, "reportDefinition.recipients.required");
        }
        return String.join(",", addresses);
    }

    /** @return number of reports actually emitted on this pass */
    public int sweep() {
        int emitted = 0;
        for (ReportDefinition definition : definitionRepository.findByActiveTrue()) {
            try {
                String token = ReportGenerationService.priorPeriodToken(
                    definition.getPeriod(), hospitalToday(definition));
                PeriodRange range = ReportGenerationService.parseToken(definition.getPeriod(), token);
                Optional<ReportRun> existing = runRepository.findByDefinition_IdAndPeriodToken(
                    definition.getId(), token);
                if (existing.isPresent() && !madeBeforeItsPeriodEnded(definition, existing.get(), range)) {
                    continue; // this period already claimed — the normal steady state
                }
                ReportRun run = execute(definition, token, false);
                if (run != null && run.getStatus() == ReportRunStatus.SUCCEEDED) {
                    emitted++;
                }
            } catch (RuntimeException ex) {
                // One bad definition never stalls the rest of the sweep.
                log.warn("Scheduled report failed for definition {}: {}",
                    definition.getId(), ex.getMessage(), ex);
            }
        }
        return emitted;
    }

    /**
     * Generate + email one period of one definition.
     *
     * <p>Manual mode may RETRY a FAILED period (the run row is reused);
     * a SUCCEEDED or in-flight period is refused — re-sending an
     * already-delivered report needs a human decision, not an endpoint
     * that silently duplicates email.
     */
    public ReportRun execute(ReportDefinition definition, String periodToken, boolean manual) {
        if (!definition.isActive()) {
            throw new BusinessException("reportRun.definitionStopped");
        }
        PeriodRange range = readPeriod(definition.getPeriod(), periodToken);
        if (!range.end().isBefore(hospitalToday(definition))) {
            throw new FieldBusinessException(PERIOD_FIELD, "reportRun.periodNotEnded",
                periodWords(definition.getPeriod(), range));
        }
        ReportRun run = claim(definition, periodToken, range, manual);
        if (run == null) {
            return null;
        }
        try {
            // A definition saved before the create rule existed may hold an
            // address the mail service refuses: fail the run with the same
            // translated reason the create endpoint gives, not the mail
            // service's English one.
            requireDeliverableRecipients(definition.getRecipients());
            GeneratedReport report = generationService.generate(definition, periodToken);
            emailService.sendWithAttachment(
                definition.recipientList(), List.of(), List.of(),
                "[HMS] " + definition.getName() + " — " + periodToken,
                "<p>Scheduled report <strong>" + definition.getName()
                    + "</strong> for period <strong>" + periodToken
                    + "</strong> is attached.</p><p>"
                    + report.rowCount() + " data row(s). Aggregate counts only — no patient data.</p>",
                report.content(), report.filename(), "text/csv");
            run.setStatus(ReportRunStatus.SUCCEEDED);
            run.setRowCount(report.rowCount());
            run.setGeneratedAt(LocalDateTime.now(clock));
            return runRepository.save(run);
        } catch (RuntimeException ex) {
            run.setStatus(ReportRunStatus.FAILED);
            // QA D855: the key and its arguments, put into words when the
            // history is read. A scheduled run has no request locale, so a
            // resolved message was frozen in the JVM default language.
            String reason = ReportRunReason.toStored(ex);
            run.setErrorMessage(reason);
            runRepository.save(run);
            if (manual) {
                throw ex; // the operator asked; surface the refusal verbatim
            }
            // The key only: the arguments (and the exception's own text) can
            // quote a recipient address, which is never logged.
            log.warn("Report generation failed for definition {} period {}: {} ({})",
                definition.getId(), periodToken, ReportRunReason.keyOf(reason), ex.getClass().getSimpleName());
            return run;
        }
    }

    /** The period that ended last at the report's hospital: what « Exécuter » runs when no period is named. */
    public String lastEndedPeriodToken(ReportDefinition definition) {
        return ReportGenerationService.priorPeriodToken(definition.getPeriod(), hospitalToday(definition));
    }

    /** The token's dates; an unreadable token is refused on its field, and nothing is stored. */
    private static PeriodRange readPeriod(ReportPeriod period, String periodToken) {
        if (period == null || periodToken == null || periodToken.isBlank()) {
            throw new FieldBusinessException(PERIOD_FIELD, "report.period.invalid");
        }
        try {
            return ReportGenerationService.parseToken(period, periodToken.trim());
        } catch (BusinessException unreadable) {
            throw new FieldBusinessException(PERIOD_FIELD, "report.period.invalid");
        }
    }

    /** Today at the report's hospital (its zone, else its organisation's, else the server's). */
    private LocalDate hospitalToday(ReportDefinition definition) {
        return LocalDate.now(clock.withZone(hospitalZone(definition)));
    }

    private ZoneId hospitalZone(ReportDefinition definition) {
        String zone = definition.getId() == null ? null
            : definitionRepository.findHospitalTimeZoneById(definition.getId()).orElse(null);
        return HospitalCalendar.zoneOf(zone, clock);
    }

    /**
     * A run made on or before the last day of its period (a period that had not
     * ended): it holds the period's slot but is not the period's report. The
     * run's time is the server's wall clock; it is read as the hospital's day,
     * the calendar the period is on, or a run made just after the hospital's
     * midnight would look premature, be replaced and e-mailed a second time.
     */
    private boolean madeBeforeItsPeriodEnded(ReportDefinition definition, ReportRun run, PeriodRange range) {
        if (run.getStatus() == ReportRunStatus.GENERATING) {
            return false; // in flight: not ours to replace
        }
        LocalDateTime madeAt = run.getGeneratedAt() != null ? run.getGeneratedAt() : run.getCreatedAt();
        if (madeAt == null) {
            return false;
        }
        LocalDate madeOn = madeAt.atZone(clock.getZone())
            .withZoneSameInstant(hospitalZone(definition)).toLocalDate();
        return !madeOn.isAfter(range.end());
    }

    /** « 27 nov. 2026 », « semaine du 23 nov. 2026 », « novembre 2026 », in the reader's language. */
    static String periodWords(ReportPeriod period, PeriodRange range) {
        Date start = Date.from(range.start().atStartOfDay(ZoneId.systemDefault()).toInstant());
        return switch (period) {
            case DAILY -> MessageUtil.resolveOrRaw("report.period.words.daily", start);
            case WEEKLY -> MessageUtil.resolveOrRaw("report.period.words.weekly", start);
            case MONTHLY -> MessageUtil.resolveOrRaw("report.period.words.monthly", start);
        };
    }

    private ReportRun claim(ReportDefinition definition, String periodToken, PeriodRange range, boolean manual) {
        try {
            return runRepository.saveAndFlush(ReportRun.builder()
                .definition(definition)
                .periodToken(periodToken)
                .status(ReportRunStatus.GENERATING)
                .build());
        } catch (DataIntegrityViolationException ex) {
            Optional<ReportRun> existing = runRepository
                .findByDefinition_IdAndPeriodToken(definition.getId(), periodToken);
            boolean retryable = existing.isPresent()
                && ((manual && existing.get().getStatus() == ReportRunStatus.FAILED)
                    || madeBeforeItsPeriodEnded(definition, existing.get(), range));
            if (retryable) {
                ReportRun retry = existing.get();
                retry.setStatus(ReportRunStatus.GENERATING);
                retry.setErrorMessage(null);
                return runRepository.saveAndFlush(retry);
            }
            if (manual) {
                throw new FieldBusinessException(PERIOD_FIELD, "reportRun.alreadyGenerated",
                    periodWords(definition.getPeriod(), range));
            }
            return null; // another instance claimed it — fine
        }
    }
}

package com.example.hms.service.scheduled;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.payload.dto.scheduling.SlotGenerationResultDTO;
import com.example.hms.repository.scheduling.SessionTemplateRepository;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.service.scheduling.SlotInventoryService;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Nightly slot generation on a rolling horizon.
 *
 * <p>Slots existed only when a hospital admin pressed « Générer » on the slot screen. A clinic whose admin did not
 * come back ran out without a word: the templates were all there, no slot was left, and a patient could neither
 * book nor move a visit. This job does each night what the button does, for every hospital that operates and has a
 * template in use, over the next {@code horizon-days} days (28 by default: the four weeks the button covers when
 * no dates are given).
 *
 * <p>It is the same generation ({@link SlotInventoryService#generateRollingHorizon}), so it is idempotent and
 * changes nothing that exists: a slot closed by hand, booked or held stays as it is, and a practitioner who has
 * left gets none. The hospital is passed by id, never read from a request's context (there is none here). Each
 * hospital runs in its own transaction; one that fails is logged by its id and the exception's type only, and
 * the others go on. Under a ShedLock, so two instances never run it together. A run that made, reopened or
 * closed slots writes one journal row at that hospital, by « system »; a run with nothing to do writes none.
 *
 * <p>Disable with {@code app.scheduling.slot-generation.enabled=false}.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "app.scheduling.slot-generation.enabled", havingValue = "true", matchIfMissing = true)
public class SlotGenerationScheduler {

    static final String SYSTEM_ACTOR = "system";
    /** The entity type the manual route's journal row carries ({@code POST /slots/generate}). */
    static final String ENTITY_TYPE = "SLOT";
    /** The four weeks the manual generation covers when it is given no dates. */
    static final int DEFAULT_HORIZON_DAYS = 28;

    private final SessionTemplateRepository templateRepository;
    private final SlotInventoryService slotInventoryService;
    private final AuditEventLogService auditEventLogService;
    private final Clock clock;
    private final int horizonDays;

    public SlotGenerationScheduler(SessionTemplateRepository templateRepository,
                                   SlotInventoryService slotInventoryService,
                                   AuditEventLogService auditEventLogService,
                                   Clock clock,
                                   @Value("${app.scheduling.slot-generation.horizon-days:" + DEFAULT_HORIZON_DAYS + "}")
                                   int horizonDays) {
        this.templateRepository = templateRepository;
        this.slotInventoryService = slotInventoryService;
        this.auditEventLogService = auditEventLogService;
        this.clock = clock;
        // Out of range (zero, negative, past the generation's own limit): the nearest value that generates.
        this.horizonDays = Math.clamp(horizonDays, 1, SlotInventoryService.MAX_GENERATION_DAYS);
    }

    /** What one pass did, in hospitals and slots. */
    public record Summary(int hospitals, int generated, int skipped, int failed, int slotsCreated, int slotsReopened) {
    }

    // Zone pinned: a cron without one runs in the JVM's default zone. 01:15 UTC is night at the clinics served;
    // the window itself starts on each hospital's own calendar day, whatever the hour the job runs at.
    @SchedulerLock(name = "SlotGenerationScheduler.generate", lockAtMostFor = "PT2H", lockAtLeastFor = "PT5S")
    @Scheduled(cron = "${app.scheduling.slot-generation.cron:0 15 1 * * *}",
        zone = "${app.scheduling.slot-generation.zone:UTC}")
    public void generate() {
        try {
            Summary summary = pass();
            log.info("Nightly slot generation: {} hospital(s), {} generated, {} skipped, {} failed, "
                    + "{} slot(s) created, {} reopened", summary.hospitals(), summary.generated(), summary.skipped(),
                summary.failed(), summary.slotsCreated(), summary.slotsReopened());
        } catch (RuntimeException ex) {
            // Never propagate out of the scheduler thread. The exception's type only: a database message can
            // quote the values of the row it refused.
            log.error("Nightly slot generation failed: {}", ex.getClass().getName());
        }
    }

    /** One pass, synchronously. */
    public Summary pass() {
        // A day back: a hospital behind the server's calendar day is still on a template's last day.
        List<UUID> hospitalIds =
            templateRepository.findOperatingHospitalIdsWithTemplatesInUse(LocalDate.now(clock).minusDays(1));
        int generated = 0;
        int skipped = 0;
        int failed = 0;
        int created = 0;
        int reopened = 0;
        for (UUID hospitalId : hospitalIds) {
            try {
                Optional<SlotGenerationResultDTO> result =
                    slotInventoryService.generateRollingHorizon(hospitalId, horizonDays);
                if (result.isEmpty()) {
                    // Suspended or switched off since it was listed.
                    skipped++;
                    continue;
                }
                generated++;
                created += result.get().getSlotsCreated();
                reopened += result.get().getSlotsReopened();
                journal(hospitalId, result.get());
            } catch (RuntimeException ex) {
                failed++;
                log.warn("Nightly slot generation failed for hospital {}: {}", hospitalId, ex.getClass().getName());
            }
        }
        return new Summary(hospitalIds.size(), generated, skipped, failed, created, reopened);
    }

    /**
     * One journal row at the hospital for a run that changed its rota (slots made, reopened, or closed for a leave), after the generation committed (a journal
     * failure never undoes the slots, nor stops the next hospital). The counts and the window only.
     */
    private void journal(UUID hospitalId, SlotGenerationResultDTO result) {
        // Review of #1864: a night that only closed free slots inside an approved leave changed the rota too.
        if (result.getSlotsCreated() == 0 && result.getSlotsReopened() == 0 && result.getClosedForLeave() == 0) {
            return;
        }
        try {
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("trigger", "scheduled");
            details.put("slotsCreated", result.getSlotsCreated());
            details.put("skippedExisting", result.getSkippedExisting());
            details.put("slotsReopened", result.getSlotsReopened());
            details.put("closedForLeave", result.getClosedForLeave());
            details.put("withheldForLeave", result.getWithheldForLeave());
            details.put("templatesApplied", result.getTemplatesApplied());
            details.put("from", String.valueOf(result.getFrom()));
            details.put("to", String.valueOf(result.getTo()));
            auditEventLogService.logEvent(AuditEventRequestDTO.builder()
                .userName(SYSTEM_ACTOR)
                .hospitalId(hospitalId)
                .eventType(AuditEventType.DATA_CREATE)
                .eventDescription("Scheduled slot generation")
                .entityType(ENTITY_TYPE)
                .details(details)
                .status(AuditStatus.SUCCESS)
                .build());
        } catch (RuntimeException ex) {
            log.warn("Nightly slot generation: journal row not written for hospital {}: {}", hospitalId,
                ex.getClass().getName());
        }
    }
}

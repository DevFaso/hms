package com.example.hms.service.roi;

import com.example.hms.enums.RoiDueStatus;
import com.example.hms.enums.RoiRequestStatus;
import com.example.hms.model.RoiRequest;
import com.example.hms.repository.RoiRequestRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.service.NotificationService;
import com.example.hms.service.i18n.NotificationLocalizer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Daily reminder that a release-of-information request is nearing, or has reached, its internal response
 * target (go-live line D3). In-app notifications only, to the administrators of the request's own hospital:
 * no SMS, no e-mail, and no patient name in the text (it names the target date and points at the queue).
 *
 * <p>One reminder per request per threshold: the day each was sent is stored on the row. A request whose
 * target is already reached when first seen gets the due-day reminder only (the J-7 one would be stale), and
 * both are then marked. A hospital with no active administrator is NOT marked (#1664 follow-up): nobody was
 * told, so the reminder is still owed, and the request stays on the candidate list. The sweep runs once a day
 * (the cron below, one instance at a time through ShedLock), so such a request is retried once a day, at the
 * cost of one administrator lookup, until an administrator is active or the request leaves PENDING; the
 * administrator activated later gets the reminder then. Marking it unsent, as before, meant no one ever did.
 *
 * <p>The sweep itself is NOT transactional: each request runs in its own {@code REQUIRES_NEW} transaction in
 * which that request's notifications and its reminded-on mark commit together (or not at all). A bad row
 * therefore cannot mark a shared transaction rollback-only and take every other hospital's reminders with it,
 * and the {@code @Version} check on the row stops two schedulers from both sending the same reminder. The
 * STOMP push of each notification goes out after that row's commit.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class RoiDueReminderService {

    static final String TYPE = "ROI_DUE_REMINDER";
    static final String SOON_KEY = "roi.due.soon";
    static final String DUE_KEY = "roi.due.reached";

    private final RoiRequestRepository roiRepository;
    private final UserRoleHospitalAssignmentRepository assignmentRepository;
    private final NotificationService notificationService;
    private final Clock clock;
    private final PlatformTransactionManager transactionManager;

    /** @return the reminders written on this pass, or null when ShedLock skipped the run */
    @SchedulerLock(name = "RoiDueReminderService.sendDueReminders", lockAtMostFor = "PT10M", lockAtLeastFor = "PT5S")
    @Scheduled(cron = "${hms.roi.reminder-cron:0 30 6 * * *}", zone = "UTC")
    public Integer sendDueReminders() {
        return process(LocalDate.now(clock));
    }

    public Integer process(LocalDate today) {
        List<RoiRequest> candidates = roiRepository.findAwaitingDueReminder(
            today, today.plusDays(RoiDueStatus.SOON_DAYS));
        TransactionTemplate perRow = new TransactionTemplate(transactionManager);
        perRow.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        int sent = 0;
        for (RoiRequest candidate : candidates) {
            UUID requestId = candidate.getId();
            UUID hospitalId = candidate.getHospital().getId();
            try {
                Integer written = perRow.execute(status -> remind(requestId, hospitalId, today));
                sent += written == null ? 0 : written;
            } catch (RuntimeException ex) {
                // Only this row's transaction rolled back: it stays unmarked and is retried tomorrow.
                log.warn("ROI due reminder failed for request {}: {}", requestId, ex.getMessage());
            }
        }
        if (sent > 0) {
            log.info("ROI due reminders written: {}", sent);
        }
        return sent;
    }

    /** One request, inside its own transaction; re-read so a reminder another run already sent is not repeated. */
    private int remind(UUID requestId, UUID hospitalId, LocalDate today) {
        RoiRequest request = roiRepository.findById(requestId).orElse(null);
        if (request == null || request.getStatus() != RoiRequestStatus.PENDING || request.getDueOn() == null) {
            return 0;
        }
        // The re-read row must still belong to the hospital the candidate was listed under: its admins, and
        // only its admins, are told (a system sweep has no acting hospital to check against).
        if (!request.getHospital().getId().equals(hospitalId)) {
            return 0;
        }
        boolean reached = !today.isBefore(request.getDueOn());
        boolean soonOwed = request.getDueSoonRemindedOn() == null;
        boolean dueOwed = request.getDueRemindedOn() == null && reached;
        if (!soonOwed && !dueOwed) {
            return 0;
        }
        String key = reached ? DUE_KEY : SOON_KEY;
        List<String> recipients = assignmentRepository.findHospitalAdminUsernamesAt(hospitalId);
        if (recipients.isEmpty()) {
            // No one to tell: leave both marks as they are, so tomorrow's sweep tries again.
            log.info("ROI due reminder for request {} not sent: hospital {} has no active administrator; retried"
                + " on the next daily sweep", requestId, hospitalId);
            return 0;
        }
        for (String username : recipients) {
            // A LocalDate is stored as a date argument and written the READER's way when read (20/12/2026 in French).
            notificationService.createNotification(key, new Object[] {NotificationLocalizer.date(request.getDueOn())}, username, TYPE,
                request.getId());
        }
        if (soonOwed) {
            request.setDueSoonRemindedOn(today);
        }
        if (reached) {
            request.setDueRemindedOn(today);
        }
        // Flush inside the transaction: a concurrent run's @Version conflict surfaces here, and rolls back
        // this row's notifications with it.
        roiRepository.saveAndFlush(request);
        return recipients.size();
    }
}

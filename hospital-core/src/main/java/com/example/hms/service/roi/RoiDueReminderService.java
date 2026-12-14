package com.example.hms.service.roi;

import com.example.hms.enums.RoiDueStatus;
import com.example.hms.model.RoiRequest;
import com.example.hms.repository.RoiRequestRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.service.NotificationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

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
 * both are then marked. A hospital with no administrator is marked too, so the sweep does not retry it daily.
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

    /** @return the reminders written on this pass, or null when ShedLock skipped the run */
    @SchedulerLock(name = "RoiDueReminderService.sendDueReminders", lockAtMostFor = "PT10M", lockAtLeastFor = "PT5S")
    @Scheduled(cron = "${hms.roi.reminder-cron:0 30 6 * * *}")
    @Transactional
    public Integer sendDueReminders() {
        return process(LocalDate.now(clock));
    }

    Integer process(LocalDate today) {
        List<RoiRequest> candidates = roiRepository.findAwaitingDueReminder(
            today, today.plusDays(RoiDueStatus.SOON_DAYS));
        int sent = 0;
        for (RoiRequest request : candidates) {
            try {
                sent += remind(request, today);
            } catch (RuntimeException ex) {
                // Unmarked rows are retried tomorrow; one bad row never stalls the sweep.
                log.warn("ROI due reminder failed for request {}: {}", request.getId(), ex.getMessage());
            }
        }
        if (sent > 0) {
            log.info("ROI due reminders written: {}", sent);
        }
        return sent;
    }

    private int remind(RoiRequest request, LocalDate today) {
        boolean reached = !today.isBefore(request.getDueOn());
        boolean soonOwed = request.getDueSoonRemindedOn() == null;
        boolean dueOwed = request.getDueRemindedOn() == null && reached;
        if (!soonOwed && !dueOwed) {
            return 0;
        }
        String key = reached ? DUE_KEY : SOON_KEY;
        List<String> recipients = request.getHospital() == null ? List.of()
            : assignmentRepository.findHospitalAdminUsernamesAt(request.getHospital().getId());
        UUID subject = request.getId();
        for (String username : recipients) {
            notificationService.createNotification(key, new Object[] {request.getDueOn().toString()},
                username, TYPE, subject);
        }
        if (soonOwed) {
            request.setDueSoonRemindedOn(today);
        }
        if (reached) {
            request.setDueRemindedOn(today);
        }
        roiRepository.save(request);
        return recipients.size();
    }
}

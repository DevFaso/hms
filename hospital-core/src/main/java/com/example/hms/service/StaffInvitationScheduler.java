package com.example.hms.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * V755: the two sweeps of the staff invitations. The notices go out about a minute after an invitation (never on
 * the admin's request thread); unanswered invitations expire. Each sweep is locked, so one instance runs it.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class StaffInvitationScheduler {

    private final StaffInvitationNotifier notifier;
    private final StaffInvitationService invitationService;

    @SchedulerLock(name = "StaffInvitationScheduler.sendNotices", lockAtMostFor = "PT5M", lockAtLeastFor = "PT5S")
    @Scheduled(fixedDelayString = "${app.staff-invitations.notice-interval-ms:60000}",
        initialDelayString = "${app.staff-invitations.notice-initial-delay-ms:60000}")
    public void sendNotices() {
        try {
            notifier.notifyPending();
        } catch (RuntimeException ex) {
            // Never propagate: an escaped exception cancels the fixed-delay schedule.
            log.warn("[staff-invitation] notice sweep failed: {}", ex.getClass().getSimpleName());
        }
    }

    @SchedulerLock(name = "StaffInvitationScheduler.expireOverdue", lockAtMostFor = "PT10M", lockAtLeastFor = "PT5S")
    @Scheduled(fixedDelayString = "${app.staff-invitations.expiry-interval-ms:900000}",
        initialDelayString = "${app.staff-invitations.expiry-initial-delay-ms:120000}")
    public void expireOverdue() {
        try {
            invitationService.expireOverdue();
        } catch (RuntimeException ex) {
            log.warn("[staff-invitation] expiry sweep failed: {}", ex.getClass().getSimpleName());
        }
    }
}

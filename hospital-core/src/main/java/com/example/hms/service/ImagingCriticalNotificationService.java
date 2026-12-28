package com.example.hms.service;

import com.example.hms.service.i18n.NotificationLocalizer;
import com.example.hms.service.i18n.NotificationText;
import com.example.hms.model.ImagingOrder;
import com.example.hms.model.ImagingReport;
import com.example.hms.model.UrgentAlertIncident;
import com.example.hms.model.User;
import com.example.hms.service.escalation.UrgentEscalationSupport;
import com.example.hms.service.lab.CriticalResultEscalationLadder;
import com.example.hms.repository.ImagingReportRepository;
import com.example.hms.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import net.javacrumbs.shedlock.core.LockAssert;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.MessageSource;
import com.example.hms.service.i18n.NotificationLocales;

/**
 * Critical-imaging-finding notification loop (Tier 2 item 27).
 *
 * <p>V132 gave the radiologist a way to raise a critical finding and item 26
 * gave a clinician a way to acknowledge one. Nothing in between told anybody
 * there was something to acknowledge — imaging had the flag, the button, and
 * no chain. This is the chain, modelled directly on
 * {@link CriticalValueNotificationService} so the two behave the same way when
 * a clinician meets them.
 *
 * <p>Two behaviours are copied deliberately because the lab service only
 * acquired them after the 2026-08-21 reassessment found them missing:
 * <ul>
 *   <li><b>It repeats.</b> A one-shot escalation that stamps a flag the sweep
 *       excludes on means an unacknowledged critical finding goes permanently
 *       silent, which is the exact failure this service exists to prevent.
 *       There is no round cap.</li>
 *   <li><b>It widens, to clinicians.</b> Scorecard K4: the steps are those of the one escalation
 *       ladder ({@link UrgentEscalationSupport}): the covering clinician is added, then the
 *       médecin-chef, then the finding is « non résolu » (an incident is recorded) and the
 *       reminders slow down without ever stopping. The provider stays on the list at every step:
 *       they remain the one who knows the patient. A hospital administrator cannot acknowledge a
 *       finding and reads none of it: the administrators get the incident flag only, which names
 *       no study and no patient.</li>
 * </ul>
 *
 * <p><b>No read-back, deliberately.</b> The lab loop demands one because a
 * critical lab value is a number relayed by phone, and repeating it back is
 * what catches a transcription error before somebody treats the wrong figure.
 * A critical imaging finding is prose the clinician reads in the chart; there
 * is no number to mis-transcribe, so a read-back here would be ceremony
 * without a safety property. The radiology analogue — "communicated to Dr X at
 * HH:MM" — is what {@code criticalResultAcknowledgedBy}/{@code ...At} record.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ImagingCriticalNotificationService {

    private static final String NOTIFICATION_TYPE = "CRITICAL_IMAGING_FINDING";
    private static final String ESCALATION_TYPE = "CRITICAL_IMAGING_FINDING_ESCALATION";
    /**
     * QA R117: the finding in the In-Basket of everybody told, as a critical laboratory result is. Its reference is
     * the report; acknowledging the finding on the report closes every copy.
     */
    public static final String IN_BASKET_REFERENCE_TYPE = "IMAGING_CRITICAL_RESULT";
    static final String IN_BASKET_TITLE_KEY = "imaging.critical.inBasketTitle";
    static final String IN_BASKET_BODY_KEY = "imaging.critical.notification";
    /** Who orders imaging or covers for it: an item is filed to them only while they hold such a role here. */
    static final Set<String> IN_BASKET_ROLE_CODES = Set.of("ROLE_DOCTOR", "ROLE_PHYSICIAN", "ROLE_SURGEON",
        "ROLE_NURSE", "ROLE_MIDWIFE");

    /** The notice of the last step of the ladder and of every reminder after it: {3} the minutes unacknowledged. */
    static final String UNRESOLVED_KEY = "imaging.critical.unresolved";
    /** QA D4952: the covering doctor's step, and the médecin-chef's, named in their notice. */
    static final String COVER_KEY = "imaging.critical.escalation.cover";
    static final String LEAD_KEY = "imaging.critical.escalation.lead";

    /** SMS is a 320-char channel and carries no findings text (the recall-SMS stance). */
    private static final int IMPRESSION_SNIPPET_LIMIT = 140;

    private final Clock clock;
    private final NotificationService notificationService;
    private final SmsService smsService;
    private final ImagingReportRepository imagingReportRepository;
    private final UserRepository userRepository;
    private final MessageSource messageSource;
    /** Scorecard K4: the one escalation ladder (when a step is due, who it adds, the incident). */
    private final UrgentEscalationSupport ladder;

    /** QA R117: files the In-Basket items after the commit; null in a hand-built unit test. */
    private com.example.hms.service.support.StaffNoticeDelivery staffNotices;
    private com.example.hms.repository.UserRoleHospitalAssignmentRepository assignmentRepository;
    /** Reads who still works at the hospital apart from the clinical write, which a failed read never undoes. */
    private com.example.hms.service.support.IsolatedReads isolatedReads;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setStaffNotices(com.example.hms.service.support.StaffNoticeDelivery staffNotices,
                                com.example.hms.repository.UserRoleHospitalAssignmentRepository assignmentRepository,
                                com.example.hms.service.support.IsolatedReads isolatedReads) {
        this.staffNotices = staffNotices;
        this.isolatedReads = isolatedReads;
        this.assignmentRepository = assignmentRepository;
    }

    /**
     * The finding in the In-Basket of the clinicians told, each while they hold a clinical role at the hospital of
     * the report. One item per reader and report, however many steps the ladder takes. Never fails its caller.
     */
    private void fileInBasket(ImagingReport report, java.util.Collection<User> readers) {
        UUID hospitalId = report.getHospital() != null ? report.getHospital().getId() : null;
        if (staffNotices == null || hospitalId == null || report.getId() == null) {
            return;
        }
        List<com.example.hms.service.support.StaffNoticeDelivery.Reader> here = new java.util.ArrayList<>();
        isolatedReads.attempt("clinicians told of a critical imaging finding", () -> readers.stream()
            .filter(user -> assignmentRepository.existsActiveWitness(user.getId(), hospitalId, IN_BASKET_ROLE_CODES))
            .map(com.example.hms.service.support.StaffNoticeDelivery.Reader::of).forEach(here::add));
        try {
            ImagingOrder order = report.getImagingOrder();
            com.example.hms.model.Patient patient = order != null ? order.getPatient() : null;
            staffNotices.afterCommit(new com.example.hms.service.support.StaffNoticeDelivery.Notice(hospitalId,
                IN_BASKET_REFERENCE_TYPE, report.getId(), com.example.hms.enums.InBasketItemType.RESULT,
                com.example.hms.enums.InBasketPriority.CRITICAL, IN_BASKET_TITLE_KEY, IN_BASKET_BODY_KEY,
                List.of(buildMessage(report, false).args()),
                new com.example.hms.service.support.StaffNoticeDelivery.About(patient != null ? patient.getId() : null,
                    patient != null ? patient.getFullName() : null, order != null ? order.getEncounterId() : null)),
                here, List.of());
        } catch (RuntimeException ex) {
            log.warn("Critical-imaging in-basket items not composed for report {}: {}", report.getId(),
                ex.getClass().getSimpleName());
        }
    }

    /**
     * QA R117-D-14: a signed report, in the In-Basket and the bell of the clinician who ordered the study. Its reference is the report, so an addendum signed later, a report of its own, is told
     * again. Acknowledged in the In-Basket as any result is: nothing escalates.
     */
    public static final String SIGNED_REFERENCE_TYPE = "IMAGING_REPORT_SIGNED";
    static final String SIGNED_TITLE_KEY = "imaging.signed.inBasketTitle";
    static final String SIGNED_BODY_KEY = "imaging.signed.inBasketBody";
    static final String SIGNED_ADDENDUM_TITLE_KEY = "imaging.signed.addendum.inBasketTitle";
    static final String SIGNED_ADDENDUM_BODY_KEY = "imaging.signed.addendum.inBasketBody";
    /** The kinds of report that revise one signed before: named as such to the clinician who read the first. */
    private static final Set<com.example.hms.enums.ImagingReportStatus> REVISIONS = Set.of(
        com.example.hms.enums.ImagingReportStatus.ADDENDUM, com.example.hms.enums.ImagingReportStatus.CORRECTED,
        com.example.hms.enums.ImagingReportStatus.AMENDED);

    /**
     * QA R117-D-14: tells the ordering clinician that the report of their study is signed. A signed report with no
     * critical finding was signalled to nobody: the doctor who asked for the study learnt of the read only by
     * opening the order again.
     *
     * <p>QA R125 (R117-D-14 seen again): a report whose critical finding was announced while it was a
     * preliminary read was signed in silence, because "a critical finding has its own notice". That notice told
     * of the finding, days or minutes before; the signature is later news (the read is final, and may differ),
     * so it is told too. Only a critical alert raised by this very signature stands for it: one notice, the
     * critical one, which escalates.
     *
     * <p>Not to the author of the report when they ordered the study themselves; and only to an orderer who
     * still holds a clinical role at the hospital of the order. In the application only, after the signature
     * commits: no SMS, no e-mail, and nothing of the report's text. Never fails the signature.
     *
     * @param signedByUserId the user who signed the report
     * @param criticalAlertRaisedNow this signature's critical alert told the ordering clinician
     *                               ({@link #notifyIfCritical} answered true)
     */
    public void tellOrdererOfSignedReport(ImagingReport report, UUID signedByUserId, boolean criticalAlertRaisedNow) {
        if (report == null || report.getId() == null || !report.isReleasedToPatient() || staffNotices == null
                // The critical alert sent with this signature is the notice of it: the clinician acknowledges that one.
                || (report.isCriticalFlagged() && criticalAlertRaisedNow)) {
            return;
        }
        ImagingOrder order = report.getImagingOrder();
        UUID ordererId = order != null ? order.getOrderingProviderUserId() : null;
        UUID hospitalId = hospitalOfOrder(report);
        if (ordererId == null || hospitalId == null || ordererId.equals(signedByUserId)) {
            return;
        }
        // Read apart from the signature: a failed read tells nobody and undoes nothing.
        List<com.example.hms.service.support.StaffNoticeDelivery.Reader> here = new java.util.ArrayList<>();
        isolatedReads.attempt("clinician who ordered a signed imaging study", () -> userRepository.findById(ordererId)
            .filter(user -> assignmentRepository.existsActiveWitness(user.getId(), hospitalId, IN_BASKET_ROLE_CODES))
            .map(com.example.hms.service.support.StaffNoticeDelivery.Reader::of).ifPresent(here::add));
        if (here.isEmpty()) {
            return;
        }
        try {
            boolean revision = REVISIONS.contains(report.getReportStatus());
            com.example.hms.model.Patient patient = order.getPatient();
            staffNotices.afterCommit(new com.example.hms.service.support.StaffNoticeDelivery.Notice(hospitalId,
                SIGNED_REFERENCE_TYPE, report.getId(), com.example.hms.enums.InBasketItemType.RESULT,
                com.example.hms.enums.InBasketPriority.NORMAL,
                revision ? SIGNED_ADDENDUM_TITLE_KEY : SIGNED_TITLE_KEY,
                revision ? SIGNED_ADDENDUM_BODY_KEY : SIGNED_BODY_KEY,
                List.of(studyLabel(report, order), patientLabel(order)),
                new com.example.hms.service.support.StaffNoticeDelivery.About(patient != null ? patient.getId() : null,
                    patient != null ? patient.getFullName() : null, order.getEncounterId())), here);
        } catch (RuntimeException ex) {
            log.warn("Signed-imaging-report notice not composed for report {}: {}", report.getId(),
                ex.getClass().getSimpleName());
        }
    }

    /** The hospital the study was ordered at; the report's own when the order states none. */
    private static UUID hospitalOfOrder(ImagingReport report) {
        ImagingOrder order = report.getImagingOrder();
        if (order != null && order.getHospital() != null && order.getHospital().getId() != null) {
            return order.getHospital().getId();
        }
        return report.getHospital() != null ? report.getHospital().getId() : null;
    }

    /**
     * Notify the ordering provider that a report carries a critical finding.
     *
     * <p>Never propagates: a notification failure must not roll back the
     * clinical write. Same policy as the lab loop and
     * {@code PatientTrackerEventPublisher}.
     *
     * <p>Idempotent on {@code criticalNotifiedAt}, so authoring, revising and
     * signing the same report raises exactly one first alert rather than one
     * per save.
     *
     * @return true only when this call told the ordering clinician: their bell notice was created. False when
     *         nothing was due, when the orderer could not be resolved (the cover is told instead), and when the
     *         notice failed. The stamp that hands the finding to the escalation sweep is written in every one
     *         of the last two cases; it says the finding is on the ladder, not that the orderer was told.
     */
    public boolean notifyIfCritical(ImagingReport report) {
        boolean ordererTold = false;
        try {
            if (report == null || !report.isCriticalFlagged() || report.getCriticalNotifiedAt() != null) {
                return false;
            }
            String username = resolveOrderingUsername(report);
            if (username == null) {
                // An externally ingested study can carry no resolvable ordering
                // user, and an orderer may no longer work here. Nobody answers at T0: the covering clinician
                // is told now, as for a critical laboratory result, not at the ladder's first delay. Stamped
                // anyway so the sweep does not spin on the row.
                log.warn("Critical imaging report {} has no ordering user to tell; the covering clinician is told",
                    report.getId());
                tellTheCoverNowBestEffort(report);
            } else {
                ordererTold = sendFirstAlertBestEffort(report, username);
            }
            report.setCriticalNotifiedAt(LocalDateTime.now(clock));
            imagingReportRepository.save(report);
        } catch (RuntimeException ex) {
            log.warn("Critical-imaging notification failed for report {}: {}",
                report != null ? report.getId() : null, ex.getMessage(), ex);
        }
        return ordererTold;
    }

    /**
     * The ladder's COVER step taken at T0, for a finding whose orderer cannot be told. A failure leaves the level
     * as it was, so the sweep takes the step at its usual delay; the first-alert stamp is written either way.
     */
    private void tellTheCoverNowBestEffort(ImagingReport report) {
        try {
            UUID hospitalId = report.getHospital() != null ? report.getHospital().getId() : null;
            if (ladder == null || hospitalId == null) {
                return;
            }
            CriticalResultEscalationLadder.Step step = CriticalResultEscalationLadder.Step.COVER;
            // No orderer is told here: the chain is the step's covering clinicians. Read apart from the caller's
            // transaction (review of #1923): this runs inside the write of the report, and a read that fails
            // must not undo it; the sweep then takes the step.
            Set<String> chain = new LinkedHashSet<>();
            if (isolatedReads == null) {
                chain.addAll(ladder.seniors(hospitalId, step, null));
            } else if (!isolatedReads.attempt("clinicians covering a critical imaging finding at once",
                    () -> chain.addAll(ladder.seniors(hospitalId, step, null)))) {
                return;
            }
            NotificationText message = buildMessage(report, true);
            notifyChain(chain, null, step, false, message);
            if (chain.isEmpty()) {
                log.error("Critical imaging finding on report {} has no orderer and no covering clinician to tell",
                    report.getId());
                return;
            }
            fileInBasketOfCover(report, chain);
            ladder.smsAfterCommit(chain, smsInitials(report), report.getId());
            // The first step is taken: the sweep goes on from the next one.
            report.setCriticalEscalationLevel((short) 1);
            report.setCriticalEscalatedAt(LocalDateTime.now(clock));
        } catch (RuntimeException ex) {
            log.warn("Critical imaging report {}: the covering clinician was not told at once ({}); the "
                + "escalation sweep takes the step", report.getId(), ex.getClass().getSimpleName());
        }
    }

    /**
     * Send the first alert, absorbing a transport failure.
     *
     * <p>The alert is best-effort; the STAMP that follows it is not. The
     * escalation sweep selects on {@code criticalNotifiedAt IS NOT NULL}, so a
     * report left unstamped because the notification bus was down would drop
     * out of the escalation path altogether and the finding would go
     * permanently silent — the exact failure this service exists to prevent.
     * Stamping means the sweep still owns the row and round 1 retries it.
     */
    private boolean sendFirstAlertBestEffort(ImagingReport report, String username) {
        NotificationText message = buildMessage(report, false);
        boolean told = false;
        try {
            notificationService.createNotification(message.key(), message.args(), username, NOTIFICATION_TYPE);
            told = true;
        } catch (RuntimeException ex) {
            log.warn("Critical-imaging notification failed for report {}; stamping anyway so the "
                + "escalation sweep still owns it: {}", report.getId(), ex.getMessage(), ex);
        }
        resolveOrderingUser(report).ifPresent(orderer -> fileInBasket(report, List.of(orderer)));
        sendSmsBestEffort(report, false);
        return told;
    }

    /**
     * Takes the step of the ladder that is due for each critical finding still unacknowledged.
     *
     * <p>Per-report failures are logged and skipped so one bad row never stalls
     * the sweep.
     *
     * <p>Locked entry point shared by the scheduled sweep and the manual
     * endpoint (both contend for one ShedLock). Returns {@code null} when
     * ShedLock skipped the run because the lock is held elsewhere; boxed
     * because ShedLock cannot skip a primitive-returning method
     * ({@code SchedulerLockCoverageTest} enforces that for every lock).
     *
     * @return number of reports escalated on this pass, or null when the run was skipped
     */
    @SchedulerLock(name = "ImagingCriticalNotificationService.escalateOverdue", lockAtMostFor = "PT2M", lockAtLeastFor = "PT5S")
    @Transactional
    public Integer escalateOverdue() {
        // Fails loudly if a future caller reaches this body around the lock.
        LockAssert.assertLocked();
        LocalDateTime now = LocalDateTime.now(clock);
        closeAnsweredIncidents();
        // No step of the ladder is shorter than its minimum: a report notified or escalated more recently has
        // nothing due. Which step is due is the ladder's to say, from the hospital's own minutes.
        LocalDateTime cutoff = now.minus(Duration.ofMinutes(CriticalResultEscalationLadder.MIN_MINUTES));
        List<ImagingReport> overdue = imagingReportRepository.findCriticalAwaitingEscalation(cutoff);
        int escalated = 0;
        for (ImagingReport report : overdue) {
            try {
                if (escalateOne(report, now)) {
                    escalated++;
                }
            } catch (RuntimeException ex) {
                log.warn("Critical-imaging escalation failed for report {}: {}",
                    report.getId(), ex.getMessage(), ex);
            }
        }
        return escalated;
    }

    /** The incident of a finding a clinician has since acknowledged is closed, with that clinician's name on it. */
    private void closeAnsweredIncidents() {
        for (UrgentAlertIncident incident : ladder.openIncidents(UrgentAlertIncident.SOURCE_IMAGING_REPORT)) {
            // R117-D-09: the sweep has no hospital context, and findById of a tenant-scoped entity then answers
            // nothing: no incident was ever closed. The report is read by the id the incident stored.
            Optional<ImagingReport> source = imagingReportRepository.findByIdUnscoped(incident.getSourceId());
            if (source.filter(this::handedOverToANewerVersion).isPresent()
                    && source.get().getCriticalResultAcknowledgedAt() == null) {
                // QA D4157 (r81): a newer signed version carries the critical finding on its own ladder.
                ladder.closeIncident(UrgentAlertIncident.SOURCE_IMAGING_REPORT, incident.getSourceId(),
                    UrgentAlertIncident.RESOLVED_NO_LONGER_URGENT, null, LocalDateTime.now(clock));
                continue;
            }
            source
                .filter(report -> report.getCriticalResultAcknowledgedAt() != null)
                .ifPresent(this::closeAcknowledgedIncident);
        }
    }

    /**
     * R117-D-09: closes the open incident of a finding just acknowledged, with the acknowledging clinician on it, in
     * the transaction of the acknowledgement, as a critical laboratory result does. The sweep stays the safety net.
     */
    public void closeAcknowledgedIncident(ImagingReport report) {
        if (report.getCriticalResultAcknowledgedAt() == null) {
            return;
        }
        User by = report.getCriticalResultAcknowledgedBy() == null
            ? null : report.getCriticalResultAcknowledgedBy().getUser();
        ladder.closeIncident(UrgentAlertIncident.SOURCE_IMAGING_REPORT, report.getId(),
            UrgentAlertIncident.RESOLVED_ACKNOWLEDGED, by == null ? null : by.getId(),
            report.getCriticalResultAcknowledgedAt());
    }

    /**
     * QA D4157 (r81): a critical version a later one replaced leaves the ladder only when a newer SIGNED version of
     * the same order is itself flagged critical and was notified: that version's own ladder carries the finding, and
     * one finding does not ask for two acknowledgements. A newer draft, or a signed version without the critical
     * flag, says nothing about the finding (QA D1930): the older version keeps escalating until a clinician
     * acknowledges it.
     */
    boolean handedOverToANewerVersion(ImagingReport report) {
        if (!Boolean.FALSE.equals(report.getLatestVersion()) || report.getImagingOrder() == null
                || report.getImagingOrder().getId() == null) {
            return false;
        }
        Integer version = report.getReportVersion();
        return imagingReportRepository.findByImagingOrder_IdOrderByReportVersionDesc(report.getImagingOrder().getId())
            .stream()
            .filter(other -> other != null && !java.util.Objects.equals(other.getId(), report.getId()))
            .filter(other -> isNewer(other, version))
            .anyMatch(other -> other.isReleasedToPatient() && other.isCriticalFlagged()
                && other.getCriticalNotifiedAt() != null);
    }

    private static boolean isNewer(ImagingReport other, Integer version) {
        if (version != null && other.getReportVersion() != null) {
            return other.getReportVersion() > version;
        }
        return Boolean.TRUE.equals(other.getLatestVersion());
    }

    /**
     * QA D4952 (r82): as the lab's notices do, the covering doctor and the médecin-chef are told which step reached
     * them; the prescriber keeps the plain escalation, and the unresolved steps say how long, to everyone.
     */
    private static NotificationText noticeFor(String recipient, String prescriber,
                                              CriticalResultEscalationLadder.Step step, boolean unresolved,
                                              NotificationText message) {
        if (unresolved || (prescriber != null && recipient.equalsIgnoreCase(prescriber))) {
            return message;
        }
        return NotificationText.of(step == CriticalResultEscalationLadder.Step.COVER ? COVER_KEY : LEAD_KEY,
            message.args());
    }

    /** The In-Basket item of the covering clinicians told at T0; the accounts are read apart from the caller's transaction. */
    private void fileInBasketOfCover(ImagingReport report, Set<String> chain) {
        if (staffNotices == null) {
            return;
        }
        List<User> readers = new java.util.ArrayList<>();
        List<String> names = chain.stream().map(name -> name.toLowerCase(java.util.Locale.ROOT)).toList();
        // A failed read files nothing and undoes nothing.
        isolatedReads.attempt("clinicians covering a critical imaging finding",
            () -> readers.addAll(userRepository.findByUsernameInIgnoreCase(names)));
        fileInBasket(report, readers);
    }

    /** The bell of everyone a step tells, each with the notice of that step. */
    private void notifyChain(Set<String> chain, String prescriber, CriticalResultEscalationLadder.Step step,
                             boolean unresolved, NotificationText message) {
        for (String recipient : chain) {
            NotificationText sent = noticeFor(recipient, prescriber, step, unresolved, message);
            notificationService.createNotification(sent.key(), sent.args(), recipient, ESCALATION_TYPE);
        }
    }

    private boolean escalateOne(ImagingReport report, LocalDateTime now) {
        if (handedOverToANewerVersion(report)) {
            if (staffNotices != null) {
                // The newer version has its own item: the reader is not asked to acknowledge one finding twice.
                staffNotices.withdraw(report.getId(), IN_BASKET_REFERENCE_TYPE);
            }
            return false;
        }
        int level = report.getCriticalEscalationLevel() == null ? 0 : report.getCriticalEscalationLevel();
        UUID hospitalId = report.getHospital() != null ? report.getHospital().getId() : null;
        Optional<CriticalResultEscalationLadder.Step> due = ladder.due(level, report.getCriticalNotifiedAt(),
            report.getCriticalEscalatedAt(), hospitalId, now);
        if (due.isEmpty()) {
            return false;
        }
        CriticalResultEscalationLadder.Step step = due.get();
        boolean unresolved = UrgentEscalationSupport.unresolved(step);
        long minutes = UrgentEscalationSupport.minutesSince(report.getCriticalNotifiedAt(), now);
        NotificationText message = buildMessage(report, true);
        if (unresolved) {
            Object[] args = java.util.Arrays.copyOf(message.args(), message.args().length + 1);
            args[args.length - 1] = minutes;
            message = NotificationText.of(UNRESOLVED_KEY, args);
        }

        Set<String> chain = escalationRecipients(report, step);
        String prescriber = resolveOrderingUsername(report);
        notifyChain(chain, prescriber, step, unresolved, message);
        if (!chain.isEmpty() && staffNotices != null) {
            fileInBasket(report, userRepository.findByUsernameInIgnoreCase(
                chain.stream().map(name -> name.toLowerCase(java.util.Locale.ROOT)).toList()));
        }
        if (step != CriticalResultEscalationLadder.Step.REMINDER) {
            // One SMS to the ordering provider at each step that widens the circle, and one to the clinicians
            // the step adds; a reminder texts nobody.
            sendSmsBestEffort(report, true);
            Set<String> added = new LinkedHashSet<>(ladder.addedAt(hospitalId, step, resolveOrderingUsername(report)));
            added.removeIf(name -> name.equalsIgnoreCase(resolveOrderingUsername(report)));
            ladder.smsAfterCommit(added, smsInitials(report), report.getId());
        }

        // Stamp even with no resolvable recipient, so the ladder advances and
        // the sweep does not reconsider the row every pass.
        report.setCriticalEscalationLevel((short) Math.min(level + 1, Short.MAX_VALUE));
        report.setCriticalEscalatedAt(now);
        imagingReportRepository.save(report);

        if (unresolved) {
            // On the register of incidents from the last step on; the administrators are flagged once, with
            // no study, no patient and no finding.
            ladder.openIncident(UrgentAlertIncident.SOURCE_IMAGING_REPORT, report.getId(), hospitalId, now, minutes,
                chain.size());
        }
        if (chain.isEmpty()) {
            log.error("Critical imaging finding on report {} reached the step {} with no clinician to tell",
                report.getId(), step);
        }
        return true;
    }

    /**
     * The clinicians a step tells: the ordering provider, the covering clinician, and from the second step the
     * médecin-chef. Never an administrator.
     */
    private Set<String> escalationRecipients(ImagingReport report, CriticalResultEscalationLadder.Step step) {
        Set<String> recipients = new LinkedHashSet<>();

        String ordering = resolveOrderingUsername(report);
        if (ordering != null) {
            recipients.add(ordering);
        }
        UUID hospitalId = report.getHospital() != null ? report.getHospital().getId() : null;
        if (hospitalId != null) {
            recipients.addAll(ladder.seniors(hospitalId, step, ordering));
        } else {
            log.warn("Critical imaging report {} has no resolvable hospital; "
                + "the escalation has only its ordering provider", report.getId());
        }
        return recipients;
    }

    /**
     * {@code ImagingOrder} holds the ordering provider as a raw user id rather
     * than a {@code Staff} relation, so this resolves through the user table
     * instead of following an association as the lab loop does.
     */
    private Optional<User> resolveOrderingUser(ImagingReport report) {
        ImagingOrder order = report.getImagingOrder();
        UUID userId = order != null ? order.getOrderingProviderUserId() : null;
        UUID hospitalId = hospitalOfOrder(report);
        if (userId == null) {
            return Optional.empty();
        }
        // The orderer, while they hold a clinical role at the study's hospital: the test the In-Basket applies.
        return userRepository.findById(userId).filter(user -> holdsAClinicalRoleAt(user, hospitalId));
    }

    /**
     * Read apart from the caller's transaction (review of #1923): this runs inside the write of the report, and a
     * read that fails must not undo it. A role that could not be read is not taken as held: the finding names the
     * patient, so it goes to the covering clinician, as for an orderer who has left.
     */
    private boolean holdsAClinicalRoleAt(User user, UUID hospitalId) {
        if (hospitalId == null || assignmentRepository == null || isolatedReads == null) {
            return true;
        }
        java.util.concurrent.atomic.AtomicBoolean here = new java.util.concurrent.atomic.AtomicBoolean(false);
        isolatedReads.attempt("orderer of an imaging study still at its hospital", () -> here.set(
            assignmentRepository.existsActiveWitness(user.getId(), hospitalId, IN_BASKET_ROLE_CODES)));
        return here.get();
    }

    private String resolveOrderingUsername(ImagingReport report) {
        return resolveOrderingUser(report).map(User::getUsername).orElse(null);
    }

    private void sendSmsBestEffort(ImagingReport report, boolean escalation) {
        if (!smsService.deliversRealSms()) {
            return; // mock transport would only log — never route clinical alerts there
        }
        String phone = resolveOrderingUser(report).map(User::getPhoneNumber).orElse(null);
        if (phone == null || phone.isBlank()) {
            return;
        }
        try {
            // An SMS is sent once, so it is rendered once, in the staff locale. K4: the patient's initials and
            // nothing clinical (never the study, the impression or the full name: MessageDisclosureGuardTest).
            smsService.send(phone, messageSource.getMessage(
                escalation ? "sms.staff.criticalImaging.escalation" : "sms.staff.criticalImaging",
                new Object[] {smsInitials(report)}, NotificationLocales.STAFF));
        } catch (RuntimeException ex) {
            log.warn("Critical-imaging SMS failed for report {}: {}", report.getId(), ex.getMessage());
        }
    }

    /**
     * The in-app alert text. Names the study and the patient and says where to
     * act; the impression is truncated rather than sent whole. Read by the
     * ordering provider (and, on escalation, the covering clinician and the médecin-chef), each in
     * the language they read it in (QA D665). The SMS does not reuse it (K4: it
     * carries the patient's initials and nothing clinical).
     */
    /** K4: the patient as an SMS names them, by initials. */
    private static String smsInitials(ImagingReport report) {
        ImagingOrder order = report.getImagingOrder();
        return com.example.hms.utility.SmsPatientLabel.initials(order != null ? order.getPatient() : null);
    }

    private NotificationText buildMessage(ImagingReport report, boolean escalation) {
        ImagingOrder order = report.getImagingOrder();
        return NotificationText.of(
            escalation ? "imaging.critical.escalation" : "imaging.critical.notification",
            studyLabel(report, order), patientLabel(order), impressionSnippet(report));
    }

    /** The report's own title if it has one, else the ordered study type. */
    private Object studyLabel(ImagingReport report, ImagingOrder order) {
        if (report.getReportTitle() != null && !report.getReportTitle().isBlank()) {
            return report.getReportTitle();
        }
        if (order != null && order.getStudyType() != null && !order.getStudyType().isBlank()) {
            return order.getStudyType();
        }
        return NotificationLocalizer.key("imaging.critical.studyFallback");
    }

    /**
     * The patient's name, or a neutral placeholder.
     *
     * <p>Guards the NAME, not just the patient reference: a patient row with no
     * recorded name rendered the literal string "null" into an alert a clinician
     * reads and an SMS that goes out of the building.
     */
    private Object patientLabel(ImagingOrder order) {
        if (order != null && order.getPatient() != null) {
            String fullName = order.getPatient().getFullName();
            if (fullName != null && !fullName.isBlank()) {
                return fullName;
            }
        }
        return NotificationLocalizer.key("patient.fallback.generic");
    }

    private String impressionSnippet(ImagingReport report) {
        String impression = report.getImpression();
        if (impression == null || impression.isBlank()) {
            return "";
        }
        String trimmed = impression.trim();
        if (trimmed.length() > IMPRESSION_SNIPPET_LIMIT) {
            trimmed = trimmed.substring(0, IMPRESSION_SNIPPET_LIMIT).trim() + "…";
        }
        return " " + trimmed;
    }
}

package com.example.hms.service;

import com.example.hms.service.i18n.NotificationLocalizer;
import com.example.hms.service.i18n.NotificationText;
import com.example.hms.enums.AbnormalFlag;
import com.example.hms.mapper.LabResultMapper;
import com.example.hms.model.LabOrder;
import com.example.hms.model.LabResult;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.service.lab.CriticalResultEscalationLadder;
import com.example.hms.repository.LabResultRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import net.javacrumbs.shedlock.core.LockAssert;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.context.MessageSource;
import com.example.hms.service.i18n.NotificationLocales;

/**
 * Critical-value notification loop (P0 #5).
 * <p>
 * Before this service, critical lab results were flagged and acknowledgeable
 * but nothing ever told the ordering provider — the loop that makes the flag
 * safe did not exist. Now: on result save, a critical value notifies the
 * ordering provider (in-app STOMP push, plus SMS when the IKODDI channel is
 * live); a sweep escalates results still unresolved after a configurable delay.
 * <p>
 * The escalation is a LADDER (QA r70 scorecard C5, rule set CRITICAL_RESULT_ESCALATION; see
 * {@link CriticalResultEscalationLadder}): at the first notice the prescriber and the nurse in charge; then the
 * covering doctor, then the médecin-chef and the biologist, then the « unresolved » alert with an incident
 * record, then reminders. It never re-sends to the same absent person only, it tells no administrator the value,
 * and no count of rounds ends it: a clinician's read-back does.
 * <p>
 * QA D305: before each step the sweep re-grades the result. A result that is
 * no longer critical (its value was corrected, or it was stamped by an older
 * grading rule) leaves the chain and its stamps are cleared, as the amendment
 * path does; a NORMAL glucose had been paged as critical 84 times.
 * <p>
 * Acknowledgement is NOT the read-back — that claim used to sit in this javadoc
 * and was simply false. A read-back is the receiver repeating the value so the
 * system can check it, which is what catches a transcription error;
 * "acknowledged: true" proves a button was clicked. See
 * {@code recordReadBack}.
 * <p>
 * "Critical" is the D107/D313 rule of {@link LabResultMapper#raisesCriticalAlert}:
 * a CRITICAL grade only, that is a value beyond the range's {@code criticalLow}
 * or {@code criticalHigh}, or an analyzer's persisted HL7
 * {@link AbnormalFlag#CRITICAL} flag. A HIGH or LOW grade (outside the normal
 * range, inside the critical limits, or on a range that declares none) is
 * abnormal and never pages.
 */
@Slf4j
@Service
public class CriticalValueNotificationService {

    public static final String NOTIFICATION_TYPE = "CRITICAL_LAB_RESULT";
    private static final String ESCALATION_TYPE = "CRITICAL_LAB_RESULT_ESCALATION";


    private final NotificationService notificationService;
    private final SmsService smsService;
    private final LabResultRepository labResultRepository;
    private final LabResultMapper labResultMapper;
    private final MessageSource messageSource;

    /**
     * Commits the mismatch record even though the caller's transaction is about
     * to roll back. See {@link #recordReadBack}: a mismatched read-back throws,
     * and without REQUIRES_NEW the throw would erase the very row that proves
     * the mismatch happened — which is what it silently did until the 2026-08-21
     * reassessment caught the write-only column.
     */
    private final org.springframework.transaction.support.TransactionTemplate mismatchTx;


    public CriticalValueNotificationService(
        NotificationService notificationService,
        SmsService smsService,
        LabResultRepository labResultRepository,
        LabResultMapper labResultMapper,
        org.springframework.transaction.PlatformTransactionManager transactionManager,
        MessageSource messageSource
    ) {
        this.notificationService = notificationService;
        this.smsService = smsService;
        this.labResultRepository = labResultRepository;
        this.labResultMapper = labResultMapper;
        this.messageSource = messageSource;
        this.mismatchTx = new org.springframework.transaction.support.TransactionTemplate(transactionManager);
        this.mismatchTx.setPropagationBehavior(
            org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * Notify the ordering provider when a freshly saved result is critical.
     *
     * <p>Propagates. It used to say the opposite, and that was false once the
     * alert and its stamp joined the caller's transaction: a failure writing
     * them marks that transaction rollback-only whatever is caught, so the
     * only thing a catch achieved was to hide the cause and let the caller
     * meet it again at commit. Callers that must not be rolled back by an
     * alert failure have to make the alert independent, not silence it.
     */
    public void notifyIfCritical(LabResult result) {
        notifyIfCritical(result, null);
    }

    /**
     * Same as {@link #notifyIfCritical(LabResult)} with the severity the caller
     * already computed from the mapper, so the entry path and this check agree
     * on one value; {@code null} means compute it here.
     *
     * <p><b>Runs in the caller's transaction, deliberately.</b> The alert row
     * and the {@code criticalNotifiedAt} stamp are ordinary local writes —
     * they were never the reason to defer anything — so they commit with the
     * result itself: if the result is on the chart, the provider has been
     * told, and there is no window in which a restart loses the alert. Only
     * the SMS is deferred, because it is the one blocking network hop, and it
     * is the one thing that can be retried by hand if it is lost.
     */
    public void notifyIfCritical(LabResult result, String severityFlag) {
        // NOT wrapped in a catch. This runs in the caller's transaction — the
        // alert row and the stamp commit with the result, which is what
        // guarantees no result reaches the chart un-alerted — and a
        // persistence failure in here marks that transaction rollback-only
        // whatever this method does with the exception. Catching it therefore
        // bought nothing and lied: the caller believed the notification was
        // contained, then got a 500 at commit with the cause logged as a
        // warning (the #553 trap, and the same one the outbox enqueue had).
        // Failing loudly means the clinical write is retried, which is
        // recoverable; a critical result nobody was told about is not.
        // QA D709: a clinician is paged about a result they can read. Before
        // release the result is the laboratory's draft (GET answers 404 to
        // the ordering side), so the page waits for the release, which calls
        // this again; the stamp is not written, so the sweep does not chase it.
        if (!result.isReleased()
            || result.getCriticalNotifiedAt() != null || !isCritical(result, severityFlag)) {
            return;
        }
        String username = resolveOrderingUsername(result);
        if (username == null) {
            // SYSTEM-actor results can arrive on orders whose staff has no
            // user account; stamp anyway so the escalation sweep does not
            // spin on them.
            log.warn("Critical lab result {} has no resolvable ordering user; skipping notification",
                result.getId());
        } else {
            NotificationText text = buildText(result, false);
            notificationService.createNotification(text.key(), text.args(), username, NOTIFICATION_TYPE,
                result.getId());
            // K4: the SMS says a critical result waits, with the patient's initials; the test, the value
            // and the name are read in e-Keneya, behind the sign-in (MessageDisclosureGuardTest).
            String message = smsText(result, false);
            // The gateway call waits for the commit: a hung gateway must
            // not hold the clinical transaction's row locks, and an SMS
            // for a result that then rolled back would be worse than a
            // late one. Everything it needs is read HERE, while the
            // transaction is open — the number is three lazy hops away
            // (order, ordering staff, user) and the callback must not go
            // looking for them.
            UUID resultId = result.getId();
            String phoneNumber = resolveOrderingPhone(result);
            com.example.hms.utility.TransactionCallbacks.afterCommit(
                () -> sendCriticalSms(resultId, phoneNumber, message));
        }
        LocalDateTime notifiedAt = LocalDateTime.now(java.time.ZoneId.systemDefault());
        result.setCriticalNotifiedAt(notifiedAt);
        tellTheNurseInCharge(result, username);
        if (recipients != null && (username == null || recipients.prescriberAbsent(orderingStaffOf(result)))) {
            // Rule CRITICAL_RESULT_ESCALATION: nobody to answer at T0 (no account, or on approved leave): the
            // cover is told now, not in fifteen minutes.
            // The prescriber was texted a moment ago (above): the cover step texts the cover, not them again.
            tell(result, CriticalResultEscalationLadder.Step.COVER, notifiedAt, username);
            // The release's own transaction, on the entity it is saving: the stamp is written with the result.
            result.setCriticalEscalationLevel(
                levelAfter(result.getCriticalEscalationLevel(), CriticalResultEscalationLadder.Step.COVER));
            result.setCriticalEscalatedAt(notifiedAt);
        }
        labResultRepository.save(result);
    }

    // ── Rule CRITICAL_RESULT_ESCALATION: the ladder ───────────────────────────────

    /** Who each step tells, and the register of unresolved results (setter-injected; required in production). */
    private com.example.hms.service.lab.CriticalResultRecipients recipients;
    private com.example.hms.repository.CriticalResultIncidentRepository incidents;
    private com.example.hms.repository.UserRepository users;

    @org.springframework.beans.factory.annotation.Autowired
    public void setEscalationCollaborators(com.example.hms.service.lab.CriticalResultRecipients recipients,
                                           com.example.hms.repository.CriticalResultIncidentRepository incidents,
                                           com.example.hms.repository.UserRepository users) {
        this.recipients = recipients;
        this.incidents = incidents;
        this.users = users;
    }

    /** This bean through its proxy, so a call from inside it still opens its transaction (unit tests: itself). */
    private CriticalValueNotificationService self;

    @org.springframework.beans.factory.annotation.Autowired
    public void setSelf(@org.springframework.context.annotation.Lazy CriticalValueNotificationService self) {
        this.self = self;
    }

    private CriticalValueNotificationService self() {
        return self != null ? self : this;
    }

    static final String COVER_KEY = "lab.critical.escalation.cover";
    static final String LEAD_KEY = "lab.critical.escalation.lead";
    static final String UNRESOLVED_KEY = "lab.critical.unresolved";
    /** The administrators' flag: an incident is open. It carries no value, no test and no patient. */
    static final String UNRESOLVED_ADMIN_KEY = "lab.critical.unresolved.admin";

    private static Staff orderingStaffOf(LabResult result) {
        LabOrder order = result.getLabOrder();
        return order != null ? order.getOrderingStaff() : null;
    }

    private static com.example.hms.model.Hospital hospitalOf(LabResult result) {
        LabOrder order = result.getLabOrder();
        return order == null ? null : order.getHospital();
    }

    /** INPATIENT, EMERGENCY or OUTPATIENT, from the visit the test was ordered on. */
    static String careSettingOf(LabResult result) {
        LabOrder order = result.getLabOrder();
        com.example.hms.model.Encounter encounter = order == null ? null : order.getEncounter();
        com.example.hms.enums.EncounterType type = encounter == null ? null : encounter.getEncounterType();
        if (type == com.example.hms.enums.EncounterType.INPATIENT || type == com.example.hms.enums.EncounterType.SURGERY) {
            return "INPATIENT";
        }
        return type == com.example.hms.enums.EncounterType.EMERGENCY ? "EMERGENCY" : "OUTPATIENT";
    }

    private CriticalResultEscalationLadder.Minutes minutesOf(LabResult result) {
        com.example.hms.model.Hospital hospital = hospitalOf(result);
        return hospital == null ? CriticalResultEscalationLadder.Minutes.DEFAULT
            : CriticalResultEscalationLadder.Minutes.of(hospital.getCriticalCoverAfterMinutes(),
                hospital.getCriticalLeadAfterMinutes(), hospital.getCriticalUnresolvedAfterMinutes());
    }

    /** T0: the nurse in charge is told with the prescriber. */
    private void tellTheNurseInCharge(LabResult result, String prescriber) {
        UUID hospitalId = resolveHospitalId(result);
        if (recipients == null || hospitalId == null) {
            return;
        }
        NotificationText text = buildText(result, false);
        for (String nurse : recipients.nursesInCharge(hospitalId, !"OUTPATIENT".equals(careSettingOf(result)))) {
            if (!nurse.equalsIgnoreCase(prescriber)) {
                notificationService.createNotification(text.key(), text.args(), nurse, NOTIFICATION_TYPE, result.getId());
            }
        }
    }

    /** The clinicians a step tells. Never an administrator: {@link #flagAdministrators} is theirs, with no value. */
    private java.util.Set<String> chainOf(LabResult result, CriticalResultEscalationLadder.Step step) {
        java.util.Set<String> chain = new java.util.LinkedHashSet<>();
        String prescriber = resolveOrderingUsername(result);
        if (prescriber != null) {
            // The prescriber stays copied at every step: they remain the person who knows the patient.
            chain.add(prescriber);
        }
        com.example.hms.model.Hospital hospital = hospitalOf(result);
        if (recipients == null || hospital == null || hospital.getId() == null) {
            log.warn("Critical lab result {} has no resolvable hospital; the escalation has only its prescriber",
                result.getId());
            return chain;
        }
        chain.addAll(recipients.cover(hospital.getId(), prescriber));
        if (step != CriticalResultEscalationLadder.Step.COVER) {
            chain.addAll(recipients.medicalLead(hospital));
            chain.addAll(recipients.biologists(hospital.getId()));
        }
        return chain;
    }

    /**
     * One step of the ladder: its notices (and, for the steps that widen the circle, an SMS to the clinicians
     * told, after the commit) and the incident from the last step on. It writes nothing on the result: the caller
     * stamps the step. A step with nobody to tell is logged as an error: the next step widens further.
     *
     * @param alreadyTexted a clinician of the chain texted a moment ago in this same transaction (the prescriber
     *                      at T0), who gets the notice of this step and no second SMS; null in the sweep
     */
    private void tell(LabResult result, CriticalResultEscalationLadder.Step step, LocalDateTime now,
                      String alreadyTexted) {
        NotificationText escalation = buildText(result, true);
        String prescriber = resolveOrderingUsername(result);
        long minutes = result.getCriticalNotifiedAt() == null ? 0
            : Math.max(0, com.example.hms.utility.ElapsedTime.between(result.getCriticalNotifiedAt(), now).toMinutes());
        java.util.Set<String> chain = chainOf(result, step);
        boolean unresolved = step == CriticalResultEscalationLadder.Step.UNRESOLVED
            || step == CriticalResultEscalationLadder.Step.REMINDER;
        for (String recipient : chain) {
            NotificationText sent;
            if (unresolved) {
                Object[] args = java.util.Arrays.copyOf(escalation.args(), escalation.args().length + 1);
                args[args.length - 1] = minutes;
                sent = NotificationText.of(UNRESOLVED_KEY, args);
            } else if (recipient.equalsIgnoreCase(prescriber)) {
                sent = escalation;
            } else {
                sent = NotificationText.of(step == CriticalResultEscalationLadder.Step.COVER ? COVER_KEY : LEAD_KEY,
                    escalation.args());
            }
            notificationService.createNotification(sent.key(), sent.args(), recipient, ESCALATION_TYPE, result.getId());
        }
        if (step != CriticalResultEscalationLadder.Step.REMINDER) {
            smsTheChain(result, chain, smsText(result, true), alreadyTexted);
        }
        // The incident opens at the last step. A result already past it with none on record (one left by the
        // old chain, which stopped after twelve rounds and opened none) gets its incident at its next reminder:
        // an unresolved critical result is never left without one. The administrators are flagged once, with it.
        if (unresolved && openIncident(result, now, (int) minutes, chain.size())) {
            flagAdministrators(result, minutes);
        }
        if (chain.isEmpty()) {
            log.error("Critical lab result {} reached the step {} with no clinician to tell", result.getId(), step);
        }
    }

    /** The level a result stands at once {@code step} is taken from {@code level}: it counts the steps taken. */
    private static short levelAfter(short level, CriticalResultEscalationLadder.Step step) {
        return (short) Math.min(Math.max(level + 1, step.ordinal() + 1), Short.MAX_VALUE);
    }

    /**
     * One SMS to each clinician of the chain who has a number, sent once the transaction that decided the step
     * has committed: a gateway that hangs never holds the result's row or the sweep's lock, and a step that is
     * rolled back texts nobody. The numbers are read here, while the session is open. A result that was already
     * waiting when the ladder was switched on ({@code escalationBacklog}, V364) is never texted about.
     */
    private void smsTheChain(LabResult result, java.util.Set<String> chain, String message, String alreadyTexted) {
        if (users == null || chain.isEmpty() || result.isEscalationBacklog() || !smsService.deliversRealSms()) {
            return;
        }
        List<String> lower = chain.stream().filter(name -> !name.equalsIgnoreCase(alreadyTexted))
            .map(name -> name.toLowerCase(java.util.Locale.ROOT)).toList();
        if (lower.isEmpty()) {
            return;
        }
        List<String> phones = users.findByUsernameInIgnoreCase(lower).stream()
            .map(User::getPhoneNumber)
            .filter(phone -> phone != null && !phone.isBlank())
            .distinct()
            .toList();
        if (phones.isEmpty()) {
            return;
        }
        UUID resultId = result.getId();
        com.example.hms.utility.TransactionCallbacks.afterCommit(
            () -> phones.forEach(phone -> sendCriticalSms(resultId, phone, message)));
    }

    /**
     * « Résultat critique non résolu »: the incident, one open at a time for a result.
     *
     * @return true when one was opened now; false when one is open already (or nothing can hold it)
     */
    private boolean openIncident(LabResult result, LocalDateTime now, int minutes, int told) {
        UUID hospitalId = resolveHospitalId(result);
        if (incidents == null || hospitalId == null
                || incidents.findByLabResultIdAndResolvedAtIsNull(result.getId()).isPresent()) {
            return false;
        }
        incidents.save(com.example.hms.model.CriticalResultIncident.builder()
            .labResultId(result.getId())
            .hospitalId(hospitalId)
            .openedAt(now)
            .minutesUnacknowledged(minutes)
            .careSetting(careSettingOf(result))
            .recipientsTold(told)
            .build());
        log.error("Critical lab result {} unresolved after {} minutes at hospital {}: incident opened",
            result.getId(), minutes, hospitalId);
        return true;
    }

    /** The administrators learn that an incident is open, and nothing about the result. */
    private void flagAdministrators(LabResult result, long minutes) {
        UUID hospitalId = resolveHospitalId(result);
        if (recipients == null || hospitalId == null) {
            return;
        }
        for (String administrator : recipients.administrators(hospitalId)) {
            notificationService.createNotification(UNRESOLVED_ADMIN_KEY, new Object[]{minutes}, administrator,
                ESCALATION_TYPE);
        }
    }

    /**
     * Closes the open incident of a result and says how it ended ({@code CriticalResultIncident.RESOLVED_*}): a
     * read-back names the clinician; an amendment, or a result that no longer grades as critical, names nobody.
     */
    private void endIncident(UUID resultId, String resolution, UUID byUserId, String byDisplay, LocalDateTime at) {
        if (incidents == null || resultId == null) {
            return;
        }
        incidents.findByLabResultIdAndResolvedAtIsNull(resultId).ifPresent(incident -> {
            incident.setResolvedAt(at);
            incident.setResolution(resolution);
            incident.setResolvedByUserId(byUserId);
            incident.setResolvedByDisplay(byDisplay);
            // Flushed now: the open slot of the result (V364's partial unique index) is free before anything
            // in this transaction could open the next incident (Hibernate runs INSERTs before UPDATEs, CX-011).
            incidents.saveAndFlush(incident);
        });
    }

    /**
     * The value of a result was amended: its chain restarts from the new value (re-paged if still critical), so
     * the incident about the old value is closed, by nobody: nobody acknowledged it. Called in the amendment's
     * own transaction.
     */
    public void incidentEndedByAmendment(LabResult result) {
        endIncident(result.getId(), com.example.hms.model.CriticalResultIncident.RESOLVED_AMENDED, null, null,
            LocalDateTime.now(java.time.ZoneId.systemDefault()));
    }

    /**
     * The deferred half: the SMS, sent once the caller's transaction has
     * committed.
     *
     * <p>It is handed the number and the text rather than an id to re-read,
     * and that is the point. The previous version reloaded the result "because
     * the persistence context is gone", which was not true — {@code
     * afterCommit} runs before Spring unbinds the EntityManager, so the reload
     * was served from the first-level cache and re-attached nothing. The code
     * worked for a reason its own comment denied, and had the comment been
     * true the number — three lazy hops away, with open-in-view off — would
     * have been unreachable and the SMS dropped as a caught warning. Reading
     * it in the transaction removes the question.
     *
     * <p>Deliberately NOT annotated {@code @Transactional}: there is nothing
     * transactional left here, and it is self-invoked from
     * {@link #notifyIfCritical}, where an annotation would be inert anyway.
     *
     * <p>Never propagates: the in-app alert and the stamp are already
     * committed, so a gateway failure must not surface as a 500 on a result
     * that is safely on the chart.
     */
    public void sendCriticalSms(UUID resultId, String phoneNumber, String message) {
        if (phoneNumber == null || phoneNumber.isBlank() || !smsService.deliversRealSms()) {
            return;
        }
        try {
            smsService.send(phoneNumber, message);
        } catch (RuntimeException ex) {
            log.warn("Critical-value SMS failed for lab result {}: {}", resultId, ex.getMessage(), ex);
        }
    }

    /** The ordering provider's number, read while the session is open. */
    private String resolveOrderingPhone(LabResult result) {
        Staff orderingStaff = currentOrderingStaff(result);
        User user = orderingStaff != null ? orderingStaff.getUser() : null;
        return user != null ? user.getPhoneNumber() : null;
    }

    /**
     * Escalate critical results still unresolved past the configured delay.
     *
     * <p>Repeats on the interval rather than firing once, and widens the
     * audience as rounds pass. Per-result failures are logged and skipped so one
     * bad row never stalls the sweep.
     *
     * <p>Locked entry point shared by the scheduled sweep and the manual
     * endpoint (both contend for one ShedLock). Returns {@code null} when
     * ShedLock skipped the run because the lock is held elsewhere; boxed
     * because ShedLock cannot skip a primitive-returning method
     * ({@code SchedulerLockCoverageTest} enforces that for every lock).
     *
     * @return number of results escalated on this pass, or null when the run was skipped
     */
    @SchedulerLock(name = "CriticalValueNotificationService.escalateOverdue", lockAtMostFor = "PT2M", lockAtLeastFor = "PT5S")
    @Transactional
    public Integer escalateOverdue() {
        // Fails loudly if a future caller reaches this body around the lock.
        LockAssert.assertLocked();
        LocalDateTime now = LocalDateTime.now(java.time.ZoneId.systemDefault());
        // Rule CRITICAL_RESULT_ESCALATION: every unacknowledged critical result, with no round cap. Each
        // hospital's own minutes decide which step is due; only a clinician's acknowledgement ends the chain.
        List<LabResult> open = labResultRepository.findCriticalUnacknowledged();
        int escalated = 0;
        for (LabResult result : open) {
            try {
                if (noLongerCritical(result)) {
                    // QA D305: not critical any more, so nothing to chase.
                    leaveChain(result, now);
                    continue;
                }
                if (escalateOne(result, now)) {
                    escalated++;
                }
            } catch (RuntimeException ex) {
                log.warn("Critical-value escalation failed for lab result {}: {}",
                    result.getId(), ex.getMessage(), ex);
            }
        }
        return escalated;
    }

    /**
     * QA D305: clears the critical stamps of a result that no longer grades as
     * critical, exactly as an amendment of its value does, so the sweep drops it
     * and a later critical value can page afresh. A conditional UPDATE, never a
     * save of the loaded row (see {@code stampEscalationIfUnacknowledged}); its
     * open incident, if any, is closed as no longer critical.
     */
    private void leaveChain(LabResult result, LocalDateTime now) {
        if (labResultRepository.leaveCriticalChainIfUnacknowledged(result.getId(), (short) 0) == 0) {
            // Acknowledged while the sweep ran: the read-back stands, and its stamps with it.
            return;
        }
        endIncident(result.getId(), com.example.hms.model.CriticalResultIncident.RESOLVED_NO_LONGER_CRITICAL,
            null, null, now);
        log.info("Lab result {} no longer grades as critical; escalation stopped", result.getId());
    }

    /**
     * Takes the next step of the ladder that is due for one result: one step a pass, in order. A sweep that was
     * down, or a hospital that shortened its minutes, catches up one sweep at a time, so each circle is told in
     * its turn and the level always counts the steps actually taken.
     *
     * <p>The step is claimed on the row first, by a conditional UPDATE that succeeds only while nobody has
     * acknowledged and the row stands where the sweep read it; nobody is told about a result a clinician
     * acknowledged a moment ago, and the acknowledgement is never written over. A step that could not be told
     * is given back, so the next sweep takes it again.
     *
     * @return true when a step was taken
     */
    private boolean escalateOne(LabResult result, LocalDateTime now) {
        java.util.Optional<CriticalResultEscalationLadder.Step> due = CriticalResultEscalationLadder.due(
            result.getCriticalEscalationLevel(), result.getCriticalNotifiedAt(), result.getCriticalEscalatedAt(),
            minutesOf(result), now);
        if (due.isEmpty()) {
            return false;
        }
        short from = result.getCriticalEscalationLevel();
        short to = levelAfter(from, due.get());
        LocalDateTime stampedBefore = result.getCriticalEscalatedAt();
        if (labResultRepository.stampEscalationIfUnacknowledged(result.getId(), from, to, now) == 0) {
            log.info("Critical lab result {} was acknowledged or changed while the sweep ran; no step taken",
                result.getId());
            return false;
        }
        try {
            tell(result, due.get(), now, null);
        } catch (RuntimeException ex) {
            labResultRepository.stampEscalationIfUnacknowledged(result.getId(), to, from, stampedBefore);
            throw ex;
        }
        return true;
    }

    private UUID resolveHospitalId(LabResult result) {
        LabOrder order = result.getLabOrder();
        if (order == null || order.getHospital() == null) {
            return null;
        }
        return order.getHospital().getId();
    }

    /**
     * Record the receiving clinician's read-back of a critical value.
     *
     * <p>This is the link P0 #5 asked for and never got. The acknowledge
     * endpoint takes no body, so nothing recorded WHAT the clinician was told —
     * only that they clicked. A read-back means the receiver repeats the value
     * and the system checks it, which is what catches a transcription error
     * before somebody treats the wrong number.
     *
     * <p>A mismatch is REJECTED but still persisted, because a clinician reading
     * back the wrong value is precisely the event worth having a record of. The
     * persistence runs in its OWN transaction ({@code REQUIRES_NEW}): the
     * BusinessException below rolls back the caller's transaction, and until the
     * 2026-08-21 reassessment that rollback silently erased the mismatch row this
     * method had just written — the audit record existed only in the log line.
     *
     * <p>QA D1553 (round 43): a CONFIRMED read-back is immutable. A second
     * doctor's wrong read-back after the first doctor's correct one used to
     * overwrite the stored value and author through the mismatch record while
     * the confirmation time stayed, so the chart read "read-back confirmed
     * '250' - Dr B" on a glucose of 520. Once {@code criticalReadBackAt} is
     * set, any further read-back, right or wrong, is refused and writes
     * nothing. Both writes are conditional UPDATEs ({@code WHERE
     * critical_readback_at IS NULL}), so neither a concurrent confirmation nor
     * one committed between a read and the write is ever overwritten.
     *
     * <p>A read-back is the critical-value protocol, so it is refused, writing
     * nothing, on a result that is not critical (QA D1553 asked; it was
     * accepted with 200 and stamped a normal result "read-back confirmed" and
     * acknowledged). "Critical" is the escalation sweep's own reading: graded
     * critical now, or paged as critical and not since graded otherwise. The
     * portal offers the read-back only on critical results.
     *
     * @return the updated result
     * @throws com.example.hms.exception.BusinessException when the result
     *         already has a confirmed read-back, is not critical, or the
     *         repeated value does not match the reported one
     */
    public LabResult recordReadBack(LabResult result, String repeatedValue,
                                    UUID byUserId, String byDisplay) {
        return self().recordReadBack(result, repeatedValue, byUserId, byDisplay, null, null);
    }

    /**
     * Rule CRITICAL_RESULT_ESCALATION: the acknowledgement that ends the escalation carries who (name), as what
     * ({@code role}: the clinical role acted under), when, and how the result reached them ({@code channel}:
     * IN_APP when not said).
     */
    @Transactional
    public LabResult recordReadBack(LabResult result, String repeatedValue,
                                    UUID byUserId, String byDisplay, String role, String channel) {
        if (result.getCriticalReadBackAt() != null) {
            log.warn("Critical-value read-back on lab result {} refused: already confirmed", result.getId());
            throw new com.example.hms.exception.BusinessException("lab.criticalReadBack.alreadyConfirmed");
        }
        if (!readBackApplies(result)) {
            throw new com.example.hms.exception.BusinessException("lab.criticalReadBack.notCritical");
        }

        // QA D1095: the unit as shown (the test definition's when none was typed).
        if (!readBackConfirms(result, repeatedValue)) {
            // Written by the inner transaction straight to the row, never
            // through the caller's managed entity, whose transaction rolls back.
            // D1553 (Rex P2): one conditional UPDATE, so a read-back confirmed
            // between any read and this write is never overwritten (0 rows).
            UUID resultId = result.getId();
            LocalDateTime at = LocalDateTime.now(java.time.ZoneId.systemDefault());
            mismatchTx.executeWithoutResult(status ->
                labResultRepository.recordReadBackMismatchIfUnconfirmed(
                    resultId, repeatedValue, byUserId, byDisplay, at));
            log.warn("Critical-value read-back MISMATCH on lab result {}: reported '{}', repeated '{}'",
                result.getId(), result.getResultValue(), repeatedValue);
            throw new com.example.hms.exception.BusinessException("lab.criticalReadBack.mismatch");
        }

        // Only a MATCHING read-back resolves the result and stops escalation.
        // D1553 (Rex P2): a conditional UPDATE, not check-then-save. Of two
        // concurrent read-backs both past the check above, the second waits on
        // the row lock, re-reads the WHERE and touches 0 rows: refused, and the
        // first author stands.
        LocalDateTime at = LocalDateTime.now(java.time.ZoneId.systemDefault());
        if (labResultRepository.confirmReadBackIfUnconfirmed(result.getId(), repeatedValue, byUserId, byDisplay, at) == 0) {
            log.warn("Critical-value read-back on lab result {} refused: confirmed concurrently", result.getId());
            throw new com.example.hms.exception.BusinessException("lab.criticalReadBack.alreadyConfirmed");
        }
        // The managed entity carries exactly what the UPDATE wrote, so the
        // response shows it and a flush at commit rewrites the same values.
        result.setCriticalReadBackValue(repeatedValue);
        result.setCriticalReadBackByUserId(byUserId);
        result.setCriticalReadBackByDisplay(byDisplay);
        result.setCriticalReadBackAt(at);
        result.setAcknowledged(true);
        result.setAcknowledgedAt(at);
        result.setAcknowledgedByUserId(byUserId);
        result.setAcknowledgedByDisplay(byDisplay);
        result.setCriticalAckRole(role);
        result.setCriticalAckChannel(channel == null || channel.isBlank() ? "IN_APP" : channel);
        endIncident(result.getId(), com.example.hms.model.CriticalResultIncident.RESOLVED_READ_BACK,
            byUserId, byDisplay, at);
        LabResult saved = result;
        // QA D726: the alert is answered, so its notifications (to the
        // orderer and to every escalation recipient) no longer read as unread.
        notificationService.markReadForSubject(result.getId(), java.util.List.of(NOTIFICATION_TYPE, ESCALATION_TYPE));
        return saved;
    }

    /**
     * Whether the repeated value confirms what was phoned: the value (and
     * unit) of a single test, or, r65 D2623, the critical component(s) of a
     * panel ({@link PanelReadBack}). A panel's full stored summary still
     * matches, as before.
     */
    private boolean readBackConfirms(LabResult result, String repeatedValue) {
        return readBackConfirmsResult(result, repeatedValue);
    }

    /**
     * QA D3900: the one read-back check, for every place a read-back is recorded: the clinician's
     * read-back ({@link #recordReadBack}) and the laboratory's call log on release
     * ({@code LabResultServiceImpl.documentCriticalCommunication}). A single test's read-back may
     * name the test first, by its own name or code ("Kaliemie : 2,1 mmol/L", "K 2,1" when K is its
     * code): that label is set aside and the number, unit and comparator are what must match.
     * Another test's name is a confused read-back and is refused. A panel names its components
     * ({@link PanelReadBack}).
     */
    public static boolean readBackConfirmsResult(LabResult result, String repeatedValue) {
        if (result == null || repeatedValue == null || repeatedValue.isBlank()) {
            return false;
        }
        if (readBackMatches(result.getResultValue(), LabResultMapper.unitOf(result), repeatedValue)) {
            return true;
        }
        if (result.hasComponents()) {
            return PanelReadBack.matches(LabResultMapper.gradedComponentsOf(result), repeatedValue);
        }
        com.example.hms.model.LabTestDefinition test =
            result.getLabOrder() != null ? result.getLabOrder().getLabTestDefinition() : null;
        if (test == null) {
            return false;
        }
        String repeated = repeatedValue.trim();
        int label = Math.max(PanelReadBack.prefixLength(test.getTestCode(), repeated),
            PanelReadBack.prefixLength(test.getName(), repeated));
        if (label == 0) {
            return false;
        }
        String value = PanelReadBack.LABEL_SEPARATOR.matcher(repeated.substring(label)).replaceFirst("");
        return !value.isBlank() && readBackMatches(result.getResultValue(), LabResultMapper.unitOf(result), value);
    }

    /**
     * QA D1292 (round 27): a clinician repeats a critical value the way it was
     * phoned through - with its unit ("6,8 mmol/L") and a comma decimal - and
     * was told the read-back did not match; only the bare "6,8" was accepted.
     * A read-back matches when its number equals the result's (see
     * {@link #normalizeForComparison}) and, when it states a unit, that unit is
     * the result's (case and spacing aside). A wrong number or a wrong unit is
     * still refused, and so is a unit when the result has none to check it
     * against. A value that is not a number is compared as text, as before.
     */
    static boolean readBackMatches(String reportedValue, String reportedUnit, String repeatedValue) {
        String[] reported = numberAndUnit(reportedValue);
        String[] repeated = numberAndUnit(repeatedValue);
        if (reported.length == 0 || repeated.length == 0) {
            String a = normalizeForComparison(reportedValue);
            return a != null && a.equals(normalizeForComparison(repeatedValue));
        }
        if (!normalizeForComparison(reported[0]).equals(normalizeForComparison(repeated[0]))) {
            return false;
        }
        if (repeated[1] == null) {
            return true;
        }
        String unit = reported[1] != null ? reported[1] : unitKey(reportedUnit);
        return repeated[1].equals(unit);
    }

    /**
     * QA D1394: a value graded critical from its comparator (">6,5") is phoned and
     * repeated with it; the comparator is part of what must match, so ">6,5 mmol/L"
     * reads back ">6.5" and "6,5" does not.
     *
     * {@code [number, unit key or null]} of "6,8 mmol/L", "6.8" or "-2"; an
     * empty array when it does not start with a number (Sonar S1168: never null).
     */
    private static String[] numberAndUnit(String value) {
        if (value == null) {
            return new String[0];
        }
        java.util.regex.Matcher m = NUMBER_THEN_UNIT.matcher(value.trim());
        if (!m.matches()) {
            return new String[0];
        }
        return new String[] {m.group(1), unitKey(m.group(2))};
    }

    /** A unit as compared: lower case, no spaces, the micro sign as "u"; null when blank. */
    private static String unitKey(String unit) {
        if (unit == null || unit.isBlank()) {
            return null;
        }
        return WHITESPACE.matcher(unit).replaceAll("").replace('µ', 'u').replace('μ', 'u')
            .toLowerCase(java.util.Locale.ROOT);
    }

    /** A number (one comma or point decimal), then anything (the unit), with nothing given back. */
    private static final java.util.regex.Pattern NUMBER_THEN_UNIT =
        java.util.regex.Pattern.compile("((?:<=|>=|<|>|\u2264|\u2265)?+\\s*+[+-]?+\\d++(?:[.,]\\d++)?+)\\s*+(.*+)");
    private static final java.util.regex.Pattern WHITESPACE = java.util.regex.Pattern.compile("\\s+");
    private static final java.util.regex.Pattern READ_BACK_COMPARATOR =
        java.util.regex.Pattern.compile("^(<=|>=|<|>|\u2264|\u2265)\\s*+");

    /**
     * Compare on trimmed, case-folded text with trailing zeros normalised, so
     * "3.40" reads back "3.4" — a clinician repeating the number correctly must
     * not be told they got it wrong.
     */
    static String normalizeForComparison(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim().toLowerCase(java.util.Locale.ROOT);
        // QA D1394: the comparator, spaces aside, then the number as below.
        java.util.regex.Matcher comparator = READ_BACK_COMPARATOR.matcher(trimmed);
        String prefix = "";
        if (comparator.find()) {
            prefix = comparator.group(1);
            trimmed = trimmed.substring(comparator.end());
        }
        // QA D415: a French reader says and types "28,5"; one comma between
        // digits is the decimal separator, not a mismatch.
        if (trimmed.matches("[+-]?\\d+,\\d+")) {
            trimmed = trimmed.replace(',', '.');
        }
        try {
            return prefix + new java.math.BigDecimal(trimmed).stripTrailingZeros().toPlainString();
        } catch (NumberFormatException notNumeric) {
            return prefix + trimmed;
        }
    }

    /**
     * QA D1553: whether a read-back may be taken on this result - critical now,
     * or paged as critical and not positively graded otherwise since (the
     * sweep's {@link #noLongerCritical} exit), so a result the sweep still
     * pages can always be read back.
     */
    /**
     * Scorecard K4: whether a paged critical result still waits for its read-back, the acknowledgement that ends
     * its chain: paged, not read back, and a read-back still applies ({@link #readBackApplies}). An amended result
     * whose read-back is on record, or one positively graded as no longer critical, waits for nothing.
     */
    public boolean readBackDue(LabResult result) {
        return result != null && result.getCriticalNotifiedAt() != null && result.getCriticalReadBackAt() == null
            && readBackApplies(result);
    }

    private boolean readBackApplies(LabResult result) {
        if (isCritical(result, null)) {
            return true;
        }
        return result.getCriticalNotifiedAt() != null && !noLongerCritical(result);
    }

    /** Same semantics as the /lab-results/hospital/{id}/critical endpoints. */
    private boolean isCritical(LabResult result, String knownSeverity) {
        if (result.getAbnormalFlag() == AbnormalFlag.CRITICAL) {
            return true;
        }
        String severity = knownSeverity;
        if (severity == null) {
            severity = gradeFromStoredDefinition(result);
        }
        return labResultMapper.raisesCriticalAlert(severity);
    }

    /**
     * QA D402: whether the sweep may drop a result from the chain. Only a
     * result that the stored test definition POSITIVELY grades as something
     * other than critical leaves. A result that cannot be graded at all
     * (no range, units differ, definition gone) was critical when it paged
     * and keeps escalating: losing an unacknowledged critical value is the
     * failure that matters, an extra page is not.
     */
    private boolean noLongerCritical(LabResult result) {
        if (result.getAbnormalFlag() == AbnormalFlag.CRITICAL) {
            return false;
        }
        String severity = gradeFromStoredDefinition(result);
        if (severity == null || LabResultMapper.FLAG_UNSPECIFIED.equalsIgnoreCase(severity)) {
            return false;
        }
        return !labResultMapper.raisesCriticalAlert(severity);
    }

    /**
     * QA D402: the grade from the stored value and the stored test definition.
     * The mapper deliberately reads only what is already loaded, and the
     * sweep loads results with their order and definition as lazy proxies:
     * graded that way every result came out UNSPECIFIED, so the D305 exit
     * wiped the stamps of every still-critical result at its first sweep.
     * Both proxies are initialised here, inside the caller's transaction.
     */
    private String gradeFromStoredDefinition(LabResult result) {
        LabOrder order = result.getLabOrder();
        if (order == null) {
            return null;
        }
        org.hibernate.Hibernate.initialize(order);
        if (order.getLabTestDefinition() != null) {
            org.hibernate.Hibernate.initialize(order.getLabTestDefinition());
        }
        return labResultMapper.severityFlagOf(result);
    }

    private String resolveOrderingUsername(LabResult result) {
        Staff orderingStaff = currentOrderingStaff(result);
        User user = orderingStaff != null ? orderingStaff.getUser() : null;
        return user != null ? user.getUsername() : null;
    }

    /**
     * The prescriber, while they still work under the role they ordered with. One whose record, account or role
     * was switched off since is nobody to answer: the result goes to the cover at once, as for an order with no
     * account behind it.
     */
    private static Staff currentOrderingStaff(LabResult result) {
        LabOrder order = result.getLabOrder();
        Staff orderingStaff = order != null ? order.getOrderingStaff() : null;
        return com.example.hms.service.support.ActivePractitionerGuard.stillAt(orderingStaff, order == null ? null : order.getHospital())
            ? orderingStaff : null;
    }


    /**
     * Read by the ordering provider (and, on escalation, the desk's
     * administrators) — never by the caller, and a sweep has no request
     * locale anyway — so the body is rendered in the staff locale.
     */
    /**
     * Scorecard K4: the text message of a critical result, in the staff locale. An SMS leaves the building and is
     * read on a lock screen, so it carries the patient's initials and nothing clinical: never the test, the value
     * or the full name, which the in-app alert ({@link #buildText}) shows behind the sign-in.
     */
    private String smsText(LabResult result, boolean escalation) {
        LabOrder order = result.getLabOrder();
        String initials = com.example.hms.utility.SmsPatientLabel.initials(order != null ? order.getPatient() : null);
        return messageSource.getMessage(escalation ? SMS_ESCALATION_KEY : SMS_KEY, new Object[] {initials},
            NotificationLocales.STAFF);
    }

    /** K4: the critical-result SMS keys (initials only). */
    static final String SMS_KEY = "sms.staff.criticalLab";
    static final String SMS_ESCALATION_KEY = "sms.staff.criticalLab.escalation";

    private NotificationText buildText(LabResult result, boolean escalation) {
        LabOrder order = result.getLabOrder();
        // QA D665: keyed so the reader's language is used; QA D648: an order
        // whose definition was deleted names a deleted test.
        Object testName;
        if (order == null) {
            testName = NotificationLocalizer.key("lab.test.fallback");
        } else if (order.getLabTestDefinition() != null) {
            testName = order.getLabTestDefinition().getName();
        } else {
            testName = NotificationLocalizer.key(com.example.hms.mapper.LabOrderMapper.DELETED_TEST_LABEL);
        }
        Object patientName = order != null && order.getPatient() != null
            ? order.getPatient().getFullName()
            : NotificationLocalizer.key("patient.fallback.generic");
        // QA D1095: the value is never sent without its unit (the definition's when none was typed).
        // QA D1207 (round 22): formatted in each reader's locale when read, not in the staff locale here.
        Object value = valueArg(result);
        // QA D931: a critical CORRECTION says so, and names the value it
        // replaces; the clinician may have acted on that one.
        if (!escalation && result.getSupersedesResultId() != null) {
            Object replaced = labResultRepository.findById(result.getSupersedesResultId())
                .map(CriticalValueNotificationService::valueArg)
                .orElse(null);
            if (replaced != null) {
                return NotificationText.of("lab.critical.correction.notification",
                    testName, value, patientName, replaced);
            }
        }
        return NotificationText.of(
            escalation ? "lab.critical.escalation" : "lab.critical.notification",
            testName, value, patientName);
    }

    /**
     * QA D1207 (round 22): a result's value and unit as a notification
     * argument, formatted in the reader's locale when the notification is
     * read (and in the staff locale for an SMS, which is rendered once).
     */
    public static Object valueArg(LabResult result) {
        return com.example.hms.service.i18n.NotificationLocalizer.labValue(result.getResultValue(),
            com.example.hms.mapper.LabResultMapper.unitOf(result));
    }

    /** QA D1095: the value, a space and its unit; the value alone for a test with no unit (no double space). */
    public static String withUnit(String value, LabResult result) {
        String unit = com.example.hms.mapper.LabResultMapper.unitOf(result);
        return unit != null ? value + " " + unit : value;
    }

    /**
     * QA D349: a numeric result in the reader's notation ("5,0" in French),
     * keeping the scale the laboratory reported; a comparator is kept
     * ("&lt;0.5" reads "&lt;0,5", round 19). Words ("Positif") are shown as entered.
     */
    public static String localizedValue(String raw, java.util.Locale locale) {
        // D1002 class: one server number formatter (utility/DisplayNumbers).
        return com.example.hms.utility.DisplayNumbers.labValue(raw, locale);
    }
}

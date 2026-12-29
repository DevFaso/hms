package com.example.hms.service.vitals;

import com.example.hms.model.Admission;
import com.example.hms.model.PatientVitalSign;
import com.example.hms.model.Staff;
import com.example.hms.repository.AdmissionRepository;
import com.example.hms.service.NotificationService;
import com.example.hms.service.clinicalrules.ClinicalRuleSetKey;
import com.example.hms.service.clinicalrules.ProvisionalRule;
import com.example.hms.utility.NewsScoreCalculator;
import com.example.hms.utility.NewsScoreCalculator.NewsScoreResult;
import com.example.hms.utility.NewsScoreCalculator.RiskBand;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * QA D207: a NEWS2 score in the MEDIUM or HIGH band (RCP NEWS2 escalation
 * matrix) must reach the responsible clinicians and tighten the observation
 * interval. Before this, the score was stored and nothing acted on it: no
 * alert, and the next vitals check stayed routine.
 *
 * <p>The alert goes to the recording nurse and to the stay's attending
 * physician (or the admitting provider when no attending is named). It runs
 * in the caller's transaction, like the critical-lab alert: if the vitals row
 * commits, so does the alert.
 *
 * <p>QA D3862 (r77, the sibling of D3304): a HIGH score (7 or more) is also an
 * urgent alert to ACKNOWLEDGE, filed through the one escalation path every
 * early-warning score uses ({@code ObstetricAlertEscalationService}): a
 * CRITICAL in-basket item for the responsible doctor, the visit's clinician
 * and the nurse in charge (and the covering doctor when no doctor is among
 * them), reminders every 15 minutes until somebody other than the recorder
 * acknowledges it, and the escalation row as its record. No threshold is new:
 * HIGH is the RCP band this class already pages for. Who is told is the
 * provisional rule NEWS2_ESCALATION.
 */
@Slf4j
@Service
@RequiredArgsConstructor
@ProvisionalRule(ClinicalRuleSetKey.NEWS2_ESCALATION)
public class News2EscalationService {

    public static final String NOTIFICATION_TYPE = "NEWS2_ESCALATION";
    /** QA D3862: the alert type of a HIGH NEWS2 filed for acknowledgement. */
    public static final String ALERT_TYPE_HIGH = "NEWS2_HIGH";
    static final String ITEM_TITLE_KEY = "news2.alert.notification";
    static final String ITEM_TYPE_PREFIX = "news2.alert.type.";
    static final String ITEM_MESSAGE_PREFIX = "news2.alert.msg.";

    /** RCP NEWS2: HIGH = continuous monitoring; recorded here as a 15-minute round. */
    static final Duration HIGH_INTERVAL = Duration.ofMinutes(15);
    /** RCP NEWS2: MEDIUM, or a single parameter scoring 3 = at least hourly. */
    static final Duration MEDIUM_INTERVAL = Duration.ofHours(1);
    /** RCP NEWS2: a total of 1-4 = at least every 4-6 hours. */
    static final Duration LOW_INTERVAL = Duration.ofHours(4);

    private final AdmissionRepository admissionRepository;
    private final NotificationService notificationService;

    /** QA D3862: the urgent-alert escalation (setter-injected; absent, a HIGH score stays a bell notice). */
    private final com.example.hms.service.escalation.UrgentAlertsAccess urgentAlerts =
        new com.example.hms.service.escalation.UrgentAlertsAccess();
    private com.example.hms.service.i18n.NotificationLocalizer localizer;

    @org.springframework.beans.factory.annotation.Autowired
    void setUrgentAlertsProvider(org.springframework.beans.factory.ObjectProvider<com.example.hms.service.maternity.ObstetricAlertEscalationService> urgentAlertsProvider) {
        this.urgentAlerts.useProvider(urgentAlertsProvider);
    }

    /** A unit test's escalation service, used in place of the context's. */
    void setUrgentAlerts(com.example.hms.service.maternity.ObstetricAlertEscalationService urgentAlerts) {
        this.urgentAlerts.useService(urgentAlerts);
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setLocalizer(com.example.hms.service.i18n.NotificationLocalizer localizer) {
        this.localizer = localizer;
    }

    /** The minimum interval to the next set of observations for this NEWS2 result. */
    public static Duration observationInterval(NewsScoreResult score, Duration routine) {
        if (score == null) {
            return routine;
        }
        Duration band = switch (score.riskBand()) {
            case HIGH -> HIGH_INTERVAL;
            case MEDIUM, LOW_MEDIUM -> MEDIUM_INTERVAL;
            case LOW -> score.total() > 0 ? LOW_INTERVAL : routine;
        };
        return band.compareTo(routine) < 0 ? band : routine;
    }

    /** True for the bands the RCP matrix says need an urgent clinical response. */
    public static boolean needsEscalation(NewsScoreResult score) {
        return score != null && (score.riskBand() == RiskBand.HIGH
            || score.riskBand() == RiskBand.MEDIUM || score.riskBand() == RiskBand.LOW_MEDIUM);
    }

    /**
     * Alerts the recording nurse and the responsible physician when the vital
     * set scores MEDIUM or HIGH. Returns the NEWS2 result so a caller can
     * report it.
     */
    public NewsScoreResult escalateIfNeeded(PatientVitalSign vital, UUID patientId, UUID hospitalId,
                                            String recorderUsername) {
        return escalateIfNeeded(vital, patientId, hospitalId, recorderUsername, null);
    }

    /**
     * QA D265: the same escalation for a vital set taken outside a stay — at
     * triage there is no admission, so the clinician who owns the visit
     * ({@code visitPhysicianUsername}, the encounter's provider) is alerted as
     * well as the recorder. Every path that stores a vital set comes through
     * here, so the bands and recipients cannot drift between paths.
     */
    public NewsScoreResult escalateIfNeeded(PatientVitalSign vital, UUID patientId, UUID hospitalId,
                                            String recorderUsername, String visitPhysicianUsername) {
        NewsScoreResult score = NewsScoreCalculator.score(vital);
        // QA D518: an adult NEWS2 band never pages anyone about a child.
        if (!NewsScoreCalculator.applies(vital)
                || !needsEscalation(score) || patientId == null || hospitalId == null) {
            return score;
        }
        Set<String> recipients = recipients(patientId, hospitalId, recorderUsername, visitPhysicianUsername);
        if (recipients.isEmpty()) {
            return score;
        }
        String patientName = vital.getPatient() != null ? vital.getPatient().getFullName() : null;
        // Read by each recipient in their own language (QA D665), never the
        // recorder's request locale.
        String name = patientName != null ? patientName : "-";
        long intervalMinutes = observationInterval(score, Duration.ofHours(12)).toMinutes();
        // Offline capture: a set that reached the server long after it was measured says when it was
        // measured, and that it may no longer be the patient's condition. It still pages: the people
        // told are the ones who can go and look.
        String measuredOn = lateMeasureTime(vital);
        Object[] args = measuredOn == null
            ? new Object[]{score.total(), name, intervalMinutes}
            : new Object[]{score.total(), name, intervalMinutes, measuredOn};
        String key;
        if (measuredOn == null) {
            key = score.riskBand() == RiskBand.HIGH ? "news2.escalation.high" : "news2.escalation.medium";
        } else {
            key = score.riskBand() == RiskBand.HIGH ? "news2.escalation.high.late" : "news2.escalation.medium.late";
        }
        Set<String> rang = new LinkedHashSet<>();
        for (String recipient : recipients) {
            notificationService.createNotification(key, args, recipient, NOTIFICATION_TYPE);
            rang.add(recipient);
        }
        if (score.riskBand() == RiskBand.HIGH) {
            fileForAcknowledgement(vital, score, patientId, hospitalId, rang);
        }
        return score;
    }

    /** A set kept on a device counts as received late once it is older than this when it is stored. */
    static final Duration LATE_AFTER = Duration.ofMinutes(10);
    /** Before the time of a set whose device could not vouch for it: about, in every language. */
    static final String UNCERTAIN_TIME_MARK = "≈ ";
    /** The source of a set saved at the nurse station (the only save that takes the age of a set). */
    public static final String NURSE_STATION_SOURCE = "NURSE_STATION";

    /**
     * When a set a device kept (it carries the device's identifier) was measured, in the hospital's
     * time, if it is stored more than {@link #LATE_AFTER} after the measure or if its time is
     * uncertain (then marked as an estimate); null for every other set.
     */
    static String lateMeasureTime(PatientVitalSign vital) {
        if (!receivedLate(vital)) {
            return null;
        }
        String time = com.example.hms.service.escalation.UrgentAlertReading.timeOf(vital.getRecordedAt(), vital.getHospital());
        // The device could not vouch for the time: the time is an estimate.
        return vital.isTimeUncertain() ? UNCERTAIN_TIME_MARK + time : time;
    }

    /**
     * Whether a set was received late or with a time its device could not vouch for: the one place that says
     * so, for every page, notice and alert a set raises and for every later question about them (whatever
     * message key each of them stores). Read from the set itself, so the answer is the same on the day it is
     * stored and ever after: the time of the measure against the time the set was stored.
     */
    public static boolean receivedLate(PatientVitalSign vital) {
        if (vital == null || vital.getRecordedAt() == null) {
            return false;
        }
        if (vital.isTimeUncertain()) {
            // Never read as current, whether or not the set carries a device identifier.
            return true;
        }
        // Lateness is read from the time of the measure, not from the device's identifier: a set of the
        // nurse station dated earlier than its storing was sent with its age, with or without an identifier.
        if (vital.getClientRequestId() == null && !NURSE_STATION_SOURCE.equals(vital.getSource())) {
            return false;
        }
        java.time.LocalDateTime stored = vital.getCreatedAt() == null ? java.time.LocalDateTime.now() : vital.getCreatedAt();
        return vital.getRecordedAt().isBefore(stored.minus(LATE_AFTER));
    }

    /**
     * QA D3862: a HIGH NEWS2 is an urgent alert to acknowledge. Filed after the commit of the vital set, never
     * failing it; one alert per patient while it is still reminding (a HIGH set is re-measured every 15 minutes).
     * {@code rang}: the people this page already rang; their first notice is the item, never a second bell.
     */
    private void fileForAcknowledgement(PatientVitalSign vital, NewsScoreResult score, UUID patientId, UUID hospitalId,
                                        Set<String> rang) {
        if (urgentAlerts.get() == null || localizer == null || vital == null || vital.getId() == null) {
            return;
        }
        try {
            java.util.Locale staff = com.example.hms.service.i18n.NotificationLocales.STAFF;
            String name = vital.getPatient() == null ? null : vital.getPatient().getFullName();
            String patientName = name == null || name.isBlank()
                ? localizer.render("patient.fallback.generic", java.util.List.of(), staff) : name;
            // {0} the score, {1} observations every (min).
            // {2}, for a set received late only: when it was measured.
            String measuredOn = lateMeasureTime(vital);
            java.util.List<Object> messageArgs = com.example.hms.service.i18n.NotificationLocalizer.storable(
                measuredOn == null
                    ? new Object[]{score.total(), HIGH_INTERVAL.toMinutes()}
                    : new Object[]{score.total(), HIGH_INTERVAL.toMinutes(), measuredOn});
            String messageKey = ITEM_MESSAGE_PREFIX + ALERT_TYPE_HIGH;
            if (measuredOn != null) {
                messageKey = "news2.alert.msg.NEWS2_HIGH.late";
            }
            String typeLabel = localizer.render(ITEM_TYPE_PREFIX + ALERT_TYPE_HIGH, java.util.List.of(), staff);
            String message = localizer.render(messageKey, messageArgs, staff);
            String title = localizer.render(ITEM_TITLE_KEY, java.util.List.of(typeLabel, patientName, message), staff);
            Staff recorder = vital.getRecordedByStaff();
            UUID recorderUserId = recorder == null || recorder.getUser() == null ? null : recorder.getUser().getId();
            urgentAlerts.get().raiseAfterCommit(new com.example.hms.service.maternity.ObstetricAlertEscalationService.UrgentAlert(
                hospitalId, patientId, patientName,
                com.example.hms.service.maternity.ObstetricAlertEscalationService.SOURCE_NEWS2, vital.getId(),
                ALERT_TYPE_HIGH, typeLabel, message, recorderUserId, title, messageKey, messageArgs, rang));
        } catch (RuntimeException ex) {
            // An urgent alert left without its item is a lost safety net, never a WARN; the vital set still saves.
            log.error("NEWS2 alert not filed for acknowledgement: {}", ex.getClass().getSimpleName());
        }
    }

    /**
     * Who hears about a vital set: the recorder, the stay's responsible physician and the
     * visit's clinician. QA D1564: the newborn warnings on a vital set reach the same people.
     */
    public Set<String> recipients(UUID patientId, UUID hospitalId, String recorderUsername,
                                  String visitPhysicianUsername) {
        Set<String> recipients = new LinkedHashSet<>();
        if (recorderUsername != null && !recorderUsername.isBlank()) {
            recipients.add(recorderUsername);
        }
        if (patientId != null && hospitalId != null) {
            responsiblePhysicianUsername(patientId, hospitalId).ifPresent(recipients::add);
        }
        if (visitPhysicianUsername != null && !visitPhysicianUsername.isBlank()) {
            recipients.add(visitPhysicianUsername);
        }
        return recipients;
    }

    private Optional<String> responsiblePhysicianUsername(UUID patientId, UUID hospitalId) {
        return responsiblePhysicianUsername(admissionRepository, patientId, hospitalId);
    }

    /** The attending physician (else the admitting provider) of the patient's open stay at this hospital. */
    private static Optional<String> responsiblePhysicianUsername(AdmissionRepository admissionRepository,
                                                                UUID patientId, UUID hospitalId) {
        // QA D1065 class (round 18): this hospital's open stay, not the
        // patient's latest admission anywhere filtered afterwards.
        return admissionRepository.findByPatient_IdAndHospital_IdAndStatusIn(patientId, hospitalId,
                com.example.hms.enums.AdmissionStatus.OPEN).stream()
            .max(java.util.Comparator.comparing(com.example.hms.model.Admission::getAdmissionDateTime,
                java.util.Comparator.nullsFirst(java.util.Comparator.naturalOrder())))
            // Somebody whose role here has ended, or who works at another hospital now, is not told.
            .filter(stay -> com.example.hms.service.support.ActivePractitionerGuard.stillAt(responsibleOf(stay), stay.getHospital()))
            .map(News2EscalationService::responsibleOf)
            .filter(s -> s.getUser() != null && s.getUser().getUsername() != null)
            .map(s -> s.getUser().getUsername());
    }

    private static Staff responsibleOf(Admission admission) {
        return admission.getAttendingPhysician() != null
            ? admission.getAttendingPhysician() : admission.getAdmittingProvider();
    }
}

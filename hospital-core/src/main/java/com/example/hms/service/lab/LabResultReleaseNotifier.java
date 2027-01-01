package com.example.hms.service.lab;

import com.example.hms.enums.NotificationChannel;
import com.example.hms.enums.NotificationType;
import com.example.hms.model.LabOrder;
import com.example.hms.model.LabResult;
import com.example.hms.model.NotificationPreference;
import com.example.hms.model.Patient;
import com.example.hms.model.User;
import com.example.hms.repository.NotificationPreferenceRepository;
import com.example.hms.service.CriticalValueNotificationService;
import com.example.hms.service.NotificationService;
import com.example.hms.service.i18n.NotificationLocales;
import com.example.hms.service.i18n.NotificationLocalizer;
import com.example.hms.utility.TransactionCallbacks;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.UUID;

/**
 * What a released lab result tells people besides the critical page.
 *
 * <p><b>QA D938</b>: {@link NotificationType#LAB_RESULT} existed, the patient
 * portal offered a "lab result" preference for it, and nothing ever wrote one,
 * so a patient was never told a result was ready, not even a critical one.
 * Every release path now calls {@link #patientResultReleased}: the patient's
 * portal account gets an in-app notification naming the TEST only, never the
 * value (a value read without its context, and before the clinician has seen
 * it, is the clinician's to explain). The patient's own preference for
 * LAB_RESULT / IN_APP is honoured the way the appointment reminder honours
 * its own: an explicit disabled row turns it off, no row means on.
 *
 * <p><b>QA D931</b>: a released correction ("Positif" becomes "Négatif") reached
 * the ordering clinician as an ordinary result with nothing saying it replaced
 * one they may already have acted on. {@link #correctionReleased} tells them,
 * naming the old and the new value.
 *
 * <p>The transaction rules are {@link LabOrderRoutingNotifier}'s, for the same
 * reasons: only plain values are read from the entities, inside the release
 * transaction; the lookup and the notification row are written after the
 * commit, each in a {@code REQUIRES_NEW} transaction of its own, and a failure
 * there is logged (ids only) and never undoes the release.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LabResultReleaseNotifier {

    static final String NOTIFICATION_TYPE = "LAB_RESULT";
    static final String PATIENT_MESSAGE_KEY = "lab.result.patient.available";
    /** QA D1016: a released correction is announced as a correction, not as a second new result. */
    static final String PATIENT_CORRECTION_MESSAGE_KEY = "lab.result.patient.corrected";
    static final String CORRECTION_MESSAGE_KEY = "lab.result.correction.notification";

    private final NotificationService notificationService;
    private final NotificationPreferenceRepository preferenceRepository;
    private final PlatformTransactionManager transactionManager;
    /** QA D1912 review: the delivery takes the void's lock on the order row. */
    private final com.example.hms.repository.LabOrderRepository labOrderRepository;

    /**
     * V312: the result-available SMS / email, queued in the patient notification
     * ledger. Setter-injected so the unit tests that build this by constructor
     * keep compiling; null there.
     */
    private com.example.hms.service.notification.PatientNotificationLedger notificationLedger;

    @org.springframework.beans.factory.annotation.Autowired
    void setNotificationLedger(com.example.hms.service.notification.PatientNotificationLedger notificationLedger) {
        this.notificationLedger = notificationLedger;
    }

    /**
     * Tell the patient a result is ready. Call it inside the transaction that
     * released the result; a result that is not released, or a patient with no
     * portal account, is a no-op.
     */
    public void patientResultReleased(LabResult result) {
        if (result == null || !result.isReleased()) {
            return;
        }
        LabOrder order = result.getLabOrder();
        Patient patient = order != null ? order.getPatient() : null;
        // V312: SMS / email "a result is available", whether or not the patient
        // has a portal account. One per order (the ledger's key), never the
        // test or the value; the sweep re-checks the order still stands.
        if (notificationLedger != null && patient != null && order.getHospital() != null) {
            notificationLedger.requestAfterCommit(
                com.example.hms.enums.PatientNotificationEvent.LAB_RESULT_AVAILABLE,
                order.getHospital().getId(), patient.getId(), order.getId());
        }
        User portalUser = patient != null ? patient.getUser() : null;
        if (portalUser == null || portalUser.getId() == null
                || portalUser.getUsername() == null || portalUser.getUsername().isBlank()) {
            return;
        }
        UUID resultId = result.getId();
        UUID orderId = order.getId();
        UUID userId = portalUser.getId();
        String username = portalUser.getUsername();
        Object testName = testNameOf(order);
        String messageKey = LabResultCorrections.isCorrection(result) ? PATIENT_CORRECTION_MESSAGE_KEY : PATIENT_MESSAGE_KEY;
        TransactionCallbacks.afterCommit(() -> deliverToPatient(orderId, resultId, userId, username, testName,
            messageKey));
    }

    /**
     * QA D1912 (round 53): a voided order's results leave every patient view,
     * but the "new result available" notifications stayed, so the patient
     * looked for a result that no longer exists. They are withdrawn with the
     * result, in the void's transaction; nothing new is written, so no
     * clinical detail is sent. A patient with no portal account is a no-op.
     */
    public void patientResultsWithdrawn(LabOrder order, java.util.Collection<UUID> resultIds) {
        Patient patient = order != null ? order.getPatient() : null;
        User portalUser = patient != null ? patient.getUser() : null;
        if (portalUser == null || resultIds == null || resultIds.isEmpty()) {
            return;
        }
        notificationService.withdrawForSubjects(portalUser.getUsername(), NOTIFICATION_TYPE, resultIds);
    }

    /**
     * Tell the ordering clinician that {@code correction}, now released,
     * replaces {@code superseded}. Call it inside the release transaction.
     */
    public void correctionReleased(LabResult correction, LabResult superseded) {
        if (correction == null || superseded == null) {
            return;
        }
        LabOrder order = correction.getLabOrder();
        User clinician = currentPrescriber(order);
        if (clinician == null || clinician.getUsername() == null || clinician.getUsername().isBlank()) {
            return;
        }
        UUID correctionId = correction.getId();
        String username = clinician.getUsername();
        Object[] args = {
            testNameOf(order),
            patientNameOf(order),
            // QA D1207 (round 22): formatted in the reader's locale when read.
            CriticalValueNotificationService.valueArg(superseded),
            CriticalValueNotificationService.valueArg(correction)
        };
        TransactionCallbacks.afterCommit(() -> {
            try {
                ownTransaction().executeWithoutResult(status ->
                    notificationService.createNotification(CORRECTION_MESSAGE_KEY, args, username, NOTIFICATION_TYPE,
                        correctionId));
            } catch (RuntimeException ex) {
                log.warn("Correction notification not written for lab result {}: {}", correctionId,
                    ex.getClass().getSimpleName());
            }
        });
    }

    static final String URGENT_RELEASED_MESSAGE_KEY = "lab.result.urgentReleased.notification";

    /**
     * QA r127 A-05: a released result of an order marked URGENT or STAT reached its prescriber as an in-basket
     * item only, while a signed imaging report rang the bell. The clinician who asked for it urgently is told
     * in-app that it is out: the test and the patient, never the value. Nothing for a routine order (one bell
     * per result would be noise), nothing when the result paged as critical or is a correction (each has its
     * own notice), and nothing when the prescriber released it themselves. No SMS, no e-mail. Call it inside
     * the release transaction: the names are read here, the notice is written after the commit.
     */
    public void prescriberUrgentResultReleased(LabResult result, UUID actorUserId) {
        LabOrder order = result == null ? null : result.getLabOrder();
        if (order == null || !result.isReleased() || !isUrgent(order.getPriority())) {
            return;
        }
        User clinician = currentPrescriber(order);
        if (clinician == null || clinician.getUsername() == null || clinician.getUsername().isBlank()
                || (actorUserId != null && actorUserId.equals(clinician.getId()))) {
            return;
        }
        UUID resultId = result.getId();
        String username = clinician.getUsername();
        Object[] args = {testNameOf(order), patientNameOf(order)};
        TransactionCallbacks.afterCommit(() -> {
            try {
                ownTransaction().executeWithoutResult(status ->
                    notificationService.createNotification(URGENT_RELEASED_MESSAGE_KEY, args, username,
                        NOTIFICATION_TYPE, resultId));
            } catch (RuntimeException ex) {
                log.warn("Urgent-result notification not written for lab result {}: {}", resultId,
                    ex.getClass().getSimpleName());
            }
        });
    }

    /** URGENT or STAT, however the order's free-text priority column spells it. */
    static boolean isUrgent(String priority) {
        String value = priority == null ? "" : priority.trim().toUpperCase(java.util.Locale.ROOT);
        return value.equals("URGENT") || value.equals("STAT");
    }

    static final String ORDER_VOIDED_MESSAGE_KEY = "lab.order.voided.notification";
    static final String ORDER_CANCELLED_MESSAGE_KEY = "lab.order.cancelled.notification";
    /** A voided order that had no result: nothing the clinician could have read is withdrawn. */
    static final String ORDER_VOIDED_NO_RESULT_MESSAGE_KEY = "lab.order.voidedNoResult.notification";

    /**
     * QA D4149 (r81): an order was declared entered in error (its results leave every list) or was
     * cancelled, and its prescriber learned it only by not finding it. Tell the ordering clinician, with
     * the reason kept on the order; nothing when they did it themselves. Call it inside the transaction
     * that withdrew the order: the names are read here, the notice is written after the commit.
     */
    public void prescriberOrderWithdrawn(LabOrder order, boolean voided, UUID actorUserId) {
        prescriberOrderWithdrawn(order, voided, voided, actorUserId);
    }

    /**
     * {@link #prescriberOrderWithdrawn(LabOrder, boolean, UUID)}, saying whether the voided order had a result:
     * a void of an order with none speaks of the order, never of « this result ».
     */
    public void prescriberOrderWithdrawn(LabOrder order, boolean voided, boolean hadResult, UUID actorUserId) {
        User clinician = currentPrescriber(order);
        if (clinician == null || clinician.getUsername() == null || clinician.getUsername().isBlank()
                || (actorUserId != null && actorUserId.equals(clinician.getId()))) {
            return;
        }
        UUID orderId = order.getId();
        String username = clinician.getUsername();
        String messageKey = !voided ? ORDER_CANCELLED_MESSAGE_KEY
            : hadResult ? ORDER_VOIDED_MESSAGE_KEY : ORDER_VOIDED_NO_RESULT_MESSAGE_KEY;
        Object[] args = {testNameOf(order), patientNameOf(order), order.getCancellationReason()};
        TransactionCallbacks.afterCommit(() -> {
            try {
                ownTransaction().executeWithoutResult(status ->
                    notificationService.createNotification(messageKey, args, username, NOTIFICATION_TYPE));
            } catch (RuntimeException ex) {
                log.warn("Withdrawal notification not written for lab order {}: {}", orderId,
                    ex.getClass().getSimpleName());
            }
        });
    }

    static final String REFLEX_ADDED_MESSAGE_KEY = "lab.order.reflexAdded.notification";

    /**
     * R116-P2-02: a reflex rule added a test on a validated result, under the ordering clinician's name, and
     * nobody told them. The clinician of the new order (the parent's) is told in-app which test was added, for
     * whom, after which order. No SMS, no e-mail. Call it inside the transaction that saved the order: the
     * names are read here, the notice is written after the commit.
     */
    public void prescriberReflexOrderAdded(LabOrder reflexOrder) {
        User clinician = currentPrescriber(reflexOrder);
        if (clinician == null || clinician.getUsername() == null || clinician.getUsername().isBlank()) {
            return;
        }
        UUID orderId = reflexOrder.getId();
        String username = clinician.getUsername();
        Object[] args = {testNameOf(reflexOrder), patientNameOf(reflexOrder), parentOrderCodeOf(reflexOrder)};
        TransactionCallbacks.afterCommit(() -> {
            try {
                ownTransaction().executeWithoutResult(status ->
                    notificationService.createNotification(REFLEX_ADDED_MESSAGE_KEY, args, username, NOTIFICATION_TYPE));
            } catch (RuntimeException ex) {
                log.warn("Reflex-order notification not written for lab order {}: {}", orderId,
                    ex.getClass().getSimpleName());
            }
        });
    }

    /** The parent order's number (LAB-000037), never its id; a dash for an order numbered before V205. */
    public static String parentOrderCodeOf(LabOrder reflexOrder) {
        String number = reflexOrder == null ? null : reflexOrder.getReflexParentOrderNumber();
        return number == null || number.isBlank() ? "—" : number;
    }

    /** The value as the clinician reads it: the staff language's number format, then the unit. */
    public static String valueOf(LabResult result) {
        // QA D1095: the definition's unit when none was typed.
        return CriticalValueNotificationService.withUnit(
            CriticalValueNotificationService.localizedValue(result.getResultValue(), NotificationLocales.STAFF), result);
    }

    private void deliverToPatient(UUID orderId, UUID resultId, UUID userId, String username, Object testName,
                                  String messageKey) {
        try {
            ownTransaction().executeWithoutResult(status -> {
                // QA D1912 review: the notice is written after the release
                // commits, so a void could withdraw the notices first and this
                // one would then announce a voided result. The delivery takes
                // the order row's lock, the one the void takes: a void that
                // committed first is seen here and nothing is written; a void
                // that comes after waits for this insert, then withdraws it.
                if (!orderStillStands(orderId) || !inAppEnabled(userId)) {
                    return;
                }
                notificationService.createNotification(messageKey, new Object[] {testName}, username,
                    NOTIFICATION_TYPE, resultId);
            });
        } catch (RuntimeException ex) {
            log.warn("Patient notification not written for released lab result {}: {}", resultId,
                ex.getClass().getSimpleName());
        }
    }

    /** The order exists and is not voided, read under the void's row lock. */
    private boolean orderStillStands(UUID orderId) {
        return orderId != null && labOrderRepository.findWithLockById(orderId)
            .map(o -> o.getStatus() != com.example.hms.enums.LabOrderStatus.ENTERED_IN_ERROR)
            .orElse(false);
    }

    /** Explicit disabled row turns the channel off; no row means enabled (AppointmentReminderService). */
    private boolean inAppEnabled(UUID userId) {
        List<NotificationPreference> preferences =
            preferenceRepository.findByUser_IdAndNotificationType(userId, NotificationType.LAB_RESULT);
        return preferences.stream()
            .filter(preference -> preference.getChannel() == NotificationChannel.IN_APP)
            .map(NotificationPreference::isEnabled)
            .findFirst()
            .orElse(true);
    }

    private TransactionTemplate ownTransaction() {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return template;
    }

    /** QA D665: keyed so the reader's language is used; QA D648: a deleted definition names a deleted test. */
    static Object testNameOf(LabOrder order) {
        if (order == null) {
            return NotificationLocalizer.key("lab.test.fallback");
        }
        if (order.getLabTestDefinition() != null && order.getLabTestDefinition().getName() != null) {
            return order.getLabTestDefinition().getName();
        }
        return NotificationLocalizer.key(com.example.hms.mapper.LabOrderMapper.DELETED_TEST_LABEL);
    }

    private static Object patientNameOf(LabOrder order) {
        return order != null && order.getPatient() != null
            ? order.getPatient().getFullName()
            : NotificationLocalizer.key("patient.fallback.generic");
    }

    /** The order's prescriber, while their record, account and role are switched on; nobody otherwise. */
    private static User currentPrescriber(LabOrder order) {
        com.example.hms.model.Staff prescriber = order != null ? order.getOrderingStaff() : null;
        return order != null && com.example.hms.service.support.ActivePractitionerGuard.stillAt(prescriber, order.getHospital())
            ? prescriber.getUser() : null;
    }
}

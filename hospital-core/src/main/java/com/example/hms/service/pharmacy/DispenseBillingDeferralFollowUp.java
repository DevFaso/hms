package com.example.hms.service.pharmacy;

import com.example.hms.config.SecurityConstants;
import com.example.hms.enums.DispenseBillingDeferralKind;
import com.example.hms.enums.InBasketItemType;
import com.example.hms.enums.InBasketPriority;
import com.example.hms.model.pharmacy.DispenseBillingDeferral;
import com.example.hms.payload.dto.clinical.CreateInBasketItemRequest;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.service.InBasketService;
import com.example.hms.service.i18n.NotificationLocales;
import com.example.hms.utility.MessageUtil;
import com.example.hms.utility.TransactionCallbacks;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Policy rule 6 (provisional, V345). Billing staff review urgency overrides in the in-basket.
 * Approval requests go to the hospital's accountants and administrators by notification
 * because accountants cannot read the in-basket.
 * The deferrals page remains available even if delivery after commit fails.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class DispenseBillingDeferralFollowUp {

    /** The in-basket reference type of the task; its reference id is the deferral's id. */
    public static final String REFERENCE_TYPE = "DISPENSE_BILLING_DEFERRAL";

    /** Who reads the task: the hospital's billing staff. */
    static final Set<String> BILLING_ROLE_CODES = Set.of(SecurityConstants.ROLE_BILLING_SPECIALIST);

    static final String REVIEW_TITLE_KEY = "pharmacy.deferral.followUp.reviewTitle";
    static final String REVIEW_BODY_KEY = "pharmacy.deferral.followUp.reviewBody";
    static final String APPROVAL_BODY_KEY = "pharmacy.deferral.followUp.approvalBody";

    /** Who decides cover and credit requests: the hospital's accountants and hospital admins. */
    static final Set<String> APPROVER_ROLE_CODES =
        Set.of(SecurityConstants.ROLE_ACCOUNTANT, SecurityConstants.ROLE_HOSPITAL_ADMIN);
    static final String CREDIT_REQUESTED_KEY = "pharmacy.deferral.followUp.creditRequested";
    static final String NOTIFICATION_TYPE = "PHARMACY_BILLING_DEFERRAL";

    /**
     * QA D3301 (r70), the class: a task or a bell about a hand-over is read by billing and finance, who are neither
     * the prescriber nor the dispensing pharmacy, so it never names the medicine (an antiretroviral named next to
     * the patient says the diagnosis). The texts say « a medicine »; the deferrals page, which they open to decide,
     * lists the fill. The first argument stays in place, empty, for the rows already stored with the old texts.
     */
    static final String WITHOUT_THE_MEDICINE = "";

    private final InBasketService inBasketService;
    private final UserRoleHospitalAssignmentRepository assignmentRepository;
    private final com.example.hms.service.NotificationService notificationService;
    private final org.springframework.transaction.PlatformTransactionManager transactionManager;

    /**
     * An urgency override was made: billing staff review it.
     *
     * @param medicationName what was handed over; QA D3301: never written in the task (its readers are billing)
     */
    public void reviewNeeded(DispenseBillingDeferral deferral, String patientName, String medicationName) {
        fileReview(deferral, patientName);
    }

    /**
     * A request for cover or credit needs an independent decision.
     *
     * @param medicationName what is to be handed over; QA D3301: never written in the task or the bell
     */
    public void approvalNeeded(DispenseBillingDeferral deferral, String patientName, String medicationName) {
        if (deferral.getKind() == DispenseBillingDeferralKind.THIRD_PARTY_COVER) {
            notifyApprovers(deferral, patientName, APPROVAL_BODY_KEY);
        } else if (deferral.getKind() == DispenseBillingDeferralKind.OUTPATIENT_CREDIT) {
            notifyApprovers(deferral, patientName, CREDIT_REQUESTED_KEY);
        }
    }

    /**
     * Notify approvers at the hospital after commit, excluding the requester.
     *
     * <p>QA D2927 (r66): each notification is written in a transaction of its OWN (REQUIRES_NEW). After the
     * commit the request's transaction is over but still bound to the thread: a plain save joined it and was never
     * flushed, so five requests wrote no row and logged no warning. The notification names the deferral, so it is
     * marked read when the request is decided or withdrawn ({@link #close}).
     */
    private void notifyApprovers(DispenseBillingDeferral deferral, String patientName, String messageKey) {
        UUID deferralId = deferral.getId();
        UUID hospitalId = deferral.getHospitalId();
        UUID actorId = deferral.getRequestedBy();
        if (deferralId == null || hospitalId == null) {
            return;
        }
        Object[] args = {WITHOUT_THE_MEDICINE, java.util.Objects.toString(patientName, "")};
        TransactionCallbacks.afterCommit(() -> {
            try {
                assignmentRepository.findLiveUsersAtHospitalWithRoleCodes(hospitalId, APPROVER_ROLE_CODES)
                    .stream()
                    .filter(user -> !java.util.Objects.equals(user.getId(), actorId))
                    .map(com.example.hms.model.User::getUsername)
                    .filter(username -> username != null && !username.isBlank())
                    .distinct()
                    .forEach(username -> notifyInOwnTransaction(username, messageKey, args, deferralId));
            } catch (RuntimeException ex) {
                log.warn("Approvers not notified of deferral {}: {}", deferralId, ex.getMessage());
            }
        });
    }

    /** One approver's notification, committed on its own: a failure for one never loses the others'. */
    private void notifyInOwnTransaction(String username, String messageKey, Object[] args, UUID deferralId) {
        try {
            org.springframework.transaction.support.TransactionTemplate own =
                new org.springframework.transaction.support.TransactionTemplate(transactionManager);
            own.setPropagationBehavior(
                org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            own.executeWithoutResult(status -> notificationService.createNotification(messageKey, args,
                username, NOTIFICATION_TYPE, deferralId));
        } catch (RuntimeException ex) {
            log.warn("An approver was not notified of deferral {}: {}", deferralId,
                ex.getClass().getSimpleName());
        }
    }

    /** The override was reviewed, or the request decided or withdrawn: nothing is left to do. */
    public void close(DispenseBillingDeferral deferral) {
        if (deferral != null && deferral.getId() != null) {
            inBasketService.removeAllItemsForReference(deferral.getId(), REFERENCE_TYPE);
            // QA D2927 (r66): the notification of a request is answered with it.
            notificationService.markReadForSubject(deferral.getId(), Set.of(NOTIFICATION_TYPE));
        }
    }

    private void fileReview(DispenseBillingDeferral deferral, String patientName) {
        UUID deferralId = deferral.getId();
        UUID hospitalId = deferral.getHospitalId();
        UUID patientId = deferral.getPatientId();
        UUID actorId = deferral.getRequestedBy();
        if (deferralId == null || hospitalId == null) {
            return;
        }
        Object[] bodyArgs = {WITHOUT_THE_MEDICINE, java.util.Objects.toString(patientName, "")};
        TransactionCallbacks.afterCommit(() -> {
            try {
                List<com.example.hms.model.User> recipients = recipients(hospitalId, actorId);
                for (com.example.hms.model.User user : recipients) {
                    CreateInBasketItemRequest item = reviewTask(deferralId, hospitalId, bodyArgs);
                    item.setRecipientUserId(user.getId());
                    item.setPatientId(patientId);
                    item.setPatientName(patientName);
                    inBasketService.createItemInNewTransaction(item);
                }
                if (recipients.isEmpty()) {
                    log.warn("Deferral {} at hospital {} has no billing staff to file a task for; it stays listed on "
                        + "the deferrals page", deferralId, hospitalId);
                }
            } catch (RuntimeException ex) {
                log.warn("Follow-up task not filed for deferral {}: {}", deferralId, ex.getMessage());
            }
        });
    }

    /**
     * The billing staff of the hospital the task is for. Never the same person: whoever asked or overrode does not
     * get their own task.
     */
    private List<com.example.hms.model.User> recipients(UUID hospitalId, UUID actorId) {
        return assignmentRepository.findLiveUsersAtHospitalWithRoleCodes(hospitalId, BILLING_ROLE_CODES).stream()
            .filter(user -> !java.util.Objects.equals(user.getId(), actorId))
            .toList();
    }

    /** One task about a deferral: keyed, so each reader gets it in their language. */
    private static CreateInBasketItemRequest reviewTask(UUID deferralId, UUID hospitalId, Object[] bodyArgs) {
        CreateInBasketItemRequest item = new CreateInBasketItemRequest();
        item.setHospitalId(hospitalId);
        item.setItemType(InBasketItemType.TASK);
        item.setPriority(InBasketPriority.NORMAL);
        item.setReferenceId(deferralId);
        item.setReferenceType(REFERENCE_TYPE);
        item.setTitleKey(REVIEW_TITLE_KEY);
        item.setTitle(MessageUtil.resolve(NotificationLocales.STAFF, REVIEW_TITLE_KEY));
        item.setBodyKey(REVIEW_BODY_KEY);
        item.setBodyArgs(bodyArgs);
        item.setBody(MessageUtil.resolve(NotificationLocales.STAFF, REVIEW_BODY_KEY, bodyArgs));
        return item;
    }
}

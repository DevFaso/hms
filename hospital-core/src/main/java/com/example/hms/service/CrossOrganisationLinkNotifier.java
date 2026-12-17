package com.example.hms.service;

import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.User;
import com.example.hms.utility.TransactionCallbacks;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.UUID;

/**
 * A hospital of another organisation registered the patient: the patient is told in their portal inbox, which
 * hospital it was and what they can do about it. No SMS: a text would go to a number the patient may not have
 * confirmed, and the portal is where the access history and the sharing switch are.
 *
 * <p>Best effort, as {@link BreakGlassPatientNotifier}: the message is composed in the link's transaction (the
 * account is read there, never after), saved only after that transaction commits and in its own, so a failed
 * notification can neither undo the link nor leave a message about a link that rolled back.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CrossOrganisationLinkNotifier {

    static final String MESSAGE_KEY = "registration.patient.linkedByOtherOrganisation";
    static final String NOTIFICATION_TYPE = "RECORD_LINKED_BY_OTHER_ORGANISATION";

    private final NotificationService notificationService;
    private final PlatformTransactionManager transactionManager;

    /** @return true when a portal notification was scheduled (the patient has a portal account) */
    public boolean notifyLinked(Patient patient, Hospital hospital) {
        if (patient == null || patient.getId() == null) {
            return false;
        }
        User portalUser = patient.getUser();
        if (portalUser == null || portalUser.getUsername() == null) {
            return false;
        }
        String hospitalName = hospital != null && hospital.getName() != null ? hospital.getName() : "";
        Object[] args = {hospitalName};
        String username = portalUser.getUsername();
        UUID patientId = patient.getId();
        TransactionCallbacks.afterCommit(() -> send(args, username, patientId));
        return true;
    }

    private void send(Object[] args, String username, UUID patientId) {
        try {
            TransactionTemplate tx = new TransactionTemplate(transactionManager);
            tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            tx.executeWithoutResult(status ->
                notificationService.createNotification(MESSAGE_KEY, args, username, NOTIFICATION_TYPE));
        } catch (RuntimeException ex) {
            log.warn("Cross-organisation link notification failed for patient {}: {}", patientId,
                ex.getClass().getSimpleName());
        }
    }
}

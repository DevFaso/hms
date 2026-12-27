package com.example.hms.service.lab;

import com.example.hms.model.LabOrder;
import com.example.hms.repository.StaffRepository;
import com.example.hms.service.NotificationService;
import com.example.hms.utility.TransactionCallbacks;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Tells the performing laboratory that an order was sent to it (audit gap B1).
 *
 * <p>An order routed to another hospital's laboratory is invisible until
 * someone there opens the worklist. This mirrors
 * {@code CriticalValueNotificationService}: the recipients are the active lab
 * users at that hospital, the channel is the in-app notification (no e-mail,
 * no SMS), and nothing here can fail the order.
 *
 * <p>Two transaction rules earn that last clause, and both were learned the
 * hard way. <strong>Nothing transactional runs in the caller's
 * transaction</strong>: a repository call participates in it, so a failure
 * there marks it rollback-only before the {@code catch} here swallows the
 * exception, and {@code createLabOrder} then returns a DTO and dies at commit
 * with {@code UnexpectedRollbackException} — a notification lookup failing
 * the order it was meant to announce. Only plain values are read from the
 * entity while the session is open; resolving the recipients waits.
 * <strong>And the after-commit callback is not a transaction</strong>: it
 * runs with the committed transaction's resources still bound, so data access
 * there silently joins one that will never flush again (the item-45 lesson).
 * Everything it does — the recipient lookup and each notification row — is
 * therefore wrapped in its own {@code REQUIRES_NEW} transaction.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LabOrderRoutingNotifier {

    /** Who works the incoming worklist at a laboratory. */
    static final List<String> LAB_ROLES = List.of("ROLE_LAB_SCIENTIST", "ROLE_LAB_TECHNICIAN", "ROLE_LAB_MANAGER");
    static final String NOTIFICATION_TYPE = "LAB_ORDER_RECEIVED";
    static final String MESSAGE_KEY = "lab.order.external.received";

    private final StaffRepository staffRepository;
    private final NotificationService notificationService;
    private final PlatformTransactionManager transactionManager;

    /**
     * Schedule the notification for an order that names a performing hospital.
     * Call it inside the transaction that saved the order: the hospital and
     * test names are LAZY and are read here, as plain strings, while the
     * session is open. Nothing else about this method touches the database.
     */
    public void notifyPerformingLab(LabOrder order) {
        if (order == null || !order.isPerformedExternally()) {
            return;
        }
        UUID orderId = order.getId();
        Routing routing;
        try {
            routing = new Routing(
                orderId,
                order.getPerformingHospital().getId(),
                order.getHospital() != null ? order.getHospital().getName() : null,
                order.getLabTestDefinition() != null ? order.getLabTestDefinition().getName() : null);
        } catch (RuntimeException ex) {
            log.warn("Could not read the routing of lab order {} for its performing-lab notification: {}",
                orderId, ex.getMessage());
            return;
        }
        log.info("Lab order {} routed to hospital {}: notifying its lab users after commit",
            orderId, routing.performingHospitalId());
        TransactionCallbacks.afterCommit(() -> deliver(routing));
    }

    public void notifyReturnedResult(UUID laboratoryId, UUID authorId) {
        if (laboratoryId == null || authorId == null) {
            return;
        }
        TransactionCallbacks.afterCommit(() -> {
            try {
                TransactionTemplate transaction = new TransactionTemplate(transactionManager);
                transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
                transaction.executeWithoutResult(status -> staffRepository.findActiveResultAuthor(laboratoryId, authorId)
                    .ifPresent(username -> notificationService.createNotification(
                        "lab.result.returnedToAuthor", new Object[0], username, "LAB_CORRECTION_REQUESTED")));
            } catch (RuntimeException ex) {
                log.warn("Lab correction notification could not be written: {}", ex.getClass().getSimpleName());
            }
        });
    }

    static final String REFLEX_NO_LONGER_INDICATED_KEY = "lab.order.reflexNoLongerIndicated.notification";
    /** R116 RT2-L4: its own type; it reused LAB_ORDER_RECEIVED, which says an order arrived. */
    static final String REFLEX_NO_LONGER_INDICATED_TYPE = "LAB_REFLEX_NO_LONGER_INDICATED";
    static final String REFLEX_ADDED_KEY = "lab.order.reflexAdded.labNotification";
    static final String REFLEX_ADDED_TYPE = "LAB_REFLEX_ORDER_ADDED";
    /**
     * R116 RT2-L4: who is told about the laboratory's own work on a reflex order: the lab users of
     * {@link #LAB_ROLES} and the laboratory director (the biologist who answers for the rule), as the
     * critical-result notices reach them ({@link CriticalResultRecipients#BIOLOGIST_ROLE}).
     */
    static final List<String> LAB_WORK_ROLES = List.of(
        "ROLE_LAB_SCIENTIST", "ROLE_LAB_TECHNICIAN", "ROLE_LAB_MANAGER", CriticalResultRecipients.BIOLOGIST_ROLE);

    /**
     * R116-P2-02: a reflex order's rule is no longer met by the validated parent result, but a specimen was
     * already collected for it, so it is not cancelled automatically. The laboratory that performs it is told
     * (its lab users and its director, in-app), naming the order and its parent by number, to decide whether
     * to run it.
     */
    public void notifyReflexNoLongerIndicated(LabOrder reflexOrder) {
        notifyLabWork(reflexOrder, false);
    }

    /**
     * R116 RT2-L4: a reflex rule added a test on a validated result; the laboratory found it only on its
     * worklist. The laboratory of the hospital that performs it (its lab users and its director) is told
     * in-app which test was added, as which order, after which order. An order sent to another hospital's
     * laboratory is announced there by {@link #notifyPerformingLab} already; it is not told twice.
     * Call it inside the transaction that saved the order: the names are read here.
     */
    public void notifyReflexOrderAdded(LabOrder reflexOrder) {
        if (reflexOrder == null || reflexOrder.isPerformedExternally()) {
            return;
        }
        notifyLabWork(reflexOrder, true);
    }

    /**
     * A notice about the reflex order {@code order} to the lab users and director of its laboratory: that it
     * was {@code added}, or that it is no longer indicated.
     */
    private void notifyLabWork(LabOrder order, boolean added) {
        if (order == null) {
            return;
        }
        UUID orderId = order.getId();
        UUID laboratoryId = order.resolvePerformingHospitalId();
        if (laboratoryId == null) {
            return;
        }
        Object[] args = {
            LabResultReleaseNotifier.testNameOf(order),
            com.example.hms.mapper.LabOrderMapper.orderCodeOf(order),
            LabResultReleaseNotifier.parentOrderCodeOf(order)};
        TransactionCallbacks.afterCommit(() -> {
            TransactionTemplate ownTransaction = new TransactionTemplate(transactionManager);
            ownTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            Set<String> recipients;
            try {
                recipients = ownTransaction.execute(status -> resolveRecipients(laboratoryId, LAB_WORK_ROLES));
            } catch (RuntimeException ex) {
                log.warn("Could not resolve the lab users of hospital {} for reflex order {}: {}",
                    laboratoryId, orderId, ex.getClass().getSimpleName());
                return;
            }
            for (String username : recipients == null ? Set.<String>of() : recipients) {
                try {
                    ownTransaction.executeWithoutResult(status -> {
                        if (added) {
                            notificationService.createNotification(REFLEX_ADDED_KEY, args, username, REFLEX_ADDED_TYPE);
                        } else {
                            notificationService.createNotification(REFLEX_NO_LONGER_INDICATED_KEY, args, username,
                                REFLEX_NO_LONGER_INDICATED_TYPE);
                        }
                    });
                } catch (RuntimeException ex) {
                    log.warn("Reflex-order lab notification for lab order {} failed for one recipient: {}",
                        orderId, ex.getClass().getSimpleName());
                }
            }
        });
    }

    /** What the notification needs, as plain values detached from the session. */
    private record Routing(UUID orderId, UUID performingHospitalId, String orderingHospitalName, String testName) { }

    private void deliver(Routing routing) {
        TransactionTemplate ownTransaction = new TransactionTemplate(transactionManager);
        ownTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

        Set<String> recipients;
        try {
            recipients = ownTransaction.execute(status -> resolveRecipients(routing.performingHospitalId(), LAB_ROLES));
        } catch (RuntimeException ex) {
            log.warn("Could not resolve the lab users of hospital {} for lab order {}: {}",
                routing.performingHospitalId(), routing.orderId(), ex.getMessage());
            return;
        }
        if (recipients == null || recipients.isEmpty()) {
            log.info("Lab order {} routed to hospital {} which has no active lab user to notify",
                routing.orderId(), routing.performingHospitalId());
            return;
        }

        // Rendered in each reader's language when read (QA D665).
        Object[] args = {routing.orderingHospitalName(), routing.testName()};
        for (String username : recipients) {
            try {
                ownTransaction.executeWithoutResult(status ->
                    notificationService.createNotification(MESSAGE_KEY, args, username, NOTIFICATION_TYPE));
            } catch (RuntimeException ex) {
                log.warn("Performing-lab notification for lab order {} failed for one recipient: {}",
                    routing.orderId(), ex.getMessage());
            }
        }
    }

    private Set<String> resolveRecipients(UUID performingHospitalId, List<String> roles) {
        Set<String> recipients = new LinkedHashSet<>();
        for (String role : roles) {
            recipients.addAll(staffRepository.findActiveUsernamesByHospitalAndRole(performingHospitalId, role));
        }
        return recipients;
    }
}

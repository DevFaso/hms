package com.example.hms.service.notification;

import com.example.hms.config.SecurityConstants;
import com.example.hms.enums.ImagingOrderPriority;
import com.example.hms.enums.ImagingOrderStatus;
import com.example.hms.model.ImagingOrder;
import com.example.hms.model.LabOrder;
import com.example.hms.repository.StaffRepository;
import com.example.hms.service.NotificationService;
import com.example.hms.service.i18n.NotificationLocalizer;
import com.example.hms.utility.TransactionCallbacks;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * QA R125-D-01: an urgent or STAT laboratory order, or an urgent or STAT imaging order, was signalled to nobody.
 * The order sat on the worklist with its priority and the people who do the work learnt of it only by opening
 * the list.
 *
 * <p>The people who work the order at the hospital that performs it are told in the application (the bell; no
 * e-mail, no SMS), once, when the order becomes urgent work: placed urgent, raised to urgent, or a request that
 * waited for a physician comes into force. The recipients are read by role at that hospital at the moment of
 * the notice ({@code StaffRepository.findActiveUsernamesByHospitalAndRole}: an active staff record there whose
 * role there is current), so nobody whose role ended or moved is told, and nobody of another hospital. The
 * text names the test or the study and the order's number; never the patient.
 *
 * <p>The transaction rules are {@code LabOrderRoutingNotifier}'s: plain values are read inside the caller's
 * transaction, the recipients and each bell row are written after it commits, each in a transaction of its own,
 * and a failure is logged with ids only and never undoes the order.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class UrgentOrderNotices {

    public static final String LAB_TYPE = "LAB_ORDER_URGENT";
    public static final String IMAGING_TYPE = "IMAGING_ORDER_URGENT";

    static final String LAB_REFLEX_KEY = "lab.order.urgent.reflex.notification";
    static final String LAB_EXTERNAL_REFLEX_KEY = "lab.order.urgent.external.reflex.notification";
    static final String LAB_KEY = "lab.order.urgent.notification";
    /** An order another hospital sent: the one notice says where it came from too. */
    static final String LAB_EXTERNAL_KEY = "lab.order.urgent.external.notification";
    static final String IMAGING_KEY = "imaging.order.urgent.notification";
    static final String URGENT_LABEL_KEY = "order.priority.urgent";
    static final String STAT_LABEL_KEY = "order.priority.stat";

    /** Who works the laboratory's list, and the director who answers for it. */
    static final List<String> LAB_ROLES = List.of("ROLE_LAB_SCIENTIST", "ROLE_LAB_TECHNICIAN", "ROLE_LAB_MANAGER",
        "ROLE_LAB_DIRECTOR");
    /** Who performs and reads imaging studies. */
    static final List<String> IMAGING_ROLES = List.of(SecurityConstants.ROLE_IMAGING_TECHNICIAN,
        SecurityConstants.ROLE_RADIOLOGIST);

    /** An imaging order that is in force and whose exam has not begun. */
    private static final Set<ImagingOrderStatus> IMAGING_WAITING = Set.of(ImagingOrderStatus.ORDERED,
        ImagingOrderStatus.PENDING_AUTHORIZATION, ImagingOrderStatus.SCHEDULED);

    private final StaffRepository staffRepository;
    private final NotificationService notificationService;
    private final PlatformTransactionManager transactionManager;

    /** What an imaging order was before a write: nothing ({@link #NEW}) for one being placed. */
    public record ImagingBefore(ImagingOrderStatus status, ImagingOrderPriority priority, boolean awaitedPhysician) {

        public static final ImagingBefore NEW = new ImagingBefore(null, null, false);

        /**
         * @param awaitsPhysician {@code ImagingOrderAuthorisation.awaitsPhysician(order)} before the write: the
         *                        one answer to « does this request wait for a physician », which also knows a
         *                        nurse's or a midwife's unsigned request that carries no explicit flag
         */
        public static ImagingBefore of(ImagingOrder order, boolean awaitsPhysician) {
            return new ImagingBefore(order.getStatus(), order.getPriority(), awaitsPhysician);
        }
    }

    /**
     * A laboratory order was placed, or edited. Call it inside the transaction that saved it.
     *
     * @param priorityBefore the priority the order had before this write; {@code null} for a new order
     * @return true when the laboratory is told by this notice (an order sent to another hospital's laboratory is
     *         then not announced a second time by the plain routing notice)
     */
    public boolean labOrderSaved(LabOrder order, String priorityBefore) {
        // Told when it becomes urgent, and again when an urgent order is raised to STAT (review of #1926).
        if (order == null || urgency(order.getPriority()) <= urgency(priorityBefore)) {
            return false;
        }
        UUID orderId = order.getId();
        UUID laboratoryId;
        Object[] args;
        String key;
        try {
            laboratoryId = order.resolvePerformingHospitalId();
            boolean external = order.isPerformedExternally();
            Object test = order.getLabTestDefinition() != null && order.getLabTestDefinition().getName() != null
                ? order.getLabTestDefinition().getName()
                : NotificationLocalizer.key(com.example.hms.mapper.LabOrderMapper.DELETED_TEST_LABEL);
            String code = com.example.hms.mapper.LabOrderMapper.orderCodeOf(order);
            Object label = priorityLabel(order.getPriority());
            String parent = order.getReflexParentOrderNumber();
            boolean reflex = parent != null && !parent.isBlank();
            if (external) {
                String origin = order.getHospital() != null ? order.getHospital().getName() : "";
                key = reflex ? LAB_EXTERNAL_REFLEX_KEY : LAB_EXTERNAL_KEY;
                args = reflex ? new Object[] {test, code, label, origin, parent} : new Object[] {test, code, label, origin};
            } else {
                key = reflex ? LAB_REFLEX_KEY : LAB_KEY;
                args = reflex ? new Object[] {test, code, label, parent} : new Object[] {test, code, label};
            }
        } catch (RuntimeException ex) {
            log.warn("Urgent notice not composed for lab order {}: {}", orderId, ex.getClass().getSimpleName());
            return false;
        }
        if (laboratoryId == null) {
            return false;
        }
        TransactionCallbacks.afterCommit(() -> deliver(laboratoryId, true, key, args, orderId));
        return true;
    }

    /**
     * An imaging order was placed, authorised, edited or moved. Call it inside the transaction that saved it.
     * The imaging team is told when the order is urgent work now and was not before this write.
     */
    public void imagingOrderSaved(ImagingOrder order, boolean awaitsPhysician, ImagingBefore before) {
        if (order == null || before == null || !isUrgentWork(order.getStatus(), order.getPriority(),
                awaitsPhysician)) {
            return;
        }
        // Already urgent work before this write: told again only when it is raised (URGENT to STAT).
        if (isUrgentWork(before.status(), before.priority(), before.awaitedPhysician())
                && urgency(name(order.getPriority())) <= urgency(name(before.priority()))) {
            return;
        }
        UUID orderId = order.getId();
        UUID hospitalId = order.getHospital() != null ? order.getHospital().getId() : null;
        if (hospitalId == null) {
            return;
        }
        Object study = order.getStudyType() != null && !order.getStudyType().isBlank()
            ? order.getStudyType()
            : NotificationLocalizer.key("imaging.critical.studyFallback");
        Object[] args = {study, priorityLabel(order.getPriority().name())};
        TransactionCallbacks.afterCommit(() -> deliver(hospitalId, false, IMAGING_KEY, args, orderId));
    }

    /** Urgent or STAT, in force (a physician stands behind it), and the exam has not begun. */
    static boolean isUrgentWork(ImagingOrderStatus status, ImagingOrderPriority priority, boolean awaitsPhysician) {
        return status != null && IMAGING_WAITING.contains(status) && !awaitsPhysician
            && (priority == ImagingOrderPriority.URGENT || priority == ImagingOrderPriority.STAT);
    }

    /** 0 for a routine (or unknown) priority, 1 for URGENT, 2 for STAT. */
    static int urgency(String priority) {
        if (priority == null) {
            return 0;
        }
        String normalized = priority.trim().toUpperCase(Locale.ROOT);
        if ("STAT".equals(normalized)) {
            return 2;
        }
        return "URGENT".equals(normalized) ? 1 : 0;
    }

    private static String name(ImagingOrderPriority priority) {
        return priority == null ? null : priority.name();
    }

    /** The priority as each reader's language says it. */
    private static Object priorityLabel(String priority) {
        return NotificationLocalizer.key("STAT".equals(priority.trim().toUpperCase(Locale.ROOT))
            ? STAT_LABEL_KEY : URGENT_LABEL_KEY);
    }

    public void ultrasoundSaved(com.example.hms.model.UltrasoundOrder order, String previous) {
        if (order == null || order.getHospital() == null || urgency(order.getPriority()) <= urgency(previous)) return;
        UUID hospital = order.getHospital().getId();
        UUID id = order.getId();
        Object[] args = {priorityLabel(order.getPriority())};
        if (hospital != null) TransactionCallbacks.afterCommit(() -> deliver(hospital,
            List.of("ROLE_DOCTOR", "ROLE_MIDWIFE"), "ANNOUNCEMENT", "order.ultrasound.priority", args, id));
    }

    public void procedureSaved(com.example.hms.model.ProcedureOrder order) {
        if (order == null || order.getHospital() == null || order.getUrgency() == null) return;
        String key = switch (order.getUrgency()) {
            case URGENT -> "order.procedure.urgent";
            case EMERGENT -> "order.procedure.emergent";
            default -> null;
        };
        UUID hospital = order.getHospital().getId();
        UUID id = order.getId();
        if (key != null && hospital != null) TransactionCallbacks.afterCommit(() -> deliver(hospital,
            List.of("ROLE_DOCTOR", "ROLE_NURSE"), "ANNOUNCEMENT", key, new Object[0], id));
    }

    /** {@code laboratory}: a laboratory order, told to the laboratory; else an imaging order, to the imaging team. */
    private void deliver(UUID hospitalId, boolean laboratory, String key, Object[] args, UUID orderId) {
        List<String> roles = laboratory ? LAB_ROLES : IMAGING_ROLES;
        String type = laboratory ? LAB_TYPE : IMAGING_TYPE;
        deliver(hospitalId, roles, type, key, args, orderId);
    }

    private void deliver(UUID hospitalId, List<String> roles, String type, String key, Object[] args, UUID orderId) {
        TransactionTemplate own = new TransactionTemplate(transactionManager);
        own.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        Set<String> recipients;
        try {
            recipients = own.execute(status -> {
                Set<String> found = new LinkedHashSet<>();
                for (String role : roles) {
                    found.addAll(staffRepository.findActiveUsernamesByHospitalAndRole(hospitalId, role));
                }
                return found;
            });
        } catch (RuntimeException ex) {
            log.warn("Could not read who works urgent order {} at hospital {}: {}", orderId, hospitalId,
                ex.getClass().getSimpleName());
            return;
        }
        if (recipients == null || recipients.isEmpty()) {
            log.info("Urgent order {} ({}): hospital {} has nobody in the role to tell", orderId, type, hospitalId);
            return;
        }
        for (String username : recipients) {
            try {
                // Each type is named at its own call: the guards that list the types written read them here.
                own.executeWithoutResult(status -> {
                    if ("ANNOUNCEMENT".equals(type)) {
                        notificationService.createNotification(key, args, username, "ANNOUNCEMENT", orderId);
                    } else if (LAB_TYPE.equals(type)) {
                        notificationService.createNotification(key, args, username, LAB_TYPE, orderId);
                    } else {
                        notificationService.createNotification(key, args, username, IMAGING_TYPE, orderId);
                    }
                });
            } catch (RuntimeException ex) {
                log.warn("Urgent-order notice {} for order {} failed for one recipient: {}", type, orderId,
                    ex.getClass().getSimpleName());
            }
        }
    }
}

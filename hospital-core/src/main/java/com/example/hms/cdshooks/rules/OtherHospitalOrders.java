package com.example.hms.cdshooks.rules;

import com.example.hms.model.Prescription;
import com.example.hms.persistence.JpaProxyUtils;
import com.example.hms.repository.PrescriptionRepository;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.security.tenant.ActingScopeResolver;
import com.example.hms.service.recordaccess.CrossHospitalReachRecorder;
import com.example.hms.service.recordaccess.NeverSentRule;
import com.example.hms.service.recordaccess.RecordAccessPolicy;
import com.example.hms.service.recordaccess.RestrictedVisitScope;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * QA R117-J-09: the orders the patient is on that ANOTHER hospital wrote, for the checks that ask what else the
 * patient takes. They read the prescriber's own hospital only, so a medicine dispensed the same day at another
 * hospital of the shared record was prescribed again with no word.
 *
 * <p>Exactly what the clinician may open in the medicines list, and nothing more: the readable hospitals of
 * {@link RecordAccessPolicy} (none when the patient closed the sharing), never an order that was not sent, never one
 * written in a visit the policy withholds. Nothing is read for a caller who does not act at {@code hospitalId}: a CDS
 * hook may pass the patient's first hospital, which no access rule may key on.
 *
 * <p>Only an order still running: another hospital's course that ended is not a duplicate, and must not hold a
 * signature on a critical interaction. One that states no duration counts for the duplicate check's look-back.
 */
@Service
public class OtherHospitalOrders {

    static final String REACH_DESCRIPTION = "Medicine check showed an order of another hospital";
    /** Every sent order is read, a page at a time: a long-term medicine may be older than the newest page. */
    private static final int PAGE = 200;
    private static final Sort NEWEST_FIRST = Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id"));

    private final PrescriptionRepository prescriptions;
    private final RecordAccessPolicy recordAccess;
    private final CrossHospitalReachRecorder reachRecorder;

    public OtherHospitalOrders(PrescriptionRepository prescriptions, RecordAccessPolicy recordAccess,
                               CrossHospitalReachRecorder reachRecorder) {
        this.prescriptions = prescriptions;
        this.recordAccess = recordAccess;
        this.reachRecorder = reachRecorder;
    }

    /** The running orders, newest first, each with its hospital loaded. */
    @Transactional(readOnly = true, noRollbackFor = RuntimeException.class)
    public List<Prescription> read(UUID patientId, UUID hospitalId) {
        UUID actor = actor();
        if (patientId == null || hospitalId == null || actor == null
            || !hospitalId.equals(ActingScopeResolver.pinnedHospitalIdOrNull())) {
            return List.of();
        }
        Set<UUID> others = recordAccess.readableHospitalIds(actor, patientId, hospitalId).stream()
            .filter(id -> !hospitalId.equals(id))
            .collect(Collectors.toUnmodifiableSet());
        if (others.isEmpty()) {
            return List.of();
        }
        RestrictedVisitScope restricted =
            RestrictedVisitScope.of(recordAccess.withheldVisits(actor, patientId, hospitalId));
        List<Prescription> running = new ArrayList<>();
        for (int number = 0; ; number++) {
            Pageable page = PageRequest.of(number, PAGE, NEWEST_FIRST);
            Page<Prescription> sent = restricted.isEmpty()
                ? prescriptions.findSentAcrossHospitals(patientId, others, hospitalId,
                    NeverSentRule.NEVER_SENT_PRESCRIPTION, page)
                : prescriptions.findSentAcrossHospitalsOutsideVisits(patientId, others, hospitalId,
                    NeverSentRule.NEVER_SENT_PRESCRIPTION, restricted.visitIdsForQuery(), page);
            sent.getContent().stream().filter(CdsRuleEngine::inForce).filter(OtherHospitalOrders::stillRunning)
                .forEach(running::add);
            if (!sent.hasNext()) {
                break;
            }
        }
        return running;
    }

    /** Accounts for the orders a card named, as every read across hospitals is accounted for. */
    public void recordShown(UUID patientId, UUID hospitalId, List<Prescription> shown) {
        reachRecorder.recordReach(patientId, hospitalId, actor(), null,
            CrossHospitalReachRecorder.reachOf(
                shown.stream().map(order -> JpaProxyUtils.idOf(order.getHospital())).toList(), hospitalId),
            REACH_DESCRIPTION);
    }

    /** Whether the order still runs: not yet supplied, refills left, or a course (else the look-back) not over. */
    public static boolean stillRunning(Prescription order) {
        LocalDateTime written = DrugDrugInteractionRule.lastStarted(order);
        // An order still waiting at the pharmacy has not started: its duration has not begun to run, and the
        // interaction rule keeps one of this hospital the same way (DrugDrugInteractionRule#isLongOver).
        if (written == null || (order.getRefillsRemaining() != null && order.getRefillsRemaining() > 0)
            || (order.getStatus() != null && order.getStatus().isAwaitingSupply())) {
            return true;
        }
        LocalDateTime now = LocalDateTime.now(ZoneId.systemDefault());
        LocalDate end = DrugDrugInteractionRule.courseEnd(order);
        return end != null ? !end.isBefore(now.toLocalDate())
            : !written.isBefore(now.minus(DuplicateMedicationOrderRule.LOOKBACK));
    }

    private static UUID actor() {
        return HospitalContextHolder.getContextOrEmpty().getPrincipalUserId();
    }
}

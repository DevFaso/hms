package com.example.hms.service.imaging;

import com.example.hms.exception.ClientSafeAccessDeniedException;
import com.example.hms.model.ImagingOrder;
import com.example.hms.utility.RoleValidator;
import com.example.hms.service.imaging.ImagingRoleScope.Reader;
import com.example.hms.service.recordaccess.CrossHospitalReachRecorder;
import com.example.hms.service.recordaccess.NeverSentRule;
import com.example.hms.service.recordaccess.RecordAccessPolicy;
import com.example.hms.service.recordaccess.RestrictedVisitScope;

import java.util.UUID;

/**
 * QA R116-P5-01 (class of D508): the one rule by which the care team of the acting hospital reads
 * ANOTHER hospital's imaging study. The order by id, its released report and its released key
 * images all answer by it, so the chart review that lists a study can open it, read its report and
 * load its images; before, the order read across while its report and images answered 404.
 *
 * <p>The study is readable across when:
 * <ul>
 *   <li>the caller is of the care team at the acting hospital (never an administrator or a
 *       technician there: user decision 2026-11-14, policy rule 3);</li>
 *   <li>the study was sent (another hospital's never-sent draft is its work in progress, QA D652);</li>
 *   <li>the patient's record-access policy opens the study's hospital to the acting one (opt-out,
 *       sensitive restriction and break-the-glass are its rules, E9 #59b);</li>
 *   <li>the visit the study was placed in is not withheld.</li>
 * </ul>
 * Reading across is never acting across: every write keeps the acting-hospital scope. Each read
 * across is accounted on the patient's disclosure ledger ({@link #record}).
 */
public final class ImagingSharedReach {

    private final RoleValidator roleValidator;
    private final RecordAccessPolicy recordAccessPolicy;
    private final CrossHospitalReachRecorder reachRecorder;

    public ImagingSharedReach(RoleValidator roleValidator, RecordAccessPolicy recordAccessPolicy,
                              CrossHospitalReachRecorder reachRecorder) {
        this.roleValidator = roleValidator;
        this.recordAccessPolicy = recordAccessPolicy;
        this.reachRecorder = reachRecorder;
    }

    /** Whether the caller, acting at {@code activeHospitalId}, reads this other hospital's study. */
    public boolean admits(ImagingOrder order, UUID activeHospitalId) {
        if (order == null || activeHospitalId == null || recordAccessPolicy == null) {
            return false;
        }
        UUID orderHospitalId = CrossHospitalReachRecorder.hospitalIdOf(order.getHospital());
        UUID patientId = order.getPatient() != null ? order.getPatient().getId() : null;
        if (orderHospitalId == null || patientId == null || activeHospitalId.equals(orderHospitalId)) {
            return false;
        }
        if (!careTeamAt(activeHospitalId)) {
            return false;
        }
        UUID requesterUserId = roleValidator.getCurrentUserId();
        return NeverSentRule.readableHere(orderHospitalId, activeHospitalId, NeverSentRule.sent(order.getStatus()))
            && recordAccessPolicy.readableHospitalIds(requesterUserId, patientId, activeHospitalId)
                .contains(orderHospitalId)
            // An imaging study follows the restriction of the visit it was placed in.
            && RestrictedVisitScope.of(recordAccessPolicy.withheldVisits(requesterUserId, patientId, activeHospitalId))
                .admits(order);
    }

    /** Accounts one read across on the patient's disclosure ledger (best effort, as every reach). */
    public void record(ImagingOrder order, UUID activeHospitalId, String description) {
        if (reachRecorder == null || order == null || order.getPatient() == null) {
            return;
        }
        reachRecorder.recordReach(order.getPatient().getId(), activeHospitalId, roleValidator.getCurrentUserId(), null,
            CrossHospitalReachRecorder.reachOf(java.util.Collections.singletonList(CrossHospitalReachRecorder.hospitalIdOf(order.getHospital())),
                activeHospitalId),
            description);
    }

    private boolean careTeamAt(UUID activeHospitalId) {
        try {
            return new ImagingRoleScope(roleValidator).readerAt(activeHospitalId) == Reader.CLINICAL;
        } catch (ClientSafeAccessDeniedException notHere) {
            return false;
        }
    }
}

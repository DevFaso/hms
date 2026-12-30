package com.example.hms.service;

import com.example.hms.enums.AdmissionStatus;
import com.example.hms.enums.DischargeDisposition;
import com.example.hms.model.Admission;
import com.example.hms.model.IsolationPrecaution;
import com.example.hms.model.Patient;
import com.example.hms.model.Staff;
import com.example.hms.repository.AdmissionRepository;
import com.example.hms.repository.IsolationPrecautionRepository;
import com.example.hms.service.support.DeceasedPatientGuard;
import com.example.hms.utility.MessageUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * QA r126 A-04: a precaution outlived the stay it was raised for. The chart kept saying the patient was in
 * isolation after the discharge, and the row kept the same type from being raised again.
 *
 * <p>Called where every closing stay hands its bed back ({@code BedAssignmentService.releaseBed}), so a direct
 * discharge, an ADT discharge and a cancelled stay all come through here. The approved discharge works off the
 * registration and hands the beds back before it closes the stays, so it calls {@link #endForPatientLeaving}.
 *
 * <ul>
 *   <li>A discharge: the patient has left this hospital, so every precaution in force for the patient here ends,
 *       whether it was raised on the stay or before it (at the emergency desk).</li>
 *   <li>A cancelled stay never happened: only the precautions raised on it end. One raised outside it stays, and
 *       is lifted from the chart.</li>
 *   <li>A death: nothing ends here. A precaution still says how the body is handled; it is lifted by hand.
 *       A death is a stay closed {@code DECEASED}, and also a discharge whose disposition is
 *       {@link DischargeDisposition#EXPIRED} or any stay of a patient recorded as deceased (undisputed here)
 *       ({@code afterADeath}).</li>
 * </ul>
 *
 * The rows are kept as history, ended with a stated reason, as a precaution lifted by hand is.
 *
 * <p>Review of #1944: the rows are read under their row locks, the ones a lift by hand takes
 * ({@code IsolationServiceImpl#discontinuePrecaution}). Whichever comes second waits and then reads what the
 * first committed, so neither writes its clinician, reason and time over the other's.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class IsolationAtStayEnd {

    static final String REASON_KEY = "isolation.precaution.endedWithStay";

    private final IsolationPrecautionRepository precautions;
    private final AdmissionRepository admissions;

    @Transactional
    public int end(Admission admission) {
        if (admission == null || admission.getPatient() == null || admission.getHospital() == null) {
            return 0;
        }
        AdmissionStatus status = admission.getStatus();
        if (status != AdmissionStatus.DISCHARGED && status != AdmissionStatus.CANCELLED) {
            return 0;
        }
        if (afterADeath(admission.getPatient(), admission)) {
            return 0;
        }
        // Review of #1944: the stay's row lock, whichever path closes it (a cancellation takes none of its
        // own). A precaution being ordered takes the same lock first (IsolationServiceImpl#startPrecaution), so
        // it is either committed, and read below, or refused once the stay is seen closed.
        if (admission.getId() != null) {
            admissions.lockStatusById(admission.getId());
        }
        int ended = endRows(admission.getPatient().getId(), admission.getHospital().getId(),
            status == AdmissionStatus.CANCELLED ? admission : null,
            status == AdmissionStatus.DISCHARGED ? admission.getDischargingProvider() : null);
        if (ended > 0) {
            log.info("{} isolation precaution(s) ended with admission {}", ended, admission.getId());
        }
        return ended;
    }

    /**
     * The patient is discharged from the hospital (approved discharge), with no stay named.
     *
     * <p>Review of #1944: with no stay in hand, the death is read off the patient's most recent stay here, as it
     * is committed: a discharge request can outlive the stay it asked to end, and that stay may have been closed
     * by a death since ({@code lastStayClosedByADeath}).
     */
    @Transactional
    public int endForPatientLeaving(Patient patient, UUID hospitalId, Staff dischargedBy) {
        if (patient == null || patient.getId() == null || hospitalId == null || afterADeath(patient, null)
                || lastStayClosedByADeath(patient.getId(), hospitalId)) {
            return 0;
        }
        return endRows(patient.getId(), hospitalId, null, dischargedBy);
    }

    /**
     * The patient's most recently admitted stay at this hospital was closed {@code DECEASED}, or discharged with
     * the disposition {@code EXPIRED}. Read under the stay's row lock (the discharge lock), so a discharge in
     * progress is waited for, and by value, so an entity this transaction loaded before is not what decides.
     */
    private boolean lastStayClosedByADeath(UUID patientId, UUID hospitalId) {
        List<UUID> stays = admissions.findIdsByPatientAtHospitalMostRecentFirst(patientId, hospitalId);
        if (stays == null || stays.isEmpty()) {
            return false;
        }
        UUID last = stays.get(0);
        String status = admissions.lockStatusById(last).orElse(null);
        if (AdmissionStatus.DECEASED.name().equals(status)) {
            return true;
        }
        // A stay closed by a death since entered in error: there was no death, so it is not one here.
        if (AdmissionStatus.CLOSED_IN_ERROR.name().equals(status)) {
            return false;
        }
        return AdmissionStatus.DISCHARGED.name().equals(status)
            && admissions.findDischargeDispositionOfStayAtHospital(last, hospitalId).orElse(null) == DischargeDisposition.EXPIRED;
    }

    /**
     * Review of #1944: a death reaches here as more than a {@code DECEASED} stay. A direct discharge takes the
     * disposition {@code EXPIRED} and closes the stay {@code DISCHARGED}, and a patient recorded as deceased can
     * still have a stay or a registration closed afterwards (an ADT discharge that arrives late, a discharge
     * request approved after the death). None of them lifts a precaution. The death is read through the one
     * rule ({@link DeceasedPatientGuard#careBlocked}): a death a doctor disputes at this hospital is not one here.
     */
    private static boolean afterADeath(Patient patient, Admission admission) {
        return DeceasedPatientGuard.careBlocked(patient)
            || (admission != null && admission.getDischargeDisposition() == DischargeDisposition.EXPIRED);
    }

    /** {@code onlyOf}: when set, only the precautions raised on that stay. */
    private int endRows(UUID patientId, UUID hospitalId, Admission onlyOf, Staff endedBy) {
        // Locked: a lift by hand in progress is waited for, and what it lifted is then not in this list.
        List<IsolationPrecaution> inForce = precautions.findActiveForPatientAtHospitalForUpdate(patientId, hospitalId);
        LocalDateTime now = LocalDateTime.now(ZoneId.systemDefault());
        int ended = 0;
        for (IsolationPrecaution precaution : inForce) {
            // One lifted by hand keeps the reason it was lifted with.
            if (!precaution.isActive() || (onlyOf != null && !raisedOn(precaution, onlyOf))) {
                continue;
            }
            // Never before it started: a discharge time a sender states can be earlier than this server's clock.
            precaution.setEndedAt(precaution.getStartedAt() != null && now.isBefore(precaution.getStartedAt())
                ? precaution.getStartedAt() : now);
            precaution.setDiscontinuationReason(MessageUtil.resolveOrRaw(REASON_KEY));
            precaution.setDiscontinuedBy(endedBy);
            precautions.save(precaution);
            ended++;
        }
        return ended;
    }

    private static boolean raisedOn(IsolationPrecaution precaution, Admission admission) {
        return precaution.getAdmission() != null
            && Objects.equals(precaution.getAdmission().getId(), admission.getId());
    }
}

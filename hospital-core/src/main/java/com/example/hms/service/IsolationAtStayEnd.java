package com.example.hms.service;

import com.example.hms.enums.AdmissionStatus;
import com.example.hms.model.Admission;
import com.example.hms.model.IsolationPrecaution;
import com.example.hms.model.Staff;
import com.example.hms.repository.IsolationPrecautionRepository;
import com.example.hms.utility.MessageUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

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
 *   <li>A death: nothing ends here. A precaution still says how the body is handled; it is lifted by hand.</li>
 * </ul>
 *
 * The rows are kept as history, ended with a stated reason, as a precaution lifted by hand is.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class IsolationAtStayEnd {

    static final String REASON_KEY = "isolation.precaution.endedWithStay";

    private final IsolationPrecautionRepository precautions;

    public int end(Admission admission) {
        if (admission == null || admission.getPatient() == null || admission.getHospital() == null) {
            return 0;
        }
        AdmissionStatus status = admission.getStatus();
        if (status != AdmissionStatus.DISCHARGED && status != AdmissionStatus.CANCELLED) {
            return 0;
        }
        int ended = endRows(admission.getPatient().getId(), admission.getHospital().getId(),
            status == AdmissionStatus.CANCELLED ? admission : null,
            status == AdmissionStatus.DISCHARGED ? admission.getDischargingProvider() : null);
        if (ended > 0) {
            log.info("{} isolation precaution(s) ended with admission {}", ended, admission.getId());
        }
        return ended;
    }

    /** The patient is discharged from the hospital (approved discharge), with or without a stay. */
    public int endForPatientLeaving(UUID patientId, UUID hospitalId, Staff dischargedBy) {
        if (patientId == null || hospitalId == null) {
            return 0;
        }
        return endRows(patientId, hospitalId, null, dischargedBy);
    }

    /** {@code onlyOf}: when set, only the precautions raised on that stay. */
    private int endRows(UUID patientId, UUID hospitalId, Admission onlyOf, Staff endedBy) {
        List<IsolationPrecaution> inForce = precautions.findActiveForPatientAtHospital(patientId, hospitalId);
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

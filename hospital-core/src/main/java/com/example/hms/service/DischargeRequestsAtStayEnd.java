package com.example.hms.service;

import com.example.hms.enums.AdmissionStatus;
import com.example.hms.enums.DischargeStatus;
import com.example.hms.model.Admission;
import com.example.hms.model.DischargeApproval;
import com.example.hms.repository.AdmissionRepository;
import com.example.hms.repository.DischargeApprovalRepository;
import com.example.hms.service.notification.DischargeNotices;
import com.example.hms.utility.MessageUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * QA r127 A-03: a nurse's discharge request outlived the stay it asked to end. A direct discharge (or an ADT
 * discharge, a cancellation, a death) closed the stay and the request stayed « pending » with an « Approve »
 * button that could only be refused, and on the patient's next stay it blocked a new request (« already awaits
 * the doctor's decision ») without saying it was the old one.
 *
 * <p>Called where every closing stay hands its bed back ({@code BedAssignmentService.releaseBed}), as
 * {@link IsolationAtStayEnd} is. A pending request is closed when the approval would refuse it
 * ({@code DischargeApprovalServiceImpl#approve}): no stay recorded before the request is still open. It is
 * kept as history, {@link DischargeStatus#CANCELLED} with a stated reason, and the nurse who asked is told.
 * The approved discharge hands the beds back while its stays are still open, so nothing is closed here for it.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DischargeRequestsAtStayEnd {

    static final String REASON_KEY = "dischargeApproval.closedWithStay";

    private final DischargeApprovalRepository approvals;
    private final AdmissionRepository admissions;
    private final DischargeNotices notices;

    @Transactional
    public int closeOvertaken(Admission closing) {
        if (closing == null || closing.getPatient() == null || closing.getHospital() == null
                || closing.getStatus() == null || AdmissionStatus.OPEN.contains(closing.getStatus())) {
            return 0;
        }
        UUID patientId = closing.getPatient().getId();
        UUID hospitalId = closing.getHospital().getId();
        List<DischargeApproval> pending = approvals.findActiveForPatient(patientId, EnumSet.of(DischargeStatus.PENDING))
            .stream()
            .filter(request -> request.getHospital() != null && Objects.equals(request.getHospital().getId(), hospitalId))
            .toList();
        if (pending.isEmpty()) {
            return 0;
        }
        List<Admission> stillOpen = admissions.findByPatient_IdAndHospital_IdAndStatusIn(patientId, hospitalId,
                AdmissionStatus.OPEN).stream()
            .filter(stay -> !Objects.equals(stay.getId(), closing.getId()))
            .toList();
        int closed = 0;
        for (DischargeApproval request : pending) {
            // A stay the request was made for is still open: the request still has something to end.
            if (stillOpen.stream().anyMatch(stay -> !stay.recordedAfter(request.getRequestedAt()))) {
                continue;
            }
            request.setStatus(DischargeStatus.CANCELLED);
            request.setResolvedAt(LocalDateTime.now());
            request.setRejectionReason(MessageUtil.resolveOrRaw(REASON_KEY));
            approvals.save(request);
            notices.closedWithStay(request);
            closed++;
        }
        if (closed > 0) {
            log.info("{} pending discharge request(s) closed with admission {}", closed, closing.getId());
        }
        return closed;
    }
}

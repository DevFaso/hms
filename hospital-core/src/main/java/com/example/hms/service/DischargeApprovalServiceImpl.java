package com.example.hms.service;

import com.example.hms.enums.AdmissionStatus;
import com.example.hms.enums.DischargeStatus;
import com.example.hms.enums.PatientStayStatus;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.DischargeApprovalMapper;
import com.example.hms.model.DischargeApproval;
import com.example.hms.model.PatientHospitalRegistration;
import com.example.hms.model.Staff;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.payload.dto.discharge.DischargeApprovalDecisionDTO;
import com.example.hms.payload.dto.discharge.DischargeApprovalRequestDTO;
import com.example.hms.payload.dto.discharge.DischargeApprovalResponseDTO;
import com.example.hms.repository.AdmissionRepository;
import com.example.hms.repository.DischargeApprovalRepository;
import com.example.hms.repository.PatientHospitalRegistrationRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class DischargeApprovalServiceImpl implements DischargeApprovalService {
    /** Request properties a refusal names (QA D1352 class, round 30). */
    private static final String FIELD_REGISTRATION_ID = "registrationId";

    private static final String ROLE_ASSIGNMENT_NOT_FOUND_KEY = "roleAssignment.notFound";
    /** QA D1112: the requesting nurse withdraws her own discharge request. */
    private static final String CANCEL_REQUESTER_ONLY = "dischargeApproval.cancel.requesterOnly";


    private static final EnumSet<DischargeStatus> ACTIVE_STATUSES = EnumSet.of(DischargeStatus.PENDING, DischargeStatus.APPROVED);

    private static final java.util.Set<AdmissionStatus> OPEN_ADMISSION_STATUSES = AdmissionStatus.OPEN;

    private final DischargeApprovalRepository dischargeApprovalRepository;
    private final PatientHospitalRegistrationRepository registrationRepository;
    private final StaffRepository staffRepository;
    private final UserRoleHospitalAssignmentRepository assignmentRepository;
    private final DischargeApprovalMapper mapper;
    private final EncounterAutoCompletionService encounterAutoCompletion;
    private final AdmissionRepository admissionRepository;
    private final BedAssignmentService bedAssignmentService;
    private final AdmissionStayEncounterService stayEncounters;

    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entityManager;

    /** Optional, as in the admission service: a unit test builds this class without it. */
    private AuditEventLogService auditEventLogService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setAuditEventLogService(AuditEventLogService auditEventLogService) {
        this.auditEventLogService = auditEventLogService;
    }

    @Override
    @Transactional
    public DischargeApprovalResponseDTO requestDischarge(DischargeApprovalRequestDTO request) {
        if (request == null) {
            throw new BusinessException("dischargeApproval.payloadRequired");
        }

        PatientHospitalRegistration registration = registrationRepository.findById(request.getRegistrationId())
            .orElseThrow(() -> new ResourceNotFoundException("registration.notFound", request.getRegistrationId()));
        // QA r5 tenancy sweep: only the registration's own hospital requests its discharge.
        com.example.hms.security.tenant.TenantOwnership.requireOwnedByActingHospital(registration.getHospital(), "registration.notFound", request.getRegistrationId());
        // Review of #1944: the request's time is taken BEFORE the open stays are read. The approval acts only
        // on stays recorded before it (Admission#recordedAfter); stamped after the read, a stay discharged and
        // replaced between the two would have passed for the one this request was made for.
        LocalDateTime requestedAt = LocalDateTime.now();
        // QA r128: the stays' row locks first, as for a decision on a request, and everything the request is
        // judged by is read under them. Read without them, a stay being discharged at the same moment was still
        // open here, its closer found no pending request to close, and the request saved afterwards blocked the
        // patient's next stay.
        // QA D1065: a discharge ends a hospital stay. A walk-in who left without
        // being seen, or any patient merely registered here, has none to end.
        java.util.List<com.example.hms.model.Admission> staysToEnd = lockAndReadStaysToEnd(admissionRepository,
            registration.getPatient().getId(), registration.getHospital().getId());
        requestUnderStayLocks(registration);
        if (!registration.isActive()) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_REGISTRATION_ID, "dischargeApproval.registrationInactive");
        }
        if (registration.getStayStatus() == PatientStayStatus.DISCHARGED) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_REGISTRATION_ID, "dischargeApproval.alreadyDischarged");
        }
        ensureNoActiveRequest(registration.getId());
        if (staysToEnd.isEmpty()) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_REGISTRATION_ID, "discharge.request.notAdmitted");
        }

        Staff nurse = staffRepository.findByIdAndActiveTrue(request.getNurseStaffId())
            .orElseThrow(() -> new ResourceNotFoundException("staff.nurse.notFoundOrInactive", request.getNurseStaffId()));
        validateStaffHospitalMatch(nurse, registration, "nurseStaffId");

        UserRoleHospitalAssignment nurseAssignment = assignmentRepository.findById(request.getNurseAssignmentId())
            .orElseThrow(() -> new ResourceNotFoundException(ROLE_ASSIGNMENT_NOT_FOUND_KEY, request.getNurseAssignmentId()));
        validateAssignment(nurseAssignment, nurse, registration.getHospital().getId(), "nurseAssignmentId");
        requireCallerUnlessSuperAdmin(nurse);

        registration.markReadyForDischarge(nurse.getId(), request.getNurseSummary());
        registrationRepository.save(registration);

        DischargeApproval approval = DischargeApproval.builder()
            .patient(registration.getPatient())
            .registration(registration)
            .hospital(registration.getHospital())
            .nurse(nurse)
            .nurseAssignment(nurseAssignment)
            .status(DischargeStatus.PENDING)
            .nurseSummary(trim(request.getNurseSummary()))
            .requestedAt(requestedAt)
            .build();

        DischargeApproval saved = dischargeApprovalRepository.save(approval);
        log.info("Nurse {} requested discharge for patient {} at hospital {}", nurse.getId(), registration.getPatient().getId(), registration.getHospital().getId());
        // QA r127 A-04: the doctor of the stay is told a request awaits a decision.
        if (notices != null) {
            notices.requested(saved, staysToEnd);
        }
        return mapper.toResponse(saved);
    }

    /** QA r127 A-04: the bell items of a request and of its answer; null in a hand-built unit test. */
    private com.example.hms.service.notification.DischargeNotices notices;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setNotices(com.example.hms.service.notification.DischargeNotices notices) {
        this.notices = notices;
    }

    /** QA r126 A-04: an approved discharge ends the isolation precautions in force here. */
    private IsolationAtStayEnd isolationAtStayEnd;

    @org.springframework.beans.factory.annotation.Autowired
    void setIsolationAtStayEnd(IsolationAtStayEnd isolationAtStayEnd) {
        this.isolationAtStayEnd = isolationAtStayEnd;
    }

    /** QA R117: the open urgent alerts of the patient, confirmed at the discharge; null in a hand-built unit test. */
    private com.example.hms.service.support.DischargeOpenAlerts openAlerts;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setOpenAlerts(com.example.hms.service.support.DischargeOpenAlerts openAlerts) {
        this.openAlerts = openAlerts;
    }

    @Override
    @Transactional(readOnly = true)
    public List<com.example.hms.payload.dto.discharge.DischargeOpenAlertDTO> getOpenAlerts(UUID approvalId) {
        PatientHospitalRegistration registration = getApprovalOrThrow(approvalId).getRegistration();
        return openAlerts == null ? List.of()
            : openAlerts.openAt(registration.getPatient().getId(), registration.getHospital().getId());
    }

    @Override
    @Transactional
    public DischargeApprovalResponseDTO approve(UUID approvalId, DischargeApprovalDecisionDTO decision) {
        DischargeApproval approval = getApprovalOrThrow(approvalId);
        ensurePending(approval);
        // The stays' row locks come first, before anything of the decision is written (see below, and
        // decideUnderStayLocks): the request and the registration are changed only under them.
        lockStaysOfDischarge(admissionRepository, approval.getRegistration().getPatient().getId(),
            approval.getRegistration().getHospital().getId());
        decideUnderStayLocks(approval);

        Staff doctor = staffRepository.findByIdAndActiveTrue(decision.getDoctorStaffId())
            .orElseThrow(() -> new ResourceNotFoundException("staff.doctor.notFoundOrInactive", decision.getDoctorStaffId()));
        validateStaffHospitalMatch(doctor, approval.getRegistration(), "doctorStaffId");

        UserRoleHospitalAssignment doctorAssignment = assignmentRepository.findById(decision.getDoctorAssignmentId())
            .orElseThrow(() -> new ResourceNotFoundException(ROLE_ASSIGNMENT_NOT_FOUND_KEY, decision.getDoctorAssignmentId()));
        validateAssignment(doctorAssignment, doctor, approval.getHospital().getId(), "doctorAssignmentId");
        requireCallerUnlessSuperAdmin(doctor);

        approval.setDoctor(doctor);
        approval.setDoctorAssignment(doctorAssignment);
        // QA D766: the approval discharges the stay, so like the direct
        // discharge it refuses to leave the after-visit summary with no diagnosis.
        String dischargeDiagnosis = trim(decision.getDischargeDiagnosis());
        if (dischargeDiagnosis == null || dischargeDiagnosis.isEmpty()) {
            throw new com.example.hms.exception.FieldBusinessException("dischargeDiagnosis", "admissionDischarge.dischargeDiagnosis.required");
        }
        approval.setDoctorNote(trim(decision.getDoctorNote()));
        approval.setRejectionReason(null);
        approval.setStatus(DischargeStatus.APPROVED);
        approval.setApprovedAt(LocalDateTime.now());
        approval.setResolvedAt(LocalDateTime.now());

        PatientHospitalRegistration registration = approval.getRegistration();

        // QA D134/D151: the approval path closes each open stay as the direct
        // discharge does: beds freed while the stay still holds them, the
        // admission row discharged (so the MAR's closed-stay rule sees it),
        // the discharge carried onto the stay encounter, then that encounter,
        // and never an outpatient visit in progress, completed.
        //
        // The stays' row locks come first, before anything else of the discharge is written, as in
        // the direct discharge, and in id order: two requests closing the same stays wait for each
        // other instead of crossing. Under the lock the status is the committed one, so a stay a
        // direct discharge (or a second approval) closed meanwhile is theirs, with their discharge
        // row; it is not closed, or audited, again here.
        //
        // QA r127: every stay this discharge will lock, in one pass and in id order, before any of them is
        // held. Further down the precautions end under the lock of the most recently dated stay
        // (IsolationAtStayEnd#endForPatientLeaving), which is not an open one when a readmission was backdated
        // before a cancelled stay. Locking the open stays first and that one afterwards crossed a precaution
        // being ordered, which takes the same rows in id order: each held the row the other waited for.
        // That pass is the first thing this method does, before the request itself is changed.
        java.util.List<com.example.hms.model.Admission> openStays = admissionRepository.findByPatient_IdAndHospital_IdAndStatusIn(
                registration.getPatient().getId(),
                registration.getHospital().getId(),
                OPEN_ADMISSION_STATUSES).stream()
            .sorted(java.util.Comparator.comparing(com.example.hms.model.Admission::getId,
                java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder())))
            .filter(stay -> !closedSinceLoaded(stay.getId()))
            .toList();
        // The stays were read before their locks were held: each is read again now, so what another
        // writer (an HL7 transfer) committed meanwhile is kept and not overwritten by an earlier copy.
        openStays.forEach(entityManager::refresh);
        // Review of #1944: a request is made for a patient with an open stay (requestDischarge), and can outlive
        // it: a direct discharge, an ADT discharge, a cancellation or a death closes the stay and leaves the
        // request pending. Approving it then would discharge nothing and still mark the patient discharged and
        // lift the isolation precautions, after a death included; and after a readmission it would discharge
        // the new stay, which nobody asked to end, and lift its precautions. An approval acts on the stays
        // that were open when it was requested: with none left, or with one recorded since, it is refused,
        // under the stays' locks.
        LocalDateTime requestedAt = approval.getRequestedAt();
        if (openStays.isEmpty() || openStays.stream().anyMatch(stay -> stay.recordedAfter(requestedAt))) {
            throw new com.example.hms.exception.ConflictException("dischargeApproval.stayAlreadyClosed");
        }
        List<String> alertsLeftOpen = openAlerts == null ? List.of() : openAlerts.requireConfirmed(registration.getPatient().getId(),
            registration.getHospital().getId(), decision.getConfirmedOpenAlerts());

        registration.markDischarged();
        registrationRepository.save(registration);
        // QA r126 A-04: the patient leaves the hospital, and isolation with them.
        if (isolationAtStayEnd != null) {
            isolationAtStayEnd.endForPatientLeaving(registration.getPatient(),
                registration.getHospital().getId(), doctor);
        }

        bedAssignmentService.releaseBedsForPatient(
                registration.getPatient().getId(),
                registration.getHospital().getId());
        for (com.example.hms.model.Admission stay : openStays) {
            stay.discharge(stay.getDischargeDisposition(), stay.getDischargeSummary(),
                stay.getDischargeInstructions(), doctor);
            admissionRepository.save(stay);
            // Each stay closed here is a discharge, audited as the direct one is.
            CommittedActivityAudit.discharged(auditEventLogService, stay, alertsLeftOpen);
            stayEncounters.recordDischarge(stay, dischargeDiagnosis);
            encounterAutoCompletion.completeAdmissionEncounters(stay.getId());
            // QA D760: and the visit that led to the stay, as the direct discharge does.
            encounterAutoCompletion.completeVisitsThatLedToAdmission(stay);
        }

        DischargeApproval saved = dischargeApprovalRepository.save(approval);
        log.info("Doctor {} approved discharge request {}", doctor.getId(), approvalId);
        if (notices != null) {
            notices.approved(saved);
        }
        return mapper.toResponse(saved);
    }

    /**
     * The row locks an approved discharge takes on the patient's stays: the same set, in the same order, as a
     * precaution being ordered ({@code IsolationServiceImpl.lockStays}: every open stay and the most recently
     * dated one, by id), so the two wait for each other and never cross. Static and public so the PostgreSQL
     * test runs this very code against an order in progress.
     */
    public static void lockStaysOfDischarge(com.example.hms.repository.AdmissionRepository admissionRepository,
                                            UUID patientId, UUID hospitalId) {
        com.example.hms.service.impl.IsolationServiceImpl.lockStays(admissionRepository, patientId, hospitalId, null);
    }

    /**
     * QA r128: the stays a discharge request is made for, read under their row locks ({@link #lockStaysOfDischarge},
     * the locks a decision and a closing stay take). A stay being closed at the same moment is waited for and then
     * read as closed; or its closer waits for this request and then closes it
     * ({@code DischargeRequestsAtStayEnd}). Static and public so the PostgreSQL test runs this very code against
     * a discharge in progress.
     */
    public static java.util.List<com.example.hms.model.Admission> lockAndReadStaysToEnd(
            com.example.hms.repository.AdmissionRepository admissionRepository, UUID patientId, UUID hospitalId) {
        lockStaysOfDischarge(admissionRepository, patientId, hospitalId);
        java.util.List<com.example.hms.model.Admission> open = admissionRepository
            .findByPatient_IdAndHospital_IdAndStatusIn(patientId, hospitalId, OPEN_ADMISSION_STATUSES);
        return open != null ? open : java.util.List.of();
    }

    /**
     * QA r128: the registration is read again once the stays are locked: the discharge this request waited for
     * may have marked the patient discharged, and the request is then refused as it is at the door.
     */
    private void requestUnderStayLocks(PatientHospitalRegistration registration) {
        if (entityManager != null) {
            entityManager.refresh(registration);
        }
    }

    /**
     * Running-app check of #1948: a request approved while its stay was discharged directly ended in a database
     * deadlock (10 rounds of 12). The direct discharge holds the stay's row lock and then closes the pending
     * request ({@code DischargeRequestsAtStayEnd}); the approval wrote the request first and asked for the stay's
     * lock afterwards, so each held the row the other waited for.
     *
     * <p>One order for every writer of a request and its registration: the stays' locks first
     * ({@link #lockStaysOfDischarge}), the request and the registration after. Approve, refuse and withdraw
     * take the locks before they change anything, then call this: the request and the registration are read
     * again, because the closing stay may have closed the request or changed the registration while this
     * transaction waited, and a request that is no longer pending is refused as it is at the door.
     * Guarded by DischargeDecisionLockOrderGuardTest; the order itself is shown on PostgreSQL
     * (IsolationEndLockPostgresIT).
     */
    private void decideUnderStayLocks(DischargeApproval approval) {
        if (entityManager != null) {
            entityManager.refresh(approval);
            if (approval.getRegistration() != null) {
                entityManager.refresh(approval.getRegistration());
            }
        }
        ensurePending(approval);
    }

    /**
     * Takes the stay's row lock and says whether the stay was closed by somebody else since this
     * transaction loaded it ({@code AdmissionRepository#lockStatusById}).
     */
    private boolean closedSinceLoaded(UUID admissionId) {
        return admissionRepository.lockStatusById(admissionId)
            .map(status -> com.example.hms.enums.AdmissionStatus.OPEN.stream()
                .noneMatch(open -> open.name().equals(status)))
            .orElse(false);
    }

    @Override
    @Transactional
    public DischargeApprovalResponseDTO reject(UUID approvalId, DischargeApprovalDecisionDTO decision) {
        DischargeApproval approval = getApprovalOrThrow(approvalId);
        ensurePending(approval);
        lockStaysOfDischarge(admissionRepository, approval.getRegistration().getPatient().getId(),
            approval.getRegistration().getHospital().getId());
        decideUnderStayLocks(approval);
        // QA D1160 class (round 21): a refused discharge says why, on the server.
        String rejectionReason = com.example.hms.service.support.CancelledOrders.requireReason(
            decision.getRejectionReason(), "rejectionReason", "dischargeApproval.reject.reasonRequired");

        Staff doctor = staffRepository.findByIdAndActiveTrue(decision.getDoctorStaffId())
            .orElseThrow(() -> new ResourceNotFoundException("staff.doctor.notFoundOrInactive", decision.getDoctorStaffId()));
        validateStaffHospitalMatch(doctor, approval.getRegistration(), "doctorStaffId");

        UserRoleHospitalAssignment doctorAssignment = assignmentRepository.findById(decision.getDoctorAssignmentId())
            .orElseThrow(() -> new ResourceNotFoundException(ROLE_ASSIGNMENT_NOT_FOUND_KEY, decision.getDoctorAssignmentId()));
        validateAssignment(doctorAssignment, doctor, approval.getHospital().getId(), "doctorAssignmentId");
        requireCallerUnlessSuperAdmin(doctor);

        approval.setDoctor(doctor);
        approval.setDoctorAssignment(doctorAssignment);
        approval.setDoctorNote(trim(decision.getDoctorNote()));
        approval.setRejectionReason(rejectionReason);
        approval.setStatus(DischargeStatus.REJECTED);
        approval.setApprovedAt(null);
        approval.setResolvedAt(LocalDateTime.now());

        PatientHospitalRegistration registration = approval.getRegistration();
        registration.clearReadyForDischarge();
        registrationRepository.save(registration);

        DischargeApproval saved = dischargeApprovalRepository.save(approval);
        log.info("Doctor {} rejected discharge request {}", doctor.getId(), approvalId);
        if (notices != null) {
            notices.rejected(saved);
        }
        return mapper.toResponse(saved);
    }

    @Override
    @Transactional
    public DischargeApprovalResponseDTO cancel(UUID approvalId, UUID cancelledByStaffId, String reason) {
        DischargeApproval approval = getApprovalOrThrow(approvalId);
        ensurePending(approval);
        lockStaysOfDischarge(admissionRepository, approval.getRegistration().getPatient().getId(),
            approval.getRegistration().getHospital().getId());
        decideUnderStayLocks(approval);
        // QA D1160 (round 21): a withdrawn discharge request says why; a blank
        // reason was accepted (200) and nothing recorded the decision.
        String cancelReason = com.example.hms.service.support.CancelledOrders.requireCancelReason(reason, "reason");

        if (approval.getNurse() == null) {
            throw new BusinessException("dischargeApproval.cancel.noRequester");
        }
        // QA D1112: the refusal names the rule (the requesting nurse withdraws
        // her own request), in the reader's language.
        if (cancelledByStaffId != null && !Objects.equals(approval.getNurse().getId(), cancelledByStaffId)
                && !com.example.hms.service.support.StaffRecords.isTheirs(staffRepository,
                    approval.getNurse(), cancelledByStaffId)) {
            throw new com.example.hms.exception.ClientSafeAccessDeniedException(
                com.example.hms.utility.MessageUtil.resolveOrRaw(CANCEL_REQUESTER_ONLY));
        }
        // QA D503 class: the staffId on the request is a claim; the caller
        // must be the requesting nurse herself.
        com.example.hms.security.CallerIdentity.requireAuthorUnlessSuperAdmin(approval.getNurse(), CANCEL_REQUESTER_ONLY);

        approval.setStatus(DischargeStatus.CANCELLED);
        approval.setResolvedAt(LocalDateTime.now());
        approval.setRejectionReason(cancelReason);
        approval.setDoctor(null);
        approval.setDoctorAssignment(null);
        approval.setDoctorNote(null);
        approval.setApprovedAt(null);

        PatientHospitalRegistration registration = approval.getRegistration();
        registration.clearReadyForDischarge();
        registrationRepository.save(registration);

        DischargeApproval saved = dischargeApprovalRepository.save(approval);
        log.info("Nurse {} cancelled discharge request {}", cancelledByStaffId, approvalId);
        return mapper.toResponse(saved);
    }

    @Override
    @Transactional(readOnly = true)
    public DischargeApprovalResponseDTO getById(UUID approvalId) {
        return mapper.toResponse(getApprovalOrThrow(approvalId));
    }

    @Override
    @Transactional(readOnly = true)
    public List<DischargeApprovalResponseDTO> getActiveForPatient(UUID patientId) {
        // As getApprovalOrThrow: the requests of the acting hospital only.
        UUID acting = com.example.hms.security.tenant.TenantOwnership.actingHospitalIdOrNullForGlobal();
        List<DischargeApproval> approvals = dischargeApprovalRepository.findActiveForPatient(patientId, ACTIVE_STATUSES);
        return approvals.stream()
            .filter(approval -> acting == null
                || (approval.getHospital() != null && acting.equals(approval.getHospital().getId())))
            .map(mapper::toResponse).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<DischargeApprovalResponseDTO> getPendingForHospital(UUID hospitalId) {
        List<DischargeApproval> approvals = dischargeApprovalRepository.findByHospital_IdAndStatusIn(hospitalId, List.of(DischargeStatus.PENDING));
        return approvals.stream().map(mapper::toResponse).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<DischargeApprovalResponseDTO> getByHospitalAndStatus(UUID hospitalId, DischargeStatus status) {
        EnumSet<DischargeStatus> statuses = status != null ? EnumSet.of(status) : EnumSet.allOf(DischargeStatus.class);
        List<DischargeApproval> approvals = dischargeApprovalRepository.findByHospital_IdAndStatusIn(hospitalId, statuses);
        return approvals.stream().map(mapper::toResponse).toList();
    }

    private void ensureNoActiveRequest(UUID registrationId) {
        Set<DischargeStatus> pendingStatuses = EnumSet.of(DischargeStatus.PENDING);
        boolean hasActive = !dischargeApprovalRepository.findByRegistration_IdAndStatusIn(registrationId, pendingStatuses).isEmpty();
        if (hasActive) {
            throw new BusinessException("dischargeApproval.alreadyPending");
        }
    }

    private void ensurePending(DischargeApproval approval) {
        if (approval.getStatus() != DischargeStatus.PENDING) {
            throw new BusinessException("dischargeApproval.notPending");
        }
    }

    private DischargeApproval getApprovalOrThrow(UUID approvalId) {
        DischargeApproval approval = dischargeApprovalRepository.findById(approvalId)
            .orElseThrow(() -> new ResourceNotFoundException("dischargeApproval.notFound", approvalId));
        // QA r5 tenancy sweep: another hospital's approval answers as unknown.
        com.example.hms.security.tenant.TenantOwnership.requireOwnedByActingHospital(approval.getHospital(), "dischargeApproval.notFound", approvalId);
        return approval;
    }

    /** QA D1352 class (round 30): refused on {@code staffField}, the request property that named the staff. */
    private void validateStaffHospitalMatch(Staff staff, PatientHospitalRegistration registration, String staffField) {
        if (staff.getHospital() == null || registration.getHospital() == null) {
            throw new com.example.hms.exception.FieldBusinessException(staffField, "dischargeApproval.noHospitalContext");
        }
        if (!Objects.equals(staff.getHospital().getId(), registration.getHospital().getId())) {
            throw new com.example.hms.exception.FieldBusinessException(staffField, "dischargeApproval.hospitalMismatch");
        }
    }

    /** QA D1352 class (round 30): refused on {@code assignmentField}, the request property that named it. */
    private void validateAssignment(UserRoleHospitalAssignment assignment, Staff staff, UUID hospitalId,
                                    String assignmentField) {
        if (assignment.getHospital() == null || !Objects.equals(assignment.getHospital().getId(), hospitalId)) {
            throw new com.example.hms.exception.FieldBusinessException(assignmentField, "dischargeApproval.assignmentHospitalMismatch");
        }
        if (assignment.getRole() == null || assignment.getRole().getCode() == null) {
            throw new com.example.hms.exception.FieldBusinessException(assignmentField, "dischargeApproval.assignmentNoRole");
        }
        if (staff.getAssignment() == null || !Objects.equals(staff.getAssignment().getId(), assignment.getId())) {
            throw new com.example.hms.exception.FieldBusinessException(assignmentField, "dischargeApproval.staffAssignmentMismatch");
        }
    }

    private String trim(String value) {
        return value == null ? null : value.trim();
    }

    /**
     * QA D503 class (D302/D406/D407): a staff id in the request names who acts.
     * It must be the caller's own record; a verified super-admin may act for a
     * staff member of the same hospital, as before.
     */
    private void requireCallerUnlessSuperAdmin(Staff staff) {
        com.example.hms.security.CallerIdentity.requireCallerUnlessSuperAdmin(staff);
    }
}

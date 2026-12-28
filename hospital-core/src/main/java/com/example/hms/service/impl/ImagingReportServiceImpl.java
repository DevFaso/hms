package com.example.hms.service.impl;

import com.example.hms.enums.ImagingModality;
import com.example.hms.enums.ImagingOrderStatus;
import com.example.hms.enums.ImagingReportHistoryEvent;
import com.example.hms.enums.ImagingReportStatus;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.ImagingReportMapper;
import com.example.hms.model.Department;
import com.example.hms.model.Hospital;
import com.example.hms.model.ImagingOrder;
import com.example.hms.model.ImagingReport;
import com.example.hms.model.ImagingReportStatusHistory;
import com.example.hms.model.Organization;
import com.example.hms.model.Staff;
import com.example.hms.payload.dto.imaging.ImagingReportResponseDTO;
import com.example.hms.payload.dto.imaging.ImagingReportStatusUpdateRequestDTO;
import com.example.hms.payload.dto.imaging.ImagingReportUpsertRequestDTO;
import com.example.hms.repository.DepartmentRepository;
import com.example.hms.repository.ImagingOrderRepository;
import com.example.hms.repository.ImagingReportRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.service.imaging.ImagingRoleScope;
import com.example.hms.service.imaging.ImagingRoleScope.Reader;
import com.example.hms.service.support.PatientSafeView;
import com.example.hms.service.ImagingCriticalNotificationService;
import com.example.hms.service.ImagingReportService;
import com.example.hms.service.PatientSubjectReadGuard;
import com.example.hms.service.PatientSubjectReaderRoles;
import com.example.hms.utility.RoleValidator;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Transactional
public class ImagingReportServiceImpl implements ImagingReportService {

    /** QA D6104 (r94): the shape of a report number the service assigns. */
    private static final java.time.format.DateTimeFormatter REPORT_NUMBER_DAY =
        java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd");
    /** No 0/O or 1/I: the number is read aloud and copied by hand. */
    private static final String REPORT_NUMBER_ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ";
    private static final int REPORT_NUMBER_SUFFIX_LENGTH = 5;
    private static final int REPORT_NUMBER_ATTEMPTS = 10;
    private static final java.security.SecureRandom REPORT_NUMBER_RNG = new java.security.SecureRandom();

    /**
     * Message KEYS, not prose. {@code ResourceNotFoundException}'s first
     * argument is resolved through {@code MessageUtil.resolve}, which falls
     * back to {@code "[Missing translation] " + key} — so the prose strings
     * this class used to pass surfaced to users verbatim with that prefix
     * attached, the same defect PR #490 fixed across the chart reads.
     */
    private static final String MSG_REPORT_NOT_FOUND = "imaging.report.notFound";
    private static final String MSG_REPORT_FOR_ORDER_NOT_FOUND = "imaging.report.forOrder.notFound";
    private static final String MSG_ORDER_NOT_FOUND = "imaging.order.notFound";

    private static final String SIGNATURE_ALGORITHM = "SHA-256";

    /**
     * The statuses an author may assert on the content endpoints.
     *
     * <p>FINAL is absent deliberately: it is reachable only through
     * {@link #signReport}. Leaving it assertable would reproduce the
     * TRANSMITTED hole PR #463 closed on prescriptions, where three comments
     * claimed a ceremony was "the only path" to a consumable state while a
     * client-supplied status walked straight past it. CANCELLED and ERROR are
     * absent for the mirror reason — they are administrative outcomes that
     * belong to {@link #updateReportStatus}, which records a reason.
     */
    private static final Set<ImagingReportStatus> AUTHORABLE_STATUSES = Set.of(
        ImagingReportStatus.DRAFT,
        ImagingReportStatus.PRELIMINARY,
        ImagingReportStatus.ADDENDUM,
        ImagingReportStatus.CORRECTED,
        ImagingReportStatus.AMENDED);

    /** The statuses that supersede an already-signed read. */
    private static final Set<ImagingReportStatus> REVISION_STATUSES = Set.of(
        ImagingReportStatus.ADDENDUM,
        ImagingReportStatus.CORRECTED,
        ImagingReportStatus.AMENDED);

    /** Administrative outcomes {@link #updateReportStatus} may write. */
    private static final Set<ImagingReportStatus> ADMINISTRATIVE_STATUSES = Set.of(
        ImagingReportStatus.CANCELLED,
        ImagingReportStatus.ERROR);

    private final ImagingReportRepository imagingReportRepository;
    private final ImagingOrderRepository imagingOrderRepository;
    private final DepartmentRepository departmentRepository;
    private final StaffRepository staffRepository;
    private final ImagingReportMapper imagingReportMapper;
    private final RoleValidator roleValidator;
    private final ImagingCriticalNotificationService criticalNotificationService;
    private final PatientSubjectReadGuard subjectReadGuard;

    /** Provisional rule 1: the billing follow-up of a pending pre-authorisation; null in a hand-built unit test. */
    private com.example.hms.service.imaging.ImagingPreAuthorisationFollowUp preAuthorisationFollowUp;

    /** V312: the result-available SMS / email; null in a hand-built unit test. */
    private com.example.hms.service.notification.PatientNotificationLedger notificationLedger;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setNotificationLedger(com.example.hms.service.notification.PatientNotificationLedger notificationLedger) {
        this.notificationLedger = notificationLedger;
    }

    /** QA R117: the In-Basket copies of a critical finding; null in a hand-built unit test. */
    private com.example.hms.repository.InBasketItemRepository inBasketItems;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setInBasketItems(com.example.hms.repository.InBasketItemRepository inBasketItems) {
        this.inBasketItems = inBasketItems;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setPreAuthorisationFollowUp(
            com.example.hms.service.imaging.ImagingPreAuthorisationFollowUp preAuthorisationFollowUp) {
        this.preAuthorisationFollowUp = preAuthorisationFollowUp;
    }

    // ── Authoring ────────────────────────────────────────────────────────

    /**
     * QA R116-P5-01: the cross-hospital read (setter-injected: absent in a hand-built instance, which
     * then reads its own hospital only, as before).
     */
    private com.example.hms.service.recordaccess.RecordAccessPolicy recordAccessPolicy;
    private com.example.hms.service.recordaccess.CrossHospitalReachRecorder reachRecorder;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setRecordAccessPolicy(com.example.hms.service.recordaccess.RecordAccessPolicy recordAccessPolicy) {
        this.recordAccessPolicy = recordAccessPolicy;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setReachRecorder(com.example.hms.service.recordaccess.CrossHospitalReachRecorder reachRecorder) {
        this.reachRecorder = reachRecorder;
    }

    static final String SHARED_REPORT_READ = "Cross-hospital imaging report read on the treatment relationship";

    /**
     * QA R116-P5-01: whether the caller reads this OTHER hospital's study on the patient's
     * record-access policy ({@link com.example.hms.service.imaging.ImagingSharedReach}). They read
     * its released reports, as another hospital's copy ({@link #sharedCopy}); never a write.
     */
    private boolean readsAcross(ImagingOrder order) {
        return order != null && new com.example.hms.service.imaging.ImagingSharedReach(roleValidator,
            recordAccessPolicy, reachRecorder).admits(order, roleValidator.requireActiveHospitalId());
    }

    private void recordAcross(ImagingOrder order) {
        new com.example.hms.service.imaging.ImagingSharedReach(roleValidator, recordAccessPolicy, reachRecorder)
            .record(order, roleValidator.requireActiveHospitalId(), SHARED_REPORT_READ);
    }

    /**
     * Another hospital's copy of a released report: the read and who signed it, as the patient reads
     * it (no status trail, lock, escalation or working set), less the source hospital's record number.
     */
    static ImagingReportResponseDTO sharedCopy(ImagingReportResponseDTO staff) {
        ImagingReportResponseDTO copy = PatientSafeView.imagingReport(staff);
        if (copy != null) {
            copy.setPatientMrn(null);
        }
        return copy;
    }

    /** The order by id: in scope, else (for the cross-hospital read only, decided by the caller) any hospital's. */
    private java.util.Optional<ImagingOrder> findOrderForRead(UUID imagingOrderId) {
        return imagingOrderRepository.findById(imagingOrderId)
            .or(() -> imagingOrderRepository.findByIdUnscoped(imagingOrderId));
    }

    @Override
    public ImagingReportResponseDTO createReport(ImagingReportUpsertRequestDTO request) {
        if (request == null) {
            throw new BusinessException("imaging.report.payloadRequired");
        }
        if (request.getImagingOrderId() == null) {
            throw new FieldBusinessException("imagingOrderId", "imaging.report.orderRequired");
        }

        ImagingOrder imagingOrder = loadOrderScoped(request.getImagingOrderId());
        // QA D2915: a report is written by who interprets AT the order's hospital.
        roles().requireInterpreter(imagingOrder);
        // QA D1098 (round 19): reports were written and signed FINAL on
        // cancelled orders. A cancelled order takes no result: place a new one.
        requireOrderNotCancelled(imagingOrder);
        // QA D4140, D4142: a report is written on an exam that took place, on an order a physician stands behind.
        new com.example.hms.service.imaging.ImagingOrderAuthorisation(roleValidator).requireExamTookPlace(imagingOrder);
        Hospital hospital = imagingOrder.getHospital();
        if (hospital == null) {
            throw new BusinessException("imaging.report.orderWithoutHospital");
        }

        ImagingReport report = new ImagingReport();
        report.setImagingOrder(imagingOrder);
        report.setHospital(hospital);
        report.setOrganization(resolveOrganization(hospital));
        report.setDepartment(resolveDepartment(request.getDepartmentId(), hospital));

        applyStaffAssociations(report, request, hospital);
        refusePerformedBeforeOrder(request, imagingOrder);
        imagingReportMapper.updateReportFromRequest(report, request);
        inheritExamRecord(report, imagingOrder, hospital);
        applyAuthoredStatus(report, request, imagingOrder, true);
        applyCriticalFlag(report, request);
        requireReportFindings(report);

        assignReportNumberIfMissing(report, hospital.getId());
        enforceUniqueReportNumber(report.getReportNumber(), hospital.getId(), null);
        assignVersioningForCreate(report, imagingOrder.getId());

        UUID actor = roleValidator.getCurrentUserId();
        report.setCreatedBy(actor);
        report.setUpdatedBy(actor);

        ImagingReport saved = imagingReportRepository.save(report);
        appendStatusHistory(saved, saved.getReportStatus(), ImagingReportHistoryEvent.AUTHORED.storedText(), currentStaff(hospital), null);
        saved = imagingReportRepository.save(saved);
        // Item 27: raising the flag is what calls someone. Best-effort by
        // contract — a notification failure must not roll back the report.
        criticalNotificationService.notifyIfCritical(saved);
        return imagingReportMapper.toResponseDTO(saved);
    }

    /** R116 RT2-L5 class: a study is not performed before it was ordered. Only a time the request sends is checked. */
    private static void refusePerformedBeforeOrder(ImagingReportUpsertRequestDTO request, ImagingOrder order) {
        com.example.hms.service.support.OrderTimeline.refuseBeforeOrder(request.getPerformedAt(),
            order.getOrderedAt(), "performedAt", "imaging.report.performedBeforeOrder");
    }

    /**
     * Policy rule 3 (V346, provisional): a new report takes from the exam record what the author
     * left blank about WHO acquired the study and WHEN: the "performed by" no screen ever filled,
     * and the exam's start. A value the author sent is kept. Attribution only: the contrast given
     * and the dose stay on the order's exam record, and reach a report only when its author
     * submits them (CR-06 class: nothing records a treatment for the clinician).
     */
    private void inheritExamRecord(ImagingReport report, ImagingOrder order, Hospital hospital) {
        if (report.getPerformedBy() == null && order.getPerformedByStaffId() != null) {
            staffRepository.findById(order.getPerformedByStaffId())
                .filter(staff -> staff.getHospital() == null
                    || Objects.equals(staff.getHospital().getId(), hospital.getId()))
                .ifPresent(report::setPerformedBy);
        }
        if (report.getPerformedAt() == null && order.getExamStartedAt() != null) {
            report.setPerformedAt(order.getExamStartedAt());
        }
    }

    /**
     * QA D1150 / D1182 class (rounds 21 and 22): a report says what the study
     * showed - a technique, findings, an impression, recommendations, a
     * measurement or an attachment. Checked on the report as it will be saved,
     * after the request is applied, on create AND on edit.
     */
    static void requireReportFindings(ImagingReport report) {
        com.example.hms.service.support.ClinicalContent.requireAny("findings", "imaging.report.findingsRequired",
            report.getTechnique(), report.getFindings(), report.getImpression(), report.getRecommendations(),
            report.getMeasurements(), report.getAttachments());
    }

    @Override
    public ImagingReportResponseDTO updateReport(UUID reportId, ImagingReportUpsertRequestDTO request) {
        if (request == null) {
            throw new BusinessException("imaging.report.updatePayloadRequired");
        }

        ImagingReport report = loadReportToWrite(reportId);
        // QA D930 class: a draft read is its author's to revise.
        requireReportAuthor(report);

        // Signing closes the report. Revisions are new versions, which is what
        // report_version / is_latest_version have modelled since V1 — editing
        // the signed row in place would rewrite what a clinician attested to.
        if (report.isSigned()) {
            throw new BusinessException("imaging.report.signedNoEdit");
        }
        requireNotVoided(report);

        Hospital hospital = report.getHospital();
        ImagingOrder imagingOrder = report.getImagingOrder();
        if (imagingOrder == null) {
            throw new BusinessException("imaging.report.orderMustRemain");
        }
        requireOrderNotCancelled(imagingOrder);
        // QA D4142: nor is a draft revised on an exam that never started.
        new com.example.hms.service.imaging.ImagingOrderAuthorisation(roleValidator).requireExamTookPlace(imagingOrder);
        if (request.getImagingOrderId() != null
            && !Objects.equals(imagingOrder.getId(), request.getImagingOrderId())) {
            // Re-pointing a report at a different order would move it between
            // patients. A report belongs to the study it interprets.
            throw new com.example.hms.exception.FieldBusinessException("imagingOrderId", "imaging.report.orderCannotMove");
        }

        if (request.getDepartmentId() != null) {
            report.setDepartment(resolveDepartment(request.getDepartmentId(), hospital));
        }
        applyStaffAssociations(report, request, hospital);
        String numberBefore = report.getReportNumber();
        refusePerformedBeforeOrder(request, imagingOrder);
        imagingReportMapper.updateReportFromRequest(report, request);
        // QA D6104 (r94): a revision never takes the report's number away.
        if (!StringUtils.hasText(report.getReportNumber())) {
            report.setReportNumber(numberBefore);
        }
        applyAuthoredStatus(report, request, imagingOrder, false);
        applyCriticalFlag(report, request);
        // QA D1182 class (round 22): the edit replaces the text of the read, so
        // an edit with nothing in it saved a blank report the create refuses.
        requireReportFindings(report);

        enforceUniqueReportNumber(report.getReportNumber(), hospital != null ? hospital.getId() : null, report.getId());
        report.setUpdatedBy(roleValidator.getCurrentUserId());

        ImagingReport saved = imagingReportRepository.save(report);
        // A revision is where a flag is most often raised — the first read was
        // preliminary and the finding emerged on review. Idempotent on
        // criticalNotifiedAt, so re-saving never re-alerts.
        criticalNotificationService.notifyIfCritical(saved);
        return imagingReportMapper.toResponseDTO(saved);
    }

    // ── Ceremonies ───────────────────────────────────────────────────────

    @Override
    public ImagingReportResponseDTO signReport(UUID reportId) {
        ImagingReport report = loadReportToWrite(reportId);
        // QA D930 class: a colleague does not sign another clinician's read.
        requireReportAuthor(report);
        requireOrderNotCancelled(report.getImagingOrder());
        // QA D4140, D4142: nor is a report signed on an exam that never started.
        new com.example.hms.service.imaging.ImagingOrderAuthorisation(roleValidator)
            .requireExamTookPlace(report.getImagingOrder());

        if (report.isSigned()) {
            throw new BusinessException("imaging.report.alreadySigned");
        }
        // A signature over an empty read attests to nothing. The impression is
        // the part the ordering clinician acts on, so that is the floor.
        if (!StringUtils.hasText(report.getImpression())) {
            throw new com.example.hms.exception.FieldBusinessException("impression", "imaging.report.impressionRequired");
        }

        Hospital hospital = report.getHospital();
        Staff signer = currentStaff(hospital);
        if (signer == null) {
            throw new AccessDeniedException(
                "Only a clinician with a staff profile at this hospital can sign an imaging report.");
        }

        LocalDateTime signedAt = LocalDateTime.now();
        report.setSignedBy(signer);
        report.setSignedAt(signedAt);
        if (report.getInterpretedAt() == null) {
            report.setInterpretedAt(signedAt);
        }
        if (report.getInterpretingProvider() == null) {
            report.setInterpretingProvider(signer);
        }
        // QA D1930 (r54): a signature attests a report, it does not change its
        // kind. A signed addendum (or correction) stays one, so the signed
        // original stays the study's conclusion everywhere it is read.
        ImagingReportStatus signedStatus = signedStatusOf(report.getReportStatus());
        report.setReportStatus(signedStatus);
        report.setLockedForEditing(Boolean.TRUE);
        report.setLockReason("Signed by " + displayName(signer));
        report.setSignatureAlgorithm(SIGNATURE_ALGORITHM);
        report.setSignatureValue(computeSignatureDigest(canonicalSignaturePayload(report, signedAt)));
        report.setUpdatedBy(roleValidator.getCurrentUserId());

        appendStatusHistory(report, signedStatus, ImagingReportHistoryEvent.SIGNED.storedText(), signer, null);

        // Close the loop for the ordering clinician: a signed read is what
        // makes results available. Without this the order sits at COMPLETED
        // forever and the requester has no signal that the read landed.
        promoteOrderToResultsAvailable(report.getImagingOrder(), report);

        ImagingReport saved = imagingReportRepository.save(report);
        // Backstop for the case that matters most: a critical finding flagged
        // on a draft that was never separately saved still calls someone the
        // moment it is signed.
        boolean criticalAnnouncedBefore = saved.getCriticalNotifiedAt() != null;
        criticalNotificationService.notifyIfCritical(saved);
        // Review of #1926: the alert stands for the signature only when it was really raised (its stamp is
        // written); an alert that failed leaves the signature notice to tell the clinician.
        boolean criticalAnnouncedNow = !criticalAnnouncedBefore && saved.getCriticalNotifiedAt() != null;
        // QA R117-D-14: the signed read is told to the clinician who ordered the study, in their In-Basket and
        // their bell, after the commit. An addendum is a report of its own: told again. A critical finding
        // announced earlier, on the preliminary read, does not stand for the signature (QA R125); one first
        // announced by this signature does.
        criticalNotificationService.tellOrdererOfSignedReport(saved, roleValidator.getCurrentUserId(),
            criticalAnnouncedNow);
        // V312: the signature releases the read to the patient: tell them a
        // result is available (SMS / email, after commit, once per order: an
        // addendum signed later is not a second notice). Never its content.
        ImagingOrder signedOrder = notificationLedger != null ? saved.getImagingOrder() : null;
        if (signedOrder != null && saved.isReleasedToPatient() && signedOrder.getPatient() != null) {
            notificationLedger.requestAfterCommit(
                com.example.hms.enums.PatientNotificationEvent.IMAGING_RESULT_AVAILABLE,
                hospital.getId(), signedOrder.getPatient().getId(), signedOrder.getId());
        }
        return imagingReportMapper.toResponseDTO(saved);
    }

    @Override
    public ImagingReportResponseDTO acknowledgeCriticalResult(UUID reportId) {
        ImagingReport report = loadReportToWrite(reportId);

        if (!report.isCriticalFlagged()) {
            throw new BusinessException("imaging.report.noCriticalFinding");
        }
        if (report.isCriticalAcknowledged()) {
            throw new BusinessException("imaging.report.criticalAlreadyAcknowledged", displayName(report.getCriticalResultAcknowledgedBy()));
        }

        Staff acknowledger = currentStaff(report.getHospital());
        if (acknowledger == null) {
            throw new AccessDeniedException(
                "Only a clinician with a staff profile at this hospital can acknowledge a critical finding.");
        }
        boolean selfAcknowledged = requireNotReportAuthor(report);

        report.setCriticalResultAcknowledgedBy(acknowledger);
        report.setCriticalResultAcknowledgedAt(LocalDateTime.now());
        report.setUpdatedBy(roleValidator.getCurrentUserId());

        appendStatusHistory(report, report.getReportStatus(), ImagingReportHistoryEvent.CRITICAL_ACKNOWLEDGED.storedText(), acknowledger,
            selfAcknowledged ? SELF_ACKNOWLEDGED_NOTE : null);
        // The audit row of the acknowledgement says when its author, the ordering provider himself, gave it.
        ImagingOrder ordered = report.getImagingOrder();
        com.example.hms.security.audit.WriteAuditDetail.describe(
            com.example.hms.enums.AuditEventType.IMAGING_CRITICAL_ACKNOWLEDGED, report.getId(),
            ordered != null && ordered.getPatient() != null ? ordered.getPatient().getId() : null,
            java.util.Map.of("criticalAcknowledgement", true, "selfAcknowledged", selfAcknowledged));
        if (inBasketItems != null) {
            // QA R117: one acknowledgement answers the finding for everybody it was filed to.
            inBasketItems.acknowledgeOpenByReference(report.getId(),
                com.example.hms.service.ImagingCriticalNotificationService.IN_BASKET_REFERENCE_TYPE,
                roleValidator.getCurrentUserId(), report.getCriticalResultAcknowledgedAt());
        }

        ImagingReport saved = imagingReportRepository.save(report);
        // R117-D-09: the incident of the unanswered finding ends with the acknowledgement, not at a later sweep.
        criticalNotificationService.closeAcknowledgedIncident(saved);
        return imagingReportMapper.toResponseDTO(saved);
    }

    @Override
    public ImagingReportResponseDTO updateReportStatus(UUID reportId, ImagingReportStatusUpdateRequestDTO request) {
        if (request == null || request.getStatus() == null) {
            throw new com.example.hms.exception.FieldBusinessException("status", "imaging.report.statusRequired");
        }
        if (!ADMINISTRATIVE_STATUSES.contains(request.getStatus())) {
            throw new com.example.hms.exception.FieldBusinessException("status", "imaging.report.statusNotAdministrative");
        }
        if (!StringUtils.hasText(request.getStatusReason())) {
            // Voiding a radiology report without saying why leaves the chart
            // with a hole and no account of it.
            throw new com.example.hms.exception.FieldBusinessException("statusReason", "imaging.report.statusReasonRequired");
        }

        ImagingReport report = loadReportToWrite(reportId);
        // QA D930 class: cancelling or voiding a draft read is its author's call.
        requireReportAuthor(report);
        if (report.isSigned()) {
            throw new BusinessException("imaging.report.signedNoVoid");
        }
        requireNotVoided(report);

        Staff changedBy = currentStaff(report.getHospital());
        report.setReportStatus(request.getStatus());
        report.setLastStatusSyncedAt(LocalDateTime.now());
        report.setUpdatedBy(roleValidator.getCurrentUserId());

        appendStatusHistory(report, request.getStatus(), request.getStatusReason(), changedBy, request.getNotes());

        return imagingReportMapper.toResponseDTO(imagingReportRepository.save(report));
    }

    // ── Reads ────────────────────────────────────────────────────────────

    @Override
    @Transactional(readOnly = true)
    public ImagingReportResponseDTO getReport(UUID reportId) {
        ImagingReport report = imagingReportRepository.findById(reportId)
            .or(() -> imagingReportRepository.findByIdUnscoped(reportId))
            .orElseThrow(() -> new ResourceNotFoundException(MSG_REPORT_NOT_FOUND, reportId));
        // A patient caller reads only their own, released report, wherever it
        // was written: another patient's, or one not yet signed, answers
        // exactly as a missing id does, and before the hospital check, which
        // can answer differently. Staff read their hospital's — and, staff who
        // are also patients (#754's rule), their own released report elsewhere.
        if (subjectReadGuard.isPatientOnly(PatientSubjectReaderRoles.IMAGING_REPORT_READS)) {
            if (!releasedToCaller(report)) {
                throw new ResourceNotFoundException(MSG_REPORT_NOT_FOUND, reportId);
            }
            // QA D1960: the patient's copy, not the trail, the lock or the escalation.
            return PatientSafeView.imagingReport(imagingReportMapper.toResponseDTO(report));
        }
        if (!reportInScope(report)) {
            // QA R116-P5-01: another hospital's released report, read on the patient's sharing rules.
            if (report.isReleasedToPatient() && !releasedToCallerAsItsPatient(report)
                    && readsAcross(report.getImagingOrder())) {
                recordAcross(report.getImagingOrder());
                return sharedCopy(imagingReportMapper.toResponseDTO(report));
            }
            if (!releasedToCallerAsItsPatient(report)) {
                throw new ResourceNotFoundException(MSG_REPORT_NOT_FOUND, reportId);
            }
            // Staff reading their own report elsewhere read it as its patient (#754's rule).
            return PatientSafeView.imagingReport(imagingReportMapper.toResponseDTO(report));
        }
        // QA D2915: what the caller reads is decided by what they are at the report's hospital.
        Reader reader = roles().reader(report.getImagingOrder());
        // User decision 2026-11-14: an administrator reads released reports only;
        // a draft or a preliminary read answers as a missing id.
        if (reader.administrator() && !report.isReleasedToPatient()) {
            throw new ResourceNotFoundException(MSG_REPORT_NOT_FOUND, reportId);
        }
        // Policy rule 3: an imaging technician reads the released reports of exams they performed
        // (one who is also an administrator reads as the administrator above: any released report).
        if (reader == Reader.TECHNICIAN && !technicianMayRead(report)) {
            throw new ResourceNotFoundException(MSG_REPORT_NOT_FOUND, reportId);
        }
        // QA R115: a draft is read by who interprets at its hospital; to the rest of the care team it is missing.
        if (!roles().careTeamReads(report)) {
            throw new ResourceNotFoundException(MSG_REPORT_NOT_FOUND, reportId);
        }
        return imagingReportMapper.toResponseDTO(report);
    }

    @Override
    @Transactional(readOnly = true)
    public ImagingReportResponseDTO getLatestReportForOrder(UUID imagingOrderId) {
        ImagingOrder order = findOrderForRead(imagingOrderId)
            .orElseThrow(() -> new ResourceNotFoundException(MSG_ORDER_NOT_FOUND, imagingOrderId));
        // A patient caller reads only their own: another patient's order
        // answers exactly as a missing id does, and before the hospital check.
        boolean asPatient = subjectReadGuard.isPatientOnly(PatientSubjectReaderRoles.IMAGING_REPORT_READS);
        if (asPatient) {
            // Their own order wherever it was written; another's as missing.
            if (!subjectReadGuard.callerOwns(order.getPatient())) {
                throw new ResourceNotFoundException(MSG_ORDER_NOT_FOUND, imagingOrderId);
            }
        } else if (!orderInScope(order)) {
            // Staff who are also patients read their own order elsewhere, as
            // its patient (#754's rule): released reports only, below.
            asPatient = subjectReadGuard.ownsAsItsPatient(order.getPatient());
            if (!asPatient) {
                // QA R116-P5-01: the chart of another hospital opens the study's newest released report.
                if (!readsAcross(order)) {
                    throw new ResourceNotFoundException(MSG_ORDER_NOT_FOUND, imagingOrderId);
                }
                ImagingReportResponseDTO shared = imagingReportRepository
                    .findByImagingOrder_IdOrderByReportVersionDesc(imagingOrderId).stream()
                    .filter(ImagingReport::isReleasedToPatient)
                    .findFirst()
                    .map(imagingReportMapper::toResponseDTO)
                    .map(ImagingReportServiceImpl::sharedCopy)
                    .orElseThrow(() -> new ResourceNotFoundException(MSG_REPORT_FOR_ORDER_NOT_FOUND, imagingOrderId));
                recordAcross(order);
                return shared;
            }
        }
        // QA D2915: staff read as what they are at the order's hospital.
        Reader reader = asPatient ? null : roles().reader(order);
        // Policy rule 3: an imaging technician too, and only for an exam they performed.
        if (reader == Reader.TECHNICIAN && !performedByCaller(order)) {
            throw new ResourceNotFoundException(MSG_REPORT_FOR_ORDER_NOT_FOUND, imagingOrderId);
        }
        if (reader != null && reader != Reader.CLINICAL) {
            // An administrator reads the newest RELEASED version; work in progress is not theirs.
            return imagingReportRepository.findByImagingOrder_IdOrderByReportVersionDesc(imagingOrderId).stream()
                .filter(ImagingReport::isReleasedToPatient)
                .findFirst()
                .map(imagingReportMapper::toResponseDTO)
                .orElseThrow(() -> new ResourceNotFoundException(MSG_REPORT_FOR_ORDER_NOT_FOUND, imagingOrderId));
        }
        ImagingReport report = imagingReportRepository.findFirstByImagingOrder_IdAndLatestVersionIsTrue(imagingOrderId)
            .orElseGet(() -> imagingReportRepository.findTopByImagingOrder_IdOrderByReportVersionDesc(imagingOrderId)
                .orElseThrow(() -> new ResourceNotFoundException(MSG_REPORT_FOR_ORDER_NOT_FOUND, imagingOrderId)));
        // QA R115: a draft is not the care team's to read; they get the newest version that is.
        if (!asPatient && !roles().careTeamReads(report)) {
            report = newestCareTeamVersion(imagingOrderId);
        }
        // Their own order, but the latest read is not signed yet: the patient
        // is answered as though the study had no report.
        if (asPatient && !report.isReleasedToPatient()) {
            throw new ResourceNotFoundException(MSG_REPORT_FOR_ORDER_NOT_FOUND, imagingOrderId);
        }
        // QA D1960: a patient reads the patient's copy.
        return asPatient ? PatientSafeView.imagingReport(imagingReportMapper.toResponseDTO(report))
            : imagingReportMapper.toResponseDTO(report);
    }

    /** The newest version of the study's report the caller reads as its care team ({@link ImagingRoleScope#careTeamReads}). */
    private ImagingReport newestCareTeamVersion(UUID imagingOrderId) {
        ImagingRoleScope roles = roles();
        return imagingReportRepository.findByImagingOrder_IdOrderByReportVersionDesc(imagingOrderId).stream()
            .filter(roles::careTeamReads)
            .findFirst()
            .orElseThrow(() -> new ResourceNotFoundException(MSG_REPORT_FOR_ORDER_NOT_FOUND, imagingOrderId));
    }

    @Override
    @Transactional(readOnly = true)
    public List<ImagingReportResponseDTO> getReportsForOrder(UUID imagingOrderId) {
        ImagingOrder unscoped = findOrderForRead(imagingOrderId)
            .orElseThrow(() -> new ResourceNotFoundException(MSG_ORDER_NOT_FOUND, imagingOrderId));
        // QA R116-P5-01: the chart of another hospital reads the study's released versions, as its copy.
        if (!orderInScope(unscoped) && readsAcross(unscoped)) {
            List<ImagingReportResponseDTO> shared = imagingReportRepository
                .findByImagingOrder_IdOrderByReportVersionDesc(imagingOrderId).stream()
                .filter(ImagingReport::isReleasedToPatient)
                .map(imagingReportMapper::toResponseDTO)
                .map(ImagingReportServiceImpl::sharedCopy)
                .toList();
            recordAcross(unscoped);
            return shared;
        }
        ImagingOrder order = requireOrderInScope(unscoped);
        // QA D2915: read as what the caller is at the order's hospital.
        Reader reader = roles().reader(order);
        // Policy rule 3: an exam somebody else performed has no report a technician reads.
        if (reader == Reader.TECHNICIAN && !performedByCaller(order)) {
            return List.of();
        }
        boolean releasedOnly = reader != Reader.CLINICAL;
        ImagingRoleScope roles = roles();
        return imagingReportRepository.findByImagingOrder_IdOrderByReportVersionDesc(imagingOrderId).stream()
            .filter(report -> !releasedOnly || report.isReleasedToPatient())
            // QA R115: a draft stays with who interprets at the order's hospital.
            .filter(roles::careTeamReads)
            .map(imagingReportMapper::toResponseDTO)
            .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<ImagingReportResponseDTO> getReportsByHospitalAndStatus(UUID hospitalId, ImagingReportStatus status) {
        if (status == null) {
            throw new BusinessException("imaging.report.statusFilterRequired");
        }
        UUID readableHospitalId = requireReadableHospital(hospitalId);
        return imagingReportRepository
            .findByHospital_IdAndReportStatusOrderByPerformedAtDesc(readableHospitalId, status).stream()
            .filter(releasedFilter(readableHospitalId))
            .map(imagingReportMapper::toResponseDTO)
            .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<ImagingReportResponseDTO> getReportsByHospitalAndModality(UUID hospitalId, ImagingModality modality) {
        if (modality == null) {
            throw new BusinessException("imaging.report.modalityFilterRequired");
        }
        UUID readableHospitalId = requireReadableHospital(hospitalId);
        return imagingReportRepository
            .findByHospital_IdAndModalityOrderByPerformedAtDesc(readableHospitalId, modality).stream()
            .filter(releasedFilter(readableHospitalId))
            .map(imagingReportMapper::toResponseDTO)
            .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<ImagingReportResponseDTO> getReportsAwaitingMySignature() {
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        UUID userId = roleValidator.getCurrentUserId();
        // A super-admin in global view has no hospital, and no read waits on them there.
        // QA D2915: nor on a caller who does not interpret at this hospital, whatever their token names.
        if (hospitalId == null || userId == null || !roles().interpretsAt(hospitalId)) {
            return List.of();
        }
        return imagingReportRepository.findAwaitingSignatureBy(hospitalId, userId,
                java.util.EnumSet.of(ImagingReportStatus.CANCELLED, ImagingReportStatus.ERROR)).stream()
            .map(imagingReportMapper::toResponseDTO)
            .toList();
    }

    // ── Readers by what they are at the hospital (QA D2915) ──────────────

    /**
     * What the caller is at the order's hospital, never the role their token names
     * ({@code ImagingRoleScope}). The care team there reads every report but a draft, which is the
     * working copy of who interprets there ({@link ImagingRoleScope#careTeamReads}, QA R115; a
     * preliminary read stays the care team's). An administrator (user
     * decision 2026-11-14) reads released reports only: signed, not cancelled or in error, never a
     * draft or a preliminary read. An imaging technician there (policy rule 3, provisional) reads
     * the released reports of the exams they performed, never a draft, never another's exam.
     * Anybody else is refused.
     */
    private ImagingRoleScope roles() {
        return new ImagingRoleScope(roleValidator);
    }

    /**
     * The hospital lists. Policy rule 3, belt and braces: they do not admit a technician; one who
     * reaches them on another role of their token gets the reports of exams they performed,
     * released, and no others (QA D2915).
     */
    private java.util.function.Predicate<ImagingReport> releasedFilter(UUID hospitalId) {
        Reader reader = roles().readerAt(hospitalId);
        if (reader == Reader.CLINICAL) {
            // QA R115: every report but a draft, which stays with who interprets here.
            return roles()::careTeamReads;
        }
        return reader == Reader.TECHNICIAN ? this::technicianMayRead : ImagingReport::isReleasedToPatient;
    }

    private boolean technicianMayRead(ImagingReport report) {
        return report.isReleasedToPatient() && performedByCaller(report.getImagingOrder());
    }

    /** The exam record names the caller as who performed it (stamped from the session at its start). */
    private boolean performedByCaller(ImagingOrder order) {
        UUID caller = roleValidator.getCurrentUserId();
        return caller != null && order != null && caller.equals(order.getPerformedByUserId());
    }

    // ── Tenancy ──────────────────────────────────────────────────────────

    /**
     * 404-not-403: a report belonging to another hospital must be
     * indistinguishable from one that does not exist. Before this, every read
     * and write here was a bare {@code findById} — so any authenticated caller
     * could pull a foreign hospital's radiology report, findings and all, by
     * UUID, and could rewrite its status. That is the same hole PR #483 closed
     * on lab acknowledge and critical read-back.
     */
    private ImagingReport loadReportScoped(UUID reportId) {
        ImagingReport report = imagingReportRepository.findById(reportId)
            .orElseThrow(() -> new ResourceNotFoundException(MSG_REPORT_NOT_FOUND, reportId));
        return requireReportInScope(report);
    }

    /**
     * QA D2915: a report is revised, signed, voided or acknowledged by who interprets AT its
     * hospital. A radiologist of another hospital who is a technician here wrote reports here.
     */
    private ImagingReport loadReportToWrite(UUID reportId) {
        ImagingReport report = loadReportScoped(reportId);
        if (report.getHospital() != null && report.getHospital().getId() != null) {
            roles().requireInterpreterAt(report.getHospital().getId());
        } else {
            roles().requireInterpreter(report.getImagingOrder());
        }
        return report;
    }

    private ImagingReport requireReportInScope(ImagingReport report) {
        if (!reportInScope(report)) {
            throw new ResourceNotFoundException(MSG_REPORT_NOT_FOUND, report.getId());
        }
        return report;
    }

    private boolean reportInScope(ImagingReport report) {
        UUID scope = roleValidator.requireActiveHospitalId();
        return scope == null || report.getHospital() == null || scope.equals(report.getHospital().getId());
    }

    private ImagingOrder loadOrderScoped(UUID imagingOrderId) {
        ImagingOrder order = imagingOrderRepository.findById(imagingOrderId)
            .orElseThrow(() -> new ResourceNotFoundException(MSG_ORDER_NOT_FOUND, imagingOrderId));
        return requireOrderInScope(order);
    }

    private ImagingOrder requireOrderInScope(ImagingOrder order) {
        if (!orderInScope(order)) {
            throw new ResourceNotFoundException(MSG_ORDER_NOT_FOUND, order.getId());
        }
        return order;
    }

    private boolean orderInScope(ImagingOrder order) {
        UUID scope = roleValidator.requireActiveHospitalId();
        return scope == null || order.getHospital() == null || scope.equals(order.getHospital().getId());
    }

    /**
     * For a patient-only caller: is this report theirs and released to them?
     * Release is asked first — it costs nothing — and ownership second, which
     * initialises the report's order.
     */
    private boolean releasedToCaller(ImagingReport report) {
        return report.isReleasedToPatient()
            && subjectReadGuard.callerOwns(report.getImagingOrder().getPatient());
    }

    /** The same for staff who are also patients: released, theirs, and they hold ROLE_PATIENT. */
    private boolean releasedToCallerAsItsPatient(ImagingReport report) {
        return report.isReleasedToPatient()
            && subjectReadGuard.ownsAsItsPatient(report.getImagingOrder().getPatient());
    }

    /**
     * The hospital id arrives as a path variable on the listing endpoints, so
     * on its own it is a caller-supplied claim: passing any hospital's UUID
     * returned that hospital's reports. Pin it to the caller's active scope;
     * a super-admin (null scope) may still name one explicitly.
     */
    private UUID requireReadableHospital(UUID requestedHospitalId) {
        UUID scope = roleValidator.requireActiveHospitalId();
        if (scope == null) {
            if (requestedHospitalId == null) {
                throw new BusinessException("imaging.report.hospitalRequired");
            }
            return requestedHospitalId;
        }
        if (requestedHospitalId != null && !scope.equals(requestedHospitalId)) {
            throw new AccessDeniedException("Imaging reports can only be listed for your active hospital.");
        }
        return scope;
    }

    // ── Content helpers ──────────────────────────────────────────────────

    /**
     * A status the author asked for, validated against what an author may
     * assert, and against whether the order already carries a signed read.
     */
    private void applyAuthoredStatus(ImagingReport report,
                                     ImagingReportUpsertRequestDTO request,
                                     ImagingOrder imagingOrder,
                                     boolean creating) {
        ImagingReportStatus requested = request.getReportStatus();
        if (requested == null) {
            // QA D1930 class: a read written on a signed study with no status
            // named is not a second original (it would sign FINAL).
            if (creating && hasSignedReport(imagingOrder.getId())) {
                throw new com.example.hms.exception.FieldBusinessException("reportStatus", "imaging.report.studyAlreadySigned");
            }
            if (creating && report.getReportStatus() == null) {
                report.setReportStatus(ImagingReportStatus.PRELIMINARY);
            }
            return;
        }
        if (!AUTHORABLE_STATUSES.contains(requested)) {
            throw new com.example.hms.exception.FieldBusinessException("reportStatus",
                "imaging.report.authoredStatus.invalid");
        }
        if (creating
            && !REVISION_STATUSES.contains(requested)
            && hasSignedReport(imagingOrder.getId())) {
            throw new com.example.hms.exception.FieldBusinessException("reportStatus", "imaging.report.studyAlreadySigned");
        }
        // QA D1930 class: an edit keeps the report's kind. An addendum saved
        // back as PRELIMINARY would sign as a second FINAL conclusion.
        if (!creating && report.getReportStatus() != null
                && REVISION_STATUSES.contains(report.getReportStatus()) != REVISION_STATUSES.contains(requested)) {
            throw new com.example.hms.exception.FieldBusinessException("reportStatus", "imaging.report.kindFixed");
        }
        report.setReportStatus(requested);
    }

    /**
     * QA D1930 (r54): the status a signature gives a report. A revision
     * (ADDENDUM, CORRECTED, AMENDED) keeps its kind; an original read becomes
     * FINAL. The one place a signed status is chosen
     * ({@code ImagingReportKindGuardTest}).
     */
    static ImagingReportStatus signedStatusOf(ImagingReportStatus current) {
        return current != null && REVISION_STATUSES.contains(current) ? current : ImagingReportStatus.FINAL;
    }

    /** QA D1428 class: a voided read stays voided; a status write moved it back to PRELIMINARY. */
    private static void requireNotVoided(ImagingReport report) {
        if (ADMINISTRATIVE_STATUSES.contains(report.getReportStatus())) {
            throw new BusinessException("imaging.report.voided.locked");
        }
    }

    /**
     * Set-only, mirroring {@code requiresCosign} on prescriptions and notes: a
     * critical flag can be raised but not quietly withdrawn. Lowering it would
     * erase the evidence that someone was meant to be called — and item 27
     * hangs the notification sweep off exactly this timestamp.
     */
    private void applyCriticalFlag(ImagingReport report, ImagingReportUpsertRequestDTO request) {
        if (!Boolean.TRUE.equals(request.getCriticalFinding())) {
            return;
        }
        if (report.getCriticalResultFlaggedAt() == null) {
            report.setCriticalResultFlaggedAt(LocalDateTime.now());
        }
    }

    private boolean hasSignedReport(UUID imagingOrderId) {
        return imagingReportRepository.findByImagingOrder_IdOrderByReportVersionDesc(imagingOrderId).stream()
            .anyMatch(ImagingReport::isSigned);
    }

    /** QA D1098: no report is written, revised or signed on a cancelled order. */
    private static void requireOrderNotCancelled(ImagingOrder order) {
        if (order != null) {
            com.example.hms.service.support.CancelledOrders.requireNotCancelled(order.getStatus(),
                "imaging.order.cancelled.locked");
        }
    }

    private void promoteOrderToResultsAvailable(ImagingOrder order, ImagingReport signedReport) {
        if (order == null) {
            return;
        }
        ImagingOrderStatus status = order.getStatus();
        if (status == ImagingOrderStatus.CANCELLED) {
            return;
        }
        // r44: a signed read means the study is done. The order's completion
        // time is the study's own (completed, else performed) when the report
        // records it, else the signature; one already recorded is kept.
        boolean completionRecorded = order.getCompletedAt() == null;
        order.markCompletedAt(firstNonNull(signedReport.getCompletedAt(),
            signedReport.getPerformedAt(), signedReport.getSignedAt()));
        // Never walk a terminal order backwards into an active state.
        if (status == ImagingOrderStatus.RESULTS_AVAILABLE) {
            if (completionRecorded) {
                imagingOrderRepository.save(order);
            }
            return;
        }
        order.setStatus(ImagingOrderStatus.RESULTS_AVAILABLE);
        order.setStatusUpdatedAt(LocalDateTime.now());
        order.setStatusUpdatedBy(roleValidator.getCurrentUserId());
        // Provisional rule 1: a study reported without its required
        // pre-authorisation number is flagged, never refused.
        com.example.hms.service.support.ImagingPreAuthorisationPolicy.FollowUp preAuth =
            com.example.hms.service.support.ImagingPreAuthorisationPolicy.reconcile(order, order.getStatusUpdatedAt());
        imagingOrderRepository.save(order);
        if (preAuthorisationFollowUp != null) {
            preAuthorisationFollowUp.apply(order, preAuth);
        }
    }

    private static LocalDateTime firstNonNull(LocalDateTime... candidates) {
        for (LocalDateTime candidate : candidates) {
            if (candidate != null) {
                return candidate;
            }
        }
        return null;
    }

    private Organization resolveOrganization(Hospital hospital) {
        return hospital != null ? hospital.getOrganization() : null;
    }

    private Department resolveDepartment(UUID departmentId, Hospital hospital) {
        if (departmentId == null) {
            return null;
        }
        Department department = departmentRepository.findById(departmentId)
            .orElseThrow(() -> new ResourceNotFoundException("department.notFound", departmentId));
        if (hospital != null && department.getHospital() != null
            && !Objects.equals(department.getHospital().getId(), hospital.getId())) {
            throw new com.example.hms.exception.FieldBusinessException("departmentId", "imaging.report.departmentOtherHospital");
        }
        return department;
    }

    /** QA D1352 class (round 30): a staff of another hospital is refused on {@code field}. */
    private Staff resolveStaff(UUID staffId, Hospital hospital, String field) {
        if (staffId == null) {
            return null;
        }
        Staff staff = staffRepository.findById(staffId)
            .orElseThrow(() -> new ResourceNotFoundException("staff.notFound", staffId));
        if (hospital != null && staff.getHospital() != null
            && !Objects.equals(staff.getHospital().getId(), hospital.getId())) {
            throw new com.example.hms.exception.FieldBusinessException(field, "imaging.report.staffOtherHospital");
        }
        return staff;
    }

    /**
     * Only the two <em>attribution</em> associations are client-settable: who
     * acquired the study and who is responsible for the read. The signer and
     * the critical-finding acknowledger are stamped by their ceremonies from
     * the authenticated caller and are not reachable from a request body.
     */
    private void applyStaffAssociations(ImagingReport report,
                                        ImagingReportUpsertRequestDTO request,
                                        Hospital hospital) {
        if (request.getPerformedByStaffId() != null) {
            report.setPerformedBy(resolveStaff(request.getPerformedByStaffId(), hospital, "performedByStaffId"));
        }
        if (request.getInterpretingProviderId() != null) {
            report.setInterpretingProvider(resolveStaff(request.getInterpretingProviderId(), hospital, "interpretingProviderId"));
        } else if (report.getInterpretingProvider() == null) {
            report.setInterpretingProvider(currentStaff(hospital));
        }
    }

    /**
     * QA D930 class: who may revise, sign, cancel or void a report. Its
     * interpreting provider, or the clinician who filed it ({@code createdBy}):
     * a resident who files a draft and names the attending as interpreting
     * provider hands the attending the signature, which is the supervision
     * path. A verified super-admin in global view keeps the old reach. A
     * report with neither recorded keeps the old rule (any clinician in
     * scope). Anyone else gets 403; the report was resolved in scope first.
     */
    private void requireReportAuthor(ImagingReport report) {
        Staff interpreter = report.getInterpretingProvider();
        UUID interpreterUserId = interpreter != null && interpreter.getUser() != null
            ? interpreter.getUser().getId()
            : null;
        UUID filedBy = report.getCreatedBy();
        if ((interpreterUserId == null && filedBy == null)
                || com.example.hms.security.CallerIdentity.isGlobalSuperAdmin()) {
            return;
        }
        UUID caller = roleValidator.getCurrentUserId();
        if (caller != null && (caller.equals(interpreterUserId) || caller.equals(filedBy))) {
            return;
        }
        throw new com.example.hms.exception.ClientSafeAccessDeniedException(
            com.example.hms.utility.MessageUtil.resolveOrRaw("imaging.report.authorOnly"));
    }

    /**
     * QA D4951 (r82): the acknowledgement of a critical finding is the treating clinicians' receipt of it. The
     * radiologist (or doctor) who interpreted or signed the report is its sender: his own acknowledgement ended the
     * escalation and then refused the prescriber's, though no treating clinician had taken the call. The lab rule is
     * the same (the laboratory never reads back its own critical value). Another radiologist may still acknowledge.
     */
    private boolean requireNotReportAuthor(ImagingReport report) {
        UUID caller = roleValidator.getCurrentUserId();
        if (caller == null) {
            return false;
        }
        if (!caller.equals(userIdOf(report.getSignedBy())) && !caller.equals(userIdOf(report.getInterpretingProvider()))) {
            return false;
        }
        // Owner decision 2026-11-28 (review of #1411): in a clinic with one doctor, the author of the report is also
        // the doctor who ordered it and treats the patient; his acknowledgement stands, and is recorded as his own.
        ImagingOrder order = report.getImagingOrder();
        if (order != null && caller.equals(order.getOrderingProviderUserId())) {
            return true;
        }
        throw new com.example.hms.exception.BusinessException("imaging.report.criticalAckByAuthor");
    }

    /** The history line of a critical finding acknowledged by its author, who also ordered the study. */
    static final String SELF_ACKNOWLEDGED_NOTE = "SELF_ACKNOWLEDGED: author is the ordering provider";

    private static UUID userIdOf(Staff staff) {
        return staff != null && staff.getUser() != null ? staff.getUser().getId() : null;
    }

    /** The authenticated caller's staff profile AT THIS HOSPITAL, or null. */
    private Staff currentStaff(Hospital hospital) {
        UUID userId = roleValidator.getCurrentUserId();
        UUID hospitalId = hospital != null ? hospital.getId() : null;
        if (userId == null || hospitalId == null) {
            return null;
        }
        // Resolved at the REPORT's hospital, not "first staff row anywhere" —
        // the gap PR #473 fixed for note co-signing rather than copying.
        return staffRepository.findByUserIdAndHospitalId(userId, hospitalId).orElse(null);
    }

    private void assignVersioningForCreate(ImagingReport report, UUID imagingOrderId) {
        int nextVersion = imagingReportRepository.findTopByImagingOrder_IdOrderByReportVersionDesc(imagingOrderId)
            .map(existing -> Optional.ofNullable(existing.getReportVersion()).orElse(0) + 1)
            .orElse(1);
        report.setReportVersion(nextVersion);
        report.setLatestVersion(Boolean.TRUE);
        markExistingLatestAsHistorical(imagingOrderId, null);
    }

    private void markExistingLatestAsHistorical(UUID imagingOrderId, UUID excludeReportId) {
        imagingReportRepository.findFirstByImagingOrder_IdAndLatestVersionIsTrue(imagingOrderId)
            .filter(existing -> excludeReportId == null || !Objects.equals(existing.getId(), excludeReportId))
            .ifPresent(existing -> {
                existing.setLatestVersion(false);
                imagingReportRepository.save(existing);
            });
    }

    /**
     * QA D6104 (r94): every report carries a number to be cited by (a complaint, a second opinion, the patient's
     * copy). The authoring form never asked for one, so every report read « Non spécifié ». A number given by the
     * request is kept; otherwise {@code CR-<yyyyMMdd>-<5 characters>}, unique within the hospital.
     */
    private void assignReportNumberIfMissing(ImagingReport report, UUID hospitalId) {
        if (StringUtils.hasText(report.getReportNumber())) {
            return;
        }
        String day = LocalDateTime.now(java.time.ZoneId.systemDefault()).format(REPORT_NUMBER_DAY);
        for (int attempt = 0; attempt < REPORT_NUMBER_ATTEMPTS; attempt++) {
            StringBuilder suffix = new StringBuilder(REPORT_NUMBER_SUFFIX_LENGTH);
            for (int i = 0; i < REPORT_NUMBER_SUFFIX_LENGTH; i++) {
                suffix.append(REPORT_NUMBER_ALPHABET.charAt(REPORT_NUMBER_RNG.nextInt(REPORT_NUMBER_ALPHABET.length())));
            }
            String candidate = "CR-" + day + "-" + suffix;
            if (imagingReportRepository.findByReportNumberAndHospital_Id(candidate, hospitalId).isEmpty()) {
                report.setReportNumber(candidate);
                return;
            }
        }
        throw new BusinessException("imaging.report.numberRetry");
    }

    private void enforceUniqueReportNumber(String reportNumber, UUID hospitalId, UUID currentReportId) {
        if (!StringUtils.hasText(reportNumber) || hospitalId == null) {
            return;
        }
        imagingReportRepository.findByReportNumberAndHospital_Id(reportNumber, hospitalId)
            .filter(existing -> currentReportId == null || !Objects.equals(existing.getId(), currentReportId))
            .ifPresent(existing -> {
                throw new com.example.hms.exception.FieldBusinessException("reportNumber", "imaging.report.numberExists", reportNumber);
            });
    }

    private void appendStatusHistory(ImagingReport report,
                                     ImagingReportStatus status,
                                     String statusReason,
                                     Staff changedBy,
                                     String notes) {
        if (status == null) {
            return;
        }
        if (report.getStatusHistory() == null) {
            report.setStatusHistory(new ArrayList<>());
        }
        ImagingReportStatusHistory history = new ImagingReportStatusHistory();
        history.setImagingReport(report);
        history.setImagingOrder(report.getImagingOrder());
        history.setStatus(status);
        history.setStatusReason(statusReason);
        history.setChangedBy(changedBy);
        history.setNotes(notes);
        history.setChangedByName(displayName(changedBy));
        history.setChangedAt(LocalDateTime.now());

        report.getStatusHistory().add(history);
    }

    private String displayName(Staff staff) {
        if (staff == null) {
            return null;
        }
        if (StringUtils.hasText(staff.getFullName())) {
            return staff.getFullName();
        }
        return staff.getName();
    }

    // ── Signature ────────────────────────────────────────────────────────

    /**
     * The content the signature attests to. Field order and separator are part
     * of the contract; nulls are rendered explicitly so that a missing and an
     * empty section cannot collide into the same digest.
     */
    private String canonicalSignaturePayload(ImagingReport report, LocalDateTime signedAt) {
        return String.join("|",
            String.valueOf(report.getId()),
            String.valueOf(report.getImagingOrder() != null ? report.getImagingOrder().getId() : null),
            String.valueOf(report.getHospital() != null ? report.getHospital().getId() : null),
            String.valueOf(report.getReportVersion()),
            String.valueOf(report.getModality()),
            String.valueOf(report.getBodyRegion()),
            String.valueOf(report.getTechnique()),
            String.valueOf(report.getComparisonStudies()),
            String.valueOf(report.getFindings()),
            String.valueOf(report.getImpression()),
            String.valueOf(report.getRecommendations()),
            String.valueOf(report.getCriticalResultFlaggedAt()),
            String.valueOf(report.getSignedBy() != null ? report.getSignedBy().getId() : null),
            String.valueOf(signedAt));
    }

    private String computeSignatureDigest(String payload) {
        try {
            MessageDigest digest = MessageDigest.getInstance(SIGNATURE_ALGORITHM);
            return HexFormat.of().formatHex(digest.digest(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm not available", e);
        }
    }
}

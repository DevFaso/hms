package com.example.hms.service.imaging;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.enums.ImagingReportStatus;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ClientSafeAccessDeniedException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.ImagingOrder;
import com.example.hms.model.ImagingReport;
import com.example.hms.model.ImagingStudyImage;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.payload.dto.imaging.ImagingStudyImageDTO;
import com.example.hms.payload.dto.imaging.ImagingStudyImageWithdrawalDTO;
import com.example.hms.repository.ImagingOrderRepository;
import com.example.hms.repository.ImagingReportRepository;
import com.example.hms.repository.ImagingStudyImageRepository;
import com.example.hms.security.SecurityUtils;
import com.example.hms.security.audit.ActingAssignments;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.service.FileUploadService;
import com.example.hms.service.PatientSubjectReadGuard;
import com.example.hms.service.PatientSubjectReaderRoles;
import com.example.hms.service.support.CancelledOrders;
import com.example.hms.storage.StoredObject;
import com.example.hms.utility.MessageUtil;
import com.example.hms.utility.RoleValidator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.Objects;
import java.util.UUID;

/**
 * Key images on an imaging study (owner 2026-11-19, V316): a technician's or
 * radiologist's JPEG / PNG / WebP / exported PDF on the order or on one of
 * its reports, so the radiologist does not read blind and the prescriber
 * sees more than text.
 *
 * <p><b>Reading follows the report exactly</b> ({@code ImagingReportServiceImpl}):
 * <ul>
 *   <li>staff read their hospital's studies; another hospital's answers 404,
 *       as a missing id does;</li>
 *   <li>an administrator with no clinical imaging role reads released images
 *       only (user decision 2026-11-14);</li>
 *   <li>a patient (and staff reading their own study elsewhere, #754's rule)
 *       reads their own study's released images only. An image is released
 *       when the report it was attached to is released, or, for an image on
 *       the study itself, when the study has a released report.</li>
 * </ul>
 * Reception and billing never reach it: the controller's roles exclude them.
 *
 * <p><b>Locking follows the signature.</b> An image on a signed (or voided)
 * report, or on a study that already carries a signed report, can no longer
 * be removed; after signing, more images go on an addendum. While unlocked,
 * only its uploader or a radiologist removes it.
 *
 * <p>Every upload, read of the bytes and removal is audited, by ids only:
 * no file name and no caption reaches the audit text.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ImagingStudyImageService {

    /** More than enough key images for one study, and a bound on what one order can hold. */
    static final int MAX_IMAGES_PER_STUDY = 30;
    static final int MAX_CAPTION_LENGTH = 500;
    static final String AUDIT_ENTITY_TYPE = "IMAGING_STUDY_IMAGE";

    private static final String MSG_ORDER_NOT_FOUND = "imaging.order.notFound";
    private static final String MSG_IMAGE_NOT_FOUND = "imaging.image.notFound";

    private final ImagingStudyImageRepository imageRepository;
    private final ImagingOrderRepository orderRepository;
    private final ImagingReportRepository reportRepository;
    private final FileUploadService fileUploadService;
    private final RoleValidator roleValidator;
    private final PatientSubjectReadGuard subjectReadGuard;
    private final AuditEventLogService auditEventLogService;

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

    private ImagingSharedReach sharedReach() {
        return new ImagingSharedReach(roleValidator, recordAccessPolicy, reachRecorder);
    }

    static final String SHARED_IMAGES_READ = "Cross-hospital imaging key images read on the treatment relationship";

    /** The bytes of one image, opened; the caller (the response body) closes them. */
    public record ImageContent(StoredObject object, String contentType, UUID imageId) {
    }

    // ── Upload ───────────────────────────────────────────────────────────

    /** Ids bound per count query: well under every database's bind-parameter limit. */
    static final int WORKLIST_COUNT_CHUNK = 1000;

    /** Which of readable()'s rules a reader applies to one study's images (r94: counted in the database). */
    enum WorklistCount { ALL, STUDY_OR_RELEASED_REPORT, STUDY_ONLY, RELEASED }

    /**
     * Staff worklist metadata, with exactly list()'s visibility. All reaches are checked before
     * any count query; hidden and withdrawn attachments are never exposed through a count.
     * r94: the counts are aggregated in the database (one GROUP BY per rule, at most
     * {@link #WORKLIST_COUNT_CHUNK} ids per query), never by loading the images.
     */
    @Transactional(readOnly = true)
    public Map<UUID, Long> visibleImageCounts(List<ImagingOrder> orders) {
        Map<UUID, Long> counts = new HashMap<>();
        if (orders.isEmpty()) return counts;
        ReadScope readScope = readScope();
        Map<WorklistCount, List<UUID>> byRule = new EnumMap<>(WorklistCount.class);
        for (ImagingOrder order : orders) {
            Reach reach = reachWithinScope(order, MSG_ORDER_NOT_FOUND, order.getId(), readScope);
            byRule.computeIfAbsent(worklistCount(reach, order), ignored -> new ArrayList<>()).add(order.getId());
            counts.put(order.getId(), 0L);
        }
        for (Map.Entry<WorklistCount, List<UUID>> rule : byRule.entrySet()) {
            List<UUID> ids = rule.getValue();
            for (int from = 0; from < ids.size(); from += WORKLIST_COUNT_CHUNK) {
                List<UUID> chunk = List.copyOf(ids.subList(from, Math.min(from + WORKLIST_COUNT_CHUNK, ids.size())));
                for (Object[] row : countQuery(rule.getKey(), chunk)) {
                    counts.put((UUID) row[0], ((Number) row[1]).longValue());
                }
            }
        }
        return counts;
    }

    /** readable(), per study: the rule depends on the reach and, for a technician, on who performed it. */
    private WorklistCount worklistCount(Reach reach, ImagingOrder order) {
        return switch (reach) {
            case CLINICAL -> WorklistCount.ALL;
            case TECHNICIAN_ADMIN -> WorklistCount.STUDY_OR_RELEASED_REPORT;
            case TECHNICIAN -> performedByCaller(order)
                ? WorklistCount.STUDY_OR_RELEASED_REPORT : WorklistCount.STUDY_ONLY;
            case ADMIN, AS_PATIENT, SHARED -> WorklistCount.RELEASED;
        };
    }

    private List<Object[]> countQuery(WorklistCount rule, List<UUID> ids) {
        return switch (rule) {
            case ALL -> imageRepository.countWorklistAll(ids);
            case STUDY_OR_RELEASED_REPORT -> imageRepository.countWorklistStudyOrReleasedReport(ids);
            case STUDY_ONLY -> imageRepository.countWorklistStudyOnly(ids);
            case RELEASED -> imageRepository.countWorklistReleased(ids);
        };
    }

    /**
     * Attach one image to a study, or to one of its unsigned reports.
     *
     * @param reportId null to attach to the study itself (refused once the study has a signed
     *                 report: the image then belongs on an addendum)
     */
    @Transactional(rollbackFor = IOException.class)
    public ImagingStudyImageDTO upload(UUID orderId, UUID reportId, MultipartFile file, String caption)
            throws IOException {
        ImagingOrder order = loadOrderInScope(orderId);
        CancelledOrders.requireNotCancelled(order.getStatus(), "imaging.order.cancelled.locked");
        if (order.getHospital() == null) {
            throw new BusinessException("imaging.report.orderWithoutHospital");
        }
        // QA D4140, D4142: an image of the study belongs to an exam that took place.
        new ImagingOrderAuthorisation(roleValidator).requireExamTookPlace(order);
        List<ImagingReport> reports = reportRepository.findByImagingOrder_IdOrderByReportVersionDesc(orderId);
        ImagingReport report = null;
        // Policy rule 3 (provisional): a technician attaches images to the study, never to a
        // report (they add nothing to a report).
        boolean technician = roles().actsAsTechnician(order);
        if (reportId != null && technician) {
            throw new ClientSafeAccessDeniedException(MessageUtil.resolveOrRaw("imaging.image.technicianStudyOnly"));
        }
        if (reportId != null) {
            report = reports.stream().filter(r -> reportId.equals(r.getId())).findFirst()
                .orElseThrow(() -> new ResourceNotFoundException("imaging.report.notFound", reportId));
            if (reportLocked(report)) {
                throw new BusinessException("imaging.image.reportSigned");
            }
        } else if (reports.stream().anyMatch(ImagingReport::isSigned)) {
            throw new BusinessException("imaging.image.studySigned");
        }
        if (imageRepository.countByImagingOrder_Id(orderId) >= MAX_IMAGES_PER_STUDY) {
            throw new BusinessException("imaging.image.tooMany", MAX_IMAGES_PER_STUDY);
        }
        String cleanCaption = cleanCaption(caption);

        FileUploadService.StoredFileDescriptor stored = fileUploadService.uploadImagingImage(file);
        ImagingStudyImage image = ImagingStudyImage.builder()
            .imagingOrder(order)
            .imagingReport(report)
            .hospitalId(order.getHospital().getId())
            .storageKey(stored.storageKey())
            .contentType(stored.contentType())
            .sizeBytes(stored.sizeBytes())
            .sha256(stored.sha256())
            .caption(cleanCaption)
            .uploadedByUserId(roleValidator.getCurrentUserId())
            .build();
        try {
            image = imageRepository.save(image);
        } catch (RuntimeException ex) {
            // The row did not land: the stored bytes would be an orphan nobody can read.
            removeStoredQuietly(stored.storageKey());
            throw ex;
        }
        audit(AuditEventType.IMAGING_IMAGE_UPLOADED, order, image.getId(),
            "Imaging image " + image.getId() + " attached to imaging order " + order.getId()
                + (report != null ? " (report " + report.getId() + ")" : ""));
        return toStaffDto(image, false, technician, reports);
    }

    // ── Reads ────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<ImagingStudyImageDTO> list(UUID orderId) {
        // QA R116-P5-01: another hospital's study is loaded too; reachOf then decides who reads it.
        ImagingOrder order = orderRepository.findById(orderId)
            .or(() -> orderRepository.findByIdUnscoped(orderId))
            .orElseThrow(() -> new ResourceNotFoundException(MSG_ORDER_NOT_FOUND, orderId));
        Reach reach = reachOf(order, MSG_ORDER_NOT_FOUND, orderId);
        List<ImagingReport> reports = reportRepository.findByImagingOrder_IdOrderByReportVersionDesc(orderId);
        boolean studyReleased = reports.stream().anyMatch(ImagingReport::isReleasedToPatient);
        // What the technician may still edit is decided once, for the screen's flags (never a refusal).
        boolean technicianWriter = reach != Reach.AS_PATIENT && reach != Reach.SHARED && order.getHospital() != null
            && roles().technicianWriterAt(order.getHospital().getId());
        List<ImagingStudyImageDTO> images = imageRepository.findByImagingOrder_IdOrderByCreatedAtAsc(orderId).stream()
            // QA D2464: a withdrawn image is kept for the record and shown to no reader.
            .filter(image -> !image.isWithdrawn())
            .filter(image -> readable(reach, image, studyReleased, order))
            // QA R116-P5-01: another hospital's reader gets the read-only copy, as the patient does.
            .sorted(StudyImageOrder.BY_CAPTION)
            .map(image -> reach == Reach.AS_PATIENT || reach == Reach.SHARED ? toPatientDto(image)
                : toStaffDto(image, reach == Reach.ADMIN, technicianWriter, reports))
            .toList();
        if (reach == Reach.SHARED && !images.isEmpty()) {
            sharedReach().record(order, roleValidator.requireActiveHospitalId(), SHARED_IMAGES_READ);
        }
        return images;
    }

    /** Open one image's bytes for its reader; audited as a read every time. */
    @Transactional(readOnly = true)
    public ImageContent readContent(UUID imageId) {
        ImagingStudyImage image = imageRepository.findById(imageId)
            .orElseThrow(() -> new ResourceNotFoundException(MSG_IMAGE_NOT_FOUND, imageId));
        ImagingOrder order = image.getImagingOrder();
        Reach reach = reachOf(order, MSG_IMAGE_NOT_FOUND, imageId);
        if (image.isWithdrawn()) {
            throw new ResourceNotFoundException(MSG_IMAGE_NOT_FOUND, imageId);
        }
        if (reach != Reach.CLINICAL) {
            boolean studyReleased = reportRepository.findByImagingOrder_IdOrderByReportVersionDesc(order.getId())
                .stream().anyMatch(ImagingReport::isReleasedToPatient);
            if (!readable(reach, image, studyReleased, order)) {
                throw new ResourceNotFoundException(MSG_IMAGE_NOT_FOUND, imageId);
            }
        }
        StoredObject object = fileUploadService.openStoredFile(image.getStorageKey(),
            FileUploadService.IMAGING_IMAGES_PATH);
        audit(AuditEventType.DATA_ACCESS, order, image.getId(),
            "Imaging image " + image.getId() + " of imaging order " + order.getId() + " viewed");
        if (reach == Reach.SHARED) {
            sharedReach().record(order, roleValidator.requireActiveHospitalId(), SHARED_IMAGES_READ);
        }
        return new ImageContent(object, image.getContentType(), image.getId());
    }

    // ── Removal ──────────────────────────────────────────────────────────

    private static String requireReason(String reason) {
        String cleanReason = reason == null ? "" : reason.trim();
        if (cleanReason.isEmpty()) {
            throw new com.example.hms.exception.FieldBusinessException("reason", "imaging.image.withdrawReasonRequired");
        }
        if (cleanReason.length() > MAX_CAPTION_LENGTH) {
            throw new com.example.hms.exception.FieldBusinessException("reason", "imaging.image.withdrawReasonTooLong",
                MAX_CAPTION_LENGTH);
        }
        return cleanReason;
    }

    @Transactional(rollbackFor = IOException.class)
    public void delete(UUID imageId, String reason) throws IOException {
        ImagingStudyImage image = imageRepository.findById(imageId)
            .orElseThrow(() -> new ResourceNotFoundException(MSG_IMAGE_NOT_FOUND, imageId));
        ImagingOrder order = image.getImagingOrder();
        if (!orderInScope(order) || image.isWithdrawn()) {
            throw new ResourceNotFoundException(MSG_IMAGE_NOT_FOUND, imageId);
        }
        // QA D2915: whoever holds no exam role at the order's hospital is refused, whatever their token names.
        roles().actsAsTechnician(order);
        List<ImagingReport> reports = reportRepository.findByImagingOrder_IdOrderByReportVersionDesc(order.getId());
        if (locked(image, reports)) {
            throw new BusinessException("imaging.image.locked");
        }
        if (!mayRemove(image)) {
            throw new ClientSafeAccessDeniedException(MessageUtil.resolveOrRaw("imaging.image.removeNotAllowed"));
        }
        String explanation = requireReason(reason);
        String key = image.getStorageKey();
        imageRepository.delete(image);
        imageRepository.flush();
        fileUploadService.deleteStoredFile(key, FileUploadService.IMAGING_IMAGES_PATH);
        audit(AuditEventType.IMAGING_IMAGE_DELETED, order, imageId,
            "Imaging image " + imageId + " removed from imaging order " + order.getId(), explanation);
    }

    // ── Withdrawal and caption correction (QA D2464 / D2466, r64) ────────

    /**
     * Withdraw a locked image (a wrong image, a wrong patient's) with a reason.
     * The row and the stored file are kept for the record and the audit; every
     * reader stops seeing it. An unlocked image is removed instead.
     */
    @Transactional
    public void withdraw(UUID imageId, String reason) {
        ImagingStudyImage image = loadInScope(imageId);
        // Withdrawn once: a second call never overwrites the reason (QA D1186 class).
        if (image.isWithdrawn()) {
            throw new ResourceNotFoundException(MSG_IMAGE_NOT_FOUND, imageId);
        }
        String cleanReason = requireReason(reason);
        List<ImagingReport> reports =
            reportRepository.findByImagingOrder_IdOrderByReportVersionDesc(image.getImagingOrder().getId());
        if (!locked(image, reports)) {
            throw new BusinessException("imaging.image.withdrawNotLocked");
        }
        // QA D2915: a signed record is changed by who interprets AT the order's hospital.
        roles().requireInterpreter(image.getImagingOrder());
        if (!mayWithdraw(image, reports)) {
            throw new ClientSafeAccessDeniedException(MessageUtil.resolveOrRaw("imaging.image.withdrawNotAllowed"));
        }
        image.setWithdrawnAt(java.time.LocalDateTime.now());
        image.setWithdrawnByUserId(roleValidator.getCurrentUserId());
        image.setWithdrawalReason(cleanReason);
        imageRepository.save(image);
        audit(AuditEventType.IMAGING_IMAGE_WITHDRAWN, image.getImagingOrder(), imageId,
            "Imaging image " + imageId + " withdrawn from imaging order " + image.getImagingOrder().getId());
    }

    /** Correct an image's caption (its uploader or a radiologist), audited. */
    @Transactional
    public ImagingStudyImageDTO updateCaption(UUID imageId, String caption) {
        ImagingStudyImage image = loadInScope(imageId);
        // A withdrawn image is closed to every edit, as it is to every reader.
        if (image.isWithdrawn()) {
            throw new ResourceNotFoundException(MSG_IMAGE_NOT_FOUND, imageId);
        }
        if (!mayRemove(image)) {
            throw new ClientSafeAccessDeniedException(MessageUtil.resolveOrRaw("imaging.image.captionNotAllowed"));
        }
        // Policy rule 3 (provisional): once the image is locked by a signature it belongs to the
        // signed record; a technician no longer changes its caption (a radiologist does).
        boolean technician = roles().actsAsTechnician(image.getImagingOrder());
        if (technician && technicianLockedOut(image)) {
            throw new ClientSafeAccessDeniedException(MessageUtil.resolveOrRaw("imaging.image.technicianCaptionLocked"));
        }
        image.setCaption(cleanCaption(caption));
        image.setCaptionUpdatedAt(java.time.LocalDateTime.now());
        image.setCaptionUpdatedByUserId(roleValidator.getCurrentUserId());
        ImagingStudyImage saved = imageRepository.save(image);
        audit(AuditEventType.IMAGING_IMAGE_CAPTION_UPDATED, image.getImagingOrder(), imageId,
            "Imaging image " + imageId + " caption corrected on imaging order " + image.getImagingOrder().getId());
        return toStaffDto(saved, false, technician,
            reportRepository.findByImagingOrder_IdOrderByReportVersionDesc(image.getImagingOrder().getId()));
    }

    /** An image of a study in the caller's hospital; another hospital's answers as a missing id. */
    private ImagingStudyImage loadInScope(UUID imageId) {
        ImagingStudyImage image = imageRepository.findById(imageId)
            .orElseThrow(() -> new ResourceNotFoundException(MSG_IMAGE_NOT_FOUND, imageId));
        if (!orderInScope(image.getImagingOrder())) {
            throw new ResourceNotFoundException(MSG_IMAGE_NOT_FOUND, imageId);
        }
        return image;
    }

    /**
     * A radiologist of the order's hospital, or the clinician who signed the report the image
     * belongs to (for an image on the study itself, a signed report of the study).
     */
    private boolean mayWithdraw(ImagingStudyImage image, List<ImagingReport> studyReports) {
        if (roles().radiologistAt(image.getImagingOrder())) {
            return true;
        }
        UUID caller = roleValidator.getCurrentUserId();
        if (caller == null) {
            return false;
        }
        List<ImagingReport> signedBy = image.getImagingReport() != null
            ? List.of(image.getImagingReport())
            : studyReports;
        return signedBy.stream()
            .filter(ImagingReport::isSigned)
            .map(ImagingReport::getSignedBy)
            .filter(Objects::nonNull)
            .anyMatch(signer -> signer.getUser() != null && caller.equals(signer.getUser().getId()));
    }

    /**
     * The study's withdrawn images, for the record: when, by whom and why (QA D1225: a stored
     * reason is read somewhere). Metadata only; the bytes stay unreadable. Hospital-scoped.
     */
    @Transactional(readOnly = true)
    public List<ImagingStudyImageWithdrawalDTO> withdrawn(UUID orderId) {
        ImagingOrder order = loadOrderInScope(orderId);
        // Policy rule 3: a technician reads what became of the study's images, and of a report's
        // only where they read the report (a withdrawn image was signed, hence released).
        // An administrator reads the whole trail (metadata only), as the care team does.
        Reach reach = switch (roles().reader(order)) {
            case TECHNICIAN -> Reach.TECHNICIAN;
            case TECHNICIAN_ADMINISTRATOR -> Reach.TECHNICIAN_ADMIN;
            case CLINICAL, ADMINISTRATOR -> Reach.CLINICAL;
        };
        return imageRepository.findByImagingOrder_IdOrderByCreatedAtAsc(order.getId()).stream()
            .filter(ImagingStudyImage::isWithdrawn)
            .filter(image -> readable(reach, image, true, order))
            .sorted(StudyImageOrder.BY_CAPTION)
            .map(image -> new ImagingStudyImageWithdrawalDTO(image.getId(), order.getId(), reportIdOf(image),
                image.getCaption(), image.getWithdrawnAt(), image.getWithdrawnByUserId(),
                image.getWithdrawalReason()))
            .toList();
    }

    // ── Rules ────────────────────────────────────────────────────────────

    /**
     * How the caller reads a study: clinically, as an administrator, as its patient, or (policy
     * rule 3) as an imaging technician, alone or beside an administrative role.
     */
    /**
     * {@code SHARED} (QA R116-P5-01): the care team of another hospital, on the patient's
     * record-access policy ({@link ImagingSharedReach}). It reads the released images, read-only.
     */
    enum Reach { CLINICAL, ADMIN, AS_PATIENT, TECHNICIAN, TECHNICIAN_ADMIN, SHARED }

    /**
     * Whether this reader sees the image. The care team sees every image; an administrator and
     * the patient, the released ones. Policy rule 3 (provisional): an imaging technician sees the
     * STUDY's images (what was acquired, before any release), and an image that belongs to a
     * REPORT only as they read that report: released, and of an exam they performed (or, beside an
     * administrative role, any released one). A draft report's attachment is never theirs.
     */
    private boolean readable(Reach reach, ImagingStudyImage image, boolean studyReleased, ImagingOrder order) {
        if (reach == Reach.CLINICAL) {
            return true;
        }
        if (reach == Reach.TECHNICIAN || reach == Reach.TECHNICIAN_ADMIN) {
            ImagingReport report = image.getImagingReport();
            if (report == null) {
                return true;
            }
            return report.isReleasedToPatient() && (reach == Reach.TECHNICIAN_ADMIN || performedByCaller(order));
        }
        return released(image, studyReleased);
    }

    /** The exam record names the caller as who performed it (stamped from the session at its start). */
    private boolean performedByCaller(ImagingOrder order) {
        UUID caller = roleValidator.getCurrentUserId();
        return caller != null && caller.equals(order.getPerformedByUserId());
    }

    /**
     * The report's reading rule, applied to the study. Anything the caller may not read answers
     * as a missing id ({@code missingKey}), before any other check can answer differently.
     */
    private Reach reachOf(ImagingOrder order, String missingKey, UUID requestedId) {
        return reachWithinScope(order, missingKey, requestedId, readScope());
    }

    /** Per read invocation, never cached across requests or callers. */
    private record ReadScope(boolean patientOnly, UUID hospitalId, Map<UUID, Reach> staffReaches) { }

    private ReadScope readScope() {
        boolean patientOnly = subjectReadGuard.isPatientOnly(PatientSubjectReaderRoles.IMAGING_REPORT_READS);
        return new ReadScope(patientOnly, patientOnly ? null : roleValidator.requireActiveHospitalId(), new HashMap<>());
    }

    private Reach reachWithinScope(ImagingOrder order, String missingKey, UUID requestedId, ReadScope scope) {
        if (scope.patientOnly()) {
            if (!subjectReadGuard.callerOwns(order.getPatient())) {
                throw new ResourceNotFoundException(missingKey, requestedId);
            }
            return Reach.AS_PATIENT;
        }
        if (!orderInScope(order, scope.hospitalId())) {
            // Ownership belongs to each order, never to the cached staff role.
            if (subjectReadGuard.ownsAsItsPatient(order.getPatient())) {
                return Reach.AS_PATIENT;
            }
            // QA R116-P5-01: the chart of another hospital that lists the study reads its released images.
            if (sharedReach().admits(order, scope.hospitalId())) {
                return Reach.SHARED;
            }
            throw new ResourceNotFoundException(missingKey, requestedId);
        }
        UUID hospitalId = order.getHospital() != null && order.getHospital().getId() != null
            ? order.getHospital().getId() : scope.hospitalId();
        // Assignment-backed role checks are identical for every study of this
        // hospital in this read. Performed-by and release checks remain per image.
        return scope.staffReaches().computeIfAbsent(hospitalId, ignored -> switch (roles().reader(order)) {
            case CLINICAL -> Reach.CLINICAL;
            case TECHNICIAN -> Reach.TECHNICIAN;
            case TECHNICIAN_ADMINISTRATOR -> Reach.TECHNICIAN_ADMIN;
            case ADMINISTRATOR -> Reach.ADMIN;
        });
    }

    private ImagingOrder loadOrderInScope(UUID orderId) {
        ImagingOrder order = orderRepository.findById(orderId)
            .orElseThrow(() -> new ResourceNotFoundException(MSG_ORDER_NOT_FOUND, orderId));
        if (!orderInScope(order)) {
            throw new ResourceNotFoundException(MSG_ORDER_NOT_FOUND, orderId);
        }
        return order;
    }

    private boolean orderInScope(ImagingOrder order) {
        return orderInScope(order, roleValidator.requireActiveHospitalId());
    }

    private boolean orderInScope(ImagingOrder order, UUID scope) {
        return scope == null || order.getHospital() == null || scope.equals(order.getHospital().getId());
    }

    /** Released to the patient: its report is, or (on the study itself) the study has a released report. */
    static boolean released(ImagingStudyImage image, boolean studyReleased) {
        ImagingReport report = image.getImagingReport();
        return report != null ? report.isReleasedToPatient() : studyReleased;
    }

    /** A signed or voided report takes no new image and gives none up. */
    static boolean reportLocked(ImagingReport report) {
        return report.isSigned()
            || report.getReportStatus() == ImagingReportStatus.CANCELLED
            || report.getReportStatus() == ImagingReportStatus.ERROR;
    }

    static boolean locked(ImagingStudyImage image, List<ImagingReport> studyReports) {
        ImagingReport report = image.getImagingReport();
        if (report != null) {
            return reportLocked(report);
        }
        return studyReports.stream().anyMatch(ImagingReport::isSigned);
    }

    /** QA D2915: what the caller is at the order's hospital; never the role their token names. */
    private ImagingRoleScope roles() {
        return new ImagingRoleScope(roleValidator);
    }

    /** For a caller acting as a technician: an image a signature has locked, or a report's own image. */
    private boolean technicianLockedOut(ImagingStudyImage image) {
        return image.getImagingReport() != null || locked(image,
            reportRepository.findByImagingOrder_IdOrderByReportVersionDesc(image.getImagingOrder().getId()));
    }

    private boolean mayRemove(ImagingStudyImage image) {
        UUID caller = roleValidator.getCurrentUserId();
        if (caller != null && caller.equals(image.getUploadedByUserId())) {
            return true;
        }
        return roles().radiologistAt(image.getImagingOrder());
    }

    private static String cleanCaption(String caption) {
        if (!StringUtils.hasText(caption)) {
            return null;
        }
        String trimmed = caption.trim();
        if (trimmed.length() > MAX_CAPTION_LENGTH) {
            throw new BusinessException("imaging.image.captionTooLong", MAX_CAPTION_LENGTH);
        }
        return trimmed;
    }

    // ── Views ────────────────────────────────────────────────────────────

    private ImagingStudyImageDTO toStaffDto(ImagingStudyImage image, boolean adminReader, boolean technicianWriter,
                                            List<ImagingReport> reports) {
        boolean locked = locked(image, reports);
        boolean deletable = !adminReader && !locked && mayRemove(image);
        // Policy rule 3: a technician's caption edit ends at the signature, and never touches a report's image.
        boolean technicianClosed = technicianWriter && (locked || image.getImagingReport() != null);
        boolean captionEditable = !adminReader && !technicianClosed && mayRemove(image);
        boolean withdrawable = !adminReader && locked && mayWithdraw(image, reports);
        return new ImagingStudyImageDTO(image.getId(), image.getImagingOrder().getId(), reportIdOf(image),
            image.getContentType(), image.getSizeBytes(), image.getCaption(), image.getCreatedAt(),
            image.getUploadedByUserId(), locked, deletable, captionEditable, withdrawable);
    }

    private static ImagingStudyImageDTO toPatientDto(ImagingStudyImage image) {
        return new ImagingStudyImageDTO(image.getId(), image.getImagingOrder().getId(), reportIdOf(image),
            image.getContentType(), image.getSizeBytes(), image.getCaption(), image.getCreatedAt(),
            null, true, false, false, false);
    }

    private static UUID reportIdOf(ImagingStudyImage image) {
        return image.getImagingReport() != null ? image.getImagingReport().getId() : null;
    }

    // ── Audit ────────────────────────────────────────────────────────────

    /** Best effort, ids only: a failed audit write never fails the clinical action. */
    private void audit(AuditEventType type, ImagingOrder order, UUID imageId, String description) {
        audit(type, order, imageId, description, null);
    }

    private void audit(AuditEventType type, ImagingOrder order, UUID imageId, String description, String reason) {
        try {
            Authentication auth = SecurityContextHolder.getContext().getAuthentication();
            UUID patientId = order.getPatient() != null ? order.getPatient().getId() : null;
            UUID hospitalId = order.getHospital() != null ? order.getHospital().getId() : null;
            auditEventLogService.logEvent(AuditEventRequestDTO.builder()
                .userName(SecurityUtils.getCurrentUsername())
                .userId(roleValidator.getCurrentUserId())
                .hospitalId(hospitalId)
                .roleName(ActingAssignments.roleName(null, ActingAssignments.actingRoles(auth)))
                .patientId(patientId)
                .eventType(type)
                .entityType(AUDIT_ENTITY_TYPE)
                .resourceId(Objects.toString(imageId, null))
                .eventDescription(description)
                .details(reason == null ? null : java.util.Map.of("reason", reason))
                .status(AuditStatus.SUCCESS)
                .build());
        } catch (RuntimeException ex) {
            log.warn("Audit emit failed for imaging image {}: {}", imageId, ex.getMessage());
        }
    }

    private void removeStoredQuietly(String storageKey) {
        try {
            fileUploadService.deleteStoredFile(storageKey, FileUploadService.IMAGING_IMAGES_PATH);
        } catch (IOException | RuntimeException ex) {
            log.warn("Orphaned imaging image could not be removed from storage: {}", ex.getMessage());
        }
    }
}

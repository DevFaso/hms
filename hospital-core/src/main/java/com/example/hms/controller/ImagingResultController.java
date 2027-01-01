package com.example.hms.controller;

import com.example.hms.enums.ImagingModality;
import com.example.hms.enums.ImagingReportStatus;
import com.example.hms.payload.dto.imaging.ImagingReportResponseDTO;
import com.example.hms.payload.dto.imaging.ImagingReportStatusUpdateRequestDTO;
import com.example.hms.payload.dto.imaging.ImagingReportUpsertRequestDTO;
import com.example.hms.service.ImagingCriticalNotificationService;
import com.example.hms.service.ImagingReportService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The radiology reading room.
 *
 * <p>Until Tier 2 item 26 this controller was read-only in practice:
 * {@code ImagingReportService.createReport} and {@code updateReport} existed
 * and were unit-tested but had no endpoint, so no imaging report could ever be
 * created and the portal's Results view listed rows that could not exist.
 *
 * <p><b>Class-level {@code @PreAuthorize} is load-bearing.</b> There is no
 * {@code /imaging/**} matcher in {@code SecurityConfig}, so these paths ride
 * {@code anyRequest().authenticated()} — a method with a forgotten annotation
 * would otherwise be reachable by every authenticated principal, patients
 * included. The class-level rule is the union of the method rules, so an
 * un-annotated method fails closed rather than open (the {@code /recalls}
 * precedent from PR #476).
 */
@RestController
@RequestMapping("/imaging/results")
@Validated
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('SUPER_ADMIN','HOSPITAL_ADMIN','DOCTOR','NURSE','MIDWIFE','RADIOLOGIST','IMAGING_TECHNICIAN','PATIENT')")
// Policy rule 3 (2026-11-20, provisional): the imaging technician is admitted to the three report
// reads only, where the service gives them the released reports of exams they performed. No write
// below names them: they never author, sign, void or acknowledge.
@Tag(name = "Imaging Results", description = "Author, sign, and read radiology reports; acknowledge critical findings")
public class ImagingResultController {

    private final ImagingReportService imagingReportService;
    private final ImagingCriticalNotificationService criticalNotificationService;

    // ── Authoring ────────────────────────────────────────────────────────

    @PostMapping
    @com.example.hms.security.audit.WriteAudited(entity = com.example.hms.security.audit.ImagingWriteAudit.REPORT,
        eventType = com.example.hms.enums.AuditEventType.IMAGING_REPORT_CREATED)
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'RADIOLOGIST','DOCTOR')")
    @Operation(summary = "Author an imaging report",
               description = "File a new report against an imaging order. Version numbering is derived "
                   + "server-side. A study that already carries a signed report only accepts an "
                   + "ADDENDUM, CORRECTED or AMENDED follow-up.")
    public ResponseEntity<ImagingReportResponseDTO> createReport(
        @Valid @RequestBody ImagingReportUpsertRequestDTO request
    ) {
        ImagingReportResponseDTO report = imagingReportService.createReport(request);
        com.example.hms.security.audit.ImagingWriteAudit.wrote(report);
        return ResponseEntity.status(HttpStatus.CREATED).body(report);
    }

    @PutMapping("/{reportId}")
    @com.example.hms.security.audit.WriteAudited(entity = com.example.hms.security.audit.ImagingWriteAudit.REPORT,
        eventType = com.example.hms.enums.AuditEventType.IMAGING_REPORT_UPDATED)
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'RADIOLOGIST','DOCTOR')")
    @Operation(summary = "Revise an unsigned imaging report",
               description = "Signed reports are closed to edits; corrections are filed as a new version.")
    public ResponseEntity<ImagingReportResponseDTO> updateReport(
        @PathVariable UUID reportId,
        @Valid @RequestBody ImagingReportUpsertRequestDTO request
    ) {
        ImagingReportResponseDTO report = imagingReportService.updateReport(reportId, request);
        com.example.hms.security.audit.ImagingWriteAudit.wrote(report);
        return ResponseEntity.ok(report);
    }

    @PostMapping("/{reportId}/sign")
    @com.example.hms.security.audit.WriteAudited(entity = com.example.hms.security.audit.ImagingWriteAudit.REPORT,
        eventType = com.example.hms.enums.AuditEventType.IMAGING_REPORT_SIGNED)
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'RADIOLOGIST','DOCTOR')")
    @Operation(summary = "Sign an imaging report",
               description = "The only path to FINAL. Signer identity and time come from the "
                   + "authenticated caller, never the request body, and a SHA-256 digest over the "
                   + "report content is stored as tamper-evidence. Re-signing is refused.")
    public ResponseEntity<ImagingReportResponseDTO> signReport(@PathVariable UUID reportId) {
        ImagingReportResponseDTO report = imagingReportService.signReport(reportId);
        com.example.hms.security.audit.ImagingWriteAudit.wrote(report);
        return ResponseEntity.ok(report);
    }

    // ── Reads ────────────────────────────────────────────────────────────

    /**
     * QA D2306 (r63): a saved, unsigned read was hard to find again (the
     * results list opens on « Définitif »). The reads waiting for the caller's
     * signature, at the active hospital, oldest first.
     */
    @GetMapping("/to-sign")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'RADIOLOGIST','DOCTOR')")
    @Operation(summary = "Imaging reports waiting for my signature",
               description = "Unsigned, not voided reports the caller filed or interprets, at the active hospital.")
    public ResponseEntity<List<ImagingReportResponseDTO>> getReportsToSign() {
        return ResponseEntity.ok(imagingReportService.getReportsAwaitingMySignature());
    }

    @GetMapping("/{reportId}")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','HOSPITAL_ADMIN','DOCTOR','NURSE','MIDWIFE','RADIOLOGIST','IMAGING_TECHNICIAN','PATIENT')")
    @Operation(summary = "Get imaging report by ID",
               description = "Retrieve full imaging report with findings, impression, and PACS viewer URL")
    public ResponseEntity<ImagingReportResponseDTO> getReport(@PathVariable UUID reportId) {
        ImagingReportResponseDTO report = imagingReportService.getReport(reportId);
        return ResponseEntity.ok(report);
    }

    @GetMapping("/order/{orderId}")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','HOSPITAL_ADMIN','DOCTOR','NURSE','MIDWIFE','RADIOLOGIST','IMAGING_TECHNICIAN','PATIENT')")
    @Operation(summary = "Get latest report for imaging order",
               description = "Retrieve the most recent report version for a specific imaging order")
    public ResponseEntity<ImagingReportResponseDTO> getLatestReportForOrder(@PathVariable UUID orderId) {
        ImagingReportResponseDTO report = imagingReportService.getLatestReportForOrder(orderId);
        return ResponseEntity.ok(report);
    }

    // The rows are one patient's; the request names the parent record, so the patient is read from them.
    @com.example.hms.security.audit.PatientAccessAudited(fromAnswer = true)
    @GetMapping("/order/{orderId}/all")
    // NURSE reads the history because addenda live in it — "findings revised,
    // suspicious mass" is exactly the version a ward nurse must act on. The
    // sibling GET /order/{orderId} has always admitted NURSE and returns the
    // latest report, which may itself be PRELIMINARY, so withholding the
    // history never implemented "no unconfirmed reads for non-physicians";
    // that policy would be a filter on report status, not on this endpoint.
    // QA D856: MIDWIFE too. A midwife orders and lists imaging (ImagingOrderController
    // admits her on both), so the order detail she opens must read its reports.
    // Policy rule 3 (provisional): the imaging technician too, for the released reports of the
    // exams they performed only (ImagingReportServiceImpl).
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','HOSPITAL_ADMIN','DOCTOR','RADIOLOGIST','NURSE','MIDWIFE','IMAGING_TECHNICIAN')")
    @Operation(summary = "Get all report versions for imaging order",
               description = "Retrieve complete history of report versions (preliminary, final, addenda)")
    public ResponseEntity<List<ImagingReportResponseDTO>> getAllReportsForOrder(@PathVariable UUID orderId) {
        List<ImagingReportResponseDTO> reports = imagingReportService.getReportsForOrder(orderId);
        return ResponseEntity.ok(reports);
    }

    @GetMapping("/hospital/{hospitalId}")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','HOSPITAL_ADMIN','DOCTOR','RADIOLOGIST')")
    @Operation(summary = "List imaging reports for hospital",
               description = "Filter by status (e.g., PRELIMINARY, FINAL) or modality (CT, MRI, X-RAY). "
                   + "The path hospital must be the caller's active hospital; super-admins may name any.")
    public ResponseEntity<List<ImagingReportResponseDTO>> getReportsByHospital(
        @PathVariable UUID hospitalId,
        @RequestParam(required = false) ImagingReportStatus status,
        @RequestParam(required = false) ImagingModality modality
    ) {
        List<ImagingReportResponseDTO> reports;

        if (status != null) {
            reports = imagingReportService.getReportsByHospitalAndStatus(hospitalId, status);
        } else if (modality != null) {
            reports = imagingReportService.getReportsByHospitalAndModality(hospitalId, modality);
        } else {
            // If no filter specified, return by status=FINAL as default
            reports = imagingReportService.getReportsByHospitalAndStatus(hospitalId, ImagingReportStatus.FINAL);
        }

        return ResponseEntity.ok(reports);
    }

    // ── Administrative + critical findings ───────────────────────────────

    @PutMapping("/{reportId}/status")
    @com.example.hms.security.audit.WriteAudited(entity = com.example.hms.security.audit.ImagingWriteAudit.REPORT,
        eventType = com.example.hms.enums.AuditEventType.IMAGING_REPORT_VOIDED)
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'RADIOLOGIST','DOCTOR')")
    @Operation(summary = "Cancel or void an unsigned report",
               description = "Administrative outcomes only (CANCELLED, ERROR) and a reason is required. "
                   + "Content states come from authoring the report and FINAL only from signing it.")
    public ResponseEntity<ImagingReportResponseDTO> updateReportStatus(
        @PathVariable UUID reportId,
        @Valid @RequestBody ImagingReportStatusUpdateRequestDTO request
    ) {
        ImagingReportResponseDTO report = imagingReportService.updateReportStatus(reportId, request);
        com.example.hms.security.audit.ImagingWriteAudit.wrote(report);
        return ResponseEntity.ok(report);
    }

    /**
     * Acknowledge a critical finding.
     *
     * <p>This endpoint could not succeed before Tier 2 item 26. It built a
     * {@code ImagingReportStatusUpdateRequestDTO} carrying only a staff id and
     * a reason, and {@code updateReportStatus} throws when the payload has no
     * status — so every call returned 400. Even had it passed, it wrote a
     * status-history row and never touched
     * {@code criticalResultAcknowledgedBy} or {@code ...At}, so nothing was
     * acknowledged. And the acknowledging clinician arrived as a query
     * parameter, meaning a caller could name someone else as having taken the
     * call. All three are fixed: the service stamps the authenticated caller.
     */
    @PutMapping("/{reportId}/acknowledge-critical")
    // The service states the row's patient and whether the author acknowledged his own finding (WriteAuditDetail).
    @com.example.hms.security.audit.WriteAudited(entity = com.example.hms.security.audit.ImagingWriteAudit.REPORT,
        eventType = com.example.hms.enums.AuditEventType.IMAGING_CRITICAL_ACKNOWLEDGED)
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'DOCTOR','RADIOLOGIST')")
    @Operation(summary = "Acknowledge critical imaging result",
               description = "Records the authenticated clinician as having taken responsibility for a "
                   + "critical finding. Refused when the report carries no critical flag.")
    public ResponseEntity<ImagingReportResponseDTO> acknowledgeCriticalResult(@PathVariable UUID reportId) {
        return ResponseEntity.ok(imagingReportService.acknowledgeCriticalResult(reportId));
    }

    /**
     * Run the critical-finding escalation sweep now.
     *
     * <p>Twin of {@code POST /lab-results/critical-escalation/run}: the
     * scheduled sweep runs every five minutes, and a manual trigger is what
     * makes the loop testable in a deployed environment without waiting for it.
     */
    @PostMapping("/critical-escalation/run")
    @com.example.hms.security.audit.WriteAudited(entity = com.example.hms.security.audit.ImagingWriteAudit.REPORT,
        eventType = com.example.hms.enums.AuditEventType.IMAGING_CRITICAL_ESCALATION_RUN)
    @PreAuthorize("hasRole('SUPER_ADMIN') or hasRole('HOSPITAL_ADMIN')")
    @Operation(summary = "Run the critical imaging escalation sweep",
               description = "Escalates critical findings still unacknowledged past the configured delay. "
                   + "Returns the number of reports escalated on this pass; 409 with skipped=true when another "
                   + "run (the scheduled sweep or another operator) holds the escalation lock.")
    public ResponseEntity<Map<String, Object>> runCriticalEscalation() {
        Integer escalated = criticalNotificationService.escalateOverdue();
        if (escalated == null) {
            // The scheduled sweep (or another operator) holds the lock: this call
            // did not run. Say so — a 0 here would read as "nothing overdue".
            return ResponseEntity.status(409).body(Map.of("escalated", 0, "skipped", true));
        }
        return ResponseEntity.ok(Map.of("escalated", escalated));
    }
}

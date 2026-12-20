package com.example.hms.controller;

import com.example.hms.payload.dto.CriticalValueReadBackRequestDTO;
import com.example.hms.payload.dto.ApiResponseWrapper;
import com.example.hms.service.lab.LabResultAuthority;
import com.example.hms.enums.AuditEventType;
import com.example.hms.security.audit.WriteAuditInterceptor;
import com.example.hms.security.audit.WriteAudited;
import com.example.hms.payload.dto.LabResultComparisonDTO;
import com.example.hms.payload.dto.LabResultRequestDTO;
import com.example.hms.payload.dto.LabResultResponseDTO;
import com.example.hms.payload.dto.LabResultSignatureRequestDTO;
import com.example.hms.service.CriticalValueNotificationService;
import com.example.hms.service.LabResultService;
import com.example.hms.security.ClinicalActor;
import com.example.hms.service.support.LabResultAdministrativeView;
import com.example.hms.service.support.LabValueRedaction;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.context.MessageSource;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.util.HtmlUtils;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

@RestController
@RequestMapping("/lab-results")
@Tag(name = "Lab Result Management", description = "APIs for managing lab results")
@RequiredArgsConstructor
public class LabResultController {

    private final LabResultService labResultService;
    private final CriticalValueNotificationService criticalValueNotificationService;
    private final MessageSource messageSource;

    /**
     * Manual twin of the CriticalValueEscalationScheduler sweep (P0 #5) —
     * same pattern as the referral-expiry manual trigger. Returns the
     * number of results escalated.
     */
    @PostMapping("/critical-escalation/run")
    @com.example.hms.security.audit.WriteAudited(eventType = com.example.hms.enums.AuditEventType.LAB_ESCALATION_RUN)
    @PreAuthorize("hasAnyRole('HOSPITAL_ADMIN', 'SUPER_ADMIN')")
    @Operation(summary = "Run the critical-value escalation sweep now",
        description = "Mirrors the scheduled sweep; escalates unacknowledged critical results past the configured delay. "
            + "409 with skipped=true when another run (the scheduled sweep or another operator) holds the escalation lock.")
    public ResponseEntity<java.util.Map<String, Object>> runCriticalEscalationSweep() {
        Integer escalated = criticalValueNotificationService.escalateOverdue();
        if (escalated == null) {
            // The scheduled sweep (or another operator) holds the lock: this call
            // did not run. Say so — a 0 here would read as "nothing overdue".
            return ResponseEntity.status(409).body(java.util.Map.of("escalated", 0, "skipped", true));
        }
        return ResponseEntity.ok(java.util.Map.of("escalated", escalated));
    }

    @PostMapping
    // Role alone cannot answer this: whether a bedside role may enter a
    // result depends on the TEST being point-of-care, and the annotation runs
    // before the test is loaded. LabResultEntryGuard makes that call in the
    // service. This stays broad on purpose.
    @PreAuthorize(LabResultAuthority.ENTRY_EXPRESSION)
    @WriteAudited(entity = "LAB_RESULT", eventType = AuditEventType.LAB_RESULT_CREATED)
    @Operation(summary = "Create Lab Result", description = "Creates a new lab result.")
    @com.example.hms.security.tenant.RequestBodyScopeExempt(fields = "patientId",
        reason = "the patient is the one on the in-scope parent row the body also names (the lab order); the service refuses any other")
    public ResponseEntity<LabResultResponseDTO> createLabResult(
            @Valid @RequestBody LabResultRequestDTO requestDTO,
            @RequestHeader(name = "Accept-Language", required = false) Locale locale) {
        LabResultResponseDTO created = labResultService.createLabResult(requestDTO, locale);
        WriteAuditInterceptor.describeWrite(created.getId(), created.getPatientId());
        auditLabResult(requestDTO.getSupersedesResultId() == null
            ? AuditEventType.LAB_RESULT_CREATED : AuditEventType.LAB_AMENDMENT_SUBMITTED, created);
        return new ResponseEntity<>(created, HttpStatus.CREATED);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAnyRole('DOCTOR', 'LAB_SCIENTIST', 'LAB_TECHNICIAN', 'LAB_MANAGER', 'LAB_DIRECTOR', 'QUALITY_MANAGER', 'NURSE', 'MIDWIFE', 'PHARMACIST')")
    @Operation(summary = "Get Lab Result by ID", description = "Fetches a lab result by its ID.")
    public ResponseEntity<LabResultResponseDTO> getLabResultById(
            @PathVariable UUID id,
            @RequestHeader(name = "Accept-Language", required = false) Locale locale,
            org.springframework.security.core.Authentication auth) {
        LabResultResponseDTO result = labResultService.getLabResultById(id, locale,
            PatientLabResultController.isLaboratoryStaff(auth));
        // QA D5020 review (F1): a super-admin reaches this through inherited roles; an administrator reads no value.
        return ResponseEntity.ok(ClinicalActor.isAdministrativeLabReader()
            ? LabResultAdministrativeView.criticalResult(result) : result);
    }

    @GetMapping
    @PreAuthorize("hasAnyRole('LAB_MANAGER', 'LAB_SCIENTIST', 'LAB_TECHNICIAN', 'LAB_DIRECTOR', 'QUALITY_MANAGER', 'DOCTOR', 'NURSE', 'MIDWIFE', 'PHARMACIST', 'SUPER_ADMIN')")
    @Operation(summary = "Get All Lab Results", description = "Retrieves a paginated list of lab results. Hospital-scoped for tenant roles; SUPER_ADMIN sees results across all hospitals.")
    public ResponseEntity<ApiResponseWrapper<Page<LabResultResponseDTO>>> getAllLabResults(
            @PageableDefault(size = 20) Pageable pageable,
            @RequestParam(name = "patientId", required = false) UUID patientId,
            @RequestParam(name = "labOrderId", required = false) UUID labOrderId,
            @RequestHeader(name = "Accept-Language", required = false) Locale locale,
            org.springframework.security.core.Authentication auth) {
        // QA D211: the patientId filter was ignored, and a non-laboratory
        // reader saw unreleased values here (D160 only fixed the per-patient read).
        Page<LabResultResponseDTO> results = labResultService.getLabResultsPage(
            pageable, locale, patientId, labOrderId, PatientLabResultController.isLaboratoryStaff(auth));
        // QA D5020 (class of D4152): a super-admin with no lab-value role of their own browses the rows, not values.
        return ResponseEntity.ok(ApiResponseWrapper.success(ClinicalActor.isAdministrativeLabReader()
            ? results.map(LabResultAdministrativeView::criticalResult) : results));
    }

    @GetMapping("/my-corrections")
    @PreAuthorize(LabResultAuthority.ENTRY_EXPRESSION)
    public ResponseEntity<java.util.List<LabResultResponseDTO>> myCorrections() {
        return ResponseEntity.ok(labResultService.myCorrections());
    }

    @GetMapping("/pending-release")
    @PreAuthorize("hasAnyRole('LAB_TECHNICIAN', 'LAB_SCIENTIST', 'LAB_MANAGER', 'LAB_DIRECTOR', 'QUALITY_MANAGER')")
    @Operation(summary = "Release worklist", description = "Results of the caller's hospital that nobody has released yet, analyzer-ingested or hand-entered; oldest first by default.")
    public ResponseEntity<ApiResponseWrapper<Page<LabResultResponseDTO>>> getPendingRelease(
            @PageableDefault(size = 20, sort = "resultDate") Pageable pageable,
            @RequestHeader(name = "Accept-Language", required = false) Locale locale) {
        Page<LabResultResponseDTO> pending = labResultService.getPendingRelease(pageable, locale);
        // QA D5020 review (F1): the release worklist without values for an administrator (inherited lab role).
        return ResponseEntity.ok(ApiResponseWrapper.success(ClinicalActor.isAdministrativeLabReader()
            ? pending.map(LabResultAdministrativeView::criticalResult) : pending));
    }

    public record ReturnRequest(
            @jakarta.validation.constraints.NotBlank(message = "{lab.result.returnReason}")
            @jakarta.validation.constraints.Size(max = 500, message = "{lab.result.returnReason}")
            String reason) {
        public ReturnRequest {
            reason = reason == null ? null : reason.strip();
        }
    }

    @PostMapping("/{id}/return")
    @PreAuthorize(LabResultAuthority.RELEASE_EXPRESSION)
    public ResponseEntity<LabResultResponseDTO> returnForCorrection(
            @PathVariable UUID id, @Valid @RequestBody ReturnRequest request) {
        return ResponseEntity.ok(auditLabResult(AuditEventType.LAB_RESULT_RETURNED,
            labResultService.returnForCorrection(id, request.reason())));
    }

    @PutMapping("/{id}")
    // Role alone cannot answer this: whether a bedside role may enter a
    // result depends on the TEST being point-of-care, and the annotation runs
    // before the test is loaded. LabResultEntryGuard makes that call in the
    // service. This stays broad on purpose.
    @PreAuthorize(LabResultAuthority.ENTRY_EXPRESSION)
    @Operation(summary = "Update Lab Result", description = "Updates an existing lab result.")
    @com.example.hms.security.tenant.RequestBodyScopeExempt(fields = "patientId",
        reason = "the patient is the one on the in-scope parent row the body also names (the lab order); the service refuses any other")
    public ResponseEntity<LabResultResponseDTO> updateLabResult(
            @PathVariable UUID id,
            @Valid @RequestBody LabResultRequestDTO requestDTO,
            @RequestHeader(name = "Accept-Language", required = false) Locale locale) {
        return ResponseEntity.ok(auditLabResult(AuditEventType.LAB_RESULT_RESUBMITTED,
            labResultService.updateLabResult(id, requestDTO, locale)));
    }

    // Releasing is the laboratory attesting that a number is correct and may
    // be acted on. It is the direct analogue of microbiology's FINALIZE, and
    // this set mirrors that one exactly. Nurses, midwives and doctors are
    // deliberately absent: the person who ordered a test is not the person who
    // should attest to its result. Before this, a nurse could release a
    // chemistry panel they had no part in — while `sign`, the lesser act, was
    // already narrower than release.
    @PostMapping("/{id}/release")
    @PreAuthorize(LabResultAuthority.RELEASE_EXPRESSION)
    @Operation(summary = "Release Lab Result",
        description = "Marks the lab result as released and ready for downstream workflows. "
            + "Laboratory staff only — mirrors microbiology's finalize authority.")
    public ResponseEntity<LabResultResponseDTO> releaseLabResult(
            @PathVariable UUID id,
            @Parameter(description = "Legacy parameter, ignored. A different reviewer is required.")
            @RequestParam(name = "selfRelease", defaultValue = "false") boolean selfRelease,
            @Parameter(description = "QA D1092: true confirms that the caller reviewed a result no reference "
                + "range can grade (its unit matches none). Without it such a release answers 409.")
            @RequestParam(name = "ungradedConfirmed", defaultValue = "false") boolean ungradedConfirmed,
            @Parameter(description = "r63: for a CRITICAL result, who was told, when and the read-back (required); "
                + "while the test's latest QC run is rejected, the override reason (required then).")
            @jakarta.validation.Valid
            @org.springframework.web.bind.annotation.RequestBody(required = false)
            com.example.hms.payload.dto.LabResultReleaseRequestDTO release,
            @RequestHeader(name = "Accept-Language", required = false) Locale locale) {
        if (release == null || release.getWorkflowVersion() == null) {
            throw new com.example.hms.exception.ConflictException(
                com.example.hms.utility.MessageUtil.resolveOrRaw("lab.result.staleReview"));
        }
        return ResponseEntity.ok(auditLabResult(com.example.hms.enums.AuditEventType.LAB_RESULT_RELEASED,
            labResultService.releaseLabResult(id, selfRelease, ungradedConfirmed, release, locale)));
    }

    @PostMapping("/{id}/sign")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'DOCTOR','MIDWIFE','LAB_SCIENTIST')")
    @Operation(summary = "Sign Lab Result", description = "Captures a clinician signature for the lab result.")
    public ResponseEntity<LabResultResponseDTO> signLabResult(
            @PathVariable UUID id,
            @RequestBody(required = false) LabResultSignatureRequestDTO request,
            @RequestHeader(name = "Accept-Language", required = false) Locale locale) {
        return ResponseEntity.ok(auditLabResult(AuditEventType.LAB_RESULT_SIGNED,
            labResultService.signLabResult(id, request, locale)));
    }

    @PostMapping("/{id}/acknowledge")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'LAB_MANAGER','LAB_SCIENTIST','LAB_DIRECTOR','QUALITY_MANAGER','DOCTOR','NURSE','MIDWIFE')")
    @Operation(summary = "Acknowledge Lab Result", description = "Marks the lab result as acknowledged.")
    public ResponseEntity<Void> acknowledgeLabResult(
            @PathVariable UUID id,
            @RequestHeader(name = "Accept-Language", required = false) Locale locale) {
        labResultService.acknowledgeLabResult(id, locale);
        return ResponseEntity.noContent().build();
    }

    /**
     * Read-back of a critical value (P0 #5).
     *
     * <p>Distinct from acknowledge on purpose. Acknowledge takes no body, so it
     * records only that somebody clicked; a read-back records WHAT they were
     * told and checks it, which is the step that catches a transcription error
     * before the wrong number is treated.
     *
     * <p>A mismatch returns 400 and is still persisted — a clinician reading
     * back the wrong value is exactly the event worth having on the record.
     */
    @PostMapping("/{id}/critical-read-back")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'DOCTOR','NURSE','MIDWIFE')")
    @Operation(summary = "Read back a critical lab value",
        description = "The receiving clinician repeats the value back; a match acknowledges the "
            + "result and stops escalation, a mismatch is rejected and recorded.")
    public ResponseEntity<LabResultResponseDTO> readBackCriticalValue(
            @PathVariable UUID id,
            @Valid @RequestBody CriticalValueReadBackRequestDTO request,
            @RequestHeader(name = "Accept-Language", required = false) Locale locale) {
        // The service describes the audit row (with whether the sender read back his own value, #1411 review).
        return ResponseEntity.ok(labResultService.recordCriticalReadBack(id, request, locale));
    }

    @DeleteMapping("/{id}")
    @com.example.hms.security.audit.WriteAudited(eventType = com.example.hms.enums.AuditEventType.LAB_RESULT_DELETED)
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'HOSPITAL_ADMIN','LAB_MANAGER','LAB_SCIENTIST')"
        + " or hasRole('SUPER_ADMIN')")
    @Operation(summary = "Delete Lab Result", description = "Deletes a lab result by ID.")
    public ResponseEntity<String> deleteLabResult(
            @PathVariable UUID id,
            @RequestHeader(name = "Accept-Language", required = false) Locale locale) {
        labResultService.deleteLabResult(id, locale);
        String rawMessage = messageSource.getMessage("labresult.deleted", new Object[]{id}, locale);
        String safeMessage = HtmlUtils.htmlEscape(rawMessage, "UTF-8"); // QA D646: accents stay letters, not entities
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(MediaType.TEXT_PLAIN_VALUE + ";charset=UTF-8"))
                .body(safeMessage);
    }

    // ==================== Enhanced Trending Endpoints (Story #5) ====================

    @GetMapping("/{id}/compare")
    @PreAuthorize("hasAnyRole('DOCTOR', 'LAB_SCIENTIST', 'LAB_DIRECTOR', 'QUALITY_MANAGER', 'NURSE', 'MIDWIFE')")
    @Operation(summary = "Compare Lab Result with Previous", description = "Compares current lab result with the previous measurement to identify trends and significant changes.")
    public ResponseEntity<LabResultComparisonDTO> compareLabResult(
            @PathVariable UUID id,
            @RequestHeader(name = "Accept-Language", required = false) Locale locale,
            org.springframework.security.core.Authentication auth) {
        // QA D211: the same released-only rule as GET /{id}.
        LabResultComparisonDTO comparison = labResultService.compareLabResults(id, locale,
            PatientLabResultController.isLaboratoryStaff(auth));
        // QA D5020 review (F1): an administrator reads which test and when, not the values or their change.
        return ResponseEntity.ok(ClinicalActor.isAdministrativeLabReader()
            ? LabValueRedaction.comparison(comparison) : comparison);
    }

    @GetMapping("/patient/{patientId}/test/{testDefinitionId}/compare-sequential")
    @PreAuthorize("hasAnyRole('DOCTOR', 'LAB_SCIENTIST', 'LAB_DIRECTOR', 'QUALITY_MANAGER', 'NURSE', 'MIDWIFE')")
    @Operation(summary = "Compare Sequential Lab Results", description = "Compares all sequential lab results for a specific test and patient to identify long-term trends.")
    public ResponseEntity<List<LabResultComparisonDTO>> compareSequentialResults(
            @PathVariable UUID patientId,
            @PathVariable UUID testDefinitionId,
            @RequestHeader(name = "Accept-Language", required = false) Locale locale,
            org.springframework.security.core.Authentication auth) {
        List<LabResultComparisonDTO> comparisons = labResultService.compareSequentialResults(patientId,
            testDefinitionId, locale, PatientLabResultController.isLaboratoryStaff(auth));
        // QA D5020 review (F1): an administrator reads which test and when, not the values or their change.
        return ResponseEntity.ok(ClinicalActor.isAdministrativeLabReader()
            ? LabValueRedaction.comparisons(comparisons) : comparisons);
    }

    @GetMapping("/hospital/{hospitalId}/critical")
    // r65 D2183: HOSPITAL_ADMIN reads the critical lists (it is paged from escalation round 2), never acknowledges.
    @PreAuthorize("hasAnyRole('DOCTOR', 'LAB_SCIENTIST', 'LAB_DIRECTOR', 'QUALITY_MANAGER', 'NURSE', 'MIDWIFE', 'HOSPITAL_ADMIN')")
    @Operation(summary = "Get Critical Lab Results", description = "Retrieves all critical lab results for a hospital since a specified time.")
    public ResponseEntity<List<LabResultResponseDTO>> getCriticalResults(
            @PathVariable UUID hospitalId,
            @RequestParam(name = "since", required = false) 
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime since,
            @RequestHeader(name = "Accept-Language", required = false) Locale locale) {
        LocalDateTime sinceTime = since != null ? since : LocalDateTime.now().minusHours(24);
        return ResponseEntity.ok(forCaller(labResultService.getCriticalResults(hospitalId, sinceTime, locale)));
    }

    @GetMapping("/hospital/{hospitalId}/critical/unacknowledged")
    @PreAuthorize("hasAnyRole('DOCTOR', 'LAB_SCIENTIST', 'LAB_DIRECTOR', 'QUALITY_MANAGER', 'NURSE', 'MIDWIFE', 'HOSPITAL_ADMIN')")
    @Operation(summary = "Get Unacknowledged Critical Results", description = "Retrieves critical lab results that require acknowledgment - used for alert dashboards.")
    public ResponseEntity<List<LabResultResponseDTO>> getUnacknowledgedCriticalResults(
            @PathVariable UUID hospitalId,
            @RequestHeader(name = "Accept-Language", required = false) Locale locale) {
        return ResponseEntity.ok(forCaller(labResultService.getCriticalResultsRequiringAcknowledgment(hospitalId, locale)));
    }

    /**
     * QA D4152 (coordinator's decision): an administrator (a hospital admin, or a super-admin, holding no clinical
     * or laboratory role of their own) reads the critical lists without the value: the test, the patient, the
     * times, the acknowledgement and who gave it ({@link LabResultAdministrativeView}).
     */
    private static List<LabResultResponseDTO> forCaller(List<LabResultResponseDTO> results) {
        // QA D5020 review: the one predicate for every admin read (own roles where the request acts).
        return ClinicalActor.isAdministrativeLabReader()
            ? LabResultAdministrativeView.criticalResults(results) : results;
    }

    /** QA D429: the lab audit row names the event, the result and its patient. Ids only. */
    private static LabResultResponseDTO auditLabResult(com.example.hms.enums.AuditEventType type,
                                                       LabResultResponseDTO result) {
        if (result != null) {
            com.example.hms.security.audit.WriteAuditDetail.describe(type, result.getId(), result.getPatientId());
        }
        return result;
    }
}

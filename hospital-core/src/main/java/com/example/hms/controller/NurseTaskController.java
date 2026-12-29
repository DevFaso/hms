package com.example.hms.controller;

import com.example.hms.controller.support.ControllerAuthUtils;
import com.example.hms.controller.support.QueryParameterValues;
import com.example.hms.exception.BusinessException;
import com.example.hms.payload.dto.nurse.MarVerificationRequestDTO;
import com.example.hms.payload.dto.nurse.MarVerificationResponseDTO;
import com.example.hms.payload.dto.nurse.NurseAdmissionSummaryDTO;
import com.example.hms.payload.dto.nurse.NurseAnnouncementDTO;
import com.example.hms.payload.dto.nurse.NurseCareNoteRequestDTO;
import com.example.hms.payload.dto.nurse.NurseCareNoteResponseDTO;
import com.example.hms.payload.dto.nurse.NurseDashboardSummaryDTO;
import com.example.hms.payload.dto.nurse.NurseFlowBoardDTO;
import com.example.hms.payload.dto.nurse.NurseHandoffCreateRequestDTO;
import com.example.hms.payload.dto.nurse.NurseHandoffSummaryDTO;
import com.example.hms.payload.dto.nurse.NurseInboxItemDTO;
import com.example.hms.payload.dto.nurse.NurseMedicationAdministrationRequestDTO;
import com.example.hms.payload.dto.nurse.NurseMedicationTaskResponseDTO;
import com.example.hms.payload.dto.nurse.NurseOrderTaskResponseDTO;
import com.example.hms.payload.dto.nurse.NurseTaskCompleteRequestDTO;
import com.example.hms.payload.dto.nurse.NurseTaskCreateRequestDTO;
import com.example.hms.payload.dto.nurse.NurseTaskItemDTO;
import com.example.hms.payload.dto.nurse.NurseVitalCaptureRequestDTO;
import com.example.hms.payload.dto.nurse.NurseVitalTaskResponseDTO;
import com.example.hms.payload.dto.nurse.NurseWorkboardPatientDTO;
import com.example.hms.service.NurseTaskService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

@RestController
@RequestMapping("/nurse")
@RequiredArgsConstructor
@Tag(name = "Nurse Workflow", description = "Operational queues powering the nurse dashboard")
public class NurseTaskController {

    private static final String NURSE_IDENTITY_ERROR = "nurse.identity.unresolved";

    /** QA D1408: what {@code /nurse/medications/mar?status=} filters on: the row statuses, and PENDING for "still to give" (D76). */
    private static final Set<String> MAR_STATUSES = Set.of("PENDING", "DUE", "OVERDUE", "UPCOMING", "COMPLETED");
    /** QA D1408: {@code /nurse/orders?status=} filters the queue on the order's priority or urgency, every enum and code a row can carry. */
    private static final Set<String> ORDER_QUEUE_FILTERS = orderQueueFilters();
    /** QA D1408: {@code /nurse/handoffs?status=}: the two statuses a handoff has. */
    private static final Set<String> HANDOFF_STATUSES = Set.of("PENDING", "COMPLETED");
    /** QA D1408: {@code /nurse/tasks?status=}: what a nursing task carries, and ALL. */
    private static final Set<String> NURSING_TASK_STATUSES = Set.of("ALL", "PENDING", "IN_PROGRESS", "COMPLETED", "CANCELLED");

    private final NurseTaskService nurseTaskService;
    private final ControllerAuthUtils authUtils;

    @GetMapping("/vitals/due")
    @PreAuthorize("hasAnyAuthority('ROLE_NURSE','ROLE_MIDWIFE','ROLE_DOCTOR','ROLE_SUPER_ADMIN')")
    @Operation(summary = "Load due vital sign tasks for the authenticated nurse")
    public ResponseEntity<List<NurseVitalTaskResponseDTO>> getDueVitals(
        @RequestParam(name = "window", required = false) String window,
        @RequestParam(name = "assignee", required = false) String assignee,
        @RequestParam(name = "hospitalId", required = false) UUID hospitalId,
        Authentication auth
    ) {
        authUtils.requireAuth(auth);
        UUID nurseId = resolveAssignee(auth, assignee);
        UUID scopedHospital = ensureHospitalScope(auth, hospitalId);
        Duration duration = parseWindow(window);
        return ResponseEntity.ok(nurseTaskService.getDueVitals(nurseId, scopedHospital, duration));
    }

    @GetMapping("/medications/mar")
    @PreAuthorize("hasAnyAuthority('ROLE_NURSE','ROLE_MIDWIFE','ROLE_DOCTOR','ROLE_SUPER_ADMIN')")
    @Operation(summary = "Load medication administration tasks for the authenticated nurse")
    public ResponseEntity<List<NurseMedicationTaskResponseDTO>> getMedicationTasks(
        @RequestParam(name = "assignee", required = false) String assignee,
        @RequestParam(name = "status", required = false) String status,
        @RequestParam(name = "hospitalId", required = false) UUID hospitalId,
        Authentication auth
    ) {
        authUtils.requireAuth(auth);
        UUID nurseId = resolveAssignee(auth, assignee);
        UUID scopedHospital = ensureHospitalScope(auth, hospitalId);
        String statusCode = QueryParameterValues.oneOf("status", status, MAR_STATUSES);
        return ResponseEntity.ok(nurseTaskService.getMedicationTasks(nurseId, scopedHospital, statusCode));
    }

    @PostMapping("/medications/mar/{taskId}/verify")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'NURSE','MIDWIFE','DOCTOR')")
    @Operation(summary = "Run the bedside five-rights barcode-scan check on a MAR task (P1 #8)")
    public ResponseEntity<MarVerificationResponseDTO> verifyMedication(
        @PathVariable("taskId") UUID taskId,
        @Valid @RequestBody MarVerificationRequestDTO request,
        @RequestParam(name = "assignee", required = false) String assignee,
        @RequestParam(name = "hospitalId", required = false) UUID hospitalId,
        Authentication auth
    ) {
        authUtils.requireAuth(auth);
        UUID scopedHospital = ensureHospitalScope(auth, hospitalId);
        UUID nurseId = resolveAssignee(auth, assignee);
        if (nurseId == null) {
            nurseId = authUtils.resolveUserId(auth)
                .orElseThrow(() -> new BusinessException(NURSE_IDENTITY_ERROR));
        }
        return ResponseEntity.ok(
            nurseTaskService.verifyMedicationAdministration(taskId, nurseId, scopedHospital, request)
        );
    }

    @GetMapping("/medications/mar/witness-candidates")
    @PreAuthorize("hasAnyAuthority('ROLE_NURSE','ROLE_MIDWIFE','ROLE_DOCTOR','ROLE_SUPER_ADMIN')")
    @Operation(summary = "Clinicians who may witness a controlled dose (QA D922)")
    public ResponseEntity<java.util.List<com.example.hms.payload.dto.pharmacy.StockWitnessCandidateDTO>>
        administrationWitnessCandidates(
            @RequestParam(name = "hospitalId", required = false) UUID hospitalId,
            Authentication auth
        ) {
        authUtils.requireAuth(auth);
        UUID scopedHospital = ensureHospitalScope(auth, hospitalId);
        UUID self = authUtils.resolveUserId(auth).orElse(null);
        return ResponseEntity.ok(nurseTaskService.listAdministrationWitnessCandidates(self, scopedHospital));
    }

    /**
     * QA R97-28: the witness of a controlled dose confirms at the bedside, with their own password or
     * authenticator code, typed on the screen of the colleague giving the dose. Open to whoever may record
     * a dose; the witness's eligibility (an active nurse, midwife or doctor of the same hospital, never the
     * caller) and factor are the service's checks.
     */
    @PostMapping("/medications/mar/witness-confirmations")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'NURSE','MIDWIFE','DOCTOR')")
    @Operation(summary = "Confirm the witness of a controlled dose (QA R97-28)")
    public ResponseEntity<com.example.hms.payload.dto.pharmacy.WitnessConfirmationResponseDTO>
        confirmAdministrationWitness(
            @Valid @RequestBody com.example.hms.payload.dto.nurse.AdministrationWitnessConfirmationRequestDTO request,
            @RequestParam(name = "hospitalId", required = false) UUID hospitalId,
            Authentication auth
        ) {
        authUtils.requireAuth(auth);
        UUID scopedHospital = ensureHospitalScope(auth, hospitalId);
        UUID self = authUtils.resolveUserId(auth)
            .orElseThrow(() -> new BusinessException("nurse.assignment.unresolvedForAdministration"));
        return ResponseEntity.status(201).body(nurseTaskService.confirmAdministrationWitness(
            self, scopedHospital, request.getWitnessUserId(), request.getSecret()));
    }

    @PutMapping("/medications/mar/{taskId}/administer")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'NURSE','MIDWIFE','DOCTOR')")
    @Operation(summary = "Record medication administration outcome for a MAR task")
    public ResponseEntity<NurseMedicationTaskResponseDTO> administerMedication(
        @PathVariable("taskId") UUID taskId,
        @Valid @RequestBody NurseMedicationAdministrationRequestDTO request,
        @RequestParam(name = "assignee", required = false) String assignee,
        @RequestParam(name = "hospitalId", required = false) UUID hospitalId,
        Authentication auth
    ) {
        authUtils.requireAuth(auth);
        UUID scopedHospital = ensureHospitalScope(auth, hospitalId);
        UUID nurseId = resolveAssignee(auth, assignee);
        if (nurseId == null) {
            nurseId = authUtils.resolveUserId(auth)
                .orElseThrow(() -> new BusinessException("nurse.assignment.unresolvedForAdministration"));
        }
        NurseMedicationTaskResponseDTO response = nurseTaskService.recordMedicationAdministration(taskId, nurseId, scopedHospital, request);
        return ResponseEntity.ok(response);
    }

    @GetMapping("/orders")
    @PreAuthorize("hasAnyAuthority('ROLE_NURSE','ROLE_MIDWIFE','ROLE_DOCTOR','ROLE_SUPER_ADMIN')")
    @Operation(summary = "Load pending clinical orders for the nurse queue")
    public ResponseEntity<List<NurseOrderTaskResponseDTO>> getOrders(
        @RequestParam(name = "assignee", required = false) String assignee,
        @RequestParam(name = "status", required = false) String status,
        @RequestParam(name = "limit", required = false) Integer limit,
        @RequestParam(name = "hospitalId", required = false) UUID hospitalId,
        Authentication auth
    ) {
        authUtils.requireAuth(auth);
        UUID nurseId = resolveAssignee(auth, assignee);
        UUID scopedHospital = ensureHospitalScope(auth, hospitalId);
        // QA D1255: the nurse's order queue is a worklist; without a limit it lists every order.
        int effectiveLimit = limit == null ? NurseTaskService.NO_LIMIT : safeLimit(limit, 6, 20);
        String statusCode = QueryParameterValues.oneOf("status", status, ORDER_QUEUE_FILTERS);
        return ResponseEntity.ok(nurseTaskService.getOrderTasks(nurseId, scopedHospital, statusCode, effectiveLimit));
    }

    @GetMapping("/handoffs")
    @PreAuthorize("hasAnyAuthority('ROLE_NURSE','ROLE_MIDWIFE','ROLE_DOCTOR','ROLE_SUPER_ADMIN')")
    @Operation(summary = "Load upcoming patient handoffs for the authenticated nurse")
    public ResponseEntity<List<NurseHandoffSummaryDTO>> getHandoffs(
        @RequestParam(name = "assignee", required = false) String assignee,
        @RequestParam(name = "limit", required = false) Integer limit,
        @RequestParam(name = "hospitalId", required = false) UUID hospitalId,
        @RequestParam(name = "status", required = false) String status,
        Authentication auth
    ) {
        authUtils.requireAuth(auth);
        UUID nurseId = resolveAssignee(auth, assignee);
        // QA D785: the viewer is always the caller, whatever the list filter.
        UUID viewerId = authUtils.resolveUserId(auth).orElse(null);
        UUID scopedHospital = ensureHospitalScope(auth, hospitalId);
        // QA D1255: the pending handoffs are a worklist; without a limit they are all listed.
        // The completed list is a history and keeps its default length.
        String statusCode = QueryParameterValues.oneOf("status", status, HANDOFF_STATUSES);
        boolean completed = "COMPLETED".equals(statusCode);
        int effectiveLimit = limit == null && !completed ? NurseTaskService.NO_LIMIT : safeLimit(limit, 6, 20);
        return ResponseEntity.ok(nurseTaskService.getHandoffSummaries(nurseId, viewerId, scopedHospital,
            effectiveLimit, statusCode));
    }

    @PostMapping("/handoffs")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'NURSE','MIDWIFE')")
    @Operation(summary = "Record a new SBAR handoff for a patient")
    public ResponseEntity<NurseHandoffSummaryDTO> createHandoff(
        @Valid @RequestBody NurseHandoffCreateRequestDTO request,
        @RequestParam(name = "hospitalId", required = false) UUID hospitalId,
        Authentication auth
    ) {
        authUtils.requireAuth(auth);
        UUID nurseId = authUtils.resolveUserId(auth)
            .orElseThrow(() -> new BusinessException(NURSE_IDENTITY_ERROR));
        UUID scopedHospital = ensureHospitalScope(auth, hospitalId);
        NurseHandoffSummaryDTO created = nurseTaskService.createHandoff(nurseId, scopedHospital, request);
        return ResponseEntity.status(201).body(created);
    }

    @GetMapping("/handoffs/recipients")
    @PreAuthorize("hasAnyAuthority('ROLE_NURSE','ROLE_MIDWIFE','ROLE_SUPER_ADMIN')")
    @Operation(summary = "Colleagues an SBAR handoff can be addressed to (QA D776)")
    public ResponseEntity<List<com.example.hms.payload.dto.nurse.NurseHandoffRecipientDTO>> getHandoffRecipients(
        @RequestParam(name = "hospitalId", required = false) UUID hospitalId,
        Authentication auth
    ) {
        authUtils.requireAuth(auth);
        UUID nurseId = authUtils.resolveUserId(auth)
            .orElseThrow(() -> new BusinessException(NURSE_IDENTITY_ERROR));
        UUID scopedHospital = ensureHospitalScope(auth, hospitalId);
        return ResponseEntity.ok(nurseTaskService.getHandoffRecipients(nurseId, scopedHospital));
    }

    @PutMapping("/handoffs/{handoffId}/complete")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'NURSE','MIDWIFE','DOCTOR')")
    @Operation(summary = "Mark a patient transfer or handoff as completed")
    public ResponseEntity<Void> completeHandoff(
        @PathVariable UUID handoffId,
        @RequestParam(name = "assignee", required = false) String assignee,
        @RequestParam(name = "hospitalId", required = false) UUID hospitalId,
        Authentication auth
    ) {
        authUtils.requireAuth(auth);
        // The completer is always the authenticated user, regardless of the
        // list-filter assignee param this endpoint historically accepted.
        UUID nurseId = authUtils.resolveUserId(auth).orElse(null);
        UUID scopedHospital = ensureHospitalScope(auth, hospitalId);
        // QA D235: an unknown id, or another hospital's handoff, is a 404 — the old
        // catch turned it into a 204 that told the caller it had worked.
        // Completing an already completed handoff stays idempotent (the service).
        nurseTaskService.completeHandoff(handoffId, nurseId, scopedHospital);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/announcements")
    @PreAuthorize("hasAnyAuthority('ROLE_NURSE','ROLE_MIDWIFE','ROLE_DOCTOR','ROLE_SUPER_ADMIN')")
    @Operation(summary = "Load shift announcements scoped to the nurse's hospital")
    public ResponseEntity<List<NurseAnnouncementDTO>> getAnnouncements(
        @RequestParam(name = "limit", required = false) Integer limit,
        @RequestParam(name = "hospitalId", required = false) UUID hospitalId,
        Authentication auth,
        @RequestHeader(name = "Accept-Language", required = false) Locale locale
    ) {
        authUtils.requireAuth(auth);
        UUID scopedHospital = ensureHospitalScope(auth, hospitalId);
        int effectiveLimit = safeLimit(limit, 5, 20);
        return ResponseEntity.ok(nurseTaskService.getAnnouncements(scopedHospital, effectiveLimit));
    }

    @GetMapping("/dashboard/summary")
    @PreAuthorize("hasAnyAuthority('ROLE_NURSE','ROLE_MIDWIFE','ROLE_DOCTOR','ROLE_SUPER_ADMIN')")
    @Operation(summary = "Aggregated summary counts powering the nurse dashboard header cards")
    public ResponseEntity<NurseDashboardSummaryDTO> getDashboardSummary(
        @RequestParam(name = "assignee", required = false) String assignee,
        @RequestParam(name = "hospitalId", required = false) UUID hospitalId,
        Authentication auth
    ) {
        authUtils.requireAuth(auth);
        UUID nurseId = resolveAssignee(auth, assignee);
        UUID scopedHospital = ensureHospitalScope(auth, hospitalId);
        return ResponseEntity.ok(nurseTaskService.getDashboardSummary(nurseId, scopedHospital));
    }

    // ── MVP 12 endpoints ──────────────────────────────────────────────

    @GetMapping("/workboard")
    @PreAuthorize("hasAnyAuthority('ROLE_NURSE','ROLE_MIDWIFE','ROLE_DOCTOR','ROLE_SUPER_ADMIN')")
    @Operation(summary = "Patient workboard — active admissions list for the nurse unit")
    public ResponseEntity<java.util.List<NurseWorkboardPatientDTO>> getWorkboard(
        @RequestParam(name = "assignee", required = false) String assignee,
        @RequestParam(name = "hospitalId", required = false) UUID hospitalId,
        Authentication auth
    ) {
        authUtils.requireAuth(auth);
        UUID nurseId = resolveAssignee(auth, assignee);
        UUID scopedHospital = ensureHospitalScope(auth, hospitalId);
        return ResponseEntity.ok(nurseTaskService.getWorkboard(nurseId, scopedHospital));
    }

    @GetMapping("/patient-flow")
    @PreAuthorize("hasAnyAuthority('ROLE_NURSE','ROLE_MIDWIFE','ROLE_DOCTOR','ROLE_SUPER_ADMIN')")
    @Operation(summary = "Patient flow board — Kanban lanes by admission status/acuity")
    public ResponseEntity<NurseFlowBoardDTO> getPatientFlow(
        @RequestParam(name = "departmentId", required = false) UUID departmentId,
        @RequestParam(name = "hospitalId", required = false) UUID hospitalId,
        Authentication auth
    ) {
        authUtils.requireAuth(auth);
        UUID scopedHospital = ensureHospitalScope(auth, hospitalId);
        return ResponseEntity.ok(nurseTaskService.getPatientFlow(scopedHospital, departmentId));
    }

    @PostMapping("/patients/{patientId}/vitals")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'NURSE','MIDWIFE','DOCTOR')")
    @Operation(summary = "Inline vital sign capture from the nurse station")
    public ResponseEntity<com.example.hms.payload.dto.NurseVitalCaptureResponseDTO> captureVitals(
        @PathVariable UUID patientId,
        @RequestParam(name = "hospitalId", required = false) UUID hospitalId,
        @Valid @RequestBody NurseVitalCaptureRequestDTO request,
        Authentication auth
    ) {
        authUtils.requireAuth(auth);
        UUID nurseUserId = authUtils.resolveUserId(auth)
            .orElseThrow(() -> new BusinessException(NURSE_IDENTITY_ERROR));
        UUID scopedHospital = ensureHospitalScope(auth, hospitalId);
        // QA D1564: the nurse is told what the set raised (a newborn's warnings), so 200 with a body.
        try {
            return ResponseEntity.ok(nurseTaskService.captureVitals(patientId, nurseUserId, scopedHospital, request));
        } catch (org.springframework.dao.DataIntegrityViolationException raced) {
            // Offline capture: the same set arrived twice at once and the other request stored it
            // (the unique index of V819). This one wrote nothing; it answers with the stored set.
            return nurseTaskService.findCapturedVitals(request.getClientRequestId(), patientId, scopedHospital)
                .map(ResponseEntity::ok)
                .orElseThrow(() -> raced);
        }
    }

    @GetMapping("/admissions/pending")
    @PreAuthorize("hasAnyAuthority('ROLE_NURSE','ROLE_MIDWIFE','ROLE_DOCTOR','ROLE_SUPER_ADMIN')")
    @Operation(summary = "Pending admissions and discharge-ready patients")
    public ResponseEntity<java.util.List<NurseAdmissionSummaryDTO>> getPendingAdmissions(
        @RequestParam(name = "departmentId", required = false) UUID departmentId,
        @RequestParam(name = "hospitalId", required = false) UUID hospitalId,
        Authentication auth
    ) {
        authUtils.requireAuth(auth);
        UUID scopedHospital = ensureHospitalScope(auth, hospitalId);
        return ResponseEntity.ok(nurseTaskService.getPendingAdmissions(scopedHospital, departmentId));
    }

    // ── MVP 13 endpoints ──────────────────────────────────────────────

    @GetMapping("/tasks")
    @PreAuthorize("hasAnyAuthority('ROLE_NURSE','ROLE_MIDWIFE','ROLE_DOCTOR','ROLE_SUPER_ADMIN')")
    @Operation(summary = "Nursing task board — bedside care tasks for the unit")
    public ResponseEntity<java.util.List<NurseTaskItemDTO>> getNursingTaskBoard(
        @RequestParam(name = "status", required = false) String status,
        @RequestParam(name = "assignee", required = false) String assignee,
        @RequestParam(name = "hospitalId", required = false) UUID hospitalId,
        Authentication auth
    ) {
        authUtils.requireAuth(auth);
        // QA D1408: the board is the whole unit's, so me and all read alike; an
        // unknown assignee used to be ignored and answer the full list as if it had filtered.
        resolveAssignee(auth, assignee);
        UUID scopedHospital = ensureHospitalScope(auth, hospitalId);
        String statusCode = QueryParameterValues.oneOf("status", status, NURSING_TASK_STATUSES);
        return ResponseEntity.ok(nurseTaskService.getNursingTaskBoard(scopedHospital, statusCode));
    }

    @PostMapping("/tasks")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'NURSE','MIDWIFE')")
    @Operation(summary = "Create a new bedside nursing task")
    public ResponseEntity<NurseTaskItemDTO> createNursingTask(
        @Valid @RequestBody NurseTaskCreateRequestDTO request,
        @RequestParam(name = "hospitalId", required = false) UUID hospitalId,
        Authentication auth
    ) {
        authUtils.requireAuth(auth);
        UUID nurseId = authUtils.resolveUserId(auth)
            .orElseThrow(() -> new BusinessException(NURSE_IDENTITY_ERROR));
        UUID scopedHospital = ensureHospitalScope(auth, hospitalId);
        NurseTaskItemDTO created = nurseTaskService.createNursingTask(nurseId, scopedHospital, request);
        return ResponseEntity.status(201).body(created);
    }

    @PutMapping("/tasks/{taskId}/complete")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'NURSE','MIDWIFE','DOCTOR')")
    @Operation(summary = "Mark a nursing task as completed")
    public ResponseEntity<NurseTaskItemDTO> completeNursingTask(
        @PathVariable UUID taskId,
        @RequestBody(required = false) NurseTaskCompleteRequestDTO request,
        @RequestParam(name = "hospitalId", required = false) UUID hospitalId,
        Authentication auth
    ) {
        authUtils.requireAuth(auth);
        UUID nurseId = authUtils.resolveUserId(auth)
            .orElseThrow(() -> new BusinessException(NURSE_IDENTITY_ERROR));
        UUID scopedHospital = ensureHospitalScope(auth, hospitalId);
        return ResponseEntity.ok(nurseTaskService.completeNursingTask(taskId, nurseId, scopedHospital, request));
    }

    @GetMapping("/inbox")
    @PreAuthorize("hasAnyAuthority('ROLE_NURSE','ROLE_MIDWIFE','ROLE_DOCTOR','ROLE_SUPER_ADMIN')")
    @Operation(summary = "Nurse communication inbox — every unread notification, newest first, then the"
        + " latest read ones (limit: read history length, default 20, at most 50; QA D1295)")
    public ResponseEntity<java.util.List<NurseInboxItemDTO>> getNurseInbox(
        @RequestParam(name = "limit", required = false) Integer limit,
        Authentication auth
    ) {
        authUtils.requireAuth(auth);
        String username = auth.getName();
        int effectiveLimit = safeLimit(limit, 20, 50);
        return ResponseEntity.ok(nurseTaskService.getNurseInboxItems(username, effectiveLimit));
    }

    @PatchMapping("/inbox/{itemId}/read")
    @PreAuthorize("hasAnyAuthority('ROLE_NURSE','ROLE_MIDWIFE','ROLE_DOCTOR','ROLE_SUPER_ADMIN')")
    @Operation(summary = "Mark a nurse inbox notification as read")
    public ResponseEntity<Void> markInboxRead(
        @PathVariable UUID itemId,
        Authentication auth
    ) {
        authUtils.requireAuth(auth);
        String username = auth.getName();
        nurseTaskService.markNurseInboxRead(itemId, username);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/patients/{patientId}/care-note")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'NURSE','MIDWIFE','DOCTOR')")
    @Operation(summary = "Create a quick bedside care note (DAR or SOAPIE) from the nurse dashboard")
    public ResponseEntity<NurseCareNoteResponseDTO> createCareNote(
        @PathVariable UUID patientId,
        @Valid @RequestBody NurseCareNoteRequestDTO request,
        @RequestParam(name = "hospitalId", required = false) UUID hospitalId,
        Authentication auth
    ) {
        authUtils.requireAuth(auth);
        UUID nurseId = authUtils.resolveUserId(auth)
            .orElseThrow(() -> new BusinessException(NURSE_IDENTITY_ERROR));
        UUID scopedHospital = ensureHospitalScope(auth, hospitalId);
        return ResponseEntity.status(201).body(
            nurseTaskService.createCareNote(patientId, nurseId, scopedHospital, request));
    }

    private static Set<String> orderQueueFilters() {
        Set<String> codes = new java.util.HashSet<>(Set.of("ROUTINE", "URGENT", "STAT"));
        for (Enum<?> code : com.example.hms.enums.ImagingOrderPriority.values()) {
            codes.add(code.name());
        }
        for (Enum<?> code : com.example.hms.enums.ProcedureUrgency.values()) {
            codes.add(code.name());
        }
        return Set.copyOf(codes);
    }

    private UUID ensureHospitalScope(Authentication auth, UUID requestedHospital) {
        UUID resolved = authUtils.resolveHospitalScope(auth, requestedHospital, false);
        if (resolved == null && !authUtils.hasAuthority(auth, "ROLE_SUPER_ADMIN")) {
            throw new BusinessException("nurse.hospital.required");
        }
        return resolved;
    }

    private UUID resolveAssignee(Authentication auth, String assignee) {
        if (assignee == null || assignee.isBlank() || "all".equalsIgnoreCase(assignee)) {
            return null;
        }
        if ("me".equalsIgnoreCase(assignee.trim())) {
            return authUtils.resolveUserId(auth)
                .orElseThrow(() -> new com.example.hms.exception.FieldBusinessException("assignee",
                    "nurse.assignee.meUnresolved"));
        }
        // QA D1384 (round 32): the refusal names the parameter, so the filter is marked.
        throw new com.example.hms.exception.FieldBusinessException("assignee", "nurse.assignee.invalid", assignee);
    }

    private Duration parseWindow(String raw) {
        if (raw == null || raw.isBlank()) {
            return NurseTaskService.VITALS_LOOK_AHEAD;
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        try {
            if (normalized.endsWith("h")) {
                long hours = Long.parseLong(normalized.substring(0, normalized.length() - 1));
                long clamped = clampLong(hours, 1, 12);
                return Duration.ofHours(clamped);
            }
            if (normalized.endsWith("m")) {
                long minutes = Long.parseLong(normalized.substring(0, normalized.length() - 1));
                long clamped = clampLong(minutes, 15, 720);
                return Duration.ofMinutes(clamped);
            }
            long minutes = Long.parseLong(normalized);
            long clamped = clampLong(minutes, 15, 720);
            return Duration.ofMinutes(clamped);
        } catch (NumberFormatException ignored) {
            return NurseTaskService.VITALS_LOOK_AHEAD;
        }
    }

    private int safeLimit(Integer limit, int defaultValue, int max) {
        if (limit == null) {
            return defaultValue;
        }
        return clampInt(limit, 1, max);
    }

    private int clampInt(int value, int min, int max) {
        if (value < min) {
            return min;
        }
        if (value > max) {
            return max;
        }
        return value;
    }

    private long clampLong(long value, long min, long max) {
        if (value < min) {
            return min;
        }
        if (value > max) {
            return max;
        }
        return value;
    }
}

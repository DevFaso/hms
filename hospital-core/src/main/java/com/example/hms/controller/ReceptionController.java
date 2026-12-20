package com.example.hms.controller;

import com.example.hms.service.billing.CheckInVisitType;
import com.example.hms.security.chart.RestrictedChartPolicy;
import java.util.Optional;
import com.example.hms.config.SecurityConstants;
import com.example.hms.security.tenant.ActingScopeResolver;
import com.example.hms.security.audit.WriteAudited;
import com.example.hms.enums.EncounterStatus;
import com.example.hms.payload.dto.CheckInRequestDTO;
import com.example.hms.payload.dto.CheckInResponseDTO;
import com.example.hms.payload.dto.DuplicateCandidateDTO;
import com.example.hms.payload.dto.EligibilityAttestationRequestDTO;
import com.example.hms.payload.dto.FlowBoardDTO;
import com.example.hms.payload.dto.FrontDeskPatientSnapshotDTO;
import com.example.hms.payload.dto.InsuranceIssueDTO;
import com.example.hms.payload.dto.ReceptionDashboardSummaryDTO;
import com.example.hms.payload.dto.ReceptionQueueItemDTO;
import com.example.hms.payload.dto.WaitlistEntryRequestDTO;
import com.example.hms.payload.dto.WaitlistEntryResponseDTO;
import com.example.hms.service.ReceptionService;
import com.example.hms.utility.RoleValidator;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/reception")
@Tag(name = "Reception / Front Desk", description = "Receptionist cockpit — queue, snapshot, clearance APIs")
@RequiredArgsConstructor
public class ReceptionController {

    /**
     * QA D1385: the statuses a queue row can carry - the appointment's own,
     * and the front-desk statuses ReceptionServiceImpl computes from the
     * visit - plus ALL. {@code ReceptionControllerTest} keeps it complete.
     */
    static final java.util.Set<String> QUEUE_STATUSES = queueStatuses();

    /** QA D1385: the waitlist entry statuses (AppointmentWaitlist.status), plus ALL. */
    static final java.util.Set<String> WAITLIST_STATUSES = java.util.Set.of("WAITING", "OFFERED", "CLOSED", "ALL");

    private static java.util.Set<String> queueStatuses() {
        java.util.Set<String> out = new java.util.TreeSet<>(java.util.List.of(
            "ALL", "ARRIVED", "WALK_IN", "IN_PROGRESS", "COMPLETED", "CANCELLED", "LEFT_WITHOUT_BEING_SEEN", "NO_SHOW"));
        for (com.example.hms.enums.AppointmentStatus value : com.example.hms.enums.AppointmentStatus.values()) {
            out.add(value.name());
        }
        return java.util.Collections.unmodifiableSet(out);
    }

    private static final String SYSTEM_ACTOR = "system";
    private static final String FIELD_STATUS = "status";

    private final ReceptionService receptionService;
    private final RoleValidator roleValidator;

    // ── MVP 9: Summary Strip ─────────────────────────────────────────────────

    // ── MVP 1: Patient Check-In ───────────────────────────────────────────────

    @WriteAudited(skip = true, reason = "service emits its own check-in / encounter-status rows")
    @PostMapping("/check-in")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).actsWithOwnRole(authentication, 'HOSPITAL_ADMIN','RECEPTIONIST')")
    @Operation(summary = "Check in a patient for their scheduled appointment. Creates an ARRIVED encounter.")
    public ResponseEntity<CheckInResponseDTO> checkInPatient(
            @Valid @RequestBody CheckInRequestDTO request,
            @AuthenticationPrincipal UserDetails principal) {
        UUID hospitalId = resolveHospitalId();
        String actor = principal != null ? principal.getUsername() : SYSTEM_ACTOR;
        CheckInResponseDTO response = receptionService.checkInPatient(request, hospitalId, actor);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @GetMapping("/dashboard/summary")
    @PreAuthorize("hasAnyAuthority('ROLE_SUPER_ADMIN','ROLE_HOSPITAL_ADMIN','ROLE_RECEPTIONIST')")
    @Operation(summary = "Today's front-desk summary counts")
    public ResponseEntity<ReceptionDashboardSummaryDTO> getDashboardSummary(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        UUID hospitalId = resolveHospitalId();
        LocalDate effectiveDate = date != null ? date : LocalDate.now();
        return ResponseEntity.ok(receptionService.getDashboardSummary(effectiveDate, hospitalId));
    }

    // ── MVP 9: Queue ─────────────────────────────────────────────────────────

    @GetMapping("/queue")
    @PreAuthorize("hasAnyAuthority('ROLE_SUPER_ADMIN','ROLE_HOSPITAL_ADMIN','ROLE_RECEPTIONIST')")
    @Operation(summary = "Today's appointment queue with computed front-desk status")
    public ResponseEntity<List<ReceptionQueueItemDTO>> getQueue(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            @RequestParam(defaultValue = "ALL") String status,
            @RequestParam(required = false) UUID departmentId,
            @RequestParam(required = false) UUID providerId) {
        // QA D1385 (round 32): an unknown status is refused by name, any case accepted.
        String filter = com.example.hms.controller.support.QueryParameterValues.oneOf("status", status, QUEUE_STATUSES);
        UUID hospitalId = resolveHospitalId();
        LocalDate effectiveDate = date != null ? date : LocalDate.now();
        return ResponseEntity.ok(receptionService.getQueue(effectiveDate, hospitalId,
            filter == null ? "ALL" : filter, departmentId, providerId));
    }

    // ── MVP 9: Patient Snapshot ───────────────────────────────────────────────

    @GetMapping("/patients/{patientId}/open-visit")
    @PreAuthorize("hasAnyAuthority('ROLE_SUPER_ADMIN','ROLE_HOSPITAL_ADMIN','ROLE_RECEPTIONIST')")
    public ResponseEntity<com.example.hms.payload.dto.ReceptionOpenVisitDTO> getOpenVisit(
            @PathVariable UUID patientId) {
        return receptionService.getOpenVisit(patientId, resolveHospitalId())
            .map(ResponseEntity::ok)
            .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @GetMapping("/patients/{patientId}/snapshot")
    @PreAuthorize("hasAnyAuthority('ROLE_SUPER_ADMIN','ROLE_HOSPITAL_ADMIN','ROLE_RECEPTIONIST')")
    @Operation(summary = "Front-desk patient snapshot: demographics, insurance, billing alerts")
    @RestrictedChartPolicy(value = RestrictedChartPolicy.Mode.MASK,
        reason = "the desk snapshot: identity, appointments and balance; clinical fields masked")
    public ResponseEntity<FrontDeskPatientSnapshotDTO> getPatientSnapshot(@PathVariable UUID patientId,
            @RequestParam(required = false) UUID appointmentId) {
        UUID hospitalId = resolveHospitalId();
        return ResponseEntity.ok(receptionService.getPatientSnapshot(patientId, hospitalId, appointmentId));
    }

    // ── MVP 10: Insurance Issues ──────────────────────────────────────────────

    @GetMapping("/insurance/issues")
    @PreAuthorize("hasAnyAuthority('ROLE_SUPER_ADMIN','ROLE_HOSPITAL_ADMIN','ROLE_RECEPTIONIST')")
    @Operation(summary = "Patients with appointment today who have missing/expired/no-primary insurance")
    public ResponseEntity<List<InsuranceIssueDTO>> getInsuranceIssues(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        UUID hospitalId = resolveHospitalId();
        LocalDate effectiveDate = date != null ? date : LocalDate.now();
        return ResponseEntity.ok(receptionService.getInsuranceIssues(effectiveDate, hospitalId));
    }

    // ── MVP 10: Payments Pending ──────────────────────────────────────────────

    @GetMapping("/payments/pending")
    @PreAuthorize("hasAnyAuthority('ROLE_SUPER_ADMIN','ROLE_HOSPITAL_ADMIN','ROLE_RECEPTIONIST','ROLE_BILLING_SPECIALIST','ROLE_ACCOUNTANT')")
    @Operation(summary = "Patients with appointment today who have outstanding invoice balances")
    public ResponseEntity<List<ReceptionQueueItemDTO>> getPaymentsPending(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        UUID hospitalId = resolveHospitalId();
        LocalDate effectiveDate = date != null ? date : LocalDate.now();
        return ResponseEntity.ok(receptionService.getPaymentsPending(effectiveDate, hospitalId));
    }

    // ── MVP 10: Flow Board ────────────────────────────────────────────────────

    @GetMapping("/flow-board")
    @PreAuthorize("hasAnyAuthority('ROLE_SUPER_ADMIN','ROLE_HOSPITAL_ADMIN','ROLE_RECEPTIONIST')")
    @Operation(summary = "Kanban-style patient flow board grouped by front-desk status")
    public ResponseEntity<FlowBoardDTO> getFlowBoard(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            @RequestParam(required = false) UUID departmentId) {
        UUID hospitalId = resolveHospitalId();
        LocalDate effectiveDate = date != null ? date : LocalDate.now();
        return ResponseEntity.ok(receptionService.getFlowBoard(effectiveDate, hospitalId, departmentId));
    }

    // ── MVP 11: Duplicate candidate detection ────────────────────────────────

    // Every role the patient-registration form serves (the patient
    // registrars, SecurityConstants.USER_REGISTRAR_AUTHORITIES): the form
    // calls this while the registrar types, and a nurse or midwife got a 403
    // that sent them to the error page (QA D40).
    // What the desk has typed travels in the body, never in the URL.
    @com.example.hms.security.ReadsOnly("the registration form's duplicate check, under POST so its identifiers"
        + " stay out of the URL")
    @PostMapping("/patients/duplicate-candidates")
    @PreAuthorize("hasAnyAuthority(" + SecurityConstants.USER_REGISTRAR_AUTHORITIES + ")")
    @Operation(summary = "Return possible duplicate patient records ranked by confidence score")
    public ResponseEntity<List<DuplicateCandidateDTO>> getDuplicateCandidates(
            @RequestBody(required = false)
            com.example.hms.payload.dto.identifiersearch.DuplicateCandidateRequestDTO body) {
        String name = body != null ? body.name() : null;
        String dob = body != null ? body.dob() : null;
        String phone = body != null ? body.phone() : null;
        UUID hospitalId = resolveHospitalId();
        if (hospitalId == null) {
            // No pinned hospital (a super-admin in global view, or a caller
            // with several hospitals and none chosen): a duplicate check has
            // no scope, and an unscoped patient search would cross tenants.
            return ResponseEntity.ok(List.of());
        }
        return ResponseEntity.ok(receptionService.getDuplicateCandidates(name, dob, phone, hospitalId));
    }

    // ── MVP 11: Waitlist ──────────────────────────────────────────────────────

    @PostMapping("/waitlist")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).actsWithOwnRole(authentication, 'HOSPITAL_ADMIN','RECEPTIONIST')")
    @Operation(summary = "Add a patient to the appointment waitlist")
    public ResponseEntity<WaitlistEntryResponseDTO> addToWaitlist(
            @Valid @RequestBody WaitlistEntryRequestDTO request,
            @AuthenticationPrincipal UserDetails principal) {
        UUID hospitalId = resolveHospitalId();
        String actor = principal != null ? principal.getUsername() : SYSTEM_ACTOR;
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(receptionService.addToWaitlist(request, hospitalId, actor));
    }

    @GetMapping("/waitlist")
    @PreAuthorize("hasAnyAuthority('ROLE_SUPER_ADMIN','ROLE_HOSPITAL_ADMIN','ROLE_RECEPTIONIST')")
    @Operation(summary = "List waitlist entries, optionally filtered by department and status")
    public ResponseEntity<List<WaitlistEntryResponseDTO>> getWaitlist(
            @RequestParam(required = false) UUID departmentId,
            @RequestParam(required = false, defaultValue = "WAITING") String status) {
        // QA D1385 (round 32): an unknown status is refused by name (it listed nobody), any case accepted.
        String code = com.example.hms.controller.support.QueryParameterValues.oneOf("status", status, WAITLIST_STATUSES);
        UUID hospitalId = resolveHospitalId();
        // QA D1324 (round 29): "Tous" lists every entry; ALL (any case) reads as no status filter.
        String effective = code == null || "ALL".equals(code) ? null : code;
        return ResponseEntity.ok(receptionService.getWaitlist(hospitalId, departmentId, effective));
    }

    @PostMapping("/waitlist/{id}/offer")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).actsWithOwnRole(authentication, 'HOSPITAL_ADMIN','RECEPTIONIST')")
    @Operation(summary = "Offer a concrete slot to a waitlist entry",
        description = "Holds the slot for the offer window and notifies the patient. "
            + "Expiry defaults to 48 hours, capped at the slot's start time.")
    public ResponseEntity<WaitlistEntryResponseDTO> offerWaitlistSlot(
            @PathVariable UUID id,
            @RequestParam UUID slotId,
            @RequestParam(required = false) Integer expiresInHours) {
        UUID hospitalId = resolveHospitalId();
        return ResponseEntity.ok(
                receptionService.offerWaitlistSlot(id, hospitalId, slotId, expiresInHours));
    }

    @PostMapping("/waitlist/{id}/accept-offer")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).actsWithOwnRole(authentication, 'HOSPITAL_ADMIN','RECEPTIONIST')")
    @Operation(summary = "Confirm the patient wants the offered slot",
        description = "Books the offered slot as a normal appointment and closes the entry.")
    public ResponseEntity<WaitlistEntryResponseDTO> acceptWaitlistOffer(@PathVariable UUID id) {
        UUID hospitalId = resolveHospitalId();
        return ResponseEntity.ok(receptionService.acceptWaitlistOffer(id, hospitalId));
    }

    @PostMapping("/waitlist/{id}/decline-offer")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).actsWithOwnRole(authentication, 'HOSPITAL_ADMIN','RECEPTIONIST')")
    @Operation(summary = "Record that the patient passed on the offered slot",
        description = "Frees the held slot and returns the entry to WAITING.")
    public ResponseEntity<WaitlistEntryResponseDTO> declineWaitlistOffer(@PathVariable UUID id) {
        UUID hospitalId = resolveHospitalId();
        return ResponseEntity.ok(receptionService.declineWaitlistOffer(id, hospitalId));
    }

    @PostMapping("/waitlist/{id}/close")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).actsWithOwnRole(authentication, 'HOSPITAL_ADMIN','RECEPTIONIST')")
    @Operation(summary = "Close / remove a waitlist entry")
    public ResponseEntity<Void> closeWaitlistEntry(
            @PathVariable UUID id,
            // QA D1157: the reason is required by the service; an empty body is refused like a blank one.
            @jakarta.validation.Valid @RequestBody(required = false)
            com.example.hms.payload.dto.scheduling.CloseReasonRequestDTO body) {
        UUID hospitalId = resolveHospitalId();
        receptionService.closeWaitlistEntry(id, hospitalId, body == null ? null : body.getReason());
        return ResponseEntity.noContent().build();
    }

    // ── MVP 11: Insurance eligibility attestation ─────────────────────────────

    @PostMapping("/insurance/{insuranceId}/attest-eligibility")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).actsWithOwnRole(authentication, 'HOSPITAL_ADMIN','RECEPTIONIST')")
    @Operation(summary = "Record manual eligibility verification for an insurance record")
    public ResponseEntity<Void> attestEligibility(
            @PathVariable UUID insuranceId,
            @RequestBody EligibilityAttestationRequestDTO request,
            @AuthenticationPrincipal UserDetails principal) {
        UUID hospitalId = resolveHospitalId();
        String actor = principal != null ? principal.getUsername() : SYSTEM_ACTOR;
        receptionService.attestEligibility(insuranceId, hospitalId, actor, request);
        return ResponseEntity.noContent().build();
    }

    // ── QA R97-01: self-pay declaration ───────────────────────────────────────

    @WriteAudited(skip = true, reason = "service emits its own self-pay declaration row")
    @PutMapping("/patients/{patientId}/self-pay")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).actsWithOwnRole(authentication, 'HOSPITAL_ADMIN','RECEPTIONIST')")
    @Operation(summary = "Record that the patient has no insurance and pays for their own care at this hospital")
    public ResponseEntity<Void> declareSelfPay(@PathVariable UUID patientId,
                                               @AuthenticationPrincipal UserDetails principal) {
        receptionService.declareSelfPay(patientId, resolveHospitalId(),
                principal != null ? principal.getUsername() : SYSTEM_ACTOR);
        return ResponseEntity.noContent().build();
    }

    @WriteAudited(skip = true, reason = "service emits its own self-pay declaration row")
    @DeleteMapping("/patients/{patientId}/self-pay")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).actsWithOwnRole(authentication, 'HOSPITAL_ADMIN','RECEPTIONIST')")
    @Operation(summary = "Withdraw the patient's self-pay declaration at this hospital")
    public ResponseEntity<Void> withdrawSelfPay(@PathVariable UUID patientId,
                                                @AuthenticationPrincipal UserDetails principal) {
        receptionService.withdrawSelfPay(patientId, resolveHospitalId(),
                principal != null ? principal.getUsername() : SYSTEM_ACTOR);
        return ResponseEntity.noContent().build();
    }

    // ── MVP 11: Flow board – encounter status update (drag-and-drop) ──────────

    @WriteAudited(skip = true, reason = "service emits its own check-in / encounter-status rows")
    @PatchMapping("/encounters/{encounterId}/status")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).actsWithOwnRole(authentication, 'HOSPITAL_ADMIN','RECEPTIONIST','DOCTOR','NURSE','MIDWIFE')")
    @Operation(summary = "Update encounter status (used by flow board drag-and-drop). Doctors/Nurses/Midwives may only update their own patients' encounters.")
    public ResponseEntity<Void> updateEncounterStatus(
            @PathVariable UUID encounterId,
            @RequestBody java.util.Map<String, String> body,
            @AuthenticationPrincipal UserDetails principal) {
        UUID hospitalId = resolveHospitalId();
        String statusStr = body.get(FIELD_STATUS);
        // QA round 29 sweep: a missing or unknown status is named (it was an empty 400).
        if (statusStr == null || statusStr.isBlank()) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_STATUS, "reception.encounterStatus.required");
        }
        EncounterStatus status;
        try {
            status = EncounterStatus.valueOf(statusStr.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_STATUS, "reception.encounterStatus.required");
        }
        String callerUsername = principal != null ? principal.getUsername() : SYSTEM_ACTOR;
        receptionService.updateEncounterStatus(encounterId, status, hospitalId, callerUsername);
        return ResponseEntity.noContent().build();
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private UUID resolveHospitalId() {
        return Optional.ofNullable(ActingScopeResolver.pinnedHospitalIdOrNull())
                .orElse(null);
    }

    @com.example.hms.validation.RejectsUnknownFields(com.example.hms.validation.RejectsUnknownFields.Kind.SEARCH)
    public record CheckInQuote(
            @jakarta.validation.constraints.NotNull UUID appointmentId,
            @jakarta.validation.constraints.NotNull CheckInVisitType visitType) {}

    @PostMapping("/patients/{patientId}/check-in-quote")
    @PreAuthorize("hasAnyAuthority('ROLE_SUPER_ADMIN','ROLE_HOSPITAL_ADMIN','ROLE_RECEPTIONIST')")
    @com.example.hms.security.ReadsOnly("Financial estimate only, without creating an encounter or posting a charge")
    @RestrictedChartPolicy(value = RestrictedChartPolicy.Mode.MASK,
            reason = "Only the financial part of the masked desk snapshot")
    public ResponseEntity<FrontDeskPatientSnapshotDTO.InsuranceSummary> checkInQuote(@PathVariable UUID patientId,
            @jakarta.validation.Valid @RequestBody CheckInQuote request) {
        return ResponseEntity.ok(receptionService.getPatientSnapshot(patientId, resolveHospitalId(),
                request.appointmentId(), request.visitType()).getInsurance());
    }
}

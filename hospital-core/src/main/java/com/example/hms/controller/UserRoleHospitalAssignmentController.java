package com.example.hms.controller;

import com.example.hms.security.audit.WriteAudited;
import com.example.hms.payload.dto.AssignmentMinimalDTO;
import com.example.hms.payload.dto.UserRoleHospitalAssignmentRequestDTO;
import com.example.hms.payload.dto.UserRoleHospitalAssignmentResponseDTO;
import com.example.hms.payload.dto.assignment.AssignmentSearchCriteria;
import com.example.hms.payload.dto.assignment.UserRoleAssignmentBatchResponseDTO;
import com.example.hms.payload.dto.assignment.UserRoleAssignmentBulkImportRequestDTO;
import com.example.hms.payload.dto.assignment.UserRoleAssignmentBulkImportResponseDTO;
import com.example.hms.payload.dto.assignment.UserRoleAssignmentConfirmationRequestDTO;
import com.example.hms.payload.dto.assignment.UserRoleAssignmentMultiRequestDTO;
import com.example.hms.payload.dto.assignment.UserRoleAssignmentPublicViewDTO;
import com.example.hms.service.UserRoleHospitalAssignmentService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/assignments")
@RequiredArgsConstructor
@Slf4j
public class UserRoleHospitalAssignmentController {

    /**
     * Platform admin rules 2026-11-20, rule 1a: the endpoints an organisation admin works too
     * (create one assignment, read, the invitation code paths, switch off). Editing, deleting, the
     * multi-hospital grant and the bulk import stay the hospital admin's and the super-admin's.
     */
    private static final String ASSIGNMENT_ADMIN =
        "hasAnyAuthority(" + com.example.hms.config.SecurityConstants.ASSIGNMENT_ADMIN_AUTHORITIES + ")";

    private static final String CONFIRMATION_CODE = "confirmationCode";

    private final UserRoleHospitalAssignmentService assignmentService;

    @WriteAudited(skip = true, reason = "service emits ROLE_ASSIGNED / ASSIGNMENT_CONFIRMED")
    @Operation(summary = "Assign a user and role across multiple hospitals or organizations")
    @PreAuthorize("hasAnyRole('HOSPITAL_ADMIN','SUPER_ADMIN')")
    @PostMapping("/multi-scope")
    public ResponseEntity<UserRoleAssignmentBatchResponseDTO> assignAcrossMultipleScopes(
            @Valid @RequestBody UserRoleAssignmentMultiRequestDTO requestDTO) {
    String roleIdentifier = requestDTO.getRoleId() != null
        ? String.valueOf(requestDTO.getRoleId())
        : requestDTO.getRoleName();
    // The free-text identifier may be an e-mail address or a phone number: only the id is logged.
    log.info("🌐 Assigning role '{}' across multiple scopes for user '{}'", roleIdentifier,
        requestDTO.getUserId() != null ? requestDTO.getUserId() : "(by identifier)");
        return ResponseEntity.ok(assignmentService.assignRoleToMultipleScopes(requestDTO));
    }

    @WriteAudited(skip = true, reason = "service emits ROLE_ASSIGNED / ASSIGNMENT_CONFIRMED")
    @Operation(summary = "Assign a role to a user in a hospital")
    @PreAuthorize(ASSIGNMENT_ADMIN)
    @PostMapping
    public ResponseEntity<UserRoleHospitalAssignmentResponseDTO> createAssignment(
            @Valid @RequestBody UserRoleHospitalAssignmentRequestDTO requestDTO) {
        log.info("🛠 Creating assignment for user {}", requestDTO.getUserId());
        // QA r117: the invitation goes out AFTER_COMMIT on this thread; its outcomes are drained
        // so the creator reads whether the code went anywhere, as after a regeneration.
        com.example.hms.utility.ActivationDeliveryTracker.open();
        try {
            UserRoleHospitalAssignmentResponseDTO dto = assignmentService.assignRole(requestDTO);
            dto.setActivationDelivery(com.example.hms.utility.ActivationDeliveryTracker.close());
            return ResponseEntity.ok(dto);
        } finally {
            com.example.hms.utility.ActivationDeliveryTracker.close();
        }
    }

    @Operation(summary = "Update an existing assignment")
    @PreAuthorize("hasAnyRole('HOSPITAL_ADMIN','SUPER_ADMIN')")
    @PutMapping("/{id}")
    public ResponseEntity<UserRoleHospitalAssignmentResponseDTO> updateAssignment(
            @PathVariable UUID id,
            @Valid @RequestBody UserRoleHospitalAssignmentRequestDTO requestDTO) {
        log.info("🔄 Updating assignment {}", id);
        return ResponseEntity.ok(assignmentService.updateAssignment(id, requestDTO));
    }

    @Operation(summary = "Get a specific assignment by ID")
    @PreAuthorize(ASSIGNMENT_ADMIN)
    @GetMapping("/{id}")
    public ResponseEntity<UserRoleHospitalAssignmentResponseDTO> getAssignment(@PathVariable UUID id) {
        log.info("📥 Fetching assignment by ID {}", id);
        return ResponseEntity.ok(assignmentService.getAssignmentById(id));
    }

    @Operation(summary = "Regenerate an assignment code and optionally resend notifications")
    @PreAuthorize(ASSIGNMENT_ADMIN)
    @PostMapping("/{assignmentId}/regenerate-code")
    public ResponseEntity<UserRoleHospitalAssignmentResponseDTO> regenerateAssignmentCode(
            @PathVariable UUID assignmentId,
            @Parameter(description = "Send notification emails/SMS after regeneration", example = "true")
            @RequestParam(defaultValue = "true") boolean resendNotifications) {
        log.info("🔁 Regenerating assignment code for assignment '{}' (resendNotifications={})", assignmentId, resendNotifications);
        com.example.hms.utility.ActivationDeliveryTracker.open();
        try {
            UserRoleHospitalAssignmentResponseDTO dto =
                assignmentService.regenerateAssignmentCode(assignmentId, resendNotifications);
            // The resend runs AFTER_COMMIT on this thread; drain its outcomes
            // so the admin sees whether the new code actually went anywhere.
            dto.setActivationDelivery(com.example.hms.utility.ActivationDeliveryTracker.close());
            return ResponseEntity.ok(dto);
        } finally {
            com.example.hms.utility.ActivationDeliveryTracker.close();
        }
    }

    @Operation(summary = "Resend the onboarding email + SMS for an existing assignment",
        description = "Returns the per-channel delivery report so the caller can tell a real "
            + "send from a deployment with no mail/SMS transport — a refused SMS returns its localized reason. An unconfirmed SMS retains "
            + "the code and cooldown and returns a localized warning.")
    @PreAuthorize(ASSIGNMENT_ADMIN)
    @PostMapping("/{assignmentId}/resend-notification")
    public ResponseEntity<java.util.List<com.example.hms.payload.dto.NotificationDeliveryStatusDTO>>
            resendNotification(@PathVariable UUID assignmentId) {
        log.info("📧 Resending notifications for assignment '{}'", assignmentId);
        com.example.hms.utility.ActivationDeliveryTracker.open();
        try {
            assignmentService.resendNotifications(assignmentId);
            return ResponseEntity.ok(com.example.hms.utility.ActivationDeliveryTracker.close());
        } finally {
            com.example.hms.utility.ActivationDeliveryTracker.close();
        }
    }

    @WriteAudited(skip = true, reason = "service emits DATA_ACCESS for the reveal, without the code")
    @Operation(summary = "Show the registrar the one-time activation code of a pending assignment",
        description = "QA r65 D2764: for handing the code over in person when the SMS and the e-mail "
            + "went nowhere. Only the registrar of the assignment, only while it is unverified.")
    @PreAuthorize(ASSIGNMENT_ADMIN)
    @PostMapping("/{assignmentId}/activation-code")
    public ResponseEntity<com.example.hms.payload.dto.AssignmentActivationCodeDTO> revealActivationCode(
            @PathVariable UUID assignmentId) {
        // The code is never logged: only that it was asked for.
        log.info("🔑 Activation code asked for assignment '{}'", assignmentId);
        return ResponseEntity.ok()
            .cacheControl(org.springframework.http.CacheControl.noStore())
            .body(assignmentService.revealActivationCode(assignmentId));
    }

    @WriteAudited(skip = true, reason = "service emits ROLE_ASSIGNED / ASSIGNMENT_CONFIRMED")
    @Operation(summary = "Confirm an assignment using the registrar's confirmation code")
    @PreAuthorize(ASSIGNMENT_ADMIN)
    @PostMapping("/{assignmentId}/confirm")
    public ResponseEntity<UserRoleHospitalAssignmentResponseDTO> confirmAssignment(
            @PathVariable UUID assignmentId,
            @Valid @RequestBody UserRoleAssignmentConfirmationRequestDTO requestDTO) {
        log.info("✅ Confirming assignment '{}'", assignmentId);
        return ResponseEntity.ok(assignmentService.confirmAssignment(assignmentId, requestDTO.getConfirmationCode()));
    }

    @Operation(summary = "Get all role assignments with pagination")
    @PreAuthorize(ASSIGNMENT_ADMIN)
    @GetMapping
    @com.example.hms.security.tenant.OrganisationScopedHospitalId(reason = "getAllAssignments lists a named "
        + "hospital only inside the caller's assignment scope (scopedListing), else its own reach")
    public ResponseEntity<Page<UserRoleHospitalAssignmentResponseDTO>> getAllAssignments(
            @Parameter(description = "Page number", example = "0")
            @RequestParam(defaultValue = "0") int page,

            @Parameter(description = "Page size", example = "20")
            @RequestParam(defaultValue = "20") int size,

            @Parameter(description = "Filter by hospital ID")
            @RequestParam(required = false) UUID hospitalId,

            @Parameter(description = "Filter by active state")
            @RequestParam(required = false) Boolean active,

            @Parameter(description = "Filter by assignment code")
            @RequestParam(required = false) String assignmentCode,

            @Parameter(description = "Only invitations whose activation message did not reach the person")
            @RequestParam(required = false) Boolean deliveryProblem
    ) {
        return assignmentPage(page, size, hospitalId, active, null, assignmentCode, deliveryProblem);
    }

    /**
     * The same list narrowed to a free-text term across the user, the role, the hospital and the
     * assignment code. The term is often a colleague's name, phone number or e-mail address, so it
     * travels in the body, never in the URL; the other filters and the paging stay in the query.
     */
    @Operation(summary = "Search role assignments by a typed term (in the body), with pagination")
    @PreAuthorize(ASSIGNMENT_ADMIN)
    @com.example.hms.security.ReadsOnly("the assignments page's search box, under POST so the typed term stays out"
        + " of the URL")
    @PostMapping("/term-search")
    @com.example.hms.security.tenant.OrganisationScopedHospitalId(reason = "termSearchAssignments lists a named "
        + "hospital only inside the caller's assignment scope (scopedListing), else its own reach")
    public ResponseEntity<Page<UserRoleHospitalAssignmentResponseDTO>> termSearchAssignments(
            @Valid @RequestBody com.example.hms.payload.dto.identifiersearch.SearchTermRequestDTO body,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) UUID hospitalId,
            @RequestParam(required = false) Boolean active,
            @RequestParam(required = false) String assignmentCode,
            @RequestParam(required = false) Boolean deliveryProblem
    ) {
        return assignmentPage(page, size, hospitalId, active, body.term(), assignmentCode, deliveryProblem);
    }

    private ResponseEntity<Page<UserRoleHospitalAssignmentResponseDTO>> assignmentPage(
            int page, int size, UUID hospitalId, Boolean active, String search, String assignmentCode,
            Boolean deliveryProblem) {
        // QA D1295 class: pages of an unordered query repeat or skip rows; newest assignment first.
        Pageable pageable = PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "assignedAt", "id"));
        AssignmentSearchCriteria criteria = AssignmentSearchCriteria.builder()
            .hospitalId(hospitalId != null ? hospitalId.toString() : null)
            .active(active)
            .search(StringUtils.hasText(search) ? search.trim() : null)
            .assignmentCode(StringUtils.hasText(assignmentCode) ? assignmentCode.trim() : null)
            .deliveryProblem(Boolean.TRUE.equals(deliveryProblem) ? Boolean.TRUE : null)
            .build();

        // The typed term is not logged: it often names a person.
        log.info("📄 Fetching assignments (page {}, size {}, hospitalId={}, active={}, term={}, assignmentCode={})",
            page, size, hospitalId, active, StringUtils.hasText(search) ? "given" : "none",
            StringUtils.hasText(assignmentCode) ? "given" : "none");
        Page<UserRoleHospitalAssignmentResponseDTO> resultPage =
                assignmentService.getAllAssignments(pageable, criteria);
        return ResponseEntity.ok(resultPage);
    }

    @Operation(summary = "Get minimal assignments for dropdowns")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    @GetMapping("/minimal")
    public ResponseEntity<List<AssignmentMinimalDTO>> getMinimalAssignments() {
        log.info("📥 Fetching minimal assignments for dropdown");
        return ResponseEntity.ok(assignmentService.getMinimalAssignments());
    }

    @Operation(summary = "Public view of an assignment by assignment code")
    @PreAuthorize("permitAll()")
    @GetMapping("/public/{assignmentCode}")
    public ResponseEntity<UserRoleAssignmentPublicViewDTO> getPublicAssignment(@PathVariable String assignmentCode) {
        log.info("🌐 Fetching public assignment view for code '{}'", assignmentCode);
        return ResponseEntity.ok(assignmentService.getAssignmentPublicView(assignmentCode));
    }

    @Operation(summary = "Self-service verification: assignee submits their 6-digit confirmation code")
    @PostMapping("/public/{assignmentCode}/verify")
    public ResponseEntity<UserRoleAssignmentPublicViewDTO> verifyAssignmentByCode(
            @PathVariable String assignmentCode,
            @io.swagger.v3.oas.annotations.parameters.RequestBody(description = "JSON body with confirmationCode field")
            @RequestBody java.util.Map<String, String> body) {
        String confirmationCode = body != null ? body.get(CONFIRMATION_CODE) : null;
        // QA round 29 sweep: a missing code is named, not answered "invalid code".
        com.example.hms.exception.RequiredFields.check()
            .requireValue(confirmationCode, CONFIRMATION_CODE, "assignment.verify.codeRequired")
            .orThrow();
        log.info("🔐 Self-service verification attempt for assignment code '{}'", assignmentCode);
        return ResponseEntity.ok(assignmentService.verifyAssignmentByCode(assignmentCode, confirmationCode));
    }

    @Operation(summary = "Self-service activation by phone number and the one-time code from the SMS (QA D1123)")
    @PostMapping("/public/activate-by-phone")
    public ResponseEntity<UserRoleAssignmentPublicViewDTO> verifyAssignmentByPhone(
            @io.swagger.v3.oas.annotations.parameters.RequestBody(description = "JSON body with phone and confirmationCode")
            @RequestBody java.util.Map<String, String> body) {
        String phone = body != null ? body.get("phone") : null;
        String confirmationCode = body != null ? body.get(CONFIRMATION_CODE) : null;
        // QA round 29 sweep: both are named at once when missing, not answered "invalid code".
        com.example.hms.exception.RequiredFields.check()
            .requireValue(phone, "phone", "assignment.verify.phoneRequired")
            .requireValue(confirmationCode, CONFIRMATION_CODE, "assignment.verify.codeRequired")
            .orThrow();
        log.info("🔐 Self-service activation attempt by phone");
        return ResponseEntity.ok(assignmentService.verifyAssignmentByPhone(phone, confirmationCode));
    }

    @Operation(
        summary = "Deactivate an assignment (preferred over DELETE)",
        description = "Soft-deactivates the assignment by setting active=false. " +
                      "The record is preserved for audit and historical integrity. " +
                      "Use this instead of DELETE whenever a staff member's role ends.")
    @PreAuthorize(ASSIGNMENT_ADMIN)
    @PatchMapping("/{id}/deactivate")
    public ResponseEntity<Void> deactivateAssignment(@PathVariable UUID id) {
        log.info("🔒 Deactivating assignment ID {}", id);
        assignmentService.deactivateAssignment(id);
        return ResponseEntity.noContent().build();
    }

    /**
     * Hard-deletes an assignment row by ID.
     *
     * @deprecated since 1.1 — hard delete erases audit history. Prefer
     *             {@code PATCH /api/user-role-hospital-assignments/{id}/deactivate}
     *             which preserves the row with a deactivation timestamp.
     *             Removal target: v2.0.
     */
    @Operation(
        summary = "Delete an assignment by ID",
        description = "⚠️ DEPRECATED — hard-deletes the assignment row. " +
                      "Prefer PATCH /{id}/deactivate to preserve audit history. " +
                      "This endpoint will be removed in a future release.",
        deprecated = true)
    @Deprecated(since = "1.1", forRemoval = true)
    @PreAuthorize("hasAnyRole('HOSPITAL_ADMIN','SUPER_ADMIN')")
    @DeleteMapping("/{id}")
    public ResponseEntity<Void> deleteAssignment(@PathVariable UUID id) {
        log.warn("⚠️ [DEPRECATED] Hard-deleting assignment ID {} — consider using PATCH /{id}/deactivate instead", id);
        assignmentService.deleteAssignment(id);
        return ResponseEntity.noContent().build();
    }

    @Operation(summary = "Retire all assignments of a specific user",
        description = "Deactivates every assignment the user holds; the rows are kept, because "
            + "encounters and other clinical records keep the assignment they were recorded under.")
    @PreAuthorize("hasAnyRole('HOSPITAL_ADMIN','SUPER_ADMIN')")
    @DeleteMapping("/user/{userId}")
    public ResponseEntity<Void> deleteAllForUser(@PathVariable UUID userId) {
        log.warn("🔒 Deactivating all assignments for user ID {}", userId);
        assignmentService.retireAssignmentsForUserWithinCallerScope(userId);
        return ResponseEntity.noContent().build();
    }

    @Operation(summary = "Delete a role if it's not assigned")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    @DeleteMapping("/role/{roleId}")
    public ResponseEntity<Void> deleteRoleIfUnassigned(@PathVariable UUID roleId) {
        log.warn("🔐 Attempting to delete role ID {}", roleId);
        assignmentService.deleteRole(roleId);
        return ResponseEntity.noContent().build();
    }

    @Operation(summary = "Bulk import assignments via CSV payload")
    @PreAuthorize("hasAnyRole('HOSPITAL_ADMIN','SUPER_ADMIN')")
    @PostMapping("/bulk-import")
    public ResponseEntity<UserRoleAssignmentBulkImportResponseDTO> bulkImportAssignments(
            @Valid @RequestBody UserRoleAssignmentBulkImportRequestDTO requestDTO) {
        log.info("📦 Bulk importing assignments (delimiter='{}')", requestDTO.getDelimiter());
        return ResponseEntity.ok(assignmentService.bulkImportAssignments(requestDTO));
    }
}

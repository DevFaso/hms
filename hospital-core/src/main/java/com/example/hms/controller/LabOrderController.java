package com.example.hms.controller;

import com.example.hms.payload.dto.ApiResponseWrapper;
import com.example.hms.payload.dto.LabOrderRequestDTO;
import com.example.hms.payload.dto.LabOrderResponseDTO;
import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.LabOrderStatus;
import com.example.hms.security.audit.WriteAuditInterceptor;
import com.example.hms.security.audit.WriteAudited;
import com.example.hms.service.LabOrderService;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

import org.springframework.context.MessageSource;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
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
import jakarta.validation.constraints.NotBlank;

import java.util.Locale;
import java.util.UUID;

@RestController
@RequestMapping("/lab-orders")
@Tag(name = "Lab Order Management", description = "Endpoints for managing lab orders")
@RequiredArgsConstructor
public class LabOrderController {

    private final LabOrderService labOrderService;
    private final MessageSource messageSource;

    /**
     * Create a new lab order.
     * Doctors, Nurses, Staff, and Admins can create.
     */
    @PostMapping
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'DOCTOR','NURSE')")
    @WriteAudited(entity = "LAB_ORDER", eventType = AuditEventType.LAB_ORDER_CREATED)
    @Operation(summary = "Create Lab Order", description = "Creates a new lab order capturing ICD-10 diagnosis, order channel, documentation, and signature metadata")
    @ApiResponse(responseCode = "201", description = "Lab order created successfully")
    @ApiResponse(responseCode = "400", description = "Invalid request")
    @ApiResponse(responseCode = "500", description = "Internal server error")
    public ResponseEntity<ApiResponseWrapper<LabOrderResponseDTO>> createLabOrder(
        @Valid @RequestBody LabOrderRequestDTO requestDTO,
        @RequestHeader(name = "Accept-Language", required = false) Locale locale) {

        LabOrderResponseDTO created = labOrderService.createLabOrder(requestDTO, locale);
        WriteAuditInterceptor.describeWrite(created.getId(), created.getPatientId());
        auditLabOrder(com.example.hms.enums.AuditEventType.LAB_ORDER_CREATED, created);
        return ResponseEntity.status(201).body(ApiResponseWrapper.success(created));
    }

    /**
     * B1: the laboratories the caller may route an order to. Declared before
     * {@code /{id}} in reading order only; Spring matches the literal path first.
     */
    @GetMapping("/performing-labs")
    @PreAuthorize("hasAnyRole('DOCTOR', 'NURSE', 'SUPER_ADMIN')")
    @Operation(summary = "List performing laboratories",
               description = "Active hospitals other than the caller's own whose laboratory can perform an order")
    @ApiResponse(responseCode = "200", description = "Candidate laboratories retrieved successfully")
    public ResponseEntity<ApiResponseWrapper<java.util.List<com.example.hms.payload.dto.PerformingLabOptionDTO>>> listPerformingLabs() {
        return ResponseEntity.ok(ApiResponseWrapper.success(labOrderService.listPerformingLabs()));
    }

    /**
     * The duplicate-order warning before submitting: the patient's active
     * orders of the same test at this hospital, placed recently. A literal
     * path, matched before {@code /{id}}. Empty when there is none, or when
     * the caller may not order tests at that hospital.
     */
    @GetMapping("/duplicates")
    @PreAuthorize("hasAnyRole('DOCTOR', 'NURSE', 'SUPER_ADMIN')")
    @Operation(summary = "Preview potential duplicate lab orders before submission",
               description = "Active or already resulted orders (not cancelled or voided) of the same test for the same "
                   + "patient at the same hospital within the duplicate window. Ordering anyway is allowed: send "
                   + "the ids returned here as acknowledgedDuplicateOrderIds on the create request; it is recorded "
                   + "as acknowledged only when they cover every duplicate found when the order is placed.")
    @ApiResponse(responseCode = "200", description = "Possible duplicates (possibly none)")
    public ResponseEntity<ApiResponseWrapper<java.util.List<com.example.hms.payload.dto.LabOrderDuplicateMatchDTO>>> previewDuplicates(
        @RequestParam UUID patientId,
        @RequestParam UUID labTestDefinitionId,
        @RequestParam(required = false) UUID hospitalId) {
        return ResponseEntity.ok(ApiResponseWrapper.success(
            labOrderService.previewDuplicates(patientId, hospitalId, labTestDefinitionId)));
    }

    /**
     * Get a lab order by ID.
     * Doctors, Nurses, Lab staff, Staff, and Admins can view.
     */
    @GetMapping("/{id}")
    @PreAuthorize("hasAnyRole('DOCTOR', 'NURSE', 'MIDWIFE', 'LAB_SCIENTIST', 'LAB_TECHNICIAN', 'LAB_MANAGER', 'LAB_DIRECTOR', 'QUALITY_MANAGER', 'STAFF', 'SUPER_ADMIN')")
    @Operation(summary = "Get Lab Order by ID", description = "Fetches a lab order by its ID")
    @ApiResponse(responseCode = "200", description = "Lab order retrieved successfully")
    @ApiResponse(responseCode = "404", description = "Lab order not found")
    public ResponseEntity<ApiResponseWrapper<LabOrderResponseDTO>> getLabOrderById(
        @PathVariable UUID id,
        @RequestHeader(name = "Accept-Language", required = false) Locale locale) {

        LabOrderResponseDTO response = labOrderService.getLabOrderById(id, locale);
        return ResponseEntity.ok(ApiResponseWrapper.success(response));
    }

    /**
     * List/search lab orders.
     * Doctors, Nurses, Lab staff, Staff, and Admins can view.
     */
    @GetMapping
    @PreAuthorize("hasAnyRole('DOCTOR', 'NURSE', 'MIDWIFE', 'LAB_SCIENTIST', 'LAB_TECHNICIAN', 'LAB_MANAGER', 'LAB_DIRECTOR', 'QUALITY_MANAGER', 'STAFF', 'SUPER_ADMIN')")
    @Operation(summary = "List Lab Orders",
               description = "Retrieves a paginated list of lab orders. Filtering by patientId requires a hospital "
                   + "scope: a caller with none — a super-admin in global view — is refused rather than served that "
                   + "patient's orders from every hospital, because a cross-hospital disclosure cannot be recorded "
                   + "without an acting hospital to record it against. The unfiltered worklist is unaffected.")
    @ApiResponse(responseCode = "200", description = "Lab orders retrieved successfully")
    @ApiResponse(responseCode = "404",
                 description = "patientId was supplied and no hospital scope could be established")
    public ResponseEntity<ApiResponseWrapper<Page<LabOrderResponseDTO>>> getAllLabOrders(
        @PageableDefault(size = 20) Pageable pageable,
        @RequestParam(required = false) UUID patientId,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime fromDate,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime toDate,
        @RequestHeader(name = "Accept-Language", required = false) Locale locale) {

        Page<LabOrderResponseDTO> page = labOrderService.searchLabOrders(patientId, fromDate, toDate, pageable, locale);
        return ResponseEntity.ok(ApiResponseWrapper.success(page));
    }

    /**
     * Update a lab order.
     * Doctors, Nurses, Staff, and Admins can update.
     */
    @PutMapping("/{id}")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'DOCTOR','NURSE')")
    @Operation(summary = "Update Lab Order", description = "Updates a lab order by ID, including diagnosis, order-channel, and standing-order attestations")
    @ApiResponse(responseCode = "200", description = "Lab order updated successfully")
    @ApiResponse(responseCode = "404", description = "Lab order not found")
    public ResponseEntity<ApiResponseWrapper<LabOrderResponseDTO>> updateLabOrder(
        @PathVariable UUID id,
        @Valid @RequestBody LabOrderRequestDTO requestDTO,
        @RequestHeader(name = "Accept-Language", required = false) Locale locale) {

        LabOrderResponseDTO updated = labOrderService.updateLabOrder(id, requestDTO, locale);
        auditLabOrder(com.example.hms.enums.AuditEventType.LAB_ORDER_UPDATED, updated);
        return ResponseEntity.ok(ApiResponseWrapper.success(updated));
    }

    /**
     * Delete a lab order.
     * Owner decision 2026-12-11: a platform administrator who also holds the lab manager's or the lab director's
     * role where the request acts, never the platform role alone. The organisation's administrator (ROLE_ADMIN)
     * neither reads nor writes clinical data (platform admin rules 2026-11-20).
     */
    @DeleteMapping("/{id}")
    @com.example.hms.security.audit.WriteAudited(eventType = com.example.hms.enums.AuditEventType.LAB_ORDER_DELETED)
    @PreAuthorize("hasRole('SUPER_ADMIN') and T(com.example.hms.security.ClinicalActor).actsWithOwnRole(authentication, 'LAB_MANAGER','LAB_DIRECTOR')")
    @Operation(summary = "Delete Lab Order", description = "Deletes a lab order")
    @ApiResponse(responseCode = "200", description = "Lab order deleted successfully")
    @ApiResponse(responseCode = "404", description = "Lab order not found")
    public ResponseEntity<ApiResponseWrapper<String>> deleteLabOrder(
        @PathVariable UUID id,
        @RequestHeader(name = "Accept-Language", required = false) Locale locale) {

        labOrderService.deleteLabOrder(id, locale);
        String message = messageSource.getMessage("laborder.deleted", new Object[]{id}, locale);
        return ResponseEntity.ok(ApiResponseWrapper.success(message));
    }

    /**
     * Transition a lab order to a new status.
     * Allowed roles vary by target status (see LabOrderServiceImpl for rules).
     */
    @PostMapping("/{id}/transition")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'DOCTOR','NURSE','MIDWIFE','LAB_TECHNICIAN','LAB_SCIENTIST','LAB_MANAGER','LAB_DIRECTOR','QUALITY_MANAGER')")
    @Operation(summary = "Transition Lab Order Status",
               description = "Advances a lab order through its lifecycle: ORDERED → PENDING → COLLECTED → RECEIVED → IN_PROGRESS → RESULTED → VERIFIED → COMPLETED. Role-based guards are enforced per transition.")
    @ApiResponse(responseCode = "200", description = "Lab order transitioned successfully")
    @ApiResponse(responseCode = "400", description = "Invalid transition")
    @ApiResponse(responseCode = "404", description = "Lab order not found")
    public ResponseEntity<ApiResponseWrapper<LabOrderResponseDTO>> transitionLabOrderStatus(
        @PathVariable UUID id,
        @Valid @RequestBody TransitionLabOrderStatusRequestDTO request,
        @RequestHeader(name = "Accept-Language", required = false) Locale locale) {

        String rawStatus = request == null ? null : request.getStatus();
        if (rawStatus == null || rawStatus.isBlank()) {
            throw new com.example.hms.exception.FieldBusinessException("status", "lab.order.statusFieldRequired");
        }
        LabOrderStatus toStatus;
        try {
            toStatus = LabOrderStatus.valueOf(rawStatus.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new com.example.hms.exception.FieldBusinessException("status", "lab.order.unknownStatus", rawStatus);
        }
        LabOrderResponseDTO result = labOrderService.transitionLabOrderStatus(id, toStatus, request.getReason(), locale);
        // QA D673: a cancel is its own audit event, not a generic update.
        auditLabOrder(toStatus == LabOrderStatus.CANCELLED
            ? com.example.hms.enums.AuditEventType.LAB_ORDER_CANCELLED
            : com.example.hms.enums.AuditEventType.LAB_ORDER_TRANSITIONED, result);
        return ResponseEntity.ok(ApiResponseWrapper.success(result));
    }

    /**
     * QA D820: void an order entered in error (the wrong patient, the wrong
     * test), from any state including COMPLETED, with a stated reason. Never a
     * delete: the order and its results are kept, the results stop loading,
     * and the order reads ENTERED_IN_ERROR. The service admits the ordering
     * hospital's lab manager or lab director. Owner decision 2026-12-11: through a
     * role held where the request acts, never the platform administrator's role alone.
     */
    @PostMapping("/{id}/void")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).actsWithOwnRole(authentication, 'LAB_MANAGER','LAB_DIRECTOR')")
    @Operation(summary = "Void Lab Order (entered in error)",
               description = "Marks the lab order and every result on it as entered in error, with a required "
                   + "reason. The rows are kept; the results no longer appear in any clinical view.")
    @ApiResponse(responseCode = "200", description = "Lab order voided")
    @ApiResponse(responseCode = "400", description = "Reason missing, or the order is already voided")
    @ApiResponse(responseCode = "404", description = "Lab order not found")
    public ResponseEntity<ApiResponseWrapper<LabOrderResponseDTO>> voidLabOrder(
        @PathVariable UUID id,
        @RequestBody(required = false) VoidLabOrderRequestDTO request,
        @RequestHeader(name = "Accept-Language", required = false) Locale locale) {

        LabOrderResponseDTO result = labOrderService.voidLabOrder(id,
            request == null ? null : request.getReason(), locale);
        auditLabOrder(AuditEventType.LAB_ORDER_ENTERED_IN_ERROR, result);
        return ResponseEntity.ok(ApiResponseWrapper.success(result));
    }

    /** QA D820: the body of a void. The reason is required (checked by the service, localised). */
    private static class VoidLabOrderRequestDTO {
        private String reason;

        public String getReason() { return reason; }
        public void setReason(String reason) { this.reason = reason; }
    }

    /** Request DTO for transitioning a lab order's status. */
    private static class TransitionLabOrderStatusRequestDTO {
        // QA D1350 (round 30): the reason in the reader's language, not an English literal.
        @NotBlank(message = "{lab.order.statusFieldRequired}")
        private String status;

        /** QA D673: required when the target status is CANCELLED. */
        private String reason;

        public String getStatus() { return status; }
        public void setStatus(String status) { this.status = status; }
        public String getReason() { return reason; }
        public void setReason(String reason) { this.reason = reason; }
    }

    /** QA D429: the lab audit row names the event, the order and its patient. Ids only. */
    private static void auditLabOrder(com.example.hms.enums.AuditEventType type, LabOrderResponseDTO order) {
        if (order != null) {
            com.example.hms.security.audit.WriteAuditDetail.describe(type, order.getId(), order.getPatientId());
        }
    }
}

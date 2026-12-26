package com.example.hms.controller;

import com.example.hms.payload.dto.ApiResponseWrapper;
import com.example.hms.payload.dto.LabSpecimenRequestDTO;
import com.example.hms.payload.dto.LabSpecimenResponseDTO;
import com.example.hms.service.LabSpecimenService;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;

import lombok.RequiredArgsConstructor;

import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import com.example.hms.enums.AuditEventType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Locale;
import java.util.UUID;

@RestController
@RequestMapping
@Tag(name = "Lab Specimen Management", description = "Endpoints for managing lab specimens and chain of custody")
@RequiredArgsConstructor
public class LabSpecimenController {

    private final LabSpecimenService labSpecimenService;

    /**
     * Collect a new specimen for a lab order.
     * POST /lab-orders/{id}/specimens
     */
    @PostMapping("/lab-orders/{id}/specimens")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'LAB_TECHNICIAN','LAB_SCIENTIST','LAB_MANAGER','LAB_DIRECTOR','QUALITY_MANAGER')")
    @Operation(summary = "Collect Specimen",
               description = "Creates a new specimen record for the given lab order, generating an accession number and barcode.")
    @ApiResponse(responseCode = "201", description = "Specimen created successfully")
    @ApiResponse(responseCode = "404", description = "Lab order not found")
    public ResponseEntity<ApiResponseWrapper<LabSpecimenResponseDTO>> collectSpecimen(
        @PathVariable UUID id,
        @jakarta.validation.Valid @RequestBody LabSpecimenRequestDTO requestDTO,
        @RequestHeader(name = "Accept-Language", required = false) Locale locale) {

        // Override labOrderId with path variable to avoid inconsistency
        requestDTO.setLabOrderId(id);
        LabSpecimenResponseDTO created = labSpecimenService.createSpecimen(requestDTO, locale);
        auditSpecimen(created, created != null && created.isRecollection()
            ? AuditEventType.LAB_SPECIMEN_RECOLLECTED : AuditEventType.LAB_SPECIMEN_COLLECTED);
        return ResponseEntity.status(201).body(ApiResponseWrapper.success(created));
    }

    /**
     * List all specimens for a lab order.
     * GET /lab-orders/{id}/specimens
     */
    // The rows are one patient's; the request names the parent record, so the patient is read from them.
    @com.example.hms.security.audit.PatientAccessAudited(fromAnswer = true)
    @GetMapping("/lab-orders/{id}/specimens")
    @PreAuthorize("hasAnyRole('LAB_TECHNICIAN', 'LAB_SCIENTIST', 'LAB_MANAGER', 'LAB_DIRECTOR', 'QUALITY_MANAGER', 'DOCTOR', 'NURSE', 'MIDWIFE', 'SUPER_ADMIN')")
    @Operation(summary = "List Specimens for Lab Order",
               description = "Returns all specimen records linked to the given lab order.")
    @ApiResponse(responseCode = "200", description = "Specimens retrieved successfully")
    @ApiResponse(responseCode = "404", description = "Lab order not found")
    public ResponseEntity<ApiResponseWrapper<List<LabSpecimenResponseDTO>>> getSpecimensByLabOrder(
        @PathVariable UUID id,
        @RequestHeader(name = "Accept-Language", required = false) Locale locale) {

        List<LabSpecimenResponseDTO> specimens = labSpecimenService.getSpecimensByLabOrder(id, locale);
        return ResponseEntity.ok(ApiResponseWrapper.success(specimens));
    }

    /**
     * Get a single specimen by ID.
     * GET /lab-specimens/{id}
     */
    @GetMapping("/lab-specimens/{id}")
    @PreAuthorize("hasAnyRole('LAB_TECHNICIAN', 'LAB_SCIENTIST', 'LAB_MANAGER', 'LAB_DIRECTOR', 'QUALITY_MANAGER', 'DOCTOR', 'NURSE', 'MIDWIFE', 'SUPER_ADMIN')")
    @Operation(summary = "Get Specimen by ID",
               description = "Fetches a single lab specimen by its UUID.")
    @ApiResponse(responseCode = "200", description = "Specimen retrieved successfully")
    @ApiResponse(responseCode = "404", description = "Specimen not found")
    public ResponseEntity<ApiResponseWrapper<LabSpecimenResponseDTO>> getSpecimenById(
        @PathVariable UUID id,
        @RequestHeader(name = "Accept-Language", required = false) Locale locale) {

        LabSpecimenResponseDTO specimen = labSpecimenService.getSpecimenById(id, locale);
        return ResponseEntity.ok(ApiResponseWrapper.success(specimen));
    }

    /**
     * Mark a specimen as received at the laboratory.
     * POST /lab-specimens/{id}/receive
     */
    @PostMapping("/lab-specimens/{id}/receive")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'LAB_TECHNICIAN','LAB_SCIENTIST','LAB_MANAGER','LAB_DIRECTOR','QUALITY_MANAGER')")
    @Operation(summary = "Receive Specimen at Lab",
               description = "Records the specimen as received at the laboratory, updating status to RECEIVED and capturing receiving user and timestamp.")
    @ApiResponse(responseCode = "200", description = "Specimen received successfully")
    @ApiResponse(responseCode = "400", description = "Invalid specimen state for receipt")
    @ApiResponse(responseCode = "404", description = "Specimen not found")
    public ResponseEntity<ApiResponseWrapper<LabSpecimenResponseDTO>> receiveSpecimen(
        @PathVariable UUID id,
        @RequestHeader(name = "Accept-Language", required = false) Locale locale) {

        LabSpecimenResponseDTO received = labSpecimenService.receiveSpecimen(id, locale);
        auditSpecimen(received, AuditEventType.LAB_SPECIMEN_RECEIVED);
        return ResponseEntity.ok(ApiResponseWrapper.success(received));
    }

    /**
     * QA D962: reject a specimen (haemolysed, wrong tube, insufficient volume)
     * with a mandatory reason. The order goes back to awaiting collection and
     * the ordering clinician is told.
     * POST /lab-specimens/{id}/reject
     */
    @PostMapping("/lab-specimens/{id}/reject")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'LAB_TECHNICIAN','LAB_SCIENTIST','LAB_MANAGER','LAB_DIRECTOR','QUALITY_MANAGER')")
    @Operation(summary = "Reject Specimen",
               description = "Marks the specimen REJECTED with a required reason, sends the order back to awaiting "
                   + "collection and notifies the ordering clinician.")
    @ApiResponse(responseCode = "200", description = "Specimen rejected")
    @ApiResponse(responseCode = "400", description = "Reason missing, or the specimen cannot be rejected in its state")
    @ApiResponse(responseCode = "404", description = "Specimen not found")
    public ResponseEntity<ApiResponseWrapper<LabSpecimenResponseDTO>> rejectSpecimen(
        @PathVariable UUID id,
        @jakarta.validation.Valid @RequestBody RejectSpecimenRequestDTO request,
        @RequestHeader(name = "Accept-Language", required = false) Locale locale) {

        LabSpecimenResponseDTO rejected = labSpecimenService.rejectSpecimen(id, request.getReason(), locale);
        auditSpecimen(rejected, AuditEventType.LAB_SPECIMEN_REJECTED);
        return ResponseEntity.ok(ApiResponseWrapper.success(rejected));
    }

    /**
     * QA D962: the body of a rejection. QA D1333 (round 29): the reason is
     * required at the edge, by field, so an empty body is refused with
     * {@code fieldErrors.reason} before any lookup (the service keeps its check).
     */
    static class RejectSpecimenRequestDTO {
        @jakarta.validation.constraints.NotBlank(message = "{lab.specimen.rejectReasonRequired}")
        private String reason;

        public String getReason() { return reason; }
        public void setReason(String reason) { this.reason = reason; }
    }

    /** QA D429: the lab audit row names the event, the specimen and its patient. Ids only. */
    private static void auditSpecimen(LabSpecimenResponseDTO specimen, AuditEventType type) {
        if (specimen != null) {
            String reason = reasonOf(specimen, type);
            com.example.hms.security.audit.WriteAuditDetail.describe(type, specimen.getId(), specimen.getPatientId(),
                reason != null ? java.util.Map.of("reason", reason) : null);
        }
    }

    /** The reason the write was given: of a rejection, or of a sample collected before its order was entered. */
    private static String reasonOf(LabSpecimenResponseDTO specimen, AuditEventType type) {
        if (specimen.getRejectionReason() != null) {
            return specimen.getRejectionReason();
        }
        boolean collection = type == AuditEventType.LAB_SPECIMEN_COLLECTED || type == AuditEventType.LAB_SPECIMEN_RECOLLECTED;
        return collection ? specimen.getCollectedBeforeOrderReason() : null;
    }
}

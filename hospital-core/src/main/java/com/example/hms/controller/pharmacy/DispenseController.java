package com.example.hms.controller.pharmacy;

import com.example.hms.enums.QueueClaimFilter;
import com.example.hms.payload.dto.ApiResponseWrapper;
import com.example.hms.payload.dto.pharmacy.CancelReadyRequestDTO;
import com.example.hms.payload.dto.pharmacy.DispensePatientStripDTO;
import com.example.hms.payload.dto.pharmacy.DispenseRequestDTO;
import com.example.hms.payload.dto.pharmacy.DispenseResponseDTO;
import com.example.hms.payload.dto.pharmacy.DispenseSettingsDTO;
import com.example.hms.payload.dto.pharmacy.HandOverRequestDTO;
import com.example.hms.payload.dto.pharmacy.WorkQueueClaimDTO;
import com.example.hms.payload.dto.pharmacy.WorkQueuePrescriptionDTO;
import com.example.hms.service.pharmacy.DispensePatientStripService;
import com.example.hms.service.pharmacy.DispenseService;
import com.example.hms.service.pharmacy.PrescriptionQueueClaimService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/pharmacy/dispense")
@Tag(name = "Pharmacy Dispensing", description = "Prescription dispensing workflow")
@RequiredArgsConstructor
public class DispenseController {

    private final DispenseService dispenseService;
    private final PrescriptionQueueClaimService queueClaimService;
    private final DispensePatientStripService patientStripService;

    @GetMapping("/work-queue")
    @PreAuthorize("hasAnyRole('PHARMACIST', 'PHARMACY_VERIFIER', 'HOSPITAL_ADMIN', 'SUPER_ADMIN')")
    @Operation(summary = "Pharmacist work queue",
            description = "Paginated list of prescriptions ready for dispensing at the current hospital. "
                    + "claim=MINE lists the caller's active claims, claim=UNCLAIMED the rows nobody holds "
                    + "and no fill is prepared for (G13); ignored when claims are off.")
    @ApiResponse(responseCode = "200", description = "Work queue retrieved")
    @ApiResponse(responseCode = "400", description = "Unknown claim filter")
    public ResponseEntity<ApiResponseWrapper<Page<WorkQueuePrescriptionDTO>>> getWorkQueue(
            @PageableDefault(size = 20, sort = "createdAt") Pageable pageable,
            @RequestParam(name = "claim", defaultValue = "ALL") QueueClaimFilter claim) {
        return ResponseEntity.ok(ApiResponseWrapper.success(dispenseService.getWorkQueue(pageable, claim)));
    }

    /**
     * QA D2319: the queue's search box. The typed term is a patient's name or record number, so it travels in
     * the body, never in the URL (proxy and access logs, browser history, front-end tracing); the claim filter
     * and the paging stay in the query. The rows are those of the caller's active hospital only.
     */
    @com.example.hms.security.ReadsOnly("the dispensing queue's search box, under POST so the typed term stays"
        + " out of the URL")
    @PostMapping("/work-queue/term-search")
    @PreAuthorize("hasAnyRole('PHARMACIST', 'PHARMACY_VERIFIER', 'HOSPITAL_ADMIN', 'SUPER_ADMIN')")
    @Operation(summary = "Search the pharmacist work queue",
            description = "One page of the work queue narrowed to a patient's name, their record number at the "
                    + "current hospital, or a medication, accents ignored; the term is in the body. claim as on "
                    + "the queue.")
    @ApiResponse(responseCode = "200", description = "Matching work-queue rows")
    @ApiResponse(responseCode = "400", description = "Blank term or unknown claim filter")
    public ResponseEntity<ApiResponseWrapper<Page<WorkQueuePrescriptionDTO>>> searchWorkQueue(
            @jakarta.validation.Valid @RequestBody com.example.hms.payload.dto.identifiersearch.SearchTermRequestDTO body,
            @PageableDefault(size = 20, sort = "createdAt") Pageable pageable,
            @RequestParam(name = "claim", defaultValue = "ALL") QueueClaimFilter claim) {
        return ResponseEntity.ok(ApiResponseWrapper.success(
                dispenseService.searchWorkQueue(body.term(), pageable, claim)));
    }

    @GetMapping("/work-queue/{prescriptionId}/review")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).dispensesWithOwnRole(authentication, 'PHARMACIST','PHARMACY_VERIFIER')")
    public ResponseEntity<ApiResponseWrapper<DispenseService.Review>> reviewForDispense(@PathVariable UUID prescriptionId) {
        return ResponseEntity.ok(ApiResponseWrapper.success(dispenseService.reviewForDispense(prescriptionId)));
    }

    @PostMapping("/work-queue/{prescriptionId}/claim")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).dispensesWithOwnRole(authentication, 'PHARMACIST','PHARMACY_VERIFIER')")
    @Operation(summary = "Claim a work-queue prescription",
            description = "Say that the caller is preparing this order (G13). Advisory: nothing else is "
                    + "refused because of it. Claiming one's own active claim renews it.")
    @ApiResponse(responseCode = "200", description = "Claimed, or renewed (renewed=true)")
    @ApiResponse(responseCode = "404", description = "Prescription outside scope, or claims are off")
    @ApiResponse(responseCode = "409", description = "Held by another pharmacist, not on the queue, a fill is prepared, or a concurrent change")
    public ResponseEntity<ApiResponseWrapper<WorkQueueClaimDTO>> claimQueueRow(@PathVariable UUID prescriptionId) {
        return ResponseEntity.ok(ApiResponseWrapper.success(queueClaimService.claim(prescriptionId)));
    }

    @PostMapping("/work-queue/{prescriptionId}/claim/take-over")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).dispensesWithOwnRole(authentication, 'PHARMACIST','PHARMACY_VERIFIER')")
    @Operation(summary = "Take a work-queue claim over",
            description = "Take a colleague's claim over, audited with the previous holder (G13)")
    @ApiResponse(responseCode = "200", description = "Taken over (or claimed, when nobody held it)")
    @ApiResponse(responseCode = "404", description = "Prescription outside scope, or claims are off")
    @ApiResponse(responseCode = "409", description = "Not on the queue, a fill is prepared, or a concurrent change")
    public ResponseEntity<ApiResponseWrapper<WorkQueueClaimDTO>> takeOverQueueRow(@PathVariable UUID prescriptionId) {
        return ResponseEntity.ok(ApiResponseWrapper.success(queueClaimService.takeOver(prescriptionId)));
    }

    @PostMapping("/work-queue/{prescriptionId}/claim/release")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).dispensesWithOwnRole(authentication, 'PHARMACIST','PHARMACY_VERIFIER')")
    @Operation(summary = "Release a work-queue claim",
            description = "Release one's own claim (G13). Nothing to release answers the same.")
    @ApiResponse(responseCode = "200", description = "Released, or nothing to release")
    @ApiResponse(responseCode = "404", description = "Prescription outside scope, or claims are off")
    @ApiResponse(responseCode = "409", description = "Another pharmacist holds the claim, or a concurrent change")
    public ResponseEntity<ApiResponseWrapper<Void>> releaseQueueRow(@PathVariable UUID prescriptionId) {
        queueClaimService.release(prescriptionId);
        return ResponseEntity.ok(ApiResponseWrapper.success(null));
    }

    @PostMapping
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).dispensesWithOwnRole(authentication, 'PHARMACIST','PHARMACY_VERIFIER')")
    @Operation(summary = "Dispense medication",
            description = "Create a dispense record, decrement stock, and update prescription status")
    @ApiResponse(responseCode = "201", description = "Medication dispensed")
    @ApiResponse(responseCode = "400", description = "Invalid request or insufficient stock")
    @ApiResponse(responseCode = "404", description = "Prescription, patient, or pharmacy not found")
    @com.example.hms.security.tenant.RequestBodyScopeExempt(fields = "patientId",
        reason = "the patient is the one on the in-scope parent row the body also names (the prescription); the service refuses any other")
    public ResponseEntity<ApiResponseWrapper<DispenseResponseDTO>> dispense(
            @Valid @RequestBody DispenseRequestDTO dto) {
        DispenseResponseDTO created = dispenseService.createDispense(dto);
        return ResponseEntity.status(201).body(ApiResponseWrapper.success(created));
    }

    @GetMapping("/settings")
    @PreAuthorize("hasAnyRole('PHARMACIST', 'PHARMACY_VERIFIER', 'HOSPITAL_ADMIN', 'SUPER_ADMIN')")
    @Operation(summary = "Dispensing settings",
            description = "Server-side switches the dispensing screen needs: whether a fill can be marked ready "
                    + "for collection, and whether work-queue claims are on and how long one lasts")
    @ApiResponse(responseCode = "200", description = "Settings returned")
    public ResponseEntity<ApiResponseWrapper<DispenseSettingsDTO>> getSettings() {
        return ResponseEntity.ok(ApiResponseWrapper.success(
                DispenseSettingsDTO.builder()
                        .readyForCollectionEnabled(dispenseService.isReadyForCollectionEnabled())
                        .queueClaimEnabled(queueClaimService.isEnabled())
                        .queueClaimTtlMinutes(queueClaimService.ttl().toMinutes())
                        .build()));
    }

    @PostMapping("/ready")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).dispensesWithOwnRole(authentication, 'PHARMACIST','PHARMACY_VERIFIER')")
    @Operation(summary = "Mark ready for collection",
            description = "Prepare a fill (stock set aside, status PENDING) and text the patient that it is ready")
    @ApiResponse(responseCode = "201", description = "Fill prepared")
    @ApiResponse(responseCode = "400", description = "Not dispensable, CDS, verification, or a status in the body")
    @ApiResponse(responseCode = "404", description = "Prescription or pharmacy outside scope, or the feature is off")
    @ApiResponse(responseCode = "409", description = "A preparation is already open, or a concurrent change")
    @com.example.hms.security.tenant.RequestBodyScopeExempt(fields = "patientId",
        reason = "the patient is the one on the in-scope parent row the body also names (the prescription); the service refuses any other")
    public ResponseEntity<ApiResponseWrapper<DispenseResponseDTO>> markReady(
            @Valid @RequestBody DispenseRequestDTO dto) {
        DispenseResponseDTO prepared = dispenseService.markReadyForCollection(dto);
        return ResponseEntity.status(201).body(ApiResponseWrapper.success(prepared));
    }

    @PostMapping("/{id}/hand-over")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).dispensesWithOwnRole(authentication, 'PHARMACIST','PHARMACY_VERIFIER')")
    @Operation(summary = "Hand over a prepared fill",
            description = "Complete a fill prepared for collection: the patient has it")
    @ApiResponse(responseCode = "200", description = "Handed over (a repeat answers the same)")
    @ApiResponse(responseCode = "400", description = "Expired lot, wrong patient, or controlled substance")
    @ApiResponse(responseCode = "404", description = "Dispense record not found")
    @ApiResponse(responseCode = "409", description = "Not waiting for collection, order no longer dispensable, or a concurrent change")
    public ResponseEntity<ApiResponseWrapper<DispenseResponseDTO>> handOver(
            @PathVariable UUID id, @Valid @RequestBody(required = false) HandOverRequestDTO request) {
        return ResponseEntity.ok(ApiResponseWrapper.success(dispenseService.handOver(id, request)));
    }

    @PostMapping("/{id}/cancel-ready")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).dispensesWithOwnRole(authentication, 'PHARMACIST','PHARMACY_VERIFIER')")
    @Operation(summary = "Cancel a preparation",
            description = "Cancel a fill prepared for collection; the stock is returned and the patient told")
    @ApiResponse(responseCode = "200", description = "Preparation cancelled")
    @ApiResponse(responseCode = "400", description = "Reason missing or not a pharmacist's choice")
    @ApiResponse(responseCode = "404", description = "Dispense record not found")
    @ApiResponse(responseCode = "409", description = "Not waiting for collection, or a concurrent change")
    public ResponseEntity<ApiResponseWrapper<DispenseResponseDTO>> cancelReady(
            @PathVariable UUID id, @Valid @RequestBody CancelReadyRequestDTO request) {
        return ResponseEntity.ok(ApiResponseWrapper.success(dispenseService.cancelReady(id, request)));
    }

    @GetMapping("/{id}/payment-status")
    @PreAuthorize("hasAnyRole('PHARMACIST', 'PHARMACY_VERIFIER', 'BILLING_SPECIALIST', 'HOSPITAL_ADMIN')")
    @Operation(summary = "Payment status of a fill (QA D2675)",
            description = "Charge, paid, claimed, due and whether the fill is marked « à facturer »")
    @ApiResponse(responseCode = "200", description = "Payment status")
    public ResponseEntity<ApiResponseWrapper<com.example.hms.payload.dto.pharmacy.DispensePaymentStatusDTO>> paymentStatus(
            @PathVariable UUID id) {
        return ResponseEntity.ok(ApiResponseWrapper.success(dispenseService.getPaymentStatus(id)));
    }

    @GetMapping("/{id}")
    // QA D102 - billing specialists run the pharmacy checkout and so load the

    // dispense they take payment for; the service scopes it to the hospital.
    @PreAuthorize("hasAnyRole('PHARMACIST', 'PHARMACY_VERIFIER', 'BILLING_SPECIALIST', 'HOSPITAL_ADMIN', 'SUPER_ADMIN')")
    @Operation(summary = "Get dispense record", description = "Retrieve a dispense record by ID")
    @ApiResponse(responseCode = "200", description = "Dispense record found")
    @ApiResponse(responseCode = "404", description = "Dispense record not found")
    public ResponseEntity<ApiResponseWrapper<DispenseResponseDTO>> getDispense(@PathVariable UUID id) {
        return ResponseEntity.ok(ApiResponseWrapper.success(dispenseService.getDispense(id)));
    }

    /**
     * R116-RT1-M1: whoever fills an order sees the patient's age, sex, weight and allergies, by the gate of the
     * fill itself. The path names the patient as well as the order, so the read is audited as a patient read.
     */
    @GetMapping("/prescription/{prescriptionId}/patient/{patientId}/strip")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).dispensesWithOwnRole(authentication, 'PHARMACIST','PHARMACY_VERIFIER')")
    @Operation(summary = "Patient strip of the dispense form",
            description = "The patient's age, sex, latest weight and current allergies, for a prescription on the "
                    + "active hospital's work queue")
    @ApiResponse(responseCode = "200", description = "Strip retrieved")
    @ApiResponse(responseCode = "404", description = "Prescription outside scope, off the queue, or another patient's")
    public ResponseEntity<ApiResponseWrapper<DispensePatientStripDTO>> getPatientStrip(
            @PathVariable UUID prescriptionId, @PathVariable UUID patientId) {
        return ResponseEntity.ok(ApiResponseWrapper.success(
                patientStripService.stripFor(prescriptionId, patientId)));
    }

    @GetMapping("/prescription/{prescriptionId}/dispensable-lots")
    @PreAuthorize("hasAnyRole('PHARMACIST', 'PHARMACY_VERIFIER', 'HOSPITAL_ADMIN', 'SUPER_ADMIN')")
    @Operation(summary = "Lots that can fill this prescription",
            description = "QA D241: the pharmacy's lots of the prescribed drug only, with stock left")
    @ApiResponse(responseCode = "200", description = "Lots retrieved")
    public ResponseEntity<ApiResponseWrapper<java.util.List<com.example.hms.payload.dto.pharmacy.StockLotResponseDTO>>>
            listDispensableLots(@PathVariable UUID prescriptionId, @RequestParam UUID pharmacyId) {
        return ResponseEntity.ok(ApiResponseWrapper.success(
                dispenseService.listDispensableLots(prescriptionId, pharmacyId)));
    }

    // The rows are one patient's; the request names the parent record, so the patient is read from them.
    @com.example.hms.security.audit.PatientAccessAudited(fromAnswer = true)
    @GetMapping("/prescription/{prescriptionId}")
    @PreAuthorize("hasAnyRole('PHARMACIST', 'PHARMACY_VERIFIER', 'DOCTOR', 'HOSPITAL_ADMIN', 'SUPER_ADMIN')")
    @Operation(summary = "List dispenses by prescription",
            description = "Paginated list of dispenses for a prescription")
    @ApiResponse(responseCode = "200", description = "Dispenses retrieved")
    public ResponseEntity<ApiResponseWrapper<Page<DispenseResponseDTO>>> listByPrescription(
            @PathVariable UUID prescriptionId,
            @PageableDefault(size = 20) Pageable pageable) {
        return ResponseEntity.ok(ApiResponseWrapper.success(
                dispenseService.listByPrescription(prescriptionId, pageable)));
    }

    @GetMapping("/patient/{patientId}")
    @PreAuthorize("hasAnyRole('PHARMACIST', 'PHARMACY_VERIFIER', 'DOCTOR', 'NURSE', 'MIDWIFE', 'HOSPITAL_ADMIN', 'SUPER_ADMIN')")
    @Operation(summary = "List dispenses by patient",
            description = "Paginated list of dispenses for a patient")
    @ApiResponse(responseCode = "200", description = "Dispenses retrieved")
    public ResponseEntity<ApiResponseWrapper<Page<DispenseResponseDTO>>> listByPatient(
            @PathVariable UUID patientId,
            @PageableDefault(size = 20) Pageable pageable) {
        return ResponseEntity.ok(ApiResponseWrapper.success(
                dispenseService.listByPatient(patientId, pageable)));
    }

    @GetMapping("/pharmacy/{pharmacyId}")
    @PreAuthorize("hasAnyRole('PHARMACIST', 'PHARMACY_VERIFIER', 'STORE_MANAGER', 'BILLING_SPECIALIST', 'HOSPITAL_ADMIN', 'SUPER_ADMIN')")
    @Operation(summary = "List dispenses by pharmacy",
            description = "Paginated list of dispenses at a pharmacy")
    @ApiResponse(responseCode = "200", description = "Dispenses retrieved")
    public ResponseEntity<ApiResponseWrapper<Page<DispenseResponseDTO>>> listByPharmacy(
            @PathVariable UUID pharmacyId,
            @PageableDefault(size = 20) Pageable pageable) {
        return ResponseEntity.ok(ApiResponseWrapper.success(
                dispenseService.listByPharmacy(pharmacyId, pageable)));
    }

    @PostMapping("/{id}/cancel")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).dispensesWithOwnRole(authentication, 'PHARMACIST','PHARMACY_VERIFIER')")
    @Operation(summary = "Cancel dispense",
            description = "Cancel a dispense. Its units go to quarantine, never back on sale, unless a pharmacist "
                    + "signs off that an inpatient dose never left the establishment. QA D1069: a reason is required.")
    @ApiResponse(responseCode = "200", description = "Dispense cancelled and stock reversed")
    @ApiResponse(responseCode = "400", description = "Cannot cancel this dispense")
    @ApiResponse(responseCode = "404", description = "Dispense record not found")
    public ResponseEntity<ApiResponseWrapper<DispenseResponseDTO>> cancelDispense(
            @PathVariable UUID id,
            @jakarta.validation.Valid @RequestBody(required = false)
            com.example.hms.payload.dto.pharmacy.DispenseCancelRequestDTO request) {
        // QA D1069: an empty body is a cancel with no reason, which the service refuses in the reader's language.
        return ResponseEntity.ok(ApiResponseWrapper.success(
                dispenseService.cancelDispense(id, request != null ? request.getWitnessedBy() : null,
                        request != null ? request.getReason() : null,
                        request != null && Boolean.TRUE.equals(request.getClosedCircuit()))));
    }
}

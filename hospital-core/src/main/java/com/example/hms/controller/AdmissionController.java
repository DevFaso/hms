package com.example.hms.controller;

import com.example.hms.payload.dto.AdmissionDischargeRequestDTO;
import com.example.hms.payload.dto.AdmissionOrderExecutionRequestDTO;
import com.example.hms.payload.dto.AdmissionOrderSetRequestDTO;
import com.example.hms.payload.dto.AdmissionOrderSetResponseDTO;
import com.example.hms.payload.dto.AdmissionRequestDTO;
import com.example.hms.payload.dto.AdmissionResponseDTO;
import com.example.hms.payload.dto.AdmissionUpdateRequestDTO;
import com.example.hms.payload.dto.bed.BedAssignmentRequestDTO;
import com.example.hms.service.AdmissionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * REST Controller for admission management
 */
@RestController
@RequestMapping("/admissions")
@RequiredArgsConstructor
@Tag(name = "Admission Management", description = "Endpoints for managing patient admissions and order sets")
public class AdmissionController {

    private final AdmissionService admissionService;

    @PostMapping
    // Policy 2 (2026-11-09, provisional): a midwife may admit a woman in labour; policy rule 2
    // (2026-11-20, provisional): and the newborn of a delivery she attended. The service refuses
    // every other admission for her (AdmissionServiceImpl.requireMidwifeLabourAdmission,
    // requireMidwifeNewbornAdmission). A nurse admits nobody.
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'DOCTOR','MIDWIFE')")
    @Operation(summary = "Admit a patient", description = "Create a new hospital admission for a patient. "
        + "A physician admits any type; a midwife only a woman in labour (LABOR_DELIVERY) or the newborn "
        + "of a delivery she attended (NEWBORN).")
    public ResponseEntity<AdmissionResponseDTO> admitPatient(@Valid @RequestBody AdmissionRequestDTO request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(admissionService.admitPatient(request));
    }

    @GetMapping
    @PreAuthorize("hasAnyAuthority('ROLE_SUPER_ADMIN','ROLE_DOCTOR','ROLE_NURSE','ROLE_MIDWIFE')")
    @Operation(summary = "List admissions",
        description = "The acting hospital's admissions (every hospital's for a super-admin with none in scope), "
            + "optionally narrowed by status, admission-time window and patient")
    public ResponseEntity<List<AdmissionResponseDTO>> listAllAdmissions(
        @RequestParam(required = false) String status,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime startDate,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime endDate,
        // QA D800: honoured, never silently dropped.
        @RequestParam(required = false) UUID patientId
    ) {
        return ResponseEntity.ok(admissionService.getAllAdmissions(status, startDate, endDate, patientId));
    }

    @GetMapping("/{admissionId}")
    @PreAuthorize("hasAnyAuthority('ROLE_DOCTOR', 'ROLE_NURSE', 'ROLE_MIDWIFE', 'ROLE_SUPER_ADMIN')")
    @Operation(summary = "Get admission details", description = "Retrieve admission by ID")
    public ResponseEntity<AdmissionResponseDTO> getAdmission(@PathVariable UUID admissionId) {
        return ResponseEntity.ok(admissionService.getAdmission(admissionId));
    }

    @PutMapping("/{admissionId}")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'DOCTOR','NURSE')")
    @Operation(summary = "Update admission", description = "Update admission details (room, acuity, notes, etc.)")
    public ResponseEntity<AdmissionResponseDTO> updateAdmission(
        @PathVariable UUID admissionId,
        @Valid @RequestBody AdmissionUpdateRequestDTO request
    ) {
        return ResponseEntity.ok(admissionService.updateAdmission(admissionId, request));
    }

    @PostMapping("/{admissionId}/apply-order-sets")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'DOCTOR','NURSE')")
    @Operation(summary = "Apply order sets", description = "Apply admission order sets to an admission")
    public ResponseEntity<AdmissionResponseDTO> applyOrderSets(
        @PathVariable UUID admissionId,
        @Valid @RequestBody AdmissionOrderExecutionRequestDTO request
    ) {
        return ResponseEntity.ok(admissionService.applyOrderSets(admissionId, request));
    }

    @PostMapping("/{admissionId}/assign-bed")
    // Policy rule 2 (2026-11-20, provisional): a midwife assigns the beds and cots of maternity
    // wards (and a NICU cot for a newborn, with a physician's task); MidwifeNewbornCare refuses the rest.
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'DOCTOR','NURSE','MIDWIFE')")
    @Operation(summary = "Assign a bed", description = "Assign a structured bed to an admission; releases any previously held bed. "
        + "A midwife assigns maternity-ward beds and cots only.")
    public ResponseEntity<AdmissionResponseDTO> assignBed(
        @PathVariable UUID admissionId,
        @Valid @RequestBody BedAssignmentRequestDTO request
    ) {
        return ResponseEntity.ok(admissionService.assignBed(admissionId, request.getBedId()));
    }

    @DeleteMapping("/{admissionId}/bed")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'DOCTOR','NURSE','MIDWIFE')")
    @com.example.hms.security.audit.WriteAudited(skip = true,
        reason = "AdmissionServiceImpl.unassignBed audits the release with its reason (ADMISSION_BED_RELEASED, QA D1100)")
    @Operation(summary = "Unassign the bed",
        description = "Detach the admission's bed and make it available again. A reason is required (QA D1100).")
    public ResponseEntity<AdmissionResponseDTO> unassignBed(
        @PathVariable UUID admissionId,
        @RequestBody(required = false) com.example.hms.payload.dto.BedReleaseRequestDTO request
    ) {
        String reason = request != null ? request.reason() : null;
        return ResponseEntity.ok(admissionService.unassignBed(admissionId, reason));
    }

    @GetMapping("/{admissionId}/open-alerts")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'DOCTOR')")
    @Operation(summary = "Open urgent alerts before a discharge",
        description = "The urgent alerts of the stay's patient nobody has acknowledged; the discharge asks to confirm them.")
    public ResponseEntity<java.util.List<com.example.hms.payload.dto.discharge.DischargeOpenAlertDTO>> getOpenAlerts(
        @PathVariable UUID admissionId
    ) {
        return ResponseEntity.ok(admissionService.getOpenAlerts(admissionId));
    }

    @PostMapping("/{admissionId}/discharge")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'DOCTOR')")
    @Operation(summary = "Discharge patient", description = "Discharge a patient from hospital")
    public ResponseEntity<AdmissionResponseDTO> dischargePatient(
        @PathVariable UUID admissionId,
        @Valid @RequestBody AdmissionDischargeRequestDTO request
    ) {
        return ResponseEntity.ok(admissionService.dischargePatient(admissionId, request));
    }

    @DeleteMapping("/{admissionId}")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'DOCTOR')")
    @Operation(summary = "Cancel admission",
        description = "Cancel a pending or active admission. A reason is required and kept on the admission (QA D1381).")
    public ResponseEntity<Void> cancelAdmission(
        @PathVariable UUID admissionId,
        @RequestBody(required = false) com.example.hms.payload.dto.AdmissionCancelRequestDTO request
    ) {
        admissionService.cancelAdmission(admissionId, request != null ? request.reason() : null);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/patient/{patientId}")
    @PreAuthorize("hasAnyAuthority('ROLE_DOCTOR', 'ROLE_NURSE', 'ROLE_MIDWIFE', 'ROLE_SUPER_ADMIN')")
    @Operation(summary = "Get admissions by patient", description = "Retrieve all admissions for a patient")
    public ResponseEntity<List<AdmissionResponseDTO>> getAdmissionsByPatient(@PathVariable UUID patientId) {
        return ResponseEntity.ok(admissionService.getAdmissionsByPatient(patientId));
    }

    @GetMapping("/left-in-labour")
    @PreAuthorize("hasAnyAuthority('ROLE_DOCTOR', 'ROLE_NURSE', 'ROLE_MIDWIFE', 'ROLE_SUPER_ADMIN')")
    @Operation(summary = "Open stays whose patient left in labour for another hospital",
        description = "The acting hospital's open stays still to be closed after a labour transfer or an arrival elsewhere.")
    public ResponseEntity<List<com.example.hms.payload.dto.StayLeftInLabourDTO>> getOpenStaysLeftInLabour(
        @RequestParam(required = false) UUID patientId
    ) {
        return ResponseEntity.ok(admissionService.getOpenStaysLeftInLabour(patientId));
    }

    @GetMapping("/patient/{patientId}/current")
    @PreAuthorize("hasAnyAuthority('ROLE_DOCTOR', 'ROLE_NURSE', 'ROLE_MIDWIFE', 'ROLE_SUPER_ADMIN')")
    @Operation(summary = "Get current admission for patient", description = "Retrieve active admission for a patient if any")
    public ResponseEntity<AdmissionResponseDTO> getCurrentAdmissionForPatient(@PathVariable UUID patientId) {
        AdmissionResponseDTO admission = admissionService.getCurrentAdmissionForPatient(patientId);
        if (admission == null) {
            // QA D1082 class: no open stay is an answer (204), not a missing resource.
            return ResponseEntity.noContent().build();
        }
        return ResponseEntity.ok(admission);
    }

    @GetMapping("/hospital/{hospitalId}")
    @PreAuthorize("hasAnyAuthority('ROLE_SUPER_ADMIN', 'ROLE_DOCTOR', 'ROLE_NURSE')")
    @Operation(summary = "Get admissions by hospital", description = "Retrieve admissions for a hospital with optional filters")
    public ResponseEntity<List<AdmissionResponseDTO>> getAdmissionsByHospital(
        @PathVariable UUID hospitalId,
        @RequestParam(required = false) String status,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime startDate,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime endDate
    ) {
        return ResponseEntity.ok(admissionService.getAdmissionsByHospital(hospitalId, status, startDate, endDate));
    }

    // Order Set Management Endpoints

    @PostMapping("/order-sets")
    @PreAuthorize("hasAnyAuthority('ROLE_DOCTOR', 'ROLE_HOSPITAL_ADMIN')")
    @Operation(summary = "Create order set template", description = "Create a new admission order set template")
    public ResponseEntity<AdmissionOrderSetResponseDTO> createOrderSet(@Valid @RequestBody AdmissionOrderSetRequestDTO request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(admissionService.createOrderSet(request));
    }

    @GetMapping("/order-sets/{orderSetId}")
    @PreAuthorize("hasAnyAuthority('ROLE_DOCTOR', 'ROLE_NURSE', 'ROLE_HOSPITAL_ADMIN')")
    @Operation(summary = "Get order set", description = "Retrieve order set template by ID")
    public ResponseEntity<AdmissionOrderSetResponseDTO> getOrderSet(@PathVariable UUID orderSetId) {
        return ResponseEntity.ok(admissionService.getOrderSet(orderSetId));
    }

    @GetMapping("/order-sets/hospital/{hospitalId}")
    @PreAuthorize("hasAnyAuthority('ROLE_DOCTOR', 'ROLE_NURSE', 'ROLE_HOSPITAL_ADMIN')")
    @Operation(summary = "Get order sets by hospital", description = "Retrieve order set templates for a hospital")
    public ResponseEntity<List<AdmissionOrderSetResponseDTO>> getOrderSetsByHospital(
        @PathVariable UUID hospitalId,
        @RequestParam(required = false) String admissionType
    ) {
        return ResponseEntity.ok(admissionService.getOrderSetsByHospital(hospitalId, admissionType));
    }

    @PostMapping("/order-sets/{orderSetId}/deactivate")
    @PreAuthorize("hasAnyAuthority('ROLE_DOCTOR', 'ROLE_HOSPITAL_ADMIN')")
    @Operation(summary = "Deactivate order set", description = "Deactivate an order set template")
    public ResponseEntity<Void> deactivateOrderSet(
        @PathVariable UUID orderSetId,
        @RequestParam String reason,
        @RequestParam(required = false) UUID deactivatedByStaffId
    ) {
        admissionService.deactivateOrderSet(orderSetId, reason, deactivatedByStaffId);
        return ResponseEntity.noContent().build();
    }
}

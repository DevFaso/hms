package com.example.hms.controller;

import com.example.hms.security.chart.RestrictedChartPolicy;
import com.example.hms.payload.dto.PatientPrimaryCareRequestDTO;
import com.example.hms.payload.dto.PatientPrimaryCareResponseDTO;
import com.example.hms.service.PatientPrimaryCareService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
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

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@RestController
@RequestMapping()
@RequiredArgsConstructor
@Tag(name = "Primary Care Provider (PCP)", description = "Manage patient primary care links")
// E9 #68: these guards carried bare 'HOSPITAL_ADMIN', 'RECEPTIONIST', 'DOCTOR'
// and 'NURSE' tokens inside hasAnyAuthority, which compares whole authority
// strings; every authority is ROLE_-prefixed, so those tokens never matched
// and only the ROLE_ ones ever admitted anyone. The dead tokens are gone and
// the effective lists are unchanged. Whether receptionists should assign a
// PCP and clinicians read one, as the original author evidently meant, is
// an open decision recorded on the tasklist, not a change made here.
@RestrictedChartPolicy(value = RestrictedChartPolicy.Mode.NONE,
    reason = "the assigned primary-care clinician: administrative")
public class PatientPrimaryCareController {

    private final PatientPrimaryCareService service;

    @Operation(summary = "Assign a PCP to a patient")
    @PostMapping("/patients/{patientId}/primary-care")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).actsWithOwnRole(authentication, 'HOSPITAL_ADMIN')")
    public ResponseEntity<PatientPrimaryCareResponseDTO> assign(
        @PathVariable UUID patientId,
        @Valid @RequestBody PatientPrimaryCareRequestDTO request) {
        return ResponseEntity.ok(service.assignPrimaryCare(patientId, request));
    }

    @Operation(summary = "Get current PCP for a patient")
    @GetMapping("/patients/{patientId}/primary-care/current")
    @PreAuthorize("hasAnyAuthority('ROLE_HOSPITAL_ADMIN','ROLE_SUPER_ADMIN')")
    public ResponseEntity<Optional<PatientPrimaryCareResponseDTO>> getCurrent(@PathVariable UUID patientId) {
        return ResponseEntity.ok(service.getCurrentPrimaryCare(patientId));
    }

    @Operation(summary = "Get PCP history for a patient")
    @GetMapping("/patients/{patientId}/primary-care/history")
    @PreAuthorize("hasAnyAuthority('ROLE_HOSPITAL_ADMIN','ROLE_SUPER_ADMIN')")
    public ResponseEntity<List<PatientPrimaryCareResponseDTO>> history(@PathVariable UUID patientId) {
        return ResponseEntity.ok(service.getPrimaryCareHistory(patientId));
    }

    @Operation(summary = "Update a PCP link")
    @PutMapping("/primary-care/{pcpId}")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).actsWithOwnRole(authentication, 'HOSPITAL_ADMIN')")
    public ResponseEntity<PatientPrimaryCareResponseDTO> update(
        @PathVariable UUID pcpId,
        @Valid @RequestBody PatientPrimaryCareRequestDTO request) {
        return ResponseEntity.ok(service.updatePrimaryCare(pcpId, request));
    }

    @Operation(summary = "End a PCP link (set endDate, mark not current)")
    @PatchMapping("/primary-care/{pcpId}/end")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).actsWithOwnRole(authentication, 'HOSPITAL_ADMIN')")
    public ResponseEntity<PatientPrimaryCareResponseDTO> end(
        @PathVariable UUID pcpId,
        @RequestParam(required = false) LocalDate endDate) {
        return ResponseEntity.ok(service.endPrimaryCare(pcpId, endDate));
    }

    @Operation(summary = "Delete a PCP link")
    @DeleteMapping("/primary-care/{pcpId}")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).actsWithOwnRole(authentication, 'HOSPITAL_ADMIN')")
    public ResponseEntity<Void> delete(@PathVariable UUID pcpId) {
        service.deletePrimaryCare(pcpId);
        return ResponseEntity.noContent().build();
    }
}

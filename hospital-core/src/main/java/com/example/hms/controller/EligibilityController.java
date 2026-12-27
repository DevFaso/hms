package com.example.hms.controller;

import com.example.hms.security.chart.RestrictedChartPolicy;
import com.example.hms.security.audit.WriteAudited;
import com.example.hms.controller.support.ControllerAuthUtils;
import com.example.hms.enums.EligibilityCheckType;
import com.example.hms.enums.EligibilityScheme;
import com.example.hms.payload.dto.insurance.EligibilityAvailabilityDTO;
import com.example.hms.payload.dto.insurance.EligibilityCheckRequestDTO;
import com.example.hms.payload.dto.insurance.EligibilityResponseDTO;
import com.example.hms.service.EligibilityService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@WriteAudited(skip = true, reason = "service emits its own eligibility audit rows")
@RequestMapping("/eligibility")
@RequiredArgsConstructor
@Tag(name = "Eligibility & Prior-Auth",
     description = "Coverage and prior-authorization checks. No insurer is connected yet: new checks are "
                 + "refused unless a provider is registered, and stored results are not verified with the insurer.")
@RestrictedChartPolicy(value = RestrictedChartPolicy.Mode.NONE,
    reason = "insurance eligibility: administrative")
public class EligibilityController {

    private static final String CLINICAL_ROLES =
        "hasAnyAuthority('ROLE_SUPER_ADMIN','ROLE_HOSPITAL_ADMIN','ROLE_DOCTOR','ROLE_NURSE','ROLE_MIDWIFE','ROLE_RECEPTIONIST')";

    private final EligibilityService eligibilityService;
    private final ControllerAuthUtils authUtils;

    @GetMapping("/availability")
    @Operation(summary = "Whether an eligibility check can be run",
               description = "Clients offer the check only when available is true. simulated is true while no "
                           + "insurer is connected.")
    @PreAuthorize(CLINICAL_ROLES)
    public ResponseEntity<EligibilityAvailabilityDTO> availability() {
        return ResponseEntity.ok(eligibilityService.availability());
    }

    @PostMapping("/check")
    @Operation(summary = "Run a coverage / member-status check",
               description = "Synchronous round-trip to the EligibilityProvider registered for the requested "
                           + "scheme. Persists the result and returns it. Refused when no provider is registered.")
    @ApiResponse(responseCode = "201", description = "Eligibility check persisted")
    @ApiResponse(responseCode = "400", description = "Validation failure, or no insurer is connected for the scheme")
    @ApiResponse(responseCode = "404", description = "Patient, hospital or PatientInsurance not found")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).actsWithOwnRole(authentication, 'HOSPITAL_ADMIN','DOCTOR','NURSE','MIDWIFE','RECEPTIONIST')")
    public ResponseEntity<EligibilityResponseDTO> checkCoverage(
            @Valid @RequestBody EligibilityCheckRequestDTO request) {
        request.setCheckType(EligibilityCheckType.COVERAGE);
        EligibilityResponseDTO created = eligibilityService.submit(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @PostMapping("/prior-auth")
    @Operation(summary = "Submit a prior-authorisation request",
               description = "Identical wire format to /check but the EligibilityProvider treats the call as a "
                           + "prior-auth submission. serviceCode is required.")
    @ApiResponse(responseCode = "201", description = "Prior-auth check persisted")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).actsWithOwnRole(authentication, 'HOSPITAL_ADMIN','DOCTOR','NURSE','MIDWIFE','RECEPTIONIST')")
    public ResponseEntity<EligibilityResponseDTO> requestPriorAuth(
            @Valid @RequestBody EligibilityCheckRequestDTO request) {
        request.setCheckType(EligibilityCheckType.PRIOR_AUTH);
        EligibilityResponseDTO created = eligibilityService.submit(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @GetMapping("/{checkId}")
    @Operation(summary = "Fetch a persisted eligibility check by id")
    @PreAuthorize(CLINICAL_ROLES)
    public ResponseEntity<EligibilityResponseDTO> getById(@PathVariable UUID checkId) {
        return ResponseEntity.ok(eligibilityService.get(checkId));
    }

    @GetMapping("/patient/{patientId}")
    @Operation(summary = "Page through eligibility checks for a patient",
               description = "Returns most-recent first. Powers the patient-detail eligibility timeline. "
                           + "Scoped to the caller's active hospital (or the explicit hospitalId for "
                           + "SUPER_ADMIN) to prevent cross-tenant leakage of eligibility history.")
    @PreAuthorize(CLINICAL_ROLES)
    public ResponseEntity<Page<EligibilityResponseDTO>> listByPatient(
            @PathVariable UUID patientId,
            @RequestParam(required = false) UUID hospitalId,
            @PageableDefault(size = 20) Pageable pageable,
            Authentication auth) {
        UUID resolvedHospitalId = authUtils.resolveHospitalScope(auth, hospitalId, false);
        return ResponseEntity.ok(eligibilityService.listByPatient(patientId, resolvedHospitalId, pageable));
    }

    @GetMapping("/patient/{patientId}/latest")
    @Operation(summary = "Most-recent check for the (patient, scheme, type) tuple",
               description = "Returns 204 No Content when no prior check exists. Used by the encounter and "
                           + "checkout screens to show whether the patient already has a fresh eligibility "
                           + "answer before re-running the check. Scoped to the caller's active hospital "
                           + "(or the explicit hospitalId for SUPER_ADMIN).")
    @PreAuthorize(CLINICAL_ROLES)
    public ResponseEntity<EligibilityResponseDTO> latestForPatient(
            @PathVariable UUID patientId,
            @RequestParam EligibilityScheme scheme,
            @RequestParam(defaultValue = "COVERAGE") EligibilityCheckType type,
            @RequestParam(required = false) UUID hospitalId,
            Authentication auth) {
        UUID resolvedHospitalId = authUtils.resolveHospitalScope(auth, hospitalId, false);
        return eligibilityService.findLatestForPatient(patientId, resolvedHospitalId, scheme, type)
            .map(ResponseEntity::ok)
            .orElseGet(() -> ResponseEntity.noContent().build());
    }
}

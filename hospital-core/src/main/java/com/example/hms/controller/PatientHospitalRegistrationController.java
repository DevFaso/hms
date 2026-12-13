package com.example.hms.controller;

import com.example.hms.security.chart.RestrictedChartPolicy;
import com.example.hms.security.audit.WriteAudited;
import com.example.hms.payload.dto.MessageResponse;
import com.example.hms.payload.dto.PatientHospitalRegistrationRequestDTO;
import com.example.hms.payload.dto.PatientHospitalRegistrationResponseDTO;
import com.example.hms.payload.dto.PatientMultiHospitalSummaryDTO;
import com.example.hms.service.PatientHospitalRegistrationService;
import com.example.hms.security.context.HospitalContextHolder;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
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

import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

@RestController
@RequestMapping(value = "/registrations", produces = MediaType.APPLICATION_JSON_VALUE)
@RequiredArgsConstructor
@Tag(name = "Patient-Hospital Registration", description = "Manage patient-hospital assignments (staff only)")
@SecurityRequirement(name = "bearerAuth")
public class PatientHospitalRegistrationController {

    private final PatientHospitalRegistrationService registrationService;

    // ---------- Create (Reception / Admin) ----------
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    // NURSE/MIDWIFE may create patients (POST /patients auto-registers), so they can
    // also link an existing one; super-admin follows the house unscoped convention.
    // The service pins non-super-admin writes to the caller's active hospital.
    @WriteAudited(skip = true, reason = "service emits its own registration audit row on create")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).actsWithOwnRole(authentication, 'RECEPTIONIST','HOSPITAL_ADMIN','NURSE','MIDWIFE')")
    @Operation(
        summary = "Assign patient to a hospital (staff only)",
        description = "Receptionist/admin assigns an existing patient to their hospital. " +
            "If hospitalId is omitted, it is taken from the JWT."
    )
    @ApiResponse(responseCode = "201", description = "Patient assigned to hospital",
        content = @Content(mediaType = "application/json",
            schema = @Schema(implementation = PatientHospitalRegistrationResponseDTO.class)))
    @ApiResponse(responseCode = "404", description = "Patient or hospital not found",
        content = @Content(mediaType = "application/json",
            schema = @Schema(implementation = MessageResponse.class)))
    @com.example.hms.security.tenant.RequestBodyScopeExempt(fields = "patientId",
        reason = "linking a patient registered at another hospital of the organisation is what this does; the service bounds whom the desk may link")
    public ResponseEntity<PatientHospitalRegistrationResponseDTO> registerPatient(
        @Valid @RequestBody PatientHospitalRegistrationRequestDTO dto,
        Locale locale
    ) {
        // If the caller did not send hospitalId, pin it to the request context (reception flow)
        UUID contextHospitalId = activeHospitalFromContext();
        if (dto.getHospitalId() == null && contextHospitalId != null) {
            dto.setHospitalId(contextHospitalId);
        }

       
        PatientHospitalRegistrationResponseDTO created = registrationService.registerPatient(dto);
        return ResponseEntity.created(URI.create("/registrations/" + created.getId())).body(created);
    }

    // ---------- Read by ID ----------
    @GetMapping("/{id}")
    @PreAuthorize("hasAnyAuthority('ROLE_RECEPTIONIST','ROLE_HOSPITAL_ADMIN','ROLE_DOCTOR','ROLE_NURSE','ROLE_MIDWIFE', T(com.example.hms.config.SecurityConstants).ROLE_SUPER_ADMIN)")
    @Operation(summary = "Get a patient-hospital registration by ID")
    public ResponseEntity<PatientHospitalRegistrationResponseDTO> getById(@PathVariable UUID id) {
        return ResponseEntity.ok(registrationService.getById(id));
    }

    // ---------- List by patient ----------
    @GetMapping
    @PreAuthorize("hasAnyAuthority('ROLE_RECEPTIONIST','ROLE_HOSPITAL_ADMIN','ROLE_DOCTOR','ROLE_NURSE','ROLE_MIDWIFE', T(com.example.hms.config.SecurityConstants).ROLE_SUPER_ADMIN)")
    @Operation(
        summary = "Get hospital registrations for a patient (staff only)",
        description = "Retrieve all hospitals where a patient is registered. " +
            "If page/size are provided, the service may paginate; otherwise returns a simple list."
    )
    @ApiResponse(responseCode = "200", description = "List of patient-hospital registrations",
        content = @Content(mediaType = "application/json",
            schema = @Schema(implementation = PatientHospitalRegistrationResponseDTO.class)))
    @RestrictedChartPolicy(value = RestrictedChartPolicy.Mode.MASK,
        reason = "registration at the desk: identity and dates")
    public ResponseEntity<List<PatientHospitalRegistrationResponseDTO>> getRegistrations(
        @RequestParam(required = false) UUID patientId,
        @RequestParam(required = false) UUID hospitalId,
        @RequestParam(defaultValue = "0") int page,
        @RequestParam(defaultValue = "10") int size,
        @RequestParam(required = false) Boolean active
    ) {
        if (patientId != null && hospitalId != null) {
            return ResponseEntity.ok(
                registrationService.getRegistrationsByPatientAndHospital(patientId, hospitalId, active));
        }
        if (patientId != null) {
            return ResponseEntity.ok(registrationService.getRegistrationsByPatient(patientId, page, size, active));
        }
        UUID scopeHospitalId = hospitalId != null ? hospitalId : activeHospitalFromContext();
        if (scopeHospitalId != null) {
            return ResponseEntity.ok(registrationService.getRegistrationsByHospital(scopeHospitalId, page, size, active));
        }
        return ResponseEntity.ok(List.of());
    }

    // ---------- Multi-hospital summary ----------
    @GetMapping("/multi-hospital")
    @PreAuthorize("hasAnyAuthority('ROLE_HOSPITAL_ADMIN','ROLE_DOCTOR','ROLE_NURSE','ROLE_MIDWIFE', T(com.example.hms.config.SecurityConstants).ROLE_SUPER_ADMIN)")
    @Operation(
        summary = "List patients registered across multiple hospitals",
        description = "Returns each patient who has an active registration in more than one hospital along with the associated facilities."
    )
    @ApiResponse(responseCode = "200", description = "Patients with registrations in multiple hospitals",
        content = @Content(mediaType = "application/json",
            schema = @Schema(implementation = PatientMultiHospitalSummaryDTO.class)))
    public ResponseEntity<List<PatientMultiHospitalSummaryDTO>> getPatientsRegisteredInMultipleHospitals() {
        List<PatientMultiHospitalSummaryDTO> summaries = registrationService.getPatientsRegisteredInMultipleHospitals();
        return ResponseEntity.ok(summaries);
    }


    // ---------- Update ----------
    @PutMapping(value = "/{id}", consumes = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).actsWithOwnRole(authentication, 'RECEPTIONIST','HOSPITAL_ADMIN')")
    @Operation(
        summary = "Update patient-hospital registration (staff only)",
        description = "Update registration details (e.g., active status, metadata)."
    )
    public ResponseEntity<PatientHospitalRegistrationResponseDTO> updateRegistration(
        @PathVariable UUID id,
        @Valid @RequestBody PatientHospitalRegistrationRequestDTO dto
    ) {
        // Optional cross-hospital guard as above (if you add hospitalId in the DTO for update)
        return ResponseEntity.ok(registrationService.updateRegistration(id, dto));
    }

    // ---------- Delete ----------
    @DeleteMapping("/{id}")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).actsWithOwnRole(authentication, 'RECEPTIONIST','HOSPITAL_ADMIN')")
    @Operation(
        summary = "Remove patient from a hospital (staff only)",
        description = "Deregisters a patient from a hospital (removes their assignment)."
    )
    @ApiResponse(responseCode = "204", description = "Patient deregistered from hospital")
    @ApiResponse(responseCode = "404", description = "Registration not found",
        content = @Content(mediaType = "application/json",
            schema = @Schema(implementation = MessageResponse.class)))
    public ResponseEntity<Void> deregisterPatient(@PathVariable UUID id) {
        registrationService.deregisterPatient(id);
        return ResponseEntity.noContent().build();
    }

    // ===== Helpers =====
    /**
     * The hospital the request is pinned to (live permitted set +
     * {@code X-Hospital-Id}); {@code null} for a super-admin in global view.
     * The previous helper read a {@code hospitalId} entry off
     * {@code auth.getDetails()}, which nothing ever populated (E9 #55).
     */
    private static UUID activeHospitalFromContext() {
        return HospitalContextHolder.getContextOrEmpty().pinnedHospitalId();
    }

}

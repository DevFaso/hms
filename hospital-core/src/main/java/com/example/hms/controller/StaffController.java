package com.example.hms.controller;

import com.example.hms.payload.dto.identifiersearch.EmailQueryDTO;
import com.example.hms.payload.dto.identifiersearch.PhoneQueryDTO;
import com.example.hms.payload.dto.LabStaffRoleUpdateRequest;
import com.example.hms.payload.dto.StaffResponseDTO;
import com.example.hms.payload.dto.StaffRequestDTO;
import com.example.hms.service.StaffService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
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

import jakarta.validation.Valid;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

@RestController
@RequestMapping("/staff")
@Tag(name = "Staff Management", description = "Endpoints for managing hospital staff members.")
@RequiredArgsConstructor
public class StaffController {

    /** The roles that read the full staff rows (contact and licence included). */
    static final String FULL_READERS = "'ROLE_SUPER_ADMIN','ROLE_HOSPITAL_ADMIN','ROLE_RECEPTIONIST','ROLE_DOCTOR',"
        + "'ROLE_NURSE','ROLE_MIDWIFE','ROLE_LAB_DIRECTOR','ROLE_LAB_MANAGER','ROLE_LAB_SCIENTIST','ROLE_LAB_TECHNICIAN',"
        + "'ROLE_QUALITY_MANAGER'";
    /**
     * QA D5003/D5004 (r82): the booking desk (ROLE_STAFF) picks the clinician of an appointment and the
     * physiotherapist is the author of his own treatment plan; both read the directory fields only.
     */
    static final String DIRECTORY_READERS = "hasAnyAuthority(" + FULL_READERS + ",'ROLE_STAFF','ROLE_PHYSIOTHERAPIST')";
    private static final java.util.Set<String> FULL_READER_ROLES = java.util.Set.of(
        FULL_READERS.replace("'", "").split(","));

    private final StaffService staffService;

    @Operation(summary = "List all staff")
    @GetMapping
    @PreAuthorize(DIRECTORY_READERS)
    public ResponseEntity<List<StaffResponseDTO>> getAllStaff(
        @RequestHeader(name = "Accept-Language", required = false) String lang,
        org.springframework.security.core.Authentication auth) {
        Locale locale = parseLocale(lang);
        List<StaffResponseDTO> rows = staffService.getAllStaff(locale);
        if (!readsFullRows(auth)) {
            return ResponseEntity.ok(rows.stream().map(StaffController::directoryRow).toList());
        }
        // QA R107-07: the administrators' list says which row actions the server takes.
        return ResponseEntity.ok(managesStaff(auth) ? staffService.withAvailableActions(rows) : rows);
    }

    @Operation(summary = "Create staff profile")
    @PostMapping
    @PreAuthorize("hasAnyAuthority('ROLE_SUPER_ADMIN','ROLE_HOSPITAL_ADMIN')")
    public ResponseEntity<StaffResponseDTO> create(
        // QA D1349 (round 30): the three required values are named at the edge.
        @org.springframework.validation.annotation.Validated(com.example.hms.validation.OnCreate.class)
        @RequestBody StaffRequestDTO request,
        @RequestHeader(name = "Accept-Language", required = false) String lang
    ) {
        Locale locale = parseLocale(lang);
        return ResponseEntity.ok(staffService.createStaff(request, locale));
    }

    @Operation(summary = "Update staff profile")
    @PutMapping("/{id}")
    @PreAuthorize("hasAnyAuthority('ROLE_SUPER_ADMIN','ROLE_HOSPITAL_ADMIN')")
    public ResponseEntity<StaffResponseDTO> update(
        @PathVariable UUID id,
        @RequestBody StaffRequestDTO request,
        @RequestHeader(name = "Accept-Language", required = false) String lang
    ) {
        Locale locale = parseLocale(lang);
        return ResponseEntity.ok(staffService.updateStaff(id, request, locale));
    }

    @Operation(summary = "Accounts a staff record at this hospital may be linked to (name and username only)")
    @GetMapping("/eligible-users")
    @PreAuthorize("hasAnyAuthority('ROLE_SUPER_ADMIN','ROLE_HOSPITAL_ADMIN')")
    public ResponseEntity<java.util.List<com.example.hms.payload.dto.staff.StaffEligibleUserDTO>> eligibleUsers(
        @org.springframework.web.bind.annotation.RequestParam UUID hospitalId,
        @RequestHeader(name = "Accept-Language", required = false) String lang
    ) {
        return ResponseEntity.ok(staffService.staffEligibleUsers(hospitalId, parseLocale(lang)));
    }

    @Operation(summary = "What deactivating this staff member does: future visits, active templates, free slots")
    @GetMapping("/{id}/deactivation-impact")
    @PreAuthorize("hasAnyAuthority('ROLE_SUPER_ADMIN','ROLE_HOSPITAL_ADMIN')")
    public ResponseEntity<com.example.hms.payload.dto.staff.StaffDeactivationImpactDTO> deactivationImpact(
        @PathVariable UUID id,
        @RequestHeader(name = "Accept-Language", required = false) String lang
    ) {
        return ResponseEntity.ok(staffService.deactivationImpact(id, parseLocale(lang)));
    }

    @Operation(summary = "Soft delete staff profile")
    @DeleteMapping("/{id}")
    @PreAuthorize("hasAnyAuthority('ROLE_SUPER_ADMIN','ROLE_HOSPITAL_ADMIN')")
    public ResponseEntity<Void> delete(
        @PathVariable UUID id,
        @RequestHeader(name = "Accept-Language", required = false) String lang
    ) {
        Locale locale = parseLocale(lang);
        staffService.deleteStaff(id, locale);
        return ResponseEntity.noContent().build();
    }

    // 2.1 Search: by user email
    @Operation(summary = "Find staff by user email")
    // The address travels in the body, never in the URL.
    @com.example.hms.security.ReadsOnly("a staff lookup, under POST so the e-mail stays out of the URL")
    @PostMapping("/search/by-email")
    @PreAuthorize("hasAnyAuthority('ROLE_SUPER_ADMIN','ROLE_HOSPITAL_ADMIN')")
    public ResponseEntity<List<StaffResponseDTO>> getByUserEmail(
        @Valid @RequestBody EmailQueryDTO body,
        @RequestHeader(name = "Accept-Language", required = false) String lang) {
        Locale locale = parseLocale(lang);
        return ResponseEntity.ok(staffService.getStaffByUserEmail(body.email(), locale));
    }

    // 2.2 Search: by user phone
    @Operation(summary = "Find staff by user phone number")
    // The number travels in the body, never in the URL.
    @com.example.hms.security.ReadsOnly("a staff lookup, under POST so the phone number stays out of the URL")
    @PostMapping("/search/by-phone")
    @PreAuthorize("hasAnyAuthority('ROLE_SUPER_ADMIN','ROLE_HOSPITAL_ADMIN')")
    public ResponseEntity<List<StaffResponseDTO>> getByUserPhone(
        @Valid @RequestBody PhoneQueryDTO body,
        @RequestHeader(name = "Accept-Language", required = false) String lang) {
        Locale locale = parseLocale(lang);
        return ResponseEntity.ok(staffService.getStaffByUserPhoneNumber(body.phone(), locale));
    }

    // 2.3 Get any license for a given user (first/any)
    @Operation(summary = "Get any license number by userId")
    @GetMapping("/users/{userId}/license")
    @PreAuthorize("hasAnyAuthority('ROLE_SUPER_ADMIN','ROLE_HOSPITAL_ADMIN')")
    public ResponseEntity<Optional<String>> getAnyLicense(
        @PathVariable UUID userId) {
        return ResponseEntity.ok(staffService.getAnyLicenseByUserId(userId));
    }

    // 2.4 Get staff by id but only if active
    @Operation(summary = "Get staff by id (active only)")
    @GetMapping("/{id}/active")
    // Same read roles as the GET /staff matcher: the staff-detail page calls
    // this after a list every read role can fetch, so the admin-only
    // annotation made every detail click a dead 403 for receptionists and
    // lab leadership (2026-08-23 role audit, B3).
    @PreAuthorize("hasAnyAuthority('ROLE_SUPER_ADMIN','ROLE_HOSPITAL_ADMIN','ROLE_RECEPTIONIST','ROLE_DOCTOR','ROLE_NURSE','ROLE_MIDWIFE','ROLE_LAB_DIRECTOR','ROLE_LAB_MANAGER','ROLE_LAB_SCIENTIST','ROLE_LAB_TECHNICIAN','ROLE_QUALITY_MANAGER')")
    public ResponseEntity<Optional<StaffResponseDTO>> getActiveById(
        @PathVariable UUID id,
        @RequestHeader(name = "Accept-Language", required = false) String lang) {
        Locale locale = parseLocale(lang);
        return ResponseEntity.ok(staffService.getStaffByIdAndActiveTrue(id, locale));
    }

    // 2.5 Existence checks
    @Operation(summary = "Check existence by staffId + hospitalId + active=true")
    @GetMapping("/{id}/exists-in-hospital")
    @PreAuthorize("hasAnyAuthority('ROLE_SUPER_ADMIN','ROLE_HOSPITAL_ADMIN')")
    public ResponseEntity<Boolean> existsInHospitalActive(
        @PathVariable UUID id,
        @RequestParam UUID hospitalId) {
        return ResponseEntity.ok(staffService.existsByIdAndHospitalIdAndActiveTrue(id, hospitalId));
    }

    @Operation(summary = "Check if license number exists for a given user")
    @GetMapping("/license/exists")
    @PreAuthorize("hasAnyAuthority('ROLE_SUPER_ADMIN','ROLE_HOSPITAL_ADMIN')")
    public ResponseEntity<Boolean> existsLicenseForUser(
        @RequestParam String licenseNumber,
        @RequestParam UUID userId) {
        return ResponseEntity.ok(staffService.existsByLicenseNumberAndUserId(licenseNumber, userId));
    }

    // 2.6 Hospital scoped queries (paged)
    @Operation(summary = "Paged staff by hospital")
    @GetMapping("/hospital/{hospitalId}")
    @PreAuthorize("hasAnyAuthority('ROLE_SUPER_ADMIN','ROLE_HOSPITAL_ADMIN','ROLE_LAB_DIRECTOR','ROLE_LAB_MANAGER')")
    public ResponseEntity<Page<StaffResponseDTO>> pageByHospital(
        @PathVariable UUID hospitalId,
        @ParameterObject Pageable pageable) {
        return ResponseEntity.ok(staffService.getStaffByHospitalId(hospitalId, pageable));
    }

    @Operation(summary = "Paged staff by hospital (active only)")
    @GetMapping("/hospital/{hospitalId}/active")
    @PreAuthorize(DIRECTORY_READERS)
    public ResponseEntity<Page<StaffResponseDTO>> pageByHospitalActive(
        @PathVariable UUID hospitalId,
        @ParameterObject Pageable pageable,
        org.springframework.security.core.Authentication auth) {
        Page<StaffResponseDTO> rows = staffService.getStaffByHospitalIdAndActiveTrue(hospitalId, pageable);
        return ResponseEntity.ok(readsFullRows(auth) ? rows : rows.map(StaffController::directoryRow));
    }

    /** The authorities of {@code DELETE /staff/{id}}: whoever may act on a row of the staff list. */
    static boolean managesStaff(org.springframework.security.core.Authentication auth) {
        return auth != null && auth.getAuthorities().stream()
            .map(org.springframework.security.core.GrantedAuthority::getAuthority)
            .anyMatch(a -> "ROLE_SUPER_ADMIN".equals(a) || "ROLE_HOSPITAL_ADMIN".equals(a));
    }

    /** Whether the caller holds a role that reads the full staff row (authorities as expanded at sign-in). */
    static boolean readsFullRows(org.springframework.security.core.Authentication auth) {
        return auth != null && auth.getAuthorities().stream()
            .map(org.springframework.security.core.GrantedAuthority::getAuthority)
            .anyMatch(FULL_READER_ROLES::contains);
    }

    /**
     * The directory fields of a staff row: who, where and in which role, for a picker. No e-mail, phone,
     * licence, employment or audit dates.
     */
    static StaffResponseDTO directoryRow(StaffResponseDTO row) {
        return StaffResponseDTO.builder()
            .id(row.getId())
            .userId(row.getUserId())
            .name(row.getName())
            .hospitalId(row.getHospitalId())
            .hospitalName(row.getHospitalName())
            .departmentId(row.getDepartmentId())
            .departmentName(row.getDepartmentName())
            .assignmentId(row.getAssignmentId())
            .roleCode(row.getRoleCode())
            .roleName(row.getRoleName())
            .jobTitle(row.getJobTitle())
            .specialization(row.getSpecialization())
            .active(row.isActive())
            .build();
    }

    // 2.7 First staff record for user (oldest)
    @Operation(summary = "First staff by user (oldest by creation date)")
    @GetMapping("/users/{userId}/first")
    @PreAuthorize("hasAnyAuthority('ROLE_SUPER_ADMIN','ROLE_HOSPITAL_ADMIN')")
    public ResponseEntity<Optional<StaffResponseDTO>> getFirstForUser(
        @PathVariable UUID userId,
        @RequestHeader(name = "Accept-Language", required = false) String lang) {
        Locale locale = parseLocale(lang);
        return ResponseEntity.ok(staffService.getFirstStaffByUserIdOrderByCreatedAtAsc(userId, locale));
    }

    // ── MVP 3: Lab Staff Management ─────────────────────────────

    @Operation(summary = "Paged lab staff by hospital (active only, lab roles)")
    @GetMapping("/hospital/{hospitalId}/lab")
    @PreAuthorize("hasAnyAuthority('ROLE_SUPER_ADMIN','ROLE_HOSPITAL_ADMIN','ROLE_LAB_DIRECTOR','ROLE_LAB_MANAGER')")
    public ResponseEntity<Page<StaffResponseDTO>> labStaffByHospital(
        @PathVariable UUID hospitalId,
        @ParameterObject Pageable pageable) {
        return ResponseEntity.ok(staffService.getLabStaffByHospitalId(hospitalId, pageable));
    }

    @Operation(summary = "Update a lab staff member's role")
    @PutMapping("/{id}/lab-role")
    @PreAuthorize("hasAnyAuthority('ROLE_SUPER_ADMIN','ROLE_HOSPITAL_ADMIN','ROLE_LAB_DIRECTOR')")
    public ResponseEntity<StaffResponseDTO> updateLabRole(
        @PathVariable UUID id,
        @Valid @RequestBody LabStaffRoleUpdateRequest request,
        @RequestHeader(name = "Accept-Language", required = false) String lang) {
        Locale locale = parseLocale(lang);
        return ResponseEntity.ok(staffService.updateStaffLabRole(id, request.getRoleCode(), locale));
    }

    private Locale parseLocale(String header) {
        if (header == null || header.isBlank()) return Locale.getDefault();
        // Example header: en-US,en;q=0.9 -> take first token before comma
        String first = header.split(",")[0].trim();
        // Replace underscore with dash and validate basic pattern
        first = first.replace('_','-');
        if (!first.matches("[A-Za-z]{2,8}(-[A-Za-z0-9]{2,8}){0,3}")) {
            return Locale.getDefault();
        }
        try {
            Locale.Builder builder = new Locale.Builder();
            builder.setLanguage(first.split("-")[0]);
            String[] parts = first.split("-");
            if (parts.length >= 2) builder.setRegion(parts[1]);
            if (parts.length >= 3) builder.setVariant(parts[2]);
            return builder.build();
        } catch (RuntimeException e) {
            return Locale.getDefault();
        }
    }
}

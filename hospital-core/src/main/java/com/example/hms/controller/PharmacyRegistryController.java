package com.example.hms.controller;

import com.example.hms.security.audit.WriteAudited;
import com.example.hms.controller.support.ControllerAuthUtils;
import com.example.hms.exception.BusinessException;
import com.example.hms.payload.dto.pharmacy.PharmacyRequestDTO;
import com.example.hms.payload.dto.pharmacy.PharmacyResponseDTO;
import com.example.hms.service.PharmacyService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/pharmacy-registry")
@RequiredArgsConstructor
@Tag(name = "Pharmacy Registry", description = "Manage registered pharmacies")
@SecurityRequirement(name = "bearerAuth")
public class PharmacyRegistryController {

    private final PharmacyService pharmacyService;
    private final ControllerAuthUtils authUtils;

    @PostMapping
    // P-01: pharmacy registration is a governance act — restrict to admin roles only.
    @PreAuthorize("hasAnyAuthority('ROLE_HOSPITAL_ADMIN','ROLE_SUPER_ADMIN')")
    @Operation(summary = "Register a new pharmacy")
    public ResponseEntity<PharmacyResponseDTO> create(@Valid @RequestBody PharmacyRequestDTO dto,
                                                      Authentication auth) {
        // Validation chain (covered by tests):
        //   - Malformed JSON / unknown enum / unparseable UUID
        //     → HttpMessageNotReadableException → global handler 400.
        //   - Missing or null hospitalId on a parseable payload
        //     → @NotNull on PharmacyRequestDTO → MethodArgumentNotValidException 400.
        // No further defensive null-check is necessary here.
        // r66 D2901 (class): a hospital named in the BODY is not narrowed by the interceptor; refuse one the
        // caller may not act at before the service attaches a pharmacy to it.
        resolveRegistryScope(auth, dto.getHospitalId());
        return ResponseEntity.status(HttpStatus.CREATED).body(pharmacyService.create(dto));
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAnyAuthority('ROLE_PHARMACIST','ROLE_STORE_MANAGER','ROLE_HOSPITAL_ADMIN','ROLE_DOCTOR','ROLE_NURSE','ROLE_MIDWIFE')")
    @Operation(summary = "Get a pharmacy by ID")
    public ResponseEntity<PharmacyResponseDTO> getById(
            @PathVariable UUID id,
            @RequestParam(required = false) UUID hospitalId,
            Authentication auth) {
        // r66 D2901 (class): the hospital is the caller's acting scope, as on list and search.
        return ResponseEntity.ok(pharmacyService.getById(id, resolveRegistryScope(auth, hospitalId)));
    }

    @GetMapping
    // QA D965: the inventory pages (inventory clerk) and the dispensing page
    // (pharmacy verifier) load their pharmacy picker from here; both 403'd.
    @PreAuthorize("hasAnyAuthority('ROLE_PHARMACIST','ROLE_STORE_MANAGER','ROLE_HOSPITAL_ADMIN','ROLE_DOCTOR','ROLE_NURSE','ROLE_MIDWIFE','ROLE_BILLING_SPECIALIST','ROLE_INVENTORY_CLERK','ROLE_PHARMACY_VERIFIER','ROLE_SUPER_ADMIN')")
    @Operation(summary = "List active pharmacies",
        description = "Returns active pharmacies for the resolved hospital scope. "
            + "Super-admins in global view (no JWT scope, no hospitalId param) "
            + "see every active pharmacy across tenants.")
    public ResponseEntity<Page<PharmacyResponseDTO>> list(
            @RequestParam(required = false) UUID hospitalId,
            @RequestParam(required = false, defaultValue = "false") boolean storesOnly,
            Pageable pageable,
            Authentication auth) {
        UUID scope = resolveRegistryScope(auth, hospitalId);
        // QA D4182 (r81): a store picker asks for the hospital's own stores; the registry page lists them all.
        return ResponseEntity.ok(storesOnly
                ? pharmacyService.listStores(scope, pageable)
                : pharmacyService.listByHospital(scope, pageable));
    }

    /**
     * The hospital a registry read is scoped to. Same super-admin global-view
     * pattern as InBasketController (PR #292): resolveHospitalScope returns
     * null for a verified super-admin without an explicit hospitalId, and the
     * repository's optional filter then returns every active pharmacy across
     * tenants. Non-super-admin clinicians without a scope still 400 - a
     * missing hospital scope on a clinical token is a misconfiguration, not a
     * feature. One rule for list and search (review of #975: the search took a
     * caller-supplied hospitalId as given).
     */
    private UUID resolveRegistryScope(Authentication auth, UUID requestedHospitalId) {
        UUID resolved = authUtils.resolveHospitalScope(auth, requestedHospitalId, false);
        if (resolved == null && !authUtils.hasAuthority(auth, "ROLE_SUPER_ADMIN")) {
            throw new BusinessException("pharmacy.hospitalContext.required");
        }
        return resolved;
    }

    /** A pricing assignment only needs the stores that hold stock at the acting hospital. */
    @GetMapping("/pricing-stores")
    @PreAuthorize("hasAuthority('ROLE_ACCOUNTANT')")
    public ResponseEntity<Page<PharmacyResponseDTO>> pricingStores(Pageable pageable, Authentication auth) {
        return ResponseEntity.ok(pharmacyService.listStores(resolveRegistryScope(auth, null), pageable));
    }

    @GetMapping("/search")
    // QA D965: the registry page's search box, offered to the super-admin the list admits.
    @PreAuthorize("hasAnyAuthority('ROLE_PHARMACIST','ROLE_STORE_MANAGER','ROLE_HOSPITAL_ADMIN','ROLE_DOCTOR','ROLE_NURSE','ROLE_MIDWIFE','ROLE_SUPER_ADMIN')")
    @Operation(summary = "Search pharmacies by name or city")
    public ResponseEntity<Page<PharmacyResponseDTO>> search(
            @RequestParam(required = false) UUID hospitalId,
            @RequestParam String q,
            Pageable pageable,
            Authentication auth) {
        return ResponseEntity.ok(pharmacyService.search(resolveRegistryScope(auth, hospitalId), q, pageable));
    }

    @PutMapping("/{id}")
    // P-01: pharmacy edits are governance acts — restrict to admin roles only.
    @PreAuthorize("hasAnyAuthority('ROLE_HOSPITAL_ADMIN','ROLE_SUPER_ADMIN')")
    @Operation(summary = "Update a pharmacy")
    public ResponseEntity<PharmacyResponseDTO> update(
            @PathVariable UUID id,
            @Valid @RequestBody PharmacyRequestDTO dto,
            Authentication auth) {
        // r66 D2901 (class): the service looks the pharmacy up at the body's hospital, so that hospital must
        // be one the caller may act at.
        resolveRegistryScope(auth, dto.getHospitalId());
        return ResponseEntity.ok(pharmacyService.update(id, dto));
    }

    @DeleteMapping("/{id}")
    // P-01: pharmacy deactivation is a governance act — restrict to admin roles only.
    @WriteAudited(skip = true, reason = "service emits PHARMACY_DEACTIVATED")
    @PreAuthorize("hasAnyAuthority('ROLE_HOSPITAL_ADMIN','ROLE_SUPER_ADMIN')")
    @Operation(summary = "Deactivate a pharmacy")
    public ResponseEntity<Void> deactivate(
            @PathVariable UUID id,
            @RequestParam(required = false) UUID hospitalId,
            Authentication auth) {
        // r66 D2901 (class): the portal sends no hospitalId, so every deactivation answered 400. The
        // hospital is the caller's acting scope; null only for a verified super-admin in global view.
        pharmacyService.deactivate(id, resolveRegistryScope(auth, hospitalId));
        return ResponseEntity.noContent().build();
    }
}

package com.example.hms.controller;

import com.example.hms.payload.dto.clinical.labor.NewbornContactRequestDTO;
import com.example.hms.payload.dto.clinical.labor.PendingNewbornRegistrationDTO;
import com.example.hms.payload.dto.clinical.labor.RegisteredNewbornDTO;
import com.example.hms.security.audit.WriteAudited;
import com.example.hms.security.tenant.ActingScopeResolver;
import com.example.hms.service.maternity.NewbornRegistrationService;
import com.example.hms.utility.RoleValidator;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/** The births of the desk's hospital whose babies wait to be registered as patients, and their registration. */
@RestController
@RequestMapping("/reception/newborn-registrations")
@RequiredArgsConstructor
@Tag(name = "Newborn registration", description = "Babies born here that reception registers as patients")
public class NewbornRegistrationController {

    private final NewbornRegistrationService newbornRegistrationService;
    private final RoleValidator roleValidator;

    @GetMapping
    @PreAuthorize("hasAnyAuthority('ROLE_SUPER_ADMIN','ROLE_HOSPITAL_ADMIN','ROLE_RECEPTIONIST')")
    @Operation(summary = "Births at the acting hospital whose babies are not registered as patients yet")
    public ResponseEntity<List<PendingNewbornRegistrationDTO>> pending() {
        return ResponseEntity.ok(newbornRegistrationService.pendingAt(ActingScopeResolver.pinnedHospitalIdOrNull()));
    }

    @WriteAudited(skip = true, reason = "service emits PATIENT_CREATE for each baby registered")
    @PostMapping("/{deliveryRecordId}")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).actsWithOwnRole(authentication, 'HOSPITAL_ADMIN','RECEPTIONIST')")
    @Operation(summary = "Register the babies of a recorded delivery, with the contact the family gives",
        description = "Registers every live-born baby of the delivery that has no patient record yet, at the "
            + "delivering hospital, and links it to the delivery. Sent again, it answers with the babies registered.")
    public ResponseEntity<List<RegisteredNewbornDTO>> register(
            @PathVariable UUID deliveryRecordId,
            @Valid @RequestBody NewbornContactRequestDTO contact) {
        return ResponseEntity.ok(newbornRegistrationService.registerAtTheDesk(deliveryRecordId,
            ActingScopeResolver.pinnedHospitalIdOrNull(), contact, roleValidator.getCurrentUserId()));
    }
}

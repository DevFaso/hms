package com.example.hms.controller;

import com.example.hms.security.audit.WriteAudited;
import com.example.hms.service.PatientNationalHealthCodeService;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * The reads of a patient's national health code: whether another record already holds a code (before it
 * is saved), the patients who hold exactly the code typed, and the whole code of one record. The code
 * travels in the body, never in a URL. The ordinary patient search finds by the code too.
 */
@RestController
@RequestMapping("/patients/national-health-code")
@RequiredArgsConstructor
@WriteAudited(skip = true, reason = "Read-only identity lookup; full disclosure is audited transactionally by the service")
public class PatientNationalHealthCodeController {
    private static final String EDITORS = "hasAnyAuthority('ROLE_RECEPTIONIST','ROLE_NURSE','ROLE_MIDWIFE',"
        + "'ROLE_DOCTOR','ROLE_HOSPITAL_ADMIN','ROLE_SUPER_ADMIN')";
    /** The roles of the patient search ({@code PatientNationalUniqueIdController}'s searchers). */
    private static final String SEARCHERS = "hasAnyAuthority('ROLE_RECEPTIONIST','ROLE_HOSPITAL_ADMIN','ROLE_DOCTOR',"
        + "'ROLE_NURSE','ROLE_MIDWIFE','ROLE_LAB_SCIENTIST','ROLE_PHARMACIST','ROLE_RADIOLOGIST',"
        + "'ROLE_PHYSIOTHERAPIST','ROLE_SUPER_ADMIN','ROLE_BILLING_SPECIALIST','ROLE_ACCOUNTANT')";
    private final PatientNationalHealthCodeService service;

    /** No generated toString: request bodies must never print identity data. */
    @Getter @Setter
    @com.example.hms.validation.RejectsUnknownFields(com.example.hms.validation.RejectsUnknownFields.Kind.SEARCH)
    public static class Lookup {
        @com.fasterxml.jackson.annotation.JsonProperty(access = com.fasterxml.jackson.annotation.JsonProperty.Access.WRITE_ONLY)
        private String nationalHealthCode;
        private UUID excludePatientId;
    }

    @Getter @RequiredArgsConstructor
    public static class FullValue {
        private final String nationalHealthCode;
    }

    @PostMapping("/check") @PreAuthorize(EDITORS)
    @com.example.hms.security.ReadsOnly("Exact identity duplicate check without modifying patient data")
    public PatientNationalHealthCodeService.DuplicateWarning check(@RequestBody Lookup request) {
        return service.check(request.getNationalHealthCode(), request.getExcludePatientId());
    }

    @PostMapping("/search") @PreAuthorize(SEARCHERS)
    @com.example.hms.security.ReadsOnly("Exact scoped patient search without modifying patient data")
    public java.util.List<com.example.hms.payload.dto.PatientResponseDTO> search(@RequestBody Lookup request) {
        return service.search(request.getNationalHealthCode());
    }

    @PostMapping("/{patientId}/reveal") @PreAuthorize(EDITORS)
    @com.example.hms.security.ReadsOnly("Identity disclosure with a required access audit only")
    public FullValue reveal(@PathVariable UUID patientId) {
        return new FullValue(service.reveal(patientId));
    }
}

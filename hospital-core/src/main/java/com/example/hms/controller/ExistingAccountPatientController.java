package com.example.hms.controller;

import com.example.hms.controller.support.ControllerAuthUtils;
import com.example.hms.payload.dto.ExistingAccountChallengeRequestDTO;
import com.example.hms.payload.dto.ExistingAccountChallengeResponseDTO;
import com.example.hms.payload.dto.ExistingAccountPatientRequestDTO;
import com.example.hms.payload.dto.PatientResponseDTO;
import com.example.hms.security.audit.WriteAudited;
import com.example.hms.service.ExistingAccountPatientRegistrationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * QA D4806 (r82): register a patient at the desk's hospital on the person's existing account, one that holds staff
 * roles at another hospital. Two steps around the existing code confirmation: a code is sent to the account's phone,
 * the person reads it back ({@code POST /patients/phone-verification/confirm}), then the record is registered after
 * the identity document is checked in person.
 */
@Tag(name = "Patients", description = "Registration on an existing account (a staff member of another hospital)")
@RestController
@RequiredArgsConstructor
@RequestMapping("/patients/existing-account")
public class ExistingAccountPatientController {

    static final String DESK_ROLES =
        "T(com.example.hms.security.ClinicalActor).actsWithOwnRole(authentication, 'HOSPITAL_ADMIN','RECEPTIONIST')";

    private final ExistingAccountPatientRegistrationService registrationService;
    private final ControllerAuthUtils authUtils;

    @Operation(summary = "Send a confirmation code to the phone of the existing account the person names",
        description = "Only an account that holds staff roles at another hospital, has no patient record and has a "
            + "phone can be linked; every other answers with one refusal and no code is sent. The number is shown "
            + "masked; the code serves this step only, from this desk, for a few minutes.")
    @WriteAudited(skip = true, reason = "the verification service audits the dispatch; nothing else is written")
    @PostMapping("/code")
    @PreAuthorize(DESK_ROLES)
    public ResponseEntity<ExistingAccountChallengeResponseDTO> sendCode(
            @Valid @RequestBody ExistingAccountChallengeRequestDTO body, Authentication auth) {
        return ResponseEntity.ok(registrationService.sendCode(body.identifier(),
            authUtils.resolveUserId(auth).orElse(null)));
    }

    @Operation(summary = "Register the patient record on the confirmed existing account",
        description = "The code was read back and the identity document checked in person: the account gets a "
            + "PATIENT role at this hospital and the record is created on it. Audited.")
    @WriteAudited(skip = true, reason = "service emits EXISTING_ACCOUNT_LINKED_TO_PATIENT after commit, ids only")
    @PostMapping
    @PreAuthorize(DESK_ROLES)
    public ResponseEntity<PatientResponseDTO> register(@Valid @RequestBody ExistingAccountPatientRequestDTO body,
                                                       Authentication auth) {
        return ResponseEntity.status(HttpStatus.CREATED).body(registrationService.register(body,
            authUtils.resolveUserId(auth).orElse(null), LocaleContextHolder.getLocale()));
    }
}

package com.example.hms.controller;

import com.example.hms.controller.support.ControllerAuthUtils;
import com.example.hms.payload.dto.AssignmentActivationCodeDTO;
import com.example.hms.payload.dto.NotificationDeliveryStatusDTO;
import com.example.hms.payload.dto.PatientPortalActivationStateDTO;
import com.example.hms.payload.dto.PortalActivationSmsStatusDTO;
import com.example.hms.security.audit.WriteAudited;
import com.example.hms.service.UserRoleHospitalAssignmentService;
import com.example.hms.utility.ActivationDeliveryTracker;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * QA r70 D3206: the desk that registered a patient finishes the patient's portal account when the activation SMS
 * went nowhere (always on dev, an SMS failure or a phone without credit in production). The receptionist is the
 * patient's registrar, yet could not see the code: {@code /assignments} is the administrators' surface.
 *
 * <p>Same pattern as the staff registrar's code (#1246, {@code POST /assignments/{id}/activation-code}): a POST, so
 * no cache or proxy keeps it, answered {@code no-store}; only while the invitation is pending and its code
 * unexpired; the reveal and the re-send are audited (DATA_ACCESS) and the code is never logged. Scope: the PATIENT
 * invitation at the hospital the request acts at, by a receptionist or hospital administrator OF that hospital
 * (checked in the service on the request's own roles).
 */
@Slf4j
@RestController
@RequestMapping("/patients/{patientId}/portal-activation")
@RequiredArgsConstructor
@Tag(name = "Patient portal activation", description = "The desk hands over or re-sends a patient's activation code")
public class PatientPortalActivationController {

    private static final String DESK = "hasAnyAuthority('ROLE_RECEPTIONIST','ROLE_HOSPITAL_ADMIN')";
    /** r96 (lane K-W12 carried to the desk): a desk write goes through a role the caller holds where the request acts. */
    private static final String DESK_WRITE =
        "T(com.example.hms.security.ClinicalActor).actsWithOwnRole(authentication, 'RECEPTIONIST','HOSPITAL_ADMIN')";

    private final UserRoleHospitalAssignmentService assignmentService;
    private final ControllerAuthUtils authUtils;

    @WriteAudited(skip = true, reason = "service emits DATA_ACCESS for the reveal, without the code")
    @Operation(summary = "Show the desk a patient's pending portal activation code",
        description = "For handing the code over in person. Only a pending, unexpired invitation at the acting "
            + "hospital; audited without the code.",
        security = @SecurityRequirement(name = "bearerAuth"))
    @PreAuthorize(DESK_WRITE)
    @PostMapping("/code")
    public ResponseEntity<AssignmentActivationCodeDTO> revealCode(@PathVariable UUID patientId, Authentication auth) {
        authUtils.requireAuth(auth);
        UUID hospitalId = authUtils.resolveHospitalScope(auth, null, true);
        // The code is never logged: only that it was asked for.
        log.info("🔑 Patient portal activation code asked for patient '{}'", patientId);
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(assignmentService.revealPatientActivationCode(patientId, hospitalId));
    }

    @Operation(summary = "What the desk may show and do with a patient's portal activation",
        description = "QA R108-01: whether the patient has a portal invitation at the acting hospital, the actions "
            + "the reveal and the re-send would take now (availableActions) and the latest activation SMS. A patient "
            + "registered here with no invitation answers invitation NONE; a patient not registered at the acting "
            + "hospital answers 404, as an unknown one does (and so do the reveal, the re-send and the SMS status).",
        security = @SecurityRequirement(name = "bearerAuth"))
    @PreAuthorize(DESK)
    @GetMapping
    public ResponseEntity<PatientPortalActivationStateDTO> state(@PathVariable UUID patientId, Authentication auth) {
        authUtils.requireAuth(auth);
        UUID hospitalId = authUtils.resolveHospitalScope(auth, null, true);
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(assignmentService.patientActivationState(patientId, hospitalId));
    }

    @Operation(summary = "What became of the patient's latest activation SMS",
        description = "QA D4712: the provider's delivery state for the invitation at the acting hospital, "
            + "with the number masked. 204 when no SMS was tracked.",
        security = @SecurityRequirement(name = "bearerAuth"))
    @PreAuthorize(DESK)
    @GetMapping("/sms-status")
    public ResponseEntity<PortalActivationSmsStatusDTO> smsStatus(@PathVariable UUID patientId, Authentication auth) {
        authUtils.requireAuth(auth);
        UUID hospitalId = authUtils.resolveHospitalScope(auth, null, true);
        return assignmentService.patientActivationSmsStatus(patientId, hospitalId)
            .map(status -> ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(status))
            .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @WriteAudited(skip = true, reason = "service emits DATA_ACCESS for the re-send")
    @Operation(summary = "Re-send a patient's portal activation (e-mail and SMS)",
        description = "An expired code is replaced first. Returns the per-channel delivery report.",
        security = @SecurityRequirement(name = "bearerAuth"))
    @PreAuthorize(DESK_WRITE)
    @PostMapping("/resend")
    public ResponseEntity<List<NotificationDeliveryStatusDTO>> resend(@PathVariable UUID patientId,
                                                                      Authentication auth) {
        authUtils.requireAuth(auth);
        UUID hospitalId = authUtils.resolveHospitalScope(auth, null, true);
        log.info("📧 Patient portal activation re-send asked for patient '{}'", patientId);
        ActivationDeliveryTracker.open();
        try {
            assignmentService.resendPatientActivation(patientId, hospitalId);
            return ResponseEntity.ok(ActivationDeliveryTracker.close());
        } finally {
            ActivationDeliveryTracker.close();
        }
    }
}

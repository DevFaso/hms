package com.example.hms.controller;

import com.example.hms.controller.support.ControllerAuthUtils;
import com.example.hms.payload.dto.recordaccess.GuardianAccessGrantRequestDTO;
import com.example.hms.payload.dto.recordaccess.GuardianAccessOverviewDTO;
import com.example.hms.payload.dto.recordaccess.GuardianAccessRefusalRequestDTO;
import com.example.hms.payload.dto.recordaccess.GuardianAccessRevokeRequestDTO;
import com.example.hms.payload.dto.recordaccess.GuardianHolderCodeRequestDTO;
import com.example.hms.payload.dto.recordaccess.GuardianHolderCodeResponseDTO;
import com.example.hms.payload.dto.recordaccess.GuardianSharingReopenRequestDTO;
import com.example.hms.security.audit.WriteAudited;
import com.example.hms.security.chart.RestrictedChartPolicy;
import com.example.hms.service.recordaccess.GuardianAccessService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * QA D4803 (r82), rule MINOR_PORTAL_RIGHTS 2026-11-28.2 (GuardianAccessService): the desk path for a minor's family access and
 * sharing, which the minors' refusal messages name. A hospital admin or the desk, at the hospital the minor is
 * registered at, after checking the parent or guardian in person: sends a code to the parent's own account and gives
 * access once it is read back, records a refusal, withdraws an access, re-opens sharing. Access management only, no chart content: the desk reads no clinical notes.
 *
 * <p>Every write is a POST, so no blanket {@code DELETE /patients/**} matcher narrows the desk out of a withdrawal.
 */
@Tag(name = "Record access", description = "A minor's family access and sharing, managed at the desk")
@RestController
@RequiredArgsConstructor
@RequestMapping("/patients/{patientId}/guardian-access")
@RestrictedChartPolicy(value = RestrictedChartPolicy.Mode.NONE,
    reason = "who may read a minor's record and the sharing state: no chart content")
public class GuardianAccessController {

    static final String DESK_ROLES = "hasAnyAuthority('ROLE_HOSPITAL_ADMIN','ROLE_RECEPTIONIST')";
    /** r96 (lane K-W12 carried to the desk): a desk write goes through a role the caller holds where the request acts. */
    static final String DESK_WRITE =
        "T(com.example.hms.security.ClinicalActor).actsWithOwnRole(authentication, 'HOSPITAL_ADMIN','RECEPTIONIST')";
    private static final String HOSPITAL_ADMIN = "ROLE_HOSPITAL_ADMIN";

    private final GuardianAccessService guardianAccessService;
    private final ControllerAuthUtils authUtils;

    @Operation(summary = "A minor's family accesses and sharing state",
        description = "Who holds access to the record (verified parent or guardian or not), and whether "
            + "cross-hospital sharing is closed. No clinical content.")
    @GetMapping
    @PreAuthorize(DESK_ROLES)
    public ResponseEntity<GuardianAccessOverviewDTO> overview(@PathVariable UUID patientId) {
        return ResponseEntity.ok(guardianAccessService.overview(patientId));
    }

    @Operation(summary = "Send a code to the phone of the parent's or guardian's own account",
        description = "Before access is given: the code goes to the account's own phone, shown masked with the "
            + "relationship recorded. Every account that cannot receive access answers alike, and no code is sent.")
    @WriteAudited(skip = true, reason = "the verification service audits the dispatch; nothing else is written")
    @PostMapping("/holder-code")
    @PreAuthorize(DESK_WRITE)
    public ResponseEntity<GuardianHolderCodeResponseDTO> sendHolderCode(@PathVariable UUID patientId,
                                                                        @Valid @RequestBody GuardianHolderCodeRequestDTO body,
                                                                        Authentication auth) {
        return ResponseEntity.ok(guardianAccessService.sendHolderCode(patientId, body,
            authUtils.resolveUserId(auth).orElse(null), authUtils.hasAuthority(auth, HOSPITAL_ADMIN)));
    }

    @Operation(summary = "Give a parent or the legal guardian access to a minor's record",
        description = "After an in-person check and the code read back from the account's own phone: the "
            + "relationship, the document checked and who checked it are recorded, and the grant is a verified "
            + "parent's or guardian's. Restricted categories stay hidden from the parent; the access ends at 18.")
    @WriteAudited(skip = true, reason = "service emits GUARDIAN_ACCESS_GRANTED after commit, ids and codes only")
    @PostMapping("/grants")
    @PreAuthorize(DESK_WRITE)
    public ResponseEntity<GuardianAccessOverviewDTO> grant(@PathVariable UUID patientId,
                                                           @Valid @RequestBody GuardianAccessGrantRequestDTO body,
                                                           Authentication auth) {
        return ResponseEntity.ok(guardianAccessService.grant(patientId, body,
            authUtils.resolveUserId(auth).orElse(null), authUtils.hasAuthority(auth, HOSPITAL_ADMIN)));
    }

    @Operation(summary = "Record a refused request for access to a minor's record",
        description = "The in-person check failed: nothing is granted, the refusal is audited with a reason code.")
    @WriteAudited(skip = true, reason = "service emits GUARDIAN_ACCESS_REFUSED, ids and codes only")
    @PostMapping("/refusals")
    @PreAuthorize(DESK_WRITE)
    public ResponseEntity<Void> refuse(@PathVariable UUID patientId,
                                       @Valid @RequestBody GuardianAccessRefusalRequestDTO body,
                                       Authentication auth) {
        guardianAccessService.refuse(patientId, body, authUtils.resolveUserId(auth).orElse(null));
        return ResponseEntity.noContent().build();
    }

    @Operation(summary = "Withdraw a family access to a minor's record",
        description = "Any active family access of the minor, a verified parent's or guardian's included, with the "
            + "reason given.")
    @WriteAudited(skip = true, reason = "service emits GUARDIAN_ACCESS_REVOKED after commit, ids only")
    @PostMapping("/grants/{grantId}/revoke")
    @PreAuthorize(DESK_WRITE)
    public ResponseEntity<GuardianAccessOverviewDTO> revoke(@PathVariable UUID patientId,
                                                            @PathVariable UUID grantId,
                                                            @Valid @RequestBody GuardianAccessRevokeRequestDTO body,
                                                            Authentication auth) {
        return ResponseEntity.ok(guardianAccessService.revoke(patientId, grantId, body.reason(),
            authUtils.resolveUserId(auth).orElse(null), authUtils.hasAuthority(auth, HOSPITAL_ADMIN)));
    }

    @Operation(summary = "Switch a minor's cross-hospital sharing back on, a parent or guardian present",
        description = "The relationship and the document checked are recorded on the opt-out the re-opening ends. "
            + "From 15 the patient is present and agrees; an opt-out an administrator recorded is ended by an "
            + "administrator only.")
    @WriteAudited(skip = true, reason = "the opt-out service emits CONSENT_UPDATE after commit")
    @PostMapping("/sharing/reopen")
    @PreAuthorize(DESK_WRITE)
    public ResponseEntity<GuardianAccessOverviewDTO> reopenSharing(@PathVariable UUID patientId,
                                                                   @Valid @RequestBody GuardianSharingReopenRequestDTO body,
                                                                   Authentication auth) {
        return ResponseEntity.ok(guardianAccessService.reopenSharing(patientId, body,
            authUtils.resolveUserId(auth).orElse(null), authUtils.hasAuthority(auth, HOSPITAL_ADMIN),
            LocaleContextHolder.getLocale()));
    }
}

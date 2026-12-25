package com.example.hms.controller;

import com.example.hms.payload.dto.MessageResponse;
import com.example.hms.payload.dto.assignment.StaffInvitationReceivedDTO;
import com.example.hms.payload.dto.assignment.StaffInvitationRequestDTO;
import com.example.hms.payload.dto.assignment.StaffInvitationSentDTO;
import com.example.hms.security.audit.WriteAudited;
import com.example.hms.service.StaffInvitationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * V755 (owner decision 2026-12-22): a hospital admin invites a person who already holds a staff account at another
 * hospital; the person accepts or declines from their own account. See {@link StaffInvitationService} for the
 * guarantees (exact identifier, one answer whatever matched, consent, need to know).
 */
@Tag(name = "Staff invitations", description = "Invite an existing staff member of another hospital")
@RestController
@RequiredArgsConstructor
public class StaffInvitationController {

    /** The hospital admin of the acting hospital, through a role held there, never in a support session. */
    static final String INVITING_ADMIN =
        "T(com.example.hms.security.ClinicalActor).actsWithOwnRole(authentication, 'HOSPITAL_ADMIN')";

    private final StaffInvitationService invitationService;

    @Operation(summary = "Invite an existing staff member of another hospital to a role at the acting hospital",
        description = "The person is named by their exact e-mail address, phone number or username. The answer is "
            + "the same whether or not an account matched or could be invited; nothing is granted until the person "
            + "accepts. Limited per administrator.")
    @WriteAudited(skip = true, reason = "service emits STAFF_INVITATION_SENT for every request, ids only")
    @PostMapping("/staff-invitations")
    @PreAuthorize(INVITING_ADMIN)
    public ResponseEntity<MessageResponse> invite(@Valid @RequestBody StaffInvitationRequestDTO request) {
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(invitationService.invite(request));
    }

    @Operation(summary = "The invitations the acting hospital sent",
        description = "Role, department, dates and state; the person's name only once they accepted.")
    @GetMapping("/staff-invitations")
    @PreAuthorize(INVITING_ADMIN)
    public ResponseEntity<Page<StaffInvitationSentDTO>> listSent(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok(invitationService.listSent(
            PageRequest.of(Math.max(page, 0), Math.clamp(size, 1, 100))));
    }

    @Operation(summary = "Withdraw an invitation the acting hospital sent, before it is accepted",
        description = "Any administrator of the hospital. The answer says nothing about the invited account.")
    @WriteAudited(skip = true, reason = "service emits STAFF_INVITATION_WITHDRAWN")
    @PostMapping("/staff-invitations/{id}/withdraw")
    @PreAuthorize(INVITING_ADMIN)
    public ResponseEntity<StaffInvitationSentDTO> withdraw(@PathVariable UUID id) {
        return ResponseEntity.ok(invitationService.withdraw(id));
    }

    @Operation(summary = "The signed-in account's invitations waiting for an answer",
        description = "Each names the inviting hospital and the role only.")
    @GetMapping("/me/staff-invitations")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<List<StaffInvitationReceivedDTO>> listMine() {
        return ResponseEntity.ok(invitationService.listMine());
    }

    @Operation(summary = "Accept an invitation: the role at the inviting hospital is created, confirmed",
        description = "Only the invited person, signed in to their own account; never a support session.")
    @WriteAudited(skip = true, reason = "service emits STAFF_INVITATION_ACCEPTED and ASSIGNMENT_CONFIRMED")
    @PostMapping("/me/staff-invitations/{id}/accept")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<StaffInvitationReceivedDTO> accept(@PathVariable UUID id) {
        return ResponseEntity.ok(invitationService.accept(id));
    }

    @Operation(summary = "Decline an invitation: nothing is granted",
        description = "Only the invited person, signed in to their own account; never a support session.")
    @WriteAudited(skip = true, reason = "service emits STAFF_INVITATION_DECLINED")
    @PostMapping("/me/staff-invitations/{id}/decline")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<StaffInvitationReceivedDTO> decline(@PathVariable UUID id) {
        return ResponseEntity.ok(invitationService.decline(id));
    }
}

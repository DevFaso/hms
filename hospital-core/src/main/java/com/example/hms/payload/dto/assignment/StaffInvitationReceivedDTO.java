package com.example.hms.payload.dto.assignment;

import com.example.hms.enums.StaffInvitationStatus;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;
import java.util.UUID;

/** V755: an invitation as the invited person sees it: the inviting hospital and the role only. */
@Schema(description = "An invitation addressed to the signed-in account")
public record StaffInvitationReceivedDTO(
    UUID id,
    UUID hospitalId,
    String hospitalName,
    String roleCode,
    String roleName,
    String departmentName,
    StaffInvitationStatus status,
    LocalDateTime createdAt,
    LocalDateTime expiresAt
) { }

package com.example.hms.payload.dto.assignment;

import com.example.hms.enums.StaffInvitationStatus;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * V755: one invitation as the inviting hospital sees it. Where, as what, when, and its state; who it went to is
 * shown only once the person accepted (they are then staff here). Never whether an account matched, and nothing
 * about the person's other hospitals or roles.
 */
@Schema(description = "An invitation the acting hospital sent")
public record StaffInvitationSentDTO(
    UUID id,
    String roleCode,
    String roleName,
    UUID departmentId,
    String departmentName,
    StaffInvitationStatus status,
    LocalDateTime createdAt,
    LocalDateTime expiresAt,
    LocalDateTime respondedAt,
    @Schema(description = "The person's name, once they accepted; null otherwise")
    String acceptedByName
) { }

package com.example.hms.payload.dto.recordaccess;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** QA D4803 (r82): staff withdraw a family access to a minor's record; why is recorded (encrypted). */
public record GuardianAccessRevokeRequestDTO(
    @NotBlank(message = "{guardianAccess.revokeReason.length}")
    @Size(min = 5, max = 500, message = "{guardianAccess.revokeReason.length}") String reason
) {
}

package com.example.hms.payload.dto.superadmin;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Schema(description = "Request to start a support-impersonation session (MVP-4). The X-Mfa-Token header is required when the actor has MFA enrolled.")
public class ImpersonationStartRequestDTO {

    @NotNull
    @Schema(description = "Id of the user the super admin wants to act as.", requiredMode = Schema.RequiredMode.REQUIRED)
    private UUID targetUserId;

    @NotBlank
    @Size(min = 5, max = 500)
    @Schema(description = "Free-text justification for the impersonation; persisted in the IMPERSONATION_STARTED audit event.", requiredMode = Schema.RequiredMode.REQUIRED)
    private String reason;

    /**
     * The one role of the target the support session acts through, chosen as the target chooses
     * at sign-in (one of {@code GET /super-admin/impersonation/roles}). Optional when the target
     * holds a single role; required when they hold several.
     */
    @Schema(description = "The target's role the session acts through (one of GET /super-admin/impersonation/roles). "
        + "Required when the target holds several roles.", example = "ROLE_NURSE")
    private String role;
}

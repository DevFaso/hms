package com.example.hms.payload.dto.assignment;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.UUID;

/**
 * V755: a hospital admin invites a person who already holds a staff account at another hospital. The person is
 * named by one exact identifier; there is no search and no partial match.
 */
@Schema(description = "An invitation to join the acting hospital's staff, sent to an existing account")
public record StaffInvitationRequestDTO(
    @Schema(description = "The person's exact e-mail address, phone number or username")
    @NotBlank(message = "{staffInvitation.identifier.required}")
    @Size(max = 320)
    String identifier,
    @Schema(description = "The role offered at the acting hospital")
    @NotNull
    UUID roleId,
    @Schema(description = "Optionally, the department of the acting hospital")
    UUID departmentId
) {
    /** Never the identifier: it may be an e-mail address or a phone number. */
    @Override
    public String toString() {
        return "StaffInvitationRequestDTO[roleId=" + roleId + ", departmentId=" + departmentId + "]";
    }
}

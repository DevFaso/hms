package com.example.hms.payload.dto.recordaccess;

import com.example.hms.enums.GuardianRelationship;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * QA D4803 (r82): before a desk grant, a code goes to the phone of the parent's or guardian's own account.
 *
 * @param holderIdentifier the parent's patient-portal account: username, e-mail or phone number
 * @param relationship     father, mother or legal guardian, as the desk records it
 */
public record GuardianHolderCodeRequestDTO(
    @NotBlank(message = "{guardianAccess.holderIdentifier.required}")
    @Size(max = 255, message = "{guardianAccess.holderIdentifier.required}") String holderIdentifier,
    @NotNull(message = "{guardianAccess.relationship.required}") GuardianRelationship relationship
) {
}

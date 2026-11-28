package com.example.hms.payload.dto.recordaccess;

import com.example.hms.enums.GuardianRelationship;
import com.example.hms.enums.IdentityDocumentType;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * QA D4803 (r82): the desk gives a parent or the legal guardian access to a minor's record.
 *
 * @param holderIdentifier the parent's patient-portal account: username, e-mail or phone number
 * @param relationship     father, mother or legal guardian, as checked
 * @param documentType     the document checked in person
 * @param documentReference its number or reference (no image)
 * @param inPersonChecked  staff attest they saw the person and the document
 */
public record GuardianAccessGrantRequestDTO(
    @NotBlank(message = "{guardianAccess.holderIdentifier.required}")
    @Size(max = 255, message = "{guardianAccess.holderIdentifier.required}") String holderIdentifier,
    @NotNull(message = "{guardianAccess.relationship.required}") GuardianRelationship relationship,
    @NotNull(message = "{guardianAccess.documentType.required}") IdentityDocumentType documentType,
    @NotBlank(message = "{guardianAccess.documentReference.length}")
    @Size(min = 3, max = 100, message = "{guardianAccess.documentReference.length}") String documentReference,
    @AssertTrue(message = "{guardianAccess.inPersonChecked.required}") boolean inPersonChecked
) {
}

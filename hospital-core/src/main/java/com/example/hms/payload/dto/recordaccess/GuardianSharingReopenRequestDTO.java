package com.example.hms.payload.dto.recordaccess;

import com.example.hms.enums.GuardianRelationship;
import com.example.hms.enums.IdentityDocumentType;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * QA D4803 (r82): the desk switches a minor's cross-hospital sharing back on, with a parent or the legal guardian
 * present.
 *
 * @param relationship      father, mother or legal guardian, as checked
 * @param documentType      the document checked in person
 * @param documentReference its number or reference (no image)
 * @param inPersonChecked   staff attest the parent or guardian was present and the document seen
 * @param minorCoApproved   from 15, staff attest the patient is present and agrees (the parent alone does not
 *                          re-open a 15-17-year-old's sharing); ignored under 15
 */
public record GuardianSharingReopenRequestDTO(
    @NotNull(message = "{guardianAccess.relationship.required}") GuardianRelationship relationship,
    @NotNull(message = "{guardianAccess.documentType.required}") IdentityDocumentType documentType,
    @NotBlank(message = "{guardianAccess.documentReference.length}")
    @Size(min = 3, max = 100, message = "{guardianAccess.documentReference.length}") String documentReference,
    @com.example.hms.validation.ReportedOn("inPersonChecked")
    @NotNull(message = "{guardianAccess.inPersonChecked.required}")
    @AssertTrue(message = "{guardianAccess.inPersonChecked.required}") Boolean inPersonChecked,
    Boolean minorCoApproved
) {
}

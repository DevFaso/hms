package com.example.hms.payload.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * QA D4806 (r82): the existing account a person names at the desk (username, e-mail or phone number), to which a
 * confirmation code is sent before a patient record is linked to it.
 */
public record ExistingAccountChallengeRequestDTO(
    @NotBlank(message = "{linkedAccount.identifier.required}")
    @Size(max = 255, message = "{linkedAccount.identifier.required}") String identifier
) {
}

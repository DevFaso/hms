package com.example.hms.payload.dto;

import com.example.hms.enums.IdentityDocumentType;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.UUID;

/**
 * QA D4806 (r82): register a patient record at the desk's hospital, linked to the person's existing account (one that
 * holds staff roles at another hospital).
 *
 * <ul>
 *   <li>{@code identifier}: the account, as named for the code (username, e-mail or phone number);</li>
 *   <li>{@code phoneVerificationId}: the code the person read back, confirmed through
 *       {@code POST /patients/phone-verification/confirm};</li>
 *   <li>{@code documentType} / {@code documentReference}: the identity document checked in person (recorded in the
 *       audit trail only by its type);</li>
 *   <li>{@code identityConfirmed}: staff attest the person in front of them is the one on the document;</li>
 *   <li>{@code patient}: the registration form, as for a new patient (its account and hospital are set by the
 *       server).</li>
 * </ul>
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ExistingAccountPatientRequestDTO {

    @NotBlank(message = "{linkedAccount.identifier.required}")
    @Size(max = 255, message = "{linkedAccount.identifier.required}")
    private String identifier;

    @NotNull(message = "{linkedAccount.code.required}")
    private UUID phoneVerificationId;

    @NotNull(message = "{guardianAccess.documentType.required}")
    private IdentityDocumentType documentType;

    @NotBlank(message = "{guardianAccess.documentReference.length}")
    @Size(min = 3, max = 100, message = "{guardianAccess.documentReference.length}")
    private String documentReference;

    @NotNull(message = "{linkedAccount.identityConfirmed.required}")
    @AssertTrue(message = "{linkedAccount.identityConfirmed.required}")
    private Boolean identityConfirmed;

    @NotNull(message = "{linkedAccount.patient.required}")
    private PatientRequestDTO patient;
}

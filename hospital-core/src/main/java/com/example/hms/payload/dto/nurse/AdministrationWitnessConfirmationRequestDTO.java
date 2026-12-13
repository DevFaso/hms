package com.example.hms.payload.dto.nurse;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

import java.util.UUID;

/**
 * QA R97-28: the witness of a controlled dose confirms at the bedside with their OWN factor: the current
 * code of their authenticator (or one of their backup codes) when they have one, else their password.
 * Verified on this call and dropped: never stored and never logged ({@code toString} excludes it).
 */
@Getter
@Setter
@NoArgsConstructor
@ToString(exclude = "secret")
public class AdministrationWitnessConfirmationRequestDTO {

    /** The colleague who confirms; never the caller, and a clinician of the active hospital. */
    @NotNull
    @com.example.hms.validation.AdministrationWitnessEligible
    private UUID witnessUserId;

    /** The witness's password, or the code of their authenticator. */
    @NotBlank
    @Size(max = 256)
    private String secret;
}

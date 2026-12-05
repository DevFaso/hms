package com.example.hms.payload.dto.prescription;

import io.swagger.v3.oas.annotations.media.Schema;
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
@Schema(description = "Request to dispatch a prescription summary by SMS to a community pharmacy.")
public class PrescriptionSmsDispatchRequestDTO {

    @NotNull
    @Schema(description = "Target pharmacy id (must be of type COMMUNITY_PHARMACY or PARTNER_PHARMACY at the same hospital).",
            requiredMode = Schema.RequiredMode.REQUIRED)
    private UUID pharmacyId;

    @Size(max = 500)
    @Schema(description = "Optional clinician note, kept on the routing decision. Never sent in the SMS (K4-M3).")
    private String note;

    /** K4-M3 rule (a): the patient's consent to this pharmacy, recorded before the SMS is built. */
    @jakarta.validation.Valid
    @Schema(description = "The patient's consent to an SMS offer to this pharmacy; required unless already recorded.")
    private com.example.hms.payload.dto.pharmacy.PartnerSmsConsentRequestDTO consent;
}

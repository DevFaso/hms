package com.example.hms.payload.dto.pharmacy;

import com.example.hms.enums.RoutingType;
import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDate;
import java.util.UUID;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@JsonInclude(JsonInclude.Include.NON_NULL)
public class RoutingDecisionRequestDTO {

    @NotNull(message = "{routingDecision.prescriptionId.required}")
    private UUID prescriptionId;

    @NotNull(message = "{routingDecision.routingType.required}")
    private RoutingType routingType;

    private UUID targetPharmacyId;

    @Size(max = 1024, message = "{routingDecision.reason.size}")
    private String reason;

    private LocalDate estimatedRestockDate;

    /**
     * K4-M3 rule (a): for a PARTNER route, the patient's consent to an SMS offer to the target pharmacy.
     * Required unless one is already recorded for this prescription and pharmacy; ignored by other routes.
     */
    @jakarta.validation.Valid
    private PartnerSmsConsentRequestDTO consent;
}

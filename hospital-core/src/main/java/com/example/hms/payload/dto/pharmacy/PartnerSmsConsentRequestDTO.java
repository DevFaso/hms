package com.example.hms.payload.dto.pharmacy;

import com.example.hms.enums.PartnerSmsConsentMethod;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * K4-M3 rule (a): the consent staff attest before a prescription is offered to an outside pharmacy by SMS.
 * Carried by the SMS dispatch and the route-to-partner requests; recorded for that prescription and that
 * pharmacy only.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Schema(description = "The patient's consent to an SMS offer of this prescription to the chosen pharmacy.")
public class PartnerSmsConsentRequestDTO {

    @Schema(description = "The patient was told they may use any pharmacy (the free-choice statement was read).")
    private Boolean freeChoiceStatementRead;

    @Schema(description = "The SMS-risk statement was read (not encrypted; the pharmacy phone may be shared).")
    private Boolean smsRiskStatementRead;

    @Schema(description = "How consent was given; only VERBAL_ATTESTED is accepted for now.")
    private PartnerSmsConsentMethod method;

    @Schema(description = "Language the statements were read in: FR, MOORE, DIOULA, FULFULDE or OTHER.")
    @Size(max = 20)
    private String language;

    private Boolean interpreterUsed;

    @Schema(description = "Who consented for the patient (parent, guardian), when not the patient.")
    @Size(max = 200)
    private String representativeName;

    @Size(max = 60)
    private String representativeRelationship;
}

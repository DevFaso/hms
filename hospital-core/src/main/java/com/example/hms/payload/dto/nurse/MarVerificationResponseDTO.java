package com.example.hms.payload.dto.nurse;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Result returned by the eMAR verify endpoint. The UI uses {@code outcomes}
 * to render the green/red checklist; {@code allPassed} is the single boolean
 * the nurse acts on (proceed straight to GIVEN, or be prompted for an
 * override reason). {@code failedChecks} + {@code failureReasons} carry the
 * detail needed for the override prompt.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MarVerificationResponseDTO implements com.example.hms.payload.dto.prescription.AllergyReviewCarrier {

    private UUID marId;

    /** Per-right pass/fail map keyed by {@code FiveRightsCheck} name. */
    private Map<String, Boolean> outcomes;

    /** Names of the rights that failed (subset of {@code FiveRightsCheck}). */
    private List<String> failedChecks;

    /** Human-readable reason per failed right, keyed by {@code FiveRightsCheck} name. */
    private Map<String, String> failureReasons;

    /** True only when every right passed. */
    private boolean allPassed;

    /** Server time when verification ran (also persisted on the MAR). */
    private LocalDateTime verifiedAt;

    /**
     * QA D799: non-blocking advisories shown before the dose is given (the
     * beta-lactam cross-reactivity warning the prescriber saw). They never
     * make {@code allPassed} false: the five rights are about the scan.
     */
    private List<com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard> cdsAdvisories;


    /**
     * QA D1584: the allergy stop's review state, read with the cards from the same re-check the gate
     * runs (awaiting review, CONTINUE with the plan, or STOP). Null when no card stops the drug.
     */
    private com.example.hms.payload.dto.prescription.AllergyReviewStateDTO allergyReview;

    /**
     * Owner decision 2026-12-24: true when the order's name states another strength than its catalogue item;
     * {@link #strengthInName} and {@link #strengthOfCatalogItem} then say both, in the reader's language. A GIVEN
     * dose of such an order needs the nurse's documented reason and the strength given. A controlled or co-signed
     * order is asked the same, and still waits for a pharmacist's verification, which the conflict prevents.
     */
    private boolean strengthConflict;
    private String strengthInName;
    private String strengthOfCatalogItem;
    /**
     * The same two strengths written for no particular reader. A GIVEN dose recorded on the acknowledgement
     * sends them back, so the server knows which pair the nurse was shown.
     */
    private String strengthInNameToken;
    private String strengthOfCatalogItemToken;

    @Override
    public void setAllergyCards(List<com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard> cards) {
        this.cdsAdvisories = cards;
    }
}

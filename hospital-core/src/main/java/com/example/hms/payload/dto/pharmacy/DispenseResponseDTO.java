package com.example.hms.payload.dto.pharmacy;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@JsonInclude(JsonInclude.Include.NON_NULL)
public class DispenseResponseDTO {

    private UUID id;
    private UUID prescriptionId;

    /**
     * Owner decision 2026-12-05: true when the fill is of an inpatient order from the hospital's own store. Its
     * cancel may then carry a pharmacist's sign-off that the dose never left the establishment; any other cancelled
     * fill goes to quarantine.
     */
    private boolean closedCircuitEligible;
    private UUID patientId;
    /** The patient as a person reads them (QA D102: the receipt showed the raw id). */
    private String patientName;
    /** QA D4185 (r81): the record number at the dispensing hospital, and the date of birth, beside the name. */
    private String patientMrn;
    private java.time.LocalDate patientDateOfBirth;
    private UUID pharmacyId;
    /** The pharmacy's name (QA D102). */
    private String pharmacyName;
    private UUID stockLotId;
    private UUID dispensedBy;
    /**
     * Who handed the medication over, as a person reads them. The portal's
     * dispensing history has a "Dispensed by" column that read a field this
     * DTO never carried, so it was blank on every row. Null when the row
     * cannot say (a user with no name on file).
     */
    private String dispensedByName;
    private UUID verifiedBy;
    private UUID medicationCatalogItemId;
    private String medicationName;
    private BigDecimal quantityRequested;
    private BigDecimal quantityDispensed;
    /** QA D264: what the dispense costs (quantity x the item's unit price), or null when no price is set. */
    private BigDecimal chargeAmount;
    /**
     * QA D3408 (r70): the insurer share of this fill (a live claim, or the third-party cover approved by the patient
     * coverage) and the patient share the checkout takes; null when the insurer pays nothing of it.
     */
    private BigDecimal insurerShareAmount;
    private BigDecimal patientShareAmount;
    /**
     * QA D843: whether a payment is POSTED against this dispense, so the
     * checkout can leave a paid one out instead of offering it again. Set by
     * the reads the checkout uses (one dispense, a pharmacy's list); null on
     * the reads that do not compute it.
     */
    private Boolean paid;
    /**
     * Review of #1408: on a fill already paid once, what the patient still owes because the insurer's share fell
     * after they paid (the claim was rejected, the plan lapsed or its rate dropped, a ceiling was used up): the
     * patient's share now less what was paid. The checkout takes exactly this as a top-up. Null when nothing more
     * is owed, and on the reads that do not compute it.
     */
    private BigDecimal patientDueAmount;
    private String unit;
    /** R116-P5-03: the packs of the order this fill gives (« 3 » « plaquette ») when it was counted in units. */
    private BigDecimal orderQuantity;
    private String orderUnit;
    private boolean substitution;
    private String substitutionReason;
    private String status;
    private String notes;
    private LocalDateTime dispensedAt;

    /* ── Counter-side verification (Tier 2 item 34) ─────────────────────── */

    /** NOT_VERIFIED / VERIFIED / OVERRIDDEN. */
    private String verificationStatus;

    /** When the scan was performed; null on the paper-fallback path. */
    private LocalDateTime scanVerifiedAt;

    /**
     * Names of the checks that failed and were overridden. Empty unless the
     * status is OVERRIDDEN — a list rather than the raw JSON string the
     * column holds, so the portal renders it without parsing.
     */
    private List<String> verificationOverrides;

    private String verificationOverrideReason;
    /** QA D2675 (r65): why the fill was handed over unpaid (« à facturer »), and when; null otherwise. */
    private String billingDeferredReason;
    private java.time.LocalDateTime billingDeferredAt;
    /** Policy rule 6 (V345): the deferral the fill left on (approved, urgency override or open stay). */
    private java.util.UUID billingDeferralId;

    /* ── Ready for collection (G15) ─────────────────────────────────────── */

    /** Who prepared the fill; null for a one-step fill. Kept after hand-over. */
    private UUID preparedBy;

    /** Their name, as a person reads it; null when none is on file. */
    private String preparedByName;

    /** When the fill was marked ready (its creation time); null for a one-step fill. */
    private LocalDateTime readyAt;

    /** Why a preparation was cancelled or voided ({@code ReadyCancelReason}); null otherwise. */
    private String cancelReason;

    /** QA D1069: why the pharmacist cancelled a completed fill; null otherwise. */
    private String cancelNote;

    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}

package com.example.hms.payload.dto.nurse;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class NurseMedicationAdministrationRequestDTO {

    @NotBlank(message = "{nurseMedicationAdministration.status.required}")
    private String status;

    private String note;

    /**
     * When the bedside five-rights check fails but the nurse proceeds anyway,
     * a non-blank reason is required (P1 #8). The eMAR service rejects an
     * administration that proceeds past a failed right without one.
     */
    @Size(max = 1024)
    private String overrideReason;

    /**
     * QA D922 (decision 2026-10-28): the second clinician of the same hospital,
     * not the one giving it, who witnessed a controlled drug being given.
     * Required for a GIVEN dose of a controlled drug, ignored otherwise.
     */
    private java.util.UUID witnessUserId;

    /**
     * QA R97-28: for a GIVEN dose of a controlled drug, the quantity drawn for it, in the unit the pharmacy
     * handed over (ampoules, tablets). Optional; required when {@link #wasteQuantity} is stated. Ignored
     * for any other dose.
     */
    @jakarta.validation.constraints.Positive
    @jakarta.validation.constraints.Digits(integer = 10, fraction = 2)
    private java.math.BigDecimal quantityDrawn;

    /**
     * QA R97-28: the part of {@link #quantityDrawn} that was discarded, in the same unit; less than the
     * quantity drawn. Recorded with the confirmed witness and shown on the controlled-drug register.
     */
    @jakarta.validation.constraints.PositiveOrZero
    @jakarta.validation.constraints.Digits(integer = 10, fraction = 2)
    private java.math.BigDecimal wasteQuantity;

    /**
     * QA D1210 (round 23): why a scheduled dose is given before the minimum
     * interval since the last GIVEN dose of the same order has passed
     * ({@code MarDoseInterval}). Required only then; kept on the MAR row as its
     * reason and audited.
     */
    @Size(max = 1024)
    private String earlyDoseReason;

    /**
     * An order held for review gives no new dose. A dose given before the hold is charted with the time it was given,
     * earlier than the hold, and {@link #givenBeforeHoldReason}.
     */
    private java.time.LocalDateTime givenBeforeHoldAt;

    @Size(max = 500)
    private String givenBeforeHoldReason;

    /**
     * Owner decision 2026-12-24: the order's name and its catalogue item state two strengths. A GIVEN dose of it
     * is recorded only with this documented reason (the minimum of a clinical override) and
     * {@link #strengthGiven}; kept on the dose, audited, and told to the prescriber. Ignored for a dose that is not
     * GIVEN; refused on a GIVEN dose of an order that states no such conflict any more.
     */
    @Size(max = 500)
    private String strengthConflictReason;

    /** The strength actually given, as the label read ("500 mg"); required with {@link #strengthConflictReason}. */
    @Size(max = 60)
    private String strengthGiven;

    /**
     * The two strengths the nurse was shown when the dose was acknowledged, as the list or the bedside check
     * gave them ({@code strengthInNameToken}, {@code strengthOfCatalogItemToken}). A dose is never recorded
     * against a pair the nurse did not see: when the order states another pair now, or none, it is refused and
     * the nurse reads the order again.
     */
    @Size(max = 120)
    private String strengthSeenInName;

    @Size(max = 120)
    private String strengthSeenOfCatalogItem;
}

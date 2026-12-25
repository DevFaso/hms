package com.example.hms.payload.dto;

import com.example.hms.enums.PrescriptionStatus;
import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;
import java.util.UUID;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@JsonInclude(JsonInclude.Include.NON_NULL)
@OneOf(fields = {"patientId", "patientIdentifier"}, message = "{prescription.patientId.required}")
@com.example.hms.validation.PrnMinIntervalRequired(groups = com.example.hms.validation.OnCreate.class)
@com.example.hms.validation.PrnMinIntervalOnlyWhenAsNeeded
public class PrescriptionRequestDTO {

    private UUID id; // ignored on create

    private UUID patientId;
    private String patientIdentifier; // username/email/MRN fallback

    private UUID staffId;     // prescriber

    private UUID encounterId; // anchor

    @NotBlank
    @Size(max = 255)
    private String medicationName;

    /**
     * Optional formulary code (matches {@code MedicationCatalogItem.code}
     * when the medication was picked from the catalog). When present,
     * the CDS rule engine resolves it to RxNorm/ATC/pediatric ceiling;
     * when absent, freetext-only rules (allergy, duplicate-by-name) still
     * fire but DDI and the hard pediatric ceiling stay silent.
     */
    @Size(max = 64)
    private String medicationCode;

    /**
     * D654: the catalog item the prescriber picked. When present and no
     * {@link #medicationCode} is sent, the code is taken from this item (in
     * the prescription's hospital), so the response shows the catalog's
     * controlled flag and the CDS engine sees the formulary code.
     */
    private UUID medicationCatalogItemId;

    /**
     * Owner decision 2026-12-24: how the prescriber answered the alert « the name states one strength, the
     * catalogue item another » ({@code OrderedStrengthAgreementRule}): {@code USE_ITEM_STRENGTH} (the name was
     * rewritten to the item), {@code CHOOSE_OTHER_ITEM} (another item was picked), or
     * {@code WITHOUT_CATALOGUE_ITEM}: the order keeps its typed name and is written without a catalogue item, so
     * a product the catalogue does not hold never stops care. The last one is the only one the server acts on,
     * and only while the contradiction stands; all three are audited. Null on every other save.
     */
    @Size(max = 32)
    private String strengthConflictResolution;

    /** With {@link #strengthConflictResolution}: the name the alert was raised on, for the audit. */
    @Size(max = 255)
    private String strengthConflictName;

    /** With {@link #strengthConflictResolution}: the catalogue item the alert was raised on, for the audit. */
    private UUID strengthConflictItemId;

    /**
     * QA R117-RT-G-4: the catalogue item the prescriber had picked before editing the name, sent when the order no
     * longer states one ({@link #medicationCatalogItemId} is null). The pick is neither dropped nor changed by the
     * edit: while the edited name still agrees with that item the order stays on it, and a name that now states
     * another strength raises the strength alert on it. A name that no longer agrees with it in another way (another
     * medicine or ingredient, a word for another form, a strength that is not understood) is refused on this
     * field: the prescriber corrects the name or picks an item again, and a client that sends the name without this
     * field writes the order from its name. Ignored when the item is not an active one of the order's hospital.
     */
    private UUID pickedCatalogItemId;

    /**
     * Review of #1819: the prescriber was shown the refusal on {@link #pickedCatalogItemId} and saves the order
     * from its name. On an edit, the item the stored order carries is then not taken for the pick again (the
     * same refusal would return for ever): the order is resolved by its name, as a client that never knew the
     * pick would have it. Says nothing on a request that states an item or a pick, nor while the name still
     * agrees with the stored item: it answers that refusal and nothing else.
     */
    private Boolean catalogPickGivenUp;

    @Size(max = 100)
    private String dosage;

    @Size(max = 100)
    private String frequency;

    /**
     * QA round 30 (user decision 2026-11-02): the minimum hours between two
     * doses of an as-needed (PRN, "si besoin") order, written by the
     * prescriber. Required to create an as-needed order
     * ({@link com.example.hms.validation.PrnMinIntervalRequired}), refused on
     * any other ({@link com.example.hms.validation.PrnMinIntervalOnlyWhenAsNeeded});
     * on update, null keeps the stored value.
     */
    @jakarta.validation.constraints.Min(value = 1, message = "{prescription.prnMinInterval.range}")
    @jakarta.validation.constraints.Max(value = com.example.hms.service.impl.PrnMinInterval.MAX_HOURS,
        message = "{prescription.prnMinInterval.range}")
    @tools.jackson.databind.annotation.JsonDeserialize(using = com.example.hms.validation.WholeHoursDeserializer.class)
    private Integer prnMinIntervalHours;

    /**
     * QA D1378 / D1360 (round 32): the prescriber's explicit "as needed (PRN)"
     * tick. True requires {@link #prnMinIntervalHours}; false (or absent on
     * create) refuses one, and a frequency that reads as "as needed" is then
     * refused on this field so the prescriber confirms. On update, null keeps
     * the stored value.
     */
    private Boolean asNeeded;

    /**
     * QA D1419 / D1426 / D1434 (round 34): the prescriber's answer to "this
     * wording cannot be scheduled; nurses will be asked a reason at each dose
     * after the first". The first submit of such a frequency is refused on this
     * field; the same order with {@code true} is created, and its row reads
     * {@code frequencyUnread} on the MAR. It answers that question only: a
     * condition stays refused on {@link #asNeeded}, and an edit that leaves the
     * frequency as it was is never asked. Not stored.
     */
    private Boolean frequencyConfirmed;

    /**
     * Administration route (PO, IV, IM, SC, ...). The MAR five-rights route
     * check compares the bedside scan with this value; without it every
     * order looked oral and an IV dose always failed the route right.
     * QA D1359 (round 30): a route the shared reading
     * ({@link com.example.hms.service.emar.MedicationRoutes}) does not know is
     * refused by name; it was stored as typed ("BOGUS"). On create here, with
     * every other refusal; on an edit of the order's content in the service
     * ({@code PrescriptionServiceImpl}), so a withdrawal that echoes an older
     * order's stored route is never refused for it.
     */
    @Size(max = 80)
    @com.example.hms.validation.MedicationRoute(groups = com.example.hms.validation.OnCreate.class)
    private String route;

    @Size(max = 100)
    // QA R108-03: with its unit (« 5 jours »), never a bare count. On create; an edit that changes it is held to
    // the same rule in PrescriptionServiceImpl#updatePrescription, so a legacy order is not refused unchanged.
    @com.example.hms.validation.TreatmentDurationUnit(groups = com.example.hms.validation.OnCreate.class)
    private String duration;

    @Size(max = 1024)
    private String notes;

    /**
     * QA D706: the quantity to hand over per fill (ampoules, tablets...).
     * The pharmacy caps the cumulative dispense at it. Required on a new
     * prescription from the prescribing form and on any controlled
     * substance; on update, null leaves the stored value unchanged.
     */
    // QA D1318 (round 29): required to create, declared here so {} names it with
    // the patient and the drug (it was refused after them, with no field).
    @jakarta.validation.constraints.NotNull(groups = com.example.hms.validation.OnCreate.class,
        message = "{prescription.quantity.required}")
    @jakarta.validation.constraints.DecimalMin(value = "0", inclusive = false,
        message = "{prescription.quantity.positive}")
    @jakarta.validation.constraints.DecimalMax(value = "100000", message = "{prescription.quantity.tooLarge}")
    @jakarta.validation.constraints.Digits(integer = 10, fraction = 2, message = "{prescription.quantity.positive}")
    private java.math.BigDecimal quantity;

    @Size(max = 60)
    private String quantityUnit;

    /**
     * QA D2926 (r66), policy rule 1 (provisional): how many refills the prescriber writes on the order. The
     * pharmacist releases a written refill as ordinary dispensing; one beyond what is written is a renewal, which
     * only a prescriber approves. A controlled substance never carries one (refused on this field). Null on create
     * means none; on update, null keeps the stored number. Written before the signature: a signed order keeps the
     * number it was signed with. The ceiling is an input bound, not a clinical rule.
     */
    @jakarta.validation.constraints.Min(value = 0, message = "{prescription.refills.range}")
    @jakarta.validation.constraints.Max(value = MAX_WRITTEN_REFILLS, message = "{prescription.refills.range}")
    @tools.jackson.databind.annotation.JsonDeserialize(using = com.example.hms.validation.WholeCountDeserializer.class)
    private Integer refillsAllowed;

    /** The most refills one order may carry: an input bound (two digits), not a clinical rule. */
    public static final int MAX_WRITTEN_REFILLS = 99;

    private PrescriptionStatus status;

    /**
     * Force override allergy checking (for severe allergies).
     * When true, allows prescribing despite documented severe allergies.
     * Should be used only after clinician review.
     */
    private Boolean forceOverride;

    /** Why the prescriber overrides a documented allergy; required with forceOverride on a match (QA D83). */
    @jakarta.validation.constraints.Size(max = 1024)
    private String overrideReason;

    /**
     * Flag this prescription as a controlled substance (P2 #15).
     *
     * <p>The gates guarding this flag shipped with no way to set it — the
     * columns existed since the pharmacy module and nothing ever wrote them, so
     * the enforcement could never fire. Tri-state on purpose: {@code null}
     * leaves the stored value unchanged on update; {@code false} on a
     * prescription already flagged is refused (a declared safeguard is not
     * un-declarable by edit).
     *
     * <p>Fail-closed: a controlled prescription cannot reach SIGNED or dispense
     * until two-factor verification is recorded, and the verification transport
     * is a pending product decision — flag with that understanding.
     */
    private Boolean controlledSubstance;

    /** Same contract as {@link #controlledSubstance}, for the co-sign gate. */
    private Boolean requiresCosign;

    /**
     * QA D757: the order is for the patient to take home, so it outlives the
     * stay it is written on. Null leaves the stored value unchanged on update.
     */
    private Boolean takeHome;

    /**
     * K4-M3 rule (b): the prescriber marks the prescription sensitive, so it is never offered to a partner
     * pharmacy by SMS. Null leaves the stored value unchanged; clearing a set tick by edit is refused.
     */
    private Boolean smsSensitive;

    /**
     * QA D660: required when a SIGNED prescription is cancelled or
     * discontinued, the only edit a signed order accepts.
     */
    @Size(max = 1000)
    private String withdrawalReason;

    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}

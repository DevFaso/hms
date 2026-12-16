package com.example.hms.payload.dto.pharmacy;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Minimal projection of a {@code Prescription} for the pharmacist work-queue.
 * Exposes only the fields the UI needs; avoids leaking PHI or internal
 * relations and prevents recursive JSON serialization from entity graphs.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@JsonInclude(JsonInclude.Include.NON_NULL)
public class WorkQueuePrescriptionDTO implements com.example.hms.payload.dto.prescription.AllergyReviewCarrier {

    /** Existing when a recorded death was disputed: a prescriber's review comes first. */
    private boolean heldForReview;

    private UUID id;
    private String medicationName;
    private String dosage;
    /** QA R101-02: the ordered route, shown at the counter beside the dose. */
    private String route;
    /** QA R101-02: true when the route is not one the product's form can be given by; absent otherwise. */
    private Boolean routeFormMismatch;
    private String frequency;
    private BigDecimal quantity;
    /**
     * QA D1001: what may still be dispensed on this order (every fill owed,
     * refills included, minus the fills not cancelled) - the ceiling the
     * dispense refuses above. The form pre-fills it instead of the prescribed
     * quantity; null when the order carries no quantity at all.
     */
    private BigDecimal remainingQuantity;
    private String quantityUnit;
    private String status;
    private LocalDateTime createdAt;

    private Patient patient;
    private Staff staff;

    /**
     * The pharmacy recorded on the prescription — a partner it was routed to
     * or a community pharmacy it was dispatched to — so the queue can group
     * by dispensary (gap G13). Null for an in-house first fill.
     */
    private String pharmacyName;

    /**
     * On a PARTNER_REJECTED row, the partner that refused it. The row itself
     * groups under the in-house dispensary ({@code pharmacyName} is null).
     */
    private String lastRefusedBy;

    /**
     * True when the row is not a plain fill and the pharmacist should look
     * before dispensing (gap G3): a back order, a partner's refusal, or a
     * clarification the prescriber has just answered. {@link #attentionReason}
     * says which.
     */
    private boolean needsAttention;

    /** PENDING_STOCK, PARTNER_REJECTED or CLARIFICATION_RESOLVED; null when nothing needs attention. */
    private String attentionReason;

    /**
     * When the prescriber answered the pharmacist's question, if the pharmacy
     * has not yet acted on that answer; null otherwise.
     *
     * <p>Separate from {@link #attentionReason}, which reports ONE reason by
     * precedence: resolving a clarification restores the status the question
     * was asked from, so an answer on a PENDING_STOCK or PARTNER_REJECTED
     * order is masked by that status and the pharmacist had no cue that the
     * prescriber had replied. This field is the cue.
     *
     * <p>Carries no clinical text on purpose — the question and the answer are
     * encrypted narrative and this projection is served to roles that
     * {@code GET /prescriptions/{id}} refuses.
     */
    private LocalDateTime clarificationResolvedAt;

    /**
     * QA D1101 (round 19): true when the prescriber passed an allergy or a
     * critical decision-support alert with a reason. A cue only - like the
     * clarification above, the reason is clinical narrative and is read on
     * the order ({@code GET /prescriptions/{id}}), not in this projection.
     */
    private Boolean alertOverridden;

    /**
     * QA D1555: the allergy cards of this order against the patient's CURRENT allergies (an allergy
     * recorded after the signature included): the stop, whose {@code exceptionKey} the fill sends back
     * with the pharmacist's reason, then any cross-reactivity warning. Absent when there is none.
     */
    private java.util.List<com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard> allergyAlerts;


    /**
     * QA D1584: the allergy stop's review state, read with the cards from the same re-check the gate
     * runs (awaiting review, CONTINUE with the plan, or STOP). Null when no card stops the drug.
     */
    private com.example.hms.payload.dto.prescription.AllergyReviewStateDTO allergyReview;

    /** The cards travel as {@code allergyAlerts}; absent (null) when there is none. */
    @Override
    public void setAllergyCards(java.util.List<com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard> cards) {
        this.allergyAlerts = cards == null || cards.isEmpty() ? null : cards;
    }

    /**
     * Refill context for the dispensing decision. Null on a prescription that
     * has never had a refill request, which keeps the payload unchanged for
     * first fills.
     */
    private Refill refill;

    /**
     * G15: the fill prepared for this order and waiting for collection, or
     * null when there is none. While it is set the pharmacist hands over or
     * cancels; the order cannot be dispensed or routed elsewhere.
     */
    private ReadyForCollection readyForCollection;

    /**
     * G13: the active work-queue claim on this order ("being prepared by"),
     * or null when nobody holds one or claims are off.
     */
    private WorkQueueClaimDTO claim;

    /**
     * What the pharmacist needs in order to decide whether to hand medication
     * over: how many fills this authorization still has, and what the
     * prescriber last decided about the patient's request.
     *
     * <p>A denial or a hold matters as much as an approval here — a patient can
     * arrive at the counter asking for a refill their doctor refused, and until
     * now nothing in the pharmacy UI would have said so.
     */
    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class Refill {
        /** Refills the prescriber authorized when writing the prescription. */
        private Integer allowed;
        /** Refills still available under that original authorization. */
        private Integer remaining;
        /** Fills released by an approved refill request so far. */
        private Integer used;
        /** Latest decision: REQUESTED, PAUSED, APPROVED, DENIED, DISPENSED, CANCELLED. */
        private String lastStatus;
        /** The prescriber's note on that decision — the reason for a hold or denial. */
        private String lastProviderNotes;
        private LocalDateTime lastDecidedAt;
        /** True when this fill is sitting in the queue because a refill was approved. */
        private boolean awaitingRefillPickup;
    }

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class ReadyForCollection {
        private UUID dispenseId;
        /** When it was marked ready. */
        private LocalDateTime readyAt;
        private String preparedByName;
        private BigDecimal quantity;
        private String unit;
        /** QA D3942: the product prepared (the fill's name), which a substitution makes another than the order's. */
        private String medicationName;
        /** QA D3942: the prepared product replaces the prescribed one. */
        private boolean substitution;
        private String substitutionReason;
        /** When the one reminder SMS was sent; null before. */
        private LocalDateTime reminderSentAt;
        /** Review of #1285: a controlled drug; cancelling it into quarantine or as a loss needs a witness. */
        private boolean controlled;
    }

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class Patient {
        private UUID id;
        private String firstName;
        /** QA D1036: the middle name, so the work queue shows the patient's whole name. */
        private String middleName;
        private String lastName;
        /**
         * QA D4185 (r81): the record number at the order's hospital and the date of birth, so two patients with
         * the same name are told apart at the counter. The search already found by record number; the row and the
         * dispense panel never showed it.
         */
        private String mrn;
        private java.time.LocalDate dateOfBirth;
    }

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class Staff {
        private UUID id;
        private StaffUser user;
    }

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class StaffUser {
        private UUID id;
        private String firstName;
        private String lastName;
    }
}

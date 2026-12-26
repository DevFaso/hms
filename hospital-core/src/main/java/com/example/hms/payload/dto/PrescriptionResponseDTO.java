package com.example.hms.payload.dto;

import com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
public class PrescriptionResponseDTO {

    private UUID id;

    private UUID patientId;
    private String patientFullName;
    private String patientEmail;
    /**
     * QA D912: the patient's primary phone, so a reopened prescription for a
     * patient with no email still identifies them under the name. The MRN is
     * not carried: it lives on the patient's hospital registrations, a
     * collection the list queries do not fetch.
     */
    private String patientPhone;

    private UUID staffId;
    private String staffFullName;

    private UUID encounterId;
    private UUID hospitalId;
    /**
     * Display name of the prescription's hospital.
     * Required by the super-admin cross-tenant list view
     * (docs/super-admin-cross-tenant-design.md) so the global "Hospital"
     * column can render without an N+1 lookup.
     */
    private String hospitalName;

    private String medicationName;
    private String medicationDisplayName;

    private String dosage;
    private String frequency;
    /** QA round 30: the minimum hours between two doses of an as-needed order, or null. */
    private Integer prnMinIntervalHours;

    /** QA D1378 / D1360 (round 32): the order is as-needed (PRN), as the prescriber ticked it. */
    private boolean asNeeded;

    /** QA D1452: the MAR cannot schedule this order's wording; nurses give a reason at each later dose. Shown to the prescriber. */
    private boolean frequencyUnread;
    private String duration;
    private String route;
    /** QA R101-02: the form of the catalogue product the order names ("INJECTION"); null for a free-text order. */
    private String medicationForm;
    /**
     * QA R101-02: the route is not one this form can be given by (an injectable ordered by mouth). Shown at the
     * signature, to the verifying pharmacist and at dispensing, with the prescriber's reason ({@code overrideReason}).
     */
    private boolean routeFormMismatch;
    /**
     * Owner decision 2026-12-24: set, with {@link #strengthOfCatalogItem}, on an order whose name states another
     * strength than its catalogue item (one saved before such an order was refused): the strength was not
     * confirmed. Shown to the prescriber and to the verifying pharmacist, who asks for a clarification. Null on
     * every other order.
     */
    private String strengthInName;
    /** The strength of the catalogue item, when the name states another ({@link #strengthInName}). */
    private String strengthOfCatalogItem;
    private String instructions;
    private String notes;

    /**
     * What was ordered, and what is left of it (gap G13).
     *
     * <p>The prescriber could be shown a remainder but not its unit: the
     * response carried neither the ordered quantity nor the refill counters,
     * so "outstanding 20" rendered as a bare number and the only remainder
     * available at all was a routing decision's snapshot.
     *
     * <p>{@code refillsUsed} is here because the expected LIFETIME quantity is
     * {@code quantity * (1 + refillsUsed)} - the same arithmetic
     * {@code DispenseServiceImpl} runs - so without it a second fill cannot be
     * told from an over-dispense. {@code refillsAllowed} and
     * {@code refillsRemaining} come with it: they are what
     * {@code PatientMedicationResponseDTO} already tells the patient about the
     * very same row, and a prescriber reading the order should not have to open
     * the medication list to learn what they granted.
     */
    private java.math.BigDecimal quantity;
    private String quantityUnit;
    private Integer refillsAllowed;
    private Integer refillsRemaining;
    private Integer refillsUsed;

    private String status;

    private boolean stoppedAfterAllergyReview;

    /**
     * Signature evidence (P2 #16). Null on a SIGNED prescription means it was
     * signed before V118 and cannot be verified — deliberately distinguishable
     * from a prescription that carries a real digest.
     */
    private String signatureValue;
    private String signatureAlgorithm;
    private java.time.LocalDateTime signedAt;
    private java.util.UUID signedByStaffId;
    /**
     * Review of #1788: the signed-in user is its prescriber, or its signer, under whichever of their staff records.
     * Decided here, since a session does not list a record of a hospital it no longer reaches; null where not asked.
     */
    private Boolean writtenByCaller;
    private Boolean signedByCaller;

    /**
     * Safeguard state (P2 #15), surfaced so a refused sign or dispense is
     * explicable: the response says WHICH safeguard is declared and whether it
     * has been satisfied, instead of leaving the caller to guess.
     */
    private boolean controlledSubstance;
    private boolean requiresCosign;
    /** K4-M3 rule (b): the prescriber's "sensitive" tick (never offered to a partner pharmacy by SMS). */
    private boolean smsSensitive;
    /**
     * QA D934: drafted by a nurse or a midwife (no signature of her own) and
     * still unsigned, so a doctor of the order's hospital signs it. Lets the
     * prescribing screen offer that doctor the Sign action.
     */
    private boolean awaitingPhysicianSignature;
    /** QA D922: the catalogue item the order was written from (or resolved to), so an edit keeps it. */
    private java.util.UUID medicationCatalogItemId;
    /** QA D757: a take-home order outlives its stay; every other stay order ends at discharge. */
    private boolean takeHome;
    private java.time.LocalDateTime twoFactorVerifiedAt;
    private java.time.LocalDateTime cosignedAt;
    private java.util.UUID cosignedByStaffId;

    /* ── Pharmacist verification (Tier 2 item 33) ───────────────────────── */

    /** Whether this prescription is in scope for the verification gate at all. */
    private boolean requiresPharmacistVerification;

    /** Null when unverified — either never verified, or invalidated by an edit. */
    private java.time.LocalDateTime pharmacistVerifiedAt;

    private java.util.UUID pharmacistVerifiedByUserId;
    private String pharmacistVerifiedByName;
    private String pharmacistVerificationNote;

    /* ── Pharmacy and dispatch state (gap G7) ────────────────────────────── */

    /**
     * Where the prescription went: the partner pharmacy it was routed to or
     * the community pharmacy it was dispatched to by SMS. Null for an order
     * still at, or filled by, the hospital's own dispensary. Contact details
     * are the pharmacy's, so they are fine on the patient-facing copy too.
     */
    private UUID pharmacyId;
    private String pharmacyName;
    private String pharmacyContact;

    /**
     * G15: a fill of this prescription waiting for collection at a hospital
     * dispensary: when it was marked ready, and where. Null when nothing is
     * waiting. Set only on the patient-portal read.
     */
    private LocalDateTime readyForCollectionAt;
    private String readyForCollectionPharmacyName;

    /** Community-pharmacy dispatch (PrescriptionSmsDispatchService): SMS / SENT / when. */
    private String dispatchChannel;
    private String dispatchStatus;
    private LocalDateTime dispatchedAt;

    /**
     * The latest pharmacy outcome, when the current status is one the
     * pharmacy owns (DISPENSED, PARTIALLY_FILLED, PENDING_STOCK, the partner
     * states, PRINTED_FOR_PATIENT, PENDING_CLARIFICATION); null while the
     * order is still the prescriber's. {@code lastPharmacyEventAt} is the
     * exact instant where one is recorded (clarification requested, dispatch)
     * and otherwise the row's last update, which for a pharmacy status is the
     * transition into it.
     */
    private String lastPharmacyEvent;
    private LocalDateTime lastPharmacyEventAt;

    /* ── Pharmacist clarification (gap G5) — not on the patient-facing copy ── */

    private String clarificationReason;
    private LocalDateTime clarificationRequestedAt;
    private String clarificationResponse;
    private LocalDateTime clarificationResolvedAt;
    /** QA D660: why a signed order was withdrawn; null otherwise. */
    private String withdrawalReason;

    /**
     * QA D1101 (round 19): why the prescriber passed an alert - a documented
     * allergy ({@link #allergyOverride} true) or a critical decision-support
     * alert such as a paediatric dose soft stop. Stored and audited since
     * round 18, it was never returned, so the verifying pharmacist, the
     * co-signer and the chart could not see why the stop was passed.
     */
    private String overrideReason;
    /** True when {@link #overrideReason} is an allergy override, false for a decision-support one. */
    private Boolean allergyOverride;

    /** QA D1096 (round 19): the paediatric dose check asked for a recorded review before signing. */
    private Boolean pediatricDoseReviewRequired;
    private LocalDateTime pediatricDoseReviewedAt;
    /** CR-01: signed as an urgent exception; the review is still due after the fact. */
    private LocalDateTime pediatricDoseUrgentExceptionAt;
    private String pediatricDoseReviewedByName;
    private String pediatricDoseReviewReason;

    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    /**
     * The copy a patient may read (gap G7): where to go stays, the
     * pharmacist-to-prescriber clarification exchange — a professional
     * consultation about the order — comes off. Mutates and returns this.
     */
    public PrescriptionResponseDTO withoutClarificationExchange() {
        // QA D1101/D1096: the clinicians' justifications between themselves
        // stay on the staff side, like the clarification exchange.
        this.overrideReason = null;
        this.allergyOverride = null;
        this.pediatricDoseReviewReason = null;
        this.pediatricDoseUrgentExceptionAt = null;
        this.clarificationReason = null;
        this.clarificationRequestedAt = null;
        this.clarificationResponse = null;
        this.clarificationResolvedAt = null;
        // QA D1960: the pharmacist's verification note is written for the prescriber.
        this.pharmacistVerificationNote = null;
        // The pharmacy-event pair restates the exchange when the exchange is
        // what the pharmacy last did: lastPharmacyEventAt IS the instant the
        // pharmacist asked. Stripping the narrative while leaving its
        // timestamp behind would be a leak by another name.
        if ("PENDING_CLARIFICATION".equals(this.lastPharmacyEvent)) {
            this.lastPharmacyEvent = null;
            this.lastPharmacyEventAt = null;
        }
        return this;
    }

    /**
     * CDS rule-engine cards produced when the prescription was last
     * created or updated. Empty when the engine had nothing to flag.
     * Null on read-only responses where the engine did not run.
     */
    private List<CdsCard> cdsAdvisories;
}

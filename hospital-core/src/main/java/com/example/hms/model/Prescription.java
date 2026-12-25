package com.example.hms.model;

import com.example.hms.enums.PrescriptionStatus;
import com.example.hms.model.prescription.PrescriptionAlert;
import com.example.hms.model.prescription.PrescriptionInstruction;
import com.example.hms.model.prescription.PrescriptionTransmission;
import com.example.hms.security.EncryptedStringConverter;
import jakarta.persistence.CascadeType;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderColumn;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import io.hypersistence.utils.hibernate.type.json.JsonBinaryType;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;
import lombok.EqualsAndHashCode;

import org.hibernate.annotations.Type;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

@Entity
@Table(
    name = "prescriptions",
    schema = "clinical",
    indexes = {
        @Index(name = "idx_rx_patient", columnList = "patient_id"),
        @Index(name = "idx_rx_staff", columnList = "staff_id"),
        @Index(name = "idx_rx_encounter", columnList = "encounter_id"),
        @Index(name = "idx_rx_assignment", columnList = "assignment_id"),
        // NOTE: BaseEntity column is likely "createdAt" (camelCase). Use that, not "created_at".
        @Index(name = "idx_rx_createdAt", columnList = "createdAt"),
        @Index(name = "idx_rx_hospital", columnList = "hospital_id"),
        @Index(name = "idx_rx_status", columnList = "status"),
        @Index(name = "idx_rx_dispatch_status", columnList = "dispatch_status")
    }
)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@ToString(exclude = {"patient", "staff", "encounter", "assignment", "hospital", "structuredInstructions", "alerts", "transmissions",
    "pediatricDoseReviewedBy", "pediatricDoseReviewReason"})
@EqualsAndHashCode(callSuper = true, onlyExplicitlyIncluded = true)
public class Prescription extends WorkOfStaff {

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "patient_id", nullable = false,
        foreignKey = @ForeignKey(name = "fk_rx_patient"))
    private Patient patient;

    /** Prescriber */
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "staff_id", nullable = false,
        foreignKey = @ForeignKey(name = "fk_rx_staff"))
    private Staff staff;

    /**
     * V757: the licence and the specialization this order was signed with, copied from the prescriber's record before it
     * is taken up again in another profession. Read only when {@link #prescriberCredentialsKeptAt} is set: until then
     * the record still says them. Written by {@code keepSigningCredentials} alone: a save of the order never clears them.
     */
    @Column(name = "prescriber_license_number", length = 100, updatable = false)
    private String prescriberLicenseNumber;

    @Column(name = "prescriber_specialization", length = 100, updatable = false)
    private String prescriberSpecialization;

    @Column(name = "prescriber_credentials_kept_at", updatable = false)
    private LocalDateTime prescriberCredentialsKeptAt;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "encounter_id", nullable = false,
        foreignKey = @ForeignKey(name = "fk_rx_encounter"))
    private Encounter encounter;

    /** Prescriber's hospital context (fast filter & integrity checks). */
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "hospital_id", nullable = false,
        foreignKey = @ForeignKey(name = "fk_rx_hospital"))
    private Hospital hospital;

    // REQUIRED: link to the prescriber's hospital-scoped assignment
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "assignment_id", nullable = false,
        foreignKey = @ForeignKey(name = "fk_rx_assignment"))
    private UserRoleHospitalAssignment assignment;

    @NotBlank
    @Size(max = 255)
    @Column(name = "medication_name", nullable = false, length = 255)
    private String medicationName;

    @Size(max = 64)
    @Column(name = "medication_code", length = 64)
    private String medicationCode;

    /** D654: the catalog item picked at order time (V221); the controlled flag is read from it. */
    @Column(name = "medication_catalog_item_id")
    private java.util.UUID medicationCatalogItemId;

    @Size(max = 255)
    @Column(name = "medication_display_name", length = 255)
    private String medicationDisplayName;

    @Size(max = 100)
    @Column(name = "dosage", length = 100)
    private String dosage;

    @Size(max = 40)
    @Column(name = "dose_unit", length = 40)
    private String doseUnit;

    @Size(max = 80)
    @Column(name = "route", length = 80)
    private String route;

    @Size(max = 100)
    @Column(name = "frequency", length = 100)
    private String frequency;

    /**
     * QA round 30 (user decision 2026-11-02): the minimum time, in hours,
     * between two doses of an as-needed (PRN, "si besoin") order, as the
     * prescriber wrote it (V261). Required on a new as-needed order, null on
     * any other; never defaulted per drug. The MAR offers the next dose once
     * it has passed since the last dose given ({@code MarNextDose}).
     */
    @Column(name = "prn_min_interval_hours")
    private Integer prnMinIntervalHours;

    /**
     * QA D1378 / D1360 (round 32, coordinator decision 2026-11-03): an
     * as-needed (PRN) order is the prescriber's explicit choice, ticked on the
     * order (V260), never guessed from the frequency text. True requires
     * {@link #prnMinIntervalHours}; false refuses one. The MAR, the nurse
     * counts, the early-dose rule and order sets read this flag
     * ({@code PrnMinInterval.isAsNeeded}); the frequency text only feeds the
     * safety net that asks the prescriber to confirm.
     */
    @Builder.Default
    @Column(name = "as_needed", nullable = false)
    private boolean asNeeded = false;

    @Size(max = 100)
    @Column(name = "duration", length = 100)
    private String duration;

    @Column(name = "quantity", precision = 12, scale = 2)
    private BigDecimal quantity;

    @Size(max = 60)
    @Column(name = "quantity_unit", length = 60)
    private String quantityUnit;

    @Column(name = "refills_allowed")
    private Integer refillsAllowed;

    @Column(name = "refills_remaining")
    private Integer refillsRemaining;

    /**
     * How many refills have actually been authorized and released back to the
     * pharmacy. Drives the fill accounting in {@code DispenseServiceImpl}:
     * the expected lifetime quantity is {@code quantity * (1 + refillsUsed)},
     * so a partial second fill reports PARTIALLY_FILLED rather than being
     * mistaken for a completed one by the original single-fill comparison.
     */
    @Column(name = "refills_used", nullable = false)
    @Builder.Default
    private Integer refillsUsed = 0;

    @Size(max = 2048)
    @Column(name = "instructions", columnDefinition = "TEXT")
    @Convert(converter = EncryptedStringConverter.class)
    private String instructions;

    @Type(JsonBinaryType.class)
    @Column(name = "patient_instruction_json", columnDefinition = "JSONB")
    private String patientInstructionJson;

    @Type(JsonBinaryType.class)
    @Column(name = "education_material_json", columnDefinition = "JSONB")
    private String educationMaterialJson;

    @Column(name = "pharmacy_id")
    private java.util.UUID pharmacyId;

    @Size(max = 255)
    @Column(name = "pharmacy_name", length = 255)
    private String pharmacyName;

    @Size(max = 50)
    @Column(name = "pharmacy_npi", length = 50)
    private String pharmacyNpi;

    @Size(max = 120)
    @Column(name = "pharmacy_contact", length = 120)
    private String pharmacyContact;

    @Size(max = 255)
    @Column(name = "pharmacy_address", length = 255)
    private String pharmacyAddress;

    @Size(max = 40)
    @Column(name = "dispatch_channel", length = 40)
    private String dispatchChannel;

    @Size(max = 40)
    @Column(name = "dispatch_status", length = 40)
    private String dispatchStatus;

    @Size(max = 120)
    @Column(name = "dispatch_reference", length = 120)
    private String dispatchReference;

    @Column(name = "dispatched_at")
    private LocalDateTime dispatchedAt;

    @Column(name = "acknowledged_at")
    private LocalDateTime acknowledgedAt;

    @Builder.Default
    @Column(name = "controlled_substance", nullable = false)
    private boolean controlledSubstance = false;

    @Builder.Default
    @Column(name = "inpatient_order", nullable = false)
    private boolean inpatientOrder = false;

    /**
     * QA D757: the prescriber means the patient to take this order home. Only
     * a take-home order outlives the stay it was written on; every other order
     * of the stay is discontinued at discharge (V231).
     */
    @Builder.Default
    @Column(name = "take_home", nullable = false)
    private boolean takeHome = false;

    /**
     * K4-M3 rule (b): the prescriber's "sensitive" tick (V496). A ticked prescription is never offered to a
     * partner pharmacy by SMS, whatever its medicine: the patient takes the printed ordonnance. Set-only by
     * edit, like the other declared safeguards.
     */
    @Builder.Default
    @Column(name = "sms_sensitive", nullable = false)
    private boolean smsSensitive = false;

    @Builder.Default
    @Column(name = "allergies_reviewed", nullable = false)
    private boolean allergiesReviewed = false;

    @Builder.Default
    @Column(name = "interactions_reviewed", nullable = false)
    private boolean interactionsReviewed = false;

    @Builder.Default
    @Column(name = "contraindications_reviewed", nullable = false)
    private boolean contraindicationsReviewed = false;

    @Size(max = 1024)
    @Column(name = "override_reason", columnDefinition = "TEXT")
    @Convert(converter = EncryptedStringConverter.class)
    private String overrideReason;

    /**
     * QA R101-02 (review of #1671): what the override reason answered when it passed the route check: the
     * product, its form and the ordered route ({@code PrescriptionServiceImpl.routeAcknowledgementKey}).
     * A reason given for another alert, or for another product, form or route, does not pass the check
     * at the signature. Null when no route mismatch was overridden.
     */
    @Size(max = 160)
    @Column(name = "route_override_key", length = 160)
    private String routeOverrideKey;

    @Size(max = 40)
    @Column(name = "two_factor_method", length = 40)
    private String twoFactorMethod;

    @Size(max = 120)
    @Column(name = "two_factor_reference", length = 120)
    private String twoFactorReference;

    @Column(name = "two_factor_verified_at")
    private LocalDateTime twoFactorVerifiedAt;

    @Builder.Default
    @Column(name = "requires_cosign", nullable = false)
    private boolean requiresCosign = false;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "cosigned_by_staff_id",
        foreignKey = @ForeignKey(name = "fk_rx_cosign_staff"))
    private Staff cosignedBy;

    /* ── Pharmacist verification (Tier 2 item 33) ───────────────────────── */

    /**
     * When a pharmacist verified this prescription, or null if unverified.
     *
     * <p>Null covers two cases that are deliberately not distinguished:
     * never verified, and verified-then-invalidated by an edit. Both mean
     * the same thing to the nurse at the bedside — nobody has checked THIS
     * version of this prescription.
     *
     * <p>Cleared on every update. {@code updatePrescription} has no status
     * guard, so a SIGNED prescription's medication and dosage remain
     * mutable; a stamp that survived an edit would assert a check that never
     * happened, which is worse than no gate at all.
     */
    @Column(name = "pharmacist_verified_at")
    private LocalDateTime pharmacistVerifiedAt;

    /** The verifying pharmacist. Never the prescriber — self-verification is refused. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "pharmacist_verified_by",
        foreignKey = @ForeignKey(name = "fk_rx_pharmacist_verified_by"))
    private User pharmacistVerifiedBy;

    @Size(max = 1000)
    @Column(name = "pharmacist_verification_note", length = 1000)
    private String pharmacistVerificationNote;

    @Column(name = "cosigned_at")
    private LocalDateTime cosignedAt;

    /* ── Paediatric manual dose review (round 19, QA D1096, V253) ──────── */

    /**
     * The paediatric dose check could not give an automatic verdict (a child
     * under the item's manual-review age, or outside every weight band) and
     * asked for a pharmacist or physician review. Set from the decision-support
     * cards on every create, edit and signature; the order is not signed while
     * it is set and no review is recorded.
     */
    @Builder.Default
    @Column(name = "pediatric_dose_review_required", nullable = false)
    private boolean pediatricDoseReviewRequired = false;

    /** When the review was recorded; null while none is, and cleared by any edit of the order. */
    @Column(name = "pediatric_dose_reviewed_at")
    private LocalDateTime pediatricDoseReviewedAt;

    /**
     * CR-01 (provisional): when the prescriber signed this order as an urgent exception to the review
     * (V279). The review stays due, after the fact; any edit of the order clears this.
     */
    @Column(name = "pediatric_dose_urgent_exception_at")
    private LocalDateTime pediatricDoseUrgentExceptionAt;

    /** The reviewing pharmacist or physician. Never the prescriber, nor later the signer. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "pediatric_dose_reviewed_by",
        foreignKey = @ForeignKey(name = "fk_rx_pediatric_dose_reviewed_by"))
    private User pediatricDoseReviewedBy;

    /** Why the reviewer accepts the dose. Clinical narrative, encrypted like {@code withdrawalReason}. */
    @Size(max = 1000)
    @Column(name = "pediatric_dose_review_reason", columnDefinition = "TEXT")
    @Convert(converter = EncryptedStringConverter.class)
    private String pediatricDoseReviewReason;

    /* ── Allergy conflict prescriber review (Policy 4, V284) ─────────────── */

    /**
     * Policy 4 (user recommendation 2026-11-10, pending clinical approval): an allergy conflict found
     * after the signature is released only by an authorized prescriber's review, never by a nurse's or
     * a pharmacist's own reason. Null while no review is recorded.
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "allergy_review_decision", length = 20)
    private com.example.hms.enums.AllergyReviewDecision allergyReviewDecision;

    /**
     * The conflict the review answered (CurrentAllergyRecheck#reviewToken: the allergy state and the
     * order's drug, dose, route and frequency). A gate honours the review only while the current token
     * equals it, so any change of the allergy or the order needs a renewed review.
     */
    @Column(name = "allergy_review_token", length = 64)
    private String allergyReviewToken;

    /** The plan a CONTINUE decision sets (monitoring, premedication). Clinical narrative, encrypted. */
    @Size(max = 1000)
    @Column(name = "allergy_review_plan", columnDefinition = "TEXT")
    @Convert(converter = EncryptedStringConverter.class)
    private String allergyReviewPlan;

    /** The prescriber's clinical rationale. Clinical narrative, encrypted. */
    @Size(max = 1000)
    @Column(name = "allergy_review_rationale", columnDefinition = "TEXT")
    @Convert(converter = EncryptedStringConverter.class)
    private String allergyReviewRationale;

    @Column(name = "allergy_reviewed_at")
    private LocalDateTime allergyReviewedAt;

    /** The reviewing prescriber. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "allergy_reviewed_by",
        foreignKey = @ForeignKey(name = "fk_rx_allergy_reviewed_by"))
    private User allergyReviewedBy;

    /* ── Pharmacist clarification (pharmacy flow gap G5, V162) ──────────── */

    /**
     * The pharmacist's question about this order. Encrypted like {@code notes}:
     * it is clinical narrative ("dose exceeds the renal ceiling for this
     * patient"), not metadata. Null once nobody has asked, or before the
     * first request; kept after resolution so the answer reads in context.
     */
    @Size(max = 1000)
    @Column(name = "clarification_reason", columnDefinition = "TEXT")
    @Convert(converter = EncryptedStringConverter.class)
    private String clarificationReason;

    /**
     * QA D660: why a signed order was cancelled or discontinued. Mandatory on
     * that withdrawal, the only change a signed order still accepts. Clinical
     * narrative, so encrypted like {@code clarificationReason}.
     */
    @Size(max = 1000)
    @Column(name = "withdrawal_reason", columnDefinition = "TEXT")
    @Convert(converter = EncryptedStringConverter.class)
    private String withdrawalReason;

    @Column(name = "clarification_requested_at")
    private LocalDateTime clarificationRequestedAt;

    /** The asking pharmacist's user id; no FK, the V160 chart_restricted_by shape. */
    @Column(name = "clarification_requested_by_user_id")
    private java.util.UUID clarificationRequestedByUserId;

    @Size(max = 1000)
    @Column(name = "clarification_response", columnDefinition = "TEXT")
    @Convert(converter = EncryptedStringConverter.class)
    private String clarificationResponse;

    /** Null while a clarification is open; the pharmacist's cue that the answer is in. */
    @Column(name = "clarification_resolved_at")
    private LocalDateTime clarificationResolvedAt;

    @Column(name = "clarification_resolved_by_user_id")
    private java.util.UUID clarificationResolvedByUserId;

    /**
     * The status the order held when the pharmacist asked, restored when the
     * prescriber answers — so a PARTIALLY_FILLED or PENDING_STOCK order keeps
     * its progress (and its pending BACKORDER decision) instead of reverting
     * to SIGNED. Null on rows from before this column; those resolve to SIGNED.
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "clarification_previous_status", length = 40)
    private PrescriptionStatus clarificationPreviousStatus;

    /**
     * SHA-256 digest over the canonical signed content (P2 #16).
     *
     * <p>Before this, {@code SIGNED} was a status string and nothing more —
     * there was no digest, no signer and no timestamp anywhere on the
     * prescription, while lab results and lab orders both kept theirs. Null on a
     * SIGNED row means "signed before V118, unverifiable"; it is deliberately
     * not backfilled, because manufacturing evidence for a ceremony that never
     * happened is worse than recording that it is missing.
     */
    @Column(name = "signature_value", length = 128)
    private String signatureValue;

    @Column(name = "signature_algorithm", length = 32)
    private String signatureAlgorithm;

    @Column(name = "signed_at")
    private LocalDateTime signedAt;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "signed_by_staff_id",
        foreignKey = @ForeignKey(name = "fk_prescription_signed_by"))
    private Staff signedBy;

    @Size(max = 1024)
    @Column(name = "notes", columnDefinition = "TEXT")
    @Convert(converter = EncryptedStringConverter.class)
    private String notes;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 40)
    @Builder.Default
    private PrescriptionStatus status = PrescriptionStatus.DRAFT;

    /**
     * QA D1537 (round 40): the order was withdrawn (CANCELLED, DISCONTINUED) while it was still a
     * proposal (DRAFT, PENDING_SIGNATURE): it was never issued, and no reader shows it as a medicine the
     * patient took ({@code PrescriptionIssuance}). Written only by {@link #setStatus}, the one door
     * every withdrawal path goes through, from the status the order held before. V283 backfilled it
     * where the evidence was unambiguous; every other row is FALSE, which means shown.
     */
    @Column(name = "withdrawn_before_signing", nullable = false)
    @Builder.Default
    @Setter(lombok.AccessLevel.NONE)
    private boolean withdrawnBeforeSigning = false;

    /**
     * QA D1537 review: whether the status went through {@link #setStatus}, which derived the fact from
     * the status before. Only a row built otherwise (the builder, the all-args constructor) derives it
     * on insert. Not a column.
     */
    @jakarta.persistence.Transient
    @Builder.Default
    @Setter(lombok.AccessLevel.NONE)
    @lombok.Getter(lombok.AccessLevel.NONE)
    private boolean statusSetThroughSetter = false;

    /**
     * QA D1537 review: evidence that the order was issued whatever status it holds now: a signature
     * (time, signer or digest), a dispatch to a pharmacy, or a refill used. A signed order put back to a
     * proposal (the hole PrescriptionServiceImpl now refuses) and then withdrawn is never read as one
     * that was never issued. The dispense rows themselves are not on the entity; an order is dispensed
     * only after it was signed, so its signature stands for them.
     */
    private boolean carriesIssueEvidence() {
        return signedAt != null || signedBy != null || signatureValue != null || dispatchedAt != null
            || (refillsUsed != null && refillsUsed > 0);
    }

    /**
     * Sets the status, and with it whether a withdrawal came before any signature (QA D1537). A move to
     * a withdrawn status records whether the order was then still a proposal with no evidence it was
     * ever issued ({@link #carriesIssueEvidence}); a withdrawn order moved
     * on to another withdrawn status keeps what its withdrawal recorded; any other status clears it
     * (a signed or re-proposed order is not a withdrawn one).
     */
    public void setStatus(PrescriptionStatus status) {
        this.statusSetThroughSetter = true;
        PrescriptionStatus before = this.status;
        if (status != null && status.isWithdrawn()) {
            if (before == null || !before.isWithdrawn()) {
                this.withdrawnBeforeSigning = (before == null || before.isProposal()) && !carriesIssueEvidence();
            }
        } else {
            this.withdrawnBeforeSigning = false;
        }
        this.status = status;
    }

    @Builder.Default
    @ElementCollection(fetch = FetchType.LAZY)
    @CollectionTable(
        name = "prescription_instructions",
        schema = "clinical",
        joinColumns = @JoinColumn(name = "prescription_id",
            foreignKey = @ForeignKey(name = "fk_prescription_instruction_rx"))
    )
    @OrderColumn(name = "instruction_order")
    private List<PrescriptionInstruction> structuredInstructions = new ArrayList<>();

    @Builder.Default
    @ElementCollection(fetch = FetchType.LAZY)
    @CollectionTable(
        name = "prescription_alerts",
        schema = "clinical",
        joinColumns = @JoinColumn(name = "prescription_id",
            foreignKey = @ForeignKey(name = "fk_prescription_alert_rx"))
    )
    @OrderColumn(name = "alert_order")
    private List<PrescriptionAlert> alerts = new ArrayList<>();

    @Builder.Default
    @OneToMany(mappedBy = "prescription", cascade = CascadeType.ALL, orphanRemoval = true)
    private List<PrescriptionTransmission> transmissions = new ArrayList<>();

    @Version
    private Long version;

    /**
     * Detaches the order from the pharmacy it was sent to. Called when that
     * pharmacy refuses it, lets it time out, or does not deliver: the work
     * queue then groups the row under the in-house dispensary, and the
     * refusing partner stays on record in the routing decision.
     */
    public void clearPharmacy() {
        this.pharmacyId = null;
        this.pharmacyName = null;
        this.pharmacyContact = null;
        this.pharmacyAddress = null;
    }

    public void addTransmission(PrescriptionTransmission transmission) {
        if (transmission == null) {
            return;
        }
        transmissions.add(transmission);
        transmission.setPrescription(this);
    }

    /**
     * QA D1537 review: the builder and the all-args constructor write the status without
     * {@link #setStatus}. An order inserted already withdrawn had no status before it, so it was never
     * issued, unless it carries the evidence it was ({@link #carriesIssueEvidence}): the same rule as
     * the setter, applied on insert.
     */
    /**
     * Named apart from BaseEntity's callbacks (onCreate, onUpdate): a package-private method of the
     * same name here would override them, and createdAt/updatedAt would stop being stamped
     * ({@code EntityCallbackShadowingGuardTest}).
     */
    @PrePersist
    void prescriptionOnInsert() {
        deriveWithdrawalFactOnInsert();
        validate();
    }

    /** The insert half of the rule, on its own so it can be read and tested without the row's context checks. */
    public void deriveWithdrawalFactOnInsert() {
        if (!statusSetThroughSetter && status != null && status.isWithdrawn() && !withdrawnBeforeSigning
                && !carriesIssueEvidence()) {
            this.withdrawnBeforeSigning = true;
        }
    }

    @PreUpdate
    void prescriptionOnUpdate() {
        validate();
    }

    private void validate() {
        normalizeQuantities();
        normalizeStrings();
        validateContextIntegrity();
    }

    private void normalizeQuantities() {
        if (refillsAllowed != null && (refillsRemaining == null || refillsRemaining > refillsAllowed)) {
            refillsRemaining = refillsAllowed;
        }
        // Rows written before V114 load with a null here; the column is NOT NULL.
        if (refillsUsed == null) {
            refillsUsed = 0;
        }
    }

    private void normalizeStrings() {
        if (medicationName != null) medicationName = medicationName.trim();
        if (medicationDisplayName != null) medicationDisplayName = medicationDisplayName.trim();
        if (dosage != null) dosage = dosage.trim();
        if (frequency != null) frequency = frequency.trim();
        if (duration != null) duration = duration.trim();
        if (overrideReason != null) overrideReason = overrideReason.trim();
        if (dispatchChannel != null) dispatchChannel = dispatchChannel.trim();
        if (dispatchStatus != null) dispatchStatus = dispatchStatus.trim();
        if (twoFactorMethod != null) twoFactorMethod = twoFactorMethod.trim();
        if (twoFactorReference != null) twoFactorReference = twoFactorReference.trim();
    }

    private void validateContextIntegrity() {
        if (!doneByStaffOf(hospital)) {
            throw new IllegalStateException("Staff.hospital must match Prescription.hospital");
        }
        if (assignment == null || assignment.getHospital() == null
            || !Objects.equals(assignment.getHospital().getId(), hospital.getId())) {
            throw new IllegalStateException("Assignment.hospital must match Prescription.hospital");
        }
        if (encounter == null || encounter.getHospital() == null
            || !Objects.equals(encounter.getHospital().getId(), hospital.getId())) {
            throw new IllegalStateException("Encounter.hospital must match Prescription.hospital");
        }
        if (!Objects.equals(encounter.getPatient().getId(), patient.getId())) {
            throw new IllegalStateException("Encounter.patient must match Prescription.patient");
        }
        // QA D703/D736: a hospital stay is ordered on by any treating
        // prescriber of its hospital (the service checks who), not only the
        // doctor leading it. This invariant refused every one of them with a
        // 500 after the service had already allowed the order.
        if (encounter.getAdmissionId() == null
            && !Objects.equals(encounter.getStaff().getId(), staff.getId())
            // Review of #1788: the prescriber's own visit, under another of their staff records.
            && !com.example.hms.security.CallerIdentity.sameUser(encounter.getStaff(), staff)) {
            throw new IllegalStateException("Encounter.staff must match Prescription.staff");
        }
    }

    /**
     * QA D719: whether this prescription may be refilled at all. The status
     * gate alone answered yes for a completed IV morphine order. A controlled
     * substance is never refilled: it needs a new, signed prescription.
     * Single source for the patient's button, the request and the approval.
     */
    public boolean allowsRefill() {
        if (controlledSubstance) {
            return false;
        }
        return status == null || status.isRefillable();
    }

    @Override
    protected Staff whoDidIt() {
        return staff;
    }

    @Override
    protected BaseEntity whereItWasDone() {
        return hospital;
    }
}

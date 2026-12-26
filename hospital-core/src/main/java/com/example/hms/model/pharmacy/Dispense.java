package com.example.hms.model.pharmacy;

import com.example.hms.enums.DispenseStatus;
import com.example.hms.enums.DispenseVerificationStatus;
import com.example.hms.enums.ReadyCancelReason;
import com.example.hms.model.BaseEntity;
import com.example.hms.model.medication.MedicationCatalogItem;
import com.example.hms.model.Patient;
import com.example.hms.model.User;
import com.example.hms.model.Prescription;
import com.example.hms.security.EncryptedStringConverter;
import io.hypersistence.utils.hibernate.type.json.JsonBinaryType;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;
import org.hibernate.annotations.Type;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * Records each dispensing event from a hospital dispensary.
 * Tracks medication, quantity, substitution, and verification.
 */
@Entity
@Table(
    name = "dispenses",
    schema = "clinical",
    indexes = {
        @Index(name = "idx_disp_prescription", columnList = "prescription_id"),
        @Index(name = "idx_disp_patient", columnList = "patient_id"),
        @Index(name = "idx_disp_pharmacy", columnList = "pharmacy_id"),
        @Index(name = "idx_disp_status", columnList = "status"),
        @Index(name = "idx_disp_dispensed_at", columnList = "dispensed_at")
    }
)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@ToString(exclude = {"prescription", "patient", "pharmacy", "stockLot",
    "dispensedByUser", "verifiedByUser", "medicationCatalogItem", "preparedByUser"})
@EqualsAndHashCode(callSuper = true, onlyExplicitlyIncluded = true)
public class Dispense extends BaseEntity {

    @NotNull
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "prescription_id", nullable = false,
        foreignKey = @ForeignKey(name = "fk_disp_prescription"))
    private Prescription prescription;

    @NotNull
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "patient_id", nullable = false,
        foreignKey = @ForeignKey(name = "fk_disp_patient"))
    private Patient patient;

    @NotNull
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "pharmacy_id", nullable = false,
        foreignKey = @ForeignKey(name = "fk_disp_pharmacy"))
    private Pharmacy pharmacy;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "stock_lot_id",
        foreignKey = @ForeignKey(name = "fk_disp_lot"))
    private StockLot stockLot;

    @NotNull
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "dispensed_by", nullable = false,
        foreignKey = @ForeignKey(name = "fk_disp_dispensed_by"))
    private User dispensedByUser;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "verified_by",
        foreignKey = @ForeignKey(name = "fk_disp_verified_by"))
    private User verifiedByUser;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "medication_catalog_id",
        foreignKey = @ForeignKey(name = "fk_disp_medication"))
    private MedicationCatalogItem medicationCatalogItem;

    @NotBlank
    @Size(max = 255)
    @Column(name = "medication_name", nullable = false, length = 255)
    private String medicationName;

    @NotNull
    @Column(name = "quantity_requested", nullable = false, precision = 12, scale = 2)
    private BigDecimal quantityRequested;

    @NotNull
    @Column(name = "quantity_dispensed", nullable = false, precision = 12, scale = 2)
    private BigDecimal quantityDispensed;

    @Size(max = 60)
    @Column(name = "unit", length = 60)
    private String unit;

    /**
     * R116-P5-03 (V735): what this fill gives of an order written in packs (« 3 » « plaquette ») when the stock
     * counts units, so quantityDispensed is 30 tablets. The order's own count reads these; null on every other fill,
     * whose quantity is already in the order's unit.
     */
    @Column(name = "order_quantity", precision = 12, scale = 2)
    private BigDecimal orderQuantity;

    @Size(max = 60)
    @Column(name = "order_unit", length = 60)
    private String orderUnit;

    @Column(name = "substitution", nullable = false)
    @Builder.Default
    private boolean substitution = false;

    @Size(max = 500)
    @Column(name = "substitution_reason", length = 500)
    private String substitutionReason;

    @NotNull
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 30)
    @Builder.Default
    private DispenseStatus status = DispenseStatus.COMPLETED;

    @Size(max = 1000)
    @Column(name = "notes", columnDefinition = "TEXT")
    @Convert(converter = EncryptedStringConverter.class)
    private String notes;

    /**
     * When the fill was handed over. Null while the fill is prepared and
     * waiting for collection ({@link DispenseStatus#PENDING}, G15); the
     * one-step dispense keeps today's default of "now".
     */
    @Column(name = "dispensed_at")
    @Builder.Default
    private LocalDateTime dispensedAt = LocalDateTime.now();

    /* ── Ready for collection (G15, V178) ───────────────────────────────── */
    //
    // The partial unique index uq_disp_one_pending_per_rx (one PENDING row
    // per prescription) lives ONLY in V178: declared here as an @Index, H2
    // would build a FULL unique index on prescription_id.

    /** Who prepared the fill. Kept after hand-over overwrites dispensedBy. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "prepared_by",
        foreignKey = @ForeignKey(name = "fk_disp_prepared_by"))
    private User preparedByUser;

    /** Claim stamp of the single "still waiting" reminder SMS. */
    @Column(name = "ready_reminder_sent_at")
    private LocalDateTime readyReminderSentAt;

    /** Why a prepared fill was cancelled or voided. Null otherwise. */
    @Enumerated(EnumType.STRING)
    @Column(name = "cancel_reason", length = 40)
    private ReadyCancelReason cancelReason;

    /**
     * QA D1069 (V254): why the pharmacist cancelled a completed fill, in their
     * words. Mandatory on that cancel: it voids the payment and puts the stock
     * back. Null on every other row.
     */
    @Column(name = "cancel_note", length = 500)
    private String cancelNote;

    /**
     * Roadmap row 4 / T-68 — optional client-supplied idempotency key for
     * POST /pharmacy/dispense replay from the offline queue.
     *
     * <p>Generation contract (frontend):
     * {@code <userId>-<prescriptionId>-<isoTimestampWithNanos>} — stable
     * across retries of the same logical action, distinct across two
     * deliberate dispenses of the same prescription seconds apart.
     *
     * <p>Resolution contract (DispenseServiceImpl.createDispense):
     * if a row with this key already exists, the second POST returns the
     * existing record and skips every side-effect (stock decrement, audit,
     * SMS). Default {@code null} preserves today's behaviour for callers
     * that do not opt in.
     *
     * <p>Backed by V94 + a partial UNIQUE index ({@code uq_disp_idempotency_key})
     * so concurrent replays collide at the DB layer.
     */
    @Size(max = 64)
    @Column(name = "idempotency_key", length = 64, unique = true)
    private String idempotencyKey;

    /* ── Counter-side verification (Tier 2 item 34) ─────────────────────── */
    //
    // Mirrors the bedside five-rights columns on
    // MedicationAdministrationRecord, so the two steps of one medication
    // chain read the same way to anyone auditing them.

    /** Raw value scanned from the patient's wristband (the bare patient UUID). */
    @Size(max = 255)
    @Column(name = "patient_scan_value", length = 255)
    private String patientScanValue;

    /** Raw value scanned from the stock lot's printed label. */
    @Size(max = 255)
    @Column(name = "product_scan_value", length = 255)
    private String productScanValue;

    /** When the scan was performed. Null on the paper-fallback path. */
    @Column(name = "scan_verified_at")
    private LocalDateTime scanVerifiedAt;

    /**
     * NOT_VERIFIED is the honest default, not a failure: most sites in this
     * deployment have no scanner, and the server-side expiry and drug-match
     * checks run regardless of what this says.
     */
    @NotNull
    @Enumerated(EnumType.STRING)
    @Column(name = "verification_status", nullable = false, length = 20)
    @Builder.Default
    private DispenseVerificationStatus verificationStatus = DispenseVerificationStatus.NOT_VERIFIED;

    /**
     * JSON array of {@link com.example.hms.enums.DispenseCheck} names that
     * failed and were overridden. Null unless the status is OVERRIDDEN.
     */
    // The column is JSONB (V138): without the JSON binding, Hibernate binds a
    // VARCHAR and PostgreSQL refuses every INSERT of a dispense, null or not
    // ("column is of type jsonb but expression is of type character varying").
    // H2 never noticed; PreparedFillConcurrencyPostgresIT did. Same binding as
    // MedicationAdministrationRecord.fiveRightsOverrides.
    @Type(JsonBinaryType.class)
    @Column(name = "verification_overrides", columnDefinition = "JSONB")
    private String verificationOverrides;

    /** Why the pharmacist proceeded past a failed check. */
    @Size(max = 1024)
    @Column(name = "verification_override_reason", length = 1024)
    private String verificationOverrideReason;

    /**
     * QA D2675 (r65, V311): why this fill was handed over before it was paid ("à facturer": billed later, on the
     * stay's invoice for instance). Null on a fill paid, covered by a claim, or with nothing to pay.
     */
    @Size(max = 500)
    @Column(name = "billing_deferred_reason", length = 500)
    private String billingDeferredReason;

    /** QA D2675: who marked the fill « à facturer ». */
    @Column(name = "billing_deferred_by")
    private java.util.UUID billingDeferredBy;

    /** QA D2675: when the fill was marked « à facturer ». */
    @Column(name = "billing_deferred_at")
    private LocalDateTime billingDeferredAt;

    /**
     * Policy rule 6 (V345): the {@code DispenseBillingDeferral} this fill left on: an approved deferral, an urgency
     * override or the account of the open stay. Null on a fill marked « à facturer » before V345.
     */
    @Column(name = "billing_deferral_id")
    private java.util.UUID billingDeferralId;

    /** Policy rule 6 (V345): what this fill still owed when it left; a cancel gives it back to its deferral. */
    @Column(name = "billing_deferred_amount", precision = 12, scale = 2)
    private java.math.BigDecimal billingDeferredAmount;

    /**
     * QA R97-15 (V651): the share the patient's plan pays of this fill, as the counter counted it when the fill
     * left; null when it left on no plan share. A stored fact: the day's reconciliation reads it, whatever happens
     * to the coverage or to the claim afterwards. Written once, by {@code HandOverInsurerReceivable}.
     */
    @Column(name = "insurer_share_at_handover", precision = 12, scale = 2)
    private java.math.BigDecimal insurerShareAtHandOver;

    /** The insurer's share this fill left on, of {@code charge} at most; zero when it left on none. */
    public java.math.BigDecimal insurerShareLeftOn(java.math.BigDecimal charge) {
        if (insurerShareAtHandOver == null || charge == null) {
            return java.math.BigDecimal.ZERO;
        }
        return insurerShareAtHandOver.min(charge).max(java.math.BigDecimal.ZERO);
    }

    /**
     * Whether this fill left with money still due on a recorded basis: a deferral row (V345) or, before it, the
     * reason a pharmacist gave. An inpatient item carries a deferral and no reason.
     */
    public boolean leftOnDeferredBilling() {
        return billingDeferralId != null || billingDeferredReason != null;
    }
}

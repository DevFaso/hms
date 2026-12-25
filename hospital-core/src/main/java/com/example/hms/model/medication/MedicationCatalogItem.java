package com.example.hms.model.medication;

import com.example.hms.enums.MedicationCatalogVersionKind;
import com.example.hms.model.BaseEntity;
import com.example.hms.model.Hospital;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

/**
 * Normalized medication catalog item linked to Burkina's essential-medicines list.
 * Replaces free-text medication names with structured, searchable medication data.
 *
 * <p>Go-live D2 (V385): what prescribing and dispensing read (the fields marked {@link ApprovedContent}) changes
 * through an approved {@link MedicationCatalogVersion} and {@link MedicationCatalogApprovedWrite}, never in place:
 * {@code MedicationCatalogApprovedWriteGuardTest} fails on any other caller of their setters, and on a new field
 * that is not classified.
 */
@Entity
@Table(
    name = "medication_catalog_items",
    schema = "clinical",
    indexes = {
        @Index(name = "idx_med_catalog_name_fr", columnList = "name_fr"),
        @Index(name = "idx_med_catalog_generic", columnList = "generic_name"),
        @Index(name = "idx_med_catalog_atc", columnList = "atc_code"),
        @Index(name = "idx_med_catalog_hospital", columnList = "hospital_id"),
        @Index(name = "idx_med_catalog_active", columnList = "active")
    }
)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@ToString(exclude = {"hospital"})
@EqualsAndHashCode(callSuper = true, onlyExplicitlyIncluded = true)
public class MedicationCatalogItem extends BaseEntity {

    /** Internal code (formulary code). */
    @Size(max = 30)
    @Column(name = "code", length = 30)
    private String code;

    /** French name (primary display name). */
    @NotBlank
    @Size(max = 500)
    @Column(name = "name_fr", nullable = false, length = 500)
    @ApprovedContent(MedicationCatalogVersionKind.FORMULARY)
    private String nameFr;

    /** International Nonproprietary Name (INN) / generic name. */
    @NotBlank
    @Size(max = 500)
    @Column(name = "generic_name", nullable = false, length = 500)
    @ApprovedContent(MedicationCatalogVersionKind.FORMULARY)
    private String genericName;

    @Size(max = 500)
    @Column(name = "brand_name", length = 500)
    @ApprovedContent(MedicationCatalogVersionKind.FORMULARY)
    private String brandName;

    /** ATC (Anatomical Therapeutic Chemical) classification code. */
    @Size(max = 20)
    @Column(name = "atc_code", length = 20)
    @ApprovedContent(MedicationCatalogVersionKind.FORMULARY)
    private String atcCode;

    /** Dosage form (tablet, capsule, syrup, injection, etc.). */
    @Size(max = 100)
    @Column(length = 100)
    @ApprovedContent(MedicationCatalogVersionKind.FORMULARY)
    private String form;

    /** Strength value (e.g. "500", "250/125"). */
    @Size(max = 100)
    @Column(length = 100)
    @ApprovedContent(MedicationCatalogVersionKind.FORMULARY)
    private String strength;

    /** Strength unit (mg, ml, g, etc.). */
    @Size(max = 50)
    @Column(name = "strength_unit", length = 50)
    @ApprovedContent(MedicationCatalogVersionKind.FORMULARY)
    private String strengthUnit;

    /** Optional RxNorm crosswalk code. */
    @Size(max = 20)
    @Column(name = "rxnorm_code", length = 20)
    @ApprovedContent(MedicationCatalogVersionKind.FORMULARY)
    private String rxnormCode;

    /**
     * Optional ISMP "tall-man" lettering for confusable drug pairs
     * (e.g. {@code "predniSONE"} vs {@code "prednisoLONE"}). When present,
     * the medication-prescribe CDS hook service surfaces this in card
     * detail to disambiguate at authoring time. Added in V93.
     */
    @Size(max = 200)
    @Column(name = "tall_man_name", length = 200)
    @ApprovedContent(MedicationCatalogVersionKind.FORMULARY)
    private String tallManName;

    /** Route of administration (oral, IV, IM, topical, etc.). */
    @Size(max = 100)
    @Column(length = 100)
    @ApprovedContent(MedicationCatalogVersionKind.FORMULARY)
    private String route;

    /** Therapeutic category (antibiotic, analgesic, etc.). */
    @Size(max = 100)
    @Column(length = 100)
    private String category;

    /**
     * Pediatric weight-based dose ceiling consulted by the
     * {@code PediatricDoseRule} (see V63). Optional — when null, the rule
     * emits an advisory instead of a hard block.
     */
    @Column(name = "pediatric_max_dose_mg_per_kg", precision = 8, scale = 3)
    @ApprovedContent(MedicationCatalogVersionKind.DOSE_LIMIT)
    private java.math.BigDecimal pediatricMaxDoseMgPerKg;

    /* Round 18 (QA D935, V247): the rest of a real formulary's paediatric
       dosing. Per-dose and per-day maxima are soft stops (override with an
       audited reason); the absolute daily mg cap is a hard stop. */

    /** Usual maximum per day, mg/kg/day (soft stop). */
    @Column(name = "pediatric_max_daily_mg_per_kg", precision = 8, scale = 3)
    @ApprovedContent(MedicationCatalogVersionKind.DOSE_LIMIT)
    private java.math.BigDecimal pediatricMaxDailyMgPerKg;

    /** Absolute maximum per dose in mg, whatever the weight (soft stop). */
    @Column(name = "pediatric_max_single_dose_mg", precision = 10, scale = 3)
    @ApprovedContent(MedicationCatalogVersionKind.DOSE_LIMIT)
    private java.math.BigDecimal pediatricMaxSingleDoseMg;

    /** Absolute maximum per day in mg, whatever the weight (HARD stop). */
    @Column(name = "pediatric_max_daily_mg", precision = 10, scale = 3)
    @ApprovedContent(MedicationCatalogVersionKind.DOSE_LIMIT)
    private java.math.BigDecimal pediatricMaxDailyMg;

    /**
     * Below this age, in months, no automatic mg/kg verdict: the order needs a
     * manual pharmacist/physician review. Null means the default, 3 months.
     */
    @Column(name = "pediatric_manual_review_under_months")
    @ApprovedContent(MedicationCatalogVersionKind.DOSE_LIMIT)
    private Integer pediatricManualReviewUnderMonths;

    /** Weight bands replacing the mg/kg check (artemether-lumefantrine). */
    @jakarta.persistence.Convert(converter = com.example.hms.model.converter.PediatricWeightBandConverter.class)
    @Column(name = "pediatric_weight_bands", columnDefinition = "TEXT")
    @Builder.Default
    @ApprovedContent(MedicationCatalogVersionKind.DOSE_LIMIT)
    private java.util.List<PediatricWeightBand> pediatricWeightBands = new java.util.ArrayList<>();

    /** Where the paediatric limits come from (the published reference). */
    @Column(name = "pediatric_dose_source", length = 500)
    @ApprovedContent(MedicationCatalogVersionKind.DOSE_LIMIT)
    private String pediatricDoseSource;

    /** Default awaiting local approval, or approved by this hospital's pharmacy. */
    @jakarta.persistence.Enumerated(jakarta.persistence.EnumType.STRING)
    @Column(name = "pediatric_dose_status", length = 40)
    @ApprovedContent(MedicationCatalogVersionKind.DOSE_LIMIT)
    private com.example.hms.enums.PediatricDoseLimitStatus pediatricDoseStatus;

    /** The user who last set or approved the paediatric limits. */
    @Column(name = "pediatric_dose_reviewed_by")
    @ApprovedContent(MedicationCatalogVersionKind.DOSE_LIMIT)
    private java.util.UUID pediatricDoseReviewedBy;

    @Column(name = "pediatric_dose_reviewed_at")
    @ApprovedContent(MedicationCatalogVersionKind.DOSE_LIMIT)
    private java.time.LocalDateTime pediatricDoseReviewedAt;

    /** Whether this is on Burkina's essential medicines list. */
    @Column(name = "essential_list", nullable = false)
    @Builder.Default
    private boolean essentialList = false;

    /** Whether this is a controlled substance requiring dual-approval. */
    @Column(nullable = false)
    @Builder.Default
    @ApprovedContent(MedicationCatalogVersionKind.FORMULARY)
    private boolean controlled = false;

    /**
     * QA r117 (V779): whether the counter sells it freely or only against a recorded paper prescription.
     * Unclassified until a pharmacist says; never seeded.
     */
    @jakarta.persistence.Enumerated(jakarta.persistence.EnumType.STRING)
    @Column(name = "dispensing_class", nullable = false, length = 32)
    @Builder.Default
    @ApprovedContent(MedicationCatalogVersionKind.FORMULARY)
    private com.example.hms.enums.MedicationDispensingClass dispensingClass =
        com.example.hms.enums.MedicationDispensingClass.UNCLASSIFIED;

    /**
     * Policy 2026-11-20 (provisional): the sensitive category this medicine
     * reveals whatever visit prescribed it (an antiretroviral names HIV as
     * surely as the result does: Loi 030-2008, art. 14). NULL, the default,
     * means a prescription takes its category from its visit only. Never
     * seeded: which medicines carry one is each hospital's decision. A proxy
     * never reads a prescription of a tagged medicine ({@code ProxyRecordFilter}).
     */
    @jakarta.persistence.Enumerated(jakarta.persistence.EnumType.STRING)
    @Column(name = "sensitivity_category", length = 32)
    private com.example.hms.enums.SensitivityCategory sensitivityCategory;

    @Column(nullable = false)
    @Builder.Default
    @ApprovedContent(MedicationCatalogVersionKind.FORMULARY)
    private boolean active = true;

    @Column(columnDefinition = "TEXT")
    private String description;

    /**
     * Go-live D2 (V385): the number of the formulary version in force, approved by a second person
     * ({@link MedicationCatalogVersion}). Null: the entry predates the approval circuit, or was never through it.
     * It is « provisoire » and keeps working exactly as before.
     */
    @Column(name = "formulary_approved_version")
    @ApprovedContent(MedicationCatalogVersionKind.FORMULARY)
    private Integer formularyApprovedVersion;

    /** Go-live D2 (V385): the same for the dose limits. Null: limits no second person approved, « provisoires ». */
    @Column(name = "dose_limit_approved_version")
    @ApprovedContent(MedicationCatalogVersionKind.DOSE_LIMIT)
    private Integer doseLimitApprovedVersion;

    /**
     * Withdraws the entry from prescribing at once. The one change to approved content that waits for nobody: a
     * recalled medicine must not stay on the list until a second person is free. Putting it back is a version
     * like any other.
     */
    public void deactivate() {
        this.active = false;
    }

    /**
     * Owning hospital. Optional: {@code null} marks the entry as a
     * <strong>platform / global catalog entry</strong> visible to every
     * tenant — the intended representation of items on Burkina Faso's
     * Liste Nationale des Médicaments Essentiels (LNME). A non-null
     * hospital marks the entry as hospital-specific (an additional SKU
     * or local substitution that should not surface to other tenants).
     *
     * <p>Uniqueness is enforced at the DB level (migration V95) via two
     * partial unique indexes: one for global rows ({@code hospital_id
     * IS NULL}) on {@code code} alone, one for hospital-scoped rows on
     * {@code (hospital_id, code)}. The two scopes never shadow each
     * other.
     */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "hospital_id",
        foreignKey = @ForeignKey(name = "fk_med_catalog_hospital"))
    private Hospital hospital;
}

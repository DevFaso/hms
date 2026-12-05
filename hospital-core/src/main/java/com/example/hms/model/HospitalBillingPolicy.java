package com.example.hms.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

import java.util.UUID;

/**
 * Policy rules 1 and 6 (provisional, V345): the billing and dispensing choices a hospital may make for itself. One
 * row per hospital that changed a default; a hospital with no row uses the defaults, which are the rules of the
 * policy report.
 */
@Entity
@Table(
    name = "hospital_billing_policies",
    schema = "hospital",
    uniqueConstraints = @UniqueConstraint(name = "uk_hbpolicy_hospital", columnNames = "hospital_id")
)
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
@ToString
@EqualsAndHashCode(callSuper = true, onlyExplicitlyIncluded = true)
public class HospitalBillingPolicy extends BaseEntity {

    @Column(name = "hospital_id", nullable = false)
    private UUID hospitalId;

    /**
     * Rule 6: whether a planned, day-case, newborn, labour or transfer admission gets a consultation line by
     * default. False (the default): it is billed for its stay and the acts recorded, never for a consultation
     * nobody recorded.
     */
    @Column(name = "auto_consultation_on_planned_admission", nullable = false)
    @Builder.Default
    private boolean autoConsultationOnPlannedAdmission = false;

    /**
     * Rule 1: « prolongation exceptionnelle par le pharmacien ». Off; no behaviour is built behind it, and the
     * service refuses to turn it on until a legal text allows it.
     */
    @Column(name = "pharmacist_exceptional_renewal", nullable = false)
    @Builder.Default
    private boolean pharmacistExceptionalRenewal = false;

    /**
     * Owner decision 2026-12-05 (V510): the reasons a medicine refund may give, as a comma-separated list of
     * {@link com.example.hms.enums.MedicineRefundReason} names. Null: the default list. Read through
     * {@code RefundPolicy}, which always adds the reasons no hospital may switch off.
     */
    @Column(name = "medicine_refund_reasons", length = 200)
    private String medicineRefundReasons;

    /**
     * Owner decision 2026-12-05 (V510): the amount (whole francs CFA) above which only a hospital administrator
     * approves a refund. Null: the default, 50 000.
     */
    @Column(name = "refund_admin_threshold", precision = 12, scale = 2)
    private java.math.BigDecimal refundAdminThreshold;

    /**
     * Scorecard M6: the tax office the hospital is attached to. DGE and DME hospitals issue their certified invoices
     * (FEC) from their own approved billing unit, so what e-Keneya prints says it is not one.
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "tax_attachment", nullable = false, length = 16)
    @Builder.Default
    private com.example.hms.enums.TaxAttachment taxAttachment = com.example.hms.enums.TaxAttachment.UNKNOWN;

    @Column(name = "updated_by")
    private UUID updatedBy;

    /**
     * V511: the row version. Two saves made from the same copy cannot both land: the second is refused (409) and
     * its author reloads, so a setting one administrator just changed is never silently put back. Null until the
     * row is first written.
     */
    @jakarta.persistence.Version
    @Column(name = "version", nullable = false)
    private Long version;
}

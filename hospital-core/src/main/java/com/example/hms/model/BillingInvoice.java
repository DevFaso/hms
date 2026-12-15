package com.example.hms.model;

import com.example.hms.enums.InvoiceStatus;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;
import lombok.EqualsAndHashCode;
import org.springframework.data.annotation.CreatedBy;
import org.springframework.data.annotation.LastModifiedBy;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.Set;

@Entity
@Table(
    name = "billing_invoices",
    schema = "billing",
    uniqueConstraints = {
        @UniqueConstraint(name = "uk_bi_hospital_invoice_number", columnNames = {"hospital_id", "invoice_number"})
    },
    indexes = {
        @Index(name = "idx_bi_patient", columnList = "patient_id"),
        @Index(name = "idx_bi_hospital", columnList = "hospital_id")
    }
)
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
@ToString(exclude = {"patient", "hospital", "encounter", "invoiceItems", "creditedToInvoice", "createdByUser"})
@EqualsAndHashCode(callSuper = true, onlyExplicitlyIncluded = true)
public class BillingInvoice extends BaseEntity {

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "patient_id", nullable = false,
        foreignKey = @ForeignKey(name = "fk_bi_patient"))
    private Patient patient;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "hospital_id", nullable = false,
        foreignKey = @ForeignKey(name = "fk_bi_hospital"))
    private Hospital hospital;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "encounter_id",
        foreignKey = @ForeignKey(name = "fk_bi_encounter"))
    private Encounter encounter;

    @NotBlank
    @Column(name = "invoice_number", nullable = false, length = 50)
    private String invoiceNumber;

    @NotNull
    @Column(name = "invoice_date", nullable = false)
    private LocalDate invoiceDate;

    @NotNull
    @Column(name = "due_date", nullable = false)
    private LocalDate dueDate;

    @NotNull @DecimalMin("0.00") @Digits(integer = 10, fraction = 2)
    @Column(name = "total_amount", nullable = false, precision = 12, scale = 2)
    private BigDecimal totalAmount;

    @NotNull @DecimalMin("0.00") @Digits(integer = 10, fraction = 2)
    @Column(name = "amount_paid", nullable = false, precision = 12, scale = 2)
    private BigDecimal amountPaid;

    /**
     * Billing-money plan PR 8 (V307, QA D1900): what was handed back to the patient on refunds paid out. The amount
     * paid keeps every franc that came in; what is still to give back is {@code InvoiceBalance.refundDueOf}.
     */
    @Builder.Default
    @NotNull @DecimalMin("0.00") @Digits(integer = 10, fraction = 2)
    @Column(name = "amount_refunded", nullable = false, precision = 12, scale = 2)
    private BigDecimal amountRefunded = BigDecimal.ZERO;

    /**
     * Billing-money plan PR 7 (V306): what the payers owe on the invoice, the sum of its live shares
     * ({@code InvoicePayerShare} OPEN, CLAIMED or PAID). What the patient owes is {@code InvoiceBalance.dueOf}: the
     * total less this, less what the hospital holds. Set only by {@code InvoiceCoverageService}.
     */
    @Builder.Default
    @NotNull @DecimalMin("0.00") @Digits(integer = 10, fraction = 2)
    @Column(name = "payer_share_total", nullable = false, precision = 12, scale = 2)
    private BigDecimal payerShareTotal = BigDecimal.ZERO;

    @NotNull
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 30)
    private InvoiceStatus status;

    @Column(name = "notes", length = 2048)
    private String notes;

    /**
     * QA D1901: when the server wrote {@link #notes} (a checked-out visit's
     * draft, a birth's charge), its message code and arguments (V301), so
     * each reader sees it in their own language; {@link #notes} keeps the
     * French copy. Null for notes a person typed, which are shown as typed.
     */
    @Column(name = "notes_code", length = 120)
    private String notesCode;

    @Column(name = "notes_args", columnDefinition = "TEXT")
    private String notesArgs;

    @OneToMany(mappedBy = "billingInvoice",
        fetch = FetchType.LAZY,
        cascade = CascadeType.ALL,
        orphanRemoval = true)
    @Builder.Default

    // QA D2709: kept in the order the lines are added, so they are inserted (and dated) in that order: the
    // consultation first, then the visit's orders, as the charge sources post them.
    @jakarta.persistence.OrderBy("createdAt ASC, id ASC")
    private Set<InvoiceItem> invoiceItems = new java.util.LinkedHashSet<>();

    // Spring Data Auditing — ensure @EnableJpaAuditing + AuditorAware<UUID> bean exists
    @CreatedBy
    @Column(name = "created_by")
    private java.util.UUID createdBy;

    @LastModifiedBy
    @Column(name = "updated_by")
    private java.util.UUID updatedBy;

    /**
     * The key the portal sends with a create (QA D94): a retry or a double
     * submit carrying the same key returns the invoice already created.
     * Unique per hospital when present (V190).
     */
    @Column(name = "client_request_id")
    private java.util.UUID clientRequestId;

    /** QA D210: the paid copay taken at check-in, credited to the visit invoice once it is issued (V200). */
    @Builder.Default
    @Column(name = "check_in_copay", nullable = false)
    private boolean checkInCopay = false;

    /**
     * QA R97-38 (V654): TRUE on the invoice the delivery charge opens. It is raised on the visit of the
     * labour stay but is its own invoice, beside the visit invoice opened at checkout. Null otherwise.
     * Owner decision 2026-12-15 (one invoice per delivery episode): FALSE on a birth's draft that checkout took
     * the stay's lines onto; it is then the visit invoice, and the birth line still names its delivery.
     */
    @Column(name = "delivery_charge")
    private Boolean deliveryCharge;

    /**
     * An invoice that sits on a visit without being the visit invoice: the check-in copay (folded into the
     * visit invoice when that is issued) and the birth charge (QA R97-38). Every "has this visit been
     * invoiced" question skips these, so neither stops the visit invoice from being opened.
     */
    public boolean isBesideTheVisitInvoice() {
        return checkInCopay || Boolean.TRUE.equals(deliveryCharge);
    }

    /** QA D428: the visit invoice a folded check-in copay was credited to (V213). */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "credited_to_invoice_id", foreignKey = @ForeignKey(name = "fk_bi_credited_to"))
    private BillingInvoice creditedToInvoice;

    /** QA D428: the user who created the invoice, read through {@link #createdBy}. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "created_by", insertable = false, updatable = false)
    private User createdByUser;

    /**
     * QA D1069: why an issued invoice was cancelled, when and by whom (V251).
     * A staff cancellation requires the reason; a check-in copay folded into
     * its visit invoice is closed by {@link #creditedToInvoice} instead.
     */
    @Column(name = "cancel_reason", length = 500)
    private String cancelReason;

    /**
     * QA D1901: the code and arguments of a reason the server wrote (a copay
     * carried onto its visit invoice), V301; null for a reason a person typed.
     */
    @Column(name = "cancel_reason_code", length = 120)
    private String cancelReasonCode;

    @Column(name = "cancel_reason_args", columnDefinition = "TEXT")
    private String cancelReasonArgs;

    @Column(name = "cancelled_at")
    private java.time.LocalDateTime cancelledAt;

    @Column(name = "cancelled_by")
    private java.util.UUID cancelledBy;

    /* ---------- Helpers ---------- */

    public void addItem(InvoiceItem item) {
        item.setBillingInvoice(this);
        invoiceItems.add(item);
        recomputeTotals();
    }

    public void removeItem(InvoiceItem item) {
        invoiceItems.remove(item);
        item.setBillingInvoice(null);
        recomputeTotals();
    }

    /**
     * Total = sum of the lines held in memory. Used only by {@link #addItem}
     * and {@link #removeItem}; the service recomputes from the database
     * ({@code BillingInvoiceService.recomputeAndPersistTotals}), and the
     * lifecycle callbacks no longer call it (QA D72).
     */
    private void recomputeTotals() {
        BigDecimal sum = invoiceItems.stream()
            .map(BillingInvoice::lineTotal)
            .reduce(BigDecimal.ZERO, BigDecimal::add);
        totalAmount = sum.setScale(2, RoundingMode.HALF_UP);
        if (amountPaid == null) amountPaid = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        if (amountPaid.compareTo(BigDecimal.ZERO) == 0 && totalAmount.compareTo(BigDecimal.ZERO) > 0) {
            status = InvoiceStatus.DRAFT;
        } else if (amountPaid.compareTo(totalAmount) >= 0 && totalAmount.compareTo(BigDecimal.ZERO) > 0) {
            status = InvoiceStatus.PAID;
        } else if (status == null) {
            status = InvoiceStatus.DRAFT;
        }
    }

    private static BigDecimal lineTotal(InvoiceItem item) {
        if (item.getTotalPrice() != null) return item.getTotalPrice();
        if (item.getUnitPrice() != null && item.getQuantity() != null) {
            return item.getUnitPrice().multiply(BigDecimal.valueOf(item.getQuantity()));
        }
        return BigDecimal.ZERO;
    }

    @PrePersist
    public void prePersist() {
        if (invoiceDate == null) invoiceDate = LocalDate.now();
        if (dueDate == null)    dueDate = invoiceDate.plusDays(30);
        if (amountPaid == null) amountPaid = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        if (totalAmount == null) totalAmount = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        if (payerShareTotal == null) payerShareTotal = BigDecimal.ZERO; // PR 7
        if (status == null) status = InvoiceStatus.DRAFT;
        // QA D72: no recompute here. It summed the in-memory line collection,
        // which is empty on a create and unloaded on an update, so it wrote
        // 0.00 over every total. The service owns the total.
        if (dueDate.isBefore(invoiceDate)) {
            throw new IllegalStateException("dueDate cannot be before invoiceDate");
        }
    }

    @PreUpdate
    public void preUpdate() {
        if (dueDate.isBefore(invoiceDate)) {
            throw new IllegalStateException("dueDate cannot be before invoiceDate");
        }
    }
}

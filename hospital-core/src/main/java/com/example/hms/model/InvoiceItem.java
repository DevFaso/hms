package com.example.hms.model;

import com.example.hms.enums.PriceListCategory;
import com.example.hms.enums.InvoiceLinePriceSource;
import com.example.hms.enums.ItemCategory;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;
import lombok.EqualsAndHashCode;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;
import java.util.UUID;

// Only what changed is written: a pre-authorisation number recorded from the order at the same moment stays.
@org.hibernate.annotations.DynamicUpdate
@Entity
@Table(name = "invoice_items", schema = "billing",
    indexes = {
        @Index(name = "idx_item_invoice", columnList = "billing_invoice_id"),
        @Index(name = "idx_item_assignment", columnList = "assignment_id"),
        @Index(name = "idx_item_service", columnList = "related_service_id")
    }
)
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
@ToString(exclude = {"billingInvoice", "assignment", "relatedService"})
@EqualsAndHashCode(callSuper = true, onlyExplicitlyIncluded = true)
public class InvoiceItem extends BaseEntity {

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "billing_invoice_id", nullable = false,
        foreignKey = @ForeignKey(name = "fk_item_invoice"))
    private BillingInvoice billingInvoice;

    @NotBlank
    @Column(nullable = false, length = 255)
    private String itemDescription;

    /**
     * QA D1901: when the server wrote {@link #itemDescription} (the default
     * consultation, the bed days, a transfusion, a delivery), its message code
     * and arguments (V301), so each reader sees it in their own language;
     * {@link #itemDescription} keeps the French copy. Null for a line a person
     * typed or a hospital's own service name, shown as written.
     */
    @Column(name = "text_code", length = 120)
    private String textCode;

    @Column(name = "text_args", columnDefinition = "TEXT")
    private String textArgs;

    @NotNull @Positive
    @Column(nullable = false)
    private Integer quantity;

    @Builder.Default
    @NotNull
    @Enumerated(EnumType.STRING)
    @Column(name = "item_category", nullable = false, length = 50)
    private ItemCategory itemCategory = ItemCategory.GENERAL;

    @NotNull @DecimalMin("0.00") @Digits(integer = 10, fraction = 2)
    @Column(nullable = false, precision = 12, scale = 2)
    private BigDecimal unitPrice;

    @NotNull @DecimalMin("0.00") @Digits(integer = 10, fraction = 2)
    @Column(nullable = false, precision = 12, scale = 2)
    private BigDecimal totalPrice;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "assignment_id", nullable = false,
        foreignKey = @ForeignKey(name = "fk_item_assignment"))
    private UserRoleHospitalAssignment assignment;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "related_service_id",
        foreignKey = @ForeignKey(name = "fk_item_service"))
    private Treatment relatedService;

    /**
     * Billing-money plan PR 3 (V303): the price-list item and the version whose unit price this line copied when
     * it was posted. Plain ids (the FKs are in the schema): a later price never rewrites the line (D-4), and
     * nothing here loads the catalogue.
     */
    @Column(name = "price_list_item_id")
    private UUID priceListItemId;

    @Column(name = "price_list_price_id")
    private UUID priceListPriceId;

    /**
     * QA D3603 (r71, V365): what the line bills, as a payer plan's category rule sees it - IMAGING for an imaging
     * order, PROCEDURE, BED_DAY, ... - stamped when the line is posted and never changed by a price edit, so the
     * category rule applies however the line is priced (price list, service name, by hand, overridden). Null for a
     * line typed at the till; a line priced from the price list also reads its item's category.
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "coverage_category", length = 30)
    private PriceListCategory coverageCategory;

    /** Where {@link #unitPrice} came from. A line typed at the till is MANUAL. */
    @Builder.Default
    @NotNull
    @Enumerated(EnumType.STRING)
    @Column(name = "price_source", nullable = false, length = 20)
    private InvoiceLinePriceSource priceSource = InvoiceLinePriceSource.MANUAL;

    /** The tariff's unit price when a cashier overrode it on a draft line (D-2); null otherwise. */
    @Column(name = "tariff_unit_price", precision = 12, scale = 2)
    private BigDecimal tariffUnitPrice;

    /**
     * V744: a person typed this line at the till, rather than the server posting it. Set at its creation only: no later
     * edit of its price, reason or quantity changes who made it. False too for any line older than V744.
     */
    @Builder.Default
    @Column(name = "added_by_hand", nullable = false, updatable = false)
    private boolean addedByHand = false;

    /** The cashier's reason for that override, as typed. */
    @Column(name = "override_reason", length = 500)
    private String overrideReason;

    /** V756: why the quantity the server posted was last changed, as typed; never in place of the reason above. */
    @Column(name = "quantity_reason", length = 500)
    private String quantityReason;

    /**
     * Billing-money plan PR 7 (V306): the payer's part of this line under the invoice's live share ("Part
     * assureur"); 0 when the line is not covered. Set only by {@code InvoiceCoverageService}.
     */
    @Builder.Default
    @NotNull @DecimalMin("0.00") @Digits(integer = 10, fraction = 2)
    @Column(name = "payer_share_amount", nullable = false, precision = 12, scale = 2)
    private BigDecimal payerShareAmount = BigDecimal.ZERO;

    /**
     * Insurer claims plan PR 1 (V383): the clinical order this line was posted for at checkout (an imaging order, a
     * procedure order), so a pre-authorisation number recorded on the order later reaches the line. Both null for a
     * line typed at the till, or posted before V383. The type is a {@code BillableOrderType} name (the V383 CHECK
     * lists them), kept as text so the model does not depend on the billing service's registry.
     */
    @Column(name = "source_order_type", length = 30, updatable = false)
    private String sourceOrderType;

    @Column(name = "source_order_id", updatable = false)
    private UUID sourceOrderId;

    /**
     * Insurer claims plan PR 1 (V383, QA D3984): the insurer's pre-authorisation number for this act, copied from its
     * order or recorded on the line by the desk or billing; printed on the invoice and on the insurer-share list.
     */
    @Column(name = "pre_authorisation_number", length = 120)
    private String preAuthorisationNumber;

    /** Who recorded {@link #preAuthorisationNumber}; null when it was copied from the order at checkout. */
    @Column(name = "pre_authorisation_recorded_by")
    private UUID preAuthorisationRecordedBy;

    @Column(name = "pre_authorisation_recorded_at")
    private java.time.LocalDateTime preAuthorisationRecordedAt;

    /**
     * QA R116-P2-01 (V720): when the order this line bills ({@link #sourceOrderId}) was cancelled or voided while the
     * line stood on an invoice already issued. The issued invoice is never rewritten: the line keeps its amount and
     * this stamp shows billing it is owed a credit note, under the existing refund rules. Null otherwise; a draft's
     * line of a cancelled order is taken off instead ({@code CancelledOrderBilling}).
     */
    @Column(name = "source_order_cancelled_at")
    private java.time.LocalDateTime sourceOrderCancelledAt;

    /**
     * QA r127 (V826): the visit whose checkout counted this line as already billing its care, when the line stands
     * on an invoice that names no visit (billed and paid at the till beside the visit). Written once, by that
     * checkout: the line is then never counted for another visit, whose care would otherwise be left unbilled. Null
     * for every other line. A plain id: nothing is loaded through it and no amount depends on it.
     */
    @Column(name = "counted_for_encounter_id")
    private UUID countedForEncounterId;

    /**
     * QA D72: this ran on update only, so a NEW line reached the insert with
     * no total and bean validation refused it ("totalPrice must not be null").
     */
    @PrePersist
    @PreUpdate
    public void validateAndCalculate() {
        if (priceSource == null) {
            priceSource = InvoiceLinePriceSource.MANUAL;
        }
        if (payerShareAmount == null) {
            payerShareAmount = BigDecimal.ZERO;
        }
        // If linked to a service and unitPrice is not set, default from service
        if (relatedService != null && unitPrice == null) {
            unitPrice = relatedService.getPrice();
        }
        if (unitPrice == null || quantity == null) {
            throw new IllegalStateException("unitPrice and quantity are required");
        }
        totalPrice = unitPrice
            .multiply(BigDecimal.valueOf(quantity))
            .setScale(2, RoundingMode.HALF_UP);

        // Integrity: assignment/hospital must match invoice hospital
        if (billingInvoice == null || assignment == null || assignment.getHospital() == null
            || billingInvoice.getHospital() == null
            || !Objects.equals(assignment.getHospital().getId(), billingInvoice.getHospital().getId())) {
            throw new IllegalStateException("InvoiceItem.assignment.hospital must match invoice.hospital");
        }
        // If relatedService is set, its hospital must also match invoice hospital
        if (relatedService != null && relatedService.getHospital() != null
                && !Objects.equals(relatedService.getHospital().getId(), billingInvoice.getHospital().getId())) {
            throw new IllegalStateException("InvoiceItem.relatedService.hospital must match invoice.hospital");
        }
    }
}

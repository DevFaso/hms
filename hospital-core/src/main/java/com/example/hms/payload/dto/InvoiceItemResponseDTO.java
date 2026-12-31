package com.example.hms.payload.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;


@Builder
@Data
@AllArgsConstructor
@NoArgsConstructor
public class InvoiceItemResponseDTO {

    private UUID id;

    private UUID billingInvoiceId;

    private String itemDescription;

    private String itemCategory;
    /** Existing stored tariff category, for display only; never inferred from description or price. */
    private String coverageCategory;
    private String relatedServiceName;

    private Integer quantity;
    private BigDecimal unitPrice;
    private BigDecimal totalPrice;

    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    private String invoiceNumber;

    private UUID assignmentId;
    private String staffDisplay;

    private UUID relatedServiceId;

    /** Billing-money plan PR 3: where the unit price came from (TARIFF, SERVICE_NAME, MANUAL, UNPRICED, LEGACY). */
    private String priceSource;

    /** The price list's price for this line ("Prix de la grille"): the tariff, overridden or not; null otherwise. */
    private BigDecimal tariffUnitPrice;

    /** Why the tariff was overridden ("Prix modifié — motif"), as typed; null when it was not. */
    private String overrideReason;

    /** V756: why its quantity was last changed, as typed; null when it was not. */
    private String quantityReason;

    /**
     * QA D2434: what the payer pays on this line ("Part assureur"), from the coverage applied at issue; 0 when no
     * payer covers it. On a draft (QA D2437) it is the estimate of what the coverage would pay if the invoice were
     * issued now, and {@link #payerShareEstimated} is true.
     */
    private BigDecimal payerShareAmount;

    /** QA r125 (RT-B-03): what the line's credit notes in force took off it; null when none. */
    private BigDecimal creditedAmount;

    /**
     * QA D2434: the line total less its credit notes in force and less the payer's part ("Part patient"), before
     * payments.
     */
    private BigDecimal patientShareAmount;

    /** QA D2437: the payer's part is an estimate (a draft): it is fixed only when the invoice is issued. */
    private boolean payerShareEstimated;

    /** Insurer claims plan PR 1 (QA D3984): the insurer's pre-authorisation number of the act; null when none. */
    private String preAuthorisationNumber;
    private LocalDateTime preAuthorisationRecordedAt;
    /** The kind of order the line bills (IMAGING_ORDER, PROCEDURE_ORDER), when it was posted at checkout. */
    private String sourceOrderType;
    /**
     * QA R116-P2-01: when the order this line bills was cancelled after the invoice was issued; null otherwise. The
     * line keeps its amount: a credit note settles it.
     */
    private LocalDateTime sourceOrderCancelledAt;

    /**
     * Review of #1775: on a draft, the only consultation still billed for the whole episode. The cashier is warned
     * before removing it; nothing is refused.
     */
    private boolean lastConsultationOfEpisode;

    /** RT-H: what this answer shows, to send back with the write made from it ({@code InvoiceState}). */
    private String state;

    /** RT-H: whose bill it is, as a short value: the invoice on screen and its lines are read apart, and compared. */
    private String billedTo;

    /** V744: typed at the till; false for a line the server posted, whose quantity changes only with a reason. */
    private Boolean addedByHand;
}

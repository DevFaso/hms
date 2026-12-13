package com.example.hms.payload.dto.pharmacy;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * QA D2675 (r65): what a fill costs and how it is settled, read by the hand-over dialog. {@code due} is what the
 * patient still owes (charge less posted payments and live claims). {@code status}: NO_CHARGE (the
 * pharmacy documented the item as free of charge: nothing to collect), NOT_PRICED (QA D4181: the item has neither a
 * selling price nor a free-of-charge reason, and the fill cannot be handed over until it has one), PAID, COVERED (a
 * claim covers the rest), DEFERRED (« à facturer ») or UNPAID.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class DispensePaymentStatusDTO {
    private UUID dispenseId;
    private BigDecimal quantity;
    private String unit;
    private BigDecimal charge;
    private BigDecimal paid;
    private BigDecimal claimed;
    private BigDecimal due;
    private String status;
    private String billingDeferredReason;
    private LocalDateTime billingDeferredAt;
    /** Policy rule 6 (V345): an inpatient item: what is due goes on the account of the open stay, nobody approves. */
    private boolean onOpenStay;
    /**
     * QA D2931 (r66): why a claim sent for this fill does not cover it for the caller, when money is still due:
     * {@code OWN_VOUCHER} (the caller alone stands behind the claim: another person confirms it or hands over),
     * {@code NO_VOUCHER} (no money desk recorded it yet), or null.
     */
    private String claimCoverGap;
    /** QA D4181 (r81): PRICED, FREE or UNPRICED at the dispensing pharmacy ({@code FillPriceGate.Standing}). */
    private String priceStanding;
    /** QA D4181: on a FREE fill, the reason the pharmacy recorded on its inventory item. */
    private String freeOfChargeReason;
    /**
     * QA D4753 (r82): the insurer's share of the charge by the claim's rule (a live claim, the cover the fill left on,
     * or the patient's plan), known before any claim exists; zero when no plan covers the fill.
     */
    private BigDecimal insurerShare;
    /** QA D4753: the charge less {@link #insurerShare}: what the patient pays at the checkout. */
    private BigDecimal patientShare;
    /**
     * QA D4753: the patient's share less what was paid. QA R97-15: {@link #due} no longer counts the share the
     * patient's plan pays, so the two agree on an insured fill.
     */
    private BigDecimal patientDue;
    /**
     * QA R97-15: the insurer's share is owed and no claim asks for it yet (none, or only a refused one): the counter
     * offers to create the claim. {@link #patientId} and {@link #hospitalId} are what that claim names.
     */
    private boolean insurerClaimMissing;
    private UUID patientId;
    private UUID hospitalId;
}

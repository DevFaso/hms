package com.example.hms.payload.dto;

import com.example.hms.config.WholeIntegerDeserializer;
import com.example.hms.enums.ItemCategory;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import lombok.AllArgsConstructor;
import tools.jackson.databind.annotation.JsonDeserialize;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.util.UUID;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class InvoiceItemRequestDTO {

    private UUID id;

    /** Required on create; on update the line stays on its own invoice. QA D1300: named with the other fields. */
    @NotNull(groups = com.example.hms.validation.OnCreate.class, message = "{invoiceitem.invoiceRequired}")
    private UUID billingInvoiceId;

    @NotBlank
    @jakarta.validation.constraints.Size(max = 255)
    private String itemDescription;

    @NotNull
    @Min(1)
    // QA D657: 1.5 was silently stored as 1; a fraction is now refused.
    @JsonDeserialize(using = WholeIntegerDeserializer.class)
    private Integer quantity;

    @NotNull
    // QA D1483: too large and too precise are two reasons; the digit count only bounds what is parsed.
    @jakarta.validation.constraints.DecimalMax(value = "9999999999.99", message = "{billing.amount.tooLarge}")
    @Digits(integer = 30, fraction = 2, message = "{billing.payment.wholeAmountOnly}")
    @Positive
    private BigDecimal unitPrice;

    @NotNull
    private ItemCategory itemCategory;

    /** The staff member the line is for; defaults to the caller's assignment. */
    private UUID assignmentId;

    private UUID relatedServiceId;

    /**
     * Billing-money plan PR 3 (D-2): required when the line was priced from the price list and its unit price is
     * changed; kept on the line with the tariff's price, and audited.
     */
    @jakarta.validation.constraints.Size(max = 500)
    private String overrideReason;

    /**
     * QA D3980 (r77): the price-list item a line typed at the till bills (create only). The line takes the item's act
     * and category, so the patient's plan applies its rules to it (an excluded act is never claimed), and the price in
     * force that day; a different price is an override (reason, billing roles). A line with no item has no act or
     * category a plan can read and is never claimed from an insurer: the patient pays it.
     */
    private UUID priceListItemId;

    /**
     * RT-H: the state the reads answered ({@code InvoiceState}), as the cashier had it on screen. The write is refused
     * (409) when it no longer matches. The invoice's when a line is added, the line's own when it is edited.
     */
    @jakarta.validation.constraints.Size(max = 64)
    private String seenState;
}

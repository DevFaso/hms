package com.example.hms.payload.dto.pharmacy;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@JsonInclude(JsonInclude.Include.NON_NULL)
public class PharmacyPaymentResponseDTO {

    private UUID id;
    /**
     * QA D1032: the readable receipt number printed on the receipt,
     * {@code CODE-PH-YYYY-000001} (the payment's rank among the hospital's
     * pharmacy payments of that year), never a slice of the payment id.
     */
    private String receiptNumber;
    private UUID dispenseId;
    private UUID patientId;
    private UUID hospitalId;
    private String paymentMethod;
    private BigDecimal amount;
    private String currency;
    private String referenceNumber;
    /** Billing plan PR 9: ORANGE_MONEY / MOOV_MONEY / AUTRE; null when not stated or not Mobile Money. */
    private String mobileMoneyOperator;
    private UUID receivedBy;
    private String notes;
    /** QA D404: POSTED, or VOIDED when the dispense was cancelled. */
    private String status;
    private LocalDateTime voidedAt;
    private String voidReason;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    /** QA D2310: the receipt's lines; on the checkout's answer and a single payment read, not on lists. */
    private PharmacyReceiptDetailsDTO receipt;

    /**
     * QA D6204 (r94), scorecard M6: the tax office of the hospital the money was taken at, so the printed receipt
     * carries the same notice as the invoice and the hospital receipt (« Document de gestion », or « not a
     * certified invoice » for the DGE and the DME). Set on a receipt read; null on a plain list row.
     */
    private com.example.hms.enums.TaxAttachment taxAttachment;

    /**
     * QA r126 A-12 / r127 A-19: what the payment was for and where (the patient's own list showed « amount and
     * method only »): the medicine handed over, set on the patient's own list only (the staff lists sit beside
     * the fill itself), and the hospital whose pharmacy took the money, named wherever its id is.
     */
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private String medicationName;
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private String hospitalName;
}

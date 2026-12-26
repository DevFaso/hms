package com.example.hms.payload.dto.pharmacy;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@JsonInclude(JsonInclude.Include.NON_NULL)
public class PharmacySaleResponseDTO {

    private UUID id;
    /** QA D4186 (r81): the readable receipt number; null on a sale recorded before it was allocated. */
    private String receiptNumber;
    private UUID pharmacyId;
    private String pharmacyName;
    private UUID hospitalId;
    private UUID patientId;
    private UUID soldByUserId;
    private LocalDateTime saleDate;
    private String paymentMethod;
    private BigDecimal totalAmount;
    private String currency;
    private String referenceNumber;
    /** Billing plan PR 9: ORANGE_MONEY / MOOV_MONEY / AUTRE; null when not stated or not Mobile Money. */
    private String mobileMoneyOperator;
    private String status;
    private String notes;
    /** QA r117: the paper prescription the sale was made against (prescriber, date, facility or licence). */
    private String paperPrescriberName;
    private java.time.LocalDate paperPrescriptionDate;
    private String paperPrescriberReference;
    private List<SaleLineResponseDTO> lines;

    /**
     * QA D6204 (r94), scorecard M6: the tax office of the hospital the money was taken at, so the printed receipt
     * carries the same notice as the invoice and the hospital receipt (« Document de gestion », or « not a
     * certified invoice » for the DGE and the DME). Set on a receipt read; null on a plain list row.
     */
    private com.example.hms.enums.TaxAttachment taxAttachment;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}

package com.example.hms.payload.dto.pharmacy;

import com.example.hms.enums.PharmacyPaymentMethod;
import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.List;
import java.util.UUID;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@JsonInclude(JsonInclude.Include.NON_NULL)
public class PharmacySaleRequestDTO {

    @NotNull(message = "{pharmacySale.pharmacyId.required}")
    private UUID pharmacyId;

    @NotNull(message = "{department.hospital.required}")
    private UUID hospitalId;

    /** Nullable: anonymous walk-in sales are permitted. */
    private UUID patientId;

    @NotNull(message = "{pharmacySale.paymentMethod.required}")
    private PharmacyPaymentMethod paymentMethod;

    @Size(max = 10)
    private String currency;

    @Size(max = 120)
    @com.example.hms.validation.NoCardNumber
    private String referenceNumber;

    /**
     * Billing plan PR 9: Orange Money, Moov Money or another operator. Required
     * when the method is MOBILE_MONEY (manual entry, no operator integration).
     */
    private com.example.hms.enums.MobileMoneyOperator mobileMoneyOperator;

    @Size(max = 1000)
    @com.example.hms.validation.NoCardNumber
    private String notes;

    /**
     * Billing plan PR 11 (QA D2430): the key the portal generates once per payment dialog and
     * sends again on a retry. A request carrying a key already recorded at this hospital answers
     * with that payment instead of recording a second one. Optional: without it nothing changes.
     */
    private java.util.UUID clientRequestId;

    /**
     * QA r117 (provisional rule): the paper prescription the sale is made against: who prescribed. Required, with
     * {@link #paperPrescriptionDate}, when a line is a prescription-only medicine; optional otherwise. One paper
     * prescription per sale.
     */
    @Size(max = 200)
    @com.example.hms.validation.NoCardNumber
    private String paperPrescriberName;

    /** QA r117: the date written on the paper prescription; never in the future. */
    private java.time.LocalDate paperPrescriptionDate;

    /** QA r117: the prescriber's facility or licence number, when the prescription shows one. Optional. */
    @Size(max = 120)
    @com.example.hms.validation.NoCardNumber
    private String paperPrescriberReference;

    @Valid
    @NotEmpty(message = "{pharmacySale.lines.required}")
    private List<SaleLineRequestDTO> lines;
}

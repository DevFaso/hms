package com.example.hms.payload.dto.pharmacy;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Builder;
import lombok.Getter;

import java.math.BigDecimal;

/**
 * QA D2310: what a pharmacy receipt prints beyond the payment itself. The receipt showed a medication name,
 * a patient name, a method and a total: no quantity, no unit price, no record number, no cashier and no
 * pharmacy to go back to. Every line here is read on the server from the payment's own dispense, patient,
 * pharmacy and cashier, so the receipt never depends on what the checkout screen still holds.
 *
 * <p>The price lines ({@link #unitPrice}, {@link #lineTotal}, {@link #insurerShare}) are the prices kept on the
 * payment when it was taken (QA D4186, V421), on the first answer and on every later read alike. A payment
 * recorded before they were kept has none on a later read: today's list price is never printed beside
 * yesterday's total.
 */
@Getter
@Builder
@JsonInclude(JsonInclude.Include.NON_NULL)
public class PharmacyReceiptDetailsDTO {

    private final String medicationName;
    /**
     * R117-D-12: the prescribed product this fill was given in place of (a recorded substitution); absent for any
     * other fill. {@link #medicationName} is the product handed over.
     */
    private final String substitutedFor;
    private final BigDecimal quantity;
    private final String unit;
    /**
     * The price of one {@link #unit} as printed: {@link #quantity} × this is {@link #lineTotal} (RT-B-02: a fill
     * recorded in packs prints the price of one pack, not of one of the units the stock counts since).
     */
    private final BigDecimal unitPrice;
    private final BigDecimal lineTotal;
    /** What the insurer bears of the line; absent when the patient pays it all. */
    private final BigDecimal insurerShare;
    /**
     * QA D5040 (r83): what the patient had already paid on the fill before this payment (a top-up after the claim
     * was rejected); absent when nothing.
     */
    private final BigDecimal previouslyPaid;

    /** The patient's record number at the hospital that took the payment. */
    private final String patientMrn;

    /** Who took the money: the cashier of record, never assumed to be the pharmacist. */
    private final String cashierName;

    private final String pharmacyName;
    private final String pharmacyAddress;
    private final String pharmacyPhone;

    /** QA D4186 (r81): the patient, read from the payment, so a receipt reopened later still names them. */
    private final String patientName;
    private final java.time.LocalDate patientDateOfBirth;

    /**
     * QA D4186: true when this is a later read of a payment already answered (the history, a reprint): the
     * receipt is then marked « Duplicata ». False on the answer to the payment being recorded.
     */
    private final boolean duplicate;
}

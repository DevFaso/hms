package com.example.hms.payload.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.util.List;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class BillingInvoiceResponseDTO {

    private String id;

    /** Scorecard M6: the hospital's tax attachment; the screen prints the matching « not a certified invoice » notice. */
    private com.example.hms.enums.TaxAttachment taxAttachment;

    // Patient
    private String patientId;
    private String patientFullName;
    private String patientEmail;
    private String patientPhone;

    // Hospital
    private String hospitalName;
    private String hospitalCode;
    private String hospitalAddress;

    // Encounter
    /** The encounter's code, which the edit form sends back as encounterReference (QA D148). */
    private String encounterCode;
    private String encounterType;
    private String encounterStatus;
    private String encounterDate;
    private String encounterTime;

    // Auditing (optional)
    private String createdByName;

    /** QA D428: the visit invoice a folded check-in copay was credited to. */
    private String creditedToInvoiceNumber;

    /** QA D936: a copay taken at check-in, credited to the visit invoice once one is issued. */
    private boolean checkInCopay;

    /**
     * QA D421: what the patient has declared and staff have not confirmed
     * yet. Set on the patient portal's reads; it counts against the balance.
     */
    private BigDecimal pendingDeclaredAmount;

    // Invoice
    private String invoiceNumber;
    private String invoiceDate;
    private String dueDate;
    private BigDecimal totalAmount;
    private BigDecimal amountPaid;
    private BigDecimal balanceDue; // InvoiceBalance.dueOf: the patient's share less what the hospital holds
    /** QA D1466: the amount paid above the total, owed back to the patient (a copay above the visit total). */
    private BigDecimal refundDue;
    /** Billing-money plan PR 8 (QA D1900): what refunds already handed back to the patient. */
    private BigDecimal amountRefunded;

    // Insurance Information
    private List<PatientInsuranceSummaryDTO> patientInsurances;
    /** Billing-money plan PR 7: what the payers owe on the invoice ("Part assureur"); 0 when no payer covers it. */
    private BigDecimal insuranceCoverageAmount;
    /** Billing-money plan PR 7: the patient's share of the bill before payments ("Part patient"). */
    private BigDecimal patientResponsibilityAmount;
    /**
     * QA D2437: on a draft, in its detail and in the invoice search, what the patient's coverage would pay if it were
     * issued now (an estimate, fixed at issue); null on an issued invoice, and when no coverage applies.
     */
    private BigDecimal estimatedInsuranceCoverageAmount;

    /** RT-H: on the detail, what it shows, to send back with the write made from it ({@code InvoiceState}). */
    private String state;

    /** RT-H: whose bill it is, as a short value: the invoice on screen and its lines are read apart, and compared. */
    private String billedTo;
    /**
     * QA r117 M-09: on the detail of an invoice still due, the patient's insurer when its coverage has no plan, so
     * nothing is asked of it and the patient pays everything; null otherwise and on lists.
     */
    private String insurerWithoutPlan;
    /**
     * Billing-money plan PR 7: the payers' shares, oldest first, with their status and, for a rejected one, the
     * payer's reason. Filled on the invoice detail (staff and patient); null on lists.
     */
    private List<com.example.hms.payload.dto.billing.InvoicePayerShareDTO> payerShares;

    // Timestamps
    private String createdAt;
    private String updatedAt;

    private String status;
    /**
     * QA r129 B-07: the status is PAID only because credit notes took the whole bill off, and nothing was ever
     * paid: the screens write "fully credited", not "paid" ({@code InvoiceBalance.fullyCreditedOf}).
     */
    private boolean fullyCredited;
    private String notes;

    /** QA D1069: why, and when (ISO, server time), a cancelled invoice was cancelled. */
    private String cancelReason;
    private String cancelledAt;

    /**
     * QA r128: set only on the answer to a cancellation, or to a credit note that takes acts off, of care a
     * checkout had counted for a closed visit: the codes of those visits. The screen tells the cashier to check
     * that the care is still billed; the system checks nothing more and bills nothing.
     */
    private java.util.List<String> countedCareVisits;

    // Optional alias
    private String patientName;
}

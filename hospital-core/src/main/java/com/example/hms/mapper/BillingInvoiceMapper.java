package com.example.hms.mapper;

import com.example.hms.model.BillingInvoice;
import com.example.hms.model.Encounter;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientInsurance;
import com.example.hms.payload.dto.BillingInvoiceRequestDTO;
import com.example.hms.payload.dto.BillingInvoiceResponseDTO;
import com.example.hms.payload.dto.PatientInsuranceSummaryDTO;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.List;

@Component
public class BillingInvoiceMapper {

    /** Scorecard M6: where the hospital's tax attachment is read from; null in a mapper built by hand. */
    private com.example.hms.service.billing.HospitalBillingPolicyService billingPolicy;

    @org.springframework.beans.factory.annotation.Autowired
    void setBillingPolicy(com.example.hms.service.billing.HospitalBillingPolicyService billingPolicy) {
        this.billingPolicy = billingPolicy;
    }

    /** QA r129 B-07: the adjustments ledger, read for a settled invoice nobody paid; null in a mapper built by hand. */
    private com.example.hms.repository.InvoiceAdjustmentRepository adjustments;

    @org.springframework.beans.factory.annotation.Autowired
    void setAdjustments(com.example.hms.repository.InvoiceAdjustmentRepository adjustments) {
        this.adjustments = adjustments;
    }

    /**
     * QA r129 B-07: whether credit notes took the whole bill off with nothing ever paid. The ledger is read only
     * for a PAID invoice of zero with no money received, so a list pays nothing for its other rows.
     */
    private boolean fullyCredited(BillingInvoice invoice) {
        if (adjustments == null || invoice.getId() == null
                || !com.example.hms.utility.InvoiceBalance.settledWithNothingPaid(invoice)) {
            return false;
        }
        return com.example.hms.utility.InvoiceBalance.fullyCreditedOf(invoice,
            adjustments.findByInvoice_IdAndReversedAtIsNullOrderByCreatedAtAsc(invoice.getId()));
    }

    public BillingInvoiceResponseDTO toBillingInvoiceResponseDTO(BillingInvoice invoice) {
        return toBillingInvoiceResponseDTO(invoice, hospitalId -> billingPolicy.taxAttachment(hospitalId));
    }

    /**
     * Busy screens: the mapping of a list of invoices. Each invoice is mapped as
     * {@link #toBillingInvoiceResponseDTO(BillingInvoice)} maps it, but its hospital's tax attachment is
     * read once per hospital of the list instead of once per invoice (a statement a row: 25 000 for the
     * overdue list of a busy hospital). Use a new function for each list.
     */
    public java.util.function.Function<BillingInvoice, BillingInvoiceResponseDTO> listMapping() {
        java.util.Map<java.util.UUID, com.example.hms.enums.TaxAttachment> byHospital = new java.util.HashMap<>();
        return invoice -> toBillingInvoiceResponseDTO(invoice,
            hospitalId -> byHospital.computeIfAbsent(hospitalId, id -> billingPolicy.taxAttachment(id)));
    }

    private BillingInvoiceResponseDTO toBillingInvoiceResponseDTO(
            BillingInvoice invoice,
            java.util.function.Function<java.util.UUID, com.example.hms.enums.TaxAttachment> taxAttachment) {
        if (invoice == null) return null;

        BillingInvoiceResponseDTO dto = new BillingInvoiceResponseDTO();
        dto.setId(invoice.getId() != null ? invoice.getId().toString() : null);
        // Scorecard M6: the screen prints « not a certified invoice » from this, as the PDF does.
        dto.setTaxAttachment(billingPolicy != null && invoice.getHospital() != null
            ? taxAttachment.apply(invoice.getHospital().getId())
            : com.example.hms.enums.TaxAttachment.UNKNOWN);

        // Patient info
        populatePatientInfo(dto, invoice.getPatient(),
            invoice.getHospital() != null ? invoice.getHospital().getId() : null);

        // Hospital info
        populateHospitalInfo(dto, invoice.getHospital());

        // Encounter info
        populateEncounterInfo(dto, invoice.getEncounter());

        // Invoice details
        populateInvoiceDetails(dto, invoice);

        return dto;
    }

    private void populatePatientInfo(BillingInvoiceResponseDTO dto, Patient patient, java.util.UUID invoiceHospitalId) {
        if (patient == null) return;

        String fullName = buildPatientName(patient);
        dto.setPatientId(patient.getId() != null ? patient.getId().toString() : null);
        dto.setPatientFullName(fullName);
        dto.setPatientName(fullName);
        dto.setPatientEmail(patient.getEmail());
        try {
            dto.setPatientPhone(patient.getPhoneNumberPrimary());
        } catch (RuntimeException ignored) {
            dto.setPatientPhone(null);
        }

        // Insurance information
        // QA D1651 class: only the coverage the invoice's hospital holds, plus
        // legacy rows tagged to no hospital; never another hospital's policy.
        if (patient.getPatientInsurances() != null && !patient.getPatientInsurances().isEmpty()) {
            List<PatientInsuranceSummaryDTO> insuranceSummaries = patient.getPatientInsurances().stream()
                .filter(insurance -> insurance.isVisibleAt(invoiceHospitalId))
                .map(this::toPatientInsuranceSummaryDTO)
                .toList();
            dto.setPatientInsurances(insuranceSummaries);
        }
    }

    private void populateHospitalInfo(BillingInvoiceResponseDTO dto, Hospital hospital) {
        if (hospital == null) return;

        dto.setHospitalName(hospital.getName());
        dto.setHospitalCode(hospital.getCode());
        dto.setHospitalAddress(hospital.getAddress());
    }

    private void populateEncounterInfo(BillingInvoiceResponseDTO dto, Encounter encounter) {
        if (encounter == null) return;

        dto.setEncounterCode(encounter.getCode());
        // QA D1421: never Encounter.notes (nursing text, diagnoses), for any reader. A visit is
        // named on an invoice by its type and date, below. Guard: ReceptionistClinicalReadGuardTest.
        dto.setEncounterType(encounter.getEncounterType() != null ? encounter.getEncounterType().name() : null);
        dto.setEncounterStatus(encounter.getStatus() != null ? encounter.getStatus().name() : null);
        dto.setEncounterDate(encounter.getEncounterDate() != null ? encounter.getEncounterDate().toString() : null);
        dto.setEncounterTime(encounter.getEncounterDate() != null ? encounter.getEncounterDate().toLocalTime().toString() : null);
    }

    private void populateInvoiceDetails(BillingInvoiceResponseDTO dto, BillingInvoice invoice) {
        dto.setInvoiceNumber(invoice.getInvoiceNumber());
        // QA D936: the form tells the clerk which paid copays are still standing.
        dto.setCheckInCopay(invoice.isCheckInCopay());
        // QA D428: a folded check-in copay names the invoice it went to.
        if (invoice.getCreditedToInvoice() != null) {
            dto.setCreditedToInvoiceNumber(invoice.getCreditedToInvoice().getInvoiceNumber());
        }
        // QA D428: who created it, when the creator is on file.
        dto.setCreatedByName(creatorName(invoice.getCreatedByUser()));
        dto.setInvoiceDate(invoice.getInvoiceDate() != null ? invoice.getInvoiceDate().toString() : null);
        dto.setDueDate(invoice.getDueDate() != null ? invoice.getDueDate().toString() : null);
        dto.setTotalAmount(invoice.getTotalAmount());
        dto.setAmountPaid(invoice.getAmountPaid());

        // QA D202 / D1104: one rule for the balance, shared with the invoice PDF:
        // a cancelled invoice is owed by nobody, whatever was billed on it.
        BigDecimal balanceDue = com.example.hms.utility.InvoiceBalance.dueOf(invoice);
        dto.setBalanceDue(balanceDue);
        // QA D1466: a copay above the visit total leaves money owed back.
        dto.setRefundDue(com.example.hms.utility.InvoiceBalance.refundDueOf(invoice));
        // Billing-money plan PR 8: what was already handed back, shown with the refund history.
        dto.setAmountRefunded(invoice.getAmountRefunded() != null ? invoice.getAmountRefunded() : BigDecimal.ZERO);

        // Billing-money plan PR 7: the real split of the bill, from the payer shares applied when it was issued
        // (they were hard-coded zeros): what the payers owe, and the patient's share before payments.
        dto.setInsuranceCoverageAmount(com.example.hms.utility.InvoiceBalance.payerShareOf(invoice));
        dto.setPatientResponsibilityAmount(com.example.hms.utility.InvoiceBalance.patientShareOf(invoice));

        dto.setStatus(invoice.getStatus() != null ? invoice.getStatus().name() : null);
        dto.setFullyCredited(fullyCredited(invoice));
        // QA D1901: server-written notes and reasons in the reader's language
        // (Accept-Language); what a person typed is shown as typed.
        dto.setNotes(com.example.hms.service.billing.BillingTextRenderer.render(invoice.getNotesCode(), invoice.getNotesArgs(),
            invoice.getNotes()));
        dto.setCancelReason(com.example.hms.service.billing.BillingTextRenderer.render(invoice.getCancelReasonCode(),
            invoice.getCancelReasonArgs(), invoice.getCancelReason()));
        dto.setCancelledAt(invoice.getCancelledAt() != null ? invoice.getCancelledAt().toString() : null);
        dto.setCreatedAt(invoice.getCreatedAt() != null ? invoice.getCreatedAt().toString() : null);
        dto.setUpdatedAt(invoice.getUpdatedAt() != null ? invoice.getUpdatedAt().toString() : null);
    }

    private PatientInsuranceSummaryDTO toPatientInsuranceSummaryDTO(PatientInsurance insurance) {
        if (insurance == null) return null;

        return PatientInsuranceSummaryDTO.builder()
            .id(insurance.getId() != null ? insurance.getId().toString() : null)
            .providerName(insurance.getProviderName())
            .policyNumber(insurance.getPolicyNumber())
            .groupNumber(insurance.getGroupNumber())
            .primary(insurance.isPrimary())
            .subscriberName(insurance.getSubscriberName())
            .subscriberRelationship(insurance.getSubscriberRelationship())
            .effectiveDate(insurance.getEffectiveDate())
            .expirationDate(insurance.getExpirationDate())
            // Billing-money plan PR 7: no hard-coded zero coverage figures any more; what a coverage pays on this
            // invoice is its payer share (insuranceCoverageAmount, payerShares).
            .build();
    }

    public BillingInvoice toBillingInvoice(BillingInvoiceRequestDTO dto,
                                           Patient patient,
                                           Hospital hospital,
                                           Encounter encounter) {
        if (dto == null) return null;

        BillingInvoice invoice = new BillingInvoice();
        invoice.setPatient(patient);
        invoice.setHospital(hospital);
        invoice.setEncounter(encounter);
        invoice.setInvoiceNumber(dto.getInvoiceNumber());
        invoice.setInvoiceDate(dto.getInvoiceDate());
        invoice.setDueDate(dto.getDueDate());
        invoice.setTotalAmount(dto.getTotalAmount());
        invoice.setAmountPaid(dto.getAmountPaid());
        invoice.setStatus(dto.getStatus());
        invoice.setNotes(dto.getNotes());
        return invoice;
    }

    public void updateEntityFromDto(BillingInvoice entity,
                                    BillingInvoiceRequestDTO dto,
                                    Patient patient,
                                    Hospital hospital,
                                    Encounter encounter) {
        if (entity == null || dto == null) return;

        entity.setPatient(patient);
        entity.setHospital(hospital);
        entity.setEncounter(encounter);
        entity.setInvoiceNumber(dto.getInvoiceNumber());
        entity.setInvoiceDate(dto.getInvoiceDate());
        entity.setDueDate(dto.getDueDate());
        entity.setTotalAmount(dto.getTotalAmount());
        entity.setAmountPaid(dto.getAmountPaid());
        entity.setStatus(dto.getStatus());
        entity.setNotes(dto.getNotes());
    }

    private String buildPatientName(Patient p) {
        String first  = p.getFirstName()  == null ? "" : p.getFirstName().trim();
        String middle = p.getMiddleName() == null ? "" : p.getMiddleName().trim();
        String last   = p.getLastName()   == null ? "" : p.getLastName().trim();
        String full   = (first + " " + middle + " " + last).replaceAll("\\s+", " ").trim();
        return full.isEmpty() ? null : full;
    }

    /** QA D428: "First Last", the username when no name is on file, or null. */
    private static String creatorName(com.example.hms.model.User user) {
        if (user == null) {
            return null;
        }
        String name = ((user.getFirstName() != null ? user.getFirstName() : "") + " "
            + (user.getLastName() != null ? user.getLastName() : "")).trim();
        return name.isEmpty() ? user.getUsername() : name;
    }
}

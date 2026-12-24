package com.example.hms.service.billing;

import com.example.hms.enums.InvoiceStatus;
import com.example.hms.model.BillingInvoice;
import com.example.hms.model.PatientInsurance;
import com.example.hms.repository.PatientInsuranceRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * QA r117 M-09: why an insured patient is billed the whole invoice. A coverage with no plan pays nothing (its terms are
 * the plan's), so the till is told: the insurer of the coverage in force on the invoice's day, when none in force
 * there has a plan. It changes no amount.
 */
@Service
@RequiredArgsConstructor
public class CoverageWithoutPlan {

    private static final Set<InvoiceStatus> STILL_DUE =
        Set.of(InvoiceStatus.DRAFT, InvoiceStatus.SENT, InvoiceStatus.PARTIALLY_PAID);

    private final PatientInsuranceRepository insurances;
    private final TariffResolver tariffs;

    @Transactional(readOnly = true)
    public Optional<String> insurerOf(BillingInvoice invoice) {
        if (invoice == null || invoice.isCheckInCopay() || !STILL_DUE.contains(invoice.getStatus())
                || invoice.getPatient() == null || invoice.getHospital() == null) {
            return Optional.empty();
        }
        UUID hospitalId = invoice.getHospital().getId();
        LocalDate day = invoice.getInvoiceDate() != null ? invoice.getInvoiceDate() : tariffs.today();
        List<PatientInsurance> inForce = CoverageOrder.ordered(
            insurances.findByPatient_IdAndAssignment_Hospital_Id(invoice.getPatient().getId(), hospitalId), day);
        if (inForce.stream().anyMatch(coverage -> coverage.getPayerPlanId() != null)) {
            return Optional.empty();
        }
        return inForce.stream().findFirst().map(PatientInsurance::getProviderName);
    }
}

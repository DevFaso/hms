package com.example.hms.service.billing;

import com.example.hms.enums.InvoiceStatus;
import com.example.hms.model.BillingInvoice;
import com.example.hms.model.PatientInsurance;
import com.example.hms.repository.PatientInsuranceRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * QA r117 M-04: what the insurer would pay of each draft on a page of the invoice list, by the rule its detail uses
 * ({@link InvoiceCoverageService#previewForDraft}). The insurances of the page are read in one query per hospital; only
 * a draft whose patient has an insurance with a plan is computed.
 */
@Service
@RequiredArgsConstructor
public class DraftInsurerEstimates {

    private final PatientInsuranceRepository insurances;
    private final InvoiceCoverageService coverage;

    /** Invoice id to the insurer's estimated part; a draft with none is left out. */
    @Transactional(readOnly = true)
    public Map<UUID, BigDecimal> of(Collection<BillingInvoice> page) {
        Map<UUID, List<BillingInvoice>> drafts = page.stream()
            .filter(invoice -> invoice.getStatus() == InvoiceStatus.DRAFT && !invoice.isCheckInCopay()
                && invoice.getPatient() != null && invoice.getHospital() != null)
            .collect(Collectors.groupingBy(invoice -> invoice.getHospital().getId()));
        Map<UUID, BigDecimal> estimates = new HashMap<>();
        drafts.forEach((hospitalId, rows) -> {
            java.util.Set<UUID> withPlan = insurances.findHeldAtHospitalByPatient(
                    rows.stream().map(invoice -> invoice.getPatient().getId()).collect(Collectors.toSet()), hospitalId)
                .stream().filter(row -> ((PatientInsurance) row[1]).getPayerPlanId() != null)
                .map(row -> (UUID) row[0]).collect(Collectors.toSet());
            rows.stream().filter(invoice -> withPlan.contains(invoice.getPatient().getId()))
                .forEach(invoice -> coverage.previewForDraft(invoice)
                    .ifPresent(preview -> estimates.put(invoice.getId(), preview.total())));
        });
        return estimates;
    }
}

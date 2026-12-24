package com.example.hms.service.billing;

import com.example.hms.enums.InvoiceStatus;
import com.example.hms.model.BillingInvoice;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientInsurance;
import com.example.hms.repository.PatientInsuranceRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("QA r117 M-04: the insurer's part of the drafts on the invoice list")
class DraftInsurerEstimatesTest {

    private final PatientInsuranceRepository insurances = mock(PatientInsuranceRepository.class);
    private final InvoiceCoverageService coverage = mock(InvoiceCoverageService.class);
    private final DraftInsurerEstimates estimates = new DraftInsurerEstimates(insurances, coverage);
    private final Hospital hospital = new Hospital();

    private BillingInvoice invoice(InvoiceStatus status) {
        hospital.setId(hospital.getId() == null ? UUID.randomUUID() : hospital.getId());
        Patient patient = new Patient();
        patient.setId(UUID.randomUUID());
        BillingInvoice invoice = new BillingInvoice();
        invoice.setId(UUID.randomUUID());
        invoice.setStatus(status);
        invoice.setPatient(patient);
        invoice.setHospital(hospital);
        return invoice;
    }

    private static Object[] held(BillingInvoice invoice, UUID plan) {
        PatientInsurance insurance = new PatientInsurance();
        insurance.setPayerPlanId(plan);
        return new Object[]{invoice.getPatient().getId(), insurance};
    }

    @Test
    @DisplayName("one read of the insurances for the page; only a draft whose insurance has a plan is computed")
    void onlyInsuredDrafts() {
        BillingInvoice insured = invoice(InvoiceStatus.DRAFT);
        BillingInvoice noPlan = invoice(InvoiceStatus.DRAFT);
        BillingInvoice issued = invoice(InvoiceStatus.SENT);
        when(insurances.findHeldAtHospitalByPatient(any(), eq(hospital.getId())))
            .thenReturn(List.of(held(insured, UUID.randomUUID()), held(noPlan, null)));
        CoverageCalculator.Result result = mock(CoverageCalculator.Result.class);
        when(result.total()).thenReturn(new BigDecimal("8000"));
        when(coverage.previewForDraft(insured)).thenReturn(Optional.of(result));

        assertThat(estimates.of(List.of(insured, noPlan, issued)))
            .isEqualTo(Map.of(insured.getId(), new BigDecimal("8000")));
        verify(insurances, times(1)).findHeldAtHospitalByPatient(any(), any());
        verify(coverage, never()).previewForDraft(noPlan);
        verify(coverage, never()).previewForDraft(issued);
    }

    @Test
    @DisplayName("a page with no draft reads nothing")
    void noDraft() {
        assertThat(estimates.of(List.of(invoice(InvoiceStatus.PAID)))).isEmpty();
        verify(insurances, never()).findHeldAtHospitalByPatient(any(), any());
    }
}

package com.example.hms.service.billing;

import com.example.hms.enums.InvoiceStatus;
import com.example.hms.model.BillingInvoice;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientInsurance;
import com.example.hms.repository.PatientInsuranceRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("QA r117 M-09: why an insured patient is billed everything")
class CoverageWithoutPlanTest {

    private static final LocalDate DAY = LocalDate.of(2026, 12, 20);

    private final PatientInsuranceRepository insurances = mock(PatientInsuranceRepository.class);
    private final CoverageWithoutPlan reason = new CoverageWithoutPlan(insurances, mock(TariffResolver.class));
    private final BillingInvoice invoice = new BillingInvoice();

    @BeforeEach
    void setUp() {
        Patient patient = new Patient();
        patient.setId(UUID.randomUUID());
        Hospital hospital = new Hospital();
        hospital.setId(UUID.randomUUID());
        invoice.setPatient(patient);
        invoice.setHospital(hospital);
        invoice.setInvoiceDate(DAY);
        invoice.setStatus(InvoiceStatus.DRAFT);
    }

    private void covered(PatientInsurance... coverages) {
        when(insurances.findByPatient_IdAndAssignment_Hospital_Id(invoice.getPatient().getId(),
            invoice.getHospital().getId())).thenReturn(List.of(coverages));
    }

    private static PatientInsurance coverage(String insurer, UUID plan, LocalDate until) {
        PatientInsurance coverage = new PatientInsurance();
        coverage.setId(UUID.randomUUID());
        coverage.setProviderName(insurer);
        coverage.setPayerPlanId(plan);
        coverage.setExpirationDate(until);
        return coverage;
    }

    @Test
    @DisplayName("a coverage in force with no plan is named; an expired one, or one beside a plan, is not")
    void namesTheInsurer() {
        covered(coverage("Mutuelle Test", null, null));
        assertThat(reason.insurerOf(invoice)).contains("Mutuelle Test");

        covered(coverage("Mutuelle Test", null, DAY.minusDays(1)));
        assertThat(reason.insurerOf(invoice)).as("expired").isEmpty();

        covered(coverage("Mutuelle Test", null, null), coverage("Autre", UUID.randomUUID(), null));
        assertThat(reason.insurerOf(invoice)).as("another coverage has a plan").isEmpty();

        covered();
        assertThat(reason.insurerOf(invoice)).as("not insured").isEmpty();
    }

    @ParameterizedTest
    @EnumSource(value = InvoiceStatus.class, names = {"PAID", "CANCELLED"})
    @DisplayName("nothing is said once nothing is due")
    void onlyWhileDue(InvoiceStatus status) {
        covered(coverage("Mutuelle Test", null, null));
        invoice.setStatus(status);
        assertThat(reason.insurerOf(invoice)).isEmpty();
    }
}

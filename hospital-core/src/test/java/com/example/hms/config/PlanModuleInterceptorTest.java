package com.example.hms.config;

import com.example.hms.service.subscription.HospitalPlanAccess;
import com.example.hms.service.subscription.PlanModuleCatalogue;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Set;
import static org.assertj.core.api.Assertions.assertThat;

class PlanModuleInterceptorTest {
    @Test
    void everyControllerFamilyIsMappedAndExcludedModulesRefuseNewUse() {
        var limited = new HospitalPlanAccess.Summary("Test", Set.of(), List.of(), 4, 2, null);
        assertThat(PlanModuleInterceptor.CONTROLLERS.keySet()).containsExactlyInAnyOrderElementsOf(PlanModuleCatalogue.KEYS);
        for (String line : List.of(
            "admissions Admission AdmissionOrderSet BedManagement DischargeApproval DischargeSummary Transfer",
            "billing BillingInvoice CashSession HospitalBillingPolicy InsurerClaim InvoiceEmail InvoiceItem InvoicePayerShare InvoiceRefund Payer PriceList",
            "blood-bank Transfusion",
            "emergency Encounter",
            "imaging DicomProxy HospitalImagingReportingSettings ImagingCatalogue ImagingOrder ImagingReadingContext ImagingResult ImagingStudyImage",
            "lab Hl7Inbound LabInstrument LabInventory LabOrder LabQcEvent LabQcTarget LabReflexRule LabResult LabSpecimen LabTestDefinition LabTestValidationStudy PatientLabResult InstrumentOutbox MinorResultRelease",
            "maternity BirthPlan HighRiskPregnancyCarePlan Labor LaborWard MaternalHistory NewbornAssessment NewbornRegistration PostpartumCare PrenatalScheduling",
            "microbiology MicroCulture PatientMicroCulture",
            "patient-portal PatientPortal PatientImagingPortal PatientPortalActivation PatientSelfRecipientVerification",
            "pharmacy PharmacyDirectory PharmacyRegistry ControlledRegister DispenseBillingDeferral Dispense Inventory MtmReview PharmacyClaim PharmacyPayment PharmacyReconciliation PharmacyRefund PharmacySale StockCount StockOutRouting StockTransaction WardStock"
        )) {
            String[] parts = line.split(" ");
            for (int i = 1; i < parts.length; i++) {
                String module = PlanModuleInterceptor.moduleFor(parts[i] + "Controller", "/encounters/{id}/triage");
                assertThat(module).as(parts[i]).isEqualTo(parts[0]);
                assertThat(limited.permits(module)).isEqualTo(HospitalPlanAccess.VITAL.contains(module));
            }
        }
    }

    @Test
    void emergencyDeliveryBloodAndBedRoutesRemainAvailableEvenOverPlan() {
        var plan = new HospitalPlanAccess.Summary("Test", Set.of(), List.of(), 7, 2, null);
        for (String endpoint : List.of("EncounterController /encounters/{id}/triage",
                "EncounterController /encounters/{id}/complete-triage", "AdmissionController /admissions",
                "TransferController /transfers", "BedManagementController /bed-board",
                "LaborWardController /labor/episodes/active", "LaborController /patients/{id}/labor",
                "NewbornAssessmentController /newborn-assessments",
                "TransfusionController /transfusions/requests/{id}/emergency-release",
                "UrgentAlertController /urgent-alerts", "EncounterController /encounters")) {
            String[] parts = endpoint.split(" ");
            String module = PlanModuleInterceptor.moduleFor(parts[0], parts[1]);
            assertThat(module == null || plan.permits(module)).as(endpoint).isTrue();
        }
    }

    @Test
    void noContractAndExistingUseAreNeverLockedOut() {
        var access = new HospitalPlanAccess(null);
        for (String module : PlanModuleCatalogue.KEYS) assertThat(access.summary(null).permits(module)).isTrue();
        var plan = new HospitalPlanAccess.Summary("Test", Set.of("lab"), List.of("billing"), 8, 3, null);
        assertThat(plan.permits("billing")).isTrue();
        assertThat(plan.permits("lab")).isTrue();
        assertThat(plan.permits("imaging")).isFalse();
    }
}

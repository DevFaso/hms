package com.example.hms.config;

import com.example.hms.service.subscription.HospitalPlanAccess;
import com.example.hms.service.subscription.PlanModuleCatalogue;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.UUID;
import static org.mockito.Mockito.*;
import static org.assertj.core.api.Assertions.assertThat;

class PlanModuleInterceptorTest {
    @Test
    void everyControllerFamilyIsMappedForReporting() {
        assertThat(PlanModuleInterceptor.CONTROLLERS.keySet()).containsExactlyInAnyOrderElementsOf(PlanModuleCatalogue.KEYS);
        for (String line : List.of(
            "admissions Admission AdmissionOrderSet BedManagement DischargeApproval DischargeSummary Transfer",
            "billing BillingInvoice CashSession HospitalBillingPolicy InsurerClaim InvoiceEmail InvoiceItem InvoicePayerShare InvoiceRefund Payer PriceList",
            "blood-bank Transfusion",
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
                assertNonBlocking(parts[i] + "Controller", "/encounters/{id}/triage", module);
            }
        }
    }

    @Test
    void emergencyDeliveryBloodAndBedRoutesRemainAvailableEvenOverPlan() {
        for (String endpoint : List.of("EncounterController /encounters/{id}/triage",
                "EncounterController /encounters/{id}/complete-triage", "AdmissionController /admissions",
                "TransferController /transfers", "BedManagementController /bed-board",
                "LaborWardController /labor/episodes/active", "LaborController /patients/{id}/labor",
                "NewbornAssessmentController /newborn-assessments",
                "TransfusionController /transfusions/requests/{id}/emergency-release",
                "UrgentAlertController /urgent-alerts", "EncounterController /encounters")) {
            String[] parts = endpoint.split(" ");
            String module = PlanModuleInterceptor.moduleFor(parts[0], parts[1]);
            assertNonBlocking(parts[0], parts[1], module);
        }
    }

    @Test
    void bothTriageRoutesCountOnlyEmergencyEncounters() {
        var hospital = new com.example.hms.model.Hospital();
        hospital.setId(UUID.randomUUID());
        var encounter = new com.example.hms.model.Encounter();
        encounter.setHospital(hospital);
        for (String route : List.of("/encounters/{id}/triage", "/encounters/{id}/complete-triage")) {
            assertThat(PlanModuleInterceptor.moduleFor("EncounterController", route)).isNull();
            for (var type : com.example.hms.enums.EncounterType.values()) {
                encounter.setEncounterType(type);
                assertNonBlocking("EncounterController", route,
                    type == com.example.hms.enums.EncounterType.EMERGENCY ? "emergency" : null, encounter);
            }
        }
    }

    private static Class<?> controllerType(String controller) throws ClassNotFoundException {
        try {
            return Class.forName("com.example.hms.controller." + controller);
        } catch (ClassNotFoundException pharmacy) {
            return Class.forName("com.example.hms.controller.pharmacy." + controller);
        }
    }

    private static void assertNonBlocking(String controller, String route, String module) {
        assertNonBlocking(controller, route, module, null);
    }

    private static void assertNonBlocking(String controller, String route, String module,
                                          com.example.hms.model.Encounter encounter) {
        var plans = mock(HospitalPlanAccess.class);
        var hospital = encounter == null ? UUID.randomUUID() : encounter.getHospital().getId();
        when(plans.hospital()).thenReturn(hospital);
        var interceptor = new PlanModuleInterceptor(new org.springframework.beans.factory.support.StaticListableBeanFactory(
            java.util.Map.of("plans", plans)).getBeanProvider(HospitalPlanAccess.class));
        var request = new org.springframework.mock.web.MockHttpServletRequest("POST", route);
        request.setAttribute(org.springframework.web.servlet.HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, route);
        var response = new org.springframework.mock.web.MockHttpServletResponse();
        var handler = mock(org.springframework.web.method.HandlerMethod.class);
        try {
            doReturn(controllerType(controller)).when(handler).getBeanType();
            assertThat(interceptor.preHandle(request, response, handler)).as(route).isTrue();
            verifyNoInteractions(plans);
            if (encounter != null) noteTriage(request, encounter);
            if (module != null) doThrow(new IllegalStateException()).when(plans).recordUse(hospital, module);
            interceptor.afterCompletion(request, response, handler, null);
            if (module != null) verify(plans).recordUse(hospital, module);
            else verifyNoInteractions(plans);
            assertThat(response.getStatus()).as(route).isEqualTo(200);
        } catch (Exception failure) {
            throw new AssertionError(route, failure);
        }
    }

    private static void noteTriage(org.springframework.mock.web.MockHttpServletRequest request,
                                   com.example.hms.model.Encounter encounter) {
        var previous = org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
        try {
            org.springframework.web.context.request.RequestContextHolder.setRequestAttributes(
                new org.springframework.web.context.request.ServletRequestAttributes(request));
            PlanModuleInterceptor.noteTriage(encounter);
        } finally {
            org.springframework.web.context.request.RequestContextHolder.setRequestAttributes(previous);
        }
    }
}

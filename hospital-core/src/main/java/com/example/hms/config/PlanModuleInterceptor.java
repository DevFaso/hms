package com.example.hms.config;

import com.example.hms.service.subscription.HospitalPlanAccess;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Component
@RequiredArgsConstructor
public class PlanModuleInterceptor implements HandlerInterceptor, WebMvcConfigurer {
    private final org.springframework.beans.factory.ObjectProvider<HospitalPlanAccess> access;
    private static final String USAGE = PlanModuleInterceptor.class.getName();
    private record Usage(UUID hospitalId, String module, String outsidePlan) {}

    static final Map<String, Set<String>> CONTROLLERS = Map.ofEntries(
        Map.entry("admissions", Set.of("AdmissionController", "AdmissionOrderSetController", "BedManagementController", "DischargeApprovalController", "DischargeSummaryController", "TransferController")),
        Map.entry("billing", Set.of("BillingInvoiceController", "CashSessionController", "HospitalBillingPolicyController", "InsurerClaimController", "InvoiceEmailController", "InvoiceItemController", "InvoicePayerShareController", "InvoiceRefundController", "PayerController", "PriceListController")),
        Map.entry("blood-bank", Set.of("TransfusionController")),
        Map.entry("emergency", Set.of("EncounterController")),
        Map.entry("imaging", Set.of("DicomProxyController", "HospitalImagingReportingSettingsController", "ImagingCatalogueController", "ImagingOrderController", "ImagingReadingContextController", "ImagingResultController", "ImagingStudyImageController")),
        Map.entry("lab", Set.of("Hl7InboundController", "LabInstrumentController", "LabInventoryController", "LabOrderController", "LabQcEventController", "LabQcTargetController", "LabReflexRuleController", "LabResultController", "LabSpecimenController", "LabTestDefinitionController", "LabTestValidationStudyController", "PatientLabResultController", "InstrumentOutboxController", "MinorResultReleaseController")),
        Map.entry("maternity", Set.of("BirthPlanController", "HighRiskPregnancyCarePlanController", "LaborController", "LaborWardController", "MaternalHistoryController", "NewbornAssessmentController", "NewbornRegistrationController", "PostpartumCareController", "PrenatalSchedulingController")),
        Map.entry("microbiology", Set.of("MicroCultureController", "PatientMicroCultureController")),
        Map.entry("patient-portal", Set.of("PatientPortalController", "PatientImagingPortalController", "PatientPortalActivationController", "PatientSelfRecipientVerificationController")),
        Map.entry("pharmacy", Set.of("PharmacyDirectoryController", "PharmacyRegistryController", "ControlledRegisterController", "DispenseBillingDeferralController", "DispenseController", "InventoryController", "MtmReviewController", "PharmacyClaimController", "PharmacyPaymentController", "PharmacyReconciliationController", "PharmacyRefundController", "PharmacySaleController", "StockCountController", "StockOutRoutingController", "StockTransactionController", "WardStockController"))
    );

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this);
    }

    public static void emergencyCreated(UUID hospitalId) {
        var request = org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
        if (hospitalId != null && request != null) {
            request.setAttribute(USAGE, new Usage(hospitalId, "emergency", null),
                org.springframework.web.context.request.RequestAttributes.SCOPE_REQUEST);
        }
    }

    static String moduleFor(String controller, String route) {
        if (route.startsWith("/me/patient/")) return "patient-portal";
        if (controller.equals("EncounterController") && !route.endsWith("triage")) return null;
        return CONTROLLERS.entrySet().stream().filter(e -> e.getValue().contains(controller))
            .map(Map.Entry::getKey).findFirst().orElse(null);
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!(handler instanceof HandlerMethod method)) return true;
        String route = String.valueOf(request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE));
        String module = moduleFor(method.getBeanType().getSimpleName(), route);
        if (module == null) return true;
        HospitalPlanAccess plans = access.getIfAvailable();
        if (plans == null) return true; // MVC slice without the application services
        UUID hospital = plans.hospital();
        if (hospital == null) return true; // Global administration or unscoped. Existing role checks still apply.
        if (HospitalPlanAccess.VITAL.contains(module)) {
            request.setAttribute(USAGE, new Usage(hospital, module, null));
            return true;
        }
        HospitalPlanAccess.Summary plan = plans.require(hospital, module);
        String outside = plan.modules().contains(module) ? null : plan.name();
        if (Set.of("POST", "PUT", "PATCH").contains(request.getMethod()) || module.equals("patient-portal")) {
            request.setAttribute(USAGE, new Usage(hospital, module, outside));
        }
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        if (ex == null && response.getStatus() / 100 == 2 && request.getAttribute(USAGE) instanceof Usage use) {
            HospitalPlanAccess plans = access.getObject();
            if (HospitalPlanAccess.VITAL.contains(use.module())) {
                if (!request.getMethod().equals("GET")) plans.recordVitalUse(use.hospitalId(), use.module());
            } else {
                plans.remember(use.hospitalId(), use.module(), use.outsidePlan());
            }
        }
    }
}

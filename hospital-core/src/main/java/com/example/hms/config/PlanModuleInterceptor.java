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

@lombok.extern.slf4j.Slf4j
@Component
@RequiredArgsConstructor
public class PlanModuleInterceptor implements HandlerInterceptor, WebMvcConfigurer {
    private final org.springframework.beans.factory.ObjectProvider<HospitalPlanAccess> access;
    private static final String USAGE = PlanModuleInterceptor.class.getName();
    private record Usage(UUID hospitalId, String module) {}

    static final Map<String, Set<String>> CONTROLLERS = Map.ofEntries(
        Map.entry("emergency", Set.of()), // dynamic only: encounter creation and triage verify the visit type
        Map.entry("admissions", Set.of("AdmissionController", "AdmissionOrderSetController", "BedManagementController", "DischargeApprovalController", "DischargeSummaryController", "TransferController")),
        Map.entry("billing", Set.of("BillingInvoiceController", "CashSessionController", "HospitalBillingPolicyController", "InsurerClaimController", "InvoiceEmailController", "InvoiceItemController", "InvoicePayerShareController", "InvoiceRefundController", "PayerController", "PriceListController")),
        Map.entry("blood-bank", Set.of("TransfusionController")),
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

    /** Successful order-set items share their admission request but belong to distinct modules. */
    public static void noteUse(UUID hospitalId, String module) {
        var attributes = org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
        if (hospitalId != null && attributes instanceof org.springframework.web.context.request.ServletRequestAttributes servlet) {
            var request = servlet.getRequest();
            Uses uses;
            if (request.getAttribute(USAGE) instanceof Uses existing) {
                uses = existing;
            } else {
                uses = new Uses(new java.util.ArrayList<>());
                request.setAttribute(USAGE, uses);
            }
            uses.items().add(new Usage(hospitalId, module));
        }
    }

    private record Uses(java.util.List<Usage> items) {}

    /** Both triage routes also serve routine visits. Count only the saved emergency encounter. */
    public static void noteTriage(com.example.hms.model.Encounter encounter) {
        if (encounter.getEncounterType() == com.example.hms.enums.EncounterType.EMERGENCY
                && encounter.getHospital() != null) {
            noteUse(encounter.getHospital().getId(), "emergency");
        }
    }

    static String moduleFor(String controller, String route) {
        if (route.startsWith("/me/patient/")) return "patient-portal";
        return CONTROLLERS.entrySet().stream().filter(e -> e.getValue().contains(controller))
            .map(Map.Entry::getKey).findFirst().orElse(null);
    }

    /** D1476: observe completed requests only. Plan availability cannot affect the clinical response. */
    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        if (ex != null || response.getStatus() / 100 != 2 || !(handler instanceof HandlerMethod method)) return;
        String route = String.valueOf(request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE));
        String module = moduleFor(method.getBeanType().getSimpleName(), route);
        if (request.getAttribute(USAGE) instanceof Uses uses) {
            uses.items().forEach(use -> record(use.hospitalId(), use.module()));
        }
        if (module != null && (writes(request, method) || module.equals("patient-portal"))) {
            record(null, module);
        }
    }

    /**
     * R115-P4b-L1: a POST that only reads (a search with a filter body, a calculation) is not a use of the
     * module. The handler says so itself ({@link com.example.hms.security.ReadsOnly}), the same declaration
     * the write audit and the read-only mode go by.
     */
    static boolean writes(HttpServletRequest request, HandlerMethod method) {
        return Set.of("POST", "PUT", "PATCH").contains(request.getMethod())
            && !method.hasMethodAnnotation(com.example.hms.security.ReadsOnly.class);
    }

    private void record(UUID hospital, String module) {
        try {
            HospitalPlanAccess plans = access.getIfAvailable();
            if (plans == null) return;
            UUID id = hospital != null ? hospital : plans.hospital();
            if (id != null) plans.recordUse(id, module);
        } catch (RuntimeException unavailable) {
            log.warn("Subscription usage could not be recorded for module {}", module);
        }
    }
}

package com.example.hms.architecture;

import com.example.hms.controller.AdmissionController;
import com.example.hms.controller.AppointmentController;
import com.example.hms.controller.BillingInvoiceController;
import com.example.hms.controller.CashSessionController;
import com.example.hms.controller.EligibilityController;
import com.example.hms.controller.ExistingAccountPatientController;
import com.example.hms.controller.GuardianAccessController;
import com.example.hms.controller.InsurerClaimController;
import com.example.hms.controller.InvoiceEmailController;
import com.example.hms.controller.InvoiceItemController;
import com.example.hms.controller.InvoicePayerShareController;
import com.example.hms.controller.InvoiceRefundController;
import com.example.hms.controller.LabInstrumentController;
import com.example.hms.controller.LabInventoryController;
import com.example.hms.controller.LabQcEventController;
import com.example.hms.controller.PatientChannelPreferenceController;
import com.example.hms.controller.PatientController;
import com.example.hms.controller.PatientGuarantorController;
import com.example.hms.controller.PatientHospitalRegistrationController;
import com.example.hms.controller.PatientInsuranceController;
import com.example.hms.controller.PatientPanelController;
import com.example.hms.controller.PatientPhotoController;
import com.example.hms.controller.PatientPortalActivationController;
import com.example.hms.controller.PatientPrimaryCareController;
import com.example.hms.controller.PatientRecallController;
import com.example.hms.controller.PatientRecipientVerificationController;
import com.example.hms.controller.PatientRoiController;
import com.example.hms.controller.PhoneVerificationController;
import com.example.hms.controller.PrenatalSchedulingController;
import com.example.hms.controller.ReceptionController;
import com.example.hms.controller.RoiRecordExportController;
import com.example.hms.controller.RoiWorklistController;
import com.example.hms.controller.SensitivityTaggingController;
import com.example.hms.controller.SlotInventoryController;
import com.example.hms.controller.StaffSchedulingController;
import com.example.hms.controller.pharmacy.DispenseController;
import com.example.hms.controller.pharmacy.InventoryController;
import com.example.hms.controller.pharmacy.PharmacyClaimController;
import com.example.hms.controller.pharmacy.PharmacyPaymentController;
import com.example.hms.controller.pharmacy.PharmacyRefundController;
import com.example.hms.controller.pharmacy.PharmacySaleController;
import com.example.hms.controller.pharmacy.StockCountController;
import com.example.hms.controller.pharmacy.StockTransactionController;
import com.example.hms.security.ActingCapabilities;
import com.example.hms.security.ClinicalActor;
import com.example.hms.security.ReadsOnly;
import com.example.hms.security.RoleExpansion;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.security.context.ImpersonationContext;
import com.example.hms.security.context.ImpersonationContextHolder;
import com.example.hms.testsupport.ControllerMappingRegistry;
import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.expression.EvaluationException;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.expression.spel.support.StandardEvaluationContext;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Lane K-W12 (findings EN2, BD2, PS2, AM1, MA3, PI1, ROI3, AP2, PR14): the 2026-11-14 decision, "a clinical act
 * needs a clinical role, never super-admin alone", carried to the acts next to the clinical record: money,
 * dispensing and stock, record release, appointments and the patient's registration. A platform administrator
 * reads there; a write goes through a role the caller holds where the request acts.
 *
 * <p>{@link SuperAdminClinicalWriteGuardTest} sees a write only when a clinical role may make it, so a write open
 * to the cashier, the storekeeper or the front desk escaped it, and {@link RoleExpansion#SUPER_ADMIN_INHERITS}
 * handed the super-admin HOSPITAL_ADMIN and RECEPTIONIST on each of them. This walks Spring's mapping registry
 * over the controllers of those modules and evaluates every write's {@code @PreAuthorize}:
 * <ul>
 *   <li>as a super-admin pinned to a hospital where they hold nothing else (the token as issued, with every
 *       inherited role): refused, unless the write is in {@link #KEPT} with its reason;</li>
 *   <li>as a caller holding one staff role on their own: at least one is admitted (the gate is not dead), and
 *       every role admitted turns on the group's flag in {@link ActingCapabilities}, which the portal reads.</li>
 * </ul>
 * The fix for a failure is {@code T(com.example.hms.security.ClinicalActor).actsWithOwnRole(authentication, ...)}
 * ({@code holdsOwnRole} for a clinical act) naming no SUPER_ADMIN.
 */
@DisplayName("K-W12: money, stock, release, appointment and registration writes need a role the caller holds")
class SuperAdminOwnRoleWriteGuardTest {

    private static final SpelExpressionParser PARSER = new SpelExpressionParser();
    private static final Set<RequestMethod> WRITES =
        Set.of(RequestMethod.POST, RequestMethod.PUT, RequestMethod.PATCH, RequestMethod.DELETE);

    /** Every staff role a hospital assigns; the patient's own writes (portal) are not this guard's. */
    private static final List<String> STAFF_ROLES = List.of("ROLE_HOSPITAL_ADMIN", "ROLE_DOCTOR", "ROLE_NURSE",
        "ROLE_MIDWIFE", "ROLE_SURGEON", "ROLE_RECEPTIONIST", "ROLE_STAFF", "ROLE_LAB_SCIENTIST", "ROLE_LAB_TECHNICIAN",
        "ROLE_LAB_MANAGER", "ROLE_LAB_DIRECTOR", "ROLE_QUALITY_MANAGER", "ROLE_PHARMACIST", "ROLE_PHARMACY_VERIFIER",
        "ROLE_INVENTORY_CLERK", "ROLE_STORE_MANAGER", "ROLE_ACCOUNTANT", "ROLE_BILLING_SPECIALIST",
        "ROLE_CLAIMS_REVIEWER", "ROLE_RADIOLOGIST", "ROLE_IMAGING_TECHNICIAN", "ROLE_ANESTHESIOLOGIST",
        "ROLE_PHYSIOTHERAPIST");

    /** A module's controllers and the capability flag its writes answer to (null: none is published for it). */
    private record Group(String name, Predicate<ActingCapabilities> flag, List<Class<?>> controllers) {
    }

    private static final List<Group> GROUPS = List.of(
        new Group("money", ActingCapabilities::moneyWrite, List.of(BillingInvoiceController.class,
            InvoiceItemController.class, InvoiceEmailController.class, InvoiceRefundController.class,
            InvoicePayerShareController.class, InsurerClaimController.class, CashSessionController.class,
            PharmacyPaymentController.class, PharmacyClaimController.class, PharmacyRefundController.class,
            PharmacySaleController.class)),
        new Group("dispensing", ActingCapabilities::dispensingWrite, List.of(DispenseController.class)),
        new Group("stock", ActingCapabilities::stockWrite, List.of(InventoryController.class,
            StockCountController.class, StockTransactionController.class)),
        new Group("lab stock", null, List.of(LabInventoryController.class)),
        // r96 (R96-N2): the quality-control run and the analyser register, the one lab write the first pass left open.
        new Group("lab quality", ActingCapabilities::labQualityWrite, List.of(LabQcEventController.class,
            LabInstrumentController.class)),
        // r96: shifts and leave are the hospital's; the portal hides the shift actions on appointmentWrite.
        new Group("staff scheduling", null, List.of(StaffSchedulingController.class)),
        new Group("record release", ActingCapabilities::recordReleaseDecide, List.of(RoiWorklistController.class)),
        new Group("record release request", ActingCapabilities::patientRecordWrite, List.of(PatientRoiController.class)),
        new Group("appointments", ActingCapabilities::appointmentWrite, List.of(AppointmentController.class,
            ReceptionController.class, SlotInventoryController.class, PatientRecallController.class,
            PrenatalSchedulingController.class)),
        new Group("patient record", ActingCapabilities::patientRecordWrite, List.of(PatientPhotoController.class,
            PatientGuarantorController.class, PatientInsuranceController.class, EligibilityController.class,
            PatientHospitalRegistrationController.class, PatientPanelController.class,
            PatientPrimaryCareController.class,
            // r96: the rest of the desk, found by the sweep of every write a platform administrator still reached.
            ExistingAccountPatientController.class, GuardianAccessController.class,
            PatientChannelPreferenceController.class, PatientPortalActivationController.class,
            PatientRecipientVerificationController.class, PhoneVerificationController.class)));

    /**
     * Writes of those controllers a platform administrator keeps, and why. Each must still be one they reach:
     * the day it is not, delete the line.
     */
    private static final Map<String, String> KEPT = Map.of(
        "AppointmentController#runReminderSweep", "runs the reminder job (operations), books and changes nothing");

    private static final String SETUP = "hospital set-up (configuration, no patient)";
    private static final String PLATFORM = "platform administration";
    private static final String OWN = "the caller's own account, messages or marks";
    private static final String OWN_PATIENT = "the caller's own patient account (the PATIENT role is inherited, the account is not)";
    private static final String CATALOGUE = "catalogue or content library configuration";
    private static final String JOB = "runs an operations job, records nothing by hand";
    private static final String INTEGRATION = "integration set-up or message intake";
    private static final String DATA_FIX = "data fix: removes a record entered in error (owner decision, QA D2120 review)";
    private static final String STAFF = "staff accounts and their administration";

    /**
     * Every other write of the application a platform administrator alone still makes, and why it is theirs.
     * Key: a controller (every write of it) or Controller#method. Each must still be one they reach.
     */
    private static final Map<String, String> PLATFORM_KEPT = Map.ofEntries(
        // Platform administration.
        Map.entry("ApiKeyController", PLATFORM),
        Map.entry("DowntimeController", PLATFORM),
        Map.entry("FeatureFlagController", PLATFORM),
        Map.entry("FhirBulkExportStatusController", PLATFORM),
        Map.entry("HospitalController", PLATFORM),
        Map.entry("OrganizationController", PLATFORM),
        Map.entry("OrganizationSecurityController", PLATFORM),
        Map.entry("OrganizationSecurityPolicyController", PLATFORM),
        Map.entry("OrganizationSecurityRuleController", PLATFORM),
        Map.entry("PermissionController", PLATFORM),
        Map.entry("PermissionMatrixController", PLATFORM),
        Map.entry("PlatformRegistryController", PLATFORM),
        Map.entry("PlatformRequestController", PLATFORM),
        Map.entry("RoleController", PLATFORM),
        Map.entry("SuperAdminAuditSavedSearchController", PLATFORM),
        Map.entry("SuperAdminCredentialLifecycleController", PLATFORM),
        Map.entry("SuperAdminEmergencyController", PLATFORM),
        Map.entry("SuperAdminEncryptionKeyController", PLATFORM),
        Map.entry("SuperAdminHospitalLifecycleController", PLATFORM),
        Map.entry("SuperAdminImpersonationController", PLATFORM),
        Map.entry("SuperAdminIntegrationHealthController", PLATFORM),
        Map.entry("SuperAdminIntegrationMessageController", PLATFORM),
        Map.entry("SuperAdminOrganizationController", PLATFORM),
        Map.entry("SuperAdminPlatformRegistryController", PLATFORM),
        Map.entry("SuperAdminProviderController", PLATFORM),
        Map.entry("SuperAdminRegionPolicyController", PLATFORM),
        Map.entry("SuperAdminSecurityPolicyController", PLATFORM),
        Map.entry("SuperAdminSecurityRuleController", PLATFORM),
        Map.entry("SuperAdminSubscriptionController", PLATFORM),
        Map.entry("SuperAdminUserGovernanceController", PLATFORM),
        Map.entry("SuperAdminWatchController", PLATFORM),
        Map.entry("TenantProvisioningController", PLATFORM),
        Map.entry("TenantSchemaCacheController", PLATFORM),
        Map.entry("EmpiController", "the master patient index across hospitals (platform administration)"),
        // Staff accounts.
        Map.entry("CredentialingController", STAFF),
        Map.entry("ProviderAdminController", STAFF),
        Map.entry("StaffAvailabilityController", STAFF),
        Map.entry("StaffController", STAFF),
        Map.entry("UserController", STAFF),
        Map.entry("UserMfaResetController", STAFF),
        Map.entry("UserRoleHospitalAssignmentController", STAFF),
        // Hospital set-up.
        Map.entry("AdmissionController#createOrderSet", SETUP),
        Map.entry("AdmissionController#deactivateOrderSet", SETUP),
        Map.entry("AdmissionOrderSetController", SETUP),
        Map.entry("AnnouncementController", SETUP),
        Map.entry("BedManagementController", "wards and beds of the hospital (set-up); placing a patient is AdmissionController's"),
        Map.entry("DepartmentController", SETUP),
        Map.entry("HospitalAdolescentConfidentialityAgeController", SETUP),
        Map.entry("HospitalClinicalRulesController", "the hospital's dated sign-off of its rule sets (governance)"),
        Map.entry("HospitalCriticalResultEscalationController", SETUP),
        Map.entry("HospitalImagingReportingSettingsController", SETUP),
        Map.entry("HospitalPacsSettingsController", SETUP),
        Map.entry("HospitalRecordAccessPostureController", SETUP),
        Map.entry("OnCallScheduleController", SETUP),
        Map.entry("PayerController", "payers and their plans (tariff set-up); a claim or a payment is the money group's"),
        Map.entry("PharmacyRegistryController", SETUP),
        Map.entry("PriceListController", "the price list (tariff set-up); an invoice or a payment is the money group's"),
        Map.entry("ReportController", "scheduled report definitions"),
        Map.entry("SensitivityTaggingController#setDepartmentDefault", SETUP),
        Map.entry("SessionTemplateController", SETUP),
        Map.entry("VisitTypeController", SETUP),
        // Catalogues and content.
        Map.entry("DrugInteractionAdminController", CATALOGUE),
        Map.entry("LabReflexRuleController", CATALOGUE),
        Map.entry("LabTestDefinitionController", CATALOGUE),
        Map.entry("LabTestValidationStudyController", "lab method validation, no patient"),
        Map.entry("MedicationCatalogController", CATALOGUE),
        Map.entry("PatientEducationController", CATALOGUE),
        Map.entry("ProInstrumentController", CATALOGUE),
        Map.entry("ReferenceCatalogController", CATALOGUE),
        Map.entry("ServiceTranslationController", CATALOGUE),
        Map.entry("SmartPhraseController", CATALOGUE),
        // Integrations.
        Map.entry("AdtIntakeProviderConfigController", INTEGRATION),
        Map.entry("Dhis2AdminController", INTEGRATION),
        Map.entry("Dhis2ExportController", INTEGRATION),
        Map.entry("Hl7InboundController", INTEGRATION),
        Map.entry("InstrumentOutboxController", INTEGRATION),
        Map.entry("MllpAllowedSenderController", INTEGRATION),
        Map.entry("WebhookEndpointController", INTEGRATION),
        // Operations jobs.
        Map.entry("GeneralReferralController#expireOverdueReferrals", JOB),
        Map.entry("ImagingResultController#runCriticalEscalation", JOB),
        Map.entry("LabResultController#runCriticalEscalationSweep", JOB),
        Map.entry("PatientNotificationDeliveryController#retry", JOB),
        // Data fixes and governance the owner left with the administrator.
        Map.entry("EncounterController#delete", DATA_FIX),
        Map.entry("LabResultController#deleteLabResult", DATA_FIX),
        Map.entry("MaternalHistoryController#deleteMaternalHistory", DATA_FIX),
        Map.entry("MedicalHistoryController#deleteFamilyHistory", DATA_FIX),
        Map.entry("MedicalHistoryController#deleteImmunization", DATA_FIX),
        Map.entry("MedicalHistoryController#deleteSocialHistory", DATA_FIX),
        Map.entry("MedicationHistoryController#deletePharmacyFill", DATA_FIX),
        Map.entry("PatientController#deletePatient", DATA_FIX),
        Map.entry("PrescriptionController#delete", "hard delete of an unsigned proposal (owner decision, K-W12)"),
        Map.entry("TreatmentController#deleteTreatment", "removes a line of the treatment catalogue"),
        Map.entry("DigitalSignatureController#revokeSignature", "governance: revokes a signature, records nothing clinical"),
        Map.entry("BreakGlassController#revoke", "access governance: ends an emergency access, writes no record"),
        Map.entry("BreakGlassController#review", "access governance: reviews an emergency access, writes no record"),
        Map.entry("RecordAccessController", "the sharing opt-out: the patient's choice, set or lifted by the two"
            + " administrator roles (#654); whether the platform administrator keeps it is the owner's call"),
        // The caller's own.
        Map.entry("ChatController", OWN),
        Map.entry("FileUploadController#deleteProfileImage", OWN),
        Map.entry("FileUploadController#uploadChatAttachment", OWN),
        Map.entry("FileUploadController#uploadProfileImage", OWN),
        Map.entry("InBasketController", OWN),
        Map.entry("MeController", OWN),
        Map.entry("NotificationController", OWN),
        Map.entry("NurseTaskController#markInboxRead", OWN),
        Map.entry("StaffInvitationController#accept", OWN + ": the invitee answers their own invitation; a support session is refused"),
        Map.entry("StaffInvitationController#decline", OWN + ": the invitee answers their own invitation; a support session is refused"),
        Map.entry("LoginPreferenceController", OWN_PATIENT),
        Map.entry("MobilePushDeviceController", OWN_PATIENT),
        Map.entry("OwnAccountPhoneController", OWN_PATIENT),
        Map.entry("PatientPortalController", OWN_PATIENT),
        Map.entry("PatientSelfRecipientVerificationController", OWN_PATIENT));

    /** A write whose flag is not its controller's: withdrawing a release request is the desk's, like filing it. */
    private static final Map<String, Predicate<ActingCapabilities>> FLAG_OF = Map.of(
        "RoiWorklistController#cancel", ActingCapabilities::patientRecordWrite);

    @AfterEach
    void clear() {
        HospitalContextHolder.clear();
        ImpersonationContextHolder.clear();
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void noWriteOfTheseModulesAdmitsAPlatformAdministratorAlone() {
        Map<String, String> offenders = new TreeMap<>();
        Map<String, String> dead = new TreeMap<>();
        Map<String, String> unflagged = new TreeMap<>();
        Set<String> keptSeen = new TreeSet<>();
        int writes = 0;
        for (Map.Entry<RequestMappingInfo, HandlerMethod> entry
                : ControllerMappingRegistry.mapping().getHandlerMethods().entrySet()) {
            HandlerMethod handler = entry.getValue();
            Group group = groupOf(handler.getBeanType());
            if (group == null || !isWrite(entry.getKey(), handler)) {
                continue;
            }
            writes++;
            String key = handler.getBeanType().getSimpleName() + "#" + handler.getMethod().getName();
            String expression = expression(handler);
            String where = entry.getKey().getPatternValues() + " :: " + expression;
            if (admits(expression, superAdminToken(), Set.of("ROLE_SUPER_ADMIN"))) {
                if (KEPT.containsKey(key)) {
                    keptSeen.add(key);
                } else {
                    offenders.put(key, where);
                }
                continue;
            }
            boolean anyone = admits(expression, Set.of("ROLE_PATIENT"), Set.of("ROLE_PATIENT"));
            for (String role : STAFF_ROLES) {
                if (!admits(expression, Set.of(role), Set.of(role))) {
                    continue;
                }
                anyone = true;
                Predicate<ActingCapabilities> flag = FLAG_OF.getOrDefault(key, group.flag());
                if (flag != null && !flag.test(capabilitiesOf(role))) {
                    unflagged.put(key + " as " + role, group.name());
                }
            }
            if (!anyone) {
                dead.put(key, where);
            }
        }
        assertThat(writes).as("the writes of the listed modules were found").isGreaterThan(120);
        assertThat(offenders).as("a write a platform administrator holding no role at the hospital can make (lane"
            + " K-W12: gate it with ClinicalActor.actsWithOwnRole and name no SUPER_ADMIN)" + SourceScan.MANDATE).isEmpty();
        assertThat(dead).as("a write no role can make any more").isEmpty();
        assertThat(unflagged).as("a role a gate admits whose ActingCapabilities flag stays false: the portal would hide"
            + " an action the server accepts (add the role to the group's list)").isEmpty();
        assertThat(keptSeen).as("every KEPT line still names a write the platform administrator reaches")
            .isEqualTo(new TreeSet<>(KEPT.keySet()));
    }

    /**
     * r96 (R96-N2): the groups above name the modules someone thought of, so the quality-control run, the analyser
     * register and half of the desk were never asked. This asks every write of the application: one a platform
     * administrator holding no role at the hospital can make is listed in {@link #PLATFORM_KEPT} with the reason it
     * is theirs (platform or hospital set-up, an operations job, a data fix, the caller's own account), or it fails.
     * A new write naming SUPER_ADMIN, or a role the super-admin inherits, therefore has to be decided here.
     */
    @Test
    void everyWriteAPlatformAdministratorAloneCanMakeIsListedWithItsReason() {
        Map<String, String> unlisted = new TreeMap<>();
        Set<String> keptSeen = new TreeSet<>();
        int writes = 0;
        for (Map.Entry<RequestMappingInfo, HandlerMethod> entry
                : ControllerMappingRegistry.mapping().getHandlerMethods().entrySet()) {
            HandlerMethod handler = entry.getValue();
            if (!isWrite(entry.getKey(), handler)) {
                continue;
            }
            PreAuthorize annotation = AnnotatedElementUtils.findMergedAnnotation(handler.getMethod(), PreAuthorize.class);
            if (annotation == null) {
                annotation = AnnotatedElementUtils.findMergedAnnotation(handler.getBeanType(), PreAuthorize.class);
            }
            if (annotation == null) {
                continue; // sign-in, password reset, provider callbacks: no caller role is asked at all
            }
            writes++;
            String controller = handler.getBeanType().getSimpleName();
            String key = controller + "#" + handler.getMethod().getName();
            if (!admits(annotation.value(), superAdminToken(), Set.of("ROLE_SUPER_ADMIN"))) {
                continue;
            }
            if (PLATFORM_KEPT.containsKey(key)) {
                keptSeen.add(key);
            } else if (PLATFORM_KEPT.containsKey(controller)) {
                keptSeen.add(controller);
            } else if (KEPT.containsKey(key)) {
                keptSeen.add(key);
            } else {
                unlisted.put(key, entry.getKey().getPatternValues() + " :: " + annotation.value());
            }
        }
        assertThat(writes).as("the writes of the application were found").isGreaterThan(700);
        assertThat(unlisted).as("a write a platform administrator holding no role at the hospital can make, and no"
            + " line says why (r96: gate it with ClinicalActor.actsWithOwnRole, or holdsOwnRole for a clinical act,"
            + " naming no SUPER_ADMIN; list it in PLATFORM_KEPT only when it is platform or hospital set-up, an"
            + " operations job, a data fix or the caller's own account)" + SourceScan.MANDATE).isEmpty();
        Set<String> expected = new TreeSet<>(PLATFORM_KEPT.keySet());
        expected.addAll(KEPT.keySet());
        assertThat(keptSeen).as("every PLATFORM_KEPT line still names a write the platform administrator reaches"
            + " (delete a stale line)").isEqualTo(expected);
    }

    /** The acts named one by one in the findings, outside the whole-controller groups. */
    @Test
    void theNamedActsNeedARoleTheCallerHolds() throws NoSuchMethodException {
        Map<String, String> gates = new TreeMap<>();
        gates.put("assign a bed", gate(AdmissionController.class, "assignBed"));
        gates.put("free a bed", gate(AdmissionController.class, "unassignBed"));
        gates.put("tag an encounter sensitive", gate(SensitivityTaggingController.class, "tagEncounter"));
        gates.put("register a patient", gate(PatientController.class, "createPatientByReceptionist"));
        gates.put("update demographics", gate(PatientController.class, "updatePatient"));
        gates.put("patch demographics", gate(PatientController.class, "patchPatient"));
        gates.put("restrict a chart", gate(PatientController.class, "setChartRestriction"));
        gates.put("download the approved copy", gate(RoiRecordExportController.class, "download"));
        gates.put("receive a blood unit", gate(com.example.hms.controller.TransfusionController.class, "receiveUnit"));
        gates.put("discard a blood unit", gate(com.example.hms.controller.TransfusionController.class, "discardUnit"));
        // Owner decision 2026-12-11: emergency access, the upheld death and the voided lab order.
        gates.put("declare emergency access", gate(com.example.hms.controller.BreakGlassController.class, "declare"));
        gates.put("uphold a death", gate(com.example.hms.controller.MortalityController.class, "upholdDeath"));
        gates.put("void a lab order", gate(com.example.hms.controller.LabOrderController.class, "voidLabOrder"));
        gates.forEach((act, gate) -> {
            assertThat(admits(gate, superAdminToken(), Set.of("ROLE_SUPER_ADMIN")))
                .as(act + ": the platform administrator alone").isFalse();
            assertThat(STAFF_ROLES.stream().anyMatch(role -> admits(gate, Set.of(role), Set.of(role))))
                .as(act + ": someone at the hospital").isTrue();
        });
        // The hospital administrator keeps what was theirs: the restriction, the demographics, the release decision.
        for (String act : List.of("restrict a chart", "update demographics", "download the approved copy")) {
            assertThat(admits(gates.get(act), Set.of("ROLE_HOSPITAL_ADMIN"), Set.of("ROLE_HOSPITAL_ADMIN"))).as(act).isTrue();
        }
        // And a super-admin who is also assigned a role at the hospital acts through it.
        Set<String> assigned = Set.of("ROLE_SUPER_ADMIN", "ROLE_RECEPTIONIST");
        assertThat(admits(gates.get("update demographics"), superAdminToken(), assigned)).isTrue();
        assertThat(admits(gates.get("assign a bed"), superAdminToken(), assigned)).isFalse();
        // The two acts that stay the platform administrator's, with a lab or an ordering role held at the hospital.
        String delete = gate(com.example.hms.controller.LabOrderController.class, "deleteLabOrder");
        String order = gate(com.example.hms.controller.SuperAdminLabOrderController.class, "createLabOrder");
        for (String gate : List.of(delete, order)) {
            assertThat(admits(gate, superAdminToken(), Set.of("ROLE_SUPER_ADMIN"))).as(gate).isFalse();
            assertThat(admits(gate, superAdminToken(), assigned)).as(gate).isFalse();
        }
        Set<String> managerToken = new LinkedHashSet<>(superAdminToken());
        managerToken.add("ROLE_LAB_MANAGER");
        Set<String> manager = Set.of("ROLE_SUPER_ADMIN", "ROLE_LAB_MANAGER");
        assertThat(admits(delete, managerToken, manager)).isTrue();
        assertThat(admits(gates.get("void a lab order"), managerToken, manager)).isTrue();
        assertThat(admits(delete, Set.of("ROLE_LAB_MANAGER"), Set.of("ROLE_LAB_MANAGER"))).isFalse();
        assertThat(admits(order, superAdminToken(), Set.of("ROLE_SUPER_ADMIN", "ROLE_DOCTOR"))).isTrue();
    }

    /** The refusal says why, with the sentence of a non-clinical act; a support session is refused and audited. */
    @Test
    void theRefusalNamesItsReason() {
        ServletRequestAttributes request = new ServletRequestAttributes(new MockHttpServletRequest());
        RequestContextHolder.setRequestAttributes(request);
        HospitalContextHolder.setContext(context(Set.of("ROLE_SUPER_ADMIN")));
        Authentication superAdmin = new SuperAdminClinicalWriteGuardTest.Root(superAdminToken()).getAuthentication();

        assertThat(ClinicalActor.actsWithOwnRole(superAdmin, "RECEPTIONIST", "HOSPITAL_ADMIN")).isFalse();
        assertThat(ClinicalActor.refusalOf(request)).isEqualTo(ClinicalActor.REFUSED_OWN_ROLE);

        List<String> audited = new java.util.ArrayList<>();
        ClinicalActor.setImpersonationAudit(audited::add);
        try {
            Authentication cashier = new SuperAdminClinicalWriteGuardTest.Root(Set.of("ROLE_BILLING_SPECIALIST"))
                .getAuthentication();
            HospitalContextHolder.setContext(context(Set.of("ROLE_BILLING_SPECIALIST")));
            assertThat(ClinicalActor.actsWithOwnRole(cashier, "BILLING_SPECIALIST")).isTrue();
            ImpersonationContextHolder.set(ImpersonationContext.of(java.util.UUID.randomUUID(), "support"));
            assertThat(ClinicalActor.actsWithOwnRole(cashier, "BILLING_SPECIALIST")).isFalse();
            assertThat(ClinicalActor.refusalOf(request)).isEqualTo(ClinicalActor.REFUSED_IMPERSONATION_ACT);
            assertThat(audited).containsExactly("BILLING_SPECIALIST");
            assertThat(ActingCapabilities.of(cashier))
                .isEqualTo(new ActingCapabilities(false, false, false, false, false, false, false, false));
        } finally {
            ClinicalActor.setImpersonationAudit(null);
        }
    }

    /** What the portal reads: nothing to write for the platform administrator alone, the role's group for staff. */
    @Test
    void theCapabilitiesFollowTheRolesHeldWhereTheRequestActs() {
        HospitalContextHolder.setContext(context(Set.of("ROLE_SUPER_ADMIN")));
        assertThat(ActingCapabilities.of(new SuperAdminClinicalWriteGuardTest.Root(superAdminToken()).getAuthentication()))
            .isEqualTo(new ActingCapabilities(false, false, false, false, false, false, false, false));
        assertThat(capabilitiesOf("ROLE_ACCOUNTANT"))
            .isEqualTo(new ActingCapabilities(false, true, false, false, false, false, false, false));
        assertThat(capabilitiesOf("ROLE_INVENTORY_CLERK"))
            .isEqualTo(new ActingCapabilities(false, false, false, true, false, false, false, false));
        assertThat(capabilitiesOf("ROLE_NURSE"))
            .isEqualTo(new ActingCapabilities(true, false, false, false, false, true, true, false));
        assertThat(capabilitiesOf("ROLE_HOSPITAL_ADMIN").clinicalWrite()).isFalse();
        assertThat(capabilitiesOf("ROLE_HOSPITAL_ADMIN").recordReleaseDecide()).isTrue();
        assertThat(capabilitiesOf("ROLE_QUALITY_MANAGER"))
            .isEqualTo(new ActingCapabilities(false, false, false, false, false, false, false, true));
        assertThat(capabilitiesOf("ROLE_LAB_TECHNICIAN").labQualityWrite()).isTrue();
    }

    private static ActingCapabilities capabilitiesOf(String role) {
        HospitalContextHolder.setContext(context(Set.of(role)));
        try {
            return ActingCapabilities.of(new SuperAdminClinicalWriteGuardTest.Root(Set.of(role)).getAuthentication());
        } finally {
            HospitalContextHolder.clear();
        }
    }

    private static Group groupOf(Class<?> controller) {
        for (Group group : GROUPS) {
            if (group.controllers().contains(controller)) {
                return group;
            }
        }
        return null;
    }

    private static boolean isWrite(RequestMappingInfo mapping, HandlerMethod handler) {
        return mapping.getMethodsCondition().getMethods().stream().anyMatch(WRITES::contains)
            && !handler.getMethod().isAnnotationPresent(ReadsOnly.class);
    }

    private static String gate(Class<?> controller, String method) throws NoSuchMethodException {
        for (java.lang.reflect.Method candidate : controller.getDeclaredMethods()) {
            if (candidate.getName().equals(method)) {
                PreAuthorize own = AnnotatedElementUtils.findMergedAnnotation(candidate, PreAuthorize.class);
                assertThat(own).as(controller.getSimpleName() + "#" + method + " carries its own gate").isNotNull();
                return own.value();
            }
        }
        throw new NoSuchMethodException(controller.getSimpleName() + "#" + method);
    }

    private static String expression(HandlerMethod handler) {
        PreAuthorize annotation = AnnotatedElementUtils.findMergedAnnotation(handler.getMethod(), PreAuthorize.class);
        if (annotation == null) {
            annotation = AnnotatedElementUtils.findMergedAnnotation(handler.getBeanType(), PreAuthorize.class);
        }
        assertThat(annotation).as(handler + " declares who may call it").isNotNull();
        return annotation.value();
    }

    /** The token a super-admin carries: SUPER_ADMIN plus every inherited role. */
    private static Set<String> superAdminToken() {
        Set<String> token = new LinkedHashSet<>(RoleExpansion.SUPER_ADMIN_INHERITS);
        token.add("ROLE_SUPER_ADMIN");
        return token;
    }

    private static HospitalContext context(Set<String> assigned) {
        return HospitalContext.builder().assignedRoles(assigned)
            .superAdmin(assigned.contains("ROLE_SUPER_ADMIN")).headerOverridden(true).build();
    }

    /** Whether the gate admits a caller with these authorities whose live assignments where they act are {@code assigned}. */
    private static boolean admits(String expression, Set<String> authorities, Set<String> assigned) {
        HospitalContextHolder.setContext(context(assigned));
        try {
            return Boolean.TRUE.equals(PARSER.parseExpression(expression).getValue(
                new StandardEvaluationContext(new SuperAdminClinicalWriteGuardTest.Root(authorities)), Boolean.class));
        } catch (EvaluationException e) {
            throw new IllegalStateException("a gate only runtime can answer: " + expression, e);
        } finally {
            HospitalContextHolder.clear();
        }
    }
}

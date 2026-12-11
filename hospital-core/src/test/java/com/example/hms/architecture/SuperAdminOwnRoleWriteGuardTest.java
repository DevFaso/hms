package com.example.hms.architecture;

import com.example.hms.controller.AdmissionController;
import com.example.hms.controller.AppointmentController;
import com.example.hms.controller.BillingInvoiceController;
import com.example.hms.controller.CashSessionController;
import com.example.hms.controller.EligibilityController;
import com.example.hms.controller.InsurerClaimController;
import com.example.hms.controller.InvoiceEmailController;
import com.example.hms.controller.InvoiceItemController;
import com.example.hms.controller.InvoicePayerShareController;
import com.example.hms.controller.InvoiceRefundController;
import com.example.hms.controller.LabInventoryController;
import com.example.hms.controller.PatientController;
import com.example.hms.controller.PatientGuarantorController;
import com.example.hms.controller.PatientHospitalRegistrationController;
import com.example.hms.controller.PatientInsuranceController;
import com.example.hms.controller.PatientPanelController;
import com.example.hms.controller.PatientPhotoController;
import com.example.hms.controller.PatientPrimaryCareController;
import com.example.hms.controller.PatientRecallController;
import com.example.hms.controller.PatientRoiController;
import com.example.hms.controller.PrenatalSchedulingController;
import com.example.hms.controller.ReceptionController;
import com.example.hms.controller.RoiRecordExportController;
import com.example.hms.controller.RoiWorklistController;
import com.example.hms.controller.SensitivityTaggingController;
import com.example.hms.controller.SlotInventoryController;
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
        new Group("record release", ActingCapabilities::recordReleaseDecide, List.of(RoiWorklistController.class)),
        new Group("record release request", ActingCapabilities::patientRecordWrite, List.of(PatientRoiController.class)),
        new Group("appointments", ActingCapabilities::appointmentWrite, List.of(AppointmentController.class,
            ReceptionController.class, SlotInventoryController.class, PatientRecallController.class,
            PrenatalSchedulingController.class)),
        new Group("patient record", ActingCapabilities::patientRecordWrite, List.of(PatientPhotoController.class,
            PatientGuarantorController.class, PatientInsuranceController.class, EligibilityController.class,
            PatientHospitalRegistrationController.class, PatientPanelController.class,
            PatientPrimaryCareController.class)));

    /**
     * Writes of those controllers a platform administrator keeps, and why. Each must still be one they reach:
     * the day it is not, delete the line.
     */
    private static final Map<String, String> KEPT = Map.of(
        "AppointmentController#runReminderSweep", "runs the reminder job (operations), books and changes nothing");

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
                .isEqualTo(new ActingCapabilities(false, false, false, false, false, false, false));
        } finally {
            ClinicalActor.setImpersonationAudit(null);
        }
    }

    /** What the portal reads: nothing to write for the platform administrator alone, the role's group for staff. */
    @Test
    void theCapabilitiesFollowTheRolesHeldWhereTheRequestActs() {
        HospitalContextHolder.setContext(context(Set.of("ROLE_SUPER_ADMIN")));
        assertThat(ActingCapabilities.of(new SuperAdminClinicalWriteGuardTest.Root(superAdminToken()).getAuthentication()))
            .isEqualTo(new ActingCapabilities(false, false, false, false, false, false, false));
        assertThat(capabilitiesOf("ROLE_ACCOUNTANT"))
            .isEqualTo(new ActingCapabilities(false, true, false, false, false, false, false));
        assertThat(capabilitiesOf("ROLE_INVENTORY_CLERK"))
            .isEqualTo(new ActingCapabilities(false, false, false, true, false, false, false));
        assertThat(capabilitiesOf("ROLE_NURSE"))
            .isEqualTo(new ActingCapabilities(true, false, false, false, false, true, true));
        assertThat(capabilitiesOf("ROLE_HOSPITAL_ADMIN").clinicalWrite()).isFalse();
        assertThat(capabilitiesOf("ROLE_HOSPITAL_ADMIN").recordReleaseDecide()).isTrue();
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

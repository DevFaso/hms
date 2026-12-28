package com.example.hms.architecture;

import com.example.hms.security.ClinicalActor;
import com.example.hms.security.RoleExpansion;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.expression.spel.support.StandardEvaluationContext;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * R1754-03 (owner rule of 2026-11-14: a clinical act needs a clinical role, never an administrative one alone).
 * An administrator reaches the dispensing page but not the patient's allergies, so a fill they made was made
 * without them.
 *
 * <p>Every write of the pharmacy controllers is in one of the two lists below. A write that dispenses names the
 * roles that make it, and is evaluated as each administrator alone: refused, at the endpoint and again at the
 * first line of the service. A new pharmacy write fails here until it is filed in one list or the other.
 */
@DisplayName("R1754-03: a medicine is dispensed through a pharmacy role, never an administrative one alone")
class DispenseWriteRoleGuardTest {

    private static final String PHARMACY = "ROLE_PHARMACIST,ROLE_PHARMACY_VERIFIER";

    /** Every dispense write, and exactly the roles that make it. */
    private static final Map<String, String> DISPENSE_WRITES = Map.ofEntries(
        Map.entry("DispenseController#claimQueueRow", PHARMACY),
        Map.entry("DispenseController#takeOverQueueRow", PHARMACY),
        Map.entry("DispenseController#releaseQueueRow", PHARMACY),
        Map.entry("DispenseController#dispense", PHARMACY),
        Map.entry("DispenseController#markReady", PHARMACY),
        Map.entry("DispenseController#handOver", PHARMACY),
        Map.entry("DispenseController#cancelReady", PHARMACY),
        Map.entry("DispenseController#cancelDispense", PHARMACY),
        Map.entry("StockOutRoutingController#routeToPartner", PHARMACY),
        Map.entry("StockOutRoutingController#printForPatient", PHARMACY),
        Map.entry("StockOutRoutingController#backOrder", PHARMACY),
        Map.entry("StockOutRoutingController#partnerRespond", PHARMACY),
        Map.entry("StockOutRoutingController#confirmPartnerDispense", PHARMACY),
        Map.entry("StockOutRoutingController#partnerNoShow", PHARMACY),
        Map.entry("PharmacySaleController#create", "ROLE_PHARMACIST"),
        Map.entry("MtmReviewController#start", "ROLE_PHARMACIST"),
        Map.entry("MtmReviewController#update", "ROLE_PHARMACIST"),
        Map.entry("WardStockController#draw", "ROLE_NURSE"));

    private static final String MONEY = "money: decides or records a payment, a claim or a refund; no medicine leaves";
    private static final String STOCK = "stock of the pharmacy, no patient";

    /** Every other write of the pharmacy controllers (a whole controller, or one method), and why it is not one. */
    private static final Map<String, String> NOT_A_DISPENSE = Map.ofEntries(
        Map.entry("DispenseController#searchWorkQueue", "a read sent as a POST so the term stays out of the URL"),
        Map.entry("DispenseBillingDeferralController", "asks for or decides a billing deferral; the fill leaves through"
            + " the hand-over, and the urgency override is the pharmacist's (RoleValidator)"),
        Map.entry("PharmacyClaimController", MONEY),
        Map.entry("PharmacyPaymentController", MONEY),
        Map.entry("PharmacyRefundController", MONEY),
        Map.entry("InventoryController", STOCK),
        Map.entry("StockCountController", STOCK),
        Map.entry("StockTransactionController#destroyQuarantined", STOCK),
        Map.entry("StockTransactionController#confirmWitness", "a witness confirms their presence"),
        Map.entry("StockTransactionController#confirmAdjustmentSecondPerson",
            "the second person of a stock adjustment confirms (QA R117-D-13)"),
        Map.entry("StockTransactionController#recordTransaction", "a stock movement; the return of a patient's fill or"
            + " a customer's sale is refused to an administrator alone in the service (requirePatientReturnRole)"),
        Map.entry("PartnerSmsWebhookController", "the partner's own reply, admitted by the gateway's shared secret"));

    /** The service methods behind those writes: each refuses before anything else. */
    private static final Map<String, List<String>> SERVICE_WRITES = Map.of(
        "DispenseServiceImpl", List.of("createDispense(DispenseRequestDTO dto)",
            "createDispenseTransactionally(DispenseRequestDTO dto)",
            "markReadyForCollection(DispenseRequestDTO dto)",
            "markReadyForCollectionTransactionally(DispenseRequestDTO dto)",
            "handOver(UUID dispenseId, HandOverRequestDTO request)",
            "cancelReady(UUID dispenseId, CancelReadyRequestDTO request)",
            "cancelDispense(UUID id, UUID witnessedBy, String reason, boolean closedCircuit)"),
        "StockOutRoutingServiceImpl", List.of("routeToPartner(UUID prescriptionId, RoutingDecisionRequestDTO dto)",
            "printForPatient(UUID prescriptionId)", "backOrder(UUID prescriptionId, LocalDate estimatedRestockDate)",
            "partnerRespond(UUID routingDecisionId, boolean accepted)",
            "confirmPartnerDispense(UUID routingDecisionId)",
            "partnerNoShow(UUID routingDecisionId, String reason)"),
        "PharmacySaleServiceImpl", List.of("createSale(PharmacySaleRequestDTO dto)"),
        "PrescriptionQueueClaimService", List.of("claimOrTakeOver(UUID prescriptionId, boolean takeOver)",
            "release(UUID prescriptionId)"));

    private static final List<String> STAFF_ROLES = List.of("ROLE_HOSPITAL_ADMIN", "ROLE_SUPER_ADMIN", "ROLE_ADMIN",
        "ROLE_DOCTOR", "ROLE_NURSE", "ROLE_MIDWIFE", "ROLE_RECEPTIONIST", "ROLE_STAFF", "ROLE_PHARMACIST",
        "ROLE_PHARMACY_VERIFIER", "ROLE_INVENTORY_CLERK", "ROLE_STORE_MANAGER", "ROLE_ACCOUNTANT",
        "ROLE_BILLING_SPECIALIST", "ROLE_CLAIMS_REVIEWER", "ROLE_LAB_SCIENTIST", "ROLE_RADIOLOGIST");

    @AfterEach
    void clear() {
        HospitalContextHolder.clear();
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    @DisplayName("every pharmacy write is filed as a dispense write or as something else")
    void everyPharmacyWriteIsFiled() throws ClassNotFoundException {
        Set<String> filed = new TreeSet<>();
        Set<String> unfiled = new TreeSet<>();
        for (String write : pharmacyWrites().keySet()) {
            String controller = write.substring(0, write.indexOf('#'));
            if (DISPENSE_WRITES.containsKey(write)) {
                filed.add(write);
            } else if (NOT_A_DISPENSE.containsKey(write)) {
                filed.add(write);
            } else if (NOT_A_DISPENSE.containsKey(controller)) {
                filed.add(controller);
            } else {
                unfiled.add(write);
            }
        }
        assertThat(unfiled).as("a pharmacy write in neither list: say whether it dispenses" + SourceScan.MANDATE).isEmpty();
        Set<String> lines = new TreeSet<>(DISPENSE_WRITES.keySet());
        lines.addAll(NOT_A_DISPENSE.keySet());
        assertThat(filed).as("every line still names a write (delete a stale one)").isEqualTo(lines);
    }

    @Test
    @DisplayName("each dispense write admits its roles and no administrator alone")
    void eachDispenseWriteAdmitsExactlyItsRoles() throws ClassNotFoundException {
        Map<String, Method> writes = pharmacyWrites();
        for (Map.Entry<String, String> line : DISPENSE_WRITES.entrySet()) {
            String gate = writes.get(line.getKey()).getAnnotation(PreAuthorize.class).value();
            Set<String> admitted = new TreeSet<>();
            for (String role : STAFF_ROLES) {
                if (admits(gate, role)) {
                    admitted.add(role);
                }
            }
            assertThat(admitted).as(line.getKey()).isEqualTo(new TreeSet<>(List.of(line.getValue().split(","))));
            assertThat(admits(gate, "ROLE_HOSPITAL_ADMIN", line.getValue().split(",")[0]))
                .as(line.getKey() + ": an administrator who also holds the role").isTrue();
        }
    }

    @Test
    @DisplayName("a refused administrator reads which role it takes")
    void aRefusedAdministratorReadsWhy() throws ClassNotFoundException {
        String gate = pharmacyWrites().get("DispenseController#dispense").getAnnotation(PreAuthorize.class).value();
        for (String role : List.of("ROLE_HOSPITAL_ADMIN", "ROLE_SUPER_ADMIN")) {
            ServletRequestAttributes request = new ServletRequestAttributes(new MockHttpServletRequest());
            RequestContextHolder.setRequestAttributes(request);
            assertThat(admits(gate, role)).isFalse();
            assertThat(ClinicalActor.refusalOf(request)).as(role).isEqualTo(ClinicalActor.REFUSED_DISPENSING);
        }
        ServletRequestAttributes request = new ServletRequestAttributes(new MockHttpServletRequest());
        RequestContextHolder.setRequestAttributes(request);
        assertThat(admits(gate, "ROLE_NURSE")).isFalse();
        assertThat(ClinicalActor.refusalOf(request)).as("a nurse gets the ordinary refusal").isNull();
    }

    @Test
    @DisplayName("each dispense service refuses before anything else")
    void eachServiceWriteStartsWithTheRoleCheck() throws IOException {
        for (Map.Entry<String, List<String>> service : SERVICE_WRITES.entrySet()) {
            String source = SourceScan.stripComments(Files.readString(
                Path.of("src/main/java/com/example/hms/service/pharmacy", service.getKey() + ".java"),
                StandardCharsets.UTF_8));
            for (String signature : service.getValue()) {
                int start = source.indexOf(" " + signature + " {");
                assertThat(start).as(service.getKey() + "." + signature).isPositive();
                String body = source.substring(source.indexOf('{', start) + 1).stripLeading();
                assertThat(body).as(service.getKey() + "." + signature)
                    .matches("(?s)(support|ClinicalActor)\\.requireDispensingRole\\(\\);.*");
            }
        }
    }

    private static boolean admits(String gate, String... roles) {
        Set<String> token = new LinkedHashSet<>(List.of(roles));
        if (token.contains("ROLE_SUPER_ADMIN")) {
            token.addAll(RoleExpansion.SUPER_ADMIN_INHERITS);
        }
        HospitalContextHolder.setContext(HospitalContext.builder().assignedRoles(Set.of(roles))
            .superAdmin(token.contains("ROLE_SUPER_ADMIN")).headerOverridden(true).build());
        Root root = new Root(new TestingAuthenticationToken("caller", null, token.toArray(String[]::new)));
        return Boolean.TRUE.equals(new SpelExpressionParser().parseExpression(gate)
            .getValue(new StandardEvaluationContext(root), Boolean.class));
    }

    /** What the gate expressions read of Spring Security's root. */
    public record Root(Authentication authentication) {
        public Authentication getAuthentication() {
            return authentication;
        }

        public boolean hasAnyRole(String... wanted) {
            return authentication.getAuthorities().stream()
                .anyMatch(held -> List.of(wanted).contains(held.getAuthority().substring("ROLE_".length())));
        }
    }

    private static Map<String, Method> pharmacyWrites() throws ClassNotFoundException {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(RestController.class));
        Map<String, Method> writes = new TreeMap<>();
        for (var bean : scanner.findCandidateComponents("com.example.hms.controller.pharmacy")) {
            Class<?> type = Class.forName(bean.getBeanClassName());
            for (Method method : type.getDeclaredMethods()) {
                RequestMapping mapping = AnnotatedElementUtils.findMergedAnnotation(method, RequestMapping.class);
                if (mapping != null && !List.of(mapping.method()).equals(List.of(RequestMethod.GET))) {
                    writes.put(type.getSimpleName() + "#" + method.getName(), method);
                }
            }
        }
        assertThat(writes).as("the pharmacy writes were found").hasSizeGreaterThan(45);
        return writes;
    }
}

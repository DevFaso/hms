package com.example.hms.architecture;

import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Orders held for review (user ruling, round 36): every write endpoint of the controllers that act on an existing
 * order is classified. It asks {@code OrderReviewHoldGuard} in the named service method, or it says why it does not
 * use the order. A new endpoint there fails until somebody decides. A new controller acting on an order joins
 * {@link #ACTING_ON_ORDERS}: {@link #everyWriterOfAnOrderIsInScope} fails until it does.
 */
@DisplayName("A held order is not used, and every entry point on an order is classified")
class OrderReviewHoldGuardTest {

    private static final Path CONTROLLERS = Path.of("src/main/java/com/example/hms/controller");
    private static final Path SERVICES = Path.of("src/main/java/com/example/hms/service");

    private static final Set<String> ACTING_ON_ORDERS = Set.of(
        "Prescription", "Dispense", "NurseTask", "Transfusion", "StockOutRouting", "RefillApproval", "OrderReviewHold");

    private static final Pattern WRITE_MAPPING = Pattern.compile("@(?:Post|Put|Patch|Delete)Mapping\\b");
    private static final Pattern ENDPOINT = Pattern.compile("\\n\\s*+public\\s[^;{=(]*+\\(");
    private static final Pattern ANY_METHOD = Pattern.compile("\\n    (?:public|private|protected)\\s[^;{=(]*+\\(");
    private static final String GUARD_CALL = "OrderReviewHoldGuard.refuse";
    private static final String PENDING_CALL = "OrderReviewHoldGuard.reviewPendingSince(";

    /** {@code Controller#endpoint | ServiceClass#method} holding the call. */
    private static final String GATED = """
        Prescription#sign | PrescriptionServiceImpl#signPrescription
        Prescription#cosign | PrescriptionServiceImpl#cosignPrescription
        Prescription#pharmacistVerify | PharmacistVerificationService#verify
        Prescription#dispatchSms | PrescriptionSmsDispatchServiceImpl#dispatch
        Dispense#dispense | DispenseServiceImpl#validateFill
        Dispense#markReady | DispenseServiceImpl#validateFill
        Dispense#handOver | DispenseServiceImpl#handOver
        NurseTask#verifyMedication | NurseTaskServiceImpl#loadOrMaterializeMar
        NurseTask#administerMedication | NurseTaskServiceImpl#requireReviewAllows
        Transfusion#issueUnit | TransfusionServiceImpl#issueUnit
        Transfusion#emergencyRelease | TransfusionServiceImpl#emergencyRelease
        Transfusion#startAdministration | TransfusionServiceImpl#startAdministration
        StockOutRouting#routeToPartner | StockOutRoutingServiceImpl#validateRoutableStatus
        StockOutRouting#partnerRespond | StockOutRoutingServiceImpl#partnerRespond
        StockOutRouting#printForPatient | StockOutRoutingServiceImpl#validateRoutableStatus
        StockOutRouting#backOrder | StockOutRoutingServiceImpl#validateRoutableStatus
        RefillApproval#approve | RefillApprovalServiceImpl#decide
        RefillApproval#releaseAsPrescribed | RefillApprovalServiceImpl#releaseAsPrescribed
        """;

    /** {@code Controller#endpoint,endpoint | why it does not use a held order}. */
    private static final String NOT_A_USE = """
        Transfusion#recordAntibodyWorkup | the biologist's record of an antibody (QA D3351): no unit leaves on it, and issuing stays gated
        Transfusion#countersignPositiveRelease,reviewPositiveRelease,recordPositiveFollowUp | V380: what follows an O positive release already made; no unit leaves on it, and issuing stays gated
        Transfusion#setPositiveProtocol | V380: a hospital's emergency O positive protocol, no order
        Transfusion#countersignIncompatibleRelease,recordIncompatibleMonitoring | V381: what follows an incompatible release already made; no unit leaves on it, and issuing stays gated
        Transfusion#setIncompatibleProtocol | V381: a hospital's fallback setting for an incompatible release, no order
        Prescription#create | a new order written after the dispute follows the normal workflow
        Prescription#pediatricDoseReview,allergyReview,requestClarification,resolveClarification | a review note: nothing leaves, signing and dispensing are refused
        Prescription#markSmsSensitive | stops SMS sharing and recalls open offers even while held, never releases an order
        Prescription#search | a read over POST (the list's search box, QA D3750): nothing leaves
        Prescription#update,delete | an edit holds the order again (reviewAgainAfterChange, pinned below); a withdrawal stops the order
        Dispense#claimQueueRow,takeOverQueueRow,releaseQueueRow | the work queue: nothing leaves the pharmacy
        Dispense#searchWorkQueue | a read over POST: the queue's typed search term travels in the body (QA D2319)
        Dispense#cancelReady,cancelDispense | hands stock back
        NurseTask#createHandoff,completeHandoff,captureVitals,createNursingTask,completeNursingTask,markInboxRead,createCareNote | no order
        NurseTask#confirmAdministrationWitness | a witness's confirmation names no order; the dose is gated
        Transfusion#createRequest | a new order written after the dispute follows the normal workflow
        Transfusion#recordBloodGroup,recordCrossmatch | a laboratory result, which must always be written; issue and start are refused
        Transfusion#receiveUnit,discardUnit,recordUnitReturn | blood bank stock (recordUnitReturn: QA D4178, an issued bag coming back to the laboratory; nothing leaves on it)
        Transfusion#cancelRequest | stops the request
        Transfusion#completeAdministration,stopAdministration,recordReaction | treatment already running: never held, stop and complete stay available
        StockOutRouting#confirmPartnerDispense,partnerNoShow | a partner's outcome of a routing made before the hold: a hand-over that happened is recorded and raised, the hold stands
        RefillApproval#reject,pause | refuses a refill
        RefillApproval#pharmacistReview,pharmacistRefuse | the pharmacy flags or refuses a refill request: nothing leaves
        OrderReviewHold#continueOrder,replaceOrder,stopOrder,recordAssessment | the review itself
        """;

    @Test
    @DisplayName("every write endpoint on an order is gated, or says why it is not a use")
    void everyEndpointIsClassified() throws IOException {
        Set<String> classified = new TreeSet<>(gated().keySet());
        classified.addAll(notAUse());
        Set<String> endpoints = endpoints();

        assertThat(endpoints).as("the scan finds the writes").hasSizeGreaterThan(40);
        assertThat(endpoints.stream().filter(e -> !classified.contains(e)).toList())
            .as("an entry point on an order nobody decided about: does it use a held order? Call OrderReviewHoldGuard "
                + "and add it to GATED, or add it to NOT_A_USE with why" + SourceScan.MANDATE)
            .isEmpty();
        assertThat(classified.stream().filter(e -> !endpoints.contains(e)).toList())
            .as("classified, but no such write endpoint any more: delete its line").isEmpty();
    }

    @Test
    @DisplayName("a gated endpoint's service method calls the guard")
    void everyGatedEndpointCallsTheGuard() throws IOException {
        List<String> missing = new ArrayList<>();
        for (Map.Entry<String, String> row : gated().entrySet()) {
            String[] target = row.getValue().split("#");
            Path file = services().get(target[0]);
            assertThat(file).as(target[0]).isNotNull();
            String body = bodyOf(SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8)), target[1]);
            if (body == null || !(body.contains(GUARD_CALL) || body.contains(PENDING_CALL))) {
                missing.add(row.getKey() + " -> " + row.getValue());
            }
        }
        assertThat(missing).as("uses a held order").isEmpty();
    }

    @Test
    @DisplayName("an edit of an order invalidates its reconfirmation")
    void anEditHoldsTheOrderAgain() throws IOException {
        String source = SourceScan.stripComments(Files.readString(services().get("PrescriptionServiceImpl"), StandardCharsets.UTF_8));
        assertThat(bodyOf(source, "updatePrescription")).contains("OrderReviewHoldGuard.reviewAgainAfterChange(");
    }

    @Test
    @DisplayName("a blood request moved onto another screen invalidates its reconfirmation")
    void aMovedRequestIsHeldAgain() throws IOException {
        String source = SourceScan.stripComments(Files.readString(services().get("TransfusionServiceImpl"), StandardCharsets.UTF_8));
        assertThat(bodyOf(source, "moveOpenRequestsOnto")).contains("OrderReviewHoldGuard.reviewRequestAgainAfterChange(");
        assertThat(bodyOf(source, "currentScreen")).contains("OrderReviewHoldGuard.reviewRequestAgainAfterChange(");
    }

    @Test
    @DisplayName("a partner's reply by SMS asks too: a held order is not accepted, and a hand-over is raised")
    void aPartnersReplyAsksTheGuard() throws IOException {
        String source = SourceScan.stripComments(Files.readString(services().get("PartnerExchangeService"), StandardCharsets.UTF_8));
        assertThat(bodyOf(source, "applyReply")).contains("OrderReviewHoldGuard.isHeld(").contains("withdrawnOrders.recallOffer(")
            .contains("withdrawnOrders.raiseDispenseOfHeld(");
    }

    @Test
    @DisplayName("a printed copy is something to take to a pharmacy: both downloads ask")
    void aPrintedCopyAsksTheGuard() throws IOException {
        String source = SourceScan.stripComments(Files.readString(services().get("PrescriptionCopyPdfService"), StandardCharsets.UTF_8));
        assertThat(bodyOf(source, "copyForStaff")).contains("OrderReviewHoldGuard.refuseCopyIfReviewPending(");
        assertThat(bodyOf(source, "copyForPatient")).contains("OrderReviewHoldGuard.refuseCopyIfReviewPending(");
    }

    @Test
    @DisplayName("a cancelled fill asks whether an event stands over the order it puts back in use")
    void aCancelledFillAsks() throws IOException {
        String source = SourceScan.stripComments(Files.readString(services().get("DispenseServiceImpl"), StandardCharsets.UTF_8));
        assertThat(bodyOf(source, "cancelDispense")).contains("OrderReviewHoldGuard.holdIfEventStands(");
    }

    @Test
    @DisplayName("a screen's rows ask once: no row-by-row question on the MAR, the pharmacy queue or a transfusion list")
    void aScreenAsksOnce() throws IOException {
        for (String service : List.of("NurseTaskServiceImpl", "DispenseServiceImpl")) {
            String source = SourceScan.stripComments(Files.readString(services().get(service), StandardCharsets.UTF_8));
            assertThat(source).as(service).doesNotContain("OrderReviewHoldGuard.isHeld(");
        }
        String transfusion = SourceScan.stripComments(Files.readString(services().get("TransfusionServiceImpl"), StandardCharsets.UTF_8));
        assertThat(bodyOf(transfusion, "listRequests")).doesNotContain("isHeld(");
        assertThat(bodyOf(transfusion, "rowsWithHolds")).contains("OrderReviewHoldGuard.heldAmong(");
        assertThat(bodyOf(transfusion, "listAdministrationsForPatient")).contains("OrderReviewHoldGuard.heldAmong(").doesNotContain("isHeld(");
    }

    @Test
    @DisplayName("the review list is clinical: a hospital administrator with no clinical role does not read it")
    void anAdministratorDoesNotReadTheList() throws IOException {
        String source = SourceScan.stripComments(Files.readString(CONTROLLERS.resolve("OrderReviewHoldController.java"), StandardCharsets.UTF_8));
        assertThat(source).doesNotContain("HOSPITAL_ADMIN").doesNotContain("SUPER_ADMIN");
    }

    /** A service that moves an order on, or a bag out, sits behind a classified controller. */
    @Test
    @DisplayName("nothing outside these services moves an order's fill, dose or bag on")
    void everyWriterOfAnOrderIsInScope() throws IOException {
        List<String> others = new ArrayList<>();
        Set<String> known = Set.of("PrescriptionServiceImpl", "PharmacistVerificationService", "PrescriptionSmsDispatchServiceImpl",
            "DispenseServiceImpl", "NurseTaskServiceImpl", "TransfusionServiceImpl", "StockOutRoutingServiceImpl",
            "RefillApprovalServiceImpl", "PrescriptionWithdrawal", "PartnerExchangeService",
            "AdmissionStayEncounterService", "MllpInboundAdtVisitProjectionServiceImpl", "FiveRightsVerificationService",
            "OrderSetItemDispatcher", "PartnerSmsWebhookService");
        Pattern moves = Pattern.compile("setStatus\\(\\s*+(?:\\w++\\.)*+(?:BloodUnitStatus\\.(?:ISSUED|TRANSFUSED)|DispenseStatus\\.COMPLETED"
            + "|PrescriptionStatus\\.(?:SIGNED|DISPENSED|PARTNER_ACCEPTED)|MedicationAdministrationStatus\\.GIVEN)");
        for (Map.Entry<String, Path> service : services().entrySet()) {
            String source = SourceScan.stripComments(Files.readString(service.getValue(), StandardCharsets.UTF_8));
            if (!known.contains(service.getKey()) && moves.matcher(source).find()) {
                others.add(service.getKey());
            }
        }
        assertThat(others).as("moves an order on from outside the classified services: classify it").isEmpty();
    }

    private static Map<String, String> gated() {
        Map<String, String> rows = new TreeMap<>();
        GATED.lines().map(String::strip).filter(line -> !line.isEmpty()).forEach(line -> {
            String[] cells = line.split("\\s*+\\|\\s*+", 2);
            rows.put(cells[0], cells[1]);
        });
        return rows;
    }

    private static Set<String> notAUse() {
        Set<String> rows = new TreeSet<>();
        NOT_A_USE.lines().map(String::strip).filter(line -> !line.isEmpty()).forEach(line -> {
            String[] head = line.split("\\s*+\\|\\s*+", 2)[0].split("#", 2);
            for (String endpoint : head[1].split(",")) {
                rows.add(head[0] + "#" + endpoint);
            }
        });
        return rows;
    }

    private static Set<String> endpoints() throws IOException {
        Set<String> endpoints = new TreeSet<>();
        try (Stream<Path> files = Files.walk(CONTROLLERS)) {
            for (Path file : files.filter(f -> f.toString().endsWith("Controller.java")).toList()) {
                String controller = file.getFileName().toString().replace("Controller.java", "");
                if (!ACTING_ON_ORDERS.contains(controller)) {
                    continue;
                }
                String source = SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8));
                Matcher mapping = WRITE_MAPPING.matcher(source);
                while (mapping.find()) {
                    Matcher endpoint = ENDPOINT.matcher(source);
                    if (endpoint.find(mapping.end())) {
                        endpoints.add(controller + "#" + nameOf(endpoint.group()));
                    }
                }
            }
        }
        return endpoints;
    }

    private static Map<String, Path> services() throws IOException {
        Map<String, Path> services = new TreeMap<>();
        try (Stream<Path> files = Files.walk(SERVICES)) {
            files.filter(f -> f.toString().endsWith(".java"))
                .forEach(f -> services.put(f.getFileName().toString().replace(".java", ""), f));
        }
        return services;
    }

    private static String nameOf(String declaration) {
        String[] words = declaration.substring(0, declaration.length() - 1).strip().split("\\s++");
        return words[words.length - 1];
    }

    private static String bodyOf(String source, String method) {
        Matcher m = ANY_METHOD.matcher(source);
        StringBuilder bodies = new StringBuilder();
        while (m.find()) {
            if (!method.equals(nameOf(m.group()))) {
                continue;
            }
            int close = SourceScan.closingParen(source, m.end() - 1);
            int open = source.indexOf('{', close);
            int semi = source.indexOf(';', close);
            if (open >= 0 && (semi < 0 || open < semi)) {
                bodies.append(source, open, SourceScan.closingBrace(source, open));
            }
        }
        return bodies.isEmpty() ? null : bodies.toString();
    }
}

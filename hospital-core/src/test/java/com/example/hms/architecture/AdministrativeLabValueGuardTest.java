package com.example.hms.architecture;

import com.example.hms.security.RoleExpansion;
import com.example.hms.testsupport.ControllerMappingRegistry;
import com.example.hms.testsupport.RoleExpression;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.method.HandlerMethod;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.WildcardType;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

import static java.util.Map.entry;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA D5020 (class of D4152, coordinator's decision 2026-11-28): an administrator (a hospital admin, or a
 * super-admin holding no lab-value role of their own) never reads a lab result value. Over Spring's real mapping
 * registry and every handler's {@code @PreAuthorize}, evaluated for {@code ROLE_HOSPITAL_ADMIN} and
 * {@code ROLE_SUPER_ADMIN}:
 * <ol>
 *   <li>every route either role reaches whose answer (walked through its generics and nested types) carries a
 *       {@link #VALUE_FIELDS result-value field} is recorded in {@link #REDACTED} (where the value is taken out
 *       for an administrator) or {@link #NO_STORED_VALUE} (why no stored value leaves it). A new route fails here
 *       until it is placed;</li>
 *   <li>each record names the source file and the call that does it, and that call must be there;</li>
 *   <li>a field of an administrator-reachable answer whose NAME reads as a result value must be in
 *       {@link #VALUE_FIELDS}, so a new result DTO cannot slip past rule 1 under a type the list does not know.</li>
 * </ol>
 * The behaviour of each redaction is held by its own tests ({@code LabValueRedactionTest},
 * {@code LabResultAdministrativeViewTest}, {@code InstrumentOutboxServiceImplTest.d5020_*},
 * {@code Hl7ObservationValueMaskTest}).
 *
 * <p>Imaging report text is not in this list: the imaging access decision of 2026-11-14 lets administrators read
 * released reports of their own hospitals.
 */
@DisplayName("QA D5020: no lab result value reaches an administrator")
class AdministrativeLabValueGuardTest {

    /**
     * The administrators as their requests run. Review of #1481 (F1): a super-admin's token also carries every
     * role {@link RoleExpansion#SUPER_ADMIN_INHERITS} adds (doctor, nurse, lab scientist, …), so a route gated on
     * a clinical role reaches them too; evaluating {@code ROLE_SUPER_ADMIN} alone hid those routes.
     */
    static final List<Set<String>> ADMINISTRATORS = List.of(
        Set.of("ROLE_HOSPITAL_ADMIN"),
        RoleExpansion.expand(List.of("ROLE_SUPER_ADMIN")));
    private static final Path MAIN = Path.of("src/main/java/com/example/hms");

    /** Type#field holding a lab result value, or text that carries one (an HL7 message). */
    static final Set<String> VALUE_FIELDS = Set.of(
        "LabResultResponseDTO#resultValue", "LabResultResponseDTO#resultUnit", "LabResultResponseDTO#notes",
        "LabResultResponseDTO#referenceRanges", "LabResultResponseDTO#gradedReferenceRange",
        "LabResultResponseDTO#severityFlag", "LabResultResponseDTO#trendHistory", "LabResultResponseDTO#components",
        "LabResultResponseDTO#criticalReadBackValue", "LabResultResponseDTO#criticalReadBackRefusedValue",
        "LabResultResponseDTO#criticalCommunicationReadBack", "LabResultResponseDTO#supersededResultValue",
        "LabResultResponseDTO#supersededResultUnit", "LabResultResponseDTO#correctionReason",
        "LabResultTrendPointDTO#resultValue", "LabResultTrendPointDTO#resultUnit", "LabResultComponentResponseDTO#value",
        "PatientLabResultResponseDTO#value", "PatientLabResultResponseDTO#unit",
        "PatientLabResultResponseDTO#referenceRange", "PatientLabResultResponseDTO#notes",
        "ChartReviewDTO.ResultEntryDTO#resultValue", "ChartReviewDTO.ResultEntryDTO#resultUnit",
        "ChartReviewDTO.ResultEntryDTO#abnormalFlag",
        "AfterVisitSummaryDTO.TestResult#value", "AfterVisitSummaryDTO.TestResult#unit",
        "AfterVisitSummaryDTO.TestResult#referenceRange", "AfterVisitSummaryDTO.TestResult#abnormalFlag",
        "DoctorResultQueueItemDTO#resultValue", "DoctorResultQueueItemDTO#resultUnit",
        "MicroCultureResponseDTO#growthResult", "MicroCultureResponseDTO#gramStain", "MicroCultureResponseDTO#notes",
        "MicroCultureResponseDTO#isolates", "MicroCultureResponseDTO#corrections",
        "MicroCultureResponseDTO.Isolate#organismName", "MicroCultureResponseDTO.Isolate#organismCode",
        "MicroCultureResponseDTO.Isolate#susceptibilities", "MicroCultureResponseDTO.Susceptibility#micValue",
        "MicroCultureResponseDTO.OtherReport#growthResult", "MicroCultureResponseDTO.Correction#gramStainBefore",
        "InstrumentOutboxResponseDTO#payload", "IntegrationMessageEventDTO#payload",
        "InstrumentOutboxController.ParsedObservationView#resultValue",
        "InstrumentOutboxController.ParsedObservationView#resultUnit",
        "InstrumentOutboxController.ParsedObservationView#abnormalFlag",
        // Review of #1481 (F1): the routes a super-admin's inherited clinical roles reach.
        "DoctorResultQueueItemDTO#abnormalFlag", "LabResultComparisonDTO#trendHistory",
        "LabResultComparisonDTO.ComparisonMetadata#interpretation", "LabResultComponentResponseDTO#referenceRange",
        "LabResultComponentResponseDTO#severityFlag", "LabResultComponentResponseDTO#unit",
        "LabResultTrendPointDTO#severityFlag", "PatientSnapshotDTO.LabItem#value", "PatientSnapshotDTO.LabItem#unit",
        "PatientSnapshotDTO.LabItem#flag");

    /** A field name that reads as a result value: it must be classified in {@link #VALUE_FIELDS} or {@link #NOT_A_RESULT}. */
    private static final Pattern VALUE_NAME = Pattern.compile(
        "(?i)(resultvalue|resultunit|readbackvalue|refusedvalue|micvalue|organism(name|code)|susceptibilit(y|ies)"
            + "|growthresult|gramstain|trendhistory)");

    /** A type named for a result, whose plain {@code value}, {@code unit}, range or flag is the result's. */
    private static final Pattern RESULT_TYPE = Pattern.compile("(?i)(lab|result|observation)");
    private static final Pattern RESULT_PART = Pattern.compile(
        "(?i)(value|unit|flag|abnormalflag|severityflag|referencerange|interpretation)");

    /** Fields whose name reads as a result value and is not one, with why. */
    private static final Map<String, String> NOT_A_RESULT = Map.ofEntries(
        entry("IsolationPrecautionResponseDTO#suspectedOrganism",
            "the infection-control precaution's suspected organism: a bed-placement fact the ward boards show"),
        entry("LabInventoryItemResponseDTO#unit", "the stock unit of a reagent or consumable, not a patient's result"),
        entry("LabResultReferenceRangeDTO#unit", "the unit of the test's configured normal range, the same for every patient"),
        entry("LabTestComponentDTO#unit", "the catalogue unit of a test component, not a patient's result"),
        entry("LabTestDefinitionResponseDTO#unit", "the catalogue unit of a test definition, not a patient's result"),
        entry("LabTestReferenceRangeDTO#unit", "the unit of the test's configured normal range, the same for every patient"),
        entry("StockCheckResultDTO.StoreStock#unit", "a pharmacy stock check's dispensing unit, not a lab result"));

    /** Where a route's value is taken out for an administrator: {@code file|call}. */
    private record Redaction(String file, String call) {
    }

    private static final String LAB_RESULT_CONTROLLER = "controller/LabResultController.java";
    private static final String OUTBOX_SERVICE = "service/InstrumentOutboxServiceImpl.java";
    private static final String DASHBOARD = "service/SuperAdminDashboardServiceImpl.java";
    private static final String CONSOLE = "service/impl/SuperAdminIntegrationMessageServiceImpl.java";

    /** Route → where the value is removed for an administrator. */
    static final Map<String, Redaction> REDACTED = Map.ofEntries(
        // QA D4152 (#1411): both critical lists.
        entry("LabResultController#getCriticalResults", new Redaction(LAB_RESULT_CONTROLLER, "LabResultAdministrativeView.criticalResults(")),
        entry("LabResultController#getUnacknowledgedCriticalResults", new Redaction(LAB_RESULT_CONTROLLER, "LabResultAdministrativeView.criticalResults(")),
        // QA D5020: the instrument outbox message, and the rest of the class.
        entry("InstrumentOutboxController#getMessage", new Redaction(OUTBOX_SERVICE, ".payloadWithheld(true)")),
        entry("LabResultController#getAllLabResults", new Redaction(LAB_RESULT_CONTROLLER, "results.map(LabResultAdministrativeView::criticalResult)")),
        // Review of #1481 (F1): the routes a super-admin reaches through the roles it inherits.
        entry("LabResultController#getLabResultById", new Redaction(LAB_RESULT_CONTROLLER, "LabResultAdministrativeView.criticalResult(result)")),
        entry("LabResultController#getPendingRelease", new Redaction(LAB_RESULT_CONTROLLER, "pending.map(LabResultAdministrativeView::criticalResult)")),
        entry("LabResultController#compareLabResult", new Redaction(LAB_RESULT_CONTROLLER, "LabValueRedaction.comparison(comparison)")),
        entry("LabResultController#compareSequentialResults", new Redaction(LAB_RESULT_CONTROLLER, "LabValueRedaction.comparisons(comparisons)")),
        entry("MeController#getResultReviewQueue", new Redaction("controller/MeController.java", "LabValueRedaction.resultQueue(items)")),
        entry("MeController#getPatientSnapshot", new Redaction("controller/MeController.java", "LabValueRedaction.snapshot(snapshot)")),
        entry("PatientController#getDoctorRecord", new Redaction("controller/PatientController.java", "LabResultAdministrativeView.results(response.getLabResults())")),
        entry("Hl7InboundController#inbound", new Redaction("controller/Hl7InboundController.java", "LabResultAdministrativeView.criticalResult(created)")),
        entry("PatientLabResultController#listLabResults", new Redaction("controller/PatientLabResultController.java", "LabValueRedaction.patientLabResults(results)")),
        entry("ChartReviewController#getChartReview", new Redaction("service/impl/ChartReviewServiceImpl.java", "LabValueRedaction.chartResults(results)")),
        // Review of #1481 (F5): in the service, so the encounter's own patient keeps their values.
        entry("EncounterController#getAfterVisitSummary", new Redaction("service/EncounterServiceImpl.java", "LabValueRedaction.afterVisitSummary(avs)")),
        entry("MicroCultureController#getCulture", new Redaction("controller/MicroCultureController.java", "LabValueRedaction.microCulture(culture)")),
        entry("MicroCultureController#listCultures", new Redaction("controller/MicroCultureController.java", "cultures.map(LabValueRedaction::microCulture)")),
        entry("PatientMicroCultureController#getForPatient", new Redaction("controller/PatientMicroCultureController.java", "LabValueRedaction.microCultures(cultures)")),
        entry("SuperAdminDashboardController#getRecentLabResults", new Redaction(DASHBOARD, "LabResultAdministrativeView.results(")),
        entry("SuperAdminDashboardController#getRecentActivity", new Redaction(DASHBOARD, ".labResults(self.getRecentLabResults(limit, locale))")),
        entry("SuperAdminIntegrationMessageController#getById", new Redaction(CONSOLE, ".payload(consolePayload(event))")),
        entry("SuperAdminIntegrationMessageController#replay", new Redaction(CONSOLE, ".payload(consolePayload(event))")));

    /** Route → why no stored lab value leaves it, with the call that makes it so ({@code file|call}). */
    private record Reason(String why, String file, String call) {
    }

    static final Map<String, Reason> NO_STORED_VALUE = Map.ofEntries(
        entry("InstrumentOutboxController#searchQueue", new Reason("list rows: the payload is never set",
            OUTBOX_SERVICE, ".content(result.getContent().stream().map(this::toSummaryDTO).toList())")),
        entry("InstrumentOutboxController#getMessagesForOrder", new Reason("summary rows: the payload is never set",
            OUTBOX_SERVICE, ".map(this::toSummaryDTO)")),
        entry("InstrumentOutboxController#retryMessage", new Reason("the requeued row as a summary: no payload",
            OUTBOX_SERVICE, "return toSummaryDTO(saved);")),
        entry("InstrumentOutboxController#ingestHl7Message", new Reason(
            "parses the message the caller just sent and stores nothing: it hands back their own text",
            "controller/InstrumentOutboxController.java", "hl7v2MessageBuilder.parseOruR01(hl7Message)")),
        entry("SuperAdminIntegrationMessageController#search", new Reason("the search rows carry no payload",
            CONSOLE, ".payload(null)")),
        entry("PatientPortalController#getProxyLabResults", new Reason(
            "the caller's own family access: a grant the patient gave this person, checked per patient",
            "controller/PatientPortalController.java", "getProxyLabResults(")),
        entry("PatientPortalController#getProxyRecords", new Reason(
            "the caller's own family access: a grant the patient gave this person, checked per patient",
            "controller/PatientPortalController.java", "getProxyRecords(")),
        // Review of #1481 (F1): a super-admin inherits PATIENT, so the /me/patient routes admit it; they answer
        // only the caller's own patient record, resolved from their own login.
        entry("PatientPortalController#getHealthSummary", new Reason(
            "the caller's own patient record, resolved from their own login",
            "controller/PatientPortalController.java", "portalService.getHealthSummary(auth, locale)")),
        entry("PatientPortalController#getMyLabResults", new Reason(
            "the caller's own patient record, resolved from their own login",
            "controller/PatientPortalController.java", "portalService.getMyLabResults(auth, limit)")));

    static String name(HandlerMethod handler) {
        return handler.getBeanType().getSimpleName() + "#" + handler.getMethod().getName();
    }

    static boolean reachedByAnAdministrator(HandlerMethod handler) {
        for (Set<String> administrator : ADMINISTRATORS) {
            if (!RoleExpression.NO.equals(RoleExpression.admits(handler, administrator))) {
                return true;
            }
        }
        return false;
    }

    @Test
    @DisplayName("every route an administrator reaches that carries a result value is redacted or reasoned")
    void everyValueRouteAnAdministratorReachesIsPlaced() {
        Map<String, Set<String>> reaching = new TreeMap<>();
        ControllerMappingRegistry.mapping().getHandlerMethods().forEach((info, handler) -> {
            if (!reachedByAnAdministrator(handler)) {
                return;
            }
            Set<String> values = new TreeSet<>();
            walk(handler.getMethod().getGenericReturnType(), new HashSet<>(), values, new TreeSet<>());
            if (!values.isEmpty()) {
                reaching.computeIfAbsent(name(handler), k -> new TreeSet<>()).addAll(values);
            }
        });
        Set<String> unplaced = new TreeSet<>(reaching.keySet());
        unplaced.removeAll(REDACTED.keySet());
        unplaced.removeAll(NO_STORED_VALUE.keySet());
        Map<String, Set<String>> detail = new TreeMap<>(reaching);
        detail.keySet().retainAll(unplaced);
        assertThat(detail)
            .as("redact the value for ClinicalActor.isAdministrativeLabReader() and list the route in REDACTED, "
                + "refuse the administrator, or say in NO_STORED_VALUE why no stored value leaves it")
            .isEmpty();

        Set<String> stale = new TreeSet<>(REDACTED.keySet());
        stale.addAll(NO_STORED_VALUE.keySet());
        stale.removeAll(reaching.keySet());
        assertThat(stale).as("listed, and no administrator reaches a value there any more: remove it").isEmpty();
    }

    @Test
    @DisplayName("each recorded route still makes the call that takes the value out")
    void eachRecordedCallIsThere() throws IOException {
        Set<String> missing = new TreeSet<>();
        for (Map.Entry<String, Redaction> redacted : REDACTED.entrySet()) {
            if (!source(redacted.getValue().file()).contains(redacted.getValue().call())) {
                missing.add(redacted.getKey() + " → " + redacted.getValue().file() + ": " + redacted.getValue().call());
            }
        }
        for (Map.Entry<String, Reason> reasoned : NO_STORED_VALUE.entrySet()) {
            if (!source(reasoned.getValue().file()).contains(reasoned.getValue().call())) {
                missing.add(reasoned.getKey() + " → " + reasoned.getValue().file() + ": " + reasoned.getValue().call());
            }
        }
        assertThat(missing).isEmpty();
    }

    @Test
    @DisplayName("every redacting route applies the administrator test, not an unconditional copy")
    void theRedactingRoutesAskWhoIsReading() throws IOException {
        Set<String> unconditional = new TreeSet<>();
        for (Map.Entry<String, Redaction> redacted : REDACTED.entrySet()) {
            String file = redacted.getValue().file();
            String text = source(file);
            boolean asks = text.contains("isAdministrativeLabReader()") || text.contains("holdsOwnRoleWhereTheRequestActs(")
                // The platform screens are administrators' screens only (hasRole('SUPER_ADMIN') alone).
                || file.equals(DASHBOARD) || file.equals(CONSOLE);
            if (!asks) {
                unconditional.add(redacted.getKey());
            }
        }
        assertThat(unconditional).isEmpty();
    }

    @Test
    @DisplayName("a field named like a result value in an administrator's answer is classified")
    void aResultNamedFieldIsClassified() {
        Set<String> named = new TreeSet<>();
        ControllerMappingRegistry.mapping().getHandlerMethods().forEach((info, handler) -> {
            if (reachedByAnAdministrator(handler)) {
                walk(handler.getMethod().getGenericReturnType(), new HashSet<>(), new TreeSet<>(), named);
            }
        });
        named.removeAll(VALUE_FIELDS);
        named.removeAll(NOT_A_RESULT.keySet());
        assertThat(named).as("add the field to VALUE_FIELDS (then place every route that reaches it), "
            + "or say in NOT_A_RESULT why it is not a result").isEmpty();
    }

    private static String source(String relative) throws IOException {
        return Files.readString(MAIN.resolve(relative), StandardCharsets.UTF_8);
    }

    private static void walk(Type type, Set<Class<?>> seen, Set<String> values, Set<String> named) {
        if (type instanceof WildcardType wildcard) {
            for (Type bound : wildcard.getUpperBounds()) {
                walk(bound, seen, values, named);
            }
        } else if (type instanceof ParameterizedType parameterized) {
            for (Type argument : parameterized.getActualTypeArguments()) {
                walk(argument, seen, values, named);
            }
        } else if (type instanceof Class<?> raw && raw.getName().startsWith("com.example.hms.") && !raw.isEnum()
                && seen.add(raw)) {
            String owner = raw.getEnclosingClass() == null ? raw.getSimpleName()
                : raw.getEnclosingClass().getSimpleName() + "." + raw.getSimpleName();
            for (Field field : raw.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers())) {
                    continue;
                }
                String key = owner + "#" + field.getName();
                if (VALUE_FIELDS.contains(key)) {
                    values.add(key);
                }
                if (VALUE_NAME.matcher(field.getName()).find()
                        || (RESULT_TYPE.matcher(owner).find() && RESULT_PART.matcher(field.getName()).matches())) {
                    named.add(key);
                }
                walk(field.getGenericType(), seen, values, named);
            }
        }
    }
}

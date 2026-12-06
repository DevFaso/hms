package com.example.hms.architecture;

import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA D6501 class guard: every place that writes a lab result's value goes through
 * {@code LabResultEntryGuard.requireMayEnterResult}, the single rule for who may enter a result
 * for which test (bedside roles: point-of-care tests only; cultures, blood grouping and
 * compatibility: the laboratory only).
 *
 * <p>D6501 itself was the culture rule living in one controller (micro-cultures) while
 * {@code POST /lab-results} let the same culture in. So the scan is not of endpoints but of the
 * code that writes the value: a new writer anywhere fails here until it is either guarded or
 * listed below with the reason it is not a person entering a result.
 */
@DisplayName("Every lab result value write goes through LabResultEntryGuard")
class LabResultValueWritePathsGuardTest {

    private static final Path MAIN = Paths.get("src/main/java/com/example/hms");
    private static final String GUARD_CALL = "labResultEntryGuard.requireMayEnterResult(";
    private static final String SERVICE = "service/LabResultServiceImpl.java";

    /** What writes a value: a LabResult built or mapped from a request, or its value / components set. */
    private static final Pattern VALUE_WRITE = Pattern.compile(
        "\\bLabResult\\.builder\\(\\)|\\blabResultMapper\\.toEntity\\(|\\b(?!request\\b)(\\w+)\\.set(ResultValue|Components)\\(");

    /** Files that write a value, and why. GUARDED files are checked method by method. */
    private static final Map<String, String> WRITERS = new TreeMap<>(Map.of(
        SERVICE, "GUARDED: POST/PUT /lab-results and the HL7 inbound adapter (createIngestedLabResult)",
        "mapper/LabResultMapper.java", "the request-to-entity builder; called only from the guarded service",
        "service/integration/impl/MllpInboundLabServiceImpl.java",
            "analyzer over MLLP: a machine in the laboratory, no person entering a result",
        "bootstrap/DevSyntheticDataSeeder.java", "dev-only synthetic data, no request",
        "service/support/LabValueRedaction.java", "clears the value on response DTOs, not the entity",
        "mapper/LabTestDefinitionMapper.java", "a test definition's components, not a result"));

    /** The only callers of the service's entry methods, each a user-triggered endpoint. */
    private static final Map<String, String> ENTRY_CALLERS = new TreeMap<>(Map.of(
        "controller/LabResultController.java", "POST /lab-results, PUT /lab-results/{id}",
        "controller/Hl7InboundController.java", "the HL7 inbound adapter (interface accounts under a lab role)"));

    private static final Pattern ENTRY_CALL = Pattern.compile(
        "\\blabResultService\\.(createLabResult|createIngestedLabResult|updateLabResult)\\(");

    private static Map<String, String> sources() throws IOException {
        Map<String, String> out = new TreeMap<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String rel = MAIN.relativize(file).toString().replace('\\', '/');
                out.put(rel, SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8)));
            }
        }
        return out;
    }

    @Test
    @DisplayName("every file that writes a result value is known")
    void everyValueWriterIsKnown() throws IOException {
        List<String> writers = new ArrayList<>();
        sources().forEach((file, code) -> {
            if (file.startsWith("payload/")) {
                return;
            }
            // Listed once per file; a setter on something other than a LabResult entity (DTOs,
            // definitions) is classified by file in WRITERS, and the guarded service method by method.
            if (VALUE_WRITE.matcher(code).find()) {
                writers.add(file);
            }
        });
        assertThat(writers)
            .as("QA D6501: a new place writes a lab result value; route it through LabResultEntryGuard"
                + SourceScan.MANDATE)
            .containsExactlyInAnyOrderElementsOf(WRITERS.keySet());
    }

    @Test
    @DisplayName("each method of the result service that writes a value calls the entry guard first")
    void serviceWritesAreGuarded() throws IOException {
        String code = sources().get(SERVICE);
        List<String> unguarded = new ArrayList<>();
        Matcher m = VALUE_WRITE.matcher(code);
        while (m.find()) {
            String body = enclosingMethodBody(code, m.start());
            int writeAt = body.indexOf(m.group());
            int guardAt = body.indexOf(GUARD_CALL);
            if (guardAt < 0 || guardAt > writeAt) {
                unguarded.add("line " + SourceScan.lineOf(code, m.start()) + ": " + m.group());
            }
        }
        assertThat(unguarded).as("QA D6501: a result value written before LabResultEntryGuard" + SourceScan.MANDATE)
            .isEmpty();
    }

    @Test
    @DisplayName("an amended result is judged on the order it now names, too")
    void updateJudgesTheNewOrder() throws IOException {
        String update = SourceScan.methodBody(sources().get(SERVICE), "updateLabResult");
        assertThat(update).isNotNull();
        String newOrder = "labResultEntryGuard.requireMayEnterResult(labOrder.getLabTestDefinition())";
        assertThat(update).contains(newOrder);
        assertThat(update.indexOf(newOrder))
            .as("...before the value is set")
            .isLessThan(update.indexOf("labResult.setResultValue("));
    }

    @Test
    @DisplayName("the mapper's builder is used only by the guarded service")
    void mapperBuilderOnlyFromTheGuardedService() throws IOException {
        List<String> users = new ArrayList<>();
        sources().forEach((file, code) -> {
            if (code.contains("labResultMapper.toEntity(")) {
                users.add(file);
            }
        });
        assertThat(users).containsExactly(SERVICE);
    }

    @Test
    @DisplayName("the service's entry methods are reached only from known endpoints")
    void entryMethodsHaveKnownCallers() throws IOException {
        List<String> callers = new ArrayList<>();
        sources().forEach((file, code) -> {
            if (ENTRY_CALL.matcher(code).find()) {
                callers.add(file);
            }
        });
        assertThat(callers)
            .as("QA D6501: a new caller of the lab result entry methods" + SourceScan.MANDATE)
            .containsExactlyInAnyOrderElementsOf(ENTRY_CALLERS.keySet());
    }

    @Test
    @DisplayName("the lab roles rule is on unless switched off on purpose")
    void enforcementIsOnByDefault() throws IOException {
        String guard = sources().get("service/lab/LabResultEntryGuard.java");
        assertThat(guard).contains("${hms.lab.point-of-care-enforcement.enabled:true}");
        String properties = Files.readString(Paths.get("src/main/resources/application.properties"),
            StandardCharsets.UTF_8);
        assertThat(properties)
            .contains("hms.lab.point-of-care-enforcement.enabled=${LAB_POINT_OF_CARE_ENFORCEMENT_ENABLED:true}");
    }

    /** The body of the method declaration that encloses {@code index}. */
    private static String enclosingMethodBody(String code, int index) {
        Matcher decl = Pattern.compile("(?m)^\\s*(?:public|protected|private)[^;{=()]*\\s\\w+\\s*\\(").matcher(code);
        String best = "";
        while (decl.find() && decl.start() < index) {
            int open = code.indexOf('(', decl.end() - 1);
            int close = SourceScan.closingParen(code, open);
            int brace = SourceScan.indexOfOutsideLiterals(code, '{', close);
            int semicolon = SourceScan.indexOfOutsideLiterals(code, ';', close);
            if (brace < 0 || (semicolon >= 0 && semicolon < brace)) {
                continue;
            }
            int end = SourceScan.closingBrace(code, brace);
            if (brace < index && index < end) {
                best = code.substring(brace, end + 1);
            }
        }
        return best;
    }
}

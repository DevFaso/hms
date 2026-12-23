package com.example.hms.architecture;

import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * R116-P2-02 guard. A reflex rule fired when a result was ENTERED: a value of 1,42 ordered an NFS (rule
 * &gt; 1,2), the value was returned, corrected to 0,58 and validated, and the NFS stayed ordered and billed. Its
 * clinical indication read « Reflex from order: &lt;uuid&gt; », English and a raw id, for the doctor and the
 * laboratory. This keeps both from coming back, across the class:
 * <ul>
 *   <li>a reflex order is created only by the reconciliation that runs on a VALIDATED result: the creation is
 *       called only from it, and it is called only from the release itself, from the HL7 release notice, or
 *       inside a block guarded by {@code isReleased()};</li>
 *   <li>no other production class writes the reflex provenance (it would be a second, unguarded way to add
 *       one);</li>
 *   <li>no clinical indication or medical-necessity note an order STORES is composed from an English sentence
 *       or from an id.</li>
 * </ul>
 */
@DisplayName("Reflex orders follow a validated result, and stored indications carry no English or raw id")
class LabReflexOnValidationGuardTest {

    private static final Path MAIN = Paths.get("src/main/java/com/example/hms");
    private static final Path LAB_RESULTS = MAIN.resolve("service/LabResultServiceImpl.java");

    private static final String CREATE = "createReflexChildOrder";
    private static final String RECONCILE = "reflexOnValidatedResult";
    /** Per-rule step of the reconciliation: the only caller of {@link #CREATE}, itself called only by RECONCILE. */
    private static final String RECONCILE_RULE = "reconcileRule";
    /** Where the validated-result reconciliation may be called from. */
    private static final Set<String> VALIDATION_PATHS = Set.of(
        "doReleaseLabResult", "announceReleasedResult", "createLabResult");

    private static final Pattern METHOD_HEADER = Pattern.compile(
        "(?m)^    (?:public|private|protected)[^\\n;=]*?\\b(\\w+)\\s*\\([^;{]*\\)\\s*(?:throws [\\w., ]+)?\\{");
    private static final Pattern INDICATION_SINK = Pattern.compile(
        "(?:\\.|\\bset)(?:clinicalIndication|ClinicalIndication|medicalNecessityNote|MedicalNecessityNote)\\s*\\(");
    private static final Pattern LITERAL = Pattern.compile("\"((?:[^\"\\\\]|\\\\.)*)\"");
    /** Two words of two letters or more: prose, not a key or a code. */
    private static final Pattern TWO_WORDS = Pattern.compile("[A-Za-z]{2}\\s+[A-Za-z]{2}");
    private static final Pattern CONSTANT = Pattern.compile("\\b([A-Z][A-Z0-9_]{2,})\\b");
    private static final Pattern ID_TEXT = Pattern.compile("\\bget\\w*Id\\s*\\(\\s*\\)|\\bUUID\\b|\\.id\\b");
    private static final Pattern PROVENANCE_WRITE = Pattern.compile(
        "(?:\\.|\\bset)(?:reflexParentOrderId|ReflexParentOrderId|reflexRuleId|ReflexRuleId)\\s*\\(");

    @Test
    @DisplayName("a reflex order is created only from the validated-result reconciliation")
    void reflexCreationIsReachableOnlyFromTheValidationPath() throws IOException {
        String source = SourceScan.stripComments(Files.readString(LAB_RESULTS, StandardCharsets.UTF_8));

        List<Integer> creations = callSites(source, CREATE);
        assertThat(creations).as("the reflex order is still created somewhere").isNotEmpty();
        for (int at : creations) {
            assertThat(enclosingMethod(source, at)).as(CREATE + " is called only from " + RECONCILE_RULE)
                .isEqualTo(RECONCILE_RULE);
        }
        List<Integer> ruleSteps = callSites(source, RECONCILE_RULE);
        assertThat(ruleSteps).as("the reconciliation still walks its rules").isNotEmpty();
        for (int at : ruleSteps) {
            assertThat(enclosingMethod(source, at)).as(RECONCILE_RULE + " is called only from " + RECONCILE)
                .isEqualTo(RECONCILE);
        }

        List<Integer> reconciliations = callSites(source, RECONCILE);
        assertThat(reconciliations).as("the release path still reconciles reflex orders").isNotEmpty();
        List<String> unguarded = new ArrayList<>();
        for (int at : reconciliations) {
            String method = enclosingMethod(source, at);
            int bodyStart = methodBodyStart(source, at);
            boolean releasedBefore = source.substring(bodyStart, at).contains("setReleased(true)");
            boolean insideReleasedBlock = innermostBlockHeader(source, bodyStart, at).contains("isReleased()");
            if (!VALIDATION_PATHS.contains(method) || !(releasedBefore || insideReleasedBlock)) {
                unguarded.add(method + " @" + at);
            }
        }
        assertThat(unguarded).as("calls of %s outside a validated (released) result", RECONCILE).isEmpty();
    }

    @Test
    @DisplayName("only the lab result service writes the reflex provenance of an order")
    void noOtherClassWritesReflexProvenance() throws IOException {
        List<String> writers = new ArrayList<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                if (file.endsWith("LabResultServiceImpl.java")) {
                    continue;
                }
                String source = SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8));
                if (PROVENANCE_WRITE.matcher(source).find()) {
                    writers.add(MAIN.relativize(file).toString());
                }
            }
        }
        // The entity declares it; the mapper copies it onto the response DTO (its builder steps share the names).
        writers.removeIf(name -> Set.of("model/LabOrder.java", "mapper/LabOrderMapper.java")
            .contains(name.replace('\\', '/')));
        assertThat(writers).as("classes that write an order's reflex provenance").isEmpty();
    }

    @Test
    @DisplayName("no stored clinical indication or necessity note is an English sentence or carries an id")
    void noStoredIndicationIsEnglishProseOrARawId() throws IOException {
        List<String> offenders = new ArrayList<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String relative = MAIN.relativize(file).toString().replace('\\', '/');
                // The synthetic data seeder writes dev-only rows; the DTOs and the entity only declare the field.
                if (relative.equals("bootstrap/DevSyntheticDataSeeder.java") || relative.startsWith("payload/")
                        || relative.startsWith("model/")) {
                    continue;
                }
                String source = SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8));
                Matcher sink = INDICATION_SINK.matcher(source);
                while (sink.find()) {
                    int open = sink.end() - 1;
                    int close = SourceScan.closingParen(source, open);
                    if (close < 0) {
                        continue;
                    }
                    String argument = source.substring(open + 1, close);
                    if (composesProse(source, argument) || ID_TEXT.matcher(withoutLiterals(argument)).find()) {
                        offenders.add(relative + ": " + argument.strip());
                    }
                }
            }
        }
        assertThat(offenders).as("stored indications composed from English text or an id").isEmpty();
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    /** A literal with words in it, written directly or through a String constant of the same file. */
    private static boolean composesProse(String source, String argument) {
        List<String> literals = new ArrayList<>();
        Matcher literal = LITERAL.matcher(argument);
        while (literal.find()) {
            literals.add(literal.group(1));
        }
        Matcher constant = CONSTANT.matcher(withoutLiterals(argument));
        while (constant.find()) {
            Matcher declared = Pattern.compile("\\bString\\s+" + constant.group(1) + "\\s*=\\s*\"((?:[^\"\\\\]|\\\\.)*)\"")
                .matcher(source);
            if (declared.find()) {
                literals.add(declared.group(1));
            }
        }
        return literals.stream().anyMatch(text -> TWO_WORDS.matcher(text).find());
    }

    private static String withoutLiterals(String text) {
        return LITERAL.matcher(text).replaceAll("\"\"");
    }

    /** Every call of {@code method(} that is not its declaration. */
    private static List<Integer> callSites(String source, String method) {
        List<Integer> sites = new ArrayList<>();
        Matcher call = Pattern.compile("\\b" + method + "\\s*\\(").matcher(source);
        while (call.find()) {
            String before = source.substring(Math.max(0, call.start() - 40), call.start());
            if (!before.matches("(?s).*\\bvoid\\s+$")) {
                sites.add(call.start());
            }
        }
        return sites;
    }

    private static String enclosingMethod(String source, int at) {
        String name = null;
        Matcher header = METHOD_HEADER.matcher(source);
        while (header.find() && header.start() < at) {
            name = header.group(1);
        }
        return name;
    }

    private static int methodBodyStart(String source, int at) {
        int start = 0;
        Matcher header = METHOD_HEADER.matcher(source);
        while (header.find() && header.start() < at) {
            start = header.end();
        }
        return start;
    }

    /** The text that opens the innermost block around {@code at} (its {@code if (…)}), from the method body. */
    private static String innermostBlockHeader(String source, int bodyStart, int at) {
        Deque<Integer> open = new ArrayDeque<>();
        for (int i = bodyStart; i < at; i++) {
            int skipped = SourceScan.endOfLiteralOrComment(source, i);
            if (skipped >= 0) {
                i = skipped;
                continue;
            }
            char ch = source.charAt(i);
            if (ch == '{') {
                open.push(i);
            } else if (ch == '}' && !open.isEmpty()) {
                open.pop();
            }
        }
        if (open.isEmpty()) {
            return "";
        }
        int brace = open.peek();
        int from = Math.max(source.lastIndexOf(';', brace), Math.max(source.lastIndexOf('}', brace - 1),
            source.lastIndexOf('{', brace - 1)));
        return source.substring(from + 1, brace);
    }
}

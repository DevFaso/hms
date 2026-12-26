package com.example.hms.architecture;

import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Review of #1798 (R117-D-11): an order written in a measure (« 100 mL ») is filled from stock counted in
 * containers that state it (« flacon de 100 mL »). One rule turns the measure into containers,
 * {@code DispenseUnitForms#containerRelease}: whole containers leave, what leaves counts on the order, and a
 * controlled substance never leaves above it. The first version rounded in one creation path only and asked only
 * the stock item whether it was controlled, so a part of a bottle took two bottles and the stock check said « in
 * stock » of a fill that was refused.
 *
 * <p>Every method of the server that reads what one container holds of an order's measure is filed below, with how
 * it applies the rule. A new one fails here until it is filed; a method that stops asking the rule fails too.
 */
@DisplayName("Review of #1798: an order's measure becomes stock containers by one rule, on every path")
class ContainerReleaseGuardTest {

    private static final Path MAIN = Path.of("src/main/java");
    private static final Path RULE = MAIN.resolve("com/example/hms/service/pharmacy/DispenseUnitForms.java");
    private static final Path FILL = MAIN.resolve("com/example/hms/service/pharmacy/DispenseServiceImpl.java");
    private static final String PER_CONTAINER = "DispenseUnitForms.measurePerContainer(";
    /** A call of the rule, on one line or broken after the class name. */
    private static final Pattern RELEASE = Pattern.compile("DispenseUnitForms\\s*\\.containerRelease\\(");

    /** How a method that reads a container's measure applies the rule. */
    private enum Applies {
        /** Asks {@code containerRelease} itself. */
        ASKS_THE_RULE,
        /** Hands the measure to the method named, which asks the rule. */
        HANDS_OVER,
        /** Converts a stock total for display only; what it covers is decided by the method named. */
        DISPLAY_ONLY
    }

    private record Filed(Applies how, String through) {
    }

    /** {@code File#method} of every reader of a container's measure. */
    private static final Map<String, Filed> READERS = Map.of(
        // The fill and the fill prepared for collection (both create through validateFill).
        "DispenseServiceImpl#validateFill", new Filed(Applies.HANDS_OVER, "countInContainers"),
        "DispenseServiceImpl#countInContainers", new Filed(Applies.ASKS_THE_RULE, null),
        // The lot picker (unitFits, orderMeasurePerContainer).
        "DispenseServiceImpl#withProduct", new Filed(Applies.ASKS_THE_RULE, null),
        // The stock check of the routing page.
        "StockOutRoutingServiceImpl#fillAccepts", new Filed(Applies.ASKS_THE_RULE, null),
        "StockOutRoutingServiceImpl#inOrderUnit", new Filed(Applies.DISPLAY_ONLY, "fillAccepts"));

    private static final Pattern METHOD = Pattern.compile(
        "(?m)^    (?:(?:public|private|protected|static|final)\\s+)*[\\w<>\\[\\].,? ]+?\\s+(\\w+)\\s*\\(");

    @Test
    @DisplayName("every reader of a container's measure is filed, and applies the rule as filed")
    void everyReaderOfAContainersMeasureAppliesTheRule() throws IOException {
        Map<String, String> readers = new TreeMap<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                if (file.getFileName().toString().equals("DispenseUnitForms.java")) {
                    continue;
                }
                String code = SourceScan.stripComments(Files.readString(file).replace("\r\n", "\n"));
                if (!code.contains(PER_CONTAINER)) {
                    continue;
                }
                String type = file.getFileName().toString().replace(".java", "");
                Matcher m = METHOD.matcher(code);
                Set<String> names = new TreeSet<>();
                while (m.find()) {
                    names.add(m.group(1));
                }
                for (String name : names) {
                    String body = SourceScan.methodBody(code, name);
                    if (body != null && body.contains(PER_CONTAINER)) {
                        readers.put(type + "#" + name, body);
                    }
                }
                int inMethods = readers.entrySet().stream().filter(e -> e.getKey().startsWith(type + "#"))
                    .mapToInt(e -> count(e.getValue(), PER_CONTAINER)).sum();
                assertThat(inMethods).as("every read of a container's measure in %s is inside a method found", type)
                    .isEqualTo(count(code, PER_CONTAINER));
            }
        }
        assertThat(readers.keySet()).as("file a new reader of a container's measure, with how it applies "
            + "DispenseUnitForms.containerRelease").containsExactlyInAnyOrderElementsOf(READERS.keySet());

        for (Map.Entry<String, Filed> filed : READERS.entrySet()) {
            String body = readers.get(filed.getKey());
            Filed how = filed.getValue();
            if (how.how() == Applies.ASKS_THE_RULE) {
                assertThat(body).as(filed.getKey()).containsPattern(RELEASE);
            } else {
                assertThat(body).as("%s keeps no rule of its own", filed.getKey()).doesNotContainPattern(RELEASE);
                if (how.how() == Applies.HANDS_OVER) {
                    assertThat(body).as("%s rounds nothing itself", filed.getKey())
                        .doesNotContain("RoundingMode").doesNotContain(".divide(");
                }
                String type = filed.getKey().substring(0, filed.getKey().indexOf('#'));
                assertThat(READERS.get(type + "#" + how.through())).as("%s goes through a filed method", filed.getKey())
                    .isNotNull().extracting(Filed::how).isEqualTo(Applies.ASKS_THE_RULE);
            }
        }
        // The hand-over named is real: validateFill gives the measure to countInContainers.
        assertThat(readers.get("DispenseServiceImpl#validateFill")).contains("countInContainers(");
    }

    @Test
    @DisplayName("containers are counted in one place, and « controlled » is the order's or the stock item's")
    void containersAreCountedInOnePlace() throws IOException {
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String code = SourceScan.stripComments(Files.readString(file).replace("\r\n", "\n"));
                boolean rule = file.getFileName().toString().equals("DispenseUnitForms.java");
                boolean fill = file.getFileName().toString().equals("DispenseServiceImpl.java");
                // The bare ceiling is the rule's own step; the fill uses it once, for the quantity asked of it.
                assertThat(count(code, "containersFor(")).as("containersFor in %s", file.getFileName())
                    .isEqualTo(rule ? 2 : fill ? 1 : 0);
                if (!rule && RELEASE.matcher(code).find()) {
                    assertThat(code).as("%s: controlled by the order (PrescriptionControlledResolver)",
                        file.getFileName()).contains("controlledResolver.isControlled(prescription)");
                    assertThat(code).as("%s: or by the stock item", file.getFileName())
                        .contains("ControlledStockWitness.isControlled(");
                }
            }
        }
        String ruleCode = SourceScan.stripComments(Files.readString(RULE).replace("\r\n", "\n"));
        assertThat(SourceScan.methodBody(ruleCode, "containerRelease"))
            .as("a controlled substance never leaves above what is owed").contains("controlled ?");
    }

    @Test
    @DisplayName("every path that creates a fill validates it first: the fill and the fill prepared for collection")
    void everyCreationPathValidatesTheFill() throws IOException {
        String fill = SourceScan.stripComments(Files.readString(FILL).replace("\r\n", "\n"));
        assertThat(count(fill, "dispenseMapper.toEntity(")).as("fills created").isEqualTo(2)
            .isEqualTo(count(fill, "= validateFill("));
        assertThat(count(fill, "fill.stampOrderedPacks(dispense)")).as("each keeps what counts on the order")
            .isEqualTo(2);
        for (String path : new String[] {"createDispenseTransactionally", "markReadyForCollectionTransactionally"}) {
            String body = SourceScan.methodBody(fill, path);
            assertThat(body).as(path).isNotNull().contains("validateFill(").contains("dispenseMapper.toEntity(")
                .contains("fill.stampOrderedPacks(dispense)");
        }
        // No other class of the server builds a fill row.
        try (Stream<Path> files = Files.walk(MAIN)) {
            Set<String> builders = new TreeSet<>();
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String code = SourceScan.stripComments(Files.readString(file));
                if (code.contains("Dispense.builder()") || code.contains("new Dispense()")
                    || code.contains("dispenseMapper.toEntity(")) {
                    builders.add(file.getFileName().toString());
                }
            }
            assertThat(builders).containsExactlyInAnyOrder("DispenseMapper.java", "DispenseServiceImpl.java");
        }
    }

    private static int count(String code, String token) {
        int n = 0;
        for (int at = code.indexOf(token); at >= 0; at = code.indexOf(token, at + token.length())) {
            n++;
        }
        return n;
    }
}

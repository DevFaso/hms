package com.example.hms.security.audit;

import com.example.hms.enums.AuditEventType;
import com.sun.source.tree.ConditionalExpressionTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.LiteralTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreeScanner;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import javax.tools.ToolProvider;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import static com.example.hms.enums.AuditEventType.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Independent of the production projection. A new writer must classify each detail here. */
class LabAuditKeyContractTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Map<String, Object> FLAGS = Map.of("criticalReadBack", true, "selfAcknowledged", false);
    private static final Map<String, Object> REASON = Map.of("reason", "verify");
    private static final Map<AuditEventType, Map<String, Object>> ALLOWED = Map.ofEntries(
        Map.entry(LAB_RESULT_ACKNOWLEDGED, FLAGS), // historical read-backs
        Map.entry(LAB_CRITICAL_READ_BACK, FLAGS),
        Map.entry(LAB_RETURN_REASON, REASON),
        Map.entry(LAB_RESULT_CORRECTED, Map.of("reason", "verify",
            "changedFields", List.of("resultValue", "resultUnit", "components", "notes", "resultDate"))),
        Map.entry(LAB_AMENDMENT_APPLIED, Map.of("resultId", UUID.randomUUID().toString())),
        Map.entry(LAB_SPECIMEN_COLLECTED, REASON),
        Map.entry(LAB_SPECIMEN_RECOLLECTED, REASON),
        Map.entry(LAB_SPECIMEN_RECEIVED, REASON),
        Map.entry(LAB_SPECIMEN_REJECTED, REASON),
        Map.entry(LAB_RULE_UPDATED, Map.of("active", true)),
        Map.entry(LAB_POC_CHANGED, Map.of("testCode", "TEST", "from", false, "to", true)),
        Map.entry(LAB_SENSITIVITY_CHANGED, Map.of("testCode", "TEST", "from", "null", "to", "GENETIC")),
        Map.entry(LAB_SENSITIVITY_RECOMMENDATION_APPLIED, Map.of("testCode", "TEST", "from", "null",
            "to", "GENETIC", "matchedOn", "CODE", "mapping", "2026-11-20-provisional"))
    );
    private static final Set<String> CLINICAL = Set.of("oldValue", "newValue", "value", "resultValue",
        "resultUnit", "resultDate", "components", "notes", "criticalReadBackValue", "matchedText");

    @Test
    void projectionRetainsExactlyTheApprovedDetailsForEveryLabType() {
        for (AuditEventType type : AuditEventType.values()) {
            if (!type.name().startsWith("LAB_")) continue;
            var expected = ALLOWED.getOrDefault(type, Map.of());
            var input = new LinkedHashMap<>(expected);
            CLINICAL.forEach(key -> input.put(key, "hidden"));
            input.put("unclassified", "hidden");
            input.put("components", List.of(Map.of("value", "hidden")));
            String filtered = LabAuditDetails.safe(type, JSON.writeValueAsString(input));
            if (expected.isEmpty()) {
                assertThat(filtered).as(type.name()).isNull();
            } else {
                assertThat((Object) JSON.readTree(filtered)).as(type.name()).isEqualTo(JSON.valueToTree(expected));
            }
        }
    }

    @Test
    void everyWrittenKeyHasADecisionAndEveryCurrentContractHasAWriter() throws IOException {
        Writers scanner;
        try (var paths = Files.walk(Path.of("src/main/java/com/example/hms"))) {
            scanner = scan(paths.filter(path -> path.toString().endsWith(".java"))
                .filter(LabAuditKeyContractTest::labWriter).toList());
        }
        ALLOWED.forEach((type, fields) -> {
            if (type != LAB_RESULT_ACKNOWLEDGED) {
                assertThat(scanner.written.get(type)).as(type.name()).containsAll(fields.keySet());
            }
        });
    }

    @Test
    void unknownKeyInAnExistingWriterFailsTheGuard(@org.junit.jupiter.api.io.TempDir Path directory) throws IOException {
        Path sample = Files.writeString(directory.resolve("Example.java"), """
            class Example {
                void audit() {
                    auditWorkflow(row, actor, hospital, builder.eventType(AuditEventType.LAB_RETURN_REASON),
                        Map.of("reason", reason.trim(), "unclassified", extra));
                }
            }
            """);
        assertThatThrownBy(() -> scan(List.of(sample))).isInstanceOf(AssertionError.class)
            .hasMessageContaining("LAB_RETURN_REASON.unclassified");
    }

    private static Writers scan(List<Path> sources) throws IOException {
        var compiler = ToolProvider.getSystemJavaCompiler();
        var scanner = new Writers();
        try (var files = compiler.getStandardFileManager(null, null, java.nio.charset.StandardCharsets.UTF_8)) {
            var task = (JavacTask) compiler.getTask(null, files, null, List.of("-proc:none"), null,
                files.getJavaFileObjectsFromPaths(sources));
            scanner.scan(task.parse(), null);
        }
        return scanner;
    }

    private static boolean labWriter(Path path) {
        try {
            String source = Files.readString(path);
            return source.contains("auditWorkflow(") || source.contains("auditLab")
                || source.contains("AuditEventType.LAB_");
        } catch (IOException failure) {
            throw new java.io.UncheckedIOException(failure);
        }
    }

    /** Parse Java expressions so a comma inside a value or a nested call cannot hide the next key. */
    private static final class Writers extends TreeScanner<Void, Void> {
        private static final Pattern EVENT = Pattern.compile("AuditEventType[.](LAB_[A-Z_]+)");
        private final Map<AuditEventType, Set<String>> written = new EnumMap<>(AuditEventType.class);
        private final Set<String> localKeys = new HashSet<>();
        private String method;

        @Override
        public Void visitMethod(MethodTree node, Void unused) {
            localKeys.clear();
            method = node.getName().toString();
            return super.visitMethod(node, unused);
        }

        @Override
        public Void visitMethodInvocation(MethodInvocationTree call, Void unused) {
            String name = call.getMethodSelect().toString();
            var args = call.getArguments();
            if (name.equals("details.put")) {
                localKeys.add(key(args.getFirst()));
            } else if (name.startsWith("details.")) {
                throw new AssertionError("Unclassified detail operation: " + call);
            } else if (name.equals("auditWorkflow") || name.endsWith(".auditWorkflow")) {
                inspect(call, args.getLast());
            } else if (name.startsWith("auditLab") || name.equals("auditSpecimen")) {
                if (args.size() > 2 || args.getLast().toString().contains("Map.of(")) inspect(call, args.getLast());
            } else if (name.endsWith("WriteAuditDetail.describe") && args.size() >= 4) {
                if ("auditSpecimen".equals(method)) {
                    for (var type : List.of(LAB_SPECIMEN_COLLECTED, LAB_SPECIMEN_RECOLLECTED,
                            LAB_SPECIMEN_RECEIVED, LAB_SPECIMEN_REJECTED)) {
                        check(type, keys(args.get(3)));
                    }
                } else {
                    inspect(call, args.get(3));
                }
            } else if (name.endsWith(".details")) {
                if ("auditWorkflow".equals(method)) {
                    assertThat(args.getFirst().toString()).isEqualTo("details");
                    assertThat(localKeys).isEmpty();
                } else {
                    inspect(call, args.getFirst());
                }
            }
            return super.visitMethodInvocation(call, unused);
        }

        private void inspect(MethodInvocationTree call, ExpressionTree payload) {
            var events = EVENT.matcher(call.toString());
            assertThat(events.find()).as("Identify the event for %s", call).isTrue();
            do {
                check(AuditEventType.valueOf(events.group(1)), keys(payload));
            } while (events.find());
        }

        private void check(AuditEventType type, Set<String> keys) {
            var permitted = ALLOWED.getOrDefault(type, Map.of()).keySet();
            for (String key : keys) {
                assertThat(permitted.contains(key) ^ CLINICAL.contains(key))
                    .as("Classify %s.%s exactly once", type, key).isTrue();
            }
            written.computeIfAbsent(type, ignored -> new HashSet<>()).addAll(keys);
        }

        private Set<String> keys(ExpressionTree expression) {
            if (expression instanceof ConditionalExpressionTree choice) {
                var result = new HashSet<>(keys(choice.getTrueExpression()));
                result.addAll(keys(choice.getFalseExpression()));
                return result;
            }
            if (expression.getKind() == com.sun.source.tree.Tree.Kind.NULL_LITERAL) return Set.of();
            if (expression.toString().equals("details")) {
                assertThat(localKeys).as("Declare the keys of the local details map").isNotEmpty();
                return localKeys;
            }
            if (expression instanceof MethodInvocationTree map && map.getMethodSelect().toString().endsWith("Map.of")) {
                var result = new HashSet<String>();
                for (int i = 0; i < map.getArguments().size(); i += 2) result.add(key(map.getArguments().get(i)));
                return result;
            }
            throw new AssertionError("Unclassified audit payload: " + expression);
        }

        private static String key(ExpressionTree tree) {
            if (tree instanceof LiteralTree literal && literal.getValue() instanceof String name) return name;
            throw new AssertionError("Unclassified audit key: " + tree);
        }
    }
}

package com.example.hms.security.audit;

import com.example.hms.enums.AuditEventType;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/** A new lab write must state its action or explain where that action is recorded. */
class LabActionAuditGuardTest {
    private static final Path ROOT = Path.of("src/main/java/com/example/hms");
    private static final Pattern WRITE = Pattern.compile("(?m)^    @(Post|Put|Patch|Delete)Mapping");
    private static final Pattern GENERIC = Pattern.compile(
        "AuditEventType\\.(?:DATA_(?:CREATE|UPDATE|DELETE|ACCESS)|CONFIGURATION_CHANGED|LAB_(?:SPECIMEN|RESULT)_UPDATED)\\b");
    private static final Map<String, String> DELEGATED = Map.of(
        "LabInventoryController.search", "ReadsOnly inventory search has no mutation",
        "LabResultController.acknowledgeLabResult", "LabResultServiceImpl emits LAB_RESULT_ACKNOWLEDGED",
        "LabResultController.readBackCriticalValue", "LabResultServiceImpl emits LAB_CRITICAL_READ_BACK",
        "LabTestDefinitionController.processApproval", "LabTestDefinitionServiceImpl emits LAB_APPROVAL_STEP",
        "LabTestDefinitionController.createNewVersion", "LabTestDefinitionServiceImpl emits LAB_APPROVAL_STEP",
        "LabTestDefinitionController.applySensitivityRecommendations",
            "LabTestDefinitionServiceImpl emits LAB_SENSITIVITY_RECOMMENDATION_APPLIED per definition");

    @Test
    void everyLabWriteNamesItsAction() throws IOException {
        var delegated = new java.util.HashSet<String>();
        for (String folder : java.util.List.of("controller", "service")) {
            try (var files = Files.walk(ROOT.resolve(folder))) {
                for (Path path : files.filter(p -> p.getFileName().toString().matches("(?:Lab[A-Z]|SuperAdminLab|MicroCulture|InstrumentOutbox|MllpInboundLab).*\\.java")).toList()) {
                    String source = Files.readString(path).replaceAll("(?s)/\\*.*?\\*/|(?m)//[^\\n]*", "");
                    assertThat(GENERIC.matcher(source).find()).as("%s uses a generic audit type", path).isFalse();
                    if (!folder.equals("controller")) continue;
                    var writes = WRITE.matcher(source);
                    while (writes.find()) {
                        int end = source.indexOf("\n    }", writes.end());
                    String block = source.substring(writes.start(), end);
                    int method = block.indexOf("public ");
                    String signature = block.substring(method, block.indexOf('(', method)).strip();
                    String key = path.getFileName().toString().replace(".java", "") + "."
                        + signature.substring(signature.lastIndexOf(' ') + 1);
                        if (DELEGATED.containsKey(key)) {
                            assertThat(DELEGATED.get(key)).isNotBlank();
                            delegated.add(key);
                        } else {
                            assertThat(block).as(key).contains("AuditEventType.LAB_");
                        }
                    }
                }
            }
        }
        assertThat(delegated).containsExactlyInAnyOrderElementsOf(DELEGATED.keySet());
    }

    // Frozen from develop at ecb611b35. Keep the original event types even after a writer changes name.
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = AuditEventType.class, names = {
        "LAB_ORDER_CREATED", "LAB_ORDER_UPDATED", "LAB_ORDER_CANCELLED", "LAB_ORDER_ENTERED_IN_ERROR",
        "LAB_ORDER_DUPLICATE_PLACED", "LAB_SPECIMEN_UPDATED", "LAB_RESULT_CREATED", "LAB_RESULT_ACKNOWLEDGED",
        "LAB_RESULT_UPDATED", "LAB_RESULT_RELEASED", "LAB_RESULT_SELF_RELEASED",
        "LAB_SENSITIVITY_RECOMMENDATION_APPLIED"
    })
    void historicalLabDetailsSurviveFiltering(AuditEventType type) {
        var json = tools.jackson.databind.json.JsonMapper.builder().build();
        // All other historical writers stored their identifiers on the row, without a details payload.
        Map<String, Object> historical = switch (type) {
            case LAB_RESULT_ACKNOWLEDGED -> Map.of("criticalReadBack", true, "selfAcknowledged", false);
            case LAB_SENSITIVITY_RECOMMENDATION_APPLIED -> Map.of(
                "from", "null", "to", "GENETIC", "testCode", "TEST", "matchedOn", "CODE",
                "mapping", "2026-11-20-provisional");
            default -> Map.of();
        };
        assertThat(LabAuditDetails.safe(type, null)).isNull();
        var row = new java.util.LinkedHashMap<>(historical);
        row.put("resultValue", "hidden");
        String filtered = LabAuditDetails.safe(type, json.writeValueAsString(row));
        if (historical.isEmpty()) {
            assertThat(filtered).isNull();
        } else {
            assertThat((Object) json.readTree(filtered)).isEqualTo(json.valueToTree(historical));
        }
    }

    @Test
    void historicalAcknowledgementRejectsNonBooleanFlags() {
        assertThat(LabAuditDetails.safe(AuditEventType.LAB_RESULT_ACKNOWLEDGED, """
            {"criticalReadBack":"true","selfAcknowledged":1}
            """)).isNull();
    }

    @Test
    void labMetadataIsTypedAndScopedToItsWriter() {
        var readBack = com.example.hms.enums.AuditEventType.LAB_CRITICAL_READ_BACK;
        assertThat(LabAuditDetails.safe(readBack, """
            {"selfAcknowledged":false,"criticalReadBack":"true","testCode":"hidden","from":true}
            """)).isEqualTo("{\"selfAcknowledged\":false}");
        assertThat(LabAuditDetails.safe(readBack, """
            {"selfAcknowledged":"true","criticalReadBack":{"value":true}}
            """)).isNull();
        assertThat(LabAuditDetails.safe(com.example.hms.enums.AuditEventType.LAB_POC_CHANGED, """
            {"testCode":"TEST","from":false,"to":true,"selfAcknowledged":true}
            """)).isEqualTo("{\"testCode\":\"TEST\",\"from\":false,\"to\":true}");
        assertThat(LabAuditDetails.safe(com.example.hms.enums.AuditEventType.LAB_SENSITIVITY_CHANGED, """
            {"testCode":"TEST","from":"null","to":"GENETIC","mapping":"hidden"}
            """)).isEqualTo("{\"testCode\":\"TEST\",\"from\":\"null\",\"to\":\"GENETIC\"}");
        String version = com.example.hms.service.recordaccess.RecommendedLabSensitivity.VERSION;
        assertThat(LabAuditDetails.safe(com.example.hms.enums.AuditEventType.LAB_SENSITIVITY_RECOMMENDATION_APPLIED, """
            {"testCode":"TEST","from":"hidden","to":"GENETIC","matchedOn":"CODE","mapping":"%s"}
            """.formatted(version))).contains("TEST", "GENETIC", "CODE", version).doesNotContain("hidden");
    }

    @Test
    void labEventsNeverExposeClinicalValuesEvenFromLegacyOrNestedDetails() {
        String unsafe = """
            {"reason":"verify","changedFields":["resultValue","secret-result"],
             "oldValue":"secret-result","newValue":"secret-result","components":[{"value":"secret-result"}],
             "resultValue":"secret-result","resultUnit":"secret-result","notes":"secret-result"}
            """;
        for (var type : com.example.hms.enums.AuditEventType.values()) {
            if (!type.name().startsWith("LAB_")) continue;
            assertThat(LabAuditDetails.safe(type, unsafe)).as(type.name())
                .contains("verify", "changedFields").doesNotContain("secret-result", "oldValue", "newValue");
            assertThat(LabAuditDetails.safe(type, "secret-result")).isNull();
        }
    }

}

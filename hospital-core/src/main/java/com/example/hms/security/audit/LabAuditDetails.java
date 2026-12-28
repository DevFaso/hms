package com.example.hms.security.audit;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.SensitivityCategory;
import com.example.hms.service.recordaccess.RecommendedLabSensitivity;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** The same projection protects both newly written events and historical administrative views. */
public final class LabAuditDetails {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Set<String> FIELDS = Set.of("resultValue", "resultUnit", "components", "notes", "resultDate");
    private static final Set<String> IDS = Set.of("labOrderId", "resultId", "specimenId", "testDefinitionId",
        "hospitalId", "assignmentId", "labResultId", "orderId");
    private LabAuditDetails() {}

    public static String safe(AuditEventType type, String stored) {
        if (type == null || !type.name().startsWith("LAB_") || stored == null) return stored;
        try {
            var data = JSON.readTree(stored);
            Map<String, Object> safe = new LinkedHashMap<>();
            copyEventMetadata(type, data, safe);
            if (data.path("reason").isString()) safe.put("reason", data.path("reason").asString());
            for (String key : IDS) {
                if (data.path(key).isString()) safe.put(key, UUID.fromString(data.path(key).asString()));
            }
            if (data.path("changedFields").isArray()) {
                List<String> fields = new java.util.ArrayList<>();
                for (var field : data.path("changedFields")) {
                    if (field.isString() && FIELDS.contains(field.asString())) fields.add(field.asString());
                }
                if (!fields.isEmpty() || data.path("changedFields").isEmpty()) safe.put("changedFields", fields);
            }
            return safe.isEmpty() ? null : JSON.writeValueAsString(safe);
        } catch (RuntimeException malformed) {
            return null;
        }
    }

    private static void copyEventMetadata(AuditEventType type, JsonNode data, Map<String, Object> safe) {
        switch (type) {
            // Earlier releases recorded critical read-backs as ordinary result acknowledgements.
            case LAB_RESULT_ACKNOWLEDGED, LAB_CRITICAL_READ_BACK -> {
                copyBoolean(data, safe, "criticalReadBack");
                copyBoolean(data, safe, "selfAcknowledged");
            }
            case LAB_RULE_UPDATED -> copyBoolean(data, safe, "active");
            case LAB_POC_CHANGED -> {
                copyTestCode(data, safe);
                copyBoolean(data, safe, "from");
                copyBoolean(data, safe, "to");
            }
            case LAB_SENSITIVITY_CHANGED, LAB_SENSITIVITY_RECOMMENDATION_APPLIED -> {
                copyTestCode(data, safe);
                copyCategory(data, safe, "from");
                copyCategory(data, safe, "to");
                if (type == AuditEventType.LAB_SENSITIVITY_RECOMMENDATION_APPLIED) {
                    copyRecommendation(data, safe);
                }
            }
            default -> { /* Only common workflow metadata applies. */ }
        }
    }

    private static void copyBoolean(JsonNode data, Map<String, Object> safe, String key) {
        JsonNode value = data.path(key);
        if (value.isBoolean()) safe.put(key, value.asBoolean());
    }

    private static void copyTestCode(JsonNode data, Map<String, Object> safe) {
        JsonNode code = data.path("testCode");
        if (code.isString() && code.asString().length() <= 50) safe.put("testCode", code.asString());
    }

    private static void copyCategory(JsonNode data, Map<String, Object> safe, String key) {
        JsonNode category = data.path(key);
        if (!category.isString()) return;
        String value = category.asString();
        // The definition writer uses String.valueOf for an unset category.
        if ("null".equals(value) || java.util.Arrays.stream(SensitivityCategory.values())
                .anyMatch(candidate -> candidate.name().equals(value))) {
            safe.put(key, value);
        }
    }

    private static void copyRecommendation(JsonNode data, Map<String, Object> safe) {
        JsonNode matched = data.path("matchedOn");
        if (matched.isString() && java.util.Arrays.stream(RecommendedLabSensitivity.MatchedOn.values())
                .anyMatch(candidate -> candidate.name().equals(matched.asString()))) {
            safe.put("matchedOn", matched.asString());
        }
        JsonNode mapping = data.path("mapping");
        if (mapping.isString() && mapping.asString().matches("[0-9]{4}-[0-9]{2}-[0-9]{2}(-[a-zA-Z0-9.]{1,32})?")) {
            safe.put("mapping", mapping.asString());
        }
    }
}

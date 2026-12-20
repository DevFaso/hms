package com.example.hms.security.audit;

import com.example.hms.enums.AuditEventType;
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
            if (data.path("reason").isString()) safe.put("reason", data.path("reason").asString());
            for (String key : IDS) {
                if (data.path(key).isString()) safe.put(key, UUID.fromString(data.path(key).asString()));
            }
            if (data.path("changedFields").isArray()) {
                List<String> fields = new java.util.ArrayList<>();
                for (var field : data.path("changedFields")) {
                    if (field.isString() && FIELDS.contains(field.asString())) fields.add(field.asString());
                }
                if (!fields.isEmpty()) safe.put("changedFields", fields);
            }
            return safe.isEmpty() ? null : JSON.writeValueAsString(safe);
        } catch (RuntimeException malformed) {
            return null;
        }
    }
}

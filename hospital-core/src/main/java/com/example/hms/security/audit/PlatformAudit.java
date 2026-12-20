package com.example.hms.security.audit;

import com.example.hms.enums.AuditEventType;
import java.util.Map;
import java.util.UUID;

public final class PlatformAudit {
    private static final String TARGET = "platformTarget";

    private PlatformAudit() {}

    public static void describe(AuditEventType action, UUID id, String name) {
        WriteAuditDetail.describe(action, id, null, Map.of(TARGET, String.valueOf(name)));
    }

    static String target(WriteAuditDetail.Detail detail) {
        return detail != null && detail.details() != null && detail.details().get(TARGET) instanceof String name
            ? name : null;
    }
}

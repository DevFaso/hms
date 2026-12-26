package com.example.hms.security.audit;

import com.example.hms.enums.AuditEventType;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import java.util.UUID;

public final class PlatformAudit {
    private static final String TARGET = "platformTarget";

    private PlatformAudit() {}

    public static void describe(AuditEventType action, UUID id, String name) {
        WriteAuditDetail.describe(action, id, null);
        RequestAttributes request = RequestContextHolder.getRequestAttributes();
        if (request != null) request.setAttribute(TARGET, name, RequestAttributes.SCOPE_REQUEST);
    }

    static String target(HttpServletRequest request) {
        return request.getAttribute(TARGET) instanceof String name ? name : null;
    }
}

package com.example.hms.security.audit;

import com.example.hms.enums.AuditEventType;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

import java.util.Map;
import java.util.UUID;

/**
 * QA D429: what a write handler knows and the route does not.
 *
 * <p>{@link WriteAuditInterceptor} records every successful write from the
 * route alone, so a POST to {@code /lab-results} became a generic
 * {@code DATA_CREATE} with no patient: the patient is in the body, and the new
 * row's id is in the response. A handler that knows them states them here,
 * and the interceptor writes them on the same single row. Ids only, no PHI.
 *
 * <p>Outside a request (a scheduled job, an HL7 listener) this is a no-op.
 */
public final class WriteAuditDetail {

    static final String ATTRIBUTE = WriteAuditDetail.class.getName();

    /**
     * The specific event, the written resource and its patient (any may be null), and what else the row
     * should keep about the write: ids, counts, a masked contact, a stated reason. Never a patient's name or a
     * clinical value. QA r111 P3-06: an administration write names its target (a staff member, a department, a
     * template) and its field changes through {@link AdminAuditDetail}, never a contact or a credential.
     */
    public record Detail(AuditEventType eventType, UUID resourceId, UUID patientId, Map<String, Object> details,
                         UUID subjectUserId) {
        public Detail(AuditEventType eventType, UUID resourceId, UUID patientId) {
            this(eventType, resourceId, patientId, null, null);
        }

        public Detail(AuditEventType eventType, UUID resourceId, UUID patientId, Map<String, Object> details) {
            this(eventType, resourceId, patientId, details, null);
        }
    }

    private WriteAuditDetail() {
    }

    public static void describe(AuditEventType eventType, String resourceId, String patientId) {
        describe(eventType, parse(resourceId), parse(patientId));
    }

    public static void describe(AuditEventType eventType, UUID resourceId, UUID patientId) {
        describe(eventType, resourceId, patientId, null);
    }

    /** As above, with details for the row (see {@link Detail}). */
    public static void describe(AuditEventType eventType, UUID resourceId, UUID patientId,
                                Map<String, Object> details) {
        describe(eventType, resourceId, patientId, details, null);
    }

    /**
     * As above, for a write about an account (the person given family access):
     * {@code details} names it with {@link AuditSubjectRef#USER} or
     * {@link AuditSubjectRef#USERNAME}, never by its name or sign-in name.
     */
    public static void describe(AuditEventType eventType, UUID resourceId, UUID patientId,
                                Map<String, Object> details, UUID subjectUserId) {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        if (attributes != null) {
            attributes.setAttribute(ATTRIBUTE, new Detail(eventType, resourceId, patientId, details, subjectUserId),
                RequestAttributes.SCOPE_REQUEST);
        }
    }

    static Detail of(HttpServletRequest request) {
        Object value = request.getAttribute(ATTRIBUTE);
        return value instanceof Detail detail ? detail : null;
    }

    private static UUID parse(String candidate) {
        if (candidate == null || candidate.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(candidate);
        } catch (IllegalArgumentException notAUuid) {
            return null;
        }
    }
}

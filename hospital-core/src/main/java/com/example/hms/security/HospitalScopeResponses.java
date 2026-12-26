package com.example.hms.security;

import com.example.hms.exception.HospitalScopeRefusedException;
import com.example.hms.security.tenant.ActingScope;
import com.example.hms.security.tenant.ActingScopeResolver;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.util.UUID;

/**
 * The refusals both auth filters write before any controller runs: the 403 for
 * a refused {@code X-Hospital-Id}, in the same shape {@code GlobalExceptionHandler}
 * gives a {@link HospitalScopeRefusedException} ({@code code} and
 * {@code reason}, so the portal can re-read its scope on
 * {@code NO_LONGER_PERMITTED}), and the 423 of the tenant lifecycle gate.
 */
@Slf4j
public final class HospitalScopeResponses {

    private HospitalScopeResponses() {
    }

    public static void writeRefusal(HttpServletResponse response, ActingScope.Reason reason) {
        writeRefusal(response, reason, null);
    }

    /**
     * As above; for {@code NO_LONGER_PERMITTED} the body also names the
     * refused hospital, so the portal forgets that one and no other. It is a
     * UUID the caller itself sent (their own former hospital): nothing is
     * disclosed.
     */
    public static void writeRefusal(HttpServletResponse response, ActingScope.Reason reason,
                                    UUID refusedHospitalId) {
        if (response.isCommitted()) {
            return;
        }
        ActingScope.Reason effective = reason == null ? ActingScope.Reason.NOT_PERMITTED : reason;
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setContentType("application/json");
        response.setCharacterEncoding("UTF-8");
        try {
            // Every value is a constant, an enum name or a parsed UUID: no raw
            // caller text is echoed back.
            String hospital = effective == ActingScope.Reason.NO_LONGER_PERMITTED && refusedHospitalId != null
                ? "\"hospitalId\":\"" + refusedHospitalId + "\","
                : "";
            response.getWriter().write("{\"status\":403,\"error\":\"Forbidden\","
                + "\"code\":\"" + HospitalScopeRefusedException.CODE + "\","
                + "\"reason\":\"" + effective.name() + "\","
                + hospital
                + "\"message\":\"" + jsonEscape(ActingScopeResolver.localizedRefusalMessage(
                    effective.name(), ActingScopeResolver.refusalMessage(effective))) + "\"}");
        } catch (IOException ex) {
            log.warn("[AUTH] Failed to write the hospital-scope refusal body", ex);
        }
    }

    /** The message comes from a bundle: escape what JSON needs. */
    private static String jsonEscape(String text) {
        StringBuilder out = new StringBuilder(text.length());
        for (char c : text.toCharArray()) {
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.toString();
    }

    /**
     * 423 LOCKED with a JSON body the portal and the apps can show: a
     * {@code code}, a sentence in the request's language and, for the caller's
     * own suspended hospital, its name and the reason the suspension was
     * recorded with (the suspension window says the staff are shown it).
     * {@code error} and {@code blockReason} are kept for existing clients.
     */
    public static void writeTenantBlocked(HttpServletResponse response, TenantBlockNotice notice) {
        if (response.isCommitted()) {
            return;
        }
        TenantBlockNotice told = notice == null ? TenantBlockNotice.general() : notice;
        response.setStatus(423); // LOCKED — RFC 4918
        response.setHeader("X-Block-Reason", "tenant-lifecycle");
        response.setContentType("application/json");
        response.setCharacterEncoding("UTF-8");
        try {
            // Every text value is escaped: the name and the reason were typed by a person.
            StringBuilder body = new StringBuilder("{\"error\":\"tenant_blocked\",")
                .append("\"code\":\"").append(told.code()).append("\",")
                .append("\"message\":\"").append(jsonEscape(tenantBlockedMessage(told))).append("\",");
            if (told.facilityName() != null) {
                body.append("\"facilityName\":\"").append(jsonEscape(told.facilityName())).append("\",");
            }
            if (told.reason() != null) {
                body.append("\"reason\":\"").append(jsonEscape(told.reason())).append("\",");
            }
            body.append("\"status\":423,\"blockReason\":\"tenant-lifecycle\"}");
            response.getWriter().write(body.toString());
        } catch (IOException ex) {
            log.warn("[AUTH] Failed to write 423 tenant-blocked response body", ex);
        }
    }

    /** The general notice: nothing named. */
    public static void writeTenantBlocked(HttpServletResponse response) {
        writeTenantBlocked(response, TenantBlockNotice.general());
    }

    private static final String BLOCKED_DEFAULT =
        "Access is currently unavailable: your facility or organisation is not active on the platform. "
            + "Contact the platform administrator if this is unexpected.";

    /** The sentence in the request's language (Accept-Language), English when no bundle has it. */
    static String tenantBlockedMessage(TenantBlockNotice notice) {
        if (!TenantBlockNotice.HOSPITAL_SUSPENDED.equals(notice.code()) || notice.facilityName() == null) {
            return resolved("tenantLifecycle.blocked", BLOCKED_DEFAULT);
        }
        if (notice.reason() == null) {
            return resolved("tenantLifecycle.hospitalSuspended",
                "Your facility " + notice.facilityName() + " is suspended. You cannot use the platform until it is "
                    + "restored. Contact your administrator.", notice.facilityName());
        }
        return resolved("tenantLifecycle.hospitalSuspended.withReason",
            "Your facility " + notice.facilityName() + " is suspended. You cannot use the platform until it is "
                + "restored. Contact your administrator. Reason given: " + notice.reason(),
            notice.facilityName(), notice.reason());
    }

    private static String resolved(String key, String englishDefault, Object... args) {
        String message = com.example.hms.utility.MessageUtil.resolveOrRaw(key, args);
        return message == null || message.equals(key) ? englishDefault : message;
    }
}

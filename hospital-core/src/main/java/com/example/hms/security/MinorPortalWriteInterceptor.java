package com.example.hms.security;

import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.service.recordaccess.MinorPortalRights;
import com.example.hms.service.recordaccess.MinorPortalWriteGate;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;

import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * QA D6502 (r94): the minors' portal rule on EVERY write. A 13- or 14-year-old's account is read-only
 * ({@link MinorPortalRights}): it reads the record and manages only its own sign-in security and display
 * preferences. Before, only family access, sharing and contact consent asked the age, and a teen could book,
 * upload, request copies, ask questions, write messages and pay.
 *
 * <p>Ruled on the request, not endpoint by endpoint: every POST, PUT, PATCH and DELETE that reaches a handler, from
 * a caller holding the PATIENT role, asks {@link MinorPortalWriteGate}, unless the matched route is in
 * {@link #ALLOWED}. A route added later is covered the day it is written; {@code MinorPortalWriteGuardTest}
 * enumerates every write mapping and fails when an allowed entry no longer exists or a reviewed write is allowed.
 *
 * <p>15 to 17 and adults pass here: what 15-17 may not do alone (giving family access, re-opening sharing, giving
 * a consent back) is still refused where it is done. Staff are not subjects: the desk is where a parent or the
 * legal guardian acts for a minor.
 *
 * <p>The gate arrives through an {@link ObjectProvider}: {@code @WebMvcTest} slices build interceptors and
 * {@code WebMvcConfigurer}s without the services behind them (the trap {@code PatientAccessAuditConfig} documents).
 */
@Component
public class MinorPortalWriteInterceptor implements HandlerInterceptor {

    private static final Set<String> WRITES = Set.of("POST", "PUT", "PATCH", "DELETE");
    private static final String ROLE_PATIENT = "ROLE_PATIENT";

    /**
     * The writes a 13- or 14-year-old still makes alone, as {@code "METHOD /route"} (the matched route, without the
     * {@code /api} context path), each with why. Owner decision 2026-12-06: read-only means the record is read and
     * only the account's own security and display preferences are managed (password, two-factor enrolment,
     * language and notification display, signing out, marking a notification read). A POST that only reads is
     * listed too. Anything not listed is refused.
     */
    public static final Map<String, String> ALLOWED = Map.ofEntries(
        // Signing in and out, keeping a session open (account security).
        Map.entry("POST /auth/login", "signing in"),
        Map.entry("POST /auth/logout", "signing out"),
        Map.entry("POST /auth/token/refresh", "keeps the signed-in session"),
        Map.entry("POST /auth/mfa/verify", "the second step of signing in"),
        Map.entry("POST /auth/verify-password", "the lock screen's password check"),
        Map.entry("POST /auth/session/lock", "locks the session"),
        Map.entry("POST /auth/session/unlock", "unlocks the session"),
        Map.entry("POST /auth/ws-ticket", "the notification socket: reading notifications"),
        // The password (account security).
        Map.entry("POST /auth/me/change-password", "the account's own password"),
        Map.entry("POST /auth/me/complete-setup", "the first sign-in's password, without which nothing is read"),
        Map.entry("POST /auth/password/request", "a forgotten password"),
        Map.entry("POST /auth/password/request-reset", "a forgotten password"),
        Map.entry("POST /auth/password/confirm", "a forgotten password"),
        Map.entry("POST /auth/password/reset-password", "a forgotten password"),
        Map.entry("POST /auth/request-reset", "a forgotten password (legacy route)"),
        Map.entry("POST /auth/reset-password", "a forgotten password (legacy route)"),
        // Account activation: the age rule is applied in the service (MinorPortalRightsGuard.requireActivatable).
        Map.entry("POST /auth/verify-email", "the account's activation, age-ruled in the service"),
        Map.entry("POST /auth/resend-verification", "the account's activation link, age-ruled in the service"),
        // Two-factor enrolment (account security).
        Map.entry("POST /auth/mfa/enroll", "two-factor enrolment"),
        Map.entry("POST /auth/mfa/verify-enrollment", "two-factor enrolment"),
        Map.entry("PUT /auth/credentials/mfa", "two-factor enrolment"),
        // Notifications: reading them, and their display preferences.
        Map.entry("PUT /me/patient/notifications/{notificationId}/read", "marks a notification read"),
        Map.entry("PUT /me/patient/notifications/read-all", "marks the notifications read"),
        Map.entry("POST /me/patient/notifications/term-search", "a search: reads only"),
        Map.entry("PUT /me/patient/notification-preferences",
            "notification display preferences; a contact-consent change is still refused at 13-14 by "
                + "NotificationServiceImpl.requireMinorMayChangeContactConsent"),
        Map.entry("PUT /notifications/{id}/read", "marks a notification read"),
        Map.entry("PATCH /notifications/read-all", "marks the notifications read"),
        Map.entry("POST /notifications/term-search", "a search: reads only"),
        Map.entry("PUT /notifications/preferences",
            "notification display preferences; a contact-consent change is still refused at 13-14 by "
                + "NotificationServiceImpl.requireMinorMayChangeContactConsent"),
        Map.entry("PUT /me/push-devices/{installationId}", "this phone receives the notifications"),
        Map.entry("DELETE /me/push-devices/{installationId}", "signing out on this phone"),
        // Messages: reading them (writing one is refused).
        Map.entry("PUT /chat/mark-read/{senderId}/{recipientId}", "marks messages read"),
        Map.entry("POST /chat/history/{user1Id}/{user2Id}/search", "a search: reads only"),
        Map.entry("POST /chat/messages/by-sender-email", "a search: reads only"),
        Map.entry("POST /chat/messages/by-recipient-email", "a search: reads only"),
        Map.entry("POST /chat/messages/by-sender-username", "a search: reads only"),
        Map.entry("POST /chat/messages/by-recipient-username", "a search: reads only"),
        // The portal's own error telemetry: nothing of the record.
        Map.entry("POST /frontend-audit", "the portal's error telemetry, nothing of the record"));

    private final ObjectProvider<MinorPortalWriteGate> gateProvider;

    public MinorPortalWriteInterceptor(ObjectProvider<MinorPortalWriteGate> gateProvider) {
        this.gateProvider = gateProvider;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!(handler instanceof HandlerMethod) || request.getDispatcherType() != DispatcherType.REQUEST
            || !covers(request.getMethod(), patternOf(request))) {
            return true;
        }
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        HospitalContext context = HospitalContextHolder.getContextOrEmpty();
        if (!holdsPatientRole(authentication, context)) {
            return true;
        }
        MinorPortalWriteGate gate = gateProvider.getIfAvailable();
        if (gate == null) {
            return true;
        }
        UUID userId = PrincipalUserIds.of(authentication).orElse(context.getPrincipalUserId());
        gate.requireOwnRecordWrite(userId);
        return true;
    }

    /** Whether a request of this verb to this matched route asks the minors' rule. */
    public static boolean covers(String method, String pattern) {
        if (method == null || !WRITES.contains(method.toUpperCase(Locale.ROOT))) {
            return false;
        }
        return pattern == null || !ALLOWED.containsKey(method.toUpperCase(Locale.ROOT) + " " + pattern);
    }

    private static boolean holdsPatientRole(Authentication authentication, HospitalContext context) {
        if (context.isPatientOwned() || context.getAssignedRoles().contains(ROLE_PATIENT)) {
            return true;
        }
        if (authentication == null || !authentication.isAuthenticated()) {
            return false;
        }
        return authentication.getAuthorities() != null && authentication.getAuthorities().stream()
            .map(GrantedAuthority::getAuthority).anyMatch(ROLE_PATIENT::equals);
    }

    private static String patternOf(HttpServletRequest request) {
        Object pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        return pattern != null ? pattern.toString() : null;
    }
}

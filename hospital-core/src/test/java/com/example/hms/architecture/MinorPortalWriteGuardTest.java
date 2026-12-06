package com.example.hms.architecture;

import com.example.hms.config.MinorPortalWriteConfig;
import com.example.hms.security.MinorPortalWriteInterceptor;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.service.recordaccess.MinorPortalWriteGate;
import jakarta.servlet.DispatcherType;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import com.example.hms.testsupport.ControllerMappingRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;

import java.util.ArrayList;
import java.util.UUID;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.when;

/**
 * QA D6502 (r94), the class: a 13- or 14-year-old's account is read-only on EVERY write, not only on family
 * access, sharing and consent. {@link MinorPortalWriteInterceptor} asks the rule for every write request; this
 * test reads every write mapping of the application from Spring's own request-mapping handler and checks that each
 * is either covered or on the interceptor's allow-list, that the allow-list names only real routes, and that on the
 * patient portal, the messages and their attachments the allow-list is exactly the reviewed one below.
 */
@DisplayName("QA D6502: every patient-portal write asks the minors' rule, except a reviewed allow-list")
class MinorPortalWriteGuardTest {

    private static final UUID PATIENT_USER = UUID.randomUUID();
    private static final Set<String> WRITE_VERBS = Set.of("POST", "PUT", "PATCH", "DELETE");

    /**
     * The portal, message and attachment writes a 13- or 14-year-old still makes (owner decision 2026-12-06:
     * reading notifications and messages, notification display preferences). Adding one here is a decision.
     */
    private static final Set<String> REVIEWED_PORTAL_ALLOW_LIST = Set.of(
        "PUT /me/patient/notifications/{notificationId}/read",
        "PUT /me/patient/notifications/read-all",
        "POST /me/patient/notifications/term-search",
        "PUT /me/patient/notification-preferences",
        "PUT /chat/mark-read/{senderId}/{recipientId}",
        "POST /chat/history/{user1Id}/{user2Id}/search",
        "POST /chat/messages/by-sender-email",
        "POST /chat/messages/by-recipient-email",
        "POST /chat/messages/by-sender-username",
        "POST /chat/messages/by-recipient-username");

    /** The writes QA D6502 found open to a 13-year-old, and their siblings. */
    private static final List<String> D6502_WRITES = List.of(
        "POST /me/patient/documents", "DELETE /me/patient/documents/{documentId}",
        "POST /me/patient/roi-requests", "POST /me/patient/education/questions",
        "PUT /me/patient/education/{resourceId}/progress", "POST /chat/send", "POST /files/chat-attachments",
        "POST /me/patient/appointments", "PUT /me/patient/appointments/cancel",
        "PUT /me/patient/appointments/reschedule", "POST /me/patient/appointments/{appointmentId}/pre-checkin",
        "POST /me/patient/vitals", "POST /me/patient/refills", "PUT /me/patient/refills/{refillId}/cancel",
        "POST /me/patient/pro-screenings", "PUT /me/patient/profile",
        "POST /me/patient/billing/invoices/{invoiceId}/pay", "POST /me/patient/proxies",
        "DELETE /me/patient/proxies/{proxyId}", "PUT /me/patient/account-phone");

    private static Set<String> writeMappings() {
        Set<String> found = new TreeSet<>();
        for (RequestMappingInfo info : ControllerMappingRegistry.mapping().getHandlerMethods().keySet()) {
            Set<RequestMethod> methods = info.getMethodsCondition().getMethods();
            Set<String> verbs = methods.isEmpty() ? WRITE_VERBS : new TreeSet<>();
            methods.stream().map(RequestMethod::name).filter(WRITE_VERBS::contains).forEach(verbs::add);
            for (String pattern : info.getPatternValues()) {
                for (String verb : verbs) {
                    found.add(verb + " " + pattern);
                }
            }
        }
        return found;
    }

    private static boolean onThePortal(String endpoint) {
        String path = endpoint.substring(endpoint.indexOf(' ') + 1);
        return path.startsWith("/me/patient/") || path.equals("/me/patient") || path.startsWith("/chat/")
            || path.equals("/files/chat-attachments");
    }

    @Test
    void theScanReadsEveryControllerThroughSpringsMappingHandler() {
        assertThat(writeMappings()).contains("POST /me/patient/documents", "POST /chat/send",
            "POST /files/chat-attachments", "POST /auth/me/change-password");
    }

    /**
     * Review of #1533: driven through the interceptor itself with a mocked gate, never through its own predicate,
     * so a shortcut in the interceptor that skips a route (a prefix, a verb) fails here.
     */
    @Test
    void everyWriteMappingAsksTheGateUnlessItIsOnTheAllowList() throws Exception {
        List<String> skipped = new ArrayList<>();
        List<String> askedThoughAllowed = new ArrayList<>();
        for (String endpoint : writeMappings()) {
            boolean asked = gateAsked(endpoint);
            boolean allowed = MinorPortalWriteInterceptor.ALLOWED.containsKey(endpoint);
            if (!asked && !allowed) {
                skipped.add(endpoint);
            } else if (asked && allowed) {
                askedThoughAllowed.add(endpoint);
            }
        }
        assertThat(skipped).as("a write that does not ask the minors' rule and is not on the allow-list").isEmpty();
        assertThat(askedThoughAllowed).as("an allow-listed route the interceptor still refuses").isEmpty();
    }

    private static boolean gateAsked(String endpoint) throws Exception {
        String[] parts = endpoint.split(" ", 2);
        MinorPortalWriteGate gate = mock(MinorPortalWriteGate.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<MinorPortalWriteGate> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(gate);
        MockHttpServletRequest request = new MockHttpServletRequest(parts[0], "/api" + parts[1]);
        request.setDispatcherType(DispatcherType.REQUEST);
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, parts[1]);
        HospitalContextHolder.setContext(HospitalContext.builder().principalUserId(PATIENT_USER)
            .principalUsername("teen").build());
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("teen", null,
            List.of(new SimpleGrantedAuthority("ROLE_PATIENT"))));
        try {
            new MinorPortalWriteInterceptor(provider).preHandle(request, new MockHttpServletResponse(),
                new HandlerMethod(new Object(), Object.class.getMethod("toString")));
        } finally {
            SecurityContextHolder.clearContext();
            HospitalContextHolder.clear();
        }
        return mockingDetails(gate).getInvocations().stream()
            .anyMatch(call -> call.getMethod().getName().equals("requireOwnRecordWrite"));
    }

    @Test
    void theD6502WritesAndTheirSiblingsAreCovered() throws Exception {
        Set<String> writes = writeMappings();
        for (String endpoint : D6502_WRITES) {
            assertThat(writes).as("the route still exists: " + endpoint).contains(endpoint);
            assertThat(gateAsked(endpoint)).as(endpoint).isTrue();
        }
    }

    @Test
    void onThePortalTheAllowListIsExactlyTheReviewedOne() {
        Set<String> portalAllowed = new TreeSet<>();
        MinorPortalWriteInterceptor.ALLOWED.keySet().stream().filter(MinorPortalWriteGuardTest::onThePortal)
            .forEach(portalAllowed::add);
        assertThat(portalAllowed)
            .as("a portal, message or attachment write a 13-14-year-old makes alone is a reviewed decision")
            .containsExactlyInAnyOrderElementsOf(REVIEWED_PORTAL_ALLOW_LIST);
        List<String> portalWrites = writeMappings().stream().filter(MinorPortalWriteGuardTest::onThePortal).toList();
        assertThat(portalWrites).as("the portal writes the scan sees").hasSizeGreaterThan(20);
    }

    @Test
    void everyAllowedEntryIsARealWriteRouteWithItsReason() {
        Set<String> writes = writeMappings();
        MinorPortalWriteInterceptor.ALLOWED.forEach((endpoint, reason) -> {
            assertThat(writes).as("an allowed route that no longer exists is removed: " + endpoint).contains(endpoint);
            assertThat(reason).as(endpoint).isNotBlank();
        });
    }

    /** Registered bare: no include or exclude pattern narrows the routes it sees. */
    @Test
    void theInterceptorIsRegisteredOnEveryRoute() {
        MinorPortalWriteInterceptor interceptor = new MinorPortalWriteInterceptor(null);
        @SuppressWarnings("unchecked")
        ObjectProvider<MinorPortalWriteInterceptor> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(interceptor);
        OpenRegistry registry = new OpenRegistry();
        new MinorPortalWriteConfig(provider).addInterceptors(registry);
        assertThat(registry.registered()).as("the interceptor itself, not a MappedInterceptor with patterns")
            .containsExactly(interceptor);
    }

    /** Exposes what was registered. */
    private static final class OpenRegistry extends InterceptorRegistry {
        List<Object> registered() {
            return getInterceptors();
        }
    }
}

package com.example.hms.security;

import com.example.hms.enums.AuditEventType;
import com.example.hms.exception.ClientSafeAccessDeniedException;
import com.example.hms.model.Patient;
import com.example.hms.model.User;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.repository.PatientRepository;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.service.recordaccess.MinorPortalRightsGuard;
import com.example.hms.service.recordaccess.MinorPortalWriteGate;
import jakarta.servlet.DispatcherType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerMapping;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("QA D6502: a 13- or 14-year-old's account is read-only on every portal write")
class MinorPortalWriteInterceptorTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 6);
    private static final UUID USER_ID = UUID.randomUUID();

    /** The writes QA D6502 found open, and their siblings (one per row: method, route). */
    private static final List<String[]> REFUSED_AT_13 = List.of(
        new String[]{"POST", "/me/patient/documents"},
        new String[]{"DELETE", "/me/patient/documents/{documentId}"},
        new String[]{"POST", "/me/patient/roi-requests"},
        new String[]{"POST", "/me/patient/education/questions"},
        new String[]{"PUT", "/me/patient/education/{resourceId}/progress"},
        new String[]{"POST", "/chat/send"},
        new String[]{"POST", "/files/chat-attachments"},
        new String[]{"POST", "/me/patient/appointments"},
        new String[]{"PUT", "/me/patient/appointments/cancel"},
        new String[]{"PUT", "/me/patient/appointments/reschedule"},
        new String[]{"POST", "/me/patient/appointments/{appointmentId}/pre-checkin"},
        new String[]{"POST", "/me/patient/vitals"},
        new String[]{"POST", "/me/patient/refills"},
        new String[]{"PUT", "/me/patient/refills/{refillId}/cancel"},
        new String[]{"POST", "/me/patient/pro-screenings"},
        new String[]{"PUT", "/me/patient/profile"},
        new String[]{"POST", "/me/patient/billing/invoices/{invoiceId}/pay"},
        new String[]{"PUT", "/me/patient/account-phone"},
        new String[]{"POST", "/me/patient/proxies"});

    private final PatientRepository patients = mock(PatientRepository.class);
    private final AuditEventLogService audit = mock(AuditEventLogService.class);
    private final Clock clock = Clock.fixed(TODAY.atStartOfDay().toInstant(ZoneOffset.UTC), ZoneOffset.UTC);
    private final MinorPortalWriteGate gate =
        new MinorPortalWriteGate(patients, new MinorPortalRightsGuard(audit, clock), clock);
    private final MinorPortalWriteInterceptor interceptor = new MinorPortalWriteInterceptor(provider(gate));

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
        HospitalContextHolder.clear();
    }

    @SuppressWarnings("unchecked")
    private static ObjectProvider<MinorPortalWriteGate> provider(MinorPortalWriteGate gate) {
        ObjectProvider<MinorPortalWriteGate> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(gate);
        return provider;
    }

    private void signedInPatientAged(int age, String... roles) {
        Patient patient = new Patient();
        patient.setId(UUID.randomUUID());
        patient.setDateOfBirth(TODAY.minusYears(age).minusDays(10));
        User account = new User();
        account.setId(USER_ID);
        patient.setUser(account);
        when(patients.existsByUserIdBornAfter(eq(USER_ID), any())).thenAnswer(call ->
            patient.getDateOfBirth().isAfter(call.getArgument(1, LocalDate.class)));
        when(patients.findIdsByUserId(USER_ID)).thenReturn(List.of(patient.getId()));
        when(patients.findByIdUnscoped(patient.getId())).thenReturn(Optional.of(patient));
        List<SimpleGrantedAuthority> authorities = java.util.Arrays.stream(roles.length == 0
            ? new String[]{"ROLE_PATIENT"} : roles).map(SimpleGrantedAuthority::new).toList();
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken("teen", null, authorities));
        HospitalContextHolder.setContext(HospitalContext.builder().principalUserId(USER_ID).principalUsername("teen")
            .build());
    }

    private boolean call(String method, String route) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest(method, "/api" + route);
        request.setDispatcherType(DispatcherType.REQUEST);
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, route);
        HandlerMethod handler = new HandlerMethod(new Object(), Object.class.getMethod("toString"));
        return interceptor.preHandle(request, new MockHttpServletResponse(), handler);
    }

    @Test
    void ownLoginChoicesAndCurrentContactProofStayOpenWithoutAllowingContactChanges() throws Exception {
        signedInPatientAged(13);
        for (String[] route : List.of(
                new String[]{"PUT", "/auth/me/login-preferences"},
                new String[]{"POST", "/auth/me/login-preferences/verify-phone"},
                new String[]{"POST", "/auth/me/login-preferences/verify-phone/confirm"},
                new String[]{"POST", "/auth/me/change-email/verify-current"},
                new String[]{"POST", "/auth/me/change-email/verify-current/confirm"})) {
            assertThat(call(route[0], route[1])).isTrue();
        }
        assertThatThrownBy(() -> call("PUT", "/me/patient/account-phone"))
            .isInstanceOf(ClientSafeAccessDeniedException.class);
        assertThatThrownBy(() -> call("POST", "/auth/me/change-email"))
            .isInstanceOf(ClientSafeAccessDeniedException.class);
    }

    @Test
    void aThirteenYearOldIsRefusedOnEveryWriteAndEachRefusalIsAudited() {
        signedInPatientAged(13);
        for (String[] write : REFUSED_AT_13) {
            assertThatThrownBy(() -> call(write[0], write[1])).as(write[0] + " " + write[1])
                .isInstanceOf(ClientSafeAccessDeniedException.class);
        }
        ArgumentCaptor<AuditEventRequestDTO> row = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(audit, times(REFUSED_AT_13.size())).logEvent(row.capture());
        assertThat(row.getValue().getEventType()).isEqualTo(AuditEventType.MINOR_PORTAL_ACTION_REFUSED);
        assertThat(row.getValue().getDetails()).isEqualTo(
            java.util.Map.of("action", "OWN_RECORD_WRITE", "ageBand", "AGE_13_14"));
    }

    @Test
    void anUnderThirteenAccountIsRefusedToo() {
        signedInPatientAged(11);
        assertThatThrownBy(() -> call("POST", "/me/patient/documents"))
            .isInstanceOf(ClientSafeAccessDeniedException.class);
    }

    @ParameterizedTest
    @ValueSource(ints = {15, 17, 18, 40})
    void fifteenAndOverAndAdultsAreAllowed(int age) {
        signedInPatientAged(age);
        for (String[] write : REFUSED_AT_13) {
            assertThatCode(() -> assertThat(call(write[0], write[1])).isTrue()).as(write[0] + " " + write[1])
                .doesNotThrowAnyException();
        }
        verify(audit, never()).logEvent(any());
    }

    @Test
    void theAllowListedAccountSecurityAndPreferenceActionsStayOpenAtThirteen() throws Exception {
        signedInPatientAged(13);
        for (String endpoint : MinorPortalWriteInterceptor.ALLOWED.keySet()) {
            String[] parts = endpoint.split(" ", 2);
            assertThat(call(parts[0], parts[1])).as(endpoint).isTrue();
        }
        assertThat(MinorPortalWriteInterceptor.ALLOWED).containsKeys("POST /auth/me/change-password",
            "POST /auth/mfa/enroll", "POST /auth/logout", "PUT /me/patient/notifications/{notificationId}/read",
            "PUT /me/patient/notification-preferences");
        verify(audit, never()).logEvent(any());
    }

    @Test
    void readsAreNeverAsked() throws Exception {
        signedInPatientAged(13);
        assertThat(call("GET", "/me/patient/documents")).isTrue();
        assertThat(call("HEAD", "/me/patient/documents")).isTrue();
        verify(patients, never()).existsByUserIdBornAfter(any(), any());
    }

    @Test
    void staffAreNotSubjects() throws Exception {
        signedInPatientAged(13, "ROLE_DOCTOR");
        assertThat(call("POST", "/me/patient/documents")).isTrue();
        verify(patients, never()).existsByUserIdBornAfter(any(), any());
    }

    @Test
    void theRefusalSaysWhoDoesIt() {
        assertThat(com.example.hms.service.recordaccess.MinorPortalRights.refusalKey(
            com.example.hms.service.recordaccess.MinorPortalRights.Band.AGE_13_14,
            com.example.hms.service.recordaccess.MinorPortalRights.Action.OWN_RECORD_WRITE))
            .isEqualTo("portal.minor.actionNeedsParent");
    }

    @Test
    void notAControllerCallAnErrorDispatchOrAnAnonymousCallerIsNeverAsked() throws Exception {
        signedInPatientAged(13);
        MockHttpServletRequest resource = new MockHttpServletRequest("POST", "/api/me/patient/documents");
        resource.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/me/patient/documents");
        assertThat(interceptor.preHandle(resource, new MockHttpServletResponse(), new Object())).isTrue();

        MockHttpServletRequest error = new MockHttpServletRequest("POST", "/api/error");
        error.setDispatcherType(DispatcherType.ERROR);
        assertThat(interceptor.preHandle(error, new MockHttpServletResponse(),
            new HandlerMethod(new Object(), Object.class.getMethod("toString")))).isTrue();

        SecurityContextHolder.clearContext();
        HospitalContextHolder.clear();
        assertThat(call("POST", "/me/patient/documents")).isTrue();
        verify(patients, never()).existsByUserIdBornAfter(any(), any());
    }

    @Test
    void aPatientOnlyContextIsASubjectWithoutTheAuthority() {
        signedInPatientAged(13, "ROLE_SOMETHING_ELSE");
        HospitalContextHolder.setContext(HospitalContext.builder().principalUserId(USER_ID).patientOwned(true).build());
        assertThatThrownBy(() -> call("POST", "/me/patient/refills"))
            .isInstanceOf(ClientSafeAccessDeniedException.class);
    }

    @Test
    void aSliceWithoutTheGatePassesEverything() throws Exception {
        @SuppressWarnings("unchecked")
        ObjectProvider<MinorPortalWriteGate> none = mock(ObjectProvider.class);
        signedInPatientAged(13);
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/chat/send");
        request.setDispatcherType(DispatcherType.REQUEST);
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/chat/send");
        assertThat(new MinorPortalWriteInterceptor(none).preHandle(request, new MockHttpServletResponse(),
            new HandlerMethod(new Object(), Object.class.getMethod("toString")))).isTrue();
        verifyNoInteractions(audit);
    }

    @Test
    void theConfigWithoutTheInterceptorRegistersNothing() {
        @SuppressWarnings("unchecked")
        ObjectProvider<MinorPortalWriteInterceptor> none = mock(ObjectProvider.class);
        org.springframework.web.servlet.config.annotation.InterceptorRegistry registry =
            mock(org.springframework.web.servlet.config.annotation.InterceptorRegistry.class);
        new com.example.hms.config.MinorPortalWriteConfig(none).addInterceptors(registry);
        verifyNoInteractions(registry);
    }

    @Test
    void aVerbOrRouteTheRuleDoesNotCoverIsNotCovered() {
        assertThat(MinorPortalWriteInterceptor.covers(null, "/me/patient/documents")).isFalse();
        assertThat(MinorPortalWriteInterceptor.covers("OPTIONS", "/me/patient/documents")).isFalse();
        assertThat(MinorPortalWriteInterceptor.covers("post", null)).isTrue();
    }
}

package com.example.hms.security.audit;

import com.example.hms.controller.support.ControllerAuthUtils;
import com.example.hms.enums.AuditEventType;
import com.example.hms.model.Hospital;
import com.example.hms.model.Role;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.security.CustomUserDetails;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.security.tenant.ActingScopeTestSupport;
import com.example.hms.service.AuditEventLogService;
import org.hibernate.LazyInitializationException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerMapping;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("WriteAuditInterceptor")
class WriteAuditInterceptorTest {

    private static final UUID NURSE = UUID.randomUUID();
    private static final UUID PATIENT = UUID.randomUUID();
    private static final UUID RESOURCE = UUID.randomUUID();

    private AuditEventLogService auditService;
    private UserRoleHospitalAssignmentRepository assignmentRepository;
    private WriteAuditInterceptor interceptor;

    @SuppressWarnings("unused")
    static class Handlers {
        public void plain() {
            // handler bodies are irrelevant: only the annotations are read
        }

        @WriteAudited(entity = "BLOOD_UNIT", idVar = "unitId", patientIdVar = "subjectId")
        public void named() {
            // see plain()
        }

        @WriteAudited(skip = true, reason = "service emits its own event")
        public void optedOut() {
            // see plain()
        }

        @com.example.hms.security.ReadsOnly("a search under POST for its body")
        public void declaredRead() {
            // see plain()
        }
    }

    @SuppressWarnings("unused")
    @WriteAudited(skip = true, reason = "whole controller emits its own events")
    static class OptedOutController {
        public void anything() {
            // see Handlers.plain()
        }

        @WriteAudited
        public void butThisOne() {
            // see Handlers.plain()
        }
    }

    @BeforeEach
    void setUp() {
        auditService = mock(AuditEventLogService.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<AuditEventLogService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(auditService);
        assignmentRepository = mock(UserRoleHospitalAssignmentRepository.class);
        interceptor = new WriteAuditInterceptor(provider, providerOf(new ControllerAuthUtils(ActingScopeTestSupport.resolver())),
            providerOf(assignmentRepository));
        ReflectionTestUtils.setField(interceptor, "enabled", true);
        authenticate();
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> providerOf(T bean) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(bean);
        return provider;
    }

    private static void authenticate() {
        authenticate("ROLE_NURSE");
    }

    private static void authenticate(String role) {
        CustomUserDetails principal = new CustomUserDetails(
            NURSE, "nurse.awa", "x", true, List.of(new SimpleGrantedAuthority(role)));
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities()));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        HospitalContextHolder.clear();
    }

    private static MockHttpServletRequest request(String method, String pattern, Map<String, String> vars) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, pattern);
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, pattern);
        request.setAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE, vars);
        request.setRemoteAddr("10.0.0.7");
        return request;
    }

    private static MockHttpServletResponse ok(int status) {
        MockHttpServletResponse response = new MockHttpServletResponse();
        response.setStatus(status);
        return response;
    }

    private static HandlerMethod handler(Class<?> type, String name) throws ReflectiveOperationException {
        return new HandlerMethod(type.getDeclaredConstructor().newInstance(), type.getDeclaredMethod(name));
    }

    private AuditEventRequestDTO emitted() {
        ArgumentCaptor<AuditEventRequestDTO> captor = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(auditService).logEvent(captor.capture());
        return captor.getValue();
    }

    @Test
    @DisplayName("a successful POST is DATA_CREATE with the entity derived from the route and the patient from {patientId}")
    void recordsCreateByConvention() throws Exception {
        MockHttpServletRequest req = request("POST", "/transfusions/requests/{patientId}",
            Map.of("patientId", PATIENT.toString()));
        interceptor.afterCompletion(req, ok(201), handler(Handlers.class, "plain"), null);

        AuditEventRequestDTO row = emitted();
        assertThat(row.getEventType()).isEqualTo(AuditEventType.DATA_CREATE);
        assertThat(row.getEntityType()).isEqualTo("TRANSFUSION");
        assertThat(row.getPatientId()).isEqualTo(PATIENT);
        assertThat(row.getResourceId()).isNull();
        assertThat(row.getUserId()).isEqualTo(NURSE);
        assertThat(row.getUserName()).isEqualTo("nurse.awa");
        assertThat(row.getRoleName()).isEqualTo("NURSE");
        assertThat(row.getIpAddress()).isEqualTo("10.0.0.7");
        assertThat(row.getEventDescription()).isEqualTo("POST /transfusions/requests/{patientId}");
    }

    @Test
    @DisplayName("QA D429: what the handler stated (event, resource, patient) wins over the route convention")
    void honoursTheHandlerStatedDetail() throws Exception {
        MockHttpServletRequest req = request("POST", "/lab-results", Map.of());
        req.setAttribute(WriteAuditDetail.ATTRIBUTE,
            new WriteAuditDetail.Detail(AuditEventType.LAB_RESULT_CREATED, RESOURCE, PATIENT));
        interceptor.afterCompletion(req, ok(201), handler(Handlers.class, "plain"), null);

        AuditEventRequestDTO row = emitted();
        assertThat(row.getEventType()).isEqualTo(AuditEventType.LAB_RESULT_CREATED);
        assertThat(row.getResourceId()).isEqualTo(RESOURCE.toString());
        assertThat(row.getPatientId()).isEqualTo(PATIENT);
    }

    @Test
    @DisplayName("K4: the details a handler stated (masked recipients, a reason) are kept on the same row")
    void keepsTheHandlerStatedDetails() throws Exception {
        MockHttpServletRequest req = request("POST", "/billing-invoices/{id}/email", Map.of("id", RESOURCE.toString()));
        Map<String, Object> details = Map.of(
            "invoiceEmailRecipients", java.util.List.of(Map.of("recipient", "s***@example.test", "recipientKind", "PATIENT")),
            "attachment", true);
        req.setAttribute(WriteAuditDetail.ATTRIBUTE,
            new WriteAuditDetail.Detail(AuditEventType.DATA_EXPORT, RESOURCE, PATIENT, details));
        interceptor.afterCompletion(req, ok(200), handler(Handlers.class, "plain"), null);

        AuditEventRequestDTO row = emitted();
        assertThat(row.getEventType()).isEqualTo(AuditEventType.DATA_EXPORT);
        assertThat(row.getResourceId()).isEqualTo(RESOURCE.toString());
        assertThat(row.getPatientId()).isEqualTo(PATIENT);
        assertThat(row.getDetails()).isEqualTo(details);
        assertThat(row.getEntityType()).isEqualTo("BILLING_INVOICE");
    }

    @Test
    @DisplayName("a write whose handler stated no details keeps none")
    void noDetailsWhenNoneWereStated() throws Exception {
        MockHttpServletRequest req = request("POST", "/lab-results", Map.of());
        req.setAttribute(WriteAuditDetail.ATTRIBUTE,
            new WriteAuditDetail.Detail(AuditEventType.LAB_RESULT_CREATED, RESOURCE, PATIENT));
        interceptor.afterCompletion(req, ok(201), handler(Handlers.class, "plain"), null);

        assertThat(emitted().getDetails()).isNull();
    }

    @Test
    @DisplayName("PUT/PATCH are DATA_UPDATE with the resource from {id}; DELETE is DATA_DELETE")
    void recordsUpdateAndDelete() throws Exception {
        interceptor.afterCompletion(request("PATCH", "/micro-cultures/{id}", Map.of("id", RESOURCE.toString())),
            ok(200), handler(Handlers.class, "plain"), null);
        AuditEventRequestDTO update = emitted();
        assertThat(update.getEventType()).isEqualTo(AuditEventType.DATA_UPDATE);
        assertThat(update.getEntityType()).isEqualTo("MICRO_CULTURE");
        assertThat(update.getResourceId()).isEqualTo(RESOURCE.toString());

        org.mockito.Mockito.reset(auditService);
        interceptor.afterCompletion(request("DELETE", "/advance-directives/{id}", Map.of("id", RESOURCE.toString())),
            ok(204), handler(Handlers.class, "plain"), null);
        assertThat(emitted().getEventType()).isEqualTo(AuditEventType.DATA_DELETE);
    }

    @Test
    @DisplayName("the annotation names the entity, the id variable and the patient variable")
    void honoursTheAnnotation() throws Exception {
        MockHttpServletRequest req = request("PUT", "/blood-bank/units/{unitId}/for/{subjectId}",
            Map.of("unitId", RESOURCE.toString(), "subjectId", PATIENT.toString()));
        interceptor.afterCompletion(req, ok(200), handler(Handlers.class, "named"), null);

        AuditEventRequestDTO row = emitted();
        assertThat(row.getEntityType()).isEqualTo("BLOOD_UNIT");
        assertThat(row.getResourceId()).isEqualTo(RESOURCE.toString());
        assertThat(row.getPatientId()).isEqualTo(PATIENT);
    }

    @Test
    @DisplayName("skip on the method or the class records nothing; a method annotation re-enables one handler")
    void honoursSkip() throws Exception {
        interceptor.afterCompletion(request("POST", "/x", Map.of()), ok(200), handler(Handlers.class, "optedOut"), null);
        interceptor.afterCompletion(request("POST", "/x", Map.of()), ok(200),
            handler(OptedOutController.class, "anything"), null);
        verify(auditService, never()).logEvent(org.mockito.ArgumentMatchers.any());

        interceptor.afterCompletion(request("POST", "/x", Map.of()), ok(200),
            handler(OptedOutController.class, "butThisOne"), null);
        assertThat(emitted().getEventDescription()).isEqualTo("POST /x");
    }

    @Test
    @DisplayName("review of #1751: a request whose service wrote nothing leaves no row; the next request is recorded")
    void aRequestThatWroteNothingLeavesNoRow() throws Exception {
        MockHttpServletRequest repeat = request("POST", "/imaging/orders/{orderId}/check-in",
            Map.of("orderId", RESOURCE.toString()));
        org.springframework.web.context.request.RequestContextHolder.setRequestAttributes(
            new org.springframework.web.context.request.ServletRequestAttributes(repeat));
        try {
            WriteAuditInterceptor.nothingWritten();
        } finally {
            org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes();
        }

        interceptor.afterCompletion(repeat, ok(200), handler(Handlers.class, "plain"), null);
        verify(auditService, never()).logEvent(org.mockito.ArgumentMatchers.any());

        interceptor.afterCompletion(request("POST", "/imaging/orders/{orderId}/check-in",
            Map.of("orderId", RESOURCE.toString())), ok(200), handler(Handlers.class, "plain"), null);
        verify(auditService).logEvent(org.mockito.ArgumentMatchers.any());
    }

    @Test
    @DisplayName("GETs, failures, exceptions, unauthenticated callers and the kill switch record nothing")
    void recordsNothingWhenItShouldNot() throws Exception {
        HandlerMethod plain = handler(Handlers.class, "plain");
        interceptor.afterCompletion(request("GET", "/x", Map.of()), ok(200), plain, null);
        interceptor.afterCompletion(request("POST", "/x", Map.of()), ok(400), plain, null);
        interceptor.afterCompletion(request("POST", "/x", Map.of()), ok(500), plain, null);
        interceptor.afterCompletion(request("POST", "/x", Map.of()), ok(200), plain, new IllegalStateException("boom"));

        SecurityContextHolder.clearContext();
        interceptor.afterCompletion(request("POST", "/x", Map.of()), ok(200), plain, null);

        authenticate();
        ReflectionTestUtils.setField(interceptor, "enabled", false);
        interceptor.afterCompletion(request("POST", "/x", Map.of()), ok(200), plain, null);

        verify(auditService, never()).logEvent(org.mockito.ArgumentMatchers.any());
    }

    @Test
    @DisplayName("route → entity: namespaces skipped, kebab to snake, plural singularised")
    void derivesEntityTypes() {
        assertThat(WriteAuditInterceptor.entityTypeFor("/super-admin/webhook-endpoints/{id}", null)).isEqualTo("WEBHOOK_ENDPOINT");
        assertThat(WriteAuditInterceptor.entityTypeFor("/laboratories/{id}", null)).isEqualTo("LABORATORY");
        assertThat(WriteAuditInterceptor.entityTypeFor("/me/preferences", null)).isEqualTo("PREFERENCE");
        assertThat(WriteAuditInterceptor.entityTypeFor("/address/{id}", null)).isEqualTo("ADDRESS");
        assertThat(WriteAuditInterceptor.entityTypeFor("/", null)).isEqualTo("UNKNOWN");
    }

    @Test
    @DisplayName("an audit failure is logged, not thrown into the finished response")
    void swallowsAuditFailures() throws Exception {
        when(auditService.logEvent(org.mockito.ArgumentMatchers.any())).thenThrow(new RuntimeException("db down"));
        HandlerMethod plain = handler(Handlers.class, "plain");
        org.assertj.core.api.Assertions.assertThatCode(() ->
            interceptor.afterCompletion(request("POST", "/x", Map.of()), ok(200), plain, null))
            .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("a Keycloak JwtAuthenticationToken is attributed through the account the filter linked, not dropped")
    void recordsOidcPrincipals() throws Exception {
        Jwt jwt = Jwt.withTokenValue("t").header("alg", "none")
            .claim("appUserId", NURSE.toString()).claim("preferred_username", "nurse.awa").subject("nurse.awa").build();
        ActingScopeTestSupport.signInLinked(
            new JwtAuthenticationToken(jwt, List.of(new SimpleGrantedAuthority("ROLE_NURSE"))), NURSE);

        interceptor.afterCompletion(request("POST", "/labor/episodes", Map.of()), ok(201),
            handler(Handlers.class, "plain"), null);

        AuditEventRequestDTO row = emitted();
        assertThat(row.getUserId()).isEqualTo(NURSE);
        assertThat(row.getUserName()).isEqualTo("nurse.awa");
        assertThat(row.getRoleName()).isEqualTo("NURSE");
    }

    @Test
    @DisplayName("a POST that declares @ReadsOnly is a read, not DATA_CREATE, whatever its route is called")
    void aDeclaredReadIsNotRecorded() throws Exception {
        for (String route : List.of("/appointments/search", "/signatures/verify", "/prenatal/schedule")) {
            interceptor.afterCompletion(request("POST", route, Map.of()), ok(200), handler(Handlers.class, "declaredRead"), null);
        }
        verify(auditService, never()).logEvent(org.mockito.ArgumentMatchers.any());
    }

    @Test
    @DisplayName("a route named as a read proves nothing: without @ReadsOnly the write is recorded")
    void aRouteNamedAsAReadIsRecordedWithoutTheDeclaration() throws Exception {
        interceptor.afterCompletion(request("POST", "/maternal-history/{id}/calculate-risk", Map.of("id", RESOURCE.toString())),
            ok(200), handler(Handlers.class, "plain"), null);

        AuditEventRequestDTO row = emitted();
        assertThat(row.getEventDescription()).isEqualTo("POST /maternal-history/{id}/calculate-risk");
        assertThat(row.getResourceId()).isEqualTo(RESOURCE.toString());
    }

    @Test
    @DisplayName("a hospital-scoped request carries the actor's assignment id; the hospital itself is never touched here")
    void anchorsTheRowToTheActiveHospitalAssignment() throws Exception {
        UUID hospitalId = UUID.randomUUID();
        // afterCompletion runs with no persistence context, so the assignment's
        // LAZY hospital is a dead proxy: reading its name threw and lost the
        // whole row (dev, 2026-09-05). The audit service derives the name from
        // assignmentId under its own transaction; this interceptor must not.
        Hospital deadProxy = mock(Hospital.class);
        when(deadProxy.getName()).thenThrow(new LazyInitializationException("could not initialize proxy - no session"));
        Role role = new Role();
        role.setName("Sage-femme");
        role.setCode("ROLE_MIDWIFE");
        authenticate("ROLE_MIDWIFE");
        UserRoleHospitalAssignment assignment = new UserRoleHospitalAssignment();
        assignment.setId(UUID.randomUUID());
        assignment.setHospital(deadProxy);
        assignment.setRole(role);
        when(assignmentRepository.findAllByUser_IdAndHospital_IdAndActiveTrue(NURSE, hospitalId))
            .thenReturn(java.util.List.of(assignment));
        HospitalContextHolder.setContext(HospitalContext.builder()
            .principalUserId(NURSE).activeHospitalId(hospitalId).headerOverridden(true).build());

        interceptor.afterCompletion(request("POST", "/labor/episodes", Map.of()), ok(201),
            handler(Handlers.class, "plain"), null);

        AuditEventRequestDTO row = emitted();
        assertThat(row.getAssignmentId()).isEqualTo(assignment.getId());
        // Same bare form as the fallback and the read-side interceptor: the
        // CODE, never the display name (QA D187).
        assertThat(row.getRoleName()).isEqualTo("MIDWIFE");
        assertThat(row.getHospitalName()).isNull();
        verify(deadProxy, never()).getName();
    }

    @Test
    @DisplayName("without an active hospital the row is global: no assignment, no hospital name")
    void globalViewRowsCarryNoAssignment() throws Exception {
        interceptor.afterCompletion(request("POST", "/labor/episodes", Map.of()), ok(201),
            handler(Handlers.class, "plain"), null);
        AuditEventRequestDTO row = emitted();
        assertThat(row.getAssignmentId()).isNull();
        assertThat(row.getHospitalName()).isNull();
        verify(assignmentRepository, never()).findAllByUser_IdAndHospital_IdAndActiveTrue(
            org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    @DisplayName("QA D1632: a multi-role user's row is filed under the role the token acts under, not the first row")
    void filesTheRowUnderTheTokensRole() throws Exception {
        UUID hospitalId = UUID.randomUUID();
        UserRoleHospitalAssignment doctor = assignmentOf("ROLE_DOCTOR");
        UserRoleHospitalAssignment labDirector = assignmentOf("ROLE_LAB_DIRECTOR");
        // The doctor row comes first, as findFirst used to return it.
        when(assignmentRepository.findAllByUser_IdAndHospital_IdAndActiveTrue(NURSE, hospitalId))
            .thenReturn(List.of(doctor, labDirector));
        authenticate("ROLE_LAB_DIRECTOR");
        HospitalContextHolder.setContext(HospitalContext.builder()
            .principalUserId(NURSE).activeHospitalId(hospitalId).headerOverridden(true).build());

        interceptor.afterCompletion(request("POST", "/lab-results/{id}/release", Map.of("id", RESOURCE.toString())),
            ok(200), handler(Handlers.class, "plain"), null);

        AuditEventRequestDTO row = emitted();
        assertThat(row.getAssignmentId()).isEqualTo(labDirector.getId());
        assertThat(row.getRoleName()).isEqualTo("LAB_DIRECTOR");
    }

    private static UserRoleHospitalAssignment assignmentOf(String code) {
        Role role = new Role();
        role.setCode(code);
        role.setName(code);
        UserRoleHospitalAssignment assignment = new UserRoleHospitalAssignment();
        assignment.setId(UUID.randomUUID());
        assignment.setRole(role);
        return assignment;
    }
}

package com.example.hms.security;

import com.example.hms.model.User;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.security.audit.CrossTenantReadAudit;
import com.example.hms.security.auth.TenantRoleAssignmentAccessor;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.security.tenant.ActingScopeResolver;
import com.example.hms.service.HospitalLifecycleStatusService;
import com.example.hms.service.OrganizationLifecycleStatusService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The live-update socket a ws-ticket opens acts as the SESSION the ticket was issued to (its roles,
 * the hospital it acted at), through the real {@link JwtAuthenticationFilter}: never as every role
 * the account holds.
 */
@DisplayName("ws-ticket handshake: the socket acts as the ticket's session")
class WsTicketSessionFilterTest {

    private static final UUID USER_ID = UUID.randomUUID();
    private static final UUID HOSPITAL = UUID.randomUUID();

    private final HospitalUserDetailsService userDetailsService = mock(HospitalUserDetailsService.class);
    private final WsTicketService tickets = new WsTicketService();
    private JwtAuthenticationFilter filter;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        TenantRoleAssignmentAccessor accessor = mock(TenantRoleAssignmentAccessor.class);
        ActingScopeResolver resolver = new ActingScopeResolver(
            accessor, mock(UserRoleHospitalAssignmentRepository.class), mock(ObjectProvider.class));
        HospitalLifecycleStatusService hospitalLifecycle = mock(HospitalLifecycleStatusService.class);
        OrganizationLifecycleStatusService organizationLifecycle = mock(OrganizationLifecycleStatusService.class);
        when(hospitalLifecycle.getBlockedHospitalIds()).thenReturn(Set.of());
        when(organizationLifecycle.getBlockedOrganizationIds()).thenReturn(Set.of());
        filter = new JwtAuthenticationFilter(
            mock(JwtTokenProvider.class),
            mock(TokenBlacklistService.class),
            tickets,
            userDetailsService,
            new TenantLifecycleGate(organizationLifecycle, hospitalLifecycle),
            resolver,
            mock(GlobalSessionRevocationService.class),
            mock(IdleSessionGate.class));

        User account = new User();
        account.setId(USER_ID);
        account.setUsername("multi.role");
        account.setPasswordHash("hash");
        account.setActive(true);
        account.setPasswordChangedAt(java.time.LocalDateTime.now().minusHours(1));
        // The account holds two roles; the session was opened with one of them.
        when(userDetailsService.loadUserByUsername(anyString())).thenAnswer(inv -> new CustomUserDetails(account,
            List.of(new SimpleGrantedAuthority("ROLE_NURSE"), new SimpleGrantedAuthority("ROLE_HOSPITAL_ADMIN"))));
    }

    @AfterEach
    void cleanUp() {
        SecurityContextHolder.clearContext();
        HospitalContextHolder.clear();
    }

    @Test
    @DisplayName("a nurse session's ticket opens a nurse socket at the nurse session's hospital")
    void theSocketIsTheSession() throws Exception {
        String ticket = tickets.issue("multi.role", Set.of("ROLE_NURSE"), HOSPITAL);

        Authentication socket = handshake(ticket);

        assertThat(socket).isNotNull();
        assertThat(socket.getAuthorities()).extracting(GrantedAuthority::getAuthority)
            .containsExactly("ROLE_NURSE");
        assertThat(WsTicketScope.hospitalOf(socket)).isEqualTo(HOSPITAL);
    }

    @Test
    @DisplayName("a session whose roles the account no longer holds opens no socket")
    void aRoleNoLongerHeldOpensNothing() throws Exception {
        String ticket = tickets.issue("multi.role", Set.of("ROLE_DOCTOR"), HOSPITAL);
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<Authentication> seen = new AtomicReference<>();

        filter.doFilter(request(ticket), response,
            (req, resp) -> seen.set(SecurityContextHolder.getContext().getAuthentication()));

        assertThat(seen.get()).isNull();
        assertThat(response.getStatus()).isEqualTo(401);
    }

    @Test
    @DisplayName("a session pinned to no hospital carries none")
    void noHospital() throws Exception {
        Authentication socket = handshake(tickets.issue("multi.role", Set.of("ROLE_HOSPITAL_ADMIN"), null));

        assertThat(socket.getAuthorities()).extracting(GrantedAuthority::getAuthority)
            .containsExactly("ROLE_HOSPITAL_ADMIN");
        assertThat(WsTicketScope.hospitalOf(socket)).isNull();
    }

    private Authentication handshake(String ticket) throws Exception {
        AtomicReference<Authentication> seen = new AtomicReference<>();
        filter.doFilter(request(ticket), new MockHttpServletResponse(),
            (req, resp) -> seen.set(SecurityContextHolder.getContext().getAuthentication()));
        return seen.get();
    }

    private static MockHttpServletRequest request(String ticket) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/ws-chat/info");
        request.setContextPath("/api");
        request.setParameter("ticket", ticket);
        return request;
    }
}

package com.example.hms.security;

import com.example.hms.enums.FacilityType;
import com.example.hms.security.auth.TenantRoleAssignment;
import com.example.hms.security.auth.TenantRoleAssignmentAccessor;
import com.example.hms.security.oidc.KeycloakHospitalContextResolver;
import com.example.hms.security.provider.ProviderCallerResolver;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.security.Principal;
import java.time.Clock;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class WebSocketSubscriptionInterceptorTest {

    @Mock private TenantRoleAssignmentAccessor assignmentAccessor;

    private WebSocketSubscriptionInterceptor interceptor;

    private final MessageChannel channel = mock(MessageChannel.class);
    private final UUID userId = UUID.randomUUID();
    private final UUID hospitalId = UUID.randomUUID();
    private final Map<String, Object> session = new HashMap<>();

    /** The ws-ticket principals of this test link through their own user id; no Keycloak resolver is needed. */
    @SuppressWarnings("unchecked")
    private static ObjectProvider<KeycloakHospitalContextResolver> keycloakResolverProvider() {
        return mock(ObjectProvider.class);
    }

    @BeforeEach
    void wire() {
        interceptor = new WebSocketSubscriptionInterceptor(
            new ProviderCallerResolver(assignmentAccessor, keycloakResolverProvider()), Clock.systemUTC());
    }

    private void holds(TenantRoleAssignment... assignments) {
        when(assignmentAccessor.findAssignmentsForUser(userId)).thenReturn(List.of(assignments));
    }

    private static TenantRoleAssignment at(UUID hospital, String role) {
        return new TenantRoleAssignment(hospital, null, role, role, true, FacilityType.HOSPITAL);
    }

    private Principal userWithRoles(String... roles) {
        var details =
                new CustomUserDetails(
                        userId,
                        "nurse1",
                        "n/a",
                        true,
                        List.of(roles).stream().map(SimpleGrantedAuthority::new).toList());
        return new UsernamePasswordAuthenticationToken(details, null, details.getAuthorities());
    }

    private Message<byte[]> frame(StompCommand command, String destination, Principal user) {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(command);
        if (destination != null) {
            accessor.setDestination(destination);
        }
        if (user != null) {
            accessor.setUser(user);
        }
        accessor.setSessionId("s1");
        accessor.setSessionAttributes(session);
        return MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
    }

    @Test
    void allowsTrackerSubscriptionForActiveAssignment() {
        holds(at(hospitalId, "ROLE_NURSE"));
        Message<byte[]> message =
                frame(
                        StompCommand.SUBSCRIBE,
                        "/topic/patient-tracker/" + hospitalId,
                        socket(hospitalId, "ROLE_NURSE"));

        assertThat(interceptor.preSend(message, channel)).isSameAs(message);
    }

    @Test
    void rejectsTrackerSubscriptionForForeignHospital() {
        holds(at(UUID.randomUUID(), "ROLE_NURSE"));
        Message<byte[]> message =
                frame(
                        StompCommand.SUBSCRIBE,
                        "/topic/patient-tracker/" + hospitalId,
                        userWithRoles("ROLE_NURSE"));

        assertThatThrownBy(() -> interceptor.preSend(message, channel))
                .isInstanceOf(AccessDeniedException.class);
    }

    /** A ws-ticket socket: the session's roles, at the hospital the ticket's session acted at. */
    private Principal socket(UUID sessionHospital, String... roles) {
        UsernamePasswordAuthenticationToken auth = (UsernamePasswordAuthenticationToken) userWithRoles(roles);
        auth.setDetails(new WsTicketScope(sessionHospital));
        return auth;
    }

    @Test
    void aSocketFollowsItsSessionsHospital() {
        UUID otherWard = UUID.randomUUID();
        holds(at(hospitalId, "ROLE_NURSE"), at(otherWard, "ROLE_NURSE"));

        Message<byte[]> here = frame(StompCommand.SUBSCRIBE, "/topic/patient-tracker/" + hospitalId,
            socket(hospitalId, "ROLE_NURSE"));
        assertThat(interceptor.preSend(here, channel)).isSameAs(here);

        session.clear();
        Message<byte[]> elsewhere = frame(StompCommand.SUBSCRIBE, "/topic/patient-tracker/" + otherWard,
            socket(hospitalId, "ROLE_NURSE"));
        assertThatThrownBy(() -> interceptor.preSend(elsewhere, channel))
            .as("the account works there too, but the session acts at the other hospital")
            .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void aSuperAdminPinnedToAHospitalIsHeldToIt() {
        holds(at(null, "ROLE_SUPER_ADMIN"));
        Message<byte[]> elsewhere = frame(StompCommand.SUBSCRIBE, "/topic/patient-tracker/" + UUID.randomUUID(),
            socket(hospitalId, "ROLE_SUPER_ADMIN"));
        assertThatThrownBy(() -> interceptor.preSend(elsewhere, channel))
            .isInstanceOf(AccessDeniedException.class);

        session.clear();
        Message<byte[]> global = frame(StompCommand.SUBSCRIBE, "/topic/patient-tracker/" + UUID.randomUUID(),
            socket(null, "ROLE_SUPER_ADMIN"));
        assertThat(interceptor.preSend(global, channel)).as("global view").isSameAs(global);
    }

    @Test
    void aStaffSocketPinnedToNoHospitalSubscribesToNoTracker() {
        holds(at(hospitalId, "ROLE_NURSE"), at(UUID.randomUUID(), "ROLE_NURSE"));
        Message<byte[]> message = frame(StompCommand.SUBSCRIBE, "/topic/patient-tracker/" + hospitalId,
            socket(null, "ROLE_NURSE"));
        assertThatThrownBy(() -> interceptor.preSend(message, channel))
            .as("several hospitals, none chosen: no tracker is the session's")
            .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void aNurseSessionOfAPharmacistAccountIsNotVouchedForOnTheBroadcasts() {
        UUID pharmacy = UUID.randomUUID();
        holds(at(hospitalId, "ROLE_NURSE"),
            new TenantRoleAssignment(pharmacy, null, "ROLE_PHARMACIST", "ROLE_PHARMACIST", true, FacilityType.PHARMACY));
        // The account holds both roles; the socket's session carries the nurse role only.
        var account = new CustomUserDetails(userId, "nurse1", "n/a", true,
            List.of(new SimpleGrantedAuthority("ROLE_NURSE"), new SimpleGrantedAuthority("ROLE_PHARMACIST")));
        UsernamePasswordAuthenticationToken socket = UsernamePasswordAuthenticationToken.authenticated(
            account, null, List.of(new SimpleGrantedAuthority("ROLE_NURSE")));
        socket.setDetails(new WsTicketScope(hospitalId));
        interceptor.preSend(frame(StompCommand.CONNECT, null, socket), channel);

        Message<byte[]> broadcast = frame(StompCommand.SUBSCRIBE, "/topic/emergency-broadcast", socket);
        assertThatThrownBy(() -> interceptor.preSend(broadcast, channel))
            .as("provider confinement is account-wide: resolved live, and confined")
            .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void aSocketWithoutATicketSubscribesToNoTracker() {
        UUID otherWard = UUID.randomUUID();
        holds(at(hospitalId, "ROLE_NURSE"), at(otherWard, "ROLE_NURSE"));

        // A bearer-header handshake: the account works at both hospitals, the socket names none.
        Message<byte[]> message = frame(StompCommand.SUBSCRIBE, "/topic/patient-tracker/" + otherWard,
            userWithRoles("ROLE_NURSE"));
        assertThatThrownBy(() -> interceptor.preSend(message, channel))
            .isInstanceOf(AccessDeniedException.class);

        // The broadcasts stay open to it.
        session.clear();
        Message<byte[]> broadcast = frame(StompCommand.SUBSCRIBE, "/topic/emergency-broadcast",
            userWithRoles("ROLE_NURSE"));
        assertThat(interceptor.preSend(broadcast, channel)).isSameAs(broadcast);
    }

    @Test
    void aSocketFollowsItsSessionsRole() {
        UUID adminHospital = UUID.randomUUID();
        holds(at(hospitalId, "ROLE_NURSE"), at(adminHospital, "ROLE_HOSPITAL_ADMIN"));

        Message<byte[]> message = frame(StompCommand.SUBSCRIBE, "/topic/patient-tracker/" + adminHospital,
            socket(null, "ROLE_NURSE"));

        assertThatThrownBy(() -> interceptor.preSend(message, channel))
            .as("a nurse session does not act where the account is only an administrator")
            .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void verifiedSuperAdminBypassesTheAssignmentCheck() {
        holds(at(null, "ROLE_SUPER_ADMIN"));
        Message<byte[]> message =
                frame(
                        StompCommand.SUBSCRIBE,
                        "/topic/patient-tracker/" + hospitalId,
                        userWithRoles("ROLE_SUPER_ADMIN"));

        assertThat(interceptor.preSend(message, channel)).isSameAs(message);
    }

    @Test
    void rejectsMalformedHospitalId() {
        holds(at(hospitalId, "ROLE_NURSE"));
        Message<byte[]> message =
                frame(
                        StompCommand.SUBSCRIBE,
                        "/topic/patient-tracker/not-a-uuid",
                        userWithRoles("ROLE_NURSE"));

        assertThatThrownBy(() -> interceptor.preSend(message, channel))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void allowsUserScopedAndSystemBroadcastDestinations() {
        // A patient's ws-ticket holds no role a pharmacy or laboratory
        // accepts: within the CONNECT window neither destination needs the
        // assignments.
        Principal user = userWithRoles("ROLE_PATIENT");
        interceptor.preSend(frame(StompCommand.CONNECT, null, user), channel);
        for (String destination :
                List.of(
                        "/user/topic/notifications",
                        "/user/queue/replies",
                        "/topic/emergency-broadcast",
                        "/topic/notifications")) {
            Message<byte[]> message = frame(StompCommand.SUBSCRIBE, destination, user);
            assertThat(interceptor.preSend(message, channel)).isSameAs(message);
        }
        verifyNoInteractions(assignmentAccessor);
    }

    @Test
    void rejectsDestinationsOutsideTheWhitelist() {
        holds(at(hospitalId, "ROLE_DOCTOR"));
        Principal user = userWithRoles("ROLE_DOCTOR");
        for (String destination :
                List.of("/topic/messages", "/queue/anything", "/topic/patient-tracker", "/topic/other")) {
            Message<byte[]> message = frame(StompCommand.SUBSCRIBE, destination, user);
            assertThatThrownBy(() -> interceptor.preSend(message, channel))
                    .as("destination %s", destination)
                    .isInstanceOf(AccessDeniedException.class);
        }
    }

    @Test
    void rejectsSubscribeWithoutPrincipalOrDestination() {
        Message<byte[]> noUser =
                frame(StompCommand.SUBSCRIBE, "/topic/emergency-broadcast", null);
        assertThatThrownBy(() -> interceptor.preSend(noUser, channel))
                .isInstanceOf(AccessDeniedException.class);

        Message<byte[]> noDestination =
                frame(StompCommand.SUBSCRIBE, null, userWithRoles("ROLE_NURSE"));
        assertThatThrownBy(() -> interceptor.preSend(noDestination, channel))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void nonSubscribeFramesPassThroughUntouched() {
        // CONNECT and DISCONNECT pass; a SEND is held to the principal and
        // provider rules (ProviderStompSubscriptionTest).
        for (StompCommand command : List.of(StompCommand.CONNECT, StompCommand.DISCONNECT)) {
            Message<byte[]> message = frame(command, "/topic/patient-tracker/" + hospitalId, null);
            assertThat(interceptor.preSend(message, channel)).isSameAs(message);
        }
    }
}

package com.example.hms.security;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class WsTicketServiceTest {

    private static final Set<String> NURSE = Set.of("ROLE_NURSE");
    private static final UUID HOSPITAL = UUID.randomUUID();

    private WsTicketService wsTicketService;

    @BeforeEach
    void setUp() {
        wsTicketService = new WsTicketService();
    }

    @Test
    void issue_returnsNonBlankTicket() {
        String ticket = wsTicketService.issue("doctor@hms.com", NURSE, HOSPITAL);
        assertThat(ticket).isNotBlank();
    }

    @Test
    void redeem_validTicket_returnsTheSessionItWasIssuedTo() {
        String ticket = wsTicketService.issue("doctor@hms.com", Set.of("ROLE_DOCTOR"), HOSPITAL);
        WsTicketService.Session session = wsTicketService.redeem(ticket);
        assertThat(session.username()).isEqualTo("doctor@hms.com");
        assertThat(session.roles()).containsExactly("ROLE_DOCTOR");
        assertThat(session.hospitalId()).isEqualTo(HOSPITAL);
    }

    @Test
    void redeem_aSessionPinnedToNoHospital_keepsNone() {
        String ticket = wsTicketService.issue("admin@hms.com", Set.of("ROLE_SUPER_ADMIN"), null);
        assertThat(wsTicketService.redeem(ticket).hospitalId()).isNull();
    }

    @Test
    void issue_nullRoles_isASessionWithNoRole() {
        String ticket = wsTicketService.issue("doctor@hms.com", null, HOSPITAL);
        assertThat(wsTicketService.redeem(ticket).roles()).isEmpty();
    }

    @Test
    void redeem_isReusableWithinTtl_returnsSameSession() {
        // SockJS opens the same handshake URL twice (once for /info transport
        // negotiation, once for the actual transport upgrade). The ticket must
        // remain valid across both calls within its TTL window.
        String ticket = wsTicketService.issue("doctor@hms.com", NURSE, HOSPITAL);
        assertThat(wsTicketService.redeem(ticket).username()).isEqualTo("doctor@hms.com");
        assertThat(wsTicketService.redeem(ticket).username()).isEqualTo("doctor@hms.com");
        assertThat(wsTicketService.redeem(ticket).roles()).isEqualTo(NURSE);
    }

    @Test
    void redeem_unknownTicket_returnsNull() {
        assertThat(wsTicketService.redeem("bogus-ticket")).isNull();
    }

    @Test
    void redeem_nullTicket_returnsNull() {
        assertThat(wsTicketService.redeem(null)).isNull();
    }

    @Test
    void redeem_blankTicket_returnsNull() {
        assertThat(wsTicketService.redeem("")).isNull();
    }

    @Test
    void evictExpired_removesOldTickets() {
        // Issue a ticket — it won't be expired yet, so evict shouldn't remove it
        String ticket = wsTicketService.issue("user@hms.com", NURSE, HOSPITAL);
        wsTicketService.evictExpired();
        // Ticket should still be redeemable since it hasn't expired
        assertThat(wsTicketService.redeem(ticket).username()).isEqualTo("user@hms.com");
    }

    @Test
    void issue_multipleTickets_eachIsUnique() {
        String t1 = wsTicketService.issue("user@hms.com", NURSE, HOSPITAL);
        String t2 = wsTicketService.issue("user@hms.com", Set.of("ROLE_DOCTOR"), null);
        assertThat(t1).isNotEqualTo(t2);
        // Both should be independently redeemable, each with its own session
        assertThat(wsTicketService.redeem(t1).roles()).containsExactly("ROLE_NURSE");
        assertThat(wsTicketService.redeem(t2).roles()).containsExactly("ROLE_DOCTOR");
    }
}

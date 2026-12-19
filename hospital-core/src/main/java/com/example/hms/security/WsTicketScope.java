package com.example.hms.security;

import org.springframework.security.core.Authentication;

import java.security.Principal;
import java.util.UUID;

/**
 * The hospital a live-update socket acts at: the one its ws-ticket's issuing request acted at
 * ({@link WsTicketService.Session#hospitalId()}), carried as the socket authentication's details
 * by {@link JwtAuthenticationFilter}. {@code null} when that request was pinned to none (a
 * super-admin's global view, a patient's own records, or a staff session at several hospitals
 * whose ticket request named none): a super-admin then keeps the global view, and a staff
 * session subscribes to no patient tracker (it acts at no single hospital).
 */
public record WsTicketScope(UUID hospitalId) {

    /** {@code principal}'s ticket scope, or {@code null} when its socket was not opened with a ws-ticket. */
    public static WsTicketScope of(Principal principal) {
        return principal instanceof Authentication authentication
            && authentication.getDetails() instanceof WsTicketScope scope ? scope : null;
    }

    /** The hospital {@code principal}'s socket was opened at, or {@code null}. */
    public static UUID hospitalOf(Principal principal) {
        return principal instanceof Authentication authentication
            && authentication.getDetails() instanceof WsTicketScope scope ? scope.hospitalId() : null;
    }
}

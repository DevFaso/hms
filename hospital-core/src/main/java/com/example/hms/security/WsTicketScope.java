package com.example.hms.security;

import org.springframework.security.core.Authentication;

import java.security.Principal;
import java.util.UUID;

/**
 * The hospital a live-update socket acts at: the one its ws-ticket's issuing request acted at
 * ({@link WsTicketService.Session#hospitalId()}), carried as the socket authentication's details
 * by {@link JwtAuthenticationFilter}. {@code null} when that request was pinned to none (a
 * super-admin's global view, a patient's own records): the session's hospitals then bound it, as
 * they bound the request.
 */
public record WsTicketScope(UUID hospitalId) {

    /** The hospital {@code principal}'s socket was opened at, or {@code null}. */
    public static UUID hospitalOf(Principal principal) {
        return principal instanceof Authentication authentication
            && authentication.getDetails() instanceof WsTicketScope scope ? scope.hospitalId() : null;
    }
}

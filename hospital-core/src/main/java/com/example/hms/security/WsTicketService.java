package com.example.hms.security;

import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Issues short-lived tickets for WebSocket handshake authentication.
 * <p>
 * Flow (paths shown without the {@code /api} servlet context-path; the portal's
 * Nginx + Spring's {@code server.servlet.context-path=/api} prepend it, so the
 * browser sees {@code POST /api/auth/ws-ticket} and {@code GET /api/ws-chat?ticket=…}):
 * <ol>
 *   <li>Authenticated user calls {@code POST /auth/ws-ticket}</li>
 *   <li>Server generates a random ticket, stores it mapped to the session it was issued to:
 *       the username, the session's roles and the hospital the request acted at</li>
 *   <li>Frontend connects to {@code /ws-chat?ticket=<ticket>} (i.e. {@code /api/ws-chat?…} from the browser)</li>
 *   <li>Filter calls {@link #redeem(String)} — returns that session if the ticket is valid</li>
 * </ol>
 *
 * <p><b>The ticket is the session's, not the account's.</b> A staff member with several roles
 * opens a session with one of them (and an identity-provider session carries its token's roles);
 * the live-update socket the ticket opens acts through exactly those roles, at the hospital the
 * issuing request acted at, never through every role the account holds. There is no way to issue
 * a ticket without them.
 *
 * <p>Tickets are reusable within the {@value #TICKET_TTL_MS}-ms TTL window. SockJS opens
 * the same handshake URL twice (once for {@code /info} transport negotiation, once for the
 * actual transport), so a single-use semantic would burn the ticket on the first hit and
 * 401 the second. Bounding replay to the TTL keeps the attack surface tight while letting
 * the legitimate handshake complete.
 *
 * <p>The TTL is sized to absorb a SockJS reconnect cycle (initial connect, transport
 * upgrade, plus one or two reconnect attempts on a flaky network) without forcing the
 * client back through {@code /auth/ws-ticket}. The frontend still re-mints on hard failure;
 * the longer window just stops a one-second blip from cascading into a permanent 401.
 *
 * <p><strong>Limitation:</strong> in-memory; not shared across instances.
 * Replace with Redis-backed store when horizontal scaling is required.
 */
@Slf4j
@Service
public class WsTicketService {

    private static final long TICKET_TTL_MS = 300_000; // 5 minutes
    private static final int TICKET_BYTE_LENGTH = 32;
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    /**
     * The session a ticket was issued to.
     *
     * @param username   the account
     * @param roles      the session's roles ({@link ActingHospitalRoles#sessionRolesOf}): never
     *                   {@code null}, empty for a session with no role
     * @param hospitalId the hospital the issuing request acted at, or {@code null} when it was
     *                   pinned to none (a super-admin's global view, a patient's own records)
     */
    public record Session(String username, Set<String> roles, UUID hospitalId) {
        public Session {
            roles = roles == null ? Set.of() : Set.copyOf(roles);
        }
    }

    /** ticket → TicketEntry(session, expiresAt) */
    private final Map<String, TicketEntry> tickets = new ConcurrentHashMap<>();

    /**
     * Generate a short-lived ticket for the given session. The same ticket may be
     * redeemed multiple times until its TTL expires (see class Javadoc).
     *
     * @param username     the authenticated user's username
     * @param sessionRoles the session's roles ({@link ActingHospitalRoles#sessionRolesOf})
     * @param hospitalId   the hospital the issuing request acted at, or {@code null}
     * @return an opaque, URL-safe ticket string
     */
    public String issue(String username, Set<String> sessionRoles, UUID hospitalId) {
        byte[] bytes = new byte[TICKET_BYTE_LENGTH];
        SECURE_RANDOM.nextBytes(bytes);
        String ticket = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        long expiresAt = System.currentTimeMillis() + TICKET_TTL_MS;
        tickets.put(ticket, new TicketEntry(new Session(username, sessionRoles, hospitalId), expiresAt));
        log.debug("[WS-TICKET] Issued ticket expiresAt={}", expiresAt);
        return ticket;
    }

    /**
     * Redeem a ticket. Returns the session it was issued to if the ticket is valid and not expired.
     * The entry stays in the map until its TTL expires so SockJS can reuse the ticket
     * across the {@code /info} negotiation and the actual transport handshake.
     * Returns {@code null} for unknown or expired tickets.
     */
    public Session redeem(String ticket) {
        if (ticket == null || ticket.isBlank()) {
            return null;
        }
        TicketEntry entry = tickets.get(ticket);
        if (entry == null) {
            // DEBUG, deliberately, and not WARN however tempting. redeem() is reached from
            // JwtAuthenticationFilter BEFORE authentication, for any request to /api/ws-chat
            // carrying a ?ticket= — so at WARN any unauthenticated caller could drive
            // unbounded warning volume, and an ordinary TTL lapse followed by a SockJS retry
            // would do it by accident. See the comment on the expiry branch for the other half.
            log.debug("[WS-TICKET] Unknown ticket");
            return null;
        }
        if (System.currentTimeMillis() > entry.expiresAt()) {
            tickets.remove(ticket, entry);
            // DEBUG for the volume reason above, and for a second one: this line carries a
            // username. Prod runs these loggers at INFO, so promoting it would put a username
            // into a third-party log store for the first time, on a recurring event — the exact
            // thing the dev log-level change was partly meant to stop.
            log.debug("[WS-TICKET] Expired ticket");
            return null;
        }
        log.debug("[WS-TICKET] Redeemed ticket");
        return entry.session();
    }

    /** Evict expired tickets every 60 seconds. */
    @Scheduled(fixedRate = 60_000)
    public void evictExpired() {
        long now = System.currentTimeMillis();
        int before = tickets.size();
        tickets.entrySet().removeIf(e -> e.getValue().expiresAt() <= now);
        int evicted = before - tickets.size();
        if (evicted > 0) {
            log.info("[WS-TICKET] Evicted {} expired tickets, {} remaining", evicted, tickets.size());
        }
    }

    private record TicketEntry(Session session, long expiresAt) {}
}

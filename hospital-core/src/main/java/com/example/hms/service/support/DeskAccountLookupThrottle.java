package com.example.hms.service.support;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.service.AuditEventLogService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * QA D4803 / D4806 (r82): counts, for each desk user, the steps that named an account no code was sent for (an
 * existing-account link, a parent's access to a minor's record). After {@link #MAX_REFUSALS} in {@link #WINDOW_MS}
 * those steps answer "limit reached" for every identifier until the oldest refusal leaves the window: the steps are
 * for the person at the desk, not for trying identifiers. As {@code FamilyGrantThrottle} on the portal.
 *
 * <p>Kept in this instance's memory: a restart, or another instance, starts a fresh count. The per-desk-user SMS cap
 * of the verification service ({@code sendCapReached}) bounds the codes actually sent.
 *
 * <p>Two budgets per desk user, kept apart:</p>
 * <ul>
 *   <li>{@link #MAX_REFUSALS}: the code steps' refusals and every link of an existing patient from outside the
 *       record's organisation (or of a record nobody holds), refused or not;</li>
 *   <li>{@link #MAX_MATCH_CHECKS}: the registration form's duplicate checks asked with a complete identity.</li>
 * </ul>
 * <p>A link and a duplicate check take their place in the budget atomically before anything is looked at
 * ({@link #reserveLinkAttempt}, {@link #reserveMatchCheck}), so requests running at once cannot pass it together. A
 * request without a desk user takes nothing and is refused.</p>
 *
 * <p>Every refusal, and every request answered "limit reached", is audited with the step and a reason code, never the
 * identifier the desk typed.
 */
@Component
@Slf4j
public class DeskAccountLookupThrottle {

    /** The reason codes of the audit rows. */
    public static final String REASON_NO_ELIGIBLE_ACCOUNT = "NO_ELIGIBLE_ACCOUNT";
    public static final String REASON_CODE_NOT_SENT = "CODE_NOT_SENT";
    public static final String REASON_CODE_NOT_CONFIRMED = "CODE_NOT_CONFIRMED";
    public static final String REASON_LIMIT_REACHED = "LIMIT_REACHED";
    /** A link of an existing patient refused: unknown, or another organisation's without a matching identity. */
    public static final String REASON_NOT_LINKED = "NOT_LINKED";
    public static final String STEP_REGISTRATION_LINK = "REGISTRATION_LINK";
    public static final String LINK_REFUSED_DESCRIPTION = "Patient link refused at the desk";
    /** The registration form's duplicate check, asked with a complete identity. */
    public static final String STEP_REGISTRATION_MATCH = "REGISTRATION_MATCH";

    public static final int MAX_REFUSALS = 10;
    public static final long WINDOW_MS = 60 * 60 * 1000L;
    /**
     * The complete-identity duplicate checks a desk may run in the window; its own budget, not the one of
     * {@link #MAX_REFUSALS}. Every such check counts the same, whatever was typed, whether anyone holds it and whether
     * a record of another organisation is proposed, so the budget says nothing about who exists; it is larger than
     * {@link #MAX_REFUSALS} because a desk registering new patients asks it for each of them.
     */
    public static final int MAX_MATCH_CHECKS = 60;
    static final int MAX_TRACKED = 10_000;

    private final Map<UUID, Deque<Long>> refusals = new ConcurrentHashMap<>();
    private final Map<UUID, Deque<Long>> matchChecks = new ConcurrentHashMap<>();
    private final Clock clock;
    private final AuditEventLogService auditEventLogService;

    public DeskAccountLookupThrottle(Clock clock, AuditEventLogService auditEventLogService) {
        this.clock = clock;
        this.auditEventLogService = auditEventLogService;
    }

    /** Counts one refused step for {@code deskUserId} and audits it (step and reason code only). */
    public void recordRefusal(UUID deskUserId, UUID hospitalId, String step, String reason) {
        refused(deskUserId);
        audit(deskUserId, hospitalId, step, reason);
    }

    /** Audits a request answered "limit reached" (not counted: the window is already full). */
    public void auditLimited(UUID deskUserId, UUID hospitalId, String step) {
        audit(deskUserId, hospitalId, step, REASON_LIMIT_REACHED);
    }

    /**
     * Takes one place in the {@link #MAX_REFUSALS} budget for a link of an existing patient from outside the record's
     * organisation, before anything about the record is looked at: atomic with the check, so links running at once
     * cannot pass the budget together. The same budget as the code steps: each names a person the desk should have
     * in front of it.
     *
     * @return {@code false}, taking nothing, when the budget is used up or there is no desk user
     */
    public boolean reserveLinkAttempt(UUID deskUserId) {
        return reserve(refusals, deskUserId, MAX_REFUSALS);
    }

    /** Audits a refused link (reason code only, never the identifier or the identity typed); already counted. */
    public void auditLinkRefusal(UUID deskUserId, UUID hospitalId) {
        audit(deskUserId, hospitalId, STEP_REGISTRATION_LINK, REASON_NOT_LINKED);
    }

    /** Audits a link answered "limit reached" (not counted: the window is already full). */
    public void auditLinkLimited(UUID deskUserId, UUID hospitalId) {
        audit(deskUserId, hospitalId, STEP_REGISTRATION_LINK, REASON_LIMIT_REACHED);
    }

    /**
     * Takes one place in the {@link #MAX_MATCH_CHECKS} budget for a complete-identity duplicate check, before any
     * candidate is looked at: atomic with the check, so checks running at once cannot pass the budget together.
     *
     * @return {@code false}, taking nothing, when the budget is used up or there is no desk user
     */
    public boolean reserveMatchCheck(UUID deskUserId) {
        return reserve(matchChecks, deskUserId, MAX_MATCH_CHECKS);
    }

    /** Audits a duplicate check answered without other organisations' records because the budget is used up. */
    public void auditMatchLimited(UUID deskUserId, UUID hospitalId) {
        audit(deskUserId, hospitalId, STEP_REGISTRATION_MATCH, REASON_LIMIT_REACHED);
    }

    private void audit(UUID deskUserId, UUID hospitalId, String step, String reason) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("step", step);
        details.put("reason", reason);
        boolean link = STEP_REGISTRATION_LINK.equals(step) || STEP_REGISTRATION_MATCH.equals(step);
        try {
            auditEventLogService.logEvent(AuditEventRequestDTO.builder()
                .eventType(link ? AuditEventType.PATIENT_UPDATE : AuditEventType.MFA_CHALLENGE)
                .status(AuditStatus.FAILURE)
                .userId(deskUserId)
                .hospitalId(hospitalId)
                .entityType(link ? "PatientHospitalRegistration" : "PhoneOtpChallenge")
                .eventDescription(link ? LINK_REFUSED_DESCRIPTION : "Verification code refused at the desk")
                .details(details)
                .build());
        } catch (RuntimeException ex) {
            log.warn("[desk-lookup] refusal not audited: {}", ex.getClass().getSimpleName());
        }
    }

    /** Whether {@code deskUserId} has used up the refusals of the current window. */
    public boolean blocked(UUID deskUserId) {
        return deskUserId != null && recent(refusals, deskUserId, clock.millis()) >= MAX_REFUSALS;
    }

    /** Records one refused step for {@code deskUserId}. */
    void refused(UUID deskUserId) {
        count(refusals, deskUserId);
    }

    private void count(Map<UUID, Deque<Long>> counts, UUID deskUserId) {
        if (deskUserId == null) {
            return;
        }
        long now = clock.millis();
        forgetIdle(counts, now);
        counts.compute(deskUserId, (key, times) -> {
            Deque<Long> kept = times == null ? new ArrayDeque<>() : times;
            kept.addLast(now);
            return kept;
        });
    }

    /**
     * Checks the window and takes a place in it in one step per desk user. Each desk user's times are read and
     * changed only inside the map's per-key atomic {@code compute}, so two reservations never see the same count;
     * no lock is taken on the times themselves.
     */
    private boolean reserve(Map<UUID, Deque<Long>> counts, UUID deskUserId, int max) {
        if (deskUserId == null) {
            return false;
        }
        long now = clock.millis();
        forgetIdle(counts, now);
        boolean[] taken = {false};
        counts.compute(deskUserId, (key, times) -> {
            Deque<Long> kept = times == null ? new ArrayDeque<>() : times;
            dropExpired(kept, now);
            if (kept.size() < max) {
                kept.addLast(now);
                taken[0] = true;
            }
            return kept;
        });
        return taken[0];
    }

    /** Past {@link #MAX_TRACKED} desk users, forgets the idle ones, each atomically with its own updates. */
    private void forgetIdle(Map<UUID, Deque<Long>> counts, long now) {
        if (counts.size() <= MAX_TRACKED) {
            return;
        }
        for (UUID key : java.util.List.copyOf(counts.keySet())) {
            counts.computeIfPresent(key, (k, times) ->
                times.isEmpty() || now - times.peekLast() >= WINDOW_MS ? null : times);
        }
    }

    private static void dropExpired(Deque<Long> times, long now) {
        while (!times.isEmpty() && now - times.peekFirst() >= WINDOW_MS) {
            times.removeFirst();
        }
    }

    /** The places taken in the window, read inside the same per-key atomic step as every change. */
    private int recent(Map<UUID, Deque<Long>> counts, UUID deskUserId, long now) {
        int[] size = {0};
        counts.computeIfPresent(deskUserId, (key, times) -> {
            dropExpired(times, now);
            size[0] = times.size();
            return times;
        });
        return size[0];
    }
}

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
     * The complete-identity duplicate checks a desk may run in the window without proposing a record of another
     * organisation. Every such check counts the same, whatever was typed and whether anyone holds it, so the
     * budget says nothing about who exists; it is larger than {@link #MAX_REFUSALS} because a desk registering new
     * patients asks it for each of them.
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
     * Counts one refused link of an existing patient to the desk's hospital and audits it (reason code only, never
     * the identifier or the identity typed). The same budget as the code steps: each names a person the desk
     * should have in front of it.
     */
    public void recordLinkRefusal(UUID deskUserId, UUID hospitalId) {
        refused(deskUserId);
        audit(deskUserId, hospitalId, STEP_REGISTRATION_LINK, REASON_NOT_LINKED);
    }

    /** Audits a link answered "limit reached" (not counted: the window is already full). */
    public void auditLinkLimited(UUID deskUserId, UUID hospitalId) {
        audit(deskUserId, hospitalId, STEP_REGISTRATION_LINK, REASON_LIMIT_REACHED);
    }

    /** Whether {@code deskUserId} has used up the complete-identity duplicate checks of the current window. */
    public boolean matchChecksUsedUp(UUID deskUserId) {
        return deskUserId != null && recent(matchChecks, deskUserId, clock.millis()) >= MAX_MATCH_CHECKS;
    }

    /** Counts one complete-identity duplicate check that proposed no record of another organisation. */
    public void recordMatchCheck(UUID deskUserId) {
        count(matchChecks, deskUserId);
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
        if (counts.size() > MAX_TRACKED) {
            counts.entrySet().removeIf(entry -> {
                synchronized (entry.getValue()) {
                    return entry.getValue().isEmpty() || now - entry.getValue().peekLast() >= WINDOW_MS;
                }
            });
        }
        Deque<Long> times = counts.computeIfAbsent(deskUserId, key -> new ArrayDeque<>());
        synchronized (times) {
            times.addLast(now);
        }
    }

    private int recent(Map<UUID, Deque<Long>> counts, UUID deskUserId, long now) {
        Deque<Long> times = counts.get(deskUserId);
        if (times == null) {
            return 0;
        }
        synchronized (times) {
            while (!times.isEmpty() && now - times.peekFirst() >= WINDOW_MS) {
                times.removeFirst();
            }
            return times.size();
        }
    }
}

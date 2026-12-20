package com.example.hms.service.integration.message;

import com.example.hms.enums.integration.IntegrationMessageDirection;
import com.example.hms.enums.integration.IntegrationMessageStatus;
import com.example.hms.exception.ConflictException;
import com.example.hms.model.integration.IntegrationMessageEvent;
import com.example.hms.repository.integration.IntegrationMessageEventRepository;
import com.example.hms.utility.MessageUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;

/**
 * MVP-c3 — Bridges-style per-message recorder. Sibling of
 * {@link com.example.hms.service.integration.health.IntegrationHealthRecorder}:
 * the health recorder captures *probe* outcomes (one row per "is this
 * integration healthy right now?"); this one captures *messages*
 * (one row per actual partner-protocol payload that crossed the wire).
 *
 * <p>All public methods run in {@link Propagation#REQUIRES_NEW} so a
 * caller's transaction can roll back without losing the trace, and they
 * never throw — a bug in the recorder must not fail the partner-side
 * write that triggered it. PHI in the payload is truncated at
 * {@link #MAX_PAYLOAD_CHARS} and encrypted at rest by the entity's
 * {@code EncryptedStringConverter}.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class IntegrationMessageRecorder {

    /** Hard cap so a 10 MB FHIR Bundle can't blow up the audit table. */
    static final int MAX_PAYLOAD_CHARS = 64 * 1024;
    /** {@code correlation_id} is {@code VARCHAR(120)} (V89). */
    static final int MAX_CORRELATION_ID_CHARS = 120;
    /**
     * {@code integration_id} is {@code VARCHAR(120) NOT NULL} (V89). Callers
     * that build it through {@code MllpRecordingContext} are already bounded,
     * but the guard belongs here too: this is the column whose overflow drops
     * a row silently, and a caller that has not been migrated to the helper
     * — there is still one — would otherwise hit exactly that.
     */
    static final int MAX_INTEGRATION_ID_CHARS = 120;
    /**
     * {@code message_type} is {@code VARCHAR(64)} (V89), and on the MLLP
     * paths it is MSH-9 as the sender wrote it — unvalidated, and HL7 v2
     * allows far more than 64 characters there. Truncate rather than let the
     * insert throw: this recorder swallows its own failures by design, so an
     * over-long value would silently drop the row instead of recording it.
     */
    static final int MAX_MESSAGE_TYPE_CHARS = 64;
    /**
     * How long one row serves for a repeating problem. Long enough that a
     * retry timer cannot multiply the copies, short enough that a problem
     * which comes back after being cleared brings its own row and its own
     * evidence.
     */
    static final Duration BODY_DEDUPE_WINDOW = Duration.ofHours(24);
    private static final int MAX_ERROR_CHARS = 2_000;

    private final IntegrationMessageEventRepository repository;
    private com.example.hms.service.integration.health.IntegrationHealthRecorder health;

    @org.springframework.beans.factory.annotation.Autowired
    void setHealth(com.example.hms.service.integration.health.IntegrationHealthRecorder recorder) {
        health = recorder;
    }

    private void noteInbound(IntegrationMessageEvent event) {
        String sender = event.getIntegrationId();
        if (health == null || event.getDirection() != IntegrationMessageDirection.INBOUND
                || sender == null || !sender.startsWith("MLLP:")) return;
        String key = truncate(sender, 100);
        if (event.getStatus() == IntegrationMessageStatus.FAILED) {
            health.recordFailure(key, event.getOrganizationId(), event.getErrorMessage(), null);
        } else {
            health.recordSuccess(key, event.getOrganizationId(), null);
        }
    }

    /**
     * Record an outbound or inbound message as it crossed the wire.
     * Returns the persisted entity so the caller (e.g. a synchronous
     * partner adapter) can capture the {@code correlationId} and pass
     * it through downstream logs. Returns {@code null} on persistence
     * failure — the caller does not need to special-case it.
     *
     * <p>Sonar review fix — renamed from {@code record} to
     * {@code recordMessage} so it does not collide with Java 21's
     * contextual {@code record} keyword.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public IntegrationMessageEvent recordMessage(
        String integrationId,
        UUID organizationId,
        IntegrationMessageDirection direction,
        String messageType,
        String payload,
        IntegrationMessageStatus status,
        String errorMessage
    ) {
        return persist(integrationId, organizationId, direction, messageType,
            payload, status, errorMessage, null);
    }

    /**
     * As above, but with the caller choosing the {@code correlationId}.
     *
     * <p>Added for a specific problem, and deliberately additive: the
     * seven-argument form above is unchanged and still mints a fresh random
     * id, so every existing caller behaves exactly as it did.
     *
     * <p>The reason a caller would want to choose one is
     * {@code IntegrationMessageEventRepository.countUnresolvedDeadLetters},
     * which counts a {@code FAILED} row only when no <em>later</em> row shares
     * its {@code correlationId}. A refusal that an HL7 sender retries on a
     * timer therefore accumulates one unresolved dead letter per retry when
     * each row gets a random id — thousands a day for a single misconfigured
     * feed, burying the refusals an operator has not seen yet. Passing a
     * <b>stable</b> id derived from what is actually wrong (the sender, the
     * message type, the reason — never anything per-message) makes each retry
     * supersede the last, so the badge shows one dead letter per real problem
     * and it clears when the problem stops recurring.
     *
     * <p>{@code correlationId} is not unique in the schema and replay flows
     * already reuse one across rows by design (V89), so this is the column
     * working as intended rather than a new contract. A null id keeps the
     * random-per-row behaviour.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public IntegrationMessageEvent recordMessage(
        String integrationId,
        UUID organizationId,
        IntegrationMessageDirection direction,
        String messageType,
        String payload,
        IntegrationMessageStatus status,
        String errorMessage,
        String correlationId
    ) {
        return persist(integrationId, organizationId, direction, messageType,
            payload, status, errorMessage, correlationId);
    }

    /**
     * The insert itself, with no propagation of its own.
     *
     * <p>Extracted so that nothing in this class self-invokes an annotated
     * method. A {@code this} call does not pass back through the proxy, so
     * the {@code REQUIRES_NEW} on the method being called would be silently
     * inert — harmless where it happened, but exactly the kind of thing that
     * is true until someone moves a caller. Now the annotation lives on the
     * public entry points, the shared body has none, and what each caller
     * gets is decided at the entry point it came through:
     * {@link #recordMessage} gives a new transaction,
     * {@link #recordRecurringFailure} deliberately does not.
     */
    private IntegrationMessageEvent persist(
        String integrationId,
        UUID organizationId,
        IntegrationMessageDirection direction,
        String messageType,
        String payload,
        IntegrationMessageStatus status,
        String errorMessage,
        String correlationId
    ) {
        if (correlationId != null && correlationId.startsWith("lab-result:")
                && repository.countByCorrelationId(correlationId) > 0) {
            status = IntegrationMessageStatus.REPLAYED;
        }
        try {
            String resolvedCorrelationId = correlationId == null
                ? UUID.randomUUID().toString()
                : truncate(correlationId, MAX_CORRELATION_ID_CHARS);
            IntegrationMessageEvent event = IntegrationMessageEvent.builder()
                .integrationId(truncate(integrationId, MAX_INTEGRATION_ID_CHARS))
                .organizationId(organizationId)
                .direction(direction)
                .messageType(truncate(messageType, MAX_MESSAGE_TYPE_CHARS))
                .correlationId(resolvedCorrelationId)
                .payload(truncate(payload, MAX_PAYLOAD_CHARS))
                .status(status)
                .errorMessage(truncate(errorMessage, MAX_ERROR_CHARS))
                .attemptCount(1)
                .lastAttemptedAt(LocalDateTime.now())
                .receivedAt(LocalDateTime.now())
                .build();
            IntegrationMessageEvent saved = repository.save(event);
            noteInbound(event);
            return saved;
        } catch (RuntimeException ex) {
            // Best-effort — same posture as IntegrationHealthRecorder.
            log.error("[INTEGRATION-MESSAGE] Failed to record message for {}", integrationId, ex);
            return null;
        }
    }

    /**
     * Record a rejection that a sender will keep retrying, <b>folding the
     * retry into the row it is a retry of</b> rather than inserting a new one.
     *
     * <p>A stable correlation id alone keeps a retry storm to one
     * <em>counted</em> dead letter, because
     * {@code countUnresolvedDeadLetters} discounts a row once a later one
     * shares its id. It does nothing about what is stored: {@link
     * #recordMessage} inserts on every call, so a vendor retrying an
     * unparseable message every thirty seconds writes thousands of full
     * copies of it a day — PID and all — into a table that keeps each body for months,
     * while the badge reads 1. A bounded badge over unbounded PHI is worse
     * than the visible version, because it says the problem is handled.
     *
     * <p>Storing the body on the <em>first</em> occurrence and nothing after
     * was the first attempt at that and was worse than it looked: the count
     * surfaces the <em>newest</em> row per id, so the one dead letter an
     * operator is pointed at would be precisely the one with no payload, and
     * the row holding the message would be buried under every retry since.
     * The two mechanisms pulled in opposite directions.
     *
     * <p>So a repeat within {@link #BODY_DEDUPE_WINDOW} updates the existing
     * row in place: {@code attemptCount} goes up, {@code lastAttemptedAt} and
     * the reason are refreshed, and the payload is replaced by the latest
     * one. One row per problem per window, it is the row the badge counts, it
     * holds a body, and that body is current rather than a day stale. Rows,
     * stored bodies and counted dead letters are all bounded by the number of
     * distinct problems instead of by the sender's retry timer.
     *
     * <p>The window keeps the fold from becoming amnesia: a vendor whose
     * framing bug was diagnosed and cleared in January, shipping a different
     * failure in June that lands on the same reason, gets a new row rather
     * than a quiet increment on the old one.
     *
     * <p><b>Not transactional, deliberately — and therefore not isolated.</b>
     * Unlike {@link #recordMessage}, this gives you no {@code REQUIRES_NEW}:
     * it goes straight to the unannotated {@link #persist}, so every
     * repository call simply joins whatever transaction the caller has. Its caller is the MLLP dispatcher, which has none, so each call
     * takes its own — which is exactly what makes the lookup safe to fail.
     * Inside a {@code REQUIRES_NEW} of its own, a lookup that threw would
     * mark the transaction rollback-only and take the row and its body down
     * with it, on the one path where the body is the only evidence there is.
     *
     * <p><b>Do not call this from a transactional caller.</b> The row would
     * roll back with them, on a path whose whole point is surviving a
     * rollback. The inbound services stay on {@link #recordMessage} for that
     * reason: they are {@code @Transactional}, so they need the isolation
     * more than they need the fold — their rejection rows carry no payload,
     * which is the expensive half.
     *
     * <p>The read and the write are not atomic, so two retries arriving
     * together can both insert; bounded by the concurrency rather than by the
     * retry count, which is the point. A null {@code correlationId} means
     * there is nothing to fold into and the row is inserted as normal.
     */
    public IntegrationMessageEvent recordRecurringFailure(
        String integrationId,
        UUID organizationId,
        IntegrationMessageDirection direction,
        String messageType,
        String payload,
        String errorMessage,
        String correlationId
    ) {
        if (correlationId != null) {
            try {
                // FAILED only. A replay copies the original's correlation
                // id onto its REPLAYED row, and folding a retry into that
                // would rewrite an audit row with another message's body and
                // leave countUnresolvedDeadLetters - which counts FAILED - at
                // zero for a feed that is still failing.
                // The TRUNCATED id, because that is what was stored. Looking
                // up the raw one would silently never match, the fold would
                // never engage, and every retry would insert a fresh row with
                // a full body - the exact failure this class truncates to
                // avoid, arrived at from the other end.
                Optional<IntegrationMessageEvent> earlier = repository
                    .findFirstByCorrelationIdAndStatusAndReceivedAtAfterOrderByReceivedAtDesc(
                        truncate(correlationId, MAX_CORRELATION_ID_CHARS),
                        IntegrationMessageStatus.FAILED,
                        LocalDateTime.now().minus(BODY_DEDUPE_WINDOW));
                if (earlier.isPresent()) {
                    IntegrationMessageEvent folded = foldIntoExisting(
                        earlier.get(), organizationId, messageType, payload, errorMessage);
                    if (folded != null) {
                        return folded;
                    }
                    // The fold lost a race, or the row went away. Fall through
                    // to an insert for the same reason a failed lookup does:
                    // on this path the row is the only evidence there is, and
                    // an extra copy beats none.
                }
            } catch (RuntimeException ex) {
                // Best-effort like the rest of this class, and the safe
                // direction is to write a fresh row: an extra copy beats
                // losing the only one.
                log.warn("[INTEGRATION-MESSAGE] Could not fold a recurrence of {}; "
                    + "recording it as a new row", correlationId, ex);
            }
        }
        return persist(integrationId, organizationId, direction, messageType,
            payload, IntegrationMessageStatus.FAILED, errorMessage, correlationId);
    }

    /**
     * One more attempt at a problem already on the board.
     *
     * <p>No {@code @Transactional}, and not by omission: this is reached by
     * self-invocation from {@link #recordRecurringFailure}, where an
     * annotation would be silently inert anyway. The row was read in its own
     * transaction and is detached, so the save is a merge that takes a
     * transaction of its own — which is what keeps a failure here from
     * poisoning anything the caller is doing.
     *
     * <p>Never throws. Returns null when the update could not be applied at
     * all — the connection is gone, a constraint refuses the row — and the
     * caller then inserts instead, because dropping the occurrence entirely
     * would be the one outcome this path cannot afford.
     *
     * <p>It is worth being exact about what that fallback is <em>not</em>:
     * {@code IntegrationMessageEvent} carries no {@code @Version}, so two
     * folds racing do not conflict, they last-write-wins, and a row deleted
     * underneath is re-persisted by the merge. Nothing here detects a lost
     * update. The fallback covers a save that fails, which is the only thing
     * this layer can see.
     *
     * <p>Private, so nothing else can come to depend on the propagation it
     * does not have.
     */
    private IntegrationMessageEvent foldIntoExisting(
        IntegrationMessageEvent existing, UUID organizationId, String messageType,
        String payload, String errorMessage) {
        try {
            existing.setAttemptCount(safeIncrement(existing.getAttemptCount()));
            LocalDateTime now = LocalDateTime.now();
            existing.setLastAttemptedAt(now);
            // receivedAt too, not just lastAttemptedAt: the operator-facing
            // search orders by receivedAt and filters fromDate/toDate on it,
            // so a row left at the timestamp of the first attempt drops out of
            // "what is failing in the last hour" and sinks below unrelated
            // newer traffic - while the badge still counts it. The row now
            // means "this problem, as of now", which is also what keeps an
            // actively retrying feed inside the fold window.
            existing.setReceivedAt(now);
            // The type travels with the payload and the reason. Some scopes
            // deliberately span message types - a de-allowlisted sender's
            // whole feed is one problem - so without this a row could read
            // ORU^R01 while holding an ADT^A08's body and error, and an
            // operator filtering by message_type would get a row that
            // contradicts itself.
            existing.setMessageType(truncate(messageType, MAX_MESSAGE_TYPE_CHARS));
            // The organization travels too. A correlation scope is the sender,
            // not the tenant, so re-pointing an allowlist entry from hospital
            // A to hospital B would otherwise fold B's rejects into A's row
            // and leave organization_id = A: B's operator sees nothing and
            // A's sees a dead letter that is no longer theirs.
            existing.setOrganizationId(organizationId);
            existing.setErrorMessage(truncate(errorMessage, MAX_ERROR_CHARS));
            if (payload != null) {
                existing.setPayload(truncate(payload, MAX_PAYLOAD_CHARS));
            }
            return repository.save(existing);
        } catch (RuntimeException ex) {
            log.error("[INTEGRATION-MESSAGE] Failed to fold a recurrence into {}",
                existing.getId(), ex);
            return null;
        }
    }

    /**
     * Mark a previously-FAILED message as replayed. The same
     * {@code correlationId} is preserved so an operator can read the
     * full retry history; {@code attemptCount} is incremented so a
     * UI counter reflects how many times we've tried.
     *
     * <p>Throws {@link ConflictException} ({@code integration.message.contentPurged})
     * when the retention sweep has erased the row's content, checked under
     * the row lock in this transaction; nothing is written then. Every other
     * failure is swallowed and returns null, as before.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public IntegrationMessageEvent recordReplay(
        UUID originalMessageId,
        IntegrationMessageStatus newStatus,
        String errorMessage
    ) {
        Optional<IntegrationMessageEvent> original;
        try {
            // Locked, and re-checked here rather than trusted from the
            // caller's earlier read: the nightly retention sweep can erase
            // the content between that check and this copy. Without the lock
            // the replay would either copy content the sweep had just erased
            // into a fresh row - restarting its retention clock - or write a
            // REPLAYED row with no content at all.
            original = repository.findByIdForUpdate(originalMessageId);
        } catch (RuntimeException ex) {
            log.error("[INTEGRATION-MESSAGE] Failed to record replay for {}", originalMessageId, ex);
            return null;
        }
        if (original.isPresent() && original.get().getPayloadPurgedAt() != null) {
            // The one exception this class lets out, on purpose: it is the
            // caller's 409, not a recording failure to swallow.
            throw new ConflictException(MessageUtil.resolve("integration.message.contentPurged"));
        }
        // QA D4301: one replay per failure. Checked under the same row lock, so
        // two presses of the button - or two operators - cannot both write a
        // replay: the second waits for the first to commit and then finds it.
        if (original.isPresent() && isAlreadyResolved(original.get())) {
            throw new ConflictException(MessageUtil.resolve("integration.message.replay.alreadyReplayed"));
        }
        try {
            return original
                .map(row -> persistReplay(row, newStatus, errorMessage))
                .orElse(null);
        } catch (RuntimeException ex) {
            log.error("[INTEGRATION-MESSAGE] Failed to record replay for {}", originalMessageId, ex);
            return null;
        }
    }

    private boolean isAlreadyResolved(IntegrationMessageEvent row) {
        return row.getCorrelationId() != null && row.getLastAttemptedAt() != null
            && repository.existsLaterAttempt(row.getCorrelationId(), row.getLastAttemptedAt());
    }

    private IntegrationMessageEvent persistReplay(
        IntegrationMessageEvent original,
        IntegrationMessageStatus newStatus,
        String errorMessage
    ) {
        IntegrationMessageEvent replay = IntegrationMessageEvent.builder()
            .integrationId(original.getIntegrationId())
            .organizationId(original.getOrganizationId())
            .direction(original.getDirection())
            .messageType(original.getMessageType())
            .correlationId(original.getCorrelationId())
            .payload(original.getPayload())
            .status(newStatus)
            .errorMessage(truncate(errorMessage, MAX_ERROR_CHARS))
            .attemptCount(safeIncrement(original.getAttemptCount()))
            .lastAttemptedAt(LocalDateTime.now())
            .receivedAt(LocalDateTime.now())
            .build();
        return repository.save(replay);
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    private static int safeIncrement(Integer current) {
        return current == null ? 2 : current + 1;
    }
}

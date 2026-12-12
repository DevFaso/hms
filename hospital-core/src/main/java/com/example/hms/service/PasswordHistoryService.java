package com.example.hms.service;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.model.PasswordHistory;
import com.example.hms.model.User;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.repository.PasswordHistoryRepository;
import com.example.hms.security.PasswordPolicy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

/**
 * Enforces password history policy: prevents reuse of the last N passwords.
 *
 * <p>Every password a holder chooses for an existing account goes through {@link #choose}: their own
 * change, the forced first sign-in, a reset by link. It refuses the current password and the last
 * {@value #MAX_HISTORY}, and it alone writes the hash and its history row, so no path can do one without
 * the other. A new account's first password is hashed by {@link #encodeFirst} and remembered by
 * {@link #rememberFirst} once the account has an id. A temporary password (someone else's choice) goes
 * through {@code TemporaryPasswords.assign} and never enters the history
 * ({@code PasswordChoiceGuardTest}).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PasswordHistoryService {

    private static final int MAX_HISTORY = 5;

    /** The refusal, worded for the holder; the form shows it under the field. */
    public static final String REUSED_KEY = "auth.password.reused";

    private final PasswordHistoryRepository repository;
    private final PasswordEncoder passwordEncoder;
    private final AuditEventLogService auditEventLogService;

    /**
     * The holder's own new password for an existing account: refused on {@code field} when it is the
     * current one or one of the last {@value #MAX_HISTORY} (audited, ids only), otherwise set on
     * {@code user} and remembered. Runs in the caller's transaction: a refusal leaves everything the
     * caller did unwritten (a reset link stays unspent).
     */
    @Transactional
    public void choose(String field, User user, String rawPassword) {
        // The same rule on every path, here too: length, common passwords, the account's own name.
        PasswordPolicy.require(field, rawPassword, user);
        if (refusesAsReused(user, rawPassword)) {
            throw new FieldBusinessException(field, REUSED_KEY);
        }
        rememberOutgoing(user);
        String encoded = passwordEncoder.encode(rawPassword);
        user.setPasswordHash(encoded);
        remember(user.getId(), encoded);
    }

    /**
     * The password being replaced joins the history when it is the holder's own and is not there yet (an
     * account whose first password predates this rule): it may not come back at the next change. A
     * temporary password is someone else's choice and is never remembered.
     */
    private void rememberOutgoing(User user) {
        String outgoing = user.getPasswordHash();
        boolean temporary = user.isForcePasswordChange() || user.getTemporaryPasswordExpiresAt() != null;
        if (outgoing == null || outgoing.isBlank() || temporary) {
            return;
        }
        boolean known = repository.findByUserIdOrderByCreatedAtDesc(user.getId()).stream()
                .anyMatch(row -> outgoing.equals(row.getPasswordHash()));
        if (!known) {
            repository.save(PasswordHistory.builder().userId(user.getId()).passwordHash(outgoing).build());
        }
    }

    /**
     * Whether {@code rawPassword} is the account's current password or one of its last
     * {@value #MAX_HISTORY}; a refusal is audited (ids only, never the password).
     */
    public boolean refusesAsReused(User user, String rawPassword) {
        if (!isCurrent(user, rawPassword) && !amongTheLast(user.getId(), rawPassword)) {
            return false;
        }
        auditEventLogService.logEvent(AuditEventRequestDTO.builder()
                .eventType(AuditEventType.PASSWORD_HISTORY_VIOLATION)
                .eventDescription("Password change rejected — matches a recent password")
                .userId(user.getId())
                .status(AuditStatus.FAILURE)
                .build());
        return true;
    }

    /** The hash of the password a new account starts with (the holder's own choice at registration). */
    public String encodeFirst(String field, String rawPassword, PasswordPolicy.Identity identity) {
        PasswordPolicy.require(field, rawPassword, identity);
        return passwordEncoder.encode(rawPassword);
    }

    /** Gives an account that is being created (not saved yet) the password its holder chose. */
    public void startWith(User newAccount, String rawPassword) {
        newAccount.setPasswordHash(encodeFirst("password", rawPassword, PasswordPolicy.Identity.of(newAccount)));
    }

    /** Remembers a new account's first password, once the account is saved and has its id. */
    @Transactional
    public void rememberFirst(UUID userId, String encodedPassword) {
        remember(userId, encodedPassword);
    }

    /**
     * The new password against the account's current hash. Reached only by a caller who already proved
     * the account is theirs (the current password, or a live reset link), so it is not a guess at it.
     */
    private boolean isCurrent(User user, String rawPassword) {
        String current = user.getPasswordHash();
        return current != null && !current.isBlank() && passwordEncoder.matches(rawPassword, current);
    }

    /**
     * Check whether the raw password matches any of the last {@value #MAX_HISTORY} stored hashes.
     *
     * @return {@code true} if the password was previously used
     */
    @Transactional(readOnly = true)
    public boolean isPasswordReused(UUID userId, String rawPassword) {
        return amongTheLast(userId, rawPassword);
    }

    /** The comparison itself, in whatever transaction the caller holds. */
    private boolean amongTheLast(UUID userId, String rawPassword) {
        List<PasswordHistory> history = repository.findByUserIdOrderByCreatedAtDesc(userId);
        return history.stream()
                .limit(MAX_HISTORY)
                .anyMatch(h -> passwordEncoder.matches(rawPassword, h.getPasswordHash()));
    }

    /**
     * Record a new password hash in history. Prunes entries beyond {@value #MAX_HISTORY}.
     */
    @Transactional
    public void recordPassword(UUID userId, String encodedPassword) {
        remember(userId, encodedPassword);
    }

    /** The row and the pruning, in the caller's transaction. */
    private void remember(UUID userId, String encodedPassword) {
        repository.save(PasswordHistory.builder()
                .userId(userId)
                .passwordHash(encodedPassword)
                .build());

        // Prune old entries beyond retention limit
        List<PasswordHistory> all = repository.findByUserIdOrderByCreatedAtDesc(userId);
        if (all.size() > MAX_HISTORY) {
            List<PasswordHistory> toDelete = all.subList(MAX_HISTORY, all.size());
            repository.deleteAll(toDelete);
            log.debug("[PASSWORD-HISTORY] Pruned {} old entries for user={}", toDelete.size(), userId);
        }
    }
}

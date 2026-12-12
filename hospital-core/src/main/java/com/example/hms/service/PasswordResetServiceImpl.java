package com.example.hms.service;

import com.example.hms.bootstrap.DeploymentProfiles;
import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.PasswordResetToken;
import com.example.hms.model.User;
import com.example.hms.repository.PasswordResetTokenRepository;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.repository.UserRepository;
import com.example.hms.security.LoginAttemptService;
import com.example.hms.utility.TransactionCallbacks;
import com.example.hms.utility.UserDisplayUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

@Service
@Slf4j
@RequiredArgsConstructor
public class PasswordResetServiceImpl implements PasswordResetService {

    private final UserRepository userRepository;
    private final PasswordResetTokenRepository tokenRepository;
    private final EmailService emailService;
    private final PasswordHistoryService passwordHistoryService;
    private final LoginAttemptService loginAttemptService;
    private final AuditEventLogService auditEventLogService;
    private final SmsService smsService;
    private final org.springframework.context.MessageSource messageSource;
    /**
     * The reset-token clock: it writes {@code expiration} and every validity
     * check and the expired-token cleanup read it back. {@code passwordChangedAt}
     * below is NOT on it — it belongs to the password-rotation aggregate
     * ({@code PasswordRotationScheduler}, {@code UserServiceImpl}), which still
     * reads the system clock.
     */
    private final Clock clock;
    /** Its active profiles decide whether the developer-only debug line may print a reset link. */
    private final org.springframework.core.env.Environment environment;

    @Value("${app.frontend.base-url}")
    private String frontendBaseUrl;

    private static final int TOKEN_BYTES = com.example.hms.utility.LinkTokens.TOKEN_BYTES; // 256-bit entropy
    /** QA D2051: one message for an unknown, expired or already used reset link. */
    public static final String TOKEN_INVALID = "passwordReset.token.invalid";
    /** QA D787: a phone number as typed: digits, an optional leading +, spaces, dots, dashes, brackets. */
    private static final Pattern PHONE_SHAPED = Pattern.compile("[+\\d][\\d\\s().-]*");
    private static final SecureRandom FALLBACK_RANDOM = new SecureRandom();

    /** Reset links asked for anonymously, per account (this instance's memory). */
    private final ResetLinkLimiter linkLimiter = new ResetLinkLimiter();

    /**
     * QA D4802: at most {@link #MAX_LINKS} reset links per account every
     * {@link #WINDOW_MS}, so a stranger cannot flood one person's inbox or phone
     * (or spend the platform's SMS) by asking again and again.
     */
    static final class ResetLinkLimiter {
        static final int MAX_LINKS = 3;
        static final long WINDOW_MS = 15 * 60 * 1000L;
        static final int MAX_TRACKED = 10_000;
        private final java.util.Map<UUID, java.util.Deque<Long>> issued = new java.util.concurrent.ConcurrentHashMap<>();

        boolean tryIssue(UUID accountId, long now) {
            if (accountId == null) {
                return true;
            }
            if (issued.size() > MAX_TRACKED) {
                issued.entrySet().removeIf(entry -> {
                    Long last = entry.getValue().peekLast();
                    return last == null || now - last >= WINDOW_MS;
                });
            }
            java.util.Deque<Long> times = issued.computeIfAbsent(accountId, id -> new java.util.ArrayDeque<>());
            synchronized (times) {
                while (!times.isEmpty() && now - times.peekFirst() >= WINDOW_MS) {
                    times.pollFirst();
                }
                if (times.size() >= MAX_LINKS) {
                    return false;
                }
                times.addLast(now);
                return true;
            }
        }
    }

    /* ===================== ISSUE ===================== */

    @Override
    @Transactional
    public void requestReset(String email, Locale locale) {
        handleResetRequest(email, null);
    }

    @Override
    @Transactional
    public void requestReset(String email, Locale locale, String requestIp) {
        handleResetRequest(email, requestIp);
    }

    @Override
    @Transactional
    public void requestResetByPhone(String phone, Locale locale, String requestIp) {
        User user = findByPhone(phone);
        if (user == null || user.isDeleted()) {
            return;
        }
        issueBySms(user, locale, requestIp);
    }

    @Override
    @Transactional
    public void requestResetByIdentifier(String identifier, Locale locale, String requestIp) {
        String typed = identifier == null ? "" : identifier.trim();
        if (typed.isEmpty()) {
            return;
        }
        boolean typedPhone = !typed.contains("@") && looksLikePhone(typed);
        User user = resolveAccount(typed, typedPhone);
        if (user == null || user.isDeleted()) {
            return;
        }
        // QA D4802: a few links per account per window, whoever asks and from
        // wherever; the anonymous caller's answer is the same either way.
        if (!linkLimiter.tryIssue(user.getId(), clock.millis())) {
            log.warn("🔑 Password reset not sent for user {}: too many links asked for this account recently",
                user.getId());
            return;
        }
        boolean hasEmail = user.getEmail() != null && !user.getEmail().isBlank();
        boolean hasPhone = user.getPhoneNumber() != null && !user.getPhoneNumber().isBlank();
        // The channel the holder typed first when it can deliver; then the other one.
        if (typedPhone && hasPhone && smsService.deliversRealSms()) {
            issueBySms(user, locale, requestIp);
        } else if (hasEmail) {
            handleResetRequest(user, requestIp);
        } else if (hasPhone) {
            issueBySms(user, locale, requestIp);
        } else {
            // Ids only. The dialog's answer tells every holder to ask the
            // reception desk when nothing arrives; the desk's force-reset is
            // the way back for an account with no reachable channel.
            log.warn("🔑 Password reset not sent for user {}: no e-mail address or phone number on the account",
                user.getId());
        }
    }

    /**
     * The account an identifier names: an address, a phone number (local or
     * E.164) when the text is shaped like one, else a username. A phone-shaped
     * text that matches no phone is still tried as a username.
     */
    private User resolveAccount(String typed, boolean typedPhone) {
        try {
            return lookUpAccount(typed, typedPhone);
        } catch (org.springframework.dao.IncorrectResultSizeDataAccessException ambiguous) {
            // Two accounts share the identifier (a username differing only in case,
            // a shared number): no guess, and the same silent answer as for none.
            log.warn("🔑 Password reset not sent: the identifier matches more than one account");
            return null;
        }
    }

    private User lookUpAccount(String typed, boolean typedPhone) {
        if (typed.contains("@")) {
            return userRepository.findByEmail(typed).orElse(null);
        }
        if (typedPhone) {
            User byPhone = findByPhone(typed);
            if (byPhone != null) {
                return byPhone;
            }
        }
        return userRepository.findByUsernameIgnoreCase(typed).orElse(null);
    }

    private User findByPhone(String phone) {
        String e164 = com.example.hms.utility.PhoneNumbers.toE164(
            phone, com.example.hms.utility.PhoneNumbers.DEFAULT_CALLING_CODE);
        return e164 == null ? null : userRepository.findByPhoneNumber(e164).orElse(null);
    }

    private static boolean looksLikePhone(String typed) {
        String digits = typed.replaceAll("\\D", "");
        return PHONE_SHAPED.matcher(typed).matches() && digits.length() >= 6;
    }

    /** QA D171: the link by SMS. Nothing is issued when no SMS transport delivers for real. */
    private void issueBySms(User user, Locale locale, String requestIp) {
        // The link is a credential: never issue one that would only reach a log line.
        if (!smsService.deliversRealSms()) {
            log.warn("🔑 Password reset by SMS not sent for user {}: no SMS transport configured", user.getId());
            return;
        }
        tokenRepository.deleteByUser_IdAndConsumedAtIsNull(user.getId());
        String rawToken = generateRawToken();
        tokenRepository.save(PasswordResetToken.builder()
            .user(user)
            .tokenHash(sha256Hex(rawToken))
            .expiration(LocalDateTime.now(clock).plusHours(2))
            .ipAddress(requestIp)
            .build());
        String resetLink = com.example.hms.utility.ActivationLinks.passwordReset(frontendBaseUrl, rawToken);
        String body = messageSource.getMessage("sms.passwordReset.link", new Object[]{resetLink},
            locale == null ? Locale.FRENCH : locale);
        final UUID requesterId = user.getId();
        final String to = user.getPhoneNumber();
        TransactionCallbacks.afterCommit(() -> {
            // QA D222: a provider failure must not reach the caller — a 400 for a known
            // phone against a 204 for an unknown one enumerates accounts. Log it only,
            // with the user id and the failure type (never the number or the link).
            try {
                smsService.send(to, body);
            } catch (RuntimeException ex) {
                // D2000 class: a refused send is said as such, and nothing claims the link went out.
                log.warn("🔑 Password reset SMS NOT sent for user {}: the provider refused it ({}); no link was delivered",
                    requesterId, ex.getClass().getSimpleName());
                return;
            }
            // D2000 class: "issued by SMS" only once the provider accepted the text. It used
            // to be logged when the send was merely scheduled, so a refused send (Orange 401
            // on the token, prod 2026-11-15) read "failed" and then "issued by SMS".
            log.info("🔑 Password reset link issued by SMS for user {}", requesterId);
            audit(AuditEventType.PASSWORD_RESET_REQUEST, "Password reset link issued by SMS", requesterId);
        });
    }

    private void handleResetRequest(String email, String requestIp) {
        User user = userRepository.findByEmail(email)
            .orElseThrow(() -> new ResourceNotFoundException("user.notFoundByEmail", email));
        handleResetRequest(user, requestIp);
    }

    /**
     * Its own transaction: callers run it after their commit, where a joined
     * (REQUIRED) transaction would be the finished one and the token would
     * never be committed.
     */
    @Override
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public void sendSetPasswordLink(UUID userId, Locale locale) {
        User user = userRepository.findById(userId).orElse(null);
        if (user == null || user.isDeleted()) {
            return;
        }
        if (user.getEmail() != null && !user.getEmail().isBlank()) {
            handleResetRequest(user, null);
        } else if (user.getPhoneNumber() != null && !user.getPhoneNumber().isBlank()) {
            issueBySms(user, locale, null);
        } else {
            log.warn("🔑 Set-password link not sent for user {}: no e-mail address or phone number", userId);
        }
    }

    /** The link by e-mail, to the account's own address. */
    private void handleResetRequest(User user, String requestIp) {
        // Enforce "one active token per user"
        tokenRepository.deleteByUser_IdAndConsumedAtIsNull(user.getId());

        // Generate raw token (digits and letters only, LinkTokens) and store only its SHA-256 hash
        String rawToken = generateRawToken();
        String tokenHash = sha256Hex(rawToken);

        PasswordResetToken resetToken = PasswordResetToken.builder()
            .user(user)
            .tokenHash(tokenHash)
            .expiration(LocalDateTime.now(clock).plusHours(2)) // 2h TTL
            .ipAddress(requestIp)
            .build();

        tokenRepository.save(resetToken);

        String resetLink = com.example.hms.utility.ActivationLinks.passwordReset(frontendBaseUrl, rawToken);
        try {
            emailService.sendPasswordResetEmail(user.getEmail(), resetLink);
        } catch (RuntimeException ex) {
            // QA D222 sibling: a mail failure must look like any other request.
            log.warn("🔑 Password reset email for user {} failed: {}", user.getId(), ex.getClass().getSimpleName());
        }

        if (log.isDebugEnabled() && shouldLogRawToken(environment.getActiveProfiles())) {
            log.debug("🔑 [DEV ONLY] Raw password reset token for user {}: {}", user.getId(), rawToken);
            log.debug("🔗 [DEV ONLY] Reset link: {}", resetLink);
        }

        // Ids only: never the address, the link or the token.
        final UUID requesterId = user.getId();
        TransactionCallbacks.afterCommit(() -> audit(AuditEventType.PASSWORD_RESET_REQUEST,
            "Password reset link issued", requesterId));

        log.info("🔑 Password reset link issued for user {}", user.getId());
    }

    /* ===================== CONSUME ===================== */

    @Override
    @Transactional
    public void confirmReset(String token, String newPassword) {
        String tokenHash = resolveTokenHash(token);

        // QA D2051: an unknown, expired or spent link is refused (400), never
        // answered as a success the password did not get. The SAME message for
        // all three: a 256-bit token names no account, and the answer says
        // nothing about which case it was.
        PasswordResetToken resetToken = tokenRepository.findByTokenHash(tokenHash)
            .filter(t -> t.isValidAt(LocalDateTime.now(clock)))
            .orElseThrow(() -> new BusinessException(TOKEN_INVALID));

        // Only a holder of a live link learns the policy; their link stays unspent.
        User user = resetToken.getUser();
        com.example.hms.security.PasswordPolicy.require("newPassword", newPassword, user);
        // Not the current password, not one of the last five: refused on the field, the link unspent.
        passwordHistoryService.choose("newPassword", user, newPassword);
        userRepository.purgeMobileDevices(user.getId());
        user.setForcePasswordChange(false);
        com.example.hms.utility.TemporaryPasswords.retire(user);
        user.setPasswordChangedAt(LocalDateTime.now());
        user.setPasswordRotationWarningAt(null);
        user.setPasswordRotationForcedAt(null);
        userRepository.save(user);

        // Mark token consumed (preserve audit trail)
        resetToken.setConsumedAt(LocalDateTime.now(clock));
        tokenRepository.save(resetToken);

        notifyPasswordChanged(user);

        // The holder has just proved they control the account's address: the
        // failed attempts and the lock collected before the reset must not
        // refuse the new password (D18). After commit, so a rollback leaves the
        // lock in place for a password that did not change.
        final UUID resetUserId = user.getId();
        TransactionCallbacks.afterCommit(() -> {
            loginAttemptService.resetAttempts(resetUserId);
            audit(AuditEventType.PASSWORD_RESET_COMPLETE, "Password reset completed", resetUserId);
        });

        log.info("✅ Password successfully reset for user {}", user.getId());
    }

    /**
     * Tell the holder their password changed. QA D787: a phone-only account
     * reset its password by SMS and then the confirmation e-mail to its NULL
     * address threw inside the transaction, so the new password was rolled
     * back and the holder stayed locked out. By e-mail when the account has an
     * address, else by SMS when a real transport is configured; a failed notice
     * never undoes the reset.
     */
    private void notifyPasswordChanged(User user) {
        String email = user.getEmail();
        if (email != null && !email.isBlank()) {
            try {
                emailService.sendPasswordResetConfirmationEmail(email, UserDisplayUtil.resolveDisplayName(user));
            } catch (RuntimeException ex) {
                log.warn("🔑 Password-changed e-mail for user {} failed: {}", user.getId(), ex.getClass().getSimpleName());
            }
            return;
        }
        String phone = user.getPhoneNumber();
        if (phone == null || phone.isBlank() || !smsService.deliversRealSms()) {
            return;
        }
        String body = messageSource.getMessage("sms.passwordReset.changed", null, Locale.FRENCH);
        final UUID userId = user.getId();
        TransactionCallbacks.afterCommit(() -> {
            try {
                smsService.send(phone, body);
            } catch (RuntimeException ex) {
                log.warn("🔑 Password-changed SMS for user {} failed: {}", userId, ex.getClass().getSimpleName());
            }
        });
    }

    /* ===================== HELPERS / OPS ===================== */

    @Override
    @Transactional(readOnly = true)
    public boolean verifyToken(String token) {
        String tokenHash = resolveTokenHash(token);
        return tokenRepository.findByTokenHash(tokenHash)
            .map(t -> t.isValidAt(LocalDateTime.now(clock)))
            .orElse(false);
    }

    @Override
    @Transactional
    public int cleanupExpiredTokens() {
        long deleted = tokenRepository.deleteByExpirationBefore(LocalDateTime.now(clock));
        return Math.toIntExact(deleted);
    }

    @Override
    @Transactional
    public void invalidateAllForUser(UUID userId) {
        tokenRepository.deleteByUser_IdAndConsumedAtIsNull(userId);
        log.info("🧹 Invalidated all active password reset tokens for user {}", userId);
    }

    /* -------------------- local helpers -------------------- */

    private void audit(AuditEventType type, String description, UUID userId) {
        auditEventLogService.logEvent(AuditEventRequestDTO.builder()
            .eventType(type)
            .eventDescription(description)
            .userId(userId)
            .resourceId(userId.toString())
            .entityType("USER")
            .status(AuditStatus.SUCCESS)
            .build());
    }

    static String generateRawToken() {
        byte[] bytes = new byte[TOKEN_BYTES];
        try {
            SecureRandom.getInstanceStrong().nextBytes(bytes);
        } catch (java.security.NoSuchAlgorithmException | RuntimeException e) {
            FALLBACK_RANDOM.nextBytes(bytes);
        }
        // D-SMS-5: digits and letters only, so the link survives an SMS as it does an e-mail.
        return com.example.hms.utility.LinkTokens.encode(bytes);
    }

    private static String sha256Hex(String raw) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] dig = md.digest(raw.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(dig.length * 2);
            for (byte b : dig) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException | RuntimeException e) {
            throw new IllegalStateException("Unable to hash token", e);
        }
    }

    /**
     * The stored form of a presented token: always its SHA-256. Only the raw
     * token from the link is accepted; a value shaped like a stored hash is
     * hashed like any other input, so it matches nothing.
     */
    private static String resolveTokenHash(String presentedToken) {
        Objects.requireNonNull(presentedToken, "Token must not be null");
        return sha256Hex(presentedToken);
    }

    /**
     * Developer machines only (local, local-h2). A shared dev environment ships its logs to the
     * same third-party stores as prod, so a reset token must not reach them there either.
     */
    static boolean shouldLogRawToken(String[] activeProfiles) {
        return DeploymentProfiles.onlyDeveloper(activeProfiles);
    }

}

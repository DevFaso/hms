package com.example.hms.service;

import com.example.hms.model.User;
import com.example.hms.repository.MfaBackupCodeRepository;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Service;
import org.springframework.web.util.HtmlUtils;

/** Security notice after a backup code has actually been spent at sign-in. */
@Slf4j
@Service
@RequiredArgsConstructor
public class MfaBackupNotice {
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'")
        .withZone(ZoneOffset.UTC);
    private final MfaBackupCodeRepository codes;
    private final NotificationService notifications;
    private final EmailService email;
    private final MessageSource messages;

    public void notifyUsed(User user) {
        try {
            int remaining = codes.findByUserIdAndUsedFalseAndPendingFalse(user.getId()).size();
            Object[] args = {WHEN.format(Instant.now()), remaining};
            try {
                notifications.createNotification("mfa.backup.notice.body", args, user.getUsername(), "SECURITY");
            } catch (RuntimeException ex) {
                log.warn("Could not record backup-code notice for account {}: {}", user.getId(), ex.getClass().getSimpleName());
            }
            if (user.getEmail() != null && !user.getEmail().isBlank()) {
                try {
                    // Account holders have no saved language; email uses the product's default.
                    Locale locale = EmailService.DEFAULT_RECIPIENT_LOCALE;
                    String subject = messages.getMessage("mfa.backup.notice.subject", null, locale);
                    String body = messages.getMessage("mfa.backup.notice.body", args, locale);
                    email.sendHtml(List.of(user.getEmail()), List.of(), List.of(), subject,
                        "<p>" + HtmlUtils.htmlEscape(body) + "</p>");
                } catch (RuntimeException ex) {
                    log.warn("Could not queue backup-code email for account {}: {}", user.getId(), ex.getClass().getSimpleName());
                }
            }
        } catch (RuntimeException ex) {
            // A notification failure must never turn a successful sign-in into an error.
            log.warn("Could not prepare backup-code notice for account {}: {}", user.getId(), ex.getClass().getSimpleName());
        }
    }
}

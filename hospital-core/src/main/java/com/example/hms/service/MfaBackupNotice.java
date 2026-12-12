package com.example.hms.service;

import com.example.hms.model.User;
import com.example.hms.repository.MfaBackupCodeRepository;
import com.example.hms.service.i18n.NotificationLocalizer;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/** Security notice after a backup code has actually been spent at sign-in. */
@Slf4j
@Service
@RequiredArgsConstructor
public class MfaBackupNotice {
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm 'UTC'")
        .withZone(ZoneOffset.UTC);
    private final MfaBackupCodeRepository codes;
    private final NotificationService notifications;
    private final EmailService email;

    public void notifyUsed(User user) {
        try {
            int remaining = codes.findByUserIdAndUsedFalseAndPendingFalse(user.getId()).size();
            Instant usedAt = Instant.now();
            String key = remaining <= 2 ? "mfa.backup.notice.app.low" : "mfa.backup.notice.app";
            Object[] args = {NotificationLocalizer.date(usedAt.atZone(ZoneOffset.UTC).toLocalDate()),
                CLOCK.format(usedAt), remaining};
            try {
                notifications.createNotification(key, args, user.getUsername(), "MFA_BACKUP_USED");
            } catch (RuntimeException ex) {
                log.warn("Could not record backup-code notice for account {}: {}", user.getId(), ex.getClass().getSimpleName());
            }
            if (user.getEmail() != null && !user.getEmail().isBlank()) {
                try {
                    // Account holders have no saved language; email uses the product's default.
                    email.sendMfaBackupUsedNoticeEmail(user.getEmail(), usedAt, remaining,
                        EmailService.DEFAULT_RECIPIENT_LOCALE);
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

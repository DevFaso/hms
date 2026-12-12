package com.example.hms.service;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.example.hms.model.MfaBackupCode;
import com.example.hms.model.User;
import com.example.hms.repository.MfaBackupCodeRepository;
import java.util.List;
import java.util.Locale;
import java.util.ResourceBundle;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.MessageSource;

class MfaBackupNoticeTest {
    @Test
    void noticeIsTranslatedWithTimeAndCountInEveryLaunchLanguage() {
        for (Locale locale : List.of(Locale.FRENCH, Locale.ENGLISH, Locale.forLanguageTag("es"))) {
            var bundle = ResourceBundle.getBundle("i18n.messages-auth", locale);
            var rendered = java.text.MessageFormat.format(bundle.getString("mfa.backup.notice.body"), "2030-01-02 12:00 UTC", 3);
            org.assertj.core.api.Assertions.assertThat(rendered).contains("2030-01-02 12:00 UTC", "3");
            org.assertj.core.api.Assertions.assertThat(bundle.getString("mfa.backup.notice.subject")).isNotBlank();
        }
    }

    @Test
    void notifiesOnlyTheAccountWithTimeAndRemainingCountWithoutTheCode() {
        var codes = mock(MfaBackupCodeRepository.class);
        var notifications = mock(NotificationService.class);
        var email = mock(EmailService.class);
        var messages = mock(MessageSource.class);
        var user = mock(User.class);
        var id = UUID.randomUUID();
        when(user.getId()).thenReturn(id);
        when(user.getUsername()).thenReturn("fictional-user");
        when(user.getEmail()).thenReturn("fictional@example.test");
        when(codes.findByUserIdAndUsedFalseAndPendingFalse(id)).thenReturn(List.of(mock(MfaBackupCode.class)));
        when(messages.getMessage(eq("mfa.backup.notice.subject"), isNull(), any())).thenReturn("Backup code used");
        when(messages.getMessage(eq("mfa.backup.notice.body"), any(Object[].class), any())).thenReturn("One code remains");

        new MfaBackupNotice(codes, notifications, email, messages).notifyUsed(user);

        var args = ArgumentCaptor.forClass(Object[].class);
        verify(notifications).createNotification(eq("mfa.backup.notice.body"), args.capture(), eq("fictional-user"), eq("SECURITY"));
        org.assertj.core.api.Assertions.assertThat(args.getValue()).hasSize(2);
        org.assertj.core.api.Assertions.assertThat(args.getValue()[0].toString()).endsWith("UTC");
        org.assertj.core.api.Assertions.assertThat(args.getValue()[1]).isEqualTo(1);
        verify(email).sendHtml(eq(List.of("fictional@example.test")), eq(List.of()), eq(List.of()),
            eq("Backup code used"), eq("<p>One code remains</p>"));
    }

    @Test
    void anInAppFailureDoesNotPreventTheEmailOrSignIn() {
        var codes = mock(MfaBackupCodeRepository.class);
        var notifications = mock(NotificationService.class);
        var email = mock(EmailService.class);
        var messages = mock(MessageSource.class);
        var user = mock(User.class);
        when(user.getId()).thenReturn(UUID.randomUUID());
        when(user.getUsername()).thenReturn("fictional-user");
        when(user.getEmail()).thenReturn("fictional@example.test");
        when(codes.findByUserIdAndUsedFalseAndPendingFalse(any())).thenReturn(List.of());
        when(notifications.createNotification(anyString(), any(), anyString(), anyString()))
            .thenThrow(new IllegalStateException());
        when(messages.getMessage(anyString(), any(), any())).thenReturn("Notice");

        new MfaBackupNotice(codes, notifications, email, messages).notifyUsed(user);

        verify(email).sendHtml(anyList(), anyList(), anyList(), eq("Notice"), eq("<p>Notice</p>"));
    }
}

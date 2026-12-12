package com.example.hms.service;

import com.example.hms.model.PasswordHistory;
import com.example.hms.repository.PasswordHistoryRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PasswordHistoryServiceTest {

    @Mock
    private PasswordHistoryRepository repository;

    @Mock
    private PasswordEncoder passwordEncoder;

    @Mock
    private AuditEventLogService auditEventLogService;

    private PasswordHistoryService service;

    private final UUID userId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        service = new PasswordHistoryService(repository, passwordEncoder, auditEventLogService);
    }

    private com.example.hms.model.User holder(String currentHash) {
        com.example.hms.model.User user = new com.example.hms.model.User();
        user.setId(userId);
        user.setPasswordHash(currentHash);
        return user;
    }

    @Test
    void choose_refusesTheCurrentPasswordOnTheField_auditsAndWritesNothing() {
        com.example.hms.model.User user = holder("current-hash");
        when(passwordEncoder.matches("Same#Pass2026", "current-hash")).thenReturn(true);

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.choose("newPassword", user, "Same#Pass2026"))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .extracting("field", "messageKey").containsExactly("newPassword", "auth.password.reused");

        assertThat(user.getPasswordHash()).isEqualTo("current-hash");
        verify(repository, never()).save(any());
        ArgumentCaptor<com.example.hms.payload.dto.AuditEventRequestDTO> audit =
            ArgumentCaptor.forClass(com.example.hms.payload.dto.AuditEventRequestDTO.class);
        verify(auditEventLogService).logEvent(audit.capture());
        assertThat(audit.getValue().getEventType())
            .isEqualTo(com.example.hms.enums.AuditEventType.PASSWORD_HISTORY_VIOLATION);
        assertThat(audit.getValue().getUserId()).isEqualTo(userId);
        assertThat(String.valueOf(audit.getValue())).doesNotContain("Same#Pass2026");
    }

    @Test
    void choose_refusesOneOfTheLastFive() {
        com.example.hms.model.User user = holder("current-hash");
        when(repository.findByUserIdOrderByCreatedAtDesc(userId)).thenReturn(List.of(
            PasswordHistory.builder().userId(userId).passwordHash("older-hash").build()));
        when(passwordEncoder.matches("Older#Pass2025", "current-hash")).thenReturn(false);
        when(passwordEncoder.matches("Older#Pass2025", "older-hash")).thenReturn(true);

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.choose("newPassword", user, "Older#Pass2025"))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class);

        assertThat(user.getPasswordHash()).isEqualTo("current-hash");
        verify(repository, never()).save(any());
    }

    @Test
    void choose_setsTheHashAndRemembersItAndThePasswordItReplaces() {
        com.example.hms.model.User user = holder("current-hash");
        when(repository.findByUserIdOrderByCreatedAtDesc(userId)).thenReturn(List.of());
        when(passwordEncoder.encode("Fresh#Pass2026")).thenReturn("fresh-hash");

        service.choose("newPassword", user, "Fresh#Pass2026");

        assertThat(user.getPasswordHash()).isEqualTo("fresh-hash");
        ArgumentCaptor<PasswordHistory> rows = ArgumentCaptor.forClass(PasswordHistory.class);
        verify(repository, times(2)).save(rows.capture());
        // The outgoing password first (it was the holder's own and not yet remembered), then the new one.
        assertThat(rows.getAllValues()).extracting(PasswordHistory::getPasswordHash)
            .containsExactly("current-hash", "fresh-hash");
        verifyNoInteractions(auditEventLogService);
    }

    @Test
    void choose_neverRemembersATemporaryPassword() {
        com.example.hms.model.User user = holder("temporary-hash");
        user.setForcePasswordChange(true);
        when(repository.findByUserIdOrderByCreatedAtDesc(userId)).thenReturn(List.of());
        when(passwordEncoder.encode("Fresh#Pass2026")).thenReturn("fresh-hash");

        service.choose("newPassword", user, "Fresh#Pass2026");

        ArgumentCaptor<PasswordHistory> rows = ArgumentCaptor.forClass(PasswordHistory.class);
        verify(repository).save(rows.capture());
        assertThat(rows.getValue().getPasswordHash()).isEqualTo("fresh-hash");
    }

    @Test
    void aNewAccountsFirstPasswordIsHashedAndRemembered() {
        com.example.hms.model.User fresh = new com.example.hms.model.User();
        when(passwordEncoder.encode("First#Pass2026")).thenReturn("first-hash");
        when(repository.findByUserIdOrderByCreatedAtDesc(userId)).thenReturn(List.of());

        service.startWith(fresh, "First#Pass2026");
        service.rememberFirst(userId, fresh.getPasswordHash());

        assertThat(fresh.getPasswordHash()).isEqualTo("first-hash");
        ArgumentCaptor<PasswordHistory> row = ArgumentCaptor.forClass(PasswordHistory.class);
        verify(repository).save(row.capture());
        assertThat(row.getValue().getPasswordHash()).isEqualTo("first-hash");
    }

    @Test
    void shouldDetectReusedPassword() {
        PasswordHistory entry = PasswordHistory.builder()
                .userId(userId)
                .passwordHash("$2a$10$hashed1")
                .build();
        when(repository.findByUserIdOrderByCreatedAtDesc(userId)).thenReturn(List.of(entry));
        when(passwordEncoder.matches("oldPassword", "$2a$10$hashed1")).thenReturn(true);

        assertThat(service.isPasswordReused(userId, "oldPassword")).isTrue();
    }

    @Test
    void shouldAllowNewPassword() {
        PasswordHistory entry = PasswordHistory.builder()
                .userId(userId)
                .passwordHash("$2a$10$hashed1")
                .build();
        when(repository.findByUserIdOrderByCreatedAtDesc(userId)).thenReturn(List.of(entry));
        when(passwordEncoder.matches("brandNewPassword", "$2a$10$hashed1")).thenReturn(false);

        assertThat(service.isPasswordReused(userId, "brandNewPassword")).isFalse();
    }

    @Test
    void shouldReturnFalseWhenNoHistory() {
        when(repository.findByUserIdOrderByCreatedAtDesc(userId)).thenReturn(List.of());

        assertThat(service.isPasswordReused(userId, "anyPassword")).isFalse();
    }

    @Test
    void shouldRecordPasswordAndSave() {
        when(repository.findByUserIdOrderByCreatedAtDesc(userId)).thenReturn(List.of());

        service.recordPassword(userId, "$2a$10$encoded");

        ArgumentCaptor<PasswordHistory> captor = ArgumentCaptor.forClass(PasswordHistory.class);
        verify(repository).save(captor.capture());
        assertThat(captor.getValue().getUserId()).isEqualTo(userId);
        assertThat(captor.getValue().getPasswordHash()).isEqualTo("$2a$10$encoded");
    }

    @Test
    void shouldPruneOldEntriesBeyondLimit() {
        // Simulate 6 entries after recording (exceeds MAX_HISTORY=5)
        List<PasswordHistory> sixEntries = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            sixEntries.add(PasswordHistory.builder()
                    .userId(userId)
                    .passwordHash("$2a$10$hash" + i)
                    .build());
        }
        when(repository.findByUserIdOrderByCreatedAtDesc(userId)).thenReturn(sixEntries);

        service.recordPassword(userId, "$2a$10$newHash");

        verify(repository).save(any(PasswordHistory.class));
        verify(repository).deleteAll(argThat(list -> ((List<?>) list).size() == 1));
    }

    @Test
    void shouldOnlyCheckLastFiveEntries() {
        // 7 entries but only first 5 should be checked
        List<PasswordHistory> entries = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            entries.add(PasswordHistory.builder()
                    .userId(userId)
                    .passwordHash("$2a$10$hash" + i)
                    .build());
        }
        when(repository.findByUserIdOrderByCreatedAtDesc(userId)).thenReturn(entries);
        when(passwordEncoder.matches(anyString(), anyString())).thenReturn(false);

        service.isPasswordReused(userId, "test");

        // Should only call matches for 5 entries (limit applied)
        verify(passwordEncoder, atMost(5)).matches(anyString(), anyString());
    }
}

package com.example.hms.service.offline;

import com.example.hms.model.OfflineCaptureKey;
import com.example.hms.repository.OfflineCaptureKeyRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.PlatformTransactionManager;

import java.util.Base64;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Offline phase 1: one key per account, the same at every request, never another account's. */
@ExtendWith(MockitoExtension.class)
class OfflineCaptureKeyServiceTest {

    @Mock private OfflineCaptureKeyRepository repository;
    @Mock private PlatformTransactionManager transactionManager;

    private OfflineCaptureKeyService service;

    @BeforeEach
    void setUp() {
        service = new OfflineCaptureKeyService(repository, transactionManager);
    }

    @Test
    void theFirstRequestCreatesA256BitKeyForThatAccount() {
        UUID userId = UUID.randomUUID();
        when(repository.findByUserId(userId)).thenReturn(Optional.empty());
        when(repository.saveAndFlush(any(OfflineCaptureKey.class))).thenAnswer(call -> call.getArgument(0));

        String key = service.keyFor(userId);

        ArgumentCaptor<OfflineCaptureKey> saved = ArgumentCaptor.forClass(OfflineCaptureKey.class);
        verify(repository).saveAndFlush(saved.capture());
        assertThat(saved.getValue().getUserId()).isEqualTo(userId);
        assertThat(saved.getValue().getKeyMaterial()).isEqualTo(key);
        assertThat(Base64.getDecoder().decode(key)).hasSize(32);
    }

    @Test
    void twoAccountsNeverReceiveTheSameKey() {
        when(repository.findByUserId(any())).thenReturn(Optional.empty());
        when(repository.saveAndFlush(any(OfflineCaptureKey.class))).thenAnswer(call -> call.getArgument(0));

        assertThat(service.keyFor(UUID.randomUUID())).isNotEqualTo(service.keyFor(UUID.randomUUID()));
    }

    @Test
    void anAccountThatHasAKeyKeepsIt() {
        UUID userId = UUID.randomUUID();
        when(repository.findByUserId(userId))
            .thenReturn(Optional.of(OfflineCaptureKey.builder().userId(userId).keyMaterial("stored").build()));

        assertThat(service.keyFor(userId)).isEqualTo("stored");
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    void twoSessionsAskingAtOnceEndWithTheSameKey() {
        UUID userId = UUID.randomUUID();
        when(repository.findByUserId(userId))
            .thenReturn(Optional.empty())
            .thenReturn(Optional.of(OfflineCaptureKey.builder().userId(userId).keyMaterial("winner").build()));
        when(repository.saveAndFlush(any(OfflineCaptureKey.class)))
            .thenThrow(new DataIntegrityViolationException("uq_offline_capture_keys_user"));

        assertThat(service.keyFor(userId)).isEqualTo("winner");
    }

    @Test
    void aWriteThatFailedForAnotherReasonIsNotHidden() {
        UUID userId = UUID.randomUUID();
        DataIntegrityViolationException failure = new DataIntegrityViolationException("other");
        when(repository.findByUserId(userId)).thenReturn(Optional.empty());
        when(repository.saveAndFlush(any(OfflineCaptureKey.class))).thenThrow(failure);

        assertThatThrownBy(() -> service.keyFor(userId)).isSameAs(failure);
    }
}

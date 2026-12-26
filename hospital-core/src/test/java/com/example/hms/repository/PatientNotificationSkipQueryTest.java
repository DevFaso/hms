package com.example.hms.repository;

import com.example.hms.enums.NotificationChannel;
import com.example.hms.enums.NotificationDeliveryStatus;
import com.example.hms.enums.PatientNotificationEvent;
import com.example.hms.model.PatientNotificationDelivery;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Review of #1735 (Rex): a skip found before sending is recorded by one conditional statement, only while the sweep's
 * claim still owns the open row. Pinned against a real database: the claim's attempt taken back, the last real
 * attempt's time put back, and a stale claim changing nothing.
 */
@TenantScopedDataJpaTest
class PatientNotificationSkipQueryTest {

    private static final LocalDateTime CLAIMED_AT = LocalDateTime.of(2026, 12, 21, 8, 0);
    private static final LocalDateTime REAL_ATTEMPT = CLAIMED_AT.minusHours(3);
    private static final List<NotificationDeliveryStatus> OPEN =
        List.of(NotificationDeliveryStatus.PENDING, NotificationDeliveryStatus.RETRYING);

    @Autowired private PatientNotificationDeliveryRepository repository;
    @Autowired private EntityManager em;

    private PatientNotificationDelivery claimed(int attempts) {
        PatientNotificationDelivery row = new PatientNotificationDelivery();
        row.setHospitalId(UUID.randomUUID());
        row.setPatientId(UUID.randomUUID());
        row.setSubjectId(UUID.randomUUID());
        row.setEventType(PatientNotificationEvent.LAB_RESULT_AVAILABLE);
        row.setChannel(NotificationChannel.SMS);
        row.setIdempotencyKey("skip-" + UUID.randomUUID());
        row.setStatus(NotificationDeliveryStatus.RETRYING);
        row.setAttempts(attempts);
        row.setLastAttemptAt(CLAIMED_AT);
        row.setNextAttemptAt(CLAIMED_AT.plusMinutes(5));
        return repository.saveAndFlush(row);
    }

    private int skip(PatientNotificationDelivery row, LocalDateTime claimedAt) {
        return repository.markSkipped(row.getId(), claimedAt, OPEN, NotificationDeliveryStatus.SKIPPED,
            "SUBJECT_WITHDRAWN", REAL_ATTEMPT, null, null, CLAIMED_AT.plusSeconds(1));
    }

    @Test
    @DisplayName("the claim's attempt is taken back and the real attempt's time put back")
    void takesTheClaimBack() {
        PatientNotificationDelivery retry = claimed(2);
        PatientNotificationDelivery first = claimed(1);

        assertThat(skip(retry, CLAIMED_AT)).isEqualTo(1);
        assertThat(skip(first, CLAIMED_AT)).isEqualTo(1);
        em.clear();

        PatientNotificationDelivery retried = repository.findById(retry.getId()).orElseThrow();
        assertThat(retried.getStatus()).isEqualTo(NotificationDeliveryStatus.SKIPPED);
        assertThat(retried.getErrorCode()).isEqualTo("SUBJECT_WITHDRAWN");
        assertThat(retried.getAttempts()).isEqualTo(1);
        assertThat(retried.getLastAttemptAt()).isEqualTo(REAL_ATTEMPT);
        PatientNotificationDelivery never = repository.findById(first.getId()).orElseThrow();
        assertThat(never.getAttempts()).isZero();
        assertThat(never.getLastAttemptAt()).isNull();
    }

    @Test
    @DisplayName("a sweep whose claim was taken over changes nothing")
    void aStaleClaimChangesNothing() {
        PatientNotificationDelivery row = claimed(3);

        assertThat(skip(row, CLAIMED_AT.minusMinutes(10))).isZero();
        em.clear();

        PatientNotificationDelivery unchanged = repository.findById(row.getId()).orElseThrow();
        assertThat(unchanged.getStatus()).isEqualTo(NotificationDeliveryStatus.RETRYING);
        assertThat(unchanged.getAttempts()).isEqualTo(3);
        assertThat(unchanged.getLastAttemptAt()).isEqualTo(CLAIMED_AT);
    }
}

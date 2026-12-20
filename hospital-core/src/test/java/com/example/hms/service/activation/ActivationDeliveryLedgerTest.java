package com.example.hms.service.activation;

import com.example.hms.model.ActivationDeliveryState;
import com.example.hms.payload.dto.ActivationDeliveryStateDTO;
import com.example.hms.repository.ActivationDeliveryStateRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** R112-K3-02: what the ledger keeps of one activation attempt, and what it calls a problem. */
class ActivationDeliveryLedgerTest {

    private final ActivationDeliveryStateRepository repository = mock(ActivationDeliveryStateRepository.class);
    private final ActivationDeliveryLedger ledger = new ActivationDeliveryLedger(repository);

    @ParameterizedTest(name = "{0} / {1} -> {2} {3}")
    @CsvSource(nullValues = "null", value = {
        "SENT, null, SENT, null",
        "QUEUED, null, QUEUED, null",
        "MOCKED, null, SKIPPED, MOCK_CHANNEL",
        "RECIPIENT_NOT_ALLOWED, null, SKIPPED, RECIPIENT_NOT_ALLOWED",
        "NO_CONTACT, null, SKIPPED, NO_CONTACT",
        "NOT_CONFIGURED, null, FAILED, TRANSPORT_NOT_CONFIGURED",
        "NOT_CONFIGURED, sms.provider.unreachable, FAILED, PROVIDER_UNREACHABLE",
        "UNKNOWN, sms.provider.unknownOutcome, UNKNOWN, PROVIDER_NO_ANSWER",
        "FAILED, sms.provider.unreachable, FAILED, PROVIDER_UNREACHABLE",
        "FAILED, sms.provider.rejected, FAILED, PROVIDER_REJECTED",
        "FAILED, sms.provider.authFailed, FAILED, PROVIDER_AUTH_FAILED",
        "FAILED, sms.recipient.notSupported, FAILED, NUMBER_NOT_SUPPORTED",
        "FAILED, CODE_MISSING, FAILED, CODE_MISSING",
        "FAILED, phoneVerification.providerRefused, FAILED, SEND_FAILED",
        "FAILED, null, FAILED, SEND_FAILED",
    })
    void mapsEachReportToAFixedOutcomeAndReason(String reported, String key, String outcome, String reason) {
        ActivationDeliveryLedger.Outcome mapped = ActivationDeliveryLedger.map(reported, key);
        assertThat(mapped.outcome()).isEqualTo(outcome);
        assertThat(mapped.reasonCode()).isEqualTo(reason);
    }

    @Test
    void aProblemIsAFailureAnUnconfirmedSendOrASkipOtherThanNoContact() {
        assertThat(ActivationDeliveryLedger.needsAttention("FAILED", "PROVIDER_UNREACHABLE")).isTrue();
        assertThat(ActivationDeliveryLedger.needsAttention("UNKNOWN", "PROVIDER_NO_ANSWER")).isTrue();
        assertThat(ActivationDeliveryLedger.needsAttention("SKIPPED", "RECIPIENT_NOT_ALLOWED")).isTrue();
        assertThat(ActivationDeliveryLedger.needsAttention("SKIPPED", "NO_CONTACT")).isFalse();
        assertThat(ActivationDeliveryLedger.needsAttention("SENT", null)).isFalse();
        assertThat(ActivationDeliveryLedger.needsAttention("QUEUED", null)).isFalse();
    }

    @Test
    void theFirstAttemptCreatesTheChannelsRowWithTheMaskedTarget() {
        UUID assignment = UUID.randomUUID();
        UUID hospital = UUID.randomUUID();
        UUID user = UUID.randomUUID();
        when(repository.findByAssignmentIdAndChannel(assignment, "SMS")).thenReturn(Optional.empty());

        ledger.record(assignment, hospital, user, "SMS", "RECIPIENT_NOT_ALLOWED", null, "+226*****56");

        ArgumentCaptor<ActivationDeliveryState> saved = ArgumentCaptor.forClass(ActivationDeliveryState.class);
        verify(repository).save(saved.capture());
        ActivationDeliveryState row = saved.getValue();
        assertThat(row.getAssignmentId()).isEqualTo(assignment);
        assertThat(row.getHospitalId()).isEqualTo(hospital);
        assertThat(row.getUserId()).isEqualTo(user);
        assertThat(row.getOutcome()).isEqualTo("SKIPPED");
        assertThat(row.getReasonCode()).isEqualTo("RECIPIENT_NOT_ALLOWED");
        assertThat(row.getTargetMasked()).isEqualTo("+226*****56");
        assertThat(row.getAttemptCount()).isEqualTo(1);
        assertThat(row.getAttemptedAt()).isNotNull();
    }

    @Test
    void aLaterAttemptOverwritesTheRowCountsItAndClearsAnEarlierResolution() {
        UUID assignment = UUID.randomUUID();
        ActivationDeliveryState existing = ActivationDeliveryState.builder()
            .assignmentId(assignment).channel("SMS").outcome("FAILED").reasonCode("PROVIDER_UNREACHABLE")
            .attemptCount(2).attemptedAt(LocalDateTime.now().minusHours(1))
            .resolvedAt(LocalDateTime.now().minusMinutes(30)).resolution("CODE_SHOWN").build();
        when(repository.findByAssignmentIdAndChannel(assignment, "SMS")).thenReturn(Optional.of(existing));

        ledger.record(assignment, null, null, "SMS", "SENT", null, "+226*****56");

        verify(repository).save(existing);
        assertThat(existing.getOutcome()).isEqualTo("SENT");
        assertThat(existing.getReasonCode()).isNull();
        assertThat(existing.getAttemptCount()).isEqualTo(3);
        assertThat(existing.getResolvedAt()).isNull();
        assertThat(existing.getResolution()).isNull();
    }

    @Test
    void theReadMarksOnlyUnresolvedProblemsAndPutsSmsFirst() {
        UUID assignment = UUID.randomUUID();
        ActivationDeliveryState email = ActivationDeliveryState.builder().assignmentId(assignment).channel("EMAIL")
            .outcome("QUEUED").attemptCount(1).attemptedAt(LocalDateTime.now()).build();
        ActivationDeliveryState sms = ActivationDeliveryState.builder().assignmentId(assignment).channel("SMS")
            .outcome("FAILED").reasonCode("PROVIDER_UNREACHABLE").targetMasked("+226*****56")
            .attemptCount(1).attemptedAt(LocalDateTime.now()).build();
        when(repository.findByAssignmentIdIn(any())).thenReturn(List.of(email, sms));

        Map<UUID, List<ActivationDeliveryStateDTO>> read = ledger.latestFor(Set.of(assignment));

        assertThat(read.get(assignment)).extracting(ActivationDeliveryStateDTO::getChannel)
            .containsExactly("SMS", "EMAIL");
        assertThat(read.get(assignment)).extracting(ActivationDeliveryStateDTO::isNeedsAttention)
            .containsExactly(true, false);

        sms.setResolvedAt(LocalDateTime.now());
        sms.setResolution("CODE_SHOWN");
        assertThat(ledger.latestFor(Set.of(assignment)).get(assignment))
            .extracting(ActivationDeliveryStateDTO::isNeedsAttention).containsExactly(false, false);
    }

    @Test
    void anEmptyReadAsksTheDatabaseNothing() {
        assertThat(ledger.latestFor(Set.of())).isEmpty();
        assertThat(ledger.latestFor(null)).isEmpty();
        org.mockito.Mockito.verifyNoInteractions(repository);
    }

    @Test
    void theRecordHasItsOwnTransactionSoARolledBackResendKeepsIt() throws NoSuchMethodException {
        Transactional tx = ActivationDeliveryLedger.class.getMethod("record", UUID.class, UUID.class, UUID.class,
            String.class, String.class, String.class, String.class).getAnnotation(Transactional.class);
        assertThat(tx).isNotNull();
        assertThat(tx.propagation()).isEqualTo(Propagation.REQUIRES_NEW);
    }
}

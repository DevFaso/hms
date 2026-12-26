package com.example.hms.service.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.NotificationChannel;
import com.example.hms.model.Patient;
import com.example.hms.model.User;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.repository.PatientRepository;
import com.example.hms.payload.dto.AuditEventLogResponseDTO;
import com.example.hms.service.RequiredAuditEventLogPort;
import org.junit.jupiter.api.BeforeEach;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class OwnContactRecipientProofTest {
    private static final String PROVEN = "+22670000045";
    private static final String PROVEN_EMAIL = "holder@example.invalid";
    private final PatientRepository patients = mock(PatientRepository.class);
    private final RequiredAuditEventLogPort audit = mock(RequiredAuditEventLogPort.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-26T09:00:00Z"), ZoneOffset.UTC);
    private final OwnContactRecipientProof proof = new OwnContactRecipientProof(patients, audit, clock);
    private final PatientRecipientVerification gate = new PatientRecipientVerification();
    private final UUID accountId = UUID.randomUUID();

    @BeforeEach void theAuditStoreAccepts() {
        when(audit.logRequiredEvent(any())).thenAnswer(call ->
            AuditEventLogResponseDTO.builder().id(UUID.randomUUID()).build());
    }

    private Patient recordOf(UUID owner, String phone, String email) {
        Patient patient = new Patient();
        patient.setId(UUID.randomUUID());
        User user = new User();
        user.setId(owner);
        patient.setUser(user);
        patient.setPhoneNumberPrimary(phone);
        patient.setEmail(email);
        when(patients.lockByIdUnscoped(patient.getId())).thenReturn(Optional.of(patient));
        return patient;
    }

    private void accountHas(Patient... records) {
        when(patients.findIdsByUserId(accountId)).thenReturn(Arrays.stream(records).map(Patient::getId).toList());
    }

    private List<AuditEventRequestDTO> auditRows(int expected) {
        ArgumentCaptor<AuditEventRequestDTO> rows = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(audit, times(expected)).logRequiredEvent(rows.capture());
        return rows.getAllValues();
    }

    @Test void theHoldersOwnRecordCarryingTheProvedNumberMayNowBeTexted() {
        Patient own = recordOf(accountId, "+226 70 00 00 45", null);
        accountHas(own);
        assertThat(gate.allows(own, NotificationChannel.SMS, own.getPhoneNumberPrimary())).isFalse();

        assertThat(proof.phoneProven(accountId, PROVEN)).containsExactly(own.getId());

        assertThat(own.getVerifiedSmsRecipient()).isEqualTo("+226 70 00 00 45");
        assertThat(own.getPhoneVerifiedAt()).isEqualTo(LocalDateTime.of(2026, 12, 26, 9, 0));
        assertThat(gate.allows(own, NotificationChannel.SMS, own.getPhoneNumberPrimary())).isTrue();
        assertThat(own.getVerifiedEmailRecipient()).isNull();
        verify(patients).save(own);
        AuditEventRequestDTO row = auditRows(1).get(0);
        assertThat(row.getEventType()).isEqualTo(AuditEventType.PATIENT_UPDATE);
        assertThat(row.getUserId()).isEqualTo(accountId);
        assertThat(row.getPatientId()).isEqualTo(own.getId());
        assertThat(row.getEntityType()).isEqualTo("PATIENT");
        assertThat(row.getResourceId()).isEqualTo(own.getId().toString());
        assertThat(com.example.hms.testsupport.RandomIds.withoutRandomIds(row.toString()))
            .doesNotContain("70000045", "70 00 00 45");
    }

    @Test void aRecordCarryingAnotherNumberIsLeftUnverified() {
        Patient own = recordOf(accountId, "+22670000099", null);
        accountHas(own);

        assertThat(proof.phoneProven(accountId, PROVEN)).isEmpty();

        assertThat(own.getVerifiedSmsRecipient()).isNull();
        assertThat(own.getPhoneVerifiedAt()).isNull();
        assertThat(gate.allows(own, NotificationChannel.SMS, own.getPhoneNumberPrimary())).isFalse();
        verify(patients, never()).save(any());
        verifyNoInteractions(audit);
    }

    @Test void anotherPersonsRecordSharingTheNumberIsNeverTouched() {
        Patient own = recordOf(accountId, PROVEN, null);
        Patient child = recordOf(UUID.randomUUID(), PROVEN, null);
        // Only the account's own ids are read; even an id of another account's record handed back
        // by mistake is refused once read under the lock.
        accountHas(own, child);

        assertThat(proof.phoneProven(accountId, PROVEN)).containsExactly(own.getId());

        assertThat(child.getVerifiedSmsRecipient()).isNull();
        assertThat(child.getPhoneVerifiedAt()).isNull();
        assertThat(gate.allows(child, NotificationChannel.SMS, PROVEN)).isFalse();
        verify(patients, never()).save(child);
        assertThat(auditRows(1).get(0).getPatientId()).isEqualTo(own.getId());
    }

    @Test void anAccountWithNoPatientRecordChangesNothing() {
        when(patients.findIdsByUserId(accountId)).thenReturn(List.of());

        assertThat(proof.phoneProven(accountId, PROVEN)).isEmpty();
        assertThat(proof.emailProven(accountId, PROVEN_EMAIL)).isEmpty();

        verify(patients, never()).lockByIdUnscoped(any());
        verify(patients, never()).save(any());
        verifyNoInteractions(audit);
    }

    @Test void nationalDigitsAreNotGivenACallingCode() {
        Patient own = recordOf(accountId, "70000045", null);
        accountHas(own);

        assertThat(proof.phoneProven(accountId, PROVEN)).isEmpty();
        assertThat(proof.phoneProven(accountId, "70000045")).isEmpty();

        assertThat(own.getVerifiedSmsRecipient()).isNull();
        verify(patients, never()).save(any());
    }

    @Test void everyRecordOfTheAccountCarryingTheNumberIsProved() {
        Patient first = recordOf(accountId, PROVEN, null);
        Patient second = recordOf(accountId, "0022670000045", null);
        Patient other = recordOf(accountId, "+22376000000", null);
        accountHas(first, second, other);

        assertThat(proof.phoneProven(accountId, PROVEN)).containsExactly(first.getId(), second.getId());

        assertThat(other.getVerifiedSmsRecipient()).isNull();
        auditRows(2);
    }

    @Test void changingTheRecordsNumberAfterwardsDropsTheProof() {
        Patient own = recordOf(accountId, PROVEN, PROVEN_EMAIL);
        accountHas(own);
        proof.phoneProven(accountId, PROVEN);
        proof.emailProven(accountId, PROVEN_EMAIL);
        assertThat(gate.allows(own, NotificationChannel.SMS, PROVEN)).isTrue();
        assertThat(gate.allows(own, NotificationChannel.EMAIL, PROVEN_EMAIL)).isTrue();

        own.setPhoneNumberPrimary("+22670000099");
        own.setEmail("someone.else@example.invalid");

        assertThat(own.getVerifiedSmsRecipient()).isNull();
        assertThat(own.getPhoneVerifiedAt()).isNull();
        assertThat(own.getVerifiedEmailRecipient()).isNull();
        assertThat(gate.allows(own, NotificationChannel.SMS, "+22670000099")).isFalse();
        assertThat(gate.allows(own, NotificationChannel.EMAIL, "someone.else@example.invalid")).isFalse();
    }

    @Test void theHoldersOwnRecordCarryingTheProvedAddressMayNowBeMailed() {
        Patient own = recordOf(accountId, PROVEN, " Holder@Example.invalid ");
        accountHas(own);

        assertThat(proof.emailProven(accountId, PROVEN_EMAIL)).containsExactly(own.getId());

        assertThat(own.getVerifiedEmailRecipient()).isEqualTo(own.getEmail());
        assertThat(gate.allows(own, NotificationChannel.EMAIL, own.getEmail())).isTrue();
        // The phone was not proved by an e-mail code.
        assertThat(own.getVerifiedSmsRecipient()).isNull();
        assertThat(own.getPhoneVerifiedAt()).isNull();
        AuditEventRequestDTO row = auditRows(1).get(0);
        assertThat(row.getPatientId()).isEqualTo(own.getId());
        assertThat(row.toString()).doesNotContainIgnoringCase("holder@");
    }

    @Test void aDifferentAddressAnotherPersonsRecordAndAMissingAddressStayUnverified() {
        Patient differing = recordOf(accountId, null, "other@example.invalid");
        Patient none = recordOf(accountId, null, null);
        Patient stranger = recordOf(UUID.randomUUID(), null, PROVEN_EMAIL);
        accountHas(differing, none, stranger);

        assertThat(proof.emailProven(accountId, PROVEN_EMAIL)).isEmpty();

        assertThat(differing.getVerifiedEmailRecipient()).isNull();
        assertThat(stranger.getVerifiedEmailRecipient()).isNull();
        verify(patients, never()).save(any());
        verifyNoInteractions(audit);
    }

    @Test void aRowThatCannotBeWrittenFailsTheProofSoBothRollBackTogether() {
        Patient own = recordOf(accountId, PROVEN, PROVEN_EMAIL);
        accountHas(own);
        // Thrown inside the caller's transaction: the stamp above it is rolled back with it.
        doThrow(new IllegalStateException("audit store down")).when(audit).logRequiredEvent(any());
        assertThatThrownBy(() -> proof.phoneProven(accountId, PROVEN)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> proof.emailProven(accountId, PROVEN_EMAIL)).isInstanceOf(IllegalStateException.class);
    }

    @Test void aRowTheStoreDidNotKeepIsAFailureToo() {
        Patient own = recordOf(accountId, PROVEN, null);
        accountHas(own);
        when(audit.logRequiredEvent(any())).thenReturn(null);
        assertThatThrownBy(() -> proof.phoneProven(accountId, PROVEN))
            .isInstanceOf(IllegalStateException.class).hasMessage("recipientVerification.auditMissing");
    }
}

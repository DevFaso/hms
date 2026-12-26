package com.example.hms.service.notification;

import com.example.hms.service.notification.PatientChannelConsent.Decision;

import com.example.hms.enums.*;
import com.example.hms.model.Patient;
import com.example.hms.service.EmailService;
import com.example.hms.service.SmsService;
import org.junit.jupiter.api.Test;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class PatientRecipientVerificationTest {
    @Test void everyPatientEventIsBlockedUntilItsExactRecipientHasProof() {
        Patient patient = new Patient(); patient.setId(UUID.randomUUID());
        patient.setEmail("cdx@example.invalid"); patient.setPhoneNumberPrimary("+22670000000");
        PatientChannelConsent consent = mock(PatientChannelConsent.class);
        when(consent.decision(any(), any(), any()))
            .thenAnswer(call -> new Decision(true, call.getArgument(0), null, null));
        SmsService sms = mock(SmsService.class); when(sms.deliversRealSms()).thenReturn(true);
        EmailService email = mock(EmailService.class);
        PatientMessageGate gate = new PatientMessageGate(consent, mock(PatientNotificationLedger.class), sms, email, new PatientRecipientVerification(), org.mockito.Mockito.mock(com.example.hms.service.notification.PatientRecipientCurrentCheck.class));
        for (PatientNotificationEvent event : PatientNotificationEvent.values()) {
            var notice = new PatientMessageGate.Notice(event, UUID.randomUUID(), UUID.randomUUID());
            assertThat(gate.smsNow(patient, notice, "clinical text")).as(event.name()).isFalse();
            assertThat(gate.htmlEmail(patient, notice, patient.getEmail(), "subject", "clinical text")).as(event.name()).isFalse();
        }
        verify(sms, never()).send(any(), any()); verifyNoInteractions(email);
        patient.setVerifiedSmsRecipient(patient.getPhoneNumberPrimary());
        assertThat(gate.smsNow(patient, new PatientMessageGate.Notice(PatientNotificationEvent.PHARMACY_READY,
            UUID.randomUUID(), UUID.randomUUID()), "ready")).isTrue();
        patient.setPhoneNumberPrimary("+22671111111");
        assertThat(gate.smsNow(patient, new PatientMessageGate.Notice(PatientNotificationEvent.PHARMACY_READY,
            UUID.randomUUID(), UUID.randomUUID()), "ready")).isFalse();
        verify(sms, times(1)).send(any(), any());
    }

    @Test void anAccountEmailDoesNotBorrowProofFromTheChartEmail() {
        Patient patient = new Patient(); patient.setEmail("verified@example.invalid");
        patient.setVerifiedEmailRecipient(patient.getEmail());
        var verification = new PatientRecipientVerification();
        assertThat(verification.allows(patient, NotificationChannel.EMAIL, " VERIFIED@example.invalid ")).isTrue();
        assertThat(verification.allows(patient, NotificationChannel.EMAIL, "account@example.invalid")).isFalse();
        assertThat(verification.allows(patient, NotificationChannel.IN_APP, patient.getEmail())).isFalse();
    }

    private static final String SIMULATED = "+22600000901";
    private static final String NOT_SIMULATED = "+22600000902";

    /** The verification as Spring builds it, on a real IKODDI gateway with this allowlist and simulation. */
    private static PatientRecipientVerification onGateway(String simulated) {
        var allowlist = com.example.hms.service.integration.SmsRecipientAllowlist
            .parse(SIMULATED + "," + NOT_SIMULATED, "IKODDI");
        var simulation = simulated == null ? com.example.hms.service.integration.SmsSimulatedFailures.none()
            : com.example.hms.service.integration.SmsSimulatedFailures.parse(simulated, allowlist,
                new String[] {"dev"}, "IKODDI");
        com.example.hms.service.integration.IkoddiGateway gateway =
            com.example.hms.service.integration.SimulatedSmsGateways.ikoddi(
                org.springframework.web.client.RestClient.create("https://ikoddi.test"), allowlist, simulation);
        var beans = new org.springframework.beans.factory.support.StaticListableBeanFactory(
            java.util.Map.of("smsGateway", gateway));
        return new PatientRecipientVerification(
            beans.getBeanProvider(com.example.hms.service.integration.SimulatedSmsFailureCheck.class));
    }

    private static Patient unverified(String phone) {
        Patient patient = new Patient(); patient.setId(UUID.randomUUID());
        patient.setPhoneNumberPrimary(phone); patient.setEmail("k3@example.invalid");
        return patient;
    }

    @Test void withNoSimulatedNumbersAnUnverifiedNumberIsNotAllowed() {
        var verification = onGateway(null);
        assertThat(verification.allows(unverified(SIMULATED), NotificationChannel.SMS, SIMULATED)).isFalse();
    }

    @Test void aSimulatedFailureNumberCountsAsVerifiedForSmsOnly() {
        var verification = onGateway(SIMULATED);
        Patient patient = unverified(SIMULATED);
        assertThat(verification.allows(patient, NotificationChannel.SMS, SIMULATED)).isTrue();
        assertThat(verification.allows(patient, NotificationChannel.SMS, "+226 00 00 09 01")).isTrue();
        assertThat(verification.allows(patient, NotificationChannel.EMAIL, patient.getEmail()))
            .as("e-mail still needs its own proof").isFalse();
        assertThat(verification.allows(patient, NotificationChannel.SMS, NOT_SIMULATED))
            .as("only the patient's own current number").isFalse();
        assertThat(verification.allows(unverified(NOT_SIMULATED), NotificationChannel.SMS, NOT_SIMULATED))
            .as("a number not on the list still needs real verification").isFalse();
    }

    @Test void theGateAndTheCurrentCheckTextASimulatedNumberAndSkipAnUnverifiedOne() {
        var verification = onGateway(SIMULATED);
        var patients = mock(com.example.hms.repository.PatientRepository.class);
        Patient simulated = unverified(SIMULATED);
        Patient other = unverified(NOT_SIMULATED);
        when(patients.findByIdUnscoped(simulated.getId())).thenReturn(java.util.Optional.of(simulated));
        when(patients.findByIdUnscoped(other.getId())).thenReturn(java.util.Optional.of(other));
        var current = new PatientRecipientCurrentCheck(patients, verification);
        assertThat(current.isVerified(simulated.getId(), NotificationChannel.SMS, SIMULATED)).isTrue();
        assertThat(current.isVerified(other.getId(), NotificationChannel.SMS, NOT_SIMULATED)).isFalse();

        PatientChannelConsent consent = mock(PatientChannelConsent.class);
        when(consent.decision(any(), any(), any()))
            .thenAnswer(call -> new Decision(true, call.getArgument(0), null, null));
        SmsService sms = mock(SmsService.class); when(sms.deliversRealSms()).thenReturn(true);
        PatientNotificationLedger ledger = mock(PatientNotificationLedger.class);
        PatientMessageGate gate = new PatientMessageGate(consent, ledger, sms, mock(EmailService.class),
            verification, current);
        var notice = new PatientMessageGate.Notice(PatientNotificationEvent.PHARMACY_READY, UUID.randomUUID(),
            UUID.randomUUID());
        assertThat(gate.smsNow(simulated, notice, "ready")).isTrue();
        assertThat(gate.smsNow(other, notice, "ready")).isFalse();
        verify(sms, times(1)).send(eq(SIMULATED), any());
        verify(ledger).recordUnverified(PatientNotificationEvent.PHARMACY_READY, notice.hospitalId(), other.getId(),
            notice.subjectId(), NotificationChannel.SMS);
    }
}

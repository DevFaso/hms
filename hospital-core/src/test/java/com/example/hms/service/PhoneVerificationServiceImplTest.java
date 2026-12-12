package com.example.hms.service;

import com.example.hms.enums.PhoneOtpPurpose;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.exception.NotificationTransportUnavailableException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.PhoneOtpChallenge;
import com.example.hms.repository.PhoneOtpChallengeRepository;
import com.example.hms.service.integration.IkoddiGateway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.support.StaticMessageSource;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("PhoneVerificationServiceImpl")
class PhoneVerificationServiceImplTest {

    @Mock private PhoneOtpChallengeRepository challengeRepository;
    @Mock private IkoddiGateway ikoddiGateway;
    @Mock private AuditEventLogService auditService;

    /** Fixed instant: the OTP window is computed against the injected clock. */
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 3, 1, 10, 0);
    private static final Clock FIXED =
        Clock.fixed(NOW.atZone(ZoneId.systemDefault()).toInstant(), ZoneId.systemDefault());
    private static final Pattern SIX_DIGITS = Pattern.compile("\\b(\\d{6})\\b");
    private static final String SALT = "00112233445566778899aabbccddeeff";

    private PhoneVerificationServiceImpl service;

    private UUID staffUserId;
    private UUID hospitalId;
    private UUID challengeId;

    @BeforeEach
    void setUp() {
        StaticMessageSource messages = new StaticMessageSource();
        messages.addMessage("patient.account.phone.changed", Locale.FRENCH, "Changement du téléphone du compte.");
        messages.addMessage("sms.phoneVerification.code", Locale.FRENCH,
            "e-Keneya : votre code de vérification est {0}. Il expire dans {1} minutes.");
        service = new PhoneVerificationServiceImpl(challengeRepository, ikoddiGateway, auditService, messages,
            "226", DEFAULT_TTL_SECONDS, FIXED);
        org.mockito.Mockito.lenient().when(ikoddiGateway.sendSms(anyList(), anyString(), anyString()))
            .thenReturn(new IkoddiGateway.SmsDispatch(true, null));
        staffUserId = UUID.randomUUID();
        hospitalId = UUID.randomUUID();
        challengeId = UUID.randomUUID();
    }

    /** A challenge IKODDI issued before the switch: its key is IKODDI's opaque otpToken. */
    private PhoneOtpChallenge challenge() {
        PhoneOtpChallenge c = PhoneOtpChallenge.builder()
            .phoneNumber("+22670707070")
            .purpose(PhoneOtpPurpose.REGISTRATION_PHONE_VERIFICATION)
            .verificationKey("tok-1")
            .expiresAt(NOW.plusMinutes(5))
            .consumed(false)
            .verified(false)
            .usedForRegistration(false)
            .attempts(0)
            .requestedByUserId(staffUserId)
            .hospitalId(hospitalId)
            .build();
        c.setId(challengeId);
        return c;
    }

    /** A locally issued challenge for {@code code}. */
    private PhoneOtpChallenge localChallenge(String code) {
        PhoneOtpChallenge c = challenge();
        c.setVerificationKey(PhoneVerificationServiceImpl.LOCAL_CODE_PREFIX + SALT + ":"
            + PhoneVerificationServiceImpl.hashCode(SALT, code));
        return c;
    }

    private void allowRequest() {
        when(challengeRepository.countByRequestedByUserIdAndCreatedAtAfter(eq(staffUserId), any()))
            .thenReturn(0L);
        when(challengeRepository.findByPhoneNumberAndPurposeAndConsumedFalse(anyString(), any(), eq(NOW)))
            .thenReturn(List.of());
    }

    private record Sent(String body, PhoneOtpChallenge saved) {
    }

    /** Requests a code and captures the SMS body and the saved challenge. */
    private Sent requestAndCapture() {
        when(challengeRepository.save(any(PhoneOtpChallenge.class))).thenAnswer(inv -> {
            PhoneOtpChallenge c = inv.getArgument(0);
            if (c.getId() == null) c.setId(UUID.randomUUID());
            return c;
        });
        service.requestRegistrationVerification("+226 70 70 70 70", staffUserId, hospitalId);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<String>> to = ArgumentCaptor.forClass(List.class);
        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(ikoddiGateway).sendSms(to.capture(), body.capture(), eq(PhoneVerificationServiceImpl.OTP_SMS_CAMPAIGN));
        assertThat(to.getValue()).containsExactly("+22670707070");
        ArgumentCaptor<PhoneOtpChallenge> saved = ArgumentCaptor.forClass(PhoneOtpChallenge.class);
        verify(challengeRepository).save(saved.capture());
        return new Sent(body.getValue(), saved.getValue());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void possiblyDeliveredCodeCanBeConfirmedAndBlocksImmediateResend(boolean providerResponse) {
        allowRequest();
        var uncertain = com.example.hms.service.integration.SmsFailureKeys.UNKNOWN_OUTCOME;
        when(ikoddiGateway.providerName()).thenReturn("orange");
        RuntimeException failure = providerResponse
            ? new com.example.hms.service.integration.SmsFailureKeys.ProviderFailure(uncertain, 503)
            : new IllegalStateException(uncertain);
        when(ikoddiGateway.sendSms(anyList(), anyString(), anyString())).thenThrow(failure);
        when(challengeRepository.save(any())).thenAnswer(call -> {
            PhoneOtpChallenge row = call.getArgument(0);
            row.setId(challengeId);
            row.setCreatedAt(NOW);
            return row;
        });
        var view = service.requestRegistrationVerification("+22670707070", staffUserId, hospitalId);
        assertThat(view.challengeId()).isEqualTo(challengeId);
        assertThat(view.deliveryMessage()).isNotBlank();
        verify(auditService).logEvents(org.mockito.ArgumentMatchers.argThat(events -> events.size() == 1
            && "SMS dispatch unconfirmed".equals(events.get(0).getEventDescription())
            && java.util.Map.of("reason", uncertain, "provider", "orange", "status",
                providerResponse ? "503" : "unavailable").equals(events.get(0).getDetails())));
        var body = ArgumentCaptor.forClass(String.class);
        verify(ikoddiGateway).sendSms(anyList(), body.capture(), anyString());
        var row = ArgumentCaptor.forClass(PhoneOtpChallenge.class);
        verify(challengeRepository).save(row.capture());
        assertThat(row.getValue().getRequestedByUserId()).isEqualTo(staffUserId);
        when(challengeRepository.findByPhoneNumberAndPurposeAndConsumedFalse(anyString(), any(), eq(NOW)))
            .thenReturn(List.of(row.getValue()));
        assertThatThrownBy(() -> service.requestRegistrationVerification("+22670707070", staffUserId, hospitalId))
            .isInstanceOf(BusinessException.class).extracting("messageKey").isEqualTo("phoneVerification.cooldown");
        when(challengeRepository.countByRequestedByUserIdAndCreatedAtAfter(eq(staffUserId), any()))
            .thenReturn((long) PhoneVerificationServiceImpl.MAX_SENDS_PER_USER_PER_HOUR);
        assertThatThrownBy(() -> service.requestRegistrationVerification("+22670707071", staffUserId, hospitalId))
            .isInstanceOf(BusinessException.class).extracting("messageKey").isEqualTo("phoneVerification.limitReached");
        when(challengeRepository.findByIdAndRequestedByUserId(challengeId, staffUserId))
            .thenReturn(Optional.of(row.getValue()));
        assertThat(service.confirmRegistrationVerification(challengeId, codeIn(body.getValue()), staffUserId).verified()).isTrue();
    }

    private static String codeIn(String body) {
        Matcher m = SIX_DIGITS.matcher(body);
        assertThat(m.find()).as("the SMS carries a six-digit code: " + body).isTrue();
        return m.group(1);
    }

    @Test
    void phoneChangeCodeIsBoundToPurposeAndTarget() {
        var challenge = localChallenge("012345");
        when(challengeRepository.findByIdAndRequestedByUserId(challengeId, staffUserId))
                .thenReturn(java.util.Optional.of(challenge));
        assertThatThrownBy(() -> service.confirmAccountPhone(challengeId, "012345", staffUserId, challenge.getPhoneNumber()))
                .isInstanceOf(com.example.hms.exception.BusinessException.class);
        challenge.setPurpose(PhoneOtpPurpose.ACCOUNT_PHONE_CHANGE);
        assertThatThrownBy(() -> service.confirmAccountPhone(challengeId, "012345", staffUserId, "+22600000002"))
                .isInstanceOf(com.example.hms.exception.BusinessException.class);
        service.confirmAccountPhone(challengeId, "012345", staffUserId, challenge.getPhoneNumber());
        assertThatThrownBy(() -> service.confirmAccountPhone(challengeId, "012345", staffUserId, challenge.getPhoneNumber()))
                .isInstanceOf(com.example.hms.exception.BusinessException.class);
    }

    @Test
    @DisplayName("an account-phone code and a desk code never stand in for each other")
    void accountPhoneAndDeskCodesDoNotCross() {
        // The desk reads back its own codes (registration, existing account, guardian) and never the owner's.
        for (PhoneOtpPurpose desk : List.of(PhoneOtpPurpose.EXISTING_ACCOUNT_LINK,
                PhoneOtpPurpose.GUARDIAN_ACCESS_GRANT)) {
            PhoneOtpChallenge c = localChallenge("123456");
            c.setPurpose(desk);
            when(challengeRepository.findByIdAndRequestedByUserId(challengeId, staffUserId)).thenReturn(Optional.of(c));
            assertThat(service.confirmRegistrationVerification(challengeId, "123456", staffUserId).verified())
                .as(desk.name()).isTrue();
            // ... and the owner's confirm never reads a desk code back.
            PhoneOtpChallenge again = localChallenge("123456");
            again.setPurpose(desk);
            when(challengeRepository.findByIdAndRequestedByUserId(challengeId, staffUserId))
                .thenReturn(Optional.of(again));
            assertThatThrownBy(() -> service.confirmAccountPhone(challengeId, "123456", staffUserId,
                again.getPhoneNumber())).as(desk.name()).isInstanceOf(BusinessException.class);
            assertThat(again.isVerified()).isFalse();
        }
        PhoneOtpChallenge owners = localChallenge("123456");
        owners.setPurpose(PhoneOtpPurpose.ACCOUNT_PHONE_CHANGE);
        when(challengeRepository.findByIdAndRequestedByUserId(challengeId, staffUserId)).thenReturn(Optional.of(owners));
        assertThatThrownBy(() -> service.confirmRegistrationVerification(challengeId, "123456", staffUserId))
            .isInstanceOf(BusinessException.class);
        assertThat(owners.isVerified()).isFalse();

        // A verified account-phone code is claimed by no desk step, and a desk step never sends one.
        owners.setVerified(true);
        owners.setCreatedAt(NOW.minusMinutes(1));
        org.mockito.Mockito.lenient().when(challengeRepository.findById(challengeId)).thenReturn(Optional.of(owners));
        org.mockito.Mockito.lenient().when(challengeRepository.claimUnused(challengeId)).thenReturn(1);
        for (PhoneOtpPurpose desk : List.of(PhoneOtpPurpose.EXISTING_ACCOUNT_LINK,
                PhoneOtpPurpose.GUARDIAN_ACCESS_GRANT)) {
            assertThat(service.consumeBoundChallenge(challengeId, owners.getPhoneNumber(), desk, staffUserId,
                hospitalId, null)).as(desk.name()).isFalse();
        }
        assertThat(service.consumeVerifiedChallenge(challengeId, owners.getPhoneNumber())).isFalse();
        assertThatThrownBy(() -> service.requestVerification("+22670707070", staffUserId, hospitalId,
            PhoneOtpPurpose.ACCOUNT_PHONE_CHANGE, null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void changedAccountNoticeGoesOnlyToThePreviousNumber() {
        service.notifyPreviousNumber("+22600000001");
        verify(ikoddiGateway).sendSms(List.of("+22600000001"), "Changement du téléphone du compte.", "account-phone-change");
    }

    @Test
    void hourlyLimitAlsoAppliesToPhoneChanges() {
        when(challengeRepository.countByRequestedByUserIdAndCreatedAtAfter(eq(staffUserId), any())).thenReturn(100L);
        assertThatThrownBy(() -> service.requestAccountPhone("+22600000002", staffUserId, true))
                .isInstanceOf(com.example.hms.exception.BusinessException.class);
        verify(ikoddiGateway, never()).sendSms(any(), any(), any());
    }

    @Test
    @DisplayName("request invalidates active challenges, sends a locally generated code as plain SMS, stores only its hash")
    void requestDispatchesAndPersists() {
        PhoneOtpChallenge stale = challenge();
        // Outside the resend cooldown — created long ago
        stale.setCreatedAt(NOW.minusMinutes(10));
        when(challengeRepository.countByRequestedByUserIdAndCreatedAtAfter(eq(staffUserId), any()))
            .thenReturn(0L);
        when(challengeRepository.findByPhoneNumberAndPurposeAndConsumedFalse(
            "+22670707070", PhoneOtpPurpose.REGISTRATION_PHONE_VERIFICATION, NOW))
            .thenReturn(List.of(stale));

        Sent sent = requestAndCapture();
        String code = codeIn(sent.body());

        assertThat(stale.isConsumed()).as("one active challenge per number and purpose").isTrue();
        assertThat(sent.body()).contains("expire dans 15 minutes");
        assertThat(sent.saved().getVerificationKey())
            .startsWith(PhoneVerificationServiceImpl.LOCAL_CODE_PREFIX)
            .doesNotContain(code)
            .matches("local-sha256:[0-9a-f]{32}:[0-9a-f]{64}");
        assertThat(sent.saved().getRequestedByUserId()).isEqualTo(staffUserId);
        assertThat(sent.saved().getExpiresAt()).isEqualTo(NOW.plusSeconds(DEFAULT_TTL_SECONDS));
        verify(ikoddiGateway, never()).sendOtp(anyString(), any());
    }

    @Test
    @DisplayName("the code that was sent verifies against the stored hash, without calling the provider")
    void sentCodeVerifiesLocally() {
        allowRequest();
        Sent sent = requestAndCapture();
        PhoneOtpChallenge saved = sent.saved();
        when(challengeRepository.findByIdAndRequestedByUserId(saved.getId(), staffUserId))
            .thenReturn(Optional.of(saved));

        var view = service.confirmRegistrationVerification(saved.getId(), " " + codeIn(sent.body()) + " ",
            staffUserId);

        assertThat(view.verified()).isTrue();
        assertThat(saved.isConsumed()).isTrue();
        assertThat(saved.isVerified()).isTrue();
        verify(ikoddiGateway, never()).verifyOtp(anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("the sent code verifies even when the server formats numbers with non-Latin digits")
    void sentCodeVerifiesWithNonLatinDefaultLocale() {
        Locale previous = Locale.getDefault(Locale.Category.FORMAT);
        try {
            Locale.setDefault(Locale.Category.FORMAT, Locale.forLanguageTag("ar-EG"));
            allowRequest();
            Sent sent = requestAndCapture();
            PhoneOtpChallenge saved = sent.saved();
            when(challengeRepository.findByIdAndRequestedByUserId(saved.getId(), staffUserId))
                .thenReturn(Optional.of(saved));

            assertThat(service.confirmRegistrationVerification(saved.getId(), codeIn(sent.body()), staffUserId)
                .verified()).isTrue();
            assertThat(saved.isConsumed()).isTrue();
            assertThat(saved.isVerified()).isTrue();
            verify(ikoddiGateway, never()).verifyOtp(anyString(), anyString(), anyString());
        } finally {
            Locale.setDefault(Locale.Category.FORMAT, previous);
        }
    }

    @Test
    @DisplayName("the hash is salted per challenge and only an exact six-digit code matches")
    void saltIsPerChallenge() {
        String other = "ffeeddccbbaa99887766554433221100";
        assertThat(PhoneVerificationServiceImpl.hashCode(SALT, "123456"))
            .isNotEqualTo(PhoneVerificationServiceImpl.hashCode(other, "123456"));
        String stored = other + ":" + PhoneVerificationServiceImpl.hashCode(other, "123456");
        assertThat(PhoneVerificationServiceImpl.matchesLocalCode(stored, "123456")).isTrue();
        assertThat(PhoneVerificationServiceImpl.matchesLocalCode(stored, "12345")).isFalse();
        assertThat(PhoneVerificationServiceImpl.matchesLocalCode(stored, "abcdef")).isFalse();
        assertThat(PhoneVerificationServiceImpl.matchesLocalCode(stored, null)).isFalse();
    }

    @Test
    @DisplayName("request surfaces a business error when the provider refuses the SMS, and saves nothing")
    void requestFailsWhenProviderDeclines() {
        allowRequest();
        when(ikoddiGateway.sendSms(anyList(), anyString(), anyString()))
            .thenThrow(new IllegalStateException("sms.provider.rejected"));

        assertThatThrownBy(() -> service.requestRegistrationVerification("+22670707070", staffUserId, hospitalId))
            .isInstanceOf(BusinessException.class)
            .extracting("messageKey").isEqualTo("sms.provider.rejected");
        verify(challengeRepository, never()).save(any());
    }

    @Test
    void aNegativeReceiptCannotReplaceThePreviousChallengeOrStartACooldown() {
        var prior = challenge();
        prior.setCreatedAt(NOW.minusMinutes(5));
        when(challengeRepository.findByPhoneNumberAndPurposeAndConsumedFalse(anyString(), any(), eq(NOW)))
            .thenReturn(List.of(prior));
        when(ikoddiGateway.sendSms(anyList(), anyString(), anyString()))
            .thenReturn(new IkoddiGateway.SmsDispatch(false, null));
        assertThatThrownBy(() -> service.requestRegistrationVerification("+22670707070", staffUserId, hospitalId))
            .isInstanceOf(BusinessException.class).extracting("messageKey").isEqualTo("sms.provider.rejected");
        assertThat(prior.isConsumed()).isFalse();
        verify(challengeRepository, never()).save(any());
    }

    @Test
    @DisplayName("an unconfigured transport still answers 503, as before")
    void unconfiguredTransportPropagates() {
        allowRequest();
        when(ikoddiGateway.sendSms(anyList(), anyString(), anyString()))
            .thenThrow(new NotificationTransportUnavailableException("unavailable"));

        assertThatThrownBy(() -> service.requestRegistrationVerification("+22670707070", staffUserId, hospitalId))
            .isInstanceOf(NotificationTransportUnavailableException.class);
        verify(challengeRepository, never()).save(any());
    }

    @Test
    @DisplayName("a number outside the supported countries, or a malformed Burkina number, is refused before any SMS")
    void unsupportedNumberRefused() {
        assertThatThrownBy(() -> service.requestRegistrationVerification("+33612345678", staffUserId, hospitalId))
            .isInstanceOf(FieldBusinessException.class)
            .extracting("messageKey").isEqualTo("phoneVerification.phone.countryNotSupported");
        assertThatThrownBy(() -> service.requestRegistrationVerification("+226707070701", staffUserId, hospitalId))
            .isInstanceOf(FieldBusinessException.class)
            .extracting("messageKey").isEqualTo("phoneVerification.phone.countryNotSupported");
        verify(ikoddiGateway, never()).sendSms(anyList(), anyString(), anyString());
    }

    @Test
    @DisplayName("the hourly per-staff send cap blocks further dispatches")
    void hourlySendCapBlocks() {
        when(challengeRepository.countByRequestedByUserIdAndCreatedAtAfter(eq(staffUserId), any()))
            .thenReturn(10L);

        assertThatThrownBy(() -> service.requestRegistrationVerification("+22670707070", staffUserId, hospitalId))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("limit");
        verify(ikoddiGateway, never()).sendSms(anyList(), anyString(), anyString());
    }

    @Test
    @DisplayName("a resend inside the cooldown window is rejected without dispatching")
    void resendCooldownBlocks() {
        PhoneOtpChallenge justSent = challenge();
        justSent.setCreatedAt(NOW.minusSeconds(5));
        when(challengeRepository.countByRequestedByUserIdAndCreatedAtAfter(eq(staffUserId), any()))
            .thenReturn(1L);
        when(challengeRepository.findByPhoneNumberAndPurposeAndConsumedFalse(
            "+22670707070", PhoneOtpPurpose.REGISTRATION_PHONE_VERIFICATION, NOW))
            .thenReturn(List.of(justSent));

        assertThatThrownBy(() -> service.requestRegistrationVerification("+22670707070", staffUserId, hospitalId))
            .isInstanceOf(BusinessException.class)
            .extracting("messageKey").isEqualTo("phoneVerification.cooldown");
        verify(ikoddiGateway, never()).sendSms(anyList(), anyString(), anyString());
    }

    @Test
    @DisplayName("a legacy IKODDI challenge is still verified remotely during the migration window")
    void legacyChallengeVerifiedRemotely() {
        PhoneOtpChallenge c = challenge();
        when(challengeRepository.findByIdAndRequestedByUserId(challengeId, staffUserId))
            .thenReturn(Optional.of(c));
        when(ikoddiGateway.verifyOtp("+22670707070", "123456", "tok-1"))
            .thenReturn(new IkoddiGateway.OtpVerification(0, "ok"));

        var view = service.confirmRegistrationVerification(challengeId, "123456", staffUserId);

        assertThat(view.verified()).isTrue();
        assertThat(c.isConsumed()).isTrue();
        assertThat(c.isVerified()).isTrue();
    }

    @Test
    @DisplayName("a legacy challenge IKODDI can no longer verify is closed as expired, not an outage")
    void legacyChallengeWithoutIkoddiExpires() {
        PhoneOtpChallenge c = challenge();
        when(challengeRepository.findByIdAndRequestedByUserId(challengeId, staffUserId))
            .thenReturn(Optional.of(c));
        when(ikoddiGateway.verifyOtp(anyString(), anyString(), anyString()))
            .thenThrow(new NotificationTransportUnavailableException("unavailable"));

        assertThatThrownBy(() -> service.confirmRegistrationVerification(challengeId, "123456", staffUserId))
            .isInstanceOf(BusinessException.class)
            .extracting("messageKey").isEqualTo("phoneVerification.code.expired");
        assertThat(c.isConsumed()).isTrue();
        assertThat(c.isVerified()).isFalse();
    }

    @Test
    @DisplayName("a wrong local code increments attempts and throws")
    void wrongCodeIncrementsAttempts() {
        PhoneOtpChallenge c = localChallenge("123456");
        when(challengeRepository.findByIdAndRequestedByUserId(challengeId, staffUserId))
            .thenReturn(Optional.of(c));

        assertThatThrownBy(() -> service.confirmRegistrationVerification(challengeId, "000000", staffUserId))
            .isInstanceOf(BusinessException.class)
            .extracting("messageKey").isEqualTo("phoneVerification.code.invalid");
        assertThat(c.getAttempts()).isEqualTo(1);
        assertThat(c.isVerified()).isFalse();
        assertThat(c.isConsumed()).isFalse();
    }

    @Test
    @DisplayName("an expired challenge is rejected, even with the right code")
    void expiredChallengeRejected() {
        PhoneOtpChallenge c = localChallenge("123456");
        c.setExpiresAt(NOW.minusMinutes(1));
        when(challengeRepository.findByIdAndRequestedByUserId(challengeId, staffUserId))
            .thenReturn(Optional.of(c));

        assertThatThrownBy(() -> service.confirmRegistrationVerification(challengeId, "123456", staffUserId))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("expired");
        assertThat(c.isVerified()).isFalse();
        verify(ikoddiGateway, never()).verifyOtp(anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("after five wrong codes the challenge is consumed and even the right code is refused")
    void attemptsCapConsumes() {
        PhoneOtpChallenge c = localChallenge("123456");
        when(challengeRepository.findByIdAndRequestedByUserId(challengeId, staffUserId))
            .thenReturn(Optional.of(c));
        for (int i = 0; i < 5; i++) {
            assertThatThrownBy(() -> service.confirmRegistrationVerification(challengeId, "000000", staffUserId))
                .extracting("messageKey").isEqualTo("phoneVerification.code.invalid");
        }

        assertThatThrownBy(() -> service.confirmRegistrationVerification(challengeId, "123456", staffUserId))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("tooManyAttempts");
        assertThat(c.isConsumed()).isTrue();
        assertThat(c.isVerified()).isFalse();
    }

    @Test
    @DisplayName("a used code cannot be confirmed twice")
    void usedCodeRefused() {
        PhoneOtpChallenge c = localChallenge("123456");
        when(challengeRepository.findByIdAndRequestedByUserId(challengeId, staffUserId))
            .thenReturn(Optional.of(c));
        service.confirmRegistrationVerification(challengeId, "123456", staffUserId);

        assertThatThrownBy(() -> service.confirmRegistrationVerification(challengeId, "123456", staffUserId))
            .isInstanceOf(BusinessException.class)
            .extracting("messageKey").isEqualTo("phoneVerification.code.used");
    }

    @Test
    @DisplayName("a foreign staff member cannot confirm someone else's challenge")
    void foreignRequesterGets404() {
        when(challengeRepository.findByIdAndRequestedByUserId(eq(challengeId), any()))
            .thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.confirmRegistrationVerification(challengeId, "123456", UUID.randomUUID()))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    @DisplayName("consumeVerifiedChallenge claims a verified challenge exactly once for the matching phone")
    void consumeVerifiedChallengeSingleUse() {
        PhoneOtpChallenge c = challenge();
        c.setConsumed(true);
        c.setVerified(true);
        when(challengeRepository.findById(challengeId)).thenReturn(Optional.of(c));

        assertThat(service.consumeVerifiedChallenge(challengeId, "+226 70-70-70-70")).isTrue();
        assertThat(c.isUsedForRegistration()).isTrue();

        // Second claim on the same challenge must fail (single-use)
        assertThat(service.consumeVerifiedChallenge(challengeId, "+22670707070")).isFalse();
    }

    @Test
    @DisplayName("consumeVerifiedChallenge rejects a phone that differs from the verified one")
    void consumeVerifiedChallengeRejectsMismatch() {
        PhoneOtpChallenge c = challenge();
        c.setConsumed(true);
        c.setVerified(true);
        when(challengeRepository.findById(challengeId)).thenReturn(Optional.of(c));

        assertThat(service.consumeVerifiedChallenge(challengeId, "+22670000000")).isFalse();
        assertThat(c.isUsedForRegistration()).isFalse();
    }

    /** A verified challenge sent {@code minutesAgo} for {@code purpose}, from this desk at this hospital. */
    private PhoneOtpChallenge verifiedFor(PhoneOtpPurpose purpose, long minutesAgo) {
        PhoneOtpChallenge c = challenge();
        c.setPurpose(purpose);
        c.setConsumed(true);
        c.setVerified(true);
        c.setCreatedAt(NOW.minusMinutes(minutesAgo));
        org.mockito.Mockito.lenient().when(challengeRepository.findByIdAndRequestedByUserId(challengeId, staffUserId))
            .thenReturn(Optional.of(c));
        org.mockito.Mockito.lenient().when(challengeRepository.findById(challengeId)).thenReturn(Optional.of(c));
        return c;
    }

    @Test
    @DisplayName("F5: a bound code is claimed once, for its purpose, desk, hospital and phone, within 10 minutes")
    void aBoundCodeProvesItsOwnStepOnce() {
        verifiedFor(PhoneOtpPurpose.GUARDIAN_ACCESS_GRANT, 3);
        when(challengeRepository.claimUnused(challengeId)).thenReturn(1, 0);

        assertThat(service.consumeBoundChallenge(challengeId, "+226 70 70 70 70",
            PhoneOtpPurpose.GUARDIAN_ACCESS_GRANT, staffUserId, hospitalId, null)).isTrue();
        // Single use: the atomic claim answers 0 the second time.
        assertThat(service.consumeBoundChallenge(challengeId, "+22670707070",
            PhoneOtpPurpose.GUARDIAN_ACCESS_GRANT, staffUserId, hospitalId, null)).isFalse();
    }

    @Test
    @DisplayName("F5: a code for another step, desk, hospital or phone, or older than 10 minutes, proves nothing")
    void aBoundCodeProvesNoOtherStep() {
        PhoneOtpChallenge c = verifiedFor(PhoneOtpPurpose.EXISTING_ACCOUNT_LINK, 3);
        when(challengeRepository.claimUnused(challengeId)).thenReturn(1);
        String phone = "+22670707070";

        assertThat(service.consumeBoundChallenge(challengeId, phone, PhoneOtpPurpose.GUARDIAN_ACCESS_GRANT,
            staffUserId, hospitalId, null)).as("another purpose").isFalse();
        assertThat(service.consumeBoundChallenge(challengeId, phone, PhoneOtpPurpose.EXISTING_ACCOUNT_LINK,
            UUID.randomUUID(), hospitalId, null)).as("another desk user").isFalse();
        assertThat(service.consumeBoundChallenge(challengeId, phone, PhoneOtpPurpose.EXISTING_ACCOUNT_LINK,
            staffUserId, UUID.randomUUID(), null)).as("another hospital").isFalse();
        assertThat(service.consumeBoundChallenge(challengeId, "+22670000000", PhoneOtpPurpose.EXISTING_ACCOUNT_LINK,
            staffUserId, hospitalId, null)).as("another phone").isFalse();
        c.setCreatedAt(NOW.minusMinutes(PhoneVerificationService.BOUND_CHALLENGE_MAX_AGE_MINUTES).minusSeconds(1));
        assertThat(service.consumeBoundChallenge(challengeId, phone, PhoneOtpPurpose.EXISTING_ACCOUNT_LINK,
            staffUserId, hospitalId, null)).as("older than the bound").isFalse();
        c.setCreatedAt(NOW.minusMinutes(3));
        c.setVerified(false);
        assertThat(service.consumeBoundChallenge(challengeId, phone, PhoneOtpPurpose.EXISTING_ACCOUNT_LINK,
            staffUserId, hospitalId, null)).as("never read back").isFalse();
        verify(challengeRepository, never()).claimUnused(any());

        c.setVerified(true);
        assertThat(service.consumeBoundChallenge(challengeId, phone, PhoneOtpPurpose.EXISTING_ACCOUNT_LINK,
            staffUserId, hospitalId, null)).as("this step, this desk, in time").isTrue();
    }

    @Test
    @DisplayName("F6: a guardian's code is claimed for the minor it was sent about only")
    void aBoundCodeIsForItsSubjectOnly() {
        PhoneOtpChallenge c = verifiedFor(PhoneOtpPurpose.GUARDIAN_ACCESS_GRANT, 3);
        UUID minor = UUID.randomUUID();
        c.setSubjectId(minor);
        when(challengeRepository.claimUnused(challengeId)).thenReturn(1);

        assertThat(service.consumeBoundChallenge(challengeId, "+22670707070", PhoneOtpPurpose.GUARDIAN_ACCESS_GRANT,
            staffUserId, hospitalId, UUID.randomUUID())).as("another minor").isFalse();
        assertThat(service.consumeBoundChallenge(challengeId, "+22670707070", PhoneOtpPurpose.GUARDIAN_ACCESS_GRANT,
            staffUserId, hospitalId, minor)).as("its minor").isTrue();
    }

    @Test
    @DisplayName("F6: the hour's code allowance can be asked before anything is looked up")
    void theSendCapIsAskedOnItsOwn() {
        when(challengeRepository.countByRequestedByUserIdAndCreatedAtAfter(eq(staffUserId), any()))
            .thenReturn((long) PhoneVerificationServiceImpl.MAX_SENDS_PER_USER_PER_HOUR - 1,
                (long) PhoneVerificationServiceImpl.MAX_SENDS_PER_USER_PER_HOUR);

        assertThat(service.sendCapReached(staffUserId)).isFalse();
        assertThat(service.sendCapReached(staffUserId)).isTrue();
        assertThat(service.sendCapReached(null)).isFalse();
    }

    @Test
    @DisplayName("F5: a registration code never links an account, and a link or guardian code never registers")
    void registrationAndBoundCodesDoNotCross() {
        verifiedFor(PhoneOtpPurpose.REGISTRATION_PHONE_VERIFICATION, 3);
        org.mockito.Mockito.lenient().when(challengeRepository.claimUnused(challengeId)).thenReturn(1);
        assertThat(service.consumeBoundChallenge(challengeId, "+22670707070", PhoneOtpPurpose.EXISTING_ACCOUNT_LINK,
            staffUserId, hospitalId, null)).isFalse();

        for (PhoneOtpPurpose bound : List.of(PhoneOtpPurpose.EXISTING_ACCOUNT_LINK,
                PhoneOtpPurpose.GUARDIAN_ACCESS_GRANT)) {
            PhoneOtpChallenge c = verifiedFor(bound, 3);
            assertThat(service.consumeVerifiedChallenge(challengeId, "+22670707070")).as(bound.name()).isFalse();
            assertThat(c.isUsedForRegistration()).isFalse();
        }
    }

    @Test
    @DisplayName("F5: a code is sent with its purpose, and the cooldown is the purpose's own")
    void aCodeIsSentWithItsPurpose() {
        allowRequest();
        when(challengeRepository.save(any(PhoneOtpChallenge.class))).thenAnswer(inv -> {
            PhoneOtpChallenge saved = inv.getArgument(0);
            saved.setId(challengeId);
            return saved;
        });

        service.requestVerification("+22670707070", staffUserId, hospitalId, PhoneOtpPurpose.GUARDIAN_ACCESS_GRANT, null);

        org.mockito.ArgumentCaptor<PhoneOtpChallenge> saved = org.mockito.ArgumentCaptor.forClass(PhoneOtpChallenge.class);
        verify(challengeRepository).save(saved.capture());
        assertThat(saved.getValue().getPurpose()).isEqualTo(PhoneOtpPurpose.GUARDIAN_ACCESS_GRANT);
        assertThat(saved.getValue().getRequestedByUserId()).isEqualTo(staffUserId);
        assertThat(saved.getValue().getHospitalId()).isEqualTo(hospitalId);
        verify(challengeRepository).findByPhoneNumberAndPurposeAndConsumedFalse("+22670707070",
            PhoneOtpPurpose.GUARDIAN_ACCESS_GRANT, NOW);
    }

    @Test
    @DisplayName("the code is still valid at exactly expiresAt and expired one nanosecond later")
    void expiryBoundaryUsesInjectedClock() {
        PhoneOtpChallenge atBoundary = localChallenge("123456");
        atBoundary.setExpiresAt(NOW);
        when(challengeRepository.findByIdAndRequestedByUserId(challengeId, staffUserId))
            .thenReturn(Optional.of(atBoundary));

        assertThat(service.confirmRegistrationVerification(challengeId, "123456", staffUserId).verified()).isTrue();

        PhoneOtpChallenge justExpired = localChallenge("123456");
        justExpired.setExpiresAt(NOW.minusNanos(1));
        when(challengeRepository.findByIdAndRequestedByUserId(challengeId, staffUserId))
            .thenReturn(Optional.of(justExpired));

        assertThatThrownBy(() -> service.confirmRegistrationVerification(challengeId, "123456", staffUserId))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("expired");
    }

    @Test
    @DisplayName("the TTL, the hourly-cap window and the resend cooldown are all measured from the injected clock")
    void requestWindowsUseInjectedClock() {
        PhoneOtpChallenge sentSixtySecondsAgo = challenge();
        // Exactly at the cooldown edge: isAfter is strict, so this one no longer blocks.
        sentSixtySecondsAgo.setCreatedAt(NOW.minusSeconds(60));
        when(challengeRepository.countByRequestedByUserIdAndCreatedAtAfter(staffUserId, NOW.minusHours(1)))
            .thenReturn(0L);
        when(challengeRepository.findByPhoneNumberAndPurposeAndConsumedFalse(
            "+22670707070", PhoneOtpPurpose.REGISTRATION_PHONE_VERIFICATION, NOW))
            .thenReturn(List.of(sentSixtySecondsAgo));
        when(challengeRepository.save(any(PhoneOtpChallenge.class))).thenAnswer(inv -> inv.getArgument(0));

        var view = service.requestRegistrationVerification("+22670707070", staffUserId, hospitalId);

        assertThat(view.expiresAt()).isEqualTo(NOW.plusSeconds(DEFAULT_TTL_SECONDS));
    }

    @Test
    @DisplayName("normalizePhone honours + and 00 prefixes and assumes the default country for local numbers")
    void normalizePhoneVariants() {
        assertThat(service.normalizePhone("+226 70 70 70 70")).isEqualTo("+22670707070");
        assertThat(service.normalizePhone("0022670707070")).isEqualTo("+22670707070");
        assertThat(service.normalizePhone("70 70 70 70")).isEqualTo("+22670707070");
        assertThat(service.normalizePhone("22670707070")).isEqualTo("+22670707070");
        assertThatThrownBy(() -> service.normalizePhone("707"))
            .isInstanceOf(BusinessException.class);
    }

    /** 2026-12-12: a code typed from a real phone needs more than five minutes; the default is fifteen. */
    private static final long DEFAULT_TTL_SECONDS = 900;

    @Test
    @DisplayName("the default code lifetime is 15 minutes, in the properties file and in the code's own fallback")
    void defaultLifetimeIsFifteenMinutes() throws java.io.IOException {
        String properties = java.nio.file.Files.readString(
            java.nio.file.Path.of("src/main/resources/application.properties"));
        assertThat(properties).contains("app.ikoddi.otp-ttl-seconds=${IKODDI_OTP_TTL_SECONDS:" + DEFAULT_TTL_SECONDS + "}");
        String source = java.nio.file.Files.readString(java.nio.file.Path.of(
            "src/main/java/com/example/hms/service/PhoneVerificationServiceImpl.java"));
        assertThat(source).contains("${app.ikoddi.otp-ttl-seconds:" + DEFAULT_TTL_SECONDS + "}");
    }
}

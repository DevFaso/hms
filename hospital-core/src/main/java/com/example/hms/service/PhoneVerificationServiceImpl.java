package com.example.hms.service;

import com.example.hms.service.integration.SmsFailureKeys;
import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.enums.PhoneOtpPurpose;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.PhoneOtpChallenge;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.repository.PhoneOtpChallengeRepository;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.exception.NotificationTransportUnavailableException;
import com.example.hms.service.integration.IkoddiGateway;
import com.example.hms.utility.SmsCountryPolicy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

@Service
@Slf4j
@Transactional
public class PhoneVerificationServiceImpl implements PhoneVerificationService {

    private static final int MAX_ATTEMPTS = 5;
    private static final int MIN_DIGITS = 8;
    /** A fresh code for the same number can only be requested after this delay. */
    static final int RESEND_COOLDOWN_SECONDS = 60;
    /** Per-staff hourly dispatch cap — SMS sends cost money and can harass. */
    static final int MAX_SENDS_PER_USER_PER_HOUR = 10;
    /**
     * Codes are generated, hashed and checked here: Orange sends plain SMS and
     * has no OTP service. {@code verification_key} stores
     * {@code local-sha256:<salt>:<sha256(salt:code)>}, never the code. A key
     * without this prefix is an IKODDI {@code otpToken} issued before the
     * switch, still verified remotely until it expires (a few minutes).
     */
    static final String LOCAL_CODE_PREFIX = "local-sha256:";
    static final String OTP_SMS_CAMPAIGN = "phone-verification-code";
    /**
     * The codes the desk sends and reads back (POST /patients/phone-verification/confirm). The account-phone code is
     * its owner's alone: never sent, confirmed or claimed through a desk step.
     */
    static final java.util.Set<PhoneOtpPurpose> DESK_PURPOSES = java.util.EnumSet.of(
        PhoneOtpPurpose.REGISTRATION_PHONE_VERIFICATION, PhoneOtpPurpose.EXISTING_ACCOUNT_LINK,
        PhoneOtpPurpose.GUARDIAN_ACCESS_GRANT);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final PhoneOtpChallengeRepository challengeRepository;
    private final IkoddiGateway ikoddiGateway;
    private final AuditEventLogService auditService;
    private final MessageSource messageSource;
    private final String defaultCountryNumberCode;
    private final long otpTtlSeconds;
    /**
     * The OTP clock: it writes {@code expiresAt} and reads it back on confirm,
     * and bounds the resend cooldown and the hourly cap against
     * {@code createdAt}, which {@code BaseEntity}'s {@code @PrePersist} stamps
     * from the system default zone — the same zone {@code TimeConfig}'s bean uses.
     */
    private final Clock clock;

    public PhoneVerificationServiceImpl(
        PhoneOtpChallengeRepository challengeRepository,
        IkoddiGateway ikoddiGateway,
        AuditEventLogService auditService,
        MessageSource messageSource,
        @Value("${app.ikoddi.country-number-code:226}") String defaultCountryNumberCode,
        @Value("${app.ikoddi.otp-ttl-seconds:300}") long otpTtlSeconds,
        Clock clock
    ) {
        this.challengeRepository = challengeRepository;
        this.ikoddiGateway = ikoddiGateway;
        this.auditService = auditService;
        this.messageSource = messageSource;
        this.defaultCountryNumberCode = defaultCountryNumberCode;
        this.otpTtlSeconds = otpTtlSeconds;
        this.clock = clock;
    }

    @Override
    @Transactional(readOnly = true)
    public boolean isAvailable() {
        return ikoddiGateway.isConfigured();
    }

    @Override
    public ChallengeView requestRegistrationVerification(String rawPhone, UUID requestedByUserId, UUID hospitalId) {
        return requestCode(rawPhone, requestedByUserId, hospitalId, PhoneOtpPurpose.REGISTRATION_PHONE_VERIFICATION,
            null, true);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean sendCapReached(UUID requestedByUserId) {
        return requestedByUserId != null && challengeRepository.countByRequestedByUserIdAndCreatedAtAfter(
            requestedByUserId, LocalDateTime.now(clock).minusHours(1)) >= MAX_SENDS_PER_USER_PER_HOUR;
    }

    @Override
    public ChallengeView requestVerification(String rawPhone, UUID requestedByUserId, UUID hospitalId,
                                             PhoneOtpPurpose purpose, UUID subjectId) {
        // A desk step's code: never the account-phone purpose, which only its owner asks for.
        if (purpose == null || !DESK_PURPOSES.contains(purpose)) {
            throw new IllegalArgumentException("purpose");
        }
        return requestCode(rawPhone, requestedByUserId, hospitalId, purpose, subjectId, true);
    }

    @Override
    public ChallengeView requestAccountPhone(String phone, UUID owner, boolean deliver) {
        return requestCode(phone, owner, null, PhoneOtpPurpose.ACCOUNT_PHONE_CHANGE, null, deliver);
    }

    @Override
    public void notifyPreviousNumber(String previousPhone) {
        String message = messageSource.getMessage("patient.account.phone.changed", null, java.util.Locale.FRENCH);
        ikoddiGateway.sendSms(List.of(previousPhone), message, "account-phone-change");
    }

    private ChallengeView requestCode(String rawPhone, UUID requestedByUserId, UUID hospitalId,
                                      PhoneOtpPurpose purpose, UUID subjectId, boolean deliver) {
        String phone = normalizePhone(rawPhone);
        if (!SmsCountryPolicy.allows(phone)) {
            // Every code is a paid SMS: only well-formed numbers in the countries we text.
            throw new FieldBusinessException("phoneNumber", "phoneVerification.phone.countryNotSupported");
        }

        // ── Send-abuse guards: SMS dispatches cost money and can harass a
        // victim's phone. Cooldown per number + hourly cap per staff account. ──
        if (sendCapReached(requestedByUserId)) {
            throw new BusinessException("phoneVerification.limitReached");
        }
        List<PhoneOtpChallenge> active = challengeRepository
            .findByPhoneNumberAndPurposeAndConsumedFalse(phone, purpose, LocalDateTime.now(clock));
        boolean withinCooldown = active.stream()
            .anyMatch(c -> c.getCreatedAt() != null
                && c.getCreatedAt().isAfter(LocalDateTime.now(clock).minusSeconds(RESEND_COOLDOWN_SECONDS)));
        if (withinCooldown) {
            throw new BusinessException("phoneVerification.cooldown");
        }

        String code = String.format(Locale.ROOT, "%06d", RANDOM.nextInt(1_000_000));
        byte[] saltBytes = new byte[16];
        RANDOM.nextBytes(saltBytes);
        String salt = HexFormat.of().formatHex(saltBytes);
        String deliveryMessage = null;
        try {
            // Keep the 503 for unavailable transports and translate only catalogued reasons.
            if (deliver) {
                var dispatch = ikoddiGateway.sendSms(List.of(phone), otpMessage(code), OTP_SMS_CAMPAIGN);
                if (dispatch == null || !dispatch.delivered()) {
                    throw new IllegalStateException(SmsFailureKeys.REJECTED);
                }
            }
        } catch (NotificationTransportUnavailableException ex) {
            throw new NotificationTransportUnavailableException(com.example.hms.utility.MessageUtil.resolveOrRaw(
                SmsFailureKeys.reason(ex, "users.recovery.smsUnavailable")));
        } catch (IllegalStateException | IllegalArgumentException ex) {
            if (!SmsFailureKeys.UNKNOWN_OUTCOME.equals(ex.getMessage())) {
                throw new BusinessException(SmsFailureKeys.reason(ex,
                    "phoneVerification.providerRefused"));
            }
            SmsDispatchAudit.recordUnconfirmed(auditService, ikoddiGateway.providerName(), ex);
            deliveryMessage = com.example.hms.utility.MessageUtil.resolve(SmsFailureKeys.UNKNOWN_OUTCOME);
        }

        // Invalidate any still-active challenge for the same number —
        // only the most recent code can ever succeed.
        if (!active.isEmpty()) {
            var superseded = active.stream().filter(c -> purpose != PhoneOtpPurpose.ACCOUNT_PHONE_CHANGE
                    || requestedByUserId.equals(c.getRequestedByUserId())).toList();
            superseded.forEach(c -> c.setConsumed(true));
            challengeRepository.saveAll(superseded);
        }

        PhoneOtpChallenge challenge = PhoneOtpChallenge.builder()
            .phoneNumber(phone)
            .purpose(purpose)
            .verificationKey(LOCAL_CODE_PREFIX + salt + ":" + hashCode(salt, deliver ? code : UUID.randomUUID().toString()))
            .expiresAt(LocalDateTime.now(clock).plusSeconds(otpTtlSeconds))
            .consumed(false)
            .verified(false)
            .usedForRegistration(false)
            .attempts(0)
            .requestedByUserId(requestedByUserId)
            .hospitalId(hospitalId)
            .subjectId(subjectId)
            .build();
        PhoneOtpChallenge saved = challengeRepository.save(challenge);
        emitOtpAudit("OTP requested", requestedByUserId, saved.getId());
        return new ChallengeView(saved.getId(), maskPhone(phone), saved.getExpiresAt(), false, deliveryMessage);
    }

    @Override
    // noRollbackFor: the attempts counter and the at-cap consume MUST survive the
    // BusinessException we throw right after saving them — with the default
    // rollback rule the 5-attempt cap would be a no-op.
    @Transactional(noRollbackFor = BusinessException.class)
    public ChallengeView confirmRegistrationVerification(UUID challengeId, String code, UUID requestedByUserId) {
        return confirmCode(challengeId, code, requestedByUserId, DESK_PURPOSES, null);
    }

    @Override
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW,
                   noRollbackFor = BusinessException.class)
    public void confirmAccountPhone(UUID challengeId, String code, UUID owner, String phone) {
        confirmCode(challengeId, code, owner, java.util.Set.of(PhoneOtpPurpose.ACCOUNT_PHONE_CHANGE), phone);
    }

    private ChallengeView confirmCode(UUID challengeId, String code, UUID requestedByUserId,
                                      java.util.Set<PhoneOtpPurpose> purposes, String expectedPhone) {
        PhoneOtpChallenge challenge = challengeRepository
            .findByIdAndRequestedByUserId(challengeId, requestedByUserId)
            .orElseThrow(() -> new ResourceNotFoundException("phoneVerification.challenge.notFound", challengeId));

        if (!purposes.contains(challenge.getPurpose()) || (expectedPhone != null && !expectedPhone.equals(challenge.getPhoneNumber()))) {
            throw new BusinessException("phoneVerification.code.invalid");
        }
        if (challenge.isConsumed()) {
            throw new BusinessException("phoneVerification.code.used");
        }
        if (challenge.getExpiresAt().isBefore(LocalDateTime.now(clock))) {
            throw new BusinessException("phoneVerification.code.expired");
        }
        if (challenge.getAttempts() >= MAX_ATTEMPTS) {
            challenge.setConsumed(true);
            challengeRepository.save(challenge);
            throw new BusinessException("phoneVerification.code.tooManyAttempts");
        }

        if (!codeMatches(challenge, code)) {
            challenge.setAttempts(challenge.getAttempts() + 1);
            challengeRepository.save(challenge);
            throw new BusinessException("phoneVerification.code.invalid");
        }

        challenge.setConsumed(true);
        challenge.setVerified(true);
        challengeRepository.save(challenge);
        emitOtpAudit("OTP confirmed",
            requestedByUserId, challenge.getId());
        return new ChallengeView(challenge.getId(), maskPhone(challenge.getPhoneNumber()),
            challenge.getExpiresAt(), true);
    }

    /**
     * A locally issued challenge is checked here in constant time. An IKODDI one
     * (issued before the switch) is verified remotely; when IKODDI can no longer
     * be reached for it, the challenge is closed as expired so the desk requests
     * a new code instead of seeing an outage.
     */
    private boolean codeMatches(PhoneOtpChallenge challenge, String code) {
        String key = challenge.getVerificationKey();
        if (key != null && key.startsWith(LOCAL_CODE_PREFIX)) {
            return matchesLocalCode(key.substring(LOCAL_CODE_PREFIX.length()), code);
        }
        try {
            return ikoddiGateway.verifyOtp(challenge.getPhoneNumber(), code, key).matched();
        } catch (NotificationTransportUnavailableException | IllegalStateException ex) {
            log.warn("Legacy IKODDI challenge {} cannot be verified any more: {}", challenge.getId(), ex.getClass().getSimpleName());
            challenge.setConsumed(true);
            challengeRepository.save(challenge);
            throw new BusinessException("phoneVerification.code.expired");
        }
    }

    /** The SMS body: the code, its lifetime and the never-share warning, in French (no patient record yet). */
    private String otpMessage(String code) {
        long minutes = Math.max(1, otpTtlSeconds / 60);
        return messageSource.getMessage("sms.phoneVerification.code", new Object[] {code, minutes}, Locale.FRENCH);
    }

    /** Constant-time check of a typed code (spaces ignored) against {@code salt:hash}. */
    static boolean matchesLocalCode(String saltAndHash, String typed) {
        int sep = saltAndHash.indexOf(':');
        if (sep <= 0 || typed == null) {
            return false;
        }
        String normalized = typed.replaceAll("\\s", "");
        if (!normalized.matches("\\d{6}")) {
            return false;
        }
        String salt = saltAndHash.substring(0, sep);
        String expected = saltAndHash.substring(sep + 1);
        return MessageDigest.isEqual(
            hashCode(salt, normalized).getBytes(StandardCharsets.US_ASCII),
            expected.getBytes(StandardCharsets.US_ASCII));
    }

    static String hashCode(String salt, String code) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest((salt + ":" + code).getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Attribution trail: which staff account sent/confirmed a code for which number. */
    private void emitOtpAudit(String description, UUID requestedByUserId, UUID challengeId) {
        try {
            auditService.logEvent(AuditEventRequestDTO.builder()
                .eventType(AuditEventType.MFA_CHALLENGE)
                .status(AuditStatus.SUCCESS)
                .entityType("PhoneOtpChallenge")
                .resourceId(challengeId != null ? challengeId.toString() : null)
                .userId(requestedByUserId)
                .eventDescription(description)
                .build());
        } catch (RuntimeException ex) {
            // Audit failure must never break the verification flow
            log.warn("Failed to emit OTP audit event: {}", ex.getMessage());
        }
    }

    @Override
    public boolean consumeVerifiedChallenge(UUID challengeId, String rawPhone) {
        if (challengeId == null || rawPhone == null || rawPhone.isBlank()) {
            return false;
        }
        // A code sent for another step (an existing account's link, a guardian's access) never registers a patient.
        return challengeRepository.findById(challengeId)
            .filter(c -> c.getPurpose() == PhoneOtpPurpose.REGISTRATION_PHONE_VERIFICATION)
            .filter(PhoneOtpChallenge::isVerified)
            .filter(c -> !c.isUsedForRegistration())
            .filter(c -> c.getPhoneNumber().equals(normalizePhone(rawPhone)))
            .map(this::claim)
            .orElse(false);
    }

    @Override
    public boolean consumeBoundChallenge(UUID challengeId, String rawPhone, PhoneOtpPurpose purpose,
                                         UUID requestedByUserId, UUID hospitalId, UUID subjectId) {
        if (challengeId == null || rawPhone == null || rawPhone.isBlank() || purpose == null
            || requestedByUserId == null || hospitalId == null) {
            return false;
        }
        String phone = normalizePhone(rawPhone);
        LocalDateTime oldest = LocalDateTime.now(clock).minusMinutes(BOUND_CHALLENGE_MAX_AGE_MINUTES);
        return challengeRepository.findByIdAndRequestedByUserId(challengeId, requestedByUserId)
            .filter(c -> c.getPurpose() == purpose)
            .filter(c -> hospitalId.equals(c.getHospitalId()))
            .filter(c -> java.util.Objects.equals(subjectId, c.getSubjectId()))
            .filter(PhoneOtpChallenge::isVerified)
            .filter(c -> !c.isUsedForRegistration())
            .filter(c -> c.getCreatedAt() != null && !c.getCreatedAt().isBefore(oldest))
            .filter(c -> phone.equals(c.getPhoneNumber()))
            .map(c -> challengeRepository.claimUnused(c.getId()) == 1)
            .orElse(false);
    }

    /** Marks a verified challenge used: it proves one step, once. */
    private boolean claim(PhoneOtpChallenge challenge) {
        challenge.setUsedForRegistration(true);
        challengeRepository.save(challenge);
        return true;
    }

    /**
     * Pragmatic normalisation to an E.164-style number: keep digits, honour an
     * existing country prefix ({@code +} or {@code 00}), otherwise assume the
     * configured default country. (No libphonenumber dependency — national
     * numbers in the default region are <= 10 digits.)
     */
    String normalizePhone(String rawPhone) {
        if (rawPhone == null) {
            throw new FieldBusinessException("phoneNumber", "phoneVerification.phone.required");
        }
        String trimmed = rawPhone.trim();
        boolean hasPlus = trimmed.startsWith("+");
        String digits = trimmed.replaceAll("\\D", "");
        if (digits.startsWith("00")) {
            digits = digits.substring(2);
            hasPlus = true;
        }
        if (digits.length() < MIN_DIGITS) {
            throw new FieldBusinessException("phoneNumber", "phoneVerification.phone.tooShort");
        }
        if (hasPlus || digits.length() > 10) {
            return "+" + digits;
        }
        return "+" + defaultCountryNumberCode + digits;
    }

    /** Display-safe form: keep a leading '+' and the last two digits, mask the rest. */
    static String maskPhone(String phone) {
        if (phone == null || phone.isBlank()) {
            return null;
        }
        String trimmed = phone.trim();
        if (trimmed.length() <= 4) {
            return "••••";
        }
        boolean plus = trimmed.startsWith("+");
        String last = trimmed.substring(trimmed.length() - 2);
        int maskedCount = trimmed.length() - 2 - (plus ? 1 : 0);
        return (plus ? "+" : "") + "•".repeat(Math.max(0, maskedCount)) + last;
    }
}

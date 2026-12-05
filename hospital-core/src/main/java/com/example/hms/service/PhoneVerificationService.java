package com.example.hms.service;

import com.example.hms.enums.PhoneOtpPurpose;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * SMS one-time-password verification of a patient's phone number at the
 * registration desk. The OTP is generated and checked by IKODDI (OTP-as-a-
 * service); locally we persist only the challenge metadata and the opaque
 * verification key — codes never touch our database.
 */
public interface PhoneVerificationService {

    /** True when the IKODDI integration is enabled and fully configured. */
    boolean isAvailable();

    /**
     * Dispatch a verification code to {@code rawPhone}. Any still-active
     * challenge for the same number is invalidated first.
     */
    ChallengeView requestRegistrationVerification(String rawPhone, UUID requestedByUserId, UUID hospitalId);

    /**
     * QA D4803 / D4806 (r82): {@link #requestRegistrationVerification} for another purpose. The code proves only that
     * purpose: {@link #consumeBoundChallenge} refuses it for any other.
     */
    ChallengeView requestVerification(String rawPhone, UUID requestedByUserId, UUID hospitalId,
                                      PhoneOtpPurpose purpose, UUID subjectId);

    /**
     * Whether {@code requestedByUserId} has sent the hour's allowance of codes. Asked before an account is looked up,
     * so a capped desk gets one answer whatever it names.
     */
    boolean sendCapReached(UUID requestedByUserId);

    ChallengeView requestAccountPhone(String phone, UUID owner, boolean deliver);

    void confirmAccountPhone(UUID challengeId, String code, UUID owner, String phone);

    void notifyPreviousNumber(String previousPhone);

    /** Verify the code the patient read back; marks the challenge verified. */
    ChallengeView confirmRegistrationVerification(UUID challengeId, String code, UUID requestedByUserId);

    /**
     * Single-use claim of a verified challenge when the patient record is
     * created. True only when the challenge is verified, unclaimed, and was
     * issued for {@code rawPhone}.
     */
    boolean consumeVerifiedChallenge(UUID challengeId, String rawPhone);

    /**
     * QA D4803 / D4806 (r82): single-use claim of a verified challenge for one step. True only when the challenge
     * was sent for {@code purpose} to {@code rawPhone}, by {@code requestedByUserId} at {@code hospitalId}, was
     * read back, was never claimed, and was sent at most {@link #BOUND_CHALLENGE_MAX_AGE_MINUTES} minutes ago, for
     * the same {@code subjectId} (the minor a guardian's code is for; null when the step has none).
     */
    boolean consumeBoundChallenge(UUID challengeId, String rawPhone, PhoneOtpPurpose purpose,
                                  UUID requestedByUserId, UUID hospitalId, UUID subjectId);

    /** How long a code sent for a bound step stays usable once sent (read back included). */
    long BOUND_CHALLENGE_MAX_AGE_MINUTES = 10;

    record ChallengeView(UUID challengeId, String maskedPhone, LocalDateTime expiresAt, boolean verified, String deliveryMessage) {
        public ChallengeView(UUID challengeId, String maskedPhone, LocalDateTime expiresAt, boolean verified) {
            this(challengeId, maskedPhone, expiresAt, verified, null);
        }
    }
}

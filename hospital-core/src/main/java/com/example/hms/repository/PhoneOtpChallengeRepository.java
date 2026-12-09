package com.example.hms.repository;

import com.example.hms.enums.PhoneOtpPurpose;
import com.example.hms.model.PhoneOtpChallenge;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PhoneOtpChallengeRepository extends JpaRepository<PhoneOtpChallenge, UUID> {

    @org.springframework.transaction.annotation.Transactional(readOnly = true)
    default List<PhoneOtpChallenge> findByPhoneNumberAndPurposeAndConsumedFalse(String phoneNumber, PhoneOtpPurpose purpose) {
        return findByPhoneNumberAndPurposeAndConsumedFalse(phoneNumber, purpose,
            java.time.LocalDateTime.now(java.time.Clock.systemUTC()));
    }

    @org.springframework.transaction.annotation.Transactional(readOnly = true)
    default List<PhoneOtpChallenge> findByPhoneNumberAndPurposeAndConsumedFalse(String phoneNumber,
            PhoneOtpPurpose purpose, java.time.LocalDateTime now) {
        if (phoneNumber == null || purpose == null) return List.of();
        var forms = com.example.hms.security.index.ContactIdentifierIndexes.otpPlaintextForms(phoneNumber);
        var entries = com.example.hms.security.index.ContactIdentifierIndexes.otpCandidates(phoneNumber);
        var rows = com.example.hms.security.BlindIndex.isConfigured()
            ? otpPhoneCandidates(purpose.name(), entries.isEmpty() ? List.of("") : entries, forms, now)
            : livePlaintextPhoneCandidates(purpose.name(), forms, now);
        return rows.stream()
            .filter(challenge -> com.example.hms.security.index.ContactIdentifierIndexes.samePhone(challenge.getPhoneNumber(), phoneNumber))
            .toList();
    }

    @org.springframework.data.jpa.repository.Query(value = "SELECT c.* FROM \"security\".phone_otp_challenges c WHERE c.purpose = :purpose"
        + " AND c.consumed = false AND c.expires_at > :now"
        + " AND (c.phone_number_bidx IN (:entries) OR (c.phone_number_bidx IS NULL AND c.phone_number IN (:phones)))", nativeQuery = true)
    List<PhoneOtpChallenge> otpPhoneCandidates(
        @org.springframework.data.repository.query.Param("purpose") String purpose,
        @org.springframework.data.repository.query.Param("entries") java.util.Collection<String> entries,
        @org.springframework.data.repository.query.Param("phones") java.util.Collection<String> phones,
        @org.springframework.data.repository.query.Param("now") java.time.LocalDateTime now);

    @org.springframework.data.jpa.repository.Query(value = "SELECT c.* FROM \"security\".phone_otp_challenges c WHERE c.purpose = :purpose"
        + " AND c.consumed = false AND c.expires_at > :now AND c.phone_number IN (:phones)", nativeQuery = true)
    List<PhoneOtpChallenge> livePlaintextPhoneCandidates(
        @org.springframework.data.repository.query.Param("purpose") String purpose,
        @org.springframework.data.repository.query.Param("phones") java.util.Collection<String> phones,
        @org.springframework.data.repository.query.Param("now") java.time.LocalDateTime now);

    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    Optional<PhoneOtpChallenge> findByIdAndRequestedByUserId(UUID id, UUID requestedByUserId);

    /**
     * QA D4803 / D4806 (r82): claims a verified challenge once, atomically: 1 when this call claimed it, 0 when it
     * was claimed already (two desks reading the same code back race to one winner).
     */
    @org.springframework.data.jpa.repository.Modifying(flushAutomatically = true, clearAutomatically = true)
    @org.springframework.data.jpa.repository.Query(
        "UPDATE PhoneOtpChallenge c SET c.usedForRegistration = true WHERE c.id = :id AND c.usedForRegistration = false")
    int claimUnused(@org.springframework.data.repository.query.Param("id") UUID id);

    /** Send-abuse guard: how many codes this staff member dispatched recently. */
    long countByRequestedByUserIdAndCreatedAtAfter(UUID requestedByUserId, java.time.LocalDateTime after);
}

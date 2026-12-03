package com.example.hms.repository;

import com.example.hms.enums.PhoneOtpPurpose;
import com.example.hms.model.PhoneOtpChallenge;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PhoneOtpChallengeRepository extends JpaRepository<PhoneOtpChallenge, UUID> {

    List<PhoneOtpChallenge> findByPhoneNumberAndPurposeAndConsumedFalse(String phoneNumber, PhoneOtpPurpose purpose);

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

package com.example.hms.repository;

import com.example.hms.enums.ObgynReferralStatus;
import com.example.hms.model.referral.ObgynReferral;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDateTime;
import java.util.UUID;

public interface ObgynReferralRepository extends JpaRepository<ObgynReferral, UUID> {
    /**
     * The referral, with its row locked until the transaction ends: every transition (acknowledge, start,
     * complete, cancel, a message) reads it so before it checks the status. Two doctors who acknowledge the same
     * submitted referral at once are then served one after the other, and the second reads what the first made
     * of it.
     */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.Query("SELECT r FROM ObgynReferral r WHERE r.id = :id")
    java.util.Optional<ObgynReferral> findByIdForUpdate(@org.springframework.data.repository.query.Param("id") UUID id);

    Page<ObgynReferral> findByPatient_Id(UUID patientId, Pageable pageable);
    /** E9 #59d — across the readable hospitals ({@code RecordAccessPolicy.readableHospitalIds}). */
    Page<ObgynReferral> findByPatient_IdAndHospital_IdIn(UUID patientId, java.util.Collection<UUID> hospitalIds, Pageable pageable);

    /**
     * {@link #findByPatient_IdAndHospital_IdIn} less the referrals written in
     * a visit the acting hospital may not read
     * ({@code RecordAccessPolicy.withheldVisits}): a referral follows its
     * visit's restriction, in the query, so the page and its count agree.
     */
    @org.springframework.data.jpa.repository.Query(value = """
        SELECT r FROM ObgynReferral r
        WHERE r.patient.id = :patientId AND r.hospital.id IN :hospitalIds
          AND (r.encounter IS NULL OR r.encounter.id NOT IN :withheldVisitIds)
        """, countQuery = """
        SELECT COUNT(r) FROM ObgynReferral r
        WHERE r.patient.id = :patientId AND r.hospital.id IN :hospitalIds
          AND (r.encounter IS NULL OR r.encounter.id NOT IN :withheldVisitIds)
        """)
    Page<ObgynReferral> findByPatientAcrossHospitalsOutsideVisits(
        @org.springframework.data.repository.query.Param("patientId") UUID patientId,
        @org.springframework.data.repository.query.Param("hospitalIds") java.util.Collection<UUID> hospitalIds,
        @org.springframework.data.repository.query.Param("withheldVisitIds") java.util.Collection<UUID> withheldVisitIds,
        Pageable pageable);
    Page<ObgynReferral> findByHospital_Id(UUID hospitalId, Pageable pageable);
    Page<ObgynReferral> findByObgyn_Id(UUID userId, Pageable pageable);
    /** The referrals assigned to an obstetrician at one hospital. */
    Page<ObgynReferral> findByObgyn_IdAndHospital_Id(UUID userId, UUID hospitalId, Pageable pageable);

    /** One hospital's referrals in a status: the queue of referrals no doctor has acknowledged yet. */
    Page<ObgynReferral> findByHospital_IdAndStatus(UUID hospitalId, ObgynReferralStatus status, Pageable pageable);
    /** The same, written by one user: what the referring midwife still waits on. */
    Page<ObgynReferral> findByHospital_IdAndStatusAndMidwife_Id(UUID hospitalId, ObgynReferralStatus status, UUID midwifeUserId,
                                                               Pageable pageable);

    /** Every hospital's referrals: the verified super-admin's global view only. */
    long countByStatus(ObgynReferralStatus status);
    /** Every hospital's referrals: the verified super-admin's global view only. */
    long countByStatusAndSlaDueAtBefore(ObgynReferralStatus status, LocalDateTime threshold);
    /** One hospital's referrals in a status. */
    long countByStatusAndHospital_Id(ObgynReferralStatus status, UUID hospitalId);
    /** One hospital's referrals in a status whose answer was due before {@code threshold}. */
    long countByStatusAndHospital_IdAndSlaDueAtBefore(ObgynReferralStatus status, UUID hospitalId, LocalDateTime threshold);
}

package com.example.hms.repository;

import com.example.hms.enums.IsolationPrecautionType;
import com.example.hms.model.IsolationPrecaution;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Isolation precautions (Tier 2 item 32). Active means {@code endedAt IS NULL}. */
@Repository
public interface IsolationPrecautionRepository extends JpaRepository<IsolationPrecaution, UUID> {

    /**
     * Everything in force for one patient, newest first. The chart banner and
     * the transfer guard both read this.
     */
    @Query("SELECT p FROM IsolationPrecaution p "
        + "WHERE p.patient.id = :patientId AND p.endedAt IS NULL "
        + "ORDER BY p.startedAt DESC")
    List<IsolationPrecaution> findActiveForPatient(@Param("patientId") UUID patientId);

    /**
     * QA r126 A-04: what is in force for one patient at one hospital, for the stay that closes there. Review of
     * #1944: each row under its row lock. A lift by hand takes the same lock ({@link #findByIdForUpdate}), so the
     * two wait for each other: a row a clinician lifted while this waited is no longer in force when the lock is
     * granted, and is not returned. In id order, so two closing stays of one patient take the locks in the same
     * order.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM IsolationPrecaution p "
        + "WHERE p.patient.id = :patientId AND p.hospital.id = :hospitalId AND p.endedAt IS NULL ORDER BY p.id")
    List<IsolationPrecaution> findActiveForPatientAtHospitalForUpdate(@Param("patientId") UUID patientId,
                                                                      @Param("hospitalId") UUID hospitalId);

    /**
     * Review of #1944: one precaution under its row lock, read as it is committed when the lock is granted. The
     * lift by hand reads the row through here and nowhere before, so it sees an end a closing stay wrote first.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM IsolationPrecaution p WHERE p.id = :id")
    Optional<IsolationPrecaution> findByIdForUpdate(@Param("id") UUID id);

    /** The full history for one patient, in force or not — what contact tracing asks for. */
    @Query("SELECT p FROM IsolationPrecaution p "
        + "WHERE p.patient.id = :patientId ORDER BY p.startedAt DESC")
    List<IsolationPrecaution> findAllForPatient(@Param("patientId") UUID patientId);

    /**
     * The one active row of a given type for a patient, if any. Backs the
     * duplicate guard that the partial unique index enforces at the database.
     */
    @Query("SELECT p FROM IsolationPrecaution p "
        + "WHERE p.patient.id = :patientId AND p.precautionType = :type AND p.endedAt IS NULL")
    Optional<IsolationPrecaution> findActiveOfType(@Param("patientId") UUID patientId,
                                                   @Param("type") IsolationPrecautionType type);

    /**
     * Every active precaution in a hospital, in one query.
     *
     * <p>The bed board renders a whole ward at a time and needs the flag on
     * each occupant. Loading them per patient would be one query per bed —
     * the N+1 that makes a board unusable on a 60-bed ward.
     */
    @Query("SELECT p FROM IsolationPrecaution p "
        + "WHERE p.hospital.id = :hospitalId AND p.endedAt IS NULL")
    List<IsolationPrecaution> findActiveForHospital(@Param("hospitalId") UUID hospitalId);
}

package com.example.hms.repository;

import com.example.hms.model.PatientRecordSharingOptOut;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface PatientRecordSharingOptOutRepository extends JpaRepository<PatientRecordSharingOptOut, UUID> {

    /** The opt-out currently in force for this patient, if any. */
    Optional<PatientRecordSharingOptOut> findFirstByPatient_IdAndRevokedAtIsNullOrderByOptedOutAtDesc(UUID patientId);

    boolean existsByPatient_IdAndRevokedAtIsNull(UUID patientId);

    /** The patients a hospital registers whose opt-out is in force, in one query. */
    @org.springframework.data.jpa.repository.Query("""
        SELECT DISTINCT o.patient.id
        FROM PatientRecordSharingOptOut o
        WHERE o.revokedAt IS NULL
          AND o.patient.id IN (
            SELECT r.patient.id FROM PatientHospitalRegistration r WHERE r.hospital.id = :hospitalId)
        """)
    List<UUID> findOptedOutPatientIdsRegisteredAt(
        @org.springframework.data.repository.query.Param("hospitalId") UUID hospitalId);

    /** Full history, newest first — for the disclosure report. */
    List<PatientRecordSharingOptOut> findByPatient_IdOrderByOptedOutAtDesc(UUID patientId);
}

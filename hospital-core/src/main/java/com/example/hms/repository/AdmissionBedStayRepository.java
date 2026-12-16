package com.example.hms.repository;

import com.example.hms.model.AdmissionBedStay;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** The periods a stay held a bed (QA r101, R101-04; V680). Always read by the stay, inside its hospital. */
@Repository
public interface AdmissionBedStayRepository extends JpaRepository<AdmissionBedStay, UUID> {

    /** Every period of one stay at its hospital, oldest first. */
    List<AdmissionBedStay> findByAdmissionIdAndHospitalIdOrderByStartedAtAsc(UUID admissionId, UUID hospitalId);

    /** Whether any stay ever held this bed: its history keeps the bed (bed.delete.inUse). */
    boolean existsByBedId(UUID bedId);

    /** The period still open on the stay, if it holds a bed now. */
    Optional<AdmissionBedStay> findFirstByAdmissionIdAndEndedAtIsNull(UUID admissionId);
}

package com.example.hms.repository;

import com.example.hms.enums.RoiRequestStatus;
import com.example.hms.model.RoiRequest;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface RoiRequestRepository extends JpaRepository<RoiRequest, UUID> {

    /** The records-desk worklist: one status, oldest request first. */
    @EntityGraph(attributePaths = {"decidedBy"})
    Page<RoiRequest> findByHospital_IdAndStatusOrderByRequestedOnAscCreatedAtAsc(
            UUID hospitalId, RoiRequestStatus status, Pageable pageable);

    /**
     * Open requests with a reminder still owed on {@code today}: the target is within the soon window and the
     * J-7 reminder has not gone, or the target is reached and the due-day reminder has not gone.
     * Cross-hospital by design (the sweep is a system actor); each row is notified to its own hospital only.
     */
    @org.springframework.data.jpa.repository.Query("SELECT r FROM RoiRequest r JOIN FETCH r.hospital WHERE r.status = "
        + "com.example.hms.enums.RoiRequestStatus.PENDING AND r.dueOn IS NOT NULL AND "
        + "((r.dueSoonRemindedOn IS NULL AND r.dueOn <= :soonCutoff) OR (r.dueRemindedOn IS NULL AND r.dueOn <= :today))")
    List<RoiRequest> findAwaitingDueReminder(
            @org.springframework.data.repository.query.Param("today") java.time.LocalDate today,
            @org.springframework.data.repository.query.Param("soonCutoff") java.time.LocalDate soonCutoff);

    /** One patient's requests at the caller's hospital, newest first — the chart view. */
    @EntityGraph(attributePaths = {"decidedBy"})
    List<RoiRequest> findByPatientIdAndHospital_IdOrderByCreatedAtDesc(
            UUID patientId, UUID hospitalId);

    /** The patient's own requests across hospitals, newest first — the /me view. */
    @EntityGraph(attributePaths = {"hospital", "decidedBy"})
    List<RoiRequest> findByPatientIdOrderByCreatedAtDesc(UUID patientId);
}

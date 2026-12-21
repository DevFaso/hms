package com.example.hms.repository;

import com.example.hms.model.ActivationDeliveryState;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * V716 (R112-K3-02). Read only through the assignment listing, which applies
 * the caller's hospital scope first: these rows are looked up by the ids of
 * assignments the caller may already see, never listed on their own.
 */
public interface ActivationDeliveryStateRepository extends JpaRepository<ActivationDeliveryState, UUID> {

    Optional<ActivationDeliveryState> findByAssignmentIdAndChannel(UUID assignmentId, String channel);

    List<ActivationDeliveryState> findByAssignmentIdIn(Collection<UUID> assignmentIds);

    List<ActivationDeliveryState> findByAssignmentId(UUID assignmentId);

    /** Marks every unresolved row of one invitation resolved (code shown in person, or entered). */
    @Modifying(flushAutomatically = true)
    @Query("UPDATE ActivationDeliveryState d SET d.resolvedAt = :now, d.resolution = :resolution, d.updatedAt = :now "
        + "WHERE d.assignmentId = :assignmentId AND d.resolvedAt IS NULL")
    int resolveAll(@Param("assignmentId") UUID assignmentId, @Param("resolution") String resolution,
                   @Param("now") LocalDateTime now);

    @Modifying(flushAutomatically = true)
    @Query("DELETE FROM ActivationDeliveryState d WHERE d.assignmentId = :assignmentId")
    int deleteByAssignment(@Param("assignmentId") UUID assignmentId);
}

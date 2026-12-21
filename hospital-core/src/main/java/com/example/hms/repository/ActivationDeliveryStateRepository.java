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
 * V716 (R112-K3-02). Read through the assignment listing, which applies
 * the caller's hospital scope first: these rows are looked up by the ids of
 * assignments the caller may already see. The one listing of its own
 * ({@link #findPatientActivationProblems}, QA R115-P3-02) takes the hospital
 * and filters every joined row on it.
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

    /** One patient's undelivered activation message, as {@link #findPatientActivationProblems} lists it. */
    interface PatientActivationProblem {
        UUID getDeliveryId();

        UUID getPatientId();

        String getChannel();

        String getOutcome();

        String getReasonCode();

        LocalDateTime getAttemptedAt();

        int getAttemptCount();
    }

    /**
     * QA R115-P3-02: the PATIENT invitations of one hospital whose last activation message on a channel did not
     * reach the patient, for the hospital's « Notifications aux patients » page. Patients are no longer on the
     * assignments list (#1739, deliberately), so this is where an administrator finds them.
     *
     * <p>The rule is the staff filter's ({@code UserRoleHospitalAssignmentSpecification#hasActivationDeliveryProblem}):
     * the invitation is still pending, the row is FAILED, UNKNOWN, or SKIPPED for a reason other than « no contact
     * on this channel », and nothing has resolved it (the code shown in person, or entered). A row is also left
     * out once a later message of the same invitation was delivered on the other channel; a later attempt on the
     * same channel overwrites the row itself.
     *
     * <p>Scope: the row, the invitation and the patient's active registration are all of {@code hospitalId}. A
     * patient of another hospital, or one who left this one, is never named here. Ids and fixed codes only: never
     * the activation code, the contact or the masked target.
     */
    @Query(value = """
        select d.id as deliveryId, p.id as patientId, d.channel as channel, d.outcome as outcome,
               d.reasonCode as reasonCode, d.attemptedAt as attemptedAt, d.attemptCount as attemptCount
        from ActivationDeliveryState d
        join UserRoleHospitalAssignment a on a.id = d.assignmentId
        join Patient p on p.user.id = a.user.id
        where d.hospitalId = :hospitalId
          and a.hospital.id = :hospitalId
          and upper(a.role.code) in ('PATIENT', 'ROLE_PATIENT')
          and a.confirmationVerifiedAt is null
          and a.active = false
          and d.resolvedAt is null
          and (d.outcome in ('FAILED', 'UNKNOWN')
               or (d.outcome = 'SKIPPED' and (d.reasonCode is null or d.reasonCode <> 'NO_CONTACT')))
          and exists (select r.id from PatientHospitalRegistration r
                      where r.patient.id = p.id and r.hospital.id = :hospitalId and r.active = true)
          and not exists (select s.id from ActivationDeliveryState s
                          where s.assignmentId = d.assignmentId and s.id <> d.id
                            and s.outcome = 'SENT' and s.attemptedAt >= d.attemptedAt)
        order by d.attemptedAt desc, d.id
        """,
        countQuery = """
        select count(d.id)
        from ActivationDeliveryState d
        join UserRoleHospitalAssignment a on a.id = d.assignmentId
        join Patient p on p.user.id = a.user.id
        where d.hospitalId = :hospitalId
          and a.hospital.id = :hospitalId
          and upper(a.role.code) in ('PATIENT', 'ROLE_PATIENT')
          and a.confirmationVerifiedAt is null
          and a.active = false
          and d.resolvedAt is null
          and (d.outcome in ('FAILED', 'UNKNOWN')
               or (d.outcome = 'SKIPPED' and (d.reasonCode is null or d.reasonCode <> 'NO_CONTACT')))
          and exists (select r.id from PatientHospitalRegistration r
                      where r.patient.id = p.id and r.hospital.id = :hospitalId and r.active = true)
          and not exists (select s.id from ActivationDeliveryState s
                          where s.assignmentId = d.assignmentId and s.id <> d.id
                            and s.outcome = 'SENT' and s.attemptedAt >= d.attemptedAt)
        """)
    org.springframework.data.domain.Page<PatientActivationProblem> findPatientActivationProblems(
        @Param("hospitalId") UUID hospitalId, org.springframework.data.domain.Pageable pageable);

    @Modifying(flushAutomatically = true)
    @Query("DELETE FROM ActivationDeliveryState d WHERE d.assignmentId = :assignmentId")
    int deleteByAssignment(@Param("assignmentId") UUID assignmentId);
}

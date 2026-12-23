package com.example.hms.repository;

import com.example.hms.enums.StaffInvitationStatus;
import com.example.hms.model.StaffInvitation;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Invitations to join a hospital's staff (V730). Every read names its scope: the inviting hospital (the admin's
 * list), the invited account (the invitee's list and answers), or the inviting admin (the rate limit). There is no
 * read across hospitals.
 */
public interface StaffInvitationRepository extends JpaRepository<StaffInvitation, UUID> {

    /** The admin's list: the invitations one hospital sent, newest first. */
    Page<StaffInvitation> findByHospitalIdOrderByCreatedAtDesc(UUID hospitalId, Pageable pageable);

    /** The invitee's list: their invitations still waiting at {@code now}, newest first. */
    List<StaffInvitation> findByInviteeUserIdAndStatusAndExpiresAtAfterOrderByCreatedAtDesc(
        UUID inviteeUserId, StaffInvitationStatus status, LocalDateTime now);

    /** One invitation of one invitee, locked for the answer: two answers at once cannot both apply. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select i from StaffInvitation i where i.id = :id and i.inviteeUserId = :inviteeUserId")
    Optional<StaffInvitation> findForAnswer(@Param("id") UUID id, @Param("inviteeUserId") UUID inviteeUserId);

    /** The rate limit: how many invitations this admin sent since {@code since}, matched or not. */
    long countByInvitedByUserIdAndCreatedAtAfter(UUID invitedByUserId, LocalDateTime since);

    /** An open invitation of this account to this role at this hospital already exists. */
    boolean existsByInviteeUserIdAndHospitalIdAndRoleIdAndStatusAndExpiresAtAfter(
        UUID inviteeUserId, UUID hospitalId, UUID roleId, StaffInvitationStatus status, LocalDateTime now);

    /** The expiry sweep: one batch of the invitations still pending past their date, oldest first. */
    List<StaffInvitation> findByStatusAndExpiresAtBeforeOrderByExpiresAtAsc(
        StaffInvitationStatus status, LocalDateTime now, Pageable batch);

    /** The notice sweep: open invitations to an account whose notice has not gone out yet. */
    @Query("select i.id from StaffInvitation i where i.notifiedAt is null and i.inviteeUserId is not null "
        + "and i.status = com.example.hms.enums.StaffInvitationStatus.PENDING and i.expiresAt > :now "
        + "order by i.createdAt asc")
    List<UUID> findIdsAwaitingNotice(@Param("now") LocalDateTime now, Pageable pageable);

    /** Claims one notice: 1 when this caller is the one to send it. */
    @Modifying
    @Query("update StaffInvitation i set i.notifiedAt = :now where i.id = :id and i.notifiedAt is null")
    int claimNotice(@Param("id") UUID id, @Param("now") LocalDateTime now);
}

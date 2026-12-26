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
 * Invitations to join a hospital's staff (V755). Every read names its scope: the inviting hospital (the admin's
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

    /** One invitation of one hospital, locked: it is not withdrawn while its person answers it. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select i from StaffInvitation i where i.id = :id and i.hospitalId = :hospitalId")
    Optional<StaffInvitation> findForWithdrawal(@Param("id") UUID id, @Param("hospitalId") UUID hospitalId);

    /** The invitations of one person to one role of one hospital still open at {@code now}, locked: see OpenStaffInvitations. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select i from StaffInvitation i where i.inviteeUserId = :inviteeUserId and i.hospitalId = :hospitalId "
        + "and i.roleId = :roleId and i.expiresAt > :now and i.status in (com.example.hms.enums.StaffInvitationStatus.PENDING, "
        + "com.example.hms.enums.StaffInvitationStatus.DECLINED) order by i.id")
    List<StaffInvitation> findOpenForClosing(@Param("inviteeUserId") UUID inviteeUserId, @Param("hospitalId") UUID hospitalId,
                                             @Param("roleId") UUID roleId, @Param("now") LocalDateTime now);

    /**
     * The invitations of one admin, or of one hospital, one at a time until the transaction ends: two sent at once
     * would both read the count, or the invitations already open, before either is in them. False when another is being
     * sent: the caller is told to try again, and never waits here with a database connection in hand. 732104323 is this lock's own number, beside 732104321 and 732104322.
     */
    @Query(value = "select pg_try_advisory_xact_lock(732104323, hashtext(cast(:senderOrHospital as text)))",
        nativeQuery = true)
    boolean takeTurn(@Param("senderOrHospital") UUID senderOrHospital);

    /** The notices this person had about this hospital since {@code since}, the one just claimed included. */
    long countByInviteeUserIdAndHospitalIdAndNotifiedAtAfter(UUID inviteeUserId, UUID hospitalId, LocalDateTime since);

    /** The rate limit: how many invitations this admin sent since {@code since}, matched or not. */
    long countByInvitedByUserIdAndCreatedAtAfter(UUID invitedByUserId, LocalDateTime since);

    /** An open invitation of this account to this role at this hospital already exists. */
    boolean existsByInviteeUserIdAndHospitalIdAndRoleIdAndStatusAndExpiresAtAfter(
        UUID inviteeUserId, UUID hospitalId, UUID roleId, StaffInvitationStatus status, LocalDateTime now);

    /** An invitation past its date, and the hospital to tell. */
    interface Overdue {
        UUID getId();

        UUID getHospitalId();
    }

    /** The expiry sweep: one batch of the invitations past their date without an acceptance, oldest first. */
    @Query("select i.id as id, i.hospitalId as hospitalId from StaffInvitation i where i.expiryFiledAt is null "
        + "and i.expiresAt < :now and i.status in (com.example.hms.enums.StaffInvitationStatus.PENDING, "
        + "com.example.hms.enums.StaffInvitationStatus.DECLINED) order by i.expiresAt asc, i.id asc")
    List<Overdue> findOverdue(@Param("now") LocalDateTime now, Pageable batch);

    /**
     * Files one expiry: 1 when this caller is the one to tell the hospital, 0 when the invitation was accepted or
     * withdrawn meanwhile (an answer still being saved is waited for).
     */
    @Modifying
    @Query("update StaffInvitation i set i.expiryFiledAt = :now, i.updatedAt = :now where i.id = :id "
        + "and i.expiryFiledAt is null and i.status in (com.example.hms.enums.StaffInvitationStatus.PENDING, "
        + "com.example.hms.enums.StaffInvitationStatus.DECLINED)")
    int fileExpiry(@Param("id") UUID id, @Param("now") LocalDateTime now);

    /** An invitation nobody answered is expired; a declined one stays so. */
    @Modifying
    @Query("update StaffInvitation i set i.status = com.example.hms.enums.StaffInvitationStatus.EXPIRED "
        + "where i.id = :id and i.status = com.example.hms.enums.StaffInvitationStatus.PENDING")
    int expireUnanswered(@Param("id") UUID id);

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

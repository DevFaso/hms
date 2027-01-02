package com.example.hms.repository;

import com.example.hms.enums.InBasketItemStatus;
import com.example.hms.enums.InBasketItemType;
import com.example.hms.model.InBasketItem;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface InBasketItemRepository extends JpaRepository<InBasketItem, UUID> {

    /**
     * Paginated list for a recipient, filtered by optional type, status,
     * and hospital. The hospital filter is optional: when {@code hospitalId}
     * is {@code null} the controller has authorised a cross-tenant query
     * (super-admin in global view), so we drop the scope clause and return
     * every item addressed to the recipient. The {@code recipientUser.id}
     * predicate stays the load-bearing access control — the recipient is
     * always the calling user.
     */
    @Query(value = """
        SELECT i FROM InBasketItem i
        LEFT JOIN FETCH i.patient
        LEFT JOIN FETCH i.encounter
        WHERE i.recipientUser.id = :userId
          AND (:hospitalId IS NULL OR i.hospital.id = :hospitalId OR i.hospital IS NULL)
          AND (:type IS NULL OR i.itemType = :type)
          AND (:status IS NULL OR i.status = :status)
        ORDER BY
          CASE i.priority
            WHEN com.example.hms.enums.InBasketPriority.CRITICAL THEN 0
            WHEN com.example.hms.enums.InBasketPriority.URGENT   THEN 1
            ELSE 2
          END,
          i.createdAt DESC
    """, countQuery = """
        SELECT COUNT(i) FROM InBasketItem i
        WHERE i.recipientUser.id = :userId
          AND (:hospitalId IS NULL OR i.hospital.id = :hospitalId OR i.hospital IS NULL)
          AND (:type IS NULL OR i.itemType = :type)
          AND (:status IS NULL OR i.status = :status)
    """)
    Page<InBasketItem> findByRecipientFiltered(
        @Param("userId") UUID userId,
        @Param("hospitalId") UUID hospitalId,
        @Param("type") InBasketItemType type,
        @Param("status") InBasketItemStatus status,
        Pageable pageable
    );

    /**
     * Count items by status for the summary badge. {@code hospitalId} is
     * optional for the same super-admin global-view reason as
     * {@link #findByRecipientFiltered}.
     */
    @Query("""
        SELECT COUNT(i) FROM InBasketItem i
        WHERE i.recipientUser.id = :userId
          AND (:hospitalId IS NULL OR i.hospital.id = :hospitalId OR i.hospital IS NULL)
          AND i.status = :status
    """)
    long countByRecipientForSummary(
        @Param("userId") UUID userId,
        @Param("hospitalId") UUID hospitalId,
        @Param("status") InBasketItemStatus status);

    /** Count items by status AND type. {@code hospitalId} is optional. */
    @Query("""
        SELECT COUNT(i) FROM InBasketItem i
        WHERE i.recipientUser.id = :userId
          AND (:hospitalId IS NULL OR i.hospital.id = :hospitalId OR i.hospital IS NULL)
          AND i.status = :status
          AND i.itemType = :itemType
    """)
    long countByRecipientAndTypeForSummary(
        @Param("userId") UUID userId,
        @Param("hospitalId") UUID hospitalId,
        @Param("status") InBasketItemStatus status,
        @Param("itemType") InBasketItemType itemType);

    /**
     * QA D605: the first acknowledgement of an item filed for a reference by
     * anyone other than {@code excludedUserId} (the clinician who raised it).
     */
    @Query("""
        SELECT i FROM InBasketItem i
        WHERE i.referenceId = :referenceId AND i.referenceType = :referenceType
          AND i.acknowledgedAt IS NOT NULL
          AND (:excludedUserId IS NULL OR i.acknowledgedBy <> :excludedUserId)
        ORDER BY i.acknowledgedAt ASC
        """)
    List<InBasketItem> findAcknowledgedForReference(
        @Param("referenceId") UUID referenceId,
        @Param("referenceType") String referenceType,
        @Param("excludedUserId") UUID excludedUserId);

    /**
     * QA D931: deletes the items filed for a reference (every recipient)
     * that nobody has acknowledged: opening one lands on a superseded result,
     * which a clinician can no longer read (404) - the defect itself. An
     * ACKNOWLEDGED item stays as the review record; that a clinician opened
     * the old value is kept by the read audit, not by an item that no longer
     * opens (review of #975, round 6: READ items are deleted again).
     */
    @org.springframework.data.jpa.repository.Modifying
    @Query("""
        DELETE FROM InBasketItem i
        WHERE i.referenceId = :referenceId AND i.referenceType = :referenceType
          AND i.status <> com.example.hms.enums.InBasketItemStatus.ACKNOWLEDGED
        """)
    int deleteOpenByReference(
        @Param("referenceId") UUID referenceId,
        @Param("referenceType") String referenceType);

    /**
     * Policy 4: deletes every item filed for a reference, acknowledged or not. For a notice whose record
     * is kept elsewhere (an allergy conflict's review is recorded on the order and audited), so a later
     * conflict on the same order can be told again (the one-item-per-reference-and-recipient rule).
     */
    @org.springframework.data.jpa.repository.Modifying
    @Query("""
        DELETE FROM InBasketItem i
        WHERE i.referenceId = :referenceId AND i.referenceType = :referenceType
        """)
    int deleteAllByReference(
        @Param("referenceId") UUID referenceId,
        @Param("referenceType") String referenceType);

    /**
     * QA D4104 (r81): one acknowledgement answers an urgent alert for everybody it was filed to. The other
     * recipients' copies still open are marked acknowledged with that same person and time, so no reader is left
     * with an active item for an alert somebody already took.
     *
     * <p>Flushed before it runs, never cleared after: it is called inside a clinical write (a new reading that
     * repeats an acknowledged alert), whose own entities must stay managed.
     */
    @org.springframework.data.jpa.repository.Modifying(flushAutomatically = true)
    @Query("""
        UPDATE InBasketItem i
           SET i.status = com.example.hms.enums.InBasketItemStatus.ACKNOWLEDGED,
               i.acknowledgedAt = :at, i.acknowledgedBy = :by, i.updatedAt = :at
         WHERE i.referenceId = :referenceId AND i.referenceType = :referenceType
           AND i.status <> com.example.hms.enums.InBasketItemStatus.ACKNOWLEDGED
        """)
    int acknowledgeOpenByReference(
        @Param("referenceId") UUID referenceId,
        @Param("referenceType") String referenceType,
        @Param("by") UUID by,
        @Param("at") java.time.LocalDateTime at);

    /** QA R117: the caller's items of these reference types still to acknowledge at the hospital, the oldest first. */
    @Query("""
        SELECT i FROM InBasketItem i
        WHERE i.recipientUser.id = :userId AND i.hospital.id = :hospitalId
          AND i.referenceType IN :referenceTypes
          AND i.status <> com.example.hms.enums.InBasketItemStatus.ACKNOWLEDGED
        ORDER BY i.createdAt ASC
        """)
    List<InBasketItem> findOpenItemsOfTypes(
        @Param("userId") UUID userId,
        @Param("hospitalId") UUID hospitalId,
        @Param("referenceTypes") java.util.Collection<String> referenceTypes);

    /**
     * QA D4101 (r81): the caller's items still to acknowledge for urgent alerts of the ladder that are still open
     * at the hospital, the oldest alert first.
     */
    @Query("""
        SELECT i FROM InBasketItem i, com.example.hms.model.labor.ObstetricAlertEscalation e
        WHERE e.id = i.referenceId AND i.referenceType = :referenceType
          AND i.recipientUser.id = :userId
          AND i.status <> com.example.hms.enums.InBasketItemStatus.ACKNOWLEDGED
          AND e.hospitalId = :hospitalId AND e.acknowledgedAt IS NULL AND e.ladderBacklog = false
        ORDER BY e.createdAt ASC
        """)
    List<InBasketItem> findOpenUrgentAlertItems(
        @Param("userId") UUID userId,
        @Param("hospitalId") UUID hospitalId,
        @Param("referenceType") String referenceType);

    /** QA D4704: one recipient's copy of an item filed for a reference - how far that reader got. */
    interface ReferenceItemState {
        UUID getReferenceId();

        InBasketItemStatus getStatus();

        java.time.LocalDateTime getReadAt();

        java.time.LocalDateTime getAcknowledgedAt();
    }

    /**
     * QA D4704: every recipient's copy of the items filed for these references, so the sender of a
     * request can be told whether the platform read or handled it. States only: no title, no body.
     */
    @Query("""
        SELECT i.referenceId AS referenceId, i.status AS status, i.readAt AS readAt,
               i.acknowledgedAt AS acknowledgedAt
          FROM InBasketItem i
         WHERE i.referenceType = :referenceType AND i.referenceId IN :referenceIds
        """)
    List<ReferenceItemState> findStatesForReferences(
        @Param("referenceType") String referenceType,
        @Param("referenceIds") java.util.Collection<UUID> referenceIds);

    /**
     * QA D4086: whether this recipient still has an item for the reference that nobody acknowledged
     * (a conversation already waiting in their inbox).
     */
    boolean existsByReferenceIdAndReferenceTypeAndRecipientUser_IdAndStatusNot(
        UUID referenceId, String referenceType, UUID recipientUserId, InBasketItemStatus status);

    /** QA D4086: removes one recipient's items for a reference (a conversation they have now read). */
    @org.springframework.data.jpa.repository.Modifying
    @Query("""
        DELETE FROM InBasketItem i
        WHERE i.referenceId = :referenceId AND i.referenceType = :referenceType
          AND i.recipientUser.id = :recipientUserId
        """)
    int deleteForReferenceAndRecipient(
        @Param("referenceId") UUID referenceId,
        @Param("referenceType") String referenceType,
        @Param("recipientUserId") UUID recipientUserId);

    /**
     * QA D4900 (r82): the copies of an alert nobody has acknowledged yet, every recipient: the people who hold it,
     * whom a worse reading must reach and whose copy must show it.
     */
    @Query("""
        SELECT i FROM InBasketItem i
        WHERE i.referenceId = :referenceId AND i.referenceType = :referenceType
          AND i.status <> com.example.hms.enums.InBasketItemStatus.ACKNOWLEDGED
        ORDER BY i.createdAt ASC
        """)
    List<InBasketItem> findOpenByReference(
        @Param("referenceId") UUID referenceId,
        @Param("referenceType") String referenceType);

    /** Check if a duplicate in-basket item already exists for a reference. */
    /** Review of #1955: whether anybody holds an item for this reference (a "prescription to sign" task). */
    boolean existsByReferenceIdAndReferenceType(UUID referenceId, String referenceType);

    boolean existsByReferenceIdAndReferenceTypeAndRecipientUser_Id(
        UUID referenceId, String referenceType, UUID recipientUserId);

    /** A hospital administrator's in-basket: the dispute reviews addressed to them, and nothing else. */
    @Query("""
        SELECT i FROM InBasketItem i
        WHERE i.recipientUser.id = :userId
          AND i.referenceType = :referenceType
          AND (:hospitalId IS NULL OR i.hospital.id = :hospitalId OR i.hospital IS NULL)
          AND (:status IS NULL OR i.status = :status)
        ORDER BY i.createdAt DESC
        """)
    Page<InBasketItem> findByRecipientAndReferenceType(
        @Param("userId") UUID userId,
        @Param("hospitalId") UUID hospitalId,
        @Param("referenceType") String referenceType,
        @Param("status") InBasketItemStatus status,
        Pageable pageable);

    @Query("""
        SELECT COUNT(i) FROM InBasketItem i
        WHERE i.recipientUser.id = :userId
          AND i.referenceType = :referenceType
          AND (:hospitalId IS NULL OR i.hospital.id = :hospitalId OR i.hospital IS NULL)
          AND i.status = :status
        """)
    long countByRecipientAndReferenceType(
        @Param("userId") UUID userId,
        @Param("hospitalId") UUID hospitalId,
        @Param("referenceType") String referenceType,
        @Param("status") InBasketItemStatus status);

    /** The unsigned-note workflow's items still at their first notice, filed before {@code before}. */
    List<InBasketItem> findByReferenceTypeAndTitleKeyAndCreatedAtBefore(
        String referenceType, String titleKey, java.time.LocalDateTime before);
}

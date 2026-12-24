package com.example.hms.repository;

import com.example.hms.model.Notification;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;
import java.time.LocalDateTime;

import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

@Repository
public interface NotificationRepository extends JpaRepository<Notification, UUID> {

    @Modifying
    @Query("UPDATE Notification n SET n.read = true WHERE n.recipientUsername = :username AND n.read = false")
    int markAllReadForUser(@Param("username") String username);

    /** QA D726: marks read the unread notifications about {@code subjectId} of the given types. */
    @Modifying
    @Query("UPDATE Notification n SET n.read = true WHERE n.subjectId = :subjectId AND n.type IN :types AND n.read = false")
    int markReadForSubject(@Param("subjectId") java.util.UUID subjectId,
                           @Param("types") java.util.Collection<String> types);

    /** QA D1912: removes one recipient's notifications of {@code type} about any of {@code subjectIds}. */
    @Modifying
    @Query("DELETE FROM Notification n WHERE n.recipientUsername = :username AND n.type = :type"
        + " AND n.subjectId IN :subjectIds")
    int deleteForRecipientAndSubjects(@Param("username") String username, @Param("type") String type,
                                      @Param("subjectIds") java.util.Collection<java.util.UUID> subjectIds);

    List<Notification> findByRecipientUsernameAndReadOrderByCreatedAtDesc(String recipientUsername, boolean read);


    Page<Notification> findByRecipientUsername(String recipientUsername, Pageable pageable);
    Page<Notification> findByRecipientUsernameAndRead(String recipientUsername, boolean read, Pageable pageable);

    long countByReadFalse();

    long countByRecipientUsernameAndReadFalse(String recipientUsername);

    /**
     * A prescriber's unread notices of one type about their prescriptions AT {@code hospitalId}, newest first — the
     * clinical inbox's pharmacy section (gap G6). Review of #1807: read by account alone, they showed the patients and
     * medicines of another hospital. A notice names its prescription; one written before that names none, and is this
     * hospital's only when every prescription of theirs is of it; otherwise it is in their bell alone.
     */
    @Query("""
        SELECT n FROM Notification n
         WHERE n.recipientUsername = :username AND n.type = :type AND n.read = false
           AND (EXISTS (SELECT p.id FROM Prescription p WHERE p.id = n.subjectId AND p.hospital.id = :hospitalId)
             OR (n.subjectId IS NULL
                  AND EXISTS (SELECT m.id FROM Prescription m
                       WHERE m.staff.user.username = :username AND m.hospital.id = :hospitalId)
                  AND NOT EXISTS (SELECT o.id FROM Prescription o
                  WHERE o.staff.user.username = :username AND o.hospital.id <> :hospitalId)))
         ORDER BY n.createdAt DESC
        """)
    List<Notification> findUnreadPrescriptionNotices(@Param("username") String username, @Param("type") String type,
                                                     @Param("hospitalId") UUID hospitalId);

    long countByReadFalseAndCreatedAtBefore(LocalDateTime timestamp);
}

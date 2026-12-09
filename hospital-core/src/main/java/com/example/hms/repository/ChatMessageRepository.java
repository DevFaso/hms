package com.example.hms.repository;

import com.example.hms.model.ChatMessage;
import com.example.hms.model.User;
import com.example.hms.security.index.UserSearchIndex;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface ChatMessageRepository extends JpaRepository<ChatMessage, UUID> {

    /** QA D4320: whether {@code senderId} has already written to {@code recipientId} (an answer is then allowed). */
    boolean existsBySender_IdAndRecipient_Id(UUID senderId, UUID recipientId);


    // 1. Paginated chat history between two users
    @Query("""
        SELECT m FROM ChatMessage m
        WHERE (m.sender = :user1 AND m.recipient = :user2)
           OR (m.sender = :user2 AND m.recipient = :user1)
        ORDER BY m.sentAt DESC
    """)
    Page<ChatMessage> findChatBetweenUsers(User user1, User user2, Pageable pageable);

    // 2. Latest message per conversation for a user (H2 + PostgreSQL compatible)
    @Query(value = """
        SELECT m.id, m.sender_id, m.recipient_id, m.content, m.sent_at, m.is_read
        FROM support.chat_messages m
        INNER JOIN (
            SELECT CASE WHEN sender_id < recipient_id THEN sender_id ELSE recipient_id END AS u1,
                   CASE WHEN sender_id < recipient_id THEN recipient_id ELSE sender_id END AS u2,
                   MAX(sent_at) AS max_sent
            FROM support.chat_messages
            WHERE sender_id = :userId OR recipient_id = :userId
            GROUP BY u1, u2
        ) latest ON (CASE WHEN m.sender_id < m.recipient_id THEN m.sender_id ELSE m.recipient_id END) = latest.u1
               AND (CASE WHEN m.sender_id < m.recipient_id THEN m.recipient_id ELSE m.sender_id END) = latest.u2
               AND m.sent_at = latest.max_sent
        WHERE m.sender_id = :userId OR m.recipient_id = :userId
        ORDER BY m.sent_at DESC, m.id DESC
        LIMIT :limit OFFSET :offset
    """, nativeQuery = true)
    List<Object[]> findLatestMessagesForUserNative(
            @Param("userId") UUID userId,
            @Param("limit") int limit,
            @Param("offset") int offset
    );

    // 3. Count unread messages from one user to another
    int countBySenderAndRecipientAndReadFalse(User sender, User recipient);

    // Count all unread messages where the user is the recipient
    long countByRecipient_IdAndReadFalse(UUID recipientId);

    // 4. Find unread messages from sender to recipient
    @Query("""
        SELECT m FROM ChatMessage m
        WHERE m.sender = :sender AND m.recipient = :recipient AND m.read = false
    """)
    List<ChatMessage> findUnreadMessages(User sender, User recipient);

    // 5. Search messages between two users by keyword
    @Query(value = """
        SELECT * FROM support.chat_messages
        WHERE (
            (sender_id = :user1Id AND recipient_id = :user2Id)
            OR
            (sender_id = :user2Id AND recipient_id = :user1Id)
        )
        AND content ILIKE CONCAT('%', CAST(:keyword AS text), '%')
        ORDER BY sent_at DESC, id DESC
    """,
            countQuery = """
        SELECT COUNT(*) FROM support.chat_messages
        WHERE (
            (sender_id = :user1Id AND recipient_id = :user2Id)
            OR
            (sender_id = :user2Id AND recipient_id = :user1Id)
        )
        AND content ILIKE CONCAT('%', CAST(:keyword AS text), '%')
    """,
            nativeQuery = true)
    Page<ChatMessage> searchMessagesBetweenUsers(
            @Param("user1Id") UUID user1Id,
            @Param("user2Id") UUID user2Id,
            @Param("keyword") String keyword,
            Pageable pageable
    );

    // 6. All messages for a user (sent or received)
    @Query("""
        SELECT m FROM ChatMessage m
        WHERE m.sender.id = :userId OR m.recipient.id = :userId
        ORDER BY m.sentAt DESC
    """)
    Page<ChatMessage> findAllMessagesForUser(UUID userId, Pageable pageable);

    // 7. All unread messages for a user (sent or received)
    @Query("""
        SELECT m FROM ChatMessage m
        WHERE (m.sender.id = :userId OR m.recipient.id = :userId)
          AND m.read = false
        ORDER BY m.sentAt DESC
    """)
    Page<ChatMessage> findAllUnreadMessagesForUser(UUID userId, Pageable pageable);

    @Query(value = """
    SELECT m.id, m.sender_id, m.recipient_id, m.content, m.timestamp, m.is_read
    FROM support.chat_messages m
    INNER JOIN (
        SELECT CASE WHEN sender_id < recipient_id THEN sender_id ELSE recipient_id END AS u1,
               CASE WHEN sender_id < recipient_id THEN recipient_id ELSE sender_id END AS u2,
               MAX(sent_at) AS max_sent
        FROM support.chat_messages
        WHERE sender_id = :userId OR recipient_id = :userId
        GROUP BY u1, u2
    ) latest ON (CASE WHEN m.sender_id < m.recipient_id THEN m.sender_id ELSE m.recipient_id END) = latest.u1
           AND (CASE WHEN m.sender_id < m.recipient_id THEN m.recipient_id ELSE m.sender_id END) = latest.u2
           AND m.sent_at = latest.max_sent
    WHERE m.sender_id = :userId OR m.recipient_id = :userId
    ORDER BY m.sent_at DESC, m.id DESC
    LIMIT :limit OFFSET :offset
""", nativeQuery = true)
    List<Object[]> findLatestConversations(
            @Param("userId") UUID userId,
            @Param("limit") int limit,
            @Param("offset") int offset
    );

    /*
     * By the e-mail address of the account at one end (V532): an indexed account through its blind-index
     * entry, an account not indexed yet (every account while no index key is configured) on the address
     * as stored, as before.
     */
    String EMAIL_IS = "(u.emailBidx IN :emailEntries OR ((:indexed = false OR u.searchIndexKeyId IS NULL)"
        + " AND u.email = :email))";

    @Query("SELECT m FROM ChatMessage m JOIN m.recipient u WHERE " + EMAIL_IS)
    List<ChatMessage> findByRecipientEmailEntry(@Param("email") String email,
                                                @Param("emailEntries") java.util.Collection<String> emailEntries,
                                                @Param("indexed") boolean indexed);

    default List<ChatMessage> findByRecipientEmail(String email) {
        return findByRecipientEmailEntry(email, UserSearchIndex.emailEntries(email), UserSearchIndex.indexed());
    }

    List<ChatMessage> findBySenderUsername(String username);

    List<ChatMessage> findByRecipientUsername(String username);

    @Query("SELECT m FROM ChatMessage m JOIN m.sender u WHERE " + EMAIL_IS)
    List<ChatMessage> findBySenderEmailEntry(@Param("email") String email,
                                             @Param("emailEntries") java.util.Collection<String> emailEntries,
                                             @Param("indexed") boolean indexed);

    default List<ChatMessage> findBySenderEmail(String email) {
        return findBySenderEmailEntry(email, UserSearchIndex.emailEntries(email), UserSearchIndex.indexed());
    }
}

package com.example.hms.model;

import com.example.hms.security.BlindIndex;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.util.UUID;

/**
 * One name search token of an account (V532): the keyed, one-way token of one word of the account
 * holder's name, or of the start of one. The name search of the directory looks a typed word up here
 * instead of comparing the name columns.
 *
 * <p>The rows are written with SQL by {@code UserSearchTokenWriter}, in the transaction that writes
 * the account, and by the index rebuild run; nothing writes them through this mapping. The entity
 * exists so that the table is part of the mapped model: validated against the migrated schema, and
 * built on the test database.
 */
@Entity
@Table(
    name = "user_search_tokens",
    schema = "\"security\"",
    indexes = @Index(name = "idx_user_search_tokens_user", columnList = "user_id")
)
@IdClass(UserSearchToken.Key.class)
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class UserSearchToken {

    /** Longest token the column holds; a token is {@value BlindIndex#TOKEN_LENGTH} characters today. */
    public static final int TOKEN_COLUMN_LENGTH = 40;

    /** The token ({@code BlindIndex.token}). */
    @Id
    @Column(name = "token", nullable = false, length = TOKEN_COLUMN_LENGTH)
    private String token;

    @Id
    @Column(name = "user_id", nullable = false)
    private UUID userId;

    /** 0: a whole word of the name. 1: the start of a word. */
    @Id
    @Column(name = "kind", nullable = false)
    private short kind;

    /** The id of the index key the token was made under. */
    @Column(name = "key_id", nullable = false, length = 32)
    private String keyId;

    /** The primary key: a token, of a kind, for an account. */
    @EqualsAndHashCode
    @NoArgsConstructor
    public static class Key implements Serializable {
        private static final long serialVersionUID = 1L;
        private String token;
        private UUID userId;
        private short kind;
    }
}

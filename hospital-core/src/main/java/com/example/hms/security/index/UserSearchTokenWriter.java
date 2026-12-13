package com.example.hms.security.index;

import com.example.hms.security.index.PatientSearchIndex.Token;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Set;
import java.util.UUID;

/**
 * The SQL of the accounts' name search token table ({@code security.user_search_tokens}): an account's
 * tokens are replaced as a whole, on the connection and in the transaction of whoever writes the
 * account. Constant statements, values bound; nothing is logged.
 */
public final class UserSearchTokenWriter {

    private static final String NAMES =
        "SELECT first_name, last_name, name_bidx, search_index_key_id FROM \"security\".users WHERE id = ?";
    private static final String SET_NAME_ENTRY = "UPDATE \"security\".users SET name_bidx = ? WHERE id = ?";
    private static final String DELETE = "DELETE FROM \"security\".user_search_tokens WHERE user_id = ?";
    private static final String INSERT =
        "INSERT INTO \"security\".user_search_tokens (user_id, kind, token, key_id) VALUES (?, ?, ?, ?)";

    /**
     * The name an account's row holds, as this connection's transaction sees it.
     *
     * @param firstName as stored: encrypted when the column is
     * @param lastName  as stored
     * @param nameBidx  the entry of the whole name the row holds
     * @param keyId     the index key the row names; {@code null} when the row is not indexed
     */
    public record StoredName(String firstName, String lastName, String nameBidx, String keyId) {

        /** A name is never printed. */
        @Override
        public String toString() {
            return "StoredName[]";
        }
    }

    private UserSearchTokenWriter() {
    }

    /** The row's name, or {@code null} when the account is not there (removed in this transaction). */
    public static StoredName storedName(Connection connection, UUID userId) throws SQLException {
        try (PreparedStatement select = connection.prepareStatement(NAMES)) {
            select.setObject(1, userId);
            try (ResultSet found = select.executeQuery()) {
                return found.next()
                    ? new StoredName(found.getString(1), found.getString(2), found.getString(3), found.getString(4))
                    : null;
            }
        }
    }

    /** Sets the entry of the whole name on a row whose entry does not match the name it holds. */
    public static void setNameEntry(Connection connection, UUID userId, String nameBidx) throws SQLException {
        try (PreparedStatement update = connection.prepareStatement(SET_NAME_ENTRY)) {
            update.setString(1, nameBidx);
            update.setObject(2, userId);
            update.executeUpdate();
        }
    }

    /**
     * Replaces the tokens of an account with {@code tokens}, made under the key {@code keyId}. An empty
     * set leaves the account with none.
     */
    public static void replace(Connection connection, UUID userId, String keyId, Set<Token> tokens)
            throws SQLException {
        try (PreparedStatement delete = connection.prepareStatement(DELETE)) {
            delete.setObject(1, userId);
            delete.executeUpdate();
        }
        if (tokens.isEmpty()) {
            return;
        }
        try (PreparedStatement insert = connection.prepareStatement(INSERT)) {
            // The same for every row of the batch: a parameter keeps its value until it is set again.
            insert.setObject(1, userId);
            insert.setString(4, keyId);
            for (Token token : tokens) {
                insert.setShort(2, token.kind());
                insert.setString(3, token.token());
                insert.addBatch();
            }
            insert.executeBatch();
        }
    }
}

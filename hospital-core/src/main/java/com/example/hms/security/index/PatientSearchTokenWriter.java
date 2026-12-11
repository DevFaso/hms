package com.example.hms.security.index;

import com.example.hms.security.EncryptedIdentifierConverter;
import com.example.hms.security.index.PatientSearchIndex.Token;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Set;
import java.util.UUID;

/**
 * The SQL of the name search token table ({@code clinical.patient_search_tokens}): a patient's tokens
 * are replaced as a whole, on the connection and in the transaction of whoever writes the patient.
 * Constant statements, values bound; nothing is logged.
 */
public final class PatientSearchTokenWriter {

    private static final EncryptedIdentifierConverter IDENTIFIER = new EncryptedIdentifierConverter();
    private static final String NAME_ROW =
        "SELECT first_name, middle_name, last_name, name_bidx, family_key_bidx FROM clinical.patients WHERE id = ?";
    private static final String WRITE_NAME_ENTRIES =
        "UPDATE clinical.patients SET name_bidx = ?, family_key_bidx = ? WHERE id = ?";
    private static final String DELETE = "DELETE FROM clinical.patient_search_tokens WHERE patient_id = ?";
    private static final String INSERT =
        "INSERT INTO clinical.patient_search_tokens (patient_id, kind, token, key_id) VALUES (?, ?, ?, ?)";

    private PatientSearchTokenWriter() {
    }

    /**
     * Replaces the tokens of a patient with {@code tokens}, made under the key {@code keyId}. An empty
     * set leaves the patient with none.
     */
    public static void replace(Connection connection, UUID patientId, String keyId, Set<Token> tokens)
            throws SQLException {
        try (PreparedStatement delete = connection.prepareStatement(DELETE)) {
            delete.setObject(1, patientId);
            delete.executeUpdate();
        }
        if (tokens.isEmpty()) {
            return;
        }
        try (PreparedStatement insert = connection.prepareStatement(INSERT)) {
            // The same for every row of the batch: a parameter keeps its value until it is set again.
            insert.setObject(1, patientId);
            insert.setString(4, keyId);
            for (Token token : tokens) {
                insert.setShort(2, token.kind());
                insert.setString(3, token.token());
                insert.addBatch();
            }
            insert.executeBatch();
        }
    }

    /** A patient's names exactly as stored, and the two entries made from them that the row holds. */
    public record NameRow(String firstName, String middleName, String lastName, String nameBidx,
                          String familyKeyBidx) {

        /** A name and an entry are never printed. */
        @Override
        public String toString() {
            return "NameRow[]";
        }
    }

    /**
     * The patient's names and name entries as this connection's transaction sees the row: its own
     * writes, and what other transactions have committed. {@code null} when the row is not there.
     */
    public static NameRow nameRow(Connection connection, UUID patientId) throws SQLException {
        try (PreparedStatement select = connection.prepareStatement(NAME_ROW)) {
            select.setObject(1, patientId);
            try (ResultSet found = select.executeQuery()) {
                return found.next() ? new NameRow(IDENTIFIER.convertToEntityAttribute(found.getString(1)),
                    IDENTIFIER.convertToEntityAttribute(found.getString(2)), IDENTIFIER.convertToEntityAttribute(found.getString(3)),
                    found.getString(4), found.getString(5)) : null;
            }
        }
    }

    /** Writes the entry of the whole name and the family entry of a patient. */
    public static void writeNameEntries(Connection connection, UUID patientId, String nameBidx,
                                        String familyKeyBidx) throws SQLException {
        try (PreparedStatement update = connection.prepareStatement(WRITE_NAME_ENTRIES)) {
            update.setString(1, nameBidx);
            update.setString(2, familyKeyBidx);
            update.setObject(3, patientId);
            update.executeUpdate();
        }
    }
}

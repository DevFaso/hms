package com.example.hms.security.index;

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

    private static final String EXISTS = "SELECT 1 FROM clinical.patients WHERE id = ?";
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

    /** Whether the patient's row is there, as this connection's transaction sees it. */
    public static boolean patientExists(Connection connection, UUID patientId) throws SQLException {
        try (PreparedStatement select = connection.prepareStatement(EXISTS)) {
            select.setObject(1, patientId);
            try (ResultSet found = select.executeQuery()) {
                return found.next();
            }
        }
    }
}

package com.example.hms.security.rotation;

import com.example.hms.security.crypto.EncryptionKeyRing;
import com.example.hms.security.crypto.KeyRingCipher;
import com.example.hms.security.index.InsurancePolicyIndex;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;

/**
 * Reads the coverage rows page by page with their policy number and the index entry they hold, says
 * whether a row's entry is up to date, and writes the entry of one that is not. Shared by the rebuild
 * run and the usage report, so both call the same rows out of date.
 *
 * <p>Constant statements, values bound. A row is never printed.
 */
final class InsurancePolicyIndexRows {

    static final String TABLE = "clinical.patient_insurances";

    private static final String SELECT =
        "SELECT id, policy_number, policy_number_bidx FROM clinical.patient_insurances";

    private static final String SELECT_FIRST = SELECT + " ORDER BY id LIMIT ?";
    private static final String SELECT_NEXT = SELECT + " WHERE id > ? ORDER BY id LIMIT ?";

    /** Compare-and-swap: only where the row still holds the number that was read. */
    private static final String UPDATE =
        "UPDATE clinical.patient_insurances SET policy_number_bidx = ?"
            + " WHERE id = ? AND policy_number IS NOT DISTINCT FROM ?";

    /** One coverage row: its id, its policy number exactly as stored, and the entry it holds. */
    record Row(Object id, String policyNumber, String entry) {

        /** Numbers and entries are never printed. */
        @Override
        public String toString() {
            return "Row[]";
        }
    }

    private final JdbcTemplate jdbcTemplate;
    private final EncryptionKeyRing fieldRing;
    private final KeyRingCipher fieldCipher;

    InsurancePolicyIndexRows(JdbcTemplate jdbcTemplate, KeyRings keyRings) {
        this.jdbcTemplate = jdbcTemplate;
        this.fieldRing = keyRings.ring(EncryptedColumn.Family.FIELD);
        this.fieldCipher = keyRings.cipher(EncryptedColumn.Family.FIELD);
    }

    /** The next page in id order, after {@code lastId} ({@code null} for the first page). */
    List<Row> page(Object lastId, int limit) {
        return lastId == null
            ? jdbcTemplate.query(SELECT_FIRST, (rs, n) -> row(rs), limit)
            : jdbcTemplate.query(SELECT_NEXT, (rs, n) -> row(rs), lastId, limit);
    }

    private static Row row(ResultSet rs) throws SQLException {
        return new Row(rs.getObject("id"), rs.getString("policy_number"), rs.getString("policy_number_bidx"));
    }

    /**
     * The entry the row's policy number gives under the active index key; {@code null} when the number
     * has nothing to index.
     *
     * @throws com.example.hms.security.crypto.EncryptionKeyRingException when the number cannot be read,
     *                                                                    or no index key is configured
     */
    String entryOf(Row row) {
        String stored = row.policyNumber();
        boolean encrypted = stored != null && fieldCipher.isCiphertext(stored);
        return InsurancePolicyIndex.entry(encrypted ? fieldCipher.decrypt(fieldRing, stored) : stored);
    }

    /** Whether the row holds exactly this entry. */
    static boolean holds(Row row, String entry) {
        return Objects.equals(row.entry(), entry);
    }

    /**
     * Writes the entry where the row still holds the number it was made from.
     *
     * @return {@code false} when the application wrote the row in between: it is left as written
     */
    boolean write(Row row, String entry) {
        return jdbcTemplate.update(UPDATE, entry, row.id(), row.policyNumber()) == 1;
    }
}

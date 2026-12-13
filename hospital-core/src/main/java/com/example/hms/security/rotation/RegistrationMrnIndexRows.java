package com.example.hms.security.rotation;

import com.example.hms.security.crypto.EncryptionKeyRing;
import com.example.hms.security.crypto.KeyRingCipher;
import com.example.hms.security.index.RegistrationMrnIndex;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Reads the registrations page by page with their hospital, their record number and the index entry
 * they hold, says whether a row's entry is up to date, and writes the entry of one that is not. Shared
 * by the rebuild run and the usage report, so both call the same rows out of date.
 *
 * <p>Constant statements, values bound. A row is never printed.
 */
final class RegistrationMrnIndexRows {

    static final String TABLE = "clinical.patient_hospital_registrations";

    private static final String SELECT =
        "SELECT id, hospital_id, mrn, mrn_bidx FROM clinical.patient_hospital_registrations";

    private static final String SELECT_FIRST = SELECT + " ORDER BY id LIMIT ?";
    private static final String SELECT_NEXT = SELECT + " WHERE id > ? ORDER BY id LIMIT ?";

    /** Compare-and-swap: only where the row still holds the number and the hospital that were read. */
    private static final String UPDATE =
        "UPDATE clinical.patient_hospital_registrations SET mrn_bidx = ?"
            + " WHERE id = ? AND mrn IS NOT DISTINCT FROM ? AND hospital_id IS NOT DISTINCT FROM ?";

    /** One registration: its id, its hospital, its record number exactly as stored, and the entry it holds. */
    record Row(Object id, Object hospitalId, String mrn, String entry) {

        /** Numbers and entries are never printed. */
        @Override
        public String toString() {
            return "Row[]";
        }
    }

    private final JdbcTemplate jdbcTemplate;
    private final EncryptionKeyRing fieldRing;
    private final KeyRingCipher fieldCipher;

    RegistrationMrnIndexRows(JdbcTemplate jdbcTemplate, KeyRings keyRings) {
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
        return new Row(rs.getObject("id"), rs.getObject("hospital_id"), rs.getString("mrn"),
            rs.getString("mrn_bidx"));
    }

    /**
     * The entry the row's record number gives within its hospital under the active index key;
     * {@code null} when there is nothing to index.
     *
     * @throws com.example.hms.security.crypto.EncryptionKeyRingException when the number cannot be read,
     *                                                                    or no index key is configured
     */
    String entryOf(Row row) {
        String stored = row.mrn();
        boolean encrypted = stored != null && fieldCipher.isCiphertext(stored);
        return RegistrationMrnIndex.entry(hospitalOf(row), encrypted ? fieldCipher.decrypt(fieldRing, stored) : stored);
    }

    private static UUID hospitalOf(Row row) {
        Object hospitalId = row.hospitalId();
        if (hospitalId == null) {
            return null;
        }
        return hospitalId instanceof UUID uuid ? uuid : UUID.fromString(hospitalId.toString());
    }

    /** Whether the row holds exactly this entry. */
    static boolean holds(Row row, String entry) {
        return Objects.equals(row.entry(), entry);
    }

    /**
     * Writes the entry where the row still holds the number and the hospital it was made from.
     *
     * @return {@code false} when the application wrote the row in between: it is left as written
     * @throws org.springframework.dao.DuplicateKeyException when another active registration at the
     *                                                       hospital already holds this entry
     */
    boolean write(Row row, String entry) {
        return jdbcTemplate.update(UPDATE, entry, row.id(), row.mrn(), row.hospitalId()) == 1;
    }
}

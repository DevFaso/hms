package com.example.hms.security.rotation;

import com.example.hms.security.crypto.EncryptionKeyRing;
import com.example.hms.security.crypto.KeyRingCipher;
import com.example.hms.security.index.PatientSearchIndex;
import com.example.hms.security.index.PatientSearchTokenWriter;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Reads the patients page by page with what their index is made from and what index they hold, and
 * says whether a row's index is up to date. Shared by the rebuild run and the usage report, so both
 * call the same rows out of date.
 *
 * <p>Constant statements, values bound. A row is never printed.
 */
final class PatientIndexRows implements IndexedTable {

    private static final String SELECT =
        "SELECT id, first_name, middle_name, last_name, phone_number_primary, phone_number_secondary, email,"
            + " email_bidx, phone_primary_e164_bidx, phone_primary_sub8_bidx, phone_secondary_e164_bidx,"
            + " phone_secondary_sub8_bidx, family_key_bidx, name_bidx, search_index_key_id"
            + " FROM clinical.patients";

    /** Compare-and-swap: only where the row still holds the values that were read. */
    private static final String UPDATE =
        "UPDATE clinical.patients SET email_bidx = ?, phone_primary_e164_bidx = ?, phone_primary_sub8_bidx = ?,"
            + " phone_secondary_e164_bidx = ?, phone_secondary_sub8_bidx = ?, family_key_bidx = ?, name_bidx = ?,"
            + " search_index_key_id = ?"
            + " WHERE id = ?"
            + " AND first_name IS NOT DISTINCT FROM ? AND middle_name IS NOT DISTINCT FROM ?"
            + " AND last_name IS NOT DISTINCT FROM ? AND phone_number_primary IS NOT DISTINCT FROM ?"
            + " AND phone_number_secondary IS NOT DISTINCT FROM ? AND email IS NOT DISTINCT FROM ?";

    private static final String SELECT_FIRST = SELECT + " ORDER BY id LIMIT ?";
    private static final String SELECT_NEXT = SELECT + " WHERE id > ? ORDER BY id LIMIT ?";

    /** One patient: its id, its identifiers exactly as stored, and the index columns it holds. */
    record Row(Object id, String firstName, String middleName, String lastName, String phonePrimary,
               String phoneSecondary, String email, String emailBidx, String phonePrimaryE164Bidx,
               String phonePrimarySub8Bidx, String phoneSecondaryE164Bidx, String phoneSecondarySub8Bidx,
               String familyKeyBidx, String nameBidx, String keyId) {

        /** Identifiers and entries are never printed. */
        @Override
        public String toString() {
            return "Row[]";
        }

        /** Whether the row holds exactly these entries, under their key. */
        boolean holds(PatientSearchIndex.Entries entries) {
            return entries.matches(keyId, emailBidx, phonePrimaryE164Bidx, phonePrimarySub8Bidx,
                phoneSecondaryE164Bidx, phoneSecondarySub8Bidx, familyKeyBidx, nameBidx);
        }
    }

    private final JdbcTemplate jdbcTemplate;
    private final EncryptionKeyRing fieldRing;
    private final KeyRingCipher fieldCipher;

    PatientIndexRows(JdbcTemplate jdbcTemplate, KeyRings keyRings) {
        this.jdbcTemplate = jdbcTemplate;
        this.fieldRing = keyRings.ring(EncryptedColumn.Family.FIELD);
        this.fieldCipher = keyRings.cipher(EncryptedColumn.Family.FIELD);
    }

    @Override
    public String name() {
        return IdentifierIndexUsageScanner.PATIENTS;
    }

    @Override
    public List<IndexedRow> rows(Object lastId, int limit) {
        List<IndexedRow> rows = new ArrayList<>();
        for (Row row : page(lastId, limit)) {
            rows.add(new IndexedRow() {
                @Override
                public Object id() {
                    return row.id();
                }

                @Override
                public IndexWrite pending() {
                    PatientSearchIndex.Entries entries = entriesOf(row);
                    return row.holds(entries) ? null : jdbc -> swap(jdbc, row, entries);
                }
            });
        }
        return rows;
    }

    private static boolean swap(JdbcTemplate jdbc, Row row, PatientSearchIndex.Entries entries) {
        int updated = jdbc.update(UPDATE, entries.emailBidx(), entries.phonePrimaryE164Bidx(),
            entries.phonePrimarySub8Bidx(), entries.phoneSecondaryE164Bidx(),
            entries.phoneSecondarySub8Bidx(), entries.familyKeyBidx(), entries.nameBidx(), entries.keyId(),
            row.id(), row.firstName(), row.middleName(), row.lastName(), row.phonePrimary(),
            row.phoneSecondary(), row.email());
        if (updated == 0) {
            return false;
        }
        jdbc.execute((ConnectionCallback<Void>) connection -> {
            PatientSearchTokenWriter.replace(connection, (UUID) row.id(), entries.keyId(), entries.tokens());
            return null;
        });
        return true;
    }

    /** The next page in id order, after {@code lastId} ({@code null} for the first page). */
    List<Row> page(Object lastId, int limit) {
        return lastId == null
            ? jdbcTemplate.query(SELECT_FIRST, (rs, n) -> row(rs), limit)
            : jdbcTemplate.query(SELECT_NEXT, (rs, n) -> row(rs), lastId, limit);
    }

    private static Row row(ResultSet rs) throws SQLException {
        return new Row(rs.getObject("id"), rs.getString("first_name"), rs.getString("middle_name"),
            rs.getString("last_name"), rs.getString("phone_number_primary"),
            rs.getString("phone_number_secondary"), rs.getString("email"), rs.getString("email_bidx"),
            rs.getString("phone_primary_e164_bidx"), rs.getString("phone_primary_sub8_bidx"),
            rs.getString("phone_secondary_e164_bidx"), rs.getString("phone_secondary_sub8_bidx"),
            rs.getString("family_key_bidx"), rs.getString("name_bidx"), rs.getString("search_index_key_id"));
    }

    /**
     * The entries the row's values give under the active index key.
     *
     * @throws com.example.hms.security.crypto.EncryptionKeyRingException when a value cannot be read, or
     *                                                                    no index key is configured
     */
    PatientSearchIndex.Entries entriesOf(Row row) {
        return PatientSearchIndex.of(plain(row.firstName()), plain(row.middleName()), plain(row.lastName()),
            plain(row.phonePrimary()), plain(row.phoneSecondary()), plain(row.email()));
    }

    /** The value as the application reads it: decrypted when it is stored encrypted. */
    private String plain(String stored) {
        return stored != null && fieldCipher.isCiphertext(stored) ? fieldCipher.decrypt(fieldRing, stored) : stored;
    }
}

package com.example.hms.security.index;

import com.example.hms.enums.empi.EmpiAliasType;
import com.example.hms.security.BlindIndex;
import com.example.hms.security.EncryptedIdentifierConverter;
import com.example.hms.security.IdentifierEncryptionSwitch;
import com.example.hms.security.PatientNationalUniqueId;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Committed-row entries shared by normal writes and the bounded rebuild. Constant SQL, values bound. */
public final class EmpiIdentifierIndexWriter {
    public enum Kind {
        NATIONAL_ID("clinical.patients.national_unique_id_hash"), ALIAS("empi.identity_aliases");
        private final String table;
        Kind(String table) { this.table = table; }
        public String table() { return table; }
    }
    public enum Result { CURRENT, UPDATED, CHANGED, CONFLICT }
    private static final EncryptedIdentifierConverter CONVERTER = new EncryptedIdentifierConverter();
    private static final String NATIONAL_SELECT = "SELECT id, national_unique_id AS stored_value, national_unique_id_hash AS stored_entry FROM clinical.patients";
    private static final String ALIAS_SELECT = "SELECT a.id, a.alias_value AS stored_value, a.alias_value_bidx AS stored_entry, a.alias_type,"
        + " a.national_unique_id_patient_id, p.national_unique_id_hash AS owner_entry FROM empi.identity_aliases a"
        + " LEFT JOIN clinical.patients p ON p.id = a.national_unique_id_patient_id";
    private static final String NATIONAL_WRITE = "UPDATE clinical.patients SET national_unique_id_hash = ?"
        + " WHERE id = ? AND national_unique_id IS NOT DISTINCT FROM ?";
    private static final String ALIAS_WRITE = "UPDATE empi.identity_aliases SET alias_value_bidx = ?, alias_value = ?"
        + " WHERE id = ? AND alias_value IS NOT DISTINCT FROM ? AND alias_type = ?"
        + " AND national_unique_id_patient_id IS NOT DISTINCT FROM ?"
        + " AND (national_unique_id_patient_id IS NULL OR EXISTS (SELECT 1 FROM clinical.patients p"
        + " WHERE p.id = ? AND p.national_unique_id_hash IS NOT DISTINCT FROM ?))";
    private static final String HELD_HEAD = "SELECT id, alias_value FROM empi.identity_aliases WHERE alias_type = ? AND id <> ?"
        + " AND national_unique_id_patient_id IS NULL"
        + " AND (alias_value_bidx = ANY (?) OR UPPER(TRIM(alias_value)) = ?";
    /** Every possible holder: entries, plain values, and encrypted values that have no entry yet. */
    private static final String HELD_SELECT = HELD_HEAD
        + " OR (alias_value_bidx IS NULL AND (alias_value LIKE 'gcm1:%' OR alias_value LIKE 'gcm2:%')))";
    /** Holders that an index answers: entries and plain values. Read by the rebuild pass only. */
    private static final String HELD_KEYED = HELD_HEAD + ")";
    private static final String PAGED_FIRST = " ORDER BY id LIMIT 200";
    private static final String PAGED_NEXT = " AND id > ? ORDER BY id LIMIT 200";
    private static final String HELD_FIRST = HELD_SELECT + PAGED_FIRST;
    private static final String HELD_NEXT = HELD_SELECT + PAGED_NEXT;
    private static final String HELD_KEYED_FIRST = HELD_KEYED + PAGED_FIRST;
    private static final String HELD_KEYED_NEXT = HELD_KEYED + PAGED_NEXT;


    private EmpiIdentifierIndexWriter() { }

    public record Row(Kind kind, UUID id, String value, String entry, EmpiAliasType type, UUID owner, String ownerEntry) {
        @Override public String toString() { return "Row[]"; }
    }

    public static Row read(Connection connection, Kind kind, UUID id) throws SQLException {
        String sql = kind == Kind.NATIONAL_ID ? NATIONAL_SELECT + " WHERE id = ?" : ALIAS_SELECT + " WHERE a.id = ?";
        try (PreparedStatement select = connection.prepareStatement(sql)) {
            select.setObject(1, id);
            try (ResultSet found = select.executeQuery()) { return found.next() ? row(kind, found) : null; }
        }
    }

    public static List<Row> page(Connection connection, Kind kind, UUID after, int limit) throws SQLException {
        String sql;
        if (kind == Kind.NATIONAL_ID) {
            sql = after == null ? NATIONAL_SELECT + " WHERE (national_unique_id IS NOT NULL OR national_unique_id_hash IS NOT NULL) ORDER BY id LIMIT ?"
                : NATIONAL_SELECT + " WHERE (national_unique_id IS NOT NULL OR national_unique_id_hash IS NOT NULL) AND id > ? ORDER BY id LIMIT ?";
        } else {
            sql = after == null ? ALIAS_SELECT + " ORDER BY a.id LIMIT ?"
                : ALIAS_SELECT + " WHERE a.id > ? ORDER BY a.id LIMIT ?";
        }
        try (PreparedStatement select = connection.prepareStatement(sql)) {
            int next = 1;
            if (after != null) select.setObject(next++, after);
            select.setInt(next, limit);
            try (ResultSet found = select.executeQuery()) {
                List<Row> rows = new ArrayList<>();
                while (found.next()) rows.add(row(kind, found));
                return rows;
            }
        }
    }

    private static Row row(Kind kind, ResultSet row) throws SQLException {
        return new Row(kind, row.getObject("id", UUID.class), row.getString("stored_value"), row.getString("stored_entry"),
            kind == Kind.ALIAS ? EmpiAliasType.valueOf(row.getString("alias_type")) : null,
            kind == Kind.ALIAS ? row.getObject("national_unique_id_patient_id", UUID.class) : null,
            kind == Kind.ALIAS ? row.getString("owner_entry") : null);
    }

    private static String plain(Row row) {
        return CONVERTER.convertToEntityAttribute(row.value());
    }

    private static String expectedValue(Row row) {
        return row.owner() != null && row.ownerEntry() != null ? row.ownerEntry() : plain(row);
    }

    private static String entry(Row row) {
        if (row.kind() == Kind.NATIONAL_ID) return PatientNationalUniqueId.fingerprint(plain(row));
        return row.owner() == null ? EmpiAliasIndex.entry(row.type(), plain(row)) : null;
    }

    public static boolean current(Row row) {
        return Objects.equals(row.entry(), entry(row)) && Objects.equals(plain(row), expectedValue(row));
    }

    public static boolean held(Connection connection, EmpiAliasType type, String value, UUID id) throws SQLException {
        return held(connection, type, value, id, true);
    }

    /**
     * {@code everyHolder} false leaves out the encrypted values that have no entry yet: the caller is the
     * rebuild pass, which visits each of them itself, so it must not read them all again for every row.
     */
    private static boolean held(Connection connection, EmpiAliasType type, String value, UUID id,
                                boolean everyHolder) throws SQLException {
        if (!BlindIndex.isConfigured()) return false;
        var entries = EmpiAliasIndex.candidates(type, value);
        if (entries.isEmpty()) return false;
        if (connection.getMetaData().getDatabaseProductName().equals("PostgreSQL")) {
            try (PreparedStatement lock = connection.prepareStatement("SELECT pg_advisory_xact_lock(732104322, ?)")) {
                lock.setInt(1, (type.name() + ":" + BlindIndex.normalise(BlindIndex.Label.EMPI_ALIAS, value)).hashCode());
                lock.execute();
            }
        }
        var candidates = connection.createArrayOf("varchar", entries.toArray(String[]::new));
        try {
            return held(connection, type, value, id, candidates, everyHolder);
        } finally {
            candidates.free();
        }
    }

    private static boolean held(Connection connection, EmpiAliasType type, String value, UUID id,
                                java.sql.Array candidates, boolean everyHolder) throws SQLException {
        UUID after = null;
        while (true) {
            String sql;
            if (everyHolder) sql = after == null ? HELD_FIRST : HELD_NEXT;
            else sql = after == null ? HELD_KEYED_FIRST : HELD_KEYED_NEXT;
            try (PreparedStatement select = connection.prepareStatement(sql)) {
                select.setString(1, type.name()); select.setObject(2, id);
                select.setArray(3, candidates);
                select.setString(4, BlindIndex.normalise(BlindIndex.Label.EMPI_ALIAS, value));
                if (after != null) select.setObject(5, after);
                int count = 0;
                try (ResultSet rows = select.executeQuery()) {
                    while (rows.next()) {
                        count++; after = rows.getObject(1, UUID.class);
                        if (EmpiAliasIndex.same(CONVERTER.readSearchCandidate(rows.getString(2)), value)) return true;
                    }
                }
                if (count < 200) return false;
            }
        }
    }

    /** A conflicting legacy alias stays unindexed with the switch off; encrypted writes refuse it. */
    public static Result write(Connection connection, Row row) throws SQLException {
        return write(connection, row, false, true);
    }

    /**
     * The write of the rebuild pass. Its conflict check reads only what an index answers (entries and
     * plain values), so a pass costs one probe per row however many encrypted values still have no entry.
     * Two such values that are the same alias are still told apart: the pass gives the first one its
     * entry, and the second one then meets that entry and is reported as a conflict. A normal write keeps
     * the complete check of {@link #write(Connection, Row)}.
     */
    public static Result rebuild(Connection connection, Row row) throws SQLException {
        return write(connection, row, false, false);
    }
    private static Result write(Connection connection, Row row, boolean existingIdentity, boolean everyHolder)
            throws SQLException {
        String entry = entry(row);
        String value = expectedValue(row);
        if (Objects.equals(row.entry(), entry) && Objects.equals(plain(row), value)) return Result.CURRENT;
        boolean conflict = row.kind() == Kind.ALIAS && row.owner() == null && held(connection, row.type(), value, row.id(), everyHolder);
        if (conflict && existingIdentity) return Result.CONFLICT;
        if (conflict && IdentifierEncryptionSwitch.isOn()) throw new SQLException("Alias index conflict", "23505");
        if (conflict) entry = null;
        try (PreparedStatement update = connection.prepareStatement(row.kind() == Kind.NATIONAL_ID ? NATIONAL_WRITE : ALIAS_WRITE)) {
            update.setString(1, entry);
            if (row.kind() == Kind.NATIONAL_ID) {
                update.setObject(2, row.id()); update.setString(3, row.value());
            } else {
                update.setString(2, Objects.equals(plain(row), value) ? row.value() : CONVERTER.convertToDatabaseColumn(value));
                update.setObject(3, row.id()); update.setString(4, row.value()); update.setString(5, row.type().name());
                update.setObject(6, row.owner());
                update.setObject(7, row.owner()); update.setString(8, row.ownerEntry());
            }
            if (update.executeUpdate() != 1) return Result.CHANGED;
            return conflict ? Result.CONFLICT : Result.UPDATED;
        }
    }

    public static void reindex(Connection connection, Kind kind, UUID id) throws SQLException {
        reindex(connection, kind, id, false);
    }
    public static void reindex(Connection connection, Kind kind, UUID id, boolean existingIdentity) throws SQLException {
        if (!BlindIndex.isConfigured()) return;
        Row row = read(connection, kind, id);
        if (row != null) write(connection, row, existingIdentity, true);
    }
}

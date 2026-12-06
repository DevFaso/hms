package com.example.hms.security.rotation;

/**
 * The SQL for one {@link EncryptedColumn}. Identifiers are the column's own (held to plain identifiers
 * by its constructor); every value, prefix and key id is a bound parameter.
 */
final class EncryptedColumnSql {

    private static final String WHERE = " WHERE ";

    private final EncryptedColumn column;
    private final String value;

    EncryptedColumnSql(EncryptedColumn column) {
        this.column = column;
        this.value = column.shape() == EncryptedColumn.Shape.SEALED_JSON
            ? "(" + column.column() + " ->> 'sealed')"
            : column.column();
    }

    /**
     * A page of values not on the active key, in id order.
     *
     * @param activeIsLegacy {@code true}: parameters are (keyedLike[, afterId], limit);
     *                       {@code false}: (legacyLike, keyedLike, activeLike[, afterId], limit)
     * @param afterId        whether the page starts after a given id
     */
    String selectStale(boolean activeIsLegacy, boolean afterId) {
        String stale = activeIsLegacy
            ? value + " LIKE ?"
            : "(" + value + " LIKE ? OR (" + value + " LIKE ? AND " + value + " NOT LIKE ?))";
        return "SELECT " + column.idColumn() + " AS id, " + value + " AS val FROM " + column.table()
            + WHERE + stale
            + (afterId ? " AND " + column.idColumn() + " > ?" : "")
            + " ORDER BY " + column.idColumn() + " LIMIT ?";
    }

    /**
     * Writes the new ciphertext only where the old one is still there: parameters (new, id, old). A row
     * the application rewrote in between is left alone.
     */
    String swap() {
        if (column.shape() == EncryptedColumn.Shape.SEALED_JSON) {
            return "UPDATE " + column.table() + " SET " + column.column()
                + " = jsonb_build_object('sealed', CAST(? AS TEXT))" + WHERE + column.idColumn()
                + " = ? AND " + value + " = ?";
        }
        return "UPDATE " + column.table() + " SET " + column.column() + " = ?" + WHERE + column.idColumn()
            + " = ? AND " + column.column() + " = ?";
    }

    /** Whether any value is in the unversioned format: parameter (legacyLike). */
    String anyLegacy() {
        return "SELECT 1 FROM " + column.table() + WHERE + value + " LIKE ? LIMIT 1";
    }

    /**
     * The distinct key ids of the versioned values: parameter (keyedLikeWithId, i.e. {@code prefix%:%}).
     *
     * @param prefixLength length of the versioned prefix; the id starts right after it
     */
    String distinctKeyIds(int prefixLength) {
        int from = prefixLength + 1;
        String rest = "SUBSTRING(" + value + " FROM " + from + ")";
        return "SELECT DISTINCT CAST(SUBSTRING(" + value + " FROM " + from + " FOR POSITION(':' IN " + rest
            + ") - 1) AS VARCHAR(64)) AS kid FROM " + column.table() + WHERE + value + " LIKE ?";
    }
}
